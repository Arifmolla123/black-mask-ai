package com.blackmask.jarvis;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

/**
 * One-shot screen capture consent (v4.9.87 fallback for screen
 * seeing when the accessibility screenshot is unavailable - older
 * Android or a refused capture). Android shows its "Start now"
 * box; on his tap, ScreenVisionCaptureService grabs ONE frame and
 * stops. The picture is never saved.
 */
public class ScreenVisionCaptureActivity extends Activity {
    private static final int REQ_CAPTURE = 9002;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } catch (Exception e) {
            ScreenVision.onCaptureResult(null);
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAPTURE && resultCode == RESULT_OK && data != null) {
            Intent i = new Intent(this, ScreenVisionCaptureService.class);
            i.putExtra("code", resultCode);
            i.putExtra("data", data);
            try {
                startForegroundService(i);
            } catch (Exception e) {
                ScreenVision.onCaptureResult(null);
            }
        } else {
            ScreenVision.onCaptureResult(null);
        }
        finish();
    }
}
