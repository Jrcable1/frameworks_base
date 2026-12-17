/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.server.wm;

import android.app.GameManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.HandlerExecutor;
import android.os.PowerManager;
import android.os.PowerManagerInternal;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;

import com.android.internal.util.RrPixelDevice;
import com.android.server.LocalServices;

class GameProfileController {
    private static final String TAG = "GameProfileController";
    private static final String KEY_PROFILE_DEFAULT = "rr_game_profile_default";
    private static final String KEY_OVERDRIVE_LIST = "rr_game_overdrive_list";
    private static final String KEY_OVERDRIVE_SUPPORTED = "rr_game_overdrive_supported";
    private static final String KEY_THROTTLED = "rr_game_profile_throttled";
    private static final String PROP_PROFILE = "sys.rr.game_profile";

    private static final int PROFILE_NONE = -1;
    private static final int PROFILE_ECO = 0;
    private static final int PROFILE_BALANCE = 1;
    private static final int PROFILE_RISE = 2;
    private static final int PROFILE_OVERDRIVE = 3;
    private static final String[] PROFILE_NAMES = {"eco", "balance", "rise", "overdrive"};

    private final Context mContext;
    private final GameListManager mGameListManager;
    private final Handler mHandler;
    private final PowerManager.OnThermalStatusChangedListener mThermalListener =
            this::onThermalStatusChanged;

    private volatile boolean mOverdriveSupported;
    private String mGame;
    private int mApplied = PROFILE_NONE;
    private boolean mGuarding;
    private static final String PROVIDER = "rr_pixel_game_thermal_provider";
    private boolean mUsingPixel;
    private static final String PIXEL_MODE = "rr_pixel_game_thermal_mode";
    private boolean mPixelThermals;
    private int mSeverity;
    private boolean mThrottled;

    GameProfileController(Context context, GameListManager gameListManager, Handler handler) {
        mContext = context;
        mGameListManager = gameListManager;
        mHandler = handler;
    }

    void init() {
        setProperty(PROP_PROFILE, "none");
        try {
            final ContentResolver resolver = mContext.getContentResolver();
            mOverdriveSupported = mContext.getResources().getBoolean(
                    com.android.internal.R.bool.config_gameOverdriveSupported);
            Settings.Global.putInt(resolver, KEY_OVERDRIVE_SUPPORTED, mOverdriveSupported ? 1 : 0);
            if (Settings.Global.getInt(resolver, KEY_THROTTLED, 0) != 0) {
                Settings.Global.putInt(resolver, KEY_THROTTLED, 0);
                setSustainedPerformance(false);
            }
            final ContentObserver observer = new ContentObserver(mHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    refresh();
                }
            };
            mPixelThermals = RrPixelDevice.isPixel() && mContext.getPackageManager()
                    .hasSystemFeature("org.resurrectedremix.feature.PIXEL_THERMALS");
            if (mPixelThermals) {
                resolver.registerContentObserver(Settings.Secure.getUriFor(PROVIDER),
                        false, observer, UserHandle.USER_ALL);
                resolver.registerContentObserver(Settings.Secure.getUriFor(PIXEL_MODE),
                        false, observer, UserHandle.USER_ALL);
            }
            resolver.registerContentObserver(Settings.System.getUriFor(KEY_PROFILE_DEFAULT),
                    false, observer, UserHandle.USER_ALL);
            resolver.registerContentObserver(Settings.System.getUriFor(KEY_OVERDRIVE_LIST),
                    false, observer, UserHandle.USER_ALL);
        } catch (Throwable t) {
            Slog.e(TAG, "Failed to initialize", t);
        }
    }

    void start(String packageName) {
        mGame = packageName;
        update();
    }

    void stop() {
        if (mGame == null) {
            return;
        }
        mGame = null;
        update();
    }

    void refresh() {
        if (mGame != null) {
            update();
        }
    }

    private void update() {
        boolean pixel = mGame != null && mPixelThermals
                && Settings.Secure.getIntForUser(mContext.getContentResolver(), PROVIDER,
                        0, UserHandle.USER_CURRENT) == 1;
        int profile = mGame == null ? PROFILE_NONE : resolve(mGame, pixel);
        setGuarding(profile == PROFILE_OVERDRIVE || (pixel && profile > PROFILE_ECO));
        boolean throttled = profile == PROFILE_OVERDRIVE
                && mSeverity >= PowerManager.THERMAL_STATUS_MODERATE;
        int target = effectiveProfile(profile, pixel, mSeverity, mGuarding);
        if (pixel || mUsingPixel) {
            var service = LocalServices.getService(com.android.server.app.GameManagerService.class);
            if (service != null) {
                int mode = target == PROFILE_ECO ? GameManager.GAME_MODE_BATTERY
                        : target >= PROFILE_RISE ? GameManager.GAME_MODE_PERFORMANCE
                        : GameManager.GAME_MODE_STANDARD;
                service.setPixelGameSession(pixel ? mGame : null,
                        android.app.ActivityManager.getCurrentUser(), mode);
            }
        }
        mUsingPixel = pixel;
        apply(target);
        setThrottled(throttled);
    }

    static int effectiveProfile(int requested, boolean pixel, int severity, boolean monitoring) {
        if (!pixel) {
            return requested == PROFILE_OVERDRIVE
                    && (!monitoring || severity >= PowerManager.THERMAL_STATUS_MODERATE)
                    ? PROFILE_RISE : requested;
        }
        if (requested <= PROFILE_ECO) return requested;
        if (!monitoring || severity < 0) return PROFILE_BALANCE;
        if (requested == PROFILE_BALANCE) {
            return severity >= PowerManager.THERMAL_STATUS_LIGHT ? PROFILE_ECO : PROFILE_BALANCE;
        }
        if (severity >= PowerManager.THERMAL_STATUS_SEVERE) return PROFILE_ECO;
        if (severity >= PowerManager.THERMAL_STATUS_MODERATE) return PROFILE_BALANCE;
        return requested;
    }

    static int pixelDefault(int choice) {
        return choice == 3 ? PROFILE_ECO : choice == 2 ? PROFILE_BALANCE : PROFILE_RISE;
    }

    private int resolve(String packageName, boolean pixel) {
        int profile = PROFILE_BALANCE;
        try {
            switch (mGameListManager.getGameMode(packageName)) {
                case GameManager.GAME_MODE_BATTERY:
                    profile = PROFILE_ECO;
                    break;
                case GameManager.GAME_MODE_STANDARD:
                    break;
                case GameManager.GAME_MODE_PERFORMANCE:
                    profile = isOverdriveGame(packageName) ? PROFILE_OVERDRIVE : PROFILE_RISE;
                    break;
                default:
                    profile = pixel ? pixelDefault(Settings.Secure.getIntForUser(
                            mContext.getContentResolver(), PIXEL_MODE, 1, UserHandle.USER_CURRENT))
                            : getDefaultProfile();
                    break;
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to read the profile of " + packageName, e);
        }
        return profile == PROFILE_OVERDRIVE && !mOverdriveSupported ? PROFILE_RISE : profile;
    }

    private int getDefaultProfile() {
        final int profile = Settings.System.getIntForUser(mContext.getContentResolver(),
                KEY_PROFILE_DEFAULT, PROFILE_BALANCE, UserHandle.USER_CURRENT);
        return profile >= PROFILE_ECO && profile <= PROFILE_OVERDRIVE ? profile : PROFILE_BALANCE;
    }

    private boolean isOverdriveGame(String packageName) {
        final String raw = Settings.System.getStringForUser(mContext.getContentResolver(),
                KEY_OVERDRIVE_LIST, UserHandle.USER_CURRENT);
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        for (String entry : raw.split(";")) {
            if (packageName.equals(entry.trim())) {
                return true;
            }
        }
        return false;
    }

    private void setGuarding(boolean guarding) {
        if (guarding == mGuarding) {
            return;
        }
        final PowerManager powerManager = mContext.getSystemService(PowerManager.class);
        if (powerManager == null) {
            return;
        }
        try {
            if (guarding) {
                mSeverity = powerManager.getCurrentThermalStatus();
                powerManager.addThermalStatusListener(new HandlerExecutor(mHandler),
                        mThermalListener);
            } else {
                mSeverity = PowerManager.THERMAL_STATUS_NONE;
                powerManager.removeThermalStatusListener(mThermalListener);
            }
            mGuarding = guarding;
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to " + (guarding ? "add" : "remove") + " the thermal listener", e);
        }
    }

    private void onThermalStatusChanged(int status) {
        if (!mGuarding || status == mSeverity) {
            return;
        }
        mSeverity = status;
        update();
    }

    private void setThrottled(boolean throttled) {
        if (throttled == mThrottled) {
            return;
        }
        mThrottled = throttled;
        final WindowManagerInternal wm = LocalServices.getService(WindowManagerInternal.class);
        if (wm != null) {
            wm.setGameSustainedPerformance(throttled);
        }
        try {
            Settings.Global.putInt(mContext.getContentResolver(), KEY_THROTTLED,
                    throttled ? 1 : 0);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to publish the thermal step", e);
        }
    }

    private void setSustainedPerformance(boolean enabled) {
        final PowerManagerInternal power = LocalServices.getService(PowerManagerInternal.class);
        if (power != null) {
            power.setPowerMode(PowerManagerInternal.MODE_SUSTAINED_PERFORMANCE, enabled);
        }
    }

    private void apply(int profile) {
        if (profile == mApplied) {
            return;
        }
        mApplied = profile;
        setProperty(PROP_PROFILE, profile == PROFILE_NONE ? "none" : PROFILE_NAMES[profile]);
    }

    private void setProperty(String name, String value) {
        try {
            SystemProperties.set(name, value);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Failed to set " + name, e);
        }
    }
}
