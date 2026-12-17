// SPDX-License-Identifier: Apache-2.0
package com.android.server.display;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings.Secure;
import android.util.Slog;

import com.android.internal.util.RrPixelDevice;

import java.util.function.DoubleSupplier;

/** Cache the foreground user's controls outside the sensor callback. */
final class PixelAutoHbmSettings extends ContentObserver {
    private static final String ENABLE = "rr_pixel_auto_hbm";
    private static final String LUX = "rr_pixel_hbm_lux";
    private static final String START = "rr_pixel_hbm_start";
    private static final String STOP = "rr_pixel_hbm_stop";
    private final Context mContext;
    private final Handler mHandler;
    private final Runnable mChanged;
    private static final String QUERY = "org.resurrectedremix.pixel.action.QUERY_HBM_LUX";
    private final DoubleSupplier mEffectiveLux;
    private String mDisplayId;
    private boolean mQueryRegistered;
    private boolean mWatching;
    final PixelAutoHbmPolicy policy = new PixelAutoHbmPolicy();

    PixelAutoHbmSettings(Context context, Handler handler, Runnable changed,
            DoubleSupplier effectiveLux) {
        super(handler);
        mContext = context;
        mHandler = handler;
        mChanged = changed;
        mEffectiveLux = effectiveLux;
    }

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            onChange(false);
        }
    };

    // Runs on the display handler. Do not reload settings or restart a dwell timer here.
    private final BroadcastReceiver mQuery = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!mQueryRegistered || !isOrderedBroadcast() || !QUERY.equals(intent.getAction())
                    || !mDisplayId.equals(intent.getStringExtra("display"))) return;
            Bundle result = new Bundle();
            result.putFloat("lux", (float) mEffectiveLux.getAsDouble());
            setResultExtras(result);
        }
    };

    void start(String id) {
        if (!id.startsWith("local:") || !RrPixelDevice.isPixel()) return;
        try {
            PackageManager pm = mContext.getPackageManager();
            if (!pm.hasSystemFeature("org.resurrectedremix.feature.PIXEL_AUTO_HBM")
                    || !pm.hasSystemFeature(PackageManager.FEATURE_SENSOR_LIGHT)) return;
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_SWITCHED);
            filter.addAction(Intent.ACTION_BOOT_COMPLETED);
            filter.addAction(UserManager.ACTION_USER_RESTRICTIONS_CHANGED);
            mContext.registerReceiverAsUser(mReceiver, UserHandle.ALL, filter, null, mHandler,
                    Context.RECEIVER_NOT_EXPORTED);
            mWatching = true;
            for (String key : new String[]{ENABLE, LUX, START, STOP}) {
                mContext.getContentResolver().registerContentObserver(
                        Secure.getUriFor(key), false, this, UserHandle.USER_ALL);
            }
            read();
            mDisplayId = id;
            try {
                mContext.registerReceiverAsUser(mQuery, UserHandle.ALL, new IntentFilter(QUERY),
                        android.Manifest.permission.DEVICE_POWER, mHandler,
                        Context.RECEIVER_NOT_EXPORTED);
                mQueryRegistered = true;
            } catch (RuntimeException e) {
                Slog.w("PixelAutoHbm", "Effective lux readout unavailable", e);
            }
        } catch (RuntimeException e) {
            Slog.w("PixelAutoHbm", "Using default sunlight policy", e);
            stop();
        }
    }

    void stop() {
        policy.configure(false, 20000, 0, 1);
        if (!mWatching) return;
        if (mQueryRegistered) {
            mQueryRegistered = false;
            mContext.unregisterReceiver(mQuery);
        }
        mWatching = false;
        mContext.getContentResolver().unregisterContentObserver(this);
        mContext.unregisterReceiver(mReceiver);
    }

    private int value(String key, int fallback, int user) {
        return Secure.getIntForUser(mContext.getContentResolver(), key, fallback, user);
    }

    private void read() {
        try {
            int user = android.app.ActivityManager.getCurrentUser();
            boolean on = value(ENABLE, 0, user) == 1
                    && !mContext.getSystemService(UserManager.class).hasUserRestrictionForUser(
                            UserManager.DISALLOW_CONFIG_BRIGHTNESS, UserHandle.of(user));
            policy.configure(on, value(LUX, 20000, user), value(START, 0, user),
                    value(STOP, 1, user));
        } catch (RuntimeException e) {
            policy.configure(false, 20000, 0, 1);
            Slog.w("PixelAutoHbm", "Cannot read sunlight controls", e);
        }
    }

    @Override public void onChange(boolean selfChange) {
        if (!mWatching) return;
        read();
        mChanged.run();
    }
}
