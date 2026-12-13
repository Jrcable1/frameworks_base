// SPDX-License-Identifier: Apache-2.0
package com.android.internal.util;

import android.os.Build;

/**
 * Runtime device checks for RR Pixel Essentials. Keep in sync with pixel-gate.mk,
 * Android.mk and clear-calling.mk. Callers must also check the feature opt-in.
 * @hide
 */
public final class RrPixelDevice {
    private RrPixelDevice() {}

    public static boolean isPixel() {
        if (!"Google".equalsIgnoreCase(Build.MANUFACTURER) || Build.DEVICE == null) {
            return false;
        }
        return switch (Build.DEVICE) {
            case "sailfish", "marlin", "walleye", "taimen" -> true;
            case "blueline", "crosshatch", "sargo", "bonito" -> true;
            case "flame", "coral", "sunfish", "bramble", "redfin" -> true;
            case "oriole", "raven", "bluejay" -> true;
            case "panther", "cheetah", "lynx", "felix", "tangorpro" -> true;
            case "shiba", "husky", "akita", "tokay", "caiman", "komodo", "comet", "tegu" -> true;
            case "frankel", "blazer", "mustang", "rango", "stallion" -> true;
            case "cubs", "grizzly", "kodiak", "yogi" -> true;
            default -> false;
        };
    }

    public static boolean isPhone() {
        return isPixel() && !"tangorpro".equals(Build.DEVICE);
    }

    public static boolean supportsClearCalling() {
        return isPhone() && switch (Build.DEVICE) {
            case "panther", "cheetah", "lynx", "felix" -> true;
            case "shiba", "husky", "akita", "tokay", "caiman", "komodo", "comet", "tegu" -> true;
            case "frankel", "blazer", "mustang", "rango", "stallion" -> true;
            case "cubs", "grizzly", "kodiak", "yogi" -> true;
            default -> false;
        };
    }

    public static boolean supportsSmart5g() {
        return supportsClearCalling() || (isPhone() && switch (Build.DEVICE) {
            case "bramble", "redfin", "oriole", "raven", "bluejay" -> true;
            default -> false;
        });
    }

    public static boolean allowsBatteryShare() {
        return isPhone() && switch (Build.DEVICE) {
            case "frankel", "blazer", "mustang", "rango", "stallion",
                    "cubs", "grizzly", "kodiak", "yogi" -> false;
            default -> true;
        };
    }
}
