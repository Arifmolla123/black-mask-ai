package com.blackmask.jarvis;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;

import java.util.Locale;

/**
 * AI call answer (v4.9.53): if the owner does not pick up, the app
 * answers the call itself shortly before the carrier would cut it
 * off, says "my owner is not here, this is Black Mask AI" in the
 * Settings language, then hangs up.
 *
 * Honest limit: Android does not let a normal app put its voice
 * directly into a phone call. So the message plays on the loudspeaker
 * and the caller hears it through the microphone picking the speaker
 * up - a bit soft / echoey, but understandable.
 *
 * Kept in its own class so a bug here cannot break anything else:
 * every entry point is wrapped and does nothing when the toggle is
 * off (the default) or the permission is missing.
 */
public class AiCallAnswer {

    private static final Handler handler = new Handler(Looper.getMainLooper());

    private static boolean scheduled = false;   // timer running for this ring
    private static boolean answeredByUs = false;
    private static boolean finishing = false;
    private static boolean callActive = false;  // a call is already ongoing
    private static TextToSpeech tts;
    private static boolean ttsReady = false;
    private static Context appCtx;

    // Audio state to put back after the call.
    private static int prevMode = AudioManager.MODE_NORMAL;
    private static boolean prevSpeaker = false;
    private static int prevMusicVol = -1;

    private static final Runnable answerRunnable = () -> answerNow();
    private static final Runnable safetyRunnable = () -> finish();

    /** A call started ringing. Schedule the auto-answer, if enabled. */
    public static void onRinging(Context ctx) {
        try {
            if (scheduled || answeredByUs || callActive) return; // once per call,
            // and never while another call is already ongoing (call waiting).
            SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            if (!p.getBoolean("ai_call_answer", false)) return;
            if (Build.VERSION.SDK_INT < 26) return; // acceptRingingCall needs API 26+
            if (ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS)
                    != PackageManager.PERMISSION_GRANTED) return;
            appCtx = ctx.getApplicationContext();
            int delay = p.getInt("ai_call_delay_sec", 20);
            if (delay < 5) delay = 5;
            if (delay > 40) delay = 40;
            scheduled = true;
            prepareTts();
            handler.postDelayed(answerRunnable, delay * 1000L);
        } catch (Exception ignored) {}
    }

    /** Call went off-hook: either we answered, the owner answered, or
     * an outgoing call started. Only the owner's own answer cancels us. */
    public static void onOffhook(Context ctx) {
        try {
            callActive = true;
            if (!answeredByUs) cancelPending();
        } catch (Exception ignored) {}
    }

    /** Call ended / ringing stopped. */
    public static void onIdle(Context ctx) {
        try {
            callActive = false;
            if (answeredByUs) {
                // Caller hung up during our message, or our own hang-up
                // landed: make sure audio is restored and TTS is freed.
                finish();
            } else {
                cancelPending();
            }
        } catch (Exception ignored) {}
    }

    private static void cancelPending() {
        handler.removeCallbacks(answerRunnable);
        scheduled = false;
        shutdownTts();
    }

    /** Build the TTS engine while the phone is still ringing, so the
     * voice is ready the moment we answer (init takes a second or two). */
    private static void prepareTts() {
        shutdownTts();
        ttsReady = false;
        try {
            tts = new TextToSpeech(appCtx, status -> {
                ttsReady = (status == TextToSpeech.SUCCESS);
            });
        } catch (Exception ignored) {
            tts = null;
            ttsReady = false;
        }
    }

    private static void shutdownTts() {
        try {
            if (tts != null) {
                tts.stop();
                tts.shutdown();
            }
        } catch (Exception ignored) {}
        tts = null;
        ttsReady = false;
    }

    /** The delay ran out and the phone is (hopefully) still ringing. */
    private static void answerNow() {
        try {
            scheduled = false;
            if (appCtx == null || answeredByUs) return;
            // Still ringing? (Owner may have answered without an
            // OFFHOOK broadcast reaching us first.)
            TelephonyManager tm = (TelephonyManager)
                    appCtx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null || tm.getCallState() != TelephonyManager.CALL_STATE_RINGING) {
                shutdownTts();
                return;
            }
            // No voice ready = do not answer into silence. Let it ring
            // out; the missed-call SMS flow still runs.
            if (!ttsReady || tts == null) {
                shutdownTts();
                return;
            }
            TelecomManager telecom = (TelecomManager)
                    appCtx.getSystemService(Context.TELECOM_SERVICE);
            if (telecom == null) {
                shutdownTts();
                return;
            }
            answeredByUs = true;
            finishing = false;
            telecom.acceptRingingCall();
            // Safety: whatever happens with TTS, the call ends and the
            // audio is put back within 20 seconds of answering.
            handler.postDelayed(safetyRunnable, 20_000L);
            // Give the call a moment to connect, then speak.
            handler.postDelayed(() -> speakMessage(), 800L);
        } catch (Exception ignored) {
            finish();
        }
    }

    private static void speakMessage() {
        try {
            if (!answeredByUs || finishing) return;
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                prevMode = am.getMode();
                prevSpeaker = am.isSpeakerphoneOn();
                prevMusicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                am.setMode(AudioManager.MODE_IN_CALL);
                am.setSpeakerphoneOn(true);
                // Loud, so the mic picks the speaker up clearly.
                am.setStreamVolume(AudioManager.STREAM_MUSIC,
                        am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
            }
            int lang = CommandEngine.getPreferredLang(appCtx);
            String text;
            Locale locale;
            if (lang == 1) {
                text = "আমার মালিক এখন নেই। আমি Black Mask AI বলছি। পরে আবার কল করুন।";
                locale = new Locale("bn", "IN");
            } else if (lang == 2) {
                text = "मेरे मालिक अभी नहीं हैं। मैं Black Mask AI बोल रहा हूँ। बाद में फिर कॉल करें।";
                locale = new Locale("hi", "IN");
            } else {
                text = "My owner is not available right now. This is Black Mask AI speaking. Please call again later.";
                locale = new Locale("en", "IN");
            }
            int avail = tts.setLanguage(locale);
            if (avail == TextToSpeech.LANG_MISSING_DATA
                    || avail == TextToSpeech.LANG_NOT_SUPPORTED) {
                // No voice for that language on this phone: clear English
                // beats garbled Bengali/Hindi.
                tts.setLanguage(new Locale("en", "IN"));
                text = "My owner is not available right now. This is Black Mask AI speaking. Please call again later.";
            }
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) {
                    handler.postDelayed(() -> finish(), 1000L);
                }
                @Override public void onError(String id) {
                    handler.postDelayed(() -> finish(), 1000L);
                }
            });
            Bundle params = new Bundle();
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            int r = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "ai_call_answer");
            if (r != TextToSpeech.SUCCESS) {
                handler.postDelayed(() -> finish(), 1000L);
                return;
            }
            logToChat(lang);
        } catch (Exception ignored) {
            finish();
        }
    }

    /** End the call (if still up), restore audio, free TTS. Runs once. */
    private static void finish() {
        try {
            handler.removeCallbacks(safetyRunnable);
            handler.removeCallbacks(answerRunnable);
            scheduled = false;
            if (answeredByUs && !finishing) {
                finishing = true;
                try {
                    TelecomManager telecom = (TelecomManager)
                            appCtx.getSystemService(Context.TELECOM_SERVICE);
                    // endCall() exists from API 28; on 26-27 the caller
                    // hears the message and the call ends when they hang
                    // up (audio is still restored below).
                    if (telecom != null && Build.VERSION.SDK_INT >= 28 && telecom.isInCall()) {
                        telecom.endCall();
                    }
                } catch (Exception ignored) {}
                try {
                    AudioManager am = (AudioManager)
                            appCtx.getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        am.setSpeakerphoneOn(prevSpeaker);
                        am.setMode(prevMode);
                        if (prevMusicVol >= 0) {
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, prevMusicVol, 0);
                        }
                    }
                } catch (Exception ignored) {}
            }
            answeredByUs = false;
            finishing = false;
            shutdownTts();
        } catch (Exception ignored) {}
    }

    /** One line in the Chat page so the owner can see it worked -
     * same chat_history mechanism JarvisService.sendLog uses. */
    private static void logToChat(int lang) {
        try {
            String msg = lang == 1
                    ? "AI কল উত্তর: কল ধরে মেসেজ বলা হয়েছে"
                    : lang == 2
                    ? "AI कॉल उत्तर: कॉल उठाकर संदेश बोला गया"
                    : "AI call answer: answered the call and spoke the message";
            synchronized (JarvisService.LOG_LOCK) {
                SharedPreferences p = appCtx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
                String h = p.getString("chat_history", "");
                String n = h + "\nBLACK MASK: " + msg + "\n";
                if (n.length() > 40000) n = n.substring(n.length() - 40000);
                p.edit().putString("chat_history", n).apply();
            }
            Intent i = new Intent(JarvisService.BROADCAST_LOG);
            i.putExtra("who", "BLACK MASK");
            i.putExtra("text", msg);
            appCtx.sendBroadcast(i);
        } catch (Exception ignored) {}
    }
}
