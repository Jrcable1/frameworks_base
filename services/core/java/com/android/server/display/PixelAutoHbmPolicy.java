/*
 * Copyright (C) 2023-2024 The Evolution X Project
 * SPDX-License-Identifier: Apache-2.0
 * Adapted from PixelParts AutoHbmService (Hikari no Tenshi and maxwen).
 * RR retains control of the panel, thermal limits and HBM time budget.
 */
package com.android.server.display;

/** Display-handler-only sunlight threshold and dwell timer. */
final class PixelAutoHbmPolicy {
    boolean enabled;
    int threshold;
    int startMs;
    int stopMs;
    long deadline = -1;

    void configure(boolean on, int lux, int start, int stop) {
        enabled = on;
        threshold = Math.max(2000, Math.min(60000, lux));
        startMs = 1000 * Math.max(0, Math.min(10, start));
        stopMs = 1000 * Math.max(0, Math.min(10, stop));
        cancel();
    }

    void cancel() {
        deadline = -1;
    }

    boolean evaluate(long now, float lux, float minimum, boolean active) {
        if (!enabled || !Float.isFinite(lux) || !(lux >= minimum)) {
            cancel();
            return !enabled && lux >= minimum;
        }
        boolean target = lux > threshold;
        if (target == active) {
            cancel();
            return active;
        }
        if (deadline < 0) deadline = now + (target ? startMs : stopMs);
        if (now < deadline) return active;
        cancel();
        return target;
    }
}
