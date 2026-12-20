package com.blackmask.jarvis;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;

/**
 * Auto-tap for Black Mask AI: with the accessibility permission the app
 * can press buttons in other apps, so "Wi-Fi on" flips the switch by
 * itself and "take a photo" presses the camera shutter.
 *
 * WhatsApp is deliberately NOT automated: it stays exactly as it is -
 * the user taps Send. (WhatsApp also dislikes automation.) A "likho"
 * draft only types the message into the box - it never taps Send.
 *
 * The user turns this on from Settings inside the app. On Android 13+,
 * a sideloaded APK also needs "Allow restricted settings" in App info
 * first, or the accessibility switch stays greyed out.
 */
public class BlackMaskAccessibilityService extends AccessibilityService {

    public static final String ACTION_GLOBAL = "com.blackmask.jarvis.GLOBAL";
    public static final String ACTION_WIFI_ON = "wifi_on";
    public static final String ACTION_WIFI_OFF = "wifi_off";
    public static final String ACTION_CAMERA_SHUTTER = "camera_shutter";
    public static final String ACTION_LOCATION_ON = "location_on";
    public static final String ACTION_LOCATION_OFF = "location_off"; // v4.9.46
    public static final String ACTION_SETTINGS_SWITCH = "settings_switch"; // v4.9.50
    // In-app actions (v4.9.43): payload after the colon - a YouTube
    // search ("yt_play:<query>") or a WhatsApp draft
    // ("wa_draft:<contact>\u001f<message>"). The draft only types the
    // message; it never taps Send.
    public static final String ACTION_DOCTOR_SEARCH = "doctor_search"; // v4.9.78
    public static final String ACTION_DOCTOR_NAV = "doctor_nav"; // v4.9.86
    public static final String ACTION_NETWORK_ON = "network_on"; // v4.9.90
    public static final String ACTION_WA_ALERT = "wa_alert"; // v4.9.90 photo
    public static final String ACTION_WA_ALERT_TEXT = "wa_alert_text"; // v4.9.90 location
    public static final String ACTION_YT_PLAY = "yt_play";
    public static final String ACTION_WA_DRAFT = "wa_draft";

    private static BlackMaskAccessibilityService instance;

    /** Launch from the accessibility service when running: a plain
     * background startActivity (receiver/service context) can be
     * silently blocked by Android 10+ BAL rules, which is one way
     * the WhatsApp alert never appeared (v4.9.92). */
    public static void launchIntent(Context ctx, Intent i) {
        try {
            if (instance != null) instance.startActivity(i);
            else ctx.startActivity(i);
        } catch (Exception e) {
            try { ctx.startActivity(i); } catch (Exception ignored) {}
        }
    }
    private final Handler handler = new Handler(Looper.getMainLooper());
    private static final Handler staticHandler = new Handler(Looper.getMainLooper());
    private static Runnable pendingClearTask;

    // Anti-theft (v4.9.7): power-menu gate + volume-down hold detection.
    private long lastGateTime = 0;
    // App Lock (v4.9.12): PIN gate when a locked app comes to the front.
    private long lastAppLockTime = 0;
    // App Lock (v4.9.14): the last foreground app that is not ours and
    // not SystemUI. The unlock grace lives only while this stays the
    // unlocked app - the moment the user leaves it, the grace ends.
    private String lastPkg = null;
    private long lastChatFgSave = 0;
    private long volDownSince = 0;
    private final Runnable volDownCheck = () -> {
        if (volDownSince == 0) return;
        if (SystemClock.uptimeMillis() - volDownSince < 3000) return;
        volDownSince = 0;
        // Volume down held 3s straight: the thief may be holding
        // power + volume down for the force restart. Fire the alert
        // NOW, before the restart - location SMS + loud ring + lock.
        SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
        // Holding volume-down to silence his OWN normal alarm is not
        // a force-restart attempt (v4.9.93).
        if (ownAlarmGuard("volume hold")) return;
        if (p.getBoolean("antitheft_on", false)
                && !p.getString("antitheft_pin", "").isEmpty()) {
            // Thief photo (v4.9.88): force-restart combo held - snap
            // now, the restart may kill the app seconds later.
            ThiefPhoto.capture(this, ThiefPhoto.REASON_VOLUME_HOLD);
            // Network auto-on (v4.9.90): two-button combo = radios back on.
            NetworkAutoOn.trigger(this, "volume_hold");
            if (!p.getString("antitheft_num", "").isEmpty()) {
                CommandEngine.sendAntiTheftAlert(this, "VOL");
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        instance = this;
        // Fresh start: any unlock grace from before is gone - the next
        // locked app asks for the PIN again.
        getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                .remove("applock_grace_pkg").remove("applock_grace_until").apply();
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
        // Anti-theft power-menu gate: the moment the system power menu
        // opens, close it and ask for the PIN instead.
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            checkPowerMenu(event);
            // App Lock: remember which app is in front first, so the
            // unlock grace ends the moment the user leaves the app,
            // then ask for the PIN if a locked app just came up.
            trackForeground(event);
            checkAppLock(event);
        }
        String pending = getSharedPreferences("jarvis", MODE_PRIVATE).getString("pending_auto", "");
        if (pending.isEmpty()) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            if (ACTION_DOCTOR_NAV.equals(pending)) {
                handleDoctorNav(root);
            } else if (pending.startsWith(ACTION_DOCTOR_SEARCH + ":")) {
                handleDoctorSearch(root,
                        pending.substring(ACTION_DOCTOR_SEARCH.length() + 1));
            } else if (pending.startsWith(ACTION_YT_PLAY + ":")) {
                handleYtPlay(event, root, pending.substring(ACTION_YT_PLAY.length() + 1));
            } else if (pending.startsWith(ACTION_WA_DRAFT + ":")) {
                handleWaDraft(event, root, pending.substring(ACTION_WA_DRAFT.length() + 1));
            } else if (ACTION_WIFI_ON.equals(pending) || ACTION_WIFI_OFF.equals(pending)) {
                boolean wantOn = ACTION_WIFI_ON.equals(pending);
                AccessibilityNodeInfo sw = findSwitchNear(root, "wi-fi", true);
                if (sw != null) {
                    if (sw.isChecked() != wantOn) {
                        sw.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    }
                    clearPending();
                }
            } else if (ACTION_WA_ALERT.equals(pending)) {
                handleWaAlert(root, true);
            } else if (ACTION_WA_ALERT_TEXT.equals(pending)) {
                handleWaAlert(root, false);
            } else if (ACTION_NETWORK_ON.equals(pending)) {
                handleNetworkJob(root);
            } else if (ACTION_LOCATION_ON.equals(pending) || ACTION_LOCATION_OFF.equals(pending)) {
                handleLocationJob(root, ACTION_LOCATION_ON.equals(pending));
            } else if (pending.startsWith(ACTION_SETTINGS_SWITCH + ":")) {
                // (v4.9.50) Generic settings switch: hotspot / dark mode /
                // battery saver / data saver. Payload: needle|on|kind.
                // Same fallbacks as location - checkable toggle, else a
                // finger tap at the row's right edge - and the same 2s
                // verify. Hotspot cannot be read back, so its verify
                // trusts the tap.
                String[] p = pending.substring(ACTION_SETTINGS_SWITCH.length() + 1).split("\\|");
                if (p.length >= 3) {
                    String needle = p[0];
                    boolean wantOn = "on".equals(p[1]);
                    String kind = p[2];
                    AccessibilityNodeInfo sw = findSwitchNear(root, needle, false);
                    if (sw != null) {
                        final Rect swRect = new Rect();
                        sw.getBoundsInScreen(swRect);
                        final boolean clicked = sw.isCheckable() && sw.isChecked() != wantOn;
                        if (clicked) sw.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        ssSince = 0;
                        clearPending();
                        handler.postDelayed(() -> {
                            if (verifySwitch(kind, wantOn)) {
                                performGlobalAction(GLOBAL_ACTION_BACK);
                            } else if (clicked && !ssGestureTried) {
                                ssGestureTried = true;
                                tapAt(swRect.centerX(), swRect.centerY());
                                handler.postDelayed(() -> {
                                    if (verifySwitch(kind, wantOn)) {
                                        performGlobalAction(GLOBAL_ACTION_BACK);
                                    } else {
                                        logToChat("BLACK MASK", switchFailText(kind, wantOn));
                                    }
                                }, 2000);
                            } else {
                                logToChat("BLACK MASK", switchFailText(kind, wantOn));
                            }
                        }, 2000);
                    } else {
                        if (!ssRowTapped) {
                            AccessibilityNodeInfo row = findClickableWithSubtreeText(root, needle, 0f);
                            if (row != null) {
                                ssRowTapped = true;
                                Rect r = new Rect();
                                row.getBoundsInScreen(r);
                                float density = getResources().getDisplayMetrics().density;
                                tapAt(r.right - 48 * density, r.centerY());
                                handler.postDelayed(() -> {
                                    if (verifySwitch(kind, wantOn)) {
                                        clearPending();
                                        performGlobalAction(GLOBAL_ACTION_BACK);
                                    }
                                }, 2000);
                            }
                        }
                        if (ssSince == 0) ssSince = SystemClock.uptimeMillis();
                        else if (!ssLogged && SystemClock.uptimeMillis() - ssSince > 8000) {
                            ssLogged = true;
                            clearPending();
                            logToChat("BLACK MASK", switchFailText(kind, wantOn));
                        }
                    }
                }
            } else if (ACTION_CAMERA_SHUTTER.equals(pending)) {
                AccessibilityNodeInfo shutter = findByDescription(root,
                        "shutter", "capture", "take photo", "take picture");
                if (shutter != null) {
                    shutter.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    clearPending();
                } else {
                    // No shutter button found by name - tap where the shutter
                    // lives on almost every camera app (bottom-center).
                    clearPending();
                    handler.postDelayed(this::tapBottomCenter, 1200);
                }
            }
        } finally {
            root.recycle();
        }
    }

    @Override
    public void onInterrupt() {}

    /**
     * Volume keys, observed only - never consumed, so volume control
     * keeps working normally. A 3-second continuous hold is not how
     * anyone lowers the volume, so it means a force-restart attempt.
     */
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        try {
            // Volume press silences the find-my-phone ring / danger
            // alarm (v4.9.72) - but never the anti-theft ring, which
            // a thief must not be able to stop. Observed, not consumed.
            if ((event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN
                    || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP)
                    && event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getRepeatCount() == 0
                    && !DangerAlarm.isAntiTheftMode()
                    && (DangerAlarm.isPlaying() || CommandEngine.isRinging())) {
                // Volume must never silence the anti-theft siren
                // (v4.9.89); its volume guard re-maxes within 1s.
                DangerAlarm.stop();
                CommandEngine.stopRing();
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    volDownSince = SystemClock.uptimeMillis();
                    handler.removeCallbacks(volDownCheck);
                    handler.postDelayed(volDownCheck, 3000);
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    volDownSince = 0;
                    handler.removeCallbacks(volDownCheck);
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    // ---------- anti-theft power-menu gate ----------

    /** The system power menu (Emergency / Lock now / Power off / Restart)
     * is a SystemUI window whose text contains "Power off". When it opens
     * and anti-theft is on, close it and show the PIN gate instead.
     * Best effort: the exact window varies by phone model, so the user
     * must test it once on their own phone. */
    /** Words the power menu's "Power off" button can say, in the phone's
     * own language (v4.9.52). The old English-only check never fired on
     * Bengali/Hindi phones, so the gate never appeared there. v4.9.55 adds
     * the ColorOS (Oppo/Realme/OnePlus) slide/swipe wording. Bare
     * "restart" stays excluded on purpose - a "Restart" notification
     * would false-trigger the gate. */
    private static final String[] POWER_OFF_WORDS = {
            "power off", "switch off", "shut down",
            "slide to power off", "swipe to power off",
            "slide to shut down", "swipe to shut down",
            "পাওয়ার অফ", "পাওয়ার বন্ধ", "पावर ऑफ", "पावर बंद"};

    private boolean hasPowerOffText(AccessibilityNodeInfo root) {
        for (String w : POWER_OFF_WORDS) if (subtreeHasText(root, w)) return true;
        return false;
    }

    /** Which packages can own the power menu (v4.9.55)? Stock Android
     * uses SystemUI, but Oppo/ColorOS (and several other OEM skins) show
     * their power menu from their own package - the old systemui-only
     * check is why anti-theft never fired on Oppo. The power-off text
     * check still has to pass, so a random app window cannot trigger
     * the gate. */
    private static boolean isPowerMenuPackage(String pkg) {
        if (pkg == null) return false;
        String s = pkg.toLowerCase(Locale.ENGLISH);
        return s.equals("android")
                || s.contains("systemui")
                || s.startsWith("com.coloros.")
                || s.startsWith("com.oplus.")
                || s.startsWith("com.oneplus.")
                || s.startsWith("com.miui.")
                || s.startsWith("com.vivo.")
                || s.startsWith("com.iqoo.")
                || s.startsWith("com.samsung.")
                || s.startsWith("com.sec.")
                || s.startsWith("com.huawei.")
                || s.startsWith("com.hihonor.");
    }

    /** Own normal alarm/reminder sounding (or fired in the last
     *  90s): the owner is dealing with HIS alarm - power/volume
     *  presses then are not a thief (v4.9.93). Suppress the gate,
     *  thief photo, network job and volume-hold alert; log once. */
    private long lastSuppressLog = 0;
    private boolean ownAlarmGuard(String what) {
        boolean active = DangerAlarm.isNormalAlarmActive()
                || ReminderAlert.isSpeaking();
        if (!active) {
            long fired = getSharedPreferences("context", MODE_PRIVATE)
                    .getLong("reminder_fired_at", 0);
            active = fired > 0
                    && System.currentTimeMillis() - fired < 90_000L
                    && !DangerAlarm.isAntiTheftMode();
        }
        if (active && System.currentTimeMillis() - lastSuppressLog > 60_000L) {
            lastSuppressLog = System.currentTimeMillis();
            CommandEngine.diagReminder(this,
                    "anti-theft gate suppressed during own alarm ("
                    + what + ") - normal alarm, no lock screen");
        }
        return active;
    }

    private void checkPowerMenu(AccessibilityEvent event) {
        try {
            if (ownAlarmGuard("power menu")) return;
            SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
            if (!p.getBoolean("antitheft_on", false)) return;
            if (p.getString("antitheft_pin", "").isEmpty()) return;
            if (System.currentTimeMillis() < p.getLong("antitheft_grace_until", 0)) return;
            if (System.currentTimeMillis() - lastGateTime < 5000) return;
            CharSequence pkg = event.getPackageName();
            if (pkg == null || !isPowerMenuPackage(pkg.toString())) return;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            try {
                if (!hasPowerOffText(root)) return;
            } finally {
                root.recycle();
            }
            lastGateTime = System.currentTimeMillis();
            // Thief photo (v4.9.88): power menu while armed = snap
            // the face immediately, before he can switch off.
            ThiefPhoto.capture(this, ThiefPhoto.REASON_POWER_MENU);
            NetworkAutoOn.trigger(this, "power_menu");
            // Close the menu, then ask for the PIN.
            performGlobalAction(GLOBAL_ACTION_BACK);
            Intent gate = new Intent(this, AntiTheftPinActivity.class);
            gate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(gate);
        } catch (Exception ignored) {}
    }

    // ---------- App Lock PIN gate (v4.9.12) ----------

    /** Track the foreground app (v4.9.14): when the user leaves the
     * unlocked app for a different app, its unlock grace ends at once
     * - so opening the app again always asks for the PIN. Our own
     * screens and the SystemUI shade (notification panel, Recents)
     * do NOT count as leaving, so checking a notification inside the
     * app does not re-lock it. */
    private void trackForeground(AccessibilityEvent event) {
        try {
            CharSequence pkgCs = event.getPackageName();
            if (pkgCs == null) return;
            String pkg = pkgCs.toString();
            if (pkg.equals(getPackageName())) return;
            if (pkg.contains("systemui")) return;
            if (lastPkg != null && !pkg.equals(lastPkg)) {
                SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
                if (lastPkg.equals(p.getString("applock_grace_pkg", ""))) {
                    p.edit().remove("applock_grace_pkg")
                            .remove("applock_grace_until").apply();
                }
            }
            lastPkg = pkg;
            // Auto-reply (v4.9.18): remember when a chat app was last on
            // screen, so the auto-reply can stay quiet while the owner
            // is online in WhatsApp / Telegram / Messenger himself.
            // Saved at most once every 10s (v4.9.24: was 30s) - the
            // timestamp has to stay fresh while he is in the app, or
            // the 30-second online grace would run out under him.
            if (("com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg)
                    || "org.telegram.messenger".equals(pkg)
                    || "com.facebook.orca".equals(pkg))
                    && System.currentTimeMillis() - lastChatFgSave > 10000) {
                lastChatFgSave = System.currentTimeMillis();
                getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                        .putLong("chat_fg_time", lastChatFgSave)
                        .putString("chat_fg_pkg", pkg).apply();
            }
        } catch (Exception ignored) {}
    }

    /** A locked app just came to the front: show the PIN gate instead.
     * Skips our own screens (the gate itself, MainActivity, More
     * Settings) and apps that are not locked. The unlock grace now
     * lives only while the user stays inside the unlocked app (v4.9.14)
     * - leave it for another app and the grace ends, so the next open
     * always asks again. */
    private void checkAppLock(AccessibilityEvent event) {
        try {
            SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
            if (!p.getBoolean("applock_on", false)) return;
            if (p.getString("applock_pin", "").isEmpty()) return;
            if (System.currentTimeMillis() - lastAppLockTime < 2000) return;
            CharSequence pkgCs = event.getPackageName();
            if (pkgCs == null) return;
            String pkg = pkgCs.toString();
            if (pkg.equals(getPackageName())) return;
            Set<String> locked = p.getStringSet("applock_apps", null);
            if (locked == null || !locked.contains(pkg)) return;
            if (pkg.equals(p.getString("applock_grace_pkg", ""))
                    && pkg.equals(lastPkg)) return;
            lastAppLockTime = System.currentTimeMillis();
            Intent gate = new Intent(this, AppLockActivity.class);
            gate.putExtra("lock_pkg", pkg);
            gate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(gate);
        } catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(android.content.Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    // ---------- called from CommandEngine (same process) ----------

    /** Is the accessibility service switched on for this app? */
    public static boolean isEnabled(Context ctx) {
        try {
            String enabled = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return enabled != null
                    && enabled.contains(ctx.getPackageName())
                    && enabled.contains("BlackMaskAccessibilityService");
        } catch (Exception e) {
            return false;
        }
    }


    // ---------- screen reader (v4.9.64) ----------

    private static class ScreenItem {
        final String text; final int top; final int left;
        ScreenItem(String text, int top, int left) {
            this.text = text; this.top = top; this.left = left;
        }
    }

    /** Is the service actually running (not just switched on)? */
    public static boolean isRunning() { return instance != null; }

    // ---------- screen seeing / vision (v4.9.87) ----------

    /** Package of the app currently on screen, "" if unknown. */
    public static String currentPackage() {
        if (instance == null) return "";
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null || root.getPackageName() == null) return "";
            return root.getPackageName().toString();
        } catch (Exception e) {
            return "";
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    /** True when a visible password field is on screen - vision
     * must refuse such screens (privacy guard, v4.9.87). */
    public static boolean hasPasswordField() {
        if (instance == null) return false;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            return root != null && nodeHasPassword(root, new int[]{800}, 0);
        } catch (Exception e) {
            return false;
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    private static boolean nodeHasPassword(AccessibilityNodeInfo node,
                                           int[] budget, int depth) {
        if (node == null || budget[0]-- <= 0 || depth > 40) return false;
        try {
            if (node.isVisibleToUser() && node.isPassword()) return true;
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    boolean hit = nodeHasPassword(child, budget, depth + 1);
                    try { child.recycle(); } catch (Exception ignored) {}
                    if (hit) return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    /** True when a big image/video area covers much of the screen
     * (photo, video, poster) - smart read then uses vision. */
    public static boolean hasLargeImage() {
        if (instance == null) return false;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null) return false;
            Rect screen = new Rect();
            root.getBoundsInScreen(screen);
            long screenArea = (long) screen.width() * screen.height();
            if (screenArea <= 0) return false;
            return nodeHasLargeImage(root, screenArea, new int[]{800}, 0);
        } catch (Exception e) {
            return false;
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    private static boolean nodeHasLargeImage(AccessibilityNodeInfo node,
                                             long screenArea, int[] budget,
                                             int depth) {
        if (node == null || budget[0]-- <= 0 || depth > 40) return false;
        try {
            if (node.isVisibleToUser()) {
                CharSequence cls = node.getClassName();
                String c = cls == null ? "" : cls.toString();
                if (c.contains("ImageView") || c.contains("VideoView")
                        || c.contains("SurfaceView") || c.contains("TextureView")) {
                    Rect r = new Rect();
                    node.getBoundsInScreen(r);
                    long area = (long) r.width() * r.height();
                    if (area > screenArea / 4) return true;
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    boolean hit = nodeHasLargeImage(child, screenArea,
                            budget, depth + 1);
                    try { child.recycle(); } catch (Exception ignored) {}
                    if (hit) return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Capture the current screen as a Bitmap via the accessibility
     * screenshot API (Android 11+, needs canTakeScreenshot in the
     * service config). No consent dialog each time. Callback gets
     * null on any failure (old Android, config not yet reloaded,
     * secure screen) - caller falls back to MediaProjection.
     * The bitmap is only ever held in memory, never saved.
     */
    public static void captureScreenshot(
            java.util.function.Consumer<android.graphics.Bitmap> cb) {
        if (instance == null
                || android.os.Build.VERSION.SDK_INT < 30) {
            cb.accept(null);
            return;
        }
        try {
            instance.takeScreenshot(android.view.Display.DEFAULT_DISPLAY,
                    java.util.concurrent.Executors.newSingleThreadExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult result) {
                            android.graphics.Bitmap out = null;
                            android.hardware.HardwareBuffer buffer = null;
                            try {
                                buffer = result.getHardwareBuffer();
                                android.graphics.Bitmap hw =
                                        android.graphics.Bitmap.wrapHardwareBuffer(
                                                buffer, result.getColorSpace());
                                if (hw != null) {
                                    out = hw.copy(
                                            android.graphics.Bitmap.Config.ARGB_8888,
                                            false);
                                    hw.recycle();
                                }
                            } catch (Exception ignored) {
                            } finally {
                                if (buffer != null) {
                                    try { buffer.close(); } catch (Exception ignored) {}
                                }
                            }
                            cb.accept(out);
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            cb.accept(null);
                        }
                    });
        } catch (Exception e) {
            cb.accept(null);
        }
    }

    /**
     * Collect the visible text of the current screen, top to bottom,
     * for "স্ক্রিনটা পড়ো" (read screen). Returns null when the
     * service is not running. Password fields are announced as a
     * password box (+ length) - Android only ever gives masked
     * bullets for them, and the real characters are NEVER read out,
     * even if a custom view exposed them. Nothing leaves the phone.
     */
    public static List<String> collectScreenText(int lang) {
        if (instance == null) return null;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null) return new ArrayList<>();
            List<ScreenItem> items = new ArrayList<>();
            int[] budget = {2500};
            collectNode(root, items, budget, lang, 0);
            // Reading order: top to bottom (rows of ~40px), then left
            // to right inside a row.
            java.util.Collections.sort(items, (a, b) -> {
                int ra = a.top / 40, rb = b.top / 40;
                if (ra != rb) return ra - rb;
                if (a.left != b.left) return a.left - b.left;
                return a.top - b.top;
            });
            List<String> out = new ArrayList<>();
            String prev = null;
            for (ScreenItem it : items) {
                if (it.text.equals(prev)) continue; // parent/child echo
                prev = it.text;
                out.add(it.text);
                if (out.size() >= 140) break;
            }
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    private static void collectNode(AccessibilityNodeInfo node, List<ScreenItem> items,
                                    int[] budget, int lang, int depth) {
        if (node == null || budget[0]-- <= 0 || depth > 40) return;
        try {
            if (!node.isVisibleToUser()) return;
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (node.isPassword()) {
                // Announce the box, never the characters.
                String label = cleanText(node.getContentDescription());
                if (label.isEmpty() && android.os.Build.VERSION.SDK_INT >= 26) {
                    label = cleanText(node.getHintText());
                }
                int len = 0;
                CharSequence t = node.getText();
                if (t != null) len = t.length();
                String box = lang == 1 ? "পাসওয়ার্ডের ঘর"
                        : lang == 2 ? "पासवर्ड का बॉक्स" : "password field";
                StringBuilder sb = new StringBuilder();
                String low = label.toLowerCase(Locale.ENGLISH);
                if (!label.isEmpty() && !low.contains("password")
                        && !label.contains("পাসওয়ার্ড") && !label.contains("पासवर्ड")) {
                    sb.append(label).append(": ");
                }
                sb.append(box);
                if (len > 0) {
                    sb.append(lang == 1 ? ", " + len + " অক্ষর"
                            : lang == 2 ? ", " + len + " अक्षर"
                            : ", " + len + " characters");
                }
                items.add(new ScreenItem(sb.toString(), r.top, r.left));
                return; // never look inside a password field
            }
            String text = cleanText(node.getText());
            if (text.isEmpty()) text = cleanText(node.getContentDescription());
            if (!text.isEmpty() && hasLetterOrDigit(text) && !isMasked(text)) {
                items.add(new ScreenItem(text, r.top, r.left));
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    collectNode(child, items, budget, lang, depth + 1);
                    try { child.recycle(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
    }

    private static String cleanText(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString().replaceAll("\\s+", " ").trim();
    }

    private static boolean hasLetterOrDigit(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) return true;
        }
        return false;
    }

    /** Masked password bullets (••••) must never be read out. */
    private static boolean isMasked(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\u2022' && c != '\u25CF' && c != '*' && c != ' ') return false;
        }
        return s.length() > 0;
    }

    // ---------- screen reader auto-scroll + draft typing (v4.9.67) ----------

    /** The biggest scrollable area on screen, or null. */
    private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo best = null;
        long bestArea = 0;
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        Rect r = new Rect();
        while (!q.isEmpty() && seen < 600) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            try {
                if (n.isScrollable() && n.isVisibleToUser()) {
                    n.getBoundsInScreen(r);
                    long area = (long) r.width() * r.height();
                    if (area > bestArea) { bestArea = area; best = n; }
                }
            } catch (Exception ignored) {}
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return best;
    }

    /** Is there a scrollable area on the current screen? */
    public static boolean hasScrollableScreen() {
        if (instance == null) return false;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            return root != null && instance.findScrollable(root) != null;
        } catch (Exception e) {
            return false;
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    /**
     * Scroll the current screen forward one page (v4.9.67 auto-scroll
     * reading). Prefers ACTION_SCROLL_FORWARD on the biggest scrollable
     * area; only when no scrollable node exists does it fall back to a
     * swipe gesture. Returns false when the scrollable area says it
     * cannot scroll further (bottom of the page) - no gesture then, so
     * a chat at its newest message is never pull-refreshed.
     */
    public static boolean scrollScreenForward() {
        if (instance == null) return false;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null) return false;
            AccessibilityNodeInfo sc = instance.findScrollable(root);
            if (sc != null) {
                return sc.performAction(
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            }
            instance.scrollBy(1);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    /**
     * Type a drafted reply into the message box of the foreground app
     * (v4.9.67): the focused editable field if there is one, else the
     * lowest editable field on screen (the chat box sits at the
     * bottom). Password fields are never touched. This ONLY types -
     * it never taps Send; Arif reviews and sends himself.
     */
    public static boolean typeIntoMessageField(String text) {
        if (instance == null || text == null || text.isEmpty()) return false;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null) return false;
            AccessibilityNodeInfo focused = null;
            AccessibilityNodeInfo lowest = null;
            int lowestTop = -1;
            Rect r = new Rect();
            Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
            q.add(root);
            int seen = 0;
            while (!q.isEmpty() && seen < 600) {
                AccessibilityNodeInfo n = q.poll();
                if (n == null) continue;
                seen++;
                try {
                    if (n.isEditable() && n.isVisibleToUser() && !n.isPassword()) {
                        if (n.isFocused()) focused = n;
                        n.getBoundsInScreen(r);
                        if (r.top > lowestTop) { lowestTop = r.top; lowest = n; }
                    }
                } catch (Exception ignored) {}
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) q.add(c);
                }
            }
            AccessibilityNodeInfo target = focused != null ? focused : lowest;
            if (target == null) return false;
            android.os.Bundle args = new android.os.Bundle();
            args.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return true;
            }
            // Some fields need focus first, then the text.
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            return target.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Exception e) {
            return false;
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    // ---------- screen agent primitives (v4.9.96) ----------

    /** One visible thing on screen for the Screen Agent. Password
     * fields are reported as a box only - never their contents. */
    public static class AgentNode {
        public String text = "";       // text or content description
        public String cls = "";        // short class name
        public boolean clickable, editable, password, checkable, checked;
        public int cx, cy;             // centre in screen pixels
        public int left, top, right, bottom;
    }

    /** Snapshot of visible labelled/clickable/editable nodes, reading
     * order, capped. Null when the service is not running. */
    public static List<AgentNode> agentSnapshot() {
        if (instance == null) return null;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null) return new ArrayList<>();
            List<AgentNode> out = new ArrayList<>();
            Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
            q.add(root);
            int seen = 0;
            Rect r = new Rect();
            java.util.Set<String> dedupe = new java.util.HashSet<>();
            while (!q.isEmpty() && seen < 1200 && out.size() < 90) {
                AccessibilityNodeInfo n = q.poll();
                if (n == null) continue;
                seen++;
                try {
                    if (n.isVisibleToUser()) {
                        n.getBoundsInScreen(r);
                        String text = cleanText(n.getText());
                        if (text.isEmpty()) text = cleanText(n.getContentDescription());
                        if (text.isEmpty() && android.os.Build.VERSION.SDK_INT >= 26) {
                            text = cleanText(n.getHintText());
                        }
                        boolean interesting = n.isClickable() || n.isEditable()
                                || n.isCheckable() || !text.isEmpty();
                        if (interesting && r.width() > 0 && r.height() > 0) {
                            AgentNode a = new AgentNode();
                            a.password = n.isPassword();
                            a.text = a.password ? "[password field]"
                                    : (isMasked(text) ? "" : text);
                            CharSequence cn = n.getClassName();
                            String c = cn == null ? "" : cn.toString();
                            int dot = c.lastIndexOf('.');
                            a.cls = dot >= 0 ? c.substring(dot + 1) : c;
                            a.clickable = n.isClickable();
                            a.editable = n.isEditable();
                            a.checkable = n.isCheckable();
                            a.checked = n.isChecked();
                            a.left = r.left; a.top = r.top;
                            a.right = r.right; a.bottom = r.bottom;
                            a.cx = r.centerX(); a.cy = r.centerY();
                            String key = a.text + "|" + a.cx / 20 + "|" + a.cy / 20;
                            if ((!a.text.isEmpty() || a.clickable || a.editable)
                                    && dedupe.add(key)) out.add(a);
                        }
                    }
                } catch (Exception ignored) {}
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) q.add(c);
                }
            }
            java.util.Collections.sort(out, (a, b) -> {
                int ra = a.top / 60, rb = b.top / 60;
                if (ra != rb) return ra - rb;
                return a.left - b.left;
            });
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    /** Gesture tap at screen pixels (Screen Agent tap_xy). */
    public static boolean agentTapAt(int x, int y) {
        if (instance == null) return false;
        try {
            Path p = new Path();
            p.moveTo(x, y);
            GestureDescription.Builder gb = new GestureDescription.Builder();
            gb.addStroke(new GestureDescription.StrokeDescription(p, 0, 90));
            return instance.dispatchGesture(gb.build(), null, null);
        } catch (Exception e) {
            return false;
        }
    }

    /** Tap the visible node whose text/description matches (exact
     * first, then contains): ACTION_CLICK on it or its clickable
     * parent, else a gesture at its centre. Password fields are
     * never tapped. Returns the matched label, "" when not found. */
    public static String agentTapText(String want) {
        if (instance == null || want == null || want.trim().isEmpty()) return "";
        String w = want.trim().toLowerCase(Locale.ENGLISH);
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null) return "";
            AccessibilityNodeInfo exact = null, contains = null;
            Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
            q.add(root);
            int seen = 0;
            while (!q.isEmpty() && seen < 1200) {
                AccessibilityNodeInfo n = q.poll();
                if (n == null) continue;
                seen++;
                try {
                    if (n.isVisibleToUser() && !n.isPassword()) {
                        String text = cleanText(n.getText());
                        if (text.isEmpty()) text = cleanText(n.getContentDescription());
                        String low = text.toLowerCase(Locale.ENGLISH);
                        if (!low.isEmpty() && low.equals(w) && exact == null) exact = n;
                        else if (!low.isEmpty() && low.contains(w) && contains == null) {
                            contains = n;
                        }
                    }
                } catch (Exception ignored) {}
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) q.add(c);
                }
            }
            AccessibilityNodeInfo target = exact != null ? exact : contains;
            if (target == null) return "";
            String label = cleanText(target.getText());
            if (label.isEmpty()) label = cleanText(target.getContentDescription());
            AccessibilityNodeInfo cur = target;
            for (int up = 0; up < 5 && cur != null; up++) {
                if (cur.isClickable()
                        && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return label;
                }
                cur = cur.getParent();
            }
            Rect r = new Rect();
            target.getBoundsInScreen(r);
            return agentTapAt(r.centerX(), r.centerY()) ? label : "";
        } catch (Exception e) {
            return "";
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    /** Scroll backward one page (Screen Agent scroll up). */
    public static boolean scrollScreenBackward() {
        if (instance == null) return false;
        AccessibilityNodeInfo root = null;
        try {
            root = instance.getRootInActiveWindow();
            if (root == null) return false;
            AccessibilityNodeInfo sc = instance.findScrollable(root);
            if (sc != null) {
                return sc.performAction(
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            }
            instance.scrollBy(-1);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (root != null) { try { root.recycle(); } catch (Exception ignored) {} }
        }
    }

    /** Queue an auto-tap for the next matching screen (expires in 25s). */
    public static void setPendingAction(Context ctx, String action) {
        SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        p.edit().putString("pending_auto", action).apply();
        // (v4.9.43) A new job restarts the in-app step machines.
        if (instance != null) {
            instance.ytStep = 0; instance.waStep = 0; instance.doctorSearchTyped = false;
            instance.navPhase = -1; instance.navDone = false; instance.navScrolls = 0;
            instance.navTaps = 0; instance.navSearchTyped = false;
            instance.navToggleGesture = false; instance.navBusyUntil = 0;
            instance.locSince = 0; instance.locLogged = false; instance.locRowTapped = false; instance.locGestureTried = false;
            instance.locBusyUntil = 0; instance.locQsTried = false;
            instance.locQsTapped = false; instance.locWasOff = false;
            instance.locStarted = false; instance.locDone = false;
            instance.locJobStart = 0; instance.locPhase = 0;
            instance.locRoute = "settings"; instance.locQsSwiped = false;
            instance.locRelaunched = false; instance.locDialogTaps = 0;
            instance.locSearchStep = 0;
            instance.netStart = 0; instance.netSince = 0; instance.netBusyUntil = 0;
            instance.netWallStart = 0; instance.netTaps = 0;
            java.util.Arrays.fill(instance.netBefore, "");
            java.util.Arrays.fill(instance.netSkip, "");
            instance.locWallStart = 0; instance.locBefore = "";
            instance.netPhase = 0; instance.netSeq = 0; instance.netDone = false;
            instance.netQsSwiped = false; instance.netSeqOpened = false;
            java.util.Arrays.fill(instance.netQsTried, false);
            java.util.Arrays.fill(instance.netRoute, "");
            instance.waAlertStart = 0; instance.waAlertBusyUntil = 0;
            instance.waAlertTaps = 0; instance.waAlertDone = false;
            instance.waPickerStep = 0; instance.waOpenedLogged = false;
            instance.ssSince = 0; instance.ssLogged = false; instance.ssRowTapped = false; instance.ssGestureTried = false;
            if (action.startsWith(ACTION_YT_PLAY + ":") || action.startsWith(ACTION_WA_DRAFT + ":")
                    || ACTION_LOCATION_ON.equals(action) || ACTION_LOCATION_OFF.equals(action)
                    || action.startsWith(ACTION_DOCTOR_SEARCH + ":")
                    || ACTION_DOCTOR_NAV.equals(action)
                    || ACTION_NETWORK_ON.equals(action)
                    || ACTION_WA_ALERT.equals(action)
                    || ACTION_WA_ALERT_TEXT.equals(action)) {
                instance.scheduleStepTimer();
            }
        }
        if (pendingClearTask != null) staticHandler.removeCallbacks(pendingClearTask);
        pendingClearTask = () -> p.edit().remove("pending_auto")
                .remove("loc_panel_open").apply();
        // (v4.9.48) 25s, not 15s: on a slow phone the settings page
        // plus a row tap plus the toggle can take longer than 15s.
        // Doctor navigation scroll-searches and may tap through
        // 3 levels plus a toggle - give it 60s, others 25s.
        staticHandler.postDelayed(pendingClearTask,
                ACTION_DOCTOR_NAV.equals(action) || ACTION_NETWORK_ON.equals(action)
                        || ACTION_WA_ALERT.equals(action)
                        || ACTION_WA_ALERT_TEXT.equals(action) ? 60000
                : (ACTION_LOCATION_ON.equals(action)
                        || ACTION_LOCATION_OFF.equals(action)) ? 45000
                : 25000);
    }

    // (v4.9.48) Drive the in-app steps on a timer too, not only on
    // accessibility events: after typing, YouTube does not always fire
    // an event, so the suggestion tap never ran and the query just sat
    // typed. The timer re-runs the current step every 700ms until the
    // job clears - the event path still reacts faster when it fires.
    private Runnable stepTimer;
    private long locSince = 0;
    private boolean locLogged = false;
    private boolean locRowTapped = false;
    private boolean locGestureTried = false;
    // v4.9.71 robust location auto-tap state.
    private long locBusyUntil = 0;
    private boolean locQsTried = false;
    private boolean locQsTapped = false;
    private boolean locWasOff = false;
    private boolean locStarted = false;
    private boolean locDone = false;
    // v4.9.89 location auto-tap hardening (Arif: "লোকেশন anti theft
    // ও ইমারজেন্সির ক্ষেত্রে on হচ্ছে না অটো tap করে").
    private long locJobStart = 0;
    private int locPhase = 0; // 0 settings switch, 1 QS tile, 2 settings search
    private String locRoute = "settings";
    private boolean locQsSwiped = false;
    private boolean locRelaunched = false;
    private int locDialogTaps = 0;
    private int locSearchStep = 0;
    private long locWallStart = 0;
    private String locBefore = "";
    // (v4.9.50) Same per-job state for a generic settings switch.
    private long ssSince = 0;
    private boolean ssLogged = false;
    private boolean ssRowTapped = false;
    private boolean ssGestureTried = false;

    private void scheduleStepTimer() {
        if (stepTimer != null) handler.removeCallbacks(stepTimer);
        stepTimer = new Runnable() {
            @Override public void run() {
                String p = getSharedPreferences("jarvis", MODE_PRIVATE).getString("pending_auto", "");
                if (p.isEmpty()) return;
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) {
                    try {
                        if (ACTION_DOCTOR_NAV.equals(p)) {
                            handleDoctorNav(root);
                        } else if (p.startsWith(ACTION_DOCTOR_SEARCH + ":")) {
                            handleDoctorSearch(root,
                                    p.substring(ACTION_DOCTOR_SEARCH.length() + 1));
                        } else if (p.startsWith(ACTION_YT_PLAY + ":")) {
                            handleYtPlay(null, root, p.substring(ACTION_YT_PLAY.length() + 1));
                        } else if (p.startsWith(ACTION_WA_DRAFT + ":")) {
                            handleWaDraft(null, root, p.substring(ACTION_WA_DRAFT.length() + 1));
                        } else if (ACTION_WA_ALERT.equals(p)) {
                            handleWaAlert(root, true);
                        } else if (ACTION_WA_ALERT_TEXT.equals(p)) {
                            handleWaAlert(root, false);
                        } else if (ACTION_NETWORK_ON.equals(p)) {
                            handleNetworkJob(root);
                        } else if (ACTION_LOCATION_ON.equals(p) || ACTION_LOCATION_OFF.equals(p)) {
                            // v4.9.71: poll too - a static Settings page
                            // may fire no accessibility event, and the
                            // old event-only job then never tapped.
                            handleLocationJob(root, ACTION_LOCATION_ON.equals(p));
                        }
                    } catch (Exception ignored) {} finally { root.recycle(); }
                }
                handler.postDelayed(this, 700);
            }
        };
        handler.postDelayed(stepTimer, 700);
    }

    private boolean doctorSearchTyped = false;

    /** Phone doctor (v4.9.78): in the Settings app, tap the search
     * box and type the option name so the exact option surfaces.
     * Only searches - never taps a setting that changes anything. */
    private void handleDoctorSearch(AccessibilityNodeInfo root, String query) {
        try {
            if (doctorSearchTyped) { clearPending(); return; }
            AccessibilityNodeInfo box = findByDescription(root,
                    "search", "search settings", "খুঁজুন", "অনুসন্ধান", "खोजें");
            if (box == null) {
                box = findClickableWithText(root, "Search", 0f);
            }
            if (box == null) {
                box = findClickableWithText(root, "সেটিংস খুঁজুন", 0f);
            }
            if (box != null) {
                box.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                handler.postDelayed(() -> {
                    if (typeIntoMessageField(query)) {
                        doctorSearchTyped = true;
                        logToChat("BLACK MASK",
                                "সেটিংসে \"" + query + "\" খুঁজে দিলাম — "
                                        + "নিচের অপশনটায় চাপ দাও।");
                    }
                }, 900);
                clearPending();
            }
        } catch (Exception ignored) {}
    }


    // ---------- doctor navigation tap-through (v4.9.86) ----------
    // Arif: the doctor "শুধু সেটিং-এ যাচ্ছে কিন্তু কোনো কিছুতে
    // ট্যাপ করছে না" - it opened Settings and told HIM to tap.
    // Now it taps through itself: direct intent page verified by
    // screen text, else find the option row by multilingual
    // label, scroll-search, tap (left-of-centre, never the toggle
    // at the row's right edge), up to 3 levels, settings-search
    // fallback, verify arrival, speak "পৌঁছে গেছি". A toggle is
    // flipped only when PhoneDoctor already took his হ্যাঁ.
    private int navPhase = -1; // 0 verify/find 1 row 2 search 3 arrival 4 toggle 5 toggle-verify
    private boolean navDone = false;
    private int navScrolls = 0;
    private int navTaps = 0;
    private boolean navSearchTyped = false;
    private boolean navToggleGesture = false;
    private long navBusyUntil = 0;
    private long navPhaseSince = 0;
    private long navStarted = 0;

    private String[] navPrefLines(String key) {
        String v = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getString(key, "");
        return v.isEmpty() ? new String[0] : v.split("\n");
    }

    private String navLoc(String en, String bn, String hi,
                          String romanBn, String romanHi) {
        int style = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getInt("doctor_nav_style", 1);
        return CommandEngine.locStyle(style, en, bn, hi, romanBn, romanHi);
    }

    private void navSpeak(String text) {
        logToChat("BLACK MASK", text);
        java.util.ArrayList<String> chunks = new java.util.ArrayList<>();
        chunks.add(text);
        JarvisService.speakQueued(this, chunks);
    }

    private void navDiag(String what) {
        String name = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getString("doctor_nav_name", "");
        logToChat("BLACK MASK", "🩺 Doctor check: " + what
                + " (" + name + ", taps " + navTaps
                + ", scrolls " + navScrolls + ")");
    }

    /** Screen text contains any label (case-insensitive). */
    private boolean screenHasAny(AccessibilityNodeInfo root, String[] labels) {
        if (labels.length == 0) return false;
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 500) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            CharSequence t = n.getText();
            CharSequence d = n.getContentDescription();
            for (String label : labels) {
                String needle = label.toLowerCase(Locale.ENGLISH);
                if (t != null && t.toString().toLowerCase(Locale.ENGLISH)
                        .contains(needle)) return true;
                if (d != null && d.toString().toLowerCase(Locale.ENGLISH)
                        .contains(needle)) return true;
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return false;
    }

    /** Arrival proof: a page-title label near the top of the
     * screen, or a content label anywhere. The settings LIST also
     * shows the row label, but lower down - that must not count. */
    private boolean navArrived(AccessibilityNodeInfo root) {
        String[] labels = navPrefLines("doctor_nav_labels");
        float titleMaxY = getResources().getDisplayMetrics().heightPixels * 0.16f;
        Rect bounds = new Rect();
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 500) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            CharSequence t = n.getText();
            if (t != null) {
                String low = t.toString().toLowerCase(Locale.ENGLISH);
                n.getBoundsInScreen(bounds);
                if (bounds.top < titleMaxY) {
                    for (String label : labels) {
                        if (low.contains(label.toLowerCase(Locale.ENGLISH))) {
                            return true;
                        }
                    }
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return screenHasAny(root, navPrefLines("doctor_nav_verify"));
    }

    private AccessibilityNodeInfo navFindRow(AccessibilityNodeInfo root) {
        for (String label : navPrefLines("doctor_nav_labels")) {
            AccessibilityNodeInfo row =
                    findClickableWithSubtreeText(root, label, 0.08f);
            if (row != null) return row;
        }
        return null;
    }

    private void navTapRow(AccessibilityNodeInfo row) {
        Rect r = new Rect();
        row.getBoundsInScreen(r);
        // Left-of-centre: the right edge of a settings row is
        // often a toggle - navigation must never flip it.
        tapAt(r.left + r.width() * 0.35f, r.centerY());
        navTaps++;
        navPhase = 3;
        navPhaseSince = SystemClock.uptimeMillis();
        navBusyUntil = navPhaseSince + 1400;
    }

    private void navArrive() {
        int toggleOn = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getInt("doctor_nav_toggle_on", -1);
        if (toggleOn >= 0) {
            navPhase = 4;
            navPhaseSince = SystemClock.uptimeMillis();
            return;
        }
        navDone = true;
        clearPending();
        String name = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getString("doctor_nav_name", "");
        String guide = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getString("doctor_nav_guide", "");
        navDiag("arrived ✓ tapped through myself");
        navSpeak(navLoc(
                "Arrived - you are on the " + name + " page. " + guide,
                "পৌঁছে গেছি — " + name + " পেজে আছো। " + guide,
                "पहुँच गया - " + name + " पेज पर हो। " + guide,
                "Pouche gechi — " + name + " page e acho. " + guide,
                "Pahunch gaya - " + name + " page par ho. " + guide));
    }

    private void navFail(boolean toggleStage) {
        if (navDone) return;
        navDone = true;
        clearPending();
        String name = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getString("doctor_nav_name", "");
        String onScreen = "";
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                java.util.List<String> lines = collectScreenText(1);
                StringBuilder sb = new StringBuilder();
                for (String line : lines) {
                    if (line == null || line.trim().isEmpty()) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(line.trim());
                    if (sb.length() > 90) break;
                }
                onScreen = sb.toString();
                root.recycle();
            }
        } catch (Exception ignored) {}
        navDiag("FAILED " + (toggleStage ? "toggle not flipped" : "option not found"));
        navSpeak(toggleStage ? navLoc(
                "I reached the " + name + " page but could not flip the switch. The page is open - one tap on the switch from you.",
                name + " পেজে পৌঁছেছি কিন্তু সুইচটা বদলাতে পারলাম না। পেজ খোলা আছে — সুইচে তুমি একটা চাপ দাও।",
                name + " पेज पर पहुँचा पर स्विच नहीं बदल पाया। पेज खुला है - स्विच पर तुम एक टैप करो।",
                name + " page e pouchechi kintu switch ta bodlate parlam na. Page khola ache — switch e tumi ekta chap dao.",
                name + " page par pahuncha par switch nahi badal paya. Page khula hai - switch par tum ek tap karo.")
                : navLoc(
                "I could not find the " + name + " option on this phone. The screen now shows: "
                        + onScreen + ". One tap from you on " + name + " if you see it.",
                name + " অপশনটা এই ফোনে খুঁজে পেলাম না। এখন স্ক্রিনে আছে: "
                        + onScreen + "। " + name + " দেখলে তুমি একটা চাপ দাও।",
                name + " विकल्प इस फोन में नहीं मिला। स्क्रीन पर अभी है: "
                        + onScreen + "। " + name + " दिखे तो तुम एक टैप करो।",
                name + " option ta ei phone e khuje pelam na. Ekhon screen e ache: "
                        + onScreen + ". " + name + " dekhle tumi ekta chap dao.",
                name + " vikalp is phone mein nahi mila. Screen par abhi hai: "
                        + onScreen + ". " + name + " dikhe to tum ek tap karo."));
    }

    private void handleDoctorNav(AccessibilityNodeInfo root) {
        try {
            long now = SystemClock.uptimeMillis();
            if (navDone) return;
            if (navPhase < 0) {
                navPhase = 0;
                navStarted = now;
                navPhaseSince = now;
            }
            if (now < navBusyUntil) return;
            if (now - navStarted > 55000) { navFail(navPhase >= 4); return; }
            CharSequence pkgCs = root.getPackageName();
            String pkg = pkgCs == null ? "" : pkgCs.toString();
            if (pkg.equals(getPackageName())) {
                // Settings has not come to the front yet.
                if (now - navStarted > 9000) navFail(false);
                return;
            }
            switch (navPhase) {
                case 0: // direct intent may already be the page
                    if (navArrived(root)) { navArrive(); return; }
                    if (now - navPhaseSince > 2600) {
                        navPhase = 1;
                        navPhaseSince = now;
                    }
                    return;
                case 1: { // find + tap the option row, scroll-search
                    if (navArrived(root)) { navArrive(); return; }
                    AccessibilityNodeInfo row = navFindRow(root);
                    if (row != null) { navTapRow(row); return; }
                    if (navScrolls < 6) {
                        AccessibilityNodeInfo sc = findScrollable(root);
                        boolean scrolled = sc != null && sc.performAction(
                                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                        if (!scrolled) scrollBy(1);
                        navScrolls++;
                        navBusyUntil = now + 950;
                    } else {
                        navPhase = 2;
                        navPhaseSince = now;
                    }
                    return;
                }
                case 2: { // settings-search fallback, then tap result
                    if (!navSearchTyped) {
                        AccessibilityNodeInfo box = findByDescription(root,
                                "search", "search settings", "খুঁজুন",
                                "অনুসন্ধান", "खोजें");
                        if (box == null) {
                            box = findClickableWithText(root, "Search", 0f);
                        }
                        if (box == null) { navFail(false); return; }
                        box.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        final String query = getSharedPreferences("jarvis",
                                MODE_PRIVATE).getString("doctor_nav_search", "");
                        handler.postDelayed(() -> {
                            if (typeIntoMessageField(query)) {
                                navSearchTyped = true;
                                navPhaseSince = SystemClock.uptimeMillis();
                            }
                        }, 900);
                        navBusyUntil = now + 2000;
                        return;
                    }
                    AccessibilityNodeInfo row = navFindRow(root);
                    if (row != null) { navTapRow(row); return; }
                    if (now - navPhaseSince > 7000) navFail(false);
                    return;
                }
                case 3: // verify arrival after a tap
                    if (navArrived(root)) { navArrive(); return; }
                    if (now - navPhaseSince > 5200) {
                        if (navTaps < 3) {
                            navPhase = 1;
                            navScrolls = 0;
                            navPhaseSince = now;
                        } else {
                            navFail(false);
                        }
                    }
                    return;
                case 4: { // flip the toggle (his হ্যাঁ already taken)
                    int toggleOn = getSharedPreferences("jarvis",
                            MODE_PRIVATE).getInt("doctor_nav_toggle_on", -1);
                    boolean wantOn = toggleOn == 1;
                    String[] labels = navPrefLines("doctor_nav_toggle_labels");
                    AccessibilityNodeInfo sw = labels.length == 0 ? null
                            : findSwitchNearAny(root, labels);
                    if (sw == null) {
                        if (now - navPhaseSince > 6000) navFail(true);
                        return;
                    }
                    if (sw.isCheckable() && sw.isChecked() == wantOn) {
                        navPhase = 5;
                        navPhaseSince = now;
                        return;
                    }
                    Rect r = new Rect();
                    sw.getBoundsInScreen(r);
                    if (!sw.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        tapAt(r.centerX(), r.centerY());
                        navToggleGesture = true;
                    }
                    navPhase = 5;
                    navPhaseSince = now;
                    navBusyUntil = now + 1300;
                    return;
                }
                case 5: { // verify the toggle really flipped
                    int toggleOn = getSharedPreferences("jarvis",
                            MODE_PRIVATE).getInt("doctor_nav_toggle_on", -1);
                    boolean wantOn = toggleOn == 1;
                    String[] labels = navPrefLines("doctor_nav_toggle_labels");
                    AccessibilityNodeInfo sw = labels.length == 0 ? null
                            : findSwitchNearAny(root, labels);
                    if (sw != null && sw.isCheckable()
                            && sw.isChecked() == wantOn) {
                        navDone = true;
                        clearPending();
                        String name = getSharedPreferences("jarvis",
                                MODE_PRIVATE).getString("doctor_nav_name", "");
                        navDiag("toggle ✓ flipped and verified");
                        navSpeak(navLoc(
                                "Done - " + name + " is now "
                                        + (wantOn ? "ON." : "OFF."),
                                "হয়ে গেছে — " + name + " এখন "
                                        + (wantOn ? "চালু।" : "বন্ধ।"),
                                "हो गया - " + name + " अब "
                                        + (wantOn ? "चालू है।" : "बंद है।"),
                                "Hoye geche — " + name + " ekhon "
                                        + (wantOn ? "chalu." : "bondho."),
                                "Ho gaya - " + name + " ab "
                                        + (wantOn ? "chalu hai." : "band hai.")));
                        return;
                    }
                    if (now - navPhaseSince > 3500) {
                        if (!navToggleGesture && sw != null) {
                            Rect r = new Rect();
                            sw.getBoundsInScreen(r);
                            tapAt(r.centerX(), r.centerY());
                            navToggleGesture = true;
                            navPhaseSince = now;
                            navBusyUntil = now + 1300;
                        } else {
                            navFail(true);
                        }
                    }
                    return;
                }
                default:
                    return;
            }
        } catch (Exception ignored) {}
    }

    /** Run a global action (screenshot, lock, home, back, notifications). */
    public static boolean doGlobal(String action) {
        if (instance == null) return false;
        switch (action) {
            case "screenshot": instance.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT); return true;
            case "lock": instance.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN); return true;
            case "home": instance.performGlobalAction(GLOBAL_ACTION_HOME); return true;
            case "back": instance.performGlobalAction(GLOBAL_ACTION_BACK); return true;
            case "recents": instance.performGlobalAction(GLOBAL_ACTION_RECENTS); return true;
            case "notifications": instance.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); return true;
            case "quick_settings": instance.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS); return true;
            case "scroll_down": instance.scrollBy(1); return true;
            case "scroll_up": instance.scrollBy(-1); return true;
            default: return false;
        }
    }

    /** Swipe the screen: direction +1 = scroll down, -1 = scroll up.
     * Works in YouTube, Instagram, Facebook - any app. */
    private void scrollBy(int direction) {
        try {
            float w = getResources().getDisplayMetrics().widthPixels;
            float h = getResources().getDisplayMetrics().heightPixels;
            float x = w / 2f;
            float y1 = direction > 0 ? h * 0.75f : h * 0.25f;
            float y2 = direction > 0 ? h * 0.25f : h * 0.75f;
            Path p = new Path();
            p.moveTo(x, y1);
            p.lineTo(x, y2);
            GestureDescription.Builder gb = new GestureDescription.Builder();
            gb.addStroke(new GestureDescription.StrokeDescription(p, 0, 300));
            dispatchGesture(gb.build(), null, null);
        } catch (Exception ignored) {}
    }

    private void clearPending() {
        getSharedPreferences("jarvis", MODE_PRIVATE).edit().remove("pending_auto").apply();
        ytStep = 0;
        waStep = 0;
    }

    /** The Location panel was handled - clear the flag the PIN gate watches. */

    /** Location labels across phone languages / OEM skins (stock,
     * ColorOS/Oppo, MIUI, OneUI, Vivo). The old job searched only
     * the English word "location", so on a Bengali/Hindi phone the
     * switch was never found and Arif had to tap it by hand. */
    private static final String[] LOCATION_LABELS = {
            // Specific master-switch titles first (OEM variants:
            // Vivo/Oppo "Location services", Xiaomi "Access my
            // location", Samsung/stock "Use location"), generic last
            // so a sub-row never wins over the master switch.
            "use location", "access my location", "location access",
            "location services", "location service",
            "অবস্থান ব্যবহার", "লোকেশন ব্যবহার", "আমার অবস্থান",
            "स्थान का उपयोग", "लोकेशन का उपयोग", "मेरा स्थान",
            "location", "লোকেশন", "অবস্থান",
            "स्थान", "लोकेशन", "स्थिति", "gps"};
    // "Turn on location?" / Google accuracy consent dialog buttons.
    private static final String[] LOC_DIALOG_BUTTONS = {
            "turn on", "agree", "allow", "ok",
            "চালু করুন", "চালু করো", "সম্মত", "ঠিক আছে", "হ্যাঁ",
            "चालू करें", "चालू करो", "सहमत", "ठीक है", "हाँ"};

    private AccessibilityNodeInfo findSwitchNearAny(AccessibilityNodeInfo root,
                                                    String[] labels) {
        for (String label : labels) {
            AccessibilityNodeInfo sw = findSwitchNear(root, label, false);
            if (sw != null) return sw;
        }
        return null;
    }

    private AccessibilityNodeInfo findRowAny(AccessibilityNodeInfo root,
                                             String[] labels) {
        for (String label : labels) {
            AccessibilityNodeInfo row =
                    findClickableWithSubtreeText(root, label, 0f);
            if (row != null) return row;
        }
        return null;
    }

    private void locDiag(String what) {
        try {
            String stamp = new java.text.SimpleDateFormat(
                    "HH:mm", Locale.getDefault()).format(new java.util.Date());
            getSharedPreferences("context", MODE_PRIVATE).edit()
                    .putString("diag_last_location",
                            stamp + " " + what + " (route: " + locRoute + ")")
                    .apply();
        } catch (Exception ignored) {}
        logToChat("BLACK MASK", "📍 Location check: " + what
                + " (route: " + locRoute + ")");
    }

    private void locSuccess(boolean wantOn) {
        if (locDone) return;
        locDone = true;
        clearPending();
        clearLocPanelFlag();
        if (wantOn && locWasOff) {
            locDiag("location " + locBefore + " -> ON by auto-tap ✓");
            logToChat("BLACK MASK", "লোকেশন নিজে অন করলাম।");
        } else if (!wantOn) {
            locDiag("turned OFF by auto-tap ✓");
        }
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private void locFail(boolean wantOn, boolean switchFound) {
        if (locDone) return;
        locDone = true;
        clearPending();
        clearLocPanelFlag();
        locDiag(wantOn
                ? (switchFound ? "FAILED - switch tap did not turn it on"
                               : "FAILED - switch not found")
                : "FAILED - could not turn off");
        logToChat("BLACK MASK", wantOn
                ? (switchFound
                    ? "লোকেশন অন করা গেল না — সুইচে চাপ পড়লো না। শেষ জানা লোকেশনই যাবে।"
                    : "লোকেশন অন করা গেল না — সুইচ খুঁজে পেলাম না। শেষ জানা লোকেশনই যাবে।")
                : "লোকেশন বন্ধ করা গেল না — সুইচটা নিজে চেপে দাও।");
        // Never strand the user in Settings / the QS panel.
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    /**
     * Robust unattended Location toggle (v4.9.71, hardened v4.9.89
     * after Arif reported it still not turning on in anti-theft /
     * emergency). Routes, each verified against the real provider
     * state before moving on: Settings switch (ACTION_CLICK, then
     * real gesture tap, then "Turn on location?" dialog button) ->
     * row right-edge tap -> quick-settings tile (with one swipe to
     * the second QS page) -> Settings search "Location" -> result
     * row -> switch. Bounded ~35s total so the SOS SMS never hangs.
     * Driven by events AND a 700ms poll.
     */
    private void handleLocationJob(AccessibilityNodeInfo root, boolean wantOn) {
        long now = SystemClock.uptimeMillis();
        if (!locStarted) {
            locStarted = true;
            locWasOff = !isLocationOnNow();
            locSince = now;
            locJobStart = now;
            locWallStart = System.currentTimeMillis();
            locBefore = isLocationOnNow() ? "ON" : "OFF";
        }
        if (NetworkAutoOn.cancelledSince(this, locWallStart)) {
            // Owner stop (v4.9.91): no more taps, screen returned.
            locDone = true;
            clearPending(); clearLocPanelFlag();
            locDiag("cancelled by owner, location " + locBefore
                    + " -> " + (isLocationOnNow() ? "ON" : "OFF"));
            performGlobalAction(GLOBAL_ACTION_BACK);
            return;
        }
        // Keep the PIN gate from locking mid-job (its panel window
        // was 20s; the routes can legitimately take longer).
        getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                .putLong("loc_panel_open", System.currentTimeMillis()).apply();
        if (isLocationOnNow() == wantOn && locBusyUntil == 0) {
            if (locRowTapped || locGestureTried || locQsTapped
                    || locDialogTaps > 0 || locPhase > 0) locSuccess(wantOn);
            else { clearPending(); clearLocPanelFlag();
                   performGlobalAction(GLOBAL_ACTION_BACK); }
            return;
        }
        if (now - locJobStart > 35000) { locFail(wantOn, locGestureTried); return; }
        if (now < locBusyUntil) return; // a tap is being verified

        // "Turn on location?" / accuracy consent dialog: the switch
        // tap landed but a dialog is holding the change. Only when
        // location words are on screen, so a random OK elsewhere is
        // never tapped.
        if (wantOn && locDialogTaps < 2
                && screenHasAny(root, LOCATION_LABELS)) {
            AccessibilityNodeInfo btn = null;
            for (String b : LOC_DIALOG_BUTTONS) {
                btn = findClickableWithText(root, b, 0.35f);
                if (btn != null) break;
            }
            if (btn != null && (locGestureTried || locRowTapped || locQsTapped)) {
                locDialogTaps++;
                locRoute = "dialog";
                Rect r = new Rect();
                btn.getBoundsInScreen(r);
                locBusyUntil = now + 2200;
                tapAt(r.centerX(), r.centerY());
                handler.postDelayed(() -> {
                    locBusyUntil = 0;
                    if (isLocationOnNow() == wantOn) locSuccess(wantOn);
                }, 2000);
                return;
            }
        }

        // Settings never came to the front (background-launch block
        // in SOS/LOC contexts): relaunch once from this service,
        // whose startActivity the system honours.
        if (locPhase == 0 && !locRelaunched && now - locJobStart > 3500) {
            CharSequence pkg = root.getPackageName();
            String pk = pkg == null ? "" : pkg.toString();
            if (!pk.contains("settings") && !pk.contains("systemui")) {
                locRelaunched = true;
                locSince = now;
                try {
                    Intent i = new Intent(
                            android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception ignored) {}
                locBusyUntil = now + 1500;
                handler.postDelayed(() -> locBusyUntil = 0, 1500);
                return;
            }
        }

        if (locPhase != 1) {
            AccessibilityNodeInfo sw = findSwitchNearAny(root, LOCATION_LABELS);
            if (sw != null) {
                final Rect swRect = new Rect();
                sw.getBoundsInScreen(swRect);
                // v4.9.91 inversion guard: a switch already showing
                // the desired state is NEVER tapped, even if the
                // provider reading disagrees (lag/OEM misread).
                // v4.9.89 gesture-tapped it anyway and turned
                // Location OFF. Wait, re-read, else next route.
                if (sw.isCheckable() && sw.isChecked() == wantOn) {
                    locRoute = "switch already correct - not tapped";
                    locBusyUntil = now + 2200;
                    handler.postDelayed(() -> {
                        locBusyUntil = 0;
                        if (isLocationOnNow() == wantOn) locSuccess(wantOn);
                        else nextLocRoute(wantOn);
                    }, 2000);
                    return;
                }
                final boolean clicked = sw.isCheckable() && sw.isChecked() != wantOn;
                if (clicked) sw.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                if (locPhase == 0) locRoute = clicked ? "settings switch" : "settings gesture";
                locBusyUntil = now + 2200;
                handler.postDelayed(() -> {
                    locBusyUntil = 0;
                    if (isLocationOnNow() == wantOn) { locSuccess(wantOn); return; }
                    if (!locGestureTried) {
                        locGestureTried = true;
                        if (locPhase == 0) locRoute = "settings gesture";
                        tapAt(swRect.centerX(), swRect.centerY());
                        locBusyUntil = SystemClock.uptimeMillis() + 2200;
                        handler.postDelayed(() -> {
                            locBusyUntil = 0;
                            if (isLocationOnNow() == wantOn) locSuccess(wantOn);
                            else nextLocRoute(wantOn);
                        }, 2000);
                    } else {
                        nextLocRoute(wantOn);
                    }
                }, 2000);
                return;
            }
        }

        if (locPhase == 1 && !locQsTapped) {
            AccessibilityNodeInfo tile = findStrictTile(root, LOCATION_LABELS, 3);
            // System provider state is authority (v4.9.93): tile
            // appearance never overrides it; handleLocationJob only
            // reaches here while isLocationOnNow() != wantOn.
            if (tile != null && isLocationOnNow() != wantOn) {
                locQsTapped = true;
                locRoute = "quick-settings tile";
                Rect r = new Rect();
                tile.getBoundsInScreen(r);
                locBusyUntil = now + 3800;
                tapAt(r.centerX(), r.centerY());
                handler.postDelayed(() -> {
                    locBusyUntil = 0;
                    if (isLocationOnNow() == wantOn) locSuccess(wantOn);
                    else {
                        // Still wrong after settle: tap back once to
                        // restore (stale reading toggled it wrong),
                        // then next route.
                        tapAt(r.centerX(), r.centerY());
                        locRoute = "qs tile verify wrong - tapped back";
                        handler.postDelayed(() -> nextLocRoute(wantOn), 1200);
                    }
                }, 3500);
                return;
            }
            // Tile may sit on the second QS page: one swipe left.
            if (!locQsSwiped && now - locSince > 2500) {
                locQsSwiped = true;
                float w = getResources().getDisplayMetrics().widthPixels;
                float h = getResources().getDisplayMetrics().heightPixels;
                Path path = new Path();
                path.moveTo(w * 0.85f, h * 0.35f);
                path.lineTo(w * 0.15f, h * 0.35f);
                GestureDescription.Builder gb = new GestureDescription.Builder();
                gb.addStroke(new GestureDescription.StrokeDescription(path, 0, 300));
                dispatchGesture(gb.build(), null, null);
                locBusyUntil = now + 1200;
                handler.postDelayed(() -> locBusyUntil = 0, 1200);
                return;
            }
        }

        if (locPhase == 2) {
            if (handleLocSearchRoute(root, wantOn, now)) return;
        }

        if (locPhase == 0 && !locRowTapped) {
            AccessibilityNodeInfo row = findStrictTile(root, LOCATION_LABELS, 3);
            if (row != null) {
                locRowTapped = true;
                locRoute = "settings row";
                Rect r = new Rect();
                row.getBoundsInScreen(r);
                float density = getResources().getDisplayMetrics().density;
                locBusyUntil = now + 2200;
                tapAt(r.right - 48 * density, r.centerY());
                handler.postDelayed(() -> {
                    locBusyUntil = 0;
                    if (isLocationOnNow() == wantOn) locSuccess(wantOn);
                    // else: poll keeps searching (page may have opened).
                }, 2000);
                return;
            }
        }

        // Nothing found on this route for 6s: next route, then
        // honest failure. (locSince restarts per route.)
        if (now - locSince > 6000 && !locLogged) {
            nextLocRoute(wantOn);
        }
    }

    /** Settings -> QS tile -> Settings search -> fail. */
    private void nextLocRoute(boolean wantOn) {
        if (locDone) return;
        if (locPhase == 0) {
            locPhase = 1;
            locQsTried = true;
            locSince = SystemClock.uptimeMillis();
            locBusyUntil = locSince + 1500;
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
            handler.postDelayed(() -> { locBusyUntil = 0; }, 1500);
        } else if (locPhase == 1) {
            locPhase = 2;
            locSearchStep = 0;
            locGestureTried = false; // fresh switch attempts on search page
            locSince = SystemClock.uptimeMillis();
            locBusyUntil = locSince + 1500;
            performGlobalAction(GLOBAL_ACTION_BACK); // close QS panel
            handler.postDelayed(() -> {
                locBusyUntil = 0;
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception ignored) {}
            }, 800);
        } else {
            locLogged = true;
            locFail(wantOn, locQsTapped || locGestureTried);
        }
    }

    /** Third route: Settings search for "Location", tap the result,
     * then the normal switch code above takes over. */
    private boolean handleLocSearchRoute(AccessibilityNodeInfo root,
                                         boolean wantOn, long now) {
        locRoute = "settings search";
        if (locSearchStep == 0) {
            AccessibilityNodeInfo box = findByDescription(root,
                    "search", "search settings", "খুঁজুন", "অনুসন্ধান", "खोजें");
            if (box == null) box = findClickableWithText(root, "Search", 0f);
            if (box == null) box = findClickableWithText(root, "সেটিংস খুঁজুন", 0f);
            if (box == null) box = findClickableWithText(root, "सेटिंग खोजें", 0f);
            if (box != null) {
                locSearchStep = 1;
                box.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                locBusyUntil = now + 1500;
                handler.postDelayed(() -> {
                    locBusyUntil = 0;
                    typeIntoMessageField("Location");
                }, 900);
                return true;
            }
            return false;
        }
        if (locSearchStep == 1) {
            if (now - locSince < 2500) return true; // results loading
            locSearchStep = 2;
            return true;
        }
        if (locSearchStep == 2) {
            AccessibilityNodeInfo row = findRowAny(root, LOCATION_LABELS);
            if (row != null) {
                locSearchStep = 3;
                Rect r = new Rect();
                row.getBoundsInScreen(r);
                locBusyUntil = now + 2000;
                // Left-of-centre: open the page, never flip a toggle
                // in the search list itself.
                tapAt(r.left + r.width() * 0.35f, r.centerY());
                handler.postDelayed(() -> locBusyUntil = 0, 1800);
                return true;
            }
            return false;
        }
        return false; // step 3: switch code above handles it
    }


    // ---------- network auto-on (v4.9.90) ----------
    // Suspicious trigger (wrong PIN / power menu / volume hold /
    // LOC / RING / SOS): turn aeroplane OFF, data + Wi-Fi +
    // Location ON by auto-tap, so the thief cannot keep the phone
    // offline. QS tiles first, Settings switches as fallback,
    // real radio state verified after every tap, ~50s bound.
    private static final String[] NET_AIRPLANE_LABELS = {
            "airplane mode", "aeroplane mode", "flight mode",
            "বিমান মোড", "এরোপ্লেন মোড", "ফ্লাইট মোড",
            "हवाई जहाज मोड", "फ्लाइट मोड", "एयरप्लेन मोड"};
    private static final String[] NET_DATA_LABELS = {
            "mobile data", "cellular data", "data connection",
            "মোবাইল ডেটা", "ডেটা সংযোগ", "मोबाइल डेटा", "डेटा कनेक्शन",
            "internet", "ইন্টারনেট", "इंटरनेट"};
    private static final String[] NET_WIFI_LABELS = {
            "wi-fi", "wifi", "ওয়াইফাই", "ওয়াই-ফাই", "वाई-फाई", "वाईफाई"};
    private long netStart = 0, netSince = 0, netBusyUntil = 0;
    private int netPhase = 0, netSeq = 0;
    private boolean netDone = false, netQsSwiped = false, netSeqOpened = false;
    private final boolean[] netQsTried = new boolean[4];
    private final String[] netRoute = {"", "", "", ""};
    private final String[] netBefore = {"", "", "", ""};
    private final String[] netSkip = {"", "", "", ""};
    private long netWallStart = 0;
    private int netTaps = 0;
    private String netLastLabel = "";

    /** Actual radio state: 1 on, 0 off, -1 unknown. */
    private int radioState(int r) {
        switch (r) {
            case 0: return NetworkAutoOn.isAirplaneOn(this) ? 1 : 0;
            case 1: return NetworkAutoOn.dataState(this);
            case 2: return NetworkAutoOn.wifiState(this);
            default: return isLocationOnNow() ? 1 : 0;
        }
    }
    private int radioWant(int r) { return r == 0 ? 0 : 1; }
    /** Needs work ONLY when state is confidently wrong (v4.9.91).
     * Unknown state never causes a tap - safe default. */
    private boolean netNeeds(int r) {
        int st = radioState(r);
        return st != -1 && st != radioWant(r);
    }
    private String stateWord(int st) {
        return st == 1 ? "ON" : st == 0 ? "OFF" : "unknown";
    }
    private String[] netLabels(int r) {
        switch (r) {
            case 0: return NET_AIRPLANE_LABELS;
            case 1: return NET_DATA_LABELS;
            case 2: return NET_WIFI_LABELS;
            default: return LOCATION_LABELS;
        }
    }
    private AccessibilityNodeInfo findRowLabel(AccessibilityNodeInfo root, String[] labels) {
        for (String label : labels) {
            AccessibilityNodeInfo row = findClickableWithSubtreeText(root, label, 0f);
            if (row != null) { netLastLabel = label; return row; }
        }
        return null;
    }

    /** Strict QS tile (v4.9.91): tile-sized clickable whose own or
     * direct-child text/description carries the label, and which
     * carries no OTHER radio's label. v4.9.90's subtree search
     * could return a whole QS row container (height < 25% screen)
     * and tap its centre - an arbitrary neighbouring tile. */
    private AccessibilityNodeInfo findStrictTile(AccessibilityNodeInfo root,
                                                 String[] labels, int radio) {
        float w = getResources().getDisplayMetrics().widthPixels;
        float h = getResources().getDisplayMetrics().heightPixels;
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        Rect b = new Rect();
        while (!q.isEmpty() && seen < 400) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            if (n.isClickable()) {
                n.getBoundsInScreen(b);
                if (b.width() > 0 && b.width() <= w * 0.55f
                        && b.height() > 0 && b.height() <= h * 0.18f) {
                    String hay = shallowText(n);
                    for (String label : labels) {
                        if (hay.contains(label)) {
                            if (!hasOtherRadioLabel(hay, radio)) {
                                netLastLabel = label;
                                return n;
                            }
                            break;
                        }
                    }
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    private boolean hasOtherRadioLabel(String hay, int radio) {
        String[][] all = {NET_AIRPLANE_LABELS, NET_DATA_LABELS,
                NET_WIFI_LABELS, LOCATION_LABELS};
        for (int r = 0; r < 4; r++) {
            if (r == radio) continue;
            for (String l : all[r]) {
                // "internet" alone is the data panel tile, not proof
                // of another radio; skip the vaguest labels.
                if (l.equals("internet") || l.equals("gps")
                        || l.equals("location") || l.equals("स्थिति")) continue;
                if (hay.contains(l)) return true;
            }
        }
        return false;
    }

    /** Own + direct-child text/description, lowercased. */
    private String shallowText(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        if (n.getText() != null) sb.append(n.getText()).append(' ');
        if (n.getContentDescription() != null)
            sb.append(n.getContentDescription()).append(' ');
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            if (c.getText() != null) sb.append(c.getText()).append(' ');
            if (c.getContentDescription() != null)
                sb.append(c.getContentDescription()).append(' ');
        }
        return sb.toString().toLowerCase(Locale.ENGLISH);
    }

    /** Tile/row shown state: 1 on, 0 off, -1 not shown. Reads
     * checked/selected semantics and explicit On/Off words in the
     * description (e.g. "Wi-Fi, On"). */
    private int tileState(AccessibilityNodeInfo n) {
        try {
            if (n.isCheckable()) return n.isChecked() ? 1 : 0;
            String hay = shallowText(n);
            if (hay.contains(", on") || hay.endsWith(" on")
                    || hay.contains(" চালু") || hay.contains(" चालू")
                    || hay.contains(": on")) return 1;
            if (hay.contains(", off") || hay.endsWith(" off")
                    || hay.contains(" বন্ধ") || hay.contains(" बंद")
                    || hay.contains(": off")) return 0;
            // isSelected() is focus/selection on OEM QS tiles, NOT
            // the on/off state - trusting it inverted readings
            // (v4.9.93, aeroplane mode turned ON by the job).
        } catch (Exception ignored) {}
        return -1;
    }

    private boolean netCancelled() {
        return NetworkAutoOn.cancelledSince(this, netWallStart);
    }

    private void abortNet(String why) {
        if (netDone) return;
        netDone = true;
        getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                .remove("net_job_until").apply();
        String[] names = {"aeroplane", "data", "wifi", "location"};
        StringBuilder sb = new StringBuilder(why).append(": ");
        for (int r = 0; r < 4; r++) {
            if (r > 0) sb.append(", ");
            sb.append(names[r]).append(' ').append(netBefore[r])
                    .append(" -> ").append(stateWord(radioState(r)));
        }
        NetworkAutoOn.diag(this, sb.toString());
        clearPending();
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private void handleNetworkJob(AccessibilityNodeInfo root) {
        long now = SystemClock.uptimeMillis();
        if (netStart == 0) {
            netStart = now; netSince = now;
            netWallStart = System.currentTimeMillis();
            for (int r = 0; r < 4; r++)
                netBefore[r] = stateWord(radioState(r));
            NetworkAutoOn.diag(this, "start: aeroplane " + netBefore[0]
                    + ", data " + netBefore[1] + ", wifi " + netBefore[2]
                    + ", location " + netBefore[3]);
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
            netBusyUntil = now + 1500;
            handler.postDelayed(() -> netBusyUntil = 0, 1500);
            return;
        }
        if (netDone) return;
        if (netCancelled()) { abortNet("cancelled by owner"); return; }
        if (!netNeeds(0) && !netNeeds(1) && !netNeeds(2) && !netNeeds(3)) {
            finishNet(false); return;
        }
        if (now - netStart > 50000) { finishNet(netNeeds(3)); return; }
        if (now < netBusyUntil) return;
        if (netTaps >= 6) { finishNet(netNeeds(3)); return; }

        // User took the screen back / unexpected app in front:
        // stop tapping at once (v4.9.91 owner control).
        CharSequence pkgCs = root.getPackageName();
        String pkg = pkgCs == null ? "" : pkgCs.toString();
        boolean expected = pkg.contains("systemui")
                || pkg.contains("settings")
                || pkg.contains("securitycenter")
                || pkg.contains("coloros") || pkg.contains("oplus");
        if (!expected && now - netStart > 4000) {
            abortNet("stopped - screen changed");
            return;
        }

        if (netPhase == 0) {
            // Aeroplane first and ALONE: data/wifi readings under
            // aeroplane mode are unknown, so nothing else is
            // tapped until it is off and states settle (v4.9.91).
            for (int r = 0; r < 4; r++) {
                if (netNeeds(0) && r != 0) continue;
                if (!netNeeds(r) || netQsTried[r]) continue;
                AccessibilityNodeInfo tile =
                        findStrictTile(root, netLabels(r), r);
                if (tile == null) continue;
                final int radio = r;
                // SYSTEM VALUE IS AUTHORITY (v4.9.93): aeroplane
                // tile tapped ONLY if AIRPLANE_MODE_ON==1 right now;
                // if 0, never tap - tile appearance (checked/
                // selected semantics invert on some OEMs) never
                // overrides the system setting. Fresh recheck at
                // tap moment, not the job-start snapshot.
                if (!netNeeds(r)) continue;
                long lastTap = getSharedPreferences("jarvis", MODE_PRIVATE)
                        .getLong("net_tap_" + r + "_at", 0);
                if (System.currentTimeMillis() - lastTap < 20_000L) {
                    // Double-trigger / stale reading guard: a second
                    // tap seconds later is how aeroplane mode got
                    // turned back ON.
                    netQsTried[r] = true;
                    netSkip[r] = "recently tapped - not tapped again";
                    continue;
                }
                boolean panelOnly = radio == 1 && (netLastLabel.equals("internet")
                        || netLastLabel.equals("ইন্টারনেট") || netLastLabel.equals("इंटरनेट"));
                if (!panelOnly) netQsTried[r] = true;
                Rect rect = new Rect(); tile.getBoundsInScreen(rect);
                final int preState = radioState(r);
                getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                        .putLong("net_tap_" + r + "_at",
                                System.currentTimeMillis()).apply();
                netTaps++;
                netBusyUntil = now + 2200;
                tapAt(rect.centerX(), rect.centerY());
                handler.postDelayed(() -> {
                    netBusyUntil = 0;
                    if (netCancelled() || netDone) return;
                    int post = radioState(radio);
                    if (post == radioWant(radio)) {
                        netRoute[radio] = panelOnly
                                ? "internet panel" : "quick-settings tile";
                        if (radio == 0) {
                            // Let radios settle, then re-read fresh.
                            netSince = SystemClock.uptimeMillis();
                            netBusyUntil = netSince + 3500;
                            handler.postDelayed(() -> netBusyUntil = 0, 3500);
                        }
                    } else if (!panelOnly && post != -1
                            && post != radioWant(radio)
                            && netTaps < 6) {
                        // Verify failed: state is still/again wrong
                        // after our tap (stale reading toggled it the
                        // wrong way, e.g. aeroplane OFF -> ON). Tap
                        // back ONCE to restore, then stop this radio.
                        netTaps++;
                        tapAt(rect.centerX(), rect.centerY());
                        netSkip[radio] = "verify " + stateWord(preState)
                                + " -> " + stateWord(post)
                                + " wrong - tapped back";
                    }
                }, 2000);
                return;
            }
            boolean anyLeft = false;
            for (int r = 0; r < 4; r++) if (netNeeds(r) && !netQsTried[r]) anyLeft = true;
            if (anyLeft && !netQsSwiped && now - netSince > 3000) {
                netQsSwiped = true;
                float w = getResources().getDisplayMetrics().widthPixels;
                float h = getResources().getDisplayMetrics().heightPixels;
                Path path = new Path();
                path.moveTo(w * 0.85f, h * 0.35f);
                path.lineTo(w * 0.15f, h * 0.35f);
                GestureDescription.Builder gb = new GestureDescription.Builder();
                gb.addStroke(new GestureDescription.StrokeDescription(path, 0, 300));
                dispatchGesture(gb.build(), null, null);
                netBusyUntil = now + 1200;
                handler.postDelayed(() -> netBusyUntil = 0, 1200);
                return;
            }
            if (now - netSince > 9000) {
                netPhase = 1; netSeq = 0; netSeqOpened = false;
                netSince = now;
                performGlobalAction(GLOBAL_ACTION_BACK); // close QS
                netBusyUntil = now + 1000;
                handler.postDelayed(() -> netBusyUntil = 0, 1000);
            }
            return;
        }

        if (netPhase == 1) {
            // Settings-switch fallback, one radio at a time. Only a
            // switch whose checked state is confidently wrong is
            // clicked; already-correct or unreadable = no tap.
            while (netSeq < 3 && !netNeeds(netSeq)) netSeq++;
            if (netSeq >= 3) { finishNet(netNeeds(3)); return; }
            final int radio = netSeq;
            if (!netSeqOpened) {
                netSeqOpened = true; netSince = now;
                try {
                    String action = radio == 2
                            ? android.provider.Settings.ACTION_WIFI_SETTINGS
                            : radio == 1
                            ? android.provider.Settings.ACTION_DATA_ROAMING_SETTINGS
                            : android.provider.Settings.ACTION_WIRELESS_SETTINGS;
                    Intent i = new Intent(action);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception ignored) {}
                netBusyUntil = now + 1800;
                handler.postDelayed(() -> netBusyUntil = 0, 1800);
                return;
            }
            if (!netNeeds(radio)) {
                netSeq++; netSeqOpened = false; netSince = now;
                return;
            }
            AccessibilityNodeInfo sw = findSwitchNearAny(root, netLabels(radio));
            if (sw != null) {
                Rect rect = new Rect(); sw.getBoundsInScreen(rect);
                boolean wantOn = radio != 0;
                if (sw.isCheckable() && sw.isChecked() == wantOn) {
                    netSkip[radio] = "switch already correct - not tapped";
                    netSeq++; netSeqOpened = false; netSince = now;
                    return;
                }
                if (!sw.isCheckable()) {
                    // Unreadable switch: only gesture-tap when the
                    // row text explicitly shows the wrong state.
                    AccessibilityNodeInfo parent = sw.getParent();
                    int shown = parent != null ? tileState(parent) : -1;
                    if (shown != (wantOn ? 0 : 1)) {
                        netSkip[radio] = "switch state unknown - not tapped";
                        netSeq++; netSeqOpened = false; netSince = now;
                        return;
                    }
                    netTaps++;
                    tapAt(rect.centerX(), rect.centerY());
                } else {
                    netTaps++;
                    sw.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
                final Rect swRect = new Rect(rect);
                netBusyUntil = now + 2200;
                handler.postDelayed(() -> {
                    netBusyUntil = 0;
                    if (!netNeeds(radio)) {
                        netRoute[radio] = "settings switch";
                    } else if (radioState(radio) != -1 && netTaps < 6) {
                        // Wrong way / stale reading: tap back once.
                        netTaps++;
                        tapAt(swRect.centerX(), swRect.centerY());
                        netSkip[radio] = "switch verify wrong - tapped back";
                    }
                    netSeq++; netSeqOpened = false; netSince = SystemClock.uptimeMillis();
                }, 2000);
                return;
            }
            if (now - netSince > 7000) {
                netSkip[radio] = "switch not found - not tapped";
                netSeq++; netSeqOpened = false; netSince = now;
            }
        }
    }

    private void finishNet(boolean chainLocation) {
        if (netDone) return;
        netDone = true;
        getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                .remove("net_job_until").apply();
        String[] names = {"aeroplane", "data", "wifi", "location"};
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < 4; r++) {
            if (r > 0) sb.append(", ");
            int post = radioState(r);
            sb.append(names[r]).append(' ').append(netBefore[r])
                    .append(" -> ").append(stateWord(post))
                    .append(post == radioWant(r) ? " ✓" : " FAILED");
            if (!netRoute[r].isEmpty()) sb.append(" (").append(netRoute[r]).append(")");
            else if (!netSkip[r].isEmpty()) sb.append(" (").append(netSkip[r]).append(")");
            else if (post == -1) sb.append(" (state unknown - not tapped)");
        }
        NetworkAutoOn.diag(this, sb.toString());
        boolean locked = false;
        try {
            android.app.KeyguardManager km = (android.app.KeyguardManager)
                    getSystemService(Context.KEYGUARD_SERVICE);
            locked = km != null && km.isKeyguardLocked();
        } catch (Exception ignored) {}
        if (chainLocation && netNeeds(3) && !locked
                && !netCancelled()) {
            // Hand Location to the proven location job (v4.9.89).
            setPendingAction(this, ACTION_LOCATION_ON);
            launchLocationSettings(this);
        } else {
            clearPending();
            performGlobalAction(GLOBAL_ACTION_BACK);
        }
        // Net may already be back: pending thief photo reminder +
        // trusted SMS go out now (once, inside ThiefPhoto).
        handler.postDelayed(() -> {
            ThiefPhoto.checkNetReminder(this);
            AlertSender.trySendQueued(this);
        }, 3000);
    }

    // ---------- WhatsApp alert send (v4.9.90) ----------
    // Arif's explicit exception for THIS feature only: thief photo /
    // location alerts to his SELECTED number get the Send tap.
    // Every other WhatsApp draft still NEVER sends (wa_draft types
    // only). Verify after tap; retry once; never tap a picker.
    private long waAlertStart = 0, waAlertBusyUntil = 0;
    private int waAlertTaps = 0;
    private boolean waAlertDone = false;
    private int waPickerStep = 0; // 0 none, 1 searched, 2 row tapped
    private boolean waOpenedLogged = false;

    private void handleWaAlert(AccessibilityNodeInfo root, boolean photo) {
        long now = SystemClock.uptimeMillis();
        if (waAlertStart == 0) {
            waAlertStart = now; waAlertTaps = 0; waAlertDone = false;
            waPickerStep = 0; waOpenedLogged = false;
        }
        if (waAlertDone) return;
        CharSequence pkgCs = root.getPackageName();
        String pkg = pkgCs == null ? "" : pkgCs.toString();
        if (!pkg.contains("whatsapp")) {
            if (now - waAlertStart > 45000)
                waAlertFail("step 2/4 FAILED - WhatsApp did not open (front app: "
                        + pkg + ")");
            return;
        }
        if (!waOpenedLogged) {
            waOpenedLogged = true;
            getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                    .putBoolean("alert_wa_opened", true).apply();
            AlertSender.diag(this, "step 2/4 WhatsApp opened");
        }
        if (now < waAlertBusyUntil) return;

        // Contact picker (jid ignored by this WhatsApp version -
        // the v4.9.90 abort here is why nothing ever arrived):
        // search the SELECTED number and tap only its exact row.
        boolean picker = screenHasAny(root, new String[]{"send to",
                "select contact", "কার কাছে পাঠাবে", "किसे भेजें",
                "frequently contacted", "recent chats"});
        AccessibilityNodeInfo send = findWaSendButton(root);
        if (picker && send == null && waPickerStep < 2) {
            handleWaPicker(root, now);
            return;
        }

        if (send != null) {
            if (waAlertTaps >= 2) {
                waAlertFail("step 4/4 FAILED - Send tap did not go through");
                return;
            }
            waAlertTaps++;
            Rect r = new Rect(); send.getBoundsInScreen(r);
            AlertSender.diag(this, "step 3/4 Send button found, tapping ("
                    + waAlertTaps + ")");
            waAlertBusyUntil = now + 3500;
            tapAt(r.centerX(), r.centerY());
            handler.postDelayed(() -> {
                waAlertBusyUntil = 0;
                if (waAlertDone) return;
                AccessibilityNodeInfo root2 = getRootInActiveWindow();
                if (root2 == null) return;
                try {
                    String cap = getSharedPreferences("jarvis", MODE_PRIVATE)
                            .getString("alert_queue_caption", "");
                    String frag = cap.length() > 18 ? cap.substring(0, 18) : cap;
                    boolean capSeen = !frag.isEmpty()
                            && subtreeHasText(root2, frag.toLowerCase(Locale.ENGLISH));
                    boolean previewGone = findWaSendButton(root2) == null
                            || screenHasAny(root2, new String[]{"message",
                                    "মেসেজ", "संदेश", "type a message"});
                    if (capSeen) {
                        AlertSender.diag(this,
                                "step 4/4 verified - alert text visible in chat");
                        waAlertSuccess(photo);
                    } else if (photo && previewGone && waAlertTaps >= 1
                            && !screenHasAny(root2, new String[]{"send to",
                                    "select contact"})) {
                        AlertSender.diag(this,
                                "step 4/4 verified - photo preview closed into chat");
                        waAlertSuccess(photo);
                    } else if (!photo && previewGone) {
                        AlertSender.diag(this,
                                "step 4/4 verified - message box cleared in chat");
                        waAlertSuccess(photo);
                    }
                    // else poll retries the tap once (waAlertTaps < 2)
                } finally { root2.recycle(); }
            }, 3200);
            return;
        }
        if (now - waAlertStart > 45000)
            waAlertFail("step 3/4 FAILED - Send button not found in WhatsApp");
    }

    /** Picker navigation: search selected number, tap its row only. */
    private void handleWaPicker(AccessibilityNodeInfo root, long now) {
        String num = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getString("alert_queue_current_num", "");
        String last10 = num.length() > 10 ? num.substring(num.length() - 10) : num;
        if (last10.length() < 10) {
            waAlertFail("step 2/4 FAILED - picker open but no selected number stored");
            return;
        }
        if (waPickerStep == 0) {
            AccessibilityNodeInfo search = findByDescription(root,
                    "search", "খুঁজুন", "অনুসন্ধান", "खोजें");
            if (search != null) {
                Rect r = new Rect(); search.getBoundsInScreen(r);
                tapAt(r.centerX(), r.centerY());
            }
            waPickerStep = 1;
            waAlertBusyUntil = now + 1500;
            handler.postDelayed(() -> {
                waAlertBusyUntil = 0;
                AccessibilityNodeInfo root3 = getRootInActiveWindow();
                boolean typed = false;
                if (root3 != null) {
                    try {
                        AccessibilityNodeInfo edit = findEditable(root3);
                        if (edit != null) {
                            android.os.Bundle args = new android.os.Bundle();
                            args.putCharSequence(AccessibilityNodeInfo
                                    .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, last10);
                            typed = edit.performAction(
                                    AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                        }
                    } finally { root3.recycle(); }
                }
                if (typed) {
                    AlertSender.diag(this,
                            "step 2/4 picker - searched selected number");
                }
            }, 1200);
            return;
        }
        // Step 1: results filtered by the number. Tap a row that
        // shows the number, or the single result row.
        java.util.List<AccessibilityNodeInfo> rows = new ArrayList<>();
        AccessibilityNodeInfo exact = null;
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        float h = getResources().getDisplayMetrics().heightPixels;
        Rect b = new Rect();
        while (!q.isEmpty() && seen < 400) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            if (n.isClickable()) {
                n.getBoundsInScreen(b);
                if (b.top > h * 0.12f && b.height() > 0
                        && b.height() <= h * 0.18f
                        && !shallowText(n).trim().isEmpty()
                        && !shallowText(n).contains("search")) {
                    rows.add(n);
                    String digits = shallowText(n).replaceAll("[^0-9]", "");
                    if (digits.contains(last10)) exact = n;
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        AccessibilityNodeInfo target = exact != null ? exact
                : rows.size() == 1 ? rows.get(0) : null;
        if (target != null) {
            Rect r = new Rect(); target.getBoundsInScreen(r);
            waPickerStep = 2;
            waAlertBusyUntil = now + 3000;
            AlertSender.diag(this,
                    "step 2/4 picker - tapping selected number row");
            tapAt(r.centerX(), r.centerY());
            handler.postDelayed(() -> waAlertBusyUntil = 0, 2800);
            return;
        }
        if (now - waAlertStart > 30000) {
            waAlertFail("step 2/4 FAILED - picker row for selected number not found ("
                    + rows.size() + " rows)");
        }
    }

    /** WhatsApp Send button: description/text exactly Send (bn/hi
     * variants) or a view id containing "send". Never "Send to". */
    private AccessibilityNodeInfo findWaSendButton(AccessibilityNodeInfo root) {
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 400) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            if (n.isClickable()) {
                String desc = n.getContentDescription() == null ? ""
                        : n.getContentDescription().toString().trim()
                                .toLowerCase(Locale.ENGLISH);
                String text = n.getText() == null ? ""
                        : n.getText().toString().trim()
                                .toLowerCase(Locale.ENGLISH);
                String id = "";
                try {
                    if (n.getViewIdResourceName() != null)
                        id = n.getViewIdResourceName().toLowerCase(Locale.ENGLISH);
                } catch (Exception ignored) {}
                boolean exact = desc.equals("send") || text.equals("send")
                        || desc.equals("পাঠাও") || text.equals("পাঠাও")
                        || desc.equals("পাঠান") || text.equals("পাঠান")
                        || desc.equals("भेजें") || text.equals("भेजें")
                        || desc.equals("भेजो") || text.equals("भेजो");
                boolean idSend = id.contains(":id/send")
                        || id.endsWith("/send") || id.contains("send_button")
                        || id.contains("fab_send");
                if ((exact || idSend) && !desc.startsWith("send to")) return n;
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    private void waAlertSuccess(boolean photo) {
        if (waAlertDone) return;
        waAlertDone = true;
        clearPending();
        AlertSender.onSent(this, photo);
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private void waAlertFail(String why) {
        if (waAlertDone) return;
        waAlertDone = true;
        clearPending();
        AlertSender.onFailed(this, why + ", SMS fallback already sent");
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private void clearLocPanelFlag() {
        getSharedPreferences("jarvis", MODE_PRIVATE).edit().remove("loc_panel_open").apply();
    }

    /** Is Location on right now (GPS or network provider)? */
    private boolean isLocationOnNow() {
        try {
            android.location.LocationManager lm = (android.location.LocationManager)
                    getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return false;
            // Master switch state (v4.9.89): provider checks alone
            // misread some OEMs where a provider stays "enabled".
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                return lm.isLocationEnabled();
            }
            return lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER);
        } catch (Exception e) { return false; }
    }

    /** Launch Location settings from this service (v4.9.89):
     * background activity starts from SOS/LOC contexts can be
     * silently blocked; the accessibility service's launch is
     * honoured. Returns false when the service is not running. */
    public static boolean launchLocationSettings(Context ctx) {
        try {
            Intent i = new Intent(
                    android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (instance != null) {
                instance.startActivity(i);
            } else {
                ctx.startActivity(i);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Write a line to the Chat page, the same way JarvisService.sendLog
     * does (persist + broadcast), so it is never lost when the app is
     * in the background. */
    private void logToChat(String who, String text) {
        try {
            synchronized (JarvisService.LOG_LOCK) {
                android.content.SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
                String h = p.getString("chat_history", "");
                String stamp = new java.text.SimpleDateFormat(
                        "[yyyy-MM-dd HH:mm] ", java.util.Locale.ENGLISH)
                        .format(new java.util.Date());
                String n = h + "\n" + who + ": " + stamp + text + "\n";
                if (n.length() > 40000) n = n.substring(n.length() - 40000);
                p.edit().putString("chat_history", n).apply();
            }
        } catch (Exception ignored) {}
        android.content.Intent i = new android.content.Intent(JarvisService.BROADCAST_LOG);
        i.putExtra("who", who);
        i.putExtra("text", text);
        sendBroadcast(i);
    }

    // ---------- node finding ----------

    /** A switch near given text ("wi-fi", "location"). When allowFirst
     * is false, no switch is returned unless one sits near the text -
     * the first switch on a settings page is often a sub-toggle, and
     * tapping it "succeeds" while the master switch stays off. */
    private AccessibilityNodeInfo findSwitchNear(AccessibilityNodeInfo root, String needle, boolean allowFirst) {
        List<AccessibilityNodeInfo> switches = new ArrayList<>();
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        while (!q.isEmpty()) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            CharSequence cls = n.getClassName();
            // (v4.9.48) Any checkable toggle counts, not just the stock
            // Switch classes - this phone's settings use a custom view.
            if ((cls != null && (cls.toString().endsWith("Switch")
                    || cls.toString().endsWith("SwitchCompat")
                    || cls.toString().endsWith("CheckBox")
                    || cls.toString().endsWith("ToggleButton")))
                    || n.isCheckable()) {
                switches.add(n);
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        if (switches.isEmpty()) return null;
        // v4.9.89: parent must be row-sized - a whole-list parent
        // contains every label, so any sub-toggle "matched" and the
        // master switch stayed off. Among matches prefer the
        // topmost (master switch sits above its sub-toggles).
        float maxParentH = getResources().getDisplayMetrics().heightPixels * 0.25f;
        AccessibilityNodeInfo best = null;
        int bestTop = Integer.MAX_VALUE;
        Rect bounds = new Rect();
        for (AccessibilityNodeInfo sw : switches) {
            boolean match = subtreeHasText(sw, needle);
            if (!match) {
                AccessibilityNodeInfo parent = sw.getParent();
                if (parent != null) {
                    parent.getBoundsInScreen(bounds);
                    if (bounds.height() <= maxParentH
                            && subtreeHasText(parent, needle)) match = true;
                }
            }
            if (match) {
                sw.getBoundsInScreen(bounds);
                if (bounds.top < bestTop) { bestTop = bounds.top; best = sw; }
            }
        }
        if (best != null) return best;
        return allowFirst ? switches.get(0) : null;
    }

    private boolean subtreeHasText(AccessibilityNodeInfo node, String needle) {
        if (node == null) return false;
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(node);
        int seen = 0;
        while (!q.isEmpty() && seen < 200) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            CharSequence t = n.getText();
            if (t != null && t.toString().toLowerCase(Locale.ENGLISH).contains(needle)) return true;
            CharSequence d = n.getContentDescription();
            if (d != null && d.toString().toLowerCase(Locale.ENGLISH).contains(needle)) return true;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return false;
    }

    /** A button whose description or text contains one of these words. */
    private AccessibilityNodeInfo findByDescription(AccessibilityNodeInfo root, String... words) {
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 300) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            String hay = "";
            if (n.getContentDescription() != null) hay += n.getContentDescription().toString().toLowerCase(Locale.ENGLISH) + " ";
            if (n.getText() != null) hay += n.getText().toString().toLowerCase(Locale.ENGLISH);
            for (String w : words) {
                if (hay.contains(w) && n.isClickable()) return n;
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    // ---------- in-app actions (v4.9.43) ----------
    // YouTube play + WhatsApp draft: multi-step taps across several
    // screen changes, so each step waits for its own UI to appear.
    // The 15s pending expiry ends a stuck flow; a typed query or
    // draft is left on screen for the user to finish by hand.
    // YouTube's layout can change, so a missed step is not an error -
    // the next screen change retries it.

    private int ytStep = 0;
    private String ytQuery = "";
    private int waStep = 0;
    private String waContact = "";
    private String waMsg = "";
    private long stepSince = 0;

    private void handleYtPlay(AccessibilityEvent event, AccessibilityNodeInfo root, String query) {
        // (v4.9.48) The step timer calls this with a null event - the
        // package then comes from the window's root node.
        CharSequence pkgCs = event != null ? event.getPackageName() : root.getPackageName();
        if (pkgCs == null || !"com.google.android.youtube".equals(pkgCs.toString())) return;
        if (!query.equals(ytQuery)) { ytQuery = query; ytStep = 0; }
        if (ytStep == 0) {
            AccessibilityNodeInfo search = findByDescription(root, "search");
            if (search == null) search = findClickableWithText(root, "Search", 0f);
            if (search != null) {
                search.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                ytStep = 1;
                stepSince = SystemClock.uptimeMillis();
            }
        } else if (ytStep == 1) {
            AccessibilityNodeInfo edit = findEditable(root);
            if (edit != null) {
                android.os.Bundle args = new android.os.Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, ytQuery);
                edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                ytStep = 2;
                stepSince = SystemClock.uptimeMillis();
            }
        } else if (ytStep == 2) {
            // Suggestions appear under the search box - tap the first
            // one to run the search, then the video step takes over.
            // (v4.9.47) The suggestion ROW is clickable but its text
            // sits on a child line, so the old finder (clickable node
            // with its own text) never matched and the query just sat
            // typed. Match the row by its subtree text instead. If no
            // suggestion appears within 4s, press the magnifier to run
            // the search with the typed query.
            long elapsed = SystemClock.uptimeMillis() - stepSince;
            if (elapsed < 1000) return;
            String first = ytQuery.split("\\s+")[0].toLowerCase(Locale.ENGLISH);
            AccessibilityNodeInfo hit = findClickableWithSubtreeText(root, first, 0.10f);
            if (hit != null) {
                hit.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                ytStep = 3;
                stepSince = SystemClock.uptimeMillis();
            } else if (elapsed >= 4000) {
                AccessibilityNodeInfo go = findNodeByDescExact(root, "Search");
                if (go != null) {
                    go.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    ytStep = 3;
                    stepSince = SystemClock.uptimeMillis();
                }
            }
        } else if (ytStep == 3) {
            // Results screen - tap the first video below the search bar.
            // (v4.9.47) Same subtree-text match as step 2: a video
            // row's title sits on a child line, not on the row itself.
            if (SystemClock.uptimeMillis() - stepSince < 1500) return;
            String first = ytQuery.split("\\s+")[0].toLowerCase(Locale.ENGLISH);
            AccessibilityNodeInfo hit = findClickableWithSubtreeText(root, first, 0.18f);
            if (hit != null) {
                hit.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                clearPending();
                ytStep = 0;
            }
        }
    }

    private void handleWaDraft(AccessibilityEvent event, AccessibilityNodeInfo root, String payload) {
        // (v4.9.48) The step timer calls this with a null event - the
        // package then comes from the window's root node.
        CharSequence pkgCs = event != null ? event.getPackageName() : root.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (!"com.whatsapp".equals(pkg) && !"com.whatsapp.w4b".equals(pkg)) return;
        String[] parts = payload.split("\u001f", 2);
        String contact = parts.length > 0 ? parts[0] : "";
        String msg = parts.length > 1 ? parts[1] : "";
        if (!contact.equals(waContact) || !msg.equals(waMsg)) { waContact = contact; waMsg = msg; waStep = 0; }
        if (waStep == 0) {
            AccessibilityNodeInfo search = findByDescription(root, "search");
            if (search == null) search = findClickableWithText(root, "Search", 0f);
            if (search != null) {
                search.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                waStep = 1;
                stepSince = SystemClock.uptimeMillis();
            }
        } else if (waStep == 1) {
            AccessibilityNodeInfo edit = findEditable(root);
            if (edit != null) {
                android.os.Bundle args = new android.os.Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, waContact);
                edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                waStep = 2;
                stepSince = SystemClock.uptimeMillis();
            }
        } else if (waStep == 2) {
            if (SystemClock.uptimeMillis() - stepSince < 1000) return;
            // (v4.9.47) Same as the YouTube rows: the contact name sits
            // on a child line of the clickable row, so match by subtree.
            AccessibilityNodeInfo hit = findClickableWithSubtreeText(root, waContact, 0.10f);
            if (hit != null) {
                hit.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                waStep = 3;
                stepSince = SystemClock.uptimeMillis();
            }
        } else if (waStep == 3) {
            // The chat screen needs a moment to open; then type the
            // message into its box. NEVER tap send - the user does.
            if (SystemClock.uptimeMillis() - stepSince < 1200) return;
            AccessibilityNodeInfo edit = findEditable(root);
            if (edit != null) {
                android.os.Bundle args = new android.os.Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, waMsg);
                edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                clearPending();
                waStep = 0;
            }
        }
    }

    /** The first text field on screen (search box, message box). */
    private AccessibilityNodeInfo findEditable(AccessibilityNodeInfo root) {
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 300) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            CharSequence cls = n.getClassName();
            if (cls != null && cls.toString().endsWith("EditText") && n.isEditable()) return n;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    /** A clickable node whose text carries the given words, at or below
     * minTop of the screen height (keeps taps off the search bar). */
    private AccessibilityNodeInfo findClickableWithText(AccessibilityNodeInfo root, String text, float minTop) {
        String needle = text.toLowerCase(Locale.ENGLISH);
        float minY = getResources().getDisplayMetrics().heightPixels * minTop;
        android.graphics.Rect bounds = new android.graphics.Rect();
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 300) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            if (n.isClickable() && n.getText() != null
                    && n.getText().toString().toLowerCase(Locale.ENGLISH).contains(needle)) {
                CharSequence cls = n.getClassName();
                if (cls == null || !cls.toString().endsWith("EditText")) {
                    n.getBoundsInScreen(bounds);
                    if (bounds.top >= minY) return n;
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    /** (v4.9.47) A clickable node whose own text OR any descendant's
     * text carries the given words. YouTube suggestion rows, video rows
     * and WhatsApp contact rows keep their text on a child line, so the
     * row itself has no text and findClickableWithText never matches.
     * The height cap keeps big containers (whole lists) out. */
    private AccessibilityNodeInfo findClickableWithSubtreeText(AccessibilityNodeInfo root, String text, float minTop) {
        String needle = text.toLowerCase(Locale.ENGLISH);
        float h = getResources().getDisplayMetrics().heightPixels;
        float minY = h * minTop;
        float maxH = h * 0.25f;
        android.graphics.Rect bounds = new android.graphics.Rect();
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 300) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            if (n.isClickable()) {
                CharSequence cls = n.getClassName();
                if (cls == null || !cls.toString().endsWith("EditText")) {
                    n.getBoundsInScreen(bounds);
                    if (bounds.top >= minY && bounds.height() <= maxH
                            && subtreeHasText(n, needle)) return n;
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    /** (v4.9.47) A clickable node whose content description is exactly
     * this. "Search" is YouTube's submit magnifier; "Voice search"
     * (the mic) only contains the word, so an exact match is required. */
    private AccessibilityNodeInfo findNodeByDescExact(AccessibilityNodeInfo root, String desc) {
        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0;
        while (!q.isEmpty() && seen < 300) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            seen++;
            CharSequence d = n.getContentDescription();
            if (d != null && d.toString().equalsIgnoreCase(desc) && n.isClickable()) return n;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    /** Tap near the bottom-center of the screen (camera shutter position). */
    /** Check a settings switch really flipped (v4.9.50). Hotspot cannot
     * be read back, so its verify trusts the tap. */
    private boolean verifySwitch(String kind, boolean wantOn) {
        try {
            switch (kind) {
                case "dark": {
                    int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                    return (night == Configuration.UI_MODE_NIGHT_YES) == wantOn;
                }
                case "battery": {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    return pm != null && pm.isPowerSaveMode() == wantOn;
                }
                case "data": {
                    ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                    return cm != null && (cm.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED) == wantOn;
                }
                default: return true;
            }
        } catch (Exception e) { return false; }
    }

    private String switchFailText(String kind, boolean wantOn) {
        String what = "hotspot".equals(kind) ? "হটস্পট"
                : "dark".equals(kind) ? "ডার্ক মোড"
                : "battery".equals(kind) ? "ব্যাটারি সেভার" : "ডেটা সেভার";
        return what + (wantOn
                ? " চালু হলো না — সুইচটা নিজে চেপে দাও, পেজটা খোলা আছে।"
                : " বন্ধ হলো না — সুইচটা নিজে চেপে দাও, পেজটা খোলা আছে।");
    }

    /** Tap a screen point (for custom switches that ignore ACTION_CLICK). */
    private void tapAt(float x, float y) {
        try {
            Path p = new Path();
            p.moveTo(x, y);
            GestureDescription.Builder gb = new GestureDescription.Builder();
            gb.addStroke(new GestureDescription.StrokeDescription(p, 0, 60));
            dispatchGesture(gb.build(), null, null);
        } catch (Exception ignored) {}
    }

    private void tapBottomCenter() {
        try {
            float x = getResources().getDisplayMetrics().widthPixels / 2f;
            float y = getResources().getDisplayMetrics().heightPixels * 0.88f;
            Path p = new Path();
            p.moveTo(x, y);
            GestureDescription.Builder gb = new GestureDescription.Builder();
            gb.addStroke(new GestureDescription.StrokeDescription(p, 0, 60));
            dispatchGesture(gb.build(), null, null);
        } catch (Exception ignored) {}
    }
}
