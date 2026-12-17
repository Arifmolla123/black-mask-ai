package com.blackmask.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Fires when a reminder time arrives - shows a notification
 * with the reminder text.
 */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String text = intent.getStringExtra("text");
        if (text == null || text.isEmpty()) text = "Reminder!";
        String kind = intent.getStringExtra("kind");
        String repeat = intent.getStringExtra("repeat");
        // Fired state for voice snooze ("আরো ৫ মিনিট") + diagnostics.
        try {
            context.getSharedPreferences("context", Context.MODE_PRIVATE)
                    .edit()
                    .putLong("reminder_fired_at", System.currentTimeMillis())
                    .putString("reminder_fired_what", text)
                    .putString("reminder_fired_kind",
                            kind == null ? "reminder" : kind)
                    .apply();
            CommandEngine.diagReminder(context, "fired ✓ " + text);
        } catch (Exception ignored) {}
        // Daily/weekly: arm the next occurrence now.
        if ("daily".equals(repeat) || "weekly".equals(repeat)) {
            long step = "daily".equals(repeat)
                    ? 24L * 3600_000L : 7L * 24L * 3600_000L;
            long base = intent.getLongExtra("when",
                    System.currentTimeMillis());
            long next = base + step;
            while (next <= System.currentTimeMillis()) next += step;
            CommandEngine.scheduleReminderStatus(context, next, text,
                    kind == null ? "reminder" : kind, repeat);
        }
        if ("wake".equals(kind) || "timer".equals(kind)) {
            // Internal alarm/timer (v4.9.75): Black Mask AI's own
            // siren, never the phone Clock app.
            DangerAlarm.start(context);
        }

        // Speak it too (v4.9.75): the alarm wakes the app even if
        // Live Talk / the app was closed, and Arif hears the event
        // in the selected app language, not only a notification.
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) pm.newWakeLock(
                    android.os.PowerManager.PARTIAL_WAKE_LOCK,
                    "blackmask:reminder").acquire(60_000L);
        } catch (Exception ignored) {}
        try {
            String appLang = context.getSharedPreferences("jarvis",
                    Context.MODE_PRIVATE).getString("app_lang", "en");
            String spoken = "bn".equals(appLang)
                    ? "মনে করিয়ে দিচ্ছি: " + text
                    : "hi".equals(appLang)
                    ? "याद दिला रहा हूँ: " + text
                    : "Reminder: " + text;
            java.util.ArrayList<String> chunks = new java.util.ArrayList<>();
            chunks.add(spoken);
            JarvisService.logLine(context, "BLACK MASK", spoken);
            JarvisService.speakQueued(context, chunks);
        } catch (Exception ignored) {}

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    "reminders", "Reminders", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Black Mask AI reminders");
            nm.createNotificationChannel(ch);
        }

        Intent open = new Intent(context, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
                context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(context, "reminders");
        } else {
            b = new Notification.Builder(context);
        }
        Notification n = b.setContentTitle("⏰ Reminder — Black Mask AI")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .build();
        nm.notify((int) (System.currentTimeMillis() % 100000), n);
    }
}
