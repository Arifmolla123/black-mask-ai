package com.blackmask.jarvis;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Alert sending route (v4.9.90, Arif's explicit exception for THIS
 * feature only): "ছবি পাঠানোর বা লোকেশন পাঠানোর রাস্তা বানাও, SMS
 * কেনো, অন্য কোনো সিলেক্ট নম্বরে যাবে" - thief photo + location go
 * to his SELECTED number on WhatsApp (photo attached, accessibility
 * taps Send, verified), not just an SMS. Scope is strictly
 * thief-photo / location alerts to the selected number; every
 * other WhatsApp draft still is NEVER sent.
 *
 * Fallbacks in order: no net / WhatsApp missing -> SMS alert with
 * location (existing) + photo stays queued (max 7 days), retried
 * when net returns (network callback / boot / app open).
 */
public final class AlertSender {

    private static final long QUEUE_MAX_AGE_MS = 7L * 24 * 3600 * 1000;
    private AlertSender() {}

    /** Recipients = the ALREADY selected anti-theft trusted number
     * + emergency SOS numbers (Arif: no new number field). Deduped,
     * capped at 4, anti-theft number first. */
    public static java.util.List<String> recipients(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        java.util.List<String> out = new java.util.ArrayList<>();
        String[] keys = {"antitheft_num", "sos_num_1", "sos_num_2", "sos_num_3"};
        for (String k : keys) {
            String d = digits(p.getString(k, ""));
            if (d.length() >= 10 && !out.contains(d) && out.size() < 4) out.add(d);
        }
        return out;
    }

    static String digits(String num) {
        if (num == null) return "";
        String d = num.replaceAll("[^0-9]", "");
        if (d.length() == 10) d = "91" + d;
        if (d.startsWith("0") && d.length() == 11) d = "91" + d.substring(1);
        return d;
    }

    /** Sending route selector (v4.9.90): both / whatsapp / sms.
     * Unknown/legacy values fall back to BOTH (v4.9.94) so a bad
     * stored value can never silently disable WhatsApp. */
    public static String route(Context ctx) {
        String r = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                .getString("alert_route", "both");
        return "whatsapp".equals(r) || "sms".equals(r) ? r : "both";
    }

    /** Selected numbers masked for Settings (v4.9.94) so Arif can
     * verify WHO gets the alert without the full number showing. */
    public static String maskedRecipients(Context ctx) {
        java.util.List<String> rcpts = recipients(ctx);
        if (rcpts.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String d : rcpts) {
            if (sb.length() > 0) sb.append(", ");
            sb.append("+").append(d.substring(0, Math.max(0, d.length() - 10)))
              .append(" ••••").append(d.substring(d.length() - 4));
        }
        return sb.toString();
    }
    public static boolean whatsappAllowed(Context ctx) {
        return !"sms".equals(route(ctx));
    }
    /** SMS goes unless route is WhatsApp-only AND WhatsApp can
     * actually deliver right now (online + installed) - otherwise
     * SMS is the fallback and must never be skipped. */
    public static boolean smsAllowed(Context ctx) {
        if (!"whatsapp".equals(route(ctx))) return true;
        return !ThiefPhoto.isOnline(ctx) || !whatsappInstalled(ctx);
    }

    public static boolean whatsappInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo("com.whatsapp", 0);
            return true;
        } catch (Exception e) { return false; }
    }

    /** Queue a thief photo for WhatsApp delivery to selected number. */
    public static void enqueuePhoto(Context ctx, File photo, String caption) {
        enqueuePhoto(ctx, photo, caption, false);
    }

    public static void enqueuePhoto(Context ctx, File photo, String caption,
                                    boolean force) {
        try {
            if (!force && !whatsappAllowed(ctx)) {
                diag(ctx.getApplicationContext(),
                        "SMS route selected - photo stays in app, SMS alert sent");
                return;
            }
            Context app = ctx.getApplicationContext();
            app.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putString("alert_queue_photo", photo.getAbsolutePath())
                    .putString("alert_queue_caption", caption)
                    .putString("alert_queue_nums",
                            String.join(",", recipients(app)))
                    .putLong("alert_queue_time", System.currentTimeMillis())
                    .putInt("alert_retry_count", 0)
                    // v4.9.94: wa.me alert text FIRST, photo second.
                    .putString("alert_stage", "text")
                    .putBoolean("alert_wa_opened", false)
                    .putBoolean("alert_fallback_sms_done", false)
                    .remove("alert_wait_since")
                    .apply();
            diag(app, "queued - thief photo for " + recipients(app).size()
                    + " selected number(s), route=" + route(app));
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> trySendQueued(app), 2500);
        } catch (Exception ignored) {}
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
                    new Handler(Looper.getMainLooper()).postDelayed(
                            () -> trySendQueued(app), 2000);
                }
            };
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(), netWatch);
        } catch (Exception ignored) {}
    }

    /** Try to deliver the queued thief photo on WhatsApp now. */
    public static void trySendQueued(Context ctx) {
        try {
            final Context app = ctx.getApplicationContext();
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            String path = p.getString("alert_queue_photo", "");
            if (path.isEmpty()) return;
            File photo = new File(path);
            long queuedAt = p.getLong("alert_queue_time", 0);
            if (!photo.exists() || System.currentTimeMillis() - queuedAt > QUEUE_MAX_AGE_MS) {
                p.edit().remove("alert_queue_photo").remove("alert_queue_caption").apply();
                diag(app, "queue expired - photo stays in app");
                return;
            }
            String nums = p.getString("alert_queue_nums", "");
            if (nums.isEmpty()) {
                nums = String.join(",", recipients(app));
                p.edit().putString("alert_queue_nums", nums).apply();
            }
            String num = nums.isEmpty() ? "" : nums.split(",")[0];
            if (num.length() < 10) {
                diag(app, "queued - no anti-theft/SOS number selected");
                return;
            }
            if (!whatsappInstalled(app)) {
                diag(app, "queued - WhatsApp not installed, SMS fallback sent");
                return;
            }
            // v4.9.94: do NOT gate on VALIDATED internet. Right
            // after the network auto-on job (or on many Indian
            // mobile networks) VALIDATED lags or never sets, so
            // the queue sat forever and WhatsApp never even
            // opened - Arif: "WhatsApp select করা আছে কিন্তু কিছুই
            // হচ্ছে না". Any internet capability is enough to
            // open WhatsApp; WhatsApp itself queues the send.
            if (!ThiefPhoto.isOnline(app)) {
                diag(app, "queued - no internet yet, will send when net returns");
                watchForNet(app);
                return;
            }
            // Never fight a running network auto-on job for the
            // accessibility pending slot; it calls us when done.
            String pend = p.getString("pending_auto", "");
            if (BlackMaskAccessibilityService.ACTION_NETWORK_ON.equals(pend)
                    || BlackMaskAccessibilityService.ACTION_LOCATION_ON.equals(pend)) {
                long waitSince = p.getLong("alert_wait_since", 0);
                if (waitSince == 0) {
                    p.edit().putLong("alert_wait_since",
                            System.currentTimeMillis()).apply();
                    waitSince = System.currentTimeMillis();
                }
                // Cap the wait (v4.9.94): a stuck/chained tap job
                // must not block the alert forever.
                if (System.currentTimeMillis() - waitSince < 75000) {
                    diag(app, "queued - waiting for network/location job to finish");
                    new Handler(Looper.getMainLooper()).postDelayed(
                            () -> trySendQueued(app), 8000);
                    return;
                }
                diag(app, "tap job wait timed out - opening WhatsApp anyway");
            }
            p.edit().remove("alert_wait_since").apply();
            if (!BlackMaskAccessibilityService.isEnabled(app)) {
                diag(app, "queued - auto-tap off, cannot tap WhatsApp Send");
                return;
            }
            String caption = p.getString("alert_queue_caption", "");
            // Stage 1 (v4.9.94): wa.me alert text opens the exact
            // chat directly - no picker. Photo share follows.
            if ("text".equals(p.getString("alert_stage", "text"))) {
                launchWaText(app, num, caption);
                return;
            }
            Uri uri = ThiefPhotoProvider.uriFor(photo);
            // Explicit grant + ClipData: FLAG_GRANT alone does not
            // always reach WhatsApp's media reader for EXTRA_STREAM
            // from a background start (v4.9.92 root-cause fix).
            try {
                app.grantUriPermission("com.whatsapp", uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("image/jpeg");
            i.setPackage("com.whatsapp");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.putExtra(Intent.EXTRA_TEXT, caption);
            i.putExtra("jid", num + "@s.whatsapp.net");
            i.setClipData(ClipData.newUri(app.getContentResolver(),
                    "thief photo", uri));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            p.edit().putString("alert_queue_current_num", num).apply();
            BlackMaskAccessibilityService.setPendingAction(app,
                    BlackMaskAccessibilityService.ACTION_WA_ALERT);
            p.edit().putBoolean("alert_wa_opened", false).apply();
            diag(app, "step 1/4 launching WhatsApp photo share to selected number…");
            BlackMaskAccessibilityService.launchIntent(app, i);
            watchWaOpened(app);
        } catch (Exception e) {
            diag(ctx.getApplicationContext(),
                    "queued - WhatsApp open failed (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Location-only alert text on WhatsApp to the selected number.
     * Only when net is on; SMS fallback already went otherwise. */
    public static void sendText(Context ctx, String text) {
        sendText(ctx, text, false);
    }

    public static boolean sendText(Context ctx, String text, boolean force) {
        try {
            final Context app = ctx.getApplicationContext();
            java.util.List<String> rcpts = recipients(app);
            if (rcpts.isEmpty()) {
                diag(app, "FAILED - no anti-theft/SOS number selected");
                return false;
            }
            if (!whatsappInstalled(app)) {
                diag(app, "FAILED - WhatsApp not installed");
                return false;
            }
            if (!ThiefPhoto.isOnline(app)) {
                diag(app, "queued - no internet for WhatsApp text");
                watchForNet(app);
                return false;
            }
            if (!BlackMaskAccessibilityService.isEnabled(app)) {
                diag(app, "FAILED - auto-tap off, cannot tap WhatsApp Send");
                return false;
            }
            if (!force && !whatsappAllowed(app)) return false;
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            if (!force && !p.getString("alert_queue_photo", "").isEmpty()) {
                diag(app, "text alert folded into queued photo caption");
                return false;
            }
            String num = rcpts.get(0);
            p.edit().putString("alert_queue_caption", text)
                    .putString("alert_queue_current_num", num)
                    .putString("alert_queue_nums", String.join(",", rcpts))
                    .putString("alert_stage", "textonly")
                    .putBoolean("alert_fallback_sms_done", false).apply();
            launchWaText(app, num, text);
            return true;
        } catch (Exception e) {
            diag(ctx.getApplicationContext(),
                    "FAILED - WhatsApp text open failed (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** Settings test button (v4.9.92): verify the WhatsApp route
     * without a wrong PIN. Uses the latest thief photo if one
     * exists (tests the photo route), else a test text. */
    public static boolean sendTest(Context ctx) {
        try {
            final Context app = ctx.getApplicationContext();
            if (recipients(app).isEmpty()) {
                diag(app, "test FAILED - select an anti-theft/SOS number first");
                return false;
            }
            String caption = RingLocGuard.t(app,
                    "Black Mask AI test: WhatsApp alert route is working.",
                    "Black Mask AI টেস্ট: WhatsApp সতর্ক রাস্তা কাজ করছে।",
                    "Black Mask AI टेस्ट: WhatsApp अलर्ट रास्ता काम कर रहा है।");
            app.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit()
                    .putBoolean("alert_is_test", true).apply();
            java.util.List<File> photos = ThiefPhoto.listPhotos(app);
            if (!photos.isEmpty()) {
                diag(app, "test - sending latest thief photo on WhatsApp…");
                enqueuePhoto(app, photos.get(0), caption, true);
                return true;
            }
            diag(app, "test - sending WhatsApp test message…");
            return sendText(app, caption, true);
        } catch (Exception e) {
            return false;
        }
    }

    /** Accessibility verified the Send tap landed. */
    public static void onSent(Context ctx, boolean photo) {
        try {
            final Context app = ctx.getApplicationContext();
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            // Stage 1 text verified -> stage 2 photo to SAME number.
            if (!photo && "text".equals(p.getString("alert_stage", ""))
                    && !p.getString("alert_queue_photo", "").isEmpty()) {
                p.edit().putString("alert_stage", "photo")
                        .putInt("alert_retry_count", 0).apply();
                diag(app, "sent ✓ alert text on WhatsApp, now sending photo…");
                new Handler(Looper.getMainLooper()).postDelayed(
                        () -> trySendQueued(app), 2500);
                return;
            }
            String nums = p.getString("alert_queue_nums", "");
            String[] parts = nums.isEmpty() ? new String[0] : nums.split(",");
            StringBuilder rest = new StringBuilder();
            for (int i = 1; i < parts.length; i++) {
                if (rest.length() > 0) rest.append(",");
                rest.append(parts[i]);
            }
            p.edit().putInt("alert_retry_count", 0).apply();
            diag(app, "sent ✓ verified on WhatsApp to selected anti-theft/SOS number"
                    + (rest.length() > 0 ? ", next number…" : ""));
            if (rest.length() > 0) {
                p.edit().putString("alert_queue_nums", rest.toString())
                        .putString("alert_stage", photo ? "text" : "textonly")
                        .apply();
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    if (photo) trySendQueued(app);
                    else sendTextNext(app);
                }, 2500);
                return;
            }
            p.edit().remove("alert_queue_nums").apply();
            if (p.getBoolean("alert_is_test", false)) {
                p.edit().putBoolean("alert_is_test", false).apply();
                JarvisService.speakText(app, RingLocGuard.t(app,
                        "WhatsApp test sent successfully.",
                        "WhatsApp টেস্ট সফলভাবে পাঠানো হয়েছে।",
                        "WhatsApp टेस्ट सफलतापूर्वक भेजा गया।"));
            }
            if (photo) {
                p.edit().remove("alert_queue_photo").remove("alert_queue_caption")
                        .putInt("thief_unseen", 0)
                        .putBoolean("thief_pending_notify", false).apply();
            }
        } catch (Exception ignored) {}
    }

    /** Next recipient for a queued location text. */
    private static void sendTextNext(Context app) {
        try {
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            String text = p.getString("alert_queue_caption", "");
            String nums = p.getString("alert_queue_nums", "");
            if (text.isEmpty() || nums.isEmpty() || !ThiefPhoto.isOnline(app)) return;
            String num = nums.split(",")[0];
            p.edit().putString("alert_queue_current_num", num)
                    .putString("alert_stage", "textonly").apply();
            launchWaText(app, num, text);
        } catch (Exception ignored) {}
    }

    public static void onFailed(Context ctx, String why) {
        final Context app = ctx.getApplicationContext();
        SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        int tries = p.getInt("alert_retry_count", 0);
        boolean photoQueued = !p.getString("alert_queue_photo", "").isEmpty();
        diag(app, "queued - " + why + (photoQueued && tries < 2
                ? " (retry " + (tries + 1) + "/2 in 20s)" : ""));
        fallbackSms(app);
        if (p.getBoolean("alert_is_test", false)) {
            JarvisService.speakText(app, RingLocGuard.t(app,
                    "WhatsApp test could not go yet. Reason is on the alert check line.",
                    "WhatsApp টেস্ট এখনো যেতে পারেনি। কারণটা সতর্ক পরীক্ষার লাইনে আছে।",
                    "WhatsApp टेस्ट अभी नहीं जा सका। कारण अलर्ट चेक लाइन पर है।"));
        }
        watchForNet(app);
        if (photoQueued && tries < 2) {
            p.edit().putInt("alert_retry_count", tries + 1).apply();
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> trySendQueued(app), 20000);
        }
    }


    /** wa.me text launch (v4.9.94): opens the exact selected chat. */
    private static void launchWaText(Context app, String num, String text) {
        SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        p.edit().putBoolean("alert_wa_opened", false).apply();
        Intent i = new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://wa.me/" + num + "?text=" + Uri.encode(text)));
        i.setPackage("com.whatsapp");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        BlackMaskAccessibilityService.setPendingAction(app,
                BlackMaskAccessibilityService.ACTION_WA_ALERT_TEXT);
        diag(app, "step 1/4 opening WhatsApp chat (wa.me) to selected number…");
        BlackMaskAccessibilityService.launchIntent(app, i);
        watchWaOpened(app);
    }

    /** If WhatsApp has not opened in 12s, SMS fallback goes at
     * once - even on WhatsApp-only route (v4.9.94) - and the
     * reason is spoken + logged in his language. */
    private static void watchWaOpened(final Context app) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                SharedPreferences p = app.getSharedPreferences(
                        "jarvis", Context.MODE_PRIVATE);
                String pend = p.getString("pending_auto", "");
                boolean stillWaiting =
                        BlackMaskAccessibilityService.ACTION_WA_ALERT.equals(pend)
                        || BlackMaskAccessibilityService.ACTION_WA_ALERT_TEXT.equals(pend);
                if (stillWaiting && !p.getBoolean("alert_wa_opened", false)) {
                    diag(app, "FAILED - WhatsApp did not open in 12s, SMS fallback sent");
                    fallbackSms(app);
                }
            } catch (Exception ignored) {}
        }, 12000);
    }

    /** One fallback SMS to selected numbers when WhatsApp cannot
     * deliver (never duplicates in both/SMS route, where the SMS
     * alert already went). */
    private static void fallbackSms(Context app) {
        try {
            if (!"whatsapp".equals(route(app))) return;
            SharedPreferences p = app.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            if (p.getBoolean("alert_fallback_sms_done", false)) return;
            String text = p.getString("alert_queue_caption", "");
            java.util.List<String> rcpts = recipients(app);
            if (text.isEmpty() || rcpts.isEmpty()) return;
            boolean any = false;
            for (String num : rcpts) {
                if (CommandEngine.sendSmsReported(app, num, text, "WAFALLBACK")) any = true;
            }
            if (any) {
                p.edit().putBoolean("alert_fallback_sms_done", true).apply();
                diag(app, "SMS fallback sent to selected number (WhatsApp failed)");
                JarvisService.speakText(app, RingLocGuard.t(app,
                        "WhatsApp alert could not go, so I sent an SMS instead.",
                        "WhatsApp-এ সতর্ক যেতে পারেনি, তাই SMS পাঠিয়ে দিয়েছি।",
                        "WhatsApp पर अलर्ट नहीं जा सका, इसलिए SMS भेज दिया है।"));
            }
        } catch (Exception ignored) {}
    }

    static void diag(Context app, String msg) {
        try {
            String stamp = new SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(new Date());
            app.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                    .putString("diag_last_alertsend", stamp + " " + msg).apply();
            JarvisService.logLine(app, "BLACK MASK", "📤 Alert send check: " + msg);
        } catch (Exception ignored) {}
    }
}
