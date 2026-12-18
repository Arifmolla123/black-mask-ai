package com.blackmask.jarvis;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen reminder page (v4.9.81): launched by the reminder
 * notification's full-screen intent over the lock screen, screen
 * on. Shows his exact remembered words big, with Stop and
 * "আরো ৫ মিনিট" snooze. Speaking itself is ReminderAlert (loud,
 * alarm stream, 3 times) - this page only hosts/controls it, so
 * the process stays alive while it speaks even with Live Talk off.
 */
public class ReminderAlertActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams
                                .FLAG_DISMISS_KEYGUARD);

        String text = getIntent().getStringExtra("text");
        if (text == null || text.isEmpty()) text = ReminderAlert.activeText();
        String kind = getIntent().getStringExtra("kind");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(48, 48, 48, 48);
        root.setBackgroundColor(Color.parseColor("#0B1020"));

        TextView title = new TextView(this);
        title.setText(RingLocGuard.t(this, "⏰ Reminder",
                "⏰ মনে করানো", "⏰ याद दिलाना"));
        title.setTextColor(Color.WHITE);
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView body = new TextView(this);
        body.setText(text);
        body.setTextColor(Color.parseColor("#FFD54F"));
        body.setTextSize(34);
        body.setGravity(Gravity.CENTER);
        body.setPadding(0, 40, 0, 60);
        root.addView(body);

        Button stop = new Button(this);
        stop.setText(RingLocGuard.t(this, "Stop", "থামাও", "रोकें"));
        stop.setTextSize(22);
        stop.setOnClickListener(v -> {
            ReminderAlert.stop();
            finish();
        });
        root.addView(stop);

        Button snooze = new Button(this);
        snooze.setText(RingLocGuard.t(this, "Snooze 5 min",
                "আরো ৫ মিনিট", "5 मिनट बाद"));
        snooze.setTextSize(22);
        snooze.setOnClickListener(v -> {
            ReminderAlert.snooze();
            finish();
        });
        root.addView(snooze);

        setContentView(root);

        // Host the loud speaking (idempotent with the receiver).
        long firedAt = getIntent().getLongExtra("fired_at", 0L);
        if (firedAt <= 0) {
            firedAt = getSharedPreferences("context", MODE_PRIVATE)
                    .getLong("reminder_fired_at",
                            System.currentTimeMillis());
        }
        ReminderAlert.start(this, text,
                kind == null ? "reminder" : kind, firedAt);
    }
}
