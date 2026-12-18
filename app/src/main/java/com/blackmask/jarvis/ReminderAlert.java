package com.blackmask.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.Locale;
import java.util.Set;

/**
 * Loud reminder speaker (v4.9.81, Arif: "এলার্ম কাজ করছে কিন্তু মনে
 * করানো কাজ করছে না, লাইভ talk off থাকলেও যেনো কাজ করবে এবং জোরে
 * বলবে আমি যেটা বলেছিলাম মনে রাখতে").
 *
 * Why reminders were silent where the alarm worked: the alarm is a
 * generated siren played immediately by DangerAlarm, but a reminder
 * only asked JarvisService to speak. With Live Talk off / the app
 * killed, that service cold-starts, its TextToSpeech is created
 * asynchronously, and speakQueue fired ~1.1s later - before onInit -
 * so the utterance was dropped. It also used the media stream, so a
 * low media volume made it inaudible even when it did speak.
 *
 * This class is the SAME proven loud path as the alarm, standalone:
 * no Live, no JarvisService TTS. Own TextToSpeech, speaks only after
 * onInit SUCCESS, on the ALARM stream at max volume (restored
 * after), his exact remembered words 3 times in the pinned female
 * voice, vibration, screen wake, full-screen notification with
 * Stop / "আরো ৫ মিনিট" snooze. If TTS itself fails, the danger
 * siren sounds instead so it is never silent.
 */
public class ReminderAlert {
    public static final int NOTIF_ID = 5;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static Context appCtx;
    private static TextToSpeech tts;
    private static String activeKey = "";
    private static String activeText = "";
    private static String activeKind = "reminder";
    private static int savedAlarmVolume = -1;
    private static boolean speaking = false;
    private static Runnable timeout;

    public static boolean isSpeaking() { return speaking; }
    public static String activeText() { return activeText; }

    /** Idempotent per firing: receiver, foreground-service host and
     *  the full-screen activity may all call this for one reminder;
     *  only the first starts speaking. */
    public static synchronized void start(Context ctx, String text,
                                          String kind, long firedAt) {
        String key = firedAt + "|" + text;
        // Same reminder via receiver + service host + full-screen
        // page: ONE speaker. Text match alone is enough - the
        // page may read a stale fired_at and a different key used
        // to restart a second TTS over the first (v4.9.85).
        if (speaking && text != null && text.equals(activeText)) return;
        stopInternal(false);
        appCtx = ctx.getApplicationContext();
        activeKey = key;
        activeText = text == null || text.isEmpty() ? "Reminder" : text;
        activeKind = kind == null ? "reminder" : kind;
        speaking = true;
        // Claim the single speaker: flush service TTS, pause Live.
        JarvisService.onReminderAlertStart();
        wakeScreen();
        maxAlarmVolume();
        startVibration();
        showNotification();

        final String spoken = spokenLine(appCtx, activeText);
        CommandEngine.diagReminder(appCtx,
                "fired ✓ speaking loudly: " + spoken);
        JarvisService.logLine(appCtx, "BLACK MASK", spoken);

        // Own TTS; speak ONLY after init succeeds (the old race).
        try {
            tts = new TextToSpeech(appCtx, status -> {
                if (status != TextToSpeech.SUCCESS) {
                    failToSiren("TTS init failed");
                    return;
                }
                synchronized (ReminderAlert.class) {
                    if (!speaking || tts == null) return;
                    Locale loc = localeFor(appCtx, spoken);
                    tts.setLanguage(loc);
                    applyPinnedVoice(loc);
                    tts.setSpeechRate(1.0f);
                    tts.setOnUtteranceProgressListener(
                            new UtteranceProgressListener() {
                        @Override public void onStart(String id) {}
                        @Override public void onDone(String id) {
                            if ("reminder_3".equals(id)) {
                                CommandEngine.diagReminder(appCtx,
                                        "spoken ✓ x3 loudly: " + spoken);
                                stopInternal(true);
                            }
                        }
                        @Override public void onError(String id) {
                            failToSiren("TTS error " + id);
                        }
                        @Override public void onStop(String id,
                                                     boolean interrupted) {}
                    });
                    Bundle params = new Bundle();
                    params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM,
                            AudioManager.STREAM_ALARM);
                    params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME,
                            1.0f);
                    for (int i = 1; i <= 3; i++) {
                        int r = tts.speak(spoken,
                                i == 1 ? TextToSpeech.QUEUE_FLUSH
                                        : TextToSpeech.QUEUE_ADD,
                                params, "reminder_" + i);
                        if (r == TextToSpeech.ERROR && i == 1) {
                            failToSiren("TTS speak rejected");
                            return;
                        }
                    }
                }
            });
        } catch (Exception e) {
            failToSiren("TTS exception");
            return;
        }
        // Safety: never leave volume maxed / vibration running.
        timeout = () -> stopInternal(true);
        handler.postDelayed(timeout, 90_000L);
    }

    public static synchronized void stop() { stopInternal(true); }

    /** Snooze from notification/activity: stop now, re-arm +5 min. */
    public static synchronized void snooze() {
        if (appCtx == null) return;
        String what = activeText;
        String kind = activeKind;
        stopInternal(true);
        long when = System.currentTimeMillis() + 5 * 60_000L;
        int st = CommandEngine.scheduleReminderStatus(appCtx, when,
                what, kind, "");
        CommandEngine.diagReminder(appCtx, st > 0
                ? "snoozed 5 min: " + what : "snooze FAILED: " + what);
    }

    private static synchronized void failToSiren(String why) {
        if (!speaking) return;
        CommandEngine.diagReminder(appCtx,
                "voice FAILED (" + why + ") - siren instead: "
                        + activeText);
        stopInternal(true);
        DangerAlarm.start(appCtx);
    }

    private static synchronized void stopInternal(boolean cancelNotif) {
        boolean wasSpeaking = speaking;
        speaking = false;
        if (wasSpeaking) JarvisService.onReminderAlertEnd();
        activeKey = "";
        if (timeout != null) {
            handler.removeCallbacks(timeout);
            timeout = null;
        }
        try {
            if (tts != null) { tts.stop(); tts.shutdown(); }
        } catch (Exception ignored) {}
        tts = null;
        try {
            if (appCtx != null) {
                Vibrator v = (Vibrator) appCtx.getSystemService(
                        Context.VIBRATOR_SERVICE);
                if (v != null) v.cancel();
            }
        } catch (Exception ignored) {}
        restoreAlarmVolume();
        if (cancelNotif && appCtx != null) {
            try {
                NotificationManager nm = (NotificationManager) appCtx
                        .getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(NOTIF_ID);
            } catch (Exception ignored) {}
        }
    }

    private static String spokenLine(Context ctx, String text) {
        String appLang = ctx.getSharedPreferences("jarvis",
                Context.MODE_PRIVATE).getString("app_lang", "en");
        if ("bn".equals(appLang)) return "মনে করিয়ে দিচ্ছি: " + text;
        if ("hi".equals(appLang)) return "याद दिला रहा हूँ: " + text;
        return "Reminder: " + text;
    }

    private static Locale localeFor(Context ctx, String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x0980 && c <= 0x09FF) return new Locale("bn", "IN");
            if (c >= 0x0900 && c <= 0x097F) return new Locale("hi", "IN");
        }
        String appLang = ctx.getSharedPreferences("jarvis",
                Context.MODE_PRIVATE).getString("app_lang", "en");
        if ("bn".equals(appLang)) return new Locale("bn", "IN");
        if ("hi".equals(appLang)) return new Locale("hi", "IN");
        return Locale.ENGLISH;
    }

    /** Same pinned female voice as JarvisService (v4.9.79/85):
     *  pinned voice first, VERIFY setVoice actually succeeded
     *  (the old code did not check, so a failed pin silently fell
     *  back to the default female voice - "অন্য ভয়েসের মেয়ে"),
     *  then ranked candidates until one sets; re-pin the winner.
     *  Same pitch/rate as the service voice. */
    private static void applyPinnedVoice(Locale loc) {
        try {
            boolean wantFemale = appCtx.getSharedPreferences("jarvis",
                    Context.MODE_PRIVATE).getBoolean("voice_female", true);
            String lang = loc.getLanguage();
            String pinKey = "voice_pinned_" + lang
                    + (wantFemale ? "_female" : "_male");
            String pinned = appCtx.getSharedPreferences("jarvis",
                    Context.MODE_PRIVATE).getString(pinKey, "");
            Set<Voice> voices = tts.getVoices();
            if (voices == null) return;
            java.util.List<Voice> cands = new java.util.ArrayList<>();
            for (Voice v : voices) {
                if (v.getLocale().getLanguage().equals(lang)) cands.add(v);
            }
            if (cands.isEmpty()) return;
            cands.sort((a, b) -> voiceRank(b, wantFemale)
                    - voiceRank(a, wantFemale));
            Voice chosen = null;
            for (Voice v : cands) {
                if (v.getName().equals(pinned)
                        && tts.setVoice(v) == TextToSpeech.SUCCESS) {
                    chosen = v;
                    break;
                }
            }
            if (chosen == null) {
                for (Voice v : cands) {
                    if (tts.setVoice(v) == TextToSpeech.SUCCESS) {
                        chosen = v;
                        break;
                    }
                }
                if (chosen != null) {
                    appCtx.getSharedPreferences("jarvis",
                            Context.MODE_PRIVATE).edit()
                            .putString(pinKey, chosen.getName()).apply();
                }
            }
            boolean genderOk = chosen != null
                    && (wantFemale ? isFemaleVoice(chosen)
                                   : isMaleVoice(chosen));
            tts.setPitch(genderOk ? 1.0f : (wantFemale ? 1.35f : 0.85f));
            tts.setSpeechRate(1.0f);
        } catch (Exception ignored) {}
    }

    private static boolean isFemaleVoice(Voice v) {
        String n = v.getName().toLowerCase(Locale.ENGLISH);
        if (n.contains("female") || n.contains("woman")) return true;
        for (String id : new String[]{"x-sfg", "x-tpf", "x-gbb",
                "x-gbd", "x-bna", "x-hia", "x-hid", "x-ene", "x-eng",
                "x-aud", "x-iog"}) {
            if (n.contains(id)) return true;
        }
        return false;
    }

    private static boolean isMaleVoice(Voice v) {
        String n = v.getName().toLowerCase(Locale.ENGLISH);
        if (n.contains("male") || n.contains("man voice")) return true;
        for (String id : new String[]{"x-iom", "x-tpc", "x-gba",
                "x-gbc", "x-bnb", "x-hic", "x-ena", "x-enc", "x-aua",
                "x-iob"}) {
            if (n.contains(id)) return true;
        }
        return false;
    }

    private static int voiceRank(Voice v, boolean wantFemale) {
        int score = v.getQuality();
        if (!v.isNetworkConnectionRequired()) score += 1000;
        if (wantFemale && isFemaleVoice(v)) score += 100000;
        if (wantFemale && isMaleVoice(v)) score -= 100000;
        if (!wantFemale && isMaleVoice(v)) score += 100000;
        if (!wantFemale && isFemaleVoice(v)) score -= 100000;
        return score;
    }

    private static void wakeScreen() {
        try {
            PowerManager pm = (PowerManager) appCtx.getSystemService(
                    Context.POWER_SERVICE);
            if (pm == null) return;
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                            | PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.ON_AFTER_RELEASE,
                    "blackmask:reminder-alert");
            wl.acquire(60_000L);
        } catch (Exception ignored) {}
    }

    private static void maxAlarmVolume() {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(
                    Context.AUDIO_SERVICE);
            if (am != null) {
                savedAlarmVolume =
                        am.getStreamVolume(AudioManager.STREAM_ALARM);
                am.setStreamVolume(AudioManager.STREAM_ALARM,
                        am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            }
        } catch (Exception ignored) {}
    }

    private static void restoreAlarmVolume() {
        try {
            if (appCtx != null && savedAlarmVolume >= 0) {
                AudioManager am = (AudioManager) appCtx.getSystemService(
                        Context.AUDIO_SERVICE);
                if (am != null) am.setStreamVolume(
                        AudioManager.STREAM_ALARM, savedAlarmVolume, 0);
            }
        } catch (Exception ignored) {}
        savedAlarmVolume = -1;
    }

    private static void startVibration() {
        try {
            Vibrator v = (Vibrator) appCtx.getSystemService(
                    Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            long[] pattern = {0, 600, 250, 600, 250, 900, 400};
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, 0));
            } else {
                v.vibrate(pattern, 0);
            }
        } catch (Exception ignored) {}
    }

    /** Full-screen notification over the lock screen (USE_FULL_SCREEN
     *  _INTENT already declared) with Stop + snooze actions. */
    private static void showNotification() {
        try {
            NotificationManager nm = (NotificationManager) appCtx
                    .getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        "reminders", "Reminders",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("Black Mask AI reminders");
                ch.enableVibration(true);
                nm.createNotificationChannel(ch);
            }
            Intent full = new Intent(appCtx, ReminderAlertActivity.class);
            full.putExtra("text", activeText);
            full.putExtra("kind", activeKind);
            try {
                full.putExtra("fired_at", Long.parseLong(
                        activeKey.split("\\|")[0]));
            } catch (Exception ignored) {}
            full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent fullPi = PendingIntent.getActivity(appCtx, 51,
                    full, PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Intent stop = new Intent(appCtx, ReminderReceiver.class)
                    .setAction(ReminderReceiver.ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getBroadcast(appCtx, 52,
                    stop, PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Intent snooze = new Intent(appCtx, ReminderReceiver.class)
                    .setAction(ReminderReceiver.ACTION_SNOOZE);
            PendingIntent snoozePi = PendingIntent.getBroadcast(appCtx, 53,
                    snooze, PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT
                    >= Build.VERSION_CODES.O
                    ? new Notification.Builder(appCtx, "reminders")
                    : new Notification.Builder(appCtx);
            b.setContentTitle(RingLocGuard.t(appCtx,
                            "⏰ Reminder — Black Mask AI",
                            "⏰ মনে করানো — Black Mask AI",
                            "⏰ याद दिलाना — Black Mask AI"))
                    .setContentText(activeText)
                    .setStyle(new Notification.BigTextStyle()
                            .bigText(activeText))
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setFullScreenIntent(fullPi, true)
                    .setContentIntent(fullPi)
                    .addAction(new Notification.Action.Builder(
                            android.R.drawable.ic_delete,
                            RingLocGuard.t(appCtx, "Stop", "থামাও", "रोकें"),
                            stopPi).build())
                    .addAction(new Notification.Action.Builder(
                            android.R.drawable.ic_lock_idle_alarm,
                            RingLocGuard.t(appCtx, "Snooze 5 min",
                                    "আরো ৫ মিনিট", "5 मिनट बाद"),
                            snoozePi).build())
                    .setOngoing(true)
                    .setAutoCancel(false);
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {}
    }
}
