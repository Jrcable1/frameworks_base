// SPDX-License-Identifier: Apache-2.0
package com.android.server;

/** Stateless decisions shared by the subscription workers. */
final class Smart5gPolicy {
    private Smart5gPolicy() {}

    static boolean pause(boolean wifi, boolean interactive, boolean saver, int battery,
            boolean dataEnabled, int activeData, int subId) {
        return wifi || !interactive || saver || (battery >= 0 && battery < 10)
                || !dataEnabled || (activeData >= 0 && activeData != subId);
    }

    // Only reverse a change if the power mask is still exactly the one we wrote.
    static long nextMask(long current, long saved, long nr, boolean pause) {
        if (current <= 0) return current;
        if (pause) {
            long reduced = current & ~nr;
            return reduced == 0 ? current : reduced;
        }
        return saved > 0 && (saved & ~nr) == current ? saved : current;
    }
}
