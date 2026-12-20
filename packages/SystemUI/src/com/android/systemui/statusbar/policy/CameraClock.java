// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.format.DateFormat;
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

/** Clock owns time, user, tuner, demo mode and accessibility. Only the two digit runs are custom. */
public final class CameraClock extends Clock implements ViewTreeObserver.OnPreDrawListener {
    private final Paint digits = new Paint();
    private final Rect ink = new Rect();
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
        if (value != CameraClockGeometry.ABOVE && value != CameraClockGeometry.SPLIT) {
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
            bar.reserveCameraClock(0);
        }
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
            geometry = CameraClockGeometry.measure(cutout, width, height,
                    getResources().getDisplayMetrics(), getPaint(), locale);
            invalidate();
        }
        boolean busy = (island != null && island.occupiesCamera())
                || (traffic != null && traffic.isShown() && traffic.getWidth() > 0);
        int next = geometry == null || busy || !bar.canPlaceCameraClock()
                ? 0 : geometry.resolve(requested);
        boolean changed = mode != next;
        mode = next;
        if (changed) {
            callback.accept(mode);
            invalidate();
        }
        int reserve = 0;
        if (mode != 0 && getVisibility() == VISIBLE) {
            reserve = mode == CameraClockGeometry.SPLIT ? geometry.reserve : geometry.aboveReserve;
        }
        boolean resized = bar.reserveCameraClock(reserve);
        // Reflow the side containers before drawing either the new clock or its fallback.
        if (changed || resized) bar.requestLayout();
        return !changed && !resized;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (mode == 0 || geometry == null || cameraTime() == null) return;
        boolean split = mode == CameraClockGeometry.SPLIT;
        digits.set(getPaint());
        digits.clearShadowLayer();
        digits.setShader(null);
        digits.setColor(getCurrentTextColor());
        digits.setTextSize(split ? geometry.splitSize : geometry.aboveSize);
        String hour = DateFormat.format(cameraIs24Hour() ? "HH" : "hh", cameraTime()).toString();
        String minute = DateFormat.format("mm", cameraTime()).toString();
        String time = hour + ":" + minute;
        digits.setTextAlign(Paint.Align.LEFT);
        digits.getTextBounds(time, 0, time.length(), ink);
        int available = split ? geometry.splitHeight : geometry.aboveHeight;
        if (ink.height() > available) return;
        getLocationInWindow(location);
        float x = geometry.center - location[0];
        float y = (available - ink.top - ink.bottom) / 2f - location[1];
        if (split) {
            digits.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(hour, x - geometry.gap, y, digits);
            digits.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(minute, x + geometry.gap, y, digits);
        } else {
            digits.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(time, x, y, digits);
        }
    }
}
