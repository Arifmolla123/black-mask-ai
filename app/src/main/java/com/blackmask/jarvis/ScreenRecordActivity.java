package com.blackmask.jarvis;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Transparent activity that asks Android's one-time "Start now"
 * screen-capture permission and hands it to ScreenRecordService.
 * Voice says "screen record" -> this activity -> one tap on
 * "Start now" -> recording runs until "stop recording".
 * (v4.9.50)
 */
public class ScreenRecordActivity extends Activity {
    private static final int REQ_CAPTURE = 9001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } catch (Exception e) {
            Toast.makeText(this, "Screen recorder is not available on this phone.", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAPTURE && resultCode == RESULT_OK && data != null) {
            Intent i = new Intent(this, ScreenRecordService.class);
            i.setAction("start");
            i.putExtra("code", resultCode);
            i.putExtra("data", data);
            try {
                startForegroundService(i);
                Toast.makeText(this, "Recording started.", Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {}
        }
        finish();
    }
}
