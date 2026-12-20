package com.blackmask.jarvis;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Screen Agent (v4.9.96, advanced v4.9.97): Arif says a task, the
 * app looks at the
 * screen (accessibility node tree), asks the AI for ONE next action,
 * taps/types/scrolls itself, looks again - up to 12 steps / ~90s -
 * until the task is done or it honestly says where it is stuck.
 *
 * Hard safety gates: SEND / PAY / buy / order / DELETE / CALL /
 * sharing personal data / changing a security setting always stop
 * and ask Arif's হ্যাঁ first with an exact summary. WhatsApp/email
 * send happens only after his হ্যাঁ in this task. Password/OTP
 * fields are never typed into or read - he types those himself.
 * Banking/payment apps are refused outright.
 */
public class ScreenAgent {

    private static final int MAX_STEPS = 12;
    private static final long MAX_MS = 90_000;
    private static final long PENDING_MS = 120_000;

    private static volatile boolean active = false;
    private static volatile int generation = 0;

    // Pending question state (offer / safety / ask_user).
    private static final int P_NONE = 0, P_OFFER = 1, P_SAFETY = 2, P_ASK = 3;
    private static volatile int pendingKind = P_NONE;
    private static volatile long pendingUntil = 0;
    private static volatile String pendingTask = "";
    private static volatile String pendingActionJson = "";
    private static volatile int pendingStep = 0;
    private static volatile List<String> pendingHistory = new ArrayList<>();
    private static volatile long pendingStartedAt = 0;
    private static volatile JSONArray pendingExecuted = new JSONArray();
    private static volatile JSONArray pendingReplay = null;
    private static volatile int pendingReplayIdx = 0;
    private static volatile int savedLang = 1, savedStyle = 1;

    // Mid-task correction (v4.9.97): his words while the agent is
    // running; the loop picks it up before the next tap and replans.
    private static volatile String correction = null;

    public static boolean isActive() { return active; }

    public static void cancel() {
        generation++;
        active = false;
        pendingKind = P_NONE;
        correction = null;
    }

    // ---------------- triggers ----------------

    /** Extract the task from an explicit agent ask, else null.
     * "এটা করে দাও: YouTube খুলে গান সার্চ করো" / "স্ক্রিনে কার্টে
     * রাখো" / "screen agent ..." in bn/hi/Banglish/Hinglish/en. */
    public static String agentTask(String text) {
        if (text == null) return null;
        String s = text.trim();
        String low = s.toLowerCase(Locale.ENGLISH);
        String[] prefixes = {
                "এটা করে দাও", "এটা করে দে", "কাজটা করে দাও",
                "স্ক্রিনে এটা করো", "স্ক্রিন দেখে করে দাও",
                "স্ক্রিন দেখে করো", "স্ক্রিন এজেন্ট",
                "yeh kar do", "ye kar do", "screen dekh kar karo",
                "screen agent", "do this on screen", "do it on screen",
                "यह कर दो", "स्क्रीन देखकर करो"};
        for (String p : prefixes) {
            if (s.startsWith(p) || low.startsWith(p)) {
                String rest = s.substring(p.length())
                        .replaceFirst("^[\\s:ঃ,-]+", "").trim();
                return rest.isEmpty() ? "" : rest;
            }
        }
        // "স্ক্রিনে <কাজ> করো" - task between স্ক্রিনে and করো.
        if (s.startsWith("স্ক্রিনে ") && (s.contains("করো") || s.contains("করে দাও"))) {
            return s.substring("স্ক্রিনে ".length()).trim();
        }
        if (low.startsWith("screen e ") && low.contains("koro")) {
            return s.substring("screen e ".length()).trim();
        }
        return null;
    }

    /** Natural task the built actions could not map but screen
     * action could: known app + action word. Offer, never auto-run. */
    public static boolean looksLikeScreenTask(String text) {
        if (text == null) return false;
        String low = text.toLowerCase(Locale.ENGLISH);
        String[] apps = {"flipkart", "amazon", "youtube", "whatsapp",
                "facebook", "instagram", "gallery", "গ্যালারি", "ফ্লিপকার্ট",
                "অ্যামাজন", "ইউটিউব", "হোয়াটসঅ্যাপ", "ফেসবুক",
                "chrome", "ক্রোম", "play store", "প্লে স্টোর"};
        String[] acts = {"search", "সার্চ", "খুঁজ", "cart", "কার্ট",
                "পাঠাও", "send", "bhejo", "ভেজো", "like", "লাইক",
                "subscribe", "সাবস্ক্রাইব", "download", "ডাউনলোড",
                "order", "অর্ডার", "share", "শেয়ার", "follow",
                "চালাও", "chalao", "খোলো", "kholo", "লাগাও", "set koro"};
        boolean app = false, act = false;
        for (String a : apps) if (low.contains(a) || text.contains(a)) { app = true; break; }
        for (String a : acts) if (low.contains(a) || text.contains(a)) { act = true; break; }
        return app && act;
    }

    // ---------------- pending answers ----------------

    private static boolean isYes(String text) {
        String s = text.trim().toLowerCase(Locale.ENGLISH)
                .replaceAll("[।.!?]+$", "").trim();
        switch (s) {
            case "হ্যাঁ": case "হা": case "হুম": case "ঠিক আছে":
            case "করো": case "করে দাও": case "পাঠাও": case "yes":
            case "ha": case "haan": case "han": case "thik ache":
            case "koro": case "pathao": case "ok": case "okay":
            case "हाँ": case "हां": case "ठीक है": case "करो": case "भेजो":
                return true;
            default:
                return s.startsWith("হ্যাঁ ") || s.startsWith("yes ");
        }
    }

    private static boolean isNo(String text) {
        String s = text.trim().toLowerCase(Locale.ENGLISH)
                .replaceAll("[।.!?]+$", "").trim();
        switch (s) {
            case "না": case "না থাক": case "থাক": case "no":
            case "na": case "nahi": case "नहीं": case "मत करो":
                return true;
            default:
                return false;
        }
    }

    /** Consume হ্যাঁ/না (offer + safety) or an ask_user answer.
     * Returns true when the utterance belonged to the agent. */
    public static boolean handlePending(Context ctx, String text, int lang,
                                        int style, CommandEngine.Reply reply) {
        if (pendingKind == P_NONE || text == null) return false;
        if (System.currentTimeMillis() > pendingUntil) {
            pendingKind = P_NONE;
            return false;
        }
        int kind = pendingKind;
        if (kind == P_ASK) {
            // Any answer is information for the next planning step.
            pendingKind = P_NONE;
            List<String> hist = new ArrayList<>(pendingHistory);
            hist.add("User answered: " + text.trim());
            runLoop(ctx, pendingTask, lang, style, reply,
                    pendingStep, hist, pendingStartedAt, null,
                    pendingExecuted, pendingReplay, pendingReplayIdx);
            return true;
        }
        if (isYes(text)) {
            pendingKind = P_NONE;
            if (kind == P_OFFER) {
                start(ctx, pendingTask, lang, style, reply);
            } else { // safety approved: execute that one action, continue
                List<String> hist = new ArrayList<>(pendingHistory);
                runLoop(ctx, pendingTask, lang, style, reply,
                        pendingStep, hist, pendingStartedAt,
                        pendingActionJson, pendingExecuted,
                        pendingReplay, pendingReplayIdx);
            }
            return true;
        }
        if (isNo(text)) {
            pendingKind = P_NONE;
            active = false;
            reply.say(CommandEngine.locStyle(style,
                    "Okay, I will not do it.",
                    "ঠিক আছে, করবো না।",
                    "ठीक है, नहीं करूँगा।",
                    "Thik ache, korbo na.",
                    "Theek hai, nahi karunga."));
            return true;
        }
        // Unrelated command: drop the question, let it run.
        pendingKind = P_NONE;
        return false;
    }

    /** Offer the agent for an unmapped natural task. */
    public static boolean offer(Context ctx, String task, int lang,
                                int style, CommandEngine.Reply reply) {
        if (!BlackMaskAccessibilityService.isEnabled(ctx)
                || !BlackMaskAccessibilityService.isRunning()) return false;
        if (!CommandEngine.isOnline(ctx)
                && findLearned(ctx, task) == null) return false;
        pendingKind = P_OFFER;
        pendingTask = task;
        pendingUntil = System.currentTimeMillis() + PENDING_MS;
        reply.say(CommandEngine.locStyle(style,
                "I do not have this as a ready action, but I can look at the screen and do it step by step myself. Shall I?",
                "এটা আমার তৈরি কাজে নেই, কিন্তু স্ক্রিন দেখে নিজে ধাপে ধাপে করে দিতে পারি। করবো?",
                "यह मेरे तैयार काम में नहीं है, लेकिन स्क्रीन देखकर खुद कदम-कदम करके दे सकता हूँ। करूँ?",
                "Eta amar toiri kaje nei, kintu screen dekhe nije dhape dhape kore dite pari. Korbo?",
                "Yeh mere taiyaar kaam mein nahi hai, lekin screen dekhkar khud kadam-kadam karke de sakta hoon. Karun?"));
        return true;
    }

    // ---------------- start ----------------

    public static void start(Context ctx, String task, int lang,
                             int style, CommandEngine.Reply reply) {
        if (task == null || task.trim().isEmpty()) {
            reply.say(CommandEngine.locStyle(style,
                    "Tell me the work, like: do this - open YouTube and search a song.",
                    "কাজটা বলো, যেমন: এটা করে দাও, YouTube খুলে গান সার্চ করো।",
                    "काम बताओ, जैसे: यह कर दो, YouTube खोलकर गाना खोजो।",
                    "Kajta bolo, jemon: eta kore dao, YouTube khule gaan search koro.",
                    "Kaam batao, jaise: yeh kar do, YouTube kholkar gaana khojo."));
            return;
        }
        if (!BlackMaskAccessibilityService.isEnabled(ctx)
                || !BlackMaskAccessibilityService.isRunning()) {
            reply.say(CommandEngine.locStyle(style,
                    "Screen work needs auto-tap on. Go to Settings and turn on Auto-tap (Accessibility) for Black Mask AI, then say it again.",
                    "স্ক্রিনের কাজে অটো-ট্যাপ চালু লাগবে। সেটিংসে গিয়ে Black Mask AI-এর অটো-ট্যাপ (Accessibility) চালু করো, তারপর আবার বলো।",
                    "स्क्रीन के काम के लिए ऑटो-टैप चालू चाहिए। सेटिंग्स में जाकर Black Mask AI का ऑटो-टैप (Accessibility) चालू करो, फिर फिर से बोलो।",
                    "Screen er kaje auto-tap chalu lagbe. Settings e giye Black Mask AI er auto-tap (Accessibility) chalu koro, tarpor abar bolo.",
                    "Screen ke kaam ke liye auto-tap chalu chahiye. Settings mein jaakar Black Mask AI ka auto-tap (Accessibility) chalu karo, phir bolo."));
            return;
        }
        JSONObject learned = findLearned(ctx, task.trim());
        if (!CommandEngine.isOnline(ctx) && learned == null) {
            reply.say(CommandEngine.locStyle(style,
                    "Net is off. Screen work needs net to think each step. Turn the net on and say it again.",
                    "নেট বন্ধ আছে। স্ক্রিনের কাজে প্রতিটা ধাপ ভাবতে নেট লাগে। নেট চালু করে আবার বলো।",
                    "नेट बंद है। स्क्रीन के काम में हर कदम सोचने के लिए नेट चाहिए। नेट चालू करके फिर बोलो।",
                    "Net bondho ache. Screen er kaje protita dhap bhabte net lage. Net chalu kore abar bolo.",
                    "Net band hai. Screen ke kaam mein har kadam sochne ke liye net chahiye. Net chalu karke phir bolo."));
            return;
        }
        JSONArray replay = learned == null ? null
                : learned.optJSONArray("steps");
        if (replay != null && replay.length() > 0) {
            reply.say(CommandEngine.locStyle(style,
                    "I learned this work before, doing it the same way. Say stop any time to stop me.",
                    "আগে শিখেছিলাম, সেভাবেই করছি। থামাতে চাইলে বলো থামো।",
                    "पहले सीखा था, वैसे ही कर रहा हूँ। रोकना हो तो रुको बोलो।",
                    "Age shikhechilam, shebhabei korchi. Thamate chaile bolo thamo.",
                    "Pehle seekha tha, waise hi kar raha hoon. Rokna ho to ruko bolo."));
        } else {
            replay = null;
            reply.say(CommandEngine.locStyle(style,
                    "Okay, looking at the screen and doing it step by step. Say stop any time to stop me.",
                    "ঠিক আছে, স্ক্রিন দেখে ধাপে ধাপে করে দিচ্ছি। থামাতে চাইলে বলো থামো।",
                    "ठीक है, स्क्रीन देखकर कदम-कदम करके दे रहा हूँ। रोकना हो तो रुको बोलो।",
                    "Thik ache, screen dekhe dhape dhape kore dichhi. Thamate chaile bolo thamo.",
                    "Theek hai, screen dekhkar kadam-kadam karke de raha hoon. Rokna ho to ruko bolo."));
        }
        correction = null;
        runLoop(ctx, task.trim(), lang, style, reply, 0,
                new ArrayList<>(), System.currentTimeMillis(), null,
                new JSONArray(), replay, 0);
    }

    // ---------------- the loop ----------------

    private static void runLoop(Context ctx, String task, int lang,
                                int style, CommandEngine.Reply reply,
                                int fromStep, List<String> history,
                                long startedAt, String approvedActionJson,
                                JSONArray executed, JSONArray replay,
                                int replayIdx) {
        final Context app = ctx.getApplicationContext();
        final int gen = ++generation;
        active = true;
        savedLang = lang;
        savedStyle = style;
        Thread th = new Thread(() -> {
            try {
                loop(app, task, lang, style, reply, fromStep, history,
                        startedAt, approvedActionJson, gen, executed,
                        replay, replayIdx);
            } catch (Exception e) {
                if (gen == generation) {
                    active = false;
                    diag(app, "failed: " + e.getClass().getSimpleName());
                    speak(app, stuckText(style, ""));
                }
            }
        }, "screen-agent");
        th.setDaemon(true);
        th.start();
    }

    private static void loop(Context ctx, String task, int lang, int style,
                             CommandEngine.Reply reply, int step,
                             List<String> history, long startedAt,
                             String approvedActionJson, int gen,
                             JSONArray executed, JSONArray replay,
                             int replayIdx) {
        String lastHash = "";
        int stuck = 0;
        boolean lastFailed = false;
        boolean visionNoteSaid = false;
        while (gen == generation) {
            // Mid-task correction (v4.9.97): his words interrupt the
            // plan before the next tap; replay is dropped, the next
            // planning step hears the correction.
            String corr = correction;
            if (corr != null) {
                correction = null;
                if (isStopCorrection(corr)) {
                    active = false;
                    diag(ctx, "stopped by correction: " + corr);
                    speak(ctx, CommandEngine.locStyle(style,
                            "Stopped.",
                            "থামলাম।",
                            "रुक गया।",
                            "Thamlam.",
                            "Ruk gaya."));
                    return;
                }
                history.add("User correction mid-task (follow this now): "
                        + corr);
                if (history.size() > 14) history.remove(0);
                replay = null;
                stuck = 0;
                lastHash = "";
                diag(ctx, "correction heard: " + corr);
            }
            if (step >= MAX_STEPS
                    || System.currentTimeMillis() - startedAt > MAX_MS) {
                active = false;
                diag(ctx, "stopped at step " + step + " (limit) for: " + task);
                speak(ctx, CommandEngine.locStyle(style,
                        "I tried " + step + " steps but could not finish it. The screen is where I left it - please check once.",
                        step + "টা ধাপ চেষ্টা করলাম কিন্তু শেষ করতে পারলাম না। স্ক্রিনটা যেখানে রেখেছি সেখানেই আছে, একবার দেখে নাও।",
                        step + " कदम कोशिश की लेकिन पूरा नहीं कर पाया। स्क्रीन वहीं है जहाँ छोड़ा, एक बार देख लो।",
                        step + "ta dhap chesta korlam kintu shesh korte parlam na. Screen ta jekhane rekhechi sekhanei ache, ekbar dekhe nao.",
                        step + " kadam koshish ki lekin poora nahi kar paya. Screen wahin hai jahan chhoda, ek baar dekh lo."));
                return;
            }
            String pkg = BlackMaskAccessibilityService.currentPackage();
            if (isBankingPackage(pkg)) {
                active = false;
                diag(ctx, "refused banking app " + pkg);
                speak(ctx, CommandEngine.locStyle(style,
                        "This is a banking or payment app. For your safety I will not tap anything here - please do this part yourself.",
                        "এটা ব্যাংক বা পেমেন্টের অ্যাপ। তোমার সুরক্ষার জন্য এখানে আমি কিছু ট্যাপ করবো না, এই অংশটা তুমি নিজে করো।",
                        "यह बैंक या पेमेंट ऐप है। तुम्हारी सुरक्षा के लिए यहाँ मैं कुछ टैप नहीं करूँगा, यह हिस्सा तुम खुद करो।",
                        "Eta bank ba payment er app. Tomar surokkhar jonno ekhane ami kichu tap korbo na, ei ongshota tumi nije koro.",
                        "Yeh bank ya payment app hai. Tumhari suraksha ke liye yahan main kuch tap nahi karunga, yeh hissa tum khud karo."));
                return;
            }
            JSONObject act = null;
            boolean fromVision = false;
            if (approvedActionJson != null) {
                act = parseAction(approvedActionJson);
                approvedActionJson = null;
                if (act == null) { active = false; return; }
            } else if (replay != null && replayIdx < replay.length()) {
                // Learned replay (v4.9.97): verify the screen still
                // shows what this step expects; mismatch drops to
                // normal AI planning, never blind taps.
                JSONObject cand = replay.optJSONObject(replayIdx);
                List<BlackMaskAccessibilityService.AgentNode> nodes =
                        BlackMaskAccessibilityService.agentSnapshot();
                if (cand != null && nodes != null
                        && replayStepFits(cand, nodes)) {
                    act = parseAction(cand.toString());
                    replayIdx++;
                    diag(ctx, "learned replay step " + replayIdx + "/"
                            + replay.length());
                } else {
                    diag(ctx, "learned step mismatch - back to thinking");
                    history.add("Learned steps no longer match the "
                            + "screen; plan fresh from here.");
                    replay = null;
                    speak(ctx, CommandEngine.locStyle(style,
                            "The learned steps do not match this screen, so I am looking and thinking again.",
                            "শেখা ধাপগুলো এই স্ক্রিনে মিললো না, তাই দেখে আবার ভাবছি।",
                            "सीखे कदम इस स्क्रीन से नहीं मिले, इसलिए देखकर फिर सोच रहा हूँ।",
                            "Shekha dhapgulo ei screen e millo na, tai dekhe abar bhabchi.",
                            "Seekhe kadam is screen se nahi mile, isliye dekhkar phir soch raha hoon."));
                }
            }
            if (act == null && approvedActionJson == null) {
                if (replay != null && replayIdx >= replay.length()) {
                    // Learned steps all replayed.
                    replay = null;
                    if (!CommandEngine.isOnline(ctx)) {
                        active = false;
                        saveLearned(ctx, task, pkg, executed);
                        diag(ctx, "done by learned steps (offline)");
                        speak(ctx, doneText(style, "", ""));
                        return;
                    }
                    history.add("Learned steps replayed fully; verify "
                            + "from the screen whether the task is done, "
                            + "else continue planning.");
                }
                List<BlackMaskAccessibilityService.AgentNode> nodes =
                        BlackMaskAccessibilityService.agentSnapshot();
                if (nodes == null) {
                    active = false;
                    speak(ctx, stuckText(style, ""));
                    return;
                }
                String screen = screenForAi(pkg, nodes);
                String hash = Integer.toHexString(screen.hashCode());
                if (hash.equals(lastHash)) stuck++; else stuck = 0;
                lastHash = hash;
                if (stuck >= 3) {
                    active = false;
                    diag(ctx, "stuck at step " + step + " in " + pkg);
                    speak(ctx, stuckText(style, firstLabel(nodes)));
                    return;
                }
                String prompt = planPrompt(task, pkg, screen, history, style);
                // Vision planning (v4.9.97): sparse/icon-heavy screen,
                // stuck once, or last action failed -> look at the
                // picture too. No key: node-only + one plain note.
                boolean sparse = isSparse(nodes);
                String raw = null;
                if (sparse || stuck >= 1 || lastFailed) {
                    if (CommandEngine.hasGeminiKey(ctx)) {
                        raw = ScreenVision.planAction(ctx, prompt
                                + "\nA screenshot of the screen is attached. "
                                + "Use the picture for icons/images with no "
                                + "label. For tap_xy, x and y MUST be "
                                + "0-1000 relative coordinates (0,0 top-left, "
                                + "1000,1000 bottom-right). Prefer tap_text "
                                + "when a label is visible.");
                        if (raw != null) {
                            fromVision = true;
                            diag(ctx, "vision planning used (sparse="
                                    + sparse + " stuck=" + stuck
                                    + " lastFailed=" + lastFailed + ")");
                        }
                    } else if (!visionNoteSaid) {
                        visionNoteSaid = true;
                        diag(ctx, "vision planning skipped: no Gemini key");
                        speak(ctx, CommandEngine.locStyle(style,
                                "This screen has mostly icons. With your free Gemini key saved I could also look at the picture; for now I am going by the labels.",
                                "এই স্ক্রিনে বেশিরভাগ আইকন। ফ্রি Gemini key সেভ থাকলে ছবি দেখেও ভাবতে পারতাম; এখন লেখা দেখেই এগোচ্ছি।",
                                "इस स्क्रीन पर ज़्यादातर आइकन हैं। फ्री Gemini key सेव होती तो तस्वीर देखकर भी सोच सकता; अभी लिखा देखकर बढ़ रहा हूँ।",
                                "Ei screen e beshirbhag icon. Free Gemini key save thakle chhobi dekheo bhabte partam; ekhon lekha dekhei egochhi.",
                                "Is screen par zyadatar icon hain. Free Gemini key save hoti to tasveer dekhkar bhi soch sakta; abhi likha dekhkar badh raha hoon."));
                    }
                }
                if (raw == null) raw = aiTimed(ctx, prompt, 25);
                if (gen != generation) return;
                if (correction != null) continue; // replan with his words
                act = parseAction(raw);
                if (act == null) {
                    active = false;
                    diag(ctx, "AI gave no usable action at step " + step);
                    speak(ctx, CommandEngine.locStyle(style,
                            "I could not understand the next step. Please tell me the work once more, simply.",
                            "পরের ধাপটা বুঝতে পারলাম না। কাজটা আরেকবার সহজ করে বলো।",
                            "अगला कदम समझ नहीं आया। काम एक बार फिर आसान करके बताओ।",
                            "Porer dhapta bujhte parlam na. Kajta arekbar shohoj kore bolo.",
                            "Agla kadam samajh nahi aaya. Kaam ek baar phir aasan karke batao."));
                    return;
                }
            }
            if (act == null) { active = false; return; }
            step++;
            String type = act.optString("action", "").trim().toLowerCase(Locale.ENGLISH);
            String target = act.optString("target", "").trim();
            String text = act.optString("text", "");
            String say = act.optString("say", "").trim();
            diag(ctx, "step " + step + ": " + type
                    + (target.isEmpty() ? "" : " " + target)
                    + (text.isEmpty() ? "" : " \"" + abbrev(text) + "\""));

            // Hard safety gate before anything consequential.
            String danger = dangerReason(type, target, text, task);
            if (danger != null && !act.optBoolean("approved", false)) {
                pendingKind = P_SAFETY;
                pendingTask = task;
                JSONObject copy = parseAction(act.toString());
                try { if (copy != null) copy.put("approved", true); }
                catch (Exception ignored) {}
                pendingActionJson = copy == null ? act.toString() : copy.toString();
                pendingStep = step - 1;
                pendingHistory = new ArrayList<>(history);
                pendingStartedAt = startedAt;
                pendingExecuted = executed;
                pendingReplay = replay;
                pendingReplayIdx = replayIdx;
                pendingUntil = System.currentTimeMillis() + PENDING_MS;
                active = false;
                String summary = danger + (target.isEmpty() ? "" : " (" + target + ")")
                        + (text.isEmpty() ? "" : ": \"" + abbrev(text) + "\"");
                diag(ctx, "safety ask: " + summary);
                speak(ctx, CommandEngine.locStyle(style,
                        "Wait - this step will " + summary + ". Shall I do it? Say yes or no.",
                        "দাঁড়াও, এই ধাপে " + summary + " হবে। করবো? হ্যাঁ বা না বলো।",
                        "रुको, इस कदम में " + summary + " होगा। करूँ? हाँ या ना बोलो।",
                        "Darao, ei dhape " + summary + " hobe. Korbo? Ha ba na bolo.",
                        "Ruko, is kadam mein " + summary + " hoga. Karun? Haan ya na bolo."));
                return;
            }

            boolean ok = true;
            String resultNote;
            switch (type) {
                case "done": {
                    String evidence = act.optString("evidence", "").trim();
                    active = false;
                    saveLearned(ctx, task, pkg, executed);
                    diag(ctx, "done at step " + step + ": " + evidence);
                    speak(ctx, doneText(style, say, evidence));
                    return;
                }
                case "ask_user": {
                    pendingKind = P_ASK;
                    pendingTask = task;
                    pendingStep = step;
                    pendingHistory = new ArrayList<>(history);
                    pendingStartedAt = startedAt;
                pendingExecuted = executed;
                pendingReplay = replay;
                pendingReplayIdx = replayIdx;
                    pendingUntil = System.currentTimeMillis() + PENDING_MS;
                    active = false;
                    String q = say.isEmpty() ? target : say;
                    diag(ctx, "ask user: " + q);
                    speak(ctx, q);
                    return;
                }
                case "open_app":
                    ok = CommandEngine.openApp(ctx, target);
                    resultNote = ok ? "opened " + target : "app not found " + target;
                    break;
                case "tap_text": {
                    String hit = BlackMaskAccessibilityService.agentTapText(target);
                    ok = !hit.isEmpty();
                    resultNote = ok ? "tapped " + hit : "not found: " + target;
                    break;
                }
                case "tap_xy": {
                    int x = act.optInt("x", -1), y = act.optInt("y", -1);
                    if (fromVision && x >= 0 && y >= 0) {
                        android.util.DisplayMetrics dm = ctx.getResources()
                                .getDisplayMetrics();
                        x = Math.round(x / 1000f * dm.widthPixels);
                        y = Math.round(y / 1000f * dm.heightPixels);
                        try { act.put("x", x); act.put("y", y); }
                        catch (Exception ignored) {}
                    }
                    ok = x >= 0 && y >= 0
                            && BlackMaskAccessibilityService.agentTapAt(x, y);
                    resultNote = "tap " + x + "," + y;
                    break;
                }
                case "type_text": {
                    if (BlackMaskAccessibilityService.hasPasswordField()) {
                        pendingKind = P_ASK;
                        pendingTask = task;
                        pendingStep = step;
                        pendingHistory = new ArrayList<>(history);
                        pendingStartedAt = startedAt;
                pendingExecuted = executed;
                pendingReplay = replay;
                pendingReplayIdx = replayIdx;
                        pendingUntil = System.currentTimeMillis() + PENDING_MS;
                        active = false;
                        diag(ctx, "password field - user must type");
                        speak(ctx, CommandEngine.locStyle(style,
                                "This is a password or OTP box. I will never type that - you type it yourself, then say done.",
                                "এটা পাসওয়ার্ড বা OTP-র ঘর। এটা আমি কখনো লিখবো না, তুমি নিজে লেখো, তারপর বলো হয়ে গেছে।",
                                "यह पासवर्ड या OTP का बॉक्स है। यह मैं कभी नहीं लिखूँगा, तुम खुद लिखो, फिर बोलो हो गया।",
                                "Eta password ba OTP-r ghor. Eta ami kokhono likhbo na, tumi nije lekho, tarpor bolo hoye geche.",
                                "Yeh password ya OTP ka box hai. Yeh main kabhi nahi likhunga, tum khud likho, phir bolo ho gaya."));
                        return;
                    }
                    ok = BlackMaskAccessibilityService.typeIntoMessageField(text);
                    resultNote = ok ? "typed" : "no text field";
                    break;
                }
                case "scroll":
                    ok = "up".equalsIgnoreCase(target)
                            ? BlackMaskAccessibilityService.scrollScreenBackward()
                            : BlackMaskAccessibilityService.scrollScreenForward();
                    resultNote = "scrolled " + target;
                    break;
                case "back":
                    ok = BlackMaskAccessibilityService.doGlobal("back");
                    resultNote = "back";
                    break;
                case "wait":
                    resultNote = "waited";
                    break;
                default:
                    ok = false;
                    resultNote = "unknown action " + type;
                    break;
            }
            history.add("Step " + step + ": " + type + " " + target
                    + (text.isEmpty() ? "" : " \"" + abbrev(text) + "\"")
                    + " -> " + resultNote);
            if (history.size() > 14) history.remove(0);
            lastFailed = !ok;
            if (ok && !type.equals("wait")) {
                try {
                    JSONObject rec = new JSONObject();
                    rec.put("action", type);
                    if (!target.isEmpty()) rec.put("target", target);
                    if (!text.isEmpty()) rec.put("text", text);
                    if (type.equals("tap_xy")) {
                        rec.put("x", act.optInt("x", -1));
                        rec.put("y", act.optInt("y", -1));
                    }
                    executed.put(rec);
                } catch (Exception ignored) {}
            }
            if (!say.isEmpty() && step % 3 == 0) speak(ctx, say);
            // Interruptible settle: a correction or stop cuts it short.
            for (int w = 0; w < 7 && gen == generation
                    && correction == null; w++) sleep(200);
            if (gen != generation) return;
        }
    }

    // ---------------- vision trigger ----------------

    /** Icon-heavy / label-poor screen: vision planning helps. */
    private static boolean isSparse(
            List<BlackMaskAccessibilityService.AgentNode> nodes) {
        if (nodes == null || nodes.isEmpty()) return true;
        int labelledClickable = 0, chars = 0;
        for (BlackMaskAccessibilityService.AgentNode n : nodes) {
            chars += n.text.length();
            if (n.clickable && !n.text.isEmpty()
                    && !n.text.startsWith("[")) labelledClickable++;
        }
        return labelledClickable < 4 || chars < 40
                || BlackMaskAccessibilityService.hasLargeImage();
    }

    // ---------------- learned steps (v4.9.97) ----------------

    private static final String LEARNED_PREF = "agent_learned_tasks";

    private static JSONArray loadLearned(Context ctx) {
        try {
            String raw = ctx.getSharedPreferences("jarvis",
                    Context.MODE_PRIVATE).getString(LEARNED_PREF, "[]");
            return new JSONArray(raw);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void storeLearned(Context ctx, JSONArray arr) {
        try {
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putString(LEARNED_PREF, arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static int learnedCount(Context ctx) {
        return loadLearned(ctx).length();
    }

    /** Save a verified-done task's steps for fast replay. Same
     * task replaces its old entry; cap 20, newest first. */
    private static void saveLearned(Context ctx, String task, String pkg,
                                    JSONArray executed) {
        if (executed == null || executed.length() == 0) return;
        // Never learn steps that typed personal data (long numbers).
        for (int i = 0; i < executed.length(); i++) {
            JSONObject st = executed.optJSONObject(i);
            if (st != null && "type_text".equals(st.optString("action"))
                    && st.optString("text", "")
                            .replaceAll("[^0-9]", "").length() >= 10) {
                diag(ctx, "learned steps not saved: typed personal data");
                return;
            }
        }
        try {
            JSONArray arr = loadLearned(ctx);
            JSONArray out = new JSONArray();
            JSONObject entry = new JSONObject();
            entry.put("task", task);
            entry.put("pkg", pkg == null ? "" : pkg);
            entry.put("steps", executed);
            entry.put("when", System.currentTimeMillis());
            out.put(entry);
            for (int i = 0; i < arr.length() && out.length() < 20; i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e == null) continue;
                if (similarity(task, e.optString("task", "")) >= 0.85) {
                    continue; // replaced by the fresh entry
                }
                out.put(e);
            }
            storeLearned(ctx, out);
            diag(ctx, "learned steps saved (" + executed.length()
                    + " steps) for: " + task);
        } catch (Exception ignored) {}
    }

    /** Best learned entry for a similar task, else null. */
    public static JSONObject findLearned(Context ctx, String task) {
        if (task == null) return null;
        JSONArray arr = loadLearned(ctx);
        JSONObject best = null;
        double bestScore = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            if (e == null) continue;
            double sc = similarity(task, e.optString("task", ""));
            if (sc > bestScore) { bestScore = sc; best = e; }
        }
        return bestScore >= 0.5 ? best : null;
    }

    private static java.util.Set<String> keywords(String text) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (text == null) return out;
        String[] stop = {"এটা", "করে", "দাও", "করো", "স্ক্রিনে", "স্ক্রিন",
                "দেখে", "the", "a", "an", "do", "this", "on", "screen",
                "kar", "do", "yeh", "ye", "koro", "dao", "eta", "করে দাও"};
        for (String w : text.toLowerCase(Locale.ENGLISH)
                .split("[^\\p{L}\\p{N}]+")) {
            if (w.length() < 2) continue;
            boolean isStop = false;
            for (String st : stop) if (st.equals(w)) { isStop = true; break; }
            if (!isStop) out.add(w);
        }
        return out;
    }

    private static double similarity(String a, String b) {
        java.util.Set<String> ka = keywords(a), kb = keywords(b);
        if (ka.isEmpty() || kb.isEmpty()) return 0;
        int inter = 0;
        for (String w : ka) if (kb.contains(w)) inter++;
        int union = ka.size() + kb.size() - inter;
        return union == 0 ? 0 : (double) inter / union;
    }

    /** Replay step still fits this screen? tap_text needs its label
     * visible, type_text needs an editable field; open_app/scroll/
     * back/tap_xy always fit. Safety gates still run after this. */
    private static boolean replayStepFits(JSONObject step,
            List<BlackMaskAccessibilityService.AgentNode> nodes) {
        String type = step.optString("action", "");
        switch (type) {
            case "open_app":
            case "scroll":
            case "back":
            case "tap_xy":
            case "wait":
                return true;
            case "type_text":
                for (BlackMaskAccessibilityService.AgentNode n : nodes) {
                    if (n.editable && !n.password) return true;
                }
                return false;
            case "tap_text": {
                String want = step.optString("target", "")
                        .trim().toLowerCase(Locale.ENGLISH);
                if (want.isEmpty()) return false;
                for (BlackMaskAccessibilityService.AgentNode n : nodes) {
                    if (!n.password && n.text.toLowerCase(Locale.ENGLISH)
                            .contains(want)) return true;
                }
                return false;
            }
            default:
                return false;
        }
    }

    /** "শেখা কাজগুলো বলো" list / "শেখা কাজ মুছে দাও" delete.
     * Returns true when the utterance belonged to this. */
    public static boolean handleLearnedCommand(Context ctx, String text,
            int lang, int style, CommandEngine.Reply reply) {
        if (text == null) return false;
        String low = text.toLowerCase(Locale.ENGLISH);
        boolean about = text.contains("শেখা কাজ") || text.contains("শিখেছো")
                || low.contains("learned task") || low.contains("learned work")
                || text.contains("सीखा काम") || low.contains("seekha kaam")
                || low.contains("shikhecho") || low.contains("shekha kaj");
        if (!about) return false;
        boolean delete = text.contains("মুছে") || text.contains("মুছো")
                || low.contains("delete") || low.contains("forget")
                || low.contains("muche") || text.contains("मिटा")
                || text.contains("हटाओ");
        JSONArray arr = loadLearned(ctx);
        if (delete) {
            storeLearned(ctx, new JSONArray());
            diag(ctx, "learned tasks deleted (" + arr.length() + ")");
            reply.say(CommandEngine.locStyle(style,
                    "All learned screen work deleted.",
                    "শেখা সব স্ক্রিনের কাজ মুছে দিলাম।",
                    "सीखा सारा स्क्रीन काम मिटा दिया।",
                    "Shekha sob screen er kaj muche dilam.",
                    "Seekha saara screen kaam mita diya."));
            return true;
        }
        if (arr.length() == 0) {
            reply.say(CommandEngine.locStyle(style,
                    "No learned screen work yet. When a screen task finishes well, I remember its steps for next time.",
                    "এখনো কোনো শেখা স্ক্রিনের কাজ নেই। কোনো কাজ ঠিকমতো শেষ হলে ধাপগুলো মনে রেখে দেবো পরের বারের জন্য।",
                    "अभी कोई सीखा स्क्रीन काम नहीं है। कोई काम ठीक से पूरा हो तो कदम याद रख लूँगा अगली बार के लिए।",
                    "Ekhono kono shekha screen er kaj nei. Kono kaj thikmoto shesh hole dhapgulo mone rekhe debo porer barer jonno.",
                    "Abhi koi seekha screen kaam nahi hai. Koi kaam theek se poora ho to kadam yaad rakh lunga agli baar ke liye."));
            return true;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(CommandEngine.locStyle(style,
                arr.length() + " learned screen work: ",
                arr.length() + "টা শেখা স্ক্রিনের কাজ: ",
                arr.length() + " सीखे स्क्रीन काम: ",
                arr.length() + "ta shekha screen er kaj: ",
                arr.length() + " seekhe screen kaam: "));
        for (int i = 0; i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            if (e == null) continue;
            if (i > 0) sb.append("; ");
            sb.append(e.optString("task", ""));
        }
        sb.append(CommandEngine.locStyle(style,
                ". Say delete learned tasks to remove them.",
                "। মুছতে চাইলে বলো শেখা কাজ মুছে দাও।",
                "। मिटाना हो तो बोलो सीखा काम मिटा दो।",
                ". Muchte chaile bolo shekha kaj muche dao.",
                ". Mitana ho to bolo seekha kaam mita do."));
        reply.say(sb.toString());
        return true;
    }

    // ---------------- mid-task correction (v4.9.97) ----------------

    private static boolean isStopCorrection(String text) {
        String s = text.trim().toLowerCase(Locale.ENGLISH);
        return s.equals("থামো") || s.equals("থাম") || s.equals("stop")
                || s.equals("thamo") || s.equals("রুকো") || s.equals("ruko")
                || s.startsWith("থামো ") || s.startsWith("stop ");
    }

    private static boolean looksLikeCorrection(String text) {
        String low = text.toLowerCase(Locale.ENGLISH);
        String[] words = {"ওটা নয়", "ওটা না", "এটা নয়", "এটা না",
                "নিচেরটা", "নিচের", "উপরেরটা", "উপরের", "পাশেরটা",
                "ডানদিকের", "বাঁদিকের", "অন্য অ্যাপে", "অন্য অ্যাপ",
                "ভুল হচ্ছে", "ভুল করছো", "দাঁড়াও", "অপেক্ষা করো",
                "ওইটা", "সেটা নয়", "not that", "the one below",
                "the one above", "below one", "above one", "other app",
                "wrong one", "wait wait", "wo nahi", "yeh nahi",
                "neeche wala", "upar wala", "dusra app", "galat",
                "ruko ruko", "ota noy", "nicher ta", "nicher-ta",
                "uper ta", "onno app", "bhul hocche", "darao",
                "वो नहीं", "ये नहीं", "नीचे वाला", "ऊपर वाला",
                "दूसरा ऐप", "गलत", "रुको"};
        for (String w : words) {
            if (text.contains(w) || low.contains(w)) return true;
        }
        return false;
    }

    /** His correction while the agent runs: interrupt the plan, the
     * loop replans with his words before the next tap. Returns
     * true when consumed. Stop words also land here so they work
     * even before the general stop branch. */
    public static boolean handleCorrection(Context ctx, String text,
            int lang, int style, CommandEngine.Reply reply) {
        if (!active || text == null || text.trim().isEmpty()) return false;
        if (!isStopCorrection(text) && !looksLikeCorrection(text)) {
            return false;
        }
        correction = text.trim();
        diag(ctx, "correction received: " + correction);
        if (!isStopCorrection(text)) {
            reply.say(CommandEngine.locStyle(style,
                    "Okay, heard you - doing it that way.",
                    "ঠিক আছে, শুনলাম — ওভাবেই করছি।",
                    "ठीक है, सुन लिया — वैसे ही कर रहा हूँ।",
                    "Thik ache, shunlam - obhabei korchi.",
                    "Theek hai, sun liya - waise hi kar raha hoon."));
        }
        return true;
    }

    // ---------------- safety ----------------

    /** Non-null when this action needs Arif's হ্যাঁ first. */
    private static String dangerReason(String type, String target,
                                       String text, String task) {
        String t = (target + " " + text).toLowerCase(Locale.ENGLISH);
        String[] send = {"send", "পাঠাও", "পাঠান", "भेजें", "भेजो", "pathao", "bhejo"};
        String[] pay = {"pay", "payment", "buy", "order", "place order",
                "checkout", "কিনুন", "অর্ডার", "টাকা দিন", "पेमेंट", "खरीदें",
                "ऑर्डर", "upi", "paytm", "gpay", "phonepe"};
        String[] del = {"delete", "remove", "মুছুন", "মুছে", "हटाएं", "मिटाएं"};
        String[] call = {"call", "কল করুন", "কল করো", "कॉल"};
        String[] security = {"password", "pin", "otp", "fingerprint",
                "face unlock", "পাসওয়ার্ড", "पासवर्ड", "factory reset",
                "reset phone", "erase"};
        if (type.startsWith("tap")) {
            for (String w : send) if (t.contains(w)) return "send the message";
            for (String w : pay) if (t.contains(w)) return "pay / place the order";
            for (String w : del) if (t.contains(w)) return "delete it";
            for (String w : call) if (t.contains(w)) return "make the call";
            for (String w : security) if (t.contains(w)) return "open a security setting";
        }
        if (type.equals("type_text")) {
            // Typing personal data (long digit runs) needs a yes.
            String digits = text.replaceAll("[^0-9]", "");
            if (digits.length() >= 10) return "type this number";
        }
        return null;
    }

    private static boolean isBankingPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String p = pkg.toLowerCase(Locale.ENGLISH);
        String[] bad = {"bank", "paytm", "phonepe", "gpay", "google.android.apps.nbu",
                "bhim", "upi", "sbi", "hdfc", "icici", "axis", "kotak",
                "payzapp", "mobikwik", "freecharge", "amazon.mShop",
                "cred", "razorpay", "wallet"};
        for (String b : bad) if (p.contains(b)) return true;
        return false;
    }

    // ---------------- AI planning ----------------

    private static String planPrompt(String task, String pkg, String screen,
                                     List<String> history, int style) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are the Screen Agent inside Black Mask AI on Arif's Android phone. ")
          .append("Task (his words): ").append(task).append("\n")
          .append("Foreground app package: ").append(pkg).append("\n")
          .append("Visible screen items (text | kind | centre x,y):\n")
          .append(screen).append("\n");
        if (!history.isEmpty()) {
            sb.append("Steps already done:\n");
            for (String h : history) sb.append("- ").append(h).append("\n");
        }
        sb.append("Choose exactly ONE next action to move toward the task. ")
          .append("Reply ONLY JSON, no other words: ")
          .append("{\"action\":\"tap_text|tap_xy|type_text|scroll|back|open_app|wait|ask_user|done\",")
          .append("\"target\":\"exact visible text to tap, or app name, or up/down for scroll\",")
          .append("\"text\":\"text to type (type_text only)\",\"x\":0,\"y\":0,")
          .append("\"say\":\"one short progress line in ")
          .append(CommandEngine.stylePromptName(style)).append("\",")
          .append("\"evidence\":\"for done: what on screen proves it\"}\n")
          .append("Rules: tap_text target must copy visible text exactly. ")
          .append("Use open_app first if the needed app is not open. ")
          .append("Never type passwords or OTP. Before send/pay/delete/call, ")
          .append("still return that tap action - the app itself asks his permission. ")
          .append("Say done ONLY when screen items prove the task finished. ")
          .append("If you need information only Arif knows, use ask_user with the question in say. ")
          .append("If the needed item is not visible, scroll or back instead of guessing coordinates.");
        return sb.toString();
    }

    private static String screenForAi(String pkg,
            List<BlackMaskAccessibilityService.AgentNode> nodes) {
        StringBuilder sb = new StringBuilder();
        int cap = 2600;
        for (BlackMaskAccessibilityService.AgentNode n : nodes) {
            String kind = n.password ? "password"
                    : n.editable ? "text-field"
                    : n.checkable ? (n.checked ? "switch-on" : "switch-off")
                    : n.clickable ? "button" : "text";
            String line = "- " + (n.text.isEmpty() ? "(no label)" : n.text)
                    + " | " + kind + " | " + n.cx + "," + n.cy;
            if (sb.length() + line.length() + 1 > cap) break;
            sb.append(line).append("\n");
        }
        if (sb.length() == 0) sb.append("(no readable items - secure or empty screen)\n");
        return sb.toString();
    }

    private static JSONObject parseAction(String raw) {
        if (raw == null) return null;
        int a = raw.indexOf('{'), b = raw.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        try {
            JSONObject j = new JSONObject(raw.substring(a, b + 1));
            if (j.optString("action", "").trim().isEmpty()) return null;
            return j;
        } catch (Exception e) {
            return null;
        }
    }

    private static String aiTimed(Context ctx, String prompt, int seconds) {
        try {
            java.util.concurrent.ExecutorService ex =
                    java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                        Thread th = new Thread(r);
                        th.setDaemon(true);
                        return th;
                    });
            java.util.concurrent.Future<String> f =
                    ex.submit(() -> CommandEngine.aiChatReply(ctx, prompt));
            String out = null;
            try {
                out = f.get(seconds, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception timeout) {
                f.cancel(true);
            }
            ex.shutdownNow();
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- small helpers ----------------

    private static void diag(Context ctx, String line) {
        JarvisService.logLine(ctx, "BLACK MASK", "🤖 Agent check: " + line);
        try {
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putString("diag_last_agent", line).apply();
        } catch (Exception ignored) {}
    }

    private static void speak(Context ctx, String text) {
        if (text == null || text.trim().isEmpty()) return;
        JarvisService.logLine(ctx, "BLACK MASK", text);
        JarvisService.speakText(ctx, text);
    }

    private static String stuckText(int style, String near) {
        String base = CommandEngine.locStyle(style,
                "I am stuck on this screen and cannot go further safely.",
                "এই স্ক্রিনে আটকে গেছি, নিরাপদে আর এগোতে পারছি না।",
                "इस स्क्रीन पर अटक गया हूँ, सुरक्षित आगे नहीं बढ़ सकता।",
                "Ei screen e atke gechi, nirapode ar egote parchi na.",
                "Is screen par atak gaya hoon, surakshit aage nahi badh sakta.");
        if (near != null && !near.isEmpty()) {
            base += CommandEngine.locStyle(style,
                    " You can tap: " + near,
                    " তুমি চাইলে চাপ দিতে পারো: " + near,
                    " तुम चाहो तो दबा सकते हो: " + near,
                    " Tumi chaile chap dite paro: " + near,
                    " Tum chaho to daba sakte ho: " + near);
        }
        return base;
    }

    private static String doneText(int style, String say, String evidence) {
        if (say != null && !say.isEmpty()) return say;
        String base = CommandEngine.locStyle(style,
                "Done, the work is finished.",
                "হয়ে গেছে, কাজটা শেষ।",
                "हो गया, काम पूरा हुआ।",
                "Hoye geche, kajta shesh.",
                "Ho gaya, kaam poora hua.");
        if (evidence != null && !evidence.isEmpty()) base += " " + evidence;
        return base;
    }

    private static String firstLabel(
            List<BlackMaskAccessibilityService.AgentNode> nodes) {
        if (nodes == null) return "";
        for (BlackMaskAccessibilityService.AgentNode n : nodes) {
            if (n.clickable && !n.text.isEmpty() && !n.password) return n.text;
        }
        return "";
    }

    private static String abbrev(String s) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
