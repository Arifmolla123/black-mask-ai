package com.blackmask.jarvis;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Screen seeing (v4.9.87, Arif's pick: "2 নম্বরটা লেখা দেখে
 * বলাটার সাথে অ্যাড করে দাও"). The screen reader only had the
 * TEXT; now the app can also LOOK at the screen - photo, video
 * frame, poster, product - and describe it in his language.
 *
 * Capture: AccessibilityService.takeScreenshot (Android 11+, no
 * consent dialog each time); fallback MediaProjection one-shot
 * consent (ScreenVisionCaptureActivity) on older Android or when
 * the accessibility screenshot is refused (secure screen, config
 * not reloaded yet). The picture is downscaled, JPEG'd, sent to
 * Gemini vision (dynamic model discovery, kind "vision", same
 * 404-rediscover-retry as song) and then thrown away - never
 * saved on the phone, never in chat history.
 *
 * Privacy guard: a password field, OTP/PIN/CVV wording, or a
 * banking/payment app on screen -> vision refuses plainly and
 * offers the masked text reading instead. Needs net + saved
 * Gemini key; without either it says so plainly and offers text.
 * Live is paused while it looks/speaks (one voice only, v4.9.85).
 */
public class ScreenVision {

    private static volatile int generation = 0;
    private static volatile boolean livePausedByVision = false;
    private static volatile Consumer<Bitmap> pendingCapture = null;

    /** Stop word / orb tap: abandon any in-flight look. */
    public static void cancel() {
        generation++;
        pendingCapture = null;
        if (livePausedByVision) {
            livePausedByVision = false;
            JarvisService.resumeLiveAfterSong(0, null);
        }
    }

    /**
     * "স্ক্রিনে কী আছে দেখো / ছবিটা দেখো / এটা কী দেখো / ছবিতে কী
     * আছে / screen dekho / photo me kya hai / look at the screen /
     * see screen" (canonical). Reading ("পড়ো"), screenshot-taking
     * and recording keep their own branches.
     */
    public static boolean isSeeAsk(String text, String rawLow, String t) {
        if (text == null) return false;
        String l = rawLow == null ? "" : rawLow;
        if (t != null && (t.equals("see screen")
                || t.startsWith("see screen ")
                || t.equals("look at screen")
                || t.startsWith("look at screen "))) return true;
        // Other screen features keep their own branches.
        String[] exclusions = {"রেকর্ড", "record", "স্ক্রিনশট", "screenshot",
                "ব্রাইটনেস", "brightness", "পড়ো", "पढ़ो", "screen poro",
                "screen padho", "read screen", "ক্যামেরা খোলো",
                "camera kholo", "open camera"};
        for (String w : exclusions) {
            if (text.contains(w) || l.contains(w)) return false;
        }
        String[] bn = {"স্ক্রিনে কী আছে দেখ", "স্ক্রিনে কি আছে দেখ",
                "স্ক্রিনটা দেখ", "স্ক্রিন দেখ", "ছবিটা দেখ", "ছবি দেখ",
                "এটা কী দেখ", "এটা কি দেখ", "ছবিতে কী আছে",
                "ছবিতে কি আছে", "ফটোতে কী আছে", "ভিডিওতে কী আছে",
                "ভিডিওটা দেখ", "পোস্টারটা দেখ", "দেখে বলো কী আছে",
                "দেখে বলো কি আছে"};
        for (String w : bn) if (text.contains(w)) return true;
        String[] hi = {"स्क्रीन देख", "स्क्रीन पर क्या है देख", "फोटो देख",
                "फोटो में क्या है", "तस्वीर देख", "वीडियो देख",
                "देखकर बताओ क्या है", "ये क्या है देख"};
        for (String w : hi) if (text.contains(w)) return true;
        String[] en = {"screen dekho", "screen ta dekho", "chhobita dekho",
                "chobi dekho", "photo dekho", "eta ki dekho",
                "chobite ki ache", "photo me kya hai", "photo mein kya hai",
                "screen par kya hai dekho", "dekhe bolo ki ache",
                "look at the screen", "look at screen", "see the screen",
                "see screen", "what is in this picture",
                "what is in this photo", "what is in this image",
                "describe the screen", "describe this picture",
                "describe this photo", "describe this image"};
        for (String w : en) if (l.contains(w)) return true;
        return false;
    }

    /** Explicit ask: "স্ক্রিনে কী আছে দেখো" (+ optional question). */
    public static void start(Context ctx, int lang, int style,
                             CommandEngine.Reply reply, String question) {
        final Context appCtx = ctx.getApplicationContext();
        final int gen = ++generation;
        CommandEngine.screenReadingActive = true;
        livePausedByVision = JarvisService.pauseLiveForSong();
        if (!BlackMaskAccessibilityService.isEnabled(appCtx)
                || !BlackMaskAccessibilityService.isRunning()) {
            finish(appCtx, style, gen, loc(style,
                    "Screen seeing needs auto-tap on. Go to Settings and turn on Auto-tap (Accessibility) for Black Mask AI, then try again.",
                    "স্ক্রিন দেখতে অটো-ট্যাপ চালু লাগবে। সেটিংসে গিয়ে Black Mask AI-এর অটো-ট্যাপ (Accessibility) চালু করো, তারপর আবার বলো।",
                    "स्क्रीन देखने के लिए ऑटो-टैप चालू चाहिए। सेटिंग्स में जाकर Black Mask AI का ऑटो-टैप (Accessibility) चालू करो, फिर बोलो।",
                    "Screen dekhte auto-tap chalu lagbe. Settings e giye Black Mask AI er auto-tap (Accessibility) chalu koro, tarpor abar bolo.",
                    "Screen dekhne ke liye auto-tap chalu chahiye. Settings mein jaakar Black Mask AI ka auto-tap (Accessibility) chalu karo, phir bolo."),
                    reply);
            return;
        }
        sayLine(appCtx, reply, loc(style,
                "Wait a moment, I am looking at the screen.",
                "একটু দাঁড়াও, স্ক্রিনটা দেখছি।",
                "थोड़ा रुको, स्क्रीन देख रहा हूँ।",
                "Ektu darao, screen ta dekhchi.",
                "Thoda ruko, screen dekh raha hoon."));
        new Thread(() -> look(appCtx, lang, style, reply, question, gen, false))
                .start();
    }

    /**
     * Auto-vision from smart screen-read: the screen is mostly a
     * picture/video with little text, so looking beats reading.
     * Caller already spoke the intro; we say we are looking.
     * Returns false when vision cannot run (no key/net, sensitive)
     * so the caller falls back to text explain.
     */
    public static boolean tryAutoVision(Context ctx, int lang, int style,
                                        List<String> items, int gen) {
        if (!CommandEngine.isOnline(ctx) || !CommandEngine.hasGeminiKey(ctx)) {
            return false;
        }
        int chars = 0;
        if (items != null) for (String it : items) chars += it.length();
        if (chars > 160) return false;
        if (!BlackMaskAccessibilityService.hasLargeImage()) return false;
        if (looksSensitive(ctx, items)) return false;
        final Context appCtx = ctx.getApplicationContext();
        livePausedByVision = JarvisService.pauseLiveForSong();
        deliver(appCtx, loc(style,
                "This screen is mostly a picture, so I am looking at it.",
                "এই স্ক্রিনে বেশিরভাগ ছবি, তাই দেখে বলছি।",
                "इस स्क्रीन पर ज़्यादातर तस्वीर है, इसलिए देखकर बताता हूँ।",
                "Ei screen e beshirbhag chhobi, tai dekhe bolchi.",
                "Is screen par zyadatar tasveer hai, isliye dekhkar batata hoon."));
        new Thread(() -> look(appCtx, lang, style, null, "", gen, true)).start();
        return true;
    }

    /** Explicit look: own generation. Auto look: the screen-read
     * generation, so থামো during a read also stops the look. */
    private static boolean stopped(int gen, boolean auto) {
        return auto ? gen != CommandEngine.screenReadGeneration
                : gen != generation;
    }

    private static void look(Context ctx, int lang, int style,
                             CommandEngine.Reply reply, String question,
                             int gen, boolean auto) {
        List<String> items = BlackMaskAccessibilityService.collectScreenText(lang);
        if (stopped(gen, auto)) { resumeLive(ctx, style, 0); return; }
        if (looksSensitive(ctx, items)) {
            finish(ctx, style, gen, loc(style,
                    "This screen looks like a password, OTP or banking screen, so I will not look at it or send its picture anywhere. Say read screen and I will read the text with secrets hidden.",
                    "এই স্ক্রিনটা পাসওয়ার্ড, OTP বা ব্যাংকের স্ক্রিন মনে হচ্ছে, তাই আমি এটা দেখবো না, ছবিও কোথাও পাঠাবো না। স্ক্রিনটা পড়ো বললে গোপন জিনিস লুকিয়ে লেখা পড়ে শোনাবো।",
                    "यह स्क्रीन पासवर्ड, OTP या बैंक की स्क्रीन लगती है, इसलिए मैं इसे नहीं देखूँगा और इसकी तस्वीर कहीं नहीं भेजूँगा। स्क्रीन पढ़ो बोलो तो गुप्त चीज़ें छिपाकर लिखा पढ़ दूँगा।",
                    "Ei screen ta password, OTP ba bank er screen mone hocche, tai ami eta dekhbo na, chhobio kothao pathabo na. Screen ta poro bolle gopon jinis lukiye lekha pore shonabo.",
                    "Ye screen password, OTP ya bank ki screen lagti hai, isliye main ise nahi dekhunga aur iski tasveer kahin nahi bhejunga. Screen padho bolo to gupt cheezein chhupakar likha padh dunga."),
                    reply);
            return;
        }
        if (!CommandEngine.isOnline(ctx)) {
            finish(ctx, style, gen, loc(style,
                    "No net, so I cannot look at the screen picture. Say read screen and I will read the text instead.",
                    "নেট নেই, তাই স্ক্রিনের ছবি দেখতে পারছি না। স্ক্রিনটা পড়ো বললে লেখা পড়ে শোনাবো।",
                    "नेट नहीं है, इसलिए स्क्रीन की तस्वीर नहीं देख सकता। स्क्रीन पढ़ो बोलो तो लिखा पढ़ दूँगा।",
                    "Net nei, tai screen er chhobi dekhte parchi na. Screen ta poro bolle lekha pore shonabo.",
                    "Net nahi hai, isliye screen ki tasveer nahi dekh sakta. Screen padho bolo to likha padh dunga."),
                    reply);
            return;
        }
        if (!CommandEngine.hasGeminiKey(ctx)) {
            finish(ctx, style, gen, loc(style,
                    "Screen seeing needs your free Gemini key. Open Settings in the app and tap GET FREE KEY, save the key, then ask again. Until then, say read screen and I will read the text.",
                    "স্ক্রিন দেখতে তোমার ফ্রি Gemini key লাগবে। অ্যাপের Settings-এ গিয়ে GET FREE KEY চাপ দিয়ে key-টা সেভ করো, তারপর আবার বলো। ততক্ষণ স্ক্রিনটা পড়ো বললে লেখা পড়ে শোনাবো।",
                    "स्क्रीन देखने के लिए तुम्हारी फ्री Gemini key चाहिए। ऐप की Settings में जाकर GET FREE KEY दबाकर key सेव करो, फिर बोलो। तब तक स्क्रीन पढ़ो बोलो तो लिखा पढ़ दूँगा।",
                    "Screen dekhte tomar free Gemini key lagbe. App er Settings e giye GET FREE KEY chap diye key ta save koro, tarpor abar bolo. Totokkhon screen ta poro bolle lekha pore shonabo.",
                    "Screen dekhne ke liye tumhari free Gemini key chahiye. App ki Settings mein jaakar GET FREE KEY dabakar key save karo, phir bolo. Tab tak screen padho bolo to likha padh dunga."),
                    reply);
            return;
        }
        capture(ctx, bitmap -> {
            if (stopped(gen, auto)) {
                if (bitmap != null) bitmap.recycle();
                resumeLive(ctx, style, 0);
                return;
            }
            if (bitmap == null) {
                finish(ctx, style, gen, loc(style,
                        "I could not take the screen picture - some apps hide their screen. Say read screen and I will read the text instead.",
                        "স্ক্রিনের ছবিটা নিতে পারলাম না — কিছু অ্যাপ তাদের স্ক্রিন লুকিয়ে রাখে। স্ক্রিনটা পড়ো বললে লেখা পড়ে শোনাবো।",
                        "स्क्रीन की तस्वीर नहीं ले पाया — कुछ ऐप अपनी स्क्रीन छिपाते हैं। स्क्रीन पढ़ो बोलो तो लिखा पढ़ दूँगा।",
                        "Screen er chhobita nite parlam na - kichu app tader screen lukiye rakhe. Screen ta poro bolle lekha pore shonabo.",
                        "Screen ki tasveer nahi le paya - kuch app apni screen chhupate hain. Screen padho bolo to likha padh dunga."),
                        reply);
                return;
            }
            new Thread(() -> {
                String answer = null;
                String err = "net";
                try {
                    String[] res = askGeminiVision(ctx, bitmap, style, question);
                    answer = res[0];
                    err = res[1];
                } finally {
                    bitmap.recycle(); // never stored
                }
                if (stopped(gen, auto)) { resumeLive(ctx, style, 0); return; }
                if (answer == null || answer.trim().isEmpty()) {
                    finish(ctx, style, gen, failureLine(style, err), reply);
                    return;
                }
                String clean = answer.trim().replace("**", "")
                        .replace("#", "").trim();
                if (clean.length() > 1200) clean = clean.substring(0, 1200);
                finish(ctx, style, gen, clean, reply);
            }).start();
        });
    }

    /** Accessibility screenshot first; MediaProjection consent
     * one-shot as fallback (older Android / refused capture). */
    private static void capture(Context ctx, Consumer<Bitmap> cb) {
        BlackMaskAccessibilityService.captureScreenshot(bitmap -> {
            if (bitmap != null) {
                cb.accept(bitmap);
                return;
            }
            // Fallback needs his one tap on Android's consent box.
            pendingCapture = cb;
            try {
                Intent i = new Intent(ctx, ScreenVisionCaptureActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception e) {
                pendingCapture = null;
                cb.accept(null);
                return;
            }
            // Consent never answered: give up after 60s.
            new Thread(() -> {
                try { Thread.sleep(60000); } catch (Exception ignored) {}
                Consumer<Bitmap> pending = pendingCapture;
                if (pending == cb) {
                    pendingCapture = null;
                    cb.accept(null);
                }
            }).start();
        });
    }

    /** Called by the capture activity/service with the frame. */
    public static void onCaptureResult(Bitmap bitmap) {
        Consumer<Bitmap> cb = pendingCapture;
        pendingCapture = null;
        if (cb != null) cb.accept(bitmap);
        else if (bitmap != null) bitmap.recycle();
    }

    /** Password field / OTP-PIN-CVV wording / banking-payment app. */
    static boolean looksSensitive(Context ctx, List<String> items) {
        if (BlackMaskAccessibilityService.hasPasswordField()) return true;
        String pkg = BlackMaskAccessibilityService.currentPackage()
                .toLowerCase(Locale.ENGLISH);
        String[] bankPkgs = {"bank", "paytm", "phonepe", "google.android.apps.nbu",
                "bhim", "upi", "gpay", "amazonpay", "mobikwik", "freecharge"};
        for (String b : bankPkgs) if (pkg.contains(b)) return true;
        if (items == null) return false;
        String[] words = {"otp", "one time password", "one-time password",
                "cvv", "enter pin", "enter your pin", "upi pin",
                "ওটিপি", "পাসওয়ার্ড দাও", "পিন দাও", "पासवर्ड डालो",
                "पिन डालो", "otp din", "otp dao"};
        for (String it : items) {
            String low = it.toLowerCase(Locale.ENGLISH);
            for (String w : words) {
                if (low.contains(w) || it.contains(w)) return true;
            }
        }
        return false;
    }

    /** Send the picture to Gemini vision. Models from discovery
     * (kind "vision"); 404/400 drops the model, rediscovers once.
     * Returns {answer, errorKind}; raw HTTP JSON never surfaces. */
    private static String[] askGeminiVision(Context ctx, Bitmap bitmap,
                                            int style, String question) {
        String q = question == null ? "" : question.trim();
        String prompt = "This is a screenshot of the user's phone screen. "
                + "Describe simply what is in the picture: the photo, video frame, "
                + "poster, product, place or activity you see, and summarise any "
                + "important visible text in short. If people are visible, describe "
                + "only what they are doing - never try to name or identify a real "
                + "person. Never read out passwords, OTPs, PINs, card or account "
                + "numbers even if visible; skip secrets completely. "
                + (q.isEmpty() ? ""
                        : "The user asked: \"" + q + "\" - answer that question "
                        + "from the picture first. ")
                + "A few short plain sentences, no headings, no bullet points, "
                + "no markdown. Reply ONLY in "
                + CommandEngine.stylePromptName(style) + ", no other language.";
        return askGeminiImage(ctx, bitmap, prompt);
    }

    /**
     * Screen Agent vision planning (v4.9.97): screenshot + prompt to
     * Gemini vision, synchronously (agent loop thread). Returns the
     * raw model text or null when vision cannot run (no key, net
     * off, sensitive screen, capture refused). The bitmap is held in
     * memory only and recycled here - never stored. No
     * MediaProjection fallback mid-task: a consent box would break
     * the task, so a refused accessibility capture just falls back
     * to node-tree planning in the agent.
     */
    public static String planAction(Context ctx, String prompt) {
        if (!CommandEngine.isOnline(ctx) || !CommandEngine.hasGeminiKey(ctx)) {
            return null;
        }
        List<String> items = BlackMaskAccessibilityService.collectScreenText(1);
        if (looksSensitive(ctx, items)) {
            diag(ctx, "vision planning refused: sensitive screen");
            return null;
        }
        final Bitmap[] holder = new Bitmap[1];
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        BlackMaskAccessibilityService.captureScreenshot(bitmap -> {
            holder[0] = bitmap;
            latch.countDown();
        });
        try {
            if (!latch.await(6, java.util.concurrent.TimeUnit.SECONDS)) {
                diag(ctx, "vision planning: capture timed out");
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        Bitmap bitmap = holder[0];
        if (bitmap == null) {
            diag(ctx, "vision planning: capture refused");
            return null;
        }
        try {
            String[] res = askGeminiImage(ctx, bitmap, prompt);
            if (res[0] != null && !res[0].trim().isEmpty()) {
                diag(ctx, "vision planning answered");
                return res[0];
            }
            diag(ctx, "vision planning failed: " + res[1]);
            return null;
        } finally {
            bitmap.recycle(); // never stored
        }
    }

    private static String[] askGeminiImage(Context ctx, Bitmap bitmap,
                                           String prompt) {
        String key = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("gemini_key", "");
        if (key.isEmpty()) return new String[]{null, "key empty"};
        String b64;
        try {
            Bitmap small = bitmap;
            int w = bitmap.getWidth(), h = bitmap.getHeight();
            int max = 1024;
            if (w > max || h > max) {
                float scale = (float) max / Math.max(w, h);
                small = Bitmap.createScaledBitmap(bitmap,
                        Math.max(1, Math.round(w * scale)),
                        Math.max(1, Math.round(h * scale)), true);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 72, bos);
            if (small != bitmap) small.recycle();
            b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) {
            return new String[]{null, "net"};
        }
        String lastErr = "net";
        Set<String> tried = new HashSet<>();
        for (int round = 0; round < 2; round++) {
            List<String> models = round == 0
                    ? GeminiModels.candidates(ctx, key, "vision")
                    : GeminiModels.rediscover(ctx, key, "vision");
            int attempts = 0;
            for (String model : models) {
                if (tried.contains(model) || attempts >= 6) continue;
                tried.add(model);
                attempts++;
                HttpURLConnection conn = null;
                try {
                    URL url = new URL("https://generativelanguage.googleapis.com"
                            + "/v1beta/models/" + model + ":generateContent");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("x-goog-api-key", key.trim());
                    conn.setConnectTimeout(30000);
                    conn.setReadTimeout(60000);
                    conn.setDoOutput(true);
                    JSONObject body = new JSONObject();
                    JSONArray contents = new JSONArray();
                    JSONObject content = new JSONObject();
                    JSONArray parts = new JSONArray();
                    parts.put(new JSONObject().put("text", prompt));
                    JSONObject inline = new JSONObject();
                    inline.put("mimeType", "image/jpeg");
                    inline.put("data", b64);
                    parts.put(new JSONObject().put("inlineData", inline));
                    content.put("parts", parts);
                    contents.put(content);
                    body.put("contents", contents);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.toString().getBytes("UTF-8"));
                    }
                    int code = conn.getResponseCode();
                    if (code != 200) {
                        String em = "";
                        try {
                            java.io.InputStream es = conn.getErrorStream();
                            if (es != null) {
                                BufferedReader er = new BufferedReader(
                                        new InputStreamReader(es, "UTF-8"));
                                StringBuilder eb = new StringBuilder();
                                String el;
                                while ((el = er.readLine()) != null) eb.append(el);
                                er.close();
                                em = eb.toString();
                            }
                        } catch (Exception ignored) {}
                        if (code == 404) {
                            GeminiModels.markDead(ctx, "vision", model);
                            lastErr = "model unavailable";
                        } else if (code == 400 || code == 401 || code == 403) {
                            if (em.contains("API_KEY") || em.contains("api key")
                                    || em.contains("API key") || code != 400) {
                                return new String[]{null, "key rejected"};
                            }
                            GeminiModels.markDead(ctx, "vision", model);
                            lastErr = "model unavailable";
                        } else if (code == 429) {
                            lastErr = "quota";
                        } else {
                            lastErr = "net";
                        }
                        continue;
                    }
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                    JSONObject res = new JSONObject(sb.toString());
                    String out = res.getJSONArray("candidates").getJSONObject(0)
                            .getJSONObject("content").getJSONArray("parts")
                            .getJSONObject(0).getString("text").trim();
                    if (!out.isEmpty()) {
                        GeminiModels.markGood(ctx, "vision", model);
                        diag(ctx, "described with model " + model);
                        return new String[]{out, ""};
                    }
                    lastErr = "net";
                } catch (Exception e) {
                    lastErr = "net";
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            if (!lastErr.startsWith("model")) break;
            diag(ctx, "searching Google for a working vision model");
        }
        return new String[]{null, lastErr};
    }

    private static String failureLine(int style, String err) {
        if ("key rejected".equals(err) || "key empty".equals(err)) {
            return loc(style,
                    "Google refused the saved key, so I could not look at the screen. Check the key in Settings, or say read screen for the text.",
                    "সেভ করা key-টা গুগল মানছে না, তাই স্ক্রিন দেখতে পারলাম না। Settings-এ key-টা ঠিক করো, নয়তো স্ক্রিনটা পড়ো বললে লেখা পড়ে শোনাবো।",
                    "सेव की हुई key गूगल नहीं मान रहा, इसलिए स्क्रीन नहीं देख पाया। Settings में key ठीक करो, या स्क्रीन पढ़ो बोलो तो लिखा पढ़ दूँगा।",
                    "Save kora key ta Google manchhe na, tai screen dekhte parlam na. Settings e key ta thik koro, noy to screen ta poro bolle lekha pore shonabo.",
                    "Save ki hui key Google nahi maan raha, isliye screen nahi dekh paya. Settings mein key theek karo, ya screen padho bolo to likha padh dunga.");
        }
        if ("quota".equals(err)) {
            return loc(style,
                    "Today's free limit for looking is finished. Try again later, or say read screen for the text.",
                    "আজকের ফ্রি দেখার সীমা শেষ হয়ে গেছে। পরে আবার চেষ্টা করো, নয়তো স্ক্রিনটা পড়ো বললে লেখা পড়ে শোনাবো।",
                    "आज की फ्री देखने की सीमा खत्म हो गई। बाद में फिर कोशिश करो, या स्क्रीन पढ़ो बोलो तो लिखा पढ़ दूँगा।",
                    "Ajker free dekhar sima shesh hoye geche. Pore abar chesta koro, noy to screen ta poro bolle lekha pore shonabo.",
                    "Aaj ki free dekhne ki seema khatm ho gayi. Baad mein phir koshish karo, ya screen padho bolo to likha padh dunga.");
        }
        return loc(style,
                "I could not reach the AI to look at the screen. Check the net and try again, or say read screen for the text.",
                "AI-এর সাথে যোগাযোগ হলো না, তাই স্ক্রিন দেখতে পারলাম না। নেট দেখে আবার বলো, নয়তো স্ক্রিনটা পড়ো বললে লেখা পড়ে শোনাবো।",
                "AI से संपर्क नहीं हुआ, इसलिए स्क्रीन नहीं देख पाया। नेट देखकर फिर बोलो, या स्क्रीन पढ़ो बोलो तो लिखा पढ़ दूँगा।",
                "AI er sathe jogajog holo na, tai screen dekhte parlam na. Net dekhe abar bolo, noy to screen ta poro bolle lekha pore shonabo.",
                "AI se sampark nahi hua, isliye screen nahi dekh paya. Net dekhkar phir bolo, ya screen padho bolo to likha padh dunga.");
    }

    /** Speak locally (Live paused) or via reply; tell Live model
     * to stay silent in a tool call - the app answers itself. */
    private static void sayLine(Context ctx, CommandEngine.Reply reply,
                                String text) {
        if (livePausedByVision) {
            deliver(ctx, text);
            if (reply != null && CommandEngine.liveToolCallInProgress) {
                reply.say("The app is looking at the screen itself and will "
                        + "speak the answer. Say nothing about the screen.");
            }
        } else if (reply != null) {
            reply.say(text);
        } else {
            deliver(ctx, text);
        }
    }

    private static void finish(Context ctx, int style, int gen, String text,
                               CommandEngine.Reply reply) {
        CommandEngine.screenReadingActive = false;
        deliver(ctx, text);
        if (reply != null && CommandEngine.liveToolCallInProgress
                && livePausedByVision) {
            // Tool result already carried the silence instruction
            // from sayLine; nothing more to relay.
        }
        resumeLive(ctx, style, text.length());
    }

    private static void deliver(Context ctx, String text) {
        JarvisService.logLine(ctx, "BLACK MASK", text);
        JarvisService.speakQueued(ctx, chunkSentences(text));
    }

    private static void resumeLive(Context ctx, int style, int spokenLen) {
        if (!livePausedByVision) return;
        livePausedByVision = false;
        long delay = Math.min(12000, 1200 + spokenLen * 70L);
        final Context appCtx = ctx.getApplicationContext();
        JarvisService.resumeLiveAfterSong(delay, () -> deliver(appCtx,
                loc(style,
                        "Live Talk has turned off. Tap the orb to turn it on again.",
                        "Live Talk বন্ধ হয়ে গেছে। অর্বে চাপ দিলে আবার চালু হবে।",
                        "Live Talk बंद हो गया। ऑर्ब दबाने से फिर चालू होगा।",
                        "Live Talk bondho hoye geche. Orb e chap dile abar chalu hobe.",
                        "Live Talk band ho gaya. Orb dabane se phir chalu hoga.")));
    }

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

    private static void diag(Context ctx, String msg) {
        try {
            ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putString("diag_last_vision", msg).apply();
        } catch (Exception ignored) {}
        JarvisService.logLine(ctx, "BLACK MASK", "👁 Screen check: " + msg);
    }

    private static String loc(int style, String en, String bn, String hi,
                              String romanBn, String romanHi) {
        return CommandEngine.locStyle(style, en, bn, hi, romanBn, romanHi);
    }
}
