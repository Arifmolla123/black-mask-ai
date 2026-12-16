package com.blackmask.jarvis;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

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
 *    are spoken; he says "পাঠাও" to send.
 * 4. Sending: Gmail compose intent prefilled (he taps Send once,
 *    no password stored) by default. If he saved a Gmail address
 *    + app password in Settings, direct SMTP-over-TLS is tried
 *    first and compose is the fallback. Credentials are never
 *    logged; chat log keeps only company + subject.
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
        boolean mailWord = text.contains("ইমেইল") || text.contains("ই-মেইল")
                || text.contains("ईमेल") || l.contains("email")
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
                || l.equals("na") || text.trim().equals("नहीं")
                || CommandEngine.isStopWord(text);
    }

    private static void clearState(Context ctx) {
        cp(ctx).edit().remove("email_state").remove("email_company")
                .remove("email_problem").remove("email_address")
                .remove("email_subject").remove("email_body")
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
        if (!CommandEngine.isOnline(ctx)) {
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
        findEmail(ctx, text, style, reply);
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
            JSONObject j = parseJson(raw);
            if (j == null) {
                deliver(appCtx, loc(style,
                        "I could not reach the AI, so I could not find the email. Try again.",
                        "AI-এর সাথে যোগাযোগ হলো না, তাই ইমেইল খুঁজতে পারলাম না। আবার চেষ্টা করো।",
                        "AI से संपर्क नहीं हुआ, इसलिए ईमेल नहीं खोज पाया। फिर कोशिश करो।",
                        "AI er sathe jogajog holo na, tai email khujte parlam na. Abar chesta koro.",
                        "AI se sampark nahi hua, isliye email nahi khooj paya. Phir koshish karo."));
                return;
            }
            String company = j.optString("company", "").trim();
            String problem = j.optString("problem", "").trim();
            String email = j.optString("email", "").trim();
            if (company.isEmpty() || company.equalsIgnoreCase("MISSING")
                    || problem.isEmpty() || problem.equalsIgnoreCase("MISSING")) {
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
            cp(appCtx).edit().putString("email_company", company)
                    .putString("email_problem", problem).apply();
            Matcher m = EMAIL_RE.matcher(email);
            if (email.equalsIgnoreCase("UNKNOWN") || !m.find()) {
                saveState(appCtx, "await_known_address", style);
                deliver(appCtx, loc(style,
                        "I could not find " + company + "'s official email for sure, "
                                + "so I will not guess. If you know the email address, say it. "
                                + "Otherwise check the contact page on the company website.",
                        company + "-এর অফিসিয়াল ইমেইল নিশ্চিতভাবে পেলাম না, তাই অনুমান করে "
                                + "পাঠাবো না। তুমি ইমেইল ঠিকানাটা জানলে বলো। না হলে কোম্পানির "
                                + "ওয়েবসাইটের contact পেজে দেখো।",
                        company + " का आधिकारिक ईमेल पक्का नहीं मिला, इसलिए अंदाज़ा लगाकर "
                                + "नहीं भेजूँगा। अगर तुम ईमेल पता जानते हो तो बताओ। नहीं तो कंपनी की "
                                + "वेबसाइट के contact पेज पर देखो।",
                        company + " er official email nishchit bhabe pelam na, tai onuman kore "
                                + "pathabo na. Tumi email thikanata janle bolo. Na hole companyr "
                                + "website er contact page e dekho.",
                        company + " ka official email pakka nahi mila, isliye andaza lagakar "
                                + "nahi bhejunga. Agar tum email pata jante ho to batao. Nahi to company ki "
                                + "website ke contact page par dekho."));
                return;
            }
            String address = m.group();
            cp(appCtx).edit().putString("email_address", address).apply();
            saveState(appCtx, "await_address_confirm", style);
            deliver(appCtx, loc(style,
                    "Found " + company + "'s email: " + address + ". Shall I send here? Say yes or no.",
                    company + "-এর ইমেইল পেয়েছি: " + address + " — এখানে পাঠাবো? হ্যাঁ বা না বলো।",
                    company + " का ईमेल मिला: " + address + " — यहाँ भेजूँ? हाँ या नहीं बोलो।",
                    company + " er email peyechi: " + address + " — ekhane pathabo? Hyan ba na bolo.",
                    company + " ka email mila: " + address + " — yahan bhejyun? Haan ya nahi bolo."));
        }).start();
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
                    "Email is ready for " + company + ". Subject: " + subject
                            + ". Say send, and I will send it.",
                    company + "-এর জন্য ইমেইল তৈরি। বিষয়: " + subject
                            + "। \"পাঠাও\" বললেই পাঠিয়ে দেবো।",
                    company + " के लिए ईमेल तैयार है। विषय: " + subject
                            + "। \"भेजो\" बोलते ही भेज दूँगा।",
                    company + " er jonno email toiri. Subject: " + subject
                            + ". \"Pathao\" bollei pathiye debo.",
                    company + " ke liye email taiyaar hai. Subject: " + subject
                            + ". \"Bhejo\" bolte hi bhej dunga."));
            JarvisService.speakQueued(appCtx, chunks);
        }).start();
    }

    /** Final send after his confirmation. */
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
        SharedPreferences jarvis = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
        final String gmail = jarvis.getString("gmail_address", "").trim();
        final String appPass = jarvis.getString("gmail_app_password", "").trim();
        final Context appCtx = ctx.getApplicationContext();
        if (!gmail.isEmpty() && !appPass.isEmpty()) {
            reply.say(loc(style, "Sending the email to " + company + "...",
                    company + "-কে ইমেইল পাঠাচ্ছি...",
                    company + " को ईमेल भेज रहा हूँ...",
                    company + " ke email pathachhi...",
                    company + " ko email bhej raha hoon."));
            new Thread(() -> {
                boolean ok = smtpSend(gmail, appPass, address, subject, body);
                if (ok) {
                    JarvisService.logLine(appCtx, "BLACK MASK",
                            "Email sent to " + company + " — " + subject);
                    deliver(appCtx, loc(style,
                            "Email sent to " + company + " at " + address + ".",
                            company + "-কে ইমেইল পাঠানো হয়ে গেছে: " + address,
                            company + " को ईमेल भेज दिया गया: " + address,
                            company + " ke email pathano hoye geche: " + address,
                            company + " ko email bhej diya gaya: " + address));
                } else {
                    deliver(appCtx, loc(style,
                            "Direct sending failed, so I am opening Gmail with the email "
                                    + "ready. Just tap Send.",
                            "সরাসরি পাঠানো গেল না, তাই Gmail খুলে দিচ্ছি ইমেইল লেখা অবস্থায়। "
                                    + "শুধু Send টিপো।",
                            "सीधे भेजना नहीं हुआ, इसलिए Gmail खोल रहा हूँ ईमेल लिखा हुआ। "
                                    + "बस Send दबाओ।",
                            "Sorasori pathano gelo na, tai Gmail khule dichhi email lekha obosthay. "
                                    + "Shudhu Send tipo.",
                            "Seedha bhejna nahi hua, isliye Gmail khol raha hoon email likha hua. "
                                    + "Bas Send dabao."));
                    openCompose(appCtx, address, subject, body);
                }
            }).start();
            return;
        }
        // Default route: Gmail compose, everything prefilled.
        JarvisService.logLine(ctx, "BLACK MASK",
                "Email ready for " + company + " — " + subject);
        openCompose(ctx, address, subject, body);
        reply.say(loc(style,
                "Gmail is open with the email to " + company + " ready. Just tap Send.",
                "Gmail খুললাম, " + company + "-এর ইমেইল সব লেখা আছে। শুধু Send টিপো।",
                "Gmail खोल दिया, " + company + " का ईमेल सब लिखा है। बस Send दबाओ।",
                "Gmail khullam, " + company + " er email sob lekha ache. Shudhu Send tipo.",
                "Gmail khol diya, " + company + " ka email sab likha hai. Bas Send dabao."));
    }

    private static void openCompose(Context ctx, String address,
                                    String subject, String body) {
        try {
            Intent i = new Intent(Intent.ACTION_SENDTO,
                    Uri.parse("mailto:" + Uri.encode(address)));
            i.putExtra(Intent.EXTRA_SUBJECT, subject);
            i.putExtra(Intent.EXTRA_TEXT, body);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("message/rfc822");
                i.putExtra(Intent.EXTRA_EMAIL, new String[]{address});
                i.putExtra(Intent.EXTRA_SUBJECT, subject);
                i.putExtra(Intent.EXTRA_TEXT, body);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(Intent.createChooser(i, "Send email")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {}
        }
    }

    /**
     * Minimal SMTP-over-TLS to smtp.gmail.com:465 with an app
     * password. Plain sockets, zero dependencies. Credentials are
     * used only for AUTH and never logged.
     */
    private static boolean smtpSend(String from, String appPass, String to,
                                    String subject, String body) {
        SSLSocket socket = null;
        try {
            socket = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
            socket.connect(new InetSocketAddress("smtp.gmail.com", 465), 20000);
            socket.setSoTimeout(20000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), "UTF-8"));
            OutputStream out = socket.getOutputStream();
            if (!expect(in, 220)) return false;
            if (!cmd(in, out, "EHLO blackmask", 250)) return false;
            if (!cmd(in, out, "AUTH LOGIN", 334)) return false;
            if (!cmd(in, out, Base64.encodeToString(
                    from.getBytes("UTF-8"), Base64.NO_WRAP), 334)) return false;
            if (!cmd(in, out, Base64.encodeToString(
                    appPass.getBytes("UTF-8"), Base64.NO_WRAP), 235)) return false;
            if (!cmd(in, out, "MAIL FROM:<" + from + ">", 250)) return false;
            if (!cmd(in, out, "RCPT TO:<" + to + ">", 250)) return false;
            if (!cmd(in, out, "DATA", 354)) return false;
            String b64Body = Base64.encodeToString(body.getBytes("UTF-8"), Base64.DEFAULT);
            String msg = "From: Arif <" + from + ">\r\n"
                    + "To: <" + to + ">\r\n"
                    + "Subject: " + subject.replaceAll("[\\r\\n]+", " ") + "\r\n"
                    + "MIME-Version: 1.0\r\n"
                    + "Content-Type: text/plain; charset=UTF-8\r\n"
                    + "Content-Transfer-Encoding: base64\r\n\r\n"
                    + b64Body + "\r\n.\r\n";
            out.write(msg.getBytes("UTF-8"));
            out.flush();
            if (!expect(in, 250)) return false;
            cmd(in, out, "QUIT", 221);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static boolean cmd(BufferedReader in, OutputStream out,
                               String line, int code) throws Exception {
        out.write((line + "\r\n").getBytes("UTF-8"));
        out.flush();
        return expect(in, code);
    }

    /** Read a (possibly multi-line) SMTP reply, check its code. */
    private static boolean expect(BufferedReader in, int code) throws Exception {
        String line;
        while ((line = in.readLine()) != null) {
            if (line.length() >= 4 && Character.isDigit(line.charAt(0))
                    && line.charAt(3) == ' ') {
                return line.startsWith(String.valueOf(code));
            }
            if (line.length() == 3 && Character.isDigit(line.charAt(0))) {
                return line.startsWith(String.valueOf(code));
            }
        }
        return false;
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
                    draftEmail(ctx, style);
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
            case "await_address_confirm": {
                if (isYes(text)) {
                    draftEmail(ctx, style);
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
