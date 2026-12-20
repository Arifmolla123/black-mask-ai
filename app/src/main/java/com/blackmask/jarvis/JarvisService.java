package com.blackmask.jarvis;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.Manifest;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.LayoutInflater;
import android.view.WindowManager;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps Black Mask AI alive in the background.
 * A persistent notification lets the user tap "Listen" any time -
 * even when the app is closed - and the assistant speaks the answer.
 * Wake-word mode ("Hey Black Mask") keeps listening for the wake
 * phrase, and the floating mic bubble works on top of other apps.
 * Same commands as the app: open apps, WhatsApp by name, calls,
 * alarms, timers, reminders, weather, news, calculator, translate,
 * notes, jokes and Gemini chat.
 */
public class JarvisService extends Service {

    public static final String ACTION_LISTEN = "com.blackmask.jarvis.LISTEN";
    public static final String ACTION_STOP_LISTEN = "com.blackmask.jarvis.STOP_LISTEN";
    public static final String ACTION_LIVE_START = "com.blackmask.jarvis.LIVE_START";
    public static final String ACTION_LIVE_STOP = "com.blackmask.jarvis.LIVE_STOP";
    public static final String ACTION_FLOAT_ON = "com.blackmask.jarvis.FLOAT_ON";
    public static final String ACTION_FLOAT_OFF = "com.blackmask.jarvis.FLOAT_OFF";
    public static final String ACTION_STOP_RING = "com.blackmask.jarvis.STOP_RING";
    public static final String ACTION_SPEAK = "com.blackmask.jarvis.SPEAK";
    public static final String ACTION_SPEAK_QUEUE = "com.blackmask.jarvis.SPEAK_QUEUE";
    public static final String ACTION_STOP_SPEAK = "com.blackmask.jarvis.STOP_SPEAK";
    /** Speak a line aloud from anywhere (used by the notification reader). */
    public static void speakText(Context ctx, String text) {
        try {
            Intent i = new Intent(ctx, JarvisService.class).setAction(ACTION_SPEAK);
            i.putExtra("text", text);
            startSpeakService(ctx, i);
        } catch (Exception ignored) {}
    }

    /** Start the speaking service even when the app was closed or
     *  killed (v4.9.73 scheduled plans): a plain startService from
     *  the background throws on Android 8+, startForegroundService
     *  is allowed from an exact-alarm receiver and onCreate calls
     *  startForeground immediately. */
    private static void startSpeakService(Context ctx, Intent i) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Exception e) {
            try { ctx.startService(i); } catch (Exception ignored) {}
        }
    }

    /** Speak several chunks in order (screen reader, v4.9.64). Each
     * chunk gets its own TTS language from its script. Starts after a
     * short beat so a spoken intro line is not cut off. */
    public static void speakQueued(Context ctx, java.util.ArrayList<String> chunks) {
        try {
            Intent i = new Intent(ctx, JarvisService.class).setAction(ACTION_SPEAK_QUEUE);
            i.putStringArrayListExtra("chunks", chunks);
            startSpeakService(ctx, i);
        } catch (Exception ignored) {}
    }

    /** Append chunks AFTER whatever is already queued (v4.9.67
     * auto-scroll verbatim: read a screen, scroll, read more).
     * last=true marks the final chunk so the reading flags clear
     * when it finishes. Never flushes the earlier chunks. */
    public static void speakQueuedAppend(Context ctx,
                                         java.util.ArrayList<String> chunks,
                                         boolean last) {
        try {
            Intent i = new Intent(ctx, JarvisService.class).setAction(ACTION_SPEAK_QUEUE);
            i.putStringArrayListExtra("chunks", chunks);
            i.putExtra("append", true);
            i.putExtra("last", last);
            ctx.startService(i);
        } catch (Exception ignored) {}
    }

    /** Write a line to the Chat page from anywhere (persist +
     * broadcast, same as sendLog) - for async answers whose Reply
     * callback may already be gone (v4.9.67 screen Q&A / draft /
     * save-from-screen confirmations). */
    public static void logLine(Context ctx, String who, String text) {
        try {
            synchronized (LOG_LOCK) {
                android.content.SharedPreferences p =
                        ctx.getSharedPreferences("jarvis", MODE_PRIVATE);
                String h = p.getString("chat_history", "");
                String stamp = new java.text.SimpleDateFormat(
                        "[yyyy-MM-dd HH:mm] ", java.util.Locale.ENGLISH)
                        .format(new java.util.Date());
                String n = h + "\n" + who + ": " + stamp + text + "\n";
                if (n.length() > 40000) n = n.substring(n.length() - 40000);
                p.edit().putString("chat_history", n).apply();
            }
        } catch (Exception ignored) {}
        try {
            Intent i = new Intent(BROADCAST_LOG);
            i.putExtra("who", who);
            i.putExtra("text", text);
            ctx.sendBroadcast(i);
        } catch (Exception ignored) {}
    }

    /** Stop speaking right now ("থামো" / "stop"). */
    public static void stopSpeaking(Context ctx) {
        try {
            Intent i = new Intent(ctx, JarvisService.class).setAction(ACTION_STOP_SPEAK);
            ctx.startService(i);
        } catch (Exception ignored) {}
    }

    public static final String ACTION_SOS_SHAKE = "com.blackmask.jarvis.SOS_SHAKE";
    public static final String ACTION_SEND_LOCATION = "com.blackmask.jarvis.SEND_LOCATION";
    public static final String ACTION_RING = "com.blackmask.jarvis.RING";
    public static final String ACTION_ALARM = "com.blackmask.jarvis.ALARM";
    public static final String ACTION_STOP_ALARM = "com.blackmask.jarvis.STOP_ALARM";
    /** Reminder firing host (v4.9.81): keeps the process alive while
     *  ReminderAlert speaks loudly; speaking itself is standalone. */
    public static final String ACTION_REMINDER_ALERT = "com.blackmask.jarvis.REMINDER_ALERT";

    // Emergency SOS: shake the phone 3 times within 3 seconds and an SOS SMS
    // with the location goes to the emergency contacts (picked in Settings).
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private SensorEventListener shakeListener;
    private boolean sosShakeOn = false;
    private int shakeCount = 0;
    private long firstShakeTime = 0;
    private long lastShakeTime = 0;
    private long lastSosTime = 0;

    /** (Re)register the accelerometer listener from the "sos_shake" toggle. */
    private void updateSosShake() {
        boolean on = getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("sos_shake", false);
        if (on == sosShakeOn) return;
        sosShakeOn = on;
        if (sensorManager == null) sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensorManager == null) return;
        if (accelerometer == null) accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (accelerometer == null) return;
        if (on) {
            if (shakeListener == null) {
                shakeListener = new SensorEventListener() {
                    @Override
                    public void onSensorChanged(SensorEvent event) {
                        float x = event.values[0], y = event.values[1], z = event.values[2];
                        float mag = (float) Math.sqrt(x * x + y * y + z * z);
                        long now = SystemClock.elapsedRealtime();
                        if (mag > 25 && now - lastShakeTime > 300) {
                            lastShakeTime = now;
                            if (now - firstShakeTime > 3000) {
                                shakeCount = 0;
                                firstShakeTime = now;
                            }
                            shakeCount++;
                            if (shakeCount >= 3 && now - lastSosTime > 60000) {
                                lastSosTime = now;
                                shakeCount = 0;
                                boolean later = CommandEngine.sendSosAuto(JarvisService.this, sent -> {
                                    int lang = CommandEngine.getPreferredLang(JarvisService.this);
                                    String text = sent < 0
                                            ? (lang == 1 ? "SMS পারমিশন দেওয়া নেই।" : lang == 2 ? "SMS परमिशन नहीं दी गई है।" : "SMS permission is missing.")
                                            : sent > 0
                                            ? (lang == 1 ? "SOS পাঠানো হয়েছে।" : lang == 2 ? "SOS भेजा गया है।" : "SOS sent.")
                                            : null;
                                    if (text != null) {
                                        new Handler(Looper.getMainLooper()).post(() -> speak(text));
                                    }
                                });
                                if (later) {
                                    int lang = CommandEngine.getPreferredLang(JarvisService.this);
                                    speak(lang == 1 ? "লোকেশন চালু করছি, SOS পাঠানো হচ্ছে।" : lang == 2 ? "लोकेशन चालू कर रहा हूँ, SOS भेजा जा रहा है।" : "Turning location on, sending SOS.");
                                }
                            }
                        }
                    }
                    @Override
                    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
                };
            }
            sensorManager.registerListener(shakeListener, accelerometer, SensorManager.SENSOR_DELAY_NORMAL);
        } else {
            sensorManager.unregisterListener(shakeListener);
            shakeCount = 0;
        }
    }
    public static final String BROADCAST_LOG = "com.blackmask.jarvis.LOG";

    private static final int NOTIF_ID = 1;
    private static final String CHANNEL_ID = "jarvis_channel";
    private static final String[] MODELS = {"gemini-3.1-flash-lite", "gemini-3.5-flash-lite"};

    private TextToSpeech tts;
    private static volatile JarvisService instance;
    /** True while local TTS is speaking or a screen-reading queue
     * is pending (v4.9.65), so a tap can stop instead of starting. */
    private static volatile boolean speechActive = false;
    private Runnable pendingSpeakQueue;
    private int speakQueueGeneration = 0;

    public static boolean isSpeechActive() { return speechActive; }

    /** Flush Live playback audio (stop Live reading mid-turn). */
    public static void flushLivePlayback() {
        JarvisService svc = instance;
        if (svc != null && svc.liveVoice != null) {
            try { svc.liveVoice.flushPlayback(); } catch (Exception ignored) {}
        }
    }

    /** Pause Live mic+playback so the song clip can record
     * (v4.9.77). True if a Live session was paused. */
    public static boolean pauseLiveForSong() {
        JarvisService svc = instance;
        if (svc == null || svc.liveVoice == null || !liveRunning) return false;
        try {
            svc.liveVoice.pauseAudio();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Resume Live after the song answer has had time to speak
     * (delay so the Live mic does not hear our own TTS). If the
     * session died while paused, onFail runs (spoken note). */
    public static void resumeLiveAfterSong(long delayMs, Runnable onFail) {
        JarvisService svc = instance;
        if (svc == null) {
            if (onFail != null) onFail.run();
            return;
        }
        svc.handler.postDelayed(() -> {
            boolean ok = false;
            try {
                if (svc.liveVoice != null && liveRunning) {
                    ok = svc.liveVoice.resumeAudio();
                }
            } catch (Exception ignored) {}
            if (!ok && onFail != null) onFail.run();
        }, Math.max(0, delayMs));
    }

    // ---- single-speaker lock (v4.9.85) ----
    // Arif: "অন্য ভয়েসের একটা মেয়ে বলছে, সাথে অরিজিনাল ভয়েসও
    // বলছে, দুটো একসাথে গুলিয়ে যাচ্ছে" - two female voices at
    // once. ReminderAlert (loud reminder) now CLAIMS speech:
    // service TTS queue is flushed, Live mic+playback pause (so
    // Live cannot hear the reminder and answer over it), and
    // normal speak()/speakQueue() drop while it speaks. Live
    // resumes after the reminder finishes.
    private boolean livePausedByLocal = false;

    public static void onReminderAlertStart() {
        JarvisService svc = instance;
        if (svc == null) return;
        svc.handler.post(() -> {
            svc.stopSpeechNow();
            svc.pauseLiveForLocalSpeech();
        });
    }

    public static void onReminderAlertEnd() {
        JarvisService svc = instance;
        if (svc == null) return;
        svc.handler.postDelayed(() -> {
            if (ReminderAlert.isSpeaking()) return;
            svc.resumeLiveAfterLocalSpeech();
        }, 900L);
    }

    private void pauseLiveForLocalSpeech() {
        try {
            if (liveVoice != null && liveRunning
                    && !liveVoice.isAudioPaused()) {
                liveVoice.pauseAudio();
                livePausedByLocal = true;
            }
        } catch (Exception ignored) {}
    }

    private void resumeLiveAfterLocalSpeech() {
        try {
            if (livePausedByLocal && liveVoice != null && liveRunning) {
                liveVoice.resumeAudio();
            }
        } catch (Exception ignored) {}
        livePausedByLocal = false;
    }

    /** Send a text instruction into the running Live session. */
    public static boolean sendLiveText(String text) {
        JarvisService svc = instance;
        if (svc == null || svc.liveVoice == null || !liveRunning || !liveReady) return false;
        try { return svc.liveVoice.sendText(text); } catch (Exception e) { return false; }
    }

    /** Stop ALL local speech now: cancel the delayed reading queue
     * (the v4.9.64 bug - it restarted after a stop), flush TTS,
     * clear every reading flag. Main thread. */
    private void stopSpeechNow() {
        speakQueueGeneration++;
        // Kill any pending smart-explain AI call too (v4.9.66): its
        // late answer must not speak after a stop tap.
        CommandEngine.screenReadGeneration++;
        // Orb/bubble tap also cancels song listening (v4.9.71).
        SongRecognizer.cancel();
        // ...and the Screen Agent (v4.9.96).
        ScreenAgent.cancel();
        if (pendingSpeakQueue != null) {
            handler.removeCallbacks(pendingSpeakQueue);
            pendingSpeakQueue = null;
        }
        if (tts != null) { try { tts.stop(); } catch (Exception ignored) {} }
        speaking = false;
        speechActive = false;
        CommandEngine.screenReadingActive = false;
        CommandEngine.liveReadingActive = false;
    }

    private boolean readingOrSpeaking() {
        return CommandEngine.screenReadingActive
                || CommandEngine.liveReadingActive || speechActive;
    }
    private SpeechRecognizer recognizer;
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean listening = false;
    // Gemini Live voice (v4.9.31): one open audio line, like MYRAA.
    private GeminiLiveVoice liveVoice;
    public static volatile boolean liveRunning = false;
    // (v4.9.35) True only once the server accepted the session
    // (setupComplete). A mic tap while connecting must NOT kill the
    // session - on a slow network the user taps again thinking
    // nothing happened, and the tap itself stops the call.
    public static volatile boolean liveReady = false;
    // Continuous mic (v4.9.29, MYRAA-style): the mic stays on after
    // one tap, restarting each session until the user stops it.
    // (Retry: the first build failed only because Maven Central
    // answered 429 Too Many Requests - no code error.)
    private boolean continuousStop = false;
    // Song recording mic hold (v4.9.76): while SongRecognizer
    // records, the speech recognizer (esp. continuous mode, which
    // restarts itself every few seconds) must NOT grab the mic -
    // it was starving AudioRecord so the song clip came out silent
    // ("মোটেই গান শুনতে পারছে না").
    private static volatile boolean songMicHold = false;

    /** Stop the recognizer and keep it stopped until released. */
    public static void holdMicForSong() {
        songMicHold = true;
        JarvisService svc = instance;
        if (svc != null) {
            svc.handler.post(() -> {
                svc.listening = false;
                if (svc.recognizer != null) {
                    try { svc.recognizer.cancel(); } catch (Exception ignored) {}
                    try { svc.recognizer.destroy(); } catch (Exception ignored) {}
                    svc.recognizer = null;
                }
            });
        }
    }

    /** Give the mic back; continuous mode resumes listening. */
    public static void releaseMicAfterSong() {
        if (!songMicHold) return;
        songMicHold = false;
        JarvisService svc = instance;
        if (svc != null) svc.restartIfContinuous();
    }
    // True while the app itself is speaking (plus a beat after):
    // the mic ignores its own voice in continuous mode.
    private volatile boolean speaking = false;
    private boolean voiceWarned = false;

    private boolean isContinuous() {
        return getSharedPreferences("jarvis", MODE_PRIVATE)
                .getBoolean("continuous_mic", false);
    }

    /** The recognizer plays a "ding" every time a session starts
     * (v4.9.30): in continuous mode that meant a beep every few
     * seconds, which is the on/off noise. Mute the music/system
     * streams briefly around the start - the beep plays on one of
     * them on most phones. Always unmuted right after. */
    private void muteBeep() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            am.setStreamMute(android.media.AudioManager.STREAM_MUSIC, true);
            am.setStreamMute(android.media.AudioManager.STREAM_SYSTEM, true);
            handler.postDelayed(() -> unmuteBeep(), 2000);
        } catch (Exception ignored) {}
    }
    private void unmuteBeep() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            am.setStreamMute(android.media.AudioManager.STREAM_MUSIC, false);
            am.setStreamMute(android.media.AudioManager.STREAM_SYSTEM, false);
        } catch (Exception ignored) {}
    }

    /** After a session ends, start the next one so the mic stays on
     * until the user stops it. No-op in tap-to-talk mode. */
    private void restartIfContinuous() {
        if (!isContinuous() || continuousStop || songMicHold) return;
        handler.postDelayed(() -> {
            if (continuousStop || songMicHold) return;
            startListeningInternal();
        }, 500);
    }

    /** Strip a leading wake word ("Hey Black Mask", ...) so the
     * command in the same breath still runs - the old one-breath
     * bug, fixed. Returns the text unchanged when there is none. */
    private static String stripWakeWord(String text) {
        if (text == null) return null;
        String t = text.trim();
        String lower = t.toLowerCase(java.util.Locale.ROOT);
        String[] wakes = {"hey black mask", "black mask", "ok black mask",
                "hei black mask", "হেই ব্ল্যাক মাস্ক", "হে ব্ল্যাক মাস্ক", "ব্ল্যাক মাস্ক"};
        for (String w : wakes) {
            if (lower.startsWith(w)) {
                return t.substring(w.length()).replaceFirst("^[ ,।]+", "").trim();
            }
        }
        return t;
    }
    private View floatView;
    private WindowManager windowManager;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        LocaleHelper.apply(this);
        createChannel();
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.getDefault());
                // Normal speed (v4.9.28): 1.25x was fast but less
                // clear - clarity first, speed comes from local
                // commands answering instantly instead.
                tts.setSpeechRate(1.0f);
                // Deaf window (v4.9.29): while the app itself is
                // speaking (plus a beat after), the continuous mic
                // ignores what it hears, so it never answers its
                // own voice.
                tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                    @Override public void onStart(String id) { speaking = true; speechActive = true; }
                    @Override public void onDone(String id) {
                        handler.postDelayed(() -> speaking = false, 1200);
                        if ("screen_last".equals(id)) {
                            CommandEngine.screenReadingActive = false;
                            speechActive = false;
                        } else if (tts == null || !tts.isSpeaking()) {
                            if (!CommandEngine.screenReadingActive) speechActive = false;
                        }
                    }
                    @Override public void onError(String id) {
                        speaking = false;
                        if ("screen_last".equals(id)) CommandEngine.screenReadingActive = false;
                        if (!CommandEngine.screenReadingActive) speechActive = false;
                    }
                    @Override public void onStop(String id, boolean interrupted) {
                        speaking = false;
                        speechActive = false;
                    }
                });
            }
        });
        startForeground(NOTIF_ID, buildNotification(getString(R.string.notif_ready)));
        try {
            registerReceiver(batteryReceiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (Exception ignored) {}
        SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
        if (p.getBoolean("float_mic", false)) showFloatMic();
        updateSosShake();
        handler.post(locationRecorder);
    }

    /** Anti-theft (v4.9.9): remember where the phone was, every 15 min,
     * so the location SMS still works when location is off - it sends
     * the last saved place (and the cell tower) instead. A cache read
     * only, no GPS wake-up, so it costs no battery. */
    private final Runnable locationRecorder = new Runnable() {
        @Override public void run() {
            try {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
                    android.location.Location found = null;
                    if (lm != null) {
                        found = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                        if (found == null) found = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                    }
                    if (found != null) {
                        getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                                .putString("saved_loc_lat", String.valueOf(found.getLatitude()))
                                .putString("saved_loc_lng", String.valueOf(found.getLongitude()))
                                .putLong("saved_loc_time", System.currentTimeMillis()).apply();
                    }
                }
            } catch (Exception ignored) {}
            // Strong brain (v4.9.74): phone guardian + habit offer
            // ride this same 15-minute tick - no extra wake-ups.
            BrainStrong.checkGuardian(JarvisService.this);
            BrainStrong.checkHabitOffer(JarvisService.this, false);
            handler.postDelayed(this, 15 * 60 * 1000);
        }
    };

    /** Battery changes (v4.9.74): guardian reacts as soon as the
     *  level crosses 20% / 10%, not only on the 15-minute tick. */
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            BrainStrong.checkGuardian(JarvisService.this);
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String a = intent.getAction();
            if (ACTION_LISTEN.equals(a)) {
                // (v4.9.65) While reading/speaking, the first tap
                // ONLY stops - it must not start Live/listen, and
                // the delayed reading queue must not restart after.
                if (DangerAlarm.isAntiTheftMode()) {
                    // Orb tap cannot silence the anti-theft siren,
                    // but it DOES stop the auto-tap jobs at once
                    // (v4.9.91 owner control).
                    NetworkAutoOn.cancel(this, "orb");
                    toastMain("ট্যাপ থামলাম — সাইরেন সঠিক PIN-এ থামবে");
                    return START_STICKY;
                }
                if (NetworkAutoOn.jobActive(this)
                        && !DangerAlarm.isPlaying()) {
                    NetworkAutoOn.cancel(this, "orb");
                    toastMain("ট্যাপ থামলাম");
                    return START_STICKY;
                }
                if (DangerAlarm.isPlaying() || CommandEngine.isRinging()
                        || ReminderAlert.isSpeaking()) {
                    // Orb/bubble tap silences alarm / ring / reminder.
                    DangerAlarm.stop();
                    ReminderAlert.stop();
                    CommandEngine.stopRing();
                    toastMain("থামলাম");
                    return START_STICKY;
                }
                if (readingOrSpeaking()) {
                    boolean wasLiveReading = CommandEngine.liveReadingActive;
                    stopSpeechNow();
                    if (wasLiveReading) flushLivePlayback();
                    toastMain("থামলাম");
                    return START_STICKY;
                }
                // Mic = Live (v4.9.33): every mic tap - orb, Home
                // Listen button, notification, widget - starts a Live
                // call when a Gemini key is saved (tap again stops
                // it); without a key it falls back to old Listen.
                // (v4.9.35) While still connecting, a tap does
                // nothing - it must not kill the session.
                if (liveRunning) { if (liveReady) stopLive(); }
                else if (hasLiveKey()) startLive();
                else startListening();
            }
            else if (ACTION_STOP_LISTEN.equals(a)) stopListening();
            else if (ACTION_LIVE_START.equals(a)) startLive();
            else if (ACTION_LIVE_STOP.equals(a)) stopLive();
            else if (ACTION_FLOAT_ON.equals(a)) showFloatMic();
            else if (ACTION_FLOAT_OFF.equals(a)) hideFloatMic();
            else if (ACTION_STOP_RING.equals(a)) {
                CommandEngine.stopRing();
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(2);
            } else if (ACTION_SPEAK.equals(a)) {
                String text = intent.getStringExtra("text");
                if (text != null && !text.isEmpty()) speak(text);
            } else if (ACTION_SPEAK_QUEUE.equals(a)) {
                java.util.ArrayList<String> chunks =
                        intent.getStringArrayListExtra("chunks");
                if (chunks != null && !chunks.isEmpty()) {
                    speechActive = true;
                    boolean append = intent.getBooleanExtra("append", false);
                    boolean last = intent.getBooleanExtra("last", !append);
                    if (append) {
                        // (v4.9.67) Append after the current queue -
                        // auto-scroll reading queues the next screen
                        // while the previous one is still speaking.
                        // Same generation, and chain onto a still-
                        // pending queue instead of dropping it.
                        final int gen = speakQueueGeneration;
                        final Runnable prev = pendingSpeakQueue;
                        if (prev != null) handler.removeCallbacks(prev);
                        pendingSpeakQueue = () -> {
                            pendingSpeakQueue = null;
                            if (gen != speakQueueGeneration) return;
                            if (prev != null) prev.run();
                            speakQueue(chunks, true, last);
                        };
                        handler.postDelayed(pendingSpeakQueue, 300);
                    } else {
                        final int gen = ++speakQueueGeneration;
                        if (pendingSpeakQueue != null) handler.removeCallbacks(pendingSpeakQueue);
                        pendingSpeakQueue = () -> {
                            pendingSpeakQueue = null;
                            if (gen == speakQueueGeneration) speakQueue(chunks, false, true);
                        };
                        handler.postDelayed(pendingSpeakQueue, 1100);
                    }
                }
            } else if (ACTION_STOP_SPEAK.equals(a)) {
                stopSpeechNow();
            } else if (ACTION_SOS_SHAKE.equals(a)) {
                updateSosShake();
            } else if (ACTION_SEND_LOCATION.equals(a)) {
                // "BLACKMASK LOC" reply: turn Location on first if it
                // is off, wait for a fresh fix, then ALWAYS reply by
                // SMS in the selected app language (v4.9.72).
                String to = intent.getStringExtra("loc_to");
                if (to != null && !to.isEmpty()) {
                    CommandEngine.withFreshLocation(this, 15000, outcome -> {
                        String loc = CommandEngine.locationLink(this);
                        boolean ok = !AlertSender.smsAllowed(this)
                                || CommandEngine.sendSmsReported(this, to,
                                RingLocGuard.locSms(this, loc, outcome), "LOC");
                        RingLocGuard.record(this, "LOC", ok
                                ? "reply SMS sent (" + outcome + ")"
                                : "reply SMS failed - SEND_SMS permission?");
                        if (ThiefPhoto.isOnline(this)) {
                            AlertSender.sendText(this,
                                    RingLocGuard.locSms(this, loc, outcome));
                        }
                    });
                }
            } else if (ACTION_RING.equals(a)) {
                // "BLACKMASK RING" in the foreground service, so the
                // ring survives OEM background killing (v4.9.72).
                String from = intent.getStringExtra("cmd_from");
                CommandEngine.startRing(this);
                RingLocGuard.record(this, "RING", "ringing now");
                if (from != null && !from.isEmpty()) {
                    CommandEngine.sendSmsReported(this, from,
                            RingLocGuard.ringConfirmSms(this), "RING");
                }
            } else if (ACTION_ALARM.equals(a)) {
                // "BLACKMASK ALARM": danger siren (v4.9.72).
                String from = intent.getStringExtra("cmd_from");
                DangerAlarm.start(this);
                RingLocGuard.record(this, "ALARM", "siren sounding");
                if (from != null && !from.isEmpty()) {
                    CommandEngine.sendSmsReported(this, from,
                            RingLocGuard.alarmConfirmSms(this), "ALARM");
                }
            } else if (ACTION_STOP_ALARM.equals(a)) {
                // Notification Stop: cancels tap jobs always; siren
                // stops too unless anti-theft mode (PIN only).
                NetworkAutoOn.cancel(this, "notification");
                DangerAlarm.stop();
            } else if (ACTION_REMINDER_ALERT.equals(a)) {
                // Idempotent with the receiver; this service is only
                // the process host so OEM killing cannot cut the
                // loud reminder speech (v4.9.81).
                ReminderAlert.start(this,
                        intent.getStringExtra("text"),
                        intent.getStringExtra("kind"),
                        intent.getLongExtra("fired_at",
                                System.currentTimeMillis()));
            }
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // App swiped away - restart the service so it keeps running.
        try {
            Intent restart = new Intent(this, JarvisService.class);
            PendingIntent pi = PendingIntent.getService(
                    this, 0, restart, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am != null) am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1000, pi);
        } catch (Exception ignored) {}
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Black Mask AI", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Black Mask AI background assistant");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent listen = new Intent(this, JarvisService.class).setAction(ACTION_LISTEN);
        PendingIntent listenPi = PendingIntent.getService(
                this, 1, listen, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Notification.Builder nb = b.setContentTitle("Black Mask AI")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_btn_speak_now, "Listen", listenPi).build());
        // Continuous mic (v4.9.29): a Stop button, so one tap ends
        // the listening loop.
        if (getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("continuous_mic", false)) {
            Intent stop = new Intent(this, JarvisService.class).setAction(ACTION_STOP_LISTEN);
            PendingIntent stopPi = PendingIntent.getService(
                    this, 2, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nb.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_pause, getString(R.string.notif_stop), stopPi).build());
        }
        // Live voice (v4.9.31): a Stop button while a Live call runs.
        if (liveRunning) {
            Intent stopLive = new Intent(this, JarvisService.class).setAction(ACTION_LIVE_STOP);
            PendingIntent stopLivePi = PendingIntent.getService(
                    this, 3, stopLive, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nb.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_pause, getString(R.string.live_stop), stopLivePi).build());
        }
        return nb.setOngoing(true).build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
    }

    // ---------- listening (tap Listen / floating mic / widget - one shot) ----------

    private void startListening() {
        continuousStop = false;
        startListeningInternal();
    }

    private void startListeningInternal() {
        if (listening) return;
        // Live owns the mic while a call runs (v4.9.31).
        if (liveRunning) return;
        // Song recording owns the mic (v4.9.76).
        if (songMicHold) return;
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speak("Speech recognition is not available on this device.");
            return;
        }
        // (v4.9.42) Pop-up so he can see the mic is on.
        toastMain(getString(R.string.mic_toast_on));
        try {
            // Fresh recognizer every session: reusing one gets stuck in an
            // error loop on many phones (mic flickers, nothing is ever heard).
            if (recognizer != null) recognizer.destroy();
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            // Ask for several guesses (v4.9.28): the top-N fix tries
            // them all, so the recognizer must actually return them.
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            // Live hearing (v4.9.28): show the words AS he speaks
            // (running answer, like MYRAA) instead of silence until
            // the end - partial results come through onPartialResults.
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            // No silence-length extras (v4.9.27): the 1000/700ms values
            // from v4.9.26 cut the session short on this phone and the
            // recognizer failed with nothing heard - use the default
            // timing. Speed still comes from local commands + fast TTS.
            // Voice language from Settings: English / Bengali / Hindi.
            String langTag = getSharedPreferences("jarvis", MODE_PRIVATE).getString("voice_lang", "en-IN");
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.forLanguageTag(langTag));
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onResults(Bundle results) {
                    listening = false;
                    unmuteBeep();
                    // In continuous mode the notification stays on
                    // "Listening..." - flipping to Ready every few
                    // seconds is what made it LOOK like on/off.
                    if (!isContinuous()) updateNotification(getString(R.string.notif_ready));
                    if (continuousStop) return;
                    // Own voice (v4.9.29): the reply is speaking while
                    // the next session listens - ignore what it hears.
                    if (speaking) {
                        // (v4.9.65) A bare stop word still gets
                        // through while reading/speaking.
                        ArrayList<String> heardList =
                                results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (heardList != null) {
                            for (String g : heardList) {
                                if (g != null && CommandEngine.isStopWord(stripWakeWord(g))
                                        && CommandEngine.speechOrReadingActive()) {
                                    stopSpeechNow();
                                    flushLivePlayback();
                                    toastMain("থামলাম");
                                    restartIfContinuous();
                                    return;
                                }
                            }
                        }
                        restartIfContinuous(); return;
                    }
                    ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty()) handleHeard(list);
                    else if (!isContinuous()) notHeard();
                    restartIfContinuous();
                }
                @Override public void onError(int error) {
                    listening = false;
                    unmuteBeep();
                    if (!isContinuous()) updateNotification(getString(R.string.notif_ready));
                    if (continuousStop) return;
                    // In continuous mode a failed session just restarts
                    // silently (v4.9.29) - speaking "didn't catch that"
                    // after every quiet 10 seconds would be unbearable.
                    if (isContinuous()) { restartIfContinuous(); return; }
                    // Was silent before (v4.9.27): any recognition
                    // failure left the mic dead with no word at all.
                    notHeard();
                }
                @Override public void onReadyForSpeech(Bundle p) { unmuteBeep(); }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partial) {
                    // Running answer (v4.9.28): show what is heard
                    // live in the notification while he is speaking.
                    ArrayList<String> list = partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty() && list.get(0) != null && !list.get(0).isEmpty()) {
                        updateNotification(getString(R.string.listening_partial, list.get(0)));
                    }
                }
                @Override public void onEvent(int e, Bundle p) {}
            });
            muteBeep();
            recognizer.startListening(intent);
            listening = true;
            updateNotification("Listening...");
        } catch (Exception e) {
            listening = false;
            if (recognizer != null) {
                try { recognizer.destroy(); } catch (Exception ignored) {}
                recognizer = null;
            }
            // (v4.9.30) A failed start used to kill the continuous
            // loop silently - nothing ever answered again. Retry.
            if (isContinuous() && !continuousStop && !songMicHold) {
                handler.postDelayed(() -> {
                    if (!continuousStop && !songMicHold) startListeningInternal();
                }, 2000);
            }
        }
    }

    private void stopListening() {
        // Set first: the session ending fires onError/onResults,
        // and both must see this and NOT restart or speak.
        continuousStop = true;
        listening = false;
        if (recognizer != null) {
            try { recognizer.stopListening(); } catch (Exception ignored) {}
        }
        updateNotification(getString(R.string.notif_ready));
    }

    // ---------- Gemini Live voice (v4.9.31, MYRAA-style) ----------

    private void startLive() {
        if (liveRunning) return;
        String key = getSharedPreferences("jarvis", MODE_PRIVATE).getString("gemini_key", "");
        if (key == null || key.trim().isEmpty()) {
            String msg = getString(R.string.live_no_key);
            sendLog("BLACK MASK", msg);
            speak(msg);
            return;
        }
        if (listening) stopListening();
        liveRunning = true;
        liveReady = false;
        // (v4.9.42) Pop-up so he can see the mic is on.
        toastMain(getString(R.string.mic_toast_on));
        updateNotification(getString(R.string.live_connecting));
        liveVoice = new GeminiLiveVoice(this, new GeminiLiveVoice.Listener() {
            @Override public void onStatus(String text) {
                if (text.equals(getString(R.string.live_on))) liveReady = true;
                updateNotification(text);
            }
            @Override public void onLog(String who, String text) { sendLog(who, text); }
            @Override public void onEnded(String reason) {
                liveRunning = false;
                liveReady = false;
                CommandEngine.liveReadingActive = false;
                toastMain(getString(R.string.mic_toast_off));
                updateNotification(getString(R.string.notif_ready));
                if (reason != null && !reason.isEmpty()) sendLog("BLACK MASK", reason);
            }
            @Override public void onSongAsk(String text) {
                // Transcription safety net (v4.9.77): he asked
                // which song is playing; run the local song path
                // (it pauses Live, records, answers, resumes).
                if (SongRecognizer.isActive()) return;
                flushLivePlayback();
                int style = CommandEngine.detectStyle(text,
                        CommandEngine.getPreferredLang(JarvisService.this));
                boolean tune = text.contains("রিংটোন") || text.contains("সুর")
                        || text.toLowerCase(java.util.Locale.ENGLISH).contains("ringtone");
                SongRecognizer.start(JarvisService.this, style, reply -> {
                    sendLog("BLACK MASK", reply);
                    speak(reply);
                }, tune);
            }
            @Override public String onToolCall(String name, org.json.JSONObject args) {
                // The Live model asked the phone to do something:
                // run it as a local command (silent - the model speaks).
                try {
                    final java.util.ArrayList<String> out = new java.util.ArrayList<>();
                    CommandEngine.Reply quiet = reply -> {
                        if (!"__CLEAR__".equals(reply)) out.add(reply);
                    };
                    String cmd = null;
                    if ("open_app".equals(name)) {
                        String app = args.optString("app", "").trim();
                        if (!app.isEmpty()) cmd = "open " + app;
                    } else if ("search".equals(name)) {
                        String q = args.optString("query", "").trim();
                        String target = args.optString("target", "google");
                        if (!q.isEmpty()) cmd = "youtube".equals(target)
                                ? "search " + q + " on youtube" : "search " + q;
                    } else if ("run_command".equals(name)) {
                        // (v4.9.40) The full brain: any phone action
                        // the user asked for - call, message,
                        // flashlight, reminder, weather - runs as a
                        // local command, exactly like a spoken one.
                        String c = args.optString("command", "").trim();
                        if (!c.isEmpty()) cmd = c;
                    }
                    if (cmd == null) return null;
                    CommandEngine.liveToolCallInProgress = true;
                    try {
                        if (CommandEngine.handle(JarvisService.this, "\u0001VOICE:" + cmd, quiet)) {
                            String result = out.isEmpty() ? "done" : out.get(0);
                            // ONE VOICE (v4.9.93, Arif: alarm/memory
                            // set confirmation came in "অন্য ভয়েসের
                            // মেয়ে"): the Live model (Aoede) relaying
                            // the result is a DIFFERENT female voice
                            // from the pinned local one. For alarm/
                            // reminder/memory confirmations the app
                            // speaks itself via pinned-voice TTS
                            // (speak() pauses Live first) and the
                            // model must say nothing.
                            if (isAlarmMemoryCmd(cmd, JarvisService.this) && !out.isEmpty()) {
                                sendLog("BLACK MASK", result);
                                speak(result);
                                return "The app already spoke this "
                                        + "confirmation itself in its own "
                                        + "voice. Say NOTHING about it, "
                                        + "do not repeat it.";
                            }
                            return result;
                        }
                    } finally {
                        CommandEngine.liveToolCallInProgress = false;
                    }
                    return "could not do that";
                } catch (Exception e) {
                    return "failed";
                }
            }
        });
        liveVoice.start(key.trim());
    }

    /** Alarm/reminder/memory command? Its confirmation must be
     *  spoken by the app's pinned voice, never relayed by Live. */
    private static boolean isAlarmMemoryCmd(String cmd, Context ctx) {
        if (cmd == null) return false;
        String c = cmd.toLowerCase(java.util.Locale.ENGLISH);
        String[] keys = {"মনে করিয়ে", "মনে রাখো", "মনে রেখো", "অ্যালার্ম",
                "এলার্ম", "আলার্ম", "জাগিয়ে", "ভুলে যাও", "মেমোরি",
                "remind", "alarm", "remember", "forget", "snooze",
                "याद दिला", "याद रख", "अलार्म", "एलार्म", "भूल जाओ",
                "mone rakho", "mone koriye", "jagiye", "আরো ৫ মিনিট",
                "আরও ৫ মিনিট", "বাতিল করো"};
        for (String k : keys) if (c.contains(k)) return true;
        // His yes/no answer to the reminder readback question -
        // only while a reminder confirmation is actually pending,
        // so email/doctor yes-no flows keep their Live relay.
        String t = c.trim();
        boolean yesNo = t.equals("হ্যাঁ") || t.equals("না")
                || t.equals("ঠিক আছে") || t.equals("yes")
                || t.equals("no") || t.equals("हाँ") || t.equals("नहीं");
        if (!yesNo) return false;
        try {
            return ctx.getSharedPreferences("context", MODE_PRIVATE)
                    .getLong("pr_when", 0) > 0;
        } catch (Exception e) { return false; }
    }

    private void stopLive() {
        // (v4.9.65) Live OFF also stops any screen reading / local
        // TTS queue - turning Live off used to leave it talking.
        stopSpeechNow();
        liveRunning = false;
        liveReady = false;
        if (liveVoice != null) {
            try { liveVoice.stop(); } catch (Exception ignored) {}
            liveVoice = null;
        }
        updateNotification(getString(R.string.notif_ready));
    }

    // ---------- mic on/off pop-up (v4.9.42) ----------
    // A Toast is the visible pop-up that the mic is on. It must run
    // on the main thread - Live's end arrives on its own thread.
    private void toastMain(String text) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show());
    }

    private boolean hasLiveKey() {
        String key = getSharedPreferences("jarvis", MODE_PRIVATE).getString("gemini_key", "");
        return key != null && !key.trim().isEmpty();
    }

    // ---------- floating mic bubble ----------

    private void showFloatMic() {
        if (floatView != null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            speak("Please allow the overlay permission for the floating mic.");
            // (v4.9.37) Say it in the Chat page too - spoken words
            // are easy to miss, a written line is not.
            sendLog("BLACK MASK", getString(R.string.bubble_no_overlay));
            return;
        }
        try {
            getSharedPreferences("jarvis", MODE_PRIVATE).edit().putBoolean("float_mic", true).apply();
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
            ImageView bubble = new ImageView(this);
            try {
                bubble.setImageBitmap(circularLogoBitmap());
            } catch (Exception ignored) {
                bubble.setImageResource(R.drawable.logo);
            }
            int size = (int) (48 * getResources().getDisplayMetrics().density);
            final WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    size, size,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = 0;
            params.y = 200;
            final int[] lastX = {0};
            final int[] lastY = {0};
            final boolean[] moved = {false};
            final Runnable longPress = () -> { if (!moved[0]) showBubbleMenu(bubble); };
            bubble.setOnTouchListener((v, event) -> {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        lastX[0] = (int) event.getRawX();
                        lastY[0] = (int) event.getRawY();
                        moved[0] = false;
                        handler.postDelayed(longPress, 600);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) event.getRawX() - lastX[0];
                        int dy = (int) event.getRawY() - lastY[0];
                        if (Math.abs(dx) + Math.abs(dy) > 10) {
                            moved[0] = true;
                            handler.removeCallbacks(longPress);
                        }
                        params.x += dx;
                        params.y += dy;
                        lastX[0] = (int) event.getRawX();
                        lastY[0] = (int) event.getRawY();
                        windowManager.updateViewLayout(floatView, params);
                        return true;
                    case MotionEvent.ACTION_UP:
                        handler.removeCallbacks(longPress);
                        // Live first (v4.9.32): one tap on the bubble
                        // starts a Live call (it stays on, no on/off
                        // cycling); tap again stops it. Without a
                        // saved Gemini key it falls back to Listen.
                        if (!moved[0] && readingOrSpeaking()) {
                            // (v4.9.65) First tap only stops reading.
                            boolean wasLiveReading = CommandEngine.liveReadingActive;
                            stopSpeechNow();
                            if (wasLiveReading) flushLivePlayback();
                            toastMain("থামলাম");
                        } else if (!moved[0]) {
                            // (v4.9.40) The bubble is the only on/off
                            // switch: one tap starts Live, one tap
                            // stops it - even while it is still
                            // connecting. The old "do nothing while
                            // connecting" guard left him stuck: the
                            // notification cannot be swiped away
                            // until Live stops, so the bubble is now
                            // the escape hatch. The chip appears the
                            // moment a tap registers.
                            if (liveRunning) stopLive();
                            else if (hasLiveKey()) startLive();
                            else if (listening && isContinuous()) stopListening();
                            else startListening();
                        }
                        return true;
                }
                return false;
            });
            floatView = bubble;
            windowManager.addView(floatView, params);
        } catch (Exception e) {
            floatView = null;
            // (v4.9.37) A silent failure here used to leave the user
            // staring at a missing bubble with no clue why.
            String why = e.getMessage();
            if (why == null || why.isEmpty()) why = e.toString();
            if (why.length() > 150) why = why.substring(0, 150);
            sendLog("BLACK MASK", getString(R.string.bubble_failed, why));
        }
    }

    private void hideFloatMic() {
        getSharedPreferences("jarvis", MODE_PRIVATE).edit().putBoolean("float_mic", false).apply();
        if (floatView != null && windowManager != null) {
            try { windowManager.removeView(floatView); } catch (Exception ignored) {}
        }
        floatView = null;
    }

    /** Round floating-mic icon: the logo on a red-glow gradient, with a red ring. */
    /** Round floating-mic icon: the masked face on a pure black circle,
     * with a red ring. The logo is a tall photo whose bottom band is the
     * white "anonymous" text, so only the square around the face is used. */
    private Bitmap circularLogoBitmap() {
        int size = 256;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Pure black background - no white, no glow.
        p.setColor(0xFF000000);
        c.drawCircle(size / 2f, size / 2f, size / 2f, p);
        Bitmap logo = BitmapFactory.decodeResource(getResources(), R.drawable.logo);
        if (logo != null) {
            // Square crop around the face (upper part of the photo).
            int side = Math.min(logo.getWidth(), logo.getHeight());
            int top = (int) (logo.getHeight() * 0.12);
            Rect src = new Rect(0, top, side, top + side);
            Path circle = new Path();
            circle.addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW);
            c.save();
            c.clipPath(circle);
            float d = size * 0.8f;
            Rect dst = new Rect((int) (size / 2f - d / 2), (int) (size / 2f - d / 2),
                    (int) (size / 2f + d / 2), (int) (size / 2f + d / 2));
            c.drawBitmap(logo, src, dst, p);
            c.restore();
        }
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFFFF2A3C);
        p.setStrokeWidth(size * 0.03f);
        c.drawCircle(size / 2f, size / 2f, size / 2f - p.getStrokeWidth() / 2, p);
        return out;
    }

    /** Long-press menu on the floating mic: essential shortcuts only, in a
     * custom black card (the stock PopupMenu was white and crowded). */
    private void showBubbleMenu(View anchor) {
        try {
            View view = LayoutInflater.from(this).inflate(R.layout.bubble_menu, null);
            AlertDialog dialog = new AlertDialog.Builder(this).setView(view).create();
            if (dialog.getWindow() != null) {
                dialog.getWindow().setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
                dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            }
            view.findViewById(R.id.menuListen).setOnClickListener(v -> {
                dialog.dismiss();
                if (readingOrSpeaking()) {
                    stopSpeechNow();
                    flushLivePlayback();
                    toastMain("থামলাম");
                } else {
                    startListening();
                }
            });
            view.findViewById(R.id.menuYoutube).setOnClickListener(v -> {
                dialog.dismiss();
                runCommand("open youtube");
            });
            view.findViewById(R.id.menuWhatsapp).setOnClickListener(v -> {
                dialog.dismiss();
                runCommand("open whatsapp");
            });
            view.findViewById(R.id.menuFlashlight).setOnClickListener(v -> {
                dialog.dismiss();
                runCommand(CommandEngine.flashlightOn ? "flashlight off" : "flashlight on");
            });
            view.findViewById(R.id.menuSos).setOnClickListener(v -> {
                dialog.dismiss();
                runCommand("sos");
            });
            view.findViewById(R.id.menuLock).setOnClickListener(v -> {
                dialog.dismiss();
                runCommand("lock phone");
            });
            view.findViewById(R.id.menuRemove).setOnClickListener(v -> {
                dialog.dismiss();
                hideFloatMic();
            });
            dialog.show();
        } catch (Exception e) {
            speak("Could not open the menu.");
        }
    }

    /** Run a voice command from the bubble menu, with a spoken reply. */
    private void runCommand(String text) {
        CommandEngine.handle(this, text, reply -> {
            if ("__CLEAR__".equals(reply)) return;
            sendLog("BLACK MASK", reply);
            speakReply(reply);
        });
    }

    // ---------- handling what was heard ----------

    /** How reminder-like a recognizer guess is (v4.9.83). */
    private static int reminderScore(String guess) {
        if (guess == null) return 0;
        try {
            ReminderParser.Result r = ReminderParser.parse(guess,
                    System.currentTimeMillis());
            if (!r.attempt || r.listAsk || r.cancelAsk || r.editAsk) {
                return 0;
            }
            int score = 1;
            if (r.when > 0) score += 4;
            if (r.event != null && !r.event.isEmpty()) {
                score += 2 + Math.min(3, r.event.length() / 8);
            }
            return score;
        } catch (Exception e) {
            return 0;
        }
    }

    private void handleHeard(ArrayList<String> candidates) {
        // The first guess is what he most likely said; the rest are
        // Google's other guesses for the same audio.
        String text = candidates.get(0);
        sendLog("You", text);
        updateNotification("Heard: " + text);
        // Hearing fix (v4.9.25): try EVERY guess Google gave, in
        // order - the first guess is often wrong and a later one is
        // the command he meant. Trial replies are recorded, not
        // spoken, so only the winning guess's reply is ever heard.
        // The first guess that matches a local command wins and runs.
        // (v4.9.29) The wake word is stripped first, so "Hey Black
        // Mask, open YouTube" runs in the same breath.
        // Reminder hearing fix (v4.9.83, Arif: "ভুলভাল শুনছে"): when
        // several guesses parse as a reminder/alarm, the best one
        // (real time + event words) goes first - before, the first
        // guess that merely parsed won, even with a wrong time or
        // garbled event, and was saved straight into memory. The
        // confirmation readback then catches anything still wrong.
        java.util.Collections.sort(candidates, (a, b) -> {
            return Integer.compare(reminderScore(b), reminderScore(a));
        });
        boolean woke = false;
        boolean allEmpty = true;
        for (String guess : candidates) {
            if (guess == null || guess.trim().isEmpty()) continue;
            String stripped = stripWakeWord(guess);
            if (!stripped.equals(guess.trim())) woke = true;
            if (stripped.isEmpty()) continue;
            allEmpty = false;
            ArrayList<String> recorded = new ArrayList<>();
            CommandEngine.Reply trial = reply -> {
                if (!"__CLEAR__".equals(reply)) recorded.add(reply);
            };
            if (CommandEngine.handle(this, "\u0001VOICE:" + stripped, trial)) {
                for (String r : recorded) {
                    sendLog("BLACK MASK", r);
                    speakReply(r);
                }
                updateNotification(getString(R.string.notif_ready));
                return;
            }
        }
        if (woke && allEmpty) {
            // Only the wake word was said ("Hey Black Mask") - say
            // we are listening. The mic stays on in continuous mode.
            sendLog("BLACK MASK", getString(R.string.wake_ack));
            speakReply(getString(R.string.wake_ack));
            updateNotification(getString(R.string.notif_ready));
            return;
        }
        // The brain hears the command without the wake word.
        // (One assignment only: a lambda below uses this, so it must
        // stay effectively final - the earlier two-step version did
        // not compile.)
        String strippedFirst = stripWakeWord(text);
        final String clean = strippedFirst.isEmpty() ? text : strippedFirst;
        if (isContinuous() && !woke) {
            // Continuous mode, no wake word, no local command: try
            // the brain's command mapping (v4.9.30) - a slightly
            // misheard command still runs instead of vanishing
            // silently. If it maps to nothing, stay quiet instead
            // of chatting with the room.
            if (!CommandEngine.isOnline(this)) {
                updateNotification(getString(R.string.notif_ready));
                return;
            }
            net.execute(() -> {
                String cmd = CommandEngine.parseIntentCommand(this, clean);
                if (cmd != null) {
                    CommandEngine.Reply cb = reply -> {
                        if ("__CLEAR__".equals(reply)) return;
                        sendLog("BLACK MASK", reply);
                        speakReply(reply);
                    };
                    if (CommandEngine.handle(this, "\u0001VOICE:" + cmd, cb)) {
                        updateNotification(getString(R.string.notif_ready));
                        return;
                    }
                }
                updateNotification(getString(R.string.notif_ready));
            });
            return;
        }
        CommandEngine.Reply replyCb = reply -> {
            if ("__CLEAR__".equals(reply)) return;
            sendLog("BLACK MASK", reply);
            speakReply(reply);
        };
        // No guess was a local command: the brain / chat path hears
        // the first guess, exactly as before.
        if (!CommandEngine.isOnline(this)) {
            String vl = getSharedPreferences("jarvis", MODE_PRIVATE)
                    .getString("voice_lang", "en-IN");
            String msg = vl.startsWith("bn")
                    ? "নেট বন্ধ আছে। সময়, অ্যালার্ম, অ্যাপ খোলা, নোট — এগুলো অফলাইনেই পারবো। AI চ্যাটের জন্য নেট চালু করো।"
                    : vl.startsWith("hi")
                    ? "नेट बंद है। समय, अलार्म, ऐप खोलना, नोट - ये ऑफलाइन भी कर सकता हूँ। AI चैट के लिए नेट चालू करो।"
                    : "Internet is off. I can still do local things — time, alarms, open apps, notes. Turn on the net for AI chat.";
            sendLog("BLACK MASK", msg);
            speakReply(msg);
            updateNotification(getString(R.string.notif_ready));
            return;
        }
        SharedPreferences prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        String key = prefs.getString("gemini_key", "");
        updateNotification("Thinking...");
        net.execute(() -> {
            // Brain (v4.9.16): no command words needed - the AI turns
            // what was heard into one command the app can run.
            String cmd = CommandEngine.parseIntentCommand(this, clean);
            if (cmd != null && CommandEngine.handle(this, "\u0001VOICE:" + cmd, replyCb)) {
                updateNotification(getString(R.string.notif_ready));
                return;
            }
            // Screen Agent offer (v4.9.96): a natural in-app task no
            // ready action covers - offer to see the screen and do
            // it step by step instead of just chatting about it.
            if (ScreenAgent.looksLikeScreenTask(clean)
                    && ScreenAgent.offer(this, clean,
                            CommandEngine.getPreferredLang(this),
                            CommandEngine.detectStyle(clean,
                                    CommandEngine.getPreferredLang(this)),
                            replyCb)) {
                updateNotification(getString(R.string.notif_ready));
                return;
            }
            String reply;
            if (key.isEmpty()) {
                // No key? Chat with the free keyless AI instead - zero setup.
                reply = CommandEngine.freeChat(this, clean);
                if (reply == null) {
                    reply = CommandEngine.aiFailMessage(this, clean);
                }
            } else {
                reply = askGemini(clean, key);
            }
            sendLog("BLACK MASK", reply);
            speakReply(reply);
            updateNotification(getString(R.string.notif_ready));
        });
    }

    // Chat history key (v4.9.33): the service itself saves every
    // log line here, so the Chat page shows Live lines even when
    // MainActivity was in the background when they were written.
    public static final Object LOG_LOCK = new Object();

    private void sendLog(String who, String text) {
        // Persist first (v4.9.33): a broadcast alone is lost when
        // MainActivity is paused - e.g. Live started from the bubble
        // - and the Chat page then shows nothing at all.
        try {
            synchronized (LOG_LOCK) {
                android.content.SharedPreferences p =
                        getSharedPreferences("jarvis", MODE_PRIVATE);
                String h = p.getString("chat_history", "");
                String stamp = new java.text.SimpleDateFormat(
                        "[yyyy-MM-dd HH:mm] ", java.util.Locale.ENGLISH)
                        .format(new java.util.Date());
                String n = h + "\n" + who + ": " + stamp + text + "\n";
                if (n.length() > 40000) n = n.substring(n.length() - 40000);
                p.edit().putString("chat_history", n).apply();
            }
        } catch (Exception ignored) {}
        Intent i = new Intent(BROADCAST_LOG);
        i.putExtra("who", who);
        i.putExtra("text", text);
        sendBroadcast(i);
    }

    private void speak(String text) {
        if (ReminderAlert.isSpeaking()) return; // one voice only
        if (tts != null) {
            // Local line while Live is on (e.g. reminder saved
            // after 15s silence): pause Live so its mic does not
            // hear this and answer over it in a second voice.
            if (liveRunning && liveVoice != null
                    && !liveVoice.isAudioPaused()) {
                pauseLiveForLocalSpeech();
                long est = Math.min(20000L,
                        1800L + (text == null ? 0 : text.length()) * 95L);
                handler.postDelayed(() -> {
                    if (!ReminderAlert.isSpeaking()) {
                        resumeLiveAfterLocalSpeech();
                    }
                }, est);
            }
            speechActive = true;
            Locale loc = ttsLocaleFor(text);
            tts.setLanguage(loc);
            applyBestVoice(loc);
            // (v4.9.29) If this phone has no voice for the reply's
            // language, the words come out garbled - note it once in
            // the chat log so the cause is visible.
            if (!voiceWarned && !loc.getLanguage().equals("en")) {
                int avail = tts.isLanguageAvailable(loc);
                if (avail == TextToSpeech.LANG_MISSING_DATA || avail == TextToSpeech.LANG_NOT_SUPPORTED) {
                    voiceWarned = true;
                    sendLog("BLACK MASK", getString(R.string.voice_missing));
                }
            }
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis");
        }
    }

    /** Screen reader speech (v4.9.64): chunks queued in order, each
     * in its own script's voice. First chunk flushes, rest queue.
     * Append mode (v4.9.67 auto-scroll) queues after the current
     * speech instead of flushing it; only the final chunk of the
     * whole reading carries the "screen_last" id that clears the
     * reading flags. */
    private void speakQueue(java.util.ArrayList<String> chunks,
                            boolean append, boolean last) {
        if (ReminderAlert.isSpeaking()) return; // one voice only
        if (tts == null) {
            CommandEngine.screenReadingActive = false;
            speechActive = false;
            return;
        }
        speechActive = true;
        for (int i = 0; i < chunks.size(); i++) {
            String text = chunks.get(i);
            if (text == null || text.trim().isEmpty()) continue;
            Locale loc = ttsLocaleFor(text);
            tts.setLanguage(loc);
            applyBestVoice(loc);
            String id = (last && i == chunks.size() - 1) ? "screen_last"
                    : "screen_" + System.nanoTime();
            tts.speak(text, (i == 0 && !append) ? TextToSpeech.QUEUE_FLUSH
                    : TextToSpeech.QUEUE_ADD, null, id);
        }
    }

    /** Voice choice (v4.9.77, Arif: "ছেলেদের ভয়েসে বলছে এটা ঠিক
     * করো"): prefer a FEMALE voice for bn/hi/en (Settings toggle
     * "মেয়েদের গলা", default on) so local TTS matches the Live
     * voice (Aoede). Voice names/features carry the gender on
     * Google TTS (e.g. bn-in-x-bna#female_1-local); known female
     * id fragments are matched too. On-device first, then quality.
     * If no female voice is installed for the language, the best
     * voice is used with a slightly higher pitch and a one-time
     * Chat note says so. */
    private void applyBestVoice(Locale locale) {
        if (tts == null) return;
        try {
            java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices == null || voices.isEmpty()) return;
            boolean wantFemale = getSharedPreferences("jarvis", MODE_PRIVATE)
                    .getBoolean("voice_female", true);
            android.content.SharedPreferences p =
                    getSharedPreferences("jarvis", MODE_PRIVATE);
            String lang = locale.getLanguage();
            // ONE pinned voice per language (v4.9.79, Arif: "একটা
            // মেয়ে বলছে ঠিকই কিন্তু ওটা অন্য গলা" - the girl voice
            // kept changing). Chosen once, cached, reused for every
            // line; no per-line re-ranking, no network/local
            // switching mid-conversation. Re-pick only if the
            // pinned voice disappeared or no longer sets.
            String pinKey = "voice_pinned_" + lang
                    + (wantFemale ? "_female" : "_male");
            String pinned = p.getString(pinKey, "");
            android.speech.tts.Voice chosen = null;
            if (!pinned.isEmpty()) {
                for (android.speech.tts.Voice v : voices) {
                    if (v.getName().equals(pinned)
                            && v.getLocale().getLanguage().equals(lang)) {
                        if (tts.setVoice(v) == TextToSpeech.SUCCESS) {
                            chosen = v;
                        }
                        break;
                    }
                }
            }
            if (chosen == null) {
                java.util.List<android.speech.tts.Voice> cands =
                        new java.util.ArrayList<>();
                for (android.speech.tts.Voice v : voices) {
                    if (v.getLocale().getLanguage().equals(lang)) {
                        cands.add(v);
                    }
                }
                if (cands.isEmpty()) return;
                cands.sort((a, b) -> voiceScore(b, locale, wantFemale)
                        - voiceScore(a, locale, wantFemale));
                for (android.speech.tts.Voice v : cands) {
                    if (tts.setVoice(v) == TextToSpeech.SUCCESS) {
                        chosen = v;
                        break;
                    }
                }
                if (chosen == null) return;
                p.edit().putString(pinKey, chosen.getName()).apply();
            }
            int gender = voiceGender(chosen);
            boolean genderOk = wantFemale ? gender == 1 : gender == -1;
            // Same pitch + rate everywhere, every line.
            tts.setPitch(genderOk ? 1.0f : (wantFemale ? 1.35f : 0.85f));
            tts.setSpeechRate(1.0f);
            String key = "voice_chosen_" + lang;
            if (!chosen.getName().equals(p.getString(key, ""))) {
                p.edit().putString(key, chosen.getName()).apply();
                sendLog("BLACK MASK", "🔊 Voice (" + lang
                        + "): " + chosen.getName()
                        + (genderOk ? "" : wantFemale
                            ? " — এই ভাষায় মেয়েদের গলা ফোনে নেই, কাছের গলাটা ব্যবহার করছি।"
                            : " — এই ভাষায় ছেলেদের গলা ফোনে নেই, কাছের গলাটা ব্যবহার করছি।"));
            }
        } catch (Exception ignored) {}
    }

    private static int voiceScore(android.speech.tts.Voice v,
                                  Locale locale, boolean wantFemale) {
        int gender = voiceGender(v);
        int score = v.getQuality();
        if (!v.isNetworkConnectionRequired()) score += 1000;
        if (wantFemale && gender == 1) score += 100000;
        if (wantFemale && gender == -1) score -= 100000;
        if (!wantFemale && gender == -1) score += 100000;
        if (!wantFemale && gender == 1) score -= 100000;
        if (v.getLocale().getCountry().equals(locale.getCountry())) {
            score += 100;
        }
        return score;
    }

    /** 1 = female voice, -1 = male voice, 0 = unknown. */
    private static int voiceGender(android.speech.tts.Voice v) {
        String name = v.getName() == null ? ""
                : v.getName().toLowerCase(java.util.Locale.ENGLISH);
        String feats = "";
        try {
            if (v.getFeatures() != null) {
                feats = v.getFeatures().toString().toLowerCase(java.util.Locale.ENGLISH);
            }
        } catch (Exception ignored) {}
        String all = name + " " + feats;
        if (all.contains("female") || all.contains("woman")
                || all.contains("feminine")) return 1;
        if (all.contains("male") || all.contains("man voice")
                || all.contains("masculine")) return -1;
        // Known Google TTS voice-id fragments.
        String[] femaleIds = {"x-sfg", "x-tpf", "x-gbb", "x-gbd", "x-bna",
                "x-hia", "x-hid", "x-ene", "x-eng", "x-aud", "x-iog"};
        for (String id : femaleIds) if (name.contains(id)) return 1;
        String[] maleIds = {"x-iom", "x-tpc", "x-gba", "x-gbc", "x-bnb",
                "x-hic", "x-ena", "x-enc", "x-aua", "x-iob"};
        for (String id : maleIds) if (name.contains(id)) return -1;
        return 0;
    }

    /** Spoken reply to a voice command (v4.9.15): only when the
     * "Speak replies aloud" switch in Settings is ON. Typed Chat
     * replies never reach this - they are text-only. Status lines
     * (SOS, errors, notification reading) still use speak() above,
     * so they are not silenced by this switch. */
    private void speakReply(String text) {
        if (!getSharedPreferences("jarvis", MODE_PRIVATE)
                .getBoolean("speak_replies", true)) return;
        speak(text);
    }

    /** The mic heard nothing, or the recognizer failed (v4.9.27): say
     * so out loud instead of going silently dead - silence was the
     * whole complaint. Uses speak(), not speakReply(), so the switch
     * in Settings cannot silence this error feedback. */
    private void notHeard() {
        String msg = getString(R.string.not_heard);
        sendLog("BLACK MASK", msg);
        speak(msg);
    }

    /** TTS voice follows the script of the reply: Bengali, Hindi or English. */
    private static Locale ttsLocaleFor(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return new Locale("bn", "IN");
            if (c >= '\u0900' && c <= '\u097F') return new Locale("hi", "IN");
        }
        return Locale.ENGLISH;
    }

    private String askGemini(String prompt, String apiKey) {
        String fullPrompt = CommandEngine.aiSystemPrompt(this, prompt) + "\n\nUser: " + prompt;
        for (String model : MODELS) {
            try {
                URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/"
                        + model + ":generateContent?key=" + URLEncoder.encode(apiKey, "UTF-8"));
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(30000);
                conn.setDoOutput(true);
                JSONObject body = new JSONObject();
                JSONArray contents = new JSONArray();
                JSONObject content = new JSONObject();
                JSONArray parts = new JSONArray();
                parts.put(new JSONObject().put("text", fullPrompt));
                content.put("parts", parts);
                contents.put(content);
                body.put("contents", contents);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.toString().getBytes("UTF-8"));
                }
                int code = conn.getResponseCode();
                BufferedReader br = new BufferedReader(new InputStreamReader(
                        code == 200 ? conn.getInputStream() : conn.getErrorStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                if (code != 200) continue;
                JSONObject res = new JSONObject(sb.toString());
                return res.getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text").trim();
            } catch (Exception e) {
                // Try the next model.
            }
        }
        return "Sorry, I could not reach Gemini. Check your API key and internet.";
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(locationRecorder);
        try { unregisterReceiver(batteryReceiver); } catch (Exception ignored) {}
        hideFloatMic();
        stopLive();
        if (sensorManager != null && shakeListener != null) {
            sensorManager.unregisterListener(shakeListener);
        }
        if (recognizer != null) recognizer.destroy();
        if (tts != null) tts.shutdown();
        net.shutdownNow();
        super.onDestroy();
    }
}
