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

    public static boolean needsWork(Context ctx) {
        return isAirplaneOn(ctx) || !isDataOn(ctx) || !isWifiOn(ctx)
                || !CommandEngine.isLocationOn(ctx);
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
