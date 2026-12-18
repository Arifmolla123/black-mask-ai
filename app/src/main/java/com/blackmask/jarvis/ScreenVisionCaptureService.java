package com.blackmask.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.nio.ByteBuffer;

/**
 * Grabs ONE screen frame via MediaProjection for screen seeing
 * (v4.9.87 fallback), hands it to ScreenVision in memory and
 * stops immediately. Nothing is recorded or saved.
 */
public class ScreenVisionCaptureService extends Service {
    private static final String CHANNEL = "blackmask_vision";
    private static final int NOTIF_ID = 78;

    private MediaProjection projection;
    private VirtualDisplay vdisplay;
    private ImageReader reader;
    private boolean delivered = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !intent.hasExtra("data")) {
            fail();
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIF_ID, buildNotification());
            int code = intent.getIntExtra("code", 0);
            Intent data = intent.getParcelableExtra("data");
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) { fail(); return START_NOT_STICKY; }
            // Android 14+ requires a callback before createVirtualDisplay.
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { }
            }, handler);

            DisplayMetrics dm = new DisplayMetrics();
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            wm.getDefaultDisplay().getMetrics(dm);
            int w = Math.max(1, dm.widthPixels / 2);
            int h = Math.max(1, dm.heightPixels / 2);
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            vdisplay = projection.createVirtualDisplay("BlackMaskVision",
                    w, h, dm.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, handler);
            // Let the consent box/activity disappear so the frame is
            // the app he was looking at, then take the latest image.
            handler.postDelayed(this::grab, 700);
            handler.postDelayed(() -> { if (!delivered) fail(); }, 6000);
        } catch (Exception e) {
            fail();
        }
        return START_NOT_STICKY;
    }

    private void grab() {
        if (delivered || reader == null) return;
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) {
                handler.postDelayed(this::grab, 300);
                return;
            }
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * image.getWidth();
            Bitmap padded = Bitmap.createBitmap(
                    image.getWidth() + rowPadding / pixelStride,
                    image.getHeight(), Bitmap.Config.ARGB_8888);
            padded.copyPixelsFromBuffer(buffer);
            Bitmap out = Bitmap.createBitmap(padded, 0, 0,
                    image.getWidth(), image.getHeight());
            if (out != padded) padded.recycle();
            delivered = true;
            ScreenVision.onCaptureResult(out);
        } catch (Exception e) {
            fail();
            return;
        } finally {
            if (image != null) { try { image.close(); } catch (Exception ignored) {} }
        }
        cleanup();
        stopSelf();
    }

    private void fail() {
        if (!delivered) {
            delivered = true;
            ScreenVision.onCaptureResult(null);
        }
        cleanup();
        stopSelf();
    }

    private void cleanup() {
        try { if (vdisplay != null) vdisplay.release(); } catch (Exception ignored) {}
        vdisplay = null;
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        reader = null;
        try { if (projection != null) projection.stop(); } catch (Exception ignored) {}
        projection = null;
        try { stopForeground(true); } catch (Exception ignored) {}
    }

    private Notification buildNotification() {
        NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "Black Mask screen seeing",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return b.setContentTitle("Black Mask AI")
                .setContentText("Looking at the screen…")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
