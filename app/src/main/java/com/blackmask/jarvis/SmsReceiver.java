package com.blackmask.jarvis;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.telephony.SmsManager;
import android.telephony.SmsMessage;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SMS automation (each has an on/off toggle in Settings, AUTOMATION):
 * - "BLACKMASK RING" -> ring loudly 60s (find my phone)
 * - "BLACKMASK LOC" -> reply with a Google Maps link (find my phone's location)
 * - "BLACKMASK ALARM" -> danger siren, loud even when silent (v4.9.72)
 * Parsing is tolerant (BLACK MASK RING, extra spaces/text) and the
 * work is handed to the FOREGROUND service: running it inside the
 * broadcast let Oppo/MIUI kill the process, and plain startService
 * from the background throws on Android 8+ (v4.9.72).
 * - "BLACKMASK SCROLL DOWN/UP" -> scroll the screen (from another phone)
 * - Any SMS with an OTP -> copy it to the clipboard + notify
 */
public class SmsReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        Bundle bundle = intent.getExtras();
        if (bundle == null) return;
        try {
            Object[] pdus = (Object[]) bundle.get("pdus");
            if (pdus == null) return;
            String format = bundle.getString("format");
            StringBuilder body = new StringBuilder();
            String sender = null;
            for (Object pdu : pdus) {
                SmsMessage msg;
                if (format != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    msg = SmsMessage.createFromPdu((byte[]) pdu, format);
                } else {
                    msg = SmsMessage.createFromPdu((byte[]) pdu);
                }
                if (msg == null) continue;
                if (sender == null) sender = msg.getOriginatingAddress();
                if (msg.getMessageBody() != null) body.append(msg.getMessageBody());
            }
            String text = body.toString();
            String low = text.toLowerCase(Locale.ENGLISH);
            SharedPreferences p = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            // Remember the last SMS that arrived (Settings shows it). This tells
            // the user whether the SMS even reaches the app - if it never updates,
            // the SMS permission is off or the phone blocks the app in background.
            try {
                p.edit().putLong("last_sms_time", System.currentTimeMillis())
                        .putString("last_sms_from", sender != null ? sender : "")
                        .putBoolean("last_sms_blackmask", low.contains("blackmask")).apply();
            } catch (Exception ignored) {}
            String cmd = RingLocGuard.parseCommand(text);
            if ("ring".equals(cmd)) {
                NetworkAutoOn.trigger(context, "sms_ring");
                if (p.getBoolean("auto_ring", true)) {
                    startViaService(context, JarvisService.ACTION_RING, sender, "RING");
                } else {
                    RingLocGuard.record(context, "RING", "received, but RING toggle is off");
                }
                return;
            }
            if ("alarm".equals(cmd)) {
                NetworkAutoOn.trigger(context, "sms_alarm");
                if (p.getBoolean("auto_alarm", true)) {
                    startViaService(context, JarvisService.ACTION_ALARM, sender, "ALARM");
                } else {
                    RingLocGuard.record(context, "ALARM", "received, but ALARM toggle is off");
                }
                return;
            }
            if ("loc".equals(cmd)) {
                NetworkAutoOn.trigger(context, "sms_loc");
                if (p.getBoolean("auto_loc", true) && sender != null) {
                    sendLocation(context, sender);
                } else {
                    RingLocGuard.record(context, "LOC", "received, but LOC toggle is off");
                }
                return;
            }
            if ("scroll".equals(cmd)) {
                if (low.contains("up")) BlackMaskAccessibilityService.doGlobal("scroll_up");
                else BlackMaskAccessibilityService.doGlobal("scroll_down");
                return;
            }
            // Anti-theft (v4.9.8): "BLACKMASK UNLOCK" from the trusted number
            // unlocks the phone for 5 minutes (forgot PIN). "BLACKMASK STOP"
            // silences the anti-theft ring (and RING / danger alarm).
            if ("unlock".equals(cmd)) {
                CommandEngine.remoteUnlock(context, sender);
                return;
            }
            if ("stop".equals(cmd)) {
                CommandEngine.stopRingIfTrusted(context, sender);
                if (CommandEngine.isTrustedSender(context, sender)) DangerAlarm.stopAntiTheft();
                return;
            }
            // OTP auto-copy.
            if (p.getBoolean("auto_otp", true)) {
                String otp = findOtp(text);
                if (otp != null) {
                    ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("OTP", otp));
                    notifyOtp(context, otp, sender);
                }
            }
        } catch (Exception ignored) {}
    }

    /** A 4-6 digit code in a message that mentions OTP / verification / code. */
    private String findOtp(String text) {
        String low = text.toLowerCase(Locale.ENGLISH);
        if (!low.contains("otp") && !low.contains("verification") && !low.contains("code")) return null;
        Matcher m = Pattern.compile("\\b(\\d{4,6})\\b").matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** Hand RING/ALARM to the foreground service so Oppo/MIUI cannot
     * kill the process mid-ring. If the service cannot start at all
     * (force-stopped app), do it here as a last resort. */
    private void startViaService(Context context, String action, String sender, String tag) {
        try {
            Intent i = new Intent(context, JarvisService.class)
                    .setAction(action)
                    .putExtra("cmd_from", sender);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
            RingLocGuard.record(context, tag, "received, handed to service");
            return;
        } catch (Exception e) {
            RingLocGuard.record(context, tag, "service start failed: " + e.getClass().getSimpleName());
        }
        try {
            if (JarvisService.ACTION_ALARM.equals(action)) DangerAlarm.start(context);
            else CommandEngine.startRing(context);
            if (sender != null) {
                CommandEngine.sendSmsReported(context, sender,
                        JarvisService.ACTION_ALARM.equals(action)
                                ? RingLocGuard.alarmConfirmSms(context)
                                : RingLocGuard.ringConfirmSms(context), tag);
            }
        } catch (Exception ignored) {}
    }

    /** Reply to the sender with the phone's location as a Maps link.
     * Handed to the foreground service (startForegroundService -
     * plain startService from a background broadcast throws on
     * Android 8+, which is why LOC silently failed on Oppo): a fresh
     * GPS fix can take up to 15s, longer than a broadcast may run.
     * If the service cannot start, reply at once with the saved
     * place. The reply ALWAYS goes out, in the selected language. */
    private void sendLocation(Context context, String to) {
        try {
            Intent i = new Intent(context, JarvisService.class)
                    .setAction(JarvisService.ACTION_SEND_LOCATION)
                    .putExtra("loc_to", to);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
            RingLocGuard.record(context, "LOC", "received, handed to service");
            return;
        } catch (Exception e) {
            RingLocGuard.record(context, "LOC", "service start failed: " + e.getClass().getSimpleName());
        }
        try {
            String loc = CommandEngine.locationLink(context);
            boolean ok = CommandEngine.sendSmsReported(context, to,
                    RingLocGuard.locSms(context, loc, null), "LOC");
            RingLocGuard.record(context, "LOC",
                    ok ? "reply SMS sent (fallback)" : "reply SMS failed - SEND_SMS permission?");
        } catch (Exception ignored) {}
    }

    private void notifyOtp(Context context, String otp, String sender) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(new NotificationChannel("jarvis_channel", "Black Mask AI", NotificationManager.IMPORTANCE_DEFAULT));
                b = new Notification.Builder(context, "jarvis_channel");
            } else {
                b = new Notification.Builder(context);
            }
            b.setContentTitle("OTP copied: " + otp)
                    .setContentText(sender != null ? "From " + sender : "OTP copied to clipboard")
                    .setSmallIcon(android.R.drawable.ic_dialog_info);
            nm.notify(1001, b.build());
        } catch (Exception ignored) {}
    }
}
