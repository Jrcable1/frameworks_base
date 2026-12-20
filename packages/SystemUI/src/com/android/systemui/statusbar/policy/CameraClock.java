// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;

import com.android.internal.util.CameraClockGeometry;
import com.android.systemui.res.R;
import com.android.systemui.rr.island.IslandView;
import com.android.systemui.statusbar.phone.PhoneStatusBarView;

import java.util.Locale;
import java.util.Objects;
import java.util.function.IntConsumer;

/** Clock owns time, user, tuner, demo mode and accessibility. Only placement is custom. */
public final class CameraClock extends Clock implements ViewTreeObserver.OnPreDrawListener {
    static final class Separator {}

    static int separator(CharSequence text) {
        if (text instanceof Spanned spans) {
            Separator[] marks = spans.getSpans(0, text.length(), Separator.class);
            if (marks.length != 0) return spans.getSpanStart(marks[0]);
        }
        return -1;
    }

    private static final PorterDuffXfermode MASK = new PorterDuffXfermode(PorterDuff.Mode.DST_OUT);
    private Run first;
    private Run second;
    private int preparedMode;
    private int preparedColor;
    private int preparedPadding;
    private Drawable preparedEnd;
    private Drawable preparedChip;
    private boolean dirty = true;
    private float scale;
    private int contentReserve;
    private int rowHeight;
    private int pad;
    private int endGap;
    private int drawGap;
    private final CameraClockArc arc = new CameraClockArc();
    private final Paint filter = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap strip;
    private Canvas stripCanvas;
    private boolean refreshStrip;
    private int stripPadding;
    private float stripGlitch;
    private final int[] location = new int[2];
    private IntConsumer callback;
    private int requested;
    private int mode;
    private PhoneStatusBarView bar;
    private IslandView island;
    private View traffic;
    private DisplayCutout previous;
    private CameraClockGeometry geometry;
    private int width;
    private int height;
    private float size;
    private Object font;
    private Locale locale;
    private int density;
    private boolean watching;

    // Yield immediately, but ignore short gaps between Island frames or activities.
    private static final long ISLAND_RELEASE_DELAY_MS = 250L;
    private boolean yieldedToIsland;
    private boolean releasePending;
    private final Runnable releaseIsland = () -> {
        releasePending = false;
        if (!watching || (island != null && island.occupiesCamera())) return;
        yieldedToIsland = false;
        bar.invalidate();
    };

    private boolean islandOwnsCamera() {
        if (island != null && island.occupiesCamera()) {
            yieldedToIsland = true;
            if (releasePending) {
                bar.removeCallbacks(releaseIsland);
                releasePending = false;
            }
        } else if (yieldedToIsland && !releasePending) {
            releasePending = bar.postDelayed(releaseIsland, ISLAND_RELEASE_DELAY_MS);
            if (!releasePending) yieldedToIsland = false;
        }
        return yieldedToIsland;
    }

    public CameraClock(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void watch(int value, IntConsumer listener) {
        callback = listener;
        requested = value;
        if (!(getParent() instanceof PhoneStatusBarView parent)) return;
        bar = parent;
        island = bar.findViewById(R.id.rr_island);
        traffic = bar.findViewById(R.id.network_traffic_center);
        if (value != CameraClockGeometry.ABOVE && value != CameraClockGeometry.SPLIT
                && value != CameraClockGeometry.CURVE) {
            stopWatching();
            listener.accept(0);
            return;
        }
        if (!watching) {
            watching = true;
            bar.getViewTreeObserver().addOnPreDrawListener(this);
        }
        listener.accept(mode);
        bar.invalidate();
    }

    private void stopWatching() {
        if (watching) {
            bar.getViewTreeObserver().removeOnPreDrawListener(this);
            watching = false;
            bar.removeCallbacks(releaseIsland);
            releasePending = false;
            yieldedToIsland = false;
            bar.reserveCameraClock(0);
        }
        strip = null;
        stripCanvas = null;
        mode = 0;
        geometry = null;
        width = -1;
        callback = null;
    }

    @Override protected void onDetachedFromWindow() {
        stopWatching();
        super.onDetachedFromWindow();
    }

    @Override public boolean onPreDraw() {
        if (!watching) return true;
        // Once the fallback is active, leave the bar alone until the Island lets go.
        // Re-read the latest cutout, rotation and font metrics on the first free frame.
        if (islandOwnsCamera()) {
            if (mode == 0) return true;
            mode = 0;
            bar.reserveCameraClock(0);
            callback.accept(0);
            bar.invalidate();
            return true;
        }
        WindowInsets insets = bar.getRootWindowInsets();
        DisplayCutout cutout = insets == null ? null : insets.getDisplayCutout();
        Locale current = getResources().getConfiguration().getLocales().get(0);
        int dpi = getResources().getDisplayMetrics().densityDpi;
        if (width != bar.getWidth() || height != bar.getHeight() || size != getTextSize()
                || font != getTypeface() || !current.equals(locale) || density != dpi
                || !Objects.equals(cutout, previous)) {
            width = bar.getWidth();
            height = bar.getHeight();
            size = getTextSize();
            font = getTypeface();
            density = dpi;
            locale = current;
            previous = cutout;
            dirty = true;
            geometry = CameraClockGeometry.measure(cutout, width, height,
                    getResources().getDisplayMetrics(), getPaint(), locale);
            invalidate();
        }
        boolean busy = traffic != null && traffic.isShown() && traffic.getWidth() > 0;
        int next = geometry == null || busy || !bar.canPlaceCameraClock()
                ? 0 : geometry.resolve(requested);
        if (next != 0 && !prepare(next)) next = 0;
        boolean changed = mode != next;
        mode = next;
        if (changed) {
            callback.accept(mode);
            invalidate();
        }
        int reserve = 0;
        if (mode != 0 && getVisibility() == VISIBLE) {
            reserve = contentReserve;
        }
        boolean resized = bar.reserveCameraClock(reserve);
        // Reflow the side containers before drawing either the new clock or its fallback.
        if (changed || resized) bar.requestLayout();
        return !changed && !resized;
    }

    @Override protected void onTextChanged(CharSequence text, int start, int before, int count) {
        super.onTextChanged(text, start, before, count);
        dirty = true;
    }

    @Override public void setShadowLayer(float radius, float dx, float dy, int color) {
        super.setShadowLayer(radius, dx, dy, color);
        dirty = true;
    }

    /** Preserve the spans RR creates for the date, AM/PM, logo, pulse and colored hours. */
    private final class Run {
        final StaticLayout layout;
        final int width;
        final int height;
        final Drawable end;

        Run(CharSequence text, Drawable end) {
            this.end = end;
            TextPaint paint = new TextPaint();
            paint.set(getPaint());
            paint.setColor(getCurrentTextColor());
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setShader(null);
            int w = Math.max(1, (int) Math.ceil(Layout.getDesiredWidth(text, paint)) + 1);
            if (cameraEmber()) {
                paint.setShader(new LinearGradient(0, 0, w, 0, 0xFFFF003F, 0xFFFF7A1A,
                        Shader.TileMode.CLAMP));
            }
            layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, w)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setLineSpacing(0, getLineSpacingMultiplier())
                    .setIncludePad(false).build();
            width = w + (end == null ? 0 : endGap + end.getBounds().width());
            height = Math.max(layout.getHeight(), end == null ? 0 : end.getBounds().height());
        }
    }

    // Called before layout is committed. Avoid measuring text on every Island animation frame.
    private boolean prepare(int next) {
        Drawable end = getCompoundDrawablesRelative()[2];
        if (!dirty && preparedMode == next && preparedColor == getCurrentTextColor()
                && preparedEnd == end && preparedChip == getBackground()
                && preparedPadding == getPaddingLeft()) return scale > 0;
        dirty = false;
        preparedMode = next;
        preparedColor = getCurrentTextColor();
        preparedEnd = end;
        preparedChip = getBackground();
        preparedPadding = getPaddingLeft();
        scale = 0;
        CharSequence text = getText();
        if (text == null || text.length() == 0) return false;
        boolean split = next == CameraClockGeometry.SPLIT
                || (next == CameraClockGeometry.CURVE && geometry.curveSides);
        float dp = getResources().getDisplayMetrics().density;
        endGap = getCompoundDrawablePadding();
        pad = preparedChip == null ? 0 : preparedPadding;
        int divider = separator(text);
        if (split) {
            if (divider <= 0 || divider >= text.length() - 1) return false;
            // The camera replaces the separator except when the user styles it explicitly.
            int leftEnd = divider + (cameraPulse() || cameraPeriod() ? 1 : 0);
            first = new Run(text.subSequence(0, leftEnd), null);
            second = new Run(text.subSequence(divider + 1, text.length()), end);
        } else {
            first = new Run(text, end);
            second = null;
        }
        int maxWidth = Math.max(first.width, split ? second.width : 0);
        rowHeight = Math.max(first.height, split ? second.height : 0);
        boolean curved = next == CameraClockGeometry.CURVE;
        int available = curved ? geometry.curveHeight
                : split ? geometry.splitHeight : geometry.aboveHeight;
        drawGap = split ? geometry.gap : 0;
        int side = geometry.center - Math.round(72 * dp) - drawGap;
        float usable = Math.max(0, available - 2 * dp);
        float maxRun = (split ? side : 2 * side) - 4 * dp;
        float fit = Math.min(1f, Math.min(usable / rowHeight, maxRun / (maxWidth + 2 * pad)));
        // A very long date should return to the normal clock rather than cover icons.
        // Only text participates in fallback, so applying/removing chips can't oscillate.
        float bareWidth = Math.max(first.layout.getWidth(), split ? second.layout.getWidth() : 0);
        if (fit <= 0 || getTextSize() * Math.min(usable / first.layout.getHeight(),
                maxRun / bareWidth) < 7 * dp) return false;
        scale = fit;
        if (curved) {
            // Rasterize once per clock update, including spans, mask and chip, at native size.
            stripPadding = Math.round(5 * dp);
            int w = maxWidth + 2 * (pad + stripPadding);
            if (split) w = 2 * (w + (int) Math.ceil(drawGap / scale));
            int h = rowHeight;
            if (w > 4096 || h > 1024) {
                scale = 0;
                return false;
            }
            if (strip == null || strip.getWidth() != w || strip.getHeight() != h) {
                strip = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                stripCanvas = new Canvas(strip);
            }
            if (split) {
                arc.fitShoulders(w * scale, h * scale, geometry.splitHeight, drawGap);
            } else {
                arc.fit(w * scale, h * scale, geometry.holeCenterY, available);
            }
            refreshStrip = true;
        }
        contentReserve = (int) Math.ceil((maxWidth + 2 * pad) * scale + 4 * dp)
                * (split ? 2 : 1) + 2 * drawGap;
        return true;
    }

    /** The view spans the display. Draw backgrounds inside the measured runs only. */
    @Override public void draw(Canvas canvas) {
        if (mode == 0 || geometry == null || first == null || scale <= 0) return;
        getLocationInWindow(location);
        float center = geometry.center - location[0];
        if (mode == CameraClockGeometry.CURVE) {
            if (strip == null) return;
            if (refreshStrip || first.end != null || stripGlitch != cameraGlitch()) {
                strip.eraseColor(0);
                if (second == null) {
                    drawRun(stripCanvas, first, stripPadding, 0, 1f);
                } else {
                    float middle = strip.getWidth() / 2f;
                    float gap = (float) Math.ceil(drawGap / scale);
                    drawRun(stripCanvas, first, middle - gap - first.width - 2 * pad, 0, 1f);
                    drawRun(stripCanvas, second, middle + gap, 0, 1f);
                }
                stripGlitch = cameraGlitch();
                refreshStrip = false;
            }
            int save = canvas.save();
            canvas.translate(center, -location[1]);
            canvas.drawBitmapMesh(strip, CameraClockArc.COLUMNS, 1, arc.vertices,
                    0, null, 0, filter);
            canvas.restoreToCount(save);
            return;
        }
        float top = ((second == null ? geometry.aboveHeight : geometry.splitHeight)
                - rowHeight * scale) / 2f - location[1];
        if (second == null) {
            drawRun(canvas, first, center - (first.width / 2f + pad) * scale, top, scale);
        } else {
            drawRun(canvas, first, center - drawGap - (first.width + 2 * pad) * scale, top, scale);
            drawRun(canvas, second, center + drawGap, top, scale);
        }
    }

    private void drawRun(Canvas canvas, Run run, float left, float top, float factor) {
        int save = canvas.save();
        canvas.translate(left, top);
        canvas.scale(factor, factor);
        int w = run.width + 2 * pad;
        boolean mask = isMaskTextMode() && preparedChip != null;
        if (mask) canvas.saveLayer(0, 0, w, rowHeight, null);
        if (preparedChip != null) {
            // Reuse one drawable without changing its bounds twice per frame on split clocks.
            int base = Math.max(first.width, second == null ? 0 : second.width) + 2 * pad;
            preparedChip.setBounds(0, 0, base, rowHeight);
            canvas.save();
            canvas.scale((float) w / base, 1f);
            preparedChip.draw(canvas);
            canvas.restore();
        }
        canvas.translate(pad, 0);
        if (run.end != null) {
            canvas.save();
            canvas.translate(run.layout.getWidth() + endGap,
                    (rowHeight - run.end.getBounds().height()) / 2f);
            run.end.draw(canvas);
            canvas.restore();
        }
        canvas.translate(0, (rowHeight - run.layout.getHeight()) / 2f);
        TextPaint paint = run.layout.getPaint();
        float glitch = cameraGlitch();
        if (glitch > 0 && !mask) {
            float offset = Math.min(geometry.gap / 2f,
                    1.5f * glitch * getResources().getDisplayMetrics().density);
            int color = paint.getColor();
            for (int i = 0; i < 2; i++) {
                canvas.save();
                canvas.translate(i == 0 ? -offset : offset, 0);
                paint.setColor(i == 0 ? 0xB3FF003F : 0xB333E1FF);
                run.layout.draw(canvas);
                canvas.restore();
            }
            paint.setColor(color);
        }
        if (mask) paint.setXfermode(MASK);
        run.layout.draw(canvas);
        if (mask) paint.setXfermode(null);
        canvas.restoreToCount(save);
    }
}
