// SPDX-License-Identifier: Apache-2.0
package com.android.internal.util;

import static com.android.internal.util.CameraClockGeometry.*;
import static org.junit.Assert.*;

import android.graphics.Paint;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.view.DisplayCutout;

import org.junit.Test;

import java.util.Locale;

public class CameraClockGeometryTest {
    private CameraClockGeometry fit(int screen, int left, int right, int top, int bar) {
        DisplayMetrics dm = new DisplayMetrics();
        dm.setToDefaults();
        dm.densityDpi = 160;
        dm.scaledDensity = dm.density = 1;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(14);
        DisplayCutout cutout = new DisplayCutout.Builder()
                .setBoundingRectTop(new Rect(left, top, right, bar)).build();
        return measure(cutout, screen, bar, dm, paint, Locale.US);
    }

    @Test public void centeredHole() {
        CameraClockGeometry hole = fit(360, 170, 190, 20, 42);
        assertEquals(ABOVE, hole.resolve(ABOVE));
        assertEquals(SPLIT, hole.resolve(SPLIT));
        assertEquals(OFF, hole.resolve(OFF));
        assertEquals(OFF, hole.resolve(99));
        assertTrue(hole.aboveReserve > 20);
        assertTrue(hole.gap >= 14);
        assertTrue(hole.reserve > 2 * hole.gap);
    }

    @Test public void curveAdaptsToNarrowCutouts() {
        assertEquals(CURVE, fit(412, 190, 222, 17, 49).resolve(CURVE));
        assertEquals(OFF, fit(412, 150, 262, 17, 49).resolve(CURVE));
        CameraClockGeometry drop = fit(412, 190, 222, 0, 32);
        assertEquals(CURVE, drop.resolve(CURVE));
        assertTrue(drop.curveSides);
        assertFalse(fit(412, 190, 222, 17, 49).curveSides);
        assertEquals(OFF, fit(412, 148, 264, 0, 48).resolve(CURVE));
        assertEquals(OFF, fit(412, 190, 222, 5, 37).resolve(CURVE));
        assertEquals(OFF, fit(412, 180, 232, 18, 70).resolve(CURVE));
    }

    @Test public void smallClearanceFallsBackToSplit() {
        assertEquals(SPLIT, fit(360, 170, 190, 2, 26).resolve(ABOVE));
    }

    @Test public void centeredTeardropAndNotches() {
        // Widths from RR's narrow, tall and wide cutout emulation overlays in dp.
        for (int half : new int[] { 12, 24, 48, 72 }) {
            CameraClockGeometry shape = fit(412, 206 - half, 206 + half, 0, 48);
            assertFalse(shape.above);
            assertEquals(SPLIT, shape.resolve(SPLIT));
            assertEquals(SPLIT, shape.resolve(ABOVE));
            assertTrue(shape.gap >= half + 4);
        }
    }

    @Test public void rejectSideCamerasAndMissingCutout() {
        // DisplayCutoutEmulationHoleLeft/Right rectangular approximations.
        assertNull(fit(1080, 0, 236, 0, 136));
        assertNull(fit(1080, 844, 1080, 0, 136));
        assertNull(fit(360, 158, 190, 0, 32));
        assertNull(measure(null, 360, 32, null, null, Locale.US));
    }

    @Test public void respectSideAndVerticalBudgets() {
        assertEquals(OFF, fit(320, 60, 260, 0, 32).resolve(SPLIT));
        assertEquals(OFF, fit(360, 168, 192, 0, 5).resolve(SPLIT));
        assertEquals(SPLIT, fit(361, 168, 192, 0, 32).resolve(SPLIT));
    }
}
