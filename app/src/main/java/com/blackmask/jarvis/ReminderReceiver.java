package com.blackmask.jarvis;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Fires when a reminder/alarm time arrives (setAlarmClock).
 *
 * v4.9.81 (Arif: "এলার্ম কাজ করছে কিন্তু মনে করানো কাজ করছে না"):
 * the alarm worked because DangerAlarm plays its siren directly
 * here, but a reminder only asked JarvisService to speak - with
 * Live Talk off / app killed that service cold-started and its TTS
 * was not initialised yet, so the words were dropped, on the media
 * stream besides. Now a reminder takes the same direct loud path:
 * ReminderAlert speaks his exact remembered words 3 times on the
 * alarm stream at max volume, screen wake + vibration + full-screen
 * page with Stop / snooze, no Live or service dependency. The
 * foreground service is also nudged purely as a process host.
 */
public class ReminderReceiver extends BroadcastReceiver {
    public static final String ACTION_STOP =
            "com.blackmask.jarvis.REMINDER_STOP";
    public static final String ACTION_SNOOZE =
            "com.blackmask.jarvis.REMINDER_SNOOZE";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            ReminderAlert.stop();
            CommandEngine.diagReminder(context, "stopped by tap");
            return;
        }
        if (ACTION_SNOOZE.equals(action)) {
            ReminderAlert.snooze();
            return;
        }

        // Clean up dated memories whose time already passed
        // (2h grace after the event, v4.9.84).
        try { CommandEngine.pruneExpiredMemories(context); }
        catch (Exception ignored) {}
        String text = intent.getStringExtra("text");
        if (text == null || text.isEmpty()) text = "Reminder!";
        String kind = intent.getStringExtra("kind");
        if (kind == null) kind = "reminder";
        String repeat = intent.getStringExtra("repeat");
        long firedAt = System.currentTimeMillis();

        // Fired state for voice snooze ("আরো ৫ মিনিট") + diagnostics.
        try {
            context.getSharedPreferences("context", Context.MODE_PRIVATE)
                    .edit()
                    .putLong("reminder_fired_at", firedAt)
                    .putString("reminder_fired_what", text)
                    .putString("reminder_fired_kind", kind)
                    .commit();
        } catch (Exception ignored) {}

        // Daily/weekly: arm the next occurrence now.
        if ("daily".equals(repeat) || "weekly".equals(repeat)) {
            long step = "daily".equals(repeat)
                    ? 24L * 3600_000L : 7L * 24L * 3600_000L;
            long base = intent.getLongExtra("when", firedAt);
            long next = base + step;
            while (next <= firedAt) next += step;
            CommandEngine.scheduleReminderStatus(context, next, text,
                    kind, repeat);
        }

        if ("wake".equals(kind) || "timer".equals(kind)) {
            // Internal alarm/timer: the proven siren path, unchanged.
            CommandEngine.diagReminder(context,
                    "alarm fired ✓ siren: " + text);
            DangerAlarm.start(context);
            return;
        }

        // Reminder: loud spoken words, direct - never via Live or
        // the service TTS queue.
        ReminderAlert.start(context, text, kind, firedAt);

        // Process host only: keep the app process alive while it
        // speaks (best effort; speaking does not depend on this).
        try {
            Intent host = new Intent(context, JarvisService.class)
                    .setAction(JarvisService.ACTION_REMINDER_ALERT);
            host.putExtra("text", text);
            host.putExtra("kind", kind);
            host.putExtra("fired_at", firedAt);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(host);
            } else {
                context.startService(host);
            }
        } catch (Exception ignored) {}
    }
}
