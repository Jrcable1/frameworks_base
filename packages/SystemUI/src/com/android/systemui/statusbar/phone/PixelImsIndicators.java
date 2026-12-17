// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.phone;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.telephony.ims.ImsException;
import android.telephony.ims.ImsManager;
import android.telephony.ims.ImsMmTelManager;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.ImsRegistrationAttributes;
import android.telephony.ims.ImsStateCallback;
import android.telephony.ims.RegistrationManager;
import android.telephony.ims.feature.MmTelFeature.MmTelCapabilities;
import android.telephony.ims.stub.ImsRegistrationImplBase;
import android.util.Log;

import com.android.internal.util.RrPixelDevice;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.phone.ui.StatusBarIconController;

import java.util.HashMap;
import java.util.Map;

/** Process-lifetime status icons. Main-thread callbacks combine all active SIMs. */
final class PixelImsIndicators {
    private static final String LTE = "rr_pixel_show_volte";
    private static final String WIFI = "rr_pixel_show_vowifi";
    private static final String TAG = "PixelImsIndicators";
    private final Context context;
    private final StatusBarIconController icons;
    private final SubscriptionManager subscriptions;
    private final ImsManager ims;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, Line> lines = new HashMap<>();
    private boolean listening;
    private boolean showLte;
    private boolean showWifi;
    private boolean lteVisible;
    private boolean wifiVisible;

    static void start(Context context, StatusBarIconController icons) {
        if (!RrPixelDevice.isPhone() || !context.getPackageManager().hasSystemFeature(
                "org.resurrectedremix.feature.PIXEL_INDICATORS")) return;
        new PixelImsIndicators(context, icons).observe();
    }

    private PixelImsIndicators(Context context, StatusBarIconController icons) {
        this.context = context;
        this.icons = icons;
        subscriptions = context.getSystemService(SubscriptionManager.class);
        ims = context.getSystemService(ImsManager.class);
    }

    private final SubscriptionManager.OnSubscriptionsChangedListener listener =
            new SubscriptionManager.OnSubscriptionsChangedListener(Looper.getMainLooper()) {
                @Override public void onSubscriptionsChanged() { refresh(); }
            };

    private void observe() {
        if (subscriptions == null || ims == null) return;
        ContentObserver observer = new ContentObserver(main) {
            @Override public void onChange(boolean selfChange) { configure(); }
        };
        for (String key : new String[]{LTE, WIFI}) {
            context.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(key), false, observer);
        }
        configure();
    }

    private void configure() {
        showLte = Settings.Global.getInt(context.getContentResolver(), LTE, 0) == 1;
        showWifi = Settings.Global.getInt(context.getContentResolver(), WIFI, 0) == 1;
        boolean wanted = showLte || showWifi;
        if (wanted != listening) {
            try {
                if (wanted) {
                    subscriptions.addOnSubscriptionsChangedListener(context.getMainExecutor(), listener);
                } else {
                    subscriptions.removeOnSubscriptionsChangedListener(listener);
                }
                listening = wanted;
            } catch (RuntimeException e) {
                Log.w(TAG, "Subscription listener unavailable", e);
                listening = false;
            }
        }
        refresh();
    }

    private void refresh() {
        int[] ids = {};
        if (listening && (showLte || showWifi)) {
            try {
                ids = subscriptions.getActiveSubscriptionIdList();
            } catch (RuntimeException e) {
                Log.w(TAG, "Subscriptions unavailable", e);
            }
        }
        Map<Integer, Line> old = new HashMap<>(lines);
        for (int id : ids) {
            if (old.remove(id) != null) continue;
            try {
                Line line = new Line(ims.getImsMmTelManager(id));
                lines.put(id, line);
                line.manager.registerImsStateCallback(context.getMainExecutor(), line);
            } catch (ImsException | RuntimeException e) {
                lines.remove(id);
                Log.w(TAG, "IMS state unavailable", e);
            }
        }
        for (int id : old.keySet()) {
            Line line = lines.remove(id);
            line.closed = true;
            line.reset();
            try {
                line.manager.unregisterImsStateCallback(line);
            } catch (RuntimeException e) {
                Log.w(TAG, "IMS already disconnected", e);
            }
        }
        render();
    }

    private final class Line extends ImsStateCallback {
        final ImsMmTelManager manager;
        boolean closed;
        int tech = -1;
        boolean voice;
        RegistrationManager.RegistrationCallback registration;
        ImsMmTelManager.CapabilityCallback capability;

        Line(ImsMmTelManager manager) { this.manager = manager; }

        @Override public void onAvailable() {
            if (closed || registration != null) return;
            registration = new RegistrationManager.RegistrationCallback() {
                @Override public void onRegistered(ImsRegistrationAttributes attrs) {
                    if (registration != this) return;
                    tech = attrs.getRegistrationTechnology();
                    render();
                }
                @Override public void onRegistering(ImsRegistrationAttributes attrs) {
                    if (registration != this) return;
                    tech = -1;
                    render();
                }
                @Override public void onUnregistered(ImsReasonInfo info) {
                    if (registration != this) return;
                    tech = -1;
                    voice = false;
                    render();
                }
            };
            capability = new ImsMmTelManager.CapabilityCallback() {
                @Override public void onCapabilitiesStatusChanged(MmTelCapabilities caps) {
                    if (capability != this) return;
                    voice = caps.isCapable(MmTelCapabilities.CAPABILITY_TYPE_VOICE);
                    render();
                }
            };
            try {
                manager.registerImsRegistrationCallback(context.getMainExecutor(), registration);
                manager.registerMmTelCapabilityCallback(context.getMainExecutor(), capability);
            } catch (ImsException | RuntimeException e) {
                Log.w(TAG, "IMS callbacks unavailable", e);
                reset();
            }
        }

        @Override public void onUnavailable(int reason) { reset(); }

        @Override public void onError() {
            if (closed) return;
            reset();
            // The IMS binder died. Recreate the state callback after telephony restarts.
            main.postDelayed(() -> {
                if (!closed && lines.values().remove(this)) {
                    closed = true;
                    refresh();
                }
            }, 5000);
        }

        void reset() {
            tech = -1;
            voice = false;
            if (registration != null) {
                try {
                    manager.unregisterImsRegistrationCallback(registration);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Registration callback disconnected", e);
                }
                try {
                    manager.unregisterMmTelCapabilityCallback(capability);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Capability callback disconnected", e);
                }
                registration = null;
                capability = null;
            }
            render();
        }
    }

    private void render() {
        boolean lte = false;
        boolean wifi = false;
        for (Line line : lines.values()) {
            if (!line.voice) continue;
            lte |= showLte && line.tech == ImsRegistrationImplBase.REGISTRATION_TECH_LTE;
            wifi |= showWifi && line.tech == ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN;
        }
        if (lte != lteVisible) {
            lteVisible = lte;
            update("rr_pixel_volte", lte, R.drawable.stat_sys_rr_volte, R.string.rr_volte_voice);
        }
        if (wifi != wifiVisible) {
            wifiVisible = wifi;
            update("rr_pixel_vowifi", wifi, R.drawable.stat_sys_rr_vowifi, R.string.rr_wifi_voice);
        }
    }

    private void update(String slot, boolean visible, int drawable, int label) {
        if (visible) icons.setIcon(slot, drawable, context.getString(label));
        icons.setIconVisibility(slot, visible);
    }
}
