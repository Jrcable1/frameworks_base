// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.power;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import com.android.internal.os.BackgroundThread;
import com.android.internal.util.RrPixelDevice;
import com.android.systemui.res.R;

import java.util.concurrent.CopyOnWriteArraySet;

import vendor.lineage.powershare.IPowerShare;

/** Owns reverse charging even when the PowerShare tile is not in the user's layout. */
public final class PixelBatteryShare {
    private static final String TAG = "PixelBatteryShare";
    private static final String FEATURE = "org.resurrectedremix.feature.PIXEL_BATTERY_SHARE";
    private static final String REQUEST = "org.resurrectedremix.action.BATTERY_SHARE_REQUEST";
    private static final String STATE = "org.resurrectedremix.action.BATTERY_SHARE_STATE";
    private static final String LIMIT = "rr_battery_share_cutoff";
    private static final String CHANNEL = "powershare";
    private static final int NOTIFICATION_ID = 273298;
    private static PixelBatteryShare sInstance;

    private final Context mContext;
    private final Handler mWorker = BackgroundThread.getHandler();
    private final CopyOnWriteArraySet<Runnable> mListeners = new CopyOnWriteArraySet<>();
    private final NotificationManager mNotifications;
    private final Notification mNotification;
    private final Runnable mCheck = () -> update(null);
    private volatile boolean mBlocked = true;
    private boolean mAvailable;
    private boolean mEnabled;
    private boolean mFirst = true;
    private boolean mStopPending;
    private int mLimit;

    public static synchronized PixelBatteryShare get(Context context) {
        if (sInstance == null && RrPixelDevice.allowsBatteryShare()
                && UserHandle.myUserId() == UserHandle.USER_SYSTEM
                && context.getPackageManager().hasSystemFeature(FEATURE)) {
            sInstance = new PixelBatteryShare(context.getApplicationContext());
        }
        return sInstance;
    }

    private PixelBatteryShare(Context context) {
        mContext = context;
        mNotifications = context.getSystemService(NotificationManager.class);
        mNotifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                context.getString(R.string.quick_settings_powershare_label),
                NotificationManager.IMPORTANCE_DEFAULT));
        mNotification = new Notification.Builder(context, CHANNEL)
                .setContentTitle(context.getString(R.string.quick_settings_powershare_enabled_label))
                .setSmallIcon(R.drawable.ic_qs_powershare)
                .setOngoing(true).setOnlyAlertOnce(true).build();
        mWorker.post(this::start);
    }

    private void start() {
        mLimit = Math.max(10, Math.min(50,
                Settings.Global.getInt(mContext.getContentResolver(), LIMIT, 20)));
        // Settings is platform-signed. Only accept requests from privileged senders.
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (REQUEST.equals(intent.getAction())) update(intent);
            }
        }, new IntentFilter(REQUEST), android.Manifest.permission.STATUS_BAR, mWorker,
                Context.RECEIVER_EXPORTED);
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                update(null);
            }
        }, filter, null, mWorker, Context.RECEIVER_NOT_EXPORTED);
        update(null);
    }

    public void addListener(Runnable listener) {
        mListeners.add(listener);
        mWorker.post(mCheck);
    }

    public void removeListener(Runnable listener) {
        mListeners.remove(listener);
    }

    public boolean isBlocked() {
        return mBlocked;
    }

    public void toggle() {
        mWorker.post(() -> update(new Intent().putExtra("toggle", true)));
    }

    // Serialize the tile, Settings and battery events. Never persist or replay an enable request.
    private void update(Intent request) {
        mWorker.removeCallbacks(mCheck);
        if (request != null && request.hasExtra("limit")) {
            int limit = request.getIntExtra("limit", -1);
            if (limit >= 10 && limit <= 50
                    && Settings.Global.putInt(mContext.getContentResolver(), LIMIT, limit)) {
                mLimit = limit;
            }
        }
        boolean enabled = false;
        boolean available = false;
        boolean blocked = true;
        try {
            IPowerShare hal = IPowerShare.Stub.asInterface(
                    ServiceManager.checkService(IPowerShare.DESCRIPTOR + "/default"));
            if (hal != null) {
                enabled = hal.isEnabled();
                int level = mContext.getSystemService(BatteryManager.class)
                        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                blocked = level <= Math.max(mLimit, hal.getMinBattery()) || level > 100
                        || mContext.getSystemService(PowerManager.class).isPowerSaveMode();
                boolean target = enabled;
                if (request != null) {
                    target = request.getBooleanExtra("toggle", false)
                            ? !enabled : request.getBooleanExtra("enabled", enabled);
                }
                if (blocked || mStopPending) target = false;
                if (target != enabled) {
                    mStopPending = !target;
                    try {
                        hal.setEnabled(target);
                    } catch (RemoteException | RuntimeException e) {
                        Log.w(TAG, "Could not change PowerShare, checking actual state", e);
                    }
                    enabled = hal.isEnabled();
                }
                if (!enabled) mStopPending = false;
                available = true;
            }
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "PowerShare operation failed", e);
        }
        // The default HAL has no callbacks. Detect accessory removal and retry failed stops.
        if (enabled || mStopPending || (!available && mEnabled)) {
            mWorker.postDelayed(mCheck, 5000);
        }
        boolean changed = mFirst || available != mAvailable || blocked != mBlocked
                || (available && enabled != mEnabled);
        mFirst = false;
        mAvailable = available;
        mBlocked = blocked;
        if (available) mEnabled = enabled;
        if (changed) {
            if (mEnabled) {
                mNotifications.notify(NOTIFICATION_ID, mNotification);
            } else {
                mNotifications.cancel(NOTIFICATION_ID);
            }
            for (Runnable listener : mListeners) listener.run();
        }
        if (changed || request != null) {
            mContext.sendBroadcastAsUser(new Intent(STATE).setPackage("com.android.settings")
                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                    .putExtra("available", available).putExtra("blocked", blocked)
                    .putExtra("enabled", mEnabled).putExtra("limit", mLimit),
                    UserHandle.SYSTEM, android.Manifest.permission.STATUS_BAR);
        }
    }
}
