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
import java.net.URLEncoder;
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
    private static volatile int generation = 0;

    public static boolean isActive() { return active; }

    /** Cancel recording/identifying (stop word, orb tap, Live off). */
    public static void cancel() {
        generation++;
        active = false;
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
                || l.contains("name this song") || l.contains("song recognition")) {
            return true;
        }
        // Bengali: গান + question/identify word. Guard "গান চালাও/
        // গান শোনাও" (play a song) - those have no question word.
        if (text.contains("গান") && (text.contains("কোন") || text.contains("চেন")
                || text.contains("কী গান") || text.contains("কি গান")
                || text.contains("গানটা কী") || text.contains("গানটা কি"))) {
            return true;
        }
        // Hindi: कौन सा गाना / गाना पहचानो
        if ((text.contains("गाना") || text.contains("गाने"))
                && (text.contains("कौन") || text.contains("पहचान")
                || text.contains("कौनसा") || text.contains("कौन सा"))) {
            return true;
        }
        // Roman: kaun sa gaana / kon gan / gan ta cheno
        if ((l.contains("gaana") || l.contains("gana") || l.contains("gan"))
                && (l.contains("kaun") || l.contains("kon gan")
                || l.contains("cheno") || l.contains("pehchano")
                || l.contains("identify") || l.contains("recognize"))) {
            return true;
        }
        return false;
    }

    private static String loc(int style, String en, String bn, String hi,
                              String romanBn, String romanHi) {
        return CommandEngine.locStyle(style, en, bn, hi, romanBn, romanHi);
    }

    private static void deliver(Context ctx, String text) {
        JarvisService.logLine(ctx, "BLACK MASK", text);
        ArrayList<String> chunks = new ArrayList<>();
        chunks.add(text);
        JarvisService.speakQueued(ctx, chunks);
    }

    /**
     * Start recognition. Key path: record + Gemini. No key: ask
     * for one lyric line (pending state, next utterance answers).
     */
    public static void start(Context ctx, int style, CommandEngine.Reply reply) {
        if (active) {
            reply.say(loc(style, "I am already listening to the song.",
                    "আমি ইতিমধ্যে গানটা শুনছি।",
                    "मैं पहले से गाना सुन रहा हूँ।",
                    "Ami itimodhye ganta shunchi.",
                    "Main pehle se gaana sun raha hoon."));
            return;
        }
        if (!CommandEngine.isOnline(ctx)) {
            reply.say(loc(style,
                    "No net, so I cannot identify the song. Turn on the net and ask again.",
                    "নেট নেই, তাই গান চিনতে পারছি না। নেট চালু করে আবার বলো।",
                    "नेट नहीं है, इसलिए गाना पहचान नहीं सकता। नेट चालू करके फिर बोलो।",
                    "Net nei, tai gan chinte parchi na. Net chalu kore abar bolo.",
                    "Net nahi hai, isliye gaana pehchan nahi sakta. Net chalu karke phir bolo."));
            return;
        }
        if (!CommandEngine.hasGeminiKey(ctx)) {
            // Lyrics route: remember we are waiting for one line.
            ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                    .putLong("song_lyrics_time", System.currentTimeMillis())
                    .putInt("song_lyrics_style", style)
                    .apply();
            reply.say(loc(style,
                    "To identify a song by listening, I need the free Gemini key "
                            + "(Settings, GET FREE KEY). For now, say one line of the song "
                            + "and I will try to identify it from the words.",
                    "শুনে গান চিনতে ফ্রি Gemini key লাগবে (Settings-এ GET FREE KEY)। "
                            + "এখন গানটার এক লাইন বলো, কথা শুনে চেনার চেষ্টা করছি।",
                    "सुनकर गाना पहचानने के लिए फ्री Gemini key चाहिए "
                            + "(Settings में GET FREE KEY)। अभी गाने की एक लाइन बोलो, "
                            + "शब्दों से पहचानने की कोशिश करता हूँ।",
                    "Shune gan chinte free Gemini key lagbe (Settings e GET FREE KEY). "
                            + "Ekhon gantar ek line bolo, kotha shune chenar chesta korchi.",
                    "Sunkar gaana pehchanne ke liye free Gemini key chahiye "
                            + "(Settings mein GET FREE KEY). Abhi gaane ki ek line bolo, "
                            + "shabdon se pehchanne ki koshish karta hoon."));
            return;
        }
        final int gen = ++generation;
        active = true;
        reply.say(loc(style, "Listening to the song for a few seconds...",
                "শুনছি... কয়েক সেকেন্ড গানটা বাজতে দাও।",
                "सुन रहा हूँ... कुछ सेकंड गाना बजने दो।",
                "Shunchi... koyek second ganta bajte dao.",
                "Sun raha hoon... kuch second gaana bajne do."));
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            byte[] wav = recordWav(gen);
            if (gen != generation) return;
            if (wav == null) {
                active = false;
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
            String answer = askGeminiAudio(appCtx, wav, style);
            if (gen != generation) return;
            active = false;
            if (answer == null || answer.trim().isEmpty()) {
                deliver(appCtx, loc(style,
                        "I could not reach the AI, so I could not identify the song. "
                                + "Check the net and try again.",
                        "AI-এর সাথে যোগাযোগ হলো না, তাই গানটা চিনতে পারলাম না। "
                                + "নেট দেখে আবার চেষ্টা করো।",
                        "AI से संपर्क नहीं हुआ, इसलिए गाना पहचान नहीं पाया। "
                                + "नेट देखकर फिर कोशिश करो।",
                        "AI er sathe jogajog holo na, tai ganta chinte parlam na. "
                                + "Net dekhe abar chesta koro.",
                        "AI se sampark nahi hua, isliye gaana pehchan nahi paya. "
                                + "Net dekhkar phir koshish karo."));
                return;
            }
            deliver(appCtx, clean(answer));
        }).start();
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
        // A fresh command instead of lyrics: let it run normally.
        if (isSongAsk(text, text.toLowerCase(Locale.ENGLISH))) return false;
        final Context appCtx = ctx.getApplicationContext();
        final String line = text.trim();
        reply.say(loc(style, "Wait a moment, let me think about those words.",
                "একটু দাঁড়াও, কথাগুলো ভেবে বলছি।",
                "थोड़ा रुको, शब्दों को सोचकर बताता हूँ।",
                "Ektu darao, kothagulo bhebe bolchi.",
                "Thoda ruko, shabdon ko sochkar batata hoon."));
        new Thread(() -> {
            String prompt = "The user said one line from a song (Bengali, Hindi or English, "
                    + "maybe with speech-recognition errors): \"" + line + "\". "
                    + "Identify the song from these lyrics words. If you are reasonably "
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
            deliver(appCtx, clean(answer));
        }).start();
        return true;
    }

    private static String clean(String s) {
        String out = s.trim().replace("**", "").replace("#", "").trim();
        if (out.length() > 600) out = out.substring(0, 600);
        return out;
    }

    /** Record ~8s 16kHz mono PCM and wrap as WAV bytes. Null on
     * failure (mic busy, permission, silence-only is still returned
     * so Gemini can say it heard nothing). */
    private static byte[] recordWav(int gen) {
        int rate = 16000;
        int minBuf = AudioRecord.getMinBufferSize(rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) return null;
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, rate));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) return null;
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            byte[] buf = new byte[3200];
            rec.startRecording();
            long end = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < end) {
                if (gen != generation) return null; // stopped
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) pcm.write(buf, 0, n);
                else if (n < 0) break;
            }
            rec.stop();
            byte[] data = pcm.toByteArray();
            if (data.length < rate) return null; // under ~0.5s: mic problem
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

    /** Send the clip to Gemini generateContent as inline_data. */
    private static String askGeminiAudio(Context ctx, byte[] wav, int style) {
        String key = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("gemini_key", "");
        if (key.isEmpty()) return null;
        String b64 = Base64.encodeToString(wav, Base64.NO_WRAP);
        String prompt = "This audio clip was recorded from a phone speaker/microphone "
                + "while a song was playing. Identify the song. If you are reasonably "
                + "sure, reply in one or two short sentences with the song title and "
                + "singer, and the movie or album if known. If you cannot identify it "
                + "or are not sure, say plainly that you could not identify the song - "
                + "never invent a title. If the clip has no music, say so. Reply ONLY in "
                + CommandEngine.stylePromptName(style) + ", no markdown.";
        for (String model : new String[]{"gemini-3.1-flash-lite", "gemini-3.5-flash-lite"}) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/"
                        + model + ":generateContent?key=" + URLEncoder.encode(key, "UTF-8"));
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(40000);
                conn.setDoOutput(true);
                JSONObject body = new JSONObject();
                JSONArray contents = new JSONArray();
                JSONObject content = new JSONObject();
                JSONArray parts = new JSONArray();
                parts.put(new JSONObject().put("text", prompt));
                JSONObject inline = new JSONObject();
                inline.put("mime_type", "audio/wav");
                inline.put("data", b64);
                parts.put(new JSONObject().put("inline_data", inline));
                content.put("parts", parts);
                contents.put(content);
                body.put("contents", contents);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes("UTF-8"));
                }
                if (conn.getResponseCode() != 200) continue;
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
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                // Try the next model.
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }
}
