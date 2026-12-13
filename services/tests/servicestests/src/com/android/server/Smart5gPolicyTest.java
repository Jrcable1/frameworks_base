// SPDX-License-Identifier: Apache-2.0
package com.android.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class Smart5gPolicyTest {
    private static final long NR = 1L << 19;
    private static final long LTE = 1L << 12;

    @Test
    public void conditionsAreIndependent() {
        assertFalse(Smart5gPolicy.pause(false, true, false, 10, true, 1, 1));
        assertFalse(Smart5gPolicy.pause(false, true, false, -1, true, -1, 1));
        assertTrue(Smart5gPolicy.pause(true, true, false, 70, true, 1, 1));
        assertTrue(Smart5gPolicy.pause(false, false, false, 70, true, 1, 1));
        assertTrue(Smart5gPolicy.pause(false, true, true, 70, true, 1, 1));
        assertTrue(Smart5gPolicy.pause(false, true, false, 9, true, 1, 1));
        assertTrue(Smart5gPolicy.pause(false, true, false, 70, false, 1, 1));
        assertTrue(Smart5gPolicy.pause(false, true, false, 70, true, 2, 1));
    }

    @Test
    public void restoreOnlyOurOwnRestriction() {
        long original = NR | LTE | 1;
        long reduced = Smart5gPolicy.nextMask(original, 0, NR, true);
        assertEquals(LTE | 1, reduced);
        assertEquals(original, Smart5gPolicy.nextMask(reduced, original, NR, false));
        assertEquals(reduced, Smart5gPolicy.nextMask(reduced, 0, NR, false));
        assertEquals(LTE, Smart5gPolicy.nextMask(LTE, original, NR, false));
        assertEquals(NR, Smart5gPolicy.nextMask(NR, 0, NR, true));
    }
}
