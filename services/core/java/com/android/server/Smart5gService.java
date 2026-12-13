// SPDX-License-Identifier: Apache-2.0
package com.android.server;

import static android.telephony.TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_POWER;
import static android.telephony.TelephonyManager.NETWORK_TYPE_BITMASK_LTE;
import static android.telephony.TelephonyManager.NETWORK_TYPE_BITMASK_NR;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.PowerManager;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.util.Slog;

import com.android.internal.os.BackgroundThread;

import java.util.Arrays;

/** Temporarily restrict NR without changing the user or carrier network preference. */
public final class Smart5gService extends SystemService {
    private static final String TAG = "Smart5gService";
    private static final String ENABLED = "rr_smart_5g_";
    private static final String SAVED = "rr_smart_5g_saved_mask_";
    private final Handler mHandler = BackgroundThread.getHandler();
    private final ContentResolver mResolver;
    private final Runnable mUpdate = this::update;
    private int[] mIds = new int[0];
    private SubscriptionManager mSubscriptions;
    private TelephonyManager mPhone;
    private ConnectivityManager mConnectivity;
    private PowerManager mPower;
    private BatteryManager mBattery;
    private boolean mWatching;
    private int mRetries;

    public Smart5gService(Context context) {
        super(context);
        mResolver = context.getContentResolver();
    }

    @Override
    public void onStart() {}

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_BOOT_COMPLETED) mHandler.post(this::start);
    }

    private void start() {
        try {
            Context context = getContext();
            mSubscriptions = context.getSystemService(SubscriptionManager.class);
            mPhone = context.getSystemService(TelephonyManager.class);
            mConnectivity = context.getSystemService(ConnectivityManager.class);
            mPower = context.getSystemService(PowerManager.class);
            mBattery = context.getSystemService(BatteryManager.class);
            if (mSubscriptions == null || mPhone == null || mConnectivity == null
                    || mPower == null || mBattery == null) return;
            mSubscriptions.addOnSubscriptionsChangedListener(mHandler::post,
                    new SubscriptionManager.OnSubscriptionsChangedListener() {
                        @Override
                        public void onSubscriptionsChanged() {
                            schedule();
                        }
                    });
            schedule();
        } catch (RuntimeException e) {
            Slog.w(TAG, "Smart 5G unavailable", e);
        }
    }

    private void schedule() {
        mRetries = 0;
        mHandler.removeCallbacks(mUpdate);
        mHandler.postDelayed(mUpdate, 1000);
    }

    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
            schedule();
        }
    };

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            schedule();
        }
    };

    private final ConnectivityManager.NetworkCallback mNetwork =
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    schedule();
                }

                @Override
                public void onLost(Network network) {
                    schedule();
                }
            };

    private final DataCallback mDataCallback = new DataCallback();

    private final class DataCallback extends TelephonyCallback
            implements TelephonyCallback.ActiveDataSubscriptionIdListener {
        @Override
        public void onActiveDataSubscriptionIdChanged(int subId) {
            schedule();
        }
    }

    private void watch(boolean active) {
        if (active == mWatching) return;
        Context context = getContext();
        if (active) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_BATTERY_CHANGED);
            filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            filter.addAction(TelephonyManager.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED);
            filter.addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
            context.registerReceiver(mReceiver, filter, null, mHandler, Context.RECEIVER_NOT_EXPORTED);
            try {
                mPhone.registerTelephonyCallback(mHandler::post, mDataCallback);
                mConnectivity.registerDefaultNetworkCallback(mNetwork, mHandler);
            } catch (RuntimeException e) {
                context.unregisterReceiver(mReceiver);
                mPhone.unregisterTelephonyCallback(mDataCallback);
                throw e;
            }
        } else {
            context.unregisterReceiver(mReceiver);
            mConnectivity.unregisterNetworkCallback(mNetwork);
            mPhone.unregisterTelephonyCallback(mDataCallback);
        }
        mWatching = active;
    }

    private void update() {
        try {
            int[] ids = mSubscriptions.getActiveSubscriptionIdList();
            if (!Arrays.equals(ids, mIds)) {
                mResolver.unregisterContentObserver(mObserver);
                for (int id : ids) {
                    observe(ENABLED + id);
                    observe(Settings.Global.MOBILE_DATA + id);
                }
                if (ids.length > 0) observe(Settings.Global.MOBILE_DATA);
                mIds = ids;
            }
            boolean active = false;
            for (int id : ids) {
                active |= enabled(id) || saved(id) > 0;
            }
            watch(active);
            if (!active) return;
            for (int id : ids) {
                if (mPhone.createForSubscriptionId(id).getCallStateForSubscription()
                        != TelephonyManager.CALL_STATE_IDLE) return;
            }
            NetworkCapabilities caps = mConnectivity.getNetworkCapabilities(
                    mConnectivity.getActiveNetwork());
            boolean wifi = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            int data = SubscriptionManager.getActiveDataSubscriptionId();
            if (!SubscriptionManager.isValidSubscriptionId(data)) {
                data = SubscriptionManager.getDefaultDataSubscriptionId();
            }
            int battery = mBattery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            for (int id : ids) {
                try {
                    apply(id, wifi, data, battery);
                } catch (RuntimeException e) {
                    retry(e);
                }
            }
        } catch (RuntimeException e) {
            retry(e);
        }
    }

    private void retry(RuntimeException e) {
        if (mHandler.hasCallbacks(mUpdate)) return;
        if (mRetries++ < 3) {
            mHandler.postDelayed(mUpdate, 5000);
        } else {
            Slog.w(TAG, "Unable to update radio policy", e);
        }
    }

    private void observe(String key) {
        mResolver.registerContentObserver(Settings.Global.getUriFor(key), false, mObserver);
    }

    private boolean enabled(int id) {
        return Settings.Global.getInt(mResolver, ENABLED + id, 0) == 1;
    }

    private long saved(int id) {
        return Settings.Global.getLong(mResolver, SAVED + id, 0);
    }

    private void apply(int id, boolean wifi, int data, int battery) {
        boolean enabled = enabled(id);
        long saved = saved(id);
        if (!enabled && saved == 0) return;
        TelephonyManager tm = mPhone.createForSubscriptionId(id);
        if (!tm.isRadioInterfaceCapabilitySupported(
                TelephonyManager.CAPABILITY_USES_ALLOWED_NETWORK_TYPES_BITMASK)) return;
        long current = tm.getAllowedNetworkTypesForReason(ALLOWED_NETWORK_TYPES_REASON_POWER);
        if (current <= 0) return;
        boolean pause = enabled && Smart5gPolicy.pause(wifi, mPower.isInteractive(),
                mPower.isPowerSaveMode(), battery, tm.isDataEnabled(), data, id);
        long next = Smart5gPolicy.nextMask(current, saved, NETWORK_TYPE_BITMASK_NR, pause);
        if (current != next) {
            if (pause) {
                // Never remove the only usable radio technology for this subscription.
                long user = tm.getAllowedNetworkTypesForReason(
                        TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER);
                long carrier = tm.getAllowedNetworkTypesForReason(
                        TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER);
                if (user <= 0 || carrier <= 0 || (user & carrier & next
                        & tm.getSupportedRadioAccessFamily() & NETWORK_TYPE_BITMASK_LTE) == 0) {
                    return;
                }
                if (!Settings.Global.putLong(mResolver, SAVED + id, current)) return;
            }
            tm.setAllowedNetworkTypesForReason(ALLOWED_NETWORK_TYPES_REASON_POWER, next);
            if (tm.getAllowedNetworkTypesForReason(ALLOWED_NETWORK_TYPES_REASON_POWER) != next) {
                throw new IllegalStateException("Power mask did not change");
            }
        }
        if (saved > 0 && !pause) {
            Settings.Global.putLong(mResolver, SAVED + id, 0);
            if (!enabled) schedule();
        }
    }
}
