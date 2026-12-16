package com.blackmask.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stronger brain pieces (v4.9.74, Arif's pick: items 1, 2, 5, 6, 8
 * - "মস্তিষ্কটাকে আরও মজবুতভাবে অ্যাড করে দাও, যে অপশনগুলো নেই").
 * Separate file so one bug cannot break the others.
 *
 * 1. TAUGHT COMMANDS: "আমি 'বাড়ি যাচ্ছি' বললে মাকে মেসেজ পাঠাবে" -
 *    trigger + action are stored; saying the trigger later runs the
 *    action through the normal engine (WhatsApp is typed, never
 *    auto-sent; SMS may send, he taught it). List / delete by voice.
 * 2. HABIT LEARNING: only command CATEGORY + hour + date are logged
 *    (never the words). Same category on 4+ different days around
 *    the same hour = a habit; once a day at that time it asks
 *    "রোজ এই সময়ে খবর শোনো, শোনাবো?" Yes runs it, no snoozes the
 *    habit for 7 days. Settings toggle, default ON.
 * 5. PHONE GUARDIAN: battery 20% / 10%, storage under 1GB / 500MB,
 *    and mobile data today over ~1GB when Android lets the app read
 *    it (no special permission - skipped quietly otherwise).
 *    Spoken + notification in the selected app language; at night
 *    (23:00-07:00) notification only. Settings toggle, default ON.
 * 6. ALL-MESSAGE SUMMARY: today's incoming notifications (app,
 *    sender, short text, time) are kept for today only, capped.
 *    OTP / bank / password texts are NEVER stored - only the count
 *    with the text hidden. "আজ কে কে মেসেজ করেছে?" summarises
 *    grouped by sender (AI when online, plain list offline).
 * 8. MOOD-AWARE TALK: mood cues in his words (মন খারাপ / ক্লান্ত /
 *    রাগ / খুশি, sad / tired / angry / happy, Hindi + Roman) are
 *    remembered for an hour. A plain mood statement gets a short
 *    warm reply; the AI chat tone follows the mood. Real commands
 *    containing mood words are never swallowed. No medical claims.
 */
public class BrainStrong {

    private static SharedPreferences pp(Context ctx) {
        return ctx.getSharedPreferences("brain_strong", Context.MODE_PRIVATE);
    }

    private static SharedPreferences jarvis(Context ctx) {
        return ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
    }

    private static String loc(int style, String en, String bn, String hi,
                              String romanBn, String romanHi) {
        return CommandEngine.locStyle(style, en, bn, hi, romanBn, romanHi);
    }

    /** Speak + log an async answer (Reply may be gone by then). */
    private static void deliver(Context ctx, String text) {
        JarvisService.logLine(ctx, "BLACK MASK", text);
        ArrayList<String> chunks = new ArrayList<>();
        chunks.add(text);
        JarvisService.speakQueued(ctx, chunks);
    }

    private static boolean has(String s, String... words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    /** Style (0 en / 1 bn / 2 hi) from the selected app language. */
    private static int appStyle(Context ctx) {
        String l = LocaleHelper.getAppLang(ctx);
        if ("bn".equals(l)) return 1;
        if ("hi".equals(l)) return 2;
        return 0;
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(new Date());
    }

    // ================= entry points =================

    /** Early hook from CommandEngine.handle: record mood + habit
     *  category, NEVER consume the utterance. Taught-action runs and
     *  habit-offer executions are not re-logged as his own habit. */
    public static void noteUtterance(Context ctx, String text) {
        try {
            if (text == null || taughtDepth > 0) return;
            String mood = detectMood(text);
            if (mood != null) {
                pp(ctx).edit().putString("mood", mood)
                        .putLong("mood_at", System.currentTimeMillis()).apply();
            }
            if (jarvis(ctx).getBoolean("habit_learning", true)) {
                String cat = categorize(text);
                if (cat != null) logHabit(ctx, cat);
            }
        } catch (Exception ignored) {}
    }

    /** Returns true if handled. Called from CommandEngine.handle
     *  after the memory handler + stop safeguard, before
     *  BrainAdvance - a taught trigger can never hijack থামো or
     *  মনে রাখো, and a plan's words are never split here. */
    public static boolean handle(Context ctx, String text, int lang,
                                 CommandEngine.Reply reply) {
        if (text == null) return false;
        String raw = text.trim();
        if (raw.isEmpty()) return false;
        String low = raw.toLowerCase(Locale.ENGLISH);
        int style = CommandEngine.detectStyle(raw, lang);

        if (handleHabitPending(ctx, raw, low, style, reply)) return true;
        if (isTaughtListAsk(low)) { listTaught(ctx, style, reply); return true; }
        if (isTaughtDeleteAsk(low)) { deleteTaught(ctx, raw, low, style, reply); return true; }
        if (isHabitListAsk(low)) { listHabits(ctx, style, reply); return true; }
        if (isSummaryAsk(low)) { messageSummary(ctx, style, reply); return true; }
        if (isTeachMarker(low)) { teach(ctx, raw, style, reply); return true; }
        if (tryTaughtTrigger(ctx, raw, style, reply)) return true;
        String mood = detectMood(raw);
        if (mood != null && isMoodStatement(raw, low)) {
            reply.say(moodReply(mood, style));
            return true;
        }
        return false;
    }

    // ================= 8. mood =================

    /** Pure: mood key (sad/tired/angry/happy) or null. Sad is
     *  checked before happy so "ভালো লাগছে না" is never "happy". */
    static String detectMood(String text) {
        if (text == null) return null;
        String s = text.toLowerCase(Locale.ENGLISH);
        if (has(s, "মন খারাপ", "মনটা খারাপ", "ভালো লাগছে না", "ভাল লাগছে না",
                "খারাপ লাগছে", "মন ভালো নেই", "মন ভাল নেই",
                "mon kharap", "bhalo lagche na", "valo lagche na",
                "kharap lagche", "mon bhalo nei",
                "मन खराब", "मन उदास", "अच्छा नहीं लग रहा", "बुरा लग रहा",
                "man kharab", "mann kharab", "accha nahi lag raha",
                "bura lag raha", "udas",
                "feeling sad", "i am sad", "i'm sad", "feeling down",
                "feeling low", "very sad")) return "sad";
        if (has(s, "ক্লান্ত", "klanto", "थका", "थक गया", "थक गई",
                "thaka", "thak gaya", "thak gayi",
                "i am tired", "i'm tired", "very tired", "exhausted",
                "feeling tired")) return "tired";
        if (has(s, "রাগ হচ্ছে", "রাগ উঠেছে", "খুব রাগ", "রাগ লাগছে",
                "rag hochhe", "rag utheche", "khub rag",
                "गुस्सा", "gussa", "i am angry", "i'm angry",
                "very angry", "feeling angry")) return "angry";
        if (has(s, "খুব খুশি", "খুশি লাগছে", "ভালো লাগছে", "ভাল লাগছে",
                "khub khushi", "khushi lagche", "bhalo lagche",
                "valo lagche", "बहुत खुश", "खुश हूँ", "खुश हूं",
                "bahut khush", "khush hoon", "khush hun",
                "i am happy", "i'm happy", "very happy",
                "feeling happy")) return "happy";
        return null;
    }

    /** Pure: is this mainly a mood statement (not a command that
     *  happens to contain a mood word)? Short + no action verb. */
    static boolean isMoodStatement(String raw, String low) {
        String[] action = {"কল", "খোলো", "খুলো", "পাঠাও", "চালাও", "বন্ধ",
                "পড়ো", "শোনাও", "দাও", "করো", "call", "open", "send",
                "play", "খবর", "news", "गाना", "खोलो", "भेजो", "चलाओ",
                "kholo", "pathao", "chalao", "shonao", "koro", "bhejo",
                "sunao", "টর্চ", "torch", "youtube", "whatsapp"};
        if (has(low, action)) return false;
        int words = raw.trim().split("\\s+").length;
        return words <= 7;
    }

    private static String moodReply(String mood, int style) {
        switch (mood) {
            case "tired":
                return loc(style,
                        "You sound tired. Rest a little, I am right here. Want me to handle anything?",
                        "অনেক ক্লান্ত মনে হচ্ছে। একটু বিশ্রাম নাও, আমি আছি। কিছু কাজ থাকলে আমাকে বলো, আমি দেখছি।",
                        "बहुत थके लग रहे हो। थोड़ा आराम करो, मैं हूँ। कोई काम हो तो मुझे बोलो।",
                        "Onek klanto mone hochhe. Ektu bishram nao, ami achhi. Kichhu kaj thakle amake bolo.",
                        "Bahut thake lag rahe ho. Thoda aaram karo, main hoon. Koi kaam ho to mujhe bolo.");
            case "angry":
                return loc(style,
                        "I can tell you are angry. Take a slow breath - I am listening. Tell me what happened.",
                        "রাগ হচ্ছে বুঝতে পারছি। একটু ঠান্ডা হও, আমি শুনছি — কী হয়েছে বলো তো।",
                        "गुस्सा आ रहा है, समझ रहा हूँ। थोड़ा ठंडा हो जाओ, मैं सुन रहा हूँ — क्या हुआ बताओ।",
                        "Rag hochhe bujhte parchhi. Ektu thanda hao, ami shunchhi — ki hoyeche bolo to.",
                        "Gussa aa raha hai, samajh raha hoon. Thoda thanda ho jao, main sun raha hoon — kya hua batao.");
            case "happy":
                return loc(style,
                        "Ha, hearing you happy makes me happy too! What is the good news?",
                        "বাহ, তুমি খুশি শুনে আমারও খুব ভালো লাগলো! কী ভালো খবর বলো তো?",
                        "वाह, तुम खुश हो सुनकर मुझे भी बहुत अच्छा लगा! क्या अच्छी खबर है बताओ?",
                        "Bah, tumi khushi shune amaro khub bhalo laglo! Ki bhalo khobor bolo to?",
                        "Wah, tum khush ho sunkar mujhe bhi bahut accha laga! Kya acchi khabar hai batao?");
            default: // sad
                return loc(style,
                        "Sorry your mood is low. I am here with you. Shall I play a song, or just talk a while?",
                        "মন খারাপ শুনে আমারও খারাপ লাগলো। আমি আছি তো তোমার পাশে। একটা গান শোনাবো, নাকি শুধু একটু কথা বলবে?",
                        "मन खराब सुनकर मुझे भी बुरा लगा। मैं हूँ तुम्हारे साथ। एक गाना सुनाऊँ, या बस थोड़ी बात करोगे?",
                        "Mon kharap shune amaro kharap laglo. Ami achhi to tomar pashe. Ekta gaan shonabo, naki shudhu ektu kotha bolbe?",
                        "Man kharab sunkar mujhe bhi bura laga. Main hoon tumhare saath. Ek gaana sunaun, ya bas thodi baat karoge?");
        }
    }

    /** Tone note for the AI chat prompt while a mood is fresh
     *  (under an hour old), or "" when there is none. */
    public static String moodToneNote(Context ctx) {
        try {
            SharedPreferences p = pp(ctx);
            String mood = p.getString("mood", "");
            long at = p.getLong("mood_at", 0);
            if (mood.isEmpty() || System.currentTimeMillis() - at > 3600_000L) return "";
            switch (mood) {
                case "sad":
                    return " The user recently said his mood is low / he feels sad. Be extra gentle, warm and supportive, keep it simple, maybe cheer him up a little. No medical advice or diagnosis.";
                case "tired":
                    return " The user recently said he is tired. Be calm, brief and caring; do not burden him with long answers. No medical advice or diagnosis.";
                case "angry":
                    return " The user recently said he is angry. Stay calm and patient, do not argue, keep replies short and soothing.";
                case "happy":
                    return " The user recently said he is happy. Match his cheerful mood, be playful and warm.";
                default:
                    return "";
            }
        } catch (Exception e) {
            return "";
        }
    }

    // ================= 1. taught commands =================

    /** Recursion guard: a taught action may itself say another
     *  taught trigger - allow one hop, never a loop. */
    private static int taughtDepth = 0;

    private static JSONArray loadTaught(Context ctx) {
        try {
            return new JSONArray(pp(ctx).getString("taught", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void saveTaught(Context ctx, JSONArray arr) {
        pp(ctx).edit().putString("taught", arr.toString()).commit();
    }

    /** Pure: does this look like teaching a command? Needs the
     *  "আমি ... বললে / যখন বলবো / when I say" shape, so an ordinary
     *  sentence with বললে in it is not hijacked. */
    static boolean isTeachMarker(String low) {
        if (low == null) return false;
        if (has(low, "when i say", "if i say", "যখন বলবো", "যখন আমি বলবো",
                "যখন বলব", "jokhon bolbo", "jokhon ami bolbo",
                "जब मैं कहूँ", "जब मैं कहूं", "जब कहूँ", "अगर मैं",
                "jab main bolu", "jab bolu", "agar main")) return true;
        int bnSay = Math.max(low.indexOf("বললে"), low.indexOf("বলবো"));
        if (bnSay >= 0 && (low.indexOf("আমি") >= 0 && low.indexOf("আমি") < bnSay
                || low.contains("'") || low.contains("‘")
                || low.contains("\"") || low.contains("“"))) return true;
        int romSay = Math.max(low.indexOf("bolle"), low.indexOf("bolbo"));
        if (romSay >= 0 && (low.indexOf("ami ") >= 0 && low.indexOf("ami ") < romSay
                || low.contains("'") || low.contains("\""))) return true;
        int hiSay = Math.max(Math.max(low.indexOf("कहूँ"), low.indexOf("कहूं")),
                Math.max(low.indexOf("बोलूँ"), low.indexOf("बोलूं")));
        if (hiSay >= 0 && low.indexOf("मैं") >= 0 && low.indexOf("मैं") < hiSay) return true;
        int romHiSay = Math.max(low.indexOf("kahun"), low.indexOf("bolun"));
        if (romHiSay >= 0 && low.indexOf("main ") >= 0
                && low.indexOf("main ") < romHiSay) return true;
        return false;
    }

    /** Pure: parse trigger + action locally. Returns
     *  {trigger, action} or null. Bengali / Hindi / English / Roman. */
    static String[] parseTaughtLocal(String rawIn) {
        if (rawIn == null) return null;
        String raw = rawIn.trim().replaceAll("[।.!?]+$", "").trim();
        // Explicit prefix: "শেখো: ..." / "teach: ..." then the shape.
        String stripped = raw.replaceFirst(
                "(?i)^(শেখো|শিখে রাখো|teach|सिखाओ)\\s*[:,-]?\\s*", "");
        if (!stripped.equals(raw)) {
            String[] inner = parseTaughtLocal(stripped);
            if (inner != null) return inner;
        }
        String[] patterns = {
            // Quoted trigger, any language:
            // আমি 'বাড়ি যাচ্ছি' বললে মাকে মেসেজ পাঠাবে
            // when I say "I'm home", message Maa
            "^(?:আমি\\s+|ami\\s+|मैं\\s+|main\\s+|when i say\\s+|if i say\\s+|যখন\\s+(?:আমি\\s+)?(?:বলবো\\s+|বলব\\s+)?|jokhon\\s+(?:ami\\s+)?(?:bolbo\\s+)?|jab\\s+(?:main\\s+)?bolu\\s+)?[“\"](.+?)[”\"]\\s*(?:বললে|বলবো|বলব|bolle|bolbo|कहूँ तो|कहूं तो|कहूँ|कहूं|kahun to|kahun|to)?\\s*[,،]?\\s*(?:তখন\\s+|tokhon\\s+|then\\s+|tab\\s+|तो\\s+|तब\\s+)?(.+)$",
            "^(?:আমি\\s+|ami\\s+|मैं\\s+|main\\s+|when i say\\s+|if i say\\s+|যখন\\s+(?:আমি\\s+)?(?:বলবো\\s+|বলব\\s+)?|jokhon\\s+(?:ami\\s+)?(?:bolbo\\s+)?|jab\\s+(?:main\\s+)?bolu\\s+)?['‘](.+?)['’]\\s*(?:বললে|বলবো|বলব|bolle|bolbo|कहूँ तो|कहूं तो|कहूँ|कहूं|kahun to|kahun|to)?\\s*[,،]?\\s*(?:তখন\\s+|tokhon\\s+|then\\s+|tab\\s+|तो\\s+|तब\\s+)?(.+)$",
            // যখন বলবো ঘুমাবো, তখন টর্চ বন্ধ করে দেবে
            "^যখন\\s+(?:আমি\\s+)?(?:বলবো|বলব)\\s+(.+?)\\s*[,،]\\s*(?:তখন\\s+)?(.+)$",
            "^যখন\\s+(?:আমি\\s+)?(.+?)\\s+(?:বলবো|বলব)\\s*[,،]?\\s*(?:তখন\\s+)?(.+)$",
            // আমি বাড়ি যাচ্ছি বললে মাকে মেসেজ পাঠাবে
            "^(?:আমি\\s+)?(.+?)\\s+বললে\\s+(.+)$",
            // jokhon bolbo ghumabo, tokhon torch bondho kore debe
            "^jokhon\\s+(?:ami\\s+)?bolbo\\s+(.+?)\\s*,\\s*(?:tokhon\\s+)?(.+)$",
            "^jokhon\\s+(?:ami\\s+)?(.+?)\\s+bolbo\\s*,?\\s*(?:tokhon\\s+)?(.+)$",
            "^(?:ami\\s+)?(.+?)\\s+bolle\\s+(.+)$",
            // when I say I'm home, message Maa / ... then message Maa
            "^(?i)when i say\\s+(.+?)\\s*,\\s*(?:then\\s+)?(.+)$",
            "^(?i)when i say\\s+(.+?)\\s+then\\s+(.+)$",
            "^(?i)if i say\\s+(.+?)\\s*,\\s*(?:then\\s+)?(.+)$",
            // जब मैं कहूँ सोऊँगा, तो टॉर्च बंद कर दो
            "^जब\\s+(?:मैं\\s+)?(?:कहूँ|कहूं|बोलूँ|बोलूं)\\s+(.+?)\\s*[,،]\\s*(?:तो\\s+|तब\\s+)?(.+)$",
            // अगर मैं घर आ गया कहूँ तो माँ को मैसेज भेजो
            "^(?:अगर\\s+)?(?:मैं\\s+)?(.+?)\\s+(?:कहूँ|कहूं|बोलूँ|बोलूं)\\s*(?:तो\\s+)?(.+)$",
            // jab main bolu ghar aa gaya, tab Maa ko message bhejo
            "^(?i)jab\\s+(?:main\\s+)?bolu\\s+(.+?)\\s*,\\s*(?:tab\\s+|to\\s+)?(.+)$",
            "^(?i)(?:agar\\s+)?(?:main\\s+)?(.+?)\\s+(?:kahun|bolun)\\s+(?:to\\s+)?(.+)$",
        };
        for (String pat : patterns) {
            Matcher m = Pattern.compile(pat, Pattern.CASE_INSENSITIVE).matcher(raw);
            if (m.find()) {
                String trigger = cleanTaughtPart(m.group(1));
                String action = cleanTaughtPart(m.group(2));
                if (trigger.length() >= 2 && action.length() >= 2
                        && !trigger.equalsIgnoreCase(action)) {
                    return new String[]{trigger, action};
                }
            }
        }
        return null;
    }

    private static String cleanTaughtPart(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("^[,'‘“\"\\s]+", "")
                .replaceAll("[,'’”\"।.!?\\s]+$", "").trim();
    }

    /** Pure: normalized form for trigger matching - lowercase,
     *  punctuation and extra spaces gone, Bengali/Hindi digits
     *  folded to 0-9. */
    static String normalizeTrigger(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        String low = s.toLowerCase(Locale.ENGLISH);
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if (c >= '০' && c <= '৯') sb.append((char) ('0' + c - '০'));
            else if (c >= '०' && c <= '९') sb.append((char) ('0' + c - '०'));
            else if ("।.!?,;:'‘’“”\"-".indexOf(c) >= 0) sb.append(' ');
            else sb.append(c);
        }
        return sb.toString().replaceAll(" +", " ").trim();
    }

    /** Pure: exact normalized equality, or the trigger sits inside
     *  the utterance as whole words (close fuzzy). Short triggers
     *  only match exactly, so "বাড়ি" alone never fires inside a
     *  long sentence. Stop words never match. */
    static boolean triggerMatches(String utterance, String trigger) {
        String u = normalizeTrigger(utterance);
        String t = normalizeTrigger(trigger);
        if (u.isEmpty() || t.isEmpty()) return false;
        if (t.equals("থামো") || t.equals("থামাও") || t.equals("বন্ধ করো")
                || t.equals("stop") || t.equals("रुको") || t.equals("thamo")
                || t.equals("bondho koro") || t.equals("ruko")) return false;
        if (u.equals(t)) return true;
        if (t.length() < 4) return false;
        return (" " + u + " ").contains(" " + t + " ");
    }

    private static boolean isTaughtListAsk(String low) {
        return has(low, "শেখানো কমান্ড কী", "শেখানো কমান্ড কি", "শেখানো কমান্ড দেখাও",
                "আমার শেখানো", "কী কী শিখিয়েছি", "কি কি শিখিয়েছি",
                "shekhano command", "amar shekhano",
                "my taught commands", "taught commands", "what did i teach",
                "सिखाए कमांड", "सिखाया कमांड क्या", "sikhaye command");
    }

    private static boolean isTaughtDeleteAsk(String low) {
        return (has(low, "শেখানো কমান্ড", "shekhano command", "taught command",
                "सिखाया कमांड", "सिखाए कमांड")
                && has(low, "মুছে", "বাদ", "delete", "remove", "हटाओ", "मिटाओ",
                        "muchhe", "hatao"));
    }

    private static void teach(final Context ctx, final String raw,
                              final int style, CommandEngine.Reply reply) {
        String[] parsed = parseTaughtLocal(raw);
        if (parsed != null) {
            saveTaughtCommand(ctx, parsed[0], parsed[1], style, reply);
            return;
        }
        if (!CommandEngine.isOnline(ctx)) {
            reply.say(teachExample(style));
            return;
        }
        reply.say(loc(style, "Let me learn that...",
                "শিখে নিচ্ছি...", "सीख रहा हूँ...",
                "Shikhe nichhi...", "Seekh raha hoon..."));
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            String[] ai = parseTaughtAi(appCtx, raw);
            if (ai == null) {
                deliver(appCtx, teachExample(style));
                return;
            }
            // Same save + readback, delivered async.
            String msg = storeTaught(appCtx, ai[0], ai[1], style);
            deliver(appCtx, msg);
        }).start();
    }

    private static String teachExample(int style) {
        return loc(style,
                "I could not learn that. Say it like: when I say I'm home, message Maa.",
                "শিখতে পারলাম না। এভাবে বলো: আমি 'বাড়ি যাচ্ছি' বললে মাকে মেসেজ পাঠাবে।",
                "सीख नहीं पाया। ऐसे बोलो: अगर मैं 'घर आ गया' कहूँ तो माँ को मैसेज भेजो।",
                "Shikhte parlam na. Ebhabe bolo: ami 'bari jachhi' bolle make message pathabe.",
                "Seekh nahi paya. Aise bolo: agar main 'ghar aa gaya' kahun to Maa ko message bhejo.");
    }

    /** AI parse fallback (blocking - thread). */
    private static String[] parseTaughtAi(Context ctx, String raw) {
        try {
            String prompt = "The user is teaching a voice command: when he says a trigger phrase, "
                    + "the app should do an action. He said: \"" + raw + "\" (Bengali, Hindi or "
                    + "English, maybe Roman letters). Extract the trigger phrase he will say later "
                    + "and the action to do, both in his own words. Reply with ONLY JSON: "
                    + "{\"trigger\":\"...\",\"action\":\"...\"}. If there is no clear trigger and "
                    + "action, reply {\"trigger\":\"\",\"action\":\"\"}.";
            String out = CommandEngine.aiChatReply(ctx, prompt);
            if (out == null) return null;
            int a = out.indexOf('{'), b = out.lastIndexOf('}');
            if (a < 0 || b <= a) return null;
            JSONObject j = new JSONObject(out.substring(a, b + 1));
            String trigger = cleanTaughtPart(j.optString("trigger", ""));
            String action = cleanTaughtPart(j.optString("action", ""));
            if (trigger.length() < 2 || action.length() < 2) return null;
            return new String[]{trigger, action};
        } catch (Exception e) {
            return null;
        }
    }

    private static void saveTaughtCommand(Context ctx, String trigger,
                                          String action, int style,
                                          CommandEngine.Reply reply) {
        reply.say(storeTaught(ctx, trigger, action, style));
    }

    /** Store (replacing a same-trigger command), read back what was
     *  actually saved, and confirm with that readback. */
    private static String storeTaught(Context ctx, String trigger,
                                      String action, int style) {
        try {
            JSONArray arr = loadTaught(ctx);
            JSONArray keep = new JSONArray();
            String nt = normalizeTrigger(trigger);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (normalizeTrigger(o.optString("trigger")).equals(nt)) continue;
                keep.put(o);
            }
            JSONObject o = new JSONObject();
            o.put("trigger", trigger);
            o.put("action", action);
            o.put("created", System.currentTimeMillis());
            keep.put(o);
            // Cap the list so it stays manageable by voice.
            while (keep.length() > 30) keep.remove(0);
            saveTaught(ctx, keep);
            // Read back from prefs - confirm only what truly saved.
            JSONArray back = loadTaught(ctx);
            for (int i = 0; i < back.length(); i++) {
                JSONObject b = back.optJSONObject(i);
                if (b != null && normalizeTrigger(b.optString("trigger")).equals(nt)) {
                    return loc(style,
                            "Learned! When you say '" + b.optString("trigger")
                                    + "', I will do: " + b.optString("action")
                                    + ". Say 'my taught commands' to hear the list.",
                            "শিখে গেছি! তুমি '" + b.optString("trigger")
                                    + "' বললেই আমি করবো: " + b.optString("action")
                                    + "। তালিকা শুনতে বলো 'আমার শেখানো কমান্ড কী আছে'।",
                            "सीख गया! तुम '" + b.optString("trigger")
                                    + "' कहोगे तो मैं करूँगा: " + b.optString("action")
                                    + "। सूची सुनने के लिए बोलो 'सिखाए कमांड'।",
                            "Shikhe gechhi! Tumi '" + b.optString("trigger")
                                    + "' bollei ami korbo: " + b.optString("action")
                                    + ". Talika shunte bolo 'amar shekhano command ki ache'.",
                            "Seekh gaya! Tum '" + b.optString("trigger")
                                    + "' kahoge to main karunga: " + b.optString("action")
                                    + ". Soochi sunne ke liye bolo 'sikhaye command'.");
                }
            }
            return loc(style, "The taught command could not be saved.",
                    "শেখানো কমান্ডটা সেভ করা গেল না।",
                    "सिखाया कमांड सेव नहीं हो पाया।",
                    "Shekhano command-ta save kora gelo na.",
                    "Sikhaya command save nahi ho paya.");
        } catch (Exception e) {
            return loc(style, "The taught command could not be saved.",
                    "শেখানো কমান্ডটা সেভ করা গেল না।",
                    "सिखाया कमांड सेव नहीं हो पाया।",
                    "Shekhano command-ta save kora gelo na.",
                    "Sikhaya command save nahi ho paya.");
        }
    }

    private static void listTaught(Context ctx, int style,
                                   CommandEngine.Reply reply) {
        JSONArray arr = loadTaught(ctx);
        if (arr.length() == 0) {
            reply.say(loc(style,
                    "No taught command yet. Teach me like: when I say I'm home, message Maa.",
                    "এখনো কোনো শেখানো কমান্ড নেই। এভাবে শেখাও: আমি 'বাড়ি যাচ্ছি' বললে মাকে মেসেজ পাঠাবে।",
                    "अभी कोई सिखाया कमांड नहीं है। ऐसे सिखाओ: अगर मैं 'घर आ गया' कहूँ तो माँ को मैसेज भेजो।",
                    "Ekhono kono shekhano command nei. Ebhabe shekhao: ami 'bari jachhi' bolle make message pathabe.",
                    "Abhi koi sikhaya command nahi hai. Aise sikhao: agar main 'ghar aa gaya' kahun to Maa ko message bhejo."));
            return;
        }
        StringBuilder sb = new StringBuilder(loc(style,
                "Your taught commands: ", "তোমার শেখানো কমান্ড: ",
                "तुम्हारे सिखाए कमांड: ", "Tomar shekhano command: ",
                "Tumhare sikhaye command: "));
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (i > 0) sb.append(" ");
            sb.append(i + 1).append(". '").append(o.optString("trigger"))
                    .append("' → ").append(o.optString("action")).append("।");
        }
        reply.say(sb.toString());
    }

    private static void deleteTaught(Context ctx, String raw, String low,
                                     int style, CommandEngine.Reply reply) {
        JSONArray arr = loadTaught(ctx);
        boolean all = has(low, "সব শেখানো", "সবগুলো", "all taught",
                "delete all", "सब सिखाए", "sab sikhaye", "sob shekhano");
        if (all) {
            saveTaught(ctx, new JSONArray());
            reply.say(loc(style, "All taught commands deleted.",
                    "সব শেখানো কমান্ড মুছে দিলাম।",
                    "सब सिखाए कमांड हटा दिए।",
                    "Sob shekhano command muchhe dilam.",
                    "Sab sikhaye command hata diye."));
            return;
        }
        // The phrase to delete is whatever is left after the
        // delete words - match it against the triggers.
        String rest = low.replace("শেখানো কমান্ড", " ").replace("মুছে দাও", " ")
                .replace("মুছে", " ").replace("বাদ দাও", " ")
                .replace("shekhano command", " ").replace("muchhe dao", " ")
                .replace("taught command", " ").replace("delete", " ")
                .replace("remove", " ").replace("सिखाया कमांड", " ")
                .replace("सिखाए कमांड", " ").replace("हटाओ", " ")
                .replaceAll("['‘’“”\"]", " ").replaceAll(" +", " ").trim();
        JSONArray keep = new JSONArray();
        String deleted = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String trig = o.optString("trigger");
            if (deleted == null && !rest.isEmpty()
                    && (normalizeTrigger(trig).contains(normalizeTrigger(rest))
                        || normalizeTrigger(rest).contains(normalizeTrigger(trig)))) {
                deleted = trig;
                continue;
            }
            keep.put(o);
        }
        if (deleted == null) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (names.length() > 0) names.append(", ");
                names.append("'").append(o.optString("trigger")).append("'");
            }
            reply.say(loc(style,
                    "Which taught command shall I delete? You have: " + names
                            + ". Say: delete taught command, then the phrase.",
                    "কোন শেখানো কমান্ডটা মুছবো? তোমার আছে: " + names
                            + "। বলো: শেখানো কমান্ড মুছে দাও, তারপর কথাটা।",
                    "कौन सा सिखाया कमांड हटाऊँ? तुम्हारे पास है: " + names
                            + "। बोलो: सिखाया कमांड हटाओ, फिर वह बात।",
                    "Kon shekhano command-ta muchbo? Tomar ache: " + names
                            + ". Bolo: shekhano command muchhe dao, tarpor kothata.",
                    "Kaun sa sikhaya command hataun? Tumhare paas hai: " + names
                            + ". Bolo: sikhaya command hatao, phir woh baat."));
            return;
        }
        saveTaught(ctx, keep);
        reply.say(loc(style,
                "Deleted the taught command '" + deleted + "'.",
                "শেখানো কমান্ড '" + deleted + "' মুছে দিলাম।",
                "सिखाया कमांड '" + deleted + "' हटा दिया।",
                "Shekhano command '" + deleted + "' muchhe dilam.",
                "Sikhaya command '" + deleted + "' hata diya."));
    }

    private static boolean tryTaughtTrigger(final Context ctx, String raw,
                                            final int style,
                                            final CommandEngine.Reply reply) {
        JSONArray arr = loadTaught(ctx);
        if (arr.length() == 0) return false;
        JSONObject best = null;
        int bestLen = -1;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String trig = o.optString("trigger");
            if (triggerMatches(raw, trig)
                    && normalizeTrigger(trig).length() > bestLen) {
                best = o;
                bestLen = normalizeTrigger(trig).length();
            }
        }
        if (best == null) return false;
        final String trigger = best.optString("trigger");
        final String action = best.optString("action");
        if (taughtDepth >= 2) {
            reply.say(loc(style,
                    "That taught command loops back on itself, so I stopped it.",
                    "এই শেখানো কমান্ডটা ঘুরে আবার নিজের কাছেই আসছে, তাই থামিয়ে দিলাম।",
                    "यह सिखाया कमांड घूमकर खुद पर ही आ रहा है, इसलिए रोक दिया।",
                    "Ei shekhano command-ta ghure abar nijer kachhei aschhe, tai thamiye dilam.",
                    "Yeh sikhaya command ghoomkar khud par hi aa raha hai, isliye rok diya."));
            return true;
        }
        reply.say(loc(style,
                "Taught command: '" + trigger + "' — doing: " + action,
                "শেখানো কমান্ড: '" + trigger + "' — করছি: " + action,
                "सिखाया कमांड: '" + trigger + "' — कर रहा हूँ: " + action,
                "Shekhano command: '" + trigger + "' — korchhi: " + action,
                "Sikhaya command: '" + trigger + "' — kar raha hoon: " + action));
        String exec = actionForExecution(action, trigger);
        taughtDepth++;
        boolean handled;
        try {
            handled = CommandEngine.handle(ctx, exec, reply);
        } finally {
            taughtDepth--;
        }
        if (!handled && CommandEngine.isOnline(ctx)) {
            // The action words were not a known command shape - let
            // the brain map them, on a thread, then run that.
            final Context appCtx = ctx.getApplicationContext();
            new Thread(() -> {
                String cmd = CommandEngine.parseIntentCommand(appCtx, action);
                boolean ok = false;
                if (cmd != null) {
                    taughtDepth++;
                    try {
                        ok = CommandEngine.handle(appCtx, cmd, text ->
                                deliver(appCtx, text));
                    } finally {
                        taughtDepth--;
                    }
                }
                if (!ok) {
                    deliver(appCtx, loc(style,
                            "I could not do the taught action: " + action,
                            "শেখানো কাজটা করতে পারলাম না: " + action,
                            "सिखाया काम नहीं कर पाया: " + action,
                            "Shekhano kajta korte parlam na: " + action,
                            "Sikhaya kaam nahi kar paya: " + action));
                }
            }).start();
        } else if (!handled) {
            reply.say(loc(style,
                    "I could not do the taught action: " + action,
                    "শেখানো কাজটা করতে পারলাম না: " + action,
                    "सिखाया काम नहीं कर पाया: " + action,
                    "Shekhano kajta korte parlam na: " + action,
                    "Sikhaya kaam nahi kar paya: " + action));
        }
        return true;
    }

    /** Pure: turn the taught action into a command the engine
     *  knows. Future verbs become present ("পাঠাবে" -> "পাঠাও"),
     *  and a message-to-someone with no message body uses the
     *  trigger itself as the message ("বাড়ি যাচ্ছি" to Maa).
     *  WhatsApp stays typed-never-sent by the engine's own rule. */
    static String actionForExecution(String action, String trigger) {
        String a = action.trim();
        String low = a.toLowerCase(Locale.ENGLISH);
        // Message with no body: name + message verb only.
        Matcher m;
        m = Pattern.compile("^(.+?)(?:কে|রে)?\\s+(?:মেসেজ|whatsapp|হোয়াটসঅ্যাপ)\\s+(?:পাঠাবে|পাঠাও|পাঠিয়ে দেবে|পাঠিয়ে দাও|দেবে|করবে|করো)$")
                .matcher(a);
        if (m.find()) return "whatsapp " + m.group(1).trim() + " " + trigger;
        m = Pattern.compile("^(.+?)(?:কে|রে)?\\s+(?:sms|এসএমএস)\\s+(?:পাঠাবে|পাঠাও|দেবে|করবে|করো)$",
                Pattern.CASE_INSENSITIVE).matcher(a);
        if (m.find()) return "sms " + m.group(1).trim() + " " + trigger;
        m = Pattern.compile("^(.+?)\\s+को\\s+(?:मैसेज|whatsapp)\\s+(?:भेजो|भेजना|करो)$",
                Pattern.CASE_INSENSITIVE).matcher(a);
        if (m.find()) return "whatsapp " + m.group(1).trim() + " " + trigger;
        m = Pattern.compile("^(.+?)\\s+ko\\s+(?:message|whatsapp)\\s+(?:bhejo|bhejna|karo)$",
                Pattern.CASE_INSENSITIVE).matcher(a);
        if (m.find()) return "whatsapp " + m.group(1).trim() + " " + trigger;
        m = Pattern.compile("^(.+?)\\s+(?:ke|re)\\s+(?:message|whatsapp)\\s+(?:pathabe|pathao|debe|korbe|koro)$",
                Pattern.CASE_INSENSITIVE).matcher(a);
        if (m.find()) return "whatsapp " + m.group(1).trim() + " " + trigger;
        m = Pattern.compile("^(?i)(?:message|whatsapp)\\s+(\\S+)$").matcher(a);
        if (m.find()) return "whatsapp " + m.group(1).trim() + " " + trigger;
        m = Pattern.compile("^(?i)sms\\s+(\\S+)$").matcher(a);
        if (m.find()) return "sms " + m.group(1).trim() + " " + trigger;
        // Future -> present verb forms the engine already knows.
        String[][] verbs = {
                {"বন্ধ করে দেবে", "বন্ধ করো"}, {"বন্ধ করে দাও", "বন্ধ করো"},
                {"চালিয়ে দেবে", "চালাও"}, {"পাঠিয়ে দেবে", "পাঠাও"},
                {"পাঠাবে", "পাঠাও"}, {"করবে", "করো"}, {"দেবে", "দাও"},
                {"চালাবে", "চালাও"}, {"খুলবে", "খোলো"}, {"বলবে", "বলো"},
                {"শোনাবে", "শোনাও"}, {"জ্বালাবে", "চালাও"},
                {"pathabe", "pathao"}, {"korbe", "koro"}, {"debe", "dao"},
                {"chalabe", "chalao"}, {"khulbe", "kholo"},
                {"bhejega", "bhejo"}, {"karega", "karo"}};
        String out = a;
        for (String[] v : verbs) out = out.replace(v[0], v[1]);
        return out;
    }

    // ================= 2. habit learning =================

    /** Pure: command category from keywords, or null. Only the
     *  category is ever stored - never his words. */
    static String categorize(String text) {
        if (text == null) return null;
        String s = text.toLowerCase(Locale.ENGLISH);
        if (has(s, "খবর", "news", "headline", "खबर", "khobor",
                "khabar sunao", "khabar batao")) return "news";
        if (has(s, "আবহাওয়া", "weather", "मौसम", "abhawa", "mausam",
                "বৃষ্টি হবে")) return "weather";
        if (has(s, "কে কে মেসেজ", "মেসেজের সারাংশ", "who messaged",
                "message summary")) return "summary";
        if (has(s, "স্ক্রিনটা পড়ো", "স্ক্রিন পড়ো", "read screen",
                "screen poro", "स्क्रीन पढ़ो", "screen padho")) return "screen";
        if (has(s, "দিনটা সাজিয়ে", "plan my day", "আজকের দিন",
                "आज का दिन", "aaj ka din", "ajker din")) return "dayplan";
        if (has(s, "মিসড কল", "missed call", "मिस्ड कॉल")) return "missed";
        if (has(s, "ব্যাটারি", "battery", "बैटरी")) return "battery";
        if (has(s, "গান চালাও", "গান শোনাও", "play music", "play song",
                "गाना चलाओ", "गाना सुनाओ", "gaan chalao", "gaan shonao",
                "gaana chalao", "gaana sunao")) return "music";
        if (has(s, "রিমাইন্ডার", "মনে করিয়ে দিও", "remind me", "reminder",
                "याद दिला", "yaad dila", "mone koriye")) return "reminder";
        if (has(s, "মেসেজ পাঠাও", "মেসেজ করো", "whatsapp", "sms ",
                "मैसेज भेजो", "message pathao", "message bhejo")) return "message";
        if (has(s, "কল করো", "কল দাও", "call ", "कॉल करो",
                "call koro", "call karo")) return "call";
        return null;
    }

    /** Canonical command a habit "yes" runs. Call / message /
     *  reminder need a target, so those ask for it instead of
     *  guessing a person. */
    private static String canonicalFor(String cat) {
        switch (cat) {
            case "news": return "news";
            case "weather": return "weather";
            case "music": return "play music";
            case "screen": return "read screen";
            case "dayplan": return "plan my day";
            case "battery": return "battery";
            case "missed": return "missed call";
            case "summary": return "who messaged today";
            default: return null; // call / message / reminder: ask
        }
    }

    /** Verb phrase naming the habit, per style. */
    private static String categoryPhrase(String cat, int style) {
        switch (cat) {
            case "news": return loc(style, "listen to the news", "খবর শোনো",
                    "खबर सुनते हो", "khobor shono", "khabar sunte ho");
            case "weather": return loc(style, "check the weather", "আবহাওয়া দেখো",
                    "मौसम देखते हो", "abhawa dekho", "mausam dekhte ho");
            case "music": return loc(style, "play music", "গান শোনো",
                    "गाना सुनते हो", "gaan shono", "gaana sunte ho");
            case "screen": return loc(style, "have the screen read", "স্ক্রিন পড়াও",
                    "स्क्रीन पढ़वाते हो", "screen porao", "screen padhwate ho");
            case "dayplan": return loc(style, "hear your day plan", "দিনের পরিকল্পনা শোনো",
                    "दिन की योजना सुनते हो", "diner porikolpona shono",
                    "din ki yojana sunte ho");
            case "battery": return loc(style, "check the battery", "ব্যাটারি দেখো",
                    "बैटरी देखते हो", "battery dekho", "battery dekhte ho");
            case "missed": return loc(style, "check missed calls", "মিসড কল দেখো",
                    "मिस्ड कॉल देखते हो", "missed call dekho",
                    "missed call dekhte ho");
            case "summary": return loc(style, "hear the message summary",
                    "মেসেজের সারাংশ শোনো", "मैसेज का सारांश सुनते हो",
                    "message er sarangsho shono", "message ka saransh sunte ho");
            case "call": return loc(style, "make a call", "কল করো",
                    "कॉल करते हो", "call koro", "call karte ho");
            case "message": return loc(style, "send a message", "মেসেজ পাঠাও",
                    "मैसेज भेजते हो", "message pathao", "message bhejte ho");
            case "reminder": return loc(style, "set a reminder", "রিমাইন্ডার দাও",
                    "रिमाइंडर देते हो", "reminder dao", "reminder dete ho");
            default: return cat;
        }
    }

    private static void logHabit(Context ctx, String cat) {
        try {
            SharedPreferences p = pp(ctx);
            JSONArray arr;
            try { arr = new JSONArray(p.getString("habit_log", "[]")); }
            catch (Exception e) { arr = new JSONArray(); }
            Calendar now = Calendar.getInstance();
            String day = today();
            int hour = now.get(Calendar.HOUR_OF_DAY);
            // One entry per category per hour per day is enough.
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && cat.equals(o.optString("c"))
                        && day.equals(o.optString("d"))
                        && o.optInt("h") == hour) return;
            }
            JSONObject o = new JSONObject();
            o.put("c", cat);
            o.put("h", hour);
            o.put("d", day);
            arr.put(o);
            // Prune: keep ~60 days, cap 500 entries.
            String cutoff = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)
                    .format(new Date(System.currentTimeMillis() - 60L * 24 * 3600_000L));
            JSONArray keep = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e != null && e.optString("d").compareTo(cutoff) >= 0) keep.put(e);
            }
            while (keep.length() > 500) keep.remove(0);
            p.edit().putString("habit_log", keep.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** Strong habits: category -> usual hour. Same category on 4+
     *  distinct days within the same hour ±1. */
    private static Map<String, Integer> strongHabits(Context ctx) {
        Map<String, Integer> out = new LinkedHashMap<>();
        try {
            JSONArray arr = new JSONArray(pp(ctx).getString("habit_log", "[]"));
            // cat -> hour -> set of days
            Map<String, Map<Integer, Set<String>>> byCat = new HashMap<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String cat = o.optString("c");
                int h = o.optInt("h", -1);
                String d = o.optString("d");
                if (cat.isEmpty() || h < 0 || d.isEmpty()) continue;
                Map<Integer, Set<String>> byHour = byCat.get(cat);
                if (byHour == null) { byHour = new HashMap<>(); byCat.put(cat, byHour); }
                Set<String> days = byHour.get(h);
                if (days == null) { days = new HashSet<>(); byHour.put(h, days); }
                days.add(d);
            }
            for (Map.Entry<String, Map<Integer, Set<String>>> e : byCat.entrySet()) {
                int bestHour = -1, bestDays = 0;
                for (int h = 0; h < 24; h++) {
                    Set<String> days = new HashSet<>();
                    for (int hh = h - 1; hh <= h + 1; hh++) {
                        Set<String> s = e.getValue().get((hh + 24) % 24);
                        if (s != null) days.addAll(s);
                    }
                    if (days.size() > bestDays) { bestDays = days.size(); bestHour = h; }
                }
                if (bestDays >= 4) out.put(e.getKey(), bestHour);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static boolean didCategoryToday(Context ctx, String cat, int hour) {
        try {
            JSONArray arr = new JSONArray(pp(ctx).getString("habit_log", "[]"));
            String day = today();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && cat.equals(o.optString("c"))
                        && day.equals(o.optString("d"))
                        && Math.abs(o.optInt("h") - hour) <= 2) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private static boolean isHabitListAsk(String low) {
        return has(low, "আমার অভ্যাস", "অভ্যাস কী শিখেছো", "অভ্যাস কি শিখেছো",
                "কী অভ্যাস", "কি অভ্যাস", "amar obbhas", "obbhas ki",
                "my habits", "what habits", "habits have you learned",
                "मेरी आदत", "आदत क्या सीखी", "meri aadat", "aadat kya");
    }

    private static String hourText(int hour, int style) {
        int h12 = hour % 12 == 0 ? 12 : hour % 12;
        String ap = hour < 12 ? "AM" : "PM";
        return loc(style, h12 + " " + ap, h12 + "টা (" + ap + ")",
                h12 + " बजे (" + ap + ")", h12 + "ta (" + ap + ")",
                h12 + " baje (" + ap + ")");
    }

    private static void listHabits(Context ctx, int style,
                                   CommandEngine.Reply reply) {
        Map<String, Integer> habits = strongHabits(ctx);
        if (habits.isEmpty()) {
            reply.say(loc(style,
                    "I have not learned a habit yet. Do the same thing around the same time for a few days and I will learn it - I only note the kind of work and the time, never your words.",
                    "এখনো কোনো অভ্যাস শিখিনি। কয়েকদিন একই সময়ে একই কাজ করলেই শিখে যাবো — আমি শুধু কাজের ধরন আর সময়টা খেয়াল রাখি, তোমার কথা নয়।",
                    "अभी कोई आदत नहीं सीखी। कुछ दिन एक ही समय पर एक ही काम करोगे तो सीख जाऊँगा — मैं सिर्फ काम की किस्म और समय नोट करता हूँ, तुम्हारी बात नहीं।",
                    "Ekhono kono obbhas shikhini. Koyekdin eki somoye eki kaj korlei shikhe jabo — ami shudhu kajer dhoron ar somoyta kheyal rakhi, tomar kotha noy.",
                    "Abhi koi aadat nahi seekhi. Kuch din ek hi samay par ek hi kaam karoge to seekh jaunga — main sirf kaam ki kism aur samay note karta hoon, tumhari baat nahi."));
            return;
        }
        StringBuilder sb = new StringBuilder(loc(style,
                "Habits I have learned: ", "তোমার যে অভ্যাসগুলো শিখেছি: ",
                "तुम्हारी जो आदतें सीखी हैं: ", "Tomar je obbhasgulo shikhechhi: ",
                "Tumhari jo aadatein seekhi hain: "));
        boolean first = true;
        for (Map.Entry<String, Integer> e : habits.entrySet()) {
            if (!first) sb.append(" ");
            first = false;
            sb.append(loc(style,
                    "around " + hourText(e.getValue(), style) + " you "
                            + categoryPhrase(e.getKey(), style) + ".",
                    hourText(e.getValue(), style) + " নাগাদ তুমি "
                            + categoryPhrase(e.getKey(), style) + "।",
                    hourText(e.getValue(), style) + " के आसपास तुम "
                            + categoryPhrase(e.getKey(), style) + "।",
                    hourText(e.getValue(), style) + " nagad tumi "
                            + categoryPhrase(e.getKey(), style) + ".",
                    hourText(e.getValue(), style) + " ke aaspaas tum "
                            + categoryPhrase(e.getKey(), style) + "."));
        }
        reply.say(sb.toString());
    }

    /** Once a day at the habit's usual time, offer it: notification
     *  always, spoken when the app opens (speakNow). A pending offer
     *  made in the background is spoken on the next app open while
     *  it is still fresh. */
    public static void checkHabitOffer(Context ctx, boolean speakNow) {
        try {
            if (!jarvis(ctx).getBoolean("habit_learning", true)) return;
            SharedPreferences p = pp(ctx);
            long now = System.currentTimeMillis();
            // Fresh pending offer not yet spoken + app just opened:
            // say it now instead of making a second offer today.
            String pendingCat = p.getString("habit_pending_cat", "");
            if (!pendingCat.isEmpty()
                    && now < p.getLong("habit_pending_until", 0)) {
                if (speakNow && !p.getBoolean("habit_pending_spoken", false)) {
                    p.edit().putBoolean("habit_pending_spoken", true).apply();
                    deliver(ctx, offerText(pendingCat,
                            p.getInt("habit_pending_style", appStyle(ctx))));
                }
                return;
            }
            if (today().equals(p.getString("habit_offered_date", ""))) return;
            int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            if (hour >= 23 || hour < 7) return; // never nag at night
            Map<String, Integer> habits = strongHabits(ctx);
            for (Map.Entry<String, Integer> e : habits.entrySet()) {
                String cat = e.getKey();
                int usual = e.getValue();
                if (Math.abs(hour - usual) > 1) continue;
                if (now < p.getLong("habit_snooze_" + cat, 0)) continue;
                if (didCategoryToday(ctx, cat, hour)) continue;
                int style = appStyle(ctx);
                String text = offerText(cat, style);
                p.edit().putString("habit_offered_date", today())
                        .putString("habit_pending_cat", cat)
                        .putInt("habit_pending_style", style)
                        .putLong("habit_pending_until", now + 10 * 60_000L)
                        .putBoolean("habit_pending_spoken", speakNow)
                        .apply();
                notify(ctx, "Black Mask AI", text);
                if (speakNow) deliver(ctx, text);
                return; // max one suggestion a day
            }
        } catch (Exception ignored) {}
    }

    private static String offerText(String cat, int style) {
        return loc(style,
                "Every day around this time you " + categoryPhrase(cat, style)
                        + ". Shall I do it now? Say yes.",
                "রোজ এই সময়ে তুমি " + categoryPhrase(cat, style)
                        + " — আজও করবো? হ্যাঁ বললেই করছি।",
                "रोज़ इस समय तुम " + categoryPhrase(cat, style)
                        + " — आज भी करूँ? हाँ बोलते ही करता हूँ।",
                "Roj ei somoye tumi " + categoryPhrase(cat, style)
                        + " — ajo korbo? Hyan bollei korchhi.",
                "Roz is samay tum " + categoryPhrase(cat, style)
                        + " — aaj bhi karun? Haan bolte hi karta hoon.");
    }

    private static boolean isYesWord(String low) {
        String s = low.trim().replaceAll("[।.!?]+$", "").trim();
        return s.equals("হ্যাঁ") || s.equals("হ্যা") || s.equals("yes")
                || s.equals("ok") || s.equals("okay") || s.equals("ঠিক আছে")
                || s.equals("করো") || s.equals("শোনাও") || s.equals("হ্যাঁ করো")
                || s.equals("haan") || s.equals("ha") || s.equals("hyan")
                || s.equals("हाँ") || s.equals("हां") || s.equals("करो")
                || s.equals("सुनाओ") || s.equals("ji haan");
    }

    private static boolean isNoWord(String low) {
        String s = low.trim().replaceAll("[।.!?]+$", "").trim();
        return s.equals("না") || s.equals("no") || s.equals("nahi")
                || s.equals("नहीं") || s.equals("na") || s.equals("থাক")
                || s.equals("এখন না") || s.equals("পরে") || s.equals("thak")
                || s.equals("abhi nahi") || s.equals("baad mein");
    }

    private static boolean handleHabitPending(Context ctx, String raw,
                                              String low, int style,
                                              CommandEngine.Reply reply) {
        SharedPreferences p = pp(ctx);
        String cat = p.getString("habit_pending_cat", "");
        if (cat.isEmpty()) return false;
        if (System.currentTimeMillis() > p.getLong("habit_pending_until", 0)) {
            p.edit().remove("habit_pending_cat").apply();
            return false;
        }
        if (isYesWord(low)) {
            p.edit().remove("habit_pending_cat").apply();
            String canonical = canonicalFor(cat);
            if (canonical == null) {
                reply.say(loc(style,
                        cat.equals("call") ? "Whom shall I call? Say the name."
                                : cat.equals("message")
                                        ? "Whom shall I message, and what shall I write?"
                                        : "What reminder shall I set, and for when?",
                        cat.equals("call") ? "কাকে কল করবো? নামটা বলো।"
                                : cat.equals("message")
                                        ? "কাকে মেসেজ পাঠাবো, আর কী লিখবো?"
                                        : "কীসের রিমাইন্ডার দেবো, আর কখন?",
                        cat.equals("call") ? "किसे कॉल करूँ? नाम बताओ।"
                                : cat.equals("message")
                                        ? "किसे मैसेज भेजूँ, और क्या लिखूँ?"
                                        : "किसका रिमाइंडर दूँ, और कब?",
                        cat.equals("call") ? "Kake call korbo? Namta bolo."
                                : cat.equals("message")
                                        ? "Kake message pathabo, ar ki likhbo?"
                                        : "Kiser reminder debo, ar kokhon?",
                        cat.equals("call") ? "Kise call karun? Naam batao."
                                : cat.equals("message")
                                        ? "Kise message bhejun, aur kya likhun?"
                                        : "Kiska reminder dun, aur kab?"));
                return true;
            }
            taughtDepth++; // the offer execution is not a new habit log
            try {
                CommandEngine.handle(ctx, canonical, reply);
            } finally {
                taughtDepth--;
            }
            return true;
        }
        if (isNoWord(low)) {
            p.edit().remove("habit_pending_cat")
                    .putLong("habit_snooze_" + cat,
                            System.currentTimeMillis() + 7L * 24 * 3600_000L)
                    .apply();
            reply.say(loc(style,
                    "Okay, I will not ask about this for 7 days.",
                    "ঠিক আছে, ৭ দিন এটা নিয়ে আর জিজ্ঞেস করবো না।",
                    "ठीक है, 7 दिन इसके बारे में नहीं पूछूँगा।",
                    "Thik ache, 7 din eta niye ar jiggesh korbo na.",
                    "Thik hai, 7 din iske baare mein nahi poochunga."));
            return true;
        }
        return false;
    }

    // ================= 5. phone guardian =================

    /** Proactive phone alerts. Called on app open, from the
     *  service's periodic check, and on battery changes. Each level
     *  alerts once per charge cycle / day; quiet hours are
     *  notification-only. Never crashes when the service is off. */
    public static void checkGuardian(Context ctx) {
        try {
            if (!jarvis(ctx).getBoolean("phone_guardian", true)) return;
            SharedPreferences p = pp(ctx);
            int style = appStyle(ctx);

            // Battery 20% / 10%, once per level per charge cycle.
            Intent bi = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
                if (level >= 0 && scale > 0) {
                    int pct = level * 100 / scale;
                    SharedPreferences.Editor ed = p.edit();
                    if (charging || pct > 25) ed.putBoolean("guard_batt20", false);
                    if (charging || pct > 15) ed.putBoolean("guard_batt10", false);
                    ed.apply();
                    if (!charging && pct <= 10 && !p.getBoolean("guard_batt10", false)) {
                        p.edit().putBoolean("guard_batt10", true)
                                .putBoolean("guard_batt20", true).apply();
                        guardianAlert(ctx, loc(style,
                                "Battery is only " + pct + "%! Charge the phone now, or it may switch off.",
                                "ব্যাটারি মাত্র " + pct + "%! এখনই চার্জে দাও, না হলে ফোন বন্ধ হয়ে যেতে পারে।",
                                "बैटरी सिर्फ " + pct + "% है! अभी चार्ज पर लगाओ, नहीं तो फोन बंद हो सकता है।",
                                "Battery matro " + pct + "%! Ekhoni charge e dao, na hole phone bondho hoye jete pare.",
                                "Battery sirf " + pct + "% hai! Abhi charge par lagao, nahi to phone band ho sakta hai."));
                    } else if (!charging && pct <= 20
                            && !p.getBoolean("guard_batt20", false)) {
                        p.edit().putBoolean("guard_batt20", true).apply();
                        guardianAlert(ctx, loc(style,
                                "Battery is " + pct + "%. Put the phone on charge when you can.",
                                "ব্যাটারি " + pct + "% হয়ে গেছে। সুযোগ পেলেই চার্জে দিও।",
                                "बैटरी " + pct + "% हो गई है। मौका मिलते ही चार्ज पर लगा देना।",
                                "Battery " + pct + "% hoye geche. Sujog pelei charge e dio.",
                                "Battery " + pct + "% ho gayi hai. Mauka milte hi charge par laga dena."));
                    }
                }
            }

            // Storage under 1GB / 500MB, once per level per day.
            try {
                StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
                long free = fs.getAvailableBytes();
                String day = today();
                if (free < 500L * 1024 * 1024
                        && !day.equals(p.getString("guard_store2_date", ""))) {
                    p.edit().putString("guard_store2_date", day)
                            .putString("guard_store1_date", day).apply();
                    guardianAlert(ctx, loc(style,
                            "Phone storage is almost full - less than 500 MB free. Delete some big videos or apps.",
                            "ফোনের জায়গা প্রায় শেষ — ৫০০ MB-এরও কম খালি আছে। বড় ভিডিও বা অ্যাপ কিছু মুছে দাও।",
                            "फोन की जगह लगभग खत्म है — 500 MB से भी कम खाली है। कुछ बड़े वीडियो या ऐप हटा दो।",
                            "Phone er jayga pray shesh — 500 MB er o kom khali ache. Boro video ba app kichhu muchhe dao.",
                            "Phone ki jagah lagbhag khatm hai — 500 MB se bhi kam khali hai. Kuch bade video ya app hata do."));
                } else if (free < 1024L * 1024 * 1024
                        && !day.equals(p.getString("guard_store1_date", ""))) {
                    p.edit().putString("guard_store1_date", day).apply();
                    guardianAlert(ctx, loc(style,
                            "Phone storage is low - less than 1 GB free.",
                            "ফোনের জায়গা কমে গেছে — ১ GB-এর কম খালি আছে।",
                            "फोन की जगह कम हो गई है — 1 GB से कम खाली है।",
                            "Phone er jayga kome geche — 1 GB er kom khali ache.",
                            "Phone ki jagah kam ho gayi hai — 1 GB se kam khali hai."));
                }
            } catch (Exception ignored) {}

            // Mobile data today over ~1GB - only when Android lets
            // the app read it without special permission; otherwise
            // skip quietly (no nagging for usage access).
            try {
                String day = today();
                if (!day.equals(p.getString("guard_data_date", ""))
                        && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    NetworkStatsManager nsm = (NetworkStatsManager)
                            ctx.getSystemService(Context.NETWORK_STATS_SERVICE);
                    if (nsm != null) {
                        Calendar start = Calendar.getInstance();
                        start.set(Calendar.HOUR_OF_DAY, 0);
                        start.set(Calendar.MINUTE, 0);
                        start.set(Calendar.SECOND, 0);
                        start.set(Calendar.MILLISECOND, 0);
                        NetworkStats.Bucket bucket = nsm.querySummaryForDevice(
                                ConnectivityManager.TYPE_MOBILE, null,
                                start.getTimeInMillis(), System.currentTimeMillis());
                        long bytes = bucket.getRxBytes() + bucket.getTxBytes();
                        if (bytes > 1024L * 1024 * 1024) {
                            p.edit().putString("guard_data_date", day).apply();
                            long mb = bytes / (1024 * 1024);
                            guardianAlert(ctx, loc(style,
                                    "Mobile data today is already about " + mb + " MB - more than 1 GB. Watch your data pack.",
                                    "আজ মোবাইল ডেটা ইতিমধ্যে প্রায় " + mb + " MB খরচ হয়েছে — ১ GB-এর বেশি। ডেটা প্যাকটা খেয়াল রেখো।",
                                    "आज मोबाइल डेटा पहले ही करीब " + mb + " MB खर्च हो गया है — 1 GB से ज़्यादा। डेटा पैक का ध्यान रखो।",
                                    "Aaj mobile data itimodhye pray " + mb + " MB khoroch hoyeche — 1 GB er beshi. Data pack-ta kheyal rekho.",
                                    "Aaj mobile data pehle hi kareeb " + mb + " MB kharch ho gaya hai — 1 GB se zyada. Data pack ka dhyan rakho."));
                        }
                    }
                }
            } catch (Exception ignored) {}
        } catch (Exception ignored) {}
    }

    private static void guardianAlert(Context ctx, String text) {
        notify(ctx, "Black Mask AI — guardian", text);
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (hour >= 23 || hour < 7) return; // quiet hours: no speech
        deliver(ctx, text);
    }

    private static void notify(Context ctx, String title, String text) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(new NotificationChannel(
                        "guardian", "Phone guardian",
                        NotificationManager.IMPORTANCE_HIGH));
            }
            Intent open = new Intent(ctx, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, "guardian")
                    : new Notification.Builder(ctx);
            nm.notify((int) (System.currentTimeMillis() % 100000),
                    b.setContentTitle(title).setContentText(text)
                            .setStyle(new Notification.BigTextStyle().bigText(text))
                            .setSmallIcon(android.R.drawable.ic_dialog_alert)
                            .setContentIntent(pi).setAutoCancel(true).build());
        } catch (Exception ignored) {}
    }

    // ================= 6. all-message summary =================

    /** Pure: OTP / bank / password style text that must never be
     *  stored or spoken in a summary. */
    static boolean isSensitiveMessage(String text) {
        if (text == null) return false;
        String s = text.toLowerCase(Locale.ENGLISH);
        if (has(s, "otp", "one time password", "verification code",
                "verify code", "password", "passwd", "পাসওয়ার্ড",
                "पासवर्ड", "bank", "ব্যাংক", "बैंक", "debit", "credit",
                "debited", "credited", "টাকা কাটা", "টাকা জমা",
                "account balance", "ব্যালেন্স", "pin is", "your pin",
                "do not share", "কাউকে বলবেন না", "किसी को न बताएं")) return true;
        // A bare 4-8 digit code with code-ish words around it.
        if (Pattern.compile("\\b\\d{4,8}\\b").matcher(s).find()
                && has(s, "code", "কোড", "कोड", "verify", "login",
                        "transaction", "txn", "rs.", "rs ", "inr", "₹", "টাকা")) {
            return true;
        }
        return false;
    }

    /** Record one incoming notification for today's summary.
     *  Called by the notification service for every app except our
     *  own and the system. Sensitive text is never stored. */
    public static void recordMessage(Context ctx, String pkg,
                                     String sender, String text) {
        try {
            if (pkg == null || sender == null || text == null) return;
            if (pkg.equals(ctx.getPackageName())) return;
            if (pkg.equals("android") || pkg.equals("com.android.systemui")
                    || pkg.equals("com.android.settings")) return;
            String snd = sender.trim();
            String txt = text.trim();
            if (snd.isEmpty() || txt.isEmpty()) return;
            if (snd.contains("Black Mask")) return;
            boolean hidden = isSensitiveMessage(txt) || isSensitiveMessage(snd);
            String stored = hidden ? "[লুকানো]"
                    : txt.length() > 160 ? txt.substring(0, 160) : txt;
            String app = appLabel(ctx, pkg);
            synchronized (BrainStrong.class) {
                SharedPreferences p = pp(ctx);
                JSONObject day;
                try { day = new JSONObject(p.getString("msg_today", "{}")); }
                catch (Exception e) { day = new JSONObject(); }
                if (!today().equals(day.optString("date"))) {
                    day = new JSONObject();
                    day.put("date", today());
                    day.put("items", new JSONArray());
                }
                JSONArray items = day.optJSONArray("items");
                if (items == null) { items = new JSONArray(); day.put("items", items); }
                long now = System.currentTimeMillis();
                // Dedupe re-posts: same app+sender+text within 5 min.
                for (int i = items.length() - 1; i >= 0 && i >= items.length() - 20; i--) {
                    JSONObject o = items.optJSONObject(i);
                    if (o != null && pkg.equals(o.optString("pkg"))
                            && snd.equals(o.optString("sender"))
                            && stored.equals(o.optString("text"))
                            && now - o.optLong("time") < 5 * 60_000L) return;
                }
                JSONObject o = new JSONObject();
                o.put("pkg", pkg);
                o.put("app", app);
                o.put("sender", snd.length() > 60 ? snd.substring(0, 60) : snd);
                o.put("text", stored);
                o.put("hidden", hidden);
                o.put("time", now);
                items.put(o);
                while (items.length() > 200) items.remove(0);
                p.edit().putString("msg_today", day.toString()).apply();
            }
        } catch (Exception ignored) {}
    }

    private static String appLabel(Context ctx, String pkg) {
        try {
            CharSequence label = ctx.getPackageManager()
                    .getApplicationLabel(ctx.getPackageManager()
                            .getApplicationInfo(pkg, 0));
            if (label != null && label.length() > 0) return label.toString();
        } catch (Exception ignored) {}
        int dot = pkg.lastIndexOf('.');
        return dot >= 0 ? pkg.substring(dot + 1) : pkg;
    }

    private static boolean isSummaryAsk(String low) {
        if (low.equals("who messaged today")) return true;
        return has(low, "কে কে মেসেজ করেছে", "কে কে মেসেজ করলো",
                "আজ কে মেসেজ", "মেসেজের সারাংশ", "মেসেজ সারাংশ",
                "আজকের মেসেজের সারাংশ", "সব মেসেজের সারাংশ",
                "ke ke message koreche", "aj ke ke message",
                "message er sarangsho", "who messaged", "message summary",
                "messages summary", "किसने मैसेज किया", "मैसेज का सारांश",
                "आज किसने मैसेज", "kisne message kiya",
                "message ka saransh", "aaj kisne message");
    }

    private static void messageSummary(final Context ctx, final int style,
                                       CommandEngine.Reply reply) {
        JSONArray items = todayItems(ctx);
        if (items.length() == 0) {
            reply.say(loc(style,
                    "No message has come today yet. (I can only summarise messages whose notifications I saw - notification access must be on.)",
                    "আজ এখনো কোনো মেসেজ আসেনি। (যে মেসেজের notification আমি দেখেছি শুধু সেগুলোরই সারাংশ বলতে পারি — notification access চালু থাকতে হবে।)",
                    "आज अभी कोई मैसेज नहीं आया। (जिन मैसेज के notification मैंने देखे, सिर्फ उन्हीं का सारांश बता सकता हूँ — notification access चालू होना चाहिए।)",
                    "Aaj ekhono kono message aseni. (Je message er notification ami dekhechhi shudhu segulori sarangsho bolte pari — notification access chalu thakte hobe.)",
                    "Aaj abhi koi message nahi aaya. (Jin message ke notification maine dekhe, sirf unhi ka saransh bata sakta hoon — notification access chalu hona chahiye.)"));
            return;
        }
        final String plain = plainSummary(items, style);
        if (!CommandEngine.isOnline(ctx)) {
            reply.say(plain);
            return;
        }
        reply.say(loc(style, "Making today's message summary...",
                "আজকের মেসেজের সারাংশ বানাচ্ছি...",
                "आज के मैसेज का सारांश बना रहा हूँ...",
                "Ajker message er sarangsho banachhi...",
                "Aaj ke message ka saransh bana raha hoon..."));
        final Context appCtx = ctx.getApplicationContext();
        final String grouped = groupedText(items);
        new Thread(() -> {
            String prompt = "Below are today's incoming phone messages, grouped by sender. "
                    + "Entries marked [hidden] are OTP/bank/password type messages whose text "
                    + "was deliberately hidden - mention only that such hidden messages came, "
                    + "never guess their contents. Summarise who messaged and what about, "
                    + "grouped by sender, short and clear, only from this data - never invent. "
                    + "Reply in " + CommandEngine.stylePromptName(style) + ".\n\n" + grouped;
            String ans = CommandEngine.aiChatReply(appCtx, prompt);
            if (ans != null && !ans.trim().isEmpty()) deliver(appCtx, ans.trim());
            else deliver(appCtx, plain);
        }).start();
    }

    private static JSONArray todayItems(Context ctx) {
        try {
            JSONObject day = new JSONObject(pp(ctx).getString("msg_today", "{}"));
            if (!today().equals(day.optString("date"))) return new JSONArray();
            JSONArray items = day.optJSONArray("items");
            return items == null ? new JSONArray() : items;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** Grouped plain text for the AI prompt (already masked). */
    private static String groupedText(JSONArray items) {
        Map<String, List<JSONObject>> bySender = groupBySender(items);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<JSONObject>> e : bySender.entrySet()) {
            sb.append(e.getKey()).append(" (")
                    .append(e.getValue().size()).append("):\n");
            for (JSONObject o : e.getValue()) {
                sb.append("- [").append(o.optString("app")).append("] ");
                sb.append(o.optBoolean("hidden") ? "[hidden]"
                        : o.optString("text")).append("\n");
            }
        }
        String s = sb.toString();
        return s.length() > 4000 ? s.substring(s.length() - 4000) : s;
    }

    private static Map<String, List<JSONObject>> groupBySender(JSONArray items) {
        Map<String, List<JSONObject>> bySender = new LinkedHashMap<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            String sender = o.optString("sender");
            List<JSONObject> list = bySender.get(sender);
            if (list == null) { list = new ArrayList<>(); bySender.put(sender, list); }
            list.add(o);
        }
        return bySender;
    }

    /** Offline / no-AI summary: plain grouped list. */
    private static String plainSummary(JSONArray items, int style) {
        Map<String, List<JSONObject>> bySender = groupBySender(items);
        int hiddenCount = 0;
        StringBuilder sb = new StringBuilder();
        sb.append(loc(style,
                "Today " + items.length() + " messages came. ",
                "আজ মোট " + items.length() + "টা মেসেজ এসেছে। ",
                "आज कुल " + items.length() + " मैसेज आए। ",
                "Aaj mot " + items.length() + "ta message esechhe. ",
                "Aaj kul " + items.length() + " message aaye. "));
        for (Map.Entry<String, List<JSONObject>> e : bySender.entrySet()) {
            List<JSONObject> list = e.getValue();
            String app = list.get(0).optString("app");
            sb.append(e.getKey());
            if (!app.isEmpty()) sb.append(" (").append(app).append(")");
            sb.append(" ").append(list.size()).append(loc(style,
                    list.size() == 1 ? " message" : " messages",
                    "টা", " मैसेज", "ta", " message"));
            int shown = 0;
            for (JSONObject o : list) {
                if (o.optBoolean("hidden")) { hiddenCount++; continue; }
                if (shown >= 3) continue;
                String t = o.optString("text");
                if (t.length() > 80) t = t.substring(0, 80) + "…";
                sb.append(shown == 0 ? ": " : "; ").append(t);
                shown++;
            }
            sb.append("। ");
        }
        if (hiddenCount > 0) {
            sb.append(loc(style,
                    hiddenCount + " hidden OTP/bank type messages also came - I never read those out.",
                    hiddenCount + "টা লুকানো OTP/ব্যাংক ধরনের মেসেজও এসেছে — সেগুলো আমি কখনো পড়ে শোনাই না।",
                    hiddenCount + " छिपे OTP/बैंक वाले मैसेज भी आए — वे मैं कभी पढ़कर नहीं सुनाता।",
                    hiddenCount + "ta lukano OTP/bank dhoroner message o esechhe — segulo ami kokhono pore shonai na.",
                    hiddenCount + " chhipe OTP/bank wale message bhi aaye — ve main kabhi padhkar nahi sunata."));
        }
        return sb.toString().trim();
    }
}
