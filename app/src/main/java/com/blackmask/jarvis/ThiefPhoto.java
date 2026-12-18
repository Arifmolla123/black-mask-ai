package com.blackmask.jarvis;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Thief photo (v4.9.88): the moment something suspicious happens -
 * wrong anti-theft PIN, wrong App Lock PIN (2nd time), power menu
 * while anti-theft is armed, volume-down held for the force-restart
 * combo - the front camera quietly takes ONE photo immediately,
 * before the phone can be switched off. Not seconds later: the
 * two-button force-off kills the app, so the photo must happen at
 * the first suspicious sign.
 *
 * The photo stays in app-private hidden storage (never the gallery),
 * with time + reason + last location. An SMS (no net needed) warns
 * the trusted number. The photo itself is NEVER auto-sent anywhere -
 * Arif views it on the "চোরের ছবি" page and shares it himself.
 * Only on the triggers above, never continuous; the Settings toggle
 * stops everything.
 */
public final class ThiefPhoto {

    public static final String REASON_WRONG_ANTITHEFT_PIN = "wrong_antitheft_pin";
    public static final String REASON_WRONG_APPLOCK_PIN = "wrong_applock_pin";
    public static final String REASON_POWER_MENU = "power_menu";
    public static final String REASON_VOLUME_HOLD = "volume_hold";

    private static final long COOLDOWN_MS = 30000;      // burst guard
    private static final long SMS_COOLDOWN_MS = 300000; // 5 min
    private static final int MAX_PHOTOS = 20;

    private ThiefPhoto() {}

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getBoolean("thief_photo_on", true);
    }

    public static boolean hasCameraPermission(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static File photoDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "thief_photos");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static List<File> listPhotos(Context ctx) {
        File[] fs = photoDir(ctx).listFiles((dir, name) -> name.endsWith(".jpg"));
        List<File> out = new ArrayList<>();
        if (fs != null) out.addAll(Arrays.asList(fs));
        Collections.sort(out, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    public static String reasonLabel(Context ctx, String reason) {
        if (REASON_WRONG_ANTITHEFT_PIN.equals(reason)) return RingLocGuard.t(ctx,
                "wrong anti-theft PIN", "ভুল অ্যান্টি-থেফট PIN", "गलत एंटी-थेफ्ट PIN");
        if (REASON_WRONG_APPLOCK_PIN.equals(reason)) return RingLocGuard.t(ctx,
                "wrong App Lock PIN", "ভুল অ্যাপ লক PIN", "गलत ऐप लॉक PIN");
        if (REASON_POWER_MENU.equals(reason)) return RingLocGuard.t(ctx,
                "power menu opened", "পাওয়ার মেনু খোলা হয়েছে", "पावर मेनू खोला गया");
        if (REASON_VOLUME_HOLD.equals(reason)) return RingLocGuard.t(ctx,
                "volume button held (force-off try)",
                "ভলিউম বাটন চেপে ধরা (জোর করে বন্ধের চেষ্টা)",
                "वॉल्यूम बटन दबाए रखा (ज़बरदस्ती बंद की कोशिश)");
        return reason;
    }

    /** Entry point from every trigger. Immediate, cooldown-guarded. */
    public static void capture(Context ctx, String reason) {
        try {
            Context app = ctx.getApplicationContext();
            if (!isEnabled(app)) return;
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            if (now - p.getLong("thief_last_capture", 0) < COOLDOWN_MS) return;
            if (!hasCameraPermission(app)) {
                diag(app, "FAILED - camera permission not given (" + reason + ")");
                return;
            }
            p.edit().putLong("thief_last_capture", now).apply();
            // Foreground service (camera type) so capture also works
            // screen-locked / app in background where Android allows.
            Intent svc = new Intent(app, ThiefPhotoService.class);
            svc.putExtra("reason", reason);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(svc);
                } else {
                    app.startService(svc);
                }
            } catch (Exception e) {
                // Background FGS start refused on some phones: try the
                // capture directly in-process (PIN gate is on screen
                // for most triggers, so the camera may still open).
                diag(app, "service start refused, trying directly (" + reason + ")");
                doCapture(app, reason, null);
            }
        } catch (Exception ignored) {}
    }

    interface Done { void run(); }

    /** Camera2 front-camera still, no preview surface, smallest fast
     * JPEG. Retries once if the camera is busy. */
    static void doCapture(final Context app, final String reason, final Done done) {
        final HandlerThread thread = new HandlerThread("thief-photo");
        thread.start();
        final Handler h = new Handler(thread.getLooper());
        final boolean[] finished = {false};
        final Runnable finish = () -> {
            if (finished[0]) return;
            finished[0] = true;
            try { thread.quitSafely(); } catch (Exception ignored) {}
            if (done != null) done.run();
        };
        h.postDelayed(() -> {
            diag(app, "FAILED - camera timeout (" + reason + ")");
            finish.run();
        }, 9000);
        h.post(() -> attempt(app, reason, h, 0, finish));
    }

    private static void attempt(final Context app, final String reason,
                                final Handler h, final int tryNo,
                                final Runnable finish) {
        CameraManager cm = (CameraManager) app.getSystemService(Context.CAMERA_SERVICE);
        if (cm == null) { fail(app, reason, h, tryNo, finish, "no camera service"); return; }
        String camId = null;
        Size size = new Size(640, 480);
        try {
            String fallback = null;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (fallback == null) fallback = id;
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    camId = id;
                    StreamConfigurationMap map =
                            cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    if (map != null) {
                        Size[] sizes = map.getOutputSizes(ImageFormat.JPEG);
                        if (sizes != null && sizes.length > 0) {
                            Size best = null;
                            for (Size s : sizes) {
                                if (s.getWidth() >= 640 && s.getHeight() >= 480
                                        && (best == null || (long) s.getWidth() * s.getHeight()
                                                < (long) best.getWidth() * best.getHeight())) {
                                    best = s;
                                }
                            }
                            if (best == null) {
                                best = sizes[0];
                                for (Size s : sizes) {
                                    if ((long) s.getWidth() * s.getHeight()
                                            < (long) best.getWidth() * best.getHeight()) best = s;
                                }
                            }
                            size = best;
                        }
                    }
                    break;
                }
            }
            if (camId == null) camId = fallback;
        } catch (Exception e) {
            fail(app, reason, h, tryNo, finish, "camera list failed");
            return;
        }
        if (camId == null) { fail(app, reason, h, tryNo, finish, "no camera"); return; }

        final ImageReader reader = ImageReader.newInstance(
                size.getWidth(), size.getHeight(), ImageFormat.JPEG, 2);
        reader.setOnImageAvailableListener(r -> {
            Image img = null;
            try {
                img = r.acquireLatestImage();
                if (img == null) return;
                ByteBuffer buf = img.getPlanes()[0].getBuffer();
                byte[] bytes = new byte[buf.remaining()];
                buf.get(bytes);
                savePhoto(app, reason, bytes);
            } catch (Exception e) {
                diag(app, "FAILED - save error (" + reason + ")");
            } finally {
                if (img != null) img.close();
                try { r.close(); } catch (Exception ignored) {}
                finish.run();
            }
        }, h);

        try {
            cm.openCamera(camId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    try {
                        camera.createCaptureSession(
                                Collections.singletonList(reader.getSurface()),
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(
                                            CameraCaptureSession session) {
                                        try {
                                            CaptureRequest.Builder b = camera.createCaptureRequest(
                                                    CameraDevice.TEMPLATE_STILL_CAPTURE);
                                            b.addTarget(reader.getSurface());
                                            b.set(CaptureRequest.JPEG_QUALITY, (byte) 70);
                                            b.set(CaptureRequest.CONTROL_AF_MODE,
                                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                            b.set(CaptureRequest.CONTROL_AE_MODE,
                                                    CaptureRequest.CONTROL_AE_MODE_ON);
                                            session.capture(b.build(),
                                                    new CameraCaptureSession.CaptureCallback() {
                                                        @Override public void onCaptureFailed(
                                                                CameraCaptureSession s,
                                                                CaptureRequest req,
                                                                android.hardware.camera2.CaptureFailure f) {
                                                            try { camera.close(); } catch (Exception ignored) {}
                                                            fail(app, reason, h, tryNo, finish,
                                                                    "capture failed");
                                                        }
                                                    }, h);
                                        } catch (Exception e) {
                                            try { camera.close(); } catch (Exception ignored) {}
                                            fail(app, reason, h, tryNo, finish, "capture error");
                                        }
                                    }
                                    @Override public void onConfigureFailed(
                                            CameraCaptureSession session) {
                                        try { camera.close(); } catch (Exception ignored) {}
                                        fail(app, reason, h, tryNo, finish, "session failed");
                                    }
                                }, h);
                    } catch (Exception e) {
                        try { camera.close(); } catch (Exception ignored) {}
                        fail(app, reason, h, tryNo, finish, "session error");
                    }
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    try { camera.close(); } catch (Exception ignored) {}
                    fail(app, reason, h, tryNo, finish, "camera disconnected");
                }
                @Override public void onError(CameraDevice camera, int error) {
                    try { camera.close(); } catch (Exception ignored) {}
                    fail(app, reason, h, tryNo, finish, "camera error " + error);
                }
            }, h);
        } catch (SecurityException e) {
            fail(app, reason, h, tryNo, finish, "camera permission blocked");
        } catch (CameraAccessException e) {
            fail(app, reason, h, tryNo, finish, "camera busy");
        } catch (Exception e) {
            fail(app, reason, h, tryNo, finish, "camera open failed");
        }
    }

    private static void fail(Context app, String reason, Handler h,
                             int tryNo, Runnable finish, String why) {
        if (tryNo == 0) {
            h.postDelayed(() -> attempt(app, reason, h, 1, finish), 800);
        } else {
            diag(app, "FAILED - " + why + " (" + reason + ")");
            finish.run();
        }
    }

    private static void savePhoto(Context app, String reason, byte[] bytes) {
        try {
            long now = System.currentTimeMillis();
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(new Date(now));
            File dir = photoDir(app);
            File jpg = new File(dir, stamp + "_" + reason + ".jpg");
            try (FileOutputStream out = new FileOutputStream(jpg)) {
                out.write(bytes);
            }
            String loc = "";
            try { loc = CommandEngine.locationLink(app); } catch (Exception ignored) {}
            File meta = new File(dir, stamp + "_" + reason + ".txt");
            try (FileOutputStream out = new FileOutputStream(meta)) {
                out.write((now + "\n" + reason + "\n" + loc + "\n")
                        .getBytes("UTF-8"));
            }
            prune(app);
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            p.edit().putInt("thief_unseen", p.getInt("thief_unseen", 0) + 1).apply();
            diag(app, "captured ✓ " + reason + " " + stamp);
            sendAlertSms(app, reason, now, loc);
            // WhatsApp route to selected number (v4.9.90): photo +
            // location + time + reason. Queued if net is still off.
            String caption = RingLocGuard.t(app,
                    "Black Mask AI: suspicious try on your phone, thief photo!",
                    "Black Mask AI: তোমার ফোনে সন্দেহজনক চেষ্টা হয়েছে, চোরের ছবি!",
                    "Black Mask AI: आपके फोन पर संदिग्ध कोशिश हुई, चोर की फोटो!")
                    + "\n" + RingLocGuard.t(app, "Reason: ", "কারণ: ", "कारण: ")
                    + reasonLabel(app, reason)
                    + "\n" + RingLocGuard.t(app, "Time: ", "সময়: ", "समय: ")
                    + new SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
                            .format(new Date(now))
                    + (loc == null || loc.isEmpty() ? ""
                            : RingLocGuard.locationLine(app, loc));
            AlertSender.enqueuePhoto(app, jpg, caption);
            if (!isOnline(app)) {
                // Net is off (thief keeps it off): remind once when
                // net comes back. SMS above already went without net.
                p.edit().putBoolean("thief_pending_notify", true).apply();
                watchForNet(app);
            }
        } catch (Exception e) {
            diag(app, "FAILED - save error (" + reason + ")");
        }
    }

    private static void prune(Context app) {
        List<File> photos = listPhotos(app);
        for (int i = MAX_PHOTOS; i < photos.size(); i++) {
            File f = photos.get(i);
            String base = f.getName().replace(".jpg", "");
            new File(photoDir(app), base + ".txt").delete();
            f.delete();
        }
    }

    /** SMS to the trusted number - works with net off. The photo
     * itself is never auto-sent; Arif shares it himself. */
    private static void sendAlertSms(Context app, String reason, long when, String loc) {
        try {
            if (!AlertSender.smsAllowed(app)) return;
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            String num = p.getString("antitheft_num", "");
            if (num.isEmpty()) return;
            long now = System.currentTimeMillis();
            if (now - p.getLong("thief_last_sms", 0) < SMS_COOLDOWN_MS) return;
            p.edit().putLong("thief_last_sms", now).apply();
            String time = new SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
                    .format(new Date(when));
            String msg = RingLocGuard.t(app,
                    "Black Mask AI: suspicious try on your phone, thief photo taken!",
                    "Black Mask AI: তোমার ফোনে সন্দেহজনক চেষ্টা হয়েছে, চোরের ছবি তোলা হয়েছে!",
                    "Black Mask AI: आपके फोन पर संदिग्ध कोशिश हुई, चोर की फोटो ली गई है!")
                    + "\n" + RingLocGuard.t(app, "Reason: ", "কারণ: ", "कारण: ")
                    + reasonLabel(app, reason)
                    + "\n" + RingLocGuard.t(app, "Time: ", "সময়: ", "समय: ") + time
                    + (loc == null || loc.isEmpty() ? ""
                            : RingLocGuard.locationLine(app, loc));
            CommandEngine.sendSmsReported(app, num, msg, "THIEFPHOTO");
        } catch (Exception ignored) {}
    }

    public static boolean isOnline(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            return cap != null && cap.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    /** Internet that actually works (validated), not just a
     * connected Wi-Fi with no internet behind it (v4.9.92). */
    public static boolean isOnlineValidated(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network[] nets = cm.getAllNetworks();
            for (Network n : nets) {
                NetworkCapabilities cap = cm.getNetworkCapabilities(n);
                if (cap != null
                        && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return isOnline(ctx);
        }
    }

    private static ConnectivityManager.NetworkCallback netWatch;

    private static void watchForNet(final Context app) {
        try {
            if (netWatch != null) return;
            ConnectivityManager cm = (ConnectivityManager)
                    app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            netWatch = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    checkNetReminder(app);
                }
            };
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(), netWatch);
        } catch (Exception ignored) {}
    }

    /** Once net is back, one reminder that a thief photo is waiting.
     * Also called on app open and boot. */
    public static void checkNetReminder(Context ctx) {
        AlertSender.trySendQueued(ctx);
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            if (!p.getBoolean("thief_pending_notify", false)) return;
            if (p.getInt("thief_unseen", 0) <= 0) {
                p.edit().putBoolean("thief_pending_notify", false).apply();
                return;
            }
            if (!isOnline(app)) return;
            p.edit().putBoolean("thief_pending_notify", false).apply();
            // Net is back (v4.9.90): tell the trusted number by SMS.
            // The photo itself stays in the app - never auto-sent.
            try {
                String num = p.getString("antitheft_num", "");
                if (!num.isEmpty()) {
                    String loc = "";
                    try { loc = CommandEngine.locationLink(app); } catch (Exception ignored) {}
                    String msg = RingLocGuard.t(app,
                            "Black Mask AI: net is on again, thief photo is waiting in the app.",
                            "Black Mask AI: নেট চালু হয়েছে, চোরের ছবি অ্যাপে আছে।",
                            "Black Mask AI: नेट चालू हो गया है, चोर की फोटो ऐप में है।")
                            + (loc == null || loc.isEmpty() ? ""
                                    : RingLocGuard.locationLine(app, loc));
                    CommandEngine.sendSmsReported(app, num, msg, "THIEFNET");
                }
            } catch (Exception ignored) {}
            NotificationManager nm = (NotificationManager)
                    app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(new NotificationChannel(
                        "thief_photo", "Thief photo",
                        NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(app, ThiefPhotoActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(app, 8801, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(app, "thief_photo")
                    : new Notification.Builder(app);
            b.setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(RingLocGuard.t(app,
                            "Thief photo waiting", "চোরের ছবি আছে", "चोर की फोटो है"))
                    .setContentText(RingLocGuard.t(app,
                            "A suspicious try was photographed. Tap to see.",
                            "সন্দেহজনক চেষ্টার ছবি তোলা হয়েছে। দেখতে চাপ দাও।",
                            "संदिग्ध कोशिश की फोटो ली गई है। देखने के लिए दबाओ।"))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(8801, b.build());
        } catch (Exception ignored) {}
    }

    static void diag(Context app, String msg) {
        try {
            String stamp = new SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(new Date());
            app.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                    .putString("diag_last_thief", stamp + " " + msg).apply();
            JarvisService.logLine(app, "BLACK MASK", "📸 Thief photo check: " + msg);
        } catch (Exception ignored) {}
    }
}
