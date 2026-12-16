// SPDX-License-Identifier: Apache-2.0
package com.android.server.display.color;

import android.content.res.Resources;
import android.hardware.display.ColorDisplayManager;

import com.android.internal.R;

/** Linear-light color profiles for the managed display path. */
final class ColorModePresets {
    private ColorModePresets() {}

    // Calibrations use 255 as unity for RGB, saturation, contrast and exposure.
    // Only the final parameter is an angle in degrees.
    static float[] matrixFor(int mode) {
        if (!ColorDisplayManager.isColorPreset(mode)) {
            return null;
        }
        final Resources res = Resources.getSystem();
        if (!ColorDisplayManager.supportsPixelColorPresets(res)) {
            return null;
        }
        final int[] values = res.getIntArray(R.array.config_rrPixelColorPresets);
        final int i = (mode - ColorDisplayManager.COLOR_MODE_X_REALITY) * 7;
        return profile(values[i], values[i + 1], values[i + 2], values[i + 3],
                values[i + 4], values[i + 5], values[i + 6]);
    }

    // PixelParts range, composed with the active profile instead of replacing its
    // SurfaceFlinger saturation factor. A neutral adjustment removes only this layer.
    static float[] saturationMatrix(int percent) {
        if (percent == 100) return null;
        final float s = Math.max(0, Math.min(200, percent)) / 100f;
        final float r = (1f - s) * 0.213f;
        final float g = (1f - s) * 0.715f;
        final float b = (1f - s) * 0.072f;
        // Column-major RGB transform, preserving neutral grays and the affine row.
        return new float[] {
                r + s, r, r, 0f,
                g, g + s, g, 0f,
                b, b, b + s, 0f,
                0f, 0f, 0f, 1f
        };
    }

    private static double linear(int code) {
        return Math.pow(code / 255.0, 2.2);
    }

    private static float[] profile(int red, int green, int blue, int saturation,
            int contrast, int exposure, int degrees) {
        final double angle = Math.toRadians(degrees);
        final double c = Math.cos(angle);
        final double s = Math.sin(angle);
        final double t = 1 - c;
        final double gain = linear(exposure) * contrast / 255.0;
        final double sat = saturation / 255.0;
        final float[] m = new float[16];

        // Rotate each primary about the gray axis, then scale chroma around Rec.709 luma.
        column(m, 0, gain * linear(red), sat,
                c + .213 * t - .213 * s, .213 * t + .143 * s, .213 * t - .787 * s);
        column(m, 4, gain * linear(green), sat,
                .715 * t - .715 * s, c + .715 * t + .140 * s, .715 * t + .715 * s);
        column(m, 8, gain * linear(blue), sat,
                .072 * t + .928 * s, .072 * t - .283 * s, c + .072 * t + .072 * s);
        // Contrast pivots around middle gray. The translation is achromatic.
        m[12] = m[13] = m[14] = (float) (linear(exposure) * (1 - contrast / 255.0)
                * Math.pow(0.5, 2.2));
        m[15] = 1f;

        // Bound both the primary gains and the response to white without changing hue.
        float peak = 1f;
        for (int i = 0; i < 3; i++) {
            peak = Math.max(peak, m[i] + m[i + 4] + m[i + 8] + m[i + 12]);
        }
        for (float coefficient : m) {
            peak = Math.max(peak, Math.abs(coefficient));
        }
        for (int i = 0; i < 15; i++) {
            m[i] /= peak;
        }
        return m;
    }

    private static void column(float[] m, int offset, double gain, double sat,
            double r, double g, double b) {
        final double gray = (1 - sat) * (.2126 * r + .7152 * g + .0722 * b);
        m[offset] = (float) (gain * (gray + sat * r));
        m[offset + 1] = (float) (gain * (gray + sat * g));
        m[offset + 2] = (float) (gain * (gray + sat * b));
    }
}
