package com.blackmask.jarvis;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.BatteryManager;
import android.os.Build;
import android.provider.CallLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Advanced brain pieces (v4.9.73, Arif's pick: the three half-done
 * ones, made advanced). Separate file so one bug cannot break others.
 *
 * 3. SCHEDULED PLAN: "কাল সকাল ৬টায় জাগিয়ে আবহাওয়া বলো আর
 *    রহিমকে মেসেজ পাঠাও" is parsed (AI when online, local patterns
 *    offline) into timed steps, stored in prefs, read back for
 *    confirmation, and executed step by step at the time via
 *    AlarmManager + PlanReceiver. SMS steps send; a WhatsApp step
 *    becomes a notification + spoken prompt (WhatsApp never
 *    auto-sends - standing rule). Failed steps are reported.
 *    "আমার পরিকল্পনা কী আছে" lists, "পরিকল্পনা বাতিল করো" cancels,
 *    BootReceiver re-arms after reboot.
 * 4. CONVERSATION RECALL: "গতকাল কী বলেছিলাম / আগে বাইক নিয়ে কী
 *    বলেছিলাম" searches chat_history (new lines carry date stamps,
 *    old lines still readable) + memories. AI answers ONLY from the
 *    found excerpts; nothing found is said plainly, never invented.
 *    Offline reads the matching excerpts back trimmed.
 * 7. DAY PLAN: "আজকের দিনটা সাজিয়ে দাও" combines weather, today's
 *    plans + reminders, today's date-events from smart memory,
 *    missed calls, message counts/senders, battery - AI weaves a
 *    short spoken plan, offline is a plain list. The morning
 *    briefing uses the same composition.
 */
public class BrainAdvance {

    private static SharedPreferences pp(Context ctx) {
        return ctx.getSharedPreferences("plans", Context.MODE_PRIVATE);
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

    /** Bengali/Devanagari digits -> 0-9, lowercased copy for matching. */
    static String plainDigits(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u09E6' && c <= '\u09EF') sb.append((char) ('0' + c - '\u09E6'));
            else if (c >= '\u0966' && c <= '\u096F') sb.append((char) ('0' + c - '\u0966'));
            else sb.append(c);
        }
        return sb.toString();
    }

    // ================= entry point =================

    /** Returns true if this utterance was a plan / recall / day-plan
     *  ask. Called from CommandEngine.handle before multi-step, so a
     *  plan's "আর" is never split into immediate steps. */
    public static boolean handle(Context ctx, String text, int lang,
                                 CommandEngine.Reply reply) {
        if (text == null) return false;
        String raw = text.trim();
        String low = plainDigits(raw).toLowerCase(Locale.ENGLISH);
        int style = CommandEngine.detectStyle(raw, lang);

        if (isPlanListAsk(low)) { listPlans(ctx, style, reply); return true; }
        if (isPlanCancelAsk(low)) { cancelPlans(ctx, style, reply); return true; }
        if (isDayPlanAsk(low)) { dayPlan(ctx, style, reply); return true; }
        if (isRecallAsk(low)) { recall(ctx, raw, low, style, reply); return true; }
        if (isPlanAsk(low)) { createPlan(ctx, raw, low, style, reply); return true; }
        return false;
    }

    // ================= detection =================

    private static boolean has(String s, String... words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    private static boolean isPlanListAsk(String low) {
        return has(low, "আমার পরিকল্পনা কী", "আমার পরিকল্পনা কি", "পরিকল্পনা কী আছে",
                "পরিকল্পনা কি আছে", "কী পরিকল্পনা আছে", "কি পরিকল্পনা আছে",
                "amar porikolpona", "porikolpona ki ache", "my plans",
                "what is my plan", "what plans", "show my plan",
                "मेरी योजना", "योजना क्या है", "meri yojana");
    }

    private static boolean isPlanCancelAsk(String low) {
        return has(low, "পরিকল্পনা বাতিল", "পরিকল্পনা মুছে", "porikolpona batil",
                "cancel plan", "cancel my plan", "योजना रद्द", "yojana radd");
    }

    private static boolean isDayPlanAsk(String low) {
        return has(low, "দিনটা সাজিয়ে", "দিন সাজিয়ে", "আজকের দিন", "আজ কী কী আছে",
                "আজ কি কি আছে", "আজকে কী কী", "dinta sajiye", "ajker din",
                "aj ki ki ache", "plan my day", "today's plan", "todays plan",
                "what do i have today", "आज का दिन", "आज क्या क्या है",
                "aaj ka din", "aaj kya kya hai")
                && !has(low, "আবহাওয়া", "weather", "मौसम");
    }

    private static boolean isRecallAsk(String low) {
        if (has(low, "what did i say", "what did i tell", "did i say",
                "গতকাল কী বলেছিলাম", "গতকাল কি বলেছিলাম", "কী বলেছিলাম",
                "কি বলেছিলাম", "কী বলেছি", "আগে কী বল", "আগে কি বল",
                "আগের কথা", "কথা মনে আছে", "ki bolechilam", "ki bolechi",
                "gotokal ki", "ager kotha", "क्या कहा था", "क्या बोला था",
                "kya kaha tha", "kya bola tha", "पहले क्या कहा")) return true;
        // "আগে বাইক নিয়ে কী বলেছিলাম" - topic between আগে and বলেছিলাম.
        return (low.contains("আগে") || low.contains("গতকাল") || low.contains("age ")
                || low.contains("gotokal") || low.contains("पहले"))
                && has(low, "বলেছিলাম", "বলেছি", "bolechilam", "bolechi",
                        "कहा था", "बोला था", "kaha tha", "bola tha");
    }

    /** A scheduled plan: a future time + more than one action, or an
     *  explicit পরিকল্পনা/plan word with a time. A single reminder or
     *  alarm stays with the existing branches. */
    private static boolean isPlanAsk(String low) {
        if (low.startsWith("plan ")) return true;
        boolean future = has(low, "কাল", "পরশু", "আজ রাতে", "আজ সন্ধ্যায়",
                "আজ বিকেলে", "tomorrow", "tonight", "kal sokal", "kal subah",
                "कल सुबह", "कल", "परसों", "aaj raat", "aj rate");
        boolean time = Pattern.compile("\\d{1,2}\\s*(টা|টায়|টার|:|am|pm|baje|বাজে|बजे)")
                .matcher(low).find()
                || has(low, "সকাল", "বিকেল", "সন্ধ্যা", "রাতে", "morning",
                        "evening", "सुबह", "शाम", "रात");
        boolean multi = has(low, " আর ", " এবং ", " তারপর ", " and ", " then ",
                " और ", " फिर ", " ar ", " ebong ");
        if (!multi) {
            // "কাল সকাল ৬টায় জাগিয়ে আবহাওয়া বলো" has no connector
            // word but two actions - count action groups.
            int groups = 0;
            if (has(low, "জাগিয়ে", "জাগাও", "wake", "जगाओ", "jagiye")) groups++;
            if (has(low, "আবহাওয়া", "weather", "मौसम", "abhawa")) groups++;
            if (has(low, "মেসেজ", "message", "sms", "मैसेज")) groups++;
            if (has(low, "কল কর", "call", "कॉल")) groups++;
            if (has(low, "খবর", "news", "खबर")) groups++;
            if (has(low, "মনে করিয়ে", "remind", "याद दिला")) groups++;
            multi = groups >= 2;
        }
        boolean planWord = has(low, "পরিকল্পনা", "porikolpona", "plan",
                "योजना", "yojana");
        boolean action = has(low, "জাগিয়ে", "জাগাও", "আবহাওয়া", "মেসেজ পাঠ",
                "sms", "কল কর", "মনে করিয়ে", "বলো", "বলবে", "wake",
                "weather", "message", "call", "remind", "जगाओ", "मौसम",
                "मैसेज", "कॉल");
        if (planWord && time && action) return true;
        return future && time && multi && action;
    }

    // ================= 3. scheduled plan =================

    private static JSONArray loadPlans(Context ctx) {
        try {
            String s = pp(ctx).getString("all", "[]");
            return new JSONArray(s);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void savePlans(Context ctx, JSONArray plans) {
        pp(ctx).edit().putString("all", plans.toString()).commit();
    }

    private static void createPlan(final Context ctx, final String raw,
                                   final String low, final int style,
                                   final CommandEngine.Reply reply) {
        reply.say(loc(style, "Let me make the plan...",
                "পরিকল্পনাটা সাজাচ্ছি...", "योजना बना रहा हूँ...",
                "Porikolponata sajachhi...", "Yojana bana raha hoon..."));
        new Thread(() -> {
            JSONObject plan = null;
            if (CommandEngine.isOnline(ctx)) plan = parsePlanAi(ctx, raw);
            if (plan == null) plan = parsePlanLocal(raw, low);
            if (plan == null) {
                deliver(ctx, loc(style,
                        "I could not understand the plan time. Say it like: tomorrow at 6 am wake me and tell the weather.",
                        "পরিকল্পনার সময়টা বুঝতে পারলাম না। এভাবে বলো: কাল সকাল ৬টায় জাগিয়ে আবহাওয়া বলো।",
                        "योजना का समय समझ नहीं पाया। ऐसे बोलो: कल सुबह 6 बजे जगाओ और मौसम बताओ।",
                        "Porikolponar somoyta bujhte parlam na. Ebhabe bolo: kal sokal 6tay jagiye abhawa bolo.",
                        "Yojana ka samay samajh nahi paya. Aise bolo: kal subah 6 baje jagao aur mausam batao."));
                return;
            }
            try {
                plan.put("id", System.currentTimeMillis());
                plan.put("created", System.currentTimeMillis());
                plan.put("style", style);
                plan.put("original", raw);
                JSONArray plans = loadPlans(ctx);
                // Drop long-finished plans so the list stays small.
                JSONArray keep = new JSONArray();
                long cutoff = System.currentTimeMillis() - 7L * 24 * 3600_000L;
                for (int i = 0; i < plans.length(); i++) {
                    JSONObject p = plans.optJSONObject(i);
                    if (p != null && p.optLong("trigger") > cutoff) keep.put(p);
                }
                keep.put(plan);
                savePlans(ctx, keep);
                armPlan(ctx, plan);
                String readback = planReadback(plan, style);
                if (!exactAlarmAllowed(ctx)) {
                    // Graceful grant request, once per plan creation:
                    // open the exact-alarm settings page and say why.
                    // The wake step still fires exactly without it.
                    readback += loc(style,
                            " One thing: allow exact alarms on the page I opened, so every step happens on time. The wake alarm works even without it, and Live Talk does not need to stay on.",
                            " একটা কথা: যে পেজটা খুললাম সেখানে exact alarm-এর অনুমতি দাও, তাহলে প্রতিটা কাজ ঠিক সময়ে হবে। জাগানোর অ্যালার্ম অনুমতি ছাড়াও বাজবে, আর Live Talk চালু রাখতে হবে না।",
                            " एक बात: जो पेज खोला है वहाँ exact alarm की अनुमति दो, ताकि हर काम ठीक समय पर हो। जगाने का अलार्म बिना अनुमति भी बजेगा, और Live Talk चालू रखना ज़रूरी नहीं।",
                            " Ekta kotha: je page-ta khullam sekhane exact alarm-er onumoti dao, tahole protita kaj thik somoye hobe. Jaganor alarm onumoti chharao bajbe, ar Live Talk chalu rakhte hobe na.",
                            " Ek baat: jo page khola hai wahan exact alarm ki anumati do, taaki har kaam thik samay par ho. Jagane ka alarm bina anumati bhi bajega, aur Live Talk chalu rakhna zaroori nahi.");
                    openExactAlarmSettings(ctx);
                }
                deliver(ctx, readback);
            } catch (Exception e) {
                deliver(ctx, loc(style, "The plan could not be saved.",
                        "পরিকল্পনাটা সেভ করা গেল না।", "योजना सेव नहीं हो पाई।",
                        "Porikolponata save kora gelo na.",
                        "Yojana save nahi ho payi."));
            }
        }).start();
    }

    /** AI parse: JSON steps with canonical commands handle() knows. */
    private static JSONObject parsePlanAi(Context ctx, String raw) {
        try {
            Calendar now = Calendar.getInstance();
            String nowStr = new SimpleDateFormat("yyyy-MM-dd HH:mm EEEE",
                    Locale.ENGLISH).format(now.getTime());
            String prompt = "Turn this spoken request into a scheduled plan. "
                    + "Now is " + nowStr + " (Asia/Kolkata). Reply with ONLY JSON: "
                    + "{\"trigger\":\"yyyy-MM-dd HH:mm\",\"steps\":[{\"offset_min\":0,"
                    + "\"cmd\":\"...\",\"say\":\"...\"}]}. "
                    + "cmd must be one of these exact forms: wake (wake the user with alarm), "
                    + "weather, news, say <words to speak>, sms <name> <message>, "
                    + "whatsapp <name> <message>, call <name>, flashlight on, flashlight off, "
                    + "open <app>, remind <thing>. "
                    + "say = a short description of that step in the SAME language/script the user used. "
                    + "offset_min = minutes after trigger (0 unless the user said a later time for that step). "
                    + "If no clear future time, reply {\"trigger\":\"\",\"steps\":[]}. "
                    + "User said: \"" + raw + "\"";
            String out = CommandEngine.aiChatReply(ctx, prompt);
            if (out == null) return null;
            int a = out.indexOf('{'), b = out.lastIndexOf('}');
            if (a < 0 || b <= a) return null;
            JSONObject j = new JSONObject(out.substring(a, b + 1));
            String trig = j.optString("trigger", "").trim();
            JSONArray steps = j.optJSONArray("steps");
            if (trig.isEmpty() || steps == null || steps.length() == 0) return null;
            long when = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH)
                    .parse(trig).getTime();
            if (when <= System.currentTimeMillis() - 60_000L) return null;
            JSONArray clean = cleanSteps(steps);
            if (clean.length() == 0) return null;
            JSONObject plan = new JSONObject();
            plan.put("trigger", when);
            plan.put("steps", clean);
            return plan;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONArray cleanSteps(JSONArray steps) throws Exception {
        JSONArray clean = new JSONArray();
        for (int i = 0; i < steps.length() && clean.length() < 6; i++) {
            JSONObject s = steps.optJSONObject(i);
            if (s == null) continue;
            String cmd = s.optString("cmd", "").trim();
            if (cmd.isEmpty() || cmd.length() > 200) continue;
            JSONObject c = new JSONObject();
            c.put("cmd", cmd);
            c.put("say", s.optString("say", cmd).trim());
            c.put("offset_min", Math.max(0, Math.min(24 * 60, s.optInt("offset_min", 0))));
            c.put("done", false);
            c.put("result", "");
            clean.put(c);
        }
        return clean;
    }

    /** Offline/simple parse: day word + time + split actions. */
    static JSONObject parsePlanLocal(String raw, String lowIn) {
        try {
            String low = plainDigits(lowIn);
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (has(low, "পরশু", "परसों", "day after tomorrow")) cal.add(Calendar.DAY_OF_YEAR, 2);
            else if (has(low, "কাল", "कल", "tomorrow", "kal ")) cal.add(Calendar.DAY_OF_YEAR, 1);

            int hour = -1, min = 0;
            Matcher hm = Pattern.compile("(\\d{1,2})\\s*[:.]\\s*(\\d{2})").matcher(low);
            Matcher tm = Pattern.compile("(\\d{1,2})\\s*(টা|টায়|টার|baje|বাজে|बजे|am|pm)")
                    .matcher(low);
            if (hm.find()) {
                hour = Integer.parseInt(hm.group(1));
                min = Integer.parseInt(hm.group(2));
            } else if (tm.find()) {
                hour = Integer.parseInt(tm.group(1));
            }
            if (hour < 0 || hour > 23) return null;
            boolean pm = has(low, "বিকেল", "সন্ধ্যা", "রাত", "evening", "night",
                    "pm", "शाम", "रात", "bikel", "sondhya", "raat");
            boolean am = has(low, "সকাল", "morning", "am", "सुबह", "sokal", "subah");
            if (pm && hour < 12) hour += 12;
            if (am && hour == 12) hour = 0;
            // Bare hour with no সকাল/বিকেল: leave as spoken (6 = 6 AM,
            // the usual wake-plan meaning); 13+ is already 24h.
            cal.set(Calendar.HOUR_OF_DAY, hour % 24);
            cal.set(Calendar.MINUTE, min);
            if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
                // No day word and time already passed today -> tomorrow.
                if (!has(low, "আজ", "आज", "today", "aaj", "aj ")) cal.add(Calendar.DAY_OF_YEAR, 1);
                else return null;
            }

            // Actions: split the original on connectors, map each part.
            String[] parts = raw.split(" আর | এবং | তারপর | and then | then | and | और | फिर | ar | ebong ");
            JSONArray steps = new JSONArray();
            for (String part : parts) {
                String p = part.trim();
                String pl = plainDigits(p).toLowerCase(Locale.ENGLISH);
                if (p.length() < 2) continue;
                String cmd = null;
                if (has(pl, "জাগিয়ে", "জাগাও", "জাগাবে", "wake", "जगाओ", "jagiye", "jagao")) cmd = "wake";
                else if (has(pl, "আবহাওয়া", "weather", "मौसम", "abhawa", "mausam")) cmd = "weather";
                else if (has(pl, "খবর", "news", "खबर", "khobor", "khabar")) cmd = "news";
                else if (has(pl, "whatsapp", "হোয়াটসঅ্যাপ")) cmd = "whatsapp " + stripPlanWords(p);
                else if (has(pl, "মেসেজ", "message", "sms", "मैसेज")) cmd = "sms " + stripPlanWords(p);
                else if (has(pl, "কল", "call", "कॉल")) cmd = "call " + stripPlanWords(p);
                else if (has(pl, "মনে করিয়ে", "remind", "याद दिला")) cmd = "remind " + stripPlanWords(p);
                if (cmd == null) continue;
                JSONObject s = new JSONObject();
                s.put("cmd", cmd);
                s.put("say", p);
                s.put("offset_min", 0);
                s.put("done", false);
                s.put("result", "");
                steps.put(s);
                if (steps.length() >= 6) break;
            }
            if (steps.length() == 0) return null;
            JSONObject plan = new JSONObject();
            plan.put("trigger", cal.getTimeInMillis());
            plan.put("steps", steps);
            return plan;
        } catch (Exception e) {
            return null;
        }
    }

    private static String stripPlanWords(String p) {
        return p.replaceAll("(?i)whatsapp|sms|message", " ")
                .replace("মেসেজ পাঠাও", " ").replace("মেসেজ পাঠাবে", " ")
                .replace("মেসেজ দাও", " ").replace("কল করো", " ")
                .replace("কল করবে", " ").replace("মনে করিয়ে দিও", " ")
                .replace("মনে করিয়ে দেবে", " ").replace("কে", " ")
                .replaceAll(" +", " ").trim();
    }

    private static String planReadback(JSONObject plan, int style) {
        String when = new SimpleDateFormat("dd MMM, h:mm a", Locale.ENGLISH)
                .format(new Date(plan.optLong("trigger")));
        StringBuilder sb = new StringBuilder();
        sb.append(loc(style, "Okay, plan saved for " + when + ": ",
                "ঠিক আছে, পরিকল্পনা রাখলাম " + when + ": ",
                "ठीक है, योजना रख ली " + when + ": ",
                "Thik ache, porikolpona rakhlam " + when + ": ",
                "Thik hai, yojana rakh li " + when + ": "));
        JSONArray steps = plan.optJSONArray("steps");
        if (steps != null) {
            for (int i = 0; i < steps.length(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(steps.optJSONObject(i).optString("say"));
            }
        }
        sb.append(loc(style, ". Say 'my plans' to hear it, 'cancel plan' to cancel.",
                "। শুনতে বলো 'আমার পরিকল্পনা কী আছে', বাতিল করতে 'পরিকল্পনা বাতিল করো'।",
                "। सुनने के लिए बोलो 'मेरी योजना', रद्द करने के लिए 'योजना रद्द करो'।",
                ". Shunte bolo 'amar porikolpona ki ache', batil korte 'porikolpona batil koro'.",
                ". Sunne ke liye bolo 'meri yojana', radd karne ke liye 'yojana radd karo'."));
        return sb.toString();
    }

    private static void armPlan(Context ctx, JSONObject plan) {
        try {
            long id = plan.optLong("id");
            long trigger = plan.optLong("trigger");
            JSONArray steps = plan.optJSONArray("steps");
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null || steps == null) return;
            for (int i = 0; i < steps.length(); i++) {
                JSONObject s = steps.optJSONObject(i);
                if (s == null || s.optBoolean("done")) continue;
                long when = trigger + s.optInt("offset_min") * 60_000L;
                if (when <= System.currentTimeMillis()) when = System.currentTimeMillis() + 5_000L;
                Intent in = new Intent(ctx, PlanReceiver.class);
                in.putExtra("plan_id", id);
                in.putExtra("step", i);
                PendingIntent pi = PendingIntent.getBroadcast(ctx,
                        (int) ((id % 100000) * 10 + i), in,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                // Exact timing must NOT depend on Live Talk or the
                // app being open (Arif, v4.9.73: Live turns itself
                // off after 4-5 minutes). AlarmManager RTC_WAKEUP
                // wakes the phone from sleep/killed state.
                boolean wakeStep = "wake".equals(s.optString("cmd"));
                if (wakeStep) {
                    // setAlarmClock is exact and needs no
                    // SCHEDULE_EXACT_ALARM grant - the wake step
                    // fires on time even if that permission is off.
                    Intent show = new Intent(ctx, MainActivity.class);
                    PendingIntent showPi = PendingIntent.getActivity(ctx, 0, show,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE);
                    am.setAlarmClock(new AlarmManager.AlarmClockInfo(when, showPi), pi);
                } else if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
                } else {
                    // Exact-alarm grant missing (Android 12+): inexact
                    // fallback still fires, possibly a few minutes
                    // late in Doze. Check page row + plan readback
                    // tell him how to grant it.
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
                }
            }
        } catch (Exception ignored) {}
    }

    /** Android 12+ exact-alarm grant (SCHEDULE_EXACT_ALARM). The
     *  wake step does not need it (setAlarmClock), other steps use
     *  it for on-the-minute timing. */
    public static boolean exactAlarmAllowed(Context ctx) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    public static void openExactAlarmSettings(Context ctx) {
        try {
            Intent i = new Intent(
                    android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    android.net.Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {}
    }

    /** Re-arm every pending plan (boot / app update). */
    public static void rearmAll(Context ctx) {
        JSONArray plans = loadPlans(ctx);
        long now = System.currentTimeMillis();
        for (int i = 0; i < plans.length(); i++) {
            JSONObject p = plans.optJSONObject(i);
            if (p == null) continue;
            // A plan whose time passed while the phone was off runs
            // late rather than never, if it is under 12 hours late.
            if (p.optLong("trigger") > now - 12L * 3600_000L) armPlan(ctx, p);
        }
    }

    private static void listPlans(Context ctx, int style, CommandEngine.Reply reply) {
        JSONArray plans = loadPlans(ctx);
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (int i = 0; i < plans.length(); i++) {
            JSONObject p = plans.optJSONObject(i);
            if (p == null || p.optLong("trigger") < now - 3600_000L) continue;
            boolean pending = false;
            JSONArray steps = p.optJSONArray("steps");
            if (steps != null) {
                for (int j = 0; j < steps.length(); j++) {
                    if (!steps.optJSONObject(j).optBoolean("done")) { pending = true; break; }
                }
            }
            if (!pending) continue;
            n++;
            if (sb.length() > 0) sb.append(" ");
            sb.append(new SimpleDateFormat("dd MMM h:mm a", Locale.ENGLISH)
                    .format(new Date(p.optLong("trigger")))).append(": ");
            if (steps != null) {
                for (int j = 0; j < steps.length(); j++) {
                    if (j > 0) sb.append(", ");
                    sb.append(steps.optJSONObject(j).optString("say"));
                }
            }
            sb.append("।");
        }
        if (n == 0) {
            reply.say(loc(style, "No plan is saved. Say: tomorrow at 6 am wake me and tell the weather.",
                    "কোনো পরিকল্পনা রাখা নেই। বলো: কাল সকাল ৬টায় জাগিয়ে আবহাওয়া বলো।",
                    "कोई योजना नहीं रखी। बोलो: कल सुबह 6 बजे जगाओ और मौसम बताओ।",
                    "Kono porikolpona rakha nei. Bolo: kal sokal 6tay jagiye abhawa bolo.",
                    "Koi yojana nahi rakhi. Bolo: kal subah 6 baje jagao aur mausam batao."));
        } else {
            reply.say(loc(style, "Your plan: ", "তোমার পরিকল্পনা: ",
                    "तुम्हारी योजना: ", "Tomar porikolpona: ",
                    "Tumhari yojana: ") + sb);
        }
    }

    private static void cancelPlans(Context ctx, int style, CommandEngine.Reply reply) {
        JSONArray plans = loadPlans(ctx);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        int cancelled = 0;
        for (int i = 0; i < plans.length(); i++) {
            JSONObject p = plans.optJSONObject(i);
            if (p == null) continue;
            JSONArray steps = p.optJSONArray("steps");
            boolean pending = false;
            if (steps != null) {
                for (int j = 0; j < steps.length(); j++) {
                    if (!steps.optJSONObject(j).optBoolean("done")) { pending = true; break; }
                }
            }
            if (!pending) continue;
            cancelled++;
            if (am != null && steps != null) {
                for (int j = 0; j < steps.length(); j++) {
                    Intent in = new Intent(ctx, PlanReceiver.class);
                    PendingIntent pi = PendingIntent.getBroadcast(ctx,
                            (int) ((p.optLong("id") % 100000) * 10 + j), in,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    am.cancel(pi);
                }
            }
        }
        savePlans(ctx, new JSONArray());
        reply.say(cancelled == 0
                ? loc(style, "No plan to cancel.", "বাতিল করার মতো পরিকল্পনা নেই।",
                        "रद्द करने जैसी योजना नहीं है।", "Batil korar moto porikolpona nei.",
                        "Radd karne jaisi yojana nahi hai.")
                : loc(style, "Plan cancelled.", "পরিকল্পনা বাতিল করা হলো।",
                        "योजना रद्द कर दी।", "Porikolpona batil kora holo.",
                        "Yojana radd kar di."));
    }

    /** Execute one plan step (PlanReceiver, background thread). */
    public static void executeStep(Context ctx, long planId, int stepIdx) {
        JSONArray plans = loadPlans(ctx);
        JSONObject plan = null;
        for (int i = 0; i < plans.length(); i++) {
            JSONObject p = plans.optJSONObject(i);
            if (p != null && p.optLong("id") == planId) { plan = p; break; }
        }
        if (plan == null) return;
        JSONArray steps = plan.optJSONArray("steps");
        if (steps == null || stepIdx < 0 || stepIdx >= steps.length()) return;
        JSONObject step = steps.optJSONObject(stepIdx);
        if (step == null || step.optBoolean("done")) return;
        int style = plan.optInt("style", CommandEngine.getPreferredLang(ctx));
        String cmd = step.optString("cmd", "").trim();
        String say = step.optString("say", cmd);
        String result;
        boolean ok = true;
        try {
            result = runStep(ctx, cmd, say, style);
            if (result == null) { ok = false; result = "failed"; }
        } catch (Exception e) {
            ok = false;
            result = "failed";
        }
        try {
            step.put("done", true);
            step.put("result", result);
            savePlans(ctx, plans);
        } catch (Exception ignored) {}
        if (!ok) {
            String msg = loc(style,
                    "Plan step could not be done: " + say,
                    "পরিকল্পনার এই কাজটা করা গেল না: " + say,
                    "योजना का यह काम नहीं हो पाया: " + say,
                    "Porikolponar ei kajta kora gelo na: " + say,
                    "Yojana ka yeh kaam nahi ho paya: " + say);
            deliver(ctx, msg);
            notify(ctx, "Black Mask AI — plan", msg);
        }
    }

    /** Returns a short result string, or null on failure. */
    private static String runStep(Context ctx, String cmd, String say, int style) {
        String low = cmd.toLowerCase(Locale.ENGLISH);
        int lang = style == 2 || style == 4 ? 2 : style == 1 || style == 3 ? 1 : 0;
        if (low.equals("wake")) {
            DangerAlarm.start(ctx);
            deliver(ctx, loc(style, "Wake up! Your plan time is here.",
                    "উঠে পড়ো! তোমার পরিকল্পনার সময় হয়েছে।",
                    "उठ जाओ! तुम्हारी योजना का समय हो गया।",
                    "Uthe poro! Tomar porikolponar somoy hoyeche.",
                    "Uth jao! Tumhari yojana ka samay ho gaya."));
            return "alarm sounded";
        }
        if (low.equals("weather")) {
            String w = CommandEngine.fetchWeather(lang);
            deliver(ctx, w);
            return "weather spoken";
        }
        if (low.startsWith("say ")) {
            deliver(ctx, cmd.substring(4).trim());
            return "spoken";
        }
        if (low.startsWith("remind ")) {
            String what = cmd.substring(7).trim();
            deliver(ctx, loc(style, "Reminder: " + what, "মনে করিয়ে দিচ্ছি: " + what,
                    "याद दिला रहा हूँ: " + what, "Mone koriye dichhi: " + what,
                    "Yaad dila raha hoon: " + what));
            notify(ctx, "⏰ Black Mask AI", what);
            return "reminded";
        }
        if (low.startsWith("whatsapp ")) {
            // Standing rule: WhatsApp never auto-sends. Prompt him.
            String rest = cmd.substring(9).trim();
            String msg = loc(style,
                    "Plan reminder: send this on WhatsApp — " + rest,
                    "পরিকল্পনার মনে করানো: WhatsApp-এ এটা পাঠাও — " + rest,
                    "योजना की याद: WhatsApp पर यह भेजो — " + rest,
                    "Porikolponar mone korano: WhatsApp-e eta pathao — " + rest,
                    "Yojana ki yaad: WhatsApp par yeh bhejo — " + rest);
            deliver(ctx, msg);
            notify(ctx, "Black Mask AI — WhatsApp", msg);
            return "whatsapp prompt shown (never auto-sent)";
        }
        if (low.startsWith("sms ") && cmd.trim().split("\\s+").length < 3) {
            // Name but no message body: prompt instead of guessing.
            String msg = loc(style,
                    "Plan reminder: message " + cmd.substring(4).trim(),
                    "পরিকল্পনার মনে করানো: " + cmd.substring(4).trim() + "-কে মেসেজ পাঠাও",
                    "योजना की याद: " + cmd.substring(4).trim() + " को मैसेज भेजो",
                    "Porikolponar mone korano: " + cmd.substring(4).trim() + "-ke message pathao",
                    "Yojana ki yaad: " + cmd.substring(4).trim() + " ko message bhejo");
            deliver(ctx, msg);
            notify(ctx, "Black Mask AI — plan", msg);
            return "sms prompt shown (no message body)";
        }
        // Everything else runs through the normal command engine
        // (sms with body sends, call, flashlight, open app, news...).
        final StringBuilder collected = new StringBuilder();
        boolean handled = CommandEngine.handle(ctx, cmd, text -> {
            if (collected.length() > 0) collected.append(" ");
            collected.append(text);
        });
        if (!handled) return null;
        String out = collected.toString().trim();
        if (out.contains("কাকে") || out.toLowerCase(Locale.ENGLISH).contains("which contact")
                || out.contains("নাকি")) {
            // It asked a question nobody is there to answer.
            notify(ctx, "Black Mask AI — plan", say + ": " + out);
            deliver(ctx, out);
            return "asked, waiting for Arif";
        }
        if (!out.isEmpty()) deliver(ctx, out);
        return out.isEmpty() ? "done" : out;
    }

    private static void notify(Context ctx, String title, String text) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(new NotificationChannel(
                        "plans", "Plans", NotificationManager.IMPORTANCE_HIGH));
            }
            Intent open = new Intent(ctx, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, "plans")
                    : new Notification.Builder(ctx);
            nm.notify((int) (System.currentTimeMillis() % 100000),
                    b.setContentTitle(title).setContentText(text)
                            .setStyle(new Notification.BigTextStyle().bigText(text))
                            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                            .setContentIntent(pi).setAutoCancel(true).build());
        } catch (Exception ignored) {}
    }

    // ================= 4. conversation recall =================

    private static void recall(final Context ctx, final String raw,
                               final String low, final int style,
                               CommandEngine.Reply reply) {
        reply.say(loc(style, "Let me remember...",
                "মনে করে দেখছি...", "याद करके देख रहा हूँ...",
                "Mone kore dekhchhi...", "Yaad karke dekh raha hoon..."));
        new Thread(() -> {
            boolean yesterday = has(low, "গতকাল", "gotokal", "yesterday",
                    "कल", "kal kya", "kal ki");
            List<String> keywords = recallKeywords(low);
            List<String[]> entries = chatEntries(ctx);
            List<String> hits = new ArrayList<>();
            boolean anyStamp = false;
            String yday = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)
                    .format(new Date(System.currentTimeMillis() - 24L * 3600_000L));
            for (String[] e : entries) {
                if (!e[0].isEmpty()) anyStamp = true;
            }
            for (int i = entries.size() - 1; i >= 0 && hits.size() < 12; i--) {
                String[] e = entries.get(i); // [stamp, who, text]
                if (e[2].length() < 3) continue;
                // Skip the recall question itself / plan readbacks noise.
                String el = plainDigits(e[2]).toLowerCase(Locale.ENGLISH);
                if (isRecallAsk(el)) continue;
                if (yesterday && anyStamp && !e[0].startsWith(yday)) continue;
                if (!keywords.isEmpty()) {
                    boolean match = false;
                    for (String k : keywords) if (el.contains(k)) { match = true; break; }
                    if (!match) continue;
                } else if (!yesterday && !"You".equals(e[1])) {
                    continue; // general recall: his own words first
                }
                hits.add(0, (e[0].isEmpty() ? "" : "[" + e[0] + "] ")
                        + e[1] + ": " + e[2]);
            }
            // Memories matching the keywords (sensitive values masked
            // before they ever reach the AI).
            List<String> memHits = new ArrayList<>();
            for (String[] kv : CommandEngine.listMemories(ctx)) {
                String kl = plainDigits(kv[0] + " " + kv[1]).toLowerCase(Locale.ENGLISH);
                boolean match = keywords.isEmpty();
                for (String k : keywords) if (kl.contains(k)) { match = true; break; }
                if (match) {
                    String v = CommandEngine.isSensitiveMemory(kv[0], kv[1]) ? "•••" : kv[1];
                    memHits.add(kv[0] + ": " + v);
                }
                if (memHits.size() >= 8) break;
            }

            if (hits.isEmpty() && memHits.isEmpty()) {
                deliver(ctx, loc(style,
                        "I could not find that in our old chats or memories. I will not guess.",
                        "আগের চ্যাট বা মেমোরিতে সেটা খুঁজে পেলাম না। আন্দাজে বলবো না।",
                        "पुरानी चैट या मेमोरी में वह नहीं मिला। अंदाज़ा नहीं लगाऊँगा।",
                        "Ager chat ba memory-te seta khuje pelam na. Andaje bolbo na.",
                        "Purani chat ya memory mein woh nahi mila. Andaza nahi lagaunga."));
                return;
            }

            StringBuilder ex = new StringBuilder();
            for (String h : hits) ex.append(h).append("\n");
            if (!memHits.isEmpty()) {
                ex.append("Saved memories:\n");
                for (String m : memHits) ex.append(m).append("\n");
            }
            String excerpts = ex.toString();
            if (excerpts.length() > 3500) {
                excerpts = excerpts.substring(excerpts.length() - 3500);
            }

            if (CommandEngine.isOnline(ctx)) {
                String prompt = "The user asks about an earlier conversation: \""
                        + raw + "\". Below are excerpts from HIS OWN chat history "
                        + "and saved memories (lines may start with [date time]). "
                        + "Answer ONLY from these excerpts - quote or paraphrase what "
                        + "HE said and when, if a date is shown. If the excerpts do "
                        + "not contain the answer, say plainly you could not find it. "
                        + "NEVER invent past conversation. Reply in "
                        + CommandEngine.stylePromptName(style) + ", short.\n\n"
                        + excerpts;
                String ans = CommandEngine.aiChatReply(ctx, prompt);
                if (ans != null && !ans.trim().isEmpty()) {
                    String a = ans.trim();
                    if (yesterday && !anyStamp) {
                        a += loc(style,
                                " (Old chats have no date stamp, so I cannot be sure it was yesterday.)",
                                " (পুরনো চ্যাটে তারিখ লেখা ছিল না, তাই গতকালেরই কিনা নিশ্চিত বলতে পারছি না।)",
                                " (पुरानी चैट में तारीख नहीं थी, इसलिए कल की ही है यह पक्का नहीं कह सकता।)",
                                " (Purono chat-e tarikh lekha chhilo na, tai gotokaler-i kina nischit bolte parchhi na.)",
                                " (Purani chat mein tarikh nahi thi, isliye kal ki hi hai yeh pakka nahi keh sakta.)");
                    }
                    deliver(ctx, a);
                    return;
                }
            }
            // Offline / AI failed: read the excerpts back trimmed.
            StringBuilder sb = new StringBuilder(loc(style,
                    "From our old chats: ", "আগের চ্যাট থেকে: ",
                    "पुरानी चैट से: ", "Ager chat theke: ",
                    "Purani chat se: "));
            int shown = 0;
            for (String h : hits) {
                if (shown++ >= 5) break;
                sb.append(h).append(" ");
            }
            for (String m : memHits) {
                if (shown++ >= 7) break;
                sb.append(m).append("। ");
            }
            deliver(ctx, sb.toString().trim());
        }).start();
    }

    private static List<String> recallKeywords(String low) {
        String[] stop = {"গতকাল", "আগে", "কী", "কি", "বলেছিলাম", "বলেছি",
                "বলেছিলে", "কথা", "মনে", "আছে", "নিয়ে", "সম্পর্কে", "তুমি",
                "আমি", "gotokal", "age", "ki", "bolechilam", "bolechi",
                "kotha", "mone", "ache", "niye", "what", "did", "say",
                "tell", "yesterday", "before", "about", "the", "you",
                "क्या", "कहा", "था", "बोला", "पहले", "कल", "kya", "kaha",
                "tha", "bola", "pehle", "kal"};
        List<String> out = new ArrayList<>();
        for (String w : low.replaceAll("[?!।,;:\"']", " ").split("\\s+")) {
            String t = w.trim();
            if (t.length() < 3) continue;
            boolean isStop = false;
            for (String s : stop) if (t.equals(s)) { isStop = true; break; }
            if (!isStop && !out.contains(t)) out.add(t);
        }
        return out;
    }

    /** Parse chat_history into [stamp, who, text]. New lines carry
     *  "[yyyy-MM-dd HH:mm] " after "You: "/"BLACK MASK: "; old lines
     *  have no stamp and still parse (backward compatible). */
    static List<String[]> chatEntries(Context ctx) {
        List<String[]> out = new ArrayList<>();
        String h = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("chat_history", "");
        String[] markers = {"\nYou: ", "\nBLACK MASK: "};
        String[] whos = {"You", "BLACK MASK"};
        int pos = 0;
        Pattern stampRe = Pattern.compile("^\\[(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2})\\]\\s*");
        while (pos < h.length()) {
            int next = -1, which = -1;
            for (int i = 0; i < markers.length; i++) {
                int idx = h.indexOf(markers[i], pos);
                if (idx >= 0 && (next < 0 || idx < next)) { next = idx; which = i; }
            }
            if (next < 0) break;
            int start = next + markers[which].length();
            int end = h.length();
            for (String m : markers) {
                int idx = h.indexOf(m, start);
                if (idx >= 0 && idx < end) end = idx;
            }
            String text = h.substring(start, end).trim();
            String stamp = "";
            Matcher sm = stampRe.matcher(text);
            if (sm.find()) {
                stamp = sm.group(1);
                text = text.substring(sm.end()).trim();
            }
            if (!text.isEmpty()) out.add(new String[]{stamp, whos[which], text});
            pos = end;
        }
        return out;
    }

    // ================= 7. day plan =================

    /** Record a scheduled reminder so the day plan can list today's.
     *  Called from CommandEngine.scheduleReminder/DailyReminder -
     *  reminders set before v4.9.73 were never listed, so only new
     *  ones appear (honest limit). */
    public static void noteReminder(Context ctx, long when, String what, boolean daily) {
        noteReminder(ctx, when, what, daily ? "daily" : "", "reminder");
    }

    /** Record with kind + repeat (v4.9.80): deduped, so re-arming
     *  after reboot never duplicates the list, and cancel/edit by
     *  meaning can find the exact PendingIntent again. */
    public static void noteReminder(Context ctx, long when, String what,
                                    String repeat, String kind) {
        try {
            SharedPreferences p = pp(ctx);
            JSONArray arr;
            try { arr = new JSONArray(p.getString("reminders", "[]")); }
            catch (Exception e) { arr = new JSONArray(); }
            JSONArray keep = new JSONArray();
            long cutoff = System.currentTimeMillis() - 24L * 3600_000L;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                boolean repeats = r.optBoolean("daily")
                        || !r.optString("repeat").isEmpty();
                if (!repeats && r.optLong("when") <= cutoff) continue;
                if (r.optLong("when") == when
                        && what.equals(r.optString("what"))
                        && (kind == null ? "reminder" : kind)
                                .equals(r.optString("kind", "reminder"))) {
                    continue; // dedupe: re-added below
                }
                keep.put(r);
            }
            JSONObject r = new JSONObject();
            r.put("when", when);
            r.put("what", what);
            r.put("daily", "daily".equals(repeat));
            r.put("repeat", repeat == null ? "" : repeat);
            r.put("kind", kind == null ? "reminder" : kind);
            keep.put(r);
            p.edit().putString("reminders", keep.toString()).commit();
        } catch (Exception ignored) {}
    }

    /** Re-arm recorded reminders/alarms after reboot or app update
     *  (v4.9.80: only plans were re-armed before, so every reminder
     *  and alarm silently died on reboot). Past one-time reminders
     *  under 12h late fire soon; daily/weekly roll to next slot. */
    public static void rearmReminders(Context ctx) {
        try {
            JSONArray arr;
            try {
                arr = new JSONArray(pp(ctx).getString("reminders", "[]"));
            } catch (Exception e) {
                return;
            }
            long now = System.currentTimeMillis();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                long when = r.optLong("when");
                String what = r.optString("what");
                String kind = r.optString("kind", "reminder");
                String repeat = r.optString("repeat",
                        r.optBoolean("daily") ? "daily" : "");
                if ("daily".equals(repeat) || "weekly".equals(repeat)) {
                    long step = "daily".equals(repeat)
                            ? 24L * 3600_000L : 7L * 24L * 3600_000L;
                    while (when <= now) when += step;
                    CommandEngine.scheduleReminderStatus(ctx, when, what,
                            kind, repeat);
                } else if (when > now) {
                    CommandEngine.scheduleReminderStatus(ctx, when, what,
                            kind, repeat);
                } else if (when > now - 12L * 3600_000L) {
                    CommandEngine.scheduleReminderStatus(ctx,
                            now + 60_000L, what, kind, repeat);
                }
            }
        } catch (Exception ignored) {}
    }

    /** Record today's message sender (count + names only, never the
     *  message text) for the day plan. Called by the notification
     *  service for chat-app messages. */
    public static void noteMessageSender(Context ctx, String sender) {
        try {
            SharedPreferences p = pp(ctx);
            String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)
                    .format(new Date());
            JSONObject day;
            try { day = new JSONObject(p.getString("msg_day", "{}")); }
            catch (Exception e) { day = new JSONObject(); }
            if (!today.equals(day.optString("date"))) {
                day = new JSONObject();
                day.put("date", today);
                day.put("count", 0);
                day.put("senders", new JSONArray());
            }
            day.put("count", day.optInt("count") + 1);
            JSONArray senders = day.optJSONArray("senders");
            boolean seen = false;
            for (int i = 0; i < senders.length(); i++) {
                if (sender.equals(senders.optString(i))) { seen = true; break; }
            }
            if (!seen && senders.length() < 10) senders.put(sender);
            p.edit().putString("msg_day", day.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static void dayPlan(final Context ctx, final int style,
                                CommandEngine.Reply reply) {
        reply.say(loc(style, "Making your day plan...",
                "আজকের দিনটা সাজাচ্ছি...", "आज का दिन सजा रहा हूँ...",
                "Ajker dinta sajachhi...", "Aaj ka din saja raha hoon..."));
        new Thread(() -> deliver(ctx, dayPlanText(ctx, style))).start();
    }

    /** The whole day plan as one spoken text (blocking - thread).
     *  Morning briefing uses this same composition. */
    public static String dayPlanText(Context ctx, int style) {
        int lang = style == 2 || style == 4 ? 2 : style == 1 || style == 3 ? 1 : 0;
        List<String> facts = new ArrayList<>();
        String date = new SimpleDateFormat("EEEE, dd MMMM", Locale.ENGLISH)
                .format(new Date());
        facts.add(loc(style, "Today is " + date + ".",
                "আজ " + date + "।", "आज " + date + " है।",
                "Aaj " + date + ".", "Aaj " + date + " hai."));

        if (CommandEngine.isOnline(ctx)) {
            String w = CommandEngine.fetchWeather(lang);
            if (w != null && !w.isEmpty()) facts.add(w);
        }

        // Today's plans (item 3).
        Calendar dayStart = Calendar.getInstance();
        dayStart.set(Calendar.HOUR_OF_DAY, 0);
        dayStart.set(Calendar.MINUTE, 0);
        dayStart.set(Calendar.SECOND, 0);
        long d0 = dayStart.getTimeInMillis(), d1 = d0 + 24L * 3600_000L;
        JSONArray plans = loadPlans(ctx);
        for (int i = 0; i < plans.length(); i++) {
            JSONObject p = plans.optJSONObject(i);
            if (p == null) continue;
            long trig = p.optLong("trigger");
            if (trig < d0 || trig >= d1) continue;
            JSONArray steps = p.optJSONArray("steps");
            StringBuilder sb = new StringBuilder();
            sb.append(new SimpleDateFormat("h:mm a", Locale.ENGLISH)
                    .format(new Date(trig))).append(" ");
            sb.append(loc(style, "plan: ", "পরিকল্পনা: ", "योजना: ",
                    "porikolpona: ", "yojana: "));
            if (steps != null) {
                for (int j = 0; j < steps.length(); j++) {
                    if (j > 0) sb.append(", ");
                    sb.append(steps.optJSONObject(j).optString("say"));
                }
            }
            facts.add(sb.toString());
        }

        // Today's reminders (recorded since v4.9.73).
        try {
            JSONArray rems = new JSONArray(pp(ctx).getString("reminders", "[]"));
            for (int i = 0; i < rems.length(); i++) {
                JSONObject r = rems.optJSONObject(i);
                if (r == null) continue;
                long when = r.optLong("when");
                boolean today = r.optBoolean("daily") || (when >= d0 && when < d1);
                if (!today) continue;
                facts.add(new SimpleDateFormat("h:mm a", Locale.ENGLISH)
                        .format(new Date(when)) + " "
                        + loc(style, "reminder: ", "মনে করানো: ", "याद दिलाना: ",
                                "mone korano: ", "yaad dilana: ")
                        + r.optString("what"));
            }
        } catch (Exception ignored) {}

        // Today's date-events from smart memory (key = yyyy-MM-dd).
        String todayKey = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)
                .format(new Date());
        for (String[] kv : CommandEngine.listMemories(ctx)) {
            if (kv[0].trim().startsWith(todayKey)) {
                facts.add(loc(style, "Today: " + kv[1],
                        "আজ: " + kv[1], "आज: " + kv[1],
                        "Aaj: " + kv[1], "Aaj: " + kv[1]));
            }
        }

        // Missed calls today: count + names.
        String missed = missedToday(ctx, style, d0);
        if (missed != null) facts.add(missed);

        // Messages today: count + sender names only.
        try {
            JSONObject day = new JSONObject(pp(ctx).getString("msg_day", "{}"));
            if (todayKey.equals(day.optString("date")) && day.optInt("count") > 0) {
                JSONArray senders = day.optJSONArray("senders");
                StringBuilder names = new StringBuilder();
                if (senders != null) {
                    for (int i = 0; i < senders.length(); i++) {
                        if (i > 0) names.append(", ");
                        names.append(senders.optString(i));
                    }
                }
                facts.add(loc(style,
                        day.optInt("count") + " messages today from " + names + ".",
                        "আজ " + day.optInt("count") + "টা মেসেজ এসেছে: " + names + "।",
                        "आज " + day.optInt("count") + " मैसेज आए: " + names + "।",
                        "Aaj " + day.optInt("count") + "ta message esechhe: " + names + ".",
                        "Aaj " + day.optInt("count") + " message aaye: " + names + "."));
            }
        } catch (Exception ignored) {}

        // Battery.
        try {
            Intent bi = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) {
                    int pct = level * 100 / scale;
                    facts.add(loc(style, "Battery " + pct + "%.",
                            "ব্যাটারি " + pct + "%।", "बैटरी " + pct + "%।",
                            "Battery " + pct + "%.", "Battery " + pct + "%."));
                }
            }
        } catch (Exception ignored) {}

        StringBuilder plain = new StringBuilder();
        for (String f : facts) {
            if (plain.length() > 0) plain.append(" ");
            plain.append(f);
        }
        if (!CommandEngine.isOnline(ctx)) return plain.toString();

        String prompt = "Make a short spoken day plan for the user from these facts "
                + "only. Suggest a sensible order for the day. Do not invent "
                + "anything not in the facts. Reply in "
                + CommandEngine.stylePromptName(style)
                + ", warm and brief, a few sentences.\n\nFacts:\n" + plain;
        String ans = CommandEngine.aiChatReply(ctx, prompt);
        if (ans != null && !ans.trim().isEmpty()) return ans.trim();
        return plain.toString();
    }

    private static String missedToday(Context ctx, int style, long dayStart) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                    new String[]{CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER},
                    CallLog.Calls.TYPE + "=" + CallLog.Calls.MISSED_TYPE
                            + " AND " + CallLog.Calls.DATE + ">=" + dayStart,
                    null, CallLog.Calls.DATE + " DESC");
            if (c == null || !c.moveToFirst()) return null;
            Set<String> names = new LinkedHashSet<>();
            int n = 0;
            do {
                n++;
                String name = c.getString(0);
                String num = c.getString(1);
                names.add(name != null && !name.isEmpty() ? name : num);
            } while (c.moveToNext());
            StringBuilder joined = new StringBuilder();
            for (String s : names) {
                if (joined.length() > 0) joined.append(", ");
                joined.append(s);
                if (joined.length() > 120) break;
            }
            return loc(style,
                    n + " missed calls today: " + joined + ".",
                    "আজ " + n + "টা মিসড কল: " + joined + "।",
                    "आज " + n + " मिस्ड कॉल: " + joined + "।",
                    "Aaj " + n + "ta missed call: " + joined + ".",
                    "Aaj " + n + " missed call: " + joined + ".");
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.close();
        }
    }
}
