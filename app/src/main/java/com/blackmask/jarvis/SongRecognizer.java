package com.blackmask.jarvis;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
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
import java.util.Locale;

/**
 * Song recognition (v4.9.71, Arif's pick "গান চেনা").
 *
 * "কোন গান বাজছে?" records ~8 seconds of mic audio and, when a
 * Gemini key is saved, sends the clip to Gemini (inline_data wav)
 * to identify title + singer. Without a key it asks Arif to say
 * one line of the song and identifies from the lyrics words via
 * the free AI; if that fails it explains the free-key route.
 * The clip is never stored on the phone and never uploaded
 * anywhere except Gemini on the key path. "থামো" / orb tap
 * cancels via the generation counter.
 */
public class SongRecognizer {

    private static volatile boolean active = false;
    private static volatile int lastPeak = 0;
    private static volatile int lastRms = 0;
    private static volatile int lastRate = 0;
    private static volatile int lastBytes = 0;
    private static volatile int lastClipPct = 0;
    private static volatile String lastModel = "";
    private static volatile int generation = 0;
    // Live paused by us for the clip (v4.9.77): resume afterwards.
    private static volatile boolean livePausedBySong = false;
    private static volatile int lastSpokenLen = 0;

    public static boolean isActive() { return active; }

    /** Cancel recording/identifying (stop word, orb tap, Live off). */
    public static void cancel() {
        generation++;
        active = false;
        JarvisService.releaseMicAfterSong();
        if (livePausedBySong) {
            livePausedBySong = false;
            JarvisService.resumeLiveAfterSong(0, null);
        }
    }

    /** Speak a line locally when Live is paused (the model cannot
     * speak, and must not relay in its own voice); otherwise use
     * the normal reply path. In a Live tool call, also tell the
     * model to stay silent - the app answers itself. */
    private static void sayLine(Context ctx, CommandEngine.Reply reply,
                                String text) {
        if (livePausedBySong) {
            deliver(ctx, text);
            if (CommandEngine.liveToolCallInProgress) {
                reply.say("The app is handling the song itself and will speak "
                        + "the answer. Say nothing about the song.");
            }
        } else {
            reply.say(text);
        }
    }

    /** Resume Live after our spoken line has had time to play;
     * if the session died while paused, say so in his language. */
    private static void resumeLive(Context ctx, int style, int spokenLen) {
        if (!livePausedBySong) return;
        livePausedBySong = false;
        long delay = Math.min(12000, 1200 + spokenLen * 70L);
        final Context appCtx = ctx.getApplicationContext();
        JarvisService.resumeLiveAfterSong(delay, () -> {
            diag(appCtx, "Live resume failed");
            deliver(appCtx, loc(style,
                    "Live Talk has turned off. Tap the orb to turn it on again.",
                    "Live Talk বন্ধ হয়ে গেছে। অর্বে চাপ দিলে আবার চালু হবে।",
                    "Live Talk बंद हो गया। ऑर्ब दबाने से फिर चालू होगा।",
                    "Live Talk bondho hoye geche. Orb e chap dile abar chalu hobe.",
                    "Live Talk band ho gaya. Orb dabane se phir chalu hoga."));
        });
    }

    /** "কোন গান বাজছে / গানটা চেনো / ye kaun sa gaana hai /
     * what song is this / identify song" (Live canonical). */
    public static boolean isSongAsk(String text, String low) {
        if (text == null) return false;
        String l = low == null ? text.toLowerCase(Locale.ENGLISH) : low;
        if (l.equals("identify song") || l.startsWith("identify song ")
                || l.equals("recognize song") || l.startsWith("recognize song ")
                || l.contains("what song is this") || l.contains("which song is this")
                || l.contains("what song is playing") || l.contains("which song is playing")
                || l.contains("name this song") || l.contains("song recognition")
                || l.contains("find song") || l.contains("find the song")
                || l.contains("find this song") || l.contains("song find")
                || l.contains("gan find") || l.contains("gana find")) {
            return true;
        }
        // Bengali: গান + question/identify word. Guard "গান চালাও/
        // গান শোনাও" (play a song) - those have no question word.
        if (text.contains("রিংটোন") || text.contains("সুরটা")
                || text.contains("সুর কোন") || l.contains("ringtone")
                || l.contains("tune ta") || text.contains("रिंगटोन")
                || text.contains("धुन")) {
            return true;
        }
        if (text.contains("গান") && (text.contains("কোন") || text.contains("চেন")
                || text.contains("কী গান") || text.contains("কি গান")
                || text.contains("গানটা কী") || text.contains("গানটা কি")
                || text.contains("গান কী") || text.contains("গান কি")
                || text.contains("ফাইন্ড") || text.contains("খুঁজে দাও")
                || text.contains("খুজে দাও") || text.contains("শুনে বলো")
                || text.contains("বাজছে") || text.contains("বাজতেছে")
                || text.contains("নাম কী") || text.contains("নাম কি")
                || text.contains("নাম বলো"))) {
            return true;
        }
        // Hindi: कौन सा गाना / गाना पहचानो
        if ((text.contains("गाना") || text.contains("गाने"))
                && (text.contains("कौन") || text.contains("पहचान")
                || text.contains("कौनसा") || text.contains("कौन सा")
                || text.contains("बज रहा") || text.contains("नाम क्या"))) {
            return true;
        }
        // Roman: kaun sa gaana / kon gan / gan ta cheno
        if ((l.contains("gaana") || l.contains("gana") || l.contains("gan")
                || l.contains("song"))
                && (l.contains("kaun") || l.contains("kon gan")
                || l.contains("find") || l.contains("khuje dao")
                || l.contains("cheno") || l.contains("pehchano")
                || l.contains("bajche") || l.contains("baj raha")
                || l.contains("gan ta ki") || l.contains("song name")
                || l.contains("identify") || l.contains("recognize"))) {
            return true;
        }
        return false;
    }

    private static String loc(int style, String en, String bn, String hi,
                              String romanBn, String romanHi) {
        return CommandEngine.locStyle(style, en, bn, hi, romanBn, romanHi);
    }

    /** Chat diagnostic line: last song attempt stage/result, so a
     * failure is visible instead of silent (v4.9.75). */
    private static void diag(Context ctx, String msg) {
        // Persist for the Tools page line too (v4.9.76): Arif
        // could not find the Song check line in Chat at all.
        String stamp = new java.text.SimpleDateFormat("HH:mm",
                Locale.ENGLISH).format(new java.util.Date());
        ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                .putString("diag_last_song", stamp + " " + msg).apply();
        JarvisService.logLine(ctx, "BLACK MASK", "🎵 Song check: " + msg);
    }

    private static void deliver(Context ctx, String text) {
        lastSpokenLen = text == null ? 0 : text.length();
        JarvisService.logLine(ctx, "BLACK MASK", text);
        ArrayList<String> chunks = new ArrayList<>();
        chunks.add(text);
        JarvisService.speakQueued(ctx, chunks);
    }

    /**
     * Start recognition. Key path: record + Gemini. No key: ask
     * for one lyric line (pending state, next utterance answers).
     */
    private static volatile boolean tuneMode = false;

    public static void start(Context ctx, int style, CommandEngine.Reply reply) {
        start(ctx, style, reply, false);
    }

    public static void start(Context ctx, int style, CommandEngine.Reply reply,
                             boolean tune) {
        tuneMode = tune;
        diag(ctx, "request heard" + (tune ? " (ringtone/tune)" : ""));
        if (active) {
            diag(ctx, "already listening");
            reply.say(loc(style, "I am already listening to the song.",
                    "আমি ইতিমধ্যে গানটা শুনছি।",
                    "मैं पहले से गाना सुन रहा हूँ।",
                    "Ami itimodhye ganta shunchi.",
                    "Main pehle se gaana sun raha hoon."));
            return;
        }
        // v4.9.77: Live Talk no longer blocks song recognition.
        // Pause its mic+playback (session stays open), record and
        // answer locally, then resume it. Arif's screenshot showed
        // Live answering itself and then "Live Talk holding mic".
        livePausedBySong = JarvisService.pauseLiveForSong();
        if (livePausedBySong) diag(ctx, "Live paused for song");
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            diag(ctx, "mic permission off");
            sayLine(ctx, reply, loc(style,
                    "Mic permission is off, so I cannot hear the song. Turn on microphone permission for Black Mask AI in phone Settings, Apps, then ask again.",
                    "মাইকের অনুমতি বন্ধ আছে, তাই গান শুনতে পারছি না। ফোনের Settings → Apps → Black Mask AI → Permissions থেকে Microphone চালু করে আবার বলো।",
                    "माइक की अनुमति बंद है, इसलिए गाना नहीं सुन सकता। फोन Settings → Apps → Black Mask AI → Permissions से Microphone चालू करके फिर बोलो।",
                    "Mic er onumoti bondho ache, tai gan shunte parchi na. Phone er Settings, Apps, Black Mask AI, Permissions theke Microphone chalu kore abar bolo.",
                    "Mic ki anumati band hai, isliye gaana nahi sun sakta. Phone Settings, Apps, Black Mask AI, Permissions se Microphone chalu karke phir bolo."));
            resumeLive(ctx, style, lastSpokenLen);
            return;
        }
        if (!CommandEngine.isOnline(ctx)) {
            diag(ctx, "no net");
            sayLine(ctx, reply, loc(style,
                    "No net, so I cannot identify the song. Turn on the net and ask again.",
                    "নেট নেই, তাই গান চিনতে পারছি না। নেট চালু করে আবার বলো।",
                    "नेट नहीं है, इसलिए गाना पहचान नहीं सकता। नेट चालू करके फिर बोलो।",
                    "Net nei, tai gan chinte parchi na. Net chalu kore abar bolo.",
                    "Net nahi hai, isliye gaana pehchan nahi sakta. Net chalu karke phir bolo."));
            resumeLive(ctx, style, lastSpokenLen);
            return;
        }
        if (!CommandEngine.hasGeminiKey(ctx)) {
            diag(ctx, "no Gemini key, lyrics route");
            // Lyrics route: remember we are waiting for one line.
            ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                    .putLong("song_lyrics_time", System.currentTimeMillis())
                    .putInt("song_lyrics_style", style)
                    .apply();
            sayLine(ctx, reply, loc(style,
                    "To identify a song or ringtone by listening, I need the free Gemini key "
                            + "(Settings, GET FREE KEY). For now, say one line of the song, "
                            + "or hum the tune / say where you heard it, and I will guess "
                            + "from that - it will be a guess, not sure.",
                    "শুনে গান চিনতে ফ্রি Gemini key লাগবে (Settings-এ GET FREE KEY)। "
                            + "এখন গানটার এক লাইন বলো, বা সুরটা গুনগুন করো / কোথায় শুনেছো বলো, সেটা থেকে আন্দাজ করছি — সেটা আন্দাজই হবে, নিশ্চিত নয়।",
                    "सुनकर गाना पहचानने के लिए फ्री Gemini key चाहिए "
                            + "(Settings में GET FREE KEY)। अभी गाने की एक लाइन बोलो, "
                            + "शब्दों से पहचानने की कोशिश करता हूँ।",
                    "Shune gan chinte free Gemini key lagbe (Settings e GET FREE KEY). "
                            + "Ekhon gantar ek line bolo, kotha shune chenar chesta korchi.",
                    "Sunkar gaana pehchanne ke liye free Gemini key chahiye "
                            + "(Settings mein GET FREE KEY). Abhi gaane ki ek line bolo, "
                            + "shabdon se pehchanne ki koshish karta hoon."));
            resumeLive(ctx, style, lastSpokenLen);
            return;
        }
        final int gen = ++generation;
        active = true;
        // v4.9.76: take the mic away from the speech recognizer
        // first - continuous mode was restarting itself mid-clip
        // and starving the recording to silence.
        JarvisService.holdMicForSong();
        sayLine(ctx, reply, loc(style, "Listening to the song for a few seconds...",
                "শুনছি... কয়েক সেকেন্ড গানটা বাজতে দাও।",
                "सुन रहा हूँ... कुछ सेकंड गाना बजने दो।",
                "Shunchi... koyek second ganta bajte dao.",
                "Sun raha hoon... kuch second gaana bajne do."));
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
          try {
            // Let the recognizer die and the "শুনছি" intro finish,
            // so the clip holds the song, not our own voice.
            try { Thread.sleep(1400); } catch (Exception ignored) {}
            if (gen != generation) return;
            byte[] wav = recordWav(gen);
            if (gen != generation) return;
            if (wav == null) {
                active = false;
                diag(appCtx, "recording failed (mic busy/permission)");
                deliver(appCtx, loc(style,
                        "I could not record the song. If Live Talk is on, turn it off "
                                + "and ask again near the speaker.",
                        "গানটা রেকর্ড করতে পারলাম না। Live Talk চালু থাকলে বন্ধ করে "
                                + "স্পিকারের কাছে গিয়ে আবার বলো।",
                        "गाना रिकॉर्ड नहीं कर पाया। Live Talk चालू हो तो बंद करके "
                                + "स्पीकर के पास जाकर फिर बोलो।",
                        "Ganta record korte parlam na. Live Talk chalu thakle bondho kore "
                                + "speaker er kache giye abar bolo.",
                        "Gaana record nahi kar paya. Live Talk chalu ho to band karke "
                                + "speaker ke paas jaakar phir bolo."));
                return;
            }
            diag(appCtx, "recorded peak=" + lastPeak + " rms=" + lastRms
                    + " clip=" + lastClipPct + "% rate=" + lastRate
                    + " bytes=" + lastBytes);
            if (lastPeak < 180) {
                active = false;
                diag(appCtx, "too quiet, peak=" + lastPeak + " rms=" + lastRms);
                deliver(appCtx, loc(style,
                        "The song is too quiet, I could barely hear it. Play it louder or bring the phone near the speaker, then ask again.",
                        "গানটা খুব আস্তে বাজছে, প্রায় শুনতেই পেলাম না। জোরে বাজাও বা ফোনটা স্পিকারের কাছে নিয়ে আবার বলো।",
                        "गाना बहुत धीरे बज रहा है, मुश्किल से सुन पाया। ज़ोर से बजाओ या फोन स्पीकर के पास ले जाकर फिर बोलो।",
                        "Ganta khub aste bajche, pray shuntei pelam na. Jore bajao ba phone ta speaker er kache niye abar bolo.",
                        "Gaana bahut dheere baj raha hai, mushkil se sun paya. Zor se bajao ya phone speaker ke paas le jaakar phir bolo."));
                return;
            }
            String[] res = askGeminiAudio(appCtx, wav, style);
            if (gen != generation) return;
            // Two-pass (v4.9.79): unsure first time -> listen once
            // more, longer, before giving up. Key/quota errors do
            // not retry (same result), only unsure/empty answers.
            if (isUnsure(res)) {
                diag(appCtx, "first pass unsure, listening again longer");
                deliver(appCtx, loc(style,
                        "Not sure yet, listening once more...",
                        "এখনো নিশ্চিত নই, আরেকবার শুনছি...",
                        "अभी पक्का नहीं, एक बार और सुन रहा हूँ...",
                        "Ekhono nishchit noi, arekbar shunchi...",
                        "Abhi pakka nahi, ek baar aur sun raha hoon."));
                try { Thread.sleep(1600); } catch (Exception ignored) {}
                if (gen != generation) return;
                fullMsOverride = 15000;
                byte[] wav2 = recordWav(gen);
                fullMsOverride = 0;
                if (gen != generation) return;
                if (wav2 != null && lastPeak >= 180) {
                    diag(appCtx, "second clip peak=" + lastPeak
                            + " rms=" + lastRms + " clip=" + lastClipPct + "%");
                    String[] res2 = askGeminiAudio(appCtx, wav2, style);
                    if (gen != generation) return;
                    if (!isUnsure(res2) || res[0] == null) res = res2;
                }
            }
            active = false;
            String answer = res[0], err = res[1];
            diag(appCtx, err.isEmpty() ? "identified" : "failed: " + err);
            if (answer == null || answer.trim().isEmpty()) {
                if (err.startsWith("key")) {
                    // Saved key rejected (wrong/expired/not an API key):
                    // say so plainly and fall back to the lyrics route
                    // instead of failing silently every time.
                    appCtx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                            .putLong("song_lyrics_time", System.currentTimeMillis())
                            .putInt("song_lyrics_style", style).apply();
                    deliver(appCtx, loc(style,
                            "The Gemini key saved in Settings is not working (Google rejected it). Make a new free key from GET FREE KEY and save it. For now, say one line of the song and I will try from the words.",
                            "Settings-এ বসানো Gemini key টা কাজ করছে না (Google নিচ্ছে না)। GET FREE KEY থেকে নতুন ফ্রি key বানিয়ে বসাও। এখন গানটার এক লাইন বলো, কথা শুনে চেনার চেষ্টা করছি।",
                            "Settings में डाली Gemini key काम नहीं कर रही (Google नहीं ले रहा)। GET FREE KEY से नई फ्री key बनाकर डालो। अभी गाने की एक लाइन बोलो, शब्दों से पहचानने की कोशिश करता हूँ।",
                            "Settings e bosano Gemini key ta kaj korche na (Google niche na). GET FREE KEY theke notun free key baniye bosao. Ekhon gantar ek line bolo, kotha shune chenar chesta korchi.",
                            "Settings mein dali Gemini key kaam nahi kar rahi (Google nahi le raha). GET FREE KEY se nayi free key banakar dalo. Abhi gaane ki ek line bolo, shabdon se pehchanne ki koshish karta hoon."));
                } else if (err.startsWith("model")) {
                    deliver(appCtx, loc(style,
                            "The song-recognition model is not available on your key right now. I searched for a new one but none worked. Try again after some time.",
                            "গান চেনার মডেলটা এখন তোমার key-তে পাওয়া যাচ্ছে না। নতুন মডেল খুঁজেও কাজ হলো না। কিছুক্ষণ পরে আবার চেষ্টা করো।",
                            "गाना पहचानने वाला मॉडल अभी तुम्हारी key पर नहीं मिल रहा। नया मॉडल खोजकर भी काम नहीं हुआ। कुछ देर बाद फिर कोशिश करो।",
                            "Gan chenar modelta ekhon tomar key te pawa jacche na. Notun model khujeo kaj holo na. Kichukkhon pore abar chesta koro.",
                            "Gaana pehchanne wala model abhi tumhari key par nahi mil raha. Naya model khojkar bhi kaam nahi hua. Kuch der baad phir koshish karo."));
                } else if (err.startsWith("quota")) {
                    deliver(appCtx, loc(style,
                            "The free AI limit is finished for now. Try again after some time.",
                            "ফ্রি AI-এর সীমা এখন শেষ। কিছুক্ষণ পরে আবার চেষ্টা করো।",
                            "फ्री AI की सीमा अभी खत्म है। कुछ देर बाद फिर कोशिश करो।",
                            "Free AI er seema ekhon shesh. Kichukkhon pore abar chesta koro.",
                            "Free AI ki seema abhi khatm hai. Kuch der baad phir koshish karo."));
                } else {
                    deliver(appCtx, loc(style,
                            "I could not reach the AI, so I could not identify the song. Check the net and try again.",
                            "AI-এর সাথে যোগাযোগ হলো না, তাই গানটা চিনতে পারলাম না। নেট দেখে আবার চেষ্টা করো।",
                            "AI से संपर्क नहीं हुआ, इसलिए गाना पहचान नहीं पाया। नेट देखकर फिर कोशिश करो।",
                            "AI er sathe jogajog holo na, tai ganta chinte parlam na. Net dekhe abar chesta koro.",
                            "AI se sampark nahi hua, isliye gaana pehchan nahi paya. Net dekhkar phir koshish karo."));
                }
                return;
            }
            String finalAnswer = ensureStyle(appCtx, clean(answer), style);
            if (!isUnsure(new String[]{answer, ""})) {
                String q = clean(answer);
                if (q.length() > 80) q = q.substring(0, 80);
                appCtx.getSharedPreferences("context", Context.MODE_PRIVATE)
                        .edit().putLong("song_youtube_time",
                                System.currentTimeMillis())
                        .putString("song_youtube_query", q)
                        .putInt("song_youtube_style", style).apply();
                finalAnswer = finalAnswer + " " + loc(style,
                        "Shall I open it on YouTube?",
                        "YouTube-এ খুলে দেবো?",
                        "YouTube पर खोल दूँ?",
                        "YouTube e khule debo?",
                        "YouTube par khol dun?");
            } else if (lastClipPct > 2) {
                finalAnswer = finalAnswer + " " + loc(style,
                        "The sound was too loud and breaking - keep the phone a little away from the speaker and ask again.",
                        "আওয়াজটা খুব জোরে ফেটে যাচ্ছিল — ফোনটা স্পিকার থেকে একটু দূরে রেখে আবার বলো।",
                        "आवाज़ बहुत तेज़ फट रही थी — फोन स्पीकर से थोड़ा दूर रखकर फिर बोलो।",
                        "Awajta khub jore fete jacchilo — phone ta speaker theke ektu dure rekhe abar bolo.",
                        "Awaz bahut tez phat rahi thi — phone speaker se thoda door rakhkar phir bolo.");
            }
            deliver(appCtx, finalAnswer);
          } finally {
            active = false;
            JarvisService.releaseMicAfterSong();
            // Resume Live once the answer has spoken (v4.9.77).
            // If he stopped us mid-way, cancel() already resumed.
            if (gen == generation) resumeLive(appCtx, style, lastSpokenLen);
          }
        }).start();
    }

    /** Language post-check (v4.9.76): Arif kept hearing an English
     * line in an English voice when he asked in Bengali - the AI
     * sometimes answers in English despite the prompt. If the
     * answer's script does not match his command language, get it
     * translated before speaking; never speak the mismatch. */
    private static String ensureStyle(Context ctx, String answer, int style) {
        if (answer == null || answer.trim().isEmpty()) return answer;
        boolean hasBn = false, hasHi = false;
        for (char c : answer.toCharArray()) {
            if (c >= '\u0980' && c <= '\u09FF') hasBn = true;
            if (c >= '\u0900' && c <= '\u097F') hasHi = true;
        }
        boolean mismatch = (style == 1 && !hasBn) || (style == 2 && !hasHi);
        if (!mismatch) return answer;
        String tr = CommandEngine.aiChatReply(ctx,
                "Translate this into " + CommandEngine.stylePromptName(style)
                        + ". Reply with ONLY the translation, short, no markdown: \""
                        + answer + "\"");
        if (tr != null && !tr.trim().isEmpty()) {
            boolean okBn = false, okHi = false;
            for (char c : tr.toCharArray()) {
                if (c >= '\u0980' && c <= '\u09FF') okBn = true;
                if (c >= '\u0900' && c <= '\u097F') okHi = true;
            }
            if ((style == 1 && okBn) || (style == 2 && okHi)) {
                return clean(tr);
            }
        }
        diag(ctx, "answer language mismatch, kept in chat only");
        JarvisService.logLine(ctx, "BLACK MASK", answer);
        return loc(style,
                "I heard the song but could not say the name properly. Ask again.",
                "গানটা শুনেছি, কিন্তু নামটা ঠিকমতো বলতে পারলাম না। আরেকবার বলো।",
                "गाना सुना, लेकिन नाम ठीक से नहीं बता पाया। फिर से बोलो।",
                "Ganta shunechi, kintu namta thikmoto bolte parlam na. Arekbar bolo.",
                "Gaana suna, lekin naam thik se nahi bata paya. Phir se bolo.");
    }

    /**
     * No-key lyrics route: the utterance after we asked for one
     * line. Returns true if consumed. Stop/cancel words clear it.
     */
    public static boolean handlePendingLyrics(Context ctx, String text,
                                              CommandEngine.Reply reply) {
        SharedPreferences cp = ctx.getSharedPreferences("context", Context.MODE_PRIVATE);
        long t = cp.getLong("song_lyrics_time", 0);
        if (t == 0) return false;
        if (System.currentTimeMillis() - t > 120000) {
            cp.edit().remove("song_lyrics_time").apply();
            return false;
        }
        int style = cp.getInt("song_lyrics_style", 1);
        cp.edit().remove("song_lyrics_time").apply();
        if (CommandEngine.isStopWord(text)) {
            reply.say(loc(style, "Okay, cancelled.", "ঠিক আছে, বাদ দিলাম।",
                    "ठीक है, छोड़ दिया।", "Thik ache, baad dilam.",
                    "Thik hai, chhod diya."));
            return true;
        }
        // A fresh command instead of lyrics: let it run normally
        // (v4.9.78: any clearly unrelated command wins too).
        if (isSongAsk(text, text.toLowerCase(Locale.ENGLISH))
                || CompanyEmail.looksUnrelated(text)) return false;
        final Context appCtx = ctx.getApplicationContext();
        final String line = text.trim();
        reply.say(loc(style, "Wait a moment, let me think about those words.",
                "একটু দাঁড়াও, কথাগুলো ভেবে বলছি।",
                "थोड़ा रुको, शब्दों को सोचकर बताता हूँ।",
                "Ektu darao, kothagulo bhebe bolchi.",
                "Thoda ruko, shabdon ko sochkar batata hoon."));
        new Thread(() -> {
            // Web-search the lyric line first (v4.9.76): search
            // snippets often name the song even when the AI alone
            // does not know the line.
            String web = WebSearch.searchText(line + " song lyrics");
            if (web.length() > 2500) web = web.substring(0, 2500);
            diag(appCtx, "lyrics web search chars=" + web.length());
            String prompt = "The user said one line from a song (Bengali, Hindi or English, "
                    + "maybe with speech-recognition errors): \"" + line + "\". "
                    + (web.isEmpty() ? ""
                        : "Web search results for this line: " + web + " ")
                    + "Identify the song from these lyrics words and the search "
                    + "results. If you are reasonably "
                    + "sure, reply with the song title and singer (and movie/album if known) "
                    + "in one or two short sentences. If you are NOT sure, say plainly that "
                    + "you could not identify it - never invent a title. Reply ONLY in "
                    + CommandEngine.stylePromptName(style) + ", no markdown.";
            String answer = CommandEngine.aiChatReply(appCtx, prompt);
            if (answer == null || answer.trim().isEmpty()) {
                deliver(appCtx, loc(style,
                        "I could not identify it from the words. For listening-based "
                                + "recognition, add the free Gemini key in Settings "
                                + "(GET FREE KEY), then ask again while the song plays.",
                        "কথা শুনে চিনতে পারলাম না। শুনে গান চিনতে Settings-এ ফ্রি "
                                + "Gemini key বসাও (GET FREE KEY), তারপর গান বাজা অবস্থায় আবার বলো।",
                        "शब्दों से पहचान नहीं पाया। सुनकर गाना पहचानने के लिए Settings में "
                                + "फ्री Gemini key डालो (GET FREE KEY), फिर गाना बजते हुए फिर बोलो।",
                        "Kotha shune chinte parlam na. Shune gan chinte Settings e free "
                                + "Gemini key bosao (GET FREE KEY), tarpor gan baja obosthay abar bolo.",
                        "Shabdon se pehchan nahi paya. Sunkar gaana pehchanne ke liye Settings mein "
                                + "free Gemini key dalo (GET FREE KEY), phir gaana bajte hue phir bolo."));
                return;
            }
            deliver(appCtx, ensureStyle(appCtx, clean(answer), style));
        }).start();
        return true;
    }


    private static boolean isUnsure(String[] res) {
        if (res == null) return true;
        String answer = res[0], err = res[1] == null ? "" : res[1];
        if (err.startsWith("key") || err.startsWith("quota")
                || err.startsWith("model")) return false;
        if (answer == null || answer.trim().isEmpty()) return true;
        String a = answer.toLowerCase(Locale.ENGLISH);
        return a.contains("could not identify") || a.contains("cannot identify")
                || a.contains("can't identify") || a.contains("not sure")
                || a.contains("no music") || a.contains("no song")
                || answer.contains("পারলাম না") || answer.contains("পারছি না")
                || answer.contains("নিশ্চিত নই") || answer.contains("গান নেই")
                || answer.contains("नहीं पहचान") || answer.contains("पक्का नहीं");
    }

    /** After identifying, offer to open it on YouTube (v4.9.79):
     * his yes opens search for the song; anything else cancels. */
    public static boolean handlePendingYoutube(Context ctx, String text,
                                               CommandEngine.Reply reply) {
        SharedPreferences cp = ctx.getSharedPreferences("context",
                Context.MODE_PRIVATE);
        long t = cp.getLong("song_youtube_time", 0);
        if (t == 0) return false;
        if (System.currentTimeMillis() - t > 120000) {
            cp.edit().remove("song_youtube_time").apply();
            return false;
        }
        String query = cp.getString("song_youtube_query", "");
        int style = cp.getInt("song_youtube_style", 1);
        String low = text.toLowerCase(Locale.ENGLISH).trim();
        boolean yes = text.contains("হ্যাঁ") || text.contains("খোলো")
                || text.contains("চালাও") || text.contains("শোনাও")
                || low.equals("yes") || low.equals("ok") || low.contains("kholo")
                || low.contains("chalao") || text.contains("हाँ")
                || text.contains("खोलो") || text.contains("चलाओ");
        cp.edit().remove("song_youtube_time").apply();
        if (!yes || query.isEmpty()) return false;
        try {
            String url = "https://www.youtube.com/results?search_query="
                    + java.net.URLEncoder.encode(query, "UTF-8");
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            reply.say(loc(style, "Opened it on YouTube.",
                    "YouTube-এ খুলে দিলাম।", "YouTube पर खोल दिया।",
                    "YouTube e khule dilam.", "YouTube par khol diya."));
        } catch (Exception e) {
            reply.say(loc(style, "Could not open YouTube.",
                    "YouTube খুলতে পারলাম না।", "YouTube नहीं खोल पाया।",
                    "YouTube khulte parlam na.", "YouTube nahi khol paya."));
        }
        return true;
    }

    private static String clean(String s) {
        String out = s.trim().replace("**", "").replace("#", "").trim();
        if (out.length() > 600) out = out.substring(0, 600);
        return out;
    }

    /** Record ~8s mono PCM and wrap as WAV bytes (v4.9.76 robust:
     * probes MIC / VOICE_RECOGNITION / DEFAULT sources briefly and
     * records the full clip from the first source that actually
     * hears sound - some phones give an initialized recorder that
     * reads only silence for one source. Falls back to a full MIC
     * clip so the too-quiet message stays honest). */
    private static volatile int fullMsOverride = 0;

    private static byte[] recordWav(int gen) {
        int[] sources = {MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.DEFAULT};
        int fullMs = fullMsOverride > 0 ? fullMsOverride
                : (tuneMode ? 15000 : 10000);
        for (int source : sources) {
            if (gen != generation) return null;
            byte[] probe = recordOnce(gen, source, 16000, 1500);
            if (probe != null && lastPeak >= 180) {
                // This source hears: full clip from it (probe audio
                // is discarded; the song keeps playing).
                byte[] wav = recordOnce(gen, source, 16000, fullMs);
                if (wav != null) return wav;
            }
        }
        // Nothing heard on any source in the probes: one full MIC
        // clip anyway (the song may have started late), then the
        // caller reports too-quiet with the real peak/RMS.
        for (int rate : new int[]{16000, 44100, 8000}) {
            byte[] wav = recordOnce(gen, MediaRecorder.AudioSource.MIC,
                    rate, fullMs);
            if (wav != null) return wav;
        }
        return null;
    }

    private static byte[] recordOnce(int gen, int source, int rate, int millis) {
        int minBuf = AudioRecord.getMinBufferSize(rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) return null;
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(source, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, rate));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) return null;
            lastPeak = 0;
            lastRms = 0;
            lastRate = rate;
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            byte[] buf = new byte[3200];
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                return null;
            }
            long end = System.currentTimeMillis() + millis;
            long sumSq = 0;
            long samples = 0;
            long clipped = 0;
            int errors = 0;
            while (System.currentTimeMillis() < end) {
                if (gen != generation) return null; // stopped
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) {
                    pcm.write(buf, 0, n);
                    for (int i = 0; i + 1 < n; i += 2) {
                        int v = Math.abs((short) ((buf[i] & 0xFF) | (buf[i + 1] << 8)));
                        if (v > lastPeak) lastPeak = v;
                        if (v >= 32000) clipped++;
                        sumSq += (long) v * v;
                        samples++;
                    }
                } else if (n < 0) {
                    if (++errors > 20) break;
                    try { Thread.sleep(50); } catch (Exception ignored) {}
                }
            }
            try { rec.stop(); } catch (Exception ignored) {}
            byte[] data = pcm.toByteArray();
            lastBytes = data.length;
            lastRms = samples > 0 ? (int) Math.sqrt(sumSq / samples) : 0;
            lastClipPct = samples > 0 ? (int) (clipped * 100 / samples) : 0;
            if (data.length < rate / 2) return null; // under ~0.25s: mic problem
            return wavWrap(data, rate);
        } catch (Exception e) {
            return null;
        } finally {
            if (rec != null) {
                try { rec.release(); } catch (Exception ignored) {}
            }
        }
    }

    private static byte[] wavWrap(byte[] pcm, int rate) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int dataLen = pcm.length;
        out.write(new byte[]{'R', 'I', 'F', 'F'});
        writeIntLE(out, 36 + dataLen);
        out.write(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
        writeIntLE(out, 16);
        writeShortLE(out, 1);          // PCM
        writeShortLE(out, 1);          // mono
        writeIntLE(out, rate);
        writeIntLE(out, rate * 2);     // byte rate
        writeShortLE(out, 2);          // block align
        writeShortLE(out, 16);         // bits
        out.write(new byte[]{'d', 'a', 't', 'a'});
        writeIntLE(out, dataLen);
        out.write(pcm);
        return out.toByteArray();
    }

    private static void writeIntLE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void writeShortLE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    /** Send the clip to Gemini generateContent as inline_data.
     * v4.9.82: models come from GeminiModels discovery for THIS
     * key - hardcoded gemini-2.5-flash* 404s for new users, which
     * is exactly what Arif's Song check line showed. A 404 drops
     * that model, tells him plainly the model changed, rediscovers
     * once and retries; raw HTTP JSON is never shown or spoken. */
    private static String[] askGeminiAudio(Context ctx, byte[] wav, int style) {
        String key = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("gemini_key", "");
        if (key.isEmpty()) return new String[]{null, "key empty"};
        String b64 = Base64.encodeToString(wav, Base64.NO_WRAP);
        String prompt = "This audio clip was recorded from a phone speaker/microphone. "
                + "It may be a song with lyrics, an instrumental tune, a phone ringtone "
                + "(brand ringtones like Samsung, Xiaomi, Oppo, Vivo, iPhone, Nokia), "
                + "a movie theme tune, or an alarm/notification tune. Identify it. "
                + "Reply in this order, short: song/tune name, singer (for a song), "
                + "movie/album or where it is from (phone brand/movie/original song "
                + "for a ringtone), and the next lyric line if it is a song and you "
                + "know it. If you are only partly sure, start with the equivalent "
                + "of 'It seems this is...' in the reply language - honest confidence, "
                + "never invent a name. If you cannot identify it at all, say plainly "
                + "that you could not identify it. "
                + "If the clip has no music, say so. Reply ONLY in "
                + CommandEngine.stylePromptName(style) + ", no markdown.";
        String lastErr = "net";
        boolean spokeModelChange = false;
        java.util.Set<String> tried = new java.util.HashSet<>();
        for (int round = 0; round < 2; round++) {
            java.util.List<String> models = round == 0
                    ? GeminiModels.candidates(ctx, key, "song")
                    : GeminiModels.rediscover(ctx, key, "song");
            int attempts = 0;
            for (String model : models) {
                if (tried.contains(model) || attempts >= 6) continue;
                tried.add(model);
                attempts++;
                HttpURLConnection conn = null;
                try {
                    URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/"
                            + model + ":generateContent");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("Content-Type", "application/json");
                    // Header auth (v4.9.76): new AQ.-format AI Studio
                    // keys are rejected as ?key= on some endpoints.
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
                    inline.put("mimeType", "audio/wav");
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
                            // Model not available to this key (the
                            // v4.9.82 bug): drop it, say so plainly
                            // once, and move to the next candidate;
                            // the outer round rediscovers fresh.
                            GeminiModels.markDead(ctx, "song", model);
                            diag(ctx, "model " + model + " not available"
                                    + " for this key, finding a new one");
                            lastErr = "model unavailable";
                            if (!spokeModelChange) {
                                spokeModelChange = true;
                                deliver(ctx, loc(style,
                                        "The song model has changed, I am finding a new one, wait a moment.",
                                        "গান চেনার মডেলটা বদলে গেছে, নতুনটা খুঁজছি, একটু দাঁড়াও।",
                                        "गाना पहचानने वाला मॉडल बदल गया है, नया खोज रहा हूँ, थोड़ा रुको।",
                                        "Gan chenar modelta bodle geche, notunta khujchi, ektu darao.",
                                        "Gaana pehchanne wala model badal gaya hai, naya khoj raha hoon, thoda ruko."));
                            }
                        } else if (code == 400 || code == 401 || code == 403) {
                            // 400 may be this model rejecting audio,
                            // not the key: drop it for song and try
                            // the next. Only an explicit API-key
                            // error or 401/403 stops the loop.
                            if (em.contains("API_KEY") || em.contains("api key")
                                    || em.contains("API key") || code != 400) {
                                diag(ctx, "key rejected by Google");
                                return new String[]{null, "key rejected"};
                            }
                            GeminiModels.markDead(ctx, "song", model);
                            diag(ctx, "model " + model + " cannot take"
                                    + " audio, trying another");
                            lastErr = "model unavailable";
                        } else if (code == 429) {
                            diag(ctx, "model " + model + " free limit"
                                    + " finished, trying another");
                            lastErr = "quota";
                        } else {
                            diag(ctx, "model " + model + " did not answer"
                                    + " (HTTP " + code + "), trying another");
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
                        lastModel = model;
                        GeminiModels.markGood(ctx, "song", model);
                        diag(ctx, "identified with model " + model);
                        return new String[]{out, ""};
                    }
                    lastErr = "net";
                } catch (Exception e) {
                    lastErr = "net";
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            // Round 0 exhausted: if the failure was a dead model,
            // rediscover once and retry with whatever is new.
            if (!lastErr.startsWith("model")) break;
            diag(ctx, "searching Google for a working song model");
        }
        return new String[]{null, lastErr};
    }
}
