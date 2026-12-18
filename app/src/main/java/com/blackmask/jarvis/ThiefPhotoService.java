package com.blackmask.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground host for the thief-photo capture (v4.9.88), camera type
 * so the front camera can open while the screen is locked or the app
 * is in the background, where Android allows. Lives only for the few
 * seconds one capture takes.
 */
public class ThiefPhotoService extends Service {

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String reason = intent != null
                ? intent.getStringExtra("reason") : "unknown";
        if (reason == null) reason = "unknown";
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
                nm.createNotificationChannel(new NotificationChannel(
                        "thief_photo", "Thief photo",
                        NotificationManager.IMPORTANCE_MIN));
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, "thief_photo")
                    : new Notification.Builder(this);
            Notification n = b.setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("Black Mask AI")
                    .setContentText(RingLocGuard.t(this,
                            "Anti-theft check", "অ্যান্টি-থেফট পরীক্ষা",
                            "एंटी-थेफ्ट जाँच"))
                    .build();
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(8802, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            } else {
                startForeground(8802, n);
            }
        } catch (Exception e) {
            // Some phones refuse the camera FGS type from background;
            // still try the capture - the diagnostic line says what
            // happened either way.
            ThiefPhoto.diag(getApplicationContext(),
                    "foreground camera refused, trying anyway (" + reason + ")");
        }
        ThiefPhoto.doCapture(getApplicationContext(), reason, () -> {
            try { stopForeground(true); } catch (Exception ignored) {}
            stopSelf();
        });
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
