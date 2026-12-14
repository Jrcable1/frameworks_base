// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy;

/** Bend a text strip over the lens and smoothly level out the two ends for dates. */
final class CameraClockArc {
    private static final double TURN = 0.94;
    static final int COLUMNS = 96;
    final float[] vertices = new float[4 * (COLUMNS + 1)];

    void fit(float width, float height, float centerY, float clearance) {
        double radius = centerY - clearance / 2;
        double shoulderX = radius * Math.sin(TURN);
        double shoulderY = radius * (1 - Math.cos(TURN));
        for (int i = 0; i <= COLUMNS; i++) {
            double s = width * ((double) i / COLUMNS - 0.5);
            double distance = Math.abs(s);
            double angle = Math.max(0, TURN - Math.abs(distance / radius - TURN));
            double sin = Math.sin(angle);
            double cos = Math.cos(angle);
            boolean rising = distance <= radius * TURN;
            double x = rising ? radius * sin : 2 * shoulderX - radius * sin
                    + Math.max(0, distance - 2 * radius * TURN);
            double y = clearance / 2 + (rising ? radius * (1 - cos)
                    : 2 * shoulderY - radius * (1 - cos));
            for (int row = 0; row < 2; row++) {
                double offset = (row - 0.5) * height;
                int index = 2 * (row * (COLUMNS + 1) + i);
                vertices[index] = (float) Math.copySign(x - offset * sin, s);
                vertices[index + 1] = (float) (y + offset * cos);
            }
        }
    }

    /** Leave the center transparent. The inner ends dip along the teardrop shoulders. */
    void fitShoulders(float width, float height, float bar, float gap) {
        float bend = Math.min((bar - height) * 0.42f, height * 0.35f);
        for (int i = 0; i <= COLUMNS; i++) {
            float x = width * ((float) i / COLUMNS - 0.5f);
            float t = Math.max(0, Math.abs(x) - gap) / Math.max(1f, height * 1.5f);
            float y = bar / 2 + bend * (2f / (1 + t * t * 4) - 1);
            for (int row = 0; row < 2; row++) {
                int index = 2 * (row * (COLUMNS + 1) + i);
                vertices[index] = x;
                vertices[index + 1] = y + (row - 0.5f) * height;
            }
        }
    }
}
