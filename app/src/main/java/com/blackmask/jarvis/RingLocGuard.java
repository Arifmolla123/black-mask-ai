package com.blackmask.jarvis;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BLACKMASK RING / LOC / ALARM hardening (v4.9.72).
 *
 * Arif reported RING and LOC do not work on Oppo and some other
 * mobiles. Audit findings:
 *  - LOC was handed to the service with plain startService() from a
 *    background broadcast - Android 8+ throws for that, so on many
 *    phones the reply silently fell back or never went.
 *  - RING ran inside the SMS broadcast itself; once onReceive
 *    returns, aggressive OEMs (ColorOS/MIUI) can kill the process
 *    and the ring dies with it.
 *  - Parsing was an exact substring ("blackmask ring"), so
 *    "BLACK MASK RING", double spaces or a newline never matched.
 *  - The LOC SMS was hardcoded Bengali/English whatever language
 *    was selected in the app.
 * This helper holds the tolerant parser, the selected-language
 * alert-SMS texts, the last-command diagnostic, and the OEM
 * brand/autostart helpers shared by the check page and the
 * one-time keep-alive prompt.
 *
 * Trusted-number rule (unchanged from before): RING / LOC / ALARM
 * have NO sender restriction - any phone may send them, gated only
 * by their AUTOMATION toggles (auto_ring / auto_loc / auto_alarm,
 * all default on). UNLOCK stays trusted-number-only, STOP stays
 * trusted-only when a trusted number is set.
 */
public class RingLocGuard {

    // ---------- tolerant command parsing ----------

    /** blackmask / black mask, any spacing/punctuation, then the word. */
    private static final Pattern CMD = Pattern.compile(
            "black\\s*mask\\s*(ring|loc|location|alarm|scroll|unlock|stop)\\b");

    /** Returns ring/loc/alarm/scroll/unlock/stop, or null. The text is
     * lowercased and every non-letter/digit becomes a space first, so
     * "BLACK MASK  RING!", "blackmask\nloc" and "please BLACKMASK
     * ALARM now" all match. */
    public static String parseCommand(String text) {
        if (text == null) return null;
        String norm = text.toLowerCase(Locale.ENGLISH).replaceAll("[^a-z0-9]+", " ");
        Matcher m = CMD.matcher(norm);
        if (!m.find()) return null;
        String w = m.group(1);
        if (w.equals("location")) return "loc";
        return w;
    }

    // ---------- selected app language ----------

    /** Selected APP language (Settings -> APP LANGUAGE, app_lang):
     * 0 English, 1 Bengali, 2 Hindi. Alert SMS follow this. */
    public static int appLang(Context ctx) {
        String v = LocaleHelper.getAppLang(ctx);
        if ("bn".equals(v)) return 1;
        if ("hi".equals(v)) return 2;
        return 0;
    }

    public static String t(Context ctx, String en, String bn, String hi) {
        int l = appLang(ctx);
        return l == 1 ? bn : l == 2 ? hi : en;
    }

    // ---------- alert SMS texts (selected language) ----------

    /** One unified loud alarm for RING and ALARM (v4.9.72). */
    public static String ringConfirmSms(Context ctx) {
        return t(ctx,
                "Black Mask AI: the loud alarm is sounding on your phone now.",
                "Black Mask AI: তোমার ফোনে এখন জোরে অ্যালার্ম বাজছে।",
                "Black Mask AI: आपके फोन पर अब ज़ोर से अलार्म बज रहा है।");
    }

    public static String alarmConfirmSms(Context ctx) {
        return ringConfirmSms(ctx);
    }

    /** LOC reply. loc is the Maps link (already localized suffix) or "". */
    public static String locSms(Context ctx, String loc, String outcome) {
        if (loc == null || loc.isEmpty()) {
            return t(ctx,
                    "Black Mask AI: location could not be found. The phone may be locked or GPS is off.",
                    "Black Mask AI: লোকেশন পাওয়া গেল না। ফোন লক থাকতে পারে বা GPS বন্ধ আছে।",
                    "Black Mask AI: लोकेशन नहीं मिला। फोन लॉक हो सकता है या GPS बंद है।");
        }
        return t(ctx,
                "Black Mask AI: I am here: ",
                "Black Mask AI: আমি এখানে আছি: ",
                "Black Mask AI: मैं यहाँ हूँ: ") + loc + outcomeNote(ctx, outcome);
    }

    /** Note when location could not be turned on (v4.9.71 outcomes). */
    public static String outcomeNote(Context ctx, String outcome) {
        if (CommandEngine.LOC_LOCKED.equals(outcome)) {
            return t(ctx,
                    "\n(Location could not be turned on - phone locked. Above is the last known / cell location.)",
                    "\n(লোকেশন চালু করা গেল না - ফোন লক করা। উপরেরটা শেষ জানা / টাওয়ার লোকেশন।)",
                    "\n(लोकेशन चालू नहीं हो सका - फोन लॉक है। ऊपर आखिरी ज्ञात / टावर लोकेशन है।)");
        }
        if (CommandEngine.LOC_NO_AUTOTAP.equals(outcome)) {
            return t(ctx,
                    "\n(Location could not be turned on - auto-tap off. Above is the last known / cell location.)",
                    "\n(লোকেশন চালু করা গেল না - অটো-ট্যাপ বন্ধ। উপরেরটা শেষ জানা / টাওয়ার লোকেশন।)",
                    "\n(लोकेशन चालू नहीं हो सका - ऑटो-टैप बंद है। ऊपर आखिरी ज्ञात / टावर लोकेशन है।)");
        }
        if (CommandEngine.LOC_FAILED.equals(outcome)) {
            return t(ctx,
                    "\n(Location could not be turned on - switch tap failed. Above is the last known / cell location.)",
                    "\n(লোকেশন চালু করা গেল না - সুইচ টেপা যায়নি। উপরেরটা শেষ জানা / টাওয়ার লোকেশন।)",
                    "\n(लोकेशन चालू नहीं हो सका - स्विच दब नहीं पाया। ऊपर आखिरी ज्ञात / टावर लोकेशन है।)");
        }
        return "";
    }

    public static String batteryLine(Context ctx, int bat) {
        if (bat < 0) return "";
        return t(ctx, "\nBattery: ", "\nব্যাটারি: ", "\nबैटरी: ") + bat + "%";
    }

    public static String timeLine(Context ctx) {
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        return t(ctx, "\nTime: ", "\nসময়: ", "\nसमय: ") + time + " — Black Mask AI";
    }

    public static String locationLine(Context ctx, String loc) {
        if (loc == null || loc.isEmpty()) return "";
        return t(ctx, "\nLocation: ", "\nলোকেশন: ", "\nलोकेशन: ") + loc;
    }

    // ---------- last-command diagnostic ----------

    /** Record what happened to the last RING/LOC/ALARM command, so the
     * check page can show why a phone failed instead of guessing. */
    public static void record(Context ctx, String command, String outcome) {
        try {
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putLong("ringloc_last_time", System.currentTimeMillis())
                    .putString("ringloc_last_cmd", command)
                    .putString("ringloc_last_outcome", outcome)
                    .apply();
        } catch (Exception ignored) {}
    }

    /** "16 Dec 20:41 • LOC • reply SMS sent" or "" if none yet. */
    public static String lastCommandLine(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        long when = p.getLong("ringloc_last_time", 0);
        if (when <= 0) return "";
        String time = new SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
                .format(new Date(when));
        return time + " • " + p.getString("ringloc_last_cmd", "")
                + " • " + p.getString("ringloc_last_outcome", "");
    }

    // ---------- OEM keep-alive ----------

    /** Brands whose skins kill background services aggressively. */
    public static boolean isAggressiveBrand() {
        String m = Build.MANUFACTURER == null ? ""
                : Build.MANUFACTURER.toLowerCase(Locale.ENGLISH);
        for (String b : new String[]{"oppo", "realme", "oneplus", "vivo", "iqoo",
                "xiaomi", "redmi", "poco", "samsung", "huawei", "honor", "asus"}) {
            if (m.contains(b)) return true;
        }
        return false;
    }

    public static String brandName() {
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        if (m.isEmpty()) return "OEM";
        return Character.toUpperCase(m.charAt(0)) + m.substring(1);
    }

    /** Open the OEM autostart list; each skin hides it in a different
     * activity. Try the known ones, then this app's details page. */
    public static void openAutostartSettings(Context ctx) {
        String[][] known = {
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
                {"com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"},
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
                {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
                {"com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"},
        };
        for (String[] c : known) {
            try {
                Intent i = new Intent();
                i.setComponent(new ComponentName(c[0], c[1]));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return;
            } catch (Exception ignored) {}
        }
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {}
    }
}
