package com.blackmask.jarvis;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.app.PendingIntent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.PowerManager;
import android.provider.CallLog;
import android.hardware.camera2.CameraManager;
import android.app.KeyguardManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.KeyEvent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.util.Xml;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import android.graphics.Bitmap;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * All local (no-AI-key) commands for Black Mask AI.
 * Used by MainActivity (foreground) and JarvisService (background),
 * so a command works the same from the app and from the notification.
 *
 * NOTE: WhatsApp messages open the chat with the text ready - WhatsApp
 * does not let any app press Send by itself, so the final tap is yours.
 */
public class CommandEngine {
    /** Is the flashlight on right now? (Set by the flashlight branch; the bubble menu toggles it.) */
    public static boolean flashlightOn = false;

    /** True while the screen reader is speaking (v4.9.64), so a bare
     * "থামো / stop" stops the reading instead of pausing music. */
    public static volatile boolean screenReadingActive = false;

    /** True while the Live voice is reading the screen (v4.9.65). */
    public static volatile boolean liveReadingActive = false;

    /** True only while a Live run_command tool call is being handled
     * on the Live thread, so read-screen can return the text to the
     * Live voice instead of speaking it with local TTS. */
    public static volatile boolean liveToolCallInProgress = false;

    /** Bumped on every screen-read start/stop (v4.9.66) so a slow
     * AI explanation that finishes after "থামো" is thrown away
     * instead of speaking over the stop. */
    public static volatile int screenReadGeneration = 0;

    /** Stop words in every language Arif uses. Only treated as a
     * speech stop while something is actually speaking/reading, so
     * "বন্ধ করো" keeps its other meanings the rest of the time. */
    public static boolean isStopWord(String raw) {
        if (raw == null) return false;
        String r = raw.toLowerCase(java.util.Locale.ROOT).trim()
                .replaceAll("[।.!?]+$", "").trim();
        switch (r) {
            case "থামো": case "থামাও": case "থাম": case "বন্ধ করো":
            case "বন্ধ": case "পড়া বন্ধ করো": case "স্ক্রিন পড়া বন্ধ করো":
            case "stop": case "stop reading": case "stop speaking":
            case "pause": case "रुको": case "रोको": case "बंद करो":
            case "thamo": case "thamao": case "bondho koro":
            case "bondho": case "ruko": case "roko":
                return true;
            default:
                return false;
        }
    }

    public static boolean speechOrReadingActive() {
        return screenReadingActive || liveReadingActive
                || JarvisService.isSpeechActive();
    }

    public interface Reply {
        void say(String text);
    }

    private static final String[] JOKES = {
            "Why do programmers prefer dark mode? Because light attracts bugs!",
            "I told my computer I needed a break, and now it won't stop sending me KitKat ads.",
            "Why did the developer go broke? Because he used up all his cache.",
            "There are only 10 kinds of people: those who understand binary and those who don't.",
            "Why do Java developers wear glasses? Because they don't C#."
    };

    private static final Random random = new Random();

    private static final String[] SIGNS = {"aries", "taurus", "gemini", "cancer", "leo", "virgo",
            "libra", "scorpio", "sagittarius", "capricorn", "aquarius", "pisces"};

    /** World clock cities. */
    private static final Map<String, String> CITY_TIMEZONES = new HashMap<>();
    static {
        CITY_TIMEZONES.put("london", "Europe/London");
        CITY_TIMEZONES.put("new york", "America/New_York");
        CITY_TIMEZONES.put("los angeles", "America/Los_Angeles");
        CITY_TIMEZONES.put("dubai", "Asia/Dubai");
        CITY_TIMEZONES.put("tokyo", "Asia/Tokyo");
        CITY_TIMEZONES.put("dhaka", "Asia/Dhaka");
        CITY_TIMEZONES.put("delhi", "Asia/Kolkata");
        CITY_TIMEZONES.put("kolkata", "Asia/Kolkata");
        CITY_TIMEZONES.put("paris", "Europe/Paris");
        CITY_TIMEZONES.put("sydney", "Australia/Sydney");
        CITY_TIMEZONES.put("singapore", "Asia/Singapore");
        CITY_TIMEZONES.put("moscow", "Europe/Moscow");
    }

    // Known commands for the "did you mean" suggestions.
    private static final String[][] SUGGESTIONS = {
            {"open youtube", "open", "youtube", "video"},
            {"whatsapp Rahul I am coming", "whatsapp", "message", "msg"},
            {"call Maa", "call", "phone"},
            {"set alarm 7 am", "alarm", "wake"},
            {"set timer 5 minutes", "timer"},
            {"weather", "weather", "temperature", "rain"},
            {"news", "news", "headlines"},
            {"tell me a joke", "joke", "funny"},
            {"bitcoin price", "bitcoin", "crypto", "btc", "price"},
            {"convert 100 usd to inr", "convert", "currency", "dollar", "rupee"},
            {"meaning of hello", "meaning", "define", "dictionary"},
            {"tell me a fact", "fact"},
            {"motivate me", "quote", "motivate", "inspire"},
            {"give me advice", "advice"},
            {"aries horoscope", "horoscope"},
            {"calculate 25 * 4", "calculate", "math", "plus", "minus"},
            {"translate hello in Bengali", "translate"},
            {"cricket score", "cricket", "score", "match"},
            {"remind me in 10 minutes to drink water", "remind", "reminder"},
            {"flashlight on", "flashlight", "torch", "light"},
            {"open camera", "open", "camera"},
            {"good morning", "good morning", "morning"},
            {"wifi on", "wifi"},
            {"battery", "battery"},
            {"remember my bike number is WB12AB3456", "remember", "memory"},
            {"where is my phone", "where is my phone", "find my phone"},
            {"take a photo", "photo", "camera", "selfie"},
            {"play music", "music", "song"},
            {"volume up", "volume"},
            {"take a screenshot", "screenshot"},
            {"lock my phone", "lock"},
            {"silent mode", "silent"},
            {"generate password", "password"},
            {"flip a coin", "coin"},
            {"what is my ip", "ip"},
            {"where am i", "location"},
            {"time in london", "time"},
            {"remind me every day at 7 am to drink water", "remind"},
            {"scroll down", "scroll"},
            {"driving mode on", "driving"},
            {"sos", "sos"},
            {"schedule sms", "schedule"},
            {"read screen", "screen", "read"},
            {"see screen", "screen", "see", "look", "photo", "picture"},
            {"read screen verbatim", "verbatim", "everything"},
            {"what is on the screen", "screen", "what"},
            {"draft reply", "reply", "answer"},
            {"remember from screen", "remember", "screen"},
            {"identify song", "song", "identify", "recognize"},
            {"email company", "email", "company"},
            {"tomorrow 6 am wake me and tell weather", "plan", "tomorrow", "wake"},
            {"what did i say yesterday", "yesterday", "said", "remember"},
            {"plan my day", "day", "today", "plan"},
            {"who messaged today", "messaged", "summary"},
            {"my taught commands", "taught", "teach"},
            {"my habits", "habit", "habits"},


            {"what is the time", "time"},
            {"help", "help"},
    };

    /** Offline check - local commands work without net, Gemini does not. */
    public static boolean isOnline(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
        } catch (Exception e) {
            return true; // if we cannot tell, try anyway
        }
    }

    /** Top 3 "did you mean" suggestions for a misunderstood input. */
    public static List<String> getSuggestions(String input) {
        String t = normalizeCommand(input).toLowerCase(Locale.ENGLISH);
        int[] scores = new int[SUGGESTIONS.length];
        for (int i = 0; i < SUGGESTIONS.length; i++) {
            for (int j = 1; j < SUGGESTIONS[i].length; j++) {
                String kw = SUGGESTIONS[i][j];
                if (t.contains(kw)) scores[i] += 3;
                else if (kw.length() > 3 && levenshtein(t, kw) <= 2) scores[i] += 1;
            }
            // Bonus when the input shares words with the example itself.
            for (String w : SUGGESTIONS[i][0].split(" ")) {
                if (w.length() > 2 && t.contains(w)) scores[i] += 1;
            }
        }
        List<String> out = new ArrayList<>();
        for (int k = 0; k < 3; k++) {
            int best = -1, bestScore = 0;
            for (int i = 0; i < scores.length; i++) {
                if (scores[i] > bestScore) { bestScore = scores[i]; best = i; }
            }
            if (best < 0) break;
            out.add(SUGGESTIONS[best][0]);
            scores[best] = -1;
        }
        if (out.isEmpty()) {
            out.add("open youtube");
            out.add("weather");
            out.add("help");
        }
        return out;
    }

    private static int levenshtein(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
            }
        }
        return d[a.length()][b.length()];
    }

    // Phrases the recognizer often hears slightly wrong, and Bengali/Hindi
    // command phrases - all become the English form the dispatcher knows.
    private static final String[][] NORMALIZE_PHRASES = {
            // Screen reader scope (v4.9.66): last / today's message only.
            {"শেষ মেসেজটা পড়ো", "read screen last"},
            {"শেষ মেসেজ পড়ো", "read screen last"},
            {"শেষের মেসেজটা শোনাও", "read screen last"},
            {"একটা মেসেজ শোনাও", "read screen last"},
            {"shesh message ta poro", "read screen last"},
            {"ekta message shonao", "read screen last"},
            {"आखिरी मैसेज पढ़ो", "read screen last"},
            {"आखिरी संदेश पढ़ो", "read screen last"},
            {"aakhri message padho", "read screen last"},
            {"read last message", "read screen last"},
            {"last message", "read screen last"},
            {"আজকের মেসেজ পড়ো", "read screen today"},
            {"আজকের মেসেজ শোনাও", "read screen today"},
            {"আজকেরগুলো শোনাও", "read screen today"},
            {"আজকের গুলো শোনাও", "read screen today"},
            {"ajker message poro", "read screen today"},
            {"आज के मैसेज पढ़ो", "read screen today"},
            {"आज के संदेश पढ़ो", "read screen today"},
            {"aaj ke message padho", "read screen today"},
            {"read today's messages", "read screen today"},
            {"today's messages", "read screen today"},
            {"todays messages", "read screen today"},
            // Screen reader verbatim (v4.9.66): explicit "read
            // everything exactly" -> "read screen verbatim". These
            // must come before the plain read-screen phrases.
            {"স্ক্রিনের সব লেখা পড়ো", "read screen verbatim"},
            {"হুবহু পড়ো", "read screen verbatim"},
            {"হুবহু স্ক্রিন পড়ো", "read screen verbatim"},
            {"স্ক্রিন হুবহু পড়ো", "read screen verbatim"},
            {"সব লেখা পড়ো", "read screen verbatim"},
            {"পুরোটা পড়ো", "read screen verbatim"},
            {"পুরো স্ক্রিন পড়ো", "read screen verbatim"},
            {"hubohu poro", "read screen verbatim"},
            {"sob lekha poro", "read screen verbatim"},
            {"purota poro", "read screen verbatim"},
            {"पूरा पढ़ो", "read screen verbatim"},
            {"सब पढ़ो", "read screen verbatim"},
            {"पूरा स्क्रीन पढ़ो", "read screen verbatim"},
            {"pura padho", "read screen verbatim"},
            {"sab padho", "read screen verbatim"},
            {"read everything", "read screen verbatim"},
            {"read all of it", "read screen verbatim"},
            {"read verbatim", "read screen verbatim"},
            {"read full screen", "read screen verbatim"},
            // Screen reader (v4.9.64): every phrasing -> "read screen".
            // Default is now simple-explain (v4.9.66).
            {"স্ক্রিনটা পড়ো", "read screen"},
            {"স্ক্রিন পড়ো", "read screen"},
            {"স্ক্রিনের লেখা পড়ো", "read screen"},
            {"স্ক্রিনে যা আছে পড়ো", "read screen"},
            {"screen ta poro", "read screen"},
            {"screen poro", "read screen"},
            {"screen er lekha poro", "read screen"},
            {"स्क्रीन पढ़ो", "read screen"},
            {"स्क्रीन पर पढ़ो", "read screen"},
            {"screen padho", "read screen"},
            {"read the screen", "read screen"},
            {"read this screen", "read screen"},
            {"read screen text", "read screen"},
            // Screen seeing (v4.9.87): look at the picture.
            {"স্ক্রিনে কী আছে দেখো", "see screen"},
            {"স্ক্রিনটা দেখো", "see screen"},
            {"ছবিটা দেখো", "see screen"},
            {"screen dekho", "see screen"},
            {"look at the screen", "see screen"},
            {"wi fi", "wifi"},
            {"whats app", "whatsapp"},
            {"what's app", "whatsapp"},
            {"whats up", "whatsapp"},
            {"u tube", "youtube"},
            {"face book", "facebook"},
            {"insta gram", "instagram"},
            {"flash light", "flashlight"},
            {"কটা বাজে", "time"},
            {"ক\u09DFটা বাজে", "time"},
            {"कितने बजे", "time"},
            {"कितने बजे हैं", "time"},
            {"গান চালাও", "play music"},
            {"গান শোনাও", "play music"},
            {"गाना चलाओ", "play music"},
            {"गाना सुनाओ", "play music"},
            {"টর্চ চালাও", "torch on"},
            {"টর্চ বন্ধ করো", "torch off"},
            {"ফ্ল্যাশলাইট চালাও", "flashlight on"},
            {"ফ্ল্যাশলাইট বন্ধ করো", "flashlight off"},
            {"फ्लैशलाइट चालू करो", "flashlight on"},
            {"टॉर्च चालू करो", "torch on"},
            {"टॉर्च बंद करो", "torch off"},
            {"কল করো", "call"},
            {"कॉल करो", "call"},
            {"মেসেজ করো", "whatsapp"},
            {"মেসেজ পাঠাও", "whatsapp"},
            {"मैसेज करो", "whatsapp"},
            {"मैसेज भेजो", "whatsapp"},
            {"call koro", "call"},
            {"call karo", "call"},
            {"বন্ধ করো", "off"},
            {"बंद करो", "off"},
            {"শুভ সকাল", "good morning"},
            {"शुभ प्रभात", "good morning"},
            {"শুভ রাত্রি", "good night"},
            {"शुभ रात्रि", "good night"},
            {"মনে রাখো", "remember"},
            {"মনে রেখো", "remember"},
            {"mone rakho", "remember"},
            {"mone rekho", "remember"},
            {"याद रखो", "remember"},
            {"याद रखना", "remember"},
            {"yaad rakho", "remember"},
            {"yaad rakhna", "remember"},
            {"মনে রেখেছো", "remember"},
            {"ভুলে যাও", "forget"},
            {"भूल जाओ", "forget"},
            {"ইউটিউবে", "youtube"},
            // (v4.9.47) Whole sentences Arif actually says - mapped
            // directly, so word order cannot break them.
            {"ইউটিউবে সার্চ করো", "youtube search"},
            {"ইউটিউব এ সার্চ করো", "youtube search"},
            {"youtube e search", "youtube search"},
            {"यूट्यूब पर सर्च करो", "youtube search"},
            {"লোকেশন অন করো", "location on"},
            {"লোকেশন চালু করো", "location on"},
            {"লোকেশন বন্ধ করো", "location off"},
            {"लोकेशन चालू करो", "location on"},
            {"लोकेशन बंद करो", "location off"},
            {"ওয়াইফাই অন করো", "wifi on"},
            {"ওয়াইফাই বন্ধ করো", "wifi off"},
            {"वाईफाई चालू करो", "wifi on"},
            {"वाईफाई बंद करो", "wifi off"},
            {"বন্ধ করে দাও", "off"},
            {"बंद कर दो", "off"},
            {"চালিয়ে দাও", "play"},
            {"করে দাও", ""},
            {"প্লে স্টোর", "play store"},
            {"प्ले स्टोर", "play store"},
            {"আমার ফোন কোথা\u09DF", "where is my phone"},
            {"मेरा फोन कहाँ है", "where is my phone"},
            {"ফোন কোথা\u09DF", "where is my phone"},
            {"ফোন লক করো", "lock phone"},
            {"फोन लॉक करो", "lock phone"},
            // (v4.9.48) "screen off" means lock the phone.
            {"স্ক্রিন অফ করো", "lock phone"},
            {"स्क्रीन बंद करो", "lock phone"},
            // (v4.9.50) Media + missed calls + screen recording.
            {"গান থামাও", "pause music"},
            {"गाना रोको", "pause music"},
            {"gaan thamau", "pause music"},
            {"পরের গান", "next song"},
            {"अगला गाना", "next song"},
            {"porer gaan", "next song"},
            {"আগের গান", "previous song"},
            {"पिछला गाना", "previous song"},
            {"ager gaan", "previous song"},
            {"গান আবার চালাও", "resume music"},
            {"কে কল করেছিল", "missed call"},
            {"মিসড কল", "missed call"},
            {"किसने कॉल किया", "missed call"},
            {"স্ক্রিন রেকর্ড করো", "screen record"},
            {"स्क्रीन रिकॉर्ड करो", "screen record"},
            {"রেকর্ড বন্ধ করো", "stop recording"},
            {"रिकॉर्ड बंद करो", "stop recording"},
            // (v4.9.51) Context follow-ups - "ওটাকে কল করো", "আর পরেরটা?".
            {"ওকে কল করো", "call it"},
            {"ওকে মেসেজ পাঠাও", "him whatsapp"},
            {"ओके कॉल करो", "call it"},
            {"পরেরটা", "next one"},
            {"আগেরটা", "previous one"},
            {"ওই গানটা আবার চালাও", "play it again"},
            {"আবার চালাও", "play it again"},
            {"ওটা খোলো", "open it"},
            {"ওটা আবার দেখাও", "search it again"},
            {"আর পরেরটা", "next one"},
            {"আর আগেরটা", "previous one"},
            {"হোমে যাও", "go home"},
            {"होम जाओ", "go home"},
            {"পিছনে যাও", "go back"},
            {"पीछे जाओ", "go back"},
            {"স্ক্রিনশট নাও", "screenshot"},
            {"डू नॉट डिस्टर्ब", "do not disturb"},
            {"ডু নট ডিস্টার্ব", "do not disturb"},
            {"স্ক্রল করো", "scroll down"},
            {"নিচে স্ক্রল", "scroll down"},
            {"উপরে স্ক্রল", "scroll up"},
            {"দ\u09DFা করে", ""},
    };

    // Single words: mishearings, Bengali/Hindi command and app words,
    // people (so "মাকে কল করো" finds the contact saved as "Maa"),
    // and filler verbs that are dropped.
    private static final String[][] NORMALIZE_WORDS = {
            // Misheard English.
            {"yutube", "youtube"}, {"utube", "youtube"}, {"wether", "weather"},
            {"whether", "weather"}, {"alram", "alarm"}, {"allarm", "alarm"},
            {"opne", "open"}, {"oppen", "open"}, {"timmer", "timer"},
            {"please", ""},
            // App names - Bengali.
            {"ইউটিউব", "youtube"}, {"হো\u09DFাটসঅ্যাপ", "whatsapp"}, {"হো\u09DFাটসাপ", "whatsapp"},
            {"ফেসবুক", "facebook"}, {"ইনস্টাগ্রাম", "instagram"}, {"ইনস্টা", "instagram"}, {"ইমো", "imo"},
            {"ক্রোম", "chrome"}, {"জিমেইল", "gmail"}, {"ম্যাপস", "maps"}, {"ম্যাপ", "maps"},
            {"টেলিগ্রাম", "telegram"}, {"স্পটিফাই", "spotify"}, {"নেটফ্লিক্স", "netflix"},
            {"ক্যামেরা", "camera"}, {"গ্যালারি", "gallery"}, {"সেটিংস", "settings"},
            {"ক্যালকুলেটর", "calculator"}, {"ঘ\u09DCি", "clock"},
            // App names - Hindi.
            {"यूट्यूब", "youtube"}, {"व्हाट्सएप", "whatsapp"}, {"व्हाट्सऐप", "whatsapp"},
            {"फेसबुक", "facebook"}, {"इंस्टाग्राम", "instagram"}, {"इंस्टा", "instagram"},
            {"क्रोम", "chrome"}, {"जीमेल", "gmail"}, {"मैप्स", "maps"}, {"मैप", "maps"},
            {"टेलीग्राम", "telegram"}, {"स्पॉटिफाई", "spotify"}, {"नेटफ्लिक्स", "netflix"},
            {"कैमरा", "camera"}, {"गैलरी", "gallery"}, {"सेटिंग्स", "settings"},
            {"कैलकुलेटर", "calculator"}, {"घ\u095Cी", "clock"},
            // Command words - Bengali.
            {"খোলো", "open"}, {"খুলো", "open"}, {"খোল", "open"},
            {"সম\u09DF", "time"}, {"তারিখ", "date"}, {"আবহাও\u09DFা", "weather"},
            {"খবর", "news"}, {"অ্যালার্ম", "alarm"}, {"এলার্ম", "alarm"}, {"আলার্ম", "alarm"}, {"টাইমার", "timer"},
            {"টর্চ", "torch"}, {"ফ্ল্যাশলাইট", "flashlight"},
            {"চালু", "on"}, {"বন্ধ", "off"}, {"কল", "call"},
            {"গান", "play music"}, {"হিসাব", "calculate"}, {"অনুবাদ", "translate"},
            {"রিমাইন্ডার", "remind"}, {"নোট", "note"}, {"জোকস", "joke"},
            {"ক্রিকেট", "cricket"}, {"সকাল", "am"}, {"সন্ধ্যা", "pm"},
            {"রাত", "pm"}, {"দুপুর", "pm"},
            {"মিনিট", "minute"}, {"মিনিটের", "minute"}, {"ঘণ্টা", "hour"},
            {"ঘণ্টার", "hour"}, {"সেকেন্ড", "second"}, {"সেকেন্ডের", "second"},
            {"মানে", "meaning"}, {"কি", ""},
            // (v4.9.46) "সার্চ" was missing - "ইউটিউবে X সার্চ করো"
            // never became "search", so YouTube search fell through.
            {"সার্চ", "search"}, {"খুঁজো", "search"}, {"খোঁজো", "search"}, {"খোঁজ", "search"},
            // (v4.9.50) Settings toggles + media words.
            {"হটস্পট", "hotspot"}, {"हॉटस्पॉट", "hotspot"},
            {"ডার্ক মোড", "dark mode"}, {"डार्क मोड", "dark mode"},
            {"ব্যাটারি সেভার", "battery saver"}, {"बैटरी सेवर", "battery saver"},
            {"ডেটা সেভার", "data saver"}, {"डेटा सेवर", "data saver"},
            {"থামাও", "pause"}, {"थामो", "pause"}, {"रोको", "pause"}, {"roko", "pause"}, {"thamau", "pause"},
            // (v4.9.51) Pronouns for context follow-ups ("ওটাকে কল করো").
            // Bare Bengali "ওকে" is left out - it also means "OK".
            {"ওটাকে", "it"}, {"ওনাকে", "him"}, {"তাকে", "him"}, {"এটাকে", "it"}, {"ওইটাকে", "it"},
            {"उसे", "him"}, {"उसको", "him"}, {"इसे", "it"},
            {"otake", "it"}, {"oke", "it"}, {"onake", "him"}, {"usko", "him"}, {"ise", "it"},
            // Command words - Hindi.
            {"खोलो", "open"}, {"खोल", "open"},
            {"समय", "time"}, {"तारीख", "date"}, {"मौसम", "weather"},
            {"खबर", "news"}, {"अलार्म", "alarm"}, {"टाइमर", "timer"},
            {"टॉर्च", "torch"}, {"फ्लैशलाइट", "flashlight"},
            {"चालू", "on"}, {"बंद", "off"}, {"कॉल", "call"},
            {"गाना", "play music"}, {"गाने", "play music"}, {"हिसाब", "calculate"},
            {"अनुवाद", "translate"}, {"रिमाइंडर", "remind"}, {"नोट", "note"},
            {"जोक", "joke"}, {"क्रिकेट", "cricket"}, {"सुबह", "am"}, {"शाम", "pm"},
            {"रात", "pm"}, {"दोपहर", "pm"},
            {"मिनट", "minute"}, {"मिनटों", "minute"}, {"घंटा", "hour"},
            {"घंटे", "hour"}, {"सेकंड", "second"},
            {"मतलब", "meaning"}, {"क्या", ""}, {"कृपया", ""},
            {"सर्च", "search"}, {"खोजो", "search"}, {"ढूंढो", "search"},
            // People - so "মাকে কল করো" finds the contact saved as "Maa".
            {"মা", "Maa"}, {"মাকে", "Maa"}, {"মাম্মি", "Mummy"}, {"বাবা", "Baba"},
            {"বাবাকে", "Baba"}, {"ভাই", "Bhai"}, {"ভাইকে", "Bhai"}, {"বোন", "Bon"},
            {"বোনকে", "Bon"}, {"দাদা", "Dada"}, {"দাদাকে", "Dada"}, {"দিদি", "Didi"},
            {"দিদিকে", "Didi"},
            {"माँ", "Maa"}, {"मम्मी", "Mummy"}, {"पापा", "Papa"}, {"पिताजी", "Papa"},
            {"भाई", "Bhai"}, {"बहन", "Behen"}, {"दादा", "Dada"}, {"दीदी", "Didi"},
            // Filler verbs - dropped.
            {"করো", ""}, {"দাও", ""}, {"পাঠাও", ""}, {"শোনাও", ""},
            {"करो", ""}, {"दो", ""}, {"भेजो", ""}, {"सुनाओ", ""},
            // More verb forms.
            {"খুলে", "open"}, {"খুলুন", "open"}, {"দেখাও", "open"}, {"জ্বালাও", "on"},
            {"নিভাও", "off"}, {"চালাও", "play"}, {"खोलिए", "open"}, {"दिखाओ", "open"}, {"जलाओ", "on"},
            {"बुझाओ", "off"}, {"चलाओ", "play"}, {"बताओ", ""}, {"कीजिए", ""}, {"दीजिए", ""},
            // Romanized Bengali/Hindi - when the recognizer writes Bengali in Latin letters.
            {"kholo", "open"}, {"khule", "open"}, {"khulo", "open"}, {"khol", "open"},
            {"shomoy", "time"}, {"somoy", "time"}, {"abhawa", "weather"},
            {"khobor", "news"}, {"ma", "Maa"}, {"maa", "Maa"}, {"maake", "Maa"},
            {"baba", "Baba"}, {"bhai", "Bhai"}, {"bon", "Bon"},
            {"dada", "Dada"}, {"didi", "Didi"}, {"koro", ""}, {"karo", ""}, {"dao", ""},
            {"daw", ""}, {"jalao", "on"}, {"nibhao", "off"}, {"dekhao", "open"},
            {"bolo", ""}, {"batao", ""},
            // Phone controls / device status.
            {"ভলিউম", "volume"}, {"আও\u09DFাজ", "volume"}, {"ब\u095Dाओ", "up"}, {"घटाओ", "down"},
            {"বা\u09DCাও", "up"}, {"কমাও", "down"},
            {"ব্যাটারি", "battery"}, {"बैटरी", "battery"},
            {"স্টোরেজ", "storage"}, {"स्टोरेज", "storage"},
            {"ব্রাইটনেস", "brightness"}, {"ब्राइटनेस", "brightness"},
            {"ও\u09DFাইফাই", "wifi"}, {"वाईफाई", "wifi"},
            {"ব্লুটুথ", "bluetooth"}, {"ब्लूटूथ", "bluetooth"},
            // (v4.9.46) Location + on/off words, so "লোকেশন অন করো"
            // becomes "location on" instead of falling through to chat.
            {"লোকেশন", "location"}, {"लोकेशन", "location"},
            {"অন", "on"}, {"অফ", "off"},
            // Camera.
            {"ছবি", "photo"}, {"সেলফি", "selfie"}, {"फोटो", "photo"}, {"सेल्फी", "selfie"},
            // Music control.
            {"gaan", "music"}, {"gaana", "music"}, {"bajao", "play"}, {"thamo", "pause"},
            {"porer", "next"}, {"ager", "previous"}, {"chalu", "on"}, {"bondho", "off"},
            {"chalao", "play"}, {"chala", "play"}, {"pe", ""}, {"karke", ""},
            {"ekbar", ""}, {"zara", ""}, {"thoda", ""},
            // (v4.9.46) Roman "search" forms.
            {"khojo", "search"}, {"khujo", "search"}, {"sarch", "search"}, {"dhoondo", "search"},
            // (v4.9.48) Roman "e" is the Bengali এ filler ("youtube e X
            // search") - it is not part of the query or the app name.
            {"e", ""},
            {"বাজাও", "play"}, {"থামাও", "pause"}, {"পরের", "next"}, {"আগের", "previous"},
            {"बजाओ", "play"}, {"रुको", "pause"}, {"अगला", "next"}, {"पिछला", "previous"},
            // Memory.
            {"হলো", "is"}, {"है", "is"}, {"নম্বর", "number"}, {"नंबर", "number"},
            {"কী", "what"},
            // More commands.
            {"লন্ডন", "london"}, {"লন্ডনে", "london"},
            {"ঢাকা", "dhaka"}, {"ঢাকা\u09DF", "dhaka"},
            {"দিল্লি", "delhi"}, {"দুবাই", "dubai"},
            {"টোকিও", "tokyo"}, {"প্যারিস", "paris"}, {"সিঙ্গাপুর", "singapore"},
            {"প্রতিদিন", "every day"}, {"रोज", "every day"},
            {"স্ক্রিনশট", "screenshot"}, {"स्क्रीनशॉट", "screenshot"},
            {"লক", "lock"}, {"लॉक", "lock"},
            {"সাইলেন্ট", "silent"}, {"साइलेंट", "silent"},
            {"ভাইব্রেট", "vibrate"}, {"वाइब्रेट", "vibrate"},
            {"পাসও\u09DFার্ড", "password"}, {"पासवर्ड", "password"},
            {"ক\u09DFেন", "coin"}, {"सिक्का", "coin"},
            {"ছক্কা", "dice"}, {"पासा", "dice"},
            {"আইপি", "ip"}, {"आईपी", "ip"},
            {"স্টপও\u09DFাচ", "stopwatch"}, {"स्टॉपवॉच", "stopwatch"},
            {"নোটিফিকেশন", "notifications"}, {"नोटिफिकेशन", "notifications"},
            {"স্ক্রল", "scroll"}, {"स्क्रॉल", "scroll"},
            {"এসওএস", "sos"},

    };

    // Apps known by package name, for fuzzy matching of misheard names.
    private static final String[] KNOWN_APP_NAMES = {"youtube", "whatsapp", "facebook", "instagram",
            "chrome", "gmail", "maps", "play store", "telegram", "spotify", "snapchat", "imo",
            "twitter", "x", "tiktok", "netflix", "camera", "gallery", "settings",
            "clock", "calculator"};

    // Bengali written in Latin letters - the recognizer on many phones
    // writes Bengali this way even when Bengali is selected ("ami banglai
    // kotha bolbo"). Two or more of these words = the user speaks Bengali.
    private static final String[] ROMAN_BN = {"ami", "tumi", "se", "amra", "tomra", "kotha",
            "katha", "bolbo", "bolbe", "bolo", "bol", "bolchi", "bolchhi", "korbo", "korbe",
            "korchi", "dao", "daw", "debo", "dibo", "chai", "chao", "jabo", "jabe", "asbo",
            "asbe", "khabo", "khabe", "ghum", "uthbo", "shomoy", "somoy", "ekhon", "akhon",
            "kal", "aj", "aaj", "bhalo", "valo", "kharap", "kemon", "keman", "koto", "keno",
            "kothay", "kothai", "amar", "tomar", "amader", "tomader", "tar", "tader", "eta",
            "ota", "ebong", "kintu", "jodi", "tahole", "pore", "age", "bashay", "barite",
            "kholo", "khule", "shono", "dekhao", "chalu", "bondho", "bajao", "thamo", "cholo",
            "jachhi", "aschhi", "parbo", "parbe", "pari", "paro", "parchi", "hochhe", "hocche",
            "hobe", "holo", "chilo", "ache", "achhe", "nei", "thik", "bhul", "moja", "hashi",
            "prem", "bondhu", "maa", "baba", "bhai", "bon", "dada", "didi", "bhat", "mach",
            "mangsho", "cha", "jol", "pani", "khawa", "khabar", "kaj", "pora", "lekha",
            "school", "college", "office", "bazaar", "dokan", "rasta", "gari", "train",
            "taka", "poisha", "daam", "bangla", "banglai", "hindi", "phool", "ful", "bal",
            "chuke", "fal", "na"};

    private static final String[] ROMAN_HI = {"main", "tum", "aap", "kya", "kaise", "kahan",
            "kab", "kyun", "mera", "tumhara", "hamara", "aaj", "kal", "abhi", "accha", "acha",
            "bura", "kitna", "kaisa", "bolo", "bol", "karo", "jao", "aao", "khao", "so", "utho",
            "ghar", "paise", "kaam", "baat", "batao", "sunao", "dekho", "khol", "chalu", "band",
            "gaana", "gana", "bajao", "ruko", "chalo", "ja", "aa", "hai", "tha", "hoga",
            "hain", "nahi", "haan", "thik", "galat", "dost", "maa", "papa", "bhai", "behen",
            "dada", "didi", "pani", "khana", "chai", "bhaiya", "arre", "yaar", "bilkul",
            "zaroor", "shayad", "matlab", "kyunki", "lekin", "phir", "pehle", "baad",
            "andar", "bahar"};

    /** 0 = English, 1 = Bengali, 2 = Hindi - from the script used. */

    private static int detectLang(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return 1;
            if (c >= '\u0900' && c <= '\u097F') return 2;
        }
        return 0;
    }

    /** 0 = English, 1 = Bengali, 2 = Hindi - also catches Bengali/Hindi
     * written in Latin letters, which is what the recognizer often returns. */
    public static int detectSpokenLang(String text) {
        int script = detectLang(text);
        if (script != 0) return script;
        String[] ws = text.toLowerCase(Locale.ENGLISH).split("\\s+");
        int bn = 0, hi = 0;
        for (String w : ws) {
            for (String b : ROMAN_BN) if (w.equals(b)) { bn++; break; }
            for (String h : ROMAN_HI) if (w.equals(h)) { hi++; break; }
        }
        if (bn >= 2) return 1;
        if (hi >= 2) return 2;
        return 0;
    }

    /** The reply language the user chose in Settings (voice_lang):
     * 0 = English, 1 = Bengali, 2 = Hindi. Settings wins for ALL chat -
     * if Bengali is selected, every reply is in Bengali; if English is
     * selected, every reply is in English. */
    public static int getPreferredLang(Context ctx) {
        String v = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("voice_lang", "en-IN");
        if ("bn-IN".equals(v)) return 1;
        if ("hi-IN".equals(v)) return 2;
        return 0;
    }

    /** System prompt for Gemini / free AI: answer in the Settings language. */
    public static String aiSystemPrompt(Context ctx, String text) {
        String base = "You are Black Mask AI, a helpful personal AI assistant built by Arif. "
                + "Keep replies short and useful."
                // Mood-aware talk (v4.9.74): tone follows a fresh mood.
                + BrainStrong.moodToneNote(ctx);
        int lang = getPreferredLang(ctx);
        if (lang == 1) return base + " Reply in Bengali script (বাংলা), in a friendly tone.";
        if (lang == 2) return base + " Reply in Hindi (Devanagari script), in a friendly tone.";
        return base + " Reply in English.";
    }

    /** What to say when the free AI cannot be reached - in the Settings language. */
    public static String aiFailMessage(Context ctx, String text) {
        int lang = getPreferredLang(ctx);
        // (v4.9.43) Offline brain: say plainly that the net is off and
        // the phone's own jobs still work - instead of a generic AI error.
        if (!isOnline(ctx)) {
            if (lang == 1) return "নেট বন্ধ আছে — তাই এখন শুধু ফোনের কাজগুলো করতে পারবো: কল করা, অ্যাপ খোলা, ফ্ল্যাশলাইট, রিমাইন্ডার, SMS। নেট চালু করলে আবার সব হবে।";
            if (lang == 2) return "नेट बंद है — इसलिए अभी सिर्फ फोन के काम कर सकता हूँ: कॉल, ऐप खोलना, फ्लैशलाइट, रिमाइंडर, SMS। नेट चालू करते ही सब होगा।";
            return "The net is off — right now I can only do the phone's own jobs: calls, opening apps, flashlight, reminders, SMS. Turn the net on and everything works again.";
        }
        if (lang == 1) return "এখন ফ্রি AI-এর সাথে যোগাযোগ হচ্ছে না। অ্যাপে তোমার ফ্রি Gemini API key দিলে আরও ভালো উত্তর পাবে, অথবা আবার চেষ্টা করো।";
        if (lang == 2) return "अभी फ्री AI से संपर्क नहीं हो रहा। ऐप में अपनी फ्री Gemini API key डालने पर बेहतर जवाब मिलेगा, या फिर से कोशिश करो।";
        return "I could not reach the free AI right now. Add your free Gemini API key in the app for the best chat, or try again.";
    }

    /** Reply in the language the user spoke. */
    private static String loc(int lang, String en, String bn, String hi) {
        if (lang == 1) return bn;
        if (lang == 2) return hi;
        return en;
    }

    /** Fix what the recognizer (or the user) got slightly wrong, and turn
     * Bengali / Hindi commands into the same English form the dispatcher knows.
     * Bengali and Hindi put the verb last ("youtube kholo", "Maa ke call karo"),
     * so the verb is moved to the front. */
    private static String normalizeCommand(String raw) {
        // NFC first: the recognizer and the tables must use the same form
        // for letters like য় / ড় (composed vs base + nukta).
        String s = " " + Normalizer.normalize(raw, Normalizer.Form.NFC).toLowerCase(Locale.ENGLISH).trim() + " ";
        // Bengali + Devanagari digits -> 0-9.
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u09E6' && c <= '\u09EF') digits.append((char) ('0' + (c - '\u09E6')));
            else if (c >= '\u0966' && c <= '\u096F') digits.append((char) ('0' + (c - '\u0966')));
            else digits.append(c);
        }
        s = digits.toString();
        // "Wi-Fi" -> "wifi": a hyphen broke every contains() check, so
        // "Wi-Fi on" fell through to the AI instead of the WiFi branch.
        s = s.replace("-", "");
        // (v4.9.51) "আর পরেরটা?" - punctuation breaks whole-word phrase
        // matches, so drop it before matching.
        s = s.replaceAll("[?!।,]", " ");
        // Phrases first (multi-word), then single words. Space padding keeps
        // the matches whole-word only, in any script.
        for (String[] p : NORMALIZE_PHRASES) s = s.replace(" " + p[0] + " ", " " + p[1] + " ");
        for (String[] p : NORMALIZE_WORDS) s = s.replace(" " + p[0] + " ", " " + p[1] + " ");
        s = s.replaceAll(" +", " ").trim();
        // Fuzzy: fix a Bengali/Hindi word heard one or two letters wrong.
        String[] parts = s.split(" ");
        StringBuilder fixed = new StringBuilder();
        for (String w : parts) {
            String rep = fuzzyWord(w);
            fixed.append(rep != null ? rep : w).append(' ');
        }
        s = fixed.toString().replaceAll(" +", " ").trim();
        // Verb-final order: "youtube open" -> "open youtube", "Maa call" -> "call Maa".
        if (s.endsWith(" open")) s = "open " + s.substring(0, s.length() - 5).trim();
        else if (s.endsWith(" play")) s = "play " + s.substring(0, s.length() - 5).trim();
        else if (s.endsWith(" call")) {
            String before = dropFillers(s.substring(0, s.length() - 5).trim());
            if (!before.isEmpty()) s = "call " + before;
        } else if (s.endsWith(" meaning")) s = "meaning of " + s.substring(0, s.length() - 8).trim();
        // (v4.9.46) "X search" -> "search X", so "অরিজিৎ সিং সার্চ করো"
        // works locally. Guarded: a sentence that already starts with
        // play/open/call keeps its verb ("গান সার্চ করো" still plays).
        else if (s.endsWith(" search") && !s.startsWith("play ")
                && !s.startsWith("open ") && !s.startsWith("call ")) {
            s = "search " + s.substring(0, s.length() - 7).trim();
        }
        return s;
    }

    /** Drop filler words ("আমার", "কে", "please") from a name. */
    private static String dropFillers(String s) {
        String f = " " + s + " ";
        for (String w : new String[]{"আমার", "কে", "আমাকে", "একটা", "একটি", "একটু", "একবার", "please", "দ\u09DFা করে", "मुझे", "को", "कृपया", "जरा", "थो\u095Cा", "थोड़ा",
                "ke", "ko", "mein", "se", "ek", "baar", "koro", "kar"}) {
            f = f.replace(" " + w + " ", " ");
        }
        return f.replaceAll(" +", " ").trim();
    }

    /** True when the word is written in Bengali or Devanagari script. */
    private static boolean hasIndicScript(String w) {
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if ((c >= '\u0980' && c <= '\u09FF') || (c >= '\u0900' && c <= '\u097F')) return true;
        }
        return false;
    }

    /** Bengali/Hindi word with dependent vowel signs and virama stripped -
     * the consonant skeleton, which the recognizer usually gets right even
     * when it drops a vowel sign ("ইউটুব" and "ইউটিউব" share one). */
    private static String skeleton(String w) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if ((c >= '\u0981' && c <= '\u0983') || (c >= '\u09BE' && c <= '\u09CC')
                    || c == '\u09CD'
                    || (c >= '\u0901' && c <= '\u0902') || (c >= '\u093E' && c <= '\u094C')
                    || c == '\u094D') continue;
            sb.append(c);
        }
        return sb.toString();
    }

    /** A Bengali/Hindi word the recognizer heard slightly wrong
     * ("ইউটুব" for "ইউটিউব") - returns what it should have been, or null.
     * Skeletons must match closely, so "ফোনে" (phone) never becomes
     * "মানে" (meaning), and English words never change. */
    private static String fuzzyWord(String w) {
        if (!hasIndicScript(w) || w.length() < 4) return null;
        String sk = skeleton(w);
        if (sk.length() < 4) return null;
        for (String[] p : NORMALIZE_WORDS) {
            String key = p[0];
            if (key.length() >= 4 && hasIndicScript(key)) {
                String ksk = skeleton(key);
                if (ksk.length() >= 4 && levenshtein(sk, ksk) <= 1) return p[1];
            }
        }
        return null;
    }

    /** True when the current utterance was SPOKEN (recognizer or
     *  Live relay), false when typed / canonical. Spoken reminders
     *  get a confirmation readback before saving (v4.9.83, Arif:
     *  "মনে করানোটা ভুলভাল শুনছে এবং ভুল দিচ্ছে মেমোরিতে") - typed
     *  text is exact, so it saves straight away. */
    static boolean voiceInput = false;

    public static boolean handle(Context ctx, String text, Reply reply) {
        boolean voice = text != null && text.startsWith("\u0001VOICE:");
        if (voice) text = text.substring(7);
        boolean prev = voiceInput;
        voiceInput = voice;
        try {
            return handleInner(ctx, text, reply);
        } finally {
            voiceInput = prev;
        }
    }

    /** Returns true if the text was a local command (handled here). */
    private static boolean handleInner(Context ctx, String text, Reply reply) {
        // Reply language = what the user chose in Settings (voice_lang).
        // Input script = what they actually typed (for names and messages).
        int lang = getPreferredLang(ctx);
        // Strong brain (v4.9.74): mood + habit category are noted
        // from every utterance, never consuming it.
        BrainStrong.noteUtterance(ctx, text);
        // Powerful brain (v4.9.78): low-confidence intent asks one
        // short clarifying question in his language.
        if (text != null && text.startsWith("\u0001ASK:")) {
            reply.say(text.substring(5));
            return true;
        }
        int inputLang = detectLang(text);
        String nt = normalizeCommand(text);
        String src = inputLang == 0 ? text : nt;
        String t = nt.toLowerCase(Locale.ENGLISH).trim();

        // Pending contact choice (v4.9.69): we asked "Rahim, or Rahim
        // Bhai?" because the name match was close/weak - this utterance
        // may be the answer (yes / no / a name / first / second).
        // Checked before everything so the answer is never swallowed
        // by another branch; a fresh command clears the question.
        // Alias teach (v4.9.70): "দিদি মানে বুজন" / "মনে রাখো দিদি
        // মানে বুজন" - the spoken word is learned for that contact, so
        // "দিদিকে কল করো" dials Bújàñ next time. Before the pending
        // question (it may BE the correction) and before the memory
        // handler, which would otherwise save it as a note.
        if (handleAliasTeach(ctx, text, lang, reply)) return true;

        // Reminder / alarm (v4.9.80): Bengali phrasings ("২ মিনিট পর
        // মনে করিয়ে দিও", "এলার্ম দাও সকাল ৬টায়") used to fall
        // through to AI chat - nothing scheduled, nothing saved.
        // Checked early so pending email/song/doctor states and
        // taught triggers can never steal them.
        if (handleReminderAlarm(ctx, text, lang, reply)) return true;

        // Screen Agent pending (v4.9.96): his হ্যাঁ/না to the agent
        // offer or a safety gate (send/pay/delete/call), or his
        // answer to an agent question. Before email pending so a
        // bare হ্যাঁ is never stolen by the wrong flow.
        if (ScreenAgent.handlePending(ctx, text, lang,
                detectStyle(text, lang), reply)) return true;

        // Screen Agent mid-task correction (v4.9.97): "ওটা নয়
        // নিচেরটা" while it runs interrupts the plan before the
        // next tap. Learned-work list/delete also lives here.
        if (ScreenAgent.handleCorrection(ctx, text, lang,
                detectStyle(text, lang), reply)) return true;
        if (ScreenAgent.handleLearnedCommand(ctx, text, lang,
                detectStyle(text, lang), reply)) return true;

        // Company email multi-turn (v4.9.71): answers to "কোন
        // কোম্পানি, কী সমস্যা?" / address yes-no / "পাঠাও" must be
        // consumed before any other branch sees a bare "হ্যাঁ".
        if (CompanyEmail.handlePending(ctx, text, reply)) return true;

        // Song lyrics line (v4.9.71, no-key route): the utterance
        // after "গানটার এক লাইন বলো" is the lyric line.
        if (SongRecognizer.handlePendingLyrics(ctx, text, reply)) return true;
        if (SongRecognizer.handlePendingYoutube(ctx, text, reply)) return true;

        // Phone doctor follow-up (v4.9.78): the problem description
        // after "আমার মোবাইলে সমস্যা".
        if (PhoneDoctor.handlePending(ctx, text, reply)) return true;

        // Screen Agent (v4.9.96): "এটা করে দাও: <কাজ>" - sees the
        // screen, thinks, taps step by step in any app. Safety
        // gates inside ask his হ্যাঁ before send/pay/delete/call.
        String agentTask = ScreenAgent.agentTask(text);
        if (agentTask != null) {
            ScreenAgent.start(ctx, agentTask, lang,
                    detectStyle(text, lang), reply);
            return true;
        }

        if (handlePendingContact(ctx, text, t, lang, reply)) return true;

        // Number-dictation calling (v4.9.70): "কল করো নয় আট সাত ..."
        // dials the spoken digits themselves - no contact name needed,
        // so a stylized saved name can never block the call. A
        // wrong-length number is reported, never dialed.
        DigitCallParser.Result digitCall = DigitCallParser.parse(text);
        if (digitCall.attempt) {
            if (digitCall.valid) {
                placeCallNumber(ctx, digitCall.dial,
                        "Calling " + digitCall.grouped + ".",
                        digitCall.grouped + " নম্বরে কল করছি।",
                        digitCall.grouped + " नंबर पर कॉल कर रहा हूँ।",
                        lang, reply);
            } else {
                reply.say(loc(lang,
                        "I heard " + digitCall.digits.length() + " digits. "
                                + "Say the full 10-digit number again, slowly.",
                        "আমি " + digitCall.digits.length() + "টা অঙ্ক শুনেছি। "
                                + "পুরো ১০ অঙ্কের নম্বরটা আবার ধীরে বলো।",
                        "मैंने " + digitCall.digits.length() + " अंक सुने। "
                                + "पूरा 10 अंक का नंबर फिर से धीरे बोलो।"));
            }
            return true;
        }

        // Save from screen (v4.9.67): "স্ক্রিন থেকে মনে রাখো" / bare
        // "এটা মনে রাখো" with NO spoken content saves what is on the
        // screen. Checked before the memory handler, which would
        // otherwise ask "কী মনে রাখবো?". With content ("এটা মনে
        // রাখো তো 2447") screenSaveTarget returns null and the
        // v4.9.61 spoken-content save runs exactly as before.
        String saveTarget = screenSaveTarget(text);
        if (saveTarget != null) {
            saveFromScreen(ctx, lang, reply, detectStyle(text, lang), saveTarget);
            return true;
        }

        // Memories first (v4.9.61): free-form "এটা মনে রাখো তো 2447"
        // used to miss every branch (or land in a separate one-off note),
        // so nothing appeared on the Memories page. Handle save / list /
        // search / forget on the original wording before anything else.
        // Date event with "মনে রাখো" (v4.9.75): "কাল সকাল ১০টায় বিয়ে
        // বাড়ি যেতে হবে, মনে রাখো" must save AND set an auto-reminder,
        // not land as a plain note in the memory handler below.
        if (looksLikeDateEvent(text)
                && smartMemoryCapture(ctx, text, lang, reply)) return true;

        if (handleMemoryCommand(ctx, text, lang, reply)) return true;

        // Screen reader (v4.9.64): "স্ক্রিনটা পড়ো" reads the current
        // screen aloud. Before multi-step so its words are never
        // split, and before everything else so no other branch
        // (search / play / message) can swallow it.
        String rawLow = text.toLowerCase(Locale.ENGLISH).trim();
        // Stop FIRST (v4.9.65): "পড়া বন্ধ করো" contains the read
        // words, so checking read-screen first restarted reading
        // instead of stopping it. Any stop word, in any path
        // (voice, typed, Live run_command), while speech/reading
        // is active stops everything immediately.
        if (isStopWord(text) && (speechOrReadingActive() || SongRecognizer.isActive()
                || DangerAlarm.isPlaying() || isRinging()
                || ReminderAlert.isSpeaking() || ScreenAgent.isActive()
                || NetworkAutoOn.jobActive(ctx))) {
            screenReadGeneration++;
            ScreenAgent.cancel();
            ScreenVision.cancel();
            SongRecognizer.cancel();
            if (DangerAlarm.isAntiTheftMode()) {
                // Voice cannot silence the anti-theft siren, but
                // থামো stops the auto-tap jobs instantly (v4.9.91).
                NetworkAutoOn.cancel(ctx, "voice");
                reply.say(loc(lang,
                        "Taps stopped. The anti-theft siren stops only with the correct PIN.",
                        "ট্যাপ থামলাম। অ্যান্টি-থেফট সাইরেন শুধু সঠিক PIN দিলেই থামবে।",
                        "टैप रुक गया। एंटी-थेफ्ट सायरन सिर्फ सही PIN से रुकेगा।"));
                return true;
            }
            NetworkAutoOn.cancel(ctx, "voice");
            DangerAlarm.stop();
            ReminderAlert.stop();
            stopRing();
            boolean wasLive = liveReadingActive;
            screenReadingActive = false;
            liveReadingActive = false;
            JarvisService.stopSpeaking(ctx);
            JarvisService.flushLivePlayback();
            if (liveToolCallInProgress) {
                reply.say("Stopped reading. Say only: থামলাম।");
            } else if (wasLive && JarvisService.liveRunning) {
                reply.say(loc(lang, "Okay, stopped.", "ঠিক আছে, থামলাম।",
                        "ठीक है, रुक गया।"));
            } else {
                reply.say(loc(lang, "Okay, stopped.", "ঠিক আছে, থামলাম।",
                        "ठीक है, रुक गया।"));
            }
            return true;
        }
        // Reply draft from screen (v4.9.67): "এটার উত্তর দাও" types
        // a drafted reply into the chat box - never sends it.
        if (isReplyDraftAsk(text, rawLow, t)) {
            draftReplyFromScreen(ctx, lang, reply, text, detectStyle(text, lang));
            return true;
        }
        // Screen seeing (v4.9.87): "স্ক্রিনে কী আছে দেখো / ছবিটা
        // দেখো" LOOKS at the picture/video on screen (Gemini
        // vision), alongside the text reader. Before screen Q&A
        // so "স্ক্রিনে কী আছে দেখো" is not answered from text only.
        if (ScreenVision.isSeeAsk(text, rawLow, t)) {
            ScreenVision.start(ctx, lang, detectStyle(text, lang), reply, text);
            return true;
        }
        // Screen Q&A (v4.9.67): "স্ক্রিনে কে কী বলেছে?" answered from
        // the screen text only. Before read-screen so a question
        // about the screen is not turned into a full reading.
        if (isScreenQuestion(text, rawLow, t)) {
            answerScreenQuestion(ctx, lang, reply, text, detectStyle(text, lang));
            return true;
        }
        boolean verbatim = isVerbatimAsk(text, rawLow, t);
        int scope = detectReadScope(text, rawLow, t);
        boolean readScreen = t.equals("read screen") || t.startsWith("read screen ")
                || t.equals("read screen verbatim") || scope != 0
                || verbatim
                || (text.contains("স্ক্রিন") && text.contains("পড়"))
                || (text.contains("स्क्रीन") && text.contains("पढ़"))
                || (rawLow.contains("screen")
                    && (rawLow.contains("poro") || rawLow.contains("padho")
                        || rawLow.contains("read")));
        if (readScreen) {
            readScreenAloud(ctx, lang, reply, verbatim,
                    detectStyle(text, lang), scope);
            return true;
        }
        // Danger alarm (v4.9.72): separate siren, loud even when
        // the phone is silent. Before the alarm-clock branch below
        // (which would ask for a time) and before multi-step.
        if (isDangerAlarmAsk(text, rawLow, t)) {
            DangerAlarm.start(ctx);
            reply.say(loc(lang, "Danger alarm sounding. Say stop to silence it.",
                    "ডেঞ্জার অ্যালার্ম বাজছে। থামাতে বলো থামো।",
                    "खतरे का अलार्म बज रहा है। रोकने के लिए रुको बोलो।"));
            return true;
        }
        // Song recognition (v4.9.71): "কোন গান বাজছে?" listens and
        // identifies. Before multi-step / play so "গান" words are
        // never turned into playing a song.
        if (SongRecognizer.isSongAsk(text, rawLow)) {
            boolean tune = text.contains("রিংটোন") || text.contains("সুর")
                    || rawLow.contains("ringtone") || rawLow.contains("tune")
                    || text.contains("रिंगटोन") || text.contains("धुन");
            SongRecognizer.start(ctx, detectStyle(text, lang), reply, tune);
            return true;
        }
        // Company email (v4.9.71): "Jio কোম্পানিকে ইমেইল পাঠাও,
        // আমার নেট কাজ করছে না" - finds the official email,
        // confirms with Arif, drafts, sends only on his "পাঠাও".
        if (CompanyEmail.isEmailAsk(text, rawLow)) {
            CompanyEmail.start(ctx, text, detectStyle(text, lang), reply);
            return true;
        }
        // Phone problem solver (v4.9.78): "আমার মোবাইলে নেট চলছে
        // না" - diagnose, open the exact settings page, guide him.
        if (PhoneDoctor.isProblemAsk(text, rawLow)) {
            PhoneDoctor.start(ctx, text, detectStyle(text, lang), reply);
            return true;
        }
        // Settings navigation (v4.9.86): "About phone-এ যাও" /
        // "ব্যাটারি সেটিং-এ যাও" - the doctor taps through itself
        // instead of telling him to go. A plain toggle ask has no
        // nav verb and still reaches the switch branch below.
        if (PhoneDoctor.isNavAsk(text, rawLow)) {
            PhoneDoctor.startNavAsk(ctx, text, detectStyle(text, lang), reply);
            return true;
        }
        // Advanced brain (v4.9.73): scheduled plan / conversation
        // recall / day plan. Before multi-step so a plan's "আর" is
        // never split into immediate steps, and before the alarm /
        // reminder branches so "কাল সকাল ৬টায় জাগিয়ে..." is a plan,
        // not a single alarm.
        // Strong brain (v4.9.74): taught commands, habit offer
        // yes/no, message summary, mood talk. After the memory
        // handler + stop safeguard above (a taught trigger can
        // never hijack থামো / মনে রাখো), before BrainAdvance.
        if (BrainStrong.handle(ctx, text, lang, reply)) return true;
        if (BrainAdvance.handle(ctx, text, lang, reply)) return true;

        // Multi-step (v4.9.50): "wifi on তারপর youtube খোলো" runs both,
        // in order. Skipped for message commands - their text may
        // contain a connector word ("আর") that is not a step.
        if (!t.startsWith("sms ") && !t.startsWith("text ") && !t.startsWith("whatsapp ") && !t.startsWith("message ")) {
            String[] steps = splitMultiStep(t);
            if (steps.length > 1) {
                runMultiStep(ctx, steps, reply, lang);
                return true;
            }
        }

        // Context follow-ups (v4.9.51): "ওটাকে কল করো" / "আর পরেরটা?" -
        // resolve a pronoun to the last contact, song, app or search,
        // then run the full command.
        String resolved = resolveContext(ctx, t);
        if (resolved != null && !resolved.equals(t)) {
            return handle(ctx, resolved, reply);
        }

        // World clock: "time in london" / "লন্ডনে সম\u09DF কত".
        if (t.contains("time")) {
            for (Map.Entry<String, String> e : CITY_TIMEZONES.entrySet()) {
                if (t.contains(e.getKey())) {
                    SimpleDateFormat f = new SimpleDateFormat("hh:mm a", Locale.ENGLISH);
                    f.setTimeZone(TimeZone.getTimeZone(e.getValue()));
                    String when = f.format(new Date());
                    String cap = e.getKey().substring(0, 1).toUpperCase(Locale.ENGLISH) + e.getKey().substring(1);
                    reply.say(loc(lang, "It is " + when + " in " + cap + ".",
                            cap + "-এ এখন " + when + "।", cap + " में अभी " + when + " है।"));
                    return true;
                }
            }
        }

        if (t.contains("time")) {
            String now = new SimpleDateFormat("hh:mm a, dd MMM yyyy", Locale.getDefault()).format(new Date());
            reply.say(loc(lang, "It is " + now + ".", "এখন " + now + "।", "अभी " + now + " है।"));
            return true;
        }
        if (t.contains("date") || t.contains("day is")) {
            String d = new SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.getDefault()).format(new Date());
            reply.say(loc(lang, "Today is " + d + ".", "আজ " + d + "।", "आज " + d + " है।"));
            return true;
        }
        if (t.contains("weather")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for the weather.", "নেট বন্ধ আছে। আবহাওয়া জানতে নেট চালু করো।", "नेट बंद है। मौसम जानने के लिए नेट चालू करो।")); return true; }
            reply.say(loc(lang, "Checking the weather...", "আবহাও\u09DFা দেখছি...", "मौसम देख रहा हूँ..."));
            new Thread(() -> reply.say(fetchWeather(lang))).start();
            return true;
        }
        if (t.contains("news") || t.contains("headline")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for the news.", "নেট বন্ধ আছে। খবর শুনতে নেট চালু করো।", "नेट बंद है। खबर सुनने के लिए नेट चालू करो।")); return true; }
            reply.say(loc(lang, "Fetching today's headlines...", "আজকের খবর আনছি...", "आज की खबरें ला रहा हूँ..."));
            new Thread(() -> reply.say(fetchNews(lang))).start();
            return true;
        }
        if (t.contains("cricket") || t.contains("live score")) {
            openUrl(ctx, "https://www.espncricinfo.com/live-cricket-score");
            reply.say(loc(lang, "Opening live cricket scores.", "লাইভ ক্রিকেট স্কোর খুলছি।", "लाइव क्रिकेट स्कोर खोल रहा हूँ।"));
            return true;
        }
        if (t.contains("joke")) {
            if (!isOnline(ctx)) { reply.say(JOKES[random.nextInt(JOKES.length)]); return true; }
            new Thread(() -> {
                String j = fetchJoke();
                reply.say(j != null ? j : JOKES[random.nextInt(JOKES.length)]);
            }).start();
            return true;
        }
        // Free no-key APIs, one after another - same as the WhatsApp bot.
        if (t.contains("bitcoin") || t.contains("btc") || t.contains("crypto")
                || t.contains("ethereum") || t.contains("dogecoin") || t.contains("solana")
                || t.contains("xrp") || t.contains("litecoin")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for crypto prices.", "নেট বন্ধ আছে। ক্রিপ্টোর দাম জানতে নেট চালু করো।", "नेट बंद है। क्रिप्टो दाम जानने के लिए नेट चालू करो।")); return true; }
            final String coin = coinId(t);
            reply.say(loc(lang, "Checking crypto prices...", "ক্রিপ্টোর দাম দেখছি...", "क्रिप्टो दाम देख रहा हूँ..."));
            new Thread(() -> reply.say(fetchCrypto(coin))).start();
            return true;
        }
        if (t.startsWith("convert ") || t.contains(" convert ")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net to convert currency.", "নেট বন্ধ আছে। টাকা বদলাতে নেট চালু করো।", "नेट बंद है। पैसे बदलने के लिए नेट चालू करो।")); return true; }
            Matcher cm = Pattern.compile("\\b(usd|inr|eur|gbp|bdt|aed|jpy|aud|cad|sgd|chf|cny|krw|rub|try|zar|nzd|thb|myr|idr|php|pkr|npr|lkr)\\b").matcher(t);
            List<String> found = new ArrayList<>();
            while (cm.find()) found.add(cm.group(1).toUpperCase(Locale.ENGLISH));
            Matcher am = Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(t);
            double amount = am.find() ? Double.parseDouble(am.group(1)) : 1;
            if (found.isEmpty()) {
                reply.say(loc(lang, "Say it like: convert 100 usd to inr.", "এভাবে বলো: ১০০ ডলার টাকায় কত।", "ऐसे बोलो: 100 डॉलर रुपये में कितना।"));
            } else {
                final String from = found.get(0);
                final String to = found.size() > 1 ? found.get(1) : (from.equals("INR") ? "USD" : "INR");
                final double amt = amount;
                reply.say(loc(lang, "Converting...", "বদলাচ্ছি...", "बदल रहा हूँ..."));
                new Thread(() -> reply.say(fetchCurrency(amt, from, to))).start();
            }
            return true;
        }
        if (t.startsWith("meaning of ") || t.startsWith("meaning ") || t.startsWith("define ") || t.startsWith("definition of ")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for meanings.", "নেট বন্ধ আছে। মানে জানতে নেট চালু করো।", "नेट बंद है। मतलब जानने के लिए नेट चालू करो।")); return true; }
            String word = src.replaceFirst("(?i)^(meaning of|meaning|define|definition of)\\s+", "").trim().split("\\s+")[0].replaceAll("[^a-zA-Z-]", "");
            if (word.isEmpty()) { reply.say(loc(lang, "Say it like: meaning of hello.", "এভাবে বলো: hello মানে কী।", "ऐसे बोलो: hello का मतलब क्या।")); return true; }
            final String w = word.toLowerCase(Locale.ENGLISH);
            reply.say("Looking up " + w + "...");
            new Thread(() -> reply.say(fetchMeaning(w))).start();
            return true;
        }
        if (t.contains("tell me a fact") || t.startsWith("fact") || t.contains("random fact") || t.contains("interesting fact")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for facts.", "নেট বন্ধ আছে। মজার তথ্য শুনতে নেট চালু করো।", "नेट बंद है। मज़ेदार बात सुनने के लिए नेट चालू करो।")); return true; }
            new Thread(() -> reply.say(fetchFact())).start();
            return true;
        }
        if (t.contains("quote") || t.contains("motivat") || t.contains("inspire me")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for quotes.", "নেট বন্ধ আছে। উক্তি শুনতে নেট চালু করো।", "नेट बंद है। कहावत सुनने के लिए नेट चालू करो।")); return true; }
            new Thread(() -> reply.say(fetchQuote())).start();
            return true;
        }
        if (t.contains("advice")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for advice.", "নেট বন্ধ আছে। পরামর্শ শুনতে নেট চালু করো।", "नेट बंद है। सलाह सुनने के लिए नेट चालू करो।")); return true; }
            new Thread(() -> reply.say(fetchAdvice())).start();
            return true;
        }
        if (t.contains("horoscope")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net for horoscopes.", "নেট বন্ধ আছে। রাশিফল শুনতে নেট চালু করো।", "नेट बंद है। राशिफल सुनने के लिए नेट चालू करो।")); return true; }
            String sign = null;
            for (String s : SIGNS) if (t.contains(s)) { sign = s; break; }
            if (sign == null) { reply.say(loc(lang, "Which sign? Say like: aries horoscope.", "কোন রাশি? এভাবে বলো: মেষ রাশিফল।", "कौन सी राशि? ऐसे बोलो: मेष राशिफल।")); return true; }
            final String sg = sign;
            reply.say(loc(lang, "Checking your horoscope...", "রাশিফল দেখছি...", "राशिफल देख रहा हूँ..."));
            new Thread(() -> reply.say(fetchHoroscope(sg))).start();
            return true;
        }
        if (t.startsWith("remember ")) {
            // "remember my bike number is WB12AB3456" - a memory, not a note.
            String low = text.toLowerCase(Locale.ENGLISH);
            String sep = null;
            int sepAt = -1;
            for (String sepTry : new String[]{" is ", " হলো ", " है "}) {
                int i = low.indexOf(sepTry);
                if (i > 0) { sep = sepTry; sepAt = i; break; }
            }
            if (sep != null) {
                String key = stripMemoryKey(normalizeCommand(t.substring(9, t.indexOf(" is ")).trim()));
                String value = text.substring(sepAt + sep.length()).trim();
                if (!key.isEmpty() && !value.isEmpty()) {
                    saveMemory(ctx, key, value);
                    reply.say(loc(lang, "Remembered: " + key + " is " + value + ".", "মনে রাখলাম: " + key + " হলো " + value + "।", "याद रख लिया: " + key + " है " + value + "।"));
                    return true;
                }
            }
            // No "is": still a real memory (v4.9.61), not the old
            // one-off note that never showed on the Memories page.
            String note = src.substring(src.indexOf(' ') + 1).trim();
            String noteKey = nextNoteKey(ctx, lang);
            if (saveMemory(ctx, noteKey, note)) {
                reply.say(loc(lang, "Remembered: " + note + ".",
                        "মনে রাখলাম: " + note + "।",
                        "याद रख लिया: " + note + "।"));
            } else {
                reply.say(loc(lang, "Sorry, I could not save that memory.",
                        "দুঃখিত, স্মৃতিটা সেভ করতে পারলাম না।",
                        "माफ़ करना, यह याद सेव नहीं हो पाई।"));
            }
            return true;
        }
        if (t.startsWith("note ")) {
            String note = src.substring(src.indexOf(' ') + 1).trim();
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit().putString("note", note).apply();
            reply.say("Noted: " + note);
            return true;
        }
        if (t.contains("my note") || t.contains("show note")
                || t.contains("আমার note") || t.contains("मेरा note")) {
            String note = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getString("note", "");
            reply.say(note.isEmpty() ? "You have no note saved yet." : "Your note: " + note);
            return true;
        }
        if (t.equals("clear") || t.equals("clear chat")) {
            reply.say("__CLEAR__");
            return true;
        }
        if (t.contains("who are you") || t.contains("your name")) {
            reply.say("I am Black Mask AI, your personal AI assistant, built by Arif.");
            return true;
        }

        // "schedule sms" - open the Tools page, where the number, message and time are picked.
        if (t.contains("schedule sms") || t.contains("schedule message")) {
            try {
                Intent i = new Intent(ctx, MainActivity.class);
                i.putExtra("page", 2);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                ctx.startActivity(i);
                reply.say(loc(lang, "Opening the scheduled SMS page. Pick a number, type the message and pick a time.",
                        "নির্ধারিত SMS-এর পেজ খুলছি। নম্বর বেছে নাও, মেসেজ লেখো, সময় বেছে নাও।",
                        "निर्धारित SMS का पेज खोल रहा हूँ। नंबर चुनो, मैसेज लिखो, समय चुनो।"));
            } catch (Exception e) {
                reply.say(loc(lang, "Could not open the scheduled SMS page.", "সময়মতো SMS-এর পেজ খুলতে পারলাম না।", "समय पर SMS का पेज नहीं खोल पाया।"));
            }
            return true;
        }

        // "sos" / "emergency" / "help me" - send the SOS SMS to the emergency contacts.
        if (t.equals("sos") || t.contains("emergency") || t.contains("help me")) {
            int sent = sendSos(ctx);
            if (sent < 0) {
                reply.say(loc(lang, "SMS permission is missing. Allow it in Settings, then try again.",
                        "SMS পারমিশন দেওয়া নেই। Settings থেকে পারমিশন দাও, তারপর আবার চেষ্টা করো।",
                        "SMS परमिशन नहीं दी गई है। Settings से परमिशन दो, फिर दोबारा कोशिश करो।"));
            } else if (sent > 0) {
                reply.say(loc(lang, "SOS sent to " + sent + " contact" + (sent > 1 ? "s" : "") + ".",
                        sent + " জন কন্ট্যাক্টকে SOS পাঠানো হয়েছে।",
                        sent + " संपर्कों को SOS भेजा गया है।"));
            } else {
                reply.say(loc(lang, "No emergency contact is set. Add one in Settings, Emergency SOS.",
                        "কোনো জরুরি কন্ট্যাক্ট সেট করা নেই। Settings-এ Emergency SOS-এ গিয়ে যোগ করো।",
                        "कोई आपातकालीन संपर्क सेट नहीं है। Settings में Emergency SOS में जाकर जोड़ो।"));
            }
            return true;
        }


        if (t.contains("help") || t.contains("what can you do")) {
            reply.say("I can chat with Gemini AI, tell time, date, weather and news, crypto prices, convert currency, word meanings, facts, quotes, advice and horoscopes, calculate, translate, open any app, send WhatsApp messages and SMS by name, call people, set alarms, timers and reminders, search the web and YouTube, turn the flashlight on or off, save notes and tell jokes. Say good morning for a briefing, or remember my bike number is WB12AB3456 to save a memory. If the phone is lost, send BLACKMASK RING by SMS from any other phone and it will ring loudly. With auto-tap on (Settings, Accessibility) I can also turn Wi-Fi on or off, take a photo, take a screenshot and lock the phone by myself, and scroll any app with 'scroll down' or 'scroll up'. I can also set silent or vibrate mode, do not disturb, generate a password, flip a coin, roll a dice and tell you your IP address. Ask where am I for your location, time in London for the time in another city, or remind me every day at 7 am to drink water for a daily reminder. Turn on the AUTOMATION toggles in Settings for SMS find-my-phone, OTP auto-copy, driving mode, missed-call SMS, reading notifications aloud and call screening. In Settings, Emergency SOS, pick up to 3 contacts - shake the phone 3 times and an SOS SMS with your location goes to them, or just say 'sos'. Just speak. If I don't understand, I'll show you options.");
            return true;
        }
        if (t.contains("flashlight") || t.contains("torch")) {
            boolean on = !t.contains("off");
            if (setTorch(ctx, on)) { flashlightOn = on; reply.say(loc(lang, on ? "Flashlight on." : "Flashlight off.", on ? "টর্চ জ্বলছে।" : "টর্চ বন্ধ।", on ? "टॉर्च जल रही है।" : "टॉर्च बंद है।"));
            } else reply.say(loc(lang, "Could not control the flashlight. Please allow the camera permission.", "টর্চ চালাতে পারলাম না। ক্যামেরার অনুমতিটা দিয়ে দাও।", "टॉर्च नहीं चला पाया। कैमरा अनुमति दे दो।"));
            return true;
        }

        // "good morning" - time + weather + headlines in one briefing.
        if (t.contains("good morning")) {
            String time = new SimpleDateFormat("hh:mm a, EEEE, dd MMMM yyyy", Locale.getDefault()).format(new Date());
            reply.say(loc(lang, "Good morning! It is " + time + ". Getting your briefing...",
                    "শুভ সকাল! এখন " + time + "। তোমার ব্রিফিং আনছি...",
                    "सुप्रभात! अभी " + time + " है। आपकी ब्रीफिंग ला रहा हूँ..."));
            new Thread(() -> reply.say(BrainAdvance.dayPlanText(ctx, lang))).start();
            return true;
        }
        // "good night" - alarm for 7 AM, flashlight off.
        if (t.contains("good night")) {
            setTorch(ctx, false);
            openAlarmIntent(ctx, 7, 0);
            reply.say(loc(lang, "Good night! Alarm set for 7:00 AM. Sleep well.",
                    "শুভ রাত্রি! সকাল ৭টা\u09DF অ্যালার্ম দেও\u09DFা হ\u09DFেছে। ভালো করে ঘুমাও।",
                    "शुभ रात्रि! सुबह 7 बजे का अलार्म सेट हो गया। अच्छी नींद सो।"));
            return true;
        }

        // "where is my phone" - ring it loudly for 30 seconds.
        if (t.contains("where is my phone")) {
            startRing(ctx);
            reply.say(loc(lang, "Ringing your phone at full volume for 30 seconds. Tap Stop on the notification to silence it.",
                    "তোমার ফোন ৩০ সেকেন্ড জোরে বাজছে। থামাতে নোটিফিকেশনে Stop চাপো।",
                    "तुम्हारा फोन 30 सेकंड तक तेज़ बज रहा है। रोकने के लिए नोटिफिकेशन में Stop दबाओ।"));
            return true;
        }

        // "where am i" / "আমি কোথা\u09DF আছি" - current location (needs location permission).
        if (t.contains("where am i") || t.contains("আমি কোথা\u09DF")) {
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                reply.say(loc(lang, "Location permission is off. Allow location in the app settings, then ask again.",
                        "লোকেশন অনুমতি বন্ধ আছে। অ্যাপ সেটিংসে লোকেশন চালু করে আবার বলো।",
                        "लोकेशन की अनुमति बंद है। ऐप सेटिंग्स में लोकेशन चालू करके फिर से बोलो।"));
                return true;
            }
            reply.say(loc(lang, "Finding your location...", "তোমার লোকেশন খুঁজছি...", "तुम्हारी लोकेशन खोज रहा हूँ..."));
            // v4.9.71: Location off -> auto-tap turns it on first
            // (unattended), then the lookup below runs.
            withFreshLocation(ctx, 10000, outcome -> new Thread(() -> {
                try {
                    LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
                    android.location.Location found = null;
                    if (lm != null) {
                        found = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                        if (found == null) found = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                    }
                    if (found == null) {
                        reply.say(LOC_NO_AUTOTAP.equals(outcome)
                                ? loc(lang, "Location is off and auto-tap is off. Turn on auto-tap in Settings, Accessibility, then ask again.",
                                        "লোকেশন বন্ধ, অটো-ট্যাপও বন্ধ। Settings → Accessibility থেকে অটো-ট্যাপ চালু করে আবার বলো।",
                                        "लोकेशन बंद है और ऑटो-टैप भी बंद है। Settings → Accessibility से ऑटो-टैप चालू करके फिर बोलो।")
                                : loc(lang, "Location could not be turned on, and no saved place was found. Turn Location on once by hand, then ask again.",
                                        "লোকেশন অন করা গেল না, সেভ করা জায়গাও পেলাম না। একবার হাত দিয়ে লোকেশন অন করে আবার বলো।",
                                        "लोकेशन चालू नहीं हो पाया और सेव की हुई जगह भी नहीं मिली। एक बार हाथ से लोकेशन चालू करके फिर बोलो।"));
                        return;
                    }
                    String url = "https://nominatim.openstreetmap.org/reverse?format=json&lat=" + found.getLatitude() + "&lon=" + found.getLongitude();
                    String json = httpGet(url);
                    String place = null;
                    if (json != null) {
                        try { place = new JSONObject(json).optString("display_name", null); } catch (Exception ignored) {}
                    }
                    if (place != null && !place.isEmpty()) {
                        reply.say(loc(lang, "You are near: " + place, "তুমি এখানে আছো: " + place, "तुम यहाँ हो: " + place));
                    } else {
                        reply.say(String.format(Locale.ENGLISH, "Your location: %.5f, %.5f", found.getLatitude(), found.getLongitude()));
                    }
                } catch (Exception e) {
                    reply.say(loc(lang, "Could not find your location.", "তোমার লোকেশন খুঁজে পেলাম না।", "तुम्हारी लोकेशन नहीं खोज पाया।"));
                }
            }).start());
            return true;
        }

        // "take a photo" / "selfie" - opens the camera (front camera for selfies).
        if (t.contains("photo") || t.contains("selfie")) {
            try {
                Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                if (t.contains("selfie")) i.putExtra("android.intent.extras.CAMERA_FACING", 1);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                if (BlackMaskAccessibilityService.isEnabled(ctx)) {
                    BlackMaskAccessibilityService.setPendingAction(ctx,
                            BlackMaskAccessibilityService.ACTION_CAMERA_SHUTTER);
                    reply.say(loc(lang, "Taking the photo...", "ছবি তুলছি...", "फोटो ले रहा हूँ..."));
                } else {
                    reply.say(loc(lang, "Opening the camera.", "ক্যামেরা খুলছি।", "कैमरा खोल रहा हूँ।"));
                }
            } catch (Exception e) {
                reply.say(loc(lang, "Could not open the camera.", "ক্যামেরা খুলতে পারলাম না।", "कैमरा नहीं खोल पाया।"));
            }
            return true;
        }

        // Music control - play / pause / next / previous on the music player.
        // (Not YouTube: "play X on youtube" has "youtube" in it and is skipped here.)
        if (!t.contains("youtube")) {
            boolean musicCtrl = t.contains("music") && (t.contains("pause") || t.contains("stop")
                    || t.contains("play") || t.contains("next") || t.contains("previous") || t.contains("resume"));
            boolean songCtrl = t.contains("song") && (t.contains("pause") || t.contains("stop")
                    || t.contains("next") || t.contains("previous"));
            if (musicCtrl || songCtrl) {
                if (t.contains("pause") || t.contains("stop")) {
                    mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE);
                    reply.say(loc(lang, "Music paused.", "গান থামলো।", "गाना रुक गया।"));
                } else if (t.contains("next")) {
                    mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT);
                    reply.say(loc(lang, "Next song.", "পরের গান।", "अगला गाना।"));
                } else if (t.contains("previous")) {
                    mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                    reply.say(loc(lang, "Previous song.", "আগের গান।", "पिछला गाना।"));
                } else {
                    mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY);
                    reply.say(loc(lang, "Playing music.", "গান চলছে।", "गाना बज रहा है।"));
                }
                return true;
            }
        }

        // WiFi / Bluetooth - Android 10+ does not let apps flip the switch
        // directly, so the system panel opens and the user taps it once.
        if (t.contains("wifi")) {
            boolean wantOn = !t.contains("off");
            boolean auto = BlackMaskAccessibilityService.isEnabled(ctx);
            if (auto) {
                BlackMaskAccessibilityService.setPendingAction(ctx,
                        wantOn ? BlackMaskAccessibilityService.ACTION_WIFI_ON
                                : BlackMaskAccessibilityService.ACTION_WIFI_OFF);
            }
            try {
                Intent i = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? new Intent(Settings.Panel.ACTION_WIFI)
                        : new Intent(Settings.ACTION_WIRELESS_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {}
            if (auto) {
                reply.say(loc(lang, wantOn ? "Turning WiFi on..." : "Turning WiFi off...",
                        wantOn ? "WiFi চালু করছি..." : "WiFi বন্ধ করছি...",
                        wantOn ? "WiFi चालू कर रहा हूँ..." : "WiFi बंद कर रहा हूँ..."));
            } else {
                reply.say(loc(lang, "WiFi settings opened - turn it on or off there. Turn on auto-tap in Settings for hands-free WiFi.",
                        "WiFi সেটিংস খুলছি - এখান থেকে চালু/বন্ধ করো। হাতে না ছুঁ\u09DFে করতে Settings-এ auto-tap চালু করো।",
                        "WiFi सेटिंग्स खोल रहा हूँ - वहाँ से चालू/बंद करो। बिना हाथ लगाए करने के लिए Settings में auto-tap चालू करो।"));
            }
            return true;
        }
        if (t.contains("bluetooth")) {
            try {
                // There is no Bluetooth panel - open the Bluetooth settings screen.
                Intent i = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {}
            reply.say(loc(lang, "Bluetooth settings opened - turn it on or off there.",
                    "ব্লুটুথ সেটিংস খুলছি - এখান থেকে চালু/বন্ধ করো।",
                    "ब्लूटूथ सेटिंग्स खोल रहा हूँ - वहाँ से चालू/बंद करो।"));
            return true;
        }

        // "volume up / down / 50" - media volume.
        if (t.contains("volume")) {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) { reply.say(loc(lang, "Could not control the volume.", "আওয়াজ বদলাতে পারলাম না।", "आवाज़ नहीं बदल पाया।")); return true; }
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int next = cur;
            if (t.contains("up")) next = Math.min(max, cur + Math.max(1, max / 10));
            else if (t.contains("down")) next = Math.max(0, cur - Math.max(1, max / 10));
            else {
                Matcher vm = Pattern.compile("(\\d{1,3})").matcher(t);
                if (vm.find()) {
                    int pct = Integer.parseInt(vm.group(1));
                    next = Math.max(0, Math.min(max, pct * max / 100));
                }
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
            int pct = max > 0 ? next * 100 / max : 0;
            reply.say(loc(lang, "Volume " + pct + "%.", "ভলিউম " + pct + "%।", "वॉल्यूम " + pct + "%।"));
            return true;
        }

        // "brightness up / down / 50" - needs "Modify system settings" once.
        if (t.contains("brightness")) {
            if (!Settings.System.canWrite(ctx)) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + ctx.getPackageName()));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Exception ignored) {}
                reply.say("Allow 'Modify system settings' once, then ask me again to change the brightness.");
                return true;
            }
            int cur = 128;
            try { cur = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS); } catch (Exception ignored) {}
            int next = cur;
            if (t.contains("up")) next = Math.min(255, cur + 64);
            else if (t.contains("down")) next = Math.max(10, cur - 64);
            else {
                Matcher bm = Pattern.compile("(\\d{1,3})").matcher(t);
                if (bm.find()) {
                    int pct = Integer.parseInt(bm.group(1));
                    next = Math.max(10, Math.min(255, pct * 255 / 100));
                }
            }
            try {
                Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, next);
            } catch (Exception e) {
                reply.say(loc(lang, "Could not change the brightness.", "উজ্জ্বলতা বদলাতে পারলাম না।", "चमक नहीं बदल पाया।"));
                return true;
            }
            int pct = next * 100 / 255;
            reply.say(loc(lang, "Brightness " + pct + "%.", "ব্রাইটনেস " + pct + "%।", "ब्राइटनेस " + pct + "%।"));
            return true;
        }

        // "battery koto" - level + charging state.
        if (t.contains("battery")) {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            int pct = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
            boolean charging = false;
            try {
                Intent battery = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (battery != null) {
                    int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                            || status == BatteryManager.BATTERY_STATUS_FULL;
                }
            } catch (Exception ignored) {}
            if (pct < 0) { reply.say(loc(lang, "Could not read the battery.", "ব্যাটারি কত আছে পড়তে পারলাম না।", "बैटरी कितनी है नहीं पढ़ पाया।")); return true; }
            reply.say(loc(lang, "Battery is " + pct + "%" + (charging ? " and charging." : "."),
                    "ব্যাটারি " + pct + "%" + (charging ? ", চার্জ হচ্ছে।" : "।"),
                    "बैटरी " + pct + "%" + (charging ? " है, चार्ज हो रही है।" : " है।")));
            return true;
        }

        // "storage koto" - free and total internal storage.
        if (t.contains("storage")) {
            try {
                StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                double freeGb = sf.getAvailableBytes() / 1e9;
                double totalGb = sf.getTotalBytes() / 1e9;
                reply.say(String.format(Locale.ENGLISH, "Storage: %.1f GB free of %.1f GB.", freeGb, totalGb));
            } catch (Exception e) {
                reply.say(loc(lang, "Could not read the storage.", "স্টোরেজ কত আছে পড়তে পারলাম না।", "स्टोरेज कितना है नहीं पढ़ पाया।"));
            }
            return true;
        }

        // Screenshot / lock / home / back / notifications - need auto-tap (accessibility).
        if (t.contains("screenshot")) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("screenshot")) {
                reply.say(loc(lang, "Screenshot taken.", "স্ক্রিনশট নেও\u09DFা হ\u09DFেছে।", "स्क्रीनशॉट ले लिया।"));
            } else {
                reply.say(loc(lang, "To take screenshots, turn on auto-tap in Settings (Accessibility).",
                        "স্ক্রিনশট নিতে Settings-এ গি\u09DFে auto-tap (Accessibility) চালু করো।",
                        "स्क्रीनशॉट लेने के लिए Settings में auto-tap (Accessibility) चालू करो।"));
            }
            return true;
        }
        if (t.contains("lock") && (t.contains("phone") || t.contains("screen"))) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("lock")) {
                reply.say(loc(lang, "Locking the phone.", "ফোন লক করছি।", "फोन लॉक कर रहा हूँ।"));
            } else {
                reply.say(loc(lang, "To lock the phone by voice, turn on auto-tap in Settings (Accessibility).",
                        "ভ\u09DFেসে ফোন লক করতে Settings-এ গি\u09DFে auto-tap (Accessibility) চালু করো।",
                        "आवाज़ से फोन लॉक करने के लिए Settings में auto-tap (Accessibility) चालू करो।"));
            }
            return true;
        }
        if (t.contains("go home")) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("home")) {
                reply.say(loc(lang, "Going home.", "হোমে যাচ্ছি।", "होम जा रहा हूँ।"));
            } else {
                reply.say("To go home by voice, turn on auto-tap in Settings (Accessibility).");
            }
            return true;
        }
        if (t.contains("go back")) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("back")) {
                reply.say(loc(lang, "Going back.", "পিছনে যাচ্ছি।", "पीछे जा रहा हूँ।"));
            } else {
                reply.say("To go back by voice, turn on auto-tap in Settings (Accessibility).");
            }
            return true;
        }
        if (t.contains("notifications")) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("notifications")) {
                reply.say(loc(lang, "Showing notifications.", "নোটিফিকেশন দেখাচ্ছি।", "नोटिफिकेशन दिखा रहा हूँ।"));
            } else {
                reply.say("To show notifications by voice, turn on auto-tap in Settings (Accessibility).");
            }
            return true;
        }
        if (t.contains("quick settings")) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("quick_settings")) {
                reply.say(loc(lang, "Opening quick settings.", "কুইক সেটিংস খুলছি।", "क्विक सेटिंग्स खोल रहा हूँ।"));
            } else {
                reply.say("To open quick settings by voice, turn on auto-tap in Settings (Accessibility).");
            }
            return true;
        }

        // "scroll down" / "scroll up" - swipe the screen, works in YouTube,
        // Instagram, Facebook - any app (needs auto-tap).
        if (t.contains("scroll down") || t.equals("scroll")) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("scroll_down")) {
                reply.say(loc(lang, "Scrolling down.", "নিচে স্ক্রল করছি।", "नीचे स्क्रॉल कर रहा हूँ।"));
            } else {
                reply.say("To scroll by voice, turn on auto-tap in Settings (Accessibility).");
            }
            return true;
        }
        if (t.contains("scroll up")) {
            if (BlackMaskAccessibilityService.isEnabled(ctx)
                    && BlackMaskAccessibilityService.doGlobal("scroll_up")) {
                reply.say(loc(lang, "Scrolling up.", "উপরে স্ক্রল করছি।", "ऊपर स्क्रॉल कर रहा हूँ।"));
            } else {
                reply.say("To scroll by voice, turn on auto-tap in Settings (Accessibility).");
            }
            return true;
        }

        // "driving mode on / off".
        if (t.contains("driving mode")) {
            boolean on = !t.contains("off");
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit().putBoolean("driving", on).apply();
            reply.say(loc(lang, on ? "Driving mode on. Missed calls will get a driving SMS." : "Driving mode off.",
                    on ? "ড্রাইভিং মোড চালু। মিসড কলে 'আমি ড্রাইভ করছি' SMS যাবে।" : "ড্রাইভিং মোড বন্ধ।",
                    on ? "ड्राइविंग मोड चालू। मिस्ड कॉल पर 'मैं ड्राइव कर रहा हूँ' SMS जाएगा।" : "ड्राइविंग मोड बंद।"));
            return true;
        }

        // "reply <text>" - reply to the last WhatsApp/Telegram sender.
        if (t.startsWith("reply ")) {
            String sender = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                    .getString("last_notif_sender", "");
            String message = src.substring(6).trim();
            if (sender.isEmpty() || message.isEmpty()) {
                reply.say("No message to reply to yet. When a WhatsApp message arrives, I will read it aloud, then you can say: reply <your message>.");
                return true;
            }
            resolveAndAct(ctx, "whatsapp", sender, message, lang, reply);
            return true;
        }

        // Silent / vibrate / normal ringer mode.
        if (t.contains("silent") || t.contains("vibrate") || t.contains("normal mode") || t.contains("ring mode")) {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) { reply.say(loc(lang, "Could not change the ringer mode.", "রিংগার মোড বদলাতে পারলাম না।", "रिंगर मोड नहीं बदल पाया।")); return true; }
            int mode = AudioManager.RINGER_MODE_NORMAL;
            String modeName = "normal";
            if (t.contains("silent")) { mode = AudioManager.RINGER_MODE_SILENT; modeName = "silent"; }
            else if (t.contains("vibrate")) { mode = AudioManager.RINGER_MODE_VIBRATE; modeName = "vibrate"; }
            am.setRingerMode(mode);
            reply.say(loc(lang, "Ringer mode: " + modeName + ".",
                    "রিংগার মোড: " + modeName + "।", "रिंगर मोड: " + modeName + "।"));
            return true;
        }

        // "do not disturb on / off" - needs Do Not Disturb access once.
        if (t.contains("do not disturb")) {
            boolean wantOn = !t.contains("off");
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.isNotificationPolicyAccessGranted()) {
                nm.setInterruptionFilter(wantOn
                        ? NotificationManager.INTERRUPTION_FILTER_NONE
                        : NotificationManager.INTERRUPTION_FILTER_ALL);
                reply.say(loc(lang, wantOn ? "Do not disturb on." : "Do not disturb off.",
                        wantOn ? "ডু নট ডিস্টার্ব চালু।" : "ডু নট ডিস্টার্ব বন্ধ।",
                        wantOn ? "डू नॉट डिस्टर्ब चालू।" : "डू नॉट डिस्टर्ब बंद।"));
            } else {
                try {
                    Intent i = new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Exception ignored) {}
                reply.say("Allow 'Do Not Disturb access' once, then ask me again.");
            }
            return true;
        }

        // "generate password" - a random 12-character password (local, offline).
        if (t.contains("generate password") || t.contains("new password")) {
            String chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789!@#$";
            StringBuilder pw = new StringBuilder();
            for (int i = 0; i < 12; i++) pw.append(chars.charAt(random.nextInt(chars.length())));
            reply.say(loc(lang, "Your new password: " + pw,
                    "তোমার নতুন পাসও\u09DFার্ড: " + pw, "तुम्हारा नया पासवर्ड: " + pw));
            return true;
        }

        // "flip a coin" / "roll a dice" - local, offline.
        if (t.contains("flip a coin") || t.contains("coin toss") || t.equals("coin")) {
            boolean heads = random.nextBoolean();
            reply.say(loc(lang, heads ? "Heads." : "Tails.",
                    heads ? "হেড।" : "টেল।", heads ? "हेड।" : "टेल।"));
            return true;
        }
        if (t.contains("roll a dice") || t.contains("dice")) {
            int roll = random.nextInt(6) + 1;
            reply.say(loc(lang, "You rolled a " + roll + ".",
                    "তুমি " + roll + " পে\u09DFেছো।", "तुम्हें " + roll + " मिला।"));
            return true;
        }

        // "what is my ip" - public IP of this phone.
        if (t.contains("my ip") || t.contains("আমার ip") || t.contains("मेरा ip")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net to check the IP.", "নেট বন্ধ আছে। IP দেখতে নেট চালু করো।", "नेट बंद है। IP देखने के लिए नेट चालू करो।")); return true; }
            new Thread(() -> {
                String ip = httpGet("https://api.ipify.org");
                reply.say(ip != null ? "Your IP address is " + ip + "." : "Could not fetch the IP. Check your internet.");
            }).start();
            return true;
        }

        // "stopwatch" - internal (v4.9.75), no Clock app.
        if (t.contains("stopwatch")) {
            SharedPreferences cp = ctx.getSharedPreferences("context",
                    Context.MODE_PRIVATE);
            if (t.contains("stop") && cp.getLong("stopwatch_start", 0) > 0) {
                long el = (System.currentTimeMillis()
                        - cp.getLong("stopwatch_start", 0)) / 1000;
                cp.edit().remove("stopwatch_start").apply();
                reply.say(loc(lang,
                        "Stopwatch stopped: " + (el / 60) + " minutes "
                                + (el % 60) + " seconds.",
                        "স্টপওয়াচ থামলো: " + (el / 60) + " মিনিট "
                                + (el % 60) + " সেকেন্ড।",
                        "स्टॉपवॉच रुका: " + (el / 60) + " मिनट "
                                + (el % 60) + " सेकंड।"));
            } else {
                cp.edit().putLong("stopwatch_start",
                        System.currentTimeMillis()).apply();
                reply.say(loc(lang,
                        "Stopwatch started in Black Mask AI. Say stopwatch stop to see the time.",
                        "স্টপওয়াচ শুরু হলো Black Mask AI-এর ভিতরেই। সময় দেখতে বলো stopwatch stop।",
                        "स्टॉपवॉच Black Mask AI के अंदर शुरू हो गया। समय देखने के लिए बोलो stopwatch stop।"));
            }
            return true;
        }

        // Bengali/Hindi recall (v4.9.43): "আমার বাইকের নম্বর কি" -
        // normalize drops "কি", so no "what" is left to match; a
        // remaining "আমার <key>" is a recall question.
        if (t.startsWith("আমার ") || t.startsWith("मेरा ") || t.startsWith("मेरी ")) {
            String key = stripMemoryKey(normalizeCommand(t));
            String value = recallMemory(ctx, key);
            if (value != null) {
                reply.say(loc(lang, key + " is " + value + ".", key + " হলো " + value + "।", key + " है " + value + "।"));
                return true;
            }
            // Not a memory - fall through to the other branches.
        }

        // "what is my bike number" / "আমার বাইকের নম্বর কী" - recall a memory.
        if (t.startsWith("what is ") || t.endsWith(" what") || t.startsWith("tell me my ")) {
            String keyPart = t.startsWith("what is ") ? t.substring(8).trim()
                    : t.endsWith(" what") ? t.substring(0, t.length() - 5).trim()
                    : t.substring(11).trim();
            String key = stripMemoryKey(normalizeCommand(keyPart));
            String value = recallMemory(ctx, key);
            if (value != null) {
                reply.say(loc(lang, key + " is " + value + ".", key + " হলো " + value + "।", key + " है " + value + "।"));
                return true;
            }
            // Not a memory - fall through to calculator / AI.
        }
        if (t.startsWith("forget ")) {
            String key = stripMemoryKey(normalizeCommand(t.substring(7).trim()));
            if (forgetMemory(ctx, key)) reply.say("Forgot " + key + ".");
            else reply.say("I don't remember anything about " + key + ".");
            return true;
        }
        if (t.equals("what do you remember") || t.equals("তুমি what remember")) {
            List<String> keys = listMemoryKeys(ctx);
            if (keys.isEmpty()) reply.say("I don't remember anything yet. Say: remember my bike number is WB12AB3456.");
            else reply.say("I remember: " + String.join(", ", keys) + ".");
            return true;
        }

        // "calculate 25 * 4" / "what is 25 plus 30" / "calculate (10+5)*2"
        if (t.startsWith("calculate") || t.startsWith("calc ") || t.startsWith("what is ")
                || t.matches(".*\\d+\\s*(plus|minus|times|multiplied|divided|\\+|-|\\*|/|x)\\s*\\d+.*")) {
            String expr = t.replaceFirst("^(calculate|calc|what is)\\s*", "")
                    .replace("plus", "+").replace("minus", "-")
                    .replace("times", "*").replace("multiplied by", "*").replace("multiplied", "*")
                    .replace("divided by", "/").replace("into", "*").replace("x", "*")
                    .replaceAll("[^0-9+\\-*/().% ]", "").trim();
            // Not actually math (e.g. "what is the meaning of life") - let Gemini answer.
            if (!expr.matches(".*\\d.*")) return false;
            try {
                double result = evalExpr(expr);
                String out = (result == Math.floor(result))
                        ? String.valueOf((long) result)
                        : String.valueOf(Math.round(result * 100.0) / 100.0);
                reply.say(expr + " = " + out);
            } catch (Exception e) {
                reply.say(loc(lang, "I could not calculate that. Try like: calculate 25 * 4.", "হিসাবটা করতে পারলাম না। এভাবে বলো: ২৫ গুণ ৪ কত।", "हिसाब नहीं कर पाया। ऐसे बोलो: 25 गुणा 4 कितना।"));
            }
            return true;
        }

        // "translate hello in Bengali" / "translate thank you to Hindi"
        if (t.startsWith("translate ")) {
            if (!isOnline(ctx)) { reply.say(loc(lang, "Internet is off. Turn on the net to translate.", "নেট বন্ধ আছে। অনুবাদ করতে নেট চালু করো।", "नेट बंद है। अनुवाद के लिए नेट चालू करो।")); return true; }
            Matcher m = Pattern.compile("translate\\s+(.+?)\\s+(?:in|to)\\s+(\\w+)\\s*$").matcher(t);
            if (m.find()) {
                String phrase = m.group(1).trim();
                String tgt = langCode(m.group(2));
                if (tgt == null) { reply.say("I don't know that language yet. Try Bengali, Hindi or English."); return true; }
                final String p = phrase, l = tgt;
                new Thread(() -> reply.say(translate(p, l))).start();
            } else {
                reply.say("Say it like: translate hello in Bengali.");
            }
            return true;
        }

        // "remind me in 10 minutes to drink water" / "remind me at 7 pm to call Maa"
        // "remind me every day at 7 am to drink water" - a daily reminder.
        if (t.startsWith("remind me ")) {
            Matcher inM = Pattern.compile("remind me in (\\d+)\\s*(minute|minutes|min|hour|hours|second|seconds)\\s+to\\s+(.+)").matcher(t);
            Matcher atM = Pattern.compile("remind me at (\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\s+to\\s+(.+)").matcher(t);
            Matcher dailyM = Pattern.compile("remind me every day at (\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\s+to\\s+(.+)").matcher(t);
            long when = -1;
            String what = null;
            boolean daily = false;
            if (dailyM.find()) {
                int hour = Integer.parseInt(dailyM.group(1));
                int min = dailyM.group(2) != null ? Integer.parseInt(dailyM.group(2)) : 0;
                String ap = dailyM.group(3);
                if ("pm".equals(ap) && hour < 12) hour += 12;
                if ("am".equals(ap) && hour == 12) hour = 0;
                Calendar cal = Calendar.getInstance();
                cal.set(Calendar.HOUR_OF_DAY, hour);
                cal.set(Calendar.MINUTE, min);
                cal.set(Calendar.SECOND, 0);
                if (cal.getTimeInMillis() <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1);
                when = cal.getTimeInMillis();
                what = dailyM.group(4);
                daily = true;
            } else if (inM.find()) {
                int v = Integer.parseInt(inM.group(1));
                String unit = inM.group(2);
                long add = unit.startsWith("hour") ? v * 3600_000L : unit.startsWith("min") ? v * 60_000L : v * 1000L;
                when = System.currentTimeMillis() + add;
                what = inM.group(3);
            } else if (atM.find()) {
                int hour = Integer.parseInt(atM.group(1));
                int min = atM.group(2) != null ? Integer.parseInt(atM.group(2)) : 0;
                String ap = atM.group(3);
                if ("pm".equals(ap) && hour < 12) hour += 12;
                if ("am".equals(ap) && hour == 12) hour = 0;
                Calendar cal = Calendar.getInstance();
                cal.set(Calendar.HOUR_OF_DAY, hour);
                cal.set(Calendar.MINUTE, min);
                cal.set(Calendar.SECOND, 0);
                if (cal.getTimeInMillis() <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1);
                when = cal.getTimeInMillis();
                what = atM.group(4);
            }
            if (when > 0 && what != null) {
                if (daily) {
                    scheduleDailyReminder(ctx, when, what);
                    reply.say(loc(lang, "Daily reminder set: " + what + ".",
                            "প্রতিদিনের রিমাইন্ডার দেও\u09DFা হ\u09DFেছে: " + what + "।",
                            "रोज़ का रिमाइंडर सेट हो गया: " + what + "।"));
                } else {
                    scheduleReminder(ctx, when, what);
                    reply.say("Reminder set: " + what);
                }
            } else {
                reply.say("Say it like: remind me in 10 minutes to drink water. Or: remind me at 7 pm to call Maa.");
            }
            return true;
        }

        // "set alarm 7 am" / "সকাল ৬টায় অ্যালার্ম দাও" - Black Mask
        // AI's OWN internal alarm (v4.9.75), never the Clock app.
        if (t.contains("alarm")) {
            if (handleAlarmListCancel(ctx, text, t, lang, reply, false)) return true;
            Matcher m = Pattern.compile("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").matcher(t);
            if (m.find()) {
                int hour = Integer.parseInt(m.group(1));
                int min = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
                String ap = m.group(3);
                // "সকাল ৭টা" puts am/pm before the number - catch it here.
                if (ap == null && (t.startsWith("am ") || t.contains(" am "))) ap = "am";
                if (ap == null && (t.startsWith("pm ") || t.contains(" pm "))) ap = "pm";
                if ("pm".equals(ap) && hour < 12) hour += 12;
                if ("am".equals(ap) && hour == 12) hour = 0;
                if (hour < 0 || hour > 23 || min < 0 || min > 59) {
                    reply.say(loc(lang, "Tell me a valid time, like: set alarm 7 am.", "সঠিক সম\u09DF বলো, যেমন: set alarm 7 am।", "सही समय बताओ, जैसे: set alarm 7 am।"));
                    return true;
                }
                final String hm = hour + ":" + String.format(Locale.ENGLISH, "%02d", min);
                openAlarmIntent(ctx, hour, min);
                reply.say(loc(lang,
                        "Alarm set for " + hm + " in Black Mask AI. It will ring loudly here, no Clock app.",
                        "অ্যালার্ম দেওয়া হয়েছে " + hm + " — Black Mask AI-এর ভিতরেই জোরে বাজবে, ঘড়ির অ্যাপে যাবে না।",
                        "अलार्म " + hm + " पर सेट हो गया — Black Mask AI के अंदर ही ज़ोर से बजेगा, घड़ी ऐप में नहीं जाएगा।"));
            } else {
                reply.say(loc(lang, "Tell me the time, like: set alarm 7 am.", "সম\u09DF বলো, যেমন: set alarm 7 am।", "समय बताओ, जैसे: set alarm 7 am।"));
            }
            return true;
        }

        // "set timer 5 minutes" - internal timer, no Clock app.
        if (t.contains("timer")) {
            Matcher m = Pattern.compile("(\\d+)\\s*(hour|minute|min|second|sec)").matcher(t);
            if (m.find()) {
                int v = Integer.parseInt(m.group(1));
                String unit = m.group(2);
                int seconds = unit.startsWith("hour") ? v * 3600 : unit.startsWith("min") ? v * 60 : v;
                openTimerIntent(ctx, seconds);
                reply.say(loc(lang, "Timer set for " + v + " " + unit + " in Black Mask AI.",
                        "টাইমার দেওয়া হয়েছে " + v + " " + unit + " — Black Mask AI-এর ভিতরেই বাজবে।",
                        "टाइमर " + v + " " + unit + " के लिए सेट हो गया — Black Mask AI के अंदर ही बजेगा।"));
            } else {
                reply.say(loc(lang, "Tell me the length, like: set timer 5 minutes.", "কতক্ষণ, বলো — যেমন: set timer 5 minutes।", "कितनी देर, बताओ — जैसे: set timer 5 minutes।"));
            }
            return true;
        }

        // "call <name>" - calls directly, no tap needed (needs
        // CALL_PHONE permission). Name matching goes through
        // ContactMatcher (v4.9.69): stylized contact names match the
        // spoken plain name, and a close/weak match ASKS first
        // instead of dialing a possibly wrong number.
        if (t.startsWith("call ")) {
            String name = src.substring(5).trim();
            resolveAndAct(ctx, "call", name, null, lang, reply);
            return true;
        }

        // "whatsapp <name> <message>" / "message <name> <message>"
        // (v4.9.43) WhatsApp draft, inside the WhatsApp app: "whatsapp
        // Rahul I am coming likho" types the message but never sends it
        // - auto-tap never sends WhatsApp messages (his standing rule).
        // "likho" / "লিখে" / "लिख" marks a draft; without it the wa.me
        // branch below opens the chat instead.
        if ((t.startsWith("whatsapp ") || t.startsWith("message "))
                && (t.contains("likho") || t.contains("লিখে") || t.contains("लिख"))) {
            String rest = src.substring(src.indexOf(' ') + 1).trim()
                    .replaceAll("\\s*(likho|লিখে|लिख)\\s*$", "").trim();
            int sp = rest.indexOf(' ');
            if (sp < 0) { reply.say("Tell me the name and the message, like: whatsapp Rahul I am coming likho."); return true; }
            String name = rest.substring(0, sp).trim();
            String message = rest.substring(sp + 1).trim();
            saveContext(ctx, "contact", name);
            if (BlackMaskAccessibilityService.isEnabled(ctx) && openApp(ctx, "whatsapp")) {
                BlackMaskAccessibilityService.setPendingAction(ctx,
                        BlackMaskAccessibilityService.ACTION_WA_DRAFT + ":" + name + "\u001f" + message);
                reply.say(loc(lang, "Writing to " + name + " on WhatsApp (not sending).", "WhatsApp-এ " + name + "-কে লিখে দিচ্ছি (পাঠাচ্ছি না)।", "WhatsApp पर " + name + " को लिख रहा हूँ (भेज नहीं रहा)।"));
                return true;
            }
            // No auto-tap or no WhatsApp app - fall through to wa.me.
        }

        if (t.startsWith("whatsapp ") || t.startsWith("message ")) {
            String rest = src.substring(src.indexOf(' ') + 1).trim();
            int sp = rest.indexOf(' ');
            if (sp < 0) {
                // Name only ("whatsapp Maa") - open that person's chat.
                resolveAndAct(ctx, "whatsapp", rest.trim(), null, lang, reply);
                return true;
            }
            String name = rest.substring(0, sp).trim();
            String message = rest.substring(sp + 1).trim();
            resolveAndAct(ctx, "whatsapp", name, message, lang, reply);
            return true;
        }

        // "sms <name> <message>" / "text <name> <message>"
        if (t.startsWith("sms ") || t.startsWith("text ")) {
            String rest = src.substring(src.indexOf(' ') + 1).trim();
            int sp = rest.indexOf(' ');
            if (sp < 0) { reply.say("Tell me the name and the message, like: sms Rahul I am coming."); return true; }
            String name = rest.substring(0, sp).trim();
            String message = rest.substring(sp + 1).trim();
            resolveAndAct(ctx, "sms", name, message, lang, reply);
            return true;
        }

        // "pause / next song / previous song / resume" (v4.9.50): media
        // keys to whatever app is playing - no app name needed.
        if (t.contains("pause music") || t.equals("pause") || t.contains("pause song")) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE);
            reply.say(loc(lang, "Paused.", "থামিয়ে দিলাম।", "रोक दिया।"));
            return true;
        }
        if (t.contains("next song")) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT);
            reply.say(loc(lang, "Next song.", "পরের গান চালাচ্ছি।", "अगला गाना चला रहा हूँ।"));
            return true;
        }
        if (t.contains("previous song")) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
            reply.say(loc(lang, "Previous song.", "আগের গান চালাচ্ছি।", "पिछला गाना चला रहा हूँ।"));
            return true;
        }
        if (t.contains("resume music")) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY);
            reply.say(loc(lang, "Playing.", "চালাচ্ছি।", "चला रहा हूँ।"));
            return true;
        }

        // "missed call / কে কল করেছিল" (v4.9.50): the last 3 missed calls.
        if (t.contains("missed call")) {
            if (ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
                reply.say(loc(lang, "I need the call log permission - open the app once and allow it, then ask again.",
                        "কল লগ দেখতে অনুমতি লাগবে — অ্যাপটা একবার খুলে Allow করে দাও, তারপর আবার বলো।",
                        "कॉल लॉग देखने के लिए अनुमति चाहिए — ऐप एक बार खोलकर Allow कर दो, फिर दोबारा बोलो।"));
                return true;
            }
            reply.say(missedCallsReply(ctx, lang));
            return true;
        }

        // "screen record" (v4.9.50): Android shows its own "Start now"
        // permission screen once - one tap there and it records.
        if (t.contains("screen record")) {
            if (ScreenRecordService.recording) {
                reply.say(loc(lang, "Already recording.", "রেকর্ড আগেই চলছে।", "रिकॉर्डिंग पहले से चल रही है।"));
                return true;
            }
            try {
                Intent i = new Intent(ctx, ScreenRecordActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                reply.say(loc(lang, "Opening the screen recorder - tap Start now once and it records.",
                        "স্ক্রিন রেকর্ডার খুলছি — একবার Start now চাপলেই রেকর্ড শুরু হবে।",
                        "स्क्रीन रिकॉर्डर खोल रहा हूँ — एक बार Start now दबाते ही रिकॉर्डिंग शुरू होगी।"));
            } catch (Exception e) {
                reply.say(loc(lang, "Could not open the screen recorder.", "স্ক্রিন রেকর্ডার খুলতে পারলাম না।", "स्क्रीन रिकॉर्डर नहीं खुल पाया।"));
            }
            return true;
        }
        if (t.contains("stop recording")) {
            if (ScreenRecordService.recording) {
                ctx.stopService(new Intent(ctx, ScreenRecordService.class));
                reply.say(loc(lang, "Recording stopped - saved in Movies, BlackMask folder.",
                        "রেকর্ড বন্ধ হলো — Movies-এর BlackMask ফোল্ডারে সেভ হয়েছে।",
                        "रिकॉर्डिंग रुक गई — Movies के BlackMask फोल्डर में सेव हो गई है।"));
            } else {
                reply.say(loc(lang, "Nothing is recording right now.", "এখন কিছু রেকর্ড হচ্ছে না।", "अभी कुछ रिकॉर्ड नहीं हो रहा है।"));
            }
            return true;
        }

        // "open <app name>" / "play <song> on youtube" / "search <query>"
        if (t.startsWith("open ")) {
            String name = src.substring(5).trim();
            if (openApp(ctx, name)) {
                saveContext(ctx, "app", name);
                reply.say(loc(lang, "Opening " + name + ".", name + " খুলছি।", name + " खोल रहा हूँ।"));
                return true;
            }
            // Extra words around the app name ("আমার ফোনে ইউটিউব খুলে দাও") - try each word.
            for (String w : name.split("\\s+")) {
                if (openApp(ctx, w)) {
                    saveContext(ctx, "app", w);
                    reply.say(loc(lang, "Opening " + w + ".", w + " খুলছি।", w + " खोल रहा हूँ।"));
                    return true;
                }
            }
            if (name.toLowerCase(Locale.ENGLISH).contains("youtube")) {
                openUrl(ctx, "https://www.youtube.com");
                reply.say(loc(lang, "YouTube app was not found, opening YouTube in the browser.", "ইউটিউব অ্যাপ পেলাম না, ব্রাউজারে ইউটিউব খুলছি।", "YouTube ऐप नहीं मिला, ब्राउज़र में YouTube खोल रहा हूँ।"));
            } else {
                reply.say(loc(lang, "I could not find an app called " + name + ".", name + " নামে কোনো অ্যাপ খুঁজে পেলাম না।", "मुझे " + name + " नाम का कोई ऐप नहीं मिला।"));
            }
            return true;
        }
        if (t.startsWith("play ")) {
            String q = src.substring(5).trim().replaceAll("(?i)\\s+on youtube$", "").trim();
            // (v4.9.43) "youtube"/"ইউটিউবে" left over from a verb-final
            // sentence ("ইউটিউবে গান চালাও") is not part of the song.
            q = q.replace("ইউটিউবে", "").replace("youtube", "").replaceAll(" +", " ").trim();
            if (!q.isEmpty()) saveContext(ctx, "song", q);
            if (playOnYouTubeApp(ctx, q, reply, lang)) return true;
            openUrl(ctx, "https://www.youtube.com/results?search_query=" + urlEncode(q));
            reply.say("Playing " + q + " on YouTube.");
            return true;
        }
        // (v4.9.46) YouTube search FIRST: "search youtube ..." and
        // "search ... on youtube" must not fall into the Google branch
        // below. "ইউটিউবে X সার্চ করো" reaches here as
        // "youtube search X" once normalize maps সার্চ -> search.
        if (t.contains("youtube") && t.contains("search")) {
            // (v4.9.48) A trailing "on"/"off" is the filler from
            // "সার্চ অন করো" / "search on karo" - it is not part of
            // the query, so drop it or the search box ends up with
            // "X on" typed in it.
            String q = t.replace("youtube", "").replace("search", "").replaceAll(" +", " ").trim()
                    .replaceAll("\\s+on$", "").replaceAll("\\s+off$", "").trim();
            if (!q.isEmpty()) {
                saveContext(ctx, "song", q);
                saveContext(ctx, "search", q);
                if (playOnYouTubeApp(ctx, q, reply, lang)) return true;
                openUrl(ctx, "https://www.youtube.com/results?search_query=" + urlEncode(q));
                reply.say("Searching YouTube for " + q + ".");
                return true;
            }
        }
        if (t.startsWith("search ")) {
            String q = src.substring(7).trim();
            if (!q.isEmpty()) saveContext(ctx, "search", q);
            openUrl(ctx, "https://www.google.com/search?q=" + urlEncode(q));
            reply.say("Searching for " + q + ".");
            return true;
        }

        // "location on/off" (v4.9.46): turn Location on or off by voice.
        // There was no such command before - "লোকেশন অন করো" fell
        // through to chat. Needs auto-tap (accessibility) on, so the
        // settings switch can be tapped; otherwise say so plainly.
        if (t.equals("location on") || t.equals("turn location on")) {
            if (isLocationOn(ctx)) {
                reply.say(loc(lang, "Location is already on.", "লোকেশন আগেই চালু আছে।", "लोकेशन पहले से चालू है।"));
                return true;
            }
            if (!BlackMaskAccessibilityService.isEnabled(ctx)) {
                reply.say(loc(lang, "Auto-tap is off. Turn it on in Settings, Accessibility, then say it again.", "অটো-ট্যাপ বন্ধ আছে। Settings → Accessibility থেকে চালু করে আবার বলো।", "ऑटो-टैप बंद है। Settings → Accessibility से चालू करके फिर बोलो।"));
                return true;
            }
            ensureLocationOn(ctx);
            reply.say(loc(lang, "Turning location on.", "লোকেশন চালু করছি।", "लोकेशन चालू कर रहा हूँ।"));
            return true;
        }
        if (t.equals("location off") || t.equals("turn location off")) {
            if (!isLocationOn(ctx)) {
                reply.say(loc(lang, "Location is already off.", "লোকেশন আগেই বন্ধ আছে।", "लोकेशन पहले से बंद है।"));
                return true;
            }
            if (!BlackMaskAccessibilityService.isEnabled(ctx)) {
                reply.say(loc(lang, "Auto-tap is off. Turn it on in Settings, Accessibility, then say it again.", "অটো-ট্যাপ বন্ধ আছে। Settings → Accessibility থেকে চালু করে আবার বলো।", "ऑटो-टैप बंद है। Settings → Accessibility से चालू करके फिर बोलो।"));
                return true;
            }
            ensureLocationOff(ctx);
            reply.say(loc(lang, "Turning location off.", "লোকেশন বন্ধ করছি।", "लोकेशन बंद कर रहा हूँ।"));
            return true;
        }

        // Settings switches (v4.9.50): hotspot / dark mode / battery
        // saver / data saver. Android gives no direct toggle for these,
        // so the app opens the right settings page and auto-tap flips
        // the switch - the same verified flow as location (tap, 2s
        // check, gesture fallback, Chat line on failure).
        if (t.equals("hotspot on") || t.equals("turn hotspot on")) {
            if (openSettingsSwitch(ctx, "hotspot", true, "hotspot",
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? "android.settings.panel.action.INTERNET" : Settings.ACTION_WIRELESS_SETTINGS, reply, lang)) {
                reply.say(loc(lang, "Turning hotspot on.", "হটস্পট চালু করছি।", "हॉटस्पॉट चालू कर रहा हूँ।"));
            }
            return true;
        }
        if (t.equals("hotspot off") || t.equals("turn hotspot off")) {
            if (openSettingsSwitch(ctx, "hotspot", false, "hotspot",
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? "android.settings.panel.action.INTERNET" : Settings.ACTION_WIRELESS_SETTINGS, reply, lang)) {
                reply.say(loc(lang, "Turning hotspot off.", "হটস্পট বন্ধ করছি।", "हॉटस्पॉट बंद कर रहा हूँ।"));
            }
            return true;
        }
        if (t.equals("dark mode on") || t.equals("turn dark mode on")) {
            if (isDarkModeOn(ctx)) { reply.say(loc(lang, "Dark mode is already on.", "ডার্ক মোড আগেই চালু আছে।", "डार्क मोड पहले से चालू है।")); return true; }
            if (openSettingsSwitch(ctx, "dark", true, "dark", Settings.ACTION_DISPLAY_SETTINGS, reply, lang)) {
                reply.say(loc(lang, "Turning dark mode on.", "ডার্ক মোড চালু করছি।", "डार्क मोड चालू कर रहा हूँ।"));
            }
            return true;
        }
        if (t.equals("dark mode off") || t.equals("turn dark mode off")) {
            if (!isDarkModeOn(ctx)) { reply.say(loc(lang, "Dark mode is already off.", "ডার্ক মোড আগেই বন্ধ আছে।", "डार्क मोड पहले से बंद है।")); return true; }
            if (openSettingsSwitch(ctx, "dark", false, "dark", Settings.ACTION_DISPLAY_SETTINGS, reply, lang)) {
                reply.say(loc(lang, "Turning dark mode off.", "ডার্ক মোড বন্ধ করছি।", "डार्क मोड बंद कर रहा हूँ।"));
            }
            return true;
        }
        if (t.equals("battery saver on") || t.equals("turn battery saver on")) {
            if (isBatterySaverOn(ctx)) { reply.say(loc(lang, "Battery saver is already on.", "ব্যাটারি সেভার আগেই চালু আছে।", "बैटरी सेवर पहले से चालू है।")); return true; }
            if (openSettingsSwitch(ctx, "battery saver", true, "battery", Settings.ACTION_BATTERY_SAVER_SETTINGS, reply, lang)) {
                reply.say(loc(lang, "Turning battery saver on.", "ব্যাটারি সেভার চালু করছি।", "बैटरी सेवर चालू कर रहा हूँ।"));
            }
            return true;
        }
        if (t.equals("battery saver off") || t.equals("turn battery saver off")) {
            if (!isBatterySaverOn(ctx)) { reply.say(loc(lang, "Battery saver is already off.", "ব্যাটারি সেভার আগেই বন্ধ আছে।", "बैटरी सेवर पहले से बंद है।")); return true; }
            if (openSettingsSwitch(ctx, "battery saver", false, "battery", Settings.ACTION_BATTERY_SAVER_SETTINGS, reply, lang)) {
                reply.say(loc(lang, "Turning battery saver off.", "ব্যাটারি সেভার বন্ধ করছি।", "बैटरी सेवर बंद कर रहा हूँ।"));
            }
            return true;
        }
        if (t.equals("data saver on") || t.equals("turn data saver on")) {
            if (isDataSaverOn(ctx)) { reply.say(loc(lang, "Data saver is already on.", "ডেটা সেভার আগেই চালু আছে।", "डेटा सेवर पहले से चालू है।")); return true; }
            if (openSettingsSwitch(ctx, "data saver", true, "data", "android.settings.DATA_SAVER_SETTINGS", reply, lang)) {
                reply.say(loc(lang, "Turning data saver on.", "ডেটা সেভার চালু করছি।", "डेटा सेवर चालू कर रहा हूँ।"));
            }
            return true;
        }
        if (t.equals("data saver off") || t.equals("turn data saver off")) {
            if (!isDataSaverOn(ctx)) { reply.say(loc(lang, "Data saver is already off.", "ডেটা সেভার আগেই বন্ধ আছে।", "डेटा सेवर पहले से बंद है।")); return true; }
            if (openSettingsSwitch(ctx, "data saver", false, "data", "android.settings.DATA_SAVER_SETTINGS", reply, lang)) {
                reply.say(loc(lang, "Turning data saver off.", "ডেটা সেভার বন্ধ করছি।", "डेटा सेवर बंद कर रहा हूँ।"));
            }
            return true;
        }

        // "youtube" / "ইউটিউব" on its own - the intent is to open it.
        for (String app : KNOWN_APP_NAMES) {
            if (t.contains(app) && openApp(ctx, app)) {
                saveContext(ctx, "app", app);
                reply.say(loc(lang, "Opening " + app + ".", app + " খুলছি।", app + " खोल रहा हूँ।"));
                return true;
            }
        }

        // "who made you" (v4.9.48): the free AI and Live both answer
        // "Google made me" when asked - the model is Google's, but the
        // app was made by Arif. Answer directly, in any language, so
        // the question never reaches the AI at all.
        String made = creatorReply(t, lang);
        if (made != null) { reply.say(made); return true; }

        // Smart memory (v4.9.68): a clear personal fact stated in
        // chat/voice ("আমার বাইকের নম্বর WB12...") is saved with a
        // label even without "মনে রাখো". Random chat/questions are
        // not saved; passwords/OTP/bank details never are.
        if (smartMemoryCapture(ctx, text, lang, reply)) return true;

        return false; // not a local command - caller should ask Gemini
    }

    /** "Who made you / who is your owner" - answered locally so the
     * AI never says Google made the app. Null when not asked. */
    private static String creatorReply(String t, int lang) {
        boolean asked = t.contains("who made you") || t.contains("who created you")
                || t.contains("who built you") || t.contains("who developed you")
                || t.contains("who is your creator") || t.contains("who is your maker")
                || t.contains("who made this app") || t.contains("who is your owner")
                || t.contains("তোমাকে কে বানিয়েছে") || t.contains("তোমাকে কে বানালো")
                || t.contains("তুমি কে বানিয়েছে") || t.contains("কে বানিয়েছে")
                || t.contains("तुम्हें किसने बनाया") || t.contains("किसने बनाया")
                || t.contains("tomake ke baniyeche") || t.contains("tumi ke baniyeche")
                || t.contains("তোমার মালিক কে") || t.contains("tumhara malik kaun");
        if (!asked) return null;
        return loc(lang, "Arif made me.", "আমাকে Arif বানিয়েছে।", "मुझे Arif ने बनाया है।");
    }

    /** Remember the last thing done, so a follow-up pronoun ("ওটাকে",
     * "পরেরটা") means that thing (v4.9.51). Kept in SharedPreferences
     * so it survives the app being closed. */
    private static void saveContext(Context ctx, String key, String value) {
        try {
            ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit().putString(key, value).apply();
        } catch (Exception ignored) {}
    }

    /** Turn a follow-up ("ওটাকে কল করো", "আর পরেরটা?") into the full
     * command it means, or null when it is not a follow-up. The
     * caller runs the returned command through handle() again. */
    private static String resolveContext(Context ctx, String t) {
        String s = t.replaceFirst("^(আর|and|ar) ", "");
        SharedPreferences cp = ctx.getSharedPreferences("context", Context.MODE_PRIVATE);
        String lastContact = cp.getString("contact", "");
        String lastSong = cp.getString("song", "");
        String lastApp = cp.getString("app", "");
        String lastSearch = cp.getString("search", "");
        // "ওটাকে কল করো" -> call the last contact.
        if ((s.equals("call it") || s.equals("call him") || s.equals("call that") || s.equals("call this")) && !lastContact.isEmpty()) {
            return "call " + lastContact;
        }
        // "ওনাকে মেসেজ পাঠাও" -> open WhatsApp with the last contact.
        if ((s.equals("him whatsapp") || s.equals("it whatsapp") || s.equals("whatsapp him") || s.equals("whatsapp it")
                || s.equals("message him") || s.equals("message it") || s.equals("sms him")) && !lastContact.isEmpty()) {
            return "whatsapp " + lastContact;
        }
        // "ওনাকে বলো আমি আসছি" -> the message goes to the last contact.
        if (!lastContact.isEmpty() && (s.startsWith("whatsapp him ") || s.startsWith("sms him ") || s.startsWith("message him "))) {
            return s.replaceFirst("him ", lastContact + " ");
        }
        // "ওই গানটা আবার চালাও" -> play the last song again.
        if ((s.equals("play it again") || s.equals("play that again") || s.equals("play it")) && !lastSong.isEmpty()) {
            return "play " + lastSong + " on youtube";
        }
        // "পরেরটা" / "আগেরটা" -> next / previous song.
        if (s.equals("next one") || s.equals("next that")) return "next song";
        if (s.equals("previous one") || s.equals("previous that")) return "previous song";
        // "ওটা খোলো" -> open the last app again.
        if ((s.equals("open it") || s.equals("open that")) && !lastApp.isEmpty()) {
            return "open " + lastApp;
        }
        // "ওটা আবার দেখাও" -> search the last thing again.
        if ((s.equals("search it again") || s.equals("search that again")) && !lastSearch.isEmpty()) {
            return "search " + lastSearch;
        }
        return null;
    }

    /** "A তারপর B" (v4.9.50): split a multi-step command into its parts. */
    private static String[] splitMultiStep(String t) {
        String[] connectors = {" তারপর ", " তার পরে ", " then ", " and then ", " after that ", " फिर ", " और ", " এবং ", " আর "};
        for (String c : connectors) {
            int idx = t.indexOf(c);
            if (idx > 0 && idx + c.length() < t.length()) {
                String first = t.substring(0, idx).trim();
                String rest = t.substring(idx + c.length()).trim();
                if (first.length() >= 2 && rest.length() >= 2) {
                    String[] tail = splitMultiStep(rest);
                    String[] out = new String[1 + tail.length];
                    out[0] = first;
                    System.arraycopy(tail, 0, out, 1, tail.length);
                    return out;
                }
            }
        }
        return new String[]{t};
    }

    /** Run multi-step parts in order. The 1.2s pause lets a settings
     * panel open (and its switch flip) before the next step runs -
     * without it the next app would open on top and the tap would be
     * lost. Runs on the caller's thread, so a 3-step command pauses
     * the UI for ~2.4s at most. */
    private static void runMultiStep(Context ctx, String[] steps, Reply reply, int lang) {
        int n = Math.min(steps.length, 3);
        for (int i = 0; i < n; i++) {
            if (i > 0) { try { Thread.sleep(1200); } catch (InterruptedException ignored) {} }
            if (!handle(ctx, steps[i], reply)) {
                reply.say(loc(lang, "I could not do: " + steps[i],
                        "এটা করতে পারলাম না: " + steps[i],
                        "मैं यह नहीं कर पाया: " + steps[i]));
            }
        }
    }

    /** Send a media key (pause / next / previous / play) to whatever
     * app is playing. */
    private static void dispatchMediaKey(Context ctx, int code) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        } catch (Exception ignored) {}
    }

    /** The last 3 missed calls, "Name — 2:30 PM" style. */
    private static String missedCallsReply(Context ctx, int lang) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                    new String[]{CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.DATE},
                    CallLog.Calls.TYPE + "=" + CallLog.Calls.MISSED_TYPE, null,
                    CallLog.Calls.DATE + " DESC");
            if (c == null || !c.moveToFirst()) {
                return loc(lang, "No missed calls.", "কোনো মিসড কল নেই।", "कोई मिस्ड कॉल नहीं है।");
            }
            StringBuilder sb = new StringBuilder();
            SimpleDateFormat fmt = new SimpleDateFormat("h:mm a", Locale.getDefault());
            int n = 0;
            String firstWho = null;
            do {
                String name = c.getString(0);
                String num = c.getString(1);
                long d = c.getLong(2);
                String who = (name != null && !name.isEmpty()) ? name : num;
                if (firstWho == null) firstWho = who;
                if (sb.length() > 0) sb.append(", ");
                sb.append(who).append(" — ").append(fmt.format(new java.util.Date(d)));
                n++;
            } while (c.moveToNext() && n < 3);
            // The latest missed caller is who "ওটাকে কল করো" means next.
            if (firstWho != null) saveContext(ctx, "contact", firstWho);
            return loc(lang, "Missed calls: " + sb, "মিসড কল: " + sb, "मिस्ड कॉल: " + sb);
        } catch (Exception e) {
            return loc(lang, "Could not read the call log.", "কল লগ পড়তে পারলাম না।", "कॉल लॉग नहीं पढ़ पाया।");
        } finally {
            if (c != null) c.close();
        }
    }

    private static boolean isDarkModeOn(Context ctx) {
        try {
            return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
        } catch (Exception e) { return false; }
    }

    private static boolean isBatterySaverOn(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isPowerSaveMode();
        } catch (Exception e) { return false; }
    }

    private static boolean isDataSaverOn(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm != null && cm.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
        } catch (Exception e) { return false; }
    }

    /** Open a settings page and let auto-tap flip its switch (v4.9.50).
     * kind: hotspot|dark|battery|data - the service verifies the result
     * (hotspot cannot be read back, so its verify trusts the tap).
     * Returns false when auto-tap is off (the warning is said here). */
    private static boolean openSettingsSwitch(Context ctx, String needle, boolean wantOn, String kind, String settingsAction, Reply reply, int lang) {
        if (!BlackMaskAccessibilityService.isEnabled(ctx)) {
            reply.say(loc(lang, "Auto-tap is off. Turn it on in Settings, Accessibility, then say it again.",
                    "অটো-ট্যাপ বন্ধ আছে। Settings → Accessibility থেকে চালু করে আবার বলো।",
                    "ऑटो-टैप बंद है। Settings → Accessibility से चालू करके फिर बोलो।"));
            return false;
        }
        BlackMaskAccessibilityService.setPendingAction(ctx,
                BlackMaskAccessibilityService.ACTION_SETTINGS_SWITCH + ":" + needle + "|" + (wantOn ? "on" : "off") + "|" + kind);
        try {
            Intent i = new Intent(settingsAction);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {}
        return true;
    }

    /** (v4.9.43) YouTube inside the YouTube app: open the app and let
     * the accessibility auto-tap search and play the first result.
     * Falls back to the browser when the app or auto-tap is missing. */
    private static boolean playOnYouTubeApp(Context ctx, String q, Reply reply, int lang) {
        if (q == null || q.isEmpty()) return false;
        if (!BlackMaskAccessibilityService.isEnabled(ctx)) return false;
        if (!openApp(ctx, "youtube")) return false;
        BlackMaskAccessibilityService.setPendingAction(ctx,
                BlackMaskAccessibilityService.ACTION_YT_PLAY + ":" + q);
        reply.say(loc(lang, "Playing " + q + " on YouTube.", "ইউটিউবে " + q + " চালাচ্ছি।", "YouTube पर " + q + " चला रहा हूँ।"));
        return true;
    }

    // ---------- helpers ----------

    private static String urlEncode(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static void openUrl(Context ctx, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {}
    }

    /** Well-known apps by package name. Tried first, because Android 11+ hides
     * other apps from the installed-apps list unless the manifest declares a
     * <queries> entry - getLaunchIntentForPackage works for a specific package
     * even when the app is hidden from that list. */
    private static String knownPackage(String name) {
        switch (name) {
            case "youtube": return "com.google.android.youtube";
            case "whatsapp": return "com.whatsapp";
            case "facebook": return "com.facebook.katana";
            case "instagram": return "com.instagram.android";
            case "chrome": return "com.android.chrome";
            case "gmail": return "com.google.android.gm";
            case "maps": return "com.google.android.apps.maps";
            case "play store": return "com.android.vending";
            case "telegram": return "org.telegram.messenger";
            case "spotify": return "com.spotify.music";
            case "snapchat": return "com.snapchat.android";
            case "twitter": case "x": return "com.twitter.android";
            case "tiktok": return "com.zhiliaoapp.musically";
            case "netflix": return "com.netflix.mediaclient";
            default: return null;
        }
    }

    static boolean openApp(Context ctx, String name) {
        try {
            PackageManager pm = ctx.getPackageManager();
            String want = name.toLowerCase(Locale.ENGLISH).trim();
            // Known apps first: direct package launch works even when Android
            // hides the app from the installed-apps list.
            String pkg = knownPackage(want);
            if (pkg == null) {
                // Fuzzy: "yutube" still opens YouTube.
                int bestDist = 3;
                for (String k : KNOWN_APP_NAMES) {
                    int d = levenshtein(want, k);
                    if (d < bestDist) { bestDist = d; pkg = knownPackage(k); }
                }
            }
            if (pkg != null) {
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(launch);
                    return true;
                }
            }
            List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            ApplicationInfo best = null, fuzzyBest = null;
            int bestFuzzy = 3;
            for (ApplicationInfo app : apps) {
                String label = String.valueOf(pm.getApplicationLabel(app)).toLowerCase(Locale.ENGLISH);
                if (label.equals(want)) { best = app; break; }
                if (best == null && label.contains(want)) best = app;
                int d = levenshtein(want, label);
                if (d < bestFuzzy) { bestFuzzy = d; fuzzyBest = app; }
            }
            if (best == null) best = fuzzyBest;
            if (best == null) return false;
            Intent launch = pm.getLaunchIntentForPackage(best.packageName);
            if (launch == null) return false;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(launch);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Internal alarm (v4.9.75, Arif: "আমার তো কোনো কোনো সময়
     * এলার্ম অ্যাপ এ নিয়ে যাচ্ছে" - he does NOT want the phone Clock
     * app). AlarmManager + ReminderReceiver + unified siren, all
     * inside Black Mask AI. The Clock app opens only when he
     * explicitly asks to open it ("ঘড়ির অ্যাপ খোলো"). */
    private static boolean openAlarmIntent(Context ctx, int hour, int min) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, hour);
        cal.set(java.util.Calendar.MINUTE, min);
        cal.set(java.util.Calendar.SECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1);
        }
        String label = "অ্যালার্ম " + hour + ":"
                + String.format(Locale.ENGLISH, "%02d", min);
        scheduleReminder(ctx, cal.getTimeInMillis(), label, "wake");
        return true;
    }

    /** Internal timer - same siren, no Clock app. */
    private static boolean openTimerIntent(Context ctx, int seconds) {
        long when = System.currentTimeMillis() + seconds * 1000L;
        scheduleReminder(ctx, when, "টাইমার শেষ", "timer");
        return true;
    }

    /** "আমার অ্যালার্ম কী আছে" / "অ্যালার্ম বাতিল করো" - list/cancel
     * internal alarms+reminders from the recorded list. */
    private static boolean handleAlarmListCancel(Context ctx, String text,
                                                 String t, int lang,
                                                 Reply reply,
                                                 boolean forceList) {
        boolean cancel = t.contains("cancel") || text.contains("বাতিল")
                || text.contains("रद्द") || t.contains("batil");
        boolean list = forceList || t.contains("my alarm")
                || t.contains("what alarm")
                || text.contains("কী আছে") || text.contains("কি আছে")
                || text.contains("কী কী") || t.contains("list alarm")
                || text.contains("গুলো বলো") || text.contains("গুলো দেখাও");
        if (!cancel && !list) return false;
        if (forceList) cancel = false;
        SharedPreferences p = ctx.getSharedPreferences("plans",
                Context.MODE_PRIVATE);
        org.json.JSONArray arr;
        try {
            arr = new org.json.JSONArray(p.getString("reminders", "[]"));
        } catch (Exception e) {
            arr = new org.json.JSONArray();
        }
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        int n = 0;
        AlarmManager am = (AlarmManager) ctx.getSystemService(
                Context.ALARM_SERVICE);
        org.json.JSONArray keep = new org.json.JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject r = arr.optJSONObject(i);
            if (r == null) continue;
            long when = r.optLong("when");
            String what = r.optString("what");
            boolean repeats = r.optBoolean("daily")
                    || !r.optString("repeat").isEmpty();
            if (when <= now && !repeats) continue;
            if (cancel && am != null) {
                Intent in = new Intent(ctx, ReminderReceiver.class);
                String kind = r.optString("kind", "reminder");
                am.cancel(PendingIntent.getBroadcast(ctx,
                        (what + when + kind).hashCode(), in,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE));
                am.cancel(PendingIntent.getBroadcast(ctx,
                        (what + when).hashCode(), in,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE));
                n++;
            } else {
                keep.put(r);
                n++;
                if (sb.length() > 0) sb.append("; ");
                sb.append(fmtWhenClear(lang, when))
                        .append(" — ").append(what);
            }
        }
        if (cancel) {
            p.edit().putString("reminders", keep.toString()).commit();
            reply.say(loc(lang,
                    n == 0 ? "No alarm to cancel."
                            : "Alarm cancelled.",
                    n == 0 ? "বাতিল করার মতো অ্যালার্ম নেই।"
                            : "অ্যালার্ম বাতিল করা হলো।",
                    n == 0 ? "रद्द करने जैसा अलार्म नहीं है।"
                            : "अलार्म रद्द कर दिया।"));
        } else {
            reply.say(n == 0
                    ? loc(lang, "No alarm or reminder is set. Say: set alarm 6 am, or remind me in 2 minutes.",
                            "কোনো অ্যালার্ম বা মনে করানো দেওয়া নেই। বলো: সকাল ৬টায় অ্যালার্ম দাও, বা ২ মিনিট পর মনে করিয়ে দিও।",
                            "कोई अलार्म या याद दिलाना नहीं है। बोलो: सुबह 6 बजे अलार्म लगाओ, या 2 मिनट बाद याद दिला देना।")
                    : loc(lang, "Your alarms and reminders: ",
                            "তোমার অ্যালার্ম আর মনে করানো: ",
                            "तुम्हारे अलार्म और याद दिलाने वाले: ")
                            + sb + "।");
        }
        return true;
    }

    /** Bengali / Devanagari name -> Latin letters, so "রাহুল" finds "Rahul"
     * in contacts saved in English. Approximate by design - the fuzzy
     * stage in findContactNumber forgives the rest. */
    private static String transliterateIndic(String s) {
        return ContactMatcher.transliterateIndic(s);
    }

    /** Find a contact's phone number by name. Returns digits in international form, or null.
     * Three tries: the name as spoken, transliterated to Latin (for Bengali /
     * Hindi names), then a fuzzy match on the first word of a contact name. */
    /** All saved contact display names (for the auto-reply contact filter). */
    public static Set<String> allContactNames(Context ctx) {
        Set<String> out = new HashSet<>();
        try {
            Cursor c = ctx.getContentResolver().query(ContactsContract.Contacts.CONTENT_URI,
                    new String[]{ContactsContract.Contacts.DISPLAY_NAME}, null, null, null);
            if (c == null) return out;
            while (c.moveToNext()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) out.add(n.trim());
            }
            c.close();
        } catch (Exception ignored) {}
        return out;
    }

    /** All saved contact numbers, digits only (for the auto-reply filter). */
    public static Set<String> allContactNumbers(Context ctx) {
        Set<String> out = new HashSet<>();
        try {
            Cursor c = ctx.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, null);
            if (c == null) return out;
            while (c.moveToNext()) {
                String n = c.getString(0);
                if (n != null) {
                    String d = digitsOnly(n);
                    if (d.length() >= 7) out.add(d);
                }
            }
            c.close();
        } catch (Exception ignored) {}
        return out;
    }

    /** All saved contacts as [display name, number] pairs, sorted by
     * name, for the auto-reply contact picker. */
    public static List<String[]> allContacts(Context ctx) {
        List<String[]> out = new ArrayList<>();
        try {
            Cursor c = ctx.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER},
                    null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            if (c == null) return out;
            while (c.moveToNext()) {
                String n = c.getString(0);
                String num = c.getString(1);
                if (n == null || n.trim().isEmpty()) continue;
                out.add(new String[]{n.trim(), num == null ? "" : num.trim()});
            }
            c.close();
        } catch (Exception ignored) {}
        return out;
    }

    /** Digits only, for comparing phone numbers. */
    public static String digitsOnly(String s) {
        return s == null ? "" : s.replaceAll("[^0-9]", "");
    }

    /** Confident number for a name, or null. Used where asking is not
     * possible (auto-reply sender matching): a close/weak match
     * returns null rather than risking the wrong person. Stylized
     * contact names match via ContactMatcher normalization. */
    public static String findContactNumber(Context ctx, String name) {
        try {
            ContactMatcher.Result r = ContactMatcher.pick(allContacts(ctx), name);
            if (r.status == ContactMatcher.CONFIDENT) {
                return normalizePhone(r.candidates.get(0).number);
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static String lastDigits(String number) {
        String d = digitsOnly(number);
        return d.length() > 4 ? d.substring(d.length() - 4) : d;
    }

    /** Resolve a spoken name for call / WhatsApp / SMS (v4.9.69).
     * Confident match acts at once; close or weak matches ASK first
     * (pending choice, answered by the next utterance) so a stylized
     * or similar name never silently dials the wrong number. */
    private static void resolveAndAct(Context ctx, String action, String name,
                                      String message, int lang, Reply reply) {
        // Learned alias (v4.9.70): a spoken word Arif taught us
        // ("দিদি" -> Bújàñ) dials directly, whatever the saved style.
        ContactMatcher.Candidate alias = lookupAlias(ctx, name);
        if (alias != null) {
            executeContactAction(ctx, action, alias, message, lang, reply);
            return;
        }
        ContactMatcher.Result r;
        try {
            r = ContactMatcher.pick(allContacts(ctx), name);
        } catch (Exception e) {
            r = null;
        }
        if (r == null || r.status == ContactMatcher.NONE) {
            reply.say(loc(lang, "I could not find " + name + " in your contacts.",
                    name + "-কে তোমার কন্ট্যাক্টে পেলাম না।",
                    "मुझे " + name + " तुम्हारे कॉन्टैक्ट में नहीं मिला।"));
            return;
        }
        if (r.status == ContactMatcher.CONFIDENT) {
            executeContactAction(ctx, action, r.candidates.get(0), message, lang, reply);
            return;
        }
        // Ambiguous: remember the choices and ask.
        askPending(ctx, action, name, message, r.candidates, lang, reply);
    }

    /** Ask which contact (or, for action "alias", which contact a
     * spoken word should be learned for). The next utterance answers. */
    private static void askPending(Context ctx, String action, String spokenName,
            String message, List<ContactMatcher.Candidate> candidates,
            int lang, Reply reply) {
        StringBuilder enc = new StringBuilder();
        for (ContactMatcher.Candidate c : candidates) {
            if (enc.length() > 0) enc.append('\u001e');
            enc.append(c.displayName).append('\u001f').append(c.number);
        }
        ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                .putString("pending_action", action)
                .putString("pending_message", message == null ? "" : message)
                .putBoolean("pending_has_message", message != null)
                .putString("pending_candidates", enc.toString())
                .putString("pending_spoken", spokenName == null ? "" : spokenName)
                .putLong("pending_time", System.currentTimeMillis())
                .apply();
        String verbBn = "call".equals(action) ? "কল" : "sms".equals(action) ? "SMS" : "WhatsApp";
        if (candidates.size() == 1) {
            ContactMatcher.Candidate c = candidates.get(0);
            String who = ContactMatcher.spokenName(c.displayName);
            reply.say(loc(lang,
                    "Should I " + ("call".equals(action) ? "call " : "message ") + who
                            + "? The number ends with " + lastDigits(c.number)
                            + ". Say yes and I will do it.",
                    who + "-কে " + verbBn + " করবো? নম্বরের শেষে " + lastDigits(c.number)
                            + "। হ্যাঁ বললেই করবো।",
                    "क्या मैं " + who + " को " + ("call".equals(action) ? "कॉल" : "मैसेज")
                            + " करूँ? नंबर के आखिर में " + lastDigits(c.number)
                            + " है। हाँ बोलो तो कर दूँगा।"));
        } else {
            StringBuilder bn = new StringBuilder("কাকে " + verbBn + " করবো — ");
            StringBuilder en = new StringBuilder("Who should I "
                    + ("call".equals(action) ? "call" : "message") + " - ");
            StringBuilder hi = new StringBuilder("किसको "
                    + ("call".equals(action) ? "कॉल" : "मैसेज") + " करूँ — ");
            for (int i = 0; i < candidates.size(); i++) {
                ContactMatcher.Candidate c = candidates.get(i);
                String who = ContactMatcher.spokenName(c.displayName);
                String sep = i == 0 ? "" : ", ";
                String orBn = i == candidates.size() - 1 && i > 0 ? "নাকি " : "";
                String orEn = i == candidates.size() - 1 && i > 0 ? "or " : "";
                bn.append(sep).append(orBn).append(who)
                        .append(" (শেষে ").append(lastDigits(c.number)).append(")");
                en.append(sep).append(orEn).append(who)
                        .append(" (ends ").append(lastDigits(c.number)).append(")");
                hi.append(sep).append(who)
                        .append(" (आखिर में ").append(lastDigits(c.number)).append(")");
            }
            bn.append("? নামটা বলো।");
            en.append("? Say the name.");
            hi.append("? नाम बोलो।");
            reply.say(loc(lang, en.toString(), bn.toString(), hi.toString()));
        }
    }

    /** Do the call / WhatsApp / SMS for a chosen contact. The SIM
     * call path: TelecomManager.placeCall, dialer fallback. There is
     * no WhatsApp voice-call-by-name path in the app - WhatsApp here
     * opens the chat (message ready, never auto-sent). */
    private static void executeContactAction(Context ctx, String action,
            ContactMatcher.Candidate cand, String message, int lang, Reply reply) {
        String who = ContactMatcher.spokenName(cand.displayName);
        saveContext(ctx, "contact", who);
        String number = normalizePhone(cand.number);
        if ("call".equals(action)) {
            String dial = dialNumber(number);
            placeCallNumber(ctx, dial,
                    "Calling " + who + " (" + dial + ").",
                    who + "-কে কল করছি (" + dial + ")।",
                    who + " को कॉल कर रहा हूँ (" + dial + ")।",
                    lang, reply);
            return;
        }
        if ("sms".equals(action)) {
            try {
                Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + number));
                if (message != null) i.putExtra("sms_body", message);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                reply.say(loc(lang, "Opening SMS to " + who + ".",
                        who + "-কে SMS খুলছি।", who + " को SMS खोल रहा हूँ।"));
            } catch (Exception e) {
                reply.say(loc(lang, "Could not open SMS.", "SMS খুলতে পারলাম না।",
                        "SMS नहीं खोल पाया।"));
            }
            return;
        }
        // WhatsApp chat open (message ready if given, never auto-sent).
        try {
            String url = "https://wa.me/" + number
                    + (message != null && !message.isEmpty()
                            ? "?text=" + URLEncoder.encode(message, "UTF-8") : "");
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            reply.say(loc(lang,
                    message != null && !message.isEmpty()
                            ? "Opening WhatsApp to " + who + " with your message ready. Tap send."
                            : "Opening WhatsApp to " + who + ".",
                    who + "-এর WhatsApp খুলছি।",
                    who + " का WhatsApp खोल रहा हूँ।"));
        } catch (Exception e) {
            reply.say(loc(lang, "Could not open WhatsApp.", "WhatsApp খুলতে পারলাম না।",
                    "WhatsApp नहीं खोल पाया।"));
        }
    }

    /** Place a SIM call to a dial string, dialer fallback when the
     * CALL_PHONE permission is missing. Shared by contact calls and
     * number-dictation calls (v4.9.70). */
    private static void placeCallNumber(Context ctx, String dial,
            String sayEn, String sayBn, String sayHi, int lang, Reply reply) {
        if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE)
                == PackageManager.PERMISSION_GRANTED) {
            try {
                TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) {
                    tm.placeCall(Uri.parse("tel:" + dial), null);
                    reply.say(loc(lang, sayEn, sayBn, sayHi));
                    return;
                }
            } catch (Exception ignored) {}
        }
        Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + dial));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
        reply.say(loc(lang, "Opening the dialer. Tap call to connect.",
                "ডায়ালারে নম্বর খুলছি। কল বাটনে চাপ দাও।",
                "डायलर में नंबर खोल रहा हूँ। कॉल दबाओ।"));
    }

    // ---- Learned contact aliases (v4.9.70) ----
    // "দিদি" -> Bújàñ's number, learned when Arif picks a candidate
    // from an ask-first prompt or teaches "দিদি মানে বুজন". Stored
    // under both the normalized spoken form and its transliteration,
    // so Bengali/Roman/Hindi spellings of the same word all hit.

    private static java.util.List<String> aliasKeys(String spoken) {
        java.util.List<String> keys = new ArrayList<>();
        String n = ContactMatcher.normalizeName(spoken);
        if (!n.isEmpty()) keys.add(n);
        String latin = ContactMatcher.normalizeName(
                ContactMatcher.transliterateIndic(n));
        if (!latin.isEmpty() && !keys.contains(latin)) keys.add(latin);
        String flat = n.replace(" ", "");
        if (!flat.isEmpty() && !keys.contains(flat)) keys.add(flat);
        return keys;
    }

    private static void saveAlias(Context ctx, String spoken,
                                  String displayName, String number) {
        if (spoken == null || number == null || number.trim().isEmpty()) return;
        if (!digitsOnly(spoken).isEmpty()
                && digitsOnly(spoken).length() == spoken.replaceAll("[^0-9+ ]", "").length()
                && digitsOnly(spoken).length() >= 7) return; // a number, not a name
        SharedPreferences.Editor ed = ctx.getSharedPreferences(
                "contact_alias", Context.MODE_PRIVATE).edit();
        String value = (displayName == null ? "" : displayName) + "\u001f" + number;
        for (String k : aliasKeys(spoken)) ed.putString(k, value);
        ed.apply();
    }

    private static ContactMatcher.Candidate lookupAlias(Context ctx, String spoken) {
        try {
            SharedPreferences ap = ctx.getSharedPreferences(
                    "contact_alias", Context.MODE_PRIVATE);
            for (String k : aliasKeys(spoken)) {
                String v = ap.getString(k, "");
                if (!v.isEmpty()) {
                    String[] f = v.split("\u001f", -1);
                    if (f.length == 2 && !f[1].trim().isEmpty()) {
                        return new ContactMatcher.Candidate(f[0], f[1], 100);
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** "দিদি মানে বুজন" / "মনে রাখো দিদি মানে বুজন" / "bujan mane
     * didi" / "দিদি মানে 9876543210" - teach a spoken word for a
     * contact (or a bare number). Returns false when this is not a
     * teach sentence, so normal memory/chat handling still runs. */
    private static boolean handleAliasTeach(Context ctx, String text,
                                            int lang, Reply reply) {
        String low = text.toLowerCase(Locale.ENGLISH).trim()
                .replaceAll("[?!।,.]+$", "").trim();
        String marker = null;
        for (String m : new String[]{" মানে ", " mane ", " मतलब ", " माने "}) {
            if (low.contains(m)) { marker = m; break; }
        }
        if (marker == null) return false;
        int idx = low.indexOf(marker);
        String left = low.substring(0, idx).trim();
        String right = low.substring(idx + marker.length()).trim();
        boolean explicit = left.startsWith("মনে রাখো") || left.startsWith("মনে রেখো")
                || left.startsWith("remember") || left.startsWith("yaad rakho")
                || left.startsWith("याद रखो") || left.startsWith("याद रखना");
        left = left.replaceFirst("^(মনে রাখো|মনে রেখো|remember|yaad rakho|याद रखो|याद रखना|আচ্ছা)\s+", "")
                .trim();
        right = right.replaceAll("\s*(কল করো|কল|call koro|call karo|call|করো|koro|karo)$", "")
                .trim();
        if (left.isEmpty() || right.isEmpty() || left.split("\\s+").length > 3) return false;
        // Right side is a bare number: alias straight to it.
        DigitCallParser.Result asNumber = DigitCallParser.parse("call " + right);
        if (asNumber.valid) {
            clearPendingContact(ctx);
            saveAlias(ctx, left, asNumber.grouped, asNumber.dial);
            reply.say(loc(lang,
                    "Remembered: when you say " + left + ", I will call " + asNumber.grouped + ".",
                    "মনে রাখলাম: " + left + " বললে " + asNumber.grouped + " নম্বরে কল করবো।",
                    "याद रख लिया: " + left + " बोलोगे तो " + asNumber.grouped + " पर कॉल करूँगा।"));
            return true;
        }
        ContactMatcher.Result r;
        try {
            r = ContactMatcher.pick(allContacts(ctx), right);
        } catch (Exception e) {
            r = null;
        }
        if (r != null && r.status == ContactMatcher.CONFIDENT) {
            ContactMatcher.Candidate c = r.candidates.get(0);
            clearPendingContact(ctx);
            saveAlias(ctx, left, c.displayName, c.number);
            String who = ContactMatcher.spokenName(c.displayName);
            reply.say(loc(lang,
                    "Remembered: " + left + " means " + who + ". Say call " + left + " and I will dial.",
                    "মনে রাখলাম: " + left + " মানে " + who + "। এবার " + left + "কে কল করতে বললেই কল যাবে।",
                    "याद रख लिया: " + left + " मतलब " + who + "। अब " + left + " को कॉल बोलोगे तो कॉल जाएगी।"));
            return true;
        }
        if (r != null && r.status == ContactMatcher.AMBIGUOUS) {
            askPending(ctx, "alias", left, null, r.candidates, lang, reply);
            return true;
        }
        if (explicit) {
            reply.say(loc(lang,
                    "I could not find " + right + " in your contacts. Say the number and I will remember that.",
                    right + "-কে কন্ট্যাক্টে পেলাম না। নম্বরটা বলো, সেটাই মনে রাখবো।",
                    right + " कॉन्टैक्ट में नहीं मिला। नंबर बोलो, वही याद रखूँगा।"));
            return true;
        }
        return false;
    }

    private static void clearPendingContact(Context ctx) {
        ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                .remove("pending_action").remove("pending_message")
                .remove("pending_has_message").remove("pending_candidates")
                .remove("pending_spoken").remove("pending_time").apply();
    }

    /** Answer to a pending "which contact?" question. Returns true if
     * the utterance was consumed as the answer (or a re-ask). */
    private static boolean handlePendingContact(Context ctx, String text, String t,
                                                int lang, Reply reply) {
        SharedPreferences cp = ctx.getSharedPreferences("context", Context.MODE_PRIVATE);
        String action = cp.getString("pending_action", "");
        if (action.isEmpty()) return false;
        if (System.currentTimeMillis() - cp.getLong("pending_time", 0) > 120000) {
            clearPendingContact(ctx);
            return false;
        }
        List<ContactMatcher.Candidate> cands = new ArrayList<>();
        for (String part : cp.getString("pending_candidates", "").split("\u001e")) {
            String[] f = part.split("\u001f", -1);
            if (f.length == 2) cands.add(new ContactMatcher.Candidate(f[0], f[1], 0));
        }
        if (cands.isEmpty()) { clearPendingContact(ctx); return false; }
        String message = cp.getBoolean("pending_has_message", false)
                ? cp.getString("pending_message", "") : null;
        String low = text.toLowerCase(Locale.ENGLISH).trim()
                .replaceAll("[?!।,.]+$", "").trim();

        String[] noWords = {"না", "na", "no", "থাক", "বাদ দাও", "বাদ", "nahi",
                "नहीं", "cancel", "থামো", "রেখে দাও"};
        for (String w : noWords) {
            if (low.equals(w)) {
                clearPendingContact(ctx);
                reply.say(loc(lang, "Okay, cancelled.", "ঠিক আছে, বাদ দিলাম।",
                        "ठीक है, रहने दिया।"));
                return true;
            }
        }
        ContactMatcher.Candidate chosen = null;
        // Ordinal answer: প্রথমটা / second / 2 ...
        String[][] ordinals = {
                {"প্রথম", "প্রথমটা", "first", "pehla", "पहला", "এক নম্বর", "1"},
                {"দ্বিতীয়", "দ্বিতীয়টা", "second", "dusra", "दूसरा", "দুই নম্বর", "2"},
                {"তৃতীয়", "তৃতীয়টা", "third", "teesra", "तीसरा", "তিন নম্বর", "3"}};
        for (int i = 0; i < ordinals.length && i < cands.size() && chosen == null; i++) {
            for (String w : ordinals[i]) {
                if (low.equals(w) || low.startsWith(w + " ")) { chosen = cands.get(i); break; }
            }
        }
        // Name answer: strip command/filler words, then match the
        // candidates with the same matcher (stylized-safe).
        if (chosen == null) {
            String cleaned = cleanAnswerName(text);
            if (!cleaned.isEmpty()) {
                int best = 0;
                ContactMatcher.Candidate bestC = null;
                boolean tie = false;
                for (ContactMatcher.Candidate c : cands) {
                    int sc = ContactMatcher.score(cleaned, c.displayName);
                    if (sc > best) { best = sc; bestC = c; tie = false; }
                    else if (sc == best && sc > 0) tie = true;
                }
                if (bestC != null && best >= 85 && !tie) chosen = bestC;
            }
        }
        // Last-digits answer: "1234" / "শেষে 1234".
        if (chosen == null) {
            String digits = digitsOnly(low);
            if (digits.length() >= 3) {
                for (ContactMatcher.Candidate c : cands) {
                    if (digitsOnly(c.number).endsWith(digits)) {
                        if (chosen != null) { chosen = null; break; }
                        chosen = c;
                    }
                }
            }
        }
        // Yes answer: only unambiguous when one candidate was asked.
        if (chosen == null) {
            String[] yesWords = {"হ্যাঁ", "হা", "ha", "han", "haan", "yes", "ঠিক আছে",
                    "করো", "karo", "ok", "okay", "আচ্ছা", "हाँ", "हां", "जी हाँ", "হুম"};
            boolean yes = false;
            for (String w : yesWords) if (low.equals(w) || low.startsWith(w + " ")) yes = true;
            if (yes) {
                if (cands.size() == 1) {
                    chosen = cands.get(0);
                } else {
                    reply.say(loc(lang, "Which one? Say the name.",
                            "কোনজন? নামটা বলো।", "कौन सा? नाम बोलो।"));
                    return true;
                }
            }
        }
        if (chosen != null) {
            String spoken = cp.getString("pending_spoken", "");
            clearPendingContact(ctx);
            // Learn the spoken word for this contact (v4.9.70), so
            // next time it dials directly - stylized name or not.
            if (!spoken.isEmpty()) saveAlias(ctx, spoken, chosen.displayName, chosen.number);
            if ("alias".equals(action)) {
                String who = ContactMatcher.spokenName(chosen.displayName);
                reply.say(loc(lang,
                        "Remembered: " + spoken + " means " + who + ".",
                        "মনে রাখলাম: " + spoken + " মানে " + who + "।",
                        "याद रख लिया: " + spoken + " मतलब " + who + "।"));
                return true;
            }
            executeContactAction(ctx, action, chosen, message, lang, reply);
            return true;
        }
        // A fresh command cancels the question and runs normally.
        if (t.startsWith("call ") || t.startsWith("open ") || t.startsWith("whatsapp ")
                || t.startsWith("message ") || t.startsWith("sms ") || t.startsWith("search ")
                || t.startsWith("play ") || t.startsWith("read screen")
                || t.contains("flashlight") || t.contains("weather")) {
            clearPendingContact(ctx);
            return false;
        }
        // Not an answer: cancel silently and let it run as a fresh
        // command - never re-ask (v4.9.78 pending hygiene).
        clearPendingContact(ctx);
        return false;
    }

    /** "হ্যাঁ রহিমকে কল করো" -> "রহিম" for candidate matching. */
    private static String cleanAnswerName(String text) {
        String n = ContactMatcher.normalizeName(text);
        StringBuilder sb = new StringBuilder();
        for (String w : n.split(" ")) {
            if (w.equals("কল") || w.equals("করো") || w.equals("call") || w.equals("koro")
                    || w.equals("karo") || w.equals("হ্যাঁ") || w.equals("হা")
                    || w.equals("yes") || w.equals("ha") || w.equals("whatsapp")
                    || w.equals("মেসেজ") || w.equals("কে") || w.equals("ke")
                    || w.equals("না") || w.equals("নাকি") || w.equals("no")
                    || w.equals("nahi") || w.equals("नहीं")
                    || w.equals("को") || w.equals("हाँ")) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(w);
        }
        return ContactMatcher.normalizeName(sb.toString());
    }

    /** A tel: URI needs the leading "+" for an international number.
     * findContactNumber returns digits only (e.g. 919876543210), and dialing
     * "tel:919876543210" makes the Phone app read it as a 12-digit domestic
     * number and say "invalid number". */
    private static String dialNumber(String number) {
        if (number == null) return "";
        if (number.length() > 10) return "+" + number;
        return number;
    }

    private static String normalizePhone(String raw) {
        String r = raw.replaceAll("[^0-9+]", "");
        if (r.startsWith("+")) return r.substring(1);
        if (r.startsWith("0")) r = r.substring(1);
        if (r.length() == 10) return "91" + r; // India default
        return r;
    }

    /** Is this phone number saved in the contacts? (Used by call screening.) */
    public static boolean isContact(Context ctx, String number) {
        try {
            String digits = number.replaceAll("[^0-9]", "");
            if (digits.length() > 10) digits = digits.substring(digits.length() - 10);
            ContentResolver cr = ctx.getContentResolver();
            Cursor c = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},
                    ContactsContract.CommonDataKinds.Phone.NUMBER + " LIKE ?",
                    new String[]{"%" + digits + "%"}, null);
            boolean found = c != null && c.moveToFirst();
            if (c != null) c.close();
            return found;
        } catch (Exception e) {
            return false;
        }
    }

    /** Toggle the flashlight (Home quick-action button). Returns the new state. */
    public static boolean toggleFlashlight(Context ctx) {
        boolean on = !flashlightOn;
        if (setTorch(ctx, on)) { flashlightOn = on; return on; }
        return flashlightOn;
    }

    private static boolean setTorch(Context ctx, boolean on) {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return false;
            String[] ids = cm.getCameraIdList();
            if (ids.length == 0) return false;
            cm.setTorchMode(ids[0], on);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Weather for Kolkata, in the user's language (0 = English, 1 = Bengali, 2 = Hindi). */
    static String fetchWeather(int lang) {
        try {
            URL url = new URL("https://api.open-meteo.com/v1/forecast?latitude=22.57&longitude=88.36&current=temperature_2m,weather_code,wind_speed_10m");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONObject cur = new JSONObject(sb.toString()).getJSONObject("current");
            double temp = cur.getDouble("temperature_2m");
            double wind = cur.getDouble("wind_speed_10m");
            int code = cur.getInt("weather_code");
            String condEn = code == 0 ? "clear sky" : code <= 3 ? "cloudy" : code <= 67 ? "rainy" : code <= 77 ? "snowy" : "stormy";
            String condBn = code == 0 ? "পরিষ্কার আকাশ" : code <= 3 ? "মেঘলা" : code <= 67 ? "বৃষ্টি" : code <= 77 ? "তুষার" : "ঝ\u09DC";
            String condHi = code == 0 ? "साफ़ आसमान" : code <= 3 ? "बादल" : code <= 67 ? "बारिश" : code <= 77 ? "बर्फ़" : "तूफ़ान";
            String cond = lang == 1 ? condBn : lang == 2 ? condHi : condEn;
            if (lang == 1) return "কলকাতা\u09DF " + temp + "°, " + cond + ", বাতাস " + wind + " কিমি/ঘণ্টা।";
            if (lang == 2) return "कोलकाता में " + temp + "°, " + cond + ", हवा " + wind + " किमी/घंटा।";
            return "Kolkata: " + temp + "°C, " + cond + ", wind " + wind + " km/h.";
        } catch (Exception e) {
            return lang == 1 ? "আবহাও\u09DFা আনতে পারলাম না। ইন্টারনেট দেখো।"
                    : lang == 2 ? "मौसम नहीं ला पाया। इंटरनेट देखो।"
                    : "Could not fetch the weather. Check your internet.";
        }
    }

    /** Top headlines from Google News RSS (free, no key). */
    /** News in the user's language (0 = English, 1 = Bengali, 2 = Hindi). */
    private static String fetchNews(int lang) {
        try {
            String hl = lang == 1 ? "bn" : lang == 2 ? "hi" : "en-IN";
            String ceid = lang == 1 ? "IN:bn" : lang == 2 ? "IN:hi" : "IN:en";
            URL url = new URL("https://news.google.com/rss?hl=" + hl + "&gl=IN&ceid=" + ceid);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            XmlPullParser p = Xml.newPullParser();
            p.setInput(conn.getInputStream(), "UTF-8");
            List<String> titles = new ArrayList<>();
            int event = p.getEventType();
            boolean inItem = false;
            while (event != XmlPullParser.END_DOCUMENT && titles.size() < 3) {
                if (event == XmlPullParser.START_TAG) {
                    if ("item".equals(p.getName())) inItem = true;
                    else if (inItem && "title".equals(p.getName())) titles.add(p.nextText());
                } else if (event == XmlPullParser.END_TAG && "item".equals(p.getName())) {
                    inItem = false;
                }
                event = p.next();
            }
            if (titles.isEmpty()) return lang == 1 ? "এখন কোনো খবর নেই।" : lang == 2 ? "अभी कोई खबर नहीं।" : "No headlines right now.";
            StringBuilder sb = new StringBuilder(lang == 1 ? "আজকের প্রধান খবর:\n" : lang == 2 ? "आज की मुख्य खबरें:\n" : "Today's top headlines:\n");
            for (int i = 0; i < titles.size(); i++) sb.append((i + 1)).append(". ").append(titles.get(i)).append("\n");
            return sb.toString().trim();
        } catch (Exception e) {
            return lang == 1 ? "খবর আনতে পারলাম না। ইন্টারনেট দেখো।" : lang == 2 ? "खबरें नहीं ला पाया। इंटरनेट देखो।" : "Could not fetch the news. Check your internet.";
        }
    }

    /** Small GET helper shared by the free no-key APIs. Returns null on failure. */
    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "BlackMaskAI/1.0");
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String fmtMoney(double v) {
        if (v >= 1000) return String.format(Locale.ENGLISH, "%,.0f", v);
        if (v >= 1) return String.format(Locale.ENGLISH, "%,.2f", v);
        return String.format(Locale.ENGLISH, "%.4f", v);
    }

    /** Coin name in the user's words -> CoinGecko id. Null = show the top coins. */
    private static String coinId(String t) {
        if (t.contains("bitcoin") || t.contains("btc")) return "bitcoin";
        if (t.contains("ethereum") || t.contains(" eth")) return "ethereum";
        if (t.contains("dogecoin") || t.contains("doge")) return "dogecoin";
        if (t.contains("solana") || t.contains(" sol")) return "solana";
        if (t.contains("ripple") || t.contains("xrp")) return "ripple";
        if (t.contains("litecoin") || t.contains("ltc")) return "litecoin";
        if (t.contains("cardano") || t.contains("ada")) return "cardano";
        if (t.contains("polygon") || t.contains("matic")) return "matic-network";
        if (t.contains("binance") || t.contains("bnb")) return "binancecoin";
        if (t.contains("tron") || t.contains("trx")) return "tron";
        if (t.contains("tether") || t.contains("usdt")) return "tether";
        if (t.contains("shiba") || t.contains("shib")) return "shiba-inu";
        if (t.contains("pepe")) return "pepe";
        return null;
    }

    /** Crypto prices from CoinGecko (free, no key). */
    private static String fetchCrypto(String coin) {
        try {
            String ids = coin != null ? coin : "bitcoin,ethereum,dogecoin";
            String json = httpGet("https://api.coingecko.com/api/v3/simple/price?ids=" + ids + "&vs_currencies=usd,inr");
            if (json == null) return "Could not fetch crypto prices. Check your internet.";
            JSONObject o = new JSONObject(json);
            StringBuilder sb = new StringBuilder();
            for (String id : ids.split(",")) {
                if (!o.has(id)) continue;
                JSONObject c = o.getJSONObject(id);
                String name = id.substring(0, 1).toUpperCase(Locale.ENGLISH) + id.substring(1);
                sb.append(name).append(": $").append(fmtMoney(c.getDouble("usd")))
                        .append("  (\u20B9").append(fmtMoney(c.optDouble("inr", 0))).append(")\n");
            }
            String out = sb.toString().trim();
            return out.isEmpty() ? "Could not find that coin. Try: bitcoin price." : out;
        } catch (Exception e) {
            return "Could not fetch crypto prices. Check your internet.";
        }
    }

    /** Currency rates from exchangerate-api (free, no key). */
    private static String fetchCurrency(double amount, String from, String to) {
        try {
            String json = httpGet("https://open.er-api.com/v6/latest/" + from);
            if (json == null) return "Could not fetch exchange rates. Check your internet.";
            JSONObject o = new JSONObject(json);
            if (!"success".equals(o.optString("result"))) return "Could not fetch exchange rates.";
            double rate = o.getJSONObject("rates").getDouble(to);
            double out = amount * rate;
            return fmtMoney(amount) + " " + from + " = " + fmtMoney(out) + " " + to
                    + "  (1 " + from + " = " + fmtMoney(rate) + " " + to + ")";
        } catch (Exception e) {
            return "Could not convert. Try like: convert 100 usd to inr.";
        }
    }

    /** Word meaning from dictionaryapi.dev (free, no key). */
    private static String fetchMeaning(String word) {
        try {
            String json = httpGet("https://api.dictionaryapi.dev/api/v2/entries/en/" + URLEncoder.encode(word, "UTF-8"));
            if (json == null) return "Could not fetch the meaning. Check your internet.";
            JSONObject entry = new JSONArray(json).getJSONObject(0);
            JSONArray meanings = entry.getJSONArray("meanings");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < meanings.length() && i < 2; i++) {
                JSONObject m = meanings.getJSONObject(i);
                JSONArray defs = m.getJSONArray("definitions");
                if (defs.length() == 0) continue;
                sb.append(m.optString("partOfSpeech", "")).append(": ")
                        .append(defs.getJSONObject(0).optString("definition", "")).append("\n");
                String ex = defs.getJSONObject(0).optString("example", "");
                if (!ex.isEmpty()) sb.append("Example: ").append(ex).append("\n");
            }
            String out = sb.toString().trim();
            return out.isEmpty() ? "No meaning found for " + word + "." : word + ":\n" + out;
        } catch (Exception e) {
            return "No meaning found for " + word + ". Check the spelling.";
        }
    }

    /** Joke from JokeAPI (free, no key). Null = use a local joke instead. */
    private static String fetchJoke() {
        try {
            String json = httpGet("https://v2.jokeapi.dev/joke/Any?type=single&blacklistFlags=nsfw,religious,political,racist,sexist,explicit");
            if (json == null) return null;
            JSONObject o = new JSONObject(json);
            if (o.optBoolean("error", true)) return null;
            String j = o.optString("joke", null);
            return (j == null || j.isEmpty()) ? null : j;
        } catch (Exception e) {
            return null;
        }
    }

    /** Random fact from uselessfacts (free, no key). */
    private static String fetchFact() {
        try {
            String json = httpGet("https://uselessfacts.jsph.pl/api/v2/facts/random?language=en");
            if (json == null) return "Could not fetch a fact. Check your internet.";
            return new JSONObject(json).optString("text", "Could not fetch a fact right now.");
        } catch (Exception e) {
            return "Could not fetch a fact. Check your internet.";
        }
    }

    /** Inspirational quote from ZenQuotes (free, no key). */
    private static String fetchQuote() {
        try {
            String json = httpGet("https://zenquotes.io/api/random");
            if (json == null) return "Could not fetch a quote. Check your internet.";
            JSONObject o = new JSONArray(json).getJSONObject(0);
            return "\u201C" + o.optString("q", "") + "\u201D\n\u2014 " + o.optString("a", "");
        } catch (Exception e) {
            return "Could not fetch a quote. Check your internet.";
        }
    }

    /** Advice from Advice Slip (free, no key). */
    private static String fetchAdvice() {
        try {
            String json = httpGet("https://api.adviceslip.com/advice");
            if (json == null) return "Could not fetch advice. Check your internet.";
            return new JSONObject(json).getJSONObject("slip").optString("advice", "Could not fetch advice right now.");
        } catch (Exception e) {
            return "Could not fetch advice. Check your internet.";
        }
    }

    /** Daily horoscope from horoscope-app-api (free, no key). */
    private static String fetchHoroscope(String sign) {
        try {
            String json = httpGet("https://horoscope-app-api.vercel.app/api/v1/get-horoscope/daily?sign=" + sign + "&day=today");
            if (json == null) return "Could not fetch the horoscope. Check your internet.";
            JSONObject d = new JSONObject(json).getJSONObject("data");
            return d.optString("sign", sign) + " today (" + d.optString("date", "") + "):\n" + d.optString("horoscope", "");
        } catch (Exception e) {
            return "Could not fetch the horoscope. Check your internet.";
        }
    }

    /** Free keyless AI chat (Pollinations). Used when no Gemini key is saved, so the app talks with zero setup. Returns null on failure.
     * The prompt tells the AI which language the user speaks - Bengali written
     * in Latin letters gets a Bengali-script reply. Tries twice: the free
     * service sometimes drops a request. */
    public static String freeChat(Context ctx, String prompt) {
        // (v4.9.43) Offline brain: no net, no waiting - the two 30s
        // timeouts used to make every offline chat hang for a minute.
        if (!isOnline(ctx)) return null;
        String q;
        try {
            q = URLEncoder.encode(aiSystemPrompt(ctx, prompt) + " User: " + prompt, "UTF-8");
        } catch (Exception e) {
            return null;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL("https://text.pollinations.ai/" + q).openConnection();
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", "BlackMaskAI/1.0");
                if (conn.getResponseCode() != 200) continue;
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append("\n");
                br.close();
                String out = sb.toString().trim();
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                // Retry once, then give up.
            } finally {
                if (conn != null) conn.disconnect();
            }
            try { Thread.sleep(1500); } catch (Exception ignored) {}
        }
        return null;
    }

    // ---------- brain: understand any phrasing (v4.9.16) ----------

    /** The brain: turn what the user said into one canonical command the
     * app can run ("open youtube", "play arijit singh on youtube",
     * "call Maa") - no command words needed, any phrasing works, in
     * Bengali, Hindi or English, mixed if needed. Uses the Gemini key
     * when one is saved, otherwise the free keyless AI (Pollinations),
     * so it works WITH a key AND without one. Returns null when the
     * words map to no action - then the caller chats as usual.
     * Blocking - call on a background thread. */
    public static String parseIntentCommand(Context ctx, String heard) {
        if (heard == null || heard.trim().isEmpty()) return null;
        // (v4.9.43) Offline brain: the net brain cannot run without net,
        // so skip it at once instead of waiting out two slow failures.
        if (!isOnline(ctx)) return null;
        String prompt = intentPrompt(heard.trim());
        SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        String key = p.getString("gemini_key", "");
        String raw = null;
        if (!key.isEmpty()) raw = askGeminiIntent(key, prompt);
        if (raw == null) raw = askPollinationsIntent(prompt);
        String cmd = extractCmd(raw);
        if (cmd == null || cmd.isEmpty()) return null;
        // Same words the user said: handle() already failed on them,
        // so running them again would only loop back to chat.
        if (normalizeCommand(cmd).equalsIgnoreCase(normalizeCommand(heard))) return null;
        return cmd;
    }

    /** AI chat reply for auto-reply (v4.9.18): Gemini key if saved,
     * otherwise the free keyless AI. The prompt is sent as-is (no chat
     * persona added), so the caller controls the language and the
     * wording. Returns null on failure. Blocking - call on a
     * background thread. */
    public static String aiChatReply(Context ctx, String prompt) {
        // (v4.9.48) Same creator answer as the app chat - the raw AI
        // prompt has no persona, so it would say Google made the app.
        String made = creatorReply(normalizeCommand(prompt), getPreferredLang(ctx));
        if (made != null) return made;
        SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        String key = p.getString("gemini_key", "");
        String out = null;
        if (!key.isEmpty()) out = askGeminiIntent(key, prompt);
        if (out == null) out = askPollinationsIntent(prompt);
        return out;
    }

    /** Is a Gemini key saved? Image understanding needs one - the free
     * keyless AI is text-only (v4.9.55). */
    public static boolean hasGeminiKey(Context ctx) {
        return !ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("gemini_key", "").isEmpty();
    }

    /** AI reply that can SEE a picture (v4.9.55, auto-reply photo /
     * sticker): the bitmap from the notification is shrunk, JPEG'd and
     * sent to the same Gemini generateContent endpoint as inline_data,
     * with the caller's prompt. Returns null when no key is saved or
     * Gemini cannot be reached - the caller then falls back to a plain
     * acknowledgement that does not pretend to see the picture.
     * Blocking - call on a background thread. The key is read from
     * SharedPreferences and never logged. */
    public static String aiImageReply(Context ctx, Bitmap bitmap, String prompt) {
        if (bitmap == null) return null;
        String key = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("gemini_key", "");
        if (key.isEmpty()) return null;
        String b64;
        try {
            Bitmap small = bitmap;
            int w = bitmap.getWidth(), h = bitmap.getHeight();
            int max = 768;
            if (w > max || h > max) {
                float scale = (float) max / Math.max(w, h);
                small = Bitmap.createScaledBitmap(bitmap,
                        Math.max(1, Math.round(w * scale)),
                        Math.max(1, Math.round(h * scale)), true);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 70, bos);
            b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
        for (String model : new String[]{"gemini-3.1-flash-lite", "gemini-3.5-flash-lite"}) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/"
                        + model + ":generateContent?key=" + URLEncoder.encode(key, "UTF-8"));
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(30000);
                conn.setDoOutput(true);
                JSONObject body = new JSONObject();
                JSONArray contents = new JSONArray();
                JSONObject content = new JSONObject();
                JSONArray parts = new JSONArray();
                parts.put(new JSONObject().put("text", prompt));
                JSONObject inline = new JSONObject();
                inline.put("mime_type", "image/jpeg");
                inline.put("data", b64);
                parts.put(new JSONObject().put("inline_data", inline));
                content.put("parts", parts);
                contents.put(content);
                body.put("contents", contents);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes("UTF-8"));
                }
                if (conn.getResponseCode() != 200) continue;
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONObject res = new JSONObject(sb.toString());
                String out = res.getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts")
                        .getJSONObject(0).getString("text").trim();
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                // Try the next model.
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    /** Short prompt: the actions the app can do, in the exact wordings
     * handle() understands. Kept short on purpose - the free AI is
     * called with a GET URL, which cannot be very long. */
    private static String intentPrompt(String heard) {
        return "You turn a spoken request into one app command. The user speaks Bengali, Hindi, Banglish, Hinglish or English, often in broken or partial sentences - understand the INTENT behind any phrasing and map it to the CLOSEST action from the list below. Never invent an action that is not in the list. Reply with ONLY JSON like {\"cmd\": \"open youtube\", \"conf\": 90, \"ask\": \"\"} where conf is your confidence 0-100. If confidence is below 55 but it might be an action, set cmd to your best guess and ask to ONE short clarifying question IN THE USER'S OWN LANGUAGE AND SCRIPT. If it is plain chat or a question with no action, {\"cmd\": \"\", \"conf\": 0, \"ask\": \"\"}. "
                + "The text may have speech-recognition errors; correct them from context. "
                + "Use these exact wordings: open <app>; play <song> on youtube; search <words>; youtube search <words>; turn location on/off; turn hotspot on/off; turn dark mode on/off; turn battery saver on/off; turn data saver on/off; pause music; next song; previous song; missed calls; screen record; stop recording; <first thing> then <second thing>; call <name>; call <10-digit number, digits exactly as spoken>; whatsapp <name> <message>; sms <name> <message>; "
                + "weather; weather in <city>; time; time in <city>; date; news; cricket score; meaning of <word>; translate <text> to <language>; calculate <expression>; "
                + "set alarm <time>; set timer <minutes>; remind me <thing> at <time>; for a reminder or alarm in Bengali/Hindi/Roman (মনে করিয়ে দিও / অ্যালার্ম দাও / এলার্ম দাও / জাগিয়ে দিও / याद दिला देना) reply with the user's exact words as the cmd; turn flashlight on/off; turn wifi on/off; sos; remember <thing> (anything the user asks to remember, e.g. remember 2447 or remember my bike number is WB12AB3456); what do you remember; forget <thing>; read screen; read screen verbatim (only when the user explicitly asks to read everything exactly / হুবহু / सब); read screen last (only the last/latest message); read screen today (only today's messages); screen question <the question> (only when asking about what is on the screen); see screen <the question> (only when asking to LOOK at the picture/video/photo on the screen, e.g. স্ক্রিনে কী আছে দেখো / ছবিটা দেখো / screen dekho); draft reply (only when asking to write a reply to the open chat); remember from screen (only when asking to remember something from the screen with nothing else said); identify song (only when asking which song is playing / to recognize the song); danger alarm (only when asking to sound the danger alarm / siren); email company <company> <problem> (only when asking to email a company about a problem - keep the company and problem in the user's words); plan <the user's exact words> (only for a scheduled multi-step plan at a future time, e.g. tomorrow 6am wake me and tell weather); what did i say yesterday (only when asking about an earlier conversation - keep any topic word after it); plan my day (only when asking to arrange today's day); who messaged today (only when asking who messaged today / today's message summary); my taught commands (only when asking which taught commands exist); my habits (only when asking what habits were learned); phone problem <the user's exact words> (only when describing a problem with the phone itself - net, battery, storage, sound, app not opening, OR asking to go to a settings page/option, e.g. About phone-এ যাও / ব্যাটারি সেটিং-এ যাও / storage option kholo - the app taps through settings itself); screen agent <the user's exact task> (only for a multi-step task inside an app that no ready action covers, e.g. Flipkart-e juto khuje cart-e rakho / gallery-r sesh chhobita didike pathao / YouTube-e gaan search kore chalao - the app sees the screen and taps step by step). If the user TEACHES a command (আমি 'বাড়ি যাচ্ছি' বললে মাকে মেসেজ পাঠাবে / when I say I'm home, message Maa), or says a phrase that might be a taught trigger, reply with the user's exact words as the cmd. "
                + "Plain questions and chats get empty cmd. "
                + "User said (Bengali, Hindi or English, maybe mixed): \"" + heard + "\"";
    }

    /** Ask Gemini for the intent (same models + call shape as the
     * chat path). The prompt is sent as-is, no chat persona added. */
    private static String askGeminiIntent(String apiKey, String prompt) {
        for (String model : new String[]{"gemini-3.1-flash-lite", "gemini-3.5-flash-lite"}) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/"
                        + model + ":generateContent?key=" + URLEncoder.encode(apiKey, "UTF-8"));
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(30000);
                conn.setDoOutput(true);
                JSONObject body = new JSONObject();
                JSONArray contents = new JSONArray();
                JSONObject content = new JSONObject();
                JSONArray parts = new JSONArray();
                parts.put(new JSONObject().put("text", prompt));
                content.put("parts", parts);
                contents.put(content);
                body.put("contents", contents);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes("UTF-8"));
                }
                if (conn.getResponseCode() != 200) continue;
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONObject res = new JSONObject(sb.toString());
                String out = res.getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts")
                        .getJSONObject(0).getString("text").trim();
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                // Try the next model.
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    /** Ask the free keyless AI for the intent (same shape as freeChat). */
    private static String askPollinationsIntent(String prompt) {
        String q;
        try {
            q = URLEncoder.encode(prompt, "UTF-8");
        } catch (Exception e) {
            return null;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL("https://text.pollinations.ai/" + q).openConnection();
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", "BlackMaskAI/1.0");
                if (conn.getResponseCode() != 200) continue;
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append("\n");
                br.close();
                String out = sb.toString().trim();
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                // Retry once, then give up.
            } finally {
                if (conn != null) conn.disconnect();
            }
            try { Thread.sleep(1500); } catch (Exception ignored) {}
        }
        return null;
    }

    /** Pull the command out of the AI's answer. Prefers the JSON block;
     * if the free AI answered in plain words instead, takes the first
     * line when it already reads like a command. */
    /** Pull the command out of the AI's answer (v4.9.78 powerful
     * brain): confidence-gated. Low confidence returns an
     * "\u0001ASK:" clarifying question in his language instead of
     * doing the wrong thing or nothing; invented actions that do
     * not start with a known verb are rejected the same way. */
    private static String extractCmd(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        int a = s.indexOf('{'), b = s.lastIndexOf('}');
        if (a >= 0 && b > a) {
            try {
                JSONObject j = new JSONObject(s.substring(a, b + 1));
                String cmd = j.optString("cmd", "").trim();
                int conf = j.optInt("conf", 80);
                String ask = j.optString("ask", "").trim();
                if (cmd.isEmpty()) {
                    return (!ask.isEmpty() && conf > 0)
                            ? "\u0001ASK:" + ask : null;
                }
                if (cmd.length() > 200) return null;
                if (conf < 55 || !knownCmdShape(cmd)) {
                    return ask.isEmpty() ? null : "\u0001ASK:" + ask;
                }
                return cmd;
            } catch (Exception ignored) {}
        }
        String first = s.split("\n")[0].trim().replaceAll("^\"|\"$", "");
        String low = first.toLowerCase(Locale.ENGLISH);
        for (String v : new String[]{"open ", "play ", "search ", "call ", "whatsapp ", "sms ",
                "weather", "time", "date", "news", "translate ", "calculate ", "set alarm",
                "set timer", "turn flashlight", "turn wifi", "sos", "remind me", "remember ",
                "meaning of ", "cricket", "what do you remember", "forget ",
                "identify song", "email company", "plan ", "plan my day", "what did i say",
                "phone problem"}) {
            if (low.startsWith(v)) return first.length() > 200 ? null : first;
        }
        return null;
    }

    /** Only built-in action shapes may run from AI routing. */
    private static boolean knownCmdShape(String cmd) {
        String low = cmd.toLowerCase(Locale.ENGLISH).trim();
        String[] verbs = {"open ", "play ", "search ", "youtube search",
                "turn ", "pause", "next song", "previous song", "missed calls",
                "screen record", "stop recording", "call ", "whatsapp ",
                "sms ", "weather", "time", "date", "news", "cricket",
                "meaning of", "translate ", "calculate ", "set alarm",
                "set timer", "remind me", "sos", "remember", "what do you remember",
                "forget ", "read screen", "screen question", "see screen", "draft reply",
                "identify song", "danger alarm", "email company", "plan", "screen agent",
                "what did i say", "who messaged today", "my taught commands",
                "my habits", "phone problem", "scroll", "lock", "silent",
                "volume", "brightness", "battery", "storage", "where am i",
                "flashlight", "screenshot", "take a photo", "joke", "fact",
                "quote", "advice", "horoscope", "crypto", "convert",
                "good morning", "help"};
        for (String v : verbs) if (low.startsWith(v)) return true;
        // Exact-words passthrough (memory/teach/taught trigger in
        // his own script) is a built path, not an invented action.
        return hasIndicScript(cmd);
    }

    private static String langCode(String name) {
        String n = name.toLowerCase(Locale.ENGLISH).trim();
        switch (n) {
            case "bengali": case "bangla": return "bn";
            case "hindi": return "hi";
            case "english": return "en";
            case "urdu": return "ur";
            case "arabic": return "ar";
            case "spanish": return "es";
            case "french": return "fr";
            case "german": return "de";
            case "tamil": return "ta";
            case "telugu": return "te";
            case "marathi": return "mr";
            case "punjabi": return "pa";
            case "gujarati": return "gu";
            case "japanese": return "ja";
            case "korean": return "ko";
            case "russian": return "ru";
            case "portuguese": return "pt";
            default: return null;
        }
    }

    /** Translate with Google's free endpoint (no key). */
    private static String translate(String text, String lang) {
        try {
            String urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl="
                    + lang + "&dt=t&q=" + URLEncoder.encode(text, "UTF-8");
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONArray arr = new JSONArray(sb.toString());
            JSONArray parts = arr.getJSONArray(0);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) out.append(parts.getJSONArray(i).getString(0));
            return out.toString().trim();
        } catch (Exception e) {
            return "Could not translate. Check your internet.";
        }
    }

    /** Morning briefing text: time + weather + headlines (blocking - call on a thread). */
    public static String getBriefingText() {
        String time = new SimpleDateFormat("hh:mm a, EEEE, dd MMMM yyyy", Locale.getDefault()).format(new Date());
        StringBuilder sb = new StringBuilder("It is " + time + ".\n");
        sb.append(fetchWeather(0)).append("\n");
        sb.append(fetchNews(0));
        return sb.toString();
    }

    /** Daily 7 AM morning briefing on or off. */
    public static void setMorningBriefing(Context ctx, boolean on) {
        try {
            Intent i = new Intent(ctx, MorningBriefingReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            if (on) {
                Calendar cal = Calendar.getInstance();
                cal.set(Calendar.HOUR_OF_DAY, 7);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                if (cal.getTimeInMillis() <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1);
                am.setInexactRepeating(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
            } else {
                am.cancel(pi);
            }
        } catch (Exception ignored) {}
    }

    /** Send a play/pause/next/previous key to the active music player. */
    private static void mediaKey(Context ctx, int keyCode) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        } catch (Exception ignored) {}
    }

    // ---------- find my phone (ring) ----------

    private static Ringtone currentRing;
    private static boolean antiTheftRinging = false;
    private static final Handler ringHandler = new Handler(Looper.getMainLooper());
    private static Runnable volumeGuard;

    private static int smsSentSeq = 0;

    /** Send an SMS, split into parts when it is long. A long message with
     * Bengali text (like the SOS message with its Maps link) is 2+ parts, and
     * sendTextMessage fails on many carriers for those - that is why the SOS
     * SMS failed even with an unlimited pack. Only the LAST part carries the
     * sent intent, so the result is reported exactly once. */
    private static void sendMultipart(SmsManager sms, String num, String msg, PendingIntent sent) {
        java.util.ArrayList<String> parts = sms.divideMessage(msg);
        java.util.ArrayList<PendingIntent> sentIntents = new java.util.ArrayList<>();
        for (int i = 0; i < parts.size(); i++) sentIntents.add(i == parts.size() - 1 ? sent : null);
        sms.sendMultipartTextMessage(num, null, parts, sentIntents, null);
    }

    /** Send one SMS and get the radio's real result (SmsSentReceiver shows it).
     * Numbers are normalized first (spaces/dashes/parens removed).
     * The sent intent also carries the message + the subscription used, so
     * SmsSentReceiver can retry through the OTHER SIM when the first one fails.
     * Returns false if the SEND_SMS permission is missing or the send threw. */
    public static boolean sendSmsReported(Context ctx, String to, String msg, String tag) {
        if (to == null) return false;
        String num = to.replaceAll("[\\s\\-()]", "");
        if (num.isEmpty()) return false;
        if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return false;
        try {
            int sub = -1;
            try { sub = SubscriptionManager.getDefaultSmsSubscriptionId(); } catch (Exception ignored) {}
            Intent i = new Intent(ctx, SmsSentReceiver.class);
            i.putExtra("to", num);
            i.putExtra("msg", msg);
            i.putExtra("tag", tag);
            i.putExtra("sub", sub);
            i.putExtra("tried", sub >= 0 ? String.valueOf(sub) : "");
            PendingIntent sent = PendingIntent.getBroadcast(ctx, ++smsSentSeq, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            sendMultipart(SmsManager.getDefault(), num, msg, sent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Send one SMS through a specific subscription (used by the retry in
     * SmsSentReceiver when the default SIM failed). "tried" lists the sub ids
     * already attempted, so the retry never loops back to the same SIM. */
    public static boolean sendSmsViaSub(Context ctx, String to, String msg, String tag, int subId, String tried) {
        if (to == null || msg == null) return false;
        if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return false;
        try {
            Intent i = new Intent(ctx, SmsSentReceiver.class);
            i.putExtra("to", to);
            i.putExtra("msg", msg);
            i.putExtra("tag", tag);
            i.putExtra("sub", subId);
            i.putExtra("tried", tried == null ? "" : tried);
            PendingIntent sent = PendingIntent.getBroadcast(ctx, ++smsSentSeq, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            sendMultipart(SmsManager.getSmsManagerForSubscriptionId(subId), to, msg, sent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Location as a Maps link (v4.9.9). Prefers a fresh fix; else the
     * last saved location (recorded every 15 min while location was on,
     * used if less than a day old); else the cell tower, which the owner
     * can look up online. A fresh fix is impossible while the Location
     * switch is off - Android blocks it for every app, so the saved
     * place + tower is the honest fallback. Returns "" only when
     * nothing is known at all. */
    public static String locationLink(Context ctx) {
        try {
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
                android.location.Location found = null;
                if (lm != null) {
                    found = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                    if (found == null) found = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                }
                if (found != null) {
                    ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                            .putString("saved_loc_lat", String.valueOf(found.getLatitude()))
                            .putString("saved_loc_lng", String.valueOf(found.getLongitude()))
                            .putLong("saved_loc_time", System.currentTimeMillis()).apply();
                    boolean live = System.currentTimeMillis() - found.getTime() < 180000;
                    return "https://maps.google.com/?q=" + found.getLatitude() + "," + found.getLongitude()
                            + (live ? RingLocGuard.t(ctx, " (live location)", " (লাইভ লোকেশন)", " (लाइव लोकेशन)")
                                    : RingLocGuard.t(ctx, " (last known location)", " (শেষ জানা লোকেশন)", " (आखिरी ज्ञात लोकेशन)"));
                }
            }
            // No fresh fix (location off, or no fix yet): last saved place.
            SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            String lat = p.getString("saved_loc_lat", "");
            String lng = p.getString("saved_loc_lng", "");
            long when = p.getLong("saved_loc_time", 0);
            if (!lat.isEmpty() && !lng.isEmpty() && when > 0
                    && System.currentTimeMillis() - when < 24 * 60 * 60 * 1000L) {
                long mins = (System.currentTimeMillis() - when) / 60000;
                String age = mins < 1
                        ? RingLocGuard.t(ctx, "just now", "এইমাত্র", "अभी")
                        : mins + RingLocGuard.t(ctx, " min ago", " মিনিট আগে", " मिनट पहले");
                return "https://maps.google.com/?q=" + lat + "," + lng
                        + RingLocGuard.t(ctx, " (last seen ", " (শেষ দেখা ", " (आखिरी बार ") + age + ")";
            }
            String cell = cellInfo(ctx);
            if (!cell.isEmpty()) return cell;
        } catch (Exception ignored) {}
        return "";
    }

    /** v4.9.10: turn Location on automatically with auto-tap. Opens the
     * system Location settings and the accessibility service taps the
     * switch. (There is no Settings.Panel for location, so the full
     * settings screen opens - it closes itself right after the tap.)
     * Needs auto-tap on; does nothing otherwise. */
    public static void ensureLocationOn(Context ctx) {
        try {
            if (!BlackMaskAccessibilityService.isEnabled(ctx)) return;
            // v4.9.90: a running network auto-on job already includes
            // Location - never overwrite its pending slot.
            String pend = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                    .getString("pending_auto", "");
            if (BlackMaskAccessibilityService.ACTION_NETWORK_ON.equals(pend)) return;
            // The PIN gate watches this flag: while our settings screen
            // is open it must not lock the phone (the screen covers the gate).
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putLong("loc_panel_open", System.currentTimeMillis()).apply();
            BlackMaskAccessibilityService.setPendingAction(ctx,
                    BlackMaskAccessibilityService.ACTION_LOCATION_ON);
            // Launch via the accessibility service (v4.9.89):
            // background starts from SOS/LOC can be silently blocked.
            BlackMaskAccessibilityService.launchLocationSettings(ctx);
        } catch (Exception ignored) {}
    }

    /** (v4.9.46) Mirror of ensureLocationOn: open Location settings
     * and let the accessibility service tap the switch OFF. */
    public static void ensureLocationOff(Context ctx) {
        try {
            if (!BlackMaskAccessibilityService.isEnabled(ctx)) return;
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putLong("loc_panel_open", System.currentTimeMillis()).apply();
            BlackMaskAccessibilityService.setPendingAction(ctx,
                    BlackMaskAccessibilityService.ACTION_LOCATION_OFF);
            BlackMaskAccessibilityService.launchLocationSettings(ctx);
        } catch (Exception ignored) {}
    }

    /** Is the Location switch on (GPS or network provider)? */
    public static boolean isLocationOn(Context ctx) {
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return false;
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                return lm.isLocationEnabled();
            }
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Exception e) {
            return false;
        }
    }

    /** Last location turn-on result for Tools/Chat/check page. */
    public static void locDiag(Context ctx, String msg) {
        try {
            String stamp = new SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(new Date());
            ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                    .putString("diag_last_location", stamp + " " + msg).apply();
            JarvisService.logLine(ctx, "BLACK MASK",
                    "📍 Location check: " + msg);
        } catch (Exception ignored) {}
    }

    /** Outcome of the location auto-on attempt (v4.9.71), so SOS /
     * anti-theft SMS and Chat can say exactly what happened. */
    public interface LocationCallback { void onReady(String outcome); }
    public static final String LOC_ALREADY_ON = "already_on";
    public static final String LOC_TURNED_ON = "turned_on";
    public static final String LOC_LOCKED = "locked";
    public static final String LOC_NO_AUTOTAP = "no_autotap";
    public static final String LOC_FAILED = "failed";

    public static boolean withFreshLocation(Context ctx, long timeoutMs, Runnable onReady) {
        return withFreshLocation(ctx, timeoutMs, outcome -> onReady.run());
    }

    /** Get a fresh location before an SOS / LOC / anti-theft SMS.
     * Location off + auto-tap on: the accessibility job taps the
     * switch unattended (Settings switch, then QS tile route) and
     * we POLL the real provider state for up to 14s - the old code
     * slept a fixed 3s, found the provider still off while the tap
     * was landing, and sent the SMS with the stale place anyway.
     * Once on, wait up to timeoutMs for a fix. onReady ALWAYS runs
     * (bounded), so the SMS never hangs: locked phone / no
     * auto-tap / tap failure fall back at once to last-known, then
     * cell identity, and the outcome says which happened. */
    public static boolean withFreshLocation(Context ctx, long timeoutMs,
                                            LocationCallback cb) {
        try {
            if (isLocationOn(ctx)) { cb.onReady(LOC_ALREADY_ON); return false; }
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                locDiag(ctx, "FAILED - phone locked, cannot tap (route: none)");
                cb.onReady(LOC_LOCKED); return false;
            }
            if (!BlackMaskAccessibilityService.isEnabled(ctx)) {
                locDiag(ctx, "FAILED - auto-tap off (route: none)");
                cb.onReady(LOC_NO_AUTOTAP); return false;
            }
            ensureLocationOn(ctx);
            new Thread(() -> {
                String outcome = LOC_FAILED;
                try {
                    // Routes can take ~20s (settings -> QS -> search);
                    // the old 14s poll gave up before they finished.
                    long deadline = System.currentTimeMillis() + 24000;
                    while (System.currentTimeMillis() < deadline) {
                        if (isLocationOn(ctx)) { outcome = LOC_TURNED_ON; break; }
                        Thread.sleep(500);
                    }
                    if (LOC_TURNED_ON.equals(outcome)) {
                        final CountDownLatch latch = new CountDownLatch(1);
                        LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
                        LocationListener listener = new LocationListener() {
                            @Override public void onLocationChanged(Location l) {
                                if (l != null) saveLocation(ctx, l);
                                latch.countDown();
                            }
                            @Override public void onStatusChanged(String p, int s, Bundle e) {}
                            @Override public void onProviderEnabled(String p) {}
                            @Override public void onProviderDisabled(String p) {}
                        };
                        try {
                            boolean requested = false;
                            if (lm != null) {
                                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                                    lm.requestSingleUpdate(LocationManager.GPS_PROVIDER, listener, Looper.getMainLooper());
                                    requested = true;
                                }
                                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                                    lm.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, listener, Looper.getMainLooper());
                                    requested = true;
                                }
                            }
                            if (requested) latch.await(timeoutMs, TimeUnit.MILLISECONDS);
                        } catch (Exception ignored) {
                        } finally {
                            try { if (lm != null) lm.removeUpdates(listener); } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception ignored) {}
                try { cb.onReady(outcome); } catch (Exception ignored) {}
            }).start();
            return true;
        } catch (Exception e) {
            try { cb.onReady(LOC_FAILED); } catch (Exception ignored) {}
            return false;
        }
    }

    /** SMS note when location could not be turned on, in the
     * selected app language (v4.9.72). */
    public static String locationOutcomeNote(Context ctx, String outcome) {
        return RingLocGuard.outcomeNote(ctx, outcome);
    }

    /** Save a fix as the last-known place (same prefs the 15-min recorder uses). */
    private static void saveLocation(Context ctx, Location l) {
        try {
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putString("saved_loc_lat", String.valueOf(l.getLatitude()))
                    .putString("saved_loc_lng", String.valueOf(l.getLongitude()))
                    .putLong("saved_loc_time", System.currentTimeMillis()).apply();
        } catch (Exception ignored) {}
    }

    /** Callback for the SOS send result (used when the send is delayed). */
    public interface SosCallback { void onSent(int sent); }

    /** v4.9.10: SOS that turns Location on first if it is off (auto-tap).
     * Returns true when the SMS will go out later (location was off) - the
     * caller should tell the user to wait; false means it was sent at once. */
    public static boolean sendSosAuto(Context ctx, SosCallback cb) {
        NetworkAutoOn.trigger(ctx, "sos");
        return withFreshLocation(ctx, 15000, outcome -> {
            int sent = sendSos(ctx, outcome);
            if (cb != null) cb.onSent(sent);
        });
    }

    /** Cell tower identity, for when no location is available at all.
     * The owner can look the tower up at opencellid.org. */
    private static String cellInfo(Context ctx) {
        try {
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return "";
            String op = tm.getNetworkOperator();
            android.telephony.CellLocation cl = tm.getCellLocation();
            if (cl instanceof android.telephony.gsm.GsmCellLocation) {
                android.telephony.gsm.GsmCellLocation g = (android.telephony.gsm.GsmCellLocation) cl;
                int lac = g.getLac(), cid = g.getCid();
                if (lac >= 0 && cid >= 0) {
                    return RingLocGuard.t(ctx, "Cell tower: ", "মোবাইল টাওয়ার: ", "मोबाइल टावर: ")
                            + (op != null ? op : "") + " LAC " + lac + " CID " + cid
                            + RingLocGuard.t(ctx, " (look up at opencellid.org)",
                                    " (opencellid.org-এ খুঁজে দেখো)", " (opencellid.org पर खोजो)");
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** Anti-theft alert (v4.9.7, location auto-on in v4.9.10): someone is
     * trying to switch the phone off - wrong PIN 3 times, or volume down
     * held 3s (the power + volume-down force-restart combo). Rings loudly
     * at once, turns Location on first if it is off (auto-tap) so the SMS
     * carries a fresh place, then sends a location SMS to the trusted
     * number and locks the phone. At most once a minute, so a thief
     * hammering the button does not spam SMS. Works without internet:
     * SMS + GPS need no net. */
    public static void sendAntiTheftAlert(Context ctx, String tag) {
        try {
            SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            if (!p.getBoolean("antitheft_on", false)) return;
            String num = p.getString("antitheft_num", "");
            if (num.isEmpty()) return;
            long now = System.currentTimeMillis();
            if (now - p.getLong("antitheft_last_alert", 0) < 60000) return;
            p.edit().putLong("antitheft_last_alert", now).apply();
            // Siren first - the deterrent must not wait for a GPS
            // fix. Unified loud siren (v4.9.89), thief-proof stop.
            DangerAlarm.startAntiTheft(ctx);
            NetworkAutoOn.trigger(ctx, "antitheft_alert");
            withFreshLocation(ctx, 15000, outcome -> {
                String loc = locationLink(ctx);
                BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
                int bat = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
                String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
                String msg = RingLocGuard.t(ctx,
                        "Black Mask AI Anti-theft: someone is trying to switch off your phone!",
                        "Black Mask AI অ্যান্টি-থেফট: কেউ তোমার ফোন বন্ধ করার চেষ্টা করছে!",
                        "Black Mask AI एंटी-थेफ्ट: कोई आपका फोन बंद करने की कोशिश कर रहा है!")
                        + RingLocGuard.locationLine(ctx, loc)
                        + locationOutcomeNote(ctx, outcome)
                        + RingLocGuard.batteryLine(ctx, bat)
                        + RingLocGuard.timeLine(ctx);
                if (AlertSender.smsAllowed(ctx)) sendSmsReported(ctx, num, msg, tag);
                if (ThiefPhoto.isOnline(ctx)) AlertSender.sendText(ctx, msg);
                // Lock the phone now that the SMS is out.
                new Handler(Looper.getMainLooper()).post(() ->
                        BlackMaskAccessibilityService.doGlobal("lock"));
            });
        } catch (Exception ignored) {}
    }

    /** Anti-theft boot SMS (v4.9.7): after a restart the phone comes back
     * locked - quietly send the location to the trusted number, no ring.
     * The owner can then send BLACKMASK RING to make it ring. */
    public static void sendAntiTheftBootSms(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            if (!p.getBoolean("antitheft_on", false)) return;
            String num = p.getString("antitheft_num", "");
            if (num.isEmpty()) return;
            long now = System.currentTimeMillis();
            if (now - p.getLong("antitheft_last_boot", 0) < 120000) return;
            p.edit().putLong("antitheft_last_boot", now).apply();
            String loc = locationLink(ctx);
            String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
            String msg = RingLocGuard.t(ctx,
                    "Black Mask AI Anti-theft: your phone just restarted.",
                    "Black Mask AI অ্যান্টি-থেফট: তোমার ফোন আবার চালু হয়েছে।",
                    "Black Mask AI एंटी-थेफ्ट: आपका फोन फिर से चालू हुआ है।")
                    + (loc.isEmpty()
                        ? RingLocGuard.t(ctx, "\nLocation: not available - GPS off.",
                                "\nলোকেশন: পাওয়া যায়নি - GPS বন্ধ।",
                                "\nलोकेशन: नहीं मिला - GPS बंद है।")
                        : RingLocGuard.locationLine(ctx, loc))
                    + RingLocGuard.timeLine(ctx);
            sendSmsReported(ctx, num, msg, "BOOT");
        } catch (Exception ignored) {}
    }

    /** Send the SOS SMS to the saved emergency contacts (up to 3).
     * The message carries the phone's location (Maps link), battery % and time.
     * Returns how many contacts it was sent to. */
    public static int sendSos(Context ctx) { return sendSos(ctx, null); }

    public static int sendSos(Context ctx, String locOutcome) {
        SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        String[] nums = {p.getString("sos_num_1", ""), p.getString("sos_num_2", ""), p.getString("sos_num_3", "")};
        String loc = locationLink(ctx);
        BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
        int bat = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        String msg = RingLocGuard.t(ctx,
                "SOS! I need help!",
                "SOS! আমার সাহায্য দরকার!",
                "SOS! मुझे मदद चाहिए!")
                + RingLocGuard.locationLine(ctx, loc)
                + (locOutcome == null ? "" : locationOutcomeNote(ctx, locOutcome))
                + RingLocGuard.batteryLine(ctx, bat)
                + RingLocGuard.timeLine(ctx);
        if (ThiefPhoto.isOnline(ctx)) AlertSender.sendText(ctx, msg);
        if (!AlertSender.smsAllowed(ctx)) return 1;
        if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return -1;
        int sent = 0;
        for (String num : nums) {
            if (num == null || num.isEmpty()) continue;
            if (sendSmsReported(ctx, num, msg, "SOS")) sent++;
        }
        return sent;
    }

    /** Voice/typed danger-alarm ask (v4.9.72). */
    public static boolean isDangerAlarmAsk(String text, String rawLow, String t) {
        if (rawLow.contains("danger alarm") || rawLow.contains("siren bajao")
                || t.equals("danger alarm")) return true;
        if ((text.contains("ডেঞ্জার") || text.contains("বিপদ"))
                && (text.contains("অ্যালার্ম") || text.contains("বাজা"))) return true;
        if ((text.contains("खतरे") || text.contains("खतरा") || text.contains("डेंजर"))
                && (text.contains("अलार्म") || text.contains("बजा"))) return true;
        return rawLow.contains("danger") && rawLow.contains("alarm");
    }

    /** Unified siren sounding (not the anti-theft ring). */
    public static boolean isRinging() {
        return DangerAlarm.isPlaying();
    }

    private static int savedRingVolume = -1;
    private static Context ringCtx;

    /** ONE loud siren (v4.9.72, Arif's correction: "Ring আর এলার্ম
     * তো একইরকম তাহলে একটা এতে করে দাও"): BLACKMASK RING,
     * BLACKMASK ALARM, voice ring/alarm and the Tools card all
     * sound the same DangerAlarm siren - max alarm volume even
     * when silent, vibration + flash strobe, lock-screen
     * notification, auto-stop after 2 minutes. The anti-theft
     * deterrent ring below stays separate (thief must not stop it
     * with the volume keys). */
    public static void startRing(Context ctx) {
        ringCtx = ctx.getApplicationContext();
        DangerAlarm.start(ctx);
    }

    /** Stop the unified siren (also stops the anti-theft ring). */
    public static void stopRing() {
        DangerAlarm.stop();
        stopRingInternal(true);
    }

    private static void stopRingInternal(boolean restoreVolume) {
        try {
            antiTheftRinging = false;
            ringHandler.removeCallbacksAndMessages(null);
            if (currentRing != null) {
                currentRing.stop();
                currentRing = null;
            }
            if (ringCtx != null) {
                try {
                    android.os.Vibrator v = (android.os.Vibrator)
                            ringCtx.getSystemService(Context.VIBRATOR_SERVICE);
                    if (v != null) v.cancel();
                } catch (Exception ignored) {}
                if (!DangerAlarm.isPlaying()) DangerAlarm.stopStrobe();
                if (restoreVolume && savedRingVolume >= 0) {
                    AudioManager am = (AudioManager)
                            ringCtx.getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        am.setStreamVolume(AudioManager.STREAM_ALARM, savedRingVolume, 0);
                    }
                    savedRingVolume = -1;
                }
            }
        } catch (Exception ignored) {}
    }

    /** Anti-theft ring (v4.9.8): no Stop button, and the volume is forced
     * back to max every second, so a thief cannot silence it with the
     * volume keys. Rings up to 5 minutes, or until "BLACKMASK STOP"
     * arrives from the trusted number. */
    public static void startAntiTheftRing(Context ctx) {
        try {
            stopRing();
            antiTheftRinging = true;
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.setStreamVolume(AudioManager.STREAM_ALARM,
                    am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            currentRing = RingtoneManager.getRingtone(ctx, uri);
            if (currentRing != null) currentRing.play();
            // Volume guard: a thief pressing volume-down gets max volume
            // back one second later, for as long as the ring lasts.
            volumeGuard = new Runnable() {
                @Override public void run() {
                    if (!antiTheftRinging) return;
                    try {
                        AudioManager a = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                        if (a != null) a.setStreamVolume(AudioManager.STREAM_ALARM,
                                a.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
                    } catch (Exception ignored) {}
                    ringHandler.postDelayed(this, 1000);
                }
            };
            ringHandler.postDelayed(volumeGuard, 1000);
            ringHandler.postDelayed(() -> stopRing(), 5 * 60 * 1000);
            // Notification with NO Stop action - only the owner can stop
            // it, by SMS from the trusted number.
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    nm.createNotificationChannel(new NotificationChannel("jarvis_channel", "Black Mask AI",
                            NotificationManager.IMPORTANCE_LOW));
                }
                Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? new Notification.Builder(ctx, "jarvis_channel")
                        : new Notification.Builder(ctx);
                b.setContentTitle("Black Mask AI Anti-theft")
                        .setContentText("This phone is protected - wrong PIN entered.")
                        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                        .setAutoCancel(true);
                nm.notify(3, b.build());
            }
        } catch (Exception ignored) {}
    }

    /** "BLACKMASK UNLOCK" SMS (v4.9.8): the owner forgot the PIN. Only an
     * SMS from the trusted number works. Gives 5 minutes of grace,
     * silences the ring, dismisses the PIN gate, and confirms by SMS. */
    public static void remoteUnlock(Context ctx, String sender) {
        try {
            SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            if (!p.getBoolean("antitheft_on", false)) return;
            String trusted = p.getString("antitheft_num", "");
            if (trusted.isEmpty() || sender == null) return;
            if (!sameNumber(trusted, sender)) return;
            p.edit().putLong("antitheft_grace_until",
                    System.currentTimeMillis() + 5 * 60_000).apply();
            DangerAlarm.stopAntiTheft();
            stopRing();
            Intent unlock = new Intent("com.blackmask.jarvis.ANTI_THEFT_UNLOCK");
            ctx.sendBroadcast(unlock);
            sendSmsReported(ctx, sender, RingLocGuard.t(ctx,
                    "Black Mask AI: phone unlocked for 5 minutes. You can power it off now.",
                    "Black Mask AI: ফোন ৫ মিনিটের জন্য আনলক হলো। এখন বন্ধ করতে পারো।",
                    "Black Mask AI: फोन 5 मिनट के लिए अनलॉक हो गया। अब बंद कर सकते हो।"),
                    "UNLOCK");
        } catch (Exception ignored) {}
    }

    /** "BLACKMASK STOP": silence the ring, only from the trusted number.
     * If no trusted number is set, any sender may stop it. */
    public static void stopRingIfTrusted(Context ctx, String sender) {
        try {
            if (!isTrustedSender(ctx, sender)) return;
            DangerAlarm.stopAntiTheft();
            stopRing();
        } catch (Exception ignored) {}
    }

    public static boolean isTrustedSender(Context ctx, String sender) {
        SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        String trusted = p.getString("antitheft_num", "");
        if (trusted.isEmpty()) return true;
        if (sender == null) return false;
        return sameNumber(trusted, sender);
    }

    /** Same phone number, ignoring country code, spaces and dashes. */
    private static boolean sameNumber(String a, String b) {
        String da = a.replaceAll("\\D", "");
        String db = b.replaceAll("\\D", "");
        if (da.length() > 10) da = da.substring(da.length() - 10);
        if (db.length() > 10) db = db.substring(db.length() - 10);
        return !da.isEmpty() && da.equals(db);
    }

    // ---------- memory ("remember my bike number is ...") ----------

    private static String readMemories(Context ctx) {
        return ctx.getSharedPreferences("memories", Context.MODE_PRIVATE).getString("all", "");
    }

    /** Save + commit + read back, so a confirmation is only spoken
     *  when the memory really is on disk (survives app off/on). */
    private static boolean saveMemory(Context ctx, String key, String value) {
        String cleanKey = key.trim().replace("\u001e", " ").replace("\u001f", " ");
        String cleanValue = value.trim().replace("\u001e", " ").replace("\u001f", " ");
        if (cleanKey.isEmpty() || cleanValue.isEmpty()) return false;
        StringBuilder sb = new StringBuilder();
        String all = readMemories(ctx);
        if (!all.isEmpty()) {
            for (String pair : all.split("\u001f")) {
                String[] kv = pair.split("\u001e", 2);
                if (kv.length == 2 && !kv[0].equalsIgnoreCase(cleanKey)) sb.append(pair).append("\u001f");
            }
        }
        sb.append(cleanKey.toLowerCase(Locale.ENGLISH)).append("\u001e").append(cleanValue);
        boolean committed = ctx.getSharedPreferences("memories", Context.MODE_PRIVATE)
                .edit().putString("all", sb.toString()).commit();
        if (!committed) return false;
        // Date added, for the Memories page cards (v4.9.84).
        try {
            ctx.getSharedPreferences("memories_meta", Context.MODE_PRIVATE)
                    .edit().putLong(cleanKey.toLowerCase(Locale.ENGLISH),
                            System.currentTimeMillis()).commit();
        } catch (Exception ignored) {}
        String saved = recallMemory(ctx, cleanKey);
        return cleanValue.equals(saved);
    }

    /** Unique label for a free-form note memory: নোট ১, নোট ২, ... */
    private static String nextNoteKey(Context ctx, int style) {
        String base = style == 1 ? "নোট" : style == 2 ? "नोट" : "note";
        int max = 0;
        for (String[] kv : listMemories(ctx)) {
            String k = kv[0].trim().toLowerCase(Locale.ENGLISH);
            for (String b : new String[]{"note", "নোট", "नोट"}) {
                if (k.startsWith(b + " ")) {
                    try {
                        int n = Integer.parseInt(k.substring(b.length()).trim());
                        if (n > max) max = n;
                    } catch (Exception ignored) {}
                }
            }
        }
        return base + " " + (max + 1);
    }

    private static String cleanMemoryText(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFC)
                .toLowerCase(Locale.ENGLISH).replaceAll("[?!।,;:]", " ")
                .replaceAll(" +", " ").trim();
    }

    private static String stripMemoryFillers(String s) {
        String out = " " + s.trim() + " ";
        String[] fillers = {"আচ্ছা", "এটা", "এইটা", "তো", "দয়া করে", "please", "that", "this",
                "achha", "accha", "eta", "eita", "to", "कृपया", "जरा", "ज़रा", "yeh", "ye", "isey", "ise"};
        boolean changed = true;
        while (changed) {
            changed = false;
            String trimmed = out.trim();
            for (String f : fillers) {
                if (trimmed.equals(f)) { out = " "; changed = true; break; }
                if (trimmed.startsWith(f + " ")) {
                    out = " " + trimmed.substring(f.length()).trim() + " ";
                    changed = true; break;
                }
                if (trimmed.endsWith(" " + f)) {
                    out = " " + trimmed.substring(0, trimmed.length() - f.length()).trim() + " ";
                    changed = true; break;
                }
            }
        }
        return out.replaceAll(" +", " ").trim();
    }

    /**
     * Memory commands on the original wording (v4.9.61). Styles:
     * 0 English, 1 Bengali script, 2 Hindi script, 3 Roman Bengali,
     * 4 Roman Hindi. Returns true when handled.
     */

    /**
     * Screen reader (v4.9.64, smart-explain v4.9.66, auto-scroll
     * v4.9.67): by default explain the screen SIMPLY in the
     * language/script Arif asked in - what this screen is and the
     * main content in a few plain sentences, not every button and
     * label. Explicit "হুবহু পড়ো / সব লেখা পড়ো / read everything"
     * reads verbatim. Whole-screen reads auto-scroll long pages
     * (up to 8 scrolls, overlap deduped); last/today scope stays on
     * the visible screen. Smart mode needs net (Gemini key if
     * saved, else Pollinations); offline or on AI failure it falls
     * back to a trimmed verbatim reading and says so. Password
     * fields are announced as a password box only - characters are
     * never collected, sent or spoken. Screen content is never
     * written to chat history. Styles: 0 English, 1 Bengali script,
     * 2 Hindi script, 3 Roman Bengali, 4 Roman Hindi.
     */
    public static void readScreenAloud(Context ctx, int lang, Reply reply,
                                       boolean verbatim, int style, int scope) {
        if (!screenGate(ctx, style, reply)) return;
        boolean live = JarvisService.liveRunning && JarvisService.liveReady;
        boolean scrollable = scope == 0
                && BlackMaskAccessibilityService.hasScrollableScreen();
        if (scope == 0 && verbatim && !live) {
            // Verbatim auto-scroll (v4.9.67): read this screen, scroll,
            // read the new part, repeat - stop paths halt it at once
            // via the generation counter.
            List<String> first = BlackMaskAccessibilityService.collectScreenText(lang);
            if (first == null || first.isEmpty()) {
                reply.say(emptyScreenText(style));
                return;
            }
            reply.say(scrollable
                    ? locStyle(style, "Long page - scrolling and reading it all.",
                            "লম্বা পেজ, স্ক্রল করে পড়ছি।",
                            "लंबा पेज है, स्क्रॉल करके पढ़ रहा हूँ।",
                            "Lomba page, scroll kore porchi.",
                            "Lamba page hai, scroll karke padh raha hoon.")
                    : verbatimIntroText(style));
            final int gen = ++screenReadGeneration;
            screenReadingActive = true;
            final Context appCtx = ctx.getApplicationContext();
            new Thread(() -> verbatimAutoScroll(appCtx, lang, style, gen, first)).start();
            return;
        }
        if (scope == 0 && !liveToolCallInProgress) {
            // Collect across scrolls first (smart explain / Live /
            // offline fallback), then hand over once.
            boolean online = isOnline(ctx);
            String intro;
            if (verbatim) {
                intro = scrollable
                        ? locStyle(style, "Long page - scrolling and reading it all.",
                                "লম্বা পেজ, স্ক্রল করে পড়ছি।",
                                "लंबा पेज है, स्क्रॉल करके पढ़ रहा हूँ।",
                                "Lomba page, scroll kore porchi.",
                                "Lamba page hai, scroll karke padh raha hoon.")
                        : verbatimIntroText(style);
            } else if (online) {
                intro = scrollable
                        ? locStyle(style, "Wait a moment, scrolling through and understanding it.",
                                "একটু দাঁড়াও, স্ক্রল করে বুঝে বলছি।",
                                "थोड़ा रुको, स्क्रॉल करके समझकर बताता हूँ।",
                                "Ektu darao, scroll kore bujhe bolchi.",
                                "Thoda ruko, scroll karke samajhkar batata hoon.")
                        : smartIntroText(style);
            } else {
                intro = offlineNoticeText(style) + (scrollable
                        ? locStyle(style, " Scrolling through the long page.",
                                " লম্বা পেজটা স্ক্রল করে পড়ছি।",
                                " लंबा पेज स्क्रॉल करके पढ़ रहा हूँ।",
                                " Lomba page ta scroll kore porchi.",
                                " Lamba page scroll karke padh raha hoon.")
                        : "");
            }
            reply.say(intro);
            final int gen = ++screenReadGeneration;
            screenReadingActive = true;
            final Context appCtx = ctx.getApplicationContext();
            final int budget = live ? 2200
                    : online ? (hasGeminiKey(ctx) ? 4300 : 2300) : 4200;
            new Thread(() -> {
                List<String> items = collectWithScroll(appCtx, lang, gen, budget, 8);
                if (gen != screenReadGeneration) return;
                if (items.isEmpty()) {
                    // No text at all: a photo/video screen. Look at
                    // it (v4.9.87) instead of saying "no text".
                    if (!verbatim && ScreenVision.tryAutoVision(
                            appCtx, lang, style, items, gen)) return;
                    screenReadingActive = false;
                    deliverAnswer(appCtx, emptyScreenText(style));
                    return;
                }
                // Mostly picture, little text: vision explains
                // better than reading labels (v4.9.87).
                if (!verbatim && ScreenVision.tryAutoVision(
                        appCtx, lang, style, items, gen)) return;
                continueRead(appCtx, lang, reply, verbatim, style, scope, items, gen, true);
            }).start();
            return;
        }
        // Synchronous path: last/today scope, or a Live tool call
        // (the tool result must carry the screen text back).
        final int gen = ++screenReadGeneration;
        List<String> items = scope == 0
                ? collectWithScroll(ctx, lang, gen, 2200, 4)
                : BlackMaskAccessibilityService.collectScreenText(lang);
        if (items == null || items.isEmpty()) {
            reply.say(emptyScreenText(style));
            return;
        }
        continueRead(ctx, lang, reply, verbatim, style, scope, items, gen, false);
    }

    /** Second half of read-screen once the items are collected. */
    private static void continueRead(Context ctx, int lang, Reply reply,
                                     boolean verbatim, int style, int scope,
                                     List<String> items, int gen,
                                     boolean introSpoken) {
        boolean live = JarvisService.liveRunning && JarvisService.liveReady;
        int charCap = live ? 2000 : verbatim ? 12000 : 6000;
        int itemCap = scope == 0 ? 220 : 60;
        boolean truncated = false;
        List<String> capped = new ArrayList<>();
        int chars = 0;
        for (String it : items) {
            if (capped.size() >= itemCap || chars + it.length() > charCap) {
                truncated = true;
                break;
            }
            capped.add(it);
            chars += it.length();
        }
        if (live) {
            // The voice Arif talks with explains it (v4.9.65/66):
            // hand the screen text to the Live voice, no local TTS,
            // no double voice. Password items are masked labels.
            StringBuilder sb = new StringBuilder();
            if (verbatim) {
                sb.append("Read the following screen text aloud NOW, in your own voice, ")
                  .append("exactly as written, in order, without summarizing, ")
                  .append("without adding anything, in the language of the text. ");
            } else if (scope == 1) {
                sb.append("The user asked for ONLY the last/latest message on the screen. ")
                  .append("From the following screen text, find the newest message and ")
                  .append("tell ONLY that one message, simply, in your own voice, in ")
                  .append(stylePromptName(style))
                  .append(" - the language the user is speaking. Do not tell older ")
                  .append("messages, buttons or labels. ");
            } else if (scope == 2) {
                sb.append("The user asked for ONLY today's messages. From the following ")
                  .append("screen text, use the visible date/time labels (Today / আজ / आज, ")
                  .append("times) to pick out today's messages and tell only those, simply, ")
                  .append("in your own voice, in ")
                  .append(stylePromptName(style))
                  .append(". If no date labels are visible so you cannot tell which are ")
                  .append("today's, say so plainly and tell the latest few messages instead ")
                  .append("of inventing dates. Do not tell older messages, buttons or labels. ");
            } else {
                sb.append("The user asked what is on the screen. Explain the following ")
                  .append("screen text SIMPLY in your own voice, in ")
                  .append(stylePromptName(style))
                  .append(" - the language the user is speaking. Say what this screen ")
                  .append("is and the main content or messages in a few short plain ")
                  .append("sentences. Do NOT read every button, menu or label, and do ")
                  .append("not read the text word by word. ");
            }
            sb.append("If the user says stop/thamo/থামো, stop immediately.\n\n");
            for (int i = 0; i < capped.size(); i++) {
                sb.append(i + 1).append(". ").append(capped.get(i)).append("\n");
            }
            if (truncated && verbatim) {
                sb.append(loc(lang,
                        "\nThen say: There is more text below. Scroll down and ask me to read again.",
                        "\nতারপর বলো: নিচে আরও লেখা আছে। স্ক্রল করে আবার পড়তে বলো।",
                        "\nफिर बोलो: नीचे और लिखा है। स्क्रॉल करके फिर पढ़ने को बोलो।"));
            }
            liveReadingActive = true;
            screenReadingActive = true;
            if (liveToolCallInProgress) {
                reply.say(sb.toString());
            } else if (JarvisService.sendLiveText(sb.toString())) {
                if (!introSpoken) {
                    reply.say(locStyle(style, "Explaining the screen in Live voice.",
                            "Live-এর গলায় স্ক্রিন বুঝিয়ে বলছি।",
                            "Live की आवाज़ में स्क्रीन समझा रहा हूँ।",
                            "Live er golay screen bujhiye bolchi.",
                            "Live ki awaaz mein screen samjha raha hoon."));
                }
            } else {
                liveReadingActive = false;
                screenReadingActive = false;
                reply.say(locStyle(style, "Live voice is not ready yet. Try again in a moment.",
                        "Live-এর গলা এখনো তৈরি হয়নি। একটু পরে আবার বলো।",
                        "Live की आवाज़ अभी तैयार नहीं है। थोड़ी देर बाद फिर बोलो।",
                        "Live er gola ekhono toiri hoyni. Ektu pore abar bolo.",
                        "Live ki awaaz abhi taiyaar nahi hai. Thodi der baad phir bolo."));
            }
            return;
        }
        if (verbatim) {
            if (!introSpoken) reply.say(verbatimIntroText(style));
            speakVerbatim(ctx, lang, style, scopedItems(capped, scope), truncated);
            return;
        }
        // Smart explain (default): needs net for the AI. Offline or
        // AI failure -> trimmed verbatim, said plainly, never a hang.
        if (!isOnline(ctx)) {
            if (!introSpoken) reply.say(offlineNoticeText(style));
            speakVerbatim(ctx, lang, style,
                    scopedItems(trimmedItems(capped), scope), truncated);
            return;
        }
        screenReadingActive = true;
        if (!introSpoken) reply.say(smartIntroText(style));
        // Pollinations is a GET URL - keep its input shorter. With a
        // Gemini key the POST body can carry the full capped text.
        int aiCap = hasGeminiKey(ctx) ? 3500 : 1500;
        StringBuilder screenText = new StringBuilder();
        for (String it : capped) {
            if (screenText.length() + it.length() + 2 > aiCap) break;
            if (screenText.length() > 0) screenText.append("\n");
            screenText.append(it);
        }
        String scopeRule = scope == 1
                ? "The user asked for ONLY the last/latest message. Find the newest "
                + "message in the text and tell ONLY that one message, simply. "
                + "Do not tell older messages. "
                : scope == 2
                ? "The user asked for ONLY today's messages. Use the visible "
                + "date/time labels (Today / আজ / आज, times) to pick out today's "
                + "messages and tell only those, simply. If no date labels are "
                + "visible so you cannot tell which are today's, say so plainly "
                + "and tell the latest few messages instead of inventing dates. "
                : "Explain the screen SIMPLY: what this screen is, and the main "
                + "content or messages in a few short plain sentences (for a chat, "
                + "say who said what in short). ";
        final String prompt = "You are Black Mask AI. Below is all the text visible on "
                + "the user's phone screen, in reading order, one item per line. "
                + scopeRule
                + "Skip buttons, menus, labels and repeated words unless they really "
                + "matter. Do not read the text word by word. If a line mentions a "
                + "password box, only say there is a password box if it matters. "
                + "Reply ONLY in " + stylePromptName(style) + ", no other language, "
                + "no headings, no bullet points, no markdown.\n\nSCREEN TEXT:\n"
                + screenText;
        final Context appCtx = ctx.getApplicationContext();
        final boolean truncF = truncated;
        new Thread(() -> {
            String answer = aiAnswerTimed(appCtx, prompt, 20);
            // Stopped (or a newer read started) while waiting: the
            // late answer must not speak over the stop.
            if (gen != screenReadGeneration || !screenReadingActive) return;
            String clean = answer == null ? "" : answer.trim()
                    .replace("**", "").replace("#", "").trim();
            if (clean.isEmpty()) {
                reply.say(locStyle(style,
                        "I could not reach the AI, so reading the main text exactly as written.",
                        "AI-এর সাথে যোগাযোগ হলো না, তাই মূল লেখাগুলো হুবহু পড়ছি।",
                        "AI से संपर्क नहीं हुआ, इसलिए मुख्य लिखा हुबहू पढ़ रहा हूँ।",
                        "AI er sathe jogajog holo na, tai mul lekhagulo hubohu porchi.",
                        "AI se sampark nahi hua, isliye mukhya likha hubahu padh raha hoon."));
                speakVerbatim(appCtx, lang, style,
                        scopedItems(trimmedItems(capped), scope), truncF);
                return;
            }
            if (clean.length() > 1200) clean = clean.substring(0, 1200);
            JarvisService.speakQueued(appCtx, chunkSentences(clean));
        }).start();
    }

    /**
     * Collect screen text across auto-scrolls (v4.9.67): collect,
     * scroll forward, wait for the page to settle, collect again,
     * keep only items not seen before. Stops at the scroll cap, the
     * char budget, two scrolls with nothing new, a scroll that
     * cannot move, or a stop (generation change).
     */
    private static List<String> collectWithScroll(Context ctx, int lang, int gen,
                                                  int charBudget, int maxScrolls) {
        List<String> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int chars = addNewItems(all, seen,
                BlackMaskAccessibilityService.collectScreenText(lang));
        int scrolls = 0;
        int emptyStreak = 0;
        while (scrolls < maxScrolls && chars < charBudget
                && gen == screenReadGeneration) {
            if (!BlackMaskAccessibilityService.scrollScreenForward()) break;
            scrolls++;
            if (!sleepChecking(gen, 850)) break;
            int added = addNewItems(all, seen,
                    BlackMaskAccessibilityService.collectScreenText(lang));
            chars += added;
            if (added == 0) {
                if (++emptyStreak >= 2) break;
            } else {
                emptyStreak = 0;
            }
        }
        return all;
    }

    /** Add not-yet-seen items; returns chars added. */
    private static int addNewItems(List<String> all, Set<String> seen,
                                   List<String> page) {
        if (page == null) return 0;
        int added = 0;
        for (String it : page) {
            if (it == null || it.isEmpty() || seen.contains(it)) continue;
            seen.add(it);
            all.add(it);
            added += it.length();
        }
        return added;
    }

    /** Sleep in slices; false when a stop bumped the generation. */
    private static boolean sleepChecking(int gen, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (gen != screenReadGeneration) return false;
            try {
                Thread.sleep(Math.min(200, end - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                return false;
            }
        }
        return gen == screenReadGeneration;
    }

    /**
     * Verbatim auto-scroll reading (v4.9.67): queue this screen's
     * chunks, then while they speak, scroll and queue the new part
     * after them (append - never flushes). Orb/bubble tap, "থামো"
     * or Live off bump the generation and flush TTS, halting both
     * scrolling and reading immediately.
     */
    private static void verbatimAutoScroll(Context ctx, int lang, int style,
                                           int gen, List<String> firstItems) {
        Set<String> seen = new HashSet<>();
        List<String> first = new ArrayList<>();
        int totalChars = addNewItems(first, seen, firstItems);
        ArrayList<String> chunks = verbatimChunks(first);
        if (chunks.isEmpty()) {
            screenReadingActive = false;
            deliverAnswer(ctx, emptyScreenText(style));
            return;
        }
        JarvisService.speakQueued(ctx, chunks);
        int queuedChars = totalChars;
        int scrolls = 0;
        int emptyStreak = 0;
        boolean appended = false;
        while (scrolls < 8 && totalChars < 12000) {
            long estimate = Math.min(20000, 1200 + queuedChars * 55L);
            if (!sleepChecking(gen, estimate)) return;
            if (!BlackMaskAccessibilityService.scrollScreenForward()) break;
            scrolls++;
            if (!sleepChecking(gen, 850)) return;
            List<String> fresh = new ArrayList<>();
            int added = addNewItems(fresh, seen,
                    BlackMaskAccessibilityService.collectScreenText(lang));
            if (added == 0) {
                queuedChars = 0;
                if (++emptyStreak >= 2) break;
                continue;
            }
            emptyStreak = 0;
            totalChars += added;
            queuedChars = added;
            ArrayList<String> more = verbatimChunks(fresh);
            if (!more.isEmpty()) {
                JarvisService.speakQueuedAppend(ctx, more, false);
                appended = true;
            }
        }
        if (gen != screenReadGeneration) return;
        if (appended) {
            String endNote = (totalChars >= 12000 || scrolls >= 8)
                    ? locStyle(style,
                            "There is still more below. Scroll down and say read screen again.",
                            "নিচে আরও লেখা আছে। স্ক্রল করে আবার বলো স্ক্রিনটা পড়ো।",
                            "नीचे और लिखा है। स्क्रॉल करके फिर बोलो स्क्रीन पढ़ो।",
                            "Niche aro lekha ache. Scroll kore abar bolo screen ta poro.",
                            "Neeche aur likha hai. Scroll karke phir bolo screen padho.")
                    : locStyle(style, "Finished reading.", "পড়া শেষ।",
                            "पढ़ना खत्म।", "Pora shesh.", "Padhna khatm.");
            ArrayList<String> end = new ArrayList<>();
            end.add(endNote);
            JarvisService.speakQueuedAppend(ctx, end, true);
        }
        // No appended chunks: the first queue's last chunk already
        // carries screen_last and clears the flags when done.
    }

    // ---------- screen Q&A / reply draft / save-from-screen (v4.9.67) ----------

    /** Accessibility gate shared by every screen feature. */
    private static boolean screenGate(Context ctx, int style, Reply reply) {
        if (BlackMaskAccessibilityService.isEnabled(ctx)
                && BlackMaskAccessibilityService.isRunning()) return true;
        reply.say(locStyle(style,
                "Screen reading needs auto-tap on. Go to Settings and turn on Auto-tap (Accessibility) for Black Mask AI, then try again.",
                "স্ক্রিন পড়তে অটো-ট্যাপ চালু লাগবে। সেটিংসে গিয়ে Black Mask AI-এর অটো-ট্যাপ (Accessibility) চালু করো, তারপর আবার বলো।",
                "स्क्रीन पढ़ने के लिए ऑटो-टैप चालू चाहिए। सेटिंग्स में जाकर Black Mask AI का ऑटो-टैप (Accessibility) चालू करो, फिर फिर से बोलो।",
                "Screen porte auto-tap chalu lagbe. Settings e giye Black Mask AI er auto-tap (Accessibility) chalu koro, tarpor abar bolo.",
                "Screen padhne ke liye auto-tap chalu chahiye. Settings mein jaakar Black Mask AI ka auto-tap (Accessibility) chalu karo, phir bolo."));
        return false;
    }

    private static String emptyScreenText(int style) {
        return locStyle(style,
                "I could not find any text on this screen. Some apps, like banking apps, hide their text.",
                "এই স্ক্রিনে কোনো লেখা পেলাম না। ব্যাংকের মতো কিছু অ্যাপ লেখা লুকিয়ে রাখে।",
                "इस स्क्रीन पर कोई लिखा नहीं मिला। बैंक जैसे कुछ ऐप अपना लिखा छिपाते हैं।",
                "Ei screen e kono lekha pelam na. Bank er moto kichu app lekha lukiye rakhe.",
                "Is screen par koi likha nahi mila. Bank jaise kuch app apna likha chhupate hain.");
    }

    private static String verbatimIntroText(int style) {
        return locStyle(style, "Reading the screen exactly as written.",
                "স্ক্রিনের লেখা হুবহু পড়ছি।",
                "स्क्रीन का लिखा हुबहू पढ़ रहा हूँ।",
                "Screen er lekha hubohu porchi.",
                "Screen ka likha hubahu padh raha hoon.");
    }

    private static String smartIntroText(int style) {
        return locStyle(style, "Wait a moment, let me understand and tell you.",
                "একটু দাঁড়াও, বুঝে বলছি।",
                "थोड़ा रुको, समझकर बताता हूँ।",
                "Ektu darao, bujhe bolchi.",
                "Thoda ruko, samajhkar batata hoon.");
    }

    private static String offlineNoticeText(int style) {
        return locStyle(style,
                "No net, so I cannot explain it simply. Reading the main text exactly as written.",
                "নেট নেই, তাই সহজ করে বলতে পারছি না। মূল লেখাগুলো হুবহু পড়ছি।",
                "नेट नहीं है, इसलिए आसान करके नहीं बता सकता। मुख्य लिखा हुबहू पढ़ रहा हूँ।",
                "Net nei, tai shohoj kore bolte parchi na. Mul lekhagulo hubohu porchi.",
                "Net nahi hai, isliye aasan karke nahi bata sakta. Mukhya likha hubahu padh raha hoon.");
    }

    /** Async answer delivery: log the answer text to Chat and speak
     * it. The Reply callback of a voice guess is gone by the time an
     * AI answer arrives, so this is the reliable path (the raw
     * screen text itself is never logged). */
    private static void deliverAnswer(Context ctx, String text) {
        if (text == null || text.trim().isEmpty()) {
            screenReadingActive = false;
            return;
        }
        JarvisService.logLine(ctx, "BLACK MASK", text);
        JarvisService.speakQueued(ctx, chunkSentences(text));
    }

    /** Blocking AI call with a hard timeout; null on failure. */
    private static String aiAnswerTimed(Context ctx, String prompt, int seconds) {
        try {
            java.util.concurrent.ExecutorService ex =
                    java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                        Thread th = new Thread(r);
                        th.setDaemon(true);
                        return th;
                    });
            java.util.concurrent.Future<String> f =
                    ex.submit(() -> aiChatReply(ctx, prompt));
            String answer = null;
            try {
                answer = f.get(seconds, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception timeout) {
                f.cancel(true);
            }
            ex.shutdownNow();
            return answer;
        } catch (Exception e) {
            return null;
        }
    }

    /** Numbered screen text for an AI prompt, capped by key type. */
    private static String screenTextForAi(Context ctx, List<String> items) {
        int aiCap = hasGeminiKey(ctx) ? 3500 : 1500;
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String it : items) {
            String line = (++n) + ". " + it;
            if (sb.length() + line.length() + 1 > aiCap) break;
            if (sb.length() > 0) sb.append("\n");
            sb.append(line);
        }
        return sb.toString();
    }

    private static String cleanAiText(String answer) {
        if (answer == null) return "";
        String clean = answer.trim().replace("**", "").replace("#", "").trim();
        if (clean.length() >= 2
                && ((clean.startsWith("\"") && clean.endsWith("\""))
                || (clean.startsWith("“") && clean.endsWith("”")))) {
            clean = clean.substring(1, clean.length() - 1).trim();
        }
        return clean;
    }

    /**
     * Screen Q&A (v4.9.67 item 1): "স্ক্রিনে কে কী বলেছে?" answered
     * ONLY from the screen text, short, in Arif's command language.
     * Live active: the Live voice answers from the tool result.
     */
    private static void answerScreenQuestion(Context ctx, int lang, Reply reply,
                                             String question, int style) {
        if (!screenGate(ctx, style, reply)) return;
        List<String> items = BlackMaskAccessibilityService.collectScreenText(lang);
        if (items == null || items.isEmpty()) {
            reply.say(emptyScreenText(style));
            return;
        }
        String q = question.trim();
        if (q.toLowerCase(Locale.ENGLISH).startsWith("screen question")) {
            q = q.substring("screen question".length()).trim();
            if (q.isEmpty()) q = "What is on the screen?";
        }
        boolean live = JarvisService.liveRunning && JarvisService.liveReady;
        if (live) {
            StringBuilder sb = new StringBuilder();
            sb.append("The user asked a question about the phone screen: \"")
              .append(q).append("\". Answer ONLY from the following screen text, ")
              .append("short and simply, in your own voice, in ")
              .append(stylePromptName(style))
              .append(" - the language the user is speaking. If the answer is not ")
              .append("on the screen, say so plainly. Never invent anything. ")
              .append("If the user says stop/thamo/থামো, stop immediately.\n\n");
            int chars = 0;
            for (int i = 0; i < items.size() && chars < 2000; i++) {
                sb.append(i + 1).append(". ").append(items.get(i)).append("\n");
                chars += items.get(i).length();
            }
            liveReadingActive = true;
            screenReadingActive = true;
            if (liveToolCallInProgress) {
                reply.say(sb.toString());
            } else if (JarvisService.sendLiveText(sb.toString())) {
                reply.say(locStyle(style, "Answering from the screen in Live voice.",
                        "Live-এর গলায় স্ক্রিন দেখে উত্তর দিচ্ছি।",
                        "Live की आवाज़ में स्क्रीन देखकर जवाब दे रहा हूँ।",
                        "Live er golay screen dekhe uttor dichhi.",
                        "Live ki awaaz mein screen dekhkar jawab de raha hoon."));
            } else {
                liveReadingActive = false;
                screenReadingActive = false;
                reply.say(locStyle(style, "Live voice is not ready yet. Try again in a moment.",
                        "Live-এর গলা এখনো তৈরি হয়নি। একটু পরে আবার বলো।",
                        "Live की आवाज़ अभी तैयार नहीं है। थोड़ी देर बाद फिर बोलो।",
                        "Live er gola ekhono toiri hoyni. Ektu pore abar bolo.",
                        "Live ki awaaz abhi taiyaar nahi hai. Thodi der baad phir bolo."));
            }
            return;
        }
        if (!isOnline(ctx)) {
            reply.say(locStyle(style,
                    "No net, so I cannot answer from the screen. Turn on the net and ask again.",
                    "নেট নেই, তাই স্ক্রিন দেখে উত্তর দিতে পারছি না। নেট চালু করে আবার জিজ্ঞেস করো।",
                    "नेट नहीं है, इसलिए स्क्रीन देखकर जवाब नहीं दे सकता। नेट चालू करके फिर पूछो।",
                    "Net nei, tai screen dekhe uttor dite parchi na. Net chalu kore abar jiggesh koro.",
                    "Net nahi hai, isliye screen dekhkar jawab nahi de sakta. Net chalu karke phir puchho."));
            return;
        }
        final int gen = ++screenReadGeneration;
        screenReadingActive = true;
        reply.say(locStyle(style, "Wait a moment, let me look at the screen.",
                "একটু দাঁড়াও, স্ক্রিন দেখে বলছি।",
                "थोड़ा रुको, स्क्रीन देखकर बताता हूँ।",
                "Ektu darao, screen dekhe bolchi.",
                "Thoda ruko, screen dekhkar batata hoon."));
        final String prompt = "You are Black Mask AI. Below is all the text visible on "
                + "the user's phone screen, in reading order, one item per line. "
                + "The user asked: \"" + q + "\". Answer ONLY from this screen text, "
                + "short and simply, in a few plain sentences. If the answer is not "
                + "on the screen, say so plainly. Never invent anything. If a line "
                + "mentions a password box, never guess any password. Reply ONLY in "
                + stylePromptName(style) + ", no other language, no headings, "
                + "no bullet points, no markdown.\n\nSCREEN TEXT:\n"
                + screenTextForAi(ctx, items);
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            String clean = cleanAiText(aiAnswerTimed(appCtx, prompt, 20));
            if (gen != screenReadGeneration || !screenReadingActive) return;
            if (clean.isEmpty()) {
                deliverAnswer(appCtx, locStyle(style,
                        "I could not reach the AI, so I could not answer from the screen.",
                        "AI-এর সাথে যোগাযোগ হলো না, তাই স্ক্রিন দেখে উত্তর দিতে পারলাম না।",
                        "AI से संपर्क नहीं हुआ, इसलिए स्क्रीन देखकर जवाब नहीं दे पाया।",
                        "AI er sathe jogajog holo na, tai screen dekhe uttor dite parlam na.",
                        "AI se sampark nahi hua, isliye screen dekhkar jawab nahi de paya."));
                return;
            }
            if (clean.length() > 900) clean = clean.substring(0, 900);
            deliverAnswer(appCtx, clean);
        }).start();
    }

    /**
     * Reply draft from screen (v4.9.67 item 2): "এটার উত্তর দাও"
     * drafts a fitting reply to the last incoming message, types it
     * into the message box and speaks it. It NEVER presses send -
     * Arif reviews and sends himself. No editable field: the draft
     * is copied to the clipboard instead.
     */
    private static void draftReplyFromScreen(Context ctx, int lang, Reply reply,
                                             String command, int style) {
        if (!screenGate(ctx, style, reply)) return;
        List<String> items = BlackMaskAccessibilityService.collectScreenText(lang);
        if (items == null || items.isEmpty()) {
            reply.say(emptyScreenText(style));
            return;
        }
        if (!isOnline(ctx)) {
            reply.say(locStyle(style,
                    "No net, so I cannot write a reply. Turn on the net and ask again.",
                    "নেট নেই, তাই উত্তর লিখতে পারছি না। নেট চালু করে আবার বলো।",
                    "नेट नहीं है, इसलिए जवाब नहीं लिख सकता। नेट चालू करके फिर बोलो।",
                    "Net nei, tai uttor likhte parchi na. Net chalu kore abar bolo.",
                    "Net nahi hai, isliye jawab nahi likh sakta. Net chalu karke phir bolo."));
            return;
        }
        String tone = detectTone(command);
        final int gen = ++screenReadGeneration;
        screenReadingActive = true;
        if (liveToolCallInProgress) {
            reply.say("Drafting the reply and typing it into the message box now. "
                    + "It will NOT be sent - the user sends it himself. Say only: একটু দাঁড়াও।");
        } else {
            reply.say(locStyle(style, "Wait a moment, writing the reply.",
                    "একটু দাঁড়াও, উত্তর লিখছি।",
                    "थोड़ा रुको, जवाब लिख रहा हूँ।",
                    "Ektu darao, uttor likhchi.",
                    "Thoda ruko, jawab likh raha hoon."));
        }
        final String prompt = "You are Black Mask AI. Below is all the text visible on "
                + "the user's phone screen, in reading order - it is a chat. Find the "
                + "last incoming message(s) from the other person and write ONE fitting "
                + "reply the user can send. Write the reply in the SAME language and "
                + "script as that incoming message (Bengali, Hindi, English, Banglish "
                + "or Hinglish - match it exactly). "
                + (tone.isEmpty() ? "Keep it natural and friendly. " : tone)
                + "Output ONLY the reply text itself - no quotes, no explanation, "
                + "no label, no markdown.\n\nSCREEN TEXT:\n"
                + screenTextForAi(ctx, items);
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            String draft = cleanAiText(aiAnswerTimed(appCtx, prompt, 20));
            if (gen != screenReadGeneration || !screenReadingActive) return;
            if (draft.isEmpty()) {
                deliverAnswer(appCtx, locStyle(style,
                        "I could not reach the AI, so I could not write the reply.",
                        "AI-এর সাথে যোগাযোগ হলো না, তাই উত্তর লিখতে পারলাম না।",
                        "AI से संपर्क नहीं हुआ, इसलिए जवाब नहीं लिख पाया।",
                        "AI er sathe jogajog holo na, tai uttor likhte parlam na.",
                        "AI se sampark nahi hua, isliye jawab nahi likh paya."));
                return;
            }
            if (draft.length() > 500) draft = draft.substring(0, 500);
            boolean typed = BlackMaskAccessibilityService.typeIntoMessageField(draft);
            if (typed) {
                deliverAnswer(appCtx, locStyle(style,
                        "I typed the reply: " + draft + " - check it and send it yourself.",
                        "উত্তর লিখে দিলাম: " + draft + " — দেখে নিজে পাঠাও।",
                        "जवाब लिख दिया: " + draft + " — देखकर खुद भेजो।",
                        "Uttor likhe dilam: " + draft + " - dekhe nije pathao.",
                        "Jawab likh diya: " + draft + " - dekhkar khud bhejo."));
            } else {
                final String draftF = draft;
                new Handler(Looper.getMainLooper()).post(() -> {
                    try {
                        ClipboardManager cm = (ClipboardManager)
                                appCtx.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("reply", draftF));
                        }
                    } catch (Exception ignored) {}
                });
                deliverAnswer(appCtx, locStyle(style,
                        "I could not find the typing box, so I copied the reply: "
                                + draft + " - paste it and send it yourself.",
                        "লেখার ঘর পেলাম না, তাই উত্তর কপি করে দিলাম: " + draft
                                + " — পেস্ট করে নিজে পাঠাও।",
                        "लिखने का बॉक्स नहीं मिला, इसलिए जवाब कॉपी कर दिया: " + draft
                                + " — पेस्ट करके खुद भेजो।",
                        "Lekhar ghor pelam na, tai uttor copy kore dilam: " + draft
                                + " - paste kore nije pathao.",
                        "Likhne ka box nahi mila, isliye jawab copy kar diya: " + draft
                                + " - paste karke khud bhejo."));
            }
        }).start();
    }

    /** Optional tone words in a reply-draft command. */
    private static String detectTone(String command) {
        String low = command.toLowerCase(Locale.ENGLISH);
        if (command.contains("মজা") || command.contains("মজার")
                || command.contains("मज़ा") || command.contains("मजेदार")
                || low.contains("funny") || low.contains("moja")) {
            return "Make it funny and light-hearted. ";
        }
        if (command.contains("ভদ্র") || command.contains("नम्र")
                || low.contains("polite") || low.contains("bhodro")) {
            return "Make it very polite and respectful. ";
        }
        if (command.contains("ছোট") || command.contains("সংক্ষেপ")
                || command.contains("छोटा") || command.contains("संक्षेप")
                || low.contains("short") || low.contains("chhoto")) {
            return "Keep it very short, one line. ";
        }
        return "";
    }

    /**
     * Save from screen to memory (v4.9.67 item 6): "স্ক্রিন থেকে মনে
     * রাখো" / bare "এটা মনে রাখো" - the AI extracts what is worth
     * remembering (number, address, date, price, name, code) or the
     * named thing ("নম্বরটা মনে রাখো"), saves it with commit +
     * read-back, and speaks exactly what was saved. Offline or AI
     * failure: the main visible text is saved trimmed, said plainly.
     * Password characters are never collected or saved.
     */
    private static void saveFromScreen(Context ctx, int lang, Reply reply,
                                       int style, String target) {
        if (!screenGate(ctx, style, reply)) return;
        List<String> items = BlackMaskAccessibilityService.collectScreenText(lang);
        if (items == null || items.isEmpty()) {
            reply.say(locStyle(style,
                    "There is no text on this screen to remember.",
                    "এই স্ক্রিনে মনে রাখার মতো লেখা পেলাম না।",
                    "इस स्क्रीन पर याद रखने जैसा लिखा नहीं मिला।",
                    "Ei screen e mone rakhar moto lekha pelam na.",
                    "Is screen par yaad rakhne jaisa likha nahi mila."));
            return;
        }
        if (!isOnline(ctx)) {
            String saved = saveTrimmedScreenNote(ctx, style, items);
            reply.say(saved == null
                    ? locStyle(style, "Sorry, I could not save that memory.",
                            "দুঃখিত, স্মৃতিটা সেভ করতে পারলাম না।",
                            "माफ़ करना, यह याद सेव नहीं हो पाई।",
                            "Dukkhito, memory ta save korte parlam na.",
                            "Maaf karna, yeh yaad save nahi ho payi.")
                    : locStyle(style,
                            "No net, so I saved the main text from the screen: " + saved,
                            "নেট নেই, তাই স্ক্রিনের মূল লেখাটা মনে রাখলাম: " + saved,
                            "नेट नहीं है, इसलिए स्क्रीन का मुख्य लिखा याद रख लिया: " + saved,
                            "Net nei, tai screen er mul lekha ta mone rakhlam: " + saved,
                            "Net nahi hai, isliye screen ka mukhya likha yaad rakh liya: " + saved));
            return;
        }
        final int gen = ++screenReadGeneration;
        screenReadingActive = true;
        if (liveToolCallInProgress) {
            reply.say("Saving the important thing from the screen to memory now. "
                    + "Say only: একটু দাঁড়াও।");
        } else {
            reply.say(locStyle(style, "Wait a moment, remembering from the screen.",
                    "একটু দাঁড়াও, স্ক্রিন থেকে মনে রাখছি।",
                    "थोड़ा रुको, स्क्रीन से याद रख रहा हूँ।",
                    "Ektu darao, screen theke mone rakhchi.",
                    "Thoda ruko, screen se yaad rakh raha hoon."));
        }
        String what = target == null || target.isEmpty()
                ? "the ONE most important thing worth remembering (a phone number, "
                + "address, date/time, price, name or code - whatever stands out)"
                : "this specific thing the user named: \"" + target + "\"";
        final String prompt = "You are Black Mask AI. Below is all the text visible on "
                + "the user's phone screen, in reading order. Extract " + what + ". "
                + "Reply with EXACTLY one line in this form: label: value - a short "
                + "label in " + stylePromptName(style) + " and the value copied "
                + "exactly from the screen. If there is nothing worth remembering, "
                + "reply with exactly: NONE. No other text, no markdown.\n\nSCREEN TEXT:\n"
                + screenTextForAi(ctx, items);
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            String answer = cleanAiText(aiAnswerTimed(appCtx, prompt, 20));
            if (gen != screenReadGeneration || !screenReadingActive) return;
            String firstLine = answer.split("\n")[0].trim();
            if (firstLine.equalsIgnoreCase("NONE")) {
                deliverAnswer(appCtx, locStyle(style,
                        "There is nothing on this screen worth remembering.",
                        "এই স্ক্রিনে মনে রাখার মতো কিছু পেলাম না।",
                        "इस स्क्रीन पर याद रखने जैसा कुछ नहीं मिला।",
                        "Ei screen e mone rakhar moto kichu pelam na.",
                        "Is screen par yaad rakhne jaisa kuch nahi mila."));
                return;
            }
            int colon = firstLine.indexOf(':');
            String label = colon > 0 ? firstLine.substring(0, colon).trim() : "";
            String value = colon > 0 ? firstLine.substring(colon + 1).trim() : "";
            if (label.isEmpty() || value.isEmpty() || label.length() > 60
                    || value.length() > 300) {
                // AI unreachable or unusable: save the main text trimmed.
                String saved = saveTrimmedScreenNote(appCtx, style, items);
                deliverAnswer(appCtx, saved == null
                        ? locStyle(style, "Sorry, I could not save that memory.",
                                "দুঃখিত, স্মৃতিটা সেভ করতে পারলাম না।",
                                "माफ़ करना, यह याद सेव नहीं हो पाई।",
                                "Dukkhito, memory ta save korte parlam na.",
                                "Maaf karna, yeh yaad save nahi ho payi.")
                        : locStyle(style,
                                "I could not reach the AI, so I saved the main text from the screen: " + saved,
                                "AI-এর সাথে যোগাযোগ হলো না, তাই স্ক্রিনের মূল লেখাটা মনে রাখলাম: " + saved,
                                "AI से संपर्क नहीं हुआ, इसलिए स्क्रीन का मुख्य लिखा याद रख लिया: " + saved,
                                "AI er sathe jogajog holo na, tai screen er mul lekha ta mone rakhlam: " + saved,
                                "AI se sampark nahi hua, isliye screen ka mukhya likha yaad rakh liya: " + saved));
                return;
            }
            if (saveMemory(appCtx, label, value)) {
                deliverAnswer(appCtx, locStyle(style,
                        "Remembered: " + label + " " + value + ".",
                        "মনে রাখলাম: " + label + " " + value + "।",
                        "याद रख लिया: " + label + " " + value + "।",
                        "Mone rakhlam: " + label + " " + value + ".",
                        "Yaad rakh liya: " + label + " " + value + "."));
            } else {
                deliverAnswer(appCtx, locStyle(style,
                        "Sorry, I could not save that memory.",
                        "দুঃখিত, স্মৃতিটা সেভ করতে পারলাম না।",
                        "माफ़ करना, यह याद सेव नहीं हो पाई।",
                        "Dukkhito, memory ta save korte parlam na.",
                        "Maaf karna, yeh yaad save nahi ho payi."));
            }
        }).start();
    }

    /** Offline/AI-failure save: main visible text, trimmed, as a note.
     * Returns what was saved, or null. */
    private static String saveTrimmedScreenNote(Context ctx, int style,
                                                List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String it : trimmedItems(items)) {
            if (sb.length() > 0) sb.append("; ");
            if (sb.length() + it.length() > 480) break;
            sb.append(it);
        }
        String note = sb.toString().trim();
        if (note.isEmpty()) return null;
        String noteKey = nextNoteKey(ctx, style == 3 ? 1 : style == 4 ? 2 : style);
        return saveMemory(ctx, noteKey, note) ? note : null;
    }

    /**
     * Is this a save-from-screen command (v4.9.67 item 6)? Returns
     * the named target ("" = the important thing), or null when it
     * is not - including spoken-content saves like "এটা মনে রাখো তো
     * 2447", which keep the v4.9.61 behaviour.
     */
    private static String screenSaveTarget(String text) {
        if (text == null) return null;
        String clean = cleanMemoryText(text);
        String[] triggers = {"মনে রেখে দাও", "মনে রাখো", "মনে রেখো", "মনে রাখ",
                "याद रख लेना", "याद रखना", "याद रखो", "याद रख",
                "mone rekhe dao", "mone rakho", "mone rekho",
                "yaad rakhna", "yaad rakho", "yaad rakh",
                "remember"};
        String trigger = null;
        int at = -1;
        for (String tr : triggers) {
            int i = clean.indexOf(tr);
            if (i >= 0 && (at < 0 || i < at
                    || (i == at && tr.length() > trigger.length()))) {
                trigger = tr;
                at = i;
            }
        }
        if (trigger == null) return null;
        String rest = stripMemoryFillers(
                (clean.substring(0, at) + " "
                        + clean.substring(at + trigger.length())).trim());
        String[] screenWords = {"স্ক্রিন থেকে", "এখান থেকে", "স্ক্রিনের",
                "स्क्रीन से", "यहाँ से", "screen theke", "ekhan theke",
                "from the screen", "from screen", "from here", "screen"};
        for (String w : screenWords) {
            if (rest.contains(w)) {
                return stripMemoryFillers(rest.replace(w, " ").trim());
            }
        }
        if (rest.isEmpty()) return ""; // bare "এটা মনে রাখো" / "remember this"
        String[] targets = {"নম্বরটা", "নম্বর", "ঠিকানাটা", "ঠিকানা",
                "তারিখটা", "তারিখ", "সময়টা", "দামটা", "দাম", "নামটা",
                "কোডটা", "number ta", "number", "thikana ta", "address ta",
                "नंबर", "पता", "तारीख", "कीमत", "नाम"};
        for (String w : targets) {
            if (rest.equals(w)) return rest;
        }
        return null;
    }

    /** Reply-draft ask? ("এটার উত্তর দাও", "write a reply") */
    private static boolean isReplyDraftAsk(String text, String rawLow, String t) {
        if (t.startsWith("draft reply")) return true;
        String[] bn = {"এটার উত্তর", "এর উত্তর দাও", "উত্তর দাও", "উত্তর লেখো",
                "উত্তর লিখে", "জবাব দাও", "জবাব লেখো", "জবাব লিখে"};
        for (String w : bn) if (text.contains(w)) return true;
        String[] hi = {"जवाब दो", "जवाब लिखो", "जवाब लिख", "उत्तर दो", "उत्तर लिखो"};
        for (String w : hi) if (text.contains(w)) return true;
        String[] en = {"uttor dao", "uttor lekho", "uttor likhe",
                "jawab do", "jawab likho", "reply dao", "reply lekho",
                "write a reply", "draft a reply", "reply to this",
                "write reply", "write the reply"};
        for (String w : en) if (rawLow.contains(w)) return true;
        return false;
    }

    /** Question about the screen? ("স্ক্রিনে কে কী বলেছে?",
     * "এখানে কী লেখা আছে", "what's on the screen") */
    private static boolean isScreenQuestion(String text, String rawLow, String t) {
        if (t.startsWith("screen question")) return true;
        // A read verb means reading, not Q&A ("স্ক্রিনটা পড়ো").
        String[] readVerbs = {"পড়ো", "পড়ে শোনাও", "पढ़ो", "screen poro",
                "screen padho", "read screen", "read the screen"};
        for (String w : readVerbs) {
            if (text.contains(w) || rawLow.contains(w)) return false;
        }
        // Other screen features keep their own branches.
        String[] exclusions = {"রেকর্ড", "record", "স্ক্রিনশট", "screenshot",
                "ব্রাইটনেস", "brightness"};
        for (String w : exclusions) {
            if (text.contains(w) || rawLow.contains(w)) return false;
        }
        String[] herePhrases = {"এখানে কী লেখা", "এখানে কি লেখা",
                "এখানে কী আছে", "এখানে কি আছে", "यहाँ क्या लिखा",
                "ekhane ki lekha", "ekhane ki ache",
                "what's written here", "whats written here",
                "what is written here", "what does it say here"};
        for (String w : herePhrases) {
            if (text.contains(w) || rawLow.contains(w)) return true;
        }
        boolean screenMention = text.contains("স্ক্রিন") || text.contains("स्क्रीन")
                || rawLow.contains("screen");
        if (!screenMention) return false;
        String[] markers = {"কী", "কি", "কে", "কত", "কখন", "কোথায়", "কোন",
                "লেখা আছে", "বলেছে", "?", "क्या", "कौन", "कितना", "कब", "कहाँ",
                "what", "who", "how much", "when", "where", "which",
                "ki lekha", "ke ki", "koto", "kokhon", "kya likha",
                "kaun", "kitna"};
        for (String w : markers) {
            if (text.contains(w) || rawLow.contains(w)) return true;
        }
        return false;
    }

    /** Verbatim reading (v4.9.64 path): group consecutive items of
     * the same script so each chunk uses its own language's voice. */
    private static void speakVerbatim(Context ctx, int lang, int style,
                                      List<String> capped, boolean truncated) {
        ArrayList<String> chunks = verbatimChunks(capped);
        if (truncated) {
            chunks.add(loc(lang,
                    "There is more text below. Scroll down and say read screen again.",
                    "নিচে আরও লেখা আছে। স্ক্রল করে আবার বলো স্ক্রিনটা পড়ো।",
                    "नीचे और लिखा है। स्क्रॉल करके फिर बोलो स्क्रीन पढ़ो।"));
        }
        if (chunks.isEmpty()) {
            screenReadingActive = false;
            return;
        }
        screenReadingActive = true;
        JarvisService.speakQueued(ctx, chunks);
    }

    /** Group verbatim items into speakable chunks by script. */
    private static ArrayList<String> verbatimChunks(List<String> items) {
        ArrayList<String> chunks = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int curLang = -1;
        for (String it : items) {
            int il = detectLang(it);
            if (cur.length() > 0 && (il != curLang || cur.length() + it.length() > 220)) {
                chunks.add(cur.toString());
                cur = new StringBuilder();
            }
            if (cur.length() > 0) cur.append(curLang == 0 ? ". " : "। ");
            cur.append(it);
            curLang = il;
        }
        if (cur.length() > 0) chunks.add(cur.toString());
        return chunks;
    }

    /** Offline/failure fallback trim: keep the main text, drop tiny
     * labels and common button/menu words. */
    private static List<String> trimmedItems(List<String> items) {
        String[] skip = {"back", "search", "more", "home", "chat", "tools",
                "settings", "send", "type a message", "online", "ফিরে যাও",
                "খুঁজুন", "আরও", "সেটিংস", "পাঠাও", "वापस", "खोजें", "और",
                "सेटिंग्स", "भेजें"};
        List<String> out = new ArrayList<>();
        int chars = 0;
        for (String it : items) {
            String low = it.trim().toLowerCase(Locale.ENGLISH);
            if (low.length() < 3) continue;
            boolean isSkip = false;
            for (String w : skip) if (low.equals(w)) { isSkip = true; break; }
            if (isSkip) continue;
            if (out.size() >= 30 || chars + it.length() > 2000) break;
            out.add(it);
            chars += it.length();
        }
        return out.isEmpty() ? items : out;
    }

    /** Split an AI explanation into speakable sentence chunks. */
    private static ArrayList<String> chunkSentences(String text) {
        ArrayList<String> chunks = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String part : text.split("(?<=[।.!?])\\s+")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (cur.length() > 0 && cur.length() + p.length() > 220) {
                chunks.add(cur.toString());
                cur = new StringBuilder();
            }
            if (cur.length() > 0) cur.append(" ");
            cur.append(p);
        }
        if (cur.length() > 0) chunks.add(cur.toString());
        if (chunks.isEmpty()) chunks.add(text);
        return chunks;
    }

    /** Read scope (v4.9.66): 0 whole screen, 1 last message only,
     * 2 today's messages only. */
    private static int detectReadScope(String text, String rawLow, String t) {
        if (t.equals("read screen last")) return 1;
        if (t.equals("read screen today")) return 2;
        String[] last = {"শেষ মেসেজ", "শেষের মেসেজ", "একটা মেসেজ শোনাও",
                "आखिरी मैसेज", "आखिरी संदेश", "last message",
                "shesh message", "ekta message", "aakhri message"};
        for (String w : last) {
            if (text.contains(w) || rawLow.contains(w)) return 1;
        }
        String[] today = {"আজকের মেসেজ", "আজকেরগুলো", "আজকের গুলো",
                "आज के मैसेज", "आज के संदेश", "today's message",
                "todays message", "ajker message", "aaj ke message"};
        for (String w : today) {
            if (text.contains(w) || rawLow.contains(w)) return 2;
        }
        return 0;
    }

    /** Verbatim/fallback scope trim: last = last meaningful item(s);
     * today = items after a visible Today/আজ/आज label, else last few. */
    private static List<String> scopedItems(List<String> items, int scope) {
        if (scope == 0 || items.isEmpty()) return items;
        if (scope == 1) {
            // Last item, plus the one before it when it looks like a
            // sender name/time belonging to that message.
            List<String> out = new ArrayList<>();
            int n = items.size();
            if (n >= 2 && items.get(n - 2).length() <= 30) out.add(items.get(n - 2));
            out.add(items.get(n - 1));
            return out;
        }
        // scope == 2 (today)
        String[] labels = {"today", "আজ", "आज"};
        int at = -1;
        for (int i = 0; i < items.size(); i++) {
            String low = items.get(i).trim().toLowerCase(Locale.ENGLISH);
            for (String w : labels) {
                if (low.equals(w) || low.startsWith(w + " ")
                        || low.startsWith(w + ",")) { at = i; break; }
            }
            if (at >= 0) break;
        }
        if (at >= 0 && at + 1 < items.size()) {
            return new ArrayList<>(items.subList(at + 1, items.size()));
        }
        int from = Math.max(0, items.size() - 5);
        return new ArrayList<>(items.subList(from, items.size()));
    }

    /** Explicit verbatim ask? ("হুবহু পড়ো", "read everything") */
    private static boolean isVerbatimAsk(String text, String rawLow, String t) {
        if (t.equals("read screen verbatim")) return true;
        String[] bn = {"হুবহু", "সব লেখা পড়", "পুরোটা পড়", "পুরো স্ক্রিন পড়"};
        for (String w : bn) if (text.contains(w)) return true;
        String[] hi = {"पूरा पढ़", "सब पढ़", "पूरा स्क्रीन पढ़"};
        for (String w : hi) if (text.contains(w)) return true;
        String[] en = {"hubohu", "sob lekha poro", "purota poro",
                "read everything", "read all", "verbatim",
                "pura padho", "sab padho", "full screen"};
        for (String w : en) if (rawLow.contains(w)) return true;
        return false;
    }

    /** Command language/script style: 0 English, 1 Bengali script,
     * 2 Hindi script, 3 Roman Bengali, 4 Roman Hindi. Falls back to
     * the Settings language when the command gives no clue (e.g. the
     * Live tool passes plain "read screen"). */
    static int detectStyle(String text, int fallbackLang) {
        if (text == null) return fallbackLang;
        int script = detectLang(text);
        if (script != 0) return script;
        String low = text.toLowerCase(Locale.ENGLISH);
        String[] bnHints = {"poro", "porbe", "lekha", "shonao", "sonao",
                "banglay", "bangla", "bujhao", "bujhiye", "screen ta",
                "screen er", "ki ache", "ki likha", "ki lekha"};
        for (String w : bnHints) if (low.contains(w)) return 3;
        String[] hiHints = {"padho", "sunao", "batao", "samjhao",
                "hindi mein", "hindi me", "kya likha", "kya hai screen"};
        for (String w : hiHints) if (low.contains(w)) return 4;
        String[] ws = low.split("\\s+");
        int bn = 0, hi = 0;
        for (String w : ws) {
            for (String b : ROMAN_BN) if (w.equals(b)) { bn++; break; }
            for (String h : ROMAN_HI) if (w.equals(h)) { hi++; break; }
        }
        if (bn > hi && bn >= 1) return 3;
        if (hi > bn && hi >= 1) return 4;
        // Plain English command (incl. Live tool "read screen"):
        // English words present -> English; else Settings language.
        if (low.contains("read") || low.contains("screen")
                || low.contains("explain")
                || low.contains("identify song")
                || low.contains("recognize song")) {
            // v4.9.75: Live relayed 'identify song' in English, so
            // every song line came back English in an English voice
            // even when Arif asked in Bengali. Canonical tool words
            // fall back to his Settings language instead.
            return fallbackLang;
        }
        return fallbackLang;
    }

    static String stylePromptName(int style) {
        switch (style) {
            case 1: return "Bengali script (বাংলা), simple spoken Bengali";
            case 2: return "Hindi in Devanagari script, simple spoken Hindi";
            case 3: return "Roman Bengali (Banglish - Bengali written in English letters, like 'Rahim boleche kal sokale asbe')";
            case 4: return "Roman Hindi (Hinglish - Hindi written in English letters, like 'Rahim ne kaha kal subah aayega')";
            default: return "simple English";
        }
    }

    static String locStyle(int style, String en, String bn, String hi,
                                   String romanBn, String romanHi) {
        switch (style) {
            case 1: return bn;
            case 2: return hi;
            case 3: return romanBn;
            case 4: return romanHi;
            default: return en;
        }
    }

    private static boolean handleMemoryCommand(Context ctx, String text, int lang, Reply reply) {
        if (text == null) return false;
        String clean = cleanMemoryText(text);
        if (clean.isEmpty()) return false;

        // List everything saved.
        String[] listPhrases = {"কি কি মনে", "কী কী মনে", "কি মনে রেখেছো", "কী মনে রেখেছো",
                "আমার মেমোরি", "মেমোরি দেখাও", "স্মৃতি দেখাও", "কি কি স্মৃতি",
                "what do you remember", "show memories", "show my memories", "list memories",
                "my memories", "क्या क्या याद", "मेरी यादें दिखाओ", "यादें दिखाओ",
                "ki ki mone", "amar memory", "memory dekhao", "kya kya yaad", "meri yaadein"};
        for (String phrase : listPhrases) {
            if (clean.contains(phrase)) {
                List<String[]> all = listMemories(ctx);
                int style = detectLang(text);
                if (style == 0) style = lang;
                if (all.isEmpty()) {
                    reply.say(loc(style,
                            "I don't remember anything yet. Say: remember 2447, or remember my bike number is WB12AB3456.",
                            "এখনো কিছু মনে রাখা হয়নি। বলো: এটা মনে রাখো তো 2447।",
                            "अभी कुछ याद नहीं रखा। बोलो: याद रखो 2447।"));
                } else {
                    StringBuilder sb = new StringBuilder(loc(style,
                            "I remember: ", "আমি মনে রেখেছি: ", "मुझे याद है: "));
                    for (int i = 0; i < all.size(); i++) {
                        if (i > 0) sb.append("; ");
                        sb.append(all.get(i)[0]).append(": ");
                        // Sensitive entries masked in the general list;
                        // ask for that item specifically to hear it.
                        sb.append(isSensitiveMemory(all.get(i)[0], all.get(i)[1])
                                ? "•••" : all.get(i)[1]);
                    }
                    sb.append("।");
                    reply.say(sb.toString());
                }
                return true;
            }
        }

        // Forget by key or by saved content ("2447 ভুলে যাও").
        String[][] forgetTriggers = {
                {"ভুলে যাও", "1"}, {"भूल जाओ", "2"}, {"bhule jao", "3"},
                {"bhool jao", "4"}, {"forget", "0"}};
        for (String[] ft : forgetTriggers) {
            int at = clean.indexOf(ft[0]);
            if (at >= 0) {
                String target = stripMemoryFillers(
                        (clean.substring(0, at) + " " + clean.substring(at + ft[0].length())).trim());
                target = stripMemoryKey(target);
                int style = Integer.parseInt(ft[1]);
                if (target.isEmpty()) return false;
                boolean removed = forgetMemory(ctx, target);
                if (!removed) {
                    // Match saved content too, not only the key.
                    for (String[] kv : listMemories(ctx)) {
                        String k = kv[0].toLowerCase(Locale.ENGLISH);
                        if (k.contains(target)
                                || kv[1].toLowerCase(Locale.ENGLISH).contains(target)
                                || wordsOverlap(target, k)) {
                            removed = forgetMemory(ctx, kv[0]);
                            if (removed) break;
                        }
                    }
                }
                if (removed) {
                    reply.say(style == 1 ? "ভুলে গেলাম: " + target + "।"
                            : style == 2 ? "भूल गया: " + target + "।"
                            : style == 3 ? "Bhule gelam: " + target + "."
                            : style == 4 ? "Bhool gaya: " + target + "."
                            : "Forgot " + target + ".");
                } else {
                    reply.say(style == 1 ? "এটা আমার স্মৃতিতে নেই: " + target + "।"
                            : style == 2 ? "यह मेरी याद में नहीं है: " + target + "।"
                            : "I don't remember anything about " + target + ".");
                }
                return true;
            }
        }

        // Save: trigger phrase anywhere in the sentence.
        String[][] saveTriggers = {
                {"মনে রেখে দাও", "1"}, {"মনে রাখো", "1"}, {"মনে রেখো", "1"}, {"মনে রাখবেন", "1"},
                {"মোনে রাখো", "1"}, {"মনে রাখ", "1"},
                {"याद रख लेना", "2"}, {"याद रखना", "2"}, {"याद रखो", "2"}, {"याद रखिए", "2"},
                {"याद रख", "2"},
                {"mone rekhe dao", "3"}, {"mone rakho", "3"}, {"mone rekho", "3"},
                {"yaad rakhna", "4"}, {"yaad rakho", "4"}, {"yaad rakh", "4"},
                {"please remember", "0"}, {"remember that", "0"},
                {"remember this", "0"}, {"remember", "0"}};
        // Recall question ("2447 মনে রেখেছো?") is not a save - the
        // short trigger "মনে রাখ" must never swallow it (v4.9.68).
        boolean recallAsk = clean.contains("রেখেছো") || clean.contains("রেখেছ")
                || clean.contains("মনে আছে") || clean.contains("याद है")
                || clean.contains("mone ache") || clean.contains("yaad hai")
                || clean.contains("do you remember");
        String trigger = null;
        int style = -1;
        int triggerAt = -1;
        for (String[] st : saveTriggers) {
            int at = clean.indexOf(st[0]);
            if (at >= 0 && (triggerAt < 0 || at < triggerAt
                    || (at == triggerAt && st[0].length() > trigger.length()))) {
                trigger = st[0];
                style = Integer.parseInt(st[1]);
                triggerAt = at;
            }
        }
        if (trigger != null && !recallAsk) {
            String before = stripMemoryFillers(clean.substring(0, triggerAt));
            String after = stripMemoryFillers(clean.substring(triggerAt + trigger.length()));
            String content = (before + " " + after).replaceAll(" +", " ").trim();
            content = stripMemoryFillers(content);
            if (content.isEmpty()) {
                reply.say(style == 1 ? "কী মনে রাখবো? বলো: এটা মনে রাখো তো 2447।"
                        : style == 2 ? "क्या याद रखूँ? बोलो: याद रखो 2447।"
                        : style == 3 ? "Ki mone rakhbo? Bolo: mone rakho 2447."
                        : style == 4 ? "Kya yaad rakhun? Bolo: yaad rakho 2447."
                        : "What should I remember? Say: remember 2447.");
                return true;
            }
            // Key-value form keeps the old behaviour.
            String[] seps = {" is ", " হলো ", " है ", " holo ", " hai ", ":", "="};
            for (String sep : seps) {
                int i = content.indexOf(sep);
                if (i > 0) {
                    String key = stripMemoryKey(content.substring(0, i).trim());
                    String value = content.substring(i + sep.length()).trim();
                    if (!key.isEmpty() && !value.isEmpty()
                            && key.split(" ").length <= 7) {
                        if (saveMemory(ctx, key, value)) {
                            reply.say(style == 1 ? "মনে রাখলাম: " + key + " হলো " + value + "।"
                                    : style == 2 ? "याद रख लिया: " + key + " है " + value + "।"
                                    : style == 3 ? "Mone rakhlam: " + key + " holo " + value + "."
                                    : style == 4 ? "Yaad rakh liya: " + key + " hai " + value + "."
                                    : "Remembered: " + key + " is " + value + ".");
                        } else {
                            reply.say(style == 1 ? "দুঃখিত, স্মৃতিটা সেভ করতে পারলাম না।"
                                    : style == 2 ? "माफ़ करना, यह याद सेव नहीं हो पाई।"
                                    : "Sorry, I could not save that memory.");
                        }
                        return true;
                    }
                }
            }
            // Labelled fact with মনে রাখো (v4.9.84): "মনে রাখো আমার
            // নাম আরিফা" must save as নাম: আরিফা, not a loose note,
            // so "আমার নাম কী?" recalls it directly after off/on.
            if ((content.contains("আমার") || content.contains("my ")
                    || content.contains("मेरा") || content.contains("मेरी"))
                    && smartMemoryCapture(ctx, text, lang, reply)) {
                return true;
            }
            // Free-form note: "এটা মনে রাখো তো 2447" -> নোট ১: 2447.
            String noteKey = nextNoteKey(ctx, style == 3 ? 1 : style == 4 ? 2 : style);
            if (saveMemory(ctx, noteKey, content)) {
                reply.say(style == 1 ? "মনে রাখলাম: " + content + "।"
                        : style == 2 ? "याद रख लिया: " + content + "।"
                        : style == 3 ? "Mone rakhlam: " + content + "."
                        : style == 4 ? "Yaad rakh liya: " + content + "."
                        : "Remembered: " + content + ".");
            } else {
                reply.say(style == 1 ? "দুঃখিত, স্মৃতিটা সেভ করতে পারলাম না।"
                        : style == 2 ? "माफ़ करना, यह याद सेव नहीं हो पाई।"
                        : "Sorry, I could not save that memory.");
            }
            return true;
        }

        // Search saved content when the user asks about it
        // ("2447 মনে আছে?", "আমার বাইকের নম্বর কি?").
        boolean questionWord = clean.contains(" কি") || clean.contains(" কী")
                || clean.contains(" কত") || clean.contains(" কবে")
                || clean.contains(" কোথায়") || clean.contains(" দাও")
                || clean.contains(" বলো") || clean.contains(" क्या")
                || clean.contains(" कितना") || clean.contains(" कब")
                || clean.startsWith("what is ") || clean.startsWith("what was ")
                || clean.contains("koto") || clean.contains("kobe");
        boolean possessive = clean.contains("আমার ") || clean.contains("এর ")
                || clean.startsWith("मेरा ") || clean.startsWith("मेरी ")
                || clean.contains("my ");
        boolean labelMentioned = false;
        for (String[] kv : listMemories(ctx)) {
            for (String w : kv[0].toLowerCase(Locale.ENGLISH).split(" ")) {
                if (w.length() >= 3 && clean.contains(w)) labelMentioned = true;
            }
        }
        // "আমি কে?" / "who am i" asks the saved name (v4.9.84).
        boolean whoAmI = clean.equals("আমি কে") || clean.startsWith("আমি কে ")
                || clean.equals("who am i") || clean.contains("मैं कौन")
                || clean.equals("ami ke") || clean.equals("main kaun hoon")
                || clean.equals("main kaun hun");
        boolean asks = whoAmI || clean.contains("মনে আছে") || clean.contains("মনে রেখেছো")
                || clean.contains("याद है") || clean.contains("mone ache")
                || clean.contains("yaad hai") || clean.contains("do you remember")
                || (questionWord && (possessive || labelMentioned));
        if (asks) {
            if (whoAmI) {
                String name = recallMemory(ctx, "নাম");
                if (name == null) name = recallMemory(ctx, "name");
                if (name == null) name = recallMemory(ctx, "नाम");
                int st = detectLang(text);
                if (st == 0) st = lang;
                if (name != null) {
                    diagMemory(ctx, "recall ✓ নাম: " + name);
                    reply.say(loc(st, "You are " + name + ".",
                            "তুমি " + name + "।", "तुम " + name + " हो।"));
                } else {
                    diagMemory(ctx, "recall: নাম not saved yet");
                    reply.say(loc(st,
                            "You have not told me your name yet. Say: remember my name is ...",
                            "তুমি এখনো তোমার নাম বলোনি। বলো: মনে রাখো আমার নাম ...",
                            "तुमने अभी अपना नाम नहीं बताया। बोलो: याद रखो मेरा नाम ..."));
                }
                return true;
            }
            String bestKey = null;
            String bestValue = null;
            int bestScore = 0;
            for (String[] kv : listMemories(ctx)) {
                String key = kv[0].toLowerCase(Locale.ENGLISH);
                String value = kv[1].toLowerCase(Locale.ENGLISH);
                int score = 0;
                if (!value.isEmpty() && clean.contains(value)) score += 10;
                if (!key.isEmpty() && clean.contains(key)) score += 8;
                for (String w : (key + " " + value).split(" ")) {
                    if (w.length() >= 2 && clean.contains(w)) score++;
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestKey = kv[0];
                    bestValue = kv[1];
                }
            }
            if (bestKey != null && bestScore >= 2) {
                int replyStyle = detectLang(text);
                if (replyStyle == 0) replyStyle = lang;
                if (bestKey.trim().matches("\\d{4}-\\d{2}-\\d{2}.*")) {
                    // Dated event: "বিয়ে বাড়ি কবে?" -> event + date.
                    reply.say(loc(replyStyle,
                            bestValue + " is on " + bestKey + ".",
                            bestValue + " — " + bestKey + "।",
                            bestValue + " — " + bestKey + "।"));
                } else if ((bestKey.equals("নাম") || bestKey.equals("ফোন")
                        || bestKey.equals("মোবাইল")) && replyStyle == 1) {
                    diagMemory(ctx, "recall ✓ " + bestKey + ": " + bestValue);
                    reply.say("তোমার " + bestKey + " " + bestValue + "।");
                } else {
                    diagMemory(ctx, "recall ✓ " + bestKey + ": " + bestValue);
                    reply.say(loc(replyStyle,
                            bestKey + " is " + bestValue + ".",
                            bestKey + " হলো " + bestValue + "।",
                            bestKey + " है " + bestValue + "।"));
                }
                return true;
            }
            // AI-assisted matching when keywords miss (net only).
            if (!listMemories(ctx).isEmpty() && isOnline(ctx)
                    && (labelMentioned || possessive)) {
                final Context appCtx = ctx.getApplicationContext();
                final String q = text;
                final int st = detectStyle(text, lang);
                new Thread(() -> {
                    StringBuilder mem = new StringBuilder();
                    for (String[] kv : listMemories(appCtx)) {
                        mem.append(kv[0]).append(": ").append(kv[1]).append("\n");
                    }
                    String ans = cleanAiText(aiAnswerTimed(appCtx,
                            "Saved memories:\n" + mem + "\nQuestion: " + q
                            + "\nAnswer the question ONLY from the saved memories, "
                            + "one short sentence in " + stylePromptName(st)
                            + ". If not in the memories, reply exactly: NONE.", 20));
                    if (ans == null || ans.isEmpty() || ans.equalsIgnoreCase("NONE")) {
                        deliverAnswer(appCtx, locStyle(st,
                                "I don't remember that yet.",
                                "এটা এখনো মনে রাখা হয়নি।",
                                "यह अभी याद नहीं रखा।",
                                "Eta ekhono mone rakha hoyni.",
                                "Yeh abhi yaad nahi rakha."));
                    } else {
                        deliverAnswer(appCtx, ans.split("\n")[0].trim());
                    }
                }).start();
                return true;
            }
            // Known personal label asked but never saved (v4.9.84):
            // say so plainly instead of falling through to AI chat
            // which would guess. কোথায় excluded - that is find-phone.
            String[] knownLabels = {"নাম", "ফোন", "মোবাইল", "জন্মদিন",
                    "ঠিকানা", "বয়স", "name", "phone", "mobile",
                    "birthday", "address", "नाम", "फोन"};
            boolean whatAsk = clean.contains("কী") || clean.contains("কি")
                    || clean.contains("কত") || clean.contains("বলো")
                    || clean.contains("what") || clean.contains("क्या");
            if (possessive && whatAsk && !clean.contains("কোথায়")
                    && !clean.contains("where")) {
                for (String kl : knownLabels) {
                    if (clean.contains(kl)) {
                        int st = detectLang(text);
                        if (st == 0) st = lang;
                        diagMemory(ctx, "recall: " + kl + " not saved yet");
                        reply.say(loc(st,
                                "That is not saved in my memory yet. Tell me once: remember my "
                                        + kl + " is ... and I will keep it even after the app is off and on.",
                                "এটা এখনো আমার মেমোরিতে সেভ হয়নি। একবার বলো: মনে রাখো আমার "
                                        + kl + " ... তাহলে অ্যাপ অফ করে অন করলেও মনে থাকবে।",
                                "यह अभी मेरी याद में सेव नहीं है। एक बार बोलो: याद रखो मेरा "
                                        + kl + " ... तो ऐप बंद करके चालू करने पर भी याद रहेगा।"));
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Password/PIN/banking entry? Masked on the Memories page and
     * in the general list; specific recall still answers Arif. */
    public static boolean isSensitiveMemory(String key, String value) {
        String k = (key + " " + value).toLowerCase(Locale.ENGLISH);
        String[] words = {"পাসওয়ার্ড", "password", "পিন", "pin", "ব্যাংক",
                "bank", "অ্যাকাউন্ট", "account", "কার্ড", "card", "otp",
                "ওটিপি", "cvv", "গোপন"};
        for (String w : words) if (k.contains(w)) return true;
        return false;
    }

    private static boolean wordsOverlap(String a, String b) {
        int hit = 0, total = 0;
        for (String w : a.split(" ")) {
            if (w.length() < 3) continue;
            total++;
            if (b.contains(w)) hit++;
        }
        return total > 0 && hit == total;
    }

    private static String bnDigitsToEn(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c >= '\u09E6' && c <= '\u09EF') sb.append((char) ('0' + c - '\u09E6'));
            else if (c >= '\u0966' && c <= '\u096F') sb.append((char) ('0' + c - '\u0966'));
            else sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Smart memory auto-capture (v4.9.68): clear personal facts are
     * saved with a label even without "মনে রাখো" - "আমার বাইকের
     * নম্বর WB12...", "রহিমের নম্বর 01...", "আমার জন্মদিন ৫ মে",
     * "my address is ...", dated events "কাল ডাক্তার" / "২৫ তারিখে
     * পরীক্ষা" (reminder only on explicit "মনে করিয়ে দিও").
     * Questions and random chat are NOT saved. Passwords, OTP and
     * bank details are NEVER auto-saved. A new value for an existing
     * label replaces the old one and says so. Confirmation only
     * after commit + read-back (saveMemory).
     */
    /** Date word + event word: route to smart capture (which sets
     * the auto-reminder) before the plain memory-note handler. */
    private static boolean looksLikeDateEvent(String text) {
        if (text == null) return false;
        String c = bnDigitsToEn(cleanMemoryText(text));
        boolean date = c.contains("কাল") || c.contains("পরশু")
                || c.contains("আজ") || c.contains("tomorrow")
                || c.contains("today") || c.contains("कल") || c.contains("आज")
                || c.matches(".*\\d{1,2}\\s*(তারিখে|তারিখ).*");
        if (!date) return false;
        String[] ev = {"ডাক্তার", "পরীক্ষা", "যাবো", "যেতে", "আসবে", "মিটিং",
                "বিয়ে", "জন্মদিন", "কাজ", "স্কুল", "অফিস", "doctor",
                "exam", "meeting", "যাওয়া", "দেখা", "মনে করিয়ে",
                "wedding", "birthday", "office", "school", "জুম্মা",
                "শুক্রবার", "ওষুধ", "ট্রেন", "বাস", "ফ্লাইট"};
        for (String w : ev) if (c.contains(w)) return true;
        // Date + clock time + মনে রাখো is a dated event even when
        // the event word is one we do not know.
        return c.contains("মনে রাখ") && c.matches(
                ".*\\d{1,2}\\s*(টায়|টাতে|টা|am|pm|বাজে).*");
    }

    private static boolean smartMemoryCapture(Context ctx, String text,
                                              int lang, Reply reply) {
        if (text == null) return false;
        String clean = bnDigitsToEn(cleanMemoryText(text));
        if (clean.isEmpty() || clean.length() > 160) return false;
        // Arif's decision (2026-12-16): password/banking info he
        // tells the app DOES save in memory like any other fact.
        // Protection is masking on the Memories page + masked in
        // the general list; specific recall still answers him.
        // Questions are recall, not facts.
        String[] qwords = {"কি ", "কী ", "কত", "কবে", "কোথায়", "কেন",
                "what", "when", "where", "how", "क्या", "कब", "कितना"};
        boolean isQuestion = text.contains("?");
        for (String w : qwords) if (clean.contains(w)) isQuestion = true;
        int style = detectStyle(text, lang);

        boolean remind = clean.contains("মনে করিয়ে")
                || clean.contains("জানিয়ে দিও") || clean.contains("remind me");
        String work = clean.replace("মনে করিয়ে দিও", " ")
                .replace("মনে করিয়ে দেবে", " ")
                .replace("মনে করিয়ে দাও", " ")
                .replace("জানিয়ে দিও", " ")
                .replace("মনে রেখে দাও", " ").replace("মনে রাখো", " ")
                .replace("মনে রেখো", " ").replace("মনে রাখ", " ")
                .replace("याद रखो", " ").replace("याद रखना", " ")
                .replaceAll("(?i)\\b(please remember|remember that|remember)\\b", " ")
                .replaceAll(" +", " ").trim();

        // Dated event: কাল/আগামীকাল/পরশু/আজ ... or N তারিখে ...
        java.util.Calendar cal = java.util.Calendar.getInstance();
        String dateLabel = null;
        String event = null;
        String[][] rel = {{"আগামীকাল", "1"}, {"কালকে", "1"}, {"কাল", "1"},
                {"পরশু", "2"}, {"আজকে", "0"}, {"আজ", "0"},
                {"tomorrow", "1"}, {"today", "0"}, {"कल", "1"}, {"आज", "0"}};
        for (String[] r : rel) {
            if (work.startsWith(r[0] + " ") || work.contains(" " + r[0] + " ")) {
                // Standalone day word only: "সকাল" contains "কাল"
                // and must not be mangled / read as tomorrow.
                String rest = work.replaceAll("(?<!\\S)"
                        + java.util.regex.Pattern.quote(r[0])
                        + "(?!\\S)", " ").replaceAll(" +", " ").trim();
                String[] eventWords = {"ডাক্তার", "পরীক্ষা", "যাবো", "যেতে", "আসবে",
                        "মিটিং", "বিয়ে", "জন্মদিন", "কাজ", "স্কুল", "অফিস",
                        "doctor", "exam", "meeting", "যাওয়া", "দেখা"};
                boolean hasEvent = remind;
                for (String ew : eventWords) if (rest.contains(ew)) hasEvent = true;
                if (rest.length() >= 3 && !isQuestion && hasEvent) {
                    cal.add(java.util.Calendar.DAY_OF_MONTH,
                            Integer.parseInt(r[1]));
                    event = rest;
                    break;
                }
            }
        }
        if (event == null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{1,2})\\s*(তারিখে|তারিখ|date)").matcher(work);
            if (m.find() && !isQuestion) {
                int day = Integer.parseInt(m.group(1));
                if (day >= 1 && day <= 31) {
                    if (day < cal.get(java.util.Calendar.DAY_OF_MONTH)) {
                        cal.add(java.util.Calendar.MONTH, 1);
                    }
                    cal.set(java.util.Calendar.DAY_OF_MONTH, day);
                    event = work.replace(m.group(0), " ")
                            .replaceAll(" +", " ").trim();
                    if (event.length() < 3) event = null;
                }
            }
        }
        if (event != null) {
            // Spoken time (v4.9.75): "সকাল 10টায়" / "বিকেল 5টা" /
            // "रात 8 बजे" / "10 am" - the reminder fires AT that time.
            int evHour = 9, evMin = 0;
            boolean hasTime = false;
            java.util.regex.Matcher tm = java.util.regex.Pattern.compile(
                    "(সকাল|বিকেল|বিকাল|সন্ধ্যা|রাত|দুপুর|ভোর|sokal|bikel|sondha|rat|dupur|सुबह|शाम|रात|दोपहर)?"
                    + "\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(টায়|টাতে|টা|am|pm|বাজে|baje|बजे)")
                    .matcher(event);
            if (tm.find()) {
                int h = Integer.parseInt(tm.group(2));
                int mi = tm.group(3) != null ? Integer.parseInt(tm.group(3)) : 0;
                String period = tm.group(1) != null ? tm.group(1) : "";
                String suffix = tm.group(4) != null ? tm.group(4) : "";
                if (h >= 1 && h <= 23 && mi <= 59) {
                    h = ReminderParser.mapPeriodHour(period, suffix, h);
                    evHour = h; evMin = mi; hasTime = true;
                    event = (event.substring(0, tm.start()) + " "
                            + event.substring(tm.end()))
                            .replaceAll(" +", " ").trim();
                    if (event.length() < 3) event = "কাজ";
                }
            }
            // Unique key per event (v4.9.80): date alone meant a
            // second event the same day overwrote the first on the
            // Memories page. Date + time keeps both visible.
            java.util.Calendar keyCal = (java.util.Calendar) cal.clone();
            keyCal.set(java.util.Calendar.HOUR_OF_DAY, evHour);
            keyCal.set(java.util.Calendar.MINUTE, evMin);
            dateLabel = new java.text.SimpleDateFormat("yyyy-MM-dd h:mm a",
                    Locale.ENGLISH).format(keyCal.getTime());
            boolean existed = recallMemory(ctx, dateLabel) != null;
            if (saveMemory(ctx, dateLabel, event)) {
                // ALWAYS set the auto-reminder for a dated event
                // (v4.9.75, Arif: "কাল সকাল 10টায় বিয়ে বাড়ি যেতে হবে
                // মনে রাখো" - then AI off, how will it remind?). The
                // alarm wakes the app at the time even if Live Talk /
                // the app is closed - same mechanism as plans.
                java.util.Calendar when = (java.util.Calendar) cal.clone();
                when.set(java.util.Calendar.HOUR_OF_DAY, evHour);
                when.set(java.util.Calendar.MINUTE, evMin);
                when.set(java.util.Calendar.SECOND, 0);
                if (when.getTimeInMillis() <= System.currentTimeMillis()) {
                    when.setTimeInMillis(System.currentTimeMillis() + 3600000L);
                }
                scheduleReminder(ctx, when.getTimeInMillis(), event);
                String whenStr = fmtWhenClear(style, when.getTimeInMillis());
                String msg = locStyle(style,
                        "Remembered: " + whenStr + " - " + event
                                + ". I will remind you myself at that time, even if Live Talk or the app is off.",
                        "মনে রাখলাম: " + whenStr + " — " + event
                                + "। সময় হলে আমি নিজে মনে করিয়ে দেবো, AI বা Live Talk বন্ধ থাকলেও।",
                        "याद रख लिया: " + whenStr + " — " + event
                                + "। समय होने पर मैं खुद याद दिला दूँगा, AI या Live Talk बंद हो तब भी।",
                        "Mone rakhlam: " + whenStr + " — " + event
                                + ". Somoy hole ami nije mone koriye debo, AI ba Live Talk bondho thakleo.",
                        "Yaad rakh liya: " + whenStr + " — " + event
                                + ". Samay hone par main khud yaad dila dunga, AI ya Live Talk band ho tab bhi.");
                reply.say(msg);
                return true;
            }
            return false;
        }
        if (isQuestion) return false;

        // Labelled personal fact, local patterns. v4.9.84: নাম/ফোন
        // were missing, so "আমার নাম আরিফা" / "আমার ফোন Vivo" never
        // saved at all - Live only acknowledged from session context
        // and after app off/on the name was gone (Arif's report).
        // Longer labels first so ফোন নম্বর wins over ফোন/নম্বর.
        String[] labelWords = {"পাসওয়ার্ড", "অ্যাকাউন্ট নম্বর", "কার্ড নম্বর",
                "ফোন নম্বর", "মোবাইল নম্বর", "নম্বর", "জন্মদিন", "ঠিকানা",
                "বয়স", "ইমেল", "পিন", "গ্রাম", "শহর", "পছন্দ", "নাম",
                "ফোন", "মোবাইল", "password", "account number",
                "card number", "phone number", "mobile number", "number",
                "birthday", "address", "pin", "age", "email", "name",
                "phone", "mobile", "नंबर", "जन्मदिन", "पता", "उम्र",
                "नाम", "फोन", "मोबाइल"};
        String label = null, value = null;
        // আমার/নতুন ... <label> (হলো/is/=) <value>; রহিমের <label> <value>
        for (String lw : labelWords) {
            int at = work.indexOf(lw);
            if (at < 0) continue;
            String before = work.substring(0, at).trim();
            String after = work.substring(at + lw.length()).trim();
            // "আমার নাম কিন্তু আরিফা" / "আমার ফোনটা Vivo" - strip the
            // filler between label and value.
            for (int i = 0; i < 3; i++) {
                String stripped = after.replaceFirst(
                        "^(কিন্তু|হলো|হচ্ছে|টা|টি|is|=|:|है)\\s*", "").trim();
                if (stripped.equals(after)) break;
                after = stripped;
            }
            boolean possessive = before.contains("আমার") || before.contains("এর")
                    || before.endsWith("ের") || before.endsWith("ার")
                    || before.contains("ের ") || before.contains("ার ")
                    || before.contains("my") || before.contains("मेरा")
                    || before.contains("मेरी") || before.contains("নতুন");
            // Name/phone values are short; a long tail is a sentence
            // about the thing ("আমার ফোন হারিয়ে গেছে"), not a fact.
            boolean shortLabel = lw.equals("নাম") || lw.equals("ফোন")
                    || lw.equals("মোবাইল") || lw.equals("name")
                    || lw.equals("phone") || lw.equals("mobile")
                    || lw.equals("नाम") || lw.equals("फोन")
                    || lw.equals("मोबाइल");
            boolean badValue = after.contains("হারিয়ে") || after.contains("নষ্ট")
                    || after.contains("ভেঙে") || after.contains("চলছে না")
                    || after.contains("বন্ধ") || after.contains("বলো")
                    || after.contains("কী") || after.contains("কোথায়");
            if (possessive && after.length() >= 2 && !badValue
                    && (!shortLabel || after.split(" ").length <= 4)) {
                String owner = before.replace("আমার", " ").replace("নতুন", " ")
                        .replace("my", " ").replaceAll(" +", " ").trim();
                label = (owner.isEmpty() ? lw : owner + " " + lw).trim();
                value = after;
                break;
            }
        }
        // আমি X পছন্দ করি -> পছন্দ: X
        if (label == null && work.contains("পছন্দ করি")) {
            String v = work.replace("আমি", " ").replace("পছন্দ করি", " ")
                    .replaceAll(" +", " ").trim();
            if (v.length() >= 2) { label = "পছন্দ"; value = v; }
        }
        if (label != null && value != null) {
            label = stripMemoryKey(label);
            boolean existed = recallMemory(ctx, label) != null;
            if (saveMemory(ctx, label, value)) {
                diagMemory(ctx, "saved ✓ " + label + ": " + value
                        + " (commit+read-back, survives off/on)");
                // Natural read-back for his own name/phone (v4.9.84):
                // "মনে রেখে দিলাম: তোমার নাম আরিফা।"
                if ((label.equals("নাম") || label.equals("ফোন")
                        || label.equals("মোবাইল")) && style == 1) {
                    reply.say("মনে রেখে দিলাম: তোমার " + label + " " + value
                            + "। অ্যাপ বন্ধ করে আবার চালু করলেও মনে থাকবে।");
                    return true;
                }
                reply.say(locStyle(style,
                        (existed ? "Updated: " : "Remembered: ") + label + " " + value + ".",
                        (existed ? "আগেরটা বদলে নতুনটা মনে রাখলাম: " : "মনে রাখলাম: ")
                                + label + " " + value + "।",
                        (existed ? "पुराना बदलकर नया याद रख लिया: " : "याद रख लिया: ")
                                + label + " " + value + "।",
                        (existed ? "Ager ta bodle notun ta mone rakhlam: " : "Mone rakhlam: ")
                                + label + " " + value + ".",
                        (existed ? "Purana badalkar naya yaad rakh liya: " : "Yaad rakh liya: ")
                                + label + " " + value + "."));
                return true;
            }
            return false;
        }

        // AI extraction for fact-like statements local patterns miss:
        // possessive + a number/date, short, not a question.
        boolean factLike = (work.contains("আমার") || work.contains("আমি")
                || work.contains("এর ") || work.contains("my "))
                && work.matches(".*\\d.*");
        if (factLike && isOnline(ctx)) {
            final Context appCtx = ctx.getApplicationContext();
            final String said = text;
            final int st = style;
            new Thread(() -> {
                String ans = cleanAiText(aiAnswerTimed(appCtx,
                        "The user said: \"" + said + "\"\nIf this states a clear "
                        + "personal fact worth remembering (a number, date, name, "
                        + "address or preference about the user or their people/things), "
                        + "reply EXACTLY one line: label: value - short label in "
                        + stylePromptName(st) + ", value copied exactly. "
                        + "Extract what he states, including password/banking "
                        + "info he himself tells. "
                        + "If it is not such a fact, reply exactly: NONE.", 20));
                String first = ans == null ? "" : ans.split("\n")[0].trim();
                int colon = first.indexOf(':');
                if (first.equalsIgnoreCase("NONE") || colon <= 0) {
                    deliverAnswer(appCtx, locStyle(st, "Okay.", "ঠিক আছে।",
                            "ठीक है।", "Thik ache.", "Thik hai."));
                    return;
                }
                String l = first.substring(0, colon).trim();
                String v = first.substring(colon + 1).trim();
                if (l.isEmpty() || v.isEmpty() || l.length() > 60 || v.length() > 200) {
                    deliverAnswer(appCtx, locStyle(st, "Okay.", "ঠিক আছে।",
                            "ठीक है।", "Thik ache.", "Thik hai."));
                    return;
                }
                boolean existed = recallMemory(appCtx, l) != null;
                if (saveMemory(appCtx, l, v)) {
                    deliverAnswer(appCtx, locStyle(st,
                            (existed ? "Updated: " : "Remembered: ") + l + " " + v + ".",
                            (existed ? "আগেরটা বদলে নতুনটা মনে রাখলাম: " : "মনে রাখলাম: ") + l + " " + v + "।",
                            (existed ? "पुराना बदलकर नया याद रख लिया: " : "याद रख लिया: ") + l + " " + v + "।",
                            (existed ? "Ager ta bodle notun ta mone rakhlam: " : "Mone rakhlam: ") + l + " " + v + ".",
                            (existed ? "Purana badalkar naya yaad rakh liya: " : "Yaad rakh liya: ") + l + " " + v + "."));
                }
            }).start();
            return true;
        }
        return false;
    }

    private static String recallMemory(Context ctx, String key) {
        String all = readMemories(ctx);
        if (all.isEmpty()) return null;
        for (String pair : all.split("\u001f")) {
            String[] kv = pair.split("\u001e", 2);
            if (kv.length == 2 && kv[0].equalsIgnoreCase(key)) return kv[1];
        }
        return null;
    }

    private static boolean forgetMemory(Context ctx, String key) {
        String all = readMemories(ctx);
        if (all.isEmpty()) return false;
        StringBuilder sb = new StringBuilder();
        boolean removed = false;
        for (String pair : all.split("\u001f")) {
            String[] kv = pair.split("\u001e", 2);
            if (kv.length == 2 && kv[0].equalsIgnoreCase(key)) { removed = true; continue; }
            sb.append(pair).append("\u001f");
        }
        if (removed) ctx.getSharedPreferences("memories", Context.MODE_PRIVATE).edit().putString("all", sb.toString()).commit();
        return removed;
    }

    private static List<String> listMemoryKeys(Context ctx) {
        List<String> keys = new ArrayList<>();
        String all = readMemories(ctx);
        if (!all.isEmpty()) {
            for (String pair : all.split("\u001f")) {
                String[] kv = pair.split("\u001e", 2);
                if (kv.length == 2) keys.add(kv[0]);
            }
        }
        return keys;
    }

    // ---------- memory page (v4.9.43) ----------

    /** All saved facts as [key, value] pairs, for the Memory page. */
    public static List<String[]> listMemories(Context ctx) {
        pruneExpiredMemories(ctx);
        List<String[]> out = new ArrayList<>();
        String all = readMemories(ctx);
        if (!all.isEmpty()) {
            for (String pair : all.split("\u001f")) {
                String[] kv = pair.split("\u001e", 2);
                if (kv.length == 2) out.add(new String[]{kv[0], kv[1]});
            }
        }
        return out;
    }

    /** Save one fact from the Memory page. */
    public static boolean addMemory(Context ctx, String key, String value) {
        return saveMemory(ctx, key, value);
    }

    /** Delete one fact from the Memory page. */
    public static boolean deleteMemory(Context ctx, String key) {
        return forgetMemory(ctx, key);
    }

    /** Delete every fact from the Memory page. */
    public static void clearMemories(Context ctx) {
        ctx.getSharedPreferences("memories", Context.MODE_PRIVATE).edit().putString("all", "").commit();
    }

    /** Drop "my " / "আমার " from the start of a memory key. */
    private static String stripMemoryKey(String key) {
        String k = key.trim();
        for (String pfx : new String[]{"my ", "আমার ", "मेरा ", "मेरी ", "मेरे "}) {
            if (k.startsWith(pfx)) { k = k.substring(pfx.length()).trim(); break; }
        }
        return k;
    }

    private static void scheduleReminder(Context ctx, long when, String what) {
        scheduleReminder(ctx, when, what, "reminder");
    }

    static void scheduleReminder(Context ctx, long when, String what, String kind) {
        scheduleReminderStatus(ctx, when, what, kind, "");
    }

    /**
     * Schedule one reminder/alarm and REPORT whether it really
     * scheduled (v4.9.80: failures used to be swallowed and the
     * confirmation spoken anyway). Returns 2 = exact (alarm-clock),
     * 1 = inexact fallback, 0 = failed.
     * setAlarmClock is used for every kind: exact, needs no
     * SCHEDULE_EXACT_ALARM grant (denied by default on Android 14+,
     * which silently made plain reminders late or lost), and it
     * does NOT open the Clock app.
     */
    static int scheduleReminderStatus(Context ctx, long when, String what,
                                      String kind, String repeat) {
        BrainAdvance.noteReminder(ctx, when, what, repeat, kind);
        try {
            Intent i = new Intent(ctx, ReminderReceiver.class);
            i.putExtra("text", what);
            i.putExtra("kind", kind);
            i.putExtra("repeat", repeat == null ? "" : repeat);
            i.putExtra("when", when);
            int id = (what + when + kind).hashCode();
            PendingIntent pi = PendingIntent.getBroadcast(ctx, id, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return 0;
            Intent show = new Intent(ctx, MainActivity.class);
            PendingIntent showPi = PendingIntent.getActivity(ctx, 0, show,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            try {
                am.setAlarmClock(
                        new AlarmManager.AlarmClockInfo(when, showPi), pi);
                return 2;
            } catch (Exception e) {
                if (android.os.Build.VERSION.SDK_INT < 31
                        || am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, when, pi);
                    return 2;
                }
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
                return 1;
            }
        } catch (Exception e) {
            return 0;
        }
    }

    /** A reminder that fires every day / every week at the same time.
     *  One exact alarm at a time; ReminderReceiver re-arms the next
     *  occurrence when it fires (setInexactRepeating drifted). */
    private static void scheduleDailyReminder(Context ctx, long firstWhen, String what) {
        scheduleReminderStatus(ctx, firstWhen, what, "reminder", "daily");
    }

    // ---------- reminder / alarm handler (v4.9.80) ----------

    /** Visible diagnostic: Chat line + Tools page line, so a
     *  failure is never silent again. */
    /** Visible memory diagnostic in Chat (v4.9.84), so a fact save
     * or recall is provable, never a silent verbal claim. */
    static void diagMemory(Context ctx, String msg) {
        JarvisService.logLine(ctx, "BLACK MASK", "🧠 Memory check: " + msg);
    }

    static void diagReminder(Context ctx, String msg) {
        String stamp = new SimpleDateFormat("HH:mm", Locale.ENGLISH)
                .format(new Date());
        ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                .putString("diag_last_reminder", stamp + " " + msg).apply();
        JarvisService.logLine(ctx, "BLACK MASK", "⏰ Reminder check: " + msg);
    }

    /** Clear spoken time (v4.9.85, Arif: "AM PM-এ গণ্ডগোল হচ্ছে"):
     *  NEVER AM/PM - always আজ/কাল + সকাল/দুপুর/বিকেল/সন্ধ্যা/রাত/ভোর
     *  + hour in his language/script. style: 0 en, 1 bn, 2 hi,
     *  3 Banglish, 4 Hinglish. */
    public static String fmtWhenClear(int style, long when) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(when);
        Calendar today = Calendar.getInstance();
        long dayDiff = (dayStart(c) - dayStart(today)) / 86400000L;
        int h = c.get(Calendar.HOUR_OF_DAY);
        int min = c.get(Calendar.MINUTE);
        int h12 = h % 12 == 0 ? 12 : h % 12;
        String[][] period = {
            // en, bn, hi, banglish, hinglish by hour band
            {"night", "রাত", "रात", "rat", "raat"},          // 0-2
            {"early morning", "ভোর", "भोर", "bhor", "bhor"}, // 3-4
            {"morning", "সকাল", "सुबह", "sokal", "subah"},   // 5-11
            {"afternoon", "দুপুর", "दोपहर", "dupur", "dopahar"}, // 12-15
            {"afternoon", "বিকেল", "शाम", "bikel", "shaam"}, // 16-17
            {"evening", "সন্ধ্যা", "शाम", "sondha", "shaam"}, // 18-20
            {"night", "রাত", "रात", "rat", "raat"},          // 21-23
        };
        int band = h <= 2 ? 0 : h <= 4 ? 1 : h <= 11 ? 2 : h <= 15 ? 3
                : h <= 17 ? 4 : h <= 20 ? 5 : 6;
        String per = period[band][style];
        String[][] dayWord = {
            {"today", "আজ", "आज", "aj", "aaj"},
            {"tomorrow", "কাল", "कल", "kal", "kal"},
            {"day after tomorrow", "পরশু", "परसों", "porshu", "parson"},
        };
        String day;
        if (dayDiff >= 0 && dayDiff <= 2) {
            day = dayWord[(int) dayDiff][style];
        } else {
            String[][] wd = {
                {"Sunday", "রবিবার", "रविवार", "robibar", "ravivar"},
                {"Monday", "সোমবার", "सोमवार", "sombar", "somvar"},
                {"Tuesday", "মঙ্গলবার", "मंगलवार", "mongolbar", "mangalvar"},
                {"Wednesday", "বুধবার", "बुधवार", "budhbar", "budhvar"},
                {"Thursday", "বৃহস্পতিবার", "गुरुवार", "brihospotibar", "guruvar"},
                {"Friday", "শুক্রবার", "शुक्रवार", "shukrobar", "shukravar"},
                {"Saturday", "শনিবার", "शनिवार", "shonibar", "shanivar"},
            };
            int dom = c.get(Calendar.DAY_OF_MONTH);
            day = wd[c.get(Calendar.DAY_OF_WEEK) - 1][style] + " "
                    + digits(style, dom)
                    + locStyle(style, "", " তারিখ", " तारीख",
                            " tarikh", " tarikh");
        }
        String time;
        switch (style) {
            case 1:
                time = digits(1, h12) + "টা"
                        + (min > 0 ? " " + digits(1, min) + " মিনিট" : "");
                break;
            case 2:
                time = digits(2, h12) + " बजे"
                        + (min > 0 ? " " + digits(2, min) + " मिनट" : "");
                break;
            case 3:
                time = h12 + "ta" + (min > 0 ? " " + min + " minute" : "");
                break;
            case 4:
                time = h12 + " baje"
                        + (min > 0 ? " " + min + " minute" : "");
                break;
            default:
                time = h12 + (min > 0
                        ? ":" + String.format(Locale.ENGLISH, "%02d", min)
                        : " o'clock");
                break;
        }
        return day + " " + per + " " + time;
    }

    private static long dayStart(Calendar c) {
        Calendar d = (Calendar) c.clone();
        d.set(Calendar.HOUR_OF_DAY, 0);
        d.set(Calendar.MINUTE, 0);
        d.set(Calendar.SECOND, 0);
        d.set(Calendar.MILLISECOND, 0);
        return d.getTimeInMillis();
    }

    /** Bengali (style 1) / Devanagari (style 2) digits. */
    private static String digits(int style, int n) {
        String s = String.valueOf(n);
        if (style != 1 && style != 2) return s;
        char zero = style == 1 ? '\u09E6' : '\u0966';
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toCharArray()) {
            sb.append(ch >= '0' && ch <= '9'
                    ? (char) (zero + ch - '0') : ch);
        }
        return sb.toString();
    }

    private static String fmtWhen(long when) {
        // Diagnostics default to clear Bengali (Arif reads the
        // Tools/Chat lines); never AM/PM (v4.9.85).
        return fmtWhenClear(1, when);
    }


    // ---------- reminder confirmation readback (v4.9.83) ----------
    // Arif: "মনে করানোটা ভুলভাল শুনছে এবং ভুল দিচ্ছে, মেমোরিতে সেট
    // করে" - a misheard time/event was saved straight into memory.
    // Now a SPOKEN reminder/alarm/date-event is read back first
    // ("আমি শুনলাম: ... ঠিক আছে?"); হ্যাঁ saves, না asks again once,
    // a correction utterance replaces the wrong part, and no answer
    // in 15s saves as heard with the diagnostic noting unconfirmed.

    private static SharedPreferences ctxPrefs(Context ctx) {
        return ctx.getSharedPreferences("context", Context.MODE_PRIVATE);
    }

    private static void clearPendingReminder(Context ctx) {
        ctxPrefs(ctx).edit().remove("pr_when").remove("pr_event_when")
                .remove("pr_event").remove("pr_kind").remove("pr_repeat")
                .remove("pr_advance").remove("pr_style").remove("pr_ts")
                .remove("pr_stage").remove("pr_alarm").apply();
    }

    private static String cleanEventText(String e) {
        if (e == null) return "";
        String out = " " + e.trim() + " ";
        for (String w : new String[]{"মনে করিয়ে দিও", "মনে করিয়ে",
                "মনে রাখো", "মনে রেখো", "আচ্ছা", "একটু", "প্লিজ",
                "please", "তো", "আমাকে", "আমায়"}) {
            out = out.replace(" " + w + " ", " ");
        }
        out = out.replaceAll(" +", " ").trim();
        // Collapse a doubled word from recognizer stutter.
        out = out.replaceAll("(\\S+) \\1( |$)", "$1$2").trim();
        return out;
    }

    private static String readbackLine(int style, long eventWhen,
            String event, boolean alarm, String repeat, int advanceMin,
            boolean rolled) {
        String whenStr = fmtWhenClear(style, eventWhen);
        String rep = "daily".equals(repeat) ? ", প্রতিদিন"
                : "weekly".equals(repeat) ? ", প্রতি সপ্তাহে" : "";
        String repHi = "daily".equals(repeat) ? ", हर दिन"
                : "weekly".equals(repeat) ? ", हर हफ्ते" : "";
        String repEn = "daily".equals(repeat) ? ", every day"
                : "weekly".equals(repeat) ? ", every week" : "";
        String adv = advanceMin > 0 ? " (" + advanceMin
                + " মিনিট আগে জানাবো)" : "";
        String roll = rolled ? " আজকের সময়টা পেরিয়ে গেছে, তাই কাল।" : "";
        return locStyle(style,
                "I heard: " + whenStr + repEn + " - " + event
                        + ". Is that right? Say yes, or say it again.",
                "আমি শুনলাম: " + whenStr + rep + " — " + event + adv
                        + "।" + roll + " ঠিক আছে? হ্যাঁ বলো, ভুল হলে আবার বলো।",
                "मैंने सुना: " + whenStr + repHi + " — " + event
                        + "। ठीक है? हाँ बोलो, गलत हो तो फिर बोलो।",
                "Ami shunlam: " + whenStr + " — " + event
                        + ". Thik ache? Hya bolo, bhul hole abar bolo.",
                "Maine suna: " + whenStr + " — " + event
                        + ". Thik hai? Haan bolo, galat ho to phir bolo.");
    }

    /** Store the pending reminder and ask the readback question. */
    private static void askReminderConfirm(Context ctx, long when,
            long eventWhen, String event, boolean alarm, String repeat,
            int advanceMin, boolean rolled, int style, Reply reply) {
        final long ts = System.currentTimeMillis();
        ctxPrefs(ctx).edit().putLong("pr_when", when)
                .putLong("pr_event_when", eventWhen)
                .putString("pr_event", event)
                .putString("pr_kind", alarm ? "wake" : "reminder")
                .putString("pr_repeat", repeat)
                .putInt("pr_advance", advanceMin)
                .putInt("pr_style", style)
                .putLong("pr_ts", ts)
                .putString("pr_stage", "confirm")
                .putBoolean("pr_alarm", alarm).apply();
        diagReminder(ctx, "heard, asking confirm: " + fmtWhen(eventWhen)
                + " " + event);
        reply.say(readbackLine(style, eventWhen, event, alarm, repeat,
                advanceMin, rolled));
        // No answer in 15s: save as heard, diagnostic says
        // unconfirmed, so a reminder is never silently lost.
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try { Thread.sleep(15_000L); } catch (Exception e) { return; }
            SharedPreferences p = ctxPrefs(app);
            if (p.getLong("pr_ts", 0) != ts) return;
            if (!"confirm".equals(p.getString("pr_stage", ""))) return;
            commitPendingReminder(app, true, null);
        }).start();
    }

    /** Save the pending reminder (schedule + memory) and report. */
    private static void commitPendingReminder(Context ctx,
            boolean unconfirmed, Reply reply) {
        SharedPreferences p = ctxPrefs(ctx);
        long when = p.getLong("pr_when", 0);
        long eventWhen = p.getLong("pr_event_when", when);
        String event = p.getString("pr_event", "");
        String kind = p.getString("pr_kind", "reminder");
        String repeat = p.getString("pr_repeat", "");
        int advanceMin = p.getInt("pr_advance", 0);
        int style = p.getInt("pr_style", 1);
        boolean alarm = p.getBoolean("pr_alarm", false);
        clearPendingReminder(ctx);
        if (when <= 0 || event.isEmpty()) return;
        if (when <= System.currentTimeMillis()) {
            when = System.currentTimeMillis() + 60_000L;
            if (eventWhen < when) eventWhen = when;
        }
        int st = scheduleReminderStatus(ctx, when, event, kind, repeat);
        boolean memSaved = false;
        if (!alarm) {
            prunePastEventMemories(ctx);
            String key = new SimpleDateFormat("yyyy-MM-dd h:mm a",
                    Locale.ENGLISH).format(new Date(eventWhen));
            memSaved = saveMemory(ctx, key, event);
        }
        diagReminder(ctx, (alarm ? "alarm" : "reminder") + " set ✓ "
                + fmtWhen(when) + " " + event
                + (repeat.isEmpty() ? "" : " (" + repeat + ")")
                + (memSaved ? " + memory ✓" : "")
                + (unconfirmed ? " (unconfirmed - no answer)" : ""));
        String whenClear = fmtWhenClear(style, eventWhen);
        String msg;
        if (st == 0) {
            msg = locStyle(style,
                    "Sorry, I could not set it.",
                    "দুঃখিত, সেট করতে পারলাম না। আবার বলো।",
                    "माफ़ करना, सेट नहीं हो पाया। फिर बोलो।",
                    "Dukkhito, set korte parlam na. Abar bolo.",
                    "Maaf karna, set nahi ho paya. Phir bolo.");
        } else if (alarm) {
            msg = locStyle(style,
                    "Alarm set for " + whenClear
                            + ". It will ring loudly.",
                    "ঠিক আছে, অ্যালার্ম দেওয়া হয়েছে " + whenClear
                            + "। জোরে বাজবে।",
                    "ठीक है, अलार्म सेट हो गया " + whenClear
                            + "। ज़ोर से बजेगा।",
                    "Thik ache, alarm deoya hoyeche " + whenClear
                            + ". Jore bajbe.",
                    "Thik hai, alarm set ho gaya " + whenClear
                            + ". Zor se bajega.");
        } else {
            msg = locStyle(style,
                    "Remembered: " + whenClear + " - " + event
                            + ". I will speak it loudly at that time, even if Live Talk is off.",
                    "মনে রাখলাম: " + whenClear + " — " + event
                            + "। সময় হলে জোর গলায় বলে দেবো, Live Talk বন্ধ থাকলেও।",
                    "याद रख लिया: " + whenClear + " — " + event
                            + "। समय पर ज़ोर से बोल दूँगा, Live Talk बंद हो तब भी।",
                    "Mone rakhlam: " + whenClear + " — " + event
                            + ". Somoy hole jor golay bole debo, Live Talk bondho thakleo.",
                    "Yaad rakh liya: " + whenClear + " — " + event
                            + ". Samay par zor se bol dunga, Live Talk band ho tab bhi.");
        }
        if (reply != null) reply.say(msg);
        else {
            JarvisService.logLine(ctx, "BLACK MASK", msg);
            JarvisService.speakText(ctx, msg);
        }
    }

    private static boolean isYesWord(String clean) {
        return clean.equals("হ্যাঁ") || clean.equals("হ্যা")
                || clean.equals("হাঁ") || clean.startsWith("হ্যাঁ ")
                || clean.contains("ঠিক আছে") || clean.contains("ঠিকই")
                || clean.equals("yes") || clean.equals("ok")
                || clean.equals("okay") || clean.equals("haan")
                || clean.equals("ha") || clean.equals("हाँ")
                || clean.equals("हां") || clean.contains("ठीक है")
                || clean.equals("thik ache") || clean.equals("hya");
    }

    private static boolean isNoWord(String clean) {
        return clean.equals("না") || clean.startsWith("না ")
                || clean.contains("ভুল") || clean.equals("no")
                || clean.equals("nahi") || clean.equals("नहीं")
                || clean.equals("गलत") || clean.equals("bhul")
                || clean.equals("na");
    }

    private static boolean looksUnrelatedCommand(String clean) {
        String[] w = {"আবহাওয়া", "weather", "গান", "song", "কল করো",
                "call ", "খোলো", "open ", "টর্চ", "flashlight",
                "জিমেইল", "gmail", "স্ক্রিন", "screen", "খবর", "news",
                "সময় কত", "কটা বাজে", "what time"};
        for (String x : w) if (clean.contains(x)) return true;
        return false;
    }

    /** Answer to the readback question. True = consumed. */
    private static boolean handlePendingReminder(Context ctx, String text,
            int style, Reply reply) {
        SharedPreferences p = ctxPrefs(ctx);
        long ts = p.getLong("pr_ts", 0);
        if (ts == 0) return false;
        String stage = p.getString("pr_stage", "");
        if (System.currentTimeMillis() - ts > 120_000L) {
            // Stale: confirm stage was already auto-saved by the 15s
            // thread (or the process died - save it now, unconfirmed).
            if ("confirm".equals(stage)) {
                commitPendingReminder(ctx, true, null);
            } else {
                clearPendingReminder(ctx);
                diagReminder(ctx, "pending reminder expired, dropped");
            }
            return false;
        }
        String clean = ReminderParser.plain(text);
        if (clean.isEmpty()) return false;
        int pStyle = p.getInt("pr_style", style);

        if ("event".equals(stage)) {
            // We asked "কী মনে করাবো?" - this utterance is the event,
            // unless it is clearly a different command.
            if (looksUnrelatedCommand(clean) || isNoWord(clean)) {
                clearPendingReminder(ctx);
                diagReminder(ctx, "pending reminder cancelled (no event)");
                return false;
            }
            String event = cleanEventText(ReminderParser.extractEvent(clean));
            if (event.isEmpty()) event = cleanEventText(text.trim());
            if (event.isEmpty()) return false;
            p.edit().putString("pr_event", event)
                    .putString("pr_stage", "confirm")
                    .putLong("pr_ts", System.currentTimeMillis()).apply();
            reply.say(readbackLine(pStyle, p.getLong("pr_event_when", 0),
                    event, p.getBoolean("pr_alarm", false),
                    p.getString("pr_repeat", ""), p.getInt("pr_advance", 0),
                    false));
            return true;
        }

        if (isYesWord(clean)) {
            commitPendingReminder(ctx, false, reply);
            return true;
        }
        if (isNoWord(clean) && clean.length() <= 12) {
            p.edit().putString("pr_stage", "retry")
                    .putLong("pr_ts", System.currentTimeMillis()).apply();
            reply.say(locStyle(pStyle,
                    "Okay, say it again slowly - time and what to remind.",
                    "ঠিক আছে, আবার ধীরে বলো — কখন, আর কী মনে করাবো।",
                    "ठीक है, फिर धीरे बोलो — कब, और क्या याद दिलाऊँ।",
                    "Thik ache, abar dhire bolo — kokhon, ar ki mone korabo.",
                    "Thik hai, phir dhire bolo — kab, aur kya yaad dilaun."));
            return true;
        }
        if (looksUnrelatedCommand(clean)) {
            // A different command: save as heard first (never lose
            // it), then let the new command run.
            commitPendingReminder(ctx, true, null);
            return false;
        }
        // Correction utterance: a fresh reminder parse replaces the
        // whole thing; otherwise it is the corrected event words,
        // keeping the time already understood.
        ReminderParser.Result r2 = ReminderParser.parse(text,
                System.currentTimeMillis());
        if (r2.attempt && r2.when > 0 && !r2.listAsk && !r2.cancelAsk
                && !r2.editAsk) {
            String ev = cleanEventText(r2.event);
            if (ev.isEmpty()) ev = p.getString("pr_event", "");
            askReminderConfirm(ctx, r2.when,
                    r2.eventWhen > 0 ? r2.eventWhen : r2.when, ev,
                    r2.alarm, r2.daily ? "daily" : r2.weekly ? "weekly" : "",
                    r2.advanceMin, r2.rolled, style, reply);
            return true;
        }
        String ev = cleanEventText(ReminderParser.extractEvent(clean));
        if (ev.isEmpty()) ev = cleanEventText(text.trim());
        if (!ev.isEmpty() && ev.length() <= 80) {
            p.edit().putString("pr_event", ev)
                    .putString("pr_stage", "confirm")
                    .putLong("pr_ts", System.currentTimeMillis()).apply();
            reply.say(readbackLine(pStyle, p.getLong("pr_event_when", 0),
                    ev, p.getBoolean("pr_alarm", false),
                    p.getString("pr_repeat", ""), p.getInt("pr_advance", 0),
                    false));
            return true;
        }
        return false;
    }

    /** "মেমোরির বিয়ে বাড়িরটা ভুল, ঠিকটা হলো মামার বাড়ি" - fix a
     *  wrong saved entry (memory + recorded reminder) by meaning. */
    private static boolean handleMemoryCorrection(Context ctx, String text,
            int style, Reply reply) {
        String clean = ReminderParser.plain(text);
        boolean wrong = clean.contains("ভুল") || clean.contains("गलत")
                || clean.contains("bhul") || clean.contains("galat");
        if (!wrong) return false;
        String[] markers = {"ঠিকটা হলো", "ঠিকটা হচ্ছে", "সঠিকটা হলো",
                "ঠিক হবে", "হবে", "হলো", "thikta holo", "sahi hai",
                "सही है", "correct is"};
        String fixed = null;
        for (String m : markers) {
            int at = clean.indexOf(m);
            if (at >= 0 && at + m.length() < clean.length()) {
                fixed = clean.substring(at + m.length()).trim();
                break;
            }
        }
        if (fixed == null || fixed.length() < 2) return false;
        fixed = cleanEventText(fixed);
        // Target words = utterance minus correction filler.
        String tgt = clean;
        for (String w : new String[]{"মেমোরির", "মেমোরিতে", "মেমোরি",
                "memory", "ভুল", "ঠিকটা হলো", "ঠিকটা হচ্ছে", "সঠিকটা হলো",
                "ঠিক হবে", "হবে", "হলো", "আমার", "ওটা", "এটা"}) {
            tgt = tgt.replace(w, " ");
        }
        tgt = tgt.replace(fixed, " ").replaceAll(" +", " ").trim()
                .replaceAll("(িরটা|েরটা|এরটা|টার|টা|ের|এর)$", "").trim();
        // Best dated-memory match by target words.
        String bestKey = null, bestVal = null;
        int bestScore = 0;
        for (String[] kv : listMemories(ctx)) {
            if (!kv[0].matches("\\d{4}-\\d{2}-\\d{2}.*")) continue;
            int score = 0;
            for (String w : tgt.split(" ")) {
                if (w.length() >= 2 && kv[1].contains(w)) score++;
            }
            if (score > bestScore) {
                bestScore = score; bestKey = kv[0]; bestVal = kv[1];
            }
        }
        if (bestKey == null) {
            reply.say(locStyle(style,
                    "I could not find that memory to fix. Say 'my alarms' to hear the list.",
                    "ওই মেমোরিটা খুঁজে পেলাম না। তালিকা শুনতে বলো: আমার অ্যালার্মগুলো বলো।",
                    "वह मेमोरी नहीं मिली। सूची सुनने के लिए बोलो: मेरे अलार्म बताओ।",
                    "Oi memory ta khuje pelam na. Talika shunte bolo: amar alarmgulo bolo.",
                    "Woh memory nahi mili. Suchi sunne ke liye bolo: mere alarm batao."));
            return true;
        }
        saveMemory(ctx, bestKey, fixed);
        // Fix the recorded reminder too, so the spoken words match.
        try {
            SharedPreferences p = ctx.getSharedPreferences("plans",
                    Context.MODE_PRIVATE);
            org.json.JSONArray arr = new org.json.JSONArray(
                    p.getString("reminders", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject rec = arr.optJSONObject(i);
                if (rec != null && bestVal.equals(rec.optString("what"))) {
                    long w = rec.optLong("when");
                    String kind = rec.optString("kind", "reminder");
                    String repeat = rec.optString("repeat", "");
                    rec.put("what", fixed);
                    if (w > System.currentTimeMillis()) {
                        scheduleReminderStatus(ctx, w, fixed, kind, repeat);
                    }
                }
            }
            p.edit().putString("reminders", arr.toString()).commit();
        } catch (Exception ignored) {}
        diagReminder(ctx, "memory corrected ✓ " + bestVal + " -> " + fixed);
        reply.say(locStyle(style,
                "Fixed: " + bestVal + " is now " + fixed + ".",
                "ঠিক করে দিলাম: " + bestVal + " এখন " + fixed + "।",
                "ठीक कर दिया: " + bestVal + " अब " + fixed + "।",
                "Thik kore dilam: " + bestVal + " ekhon " + fixed + ".",
                "Thik kar diya: " + bestVal + " ab " + fixed + "."));
        return true;
    }

    /**
     * "২ মিনিট পর মনে করিয়ে দিও" / "কাল সকাল ১০টায় বিয়ে বাড়ি মনে
     * করিয়ে দিও" / "প্রতিদিন সকাল ৬টায় জাগিয়ে দিও" / "এলার্ম দাও" /
     * list / cancel / edit by meaning / snooze. Returns true when
     * handled. Confirmation only after verified schedule + save.
     */
    private static boolean handleReminderAlarm(Context ctx, String text,
                                               int lang, Reply reply) {
        if (text == null) return false;
        int style = detectStyle(text, lang);
        String clean = ReminderParser.plain(text);

        // Answer to the confirmation readback (v4.9.83) - হ্যাঁ / না /
        // correction - before anything else can swallow it.
        if (handlePendingReminder(ctx, text, style, reply)) return true;
        // Fix a wrong saved entry by meaning (v4.9.83).
        if (handleMemoryCorrection(ctx, text, style, reply)) return true;

        // Snooze: "আরো ৫ মিনিট" while the siren rings or just after
        // a reminder fired. Stop the siren, re-arm a few minutes out.
        boolean snoozeWord = clean.contains("আরো") || clean.contains("আরও")
                || clean.contains("snooze") || clean.contains("aro ")
                || clean.contains("aur ");
        if (snoozeWord && (DangerAlarm.isPlaying()
                || ReminderAlert.isSpeaking()
                || System.currentTimeMillis() - ctx.getSharedPreferences(
                        "context", Context.MODE_PRIVATE)
                        .getLong("reminder_fired_at", 0) < 10 * 60_000L)) {
            int mins = 5;
            java.util.regex.Matcher mm = java.util.regex.Pattern.compile(
                    "(\\d+)\\s*(মিনিট|minute|min|मिनट)").matcher(
                    ReminderParser.digitsFromWords(clean));
            if (mm.find()) mins = Math.max(1, Math.min(60,
                    Integer.parseInt(mm.group(1))));
            DangerAlarm.stop();
            ReminderAlert.stop();
            String lastWhat = ctx.getSharedPreferences("context",
                    Context.MODE_PRIVATE).getString("reminder_fired_what", "");
            String lastKind = ctx.getSharedPreferences("context",
                    Context.MODE_PRIVATE).getString("reminder_fired_kind",
                    "reminder");
            if (lastWhat.isEmpty()) lastWhat = "অ্যালার্ম";
            long when = System.currentTimeMillis() + mins * 60_000L;
            int st = scheduleReminderStatus(ctx, when, lastWhat,
                    lastKind, "");
            diagReminder(ctx, st > 0 ? "snoozed " + mins + " min: "
                    + lastWhat : "snooze FAILED: " + lastWhat);
            reply.say(st > 0
                    ? locStyle(style,
                            "Okay, again in " + mins + " minutes.",
                            "ঠিক আছে, আরো " + mins + " মিনিট পর আবার মনে করিয়ে দেবো।",
                            "ठीक है, और " + mins + " मिनट बाद फिर याद दिला दूँगा।",
                            "Thik ache, aro " + mins + " minute por abar mone koriye debo.",
                            "Thik hai, aur " + mins + " minute baad phir yaad dila dunga.")
                    : locStyle(style, "Snooze failed, sorry.",
                            "দুঃখিত, আবার সেট করতে পারলাম না।",
                            "माफ़ करना, फिर से सेट नहीं हो पाया।",
                            "Dukkhito, abar set korte parlam na.",
                            "Maaf karna, phir se set nahi ho paya."));
            return true;
        }

        // Test-fire (v4.9.81): "এখনই মনে করানোর টেস্ট করো" fires a
        // sample reminder in 10 seconds through the identical loud
        // path, so Arif can prove it with Live Talk off.
        String low = clean.toLowerCase(Locale.ENGLISH);
        boolean testWord = clean.contains("টেস্ট") || low.contains("test")
                || clean.contains("টেষ্ট");
        boolean reminderWord = clean.contains("মনে করানো")
                || clean.contains("মনে করিয়ে") || low.contains("reminder")
                || clean.contains("याद दिला");
        if (testWord && reminderWord) {
            String sample = locStyle(style,
                    "This is a reminder test. It works.",
                    "এটা মনে করানোর টেস্ট। কাজ করছে।",
                    "यह याद दिलाने का टेस्ट है। काम कर रहा है।",
                    "Eta mone koranor test. Kaj korche.",
                    "Yeh yaad dilane ka test hai. Kaam kar raha hai.");
            long when = System.currentTimeMillis() + 10_000L;
            int st = scheduleReminderStatus(ctx, when, sample,
                    "reminder", "");
            diagReminder(ctx, st > 0 ? "test set ✓ in 10s: " + sample
                    : "test FAILED: " + sample);
            reply.say(st > 0
                    ? locStyle(style,
                            "Okay, reminder test in 10 seconds. Turn Live Talk off and lock the screen - it will speak loudly.",
                            "ঠিক আছে, ১০ সেকেন্ড পর মনে করানোর টেস্ট হবে। Live Talk বন্ধ করে স্ক্রিন অফ করে রাখো - জোরে মুখে বলবে।",
                            "ठीक है, 10 सेकंड बाद याद दिलाने का टेस्ट होगा। Live Talk बंद करके स्क्रीन ऑफ रखो - ज़ोर से बोलेगा।",
                            "Thik ache, 10 second por mone koranor test hobe. Live Talk bondho kore screen off kore rakho - jore mukhe bolbe.",
                            "Thik hai, 10 second baad yaad dilane ka test hoga. Live Talk band karke screen off rakho - zor se bolega.")
                    : locStyle(style,
                            "Sorry, the test could not be set.",
                            "দুঃখিত, টেস্টটা সেট করতে পারলাম না।",
                            "माफ़ करना, टेस्ट सेट नहीं हो पाया।",
                            "Dukkhito, test-ta set korte parlam na.",
                            "Maaf karna, test set nahi ho paya."));
            return true;
        }

        ReminderParser.Result r = ReminderParser.parse(text,
                System.currentTimeMillis());
        if (!r.attempt && looksLikeDateEvent(text)
                && (clean.contains("মনে রাখ") || clean.contains("mone rakho")
                    || clean.contains("याद रखो")
                    || clean.contains("remember"))) {
            // "কাল সকাল ১০টায় বিয়ে বাড়ি যেতে হবে মনে রাখো" - a dated
            // event to remember is a reminder too; route it through
            // the same confirmation + loud path (v4.9.83).
            r = ReminderParser.parse(text + " মনে করিয়ে দিও",
                    System.currentTimeMillis());
        }
        if (!r.attempt) return false;

        if (r.listAsk) {
            return handleAlarmListCancel(ctx, text,
                    normalizeCommand(text).toLowerCase(Locale.ENGLISH),
                    lang, reply, true);
        }
        if (r.cancelAsk || r.editAsk) {
            return editCancelByMeaning(ctx, r, style, reply);
        }
        if (r.when <= 0) {
            diagReminder(ctx, "no time understood: " + text);
            reply.say(locStyle(style,
                    "Tell me the time too, like: remind me tomorrow at 10 am, or remind me in 2 minutes.",
                    "সময়টাও বলো, যেমন: কাল সকাল ১০টায় মনে করিয়ে দিও, বা ২ মিনিট পর মনে করিয়ে দিও।",
                    "समय भी बताओ, जैसे: कल सुबह 10 बजे याद दिला देना, या 2 मिनट बाद याद दिला देना।",
                    "Somoytao bolo, jemon: kal sokal 10tay mone koriye dio, ba 2 minute por mone koriye dio.",
                    "Samay bhi batao, jaise: kal subah 10 baje yaad dila dena, ya 2 minute baad yaad dila dena."));
            return true;
        }

        String event = cleanEventText(r.event);
        String kind = r.alarm ? "wake" : "reminder";
        String repeat = r.daily ? "daily" : r.weekly ? "weekly" : "";
        long eventWhen = r.eventWhen > 0 ? r.eventWhen : r.when;

        // Sanity (v4.9.83): a reminder with no event words heard is
        // never saved as a generic guess - ask what to remind.
        if (!r.alarm && event.isEmpty()) {
            final long ts = System.currentTimeMillis();
            ctxPrefs(ctx).edit().putLong("pr_when", r.when)
                    .putLong("pr_event_when", eventWhen)
                    .putString("pr_event", "")
                    .putString("pr_kind", kind)
                    .putString("pr_repeat", repeat)
                    .putInt("pr_advance", r.advanceMin)
                    .putInt("pr_style", style)
                    .putLong("pr_ts", ts)
                    .putString("pr_stage", "event")
                    .putBoolean("pr_alarm", false).apply();
            diagReminder(ctx, "event not heard, asking: "
                    + fmtWhen(eventWhen));
            reply.say(locStyle(style,
                    "What should I remind you about at " + fmtWhenClear(style, eventWhen) + "?",
                    fmtWhenClear(style, eventWhen) + " কী মনে করাবো? সেটা বলো।",
                    fmtWhenClear(style, eventWhen) + " पर क्या याद दिलाऊँ? वह बोलो।",
                    fmtWhenClear(style, eventWhen) + " ki mone korabo? Seta bolo.",
                    fmtWhenClear(style, eventWhen) + " par kya yaad dilaun? Woh bolo."));
            return true;
        }
        if (event.isEmpty()) {
            event = locStyle(style, "Alarm", "অ্যালার্ম", "अलार्म",
                    "Alarm", "Alarm");
        }

        // Confirmation readback (v4.9.83): spoken input (recognizer /
        // Live relay) or an ambiguous rolled time is read back and
        // only saved on হ্যাঁ (or after 15s silence). Typed exact
        // commands save straight away.
        if (voiceInput || r.rolled) {
            askReminderConfirm(ctx, r.when, eventWhen, event, r.alarm,
                    repeat, r.advanceMin, r.rolled, style, reply);
            return true;
        }
        int st = scheduleReminderStatus(ctx, r.when, event, kind, repeat);

        // Memory entry too (Arif: "মেমোরিতে অ্যাড হচ্ছে না") - the
        // event shows on the Memories page with its date/time.
        boolean memSaved = false;
        if (!r.alarm) {
            prunePastEventMemories(ctx);
            String key = new SimpleDateFormat("yyyy-MM-dd h:mm a",
                    Locale.ENGLISH).format(new Date(
                    r.eventWhen > 0 ? r.eventWhen : r.when));
            memSaved = saveMemory(ctx, key, event);
        }

        if (st == 0) {
            diagReminder(ctx, "schedule FAILED: " + event + " @ "
                    + fmtWhen(r.when));
            reply.say(locStyle(style,
                    "Sorry, I could not set it. Check the exact-alarm permission in the check page and try again.",
                    "দুঃখিত, সেট করতে পারলাম না। পরীক্ষার পেজে exact alarm অনুমতিটা দেখে আবার বলো।",
                    "माफ़ करना, सेट नहीं हो पाया। जाँच पेज में exact alarm अनुमति देखकर फिर बोलो।",
                    "Dukkhito, set korte parlam na. Porikkhar page e exact alarm onumotita dekhe abar bolo.",
                    "Maaf karna, set nahi ho paya. Jaanch page me exact alarm anumati dekhkar phir bolo."));
            return true;
        }
        diagReminder(ctx, (r.alarm ? "alarm" : "reminder") + " set ✓ "
                + fmtWhen(r.when) + " " + event
                + (repeat.isEmpty() ? "" : " (" + repeat + ")")
                + (memSaved ? " + memory ✓" : ""));
        String whenStr = fmtWhenClear(style, r.eventWhen > 0 ? r.eventWhen : r.when);
        String msg;
        if (r.alarm) {
            msg = locStyle(style,
                    "Alarm set for " + whenStr
                            + (r.daily ? ", every day" : r.weekly ? ", every week" : "")
                            + ". It will ring loudly in Black Mask AI.",
                    "অ্যালার্ম দেওয়া হয়েছে " + whenStr
                            + (r.daily ? ", প্রতিদিন" : r.weekly ? ", প্রতি সপ্তাহে" : "")
                            + "। Black Mask AI-এর ভিতরেই জোরে বাজবে।",
                    "अलार्म सेट हो गया " + whenStr
                            + (r.daily ? ", हर दिन" : r.weekly ? ", हर हफ्ते" : "")
                            + "। Black Mask AI के अंदर ही ज़ोर से बजेगा।",
                    "Alarm deoya hoyeche " + whenStr
                            + (r.daily ? ", protidin" : r.weekly ? ", proti soptahe" : "")
                            + ". Black Mask AI er bhitorei jore bajbe.",
                    "Alarm set ho gaya " + whenStr
                            + (r.daily ? ", har din" : r.weekly ? ", har hafte" : "")
                            + ". Black Mask AI ke andar hi zor se bajega.");
        } else {
            msg = locStyle(style,
                    "Remembered: " + whenStr + " - " + event
                            + ". I will remind you myself"
                            + (r.advanceMin > 0 ? " " + r.advanceMin
                                    + " minutes early" : "")
                            + (r.daily ? ", every day" : r.weekly ? ", every week" : "")
                            + ", even if Live Talk or the app is off.",
                    "মনে রাখলাম: " + whenStr + " — " + event
                            + "। সময় হলে আমি নিজে মনে করিয়ে দেবো"
                            + (r.advanceMin > 0 ? ", " + r.advanceMin
                                    + " মিনিট আগে" : "")
                            + (r.daily ? ", প্রতিদিন" : r.weekly ? ", প্রতি সপ্তাহে" : "")
                            + ", AI বা Live Talk বন্ধ থাকলেও।",
                    "याद रख लिया: " + whenStr + " — " + event
                            + "। समय होने पर मैं खुद याद दिला दूँगा"
                            + (r.advanceMin > 0 ? ", " + r.advanceMin
                                    + " मिनट पहले" : "")
                            + (r.daily ? ", हर दिन" : r.weekly ? ", हर हफ्ते" : "")
                            + ", AI या Live Talk बंद हो तब भी।",
                    "Mone rakhlam: " + whenStr + " — " + event
                            + ". Somoy hole ami nije mone koriye debo"
                            + (r.advanceMin > 0 ? ", " + r.advanceMin
                                    + " minute age" : "")
                            + ", AI ba Live Talk bondho thakleo.",
                    "Yaad rakh liya: " + whenStr + " — " + event
                            + ". Samay hone par main khud yaad dila dunga"
                            + (r.advanceMin > 0 ? ", " + r.advanceMin
                                    + " minute pehle" : "")
                            + ", AI ya Live Talk band ho tab bhi.");
        }
        if (st == 1) {
            msg += locStyle(style,
                    " It may ring a few minutes late - allow exact alarms in Settings for on-time ringing.",
                    " কয়েক মিনিট দেরি হতে পারে — ঠিক সময়ে বাজতে Settings-এ exact alarm অনুমতি দাও।",
                    " कुछ मिनट देर हो सकती है — ठीक समय पर बजने के लिए Settings में exact alarm अनुमति दो।",
                    " Koyek minute deri hote pare — thik somoye bajte Settings e exact alarm onumoti dao.",
                    " Kuch minute der ho sakti hai — thik samay par bajne ke liye Settings me exact alarm anumati do.");
        }
        reply.say(msg);
        return true;
    }

    /** Drop dated-event memories whose day already passed, so the
     *  Memories page does not fill with old reminders. */
    private static void prunePastEventMemories(Context ctx) {
        pruneExpiredMemories(ctx);
    }

    /**
     * Dated memories auto-delete once their time has passed
     * (v4.9.84, Arif: "কাল বা আজ মনে রেখো তো একটা কথা, সেই টাইম
     * পার হয়ে গেলে যেনো আপনা আপনি মেমোরি থেকে মুছে যায়").
     * Grace: kept until 2 hours after the event time (so he can
     * still see/ask about it right after it fires), then removed.
     * Old date-only keys expire at the end of that day + 2h.
     * Permanent facts (নাম/ফোন/নম্বর) and notes never auto-delete.
     * Called on app open, Memories page / recall (listMemories),
     * and after a reminder fires. Returns how many were removed.
     */
    public static int pruneExpiredMemories(Context ctx) {
        String all = readMemories(ctx);
        if (all.isEmpty()) return 0;
        long now = System.currentTimeMillis();
        int removed = 0;
        for (String pair : all.split("\u001f")) {
            String[] kv = pair.split("\u001e", 2);
            if (kv.length != 2) continue;
            String k = kv[0].trim();
            if (!k.matches("\\d{4}-\\d{2}-\\d{2}.*")) continue;
            long eventAt = -1;
            try {
                eventAt = new SimpleDateFormat("yyyy-MM-dd h:mm a",
                        Locale.ENGLISH).parse(k).getTime();
            } catch (Exception ignored) {}
            if (eventAt < 0) {
                try {
                    eventAt = new SimpleDateFormat("yyyy-MM-dd",
                            Locale.ENGLISH).parse(k.substring(0, 10))
                            .getTime() + 24L * 3600000L;
                } catch (Exception ignored) {}
            }
            if (eventAt > 0 && now > eventAt + 2L * 3600000L) {
                if (forgetMemory(ctx, kv[0])) removed++;
            }
        }
        if (removed > 0) {
            diagMemory(ctx, "auto-deleted " + removed
                    + " expired dated memor" + (removed == 1 ? "y" : "ies")
                    + " (time passed)");
        }
        return removed;
    }

    /** When a memory was added (0 = unknown, older entries). */
    public static long memoryAddedAt(Context ctx, String key) {
        try {
            return ctx.getSharedPreferences("memories_meta",
                    Context.MODE_PRIVATE)
                    .getLong(key.trim().toLowerCase(Locale.ENGLISH), 0L);
        } catch (Exception e) {
            return 0L;
        }
    }

    /** "বিয়ে বাড়িরটা বাতিল করো" / "ওষুধেরটা ৯টায় করে দাও" - match
     *  the recorded reminder by its event words. */
    private static boolean editCancelByMeaning(Context ctx,
            ReminderParser.Result r, int style, Reply reply) {
        SharedPreferences p = ctx.getSharedPreferences("plans",
                Context.MODE_PRIVATE);
        org.json.JSONArray arr;
        try {
            arr = new org.json.JSONArray(p.getString("reminders", "[]"));
        } catch (Exception e) {
            arr = new org.json.JSONArray();
        }
        long now = System.currentTimeMillis();
        String target = r.target == null ? "" : r.target.trim();
        int bestIdx = -1, bestScore = 0, matches = 0;
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject rec = arr.optJSONObject(i);
            if (rec == null) continue;
            if (rec.optLong("when") <= now
                    && rec.optString("repeat").isEmpty()
                    && !rec.optBoolean("daily")) continue;
            String what = rec.optString("what").toLowerCase(Locale.ENGLISH);
            int score = 0;
            if (!target.isEmpty() && what.contains(
                    target.toLowerCase(Locale.ENGLISH))) score += 10;
            for (String w : target.split(" ")) {
                if (w.length() >= 2 && what.contains(w)) score++;
            }
            if (score > 0) matches++;
            if (score > bestScore) { bestScore = score; bestIdx = i; }
        }
        if (bestIdx < 0 || bestScore == 0) {
            // No specific match: bare "অ্যালার্ম বাতিল করো" cancels all.
            if (r.cancelAsk && target.isEmpty()) {
                return handleAlarmListCancel(ctx, "", "cancel alarm",
                        style == 2 || style == 4 ? 2
                                : style == 1 || style == 3 ? 1 : 0,
                        reply, false);
            }
            diagReminder(ctx, "edit/cancel not found: " + target);
            reply.say(locStyle(style,
                    "I could not find that one. Say 'my alarms' to hear the list.",
                    "ওটা খুঁজে পেলাম না। তালিকা শুনতে বলো: আমার অ্যালার্মগুলো বলো।",
                    "वह नहीं मिला। सूची सुनने के लिए बोलो: मेरे अलार्म बताओ।",
                    "Ota khuje pelam na. Talika shunte bolo: amar alarmgulo bolo.",
                    "Woh nahi mila. Suchi sunne ke liye bolo: mere alarm batao."));
            return true;
        }
        org.json.JSONObject rec = arr.optJSONObject(bestIdx);
        long oldWhen = rec.optLong("when");
        String what = rec.optString("what");
        String kind = rec.optString("kind", "reminder");
        String repeat = rec.optString("repeat",
                rec.optBoolean("daily") ? "daily" : "");
        AlarmManager am = (AlarmManager) ctx.getSystemService(
                Context.ALARM_SERVICE);
        if (am != null) {
            Intent in = new Intent(ctx, ReminderReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(ctx,
                    (what + oldWhen + kind).hashCode(), in,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            am.cancel(pi);
            // Old records used (what+when) as the id.
            PendingIntent oldPi = PendingIntent.getBroadcast(ctx,
                    (what + oldWhen).hashCode(), in,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            am.cancel(oldPi);
        }
        org.json.JSONArray keep = new org.json.JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            if (i != bestIdx) keep.put(arr.optJSONObject(i));
        }
        p.edit().putString("reminders", keep.toString()).commit();
        // Remove its memory entry too.
        for (String[] kv : listMemories(ctx)) {
            if (kv[1].equals(what)
                    && kv[0].matches("\\d{4}-\\d{2}-\\d{2}.*")) {
                forgetMemory(ctx, kv[0]);
            }
        }
        if (r.cancelAsk) {
            diagReminder(ctx, "cancelled ✓ " + what + " @ "
                    + fmtWhenClear(style, oldWhen));
            reply.say(locStyle(style,
                    "Cancelled: " + what + " (" + fmtWhenClear(style, oldWhen) + ").",
                    "বাতিল করা হলো: " + what + " (" + fmtWhenClear(style, oldWhen) + ")।",
                    "रद्द कर दिया: " + what + " (" + fmtWhenClear(style, oldWhen) + ")।",
                    "Batil kora holo: " + what + " (" + fmtWhenClear(style, oldWhen) + ").",
                    "Radd kar diya: " + what + " (" + fmtWhenClear(style, oldWhen) + ")."));
            return true;
        }
        // Edit: reschedule at the new time.
        if (r.when <= 0) {
            reply.say(locStyle(style,
                    "Tell me the new time, like: make the medicine one 9 am.",
                    "নতুন সময়টা বলো, যেমন: ওষুধেরটা সকাল ৯টায় করে দাও।",
                    "नया समय बताओ, जैसे: दवाई वाला सुबह 9 बजे कर दो।",
                    "Notun somoyta bolo, jemon: oshudher ta sokal 9tay kore dao.",
                    "Naya samay batao, jaise: dawai wala subah 9 baje kar do."));
            return true;
        }
        int st = scheduleReminderStatus(ctx, r.when, what, kind, repeat);
        if (!"wake".equals(kind)) {
            String key = new SimpleDateFormat("yyyy-MM-dd h:mm a",
                    Locale.ENGLISH).format(new Date(r.when));
            saveMemory(ctx, key, what);
        }
        diagReminder(ctx, st > 0 ? "edited ✓ " + what + " -> "
                + fmtWhenClear(style, r.when) : "edit FAILED: " + what);
        reply.say(st > 0
                ? locStyle(style,
                        "Done: " + what + " is now at " + fmtWhenClear(style, r.when) + ".",
                        "হয়ে গেছে: " + what + " এখন " + fmtWhenClear(style, r.when) + "-এ।",
                        "हो गया: " + what + " अब " + fmtWhenClear(style, r.when) + " पर है।",
                        "Hoye geche: " + what + " ekhon " + fmtWhenClear(style, r.when) + " e.",
                        "Ho gaya: " + what + " ab " + fmtWhenClear(style, r.when) + " par hai.")
                : locStyle(style, "Sorry, I could not change it.",
                        "দুঃখিত, বদলাতে পারলাম না।",
                        "माफ़ करना, बदल नहीं पाया।",
                        "Dukkhito, bodlate parlam na.",
                        "Maaf karna, badal nahi paya."));
        return true;
    }

    // ---------- simple expression evaluator (+ - * / % and parentheses) ----------

    private static double evalExpr(String expr) throws Exception {
        return new Object() {
            int pos = -1, ch;
            void next() { ch = (++pos < expr.length()) ? expr.charAt(pos) : -1; }
            boolean eat(int c) {
                while (ch == ' ') next();
                if (ch == c) { next(); return true; }
                return false;
            }
            double parse() {
                next();
                double x = parseExpr();
                if (pos < expr.length()) throw new RuntimeException("bad expr");
                return x;
            }
            double parseExpr() {
                double x = parseTerm();
                for (;;) {
                    if (eat('+')) x += parseTerm();
                    else if (eat('-')) x -= parseTerm();
                    else return x;
                }
            }
            double parseTerm() {
                double x = parseFactor();
                for (;;) {
                    if (eat('*')) x *= parseFactor();
                    else if (eat('/')) x /= parseFactor();
                    else if (eat('%')) x %= parseFactor();
                    else return x;
                }
            }
            double parseFactor() {
                if (eat('+')) return parseFactor();
                if (eat('-')) return -parseFactor();
                double x;
                int start = pos;
                if (eat('(')) { x = parseExpr(); eat(')'); }
                else if ((ch >= '0' && ch <= '9') || ch == '.') {
                    while ((ch >= '0' && ch <= '9') || ch == '.') next();
                    x = Double.parseDouble(expr.substring(start, pos));
                } else throw new RuntimeException("bad factor");
                return x;
            }
        }.parse();
    }
}
