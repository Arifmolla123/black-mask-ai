package com.blackmask.jarvis;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Anti-theft check page (v4.9.52): anti-theft only works when several
 * things are all on at once - the switch, the PIN, accessibility,
 * overlay, battery exemption, SMS permission, a trusted number and a
 * screen lock. This page shows each one with a tick or a cross and a
 * button that opens the exact place to fix it, so a user can see why
 * it does not work on their phone instead of guessing.
 */
public class AntiTheftCheckActivity extends Activity {
    private static final int REQ_THEFT_NUM = 301;
    private static final int REQ_SMS_PERM = 302;

    private SharedPreferences prefs;
    private LinearLayout list;
    private int lang;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        lang = RingLocGuard.appLang(this); // selected APP language (v4.9.72)
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#12151B"));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(36, 36, 36, 36);
        sv.addView(list);
        setContentView(sv);
        EdgeToEdge.applyAndPad(this, list); // v4.9.59
        buildRows();
    }

    @Override
    protected void onResume() {
        super.onResume();
        buildRows();
    }

    private String t(String en, String bn, String hi) {
        if (lang == 1) return bn;
        if (lang == 2) return hi;
        return en;
    }

    private void buildRows() {
        list.removeAllViews();
        TextView title = new TextView(this);
        title.setText(t("Anti-theft + RING/LOC check", "অ্যান্টি-থেফট + RING/LOC চেক", "एंटी-थेफ्ट + RING/LOC जांच"));
        title.setTextSize(20);
        title.setTextColor(Color.parseColor("#FFFFFF"));
        title.setPadding(0, 0, 0, 8);
        list.addView(title);
        TextView sub = new TextView(this);
        sub.setText(t("Everything below must be on, or anti-theft and BLACKMASK RING/LOC stay silent - on Oppo and similar phones especially.",
                "নিচের সবগুলো চালু থাকতে হবে, নাহলে অ্যান্টি-থেফট আর BLACKMASK RING/LOC চুপচাপ থাকবে - বিশেষ করে Oppo-র মতো ফোনে।",
                "नीचे दी गई सभी चीज़ें चालू होनी चाहिए, नहीं तो एंटी-थेफ्ट और BLACKMASK RING/LOC चुप रहेंगे - खासकर Oppo जैसे फोन पर।"));
        sub.setTextSize(13);
        sub.setTextColor(Color.parseColor("#C3CEDD"));
        sub.setPadding(0, 0, 0, 24);
        list.addView(sub);

        // 1. The switch itself.
        addRow(t("Anti-theft switch", "অ্যান্টি-থেফট চালু", "एंटी-थेफ्ट चालू"),
                null,
                prefs.getBoolean("antitheft_on", false),
                t("Turn on", "চালু করো", "चालू करो"),
                v -> {
                    if (prefs.getString("antitheft_pin", "").isEmpty()) {
                        showPinDialog();
                    } else {
                        prefs.edit().putBoolean("antitheft_on", true).apply();
                        buildRows();
                    }
                });

        // 2. PIN set.
        addRow(t("PIN set", "PIN দেওয়া আছে", "PIN दिया गया है"),
                null,
                !prefs.getString("antitheft_pin", "").isEmpty(),
                t("Set PIN", "PIN দাও", "PIN दो"),
                v -> showPinDialog());

        // 3. Accessibility (auto-tap) on.
        addRow(t("Accessibility (auto-tap)", "Accessibility (অটো-ট্যাপ)", "Accessibility (ऑटो-टैप)"),
                t("On Android 13+ a sideloaded app also needs \"Allow restricted settings\" first.",
                        "Android 13+ হলে APK দিয়ে ইনস্টল করা অ্যাপে প্রথমে \"Allow restricted settings\" চাপতে হবে।",
                        "Android 13+ पर APK से इंस्टॉल किए ऐप में पहले \"Allow restricted settings\" दबाना होगा।"),
                BlackMaskAccessibilityService.isEnabled(this),
                t("Open settings", "সেটিংস খোলো", "सेटिंग्स खोलें"),
                v -> {
                    try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); } catch (Exception ignored) {}
                });

        // 4. Draw over other apps.
        addRow(t("Show over other apps", "অন্য অ্যাপের উপরে দেখানো", "दूसरे ऐप्स के ऊपर दिखाना"),
                t("The PIN gate needs this to appear over the power menu.",
                        "PIN চাওয়ার পর্দাটা পাওয়ার মেনুর উপরে আসতে এটা লাগে।",
                        "PIN वाली स्क्रीन पावर मेनू के ऊपर आने के लिए यह चाहिए।"),
                Settings.canDrawOverlays(this),
                t("Allow", "অনুমতি দাও", "अनुमति दें"),
                v -> {
                    try {
                        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception ignored) {}
                });

        // 5. Battery exemption.
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean batteryOk = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        addRow(t("Battery: no restrictions", "ব্যাটারি: কোনো সীমা নেই", "बैटरी: कोई सीमा नहीं"),
                t("Xiaomi / Oppo / Vivo kill background apps unless this is on.",
                        "Xiaomi / Oppo / Vivo-তে এটা না থাকলে ব্যাকগ্রাউন্ড সার্ভিস মরে যায়।",
                        "Xiaomi / Oppo / Vivo में यह चालू न हो तो बैकग्राउंड सर्विस मर जाती है।"),
                batteryOk,
                t("Remove limits", "সীমা তুলে দাও", "सीमा हटाएँ"),
                v -> {
                    try {
                        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception ignored) {}
                });


        // Exact alarms (v4.9.73): scheduled plans fire on time even
        // with the app closed / Live Talk off. Android 12+ needs
        // this grant for non-wake steps; the wake step uses
        // setAlarmClock and works without it.
        addRow(t("Exact alarms (plans on time)", "Exact alarm (পরিকল্পনা ঠিক সময়ে)", "Exact alarm (योजना ठीक समय पर)"),
                t("Lets scheduled plans run at the exact minute, even if the app is closed.",
                        "অ্যাপ বন্ধ থাকলেও পরিকল্পনা ঠিক মিনিটে চলবে।",
                        "ऐप बंद हो तो भी योजना ठीक मिनट पर चलेगी।"),
                BrainAdvance.exactAlarmAllowed(this),
                t("Allow", "অনুমতি দাও", "अनुमति दें"),
                v -> BrainAdvance.openExactAlarmSettings(this));

        // 5b. Autostart (v4.9.55, OEM phones only): Oppo/ColorOS and
        // friends kill background services unless the app is allowed to
        // auto-start - the battery row above is not enough there. There
        // is no reliable way to read the autostart state, so this row
        // always shows its button on those brands.
        if (isOemBrand()) {
            String brand = brandName();
            addActionRow(t("Autostart (" + brand + ")", "অটোস্টার্ট (" + brand + ")", "ऑटोस्टार्ट (" + brand + ")"),
                    t(brand + " kills background apps unless autostart is on. Open the list, find Black Mask AI and switch it on - together with the battery row above.",
                            brand + " ব্যাকগ্রাউন্ড অ্যাপ মেরে ফেলে, অটোস্টার্ট চালু না থাকলে অ্যান্টি-থেফট চুপ হয়ে যাবে। তালিকা খুলে Black Mask AI খুঁজে চালু করো - উপরের ব্যাটারি সারিটার সাথেই।",
                            brand + " बैकग्राउंड ऐप्स को मार देता है, ऑटोस्टार्ट चालू न हो तो एंटी-थेफ्ट चुप हो जाएगा। सूची खोलकर Black Mask AI खोजकर चालू करें - ऊपर वाली बैटरी पंक्ति के साथ।"),
                    t("Open autostart list", "অটোস্টার্ট তালিকা খোলো", "ऑटोस्टार्ट सूची खोलें"),
                    v -> openAutostartSettings());
        }

        // 6. SMS permissions, separate rows (v4.9.72): receive is
        // what lets RING/LOC commands arrive at all on Oppo.
        addRow(t("SMS receive permission", "SMS পাওয়ার অনুমতি", "SMS पाने की अनुमति"),
                t("Without it BLACKMASK RING/LOC never reaches the app.",
                        "এটা না থাকলে BLACKMASK RING/LOC অ্যাপে পৌঁছাবেই না।",
                        "इसके बिना BLACKMASK RING/LOC ऐप तक पहुँचेगा ही नहीं।"),
                checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED,
                t("Allow", "অনুমতি দাও", "अनुमति दें"),
                v -> requestPermissions(new String[]{Manifest.permission.RECEIVE_SMS}, REQ_SMS_PERM));
        addRow(t("SMS send permission", "SMS পাঠানোর অনুমতি", "SMS भेजने की अनुमति"),
                t("The LOC reply and alert SMS need it.",
                        "LOC-এর উত্তর আর অ্যালার্ট SMS-এর জন্য এটা লাগে।",
                        "LOC जवाब और अलर्ट SMS के लिए यह चाहिए।"),
                checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED,
                t("Allow", "অনুমতি দাও", "अनुमति दें"),
                v -> requestPermissions(new String[]{Manifest.permission.SEND_SMS}, REQ_SMS_PERM));

        // 6b. Location permission (LOC reply).
        addRow(t("Location permission", "লোকেশন অনুমতি", "लोकेशन अनुमति"),
                t("BLACKMASK LOC and SOS send this phone's place.",
                        "BLACKMASK LOC আর SOS এই ফোনের জায়গা পাঠায়।",
                        "BLACKMASK LOC और SOS इस फोन की जगह भेजते हैं।"),
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED,
                t("Allow", "অনুমতি দাও", "अनुमति दें"),
                v -> requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_SMS_PERM));

        // 6c. Notifications (ring/alarm must show over the lock screen).
        boolean notifOk = true;
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            notifOk = nm != null && nm.areNotificationsEnabled();
            if (Build.VERSION.SDK_INT >= 33) {
                notifOk = notifOk && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        == PackageManager.PERMISSION_GRANTED;
            }
        } catch (Exception ignored) {}
        addRow(t("Notifications", "নোটিফিকেশন", "नोटिफिकेशन"),
                t("The ring and danger alarm show over the lock screen.",
                        "রিং আর ডেঞ্জার অ্যালার্ম লক স্ক্রিনের উপরে দেখায়।",
                        "रिंग और खतरे का अलार्म लॉक स्क्रीन के ऊपर दिखता है।"),
                notifOk,
                t("Allow", "অনুমতি দাও", "अनुमति दें"),
                v -> {
                    try {
                        if (Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_SMS_PERM);
                        } else {
                            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                            startActivity(i);
                        }
                    } catch (Exception ignored) {}
                });

        // 6d. RING / LOC / ALARM toggles + last command result.
        // One unified loud alarm (v4.9.72): RING and ALARM are the
        // same siren, one toggle controls both SMS commands.
        addToggleRow("auto_ring",
                t("BLACKMASK RING / ALARM (loud alarm)", "BLACKMASK RING / ALARM (জোরে অ্যালার্ম)", "BLACKMASK RING / ALARM (ज़ोर का अलार्म)"),
                t("SMS from another phone sounds the loud siren on this phone, even when silent.",
                        "অন্য ফোন থেকে SMS পাঠালে সাইলেন্ট থাকলেও এই ফোনে জোরে সাইরেন বাজবে।",
                        "दूसरे फोन से SMS भेजने पर साइलेंट होने पर भी इस फोन पर ज़ोर से सायरन बजेगा।"));
        String last = RingLocGuard.lastCommandLine(this);
        addRow(t("Last RING/LOC/ALARM command", "শেষ RING/LOC/ALARM কমান্ড", "आखिरी RING/LOC/ALARM कमांड"),
                last.isEmpty()
                        ? t("None received yet. Send BLACKMASK RING from another phone to test.",
                            "এখনো কোনোটা আসেনি। অন্য ফোন থেকে BLACKMASK RING পাঠিয়ে পরীক্ষা করো।",
                            "अभी कोई नहीं आया। दूसरे फोन से BLACKMASK RING भेजकर जांचो।")
                        : last,
                !last.isEmpty(),
                null, null);

        // 6e. Location auto-on (v4.9.89): last attempt + live test.
        String lastLoc = getSharedPreferences("context", MODE_PRIVATE)
                .getString("diag_last_location", "");
        addActionRow(t("Location auto-on test", "লোকেশন অটো-অন পরীক্ষা", "लोकेशन ऑटो-ऑन जांच"),
                lastLoc.isEmpty()
                        ? t("Not tried yet. Turn Location off, tap Test - the app should turn it on by itself.",
                            "এখনো পরীক্ষা হয়নি। লোকেশন বন্ধ করে পরীক্ষা চাপো - অ্যাপ নিজে চালু করে দেবে।",
                            "अभी जांच नहीं हुई। लोकेशन बंद करके जांच दबाओ - ऐप खुद चालू कर देगा।")
                        : t("Last try: ", "শেষ চেষ্টা: ", "आखिरी कोशिश: ") + lastLoc,
                t("Test now", "এখনই পরীক্ষা করো", "अभी जांचो"),
                v -> {
                    CommandEngine.ensureLocationOn(this);
                    android.widget.Toast.makeText(this,
                            t("Watch - Location should turn on by itself",
                              "দেখো - লোকেশন নিজে চালু হয়ে যাবে",
                              "देखो - लोकेशन खुद चालू हो जाएगा"),
                            android.widget.Toast.LENGTH_LONG).show();
                });

        // 7. Trusted number.
        String num = prefs.getString("antitheft_num", "");
        String name = prefs.getString("antitheft_name", "");
        addRow(t("Trusted number", "বিশ্বস্ত নম্বর", "भरोसेमंद नंबर"),
                num.isEmpty() ? null : name + " • " + num,
                !num.isEmpty(),
                t("Pick a number", "নম্বর বাছো", "नंबर चुनें"),
                v -> {
                    try {
                        startActivityForResult(new Intent(Intent.ACTION_PICK,
                                ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_THEFT_NUM);
                    } catch (Exception ignored) {}
                });

        // 8. Screen lock.
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        boolean lockOk = km != null && km.isDeviceSecure();
        addRow(t("Screen lock set", "স্ক্রিন লক দেওয়া আছে", "स्क्रीन लॉक लगा है"),
                t("Without a lock the gate is meaningless - anyone can open the phone.",
                        "লক না থাকলে গেটের কোনো মানেই নেই - যে কেউ ফোন খুলতে পারবে।",
                        "लॉक के बिना गेट का कोई मतलब नहीं - कोई भी फोन खोल लेगा।"),
                lockOk,
                t("Set a lock", "লক দাও", "लॉक लगाएँ"),
                v -> {
                    try { startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); } catch (Exception ignored) {}
                });

        // 9. Power-menu test (hands-on, no automatic check).
        addRow(t("Power-menu test", "পাওয়ার মেনু পরীক্ষা", "पावर मेनू जांच"),
                t("Hold the power button - if it asks for the PIN, the gate works. Works in Bengali / Hindi menus too.",
                        "পাওয়ার বোতাম চেপে ধরো - PIN চাইলে গেট কাজ করছে। বাংলা / হিন্দি মেনুতেও চলবে।",
                        "पावर बटन दबाकर रखें - अगर PIN माँगे तो गेट काम कर रहा है। बांग्ला / हिंदी मेनू में भी चलेगा।"),
                true,
                null,
                null);
    }

    /** Brands whose skins kill background services aggressively
     * (v4.9.55): they need the autostart row above. */
    private static boolean isOemBrand() {
        return RingLocGuard.isAggressiveBrand();
    }

    /** "oppo" -> "Oppo" for the row title. */
    private static String brandName() {
        return RingLocGuard.brandName();
    }

    /** Open the OEM autostart list (v4.9.55). Each skin hides it in a
     * different activity; try the known ones for this brand, then any
     * known one, then fall back to this app's details page where the
     * battery/autostart switches also live on many phones. */
    private void openAutostartSettings() {
        RingLocGuard.openAutostartSettings(this);
    }

    /** Automation toggle row (RING/LOC/ALARM): tap flips it. */
    private void addToggleRow(String key, String title, String hint) {
        boolean on = prefs.getBoolean(key, true);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, 0, 0, 28);
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(15);
        tv.setTextColor(Color.parseColor("#FFFFFF"));
        row.addView(tv);
        TextView st = new TextView(this);
        st.setText(on ? t("✓ On", "✓ চালু আছে", "✓ चालू है")
                : t("✗ Off - the SMS command will do nothing",
                        "✗ বন্ধ আছে - SMS কমান্ডে কিছু হবে না",
                        "✗ बंद है - SMS कमांड से कुछ नहीं होगा"));
        st.setTextSize(13);
        st.setTextColor(on ? Color.parseColor("#2ECC71") : Color.parseColor("#FF2A3C"));
        st.setPadding(0, 4, 0, 0);
        row.addView(st);
        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextSize(12);
        h.setTextColor(Color.parseColor("#C3CEDD"));
        h.setPadding(0, 4, 0, 0);
        row.addView(h);
        Button b = new Button(this);
        b.setText(on ? t("Turn off", "বন্ধ করো", "बंद करें") : t("Turn on", "চালু করো", "चालू करें"));
        b.setBackgroundResource(R.drawable.btn_dark);
        b.setTextColor(Color.parseColor("#FF2A3C"));
        b.setOnClickListener(v -> {
            boolean next = !prefs.getBoolean(key, true);
            SharedPreferences.Editor e = prefs.edit().putBoolean(key, next);
            if ("auto_ring".equals(key)) e.putBoolean("auto_alarm", next);
            e.apply();
            buildRows();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 10;
        b.setLayoutParams(lp);
        row.addView(b);
        list.addView(row);
    }

    /** A row whose state cannot be read automatically (autostart):
     * neutral warning line, button always shown. */
    private void addActionRow(String title, String hint, String buttonLabel, View.OnClickListener fix) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, 0, 0, 28);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(15);
        tv.setTextColor(Color.parseColor("#FFFFFF"));
        row.addView(tv);

        TextView st = new TextView(this);
        st.setText(t("⚠ Check it yourself - the app cannot read this switch",
                "⚠ নিজে দেখে নাও - এই সুইচটা অ্যাপ পড়তে পারে না",
                "⚠ खुद देख लें - यह स्विच ऐप नहीं पढ़ सकता"));
        st.setTextSize(13);
        st.setTextColor(Color.parseColor("#F5A623"));
        st.setPadding(0, 4, 0, 0);
        row.addView(st);

        if (hint != null && !hint.isEmpty()) {
            TextView h = new TextView(this);
            h.setText(hint);
            h.setTextSize(12);
            h.setTextColor(Color.parseColor("#C3CEDD"));
            h.setPadding(0, 4, 0, 0);
            row.addView(h);
        }

        Button b = new Button(this);
        b.setText(buttonLabel);
        b.setBackgroundResource(R.drawable.btn_dark);
        b.setTextColor(Color.parseColor("#FF2A3C"));
        b.setOnClickListener(fix);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 10;
        b.setLayoutParams(lp);
        row.addView(b);
        list.addView(row);
    }

    private void addRow(String title, String hint, boolean ok, String fixLabel, View.OnClickListener fix) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, 0, 0, 28);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(15);
        tv.setTextColor(Color.parseColor("#FFFFFF"));
        row.addView(tv);

        TextView st = new TextView(this);
        st.setText(ok ? t("✓ On", "✓ চালু আছে", "✓ चालू है")
                : t("✗ Off - anti-theft will not work", "✗ বন্ধ আছে - অ্যান্টি-থেফট কাজ করবে না", "✗ बंद है - एंटी-थेफ्ट काम नहीं करेगा"));
        st.setTextSize(13);
        st.setTextColor(ok ? Color.parseColor("#2ECC71") : Color.parseColor("#FF2A3C"));
        st.setPadding(0, 4, 0, 0);
        row.addView(st);

        if (hint != null && !hint.isEmpty()) {
            TextView h = new TextView(this);
            h.setText(hint);
            h.setTextSize(12);
            h.setTextColor(Color.parseColor("#C3CEDD"));
            h.setPadding(0, 4, 0, 0);
            row.addView(h);
        }

        if (!ok && fixLabel != null && fix != null) {
            Button b = new Button(this);
            b.setText(fixLabel);
            b.setBackgroundResource(R.drawable.btn_dark);
            b.setTextColor(Color.parseColor("#FF2A3C"));
            b.setOnClickListener(fix);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = 10;
            b.setLayoutParams(lp);
            row.addView(b);
        }
        list.addView(row);
    }

    /** PIN dialog (same rules as MainActivity): 4-8 digits, then the
     * switch turns on too, so the row above flips green at once. */
    private void showPinDialog() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        input.setHint("1234");
        String saved = prefs.getString("antitheft_pin", "");
        if (!saved.isEmpty()) input.setText(saved);
        new AlertDialog.Builder(this)
                .setTitle(t("Anti-theft PIN", "অ্যান্টি-থেফট PIN", "एंटी-थेफ्ट PIN"))
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String pin = input.getText().toString().trim();
                    if (pin.length() < 4 || pin.length() > 8) {
                        Toast.makeText(this, t("PIN must be 4-8 digits.", "PIN ৪-৮ সংখ্যার হতে হবে।", "PIN 4-8 अंकों का होना चाहिए."),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.edit().putString("antitheft_pin", pin)
                            .putBoolean("antitheft_on", true).apply();
                    Toast.makeText(this, t("PIN saved, anti-theft on.", "PIN সেভ হয়েছে, অ্যান্টি-থেফট চালু।", "PIN सेव हो गया, एंटी-थेफ्ट चालू है।"),
                            Toast.LENGTH_SHORT).show();
                    buildRows();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_THEFT_NUM && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try (Cursor c = getContentResolver().query(data.getData(),
                    new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String n = c.getString(0);
                    String num = c.getString(1);
                    prefs.edit().putString("antitheft_name", n != null ? n : "")
                            .putString("antitheft_num", num != null ? num : "").apply();
                    Toast.makeText(this, n, Toast.LENGTH_SHORT).show();
                }
            } catch (Exception ignored) {}
            buildRows();
        }
    }
}
