package com.blackmask.jarvis;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Fires one scheduled-plan step (v4.9.73). Each step has its own
 * alarm (trigger + offset), so a plan can wake him at 6, speak the
 * weather at 6, and message at 6:30. Execution runs on a thread -
 * weather/SMS/AI steps block.
 */
public class PlanReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final long planId = intent.getLongExtra("plan_id", -1);
        final int step = intent.getIntExtra("step", -1);
        if (planId < 0 || step < 0) return;
        final Context app = context.getApplicationContext();
        final PendingResult pending = goAsync();
        // Hold the CPU awake while the step speaks/sends, even if
        // the app was closed/killed and Live Talk is long off -
        // the alarm, not Live, is what runs the plan (v4.9.73).
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,
                        "blackmask:plan").acquire(90_000L);
            }
        } catch (Exception ignored) {}
        new Thread(() -> {
            try {
                BrainAdvance.executeStep(app, planId, step);
            } finally {
                pending.finish();
            }
        }).start();
    }
}
