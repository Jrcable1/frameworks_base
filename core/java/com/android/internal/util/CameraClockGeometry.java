// SPDX-License-Identifier: Apache-2.0
package com.android.internal.util;

import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Region;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.DisplayCutout;

import java.text.DecimalFormatSymbols;
import java.util.Locale;

/** Shared status bar camera clock fit rules for Settings and SystemUI.
 * @hide
 */
public final class CameraClockGeometry {
    public static final String SETTING = "rr_camera_clock";
    public static final int OFF = 0;
    public static final int ABOVE = 1;
    public static final int SPLIT = 2;
    public static final int CURVE = 3;
    public final boolean curveSides;
    public final int curveHeight;
    public final float holeCenterY;

    public final int center;
    public final int gap;
    public final int reserve;
    public final int aboveReserve;
    public final int aboveHeight;
    public final int splitHeight;
    public final boolean above;
    public final boolean split;
    public final float aboveSize;
    public final float splitSize;

    private CameraClockGeometry(int center, int gap, int reserve, int aboveReserve,
            int top, int bar,
            float aboveSize, float splitSize, int curveHeight, float holeCenterY) {
        this.curveHeight = curveHeight;
        curveSides = curveHeight > 0 && top == 0;
        this.holeCenterY = holeCenterY;
        this.center = center;
        this.gap = gap;
        this.reserve = reserve;
        this.aboveReserve = aboveReserve;
        this.aboveHeight = top;
        this.splitHeight = bar;
        this.aboveSize = aboveSize;
        this.splitSize = splitSize;
        above = aboveSize > 0;
        split = splitSize > 0;
    }

    public int resolve(int requested) {
        if (requested == CURVE) return curveHeight > 0 ? CURVE : OFF;
        if (requested == ABOVE && above) return ABOVE;
        return split && (requested == SPLIT || requested == ABOVE) ? SPLIT : OFF;
    }

    /** Use the physical top contour when the vendor supplies an oversized bounding box. */
    public static CameraClockGeometry measure(DisplayCutout cutout, int width, int barHeight,
            DisplayMetrics metrics, Paint clock, Locale locale) {
        if (cutout == null || cutout.getWaterfallInsets().top > 0) return null;
        Rect box = cutout.getBoundingRectTop();
        if (box.isEmpty()) return null;
        Rect shape = new Rect(box);
        Path path = cutout.getCutoutPath();
        if (path != null) {
            Region region = new Region();
            if (region.setPath(path, new Region(box))) shape = region.getBounds();
        }

        float dp = metrics.density;
        if (!centered(width, shape.left, shape.right, dp) || shape.top >= barHeight) return null;
        int center = width / 2;
        int gap = Math.max(center - box.left, box.right - center) + Math.round(4 * dp);
        int margin = Math.max(1, Math.round(dp));
        int top = Math.min(shape.top, barHeight);
        Paint paint = new Paint(clock);
        paint.setTextAlign(Paint.Align.LEFT);
        float minimum = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10, metrics);
        float size = Math.max(minimum, clock.getTextSize());
        float aboveSize = 0;
        float splitSize = 0;
        int reserve = 0;
        int aboveReserve = 0;
        char zero = DecimalFormatSymbols.getInstance(locale).getZeroDigit();
        Rect bounds = new Rect();
        // Size against every digit so the layout stays stable at each minute rollover.
        for (;;) {
            paint.setTextSize(size);
            float widest = 0;
            int highest = 0;
            int lowest = 0;
            for (int i = 0; i <= 10; i++) {
                String glyph = i == 10 ? ":" : String.valueOf((char) (zero + i));
                paint.getTextBounds(glyph, 0, 1, bounds);
                highest = Math.min(highest, bounds.top);
                lowest = Math.max(lowest, bounds.bottom);
                widest = Math.max(widest, Math.max(paint.measureText(glyph), bounds.width()));
            }
            int height = lowest - highest + 2 * margin;
            int half = (int) Math.ceil(2 * widest + 4 * dp);
            int remaining = Math.round(72 * dp);
            int aboveWidth = (int) Math.ceil(5 * widest + 8 * dp);
            if (aboveSize == 0 && height <= top && aboveWidth <= width - 2 * remaining) {
                aboveReserve = aboveWidth;
                aboveSize = size;
            }
            if (splitSize == 0 && height <= barHeight && gap + half + remaining <= center) {
                splitSize = size;
                reserve = 2 * (gap + half);
            }
            if (size <= minimum || (aboveSize > 0 && splitSize > 0)) break;
            size = Math.max(minimum, size - Math.max(1f, dp));
        }
        // The path represents the lens. The vendor safety box often extends to y=0.
        // Allow clearance for off-by-a-few-pixels lens alignment and antialiasing.
        float radius = Math.max(shape.width(), shape.height()) / 2f;
        float clearance = shape.exactCenterY() - radius
                - Math.abs(shape.exactCenterX() - center) - dp;
        boolean roundHole = shape.top > 0 && shape.bottom <= barHeight
                && shape.width() <= 42 * dp && shape.width() <= width / 8f
                && Math.abs(shape.width() - shape.height()) <= 0.2f * radius
                && clearance >= minimum + 2 * margin;
        // A teardrop reaches the edge. Bend two runs outside its safety rectangle.
        boolean narrowDrop = shape.top == 0 && shape.width() <= 48 * dp
                && shape.width() <= width * 0.15f && box.width() <= width * 0.18f
                && shape.width() <= shape.height() * 2 && splitSize > 0;
        int curveHeight = roundHole && aboveSize > 0 ? (int) clearance : 0;
        if (narrowDrop && barHeight * 0.72f >= minimum + 2 * margin) {
            curveHeight = Math.round(barHeight * 0.72f);
        }
        return new CameraClockGeometry(center, gap, reserve, aboveReserve, top, barHeight,
                aboveSize, splitSize, curveHeight, shape.exactCenterY());
    }

    static boolean centered(int width, int left, int right, float density) {
        return width > 0 && left >= 0 && right <= width && left < width / 2 && right > width / 2
                && Math.abs((left + right) / 2f - width / 2f) <= 3 * density;
    }
}
