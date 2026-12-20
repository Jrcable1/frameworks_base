// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CameraClockArcTest {
    @Test public void punchHoleAndTeardropStayInsideBar() {
        CameraClockArc arc = new CameraClockArc();
        // Mustang at 1080 x 2404 has a lens centered near y=80.5 and a 161 px inset.
        for (int width = 32; width <= 730; width += 2) {
            for (int height = 10; height <= 35; height += 2) {
                arc.fit(width, height, 80.5f, 39);
                checkStrip(arc.vertices, 161, 80.5f, 40);
                arc.fitShoulders(width, height, 72, 37);
                checkStrip(arc.vertices, 72, 0, 0);
            }
        }
    }

    private static void checkStrip(float[] vertices, int bar, float centerY, float radius) {
        int stride = (CameraClockArc.COLUMNS + 1) * 2;
        for (int i = 0; i < vertices.length; i += 2) {
            float x = vertices[i];
            float y = vertices[i + 1];
            assertTrue(y >= 0 && y <= bar);
            if (radius > 0) assertTrue(Math.hypot(x, y - centerY) >= radius);
            if (i % stride > 0) assertTrue(x > vertices[i - 2]);
            if (i < stride) assertTrue(vertices[i + stride + 1] > y);
        }
    }
}
