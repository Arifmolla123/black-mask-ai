package com.blackmask.jarvis;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Starts Black Mask AI when the phone boots, so the assistant is
 * always running in the background without opening the app.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)
                || "android.intent.action.QUICKBOOT_POWERON".equals(a)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            // Morning briefing again after a reboot, if it was on.
            if (context.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getBoolean("briefing", false)) {
                CommandEngine.setMorningBriefing(context, true);
            }
            // Scheduled plans (v4.9.73) survive reboot / app update.
            BrainAdvance.rearmAll(context);
            // Reminders/alarms too (v4.9.80: they died on reboot).
            BrainAdvance.rearmReminders(context);
            // Anti-theft (v4.9.7): after a restart the phone comes back
            // locked - quietly send its location to the trusted number.
            // (Not after an app update - that is not a restart.)
            if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
                CommandEngine.sendAntiTheftBootSms(context);
            }
            // Thief photo (v4.9.88): if one was taken while net was
            // off, remind once now that the phone is back.
            ThiefPhoto.checkNetReminder(context);
            Intent service = new Intent(context, JarvisService.class);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(service);
                } else {
                    context.startService(service);
                }
            } catch (Exception ignored) {}
        }
    }
}
