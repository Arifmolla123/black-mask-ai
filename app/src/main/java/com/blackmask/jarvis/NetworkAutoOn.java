package com.blackmask.jarvis;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.TelephonyManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Network auto-on (v4.9.90, Arif's idea): "দুটো সুইচ টিপলেই যেনো
 * নেটওয়ার্ক আপনা আপনি on হয়ে যায়, তাহলে ফটো যাবে, চোর ধরা যাবে" -
 * on a suspicious trigger (wrong anti-theft PIN, power menu while
 * armed, volume-down hold = force-off combo, BLACKMASK LOC/RING,
 * SOS) the phone turns its own radios back on by auto-tap:
 * aeroplane mode OFF, mobile data ON, Wi-Fi ON, Location ON.
 * A thief keeps net off; this turns it back on so the location,
 * the alert and the waiting thief photo can reach the owner.
 *
 * There is no API to flip these switches, so the accessibility
 * service taps the quick-settings tiles first, then the Settings
 * switches, verifying the real radio state after every tap.
 * Bounded (~50s) and fully parallel: siren, photo and SMS never
 * wait for it. The photo itself is still never auto-sent (no
 * server; WhatsApp/email auto-send is off by Arif's own rule) -
 * when net returns, the trusted number gets an SMS saying net is
 * on and the photo is waiting in the app.
 */
public final class NetworkAutoOn {

    private NetworkAutoOn() {}

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getBoolean("net_auto_on", true);
    }

    /** Entry point from every suspicious trigger. Delayed ~1.2s so
     * the photo + siren fire first and never wait for the taps. */
    public static void trigger(Context ctx, String reason) {
        try {
            final Context app = ctx.getApplicationContext();
            if (!isEnabled(app)) return;
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            // One job at a time; repeated wrong PINs must not restart it.
            if (now < p.getLong("net_job_until", 0)) return;
            // v4.9.92 (Arif): Wi-Fi connected / data already giving
            // real internet - do NOT touch any radio. Location is
            // still ensured for the location alert.
            if (ThiefPhoto.isOnlineValidated(app)) {
                diag(app, "net already on, nothing tapped ("
                        + reason + ")");
                ensureLocationOnly(app, reason);
                return;
            }
            if (!needsWork(app)) {
                diag(app, "already on ✓ data/wifi/location (" + reason + ")");
                return;
            }
            if (!BlackMaskAccessibilityService.isEnabled(app)) {
                diag(app, "FAILED - auto-tap off, cannot turn network on (" + reason + ")");
                return;
            }
            p.edit().putLong("net_job_until", now + 55000)
                    .putString("net_job_reason", reason).apply();
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    BlackMaskAccessibilityService.setPendingAction(app,
                            BlackMaskAccessibilityService.ACTION_NETWORK_ON);
                } catch (Exception ignored) {}
            }, 1200);
        } catch (Exception ignored) {}
    }

    /** Validated internet already present: radios untouched,
     * only Location is ensured (auto-tap) for location alerts. */
    private static void ensureLocationOnly(final Context app, String reason) {
        try {
            if ("sms_ring".equals(reason) || "sms_alarm".equals(reason)) return;
            if (CommandEngine.isLocationOn(app)) return;
            if (!BlackMaskAccessibilityService.isEnabled(app)) {
                diag(app, "location off, auto-tap off - cannot turn it on");
                return;
            }
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    BlackMaskAccessibilityService.setPendingAction(app,
                            BlackMaskAccessibilityService.ACTION_LOCATION_ON);
                    BlackMaskAccessibilityService.launchLocationSettings(app);
                } catch (Exception ignored) {}
            }, 1200);
        } catch (Exception ignored) {}
    }

    public static boolean needsWork(Context ctx) {
        // v4.9.91: only CONFIDENTLY wrong states count as work.
        // Unknown state (data under aeroplane mode, Wi-Fi mid-
        // transition, no SIM) must never cause a tap - that is
        // exactly how v4.9.90 turned things OFF: isDataEnabled()
        // reads false while aeroplane mode hides an ON data
        // switch, so the tile tap flipped it off.
        return isAirplaneOn(ctx) || dataState(ctx) == 0
                || wifiState(ctx) == 0 || !CommandEngine.isLocationOn(ctx);
    }

    /** 1 = on, 0 = off, -1 = unknown (never tap on unknown). */
    public static int dataState(Context ctx) {
        try {
            if (isAirplaneOn(ctx)) return -1; // switch state hidden
            TelephonyManager tm = (TelephonyManager)
                    ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null && tm.getSimState()
                    != TelephonyManager.SIM_STATE_READY) return -1;
        } catch (Exception ignored) {}
        return isDataOn(ctx) ? 1 : 0;
    }

    /** 1 = on, 0 = off, -1 = turning on/off right now. */
    public static int wifiState(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return -1;
            int st = wm.getWifiState();
            if (st == WifiManager.WIFI_STATE_ENABLED) return 1;
            if (st == WifiManager.WIFI_STATE_DISABLED) return 0;
            return -1; // ENABLING / DISABLING / UNKNOWN: settle first
        } catch (Exception e) { return -1; }
    }

    /** Owner stop (v4.9.91): correct PIN, orb/bubble tap, voice
     * থামো, notification Stop-taps. Cancels tap jobs instantly;
     * the anti-theft siren itself still needs the correct PIN. */
    public static void cancel(Context ctx, String why) {
        try {
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putLong("net_job_cancel_at", System.currentTimeMillis())
                    .remove("net_job_until").apply();
        } catch (Exception ignored) {}
    }

    public static boolean cancelledSince(Context ctx, long wallStart) {
        try {
            return ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                    .getLong("net_job_cancel_at", 0) >= wallStart
                    && wallStart > 0;
        } catch (Exception e) { return false; }
    }

    public static boolean jobActive(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(
                    "jarvis", Context.MODE_PRIVATE);
            String pending = p.getString("pending_auto", "");
            return "network_on".equals(pending)
                    || "location_on".equals(pending)
                    || "location_off".equals(pending)
                    || System.currentTimeMillis()
                            < p.getLong("net_job_until", 0);
        } catch (Exception e) { return false; }
    }

    public static boolean isAirplaneOn(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
        } catch (Exception e) { return false; }
    }

    public static boolean isWifiOn(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Exception e) { return false; }
    }

    /** Mobile-data switch state (not whether data is flowing -
     * aeroplane mode blocks flow even with the switch on). */
    public static boolean isDataOn(Context ctx) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                TelephonyManager tm = (TelephonyManager)
                        ctx.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null) return tm.isDataEnabled();
            }
            return Settings.Global.getInt(ctx.getContentResolver(),
                    "mobile_data", 0) != 0;
        } catch (Exception e) {
            try {
                return Settings.Global.getInt(ctx.getContentResolver(),
                        "mobile_data", 0) != 0;
            } catch (Exception e2) { return false; }
        }
    }

    static void diag(Context app, String msg) {
        try {
            String stamp = new SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(new Date());
            app.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                    .putString("diag_last_network", stamp + " " + msg).apply();
            JarvisService.logLine(app, "BLACK MASK", "🌐 Network check: " + msg);
        } catch (Exception ignored) {}
    }
}
