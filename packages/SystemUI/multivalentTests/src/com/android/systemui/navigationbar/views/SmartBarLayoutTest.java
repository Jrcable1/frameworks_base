/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.navigationbar.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import org.junit.Test;
import org.junit.runner.RunWith;

/** atest SmartBarLayoutTest */
@RunWith(AndroidJUnit4.class)
@SmallTest
public class SmartBarLayoutTest {
    private static final String STOCK = "left[.5W],back[1WC];home;recent[1WC],right[.5W]";

    @Test
    public void disabledAlwaysUsesStock() {
        assertEquals(STOCK, SmartBarLayout.build(STOCK, false, "screen_off", "notifications"));
    }

    @Test
    public void unsetActionsUseDefaults() {
        assertEquals("left,smartbar_start_screenshot[1WC],back[1WC],home[1WC],"
                + "recent[1WC],smartbar_end_notifications[1WC];;right",
                SmartBarLayout.build(STOCK, true, null, null));
    }

    @Test
    public void noneRemovesSlotAndBothNoneRestoresStock() {
        assertEquals("left,back[1WC],home[1WC],recent[1WC],smartbar_end_volume[1WC];;right",
                SmartBarLayout.build(STOCK, true, "none", "volume"));
        assertEquals(STOCK, SmartBarLayout.build(STOCK, true, "none", "none"));
    }

    @Test
    public void existingOrderPreserved() {
        assertEquals("left,smartbar_start_notifications[1WC],recent[1WC],home[1WC],"
                + "back[1WC];;right",
                SmartBarLayout.build("left,recent;home;back,right", true,
                        "notifications", "none"));
    }

    @Test
    public void invalidOrUnsupportedInputFallsBack() {
        assertEquals(STOCK, SmartBarLayout.build(STOCK, true, "back[999W]", "volume"));
        final String unsupported = "left,back;home;recent,contextual";
        assertEquals(unsupported, SmartBarLayout.build(unsupported, true, null, null));
        final String duplicate = "left,back;home;back,right";
        assertEquals(duplicate, SmartBarLayout.build(duplicate, true, null, null));
    }

    @Test
    public void layoutRequiresMinimumTouchTargets() {
        final String five = SmartBarLayout.build(STOCK, true, null, null);
        final String four = SmartBarLayout.build(STOCK, true, "none", "volume");
        assertFalse(SmartBarLayout.fits(five, 239, 48));
        assertTrue(SmartBarLayout.fits(five, 240, 48));
        assertFalse(SmartBarLayout.fits(four, 191, 48));
        assertTrue(SmartBarLayout.fits(four, 192, 48));
    }

    @Test
    public void tokensAreBounded() {
        assertTrue(SmartBarLayout.isExpanded(SmartBarLayout.build(STOCK, true, null, null)));
        assertFalse(SmartBarLayout.isExpanded(STOCK));
        assertEquals(SmartBarLayout.Action.SCREENSHOT,
                SmartBarLayout.actionForButton("smartbar_start_screenshot"));
        assertNull(SmartBarLayout.actionForButton("smartbar_end_unknown"));
    }
}
