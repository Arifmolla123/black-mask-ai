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

    /** "ইমেইল পাঠাও / কোম্পানিকে ইমেইল করো / email bhejo /
     * email company ..." (Live/intent canonical). */
    public static boolean isEmailAsk(String text, String low) {
        if (text == null) return false;
        String l = low == null ? text.toLowerCase(Locale.ENGLISH) : low;
        if (l.startsWith("email company")) return true;
        // v4.9.75: Arif says "জিমেইল" (Gmail) - that spelling never
        // matched "ইমেইল", so the whole feature silently did nothing.
        boolean mailWord = text.contains("ইমেইল") || text.contains("ই-মেইল")
                || text.contains("ইমেল") || text.contains("জিমেইল")
                || text.contains("মেইল") || text.contains("ईमेल")
                || text.contains("जीमेल") || text.contains("मेल")
                || l.contains("email") || l.contains("gmail")
                || l.contains("e-mail") || l.contains("mail bhejo")
                || l.contains("mail pathao");
        if (!mailWord) return false;
        return text.contains("পাঠাও") || text.contains("পাঠা") || text.contains("করো")
                || text.contains("ভেজো") || text.contains("भेजो") || text.contains("करो")
                || l.contains("send") || l.contains("bhejo") || l.contains("pathao")
                || l.contains("karo") || l.contains("কোম্পানি")
                || text.contains("কোম্পানি") || l.contains("company");
    }

    private static boolean isYes(String text) {
        String l = text.toLowerCase(Locale.ENGLISH).trim();
        return l.equals("হ্যাঁ") || l.equals("হ্যা") || l.equals("পাঠাও")
                || l.equals("পাঠা") || l.equals("ঠিক আছে") || l.equals("yes")
                || l.equals("ok") || l.equals("okay") || l.equals("send")
                || l.equals("haan") || l.equals("ha") || l.equals("bhejo")
                || l.equals("pathao") || text.trim().equals("हाँ")
                || text.trim().equals("भेजो") || l.startsWith("হ্যাঁ ")
                || l.startsWith("yes ") || l.contains("পাঠিয়ে দাও")
                || l.contains("pathiye dao");
    }

    private static boolean isNo(String text) {
        String l = text.toLowerCase(Locale.ENGLISH).trim();
        return l.equals("না") || l.equals("no") || l.equals("বাদ দাও")
                || l.equals("বাদ") || l.equals("cancel") || l.equals("nahi")
                || l.equals("na") || l.equals("থাক") || l.equals("thak")
                || text.trim().equals("नहीं")
                || CommandEngine.isStopWord(text);
    }

    private static void clearState(Context ctx) {
        cp(ctx).edit().remove("email_state").remove("email_company")
                .remove("email_problem").remove("email_address")
                .remove("email_subject").remove("email_body")
                .remove("email_detail_asked").remove("email_candidates")
                .remove("email_time").apply();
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
        String low = text.toLowerCase(Locale.ENGLISH);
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

    /** Thin problem details: one smart follow-up before drafting. */
    private static void maybeAskDetail(Context ctx, int style,
                                       CommandEngine.Reply reply) {
        String problem = cp(ctx).getString("email_problem", "");
        boolean thin = problem.length() < 45
                && !problem.matches(".*\\d{4,}.*");
        if (thin && !cp(ctx).getBoolean("email_detail_asked", false)) {
            cp(ctx).edit().putBoolean("email_detail_asked", true).apply();
            saveState(ctx, "await_detail", style);
            reply.say(loc(style,
                    "One thing before I write: since when is this problem, and do you have an order/account number? Say it, or say write it now.",
                    "লেখার আগে একটা জিনিস: সমস্যাটা কবে থেকে, আর অর্ডার/অ্যাকাউন্ট নম্বর আছে? বলো, না হলে বলো এখনই লেখো।",
                    "लिखने से पहले एक बात: समस्या कब से है, और ऑर्डर/अकाउंट नंबर है? बताओ, नहीं तो बोलो अभी लिखो।",
                    "Lekhar age ekta jinish: somossata kobe theke, ar order/account number ache? Bolo, na hole bolo ekhoni lekho.",
                    "Likhne se pehle ek baat: samasya kab se hai, aur order/account number hai? Batao, nahi to bolo abhi likho."));
            return;
        }
        draftEmail(ctx, style);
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
        new Thread(() -> {
            String prompt = "The user (in India) wants to email a company about a problem. "
                    + "He said: \"" + utterance + "\" (Bengali, Hindi or English, maybe mixed, "
                    + "maybe speech-recognition errors). Extract the company name and the "
                    + "problem. Then give the company's OFFICIAL customer-support email "
                    + "address for India if it is a well-known, widely published official "
                    + "address you are confident about. NEVER invent or guess an email "
                    + "address. If you are not sure of an official address, use \"UNKNOWN\". "
                    + "If the company or the problem is missing from his words, use "
                    + "\"MISSING\" for that field. Reply with ONLY JSON: "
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
            String problem = j == null ? utterance
                    : j.optString("problem", "").trim();
            String email = j == null ? "UNKNOWN"
                    : j.optString("email", "").trim();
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
        deliver(ctx, loc(style,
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
            String prompt = "Write a professional customer-support email in English. "
                    + "Company: " + company + ". The customer's problem, in his own words: \""
                    + problem + "\". Understand the problem fully and explain it clearly and "
                    + "politely, ask for help and a resolution, and sign off with the name "
                    + "Arif. Do not invent account numbers, order ids or dates he did not give. "
                    + "Reply with ONLY JSON: {\"subject\":\"...\",\"body\":\"...\"} "
                    + "where body uses \\n for line breaks.";
            String raw = CommandEngine.aiChatReply(appCtx, prompt);
            JSONObject j = parseJson(raw);
            String subject = j == null ? "" : j.optString("subject", "").trim();
            String body = j == null ? "" : j.optString("body", "").trim();
            if (subject.isEmpty() || body.isEmpty()) {
                // Plain fallback draft from his own words.
                subject = "Help needed: " + problem;
                if (subject.length() > 80) subject = subject.substring(0, 80);
                body = "Dear " + company + " Support Team,\n\n"
                        + "I am facing this problem: " + problem + "\n\n"
                        + "Please help me resolve this at the earliest.\n\n"
                        + "Thank you,\nArif";
            }
            cp(appCtx).edit().putString("email_subject", subject)
                    .putString("email_body", body).apply();
            saveState(appCtx, "await_send_confirm", style);
            JarvisService.logLine(appCtx, "BLACK MASK",
                    loc(style, "Email to " + company + " (" + address + ")\nSubject: " + subject
                                    + "\n" + body,
                            company + "-কে ইমেইল (" + address + ")\nবিষয়: " + subject
                                    + "\n" + body,
                            company + " को ईमेल (" + address + ")\nविषय: " + subject
                                    + "\n" + body,
                            company + " ke email (" + address + ")\nSubject: " + subject
                                    + "\n" + body,
                            company + " ko email (" + address + ")\nSubject: " + subject
                                    + "\n" + body));
            ArrayList<String> chunks = new ArrayList<>();
            chunks.add(loc(style,
                    "In short: email to " + company + " (" + address + ") about your problem, subject: " + subject + ".",
                    "সহজ করে বলি: " + company + "-কে (" + address + ") তোমার সমস্যা নিয়ে ইমেইল লিখলাম, বিষয়: " + subject + "।",
                    "आसान शब्दों में: " + company + " को (" + address + ") तुम्हारी समस्या पर ईमेल लिखा, विषय: " + subject + "।",
                    "Sohaj kore boli: " + company + " ke (" + address + ") tomar somossa niye email likhlam, subject: " + subject + ".",
                    "Aasan shabdon mein: " + company + " ko (" + address + ") tumhari samasya par email likha, subject: " + subject + "."));
            chunks.add(loc(style,
                    "Email is ready for " + company + ". Subject: " + subject
                            + ". Say send and I will open Gmail with it ready - you tap Send yourself, I never send it.",
                    company + "-এর জন্য ইমেইল তৈরি। বিষয়: " + subject
                            + "। \"পাঠাও\" বললে Gmail খুলবো ইমেইল লেখা অবস্থায় — Send তুমি নিজে হাতে টিপবে, আমি নিজে থেকে পাঠাই না।",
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
        reply.say(loc(style,
                "Gmail is open with the email to " + company + " ready. Check it and tap Send yourself - I never send it.",
                "Gmail খুললাম, " + company + "-এর ইমেইল সব লেখা আছে। দেখে নিজে হাতে Send টিপো — আমি নিজে থেকে পাঠাই না।",
                "Gmail खोल दिया, " + company + " का ईमेल सब लिखा है। देखकर खुद Send दबाओ — मैं खुद नहीं भेजता।",
                "Gmail khullam, " + company + " er email sob lekha ache. Dekhe nije hate Send tipo — ami nije theke pathai na.",
                "Gmail khol diya, " + company + " ka email sab likha hai. Dekhkar khud Send dabao — main khud nahi bhejta."));
    }

    private static boolean openCompose(Context ctx, String address,
                                       String subject, String body) {
        // Gmail app first (he asked for Gmail), then any mailto app,
        // then a chooser. Returns false only if nothing opened -
        // the caller must not claim Gmail opened when it did not.
        for (String pkg : new String[]{"com.google.android.gm", null}) {
            try {
                Intent i = new Intent(Intent.ACTION_SENDTO,
                        Uri.parse("mailto:" + Uri.encode(address)));
                if (pkg != null) i.setPackage(pkg);
                i.putExtra(Intent.EXTRA_SUBJECT, subject);
                i.putExtra(Intent.EXTRA_TEXT, body);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return true;
            } catch (Exception ignored) {}
        }
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("message/rfc822");
            i.putExtra(Intent.EXTRA_EMAIL, new String[]{address});
            i.putExtra(Intent.EXTRA_SUBJECT, subject);
            i.putExtra(Intent.EXTRA_TEXT, body);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(Intent.createChooser(i, "Send email")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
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
        if (System.currentTimeMillis() - p.getLong("email_time", 0) > 600000) {
            clearState(ctx);
            return false;
        }
        int style = p.getInt("email_style", 1);
        // A fresh email request while an old one is pending starts
        // over instead of being eaten as a yes/no answer.
        if (isEmailAsk(text, text.toLowerCase(Locale.ENGLISH))
                && !"await_details".equals(state)) {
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
                reply.say(loc(style,
                        "Say the email address, or say you do not know it.",
                        "ইমেইল ঠিকানাটা বলো, না হলে বলো জানি না।",
                        "ईमेल पता बताओ, नहीं तो बोलो नहीं जानता।",
                        "Email thikanata bolo, na hole bolo jani na.",
                        "Email pata batao, nahi to bolo nahi janta."));
                return true;
            }
            case "await_address_choice": {
                String[] cands = p.getString("email_candidates", "")
                        .split("\\n");
                Matcher m = EMAIL_RE.matcher(text);
                String chosen = null;
                if (m.find()) {
                    chosen = m.group();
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
                reply.say(loc(style,
                        "Say the number of the email, like one or two.",
                        "ইমেইলের নম্বরটা বলো, যেমন এক বা দুই।",
                        "ईमेल का नंबर बताओ, जैसे एक या दो।",
                        "Email er number ta bolo, jemon ek ba dui.",
                        "Email ka number batao, jaise ek ya do."));
                return true;
            }
            case "await_detail": {
                if (!isNo(text) && !text.contains("এখনই লেখো")
                        && !text.toLowerCase(Locale.ENGLISH).contains("write it now")) {
                    String prob = p.getString("email_problem", "");
                    cp(ctx).edit().putString("email_problem",
                            prob + " " + text).apply();
                }
                draftEmail(ctx, style);
                return true;
            }
            case "await_address_confirm": {
                if (isYes(text)) {
                    rememberAddress(ctx, p.getString("email_company", ""),
                            p.getString("email_address", ""));
                    maybeAskDetail(ctx, style, reply);
                    return true;
                }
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
                // Maybe he corrected the address himself.
                Matcher m = EMAIL_RE.matcher(text);
                if (m.find()) {
                    cp(ctx).edit().putString("email_address", m.group()).apply();
                    draftEmail(ctx, style);
                    return true;
                }
                reply.say(loc(style, "Say yes to send there, or no.",
                        "ওখানে পাঠাতে হ্যাঁ বলো, না হলে না বলো।",
                        "वहाँ भेजने के लिए हाँ बोलो, नहीं तो नहीं।",
                        "Okhane pathate hyan bolo, na hole na bolo.",
                        "Wahan bhejne ke liye haan bolo, nahi to nahi."));
                return true;
            }
            case "await_send_confirm": {
                if (isYes(text)) {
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
                reply.say(loc(style, "Say send to send the email, or no to cancel.",
                        "ইমেইল পাঠাতে \"পাঠাও\" বলো, বাদ দিতে না বলো।",
                        "ईमेल भेजने के लिए \"भेजो\" बोलो, छोड़ने के लिए नहीं।",
                        "Email pathate \"pathao\" bolo, baad dite na bolo.",
                        "Email bhejne ke liye \"bhejo\" bolo, chhodne ke liye nahi."));
                return true;
            }
            default:
                return false;
        }
    }
}
