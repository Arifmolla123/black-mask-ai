package com.blackmask.jarvis;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * Company email finder + sender (v4.9.71, Arif's words: "কি কি
 * প্রবলেম সেই প্রবলেম বললে ইমেইল পাঠাবে" - he states the problem,
 * the app finds the company's email, understands, and sends).
 *
 * Flow, always with his confirmation before anything is sent:
 * 1. He says the company + problem ("Jio কোম্পানিকে ইমেইল পাঠাও,
 *    আমার নেট কাজ করছে না"). Missing parts are asked for.
 * 2. AI finds the official support email - only well-known
 *    official addresses, UNKNOWN if unsure, never invented.
 *    The found address is shown/spoken for his yes/no.
 * 3. AI drafts a professional English email; subject + summary
 *    are spoken; he says "পাঠাও" to open it ready to send.
 * 4. Sending (v4.9.74, Arif's order: "জিমেইল অপশনটা মুছে দাও, আমি
 *    যেনো হাত দিয়ে পাঠাতে পারি, কেনো না ভুলভাল ইমেইল যদি চলে
 *    যায়"): the app NEVER sends email itself. There is no direct
 *    send and no stored mail password. Gmail compose opens with
 *    everything prefilled and HE taps Send by hand, after seeing
 *    the address and the draft. Chat log keeps company + subject.
 */
public class CompanyEmail {

    private static final Pattern EMAIL_RE =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private static SharedPreferences cp(Context ctx) {
        return ctx.getSharedPreferences("context", Context.MODE_PRIVATE);
    }

    private static String loc(int style, String en, String bn, String hi,
                              String romanBn, String romanHi) {
        return CommandEngine.locStyle(style, en, bn, hi, romanBn, romanHi);
    }

    /** Chat diagnostic line: last email attempt stage/result. */
    private static void diag(Context ctx, String msg) {
        String stamp = new java.text.SimpleDateFormat("HH:mm",
                Locale.ENGLISH).format(new java.util.Date());
        ctx.getSharedPreferences("context", Context.MODE_PRIVATE).edit()
                .putString("diag_last_email", stamp + " " + msg).apply();
        JarvisService.logLine(ctx, "BLACK MASK", "✉️ Email check: " + msg);
    }

    private static void deliver(Context ctx, String text) {
        JarvisService.logLine(ctx, "BLACK MASK", text);
        ArrayList<String> chunks = new ArrayList<>();
        chunks.add(text);
        JarvisService.speakQueued(ctx, chunks);
    }

    /** Clear email-send intent only (v4.9.78, Arif: while asking
     * something else a stray voice suddenly asked "কোন কোম্পানি
     * আর কি সমস্যা"). Bare mail mentions, open/check/read mail
     * and how-to questions must NEVER start the company flow:
     * mail word + send/write verb, or "কোম্পানিকে ইমেইল করো". */
    public static boolean isEmailAsk(String text, String low) {
        if (text == null) return false;
        String l = low == null ? text.toLowerCase(Locale.ENGLISH) : low;
        if (l.startsWith("email company")) return true;
        boolean mailWord = text.contains("ইমেইল") || text.contains("ই-মেইল")
                || text.contains("ইমেল") || text.contains("জিমেইল")
                || text.contains("ईमेल") || text.contains("जीमेल")
                || l.contains("email") || l.contains("gmail")
                || l.contains("e-mail");
        if (!mailWord) return false;
        // How-to / what-is questions are chat, not a send request.
        if (text.contains("কীভাবে") || text.contains("কিভাবে")
                || text.contains("কী করে") || l.contains("how to")
                || l.contains("how do") || text.contains("कैसे")) {
            return false;
        }
        boolean sendVerb = text.contains("পাঠাও") || text.contains("পাঠিয়ে")
                || text.contains("পাঠা") || text.contains("ভেজো")
                || text.contains("भेजो") || text.contains("भेज")
                || l.contains("bhejo") || l.contains("pathao")
                || l.contains("send") || l.contains("write an email")
                || l.contains("write email")
                || (text.contains("লেখো") && text.contains("ইমেইল"))
                || (text.contains("লিখে দাও") && text.contains("ইমেইল"));
        if (sendVerb) return true;
        // "কোম্পানিকে ইমেইল করো" pattern (করো alone is far too
        // broad - it hijacked unrelated commands before).
        boolean companyMail = (text.contains("কোম্পানিকে")
                || text.contains("कंपनी को")
                || l.contains("company ko") || l.contains("company ke"));
        return companyMail && (text.contains("করো") || text.contains("करो")
                || l.contains("karo"));
    }

    /** A clearly unrelated command/question (weather, song, call,
     * screen, time...) - it cancels any pending email question
     * silently and runs normally (v4.9.78). */
    static boolean looksUnrelated(String text) {
        if (text == null) return false;
        String l = text.toLowerCase(Locale.ENGLISH);
        String[] keys = {"আবহাওয়া", "weather", "গান", "song", "রিংটোন",
                "ringtone", "স্ক্রিন", "screen", "কল করো", "call karo",
                "খবর", "news", "টর্চ", "flashlight", "অ্যালার্ম", "alarm",
                "কয়টা বাজে", "what is the time", "সময় কত", "খোলো",
                "open youtube", "youtube খোলো", "চালাও", "play ",
                "মনে রাখো", "remember", "হোয়াটসঅ্যাপ", "whatsapp",
                "টাকা কত", "ব্যাটারি", "battery"};
        for (String k : keys) {
            if (text.contains(k) || l.contains(k)) return true;
        }
        return false;
    }

    /** Confirmation (v4.9.77): "এই ইমেইলে পাঠাও" used to restart
     * the search because it contains ইমেইল+পাঠাও and isYes only
     * matched bare words. Any send/this-address phrase confirms. */
    private static boolean isYes(String text) {
        String l = text.toLowerCase(Locale.ENGLISH).trim();
        String t = text.trim();
        if (t.contains("পাঠাবো না") || t.contains("পাঠাইও না")
                || t.contains("না পাঠাও") || l.contains("mat bhejo")
                || l.contains("don't send") || l.contains("do not send")) {
            return false;
        }
        return t.equals("হ্যাঁ") || t.equals("হ্যা") || t.equals("পাঠাও")
                || t.equals("পাঠা") || t.contains("পাঠাও")
                || t.contains("পাঠিয়ে দাও") || t.contains("পাঠিয়ে দে")
                || t.contains("এই ইমেইলে") || t.contains("এই মেইলে")
                || t.contains("এটাতে") || t.contains("এইটাই")
                || t.contains("এই ঠিকানায়") || t.contains("ওই ঠিকানায়")
                || t.contains("ঠিক আছে") || t.startsWith("হ্যাঁ")
                || t.contains("হ্যাঁ পাঠা") || t.contains("লিখে দাও")
                || t.contains("লেখো") && t.contains("ইমেইল")
                || t.equals("हाँ") || t.contains("भेजो") || t.contains("इसी पर")
                || t.contains("इस पर भेज") || t.contains("ठीक है")
                || l.equals("yes") || l.equals("ok") || l.equals("okay")
                || l.equals("send") || l.contains("send to this")
                || l.contains("send it") || l.contains("this one")
                || l.contains("isi par") || l.contains("is par bhejo")
                || l.contains("haan") || l.contains("bhejo")
                || l.contains("pathao") || l.contains("pathiye dao")
                || l.startsWith("yes ");
    }

    private static boolean isNo(String text) {
        String l = text.toLowerCase(Locale.ENGLISH).trim();
        String t = text.trim();
        return t.equals("না") || t.contains("পাঠাবো না")
                || t.contains("পাঠাইও না") || t.contains("না পাঠাও")
                || l.equals("no") || t.equals("বাদ দাও")
                || t.equals("বাদ") || l.equals("cancel") || l.equals("nahi")
                || l.equals("na") || t.equals("থাক") || l.equals("thak")
                || l.contains("mat bhejo") || l.contains("don't send")
                || t.equals("नहीं") || t.contains("मत भेजो")
                || CommandEngine.isStopWord(text);
    }

    /** Company name aliases (v4.9.77 smart Gmail): he says জিও,
     * এয়ারটেল, ফ্লিপকার্ট - understand the company anyway. */
    private static final String[][] COMPANY_ALIASES = {
            {"জিও", "Jio"}, {"jio", "Jio"},
            {"এয়ারটেল", "Airtel"}, {"airtel", "Airtel"},
            {"ফ্লিপকার্ট", "Flipkart"}, {"flipkart", "Flipkart"},
            {"অ্যামাজন", "Amazon"}, {"আমাজন", "Amazon"}, {"amazon", "Amazon"},
            {"বিকাশ", "bKash"}, {"bkash", "bKash"},
            {"নগদ", "Nagad"}, {"nagad", "Nagad"},
            {"পেটিএম", "Paytm"}, {"paytm", "Paytm"},
            {"ফোনপে", "PhonePe"}, {"phonepe", "PhonePe"},
            {"গুগল", "Google"}, {"google", "Google"},
            {"ইউটিউব", "YouTube"}, {"youtube", "YouTube"},
            {"হোয়াটসঅ্যাপ", "WhatsApp"}, {"whatsapp", "WhatsApp"},
            {"ফেসবুক", "Facebook"}, {"facebook", "Facebook"},
            {"ইনস্টাগ্রাম", "Instagram"}, {"instagram", "Instagram"},
            {"এসবিআই", "SBI"}, {"sbi", "SBI"},
            {"ভোডাফোন", "Vi"}, {"vodafone", "Vi"},
            {"বিএসএনএল", "BSNL"}, {"bsnl", "BSNL"},
            {"স্যামসাং", "Samsung"}, {"samsung", "Samsung"},
            {"শাওমি", "Xiaomi"}, {"xiaomi", "Xiaomi"}, {"redmi", "Xiaomi"},
            {"অপ্পো", "Oppo"}, {"oppo", "Oppo"},
            {"ভিভো", "Vivo"}, {"vivo", "Vivo"},
            {"রিয়েলমি", "Realme"}, {"realme", "Realme"},
            {"মিন্ত্রা", "Myntra"}, {"myntra", "Myntra"},
            {"মিশো", "Meesho"}, {"meesho", "Meesho"},
            {"জোমাটো", "Zomato"}, {"zomato", "Zomato"},
            {"সুইগি", "Swiggy"}, {"swiggy", "Swiggy"},
            {"ওলা", "Ola"}, {"উবার", "Uber"}, {"uber", "Uber"},
            {"এইচডিএফসি", "HDFC"}, {"hdfc", "HDFC"},
            {"আইসিআইসিআই", "ICICI"}, {"icici", "ICICI"},
    };

    private static String canonicalCompany(String utterance) {
        if (utterance == null) return "";
        String low = utterance.toLowerCase(Locale.ENGLISH);
        for (String[] a : COMPANY_ALIASES) {
            if (utterance.contains(a[0]) || low.contains(a[0])) return a[1];
        }
        return "";
    }

    /** Why this department address fits his problem, spoken in
     * his language (v4.9.77): refund money -> grievance/refund,
     * net/recharge -> care, order -> support. */
    private static String deptReason(String problem, String address,
                                     int style) {
        String p = problem == null ? "" : problem;
        String a = address == null ? "" : address.toLowerCase(Locale.ENGLISH);
        boolean refund = p.contains("ফেরত") || p.contains("রিফান্ড")
                || p.toLowerCase(Locale.ENGLISH).contains("refund")
                || p.contains("টাকা") && (p.contains("কেটে") || p.contains("কাটলো"));
        boolean net = p.contains("নেট") || p.contains("রিচার্জ")
                || p.contains("সিম") || p.toLowerCase(Locale.ENGLISH).contains("recharge")
                || p.toLowerCase(Locale.ENGLISH).contains("network");
        boolean order = p.contains("অর্ডার") || p.contains("ডেলিভারি")
                || p.toLowerCase(Locale.ENGLISH).contains("order");
        if (refund && (a.contains("grievance") || a.contains("refund")
                || a.contains("care") || a.contains("support"))) {
            return loc(style,
                    "This is their grievance/care address - for money-back problems this is the right place. ",
                    "এটা ওদের অভিযোগ/care বিভাগের ঠিকানা — টাকা ফেরতের সমস্যায় এখানেই পাঠাতে হয়। ",
                    "यह उनका grievance/care पता है - पैसे वापसी की समस्या के लिए यही सही जगह है। ",
                    "Eta oder obhijog/care bibhager thikana — taka feroter somossay ekhanei pathate hoy. ",
                    "Yeh unka grievance/care pata hai - paise wapsi ki samasya ke liye yahi sahi jagah hai. ");
        }
        if (net && (a.contains("care") || a.contains("support"))) {
            return loc(style,
                    "This is their care address - for net/recharge problems this is the right place. ",
                    "এটা ওদের care বিভাগের ঠিকানা — নেট/রিচার্জের সমস্যায় এখানেই পাঠাতে হয়। ",
                    "यह उनका care पता है - नेट/रिचार्ज समस्या के लिए यही सही जगह है। ",
                    "Eta oder care bibhager thikana — net/recharge er somossay ekhanei pathate hoy. ",
                    "Yeh unka care pata hai - net/recharge samasya ke liye yahi sahi jagah hai. ");
        }
        if (order && (a.contains("support") || a.contains("care")
                || a.contains("help"))) {
            return loc(style,
                    "This is their support address - for order problems this is the right place. ",
                    "এটা ওদের support বিভাগের ঠিকানা — অর্ডারের সমস্যায় এখানেই পাঠাতে হয়। ",
                    "यह उनका support पता है - ऑर्डर समस्या के लिए यही सही जगह है। ",
                    "Eta oder support bibhager thikana — order er somossay ekhanei pathate hoy. ",
                    "Yeh unka support pata hai - order samasya ke liye yahi sahi jagah hai. ");
        }
        return "";
    }

    /** Spell an address back letter by letter (dictated address). */
    private static String spelledAddress(String address) {
        int at = address.indexOf('@');
        if (at <= 0) return address;
        StringBuilder sb = new StringBuilder();
        for (char c : address.substring(0, at).toCharArray()) {
            sb.append(c).append(' ');
        }
        return sb.toString().trim() + " at " + address.substring(at + 1);
    }

    private static void clearState(Context ctx) {
        cp(ctx).edit().remove("email_state").remove("email_company")
                .remove("email_problem").remove("email_address")
                .remove("email_subject").remove("email_body")
                .remove("email_detail_asked").remove("email_candidates")
                .remove("email_detail_queue").remove("email_detail_current")
                .remove("email_detail_answers").remove("email_detail_prefix")
                .remove("email_tone").remove("email_detail_rounds")
                .remove("email_prev_subject")
                .remove("email_time").remove("email_search_token").apply();
    }

    private static void saveState(Context ctx, String state, int style) {
        cp(ctx).edit().putString("email_state", state)
                .putInt("email_style", style)
                .putLong("email_time", System.currentTimeMillis()).apply();
    }

    /**
     * Entry point for a fresh email request. The whole utterance
     * goes to the AI, which extracts company + problem and finds
     * the official support email in one step.
     */
    public static void start(Context ctx, String text, int style,
                             CommandEngine.Reply reply) {
        diag(ctx, "request heard");
        if (!CommandEngine.isOnline(ctx)) {
            diag(ctx, "no net");
            reply.say(loc(style,
                    "No net, so I cannot find the company email. Turn on the net and ask again.",
                    "নেট নেই, তাই কোম্পানির ইমেইল খুঁজতে পারছি না। নেট চালু করে আবার বলো।",
                    "नेट नहीं है, इसलिए कंपनी का ईमेल नहीं खोज सकता। नेट चालू करके फिर बोलो।",
                    "Net nei, tai companyr email khujte parchi na. Net chalu kore abar bolo.",
                    "Net nahi hai, isliye company ka email nahi khooj sakta. Net chalu karke phir bolo."));
            return;
        }
        // Bare trigger with no company/problem yet: ask for both.
        String stripped = text.replaceAll("(?i)email company", "")
                .replace("ইমেইল", "").replace("ই-মেইল", "").replace("ईमेल", "")
                .replaceAll("(?i)email|e-mail", "")
                .replace("পাঠাও", "").replace("করো", "").replace("কোম্পানিকে", "")
                .replace("কোম্পানি", "").replaceAll("(?i)send|bhejo|pathao|karo|company", "")
                .replaceAll("[,।.!?]+", " ").trim();
        if (stripped.length() < 3) {
            clearState(ctx);
            saveState(ctx, "await_details", style);
            reply.say(loc(style,
                    "Which company, and what is the problem? Tell me both.",
                    "কোন কোম্পানি, আর কী সমস্যা? দুটোই বলো।",
                    "कौन सी कंपनी, और क्या समस्या है? दोनों बताओ।",
                    "Kon company, ar ki somossa? Dutoi bolo.",
                    "Kaun si company, aur kya samasya hai? Dono batao."));
            return;
        }
        // Dictated address (v4.9.77): he says the address himself -
        // use it exactly and confirm the spelling back.
        Matcher dm = EMAIL_RE.matcher(text);
        if (dm.find()) {
            String addr = dm.group();
            String comp = canonicalCompany(text);
            if (comp.isEmpty()) comp = companyFromUtterance(text);
            cp(ctx).edit().putString("email_company", comp)
                    .putString("email_problem", text)
                    .putString("email_address", addr).apply();
            diag(ctx, "dictated address " + addr);
            saveState(ctx, "await_address_confirm", style);
            reply.say(loc(style,
                    "You said the address: " + addr + " - spelled: "
                            + spelledAddress(addr)
                            + ". Shall I write to this address? Say yes or no.",
                    "তুমি ঠিকানাটা বললে: " + addr + " — বানানটা হলো: "
                            + spelledAddress(addr)
                            + "। এই ঠিকানায় লিখবো? হ্যাঁ বা না বলো।",
                    "तुमने पता बताया: " + addr + " - स्पेलिंग: "
                            + spelledAddress(addr)
                            + "। इस पते पर लिखूँ? हाँ या नहीं बोलो।",
                    "Tumi thikanata bolle: " + addr + " — bananta holo: "
                            + spelledAddress(addr)
                            + ". Ei thikanay likhbo? Hyan ba na bolo.",
                    "Tumne pata bataya: " + addr + " - spelling: "
                            + spelledAddress(addr)
                            + ". Is pate par likhun? Haan ya nahi bolo."));
            return;
        }
        // "আগের ইমেইলটার মতো আরেকটা পাঠাও" (v4.9.77): reuse the
        // last company's address + subject pattern.
        if (text.contains("আগের ইমেইল") || text.contains("আগেরটার মতো")
                || text.toLowerCase(Locale.ENGLISH).contains("previous email")
                || text.toLowerCase(Locale.ENGLISH).contains("like the last email")) {
            String hist = cp(ctx).getString("email_history", "");
            String[] lines = hist.split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                String[] hp = lines[i].split("\\|", 3);
                if (hp.length == 3 && !hp[0].trim().isEmpty()) {
                    String known2 = knownAddress(ctx, hp[0]);
                    if (known2 != null) {
                        String[] kp = known2.split("\\|", 2);
                        cp(ctx).edit().putString("email_company", hp[0])
                                .putString("email_problem", text)
                                .putString("email_address", kp[1])
                                .putString("email_prev_subject", hp[1]).apply();
                        diag(ctx, "previous-email pattern for " + hp[0]);
                        maybeAskDetail(ctx, style, reply);
                        return;
                    }
                }
            }
        }
        // Remembered company (v4.9.75): an address he confirmed
        // before is reused without asking again.
        String known = knownAddress(ctx, text);
        if (known != null) {
            String[] parts = known.split("\\|", 2);
            cp(ctx).edit().putString("email_company", parts[0])
                    .putString("email_problem", text)
                    .putString("email_address", parts[1]).apply();
            diag(ctx, "remembered address for " + parts[0]);
            maybeAskDetail(ctx, style, reply);
            return;
        }
        findEmail(ctx, text, style, reply);
    }

    private static String knownAddress(Context ctx, String text) {
        String all = cp(ctx).getString("email_known", "");
        String canon = canonicalCompany(text);
        String low = (text + " " + canon).toLowerCase(Locale.ENGLISH);
        for (String line : all.split("\\n")) {
            String[] p = line.split("\\|", 2);
            if (p.length == 2 && !p[0].trim().isEmpty()
                    && low.contains(p[0].trim().toLowerCase(Locale.ENGLISH))) {
                return line;
            }
        }
        return null;
    }

    private static void rememberAddress(Context ctx, String company,
                                        String address) {
        if (company == null || company.isEmpty() || address == null
                || address.isEmpty()) return;
        String all = cp(ctx).getString("email_known", "");
        StringBuilder sb = new StringBuilder();
        for (String line : all.split("\\n")) {
            if (!line.toLowerCase(Locale.ENGLISH).startsWith(
                    company.toLowerCase(Locale.ENGLISH) + "|")
                    && !line.trim().isEmpty()) {
                sb.append(line).append("\n");
            }
        }
        sb.append(company).append("|").append(address);
        cp(ctx).edit().putString("email_known", sb.toString()).apply();
    }

    /** Missing-detail check (v4.9.77 smart Gmail): what does the
     * draft still need - since when, an id number, what he wants
     * (fix or money back)? Ask only the missing pieces, accept
     * answers across turns, never re-ask answered things. */
    private static java.util.List<String> missingDetails(String problem) {
        java.util.List<String> miss = new java.util.ArrayList<>();
        String p = problem == null ? "" : problem;
        String low = p.toLowerCase(Locale.ENGLISH);
        boolean since = p.contains("কবে") || p.contains("দিন") || p.contains("সপ্তাহ")
                || p.contains("কাল") || p.contains("আজ") || p.contains("মাস")
                || low.contains("since") || low.contains("days")
                || p.contains("कब") || p.contains("दिन") || p.contains("कल");
        boolean id = p.matches(".*\\d{4,}.*");
        boolean want = p.contains("ফেরত") || p.contains("ঠিক কর")
                || p.contains("বদলে") || p.contains("বদলি")
                || low.contains("refund") || low.contains("replace")
                || low.contains("fix") || p.contains("वापस");
        if (!since) miss.add("since");
        if (!id) miss.add("id");
        if (!want) miss.add("want");
        return miss;
    }

    /** Company-based detail questions (v4.9.79, Arif: "ইমেইল
     * লিখে ও নিজে থেকে জিজ্ঞাসা করবে কি কি পাঠাতে হবে যেমন নম্বর,
     * আমার জিমেইল - কোম্পানির উপর ভিত্তি করে ও প্রশ্ন করবে এবং ঠিক
     * তাই যুক্ত করে দেবে"): telecom asks mobile + since when,
     * bank asks account last 4 digits (never PIN/password),
     * shopping asks order id + amount, generic asks name/mobile/
     * own email. One by one, skippable, answers inserted into
     * the draft; his own name/mobile/email remembered for next
     * time so he is not asked again. */
    private static java.util.List<String> detailQueue(Context ctx) {
        String company = cp(ctx).getString("email_company", "");
        String address = cp(ctx).getString("email_address", "");
        String problem = cp(ctx).getString("email_problem", "");
        String all = (company + " " + address + " " + problem)
                .toLowerCase(Locale.ENGLISH);
        java.util.List<String> q = new java.util.ArrayList<>();
        boolean telecom = all.contains("jio") || all.contains("airtel")
                || all.contains("bsnl") || all.contains("vodafone")
                || problem.contains("নেট") || problem.contains("রিচার্জ")
                || problem.contains("সিম");
        boolean bank = all.contains("bank") || all.contains("sbi")
                || all.contains("hdfc") || all.contains("icici")
                || problem.contains("ব্যাংক") || problem.contains("অ্যাকাউন্ট");
        boolean shop = all.contains("flipkart") || all.contains("amazon")
                || all.contains("myntra") || all.contains("meesho")
                || problem.contains("অর্ডার") || problem.contains("ডেলিভারি");
        boolean hasNumber = problem.matches(".*\\d{6,}.*");
        if (telecom) {
            if (!hasNumber && cp(ctx).getString("email_own_mobile", "").isEmpty())
                q.add("mobile");
            q.add("since");
        } else if (bank) {
            q.add("account_last4");
            q.add("since");
        } else if (shop) {
            if (!problem.matches(".*\\d{4,}.*")) q.add("order_id");
            q.add("amount");
        } else {
            if (cp(ctx).getString("email_own_name", "").isEmpty()) q.add("name");
            if (!hasNumber && cp(ctx).getString("email_own_mobile", "").isEmpty())
                q.add("mobile");
            if (cp(ctx).getString("email_own_email", "").isEmpty())
                q.add("own_email");
            q.add("since");
        }
        // Drop questions already answered in his problem words.
        java.util.List<String> miss = missingDetails(problem);
        q.removeIf(k -> k.equals("since") && !miss.contains("since"));
        return q;
    }

    private static String detailQuestion(String key, int style) {
        switch (key) {
            case "mobile": return loc(style,
                    "What is your mobile number? The company may call you. Say it, or say skip.",
                    "তোমার মোবাইল নম্বরটা বলো, কোম্পানি কল করতে পারে। না দিতে চাইলে বলো বাদ দাও।",
                    "तुम्हारा मोबाइल नंबर बताओ, कंपनी कॉल कर सकती है। नहीं देना तो बोलो छोड़ दो।",
                    "Tomar mobile number ta bolo, company call korte pare. Na dite chaile bolo baad dao.",
                    "Tumhara mobile number batao, company call kar sakti hai. Nahi dena to bolo chhod do.");
            case "since": return loc(style,
                    "Since when is this problem? Or say skip.",
                    "সমস্যাটা কবে থেকে হচ্ছে? না জানলে বলো বাদ দাও।",
                    "समस्या कब से है? नहीं पता तो बोलो छोड़ दो।",
                    "Somossata kobe theke hocche? Na janle bolo baad dao.",
                    "Samasya kab se hai? Nahi pata to bolo chhod do.");
            case "account_last4": return loc(style,
                    "Tell me only the LAST 4 digits of your account number. Never give your PIN or password. Or say skip.",
                    "অ্যাকাউন্ট নম্বরের শুধু শেষ ৪টা অঙ্ক বলো। পিন বা পাসওয়ার্ড কখনো দেবে না। না দিতে চাইলে বলো বাদ দাও।",
                    "अकाउंट नंबर के सिर्फ आखिरी 4 अंक बताओ। पिन या पासवर्ड कभी मत देना। नहीं देना तो बोलो छोड़ दो।",
                    "Account number er shudhu shesh 4ta onko bolo. Pin ba password kokhono debe na. Na dite chaile bolo baad dao.",
                    "Account number ke sirf aakhiri 4 ank batao. Pin ya password kabhi mat dena. Nahi dena to bolo chhod do.");
            case "order_id": return loc(style,
                    "What is the order id? Or say skip.",
                    "অর্ডার আইডিটা বলো। না জানলে বলো বাদ দাও।",
                    "ऑर्डर आईडी बताओ। नहीं पता तो बोलो छोड़ दो।",
                    "Order id ta bolo. Na janle bolo baad dao.",
                    "Order id batao. Nahi pata to bolo chhod do.");
            case "amount": return loc(style,
                    "How much money is involved? Or say skip.",
                    "কত টাকার ব্যাপার? না জানলে বলো বাদ দাও।",
                    "कितने पैसे की बात है? नहीं पता तो बोलो छोड़ दो।",
                    "Koto takar bepar? Na janle bolo baad dao.",
                    "Kitne paise ki baat hai? Nahi pata to bolo chhod do.");
            case "name": return loc(style,
                    "What name shall I write in the email? Or say skip.",
                    "ইমেইলে কোন নাম লিখবো? না বলতে চাইলে বলো বাদ দাও।",
                    "ईमेल में कौन सा नाम लिखूँ? नहीं बताना तो बोलो छोड़ दो।",
                    "Email e kon nam likhbo? Na bolte chaile bolo baad dao.",
                    "Email mein kaun sa naam likhun? Nahi batana to bolo chhod do.");
            case "own_email": return loc(style,
                    "What is your own email address for their reply? Or say skip.",
                    "তোমার নিজের ইমেইল ঠিকানাটা বলো, ওরা ওখানে উত্তর দেবে। না দিতে চাইলে বলো বাদ দাও।",
                    "तुम्हारा अपना ईमेल पता बताओ, वे वहाँ जवाब देंगे। नहीं देना तो बोलो छोड़ दो।",
                    "Tomar nijer email thikanata bolo, ora okhane uttor debe. Na dite chaile bolo baad dao.",
                    "Tumhara apna email pata batao, ve wahan jawab denge. Nahi dena to bolo chhod do.");
            default: return "";
        }
    }

    private static void maybeAskDetail(Context ctx, int style,
                                       CommandEngine.Reply reply) {
        String queueStr = cp(ctx).getString("email_detail_queue", null);
        java.util.List<String> q = new java.util.ArrayList<>();
        if (queueStr == null) {
            q = detailQueue(ctx);
        } else if (!queueStr.isEmpty()) {
            q.addAll(java.util.Arrays.asList(queueStr.split(",")));
        }
        if (q.isEmpty()) {
            cp(ctx).edit().remove("email_detail_queue")
                    .remove("email_detail_current").apply();
            draftEmail(ctx, style);
            return;
        }
        String key = q.remove(0);
        cp(ctx).edit().putString("email_detail_queue",
                        String.join(",", q))
                .putString("email_detail_current", key)
                .putBoolean("email_detail_asked", true).apply();
        saveState(ctx, "await_detail", style);
        String prefix = cp(ctx).getString("email_detail_prefix", "");
        cp(ctx).edit().remove("email_detail_prefix").apply();
        reply.say(prefix + detailQuestion(key, style));
    }

    /** AI step 1: extract company + problem, find official email. */
    private static void findEmail(Context ctx, String utterance, int style,
                                  CommandEngine.Reply reply) {
        reply.say(loc(style, "Wait a moment, finding the company email.",
                "একটু দাঁড়াও, কোম্পানির ইমেইল খুঁজছি।",
                "थोड़ा रुको, कंपनी का ईमेल खोज रहा हूँ।",
                "Ektu darao, companyr email khujchi.",
                "Thoda ruko, company ka email khooj raha hoon."));
        final Context appCtx = ctx.getApplicationContext();
        final long searchToken = System.currentTimeMillis();
        cp(ctx).edit().putLong("email_search_token", searchToken).apply();
        new Thread(() -> {
            String canonHint = canonicalCompany(utterance);
            String prompt = "The user (in India) wants to email a company about a problem. "
                    + "He said: \"" + utterance + "\" (Bengali, Hindi or English, maybe mixed, "
                    + "maybe speech-recognition errors; company names may be in Bengali "
                    + "script like জিও=Jio, এয়ারটেল=Airtel, ফ্লিপকার্ট=Flipkart, "
                    + "অ্যামাজন=Amazon, বিকাশ=bKash, পেটিএম=Paytm"
                    + (canonHint.isEmpty() ? "" : "; the company is likely " + canonHint)
                    + "). Extract the company name and the problem, and classify the "
                    + "problem type (net/recharge, order/delivery, refund/money, "
                    + "account, other). Then give the company's OFFICIAL email address "
                    + "for India for THAT problem type if it is a well-known, widely "
                    + "published official address you are confident about - the right "
                    + "department (care/support for net and order problems, "
                    + "grievance/refund for money-back problems). NEVER invent or guess "
                    + "an email address. If you are not sure of an official address, "
                    + "use \"UNKNOWN\". If the company or the problem is missing from "
                    + "his words, use \"MISSING\" for that field. Reply with ONLY JSON: "
                    + "{\"company\":\"...\",\"problem\":\"...\",\"email\":\"...\"}";
            String raw = CommandEngine.aiChatReply(appCtx, prompt);
            if (raw == null) {
                // Slow net drops the first try often (v4.9.76).
                raw = CommandEngine.aiChatReply(appCtx, prompt);
            }
            JSONObject j = parseJson(raw);
            if (j == null) j = fallbackExtract(raw, utterance);
            diag(appCtx, j == null ? "AI no answer, trying web search"
                    : "AI answered, email=" + j.optString("email", "?"));
            String company = j == null ? companyFromUtterance(utterance)
                    : j.optString("company", "").trim();
            if (company.isEmpty() || company.equalsIgnoreCase("MISSING")) {
                company = canonicalCompany(utterance);
            }
            String problem = j == null ? utterance
                    : j.optString("problem", "").trim();
            String email = j == null ? "UNKNOWN"
                    : j.optString("email", "").trim();
            // Cancelled/superseded while searching (v4.9.78):
            // never speak the ask-company line unprompted.
            if (cp(appCtx).getLong("email_search_token", 0) != searchToken) {
                diag(appCtx, "search aborted - pending cancelled");
                return;
            }
            if (company.isEmpty() || company.equalsIgnoreCase("MISSING")) {
                clearState(appCtx);
                saveState(appCtx, "await_details", style);
                deliver(appCtx, loc(style,
                        "Which company, and what is the problem? Tell me both clearly.",
                        "কোন কোম্পানি, আর কী সমস্যা? দুটোই পরিষ্কার করে বলো।",
                        "कौन सी कंपनी, और क्या समस्या है? दोनों साफ़ बताओ।",
                        "Kon company, ar ki somossa? Dutoi porishkar kore bolo.",
                        "Kaun si company, aur kya samasya hai? Dono saaf batao."));
                return;
            }
            if (problem.isEmpty() || problem.equalsIgnoreCase("MISSING")) {
                problem = utterance;
            }
            cp(appCtx).edit().putString("email_company", company)
                    .putString("email_problem", problem).apply();
            Matcher m = EMAIL_RE.matcher(email);
            if (!email.equalsIgnoreCase("UNKNOWN") && m.find()) {
                confirmAddress(appCtx, company, m.group(), style, false);
                return;
            }
            // AI does not know it: search the web (v4.9.76, his
            // explicit ask - Google/Chrome search to find it).
            diag(appCtx, "web searching email for " + company);
            java.util.List<String> found = WebSearch.searchCompanyEmails(company);
            diag(appCtx, "web search found " + found.size() + " candidate(s)"
                    + (found.isEmpty() ? "" : ": " + found));
            if (found.size() == 1) {
                confirmAddress(appCtx, company, found.get(0), style, true);
                return;
            }
            if (found.size() > 1) {
                StringBuilder joined = new StringBuilder();
                StringBuilder spoken = new StringBuilder();
                for (int i = 0; i < found.size(); i++) {
                    if (i > 0) joined.append("\n");
                    joined.append(found.get(i));
                    spoken.append(i + 1).append(". ").append(found.get(i))
                            .append("  ");
                }
                cp(appCtx).edit().putString("email_candidates",
                        joined.toString()).apply();
                saveState(appCtx, "await_address_choice", style);
                deliver(appCtx, loc(style,
                        "Web search found these emails for " + company + ": "
                                + spoken + "Which one shall I write to? Say the number.",
                        "ওয়েব সার্চ করে " + company + "-এর এই ইমেইলগুলো পেলাম: "
                                + spoken + "কোনটায় লিখবো? নম্বরটা বলো।",
                        "वेब सर्च से " + company + " के ये ईमेल मिले: "
                                + spoken + "किस पर लिखूँ? नंबर बताओ।",
                        "Web search kore " + company + " er ei email gulo pelam: "
                                + spoken + "Kontay likhbo? Number ta bolo.",
                        "Web search se " + company + " ke ye email mile: "
                                + spoken + "Kis par likhun? Number batao."));
                return;
            }
            // Search also failed: open Google search in Chrome as
            // the last resort, after telling him (his ask).
            saveState(appCtx, "await_known_address", style);
            boolean opened = openGoogleSearch(appCtx,
                    company + " customer care email official");
            diag(appCtx, "web search empty, google page opened=" + opened);
            deliver(appCtx, loc(style,
                    opened ? "I could not find " + company + "'s email myself, so I opened Google search for it. Look there, and tell me the email address you see."
                            : "I could not find " + company + "'s email. If you know the email address, say it.",
                    opened ? company + "-এর ইমেইল নিজে খুঁজে পেলাম না, তাই Google সার্চ খুলে দিলাম। ওখানে দেখে ইমেইল ঠিকানাটা আমাকে বলো।"
                            : company + "-এর ইমেইল খুঁজে পেলাম না। তুমি ইমেইল ঠিকানাটা জানলে বলো।",
                    opened ? company + " का ईमेल खुद नहीं खोज पाया, इसलिए Google सर्च खोल दिया। वहाँ देखकर ईमेल पता मुझे बताओ।"
                            : company + " का ईमेल नहीं खोज पाया। अगर तुम ईमेल पता जानते हो तो बताओ।",
                    opened ? company + " er email nije khuje pelam na, tai Google search khule dilam. Okhane dekhe email thikanata amake bolo."
                            : company + " er email khuje pelam na. Tumi email thikanata janle bolo.",
                    opened ? company + " ka email khud nahi khooj paya, isliye Google search khol diya. Wahan dekhkar email pata mujhe batao."
                            : company + " ka email nahi khooj paya. Agar tum email pata jante ho to batao."));
        }).start();
    }

    /** Show a found address for his yes/no before drafting. */
    private static void confirmAddress(Context ctx, String company,
                                       String address, int style,
                                       boolean fromWeb) {
        cp(ctx).edit().putString("email_address", address).apply();
        saveState(ctx, "await_address_confirm", style);
        diag(ctx, "confirming address " + address + (fromWeb ? " (web)" : " (AI)"));
        String reason = deptReason(cp(ctx).getString("email_problem", ""),
                address, style);
        deliver(ctx, reason + loc(style,
                (fromWeb ? "Web search found " : "Found ") + company
                        + "'s email: " + address
                        + ". Shall I write the email to this address? Say yes or no. You will tap Send yourself.",
                (fromWeb ? "ওয়েব সার্চ করে " : "") + company
                        + "-এর ইমেইল পেয়েছি: " + address
                        + " — এই ঠিকানায় ইমেইল লিখবো? হ্যাঁ বা না বলো। Send তুমি নিজে হাতে টিপবে।",
                (fromWeb ? "वेब सर्च से " : "") + company
                        + " का ईमेल मिला: " + address
                        + " — इस पते पर ईमेल लिखूँ? हाँ या नहीं बोलो। Send तुम खुद दबाओगे।",
                (fromWeb ? "Web search kore " : "") + company
                        + " er email peyechi: " + address
                        + " — ei thikanay email likhbo? Hyan ba na bolo. Send tumi nije hate tipbe.",
                (fromWeb ? "Web search se " : "") + company
                        + " ka email mila: " + address
                        + " — is pate par email likhun? Haan ya nahi bolo. Send tum khud dabaoge."));
    }

    /** Last resort: Google search page in Chrome/browser. */
    private static boolean openGoogleSearch(Context ctx, String query) {
        try {
            String url = "https://www.google.com/search?q="
                    + java.net.URLEncoder.encode(query, "UTF-8");
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String companyFromUtterance(String utterance) {
        String canon = canonicalCompany(utterance);
        if (!canon.isEmpty()) return canon;
        Matcher cm = Pattern.compile("([A-Za-z][A-Za-z0-9& ]{1,30}?)\\s*(কোম্পানি|company|कंपनी)")
                .matcher(utterance);
        if (cm.find()) return cm.group(1).trim();
        String[] known = {"Jio", "Airtel", "Vi", "Vodafone", "BSNL", "Amazon",
                "Flipkart", "Google", "YouTube", "WhatsApp", "Facebook",
                "Instagram", "Paytm", "PhonePe", "SBI", "HDFC", "ICICI",
                "Samsung", "Xiaomi", "Oppo", "Vivo", "Realme"};
        String low = utterance.toLowerCase(Locale.ENGLISH);
        for (String k : known) {
            if (low.contains(k.toLowerCase(Locale.ENGLISH))) return k;
        }
        return "";
    }


    /** Draft validation gate (v4.9.79, Arif's screenshot: Gmail
     * opened with EMPTY subject and body only "Thank you for your
     * assistance..." - the AI returned a closing-only draft and
     * nothing checked it). A draft may open Gmail only if subject
     * is real and body has greeting + his problem + a request +
     * sign-off. Otherwise regenerate once, then template. */
    private static boolean validDraft(String subject, String body,
                                      String company, String problem) {
        if (subject == null || body == null) return false;
        String sub = subject.trim(), bod = body.trim();
        if (sub.length() < 10 || sub.length() > 140) return false;
        if (bod.length() < 140) return false;
        String low = bod.toLowerCase(Locale.ENGLISH);
        boolean greeting = low.startsWith("dear") || low.startsWith("hello")
                || low.startsWith("respected") || low.contains("dear sir")
                || low.contains("dear team") || low.contains("hello team");
        boolean request = low.contains("please") || low.contains("request")
                || low.contains("resolve") || low.contains("help")
                || low.contains("refund") || low.contains("look into");
        boolean signoff = bod.contains("Arif");
        int lines = bod.split("\n").length;
        // Body must actually talk about his problem/company, not
        // just a closing line: a significant word from the problem
        // (or the company name) must appear.
        boolean about = company != null && !company.isEmpty()
                && low.contains(company.toLowerCase(Locale.ENGLISH));
        if (!about && problem != null) {
            for (String w : problem.toLowerCase(Locale.ENGLISH)
                    .split("[^a-z0-9]+")) {
                if (w.length() >= 4 && low.contains(w)) { about = true; break; }
            }
        }
        // Bengali/Hindi problem words: any 4+ char token present.
        if (!about && problem != null) {
            for (String w : problem.split("\\s+")) {
                if (w.length() >= 4 && bod.contains(w)) { about = true; break; }
            }
        }
        return greeting && request && signoff && lines >= 4 && about;
    }

    private static String[] templateDraft(String company, String problem,
                                         String details, String contact) {
        String prob = problem == null ? "" : problem.trim();
        String low = prob.toLowerCase(Locale.ENGLISH);
        String subject;
        if (prob.contains("ফেরত") || prob.contains("রিফান্ড")
                || low.contains("refund")) {
            subject = "Refund request - help needed from " + company;
        } else if (prob.contains("নেট") || prob.contains("রিচার্জ")
                || low.contains("network") || low.contains("recharge")
                || low.contains("internet")) {
            subject = "Network/internet problem - urgent help needed";
        } else if (prob.contains("অর্ডার") || prob.contains("ডেলিভারি")
                || low.contains("order") || low.contains("delivery")) {
            subject = "Problem with my order - help needed";
        } else if (prob.contains("অ্যাকাউন্ট") || low.contains("account")) {
            subject = "Account problem - help needed from " + company;
        } else {
            subject = "Help needed regarding my problem with " + company;
        }
        String body = "Dear " + company + " Support Team,\n\n"
                + "I am writing about the following problem: " + prob + "\n\n"
                + "This problem is causing me a lot of trouble, so please "
                + "look into it and help me resolve it at the earliest. "
                + "If you need any more details from my side, please let "
                + "me know and I will share them.\n\n"
                + "Thank you for your assistance. I look forward to "
                + "hearing from you soon.\n\n"
                + (details == null || details.isEmpty() ? ""
                    : "\n\nDetails:\n" + details)
                + "\n\nRegards,\nArif"
                + (contact == null || contact.isEmpty() ? ""
                    : "\n" + contact.trim());
        return new String[]{subject, body};
    }

    /** AI step 2: draft the email, then ask for send confirmation. */
    private static void draftEmail(Context ctx, int style) {
        SharedPreferences p = cp(ctx);
        final String company = p.getString("email_company", "");
        final String problem = p.getString("email_problem", "");
        final String address = p.getString("email_address", "");
        deliver(ctx, loc(style, "Writing the email...",
                "ইমেইলটা লিখছি...", "ईमेल लिख रहा हूँ...",
                "Email ta likhchi...", "Email likh raha hoon."));
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            String tone = cp(appCtx).getString("email_tone", "");
            String detailAnswers = cp(appCtx).getString("email_detail_answers", "");
            String ownName = cp(appCtx).getString("email_own_name", "");
            String ownMobile = cp(appCtx).getString("email_own_mobile", "");
            String ownEmail = cp(appCtx).getString("email_own_email", "");
            String contactBlock = "";
            if (!ownName.isEmpty()) contactBlock += "Name: " + ownName + "\n";
            if (!ownMobile.isEmpty()) contactBlock += "Mobile: " + ownMobile + "\n";
            if (!ownEmail.isEmpty()) contactBlock += "Email: " + ownEmail + "\n";
            String prevSubject = cp(appCtx).getString("email_prev_subject", "");
            String prompt = "Write a professional customer-support email in English. "
                    + "Company: " + company + ". The customer's problem and details, in his "
                    + "own words: \"" + problem + "\". Structure: a clear specific subject "
                    + "line; polite greeting; what the problem is; since when (only if he "
                    + "said); his number/order id (only if he gave one); exactly what he "
                    + "wants (fix, replacement or refund - only what he asked); a request "
                    + "for resolution within a reasonable time; sign off with the name Arif. "
                    + (detailAnswers.isEmpty() ? ""
                        : "Details he gave when asked (insert exactly these, "
                          + "in proper places): " + detailAnswers + ". ")
                    + (contactBlock.isEmpty() ? ""
                        : "End the email with this contact section exactly:\n"
                          + contactBlock)
                    + "Use dates and amounts ONLY from his words - never invent account "
                    + "numbers, order ids, dates or amounts he did not give. "
                    + (tone.equals("strong")
                        ? "Tone: firm and strong - this is a serious complaint, ask for "
                          + "urgent action and escalation if needed, still polite. "
                        : tone.equals("soft")
                        ? "Tone: very soft and humble, a gentle request. "
                        : "Tone: polite and clear. ")
                    + (prevSubject.isEmpty() ? ""
                        : "He emailed this company before with subject \"" + prevSubject
                          + "\" - follow a similar pattern and politely refer to the "
                          + "earlier email. ")
                    + "Reply with ONLY JSON: {\"subject\":\"...\",\"body\":\"...\"} "
                    + "where body uses \\n for line breaks.";
            String subject = "", body = "";
            for (int attempt = 0; attempt < 2; attempt++) {
                String usePrompt = attempt == 0 ? prompt
                        : prompt + " IMPORTANT: your previous draft was "
                          + "incomplete (empty subject or only a closing "
                          + "line). Write the COMPLETE email now: a real "
                          + "subject mentioning the problem, greeting, "
                          + "the problem in detail, your request, and "
                          + "sign-off as Arif. Subject must not be empty "
                          + "and body must be at least 5 lines.";
                String raw = CommandEngine.aiChatReply(appCtx, usePrompt);
                JSONObject j = parseJson(raw);
                subject = j == null ? "" : j.optString("subject", "").trim();
                body = j == null ? "" : j.optString("body", "").trim();
                // Some models put subject inside body first line.
                if (subject.isEmpty() && body.toLowerCase(Locale.ENGLISH)
                        .startsWith("subject:")) {
                    int nl = body.indexOf('\n');
                    if (nl > 0) {
                        subject = body.substring(8, nl).trim();
                        body = body.substring(nl + 1).trim();
                    }
                }
                if (validDraft(subject, body, company, problem)) break;
                diag(appCtx, "draft attempt " + (attempt + 1)
                        + " invalid subjectLen=" + subject.length()
                        + " bodyLen=" + body.length());
                subject = ""; body = "";
            }
            if (subject.isEmpty() || body.isEmpty()) {
                // Solid local template from his own words - Gmail
                // must never open with empty subject/closing only.
                String[] td = templateDraft(company, problem, detailAnswers, contactBlock);
                subject = td[0]; body = td[1];
                diag(appCtx, "template draft used");
            }
            cp(appCtx).edit().putString("email_subject", subject)
                    .putString("email_body", body).apply();
            saveState(appCtx, "await_send_confirm", style);
            JarvisService.logLine(appCtx, "BLACK MASK",
                    "To: " + address + "\nSubject: " + subject
                            + "\n\n" + body);
            ArrayList<String> chunks = new ArrayList<>();
            chunks.add(loc(style,
                    "In short: email to " + company + " (" + address + ") about your problem, subject: " + subject + ".",
                    "সহজ করে বলি: " + company + "-কে (" + address + ") তোমার সমস্যা নিয়ে ইমেইল লিখলাম, বিষয়: " + subject + "।",
                    "आसान शब्दों में: " + company + " को (" + address + ") तुम्हारी समस्या पर ईमेल लिखा, विषय: " + subject + "।",
                    "Sohaj kore boli: " + company + " ke (" + address + ") tomar somossa niye email likhlam, subject: " + subject + ".",
                    "Aasan shabdon mein: " + company + " ko (" + address + ") tumhari samasya par email likha, subject: " + subject + "."));
            chunks.add(loc(style,
                    "Email is ready for " + company + ". Subject: " + subject
                            + ". Say \"write it stronger\" or \"write it softer\" to rewrite. Say send and I will open Gmail with it ready - you tap Send yourself, I never send it.",
                    company + "-এর জন্য ইমেইল তৈরি। বিষয়: " + subject
                            + "। আরও কড়া করে লিখতে বলো \"কড়া করে লেখো\", নরম করে লিখতে বলো \"নরম করে লেখো\"। \"পাঠাও\" বললে Gmail খুলবো ইমেইল লেখা অবস্থায় — Send তুমি নিজে হাতে টিপবে, আমি নিজে থেকে পাঠাই না।",
                    company + " के लिए ईमेल तैयार है। विषय: " + subject
                            + "। \"भेजो\" बोलो तो Gmail खोलूँगा ईमेल लिखा हुआ — Send तुम खुद दबाओगे, मैं खुद नहीं भेजता।",
                    company + " er jonno email toiri. Subject: " + subject
                            + ". \"Pathao\" bolle Gmail khulbo email lekha obosthay — Send tumi nije hate tipbe, ami nije theke pathai na.",
                    company + " ke liye email taiyaar hai. Subject: " + subject
                            + ". \"Bhejo\" bolo to Gmail kholunga email likha hua — Send tum khud dabaoge, main khud nahi bhejta."));
            JarvisService.speakQueued(appCtx, chunks);
        }).start();
    }

    /** Final step after his confirmation (v4.9.74): open Gmail
     *  compose prefilled - HE taps Send by hand. The app never
     *  sends email itself, so a wrong email can never go out. */
    private static void sendEmail(Context ctx, int style, CommandEngine.Reply reply) {
        SharedPreferences p = cp(ctx);
        final String company = p.getString("email_company", "");
        final String address = p.getString("email_address", "");
        final String subject = p.getString("email_subject", "");
        final String body = p.getString("email_body", "");
        clearState(ctx);
        if (address.isEmpty() || subject.isEmpty()) {
            reply.say(loc(style, "The email details were lost. Please ask again.",
                    "ইমেইলের তথ্য হারিয়ে গেছে। আবার বলো।",
                    "ईमेल की जानकारी खो गई। फिर बोलो।",
                    "Email er tottho hariye geche. Abar bolo.",
                    "Email ki jankari kho gayi. Phir bolo."));
            return;
        }
        JarvisService.logLine(ctx, "BLACK MASK",
                "Email ready for " + company + " — " + subject);
        if (!openCompose(ctx, address, subject, body)) {
            diag(ctx, "no mail app could open");
            saveState(ctx, "await_send_confirm", style);
            cp(ctx).edit().putString("email_company", company)
                    .putString("email_address", address)
                    .putString("email_subject", subject)
                    .putString("email_body", body).apply();
            reply.say(loc(style,
                    "I could not open Gmail or any mail app on this phone. The email is written in Chat - copy it into Gmail yourself. Subject: " + subject,
                    "এই ফোনে Gmail বা কোনো মেইল অ্যাপ খুলতে পারলাম না। ইমেইলটা চ্যাটে লেখা আছে — নিজে কপি করে Gmail-এ বসাও। বিষয়: " + subject,
                    "इस फोन में Gmail या कोई मेल ऐप नहीं खोल पाया। ईमेल चैट में लिखा है — खुद कॉपी करके Gmail में डालो। विषय: " + subject,
                    "Ei phone e Gmail ba kono mail app khulte parlam na. Email ta chat e lekha ache — nije copy kore Gmail e bosao. Subject: " + subject,
                    "Is phone mein Gmail ya koi mail app nahi khol paya. Email chat mein likha hai — khud copy karke Gmail mein dalo. Subject: " + subject));
            return;
        }
        diag(ctx, "compose opened for " + company);
        // Remember per-company subject history (v4.9.77) so
        // "আগের ইমেইলটার মতো আরেকটা" can reuse the pattern.
        try {
            String hist = cp(ctx).getString("email_history", "");
            String entry = company + "|" + subject + "|"
                    + new java.text.SimpleDateFormat("yyyy-MM-dd",
                            Locale.ENGLISH).format(new java.util.Date());
            hist = (hist.isEmpty() ? entry : hist + "\n" + entry);
            String[] hl = hist.split("\n");
            if (hl.length > 20) {
                StringBuilder hb = new StringBuilder();
                for (int i = hl.length - 20; i < hl.length; i++) {
                    if (hb.length() > 0) hb.append("\n");
                    hb.append(hl[i]);
                }
                hist = hb.toString();
            }
            cp(ctx).edit().putString("email_history", hist).apply();
            rememberAddress(ctx, company, address);
        } catch (Exception ignored) {}
        reply.say(loc(style,
                "Gmail is open with the email to " + company + " ready. Check it and tap Send yourself - I never send it.",
                "Gmail খুললাম, " + company + "-এর ইমেইল সব লেখা আছে। দেখে নিজে হাতে Send টিপো — আমি নিজে থেকে পাঠাই না।",
                "Gmail खोल दिया, " + company + " का ईमेल सब लिखा है। देखकर खुद Send दबाओ — मैं खुद नहीं भेजता।",
                "Gmail khullam, " + company + " er email sob lekha ache. Dekhe nije hate Send tipo — ami nije theke pathai na.",
                "Gmail khol diya, " + company + " ka email sab likha hai. Dekhkar khud Send dabao — main khud nahi bhejta."));
    }

    private static boolean openCompose(Context ctx, String address,
                                       String subject, String body) {
        // v4.9.79: ACTION_SENDTO + mailto URI + extras is
        // unreliable - Gmail may drop EXTRA_SUBJECT/TEXT when a
        // mailto data URI is present (Arif's screenshot: empty
        // subject). ACTION_SEND message/rfc822 with extras
        // prefills reliably; mailto fallback carries subject/body
        // inside the URI query itself.
        for (String pkg : new String[]{"com.google.android.gm", null}) {
            try {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("message/rfc822");
                if (pkg != null) i.setPackage(pkg);
                i.putExtra(Intent.EXTRA_EMAIL, new String[]{address});
                i.putExtra(Intent.EXTRA_SUBJECT, subject);
                i.putExtra(Intent.EXTRA_TEXT, body);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return true;
            } catch (Exception ignored) {}
        }
        try {
            String uri = "mailto:" + Uri.encode(address)
                    + "?subject=" + Uri.encode(subject)
                    + "&body=" + Uri.encode(body);
            Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse(uri));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Pollinations often answers in prose/markdown instead of JSON
     * (v4.9.75): pull the email address out of the text and take
     * company/problem from his own words. */
    private static JSONObject fallbackExtract(String raw, String utterance) {
        if (raw == null || raw.trim().isEmpty()) return null;
        Matcher m = EMAIL_RE.matcher(raw);
        String email = m.find() ? m.group() : "UNKNOWN";
        String company = "";
        Matcher cm = Pattern.compile("([A-Za-z][A-Za-z0-9& ]{1,30}?)\\s*(কোম্পানি|company|कंपनी)")
                .matcher(utterance);
        if (cm.find()) company = cm.group(1).trim();
        if (company.isEmpty()) {
            String[] known = {"Jio", "Airtel", "Vi", "Vodafone", "BSNL", "Amazon",
                    "Flipkart", "Google", "YouTube", "WhatsApp", "Facebook",
                    "Instagram", "Paytm", "PhonePe", "SBI", "HDFC", "ICICI"};
            String low = utterance.toLowerCase(Locale.ENGLISH);
            for (String k : known) {
                if (low.contains(k.toLowerCase(Locale.ENGLISH))) { company = k; break; }
            }
        }
        try {
            JSONObject j = new JSONObject();
            j.put("company", company.isEmpty() ? "MISSING" : company);
            j.put("problem", utterance);
            j.put("email", email);
            return j;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject parseJson(String raw) {
        if (raw == null) return null;
        int a = raw.indexOf('{'), b = raw.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        try {
            return new JSONObject(raw.substring(a, b + 1));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Multi-turn answers: company+problem details, address yes/no,
     * known address, send yes/no. Returns true if consumed.
     */
    public static boolean handlePending(Context ctx, String text,
                                        CommandEngine.Reply reply) {
        SharedPreferences p = cp(ctx);
        String state = p.getString("email_state", "");
        if (state.isEmpty()) return false;
        if (System.currentTimeMillis() - p.getLong("email_time", 0) > 120000) {
            clearState(ctx);
            return false;
        }
        int style = p.getInt("email_style", 1);
        // Unrelated command wins (v4.9.78): cancel silently, let
        // the command run, never re-ask the email question. In
        // await_details a problem statement may contain question
        // words, so only strong other-command words cancel there;
        // in confirm/choice states anything that is not a plausible
        // answer cancels instead of re-asking.
        if (looksUnrelated(text) && !isEmailAsk(text,
                text.toLowerCase(Locale.ENGLISH))) {
            clearState(ctx);
            return false;
        }
        // A fresh email request while an old one is pending starts
        // over instead of being eaten as a yes/no answer - BUT a
        // confirmation ("এই ইমেইলে পাঠাও") is never a fresh
        // request (v4.9.77: it restarted the search, Arif's
        // report). Fresh only when a new company/problem is named.
        boolean confirmPhrase = isYes(text) && !isNo(text);
        boolean freshAsk = isEmailAsk(text, text.toLowerCase(Locale.ENGLISH))
                && !confirmPhrase
                && (text.contains("কোম্পানি") || text.contains("कंपनी")
                    || text.toLowerCase(Locale.ENGLISH).contains("company")
                    || (!canonicalCompany(text).isEmpty()
                        && !canonicalCompany(text).equalsIgnoreCase(
                                p.getString("email_company", "")))
                    || text.trim().length() > 30);
        if (freshAsk && !"await_details".equals(state)) {
            clearState(ctx);
            start(ctx, text, style, reply);
            return true;
        }
        switch (state) {
            case "await_details": {
                if (isNo(text)) {
                    clearState(ctx);
                    reply.say(loc(style, "Okay, cancelled.", "ঠিক আছে, বাদ দিলাম।",
                            "ठीक है, छोड़ दिया।", "Thik ache, baad dilam.",
                            "Thik hai, chhod diya."));
                    return true;
                }
                clearState(ctx);
                findEmail(ctx, text, style, reply);
                return true;
            }
            case "await_known_address": {
                Matcher m = EMAIL_RE.matcher(text);
                if (m.find()) {
                    cp(ctx).edit().putString("email_address", m.group()).apply();
                    rememberAddress(ctx, p.getString("email_company", ""),
                            m.group());
                    maybeAskDetail(ctx, style, reply);
                    return true;
                }
                if (isNo(text) || text.contains("জানি না") || text.contains("জানিনা")) {
                    String company = p.getString("email_company", "");
                    clearState(ctx);
                    reply.say(loc(style,
                            "Okay. Check the contact page on " + company
                                    + "'s website for the email, then tell me.",
                            "ঠিক আছে। " + company + "-এর ওয়েবসাইটের contact পেজে "
                                    + "ইমেইলটা দেখে আমাকে বলো।",
                            "ठीक है। " + company + " की वेबसाइट के contact पेज पर "
                                    + "ईमेल देखकर मुझे बताओ।",
                            "Thik ache. " + company + " er website er contact page e "
                                    + "email ta dekhe amake bolo.",
                            "Thik hai. " + company + " ki website ke contact page par "
                                    + "email dekhkar mujhe batao."));
                    return true;
                }
                clearState(ctx);
                return false;
            }
            case "await_address_choice": {
                String[] cands = p.getString("email_candidates", "")
                        .split("\\n");
                Matcher m = EMAIL_RE.matcher(text);
                String chosen = null;
                if (m.find()) {
                    chosen = m.group();
                } else if (isYes(text) && !isNo(text) && cands.length > 0
                        && !cands[0].trim().isEmpty()) {
                    // "এইটাই / এই ইমেইলে পাঠাও" = the first one.
                    chosen = cands[0].trim();
                } else {
                    String low = text.toLowerCase(Locale.ENGLISH);
                    int idx = -1;
                    if (low.contains("1") || text.contains("১")
                            || text.contains("প্রথম") || low.contains("first")
                            || low.contains("ek number") || low.contains("pehla")) idx = 0;
                    else if (low.contains("2") || text.contains("২")
                            || text.contains("দ্বিতীয়") || text.contains("দুই")
                            || low.contains("second") || low.contains("dusra")) idx = 1;
                    else if (low.contains("3") || text.contains("৩")
                            || text.contains("তৃতীয়") || text.contains("তিন")
                            || low.contains("third") || low.contains("teesra")) idx = 2;
                    if (idx >= 0 && idx < cands.length
                            && !cands[idx].trim().isEmpty()) {
                        chosen = cands[idx].trim();
                    }
                }
                if (chosen != null) {
                    cp(ctx).edit().putString("email_address", chosen).apply();
                    rememberAddress(ctx, p.getString("email_company", ""),
                            chosen);
                    maybeAskDetail(ctx, style, reply);
                    return true;
                }
                if (isNo(text)) {
                    clearState(ctx);
                    reply.say(loc(style, "Okay, cancelled.", "ঠিক আছে, বাদ দিলাম।",
                            "ठीक है, छोड़ दिया।", "Thik ache, baad dilam.",
                            "Thik hai, chhod diya."));
                    return true;
                }
                clearState(ctx);
                return false;
            }
            case "await_detail": {
                String key = p.getString("email_detail_current", "");
                String lowD = text.toLowerCase(Locale.ENGLISH);
                boolean skip = text.contains("জানি না") || text.contains("জানিনা")
                        || text.contains("বাদ দাও") || text.contains("বাদ")
                        || text.contains("নেই") || lowD.contains("skip")
                        || lowD.contains("don't know") || text.contains("नहीं पता")
                        || text.contains("छोड़ दो") || isNo(text);
                boolean writeNow = text.contains("এখনই লেখো")
                        || lowD.contains("write it now") || text.contains("এখনই লিখে");
                if (writeNow) {
                    cp(ctx).edit().putString("email_detail_queue", "").apply();
                    draftEmail(ctx, style);
                    return true;
                }
                // Never accept PIN/password/OTP for email.
                boolean secret = text.contains("পাসওয়ার্ড") || text.contains("পিন")
                        || lowD.contains("password") || lowD.contains("otp")
                        || lowD.matches(".*\\bpin\\b.*");
                if (secret) {
                    cp(ctx).edit().putString("email_detail_prefix",
                            loc(style,
                                "Careful - never give PIN, password or OTP to anyone, I will not write it in the email. ",
                                "সাবধান — পিন, পাসওয়ার্ড বা OTP কাউকে দেবে না, আমি ইমেইলে লিখবো না। ",
                                "सावधान — पिन, पासवर्ड या OTP किसी को मत देना, मैं ईमेल में नहीं लिखूँगा। ",
                                "Sabdhan — pin, password ba OTP kauke debe na, ami email e likhbo na. ",
                                "Savdhan — pin, password ya OTP kisi ko mat dena, main email mein nahi likhunga. "))
                            .apply();
                    maybeAskDetail(ctx, style, reply);
                    return true;
                }
                if (!skip && !key.isEmpty()) {
                    String label;
                    switch (key) {
                        case "mobile": label = "My mobile number"; break;
                        case "since": label = "Problem since"; break;
                        case "account_last4": label = "Account last 4 digits"; break;
                        case "order_id": label = "Order id"; break;
                        case "amount": label = "Amount"; break;
                        case "name": label = "My name"; break;
                        case "own_email": label = "My email"; break;
                        default: label = key;
                    }
                    String ans = p.getString("email_detail_answers", "");
                    ans = (ans.isEmpty() ? "" : ans + "\n") + label + ": " + text.trim();
                    SharedPreferences.Editor ed = cp(ctx).edit()
                            .putString("email_detail_answers", ans);
                    // Remember his own details for next time.
                    boolean remembered = false;
                    if (key.equals("name")) {
                        ed.putString("email_own_name", text.trim());
                        remembered = true;
                    } else if (key.equals("mobile")) {
                        ed.putString("email_own_mobile", text.trim());
                        remembered = true;
                    } else if (key.equals("own_email")) {
                        Matcher em = EMAIL_RE.matcher(text);
                        if (em.find()) ed.putString("email_own_email", em.group());
                        remembered = true;
                    }
                    if (remembered) {
                        ed.putString("email_detail_prefix", loc(style,
                                "Noted and remembered - next time I will not ask again. ",
                                "নিলাম, মনে রেখে দিলাম — পরের বার আর জিজ্ঞেস করবো না। ",
                                "नोट किया, याद रख लिया — अगली बार फिर नहीं पूछूँगा। ",
                                "Nilam, mone rekhe dilam — porer bar ar jiggesh korbo na. ",
                                "Note kiya, yaad rakh liya — agli baar phir nahi puchhunga. "));
                    }
                    ed.apply();
                }
                maybeAskDetail(ctx, style, reply);
                return true;
            }
            case "await_address_confirm": {
                if (isNo(text)) {
                    clearState(ctx);
                    reply.say(loc(style,
                            "Okay, I will not send there. Tell me the right email "
                                    + "if you know it.",
                            "ঠিক আছে, ওখানে পাঠাবো না। সঠিক ইমেইল জানলে বলো।",
                            "ठीक है, वहाँ नहीं भेजूँगा। सही ईमेल जानते हो तो बताओ।",
                            "Thik ache, okhane pathabo na. Sothik email janle bolo.",
                            "Thik hai, wahan nahi bhejunga. Sahi email jante ho to batao."));
                    return true;
                }
                if (isYes(text)) {
                    rememberAddress(ctx, p.getString("email_company", ""),
                            p.getString("email_address", ""));
                    maybeAskDetail(ctx, style, reply);
                    return true;
                }
                // Maybe he corrected the address himself.
                Matcher m = EMAIL_RE.matcher(text);
                if (m.find()) {
                    // Dictated address: use exactly, confirm spelling.
                    cp(ctx).edit().putString("email_address", m.group()).apply();
                    saveState(ctx, "await_address_confirm", style);
                    reply.say(loc(style,
                            "Address noted: " + m.group() + " - spelled: "
                                    + spelledAddress(m.group())
                                    + ". Write to this address? Say yes or no.",
                            "ঠিকানাটা নিলাম: " + m.group() + " — বানান: "
                                    + spelledAddress(m.group())
                                    + "। এই ঠিকানায় লিখবো? হ্যাঁ বা না বলো।",
                            "पता नोट किया: " + m.group() + " - स्पेलिंग: "
                                    + spelledAddress(m.group())
                                    + "। इस पते पर लिखूँ? हाँ या नहीं बोलो।",
                            "Thikanata nilam: " + m.group() + " — banan: "
                                    + spelledAddress(m.group())
                                    + ". Ei thikanay likhbo? Hyan ba na bolo.",
                            "Pata note kiya: " + m.group() + " - spelling: "
                                    + spelledAddress(m.group())
                                    + ". Is pate par likhun? Haan ya nahi bolo."));
                    return true;
                }
                clearState(ctx);
                return false;
            }
            case "await_send_confirm": {
                String lowT = text.toLowerCase(Locale.ENGLISH);
                if (text.contains("কড়া") || text.contains("শক্ত করে")
                        || lowT.contains("stronger") || lowT.contains("strict")) {
                    cp(ctx).edit().putString("email_tone", "strong").apply();
                    draftEmail(ctx, style);
                    return true;
                }
                if (text.contains("নরম") || lowT.contains("softer")
                        || lowT.contains("polite")) {
                    cp(ctx).edit().putString("email_tone", "soft").apply();
                    draftEmail(ctx, style);
                    return true;
                }
                if (isYes(text) && !isNo(text)) {
                    sendEmail(ctx, style, reply);
                    return true;
                }
                if (isNo(text)) {
                    clearState(ctx);
                    reply.say(loc(style, "Okay, email cancelled.",
                            "ঠিক আছে, ইমেইল বাদ দিলাম।",
                            "ठीक है, ईमेल छोड़ दिया।",
                            "Thik ache, email baad dilam.",
                            "Thik hai, email chhod diya."));
                    return true;
                }
                clearState(ctx);
                return false;
            }
            default:
                return false;
        }
    }
}
