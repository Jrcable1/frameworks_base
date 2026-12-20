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

import java.util.ArrayList;
import java.util.List;

/** Validates the bounded SmartBar settings and builds a native navigation layout. */
final class SmartBarLayout {
    static final String ENABLED = "rr_smartbar_enabled";
    static final String START_ACTION = "rr_smartbar_start_action";
    static final String END_ACTION = "rr_smartbar_end_action";
    static final String DEFAULT_START = "screenshot";
    static final String DEFAULT_END = "notifications";
    static final String START_PREFIX = "smartbar_start_";
    static final String END_PREFIX = "smartbar_end_";

    enum Action {
        NONE("none"),
        SCREENSHOT("screenshot"),
        NOTIFICATIONS("notifications"),
        QUICK_SETTINGS("quick_settings"),
        VOLUME("volume"),
        SCREEN_OFF("screen_off");

        final String value;

        Action(String value) {
            this.value = value;
        }

        // A null setting means no explicit user choice; an unknown value is invalid.
        static Action parse(String value, String defaultValue) {
            final String candidate = value == null ? defaultValue : value;
            for (Action action : values()) {
                if (action.value.equals(candidate)) {
                    return action;
                }
            }
            return null;
        }
    }

    private SmartBarLayout() {}

    static boolean isExpanded(String layout) {
        return layout != null && (layout.contains(START_PREFIX) || layout.contains(END_PREFIX));
    }

    static boolean fits(String expanded, float available, float minTouchTarget) {
        if (!isExpanded(expanded)) {
            return false;
        }
        final int slots = 3 + (expanded.contains(START_PREFIX) ? 1 : 0)
                + (expanded.contains(END_PREFIX) ? 1 : 0);
        return available >= slots * minTouchTarget;
    }

    static Action actionForButton(String button) {
        if (button.startsWith(START_PREFIX)) {
            return Action.parse(button.substring(START_PREFIX.length()), null);
        }
        if (button.startsWith(END_PREFIX)) {
            return Action.parse(button.substring(END_PREFIX.length()), null);
        }
        return null;
    }

    /**
     * Keep the device's stock order of Back/Home/Recents and reserve the stock side controls.
     * Refuse unknown overlay layouts instead of dropping a vendor-specific navigation button.
     * Only trusted tokens reach NavigationBarInflaterView, never a raw settings string.
     */
    static String build(String stock, boolean enabled, String startSetting, String endSetting) {
        if (!enabled || stock == null) {
            return stock;
        }
        final Action start = Action.parse(startSetting, DEFAULT_START);
        final Action end = Action.parse(endSetting, DEFAULT_END);
        if (start == null || end == null || (start == Action.NONE && end == Action.NONE)) {
            return stock;
        }

        final String[] groups = stock.split(";", -1);
        if (groups.length != 3) {
            return stock;
        }
        final List<String> primary = new ArrayList<>(3);
        int leftCount = 0;
        int rightCount = 0;
        for (String group : groups) {
            for (String spec : group.split(",")) {
                final int sizeStart = spec.indexOf('[');
                final String button = sizeStart == -1 ? spec : spec.substring(0, sizeStart);
                switch (button) {
                    case "left":
                        leftCount++;
                        break;
                    case "right":
                        rightCount++;
                        break;
                    case "back":
                    case "home":
                    case "recent":
                        if (primary.contains(button)) {
                            return stock;
                        }
                        primary.add(button);
                        break;
                    default:
                        return stock;
                }
            }
        }
        if (primary.size() != 3 || leftCount != 1 || rightCount != 1) {
            return stock;
        }

        // Put the entire row in the same linear layout so independently-measured center
        // and side groups can never overlap. The inflater removes its gravity spacer for
        // this layout; equal weights give each primary button its own touch region.
        final List<String> buttons = new ArrayList<>();
        buttons.add("left");
        if (start != Action.NONE) {
            buttons.add(START_PREFIX + start.value + "[1WC]");
        }
        for (String button : primary) {
            buttons.add(button + "[1WC]");
        }
        if (end != Action.NONE) {
            buttons.add(END_PREFIX + end.value + "[1WC]");
        }
        return String.join(",", buttons) + ";;right";
    }
}
