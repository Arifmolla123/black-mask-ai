package com.blackmask.jarvis;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;

/**
 * Charging missed-call SMS (v4.9.95, Arif's idea): phone on charge,
 * a call comes and ends unanswered -> the caller gets one SMS in
 * the SELECTED app language, AI speaking for its owner, signed
 * Black Mask AI. Replaces the normal missed-call SMS for that call
 * (never double-sends). Guards: toggle default ON, once per number
 * per 2 hours, never unknown/private numbers, never when answered
 * (CallReceiver only calls this for unanswered calls).
 */
public final class ChargingCallSms {

    private ChargingCallSms() {}

    public static boolean isCharging(Context ctx) {
        try {
            Intent i = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return false;
            int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            return plugged != 0
                    && (status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL);
        } catch (Exception e) {
            return false;
        }
    }

    /** Returns true when the charging SMS was sent (caller must not
     * also send the normal missed-call SMS). */
    public static boolean maybeSend(Context ctx, String number,
                                    boolean wasChargingAtRing) {
        try {
            if (!wasChargingAtRing) return false;
            SharedPreferences p = ctx.getSharedPreferences(
                    "jarvis", Context.MODE_PRIVATE);
            if (!p.getBoolean("charging_sms", true)) return false;
            String digits = number == null ? ""
                    : number.replaceAll("[^0-9]", "");
            // Unknown/private/short numbers never get an SMS.
            if (digits.length() < 10) return false;
            String key = "charging_sms_last_" + digits;
            long now = System.currentTimeMillis();
            if (now - p.getLong(key, 0) < 2L * 3600_000L) return true;
            String text = RingLocGuard.t(ctx,
                    "My owner's phone was on charge, so he could not "
                            + "answer your call. Please call again a "
                            + "little later, thank you.\n— Black Mask AI 🖤",
                    "আমার মালিকের ফোনটা চার্জে বসানো ছিল, তাই তিনি কলটা "
                            + "ধরতে পারেননি। একটু পরে আবার কল করুন, "
                            + "ধন্যবাদ।\n— Black Mask AI 🖤",
                    "मेरे मालिक का फोन चार्ज पर लगा था, इसलिए वे आपका "
                            + "कॉल नहीं उठा सके। कृपया थोड़ी देर बाद फिर "
                            + "कॉल करें, धन्यवाद।\n— Black Mask AI 🖤");
            boolean ok = CommandEngine.sendSmsReported(
                    ctx, number, text, "CHARGING");
            if (ok) p.edit().putLong(key, now).apply();
            return ok;
        } catch (Exception e) {
            return false;
        }
    }
}
