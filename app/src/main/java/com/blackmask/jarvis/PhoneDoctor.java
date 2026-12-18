package com.blackmask.jarvis;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.StatFs;
import android.provider.Settings;

import java.io.File;
import java.util.Locale;

/**
 * Phone problem solver (v4.9.78, Arif: "আমার কোনো মোবাইলে সমস্যা
 * হলে আমি যদি বলি এই সমস্যা হচ্ছে আমার মোবাইলে, তাহলে ও কথার
 * ভিত্তিতে যদি সেটিং সংক্রান্ত বা কোনো কিছুর সমস্যা হয় তাহলে ও
 * সমাধান করে দেবে, যেমন সেটিং অ্যাপে ওই অপশন খুঁজে বার করে
 * দেবে"). He describes the problem; the app checks what it can
 * read (battery, storage, wifi/data, airplane, volume,
 * brightness), opens the EXACT settings page, and guides him by
 * voice in his language. Safety: opening a page is free; any
 * auto-tap that CHANGES a setting needs his yes first, and it
 * never factory-resets, deletes, or touches security settings.
 */
public class PhoneDoctor {

    private static SharedPreferences cp(Context ctx) {
        return ctx.getSharedPreferences("context", Context.MODE_PRIVATE);
    }

    private static String loc(int style, String en, String bn, String hi,
                              String romanBn, String romanHi) {
        return CommandEngine.locStyle(style, en, bn, hi, romanBn, romanHi);
    }

    // id, keywords (bn/hi/roman/en), settings intent, settings
    // search query, name en, name bn, guide en, guide bn
    private static final String[][] CATS = {
        {"net", "নেট চলছে না|নেট কাজ|ইন্টারনেট চলছে না|ইন্টারনেট নেই|ডেটা চলছে না|net cholche na|net nahi|internet nahi|data nahi|no internet|net problem|ডেটা শেষ",
         "android.settings.DATA_ROAMING_SETTINGS", "Mobile data",
         "mobile data", "মোবাইল ডেটা",
         "Check Mobile data is ON and aeroplane mode is OFF. Then turn data off and on once.",
         "মোবাইল ডেটা চালু আছে কিনা আর এরোপ্লেন মোড বন্ধ আছে কিনা দেখো। তারপর ডেটা একবার বন্ধ করে চালু করো।"},
        {"wifi", "ওয়াইফাই চলছে না|ওয়াইফাই নেই|wifi nahi|wi-fi problem|wifi problem|ওয়াই ফাই",
         "android.settings.WIFI_SETTINGS", "Wi-Fi",
         "Wi-Fi", "ওয়াইফাই",
         "Check Wi-Fi is ON and your network shows Connected. If not, tap the network name and connect again.",
         "ওয়াইফাই চালু আছে কিনা আর তোমার নেটওয়ার্কে Connected লেখা আছে কিনা দেখো। না থাকলে নেটওয়ার্কের নামে চাপ দিয়ে আবার জুড়ে দাও।"},
        {"battery", "ব্যাটারি তাড়াতাড়ি|ব্যাটারি শেষ|ব্যাটারি কম|চার্জ থাকছে না|battery jaldi|battery drain|battery problem|ব্যাটারি সমস্যা",
         "android.settings.BATTERY_SAVER_SETTINGS", "Battery",
         "battery", "ব্যাটারি",
         "See which app uses the most battery, and turn on Battery Saver if the charge is low.",
         "কোন অ্যাপ সবচেয়ে বেশি ব্যাটারি খাচ্ছে দেখো, চার্জ কম থাকলে ব্যাটারি সেভার চালু করো।"},
        {"charging", "চার্জ হচ্ছে না|চার্জ নিচ্ছে না|charging nahi|not charging|চার্জার",
         "android.settings.BATTERY_SAVER_SETTINGS", "Battery",
         "charging", "চার্জিং",
         "Try another cable and charger, clean the charging port gently, and restart the phone once. If still nothing, it may be hardware - a service centre should check it.",
         "অন্য কেবল আর চার্জার দিয়ে দেখো, চার্জিং পোর্টটা আস্তে পরিষ্কার করো, ফোনটা একবার বন্ধ করে চালু করো। তবু না হলে হার্ডওয়্যারের সমস্যা হতে পারে — সার্ভিস সেন্টারে দেখাতে হবে।"},
        {"storage", "স্টোরেজ ভরে|স্টোরেজ নেই|জায়গা নেই|মেমোরি ভরে|storage full|storage problem|স্টোরেজ সমস্যা",
         "android.settings.INTERNAL_STORAGE_SETTINGS", "Storage",
         "storage", "স্টোরেজ",
         "See what fills the storage. Big videos and WhatsApp media usually take the most - I will not delete anything, you choose what to remove.",
         "কীসে জায়গা ভরেছে দেখো। বড় ভিডিও আর WhatsApp-এর ছবি-ভিডিওই বেশি জায়গা নেয় — আমি কিছু মুছবো না, তুমি বেছে মুছবে।"},
        {"sound", "আওয়াজ আসছে না|শব্দ আসছে না|আওয়াজ নেই|সাউন্ড নেই|awaz nahi|sound nahi|no sound|স্পিকার",
         "android.settings.SOUND_SETTINGS", "Sound",
         "sound", "আওয়াজ",
         "Raise the media volume and check the phone is not on silent or Do Not Disturb.",
         "মিডিয়া ভলিউম বাড়াও, আর ফোন সাইলেন্ট বা Do Not Disturb-এ আছে কিনা দেখো।"},
        {"display", "স্ক্রিন অন্ধকার|উজ্জ্বলতা|ব্রাইটনেস|brightness|স্ক্রিন দেখা যাচ্ছে না|display problem",
         "android.settings.DISPLAY_SETTINGS", "Display",
         "display", "ডিসপ্লে",
         "Raise brightness and turn off any eye-comfort or dark mode that makes it hard to see.",
         "উজ্জ্বলতা বাড়াও, আর চোখের আরাম বা ডার্ক মোডের জন্য দেখতে অসুবিধা হলে বন্ধ করো।"},
        {"bluetooth", "ব্লুটুথ|bluetooth",
         "android.settings.BLUETOOTH_SETTINGS", "Bluetooth",
         "Bluetooth", "ব্লুটুথ",
         "Check Bluetooth is ON, then tap your device name to connect again.",
         "ব্লুটুথ চালু আছে কিনা দেখো, তারপর তোমার ডিভাইসের নামে চাপ দিয়ে আবার জুড়ে দাও।"},
        {"hotspot", "হটস্পট|hotspot",
         "android.settings.TETHER_SETTINGS", "Hotspot",
         "hotspot", "হটস্পট",
         "Turn the hotspot ON here and check the password shown is the one others are typing.",
         "এখান থেকে হটস্পট চালু করো, আর পাসওয়ার্ডটা ঠিক লিখছে কিনা মিলিয়ে দেখো।"},
        {"location", "লোকেশন পাচ্ছে না|লোকেশন হচ্ছে না|জিপিএস|gps|location problem",
         "android.settings.LOCATION_SOURCE_SETTINGS", "Location",
         "location", "লোকেশন",
         "Turn Location ON here. Outdoors under open sky the fix comes fastest.",
         "এখান থেকে লোকেশন চালু করো। খোলা আকাশের নিচে গেলে লোকেশন তাড়াতাড়ি পায়।"},
        {"sim", "সিম চলছে না|নেটওয়ার্ক নেই|সিগন্যাল নেই|sim nahi|no network|নেটওয়ার্ক সমস্যা|কল যাচ্ছে না",
         "android.settings.DATA_ROAMING_SETTINGS", "SIM",
         "SIM and network", "সিম আর নেটওয়ার্ক",
         "Check the SIM is enabled and aeroplane mode is OFF. Turning aeroplane mode on and off once often brings the network back.",
         "সিম চালু আছে কিনা আর এরোপ্লেন মোড বন্ধ আছে কিনা দেখো। এরোপ্লেন মোড একবার চালু করে বন্ধ করলেই অনেক সময় নেটওয়ার্ক ফিরে আসে।"},
        {"notification", "নোটিফিকেশন আসছে না|নোটিফিকেশন নেই|notification nahi|no notification",
         "android.settings.NOTIFICATION_SETTINGS", "Notifications",
         "notifications", "নোটিফিকেশন",
         "Find the app whose notifications are missing and turn its notifications ON.",
         "যে অ্যাপের নোটিফিকেশন আসছে না সেটা খুঁজে তার নোটিফিকেশন চালু করো।"},
        {"keyboard", "কিবোর্ড|keyboard|টাইপ হচ্ছে না|ভাষা বদল",
         "android.settings.INPUT_METHOD_SETTINGS", "Keyboard",
         "keyboard", "কিবোর্ড",
         "Choose your keyboard here and add Bengali/Hindi if the language is missing.",
         "এখান থেকে তোমার কিবোর্ড বেছে নাও, বাংলা/হিন্দি ভাষা না থাকলে যোগ করো।"},
        {"slow", "ফোন ধীর|ফোন স্লো|হ্যাং করছে|slow phone|phone slow|hang",
         "android.settings.INTERNAL_STORAGE_SETTINGS", "Storage",
         "slow phone", "ধীর ফোন",
         "A nearly-full storage and many background apps make phones slow. Check storage first, then restart the phone once.",
         "স্টোরেজ প্রায় ভরা থাকলে আর অনেক অ্যাপ পিছনে চললে ফোন ধীর হয়। আগে স্টোরেজ দেখো, তারপর ফোনটা একবার বন্ধ করে চালু করো।"},
        {"appcrash", "অ্যাপ খুলছে না|অ্যাপ বন্ধ হয়ে যাচ্ছে|app khul nahi|app crash|অ্যাপ সমস্যা",
         "android.settings.APPLICATION_SETTINGS", "Apps",
         "apps", "অ্যাপ",
         "Tap the problem app, then Storage, then Clear cache - cache only, never Clear data without asking me first.",
         "সমস্যার অ্যাপটায় চাপ দাও, তারপর Storage, তারপর Clear cache — শুধু cache, Clear data কখনো আমাকে না জিজ্ঞেস করে দিও না।"},
        {"autostart", "অটোস্টার্ট|autostart|ব্যাকগ্রাউন্ডে বন্ধ|অ্যাপ মেরে",
         "android.settings.APPLICATION_SETTINGS", "Autostart",
         "autostart", "অটোস্টার্ট",
         "Find Black Mask AI, allow Autostart and set battery to no restrictions, so alarms and anti-theft keep working.",
         "Black Mask AI খুঁজে অটোস্টার্ট চালু করো আর ব্যাটারি \"কোনো সীমা নেই\" করে দাও, তাহলে অ্যালার্ম আর anti-theft ঠিকমতো কাজ করবে।"},
        {"accessibility", "অ্যাক্সেসিবিলিটি|accessibility|অটো ট্যাপ কাজ",
         "android.settings.ACCESSIBILITY_SETTINGS", "Accessibility",
         "accessibility", "অ্যাক্সেসিবিলিটি",
         "Find Black Mask AI in the installed services list and turn it ON.",
         "ইনস্টল করা সার্ভিসের তালিকায় Black Mask AI খুঁজে চালু করো।"},
    };

    private static String[] matchCat(String text) {
        String low = text.toLowerCase(Locale.ENGLISH);
        for (String[] c : CATS) {
            for (String k : c[1].split("\\|")) {
                if (text.contains(k) || low.contains(k)) return c;
            }
        }
        return null;
    }

    /** Problem ask: explicit phone-problem words, or a known
     * symptom phrase. Never fires on email/song/screen asks. */
    public static boolean isProblemAsk(String text, String low) {
        if (text == null) return false;
        String l = low == null ? text.toLowerCase(Locale.ENGLISH) : low;
        boolean problemWord = text.contains("সমস্যা") || text.contains("প্রবলেম")
                || text.contains("দিক্কত") || text.contains("সমস্যা হচ্ছে")
                || l.contains("problem") || l.contains("samasya")
                || l.contains("dikkat") || text.contains("সমস্যা")
                || text.contains("খারাপ হয়ে");
        boolean phoneWord = text.contains("মোবাইল") || text.contains("ফোন")
                || l.contains("mobile") || l.contains("phone")
                || text.contains("मोबाइल") || text.contains("फोन");
        if (problemWord && phoneWord) return true;
        if (l.startsWith("phone problem") || l.startsWith("mobile problem")) {
            return true;
        }
        // Known symptom on its own ("নেট চলছে না").
        return matchCat(text) != null && (problemWord || phoneWord
                || text.contains("চলছে না") || text.contains("হচ্ছে না")
                || text.contains("আসছে না") || text.contains("নেই")
                || text.contains("ভরে") || text.contains("শেষ")
                || l.contains("nahi") || l.contains("not working")
                || l.contains("problem"));
    }

    /** Readable phone state for the diagnosis line. */
    private static String stateLine(Context ctx, String catId, int style) {
        try {
            StringBuilder sb = new StringBuilder();
            BatteryManager bm = (BatteryManager) ctx.getSystemService(
                    Context.BATTERY_SERVICE);
            int batt = bm == null ? -1 : bm.getIntProperty(
                    BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (batt >= 0 && ("battery".equals(catId) || "charging".equals(catId)
                    || "slow".equals(catId))) {
                sb.append(loc(style, "Battery is " + batt + "%. ",
                        "ব্যাটারি " + batt + "% আছে। ",
                        "बैटरी " + batt + "% है। ",
                        "Battery " + batt + "% ache. ",
                        "Battery " + batt + "% hai. "));
            }
            if ("storage".equals(catId) || "slow".equals(catId)
                    || "appcrash".equals(catId)) {
                StatFs fs = new StatFs(new File(
                        android.os.Environment.getDataDirectory().getPath()).getPath());
                long freeGb = fs.getAvailableBytes() / (1024L * 1024L * 1024L);
                sb.append(loc(style,
                        "Free storage is about " + freeGb + " GB. ",
                        "ফাঁকা জায়গা প্রায় " + freeGb + " GB আছে। ",
                        "खाली जगह करीब " + freeGb + " GB है। ",
                        "Faka jayga pray " + freeGb + " GB ache. ",
                        "Khali jagah kareeb " + freeGb + " GB hai. "));
            }
            if ("net".equals(catId) || "sim".equals(catId)) {
                int airplane = Settings.Global.getInt(ctx.getContentResolver(),
                        Settings.Global.AIRPLANE_MODE_ON, 0);
                if (airplane == 1) {
                    sb.append(loc(style,
                            "Aeroplane mode is ON - that is why there is no net. ",
                            "এরোপ্লেন মোড চালু আছে — সেই জন্যই নেট নেই। ",
                            "एयरप्लेन मोड चालू है - इसलिए नेट नहीं है। ",
                            "Aeroplane mode chalu ache — sei jonnoi net nei. ",
                            "Aeroplane mode chalu hai - isliye net nahi hai. "));
                }
                ConnectivityManager cm = (ConnectivityManager) ctx
                        .getSystemService(Context.CONNECTIVITY_SERVICE);
                Network n = cm == null ? null : cm.getActiveNetwork();
                NetworkCapabilities nc = n == null ? null
                        : cm.getNetworkCapabilities(n);
                boolean online = nc != null && nc.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_INTERNET);
                sb.append(loc(style,
                        online ? "Internet looks connected. "
                                : "No internet connection right now. ",
                        online ? "ইন্টারনেট জুড়ে আছে মনে হচ্ছে। "
                                : "এখন ইন্টারনেট জুড়ে নেই। ",
                        online ? "इंटरनेट जुड़ा लगता है। "
                                : "अभी इंटरनेट जुड़ा नहीं है। ",
                        online ? "Internet jure ache mone hocche. "
                                : "Ekhon internet jure nei. ",
                        online ? "Internet juda lagta hai. "
                                : "Abhi internet juda nahi hai. "));
            }
            if ("wifi".equals(catId)) {
                WifiManager wm = (WifiManager) ctx.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                boolean on = wm != null && wm.isWifiEnabled();
                sb.append(loc(style,
                        on ? "Wi-Fi is ON. " : "Wi-Fi is OFF - that is the problem. ",
                        on ? "ওয়াইফাই চালু আছে। " : "ওয়াইফাই বন্ধ আছে — এটাই সমস্যা। ",
                        on ? "Wi-Fi चालू है। " : "Wi-Fi बंद है - यही समस्या है। ",
                        on ? "WiFi chalu ache. " : "WiFi bondho ache — etai somossa. ",
                        on ? "WiFi chalu hai. " : "WiFi band hai - yahi samasya hai. "));
            }
            if ("sound".equals(catId)) {
                AudioManager am = (AudioManager) ctx.getSystemService(
                        Context.AUDIO_SERVICE);
                if (am != null) {
                    int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    sb.append(loc(style,
                            "Media volume is " + vol + " of " + max + ". ",
                            "মিডিয়া আওয়াজ " + max + "-এর মধ্যে " + vol + " আছে। ",
                            "मीडिया आवाज़ " + max + " में से " + vol + " है। ",
                            "Media awaz " + max + " er modhye " + vol + " ache. ",
                            "Media awaz " + max + " mein se " + vol + " hai. "));
                }
            }
            if ("display".equals(catId)) {
                int br = Settings.System.getInt(ctx.getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, -1);
                if (br >= 0) {
                    sb.append(loc(style, "Brightness is " + br + " of 255. ",
                            "উজ্জ্বলতা ২৫৫-এর মধ্যে " + br + " আছে। ",
                            "चमक 255 में से " + br + " है। ",
                            "Ujjolota 255 er modhye " + br + " ache. ",
                            "Chamak 255 mein se " + br + " hai. "));
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static void start(Context ctx, String text, int style,
                             CommandEngine.Reply reply) {
        String[] cat = matchCat(text);
        if (cat == null) {
            // Bare "আমার মোবাইলে সমস্যা" - ask what, remember pending.
            boolean bare = text.length() < 40;
            if (bare) {
                cp(ctx).edit().putString("doctor_state", "await_problem")
                        .putInt("doctor_style", style)
                        .putLong("doctor_time", System.currentTimeMillis())
                        .apply();
                reply.say(loc(style,
                        "Tell me what problem is happening on the phone - net, battery, storage, sound, which one?",
                        "বলো ফোনে কী সমস্যা হচ্ছে — নেট, ব্যাটারি, স্টোরেজ, আওয়াজ, কোনটা?",
                        "बताओ फोन में क्या समस्या हो रही है - नेट, बैटरी, स्टोरेज, आवाज़, कौन सी?",
                        "Bolo phone e ki somossa hocche — net, battery, storage, awaz, konta?",
                        "Batao phone mein kya samasya ho rahi hai - net, battery, storage, awaz, kaun si?"));
                return;
            }
            aiDiagnose(ctx, text, style, reply);
            return;
        }
        diagnose(ctx, cat, text, style, reply);
    }

    private static void diagnose(Context ctx, String[] cat, String text,
                                 int style, CommandEngine.Reply reply) {
        String state = stateLine(ctx, cat[0], style);
        String name = style == 1 ? cat[5] : cat[4];
        String guide = style == 1 ? cat[7] : cat[6];
        String[] nav = navForCat(cat[0]);
        // A fixable toggle behind the problem (Wi-Fi off, location
        // off, aeroplane mode on): ask his হ্যাঁ, then tap it himself.
        int fixToggle = -1;
        if ("wifi".equals(cat[0])) {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null && !wm.isWifiEnabled()) fixToggle = 1;
        } else if ("location".equals(cat[0])) {
            int mode = Settings.Secure.getInt(ctx.getContentResolver(),
                    Settings.Secure.LOCATION_MODE,
                    Settings.Secure.LOCATION_MODE_OFF);
            if (mode == Settings.Secure.LOCATION_MODE_OFF) fixToggle = 1;
        } else if (("net".equals(cat[0]) || "sim".equals(cat[0]))
                && Settings.Global.getInt(ctx.getContentResolver(),
                        Settings.Global.AIRPLANE_MODE_ON, 0) == 1) {
            // Aeroplane mode row lives on the network page.
            nav = navForCat("net");
            fixToggle = 0;
            if (nav != null) {
                String[] copy = nav.clone();
                copy[7] = "Aeroplane mode|Airplane mode|এরোপ্লেন মোড|एयरप्लेन मोड";
                copy[5] = "aeroplane mode";
                copy[6] = "এরোপ্লেন মোড";
                nav = copy;
            }
        }
        if (fixToggle >= 0 && nav != null && !nav[7].isEmpty()) {
            askToggle(ctx, nav, fixToggle, style, reply,
                    loc(style,
                            "Understood - " + name + " problem. " + state,
                            "বুঝেছি — " + name + "-এর সমস্যা। " + state,
                            "समझा - " + name + " की समस्या। " + state,
                            "Bujhechi — " + name + " er somossa. " + state,
                            "Samjha - " + name + " ki samasya. " + state));
            return;
        }
        reply.say(loc(style,
                "Understood - " + name + " problem. " + state
                        + "I am going to the exact settings page myself, tapping through.",
                "বুঝেছি — " + name + "-এর সমস্যা। " + state
                        + "সেটিংসের ঠিক জায়গাটায় নিজেই ট্যাপ করে যাচ্ছি।",
                "समझा - " + name + " की समस्या। " + state
                        + "सेटिंग्स के सही पेज पर खुद टैप करके जा रहा हूँ।",
                "Bujhechi — " + name + " er somossa. " + state
                        + "Settings er thik jaygatay nijei tap kore jacchhi.",
                "Samjha - " + name + " ki samasya. " + state
                        + "Settings ke sahi page par khud tap karke ja raha hoon."));
        if (nav != null) {
            startNav(ctx, nav, -1, style, guide);
        } else {
            openSettings(ctx, cat);
        }
    }

    private static void openSettings(Context ctx, String[] cat) {
        try {
            Intent i = new Intent(cat[2]);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return;
        } catch (Exception ignored) {}
        // No direct page on this phone: open Settings and search
        // for the option by name (accessibility types the query).
        try {
            BlackMaskAccessibilityService.setPendingAction(ctx,
                    BlackMaskAccessibilityService.ACTION_DOCTOR_SEARCH
                            + ":" + cat[3]);
            Intent i = new Intent(Settings.ACTION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {}
    }

    /** Unknown problem: AI diagnosis + steps, honest about
     * hardware. Never suggests factory reset as a first step. */
    private static void aiDiagnose(Context ctx, String text, int style,
                                   CommandEngine.Reply reply) {
        if (!CommandEngine.isOnline(ctx)) {
            reply.say(loc(style,
                    "No net, so I cannot think this through. Tell me the problem in short - net, battery, storage, sound?",
                    "নেট নেই, তাই ভেবে বলতে পারছি না। সমস্যাটা ছোট করে বলো — নেট, ব্যাটারি, স্টোরেজ, আওয়াজ?",
                    "नेट नहीं है, इसलिए सोचकर नहीं बता सकता। समस्या छोटा करके बताओ - नेट, बैटरी, स्टोरेज, आवाज़?",
                    "Net nei, tai bhebe bolte parchi na. Somossata chhoto kore bolo — net, battery, storage, awaz?",
                    "Net nahi hai, isliye sochkar nahi bata sakta. Samasya chhota karke batao - net, battery, storage, awaz?"));
            return;
        }
        reply.say(loc(style, "Wait a moment, thinking about the problem.",
                "একটু দাঁড়াও, সমস্যাটা ভেবে বলছি।",
                "थोड़ा रुको, समस्या सोचकर बताता हूँ।",
                "Ektu darao, somossata bhebe bolchi.",
                "Thoda ruko, samasya sochkar batata hoon."));
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            String state = stateLine(appCtx, "slow", style)
                    + stateLine(appCtx, "net", style);
            String prompt = "The user's Android phone has a problem. He said: \""
                    + text + "\". Phone state I could read: " + state
                    + "Diagnose the most likely cause and give short step-by-step "
                    + "fix steps he can tap himself, naming the exact Settings "
                    + "option to open. NEVER suggest factory reset, deleting data, "
                    + "or security changes as a first step; warn clearly if a step "
                    + "is risky. If it sounds like hardware damage, say plainly it "
                    + "needs a service centre. Reply ONLY in "
                    + CommandEngine.stylePromptName(style)
                    + ", simple spoken words, no markdown, under 6 short sentences.";
            String answer = CommandEngine.aiChatReply(appCtx, prompt);
            if (answer == null || answer.trim().isEmpty()) {
                answer = loc(style,
                        "I could not work this one out. Say the problem in short - net, battery, storage, or sound?",
                        "এটা বুঝতে পারলাম না। সমস্যাটা ছোট করে বলো — নেট, ব্যাটারি, স্টোরেজ, নাকি আওয়াজ?",
                        "यह समझ नहीं पाया। समस्या छोटा करके बताओ - नेट, बैटरी, स्टोरेज, या आवाज़?",
                        "Eta bujhte parlam na. Somossata chhoto kore bolo — net, battery, storage, naki awaz?",
                        "Yeh samajh nahi paya. Samasya chhota karke batao - net, battery, storage, ya awaz?");
            }
            JarvisService.logLine(appCtx, "BLACK MASK", answer.trim());
            java.util.ArrayList<String> chunks = new java.util.ArrayList<>();
            chunks.add(answer.trim());
            JarvisService.speakQueued(appCtx, chunks);
        }).start();
    }


    // ---------- settings navigation (v4.9.86) ----------
    // Arif: "সেটিং-এ যাওয়া এবং অপশন ট্যাপ করা, ফোনের ডাক্তার
    // বলেছিলে কিন্তু সে শুধু সেটিং-এ যাচ্ছে কিন্তু কোনো কিছুতে
    // ট্যাপ করছে না, আমি বলেছি তুমি About phone-এ যাও তো সে
    // যাচ্ছে না, আমাকেই যেতে বলছে". Root cause: the doctor only
    // opened a page (or typed a settings search) and told HIM to
    // tap - no code ever tapped an option row, and "About
    // phone-এ যাও" matched no trigger at all. Now navigation is
    // automatic: direct intent first, else the accessibility
    // service finds the row by multilingual label, scroll-searches,
    // taps it (up to 3 levels), verifies arrival by screen text
    // and speaks "পৌঁছে গেছি". CHANGING a toggle still asks his
    // হ্যাঁ first; pure navigation needs no permission.
    // id, ask keywords, direct intent, row labels, content-verify
    // labels, name en, name bn, toggle labels ("" = none)
    private static final String[][] NAV = {
        {"about", "about phone|about device|এবাউট ফোন|অ্যাবাউট ফোন|ফোন সম্পর্কে|ডিভাইস সম্পর্কে|phone info|my device|मेरे फोन|फ़ोन के बारे|फोन के बारे",
         "android.settings.DEVICE_INFO_SETTINGS",
         "About phone|About device|ফোন সম্পর্কে|ডিভাইস সম্পর্কে|फ़ोन के बारे में|फोन के बारे में|डिवाइस के बारे में|My device|About",
         "Android version|Model|Build number|অ্যান্ড্রয়েড সংস্করণ|মডেল|बिल्ड नंबर|मॉडल|Device name|ডিভাইসের নাম",
         "About phone", "About phone", ""},
        {"battery", "ব্যাটারি সেটিং|ব্যাটারিতে|battery setting|battery page|बैटरी सेटिंग|ব্যাটারি অপশন",
         "android.settings.BATTERY_SAVER_SETTINGS",
         "Battery|ব্যাটারি|बैटरी",
         "Battery usage|Battery saver|ব্যাটারি ব্যবহার|बैटरी उपयोग|Charging|চার্জিং",
         "battery", "ব্যাটারি", "Battery Saver|ব্যাটারি সেভার|बैटरी सेवर"},
        {"storage", "স্টোরেজ সেটিং|স্টোরেজে|storage setting|storage page|स्टोरेज सेटिंग",
         "android.settings.INTERNAL_STORAGE_SETTINGS",
         "Storage|স্টোরেজ|स्टोरेज",
         "Free up space|Used|Apps|স্টোরেজ|उपयोग|Free space|ফাঁকা জায়গা",
         "storage", "স্টোরেজ", ""},
        {"wifi", "ওয়াইফাই সেটিং|ওয়াইফাইয়ে|wifi setting|wi-fi setting|wifi page",
         "android.settings.WIFI_SETTINGS",
         "Wi-Fi|WiFi|ওয়াইফাই|वाई-फ़ाई|वाईफाई",
         "Wi-Fi|ওয়াইফাই|Saved networks|সংরক্ষিত নেটওয়ার্ক",
         "Wi-Fi", "ওয়াইফাই", "Wi-Fi|ওয়াইফাই|वाई-फ़ाई"},
        {"bluetooth", "ব্লুটুথ সেটিং|ব্লুটুথে|bluetooth setting|bluetooth page",
         "android.settings.BLUETOOTH_SETTINGS",
         "Bluetooth|ব্লুটুথ|ब्लूटूथ",
         "Pair new device|Paired devices|ব্লুটুথ|ब्लूटूथ",
         "Bluetooth", "ব্লুটুথ", "Bluetooth|ব্লুটুথ|ब्लूटूथ"},
        {"display", "ডিসপ্লে সেটিং|ডিসপ্লেতে|display setting|display page|ব্রাইটনেস সেটিং",
         "android.settings.DISPLAY_SETTINGS",
         "Display|ডিসপ্লে|डिस्प्ले",
         "Brightness|উজ্জ্বলতা|चमक|Dark theme|ডার্ক",
         "display", "ডিসপ্লে", ""},
        {"sound", "সাউন্ড সেটিং|আওয়াজের সেটিং|sound setting|sound page",
         "android.settings.SOUND_SETTINGS",
         "Sound|সাউন্ড|आवाज़|শব্দ",
         "Media volume|Ring volume|মিডিয়া|रिंग",
         "sound", "আওয়াজ", ""},
        {"location", "লোকেশন সেটিং|লোকেশনে|location setting|location page",
         "android.settings.LOCATION_SOURCE_SETTINGS",
         "Location|লোকেশন|অবস্থান|स्थान|लोकेशन",
         "Use location|লোকেশন|অবস্থান|स्थान|App location",
         "location", "লোকেশন", "Use location|Location|লোকেশন|অবস্থান|स्थान"},
        {"net", "মোবাইল ডেটা সেটিং|ডেটা সেটিং|সিম সেটিং|নেটওয়ার্ক সেটিং|mobile data setting|sim setting|network setting",
         "android.settings.DATA_ROAMING_SETTINGS",
         "SIM|Mobile network|মোবাইল নেটওয়ার্ক|সিম|सिम|मोबाइल नेटवर्क",
         "Mobile data|মোবাইল ডেটা|मोबाइल डेटा|Roaming|রোমিং",
         "SIM and network", "সিম আর নেটওয়ার্ক", "Mobile data|মোবাইল ডেটা|मोबाइल डेटा"},
        {"hotspot", "হটস্পট সেটিং|হটস্পটে|hotspot setting|hotspot page",
         "android.settings.TETHER_SETTINGS",
         "Hotspot|হটস্পট|हॉटस्पॉट|Tethering",
         "Hotspot|হটস্পট|हॉटस्पॉट|Password|পাসওয়ার্ড",
         "hotspot", "হটস্পট", "Hotspot|হটস্পট|हॉटस्पॉट"},
        {"apps", "অ্যাপ সেটিং|অ্যাপে যাও|apps setting|app setting|অ্যাপের পেজ",
         "android.settings.APPLICATION_SETTINGS",
         "Apps|অ্যাপ|ऐप्स|Applications",
         "See all apps|সব অ্যাপ|सभी ऐप|Default apps",
         "apps", "অ্যাপ", ""},
        {"notification", "নোটিফিকেশন সেটিং|নোটিফিকেশনে|notification setting|notification page",
         "android.settings.NOTIFICATION_SETTINGS",
         "Notifications|নোটিফিকেশন|नोटिफिकेशन",
         "App notifications|নোটিফিকেশন|नोटिफिकेशन|Do Not Disturb",
         "notifications", "নোটিফিকেশন", ""},
        {"accessibility", "অ্যাক্সেসিবিলিটি সেটিং|অ্যাক্সেসিবিলিটিতে|accessibility setting|accessibility page",
         "android.settings.ACCESSIBILITY_SETTINGS",
         "Accessibility|অ্যাক্সেসিবিলিটি|एक्सेसिबिलिटी",
         "Installed apps|Installed services|ইনস্টল করা|इंस्टॉल",
         "accessibility", "অ্যাক্সেসিবিলিটি", ""},
        {"keyboard", "কিবোর্ড সেটিং|কিবোর্ডে|keyboard setting|keyboard page",
         "android.settings.INPUT_METHOD_SETTINGS",
         "Keyboard|কিবোর্ড|कीबोर्ड|Languages & input|ভাষা",
         "On-screen keyboard|কিবোর্ড|कीबोर्ड|Voice input",
         "keyboard", "কিবোর্ড", ""},
        {"update", "সফটওয়্যার আপডেট|software update|সিস্টেম আপডেট|system update|আপডেট সেটিং",
         "android.settings.SYSTEM_UPDATE_SETTINGS",
         "Software update|System update|সফটওয়্যার আপডেট|सॉफ़्टवेयर अपडेट",
         "Check for updates|আপডেট|अपडेट|Last checked",
         "software update", "সফটওয়্যার আপডেট", ""},
        {"security", "সিকিউরিটি সেটিং|security setting|নিরাপত্তা সেটিং|security page",
         "android.settings.SECURITY_SETTINGS",
         "Security|সিকিউরিটি|निरापত্তা|सुरक्षा|Privacy",
         "Screen lock|স্ক্রিন লক|स्क्रीन लॉक|Fingerprint|ফিঙ্গারপ্রিন্ট",
         "security", "সিকিউরিটি", ""},
        {"datetime", "তারিখ সেটিং|সময় সেটিং|date setting|time setting|তারিখ আর সময়",
         "android.settings.DATE_SETTINGS",
         "Date & time|তারিখ ও সময়|दिनांक|Date and time",
         "Automatic|স্বয়ংক্রিয়|Time zone|টাইম জোন",
         "date and time", "তারিখ আর সময়", ""},
        {"language", "ভাষা সেটিং|language setting|ভাষার পেজ",
         "android.settings.LOCALE_SETTINGS",
         "Languages|ভাষা|भाषा|Language",
         "App languages|ভাষা|भाषा|Add a language",
         "language", "ভাষা", ""},
    };

    private static String[] matchNav(String text) {
        String low = text.toLowerCase(Locale.ENGLISH);
        for (String[] n : NAV) {
            for (String k : n[1].split("\\|")) {
                if (text.contains(k) || low.contains(k)) return n;
            }
        }
        return null;
    }

    private static String[] navForCat(String catId) {
        String id = catId;
        if ("charging".equals(id) || "slow".equals(id)) id = "battery";
        if ("appcrash".equals(id) || "autostart".equals(id)) id = "apps";
        if ("sim".equals(id)) id = "net";
        for (String[] n : NAV) if (n[0].equals(id)) return n;
        return null;
    }

    private static boolean hasNavVerb(String text, String low) {
        String[] verbs = {"যাও", "জাও", "যেতে", "নিয়ে যাও", "খোলো", "খুলে দাও",
                "খুলে", "দেখাও", "চলো", "পেজে", "অপশনে", "সেটিং-এ", "সেটিংসে",
                "सेटिंग में", "खोलो", "दिखाओ", "ले जाओ", "जाओ", "पेज पर"};
        for (String v : verbs) if (text.contains(v)) return true;
        String[] roman = {"kholo", "dikhao", "le jao", "jao", "go to", "open",
                "show", "settings me", "setting e", "page e", "option ta"};
        for (String v : roman) if (low.contains(v)) return true;
        return false;
    }

    /** "About phone-এ যাও" / "ব্যাটারি সেটিং-এ যাও" / "storage
     * optionটা খোলো": go to a settings page himself and tap
     * through. A plain toggle ask ("ওয়াইফাই চালু করো", no nav
     * verb) is NOT navigation - the existing switch branch owns it. */
    public static boolean isNavAsk(String text, String low) {
        if (text == null) return false;
        String l = low == null ? text.toLowerCase(Locale.ENGLISH) : low;
        if (matchNav(text) == null) return false;
        return hasNavVerb(text, l);
    }

    public static void startNavAsk(Context ctx, String text, int style,
                                   CommandEngine.Reply reply) {
        String[] nav = matchNav(text);
        if (nav == null) return;
        String low = text.toLowerCase(Locale.ENGLISH);
        // Nav + change ("ওয়াইফাই খুলে চালু করো"): changing a toggle
        // asks his হ্যাঁ first, then the app taps it for him.
        int toggleOn = -1;
        if (!nav[7].isEmpty()) {
            if (text.contains("চালু") || text.contains("অন কর") || low.contains(" on")
                    || text.contains("चालू")) toggleOn = 1;
            else if (text.contains("বন্ধ") || text.contains("অফ কর") || low.contains(" off")
                    || text.contains("बंद")) toggleOn = 0;
        }
        String name = style == 1 ? nav[6] : nav[5];
        if (toggleOn >= 0) {
            askToggle(ctx, nav, toggleOn, style, reply, "");
            return;
        }
        reply.say(loc(style,
                "Going to " + name + " myself - watch, I will tap through.",
                name + "-এ নিজেই যাচ্ছি — দেখো, ট্যাপ করে পৌঁছে যাচ্ছি।",
                name + " पर खुद जा रहा हूँ - देखो, टैप करके पहुँचता हूँ।",
                name + " e nijei jacchhi — dekho, tap kore pouche jacchhi.",
                name + " par khud ja raha hoon - dekho, tap karke pahunchta hoon."));
        startNav(ctx, nav, -1, style, "");
    }

    /** Ask his হ্যাঁ before CHANGING a setting; navigation to the
     * page itself needs no permission. */
    private static void askToggle(Context ctx, String[] nav, int toggleOn,
                                  int style, CommandEngine.Reply reply,
                                  String lead) {
        String name = style == 1 ? nav[6] : nav[5];
        cp(ctx).edit().putString("doctor_state", "await_toggle")
                .putString("doctor_nav_id", nav[0])
                .putInt("doctor_toggle_on", toggleOn)
                .putInt("doctor_style", style)
                .putLong("doctor_time", System.currentTimeMillis())
                .apply();
        reply.say(lead + loc(style,
                "Shall I turn " + name + (toggleOn == 1 ? " ON" : " OFF")
                        + " myself? Say yes.",
                name + (toggleOn == 1 ? " চালু" : " বন্ধ")
                        + " করে দেবো নিজে? হ্যাঁ বলো।",
                name + (toggleOn == 1 ? " चालू" : " बंद")
                        + " कर दूँ खुद? हाँ बोलो।",
                name + (toggleOn == 1 ? " chalu" : " bondho")
                        + " kore debo nije? Ha bolo.",
                name + (toggleOn == 1 ? " chalu" : " band")
                        + " kar doon khud? Ha bolo."));
    }

    /** Write the nav job for the accessibility service and open
     * the direct page (or Settings list to tap through). */
    static void startNav(Context ctx, String[] nav, int toggleOn,
                         int style, String guide) {
        String name = style == 1 ? nav[6] : nav[5];
        if (!BlackMaskAccessibilityService.isEnabled(ctx)) {
            // No auto-tap: still open the page, say plainly why he
            // must tap this once, and how to enable auto-tap.
            try {
                Intent i = new Intent(nav[2]);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception e) {
                try {
                    Intent i = new Intent(Settings.ACTION_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Exception ignored) {}
            }
            JarvisService.logLine(ctx, "BLACK MASK", loc(style,
                    "Auto-tap (Accessibility) is off, so I opened the page but cannot tap. Turn on Black Mask AI in Settings > Accessibility, then I will tap through myself.",
                    "অটো-ট্যাপ (Accessibility) বন্ধ আছে, তাই পেজ খুললাম কিন্তু ট্যাপ করতে পারছি না। Settings → Accessibility-তে Black Mask AI চালু করলে নিজেই ট্যাপ করে যাবো।",
                    "ऑटो-टैप (Accessibility) बंद है, इसलिए पेज खोला पर टैप नहीं कर सकता। Settings > Accessibility में Black Mask AI चालू करो, फिर खुद टैप करके जाऊँगा।",
                    "Auto-tap (Accessibility) bondho ache, tai page khullam kintu tap korte parchi na. Settings > Accessibility te Black Mask AI chalu korle nijei tap kore jabo.",
                    "Auto-tap (Accessibility) band hai, isliye page khola par tap nahi kar sakta. Settings > Accessibility mein Black Mask AI chalu karo, phir khud tap karke jaunga."));
            return;
        }
        SharedPreferences p = ctx.getSharedPreferences("jarvis",
                Context.MODE_PRIVATE);
        p.edit()
                .putString("doctor_nav_labels", nav[3].replace('|', '\n'))
                .putString("doctor_nav_verify", nav[4].replace('|', '\n'))
                .putString("doctor_nav_name", name)
                .putInt("doctor_nav_style", style)
                .putString("doctor_nav_guide", guide == null ? "" : guide)
                .putString("doctor_nav_toggle_labels",
                        nav[7].replace('|', '\n'))
                .putInt("doctor_nav_toggle_on", toggleOn)
                .putString("doctor_nav_search", nav[3].split("\\|")[0])
                .apply();
        BlackMaskAccessibilityService.setPendingAction(ctx,
                BlackMaskAccessibilityService.ACTION_DOCTOR_NAV);
        try {
            Intent i = new Intent(nav[2]);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {}
        }
    }

    /** Follow-up description after "আমার মোবাইলে সমস্যা". */
    public static boolean handlePending(Context ctx, String text,
                                        CommandEngine.Reply reply) {
        SharedPreferences p = cp(ctx);
        if ("await_toggle".equals(p.getString("doctor_state", ""))) {
            if (System.currentTimeMillis() - p.getLong("doctor_time", 0) > 120000) {
                p.edit().remove("doctor_state").apply();
                return false;
            }
            String low = text.toLowerCase(Locale.ENGLISH).trim();
            boolean yes = text.contains("হ্যাঁ") || text.contains("হ্যা")
                    || text.contains("ঠিক আছে") || text.contains("করে দাও")
                    || text.contains("हाँ") || text.contains("कर दो")
                    || low.equals("yes") || low.equals("ha") || low.equals("han")
                    || low.contains("kore dao") || low.contains("kar do");
            boolean no = text.contains("না") || text.contains("থাক")
                    || text.contains("नहीं") || low.equals("no")
                    || low.equals("na") || low.equals("nahi");
            int style = p.getInt("doctor_style", 1);
            if (!yes && !no) {
                // Unrelated command cancels silently and runs.
                p.edit().remove("doctor_state").apply();
                return false;
            }
            String navId = p.getString("doctor_nav_id", "");
            int toggleOn = p.getInt("doctor_toggle_on", -1);
            p.edit().remove("doctor_state").apply();
            String[] nav = null;
            for (String[] n : NAV) if (n[0].equals(navId)) nav = n;
            if (no || nav == null) {
                reply.say(loc(style, "Okay, I will not change it.",
                        "ঠিক আছে, বদলাবো না।", "ठीक है, नहीं बदलूँगा।",
                        "Thik ache, bodlabo na.", "Thik hai, nahi badlunga."));
                return true;
            }
            // Aeroplane-mode fix stored under the net page.
            if ("net".equals(navId) && toggleOn == 0) {
                String[] copy = nav.clone();
                copy[7] = "Aeroplane mode|Airplane mode|এরোপ্লেন মোড|एयरप्लेन मोड";
                copy[5] = "aeroplane mode";
                copy[6] = "এরোপ্লেন মোড";
                nav = copy;
            }
            String name = style == 1 ? nav[6] : nav[5];
            reply.say(loc(style,
                    "Okay - going there myself and turning " + name
                            + (toggleOn == 1 ? " ON." : " OFF."),
                    "ঠিক আছে — নিজেই গিয়ে " + name
                            + (toggleOn == 1 ? " চালু" : " বন্ধ") + " করে দিচ্ছি।",
                    "ठीक है - खुद जाकर " + name
                            + (toggleOn == 1 ? " चालू" : " बंद") + " कर देता हूँ।",
                    "Thik ache — nijei giye " + name
                            + (toggleOn == 1 ? " chalu" : " bondho")
                            + " kore dicchhi.",
                    "Thik hai - khud jakar " + name
                            + (toggleOn == 1 ? " chalu" : " band")
                            + " kar deta hoon."));
            startNav(ctx, nav, toggleOn, style, "");
            return true;
        }
        if (!"await_problem".equals(p.getString("doctor_state", ""))) {
            return false;
        }
        if (System.currentTimeMillis() - p.getLong("doctor_time", 0) > 120000) {
            p.edit().remove("doctor_state").apply();
            return false;
        }
        int style = p.getInt("doctor_style", 1);
        p.edit().remove("doctor_state").apply();
        if (CommandEngine.isStopWord(text)) return false;
        // Unrelated command wins silently (v4.9.78 hygiene).
        if (CompanyEmail.looksUnrelated(text) && matchCat(text) == null
                && !isProblemAsk(text, text.toLowerCase(Locale.ENGLISH))) {
            return false;
        }
        start(ctx, text, style, reply);
        return true;
    }
}
