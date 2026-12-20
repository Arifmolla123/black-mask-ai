package com.blackmask.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.camera2.CameraManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * Danger alarm (v4.9.72, Arif's request): a separate siren that
 * sounds loudly even when the phone is silent/vibrate - "সাউন্ড
 * অফ থাকলেও জোরে বাজবে". Distinct from the RING ringtone: a
 * generated two-tone siren (700 Hz / 1100 Hz alternating) played
 * on the ALARM stream at max volume, with vibration and a
 * flashlight strobe. No audio file, no new dependency.
 *
 * Triggers: SMS "BLACKMASK ALARM", voice/typed "ডেঞ্জার অ্যালার্ম
 * বাজাও / danger alarm", Tools card tap.
 * Stop: Tools card tap, orb/bubble tap, "থামো", volume button
 * (accessibility key filter), power button (screen-off broadcast),
 * notification Stop, or auto-stop after 2 minutes.
 * DND: bypassed only if notification-policy access was already
 * granted; otherwise vibration + flash still fire.
 */
public class DangerAlarm {
    private static volatile boolean playing = false;
    // Anti-theft mode (v4.9.89, Arif: wrong anti-theft PIN must play
    // the loud dangerous siren): volume/power/orb/voice/notification
    // Stop must NOT silence it - only the correct PIN or a trusted
    // BLACKMASK STOP/UNLOCK SMS (stopAntiTheft) or the 5-min cap.
    private static volatile boolean antiTheftMode = false;
    private static Runnable volumeGuard;
    private static Thread sirenThread;
    private static AudioTrack track;
    private static Handler handler;
    private static Runnable autoStop;
    private static int savedAlarmVolume = -1;
    private static Context appCtx;
    private static long startedAt = 0;
    private static BroadcastReceiver screenOffReceiver;
    private static Thread strobeThread;
    private static volatile boolean strobeOn = false;

    public static boolean isPlaying() { return playing; }
    public static boolean isAntiTheftMode() { return antiTheftMode; }

    public static synchronized void start(Context ctx) {
        // Normal alarm/timer/ring: NEVER anti-theft mode (v4.9.93 -
        // a leaked antiTheftMode made a normal alarm behave like a
        // thief siren: volume/power could not stop it).
        antiTheftMode = false;
        startInternal(ctx, false);
    }

    /** Normal (non-anti-theft) siren sounding right now - a wake
     *  alarm, timer or find-my-phone ring the owner set himself.
     *  While this is true the anti-theft gate must stay out of the
     *  way (v4.9.93): Arif pressing power/volume to deal with his
     *  own alarm brought the anti-theft PIN lock screen and thief
     *  triggers - "উল্টোপাল্টা কাজ হচ্ছে". */
    public static boolean isNormalAlarmActive() {
        return playing && !antiTheftMode;
    }

    /** Wrong anti-theft PIN: same unified siren, thief-proof stop. */
    public static synchronized void startAntiTheft(Context ctx) {
        antiTheftMode = true;
        if (playing) {
            if (handler != null && autoStop != null) {
                handler.removeCallbacks(autoStop);
                autoStop = () -> stopAntiTheft();
                handler.postDelayed(autoStop, 5 * 60 * 1000);
            }
            showNotification();
            startVolumeGuard();
            return;
        }
        startInternal(ctx, true);
    }

    private static synchronized void startInternal(Context ctx, boolean antiTheft) {
        if (playing) return;
        appCtx = ctx.getApplicationContext();
        playing = true;
        startedAt = System.currentTimeMillis();
        if (handler == null) handler = new Handler(Looper.getMainLooper());

        // Alarm stream to max (silent/vibrate modes do not mute the
        // alarm stream), remember the old level to restore after.
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM);
                am.setStreamVolume(AudioManager.STREAM_ALARM,
                        am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            }
        } catch (Exception ignored) {}

        startSiren();
        startVibration();
        startStrobe();
        showNotification();
        registerScreenOff();

        if (antiTheft) startVolumeGuard();
        autoStop = () -> stopAntiTheft();
        handler.postDelayed(autoStop, antiTheft ? 5 * 60 * 1000 : 2 * 60 * 1000);
    }

    /** Thief pressing volume-down gets max volume back within 1s. */
    private static void startVolumeGuard() {
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        if (volumeGuard != null) handler.removeCallbacks(volumeGuard);
        volumeGuard = new Runnable() {
            @Override public void run() {
                if (!playing || !antiTheftMode) return;
                try {
                    AudioManager am = (AudioManager)
                            appCtx.getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) am.setStreamVolume(AudioManager.STREAM_ALARM,
                            am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
                } catch (Exception ignored) {}
                handler.postDelayed(this, 500);
            }
        };
        handler.postDelayed(volumeGuard, 500);
    }

    /** Ordinary stop: refused in anti-theft mode (volume, power,
     * orb, voice, Tools card, notification all land here). */
    public static synchronized void stop() {
        if (antiTheftMode) return;
        stopInternal();
    }

    /** Owner stop: correct PIN, trusted STOP/UNLOCK SMS, time cap. */
    public static synchronized void stopAntiTheft() {
        antiTheftMode = false;
        stopInternal();
    }

    private static synchronized void stopInternal() {
        if (!playing) return;
        playing = false;
        if (handler != null && volumeGuard != null) {
            handler.removeCallbacks(volumeGuard);
        }
        if (handler != null && autoStop != null) handler.removeCallbacks(autoStop);
        try {
            if (track != null) { track.pause(); track.flush(); track.stop(); track.release(); }
        } catch (Exception ignored) {}
        track = null;
        try {
            Vibrator v = (Vibrator) appCtx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.cancel();
        } catch (Exception ignored) {}
        strobeOn = false;
        setTorch(false);
        // Restore the alarm volume the user had before.
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && savedAlarmVolume >= 0) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0);
            }
        } catch (Exception ignored) {}
        savedAlarmVolume = -1;
        try {
            NotificationManager nm = (NotificationManager)
                    appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(4);
        } catch (Exception ignored) {}
        if (screenOffReceiver != null) {
            try { appCtx.unregisterReceiver(screenOffReceiver); } catch (Exception ignored) {}
            screenOffReceiver = null;
        }
    }

    /** Two-tone siren: 0.45s at 700 Hz, 0.45s at 1100 Hz, sine with
     * a little harmonic so it cuts through. Generated sample by
     * sample into a streaming AudioTrack on the alarm stream. */
    private static void startSiren() {
        sirenThread = new Thread(() -> {
            final int rate = 44100;
            try {
                int minBuf = AudioTrack.getMinBufferSize(rate,
                        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                AudioTrack t = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build())
                        .setBufferSizeInBytes(Math.max(minBuf, rate))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
                track = t;
                try { t.setVolume(1.0f); } catch (Exception ignored) {}
                t.play();
                short[] buf = new short[rate / 10]; // 100 ms chunks
                long sample = 0;
                double phase = 0;
                while (playing) {
                    for (int i = 0; i < buf.length; i++, sample++) {
                        double sec = sample / (double) rate;
                        if (antiTheftMode) {
                            // v4.9.91 louder/harsher: fast dual-tone
                            // sweep 620->1480 Hz with harmonics at
                            // near-full amplitude (soft-normalised,
                            // no hard clipping). Speaker hardware
                            // max is still the ceiling.
                            double cyc = (sec % 0.7) / 0.7;
                            double tri = cyc < 0.5 ? cyc * 2 : 2 - cyc * 2;
                            double freq = 620 + 860 * tri;
                            phase += 2 * Math.PI * freq / rate;
                            double v = Math.sin(phase)
                                    + 0.5 * Math.sin(2 * phase)
                                    + 0.25 * Math.sin(3 * phase);
                            buf[i] = (short) (v / 1.75 * 32500);
                        } else {
                            double freq = ((long) (sec / 0.45) % 2 == 0) ? 700 : 1100;
                            double ph = 2 * Math.PI * freq * sec;
                            double v = Math.sin(ph) + 0.35 * Math.sin(2 * ph);
                            buf[i] = (short) (v / 1.35 * 30000);
                        }
                    }
                    if (t.write(buf, 0, buf.length) < 0) break;
                }
            } catch (Exception ignored) {}
        }, "danger-siren");
        sirenThread.setDaemon(true);
        sirenThread.start();
    }

    private static void startVibration() {
        try {
            Vibrator v = (Vibrator) appCtx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            long[] pattern = antiTheftMode
                    ? new long[]{0, 800, 120, 800, 120, 1200, 200}
                    : new long[]{0, 500, 200, 500, 200, 900, 300};
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (antiTheftMode) {
                    int[] amp = {0, 255, 0, 255, 0, 255, 0};
                    v.vibrate(VibrationEffect.createWaveform(
                            pattern, amp, 0));
                } else {
                    v.vibrate(VibrationEffect.createWaveform(pattern, 0));
                }
            } else {
                v.vibrate(pattern, 0);
            }
        } catch (Exception ignored) {}
    }

    /** Flashlight strobe (best effort); also used by RING. */
    public static void startStrobe() { startStrobe(null); }

    public static void startStrobe(Context ctx) {
        if (ctx != null && appCtx == null) appCtx = ctx.getApplicationContext();
        if (strobeOn) return;
        strobeOn = true;
        strobeThread = new Thread(() -> {
            boolean on = false;
            while (strobeOn) {
                on = !on;
                setTorch(on);
                try { Thread.sleep(antiTheftMode ? 160 : 280); } catch (Exception ignored) { break; }
            }
            setTorch(false);
        }, "danger-strobe");
        strobeThread.setDaemon(true);
        strobeThread.start();
    }

    public static void stopStrobe() {
        strobeOn = false;
        setTorch(false);
    }

    private static void setTorch(boolean on) {
        try {
            if (appCtx == null) return;
            CameraManager cm = (CameraManager) appCtx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return;
            for (String id : cm.getCameraIdList()) {
                Boolean flash = cm.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (flash != null && flash) {
                    cm.setTorchMode(id, on);
                    return;
                }
            }
        } catch (Exception ignored) {}
    }

    /** Power-button stop: pressing power turns the screen off. A
     * short grace period ignores the screen state right at start
     * (the alarm may start with the screen already off). */
    private static void registerScreenOff() {
        try {
            screenOffReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    // Power short-press must not silence anti-theft.
                    if (playing && !antiTheftMode
                            && System.currentTimeMillis() - startedAt > 3000) stop();
                }
            };
            appCtx.registerReceiver(screenOffReceiver,
                    new IntentFilter(Intent.ACTION_SCREEN_OFF));
        } catch (Exception ignored) {}
    }

    /** High-importance notification over the lock screen, with Stop.
     * Wakes the screen via full-screen intent where allowed. */
    private static void showNotification() {
        try {
            NotificationManager nm = (NotificationManager)
                    appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        "danger_alarm_channel", "Danger Alarm",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setBypassDnd(nm.isNotificationPolicyAccessGranted());
                nm.createNotificationChannel(ch);
            }
            Intent stop = new Intent(appCtx, JarvisService.class)
                    .setAction(JarvisService.ACTION_STOP_ALARM);
            PendingIntent stopPi = PendingIntent.getService(appCtx, 4, stop,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent open = new Intent(appCtx, MainActivity.class);
            PendingIntent openPi = PendingIntent.getActivity(appCtx, 4, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(appCtx, "danger_alarm_channel")
                    : new Notification.Builder(appCtx);
            b.setContentTitle(RingLocGuard.t(appCtx,
                            "🚨 Loud alarm / Ring", "🚨 জোরে অ্যালার্ম / Ring", "🚨 ज़ोर का अलार्म / Ring"))
                    .setContentText(antiTheftMode
                            ? RingLocGuard.t(appCtx,
                                    "Wrong PIN! Only the correct PIN stops this.",
                                    "ভুল PIN! শুধু সঠিক PIN দিলেই থামবে।",
                                    "गलत PIN! सिर्फ सही PIN से रुकेगा।")
                            : RingLocGuard.t(appCtx,
                                    "Tap Stop to silence it.",
                                    "থামাতে Stop চাপো।",
                                    "रोकने के लिए Stop दबाएँ।"))
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setFullScreenIntent(openPi, true)
                    .setContentIntent(openPi)
                    .setOngoing(true);
            if (!antiTheftMode) {
                b.addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_delete, "Stop", stopPi).build());
            } else {
                // v4.9.91 owner control: stops the auto-tap jobs at
                // once (Arif could not do anything while it tapped).
                // The siren itself still needs the correct PIN.
                b.addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_delete,
                        RingLocGuard.t(appCtx, "Stop taps",
                                "ট্যাপ থামাও", "टैप रोको"), stopPi).build());
            }
            nm.notify(4, b.build());
            // Wake the screen so the alarm is seen, not just heard.
            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP, "blackmask:alarm");
                wl.acquire(10000);
            }
        } catch (Exception ignored) {}
    }
}
