package com.blackmask.jarvis;

import java.text.Normalizer;
import java.util.Calendar;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reminder / alarm phrasing parser (v4.9.80). Pure Java, no Android
 * imports, so it can be harness-tested on a desktop JVM.
 *
 * Why this exists: Arif said "মনে করানো বা এলার্ম এটা কাজ করছে না আর
 * মেমোরিতে অ্যাড হচ্ছে না". Audit found the reminder branch only
 * understood English "remind me ...", so every Bengali phrasing
 * ("২ মিনিট পর মনে করিয়ে দিও", "কাল সকাল ১০টায় মনে করিয়ে দিও")
 * fell through to AI chat - nothing was scheduled, nothing saved.
 * The alarm branch needed the exact spelling অ্যালার্ম and a digit
 * hour, so "এলার্ম দাও" and "সকাল ছয়টায় অ্যালার্ম দাও" also failed.
 * This parser understands his actual phrasings in Bengali, Hindi,
 * Banglish, Hinglish and English, digits or spelled-out numbers.
 */
public class ReminderParser {

    public static class Result {
        public boolean attempt;      // reminder/alarm intent present
        public boolean alarm;        // wake alarm (siren), not reminder
        public boolean daily;        // every day
        public boolean listAsk;      // "আমার অ্যালার্ম কী আছে"
        public boolean cancelAsk;    // "অ্যালার্ম বাতিল করো"
        public long when = -1;       // epoch millis, -1 = no time found
        public String event = "";    // what to remind / alarm label
        public boolean rolled;       // past clock time -> tomorrow
        public boolean weekly;       // every week (প্রতি শুক্রবার)
        public int advanceMin;       // warn this many minutes early
        public long eventWhen = -1;  // event time (when = fire time)
        public boolean editAsk;      // "ওষুধেরটা ৯টায় করে দাও"
        public String target = "";   // which reminder (edit/cancel)
    }

    private static boolean has(String s, String... words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    /** Whole-word check (v4.9.85): "সকাল" CONTAINS "কাল", so the old
     *  substring day check turned every "সকাল ৬টায় অ্যালার্ম" into
     *  TOMORROW 6 am - Arif: "ভুল সময়ে অ্যালার্ম দিচ্ছে". Day words
     *  must stand alone. */
    private static boolean hasWord(String s, String... words) {
        String padded = " " + s + " ";
        for (String w : words) if (padded.contains(" " + w + " ")) return true;
        return false;
    }

    /** Period word + spoken hour -> 24h hour (v4.9.85). Bengali
     *  night hours: রাত ৯-১১ = 21-23, রাত ১২ = 0 (midnight, was
     *  noon!), রাত ১-৪ = 1-4 am (was 13-16!). সন্ধ্যা ৬-৮ = 18-20,
     *  বিকেল ৪-৬ = 16-18, দুপুর ১২-৩ = 12-15, সকাল/ভোর as spoken. */
    static int mapPeriodHour(String period, String suffix, int hour) {
        if (hour > 12) return hour; // already 24h ("21টায়")
        boolean night = has(period, "রাত", "rat", "रात", "raat");
        boolean evening = has(period, "সন্ধ্যা", "sondha", "शाम", "shaam");
        boolean afternoon = has(period, "বিকেল", "বিকাল", "দুপুর",
                "bikel", "dupur", "दोपहर", "dopahar");
        if (night) {
            if (hour == 12) return 0;
            if (hour >= 1 && hour <= 4) return hour;
            return hour + 12;
        }
        if (evening) {
            if (hour == 12) return 0;
            return hour + 12;
        }
        if (afternoon) {
            if (hour == 12) return 12;
            return hour + 12;
        }
        if ("pm".equals(suffix)) return hour == 12 ? 12 : hour + 12;
        if ("am".equals(suffix)) return hour == 12 ? 0 : hour;
        if (has(period, "ভোর", "bhor") && hour == 12) return 0;
        return hour; // সকাল/ভোর/सुबह/subah as spoken
    }

    /** Bengali/Devanagari digits -> 0-9, NFC, lowercased. */
    static String plain(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFC)
                .toLowerCase(Locale.ENGLISH);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c >= '\u09E6' && c <= '\u09EF') sb.append((char) ('0' + c - '\u09E6'));
            else if (c >= '\u0966' && c <= '\u096F') sb.append((char) ('0' + c - '\u0966'));
            else sb.append(c);
        }
        return sb.toString().replaceAll("[?!।,;:]", " ")
                .replaceAll(" +", " ").trim();
    }

    // Spelled-out numbers he actually says: এক..বারো, একটা..বারোটা,
    // Hindi एक..बारह, Roman ek..barah, English one..twelve.
    private static final String[][] NUM_WORDS = {
            {"বারোটা", "12"}, {"এগারোটা", "11"}, {"দশটা", "10"},
            {"নয়টা", "9"}, {"আটটা", "8"}, {"সাতটা", "7"}, {"ছয়টা", "6"},
            {"পাঁচটা", "5"}, {"চারটা", "4"}, {"তিনটা", "3"}, {"দুটো", "2"},
            {"দুইটা", "2"}, {"একটা", "1"},
            {"বারো", "12"}, {"এগারো", "11"}, {"দশ", "10"}, {"নয়", "9"},
            {"আট", "8"}, {"সাত", "7"}, {"ছয়", "6"}, {"পাঁচ", "5"},
            {"চার", "4"}, {"তিন", "3"}, {"দুই", "2"}, {"এক", "1"},
            {"बारह", "12"}, {"ग्यारह", "11"}, {"दस", "10"}, {"नौ", "9"},
            {"आठ", "8"}, {"सात", "7"}, {"छह", "6"}, {"छे", "6"},
            {"पाँच", "5"}, {"पांच", "5"}, {"चार", "4"}, {"तीन", "3"},
            {"दो", "2"}, {"एक", "1"},
            {"barah", "12"}, {"baro", "12"}, {"egaro", "11"}, {"gyarah", "11"},
            {"dosh", "10"}, {"das", "10"}, {"noy", "9"}, {"nau", "9"},
            {"aat", "8"}, {"aath", "8"}, {"saat", "7"}, {"chhoy", "6"},
            {"chhe", "6"}, {"panch", "5"}, {"paanch", "5"}, {"char", "4"},
            {"tin", "3"}, {"teen", "3"}, {"dui", "2"}, {"duto", "2"},
            {"ekta", "1"}, {"ek", "1"},
            {"twelve", "12"}, {"eleven", "11"}, {"ten", "10"}, {"nine", "9"},
            {"eight", "8"}, {"seven", "7"}, {"six", "6"}, {"five", "5"},
            {"four", "4"}, {"three", "3"}, {"two", "2"}, {"one", "1"},
    };

    /** Replace spelled-out numbers with digits, longest first,
     *  whole-word only (space padded). */
    static String digitsFromWords(String s) {
        String out = " " + s + " ";
        for (String[] p : NUM_WORDS) {
            out = out.replace(" " + p[0] + " ", " " + p[1] + " ");
            out = out.replace(" " + p[0] + "টায় ", " " + p[1] + "টায় ");
            out = out.replace(" " + p[0] + "টাতে ", " " + p[1] + "টাতে ");
            out = out.replace(" " + p[0] + "টার ", " " + p[1] + "টার ");
        }
        return out.replaceAll(" +", " ").trim();
    }

    private static boolean isAlarmWord(String s) {
        return has(s, "অ্যালার্ম", "এলার্ম", "আলার্ম", "alarm", "अलार्म",
                "एलार्म", "জাগিয়ে দিও", "জাগিয়ে দেবে", "জাগিয়ে দাও",
                "জাগাও", "jagiye dio", "jagao", "जगाओ", "जगा देना",
                "wake me");
    }

    private static boolean isRemindWord(String s) {
        return has(s, "মনে করিয়ে", "মনে করিয়ে দিও", "মনে করিয়ে দেবে",
                "মনে করিয়ে দাও", "মনে করিয়ে দিস", "রিমাইন্ডার",
                "remind me", "reminder", "याद दिला", "याद दिलाना",
                "रिमाइंडर", "mone koriye", "yaad dila", "yaad dilana",
                "জানিয়ে দিও", "জানিয়ে দেবে", "জানিয়ে দাও",
                "janiye dio", "janiye dao", "बता देना", "बता दो");
    }

    public static Result parse(String text, long now) {
        Result r = new Result();
        if (text == null) return r;
        String raw = plain(text);
        if (raw.isEmpty()) return r;

        // Never steal: danger siren, phone-problem talk, email ask.
        if (has(raw, "ডেঞ্জার", "danger", "সাইরেন", "siren",
                "বাজছে না", "কাজ করছে না", "সমস্যা", "problem",
                "জিমেইল", "ইমেইল", "gmail", "email")) return r;

        boolean alarmWord = isAlarmWord(raw);
        boolean remindWord = isRemindWord(raw);

        // Edit by meaning: "ওষুধেরটা ৯টায় করে দাও" / "বিয়ে বাড়িরটা
        // বাতিল করো" - no alarm/remind trigger word needed.
        boolean editWord = has(raw, "করে দাও", "করে দে", "বদলে দাও",
                "change", "kore dao", "badle dao", "कर दो", "बदल दो");
        boolean cancelWord0 = has(raw, "বাতিল", "batil", "cancel",
                "रद्द", "radd");
        if ((editWord || cancelWord0) && raw.contains("টা")
                && !has(raw, "গান", "song", "ইমেইল", "জিমেইল")) {
            r.attempt = true;
            r.editAsk = editWord && !cancelWord0;
            r.cancelAsk = cancelWord0;
            String tgt = raw;
            for (String w : new String[]{"করে দাও", "করে দে", "বদলে দাও",
                    "বাতিল করো", "বাতিল", "change", "cancel", "kore dao",
                    "badle dao", "batil koro", "batil", "कर दो", "बदल दो",
                    "रद्द करो", "रद्द"}) {
                tgt = tgt.replace(w, " ");
            }
            tgt = digitsFromWords(tgt);
            tgt = tgt.replaceAll("\\d{1,2}\\s*:\\s*\\d{2}\\s*(am|pm)?", " ");
            tgt = tgt.replaceAll("\\d{1,2}\\s*(টায়|টাতে|টার|টা|am|pm|বাজে|baje|बजे)", " ");
            for (String w : new String[]{"সকাল", "বিকেল", "বিকাল", "সন্ধ্যা",
                    "রাত", "দুপুর", "sokal", "bikel", "sondha", "rat",
                    "सुबह", "शाम", "रात", "subah", "shaam", "raat",
                    "আমার", "amar"}) {
                tgt = tgt.replace(" " + w + " ", " ").replace(w + " ", " ");
            }
            r.target = tgt.replaceAll(" +", " ").trim()
                    .replaceAll("িরটা$", "ি").replaceAll("(েরটা|এরটা|টার|টা|ের|এর)$", "").trim();
            // New clock time for an edit, if spoken.
            if (r.editAsk) {
                Result t2 = parseClockOnly(raw, now);
                r.when = t2.when;
                r.rolled = t2.rolled;
            }
            return r;
        }

        // List / cancel asks.
        boolean listWord = has(raw, "কী আছে", "কি আছে", "কী কী", "কি কি",
                "ki ache", "list", "क्या है", "kya hai", "show",
                "অ্যালার্মগুলো", "এলার্মগুলো", "রিমাইন্ডারগুলো",
                "মনে করানোগুলো", "alarmgulo", "গুলো বলো", "গুলো দেখাও");
        boolean cancelWord = has(raw, "বাতিল", "batil", "cancel",
                "रद्द", "radd", "মুছে দাও");
        if ((alarmWord || remindWord || has(raw, "মনে করানো",
                "অ্যালার্মগুলো", "এলার্মগুলো", "রিমাইন্ডারগুলো"))
                && (listWord || cancelWord)) {
            r.attempt = true;
            r.alarm = alarmWord;
            r.listAsk = listWord && !cancelWord;
            r.cancelAsk = cancelWord;
            return r;
        }
        if (!alarmWord && !remindWord) return r;
        // "অ্যালার্ম বাজাও" with no time is the danger siren, not a
        // clock alarm - leave it to the danger-alarm branch.
        String s = digitsFromWords(raw);
        boolean hasDigit = s.matches(".*\\d.*");
        if (alarmWord && !remindWord && !hasDigit
                && has(raw, "বাজাও", "বাজা", "bajao", "बजाओ")) return r;

        r.attempt = true;
        r.alarm = alarmWord && !remindWord;
        r.daily = has(raw, "প্রতিদিন", "রোজ", "every day", "daily",
                "रोज", "हर दिन", "protidin", "roj");
        r.weekly = has(raw, "প্রতি সপ্তাহ", "সপ্তাহে", "every week",
                "weekly", "हर हफ्ते", "proti soptaho")
                || (has(raw, "প্রতি", "proti", "every", "हर")
                    && weekdayOf(raw) >= 0);

        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);

        // Advance warning: "এক ঘণ্টা আগে জানিয়ে দিও" / "১০ মিনিট আগে
        // মনে করিয়ে দিও" - fire early, event time stays the event.
        // Extracted FIRST so "১ ঘণ্টা" is not read as relative time.
        Matcher adv = Pattern.compile(
                "(\\d+)\\s*(মিনিট|minute|minutes|min|ঘণ্টা|hour|hours|"
                + "मिनट|घंटा|घंटे|ghonta|ghanta)\\s*(আগে|age|पहले|pahle|before)")
                .matcher(s);
        if (adv.find()) {
            int v = Integer.parseInt(adv.group(1));
            String unit = adv.group(2);
            r.advanceMin = has(unit, "ঘণ্টা", "hour", "घंटा", "घंटे",
                    "ghonta", "ghanta") ? v * 60 : v;
            s = (s.substring(0, adv.start()) + " "
                    + s.substring(adv.end())).replaceAll(" +", " ").trim();
        } else if (has(raw, "জুম্মার আগে", "jummar age")
                && !s.matches(".*\\d.*")) {
            r.advanceMin = 60;
        }

        // Relative: "২ মিনিট পর", "in 10 minutes", "1 ghonta pore".
        Matcher rel = Pattern.compile(
                "(\\d+)\\s*(মিনিট|minute|minutes|min|ঘণ্টা|hour|hours|"
                + "সেকেন্ড|second|seconds|मिनट|घंटा|घंटे|सेकंड|"
                + "ghonta|ghanta)\\s*(পর|পরে|বাদে|later|baad|pore|por)?")
                .matcher(s);
        boolean relative = false;
        if (rel.find() && (has(raw, "পর", "পরে", "বাদে", "later", "baad",
                "pore", "in ", "बाद")
                || raw.startsWith("remind me in"))) {
            int v = Integer.parseInt(rel.group(1));
            String unit = rel.group(2);
            long add;
            if (has(unit, "ঘণ্টা", "hour", "घंटा", "घंटे", "ghonta", "ghanta")) {
                add = v * 3600_000L;
            } else if (has(unit, "সেকেন্ড", "second", "सेकंड")) {
                add = v * 1000L;
            } else {
                add = v * 60_000L;
            }
            if (v > 0 && add > 0) {
                r.when = now + add;
                relative = true;
            }
        }

        if (!relative) {
            // Date offset: আজ/কাল/পরশু, today/tomorrow, आज/कल/परसों.
            int dayAdd = -1;
            if (hasWord(raw, "পরশু", "परसों", "parshu", "parson")) dayAdd = 2;
            else if (hasWord(raw, "আগামীকাল", "কালকে", "কাল", "tomorrow",
                    "कल", "kalke", "agamikal", "kal")) dayAdd = 1;
            else if (hasWord(raw, "আজকে", "আজ", "today", "आज", "ajke",
                    "aj")) dayAdd = 0;

            // N তারিখে (this month, or next if already passed).
            Matcher dm = Pattern.compile("(\\d{1,2})\\s*(তারিখে|তারিখ|tarikhe)")
                    .matcher(s);
            Integer monthDay = null;
            if (dm.find()) {
                int d = Integer.parseInt(dm.group(1));
                if (d >= 1 && d <= 31) monthDay = d;
            }

            s = s.replaceAll("(\\d{1,2})\\s*(?:টায়|টাতে|টা)\\s+(\\d{1,2})\\s*মিনিটে?",
                    "$1:$2টা");
            s = s.replaceAll("(\\d{1,2})\\s*बजकर\\s+(\\d{1,2})\\s*मिनट",
                    "$1:$2 बजे");
            // Clock time: period word + H(:MM) + টা/টায়/am/pm/বাজে.
            Matcher tm = Pattern.compile(
                    "(সকাল|বিকেল|বিকাল|সন্ধ্যা|রাত|দুপুর|ভোর|sokal|bikel|"
                    + "sondha|rat|dupur|bhor|सुबह|शाम|रात|दोपहर|subah|"
                    + "shaam|raat|dopahar)?\\s*(\\d{1,2})(?::(\\d{2}))?\\s*"
                    + "(টায়|টাতে|টার|টা|am|pm|বাজে|baje|बजे|o'clock)?")
                    .matcher(s);
            boolean foundTime = false;
            int hour = -1, min = 0;
            String period = "", suffix = "";
            while (tm.find()) {
                // A bare number with no period/suffix is not a clock
                // time ("২ মিনিট" handled above, counts, phone digits).
                String p = tm.group(1) == null ? "" : tm.group(1);
                String suf = tm.group(4) == null ? "" : tm.group(4);
                if (p.isEmpty() && suf.isEmpty() && tm.group(3) == null) {
                    continue;
                }
                int h = Integer.parseInt(tm.group(2));
                int mi = tm.group(3) != null
                        ? Integer.parseInt(tm.group(3)) : 0;
                if (h < 0 || h > 23 || mi > 59) continue;
                hour = h; min = mi; period = p; suffix = suf;
                foundTime = true;
                break;
            }
            if (foundTime) {
                boolean bare = period.isEmpty()
                        && !"am".equals(suffix) && !"pm".equals(suffix)
                        && hour >= 1 && hour <= 12;
                if (!bare) hour = mapPeriodHour(period, suffix, hour);
                int wd = weekdayOf(raw);
                if (monthDay != null) {
                    if (monthDay < cal.get(Calendar.DAY_OF_MONTH)) {
                        cal.add(Calendar.MONTH, 1);
                    }
                    cal.set(Calendar.DAY_OF_MONTH, monthDay);
                } else if (wd >= 0 && dayAdd < 0) {
                    int cur = cal.get(Calendar.DAY_OF_WEEK);
                    int add = (wd - cur + 7) % 7;
                    cal.add(Calendar.DAY_OF_MONTH, add);
                    // Same weekday but time already passed -> next week
                    // (checked after clock set below via rolled flag).
                    r.weekly = r.weekly || has(raw, "প্রতি", "proti",
                            "every", "हर");
                } else if (dayAdd > 0) {
                    cal.add(Calendar.DAY_OF_MONTH, dayAdd);
                }
                if (bare && dayAdd <= 0 && monthDay == null
                        && weekdayOf(raw) < 0) {
                    // Bare "৯টায় অ্যালার্ম" (v4.9.85): the NEXT 9
                    // o'clock - tonight 9 pm when said in the
                    // afternoon, tomorrow 9 am when both are past.
                    // The old code always meant 9 am tomorrow.
                    int amHour = hour % 12;
                    cal.set(Calendar.HOUR_OF_DAY, amHour);
                    cal.set(Calendar.MINUTE, min);
                    cal.set(Calendar.SECOND, 0);
                    cal.set(Calendar.MILLISECOND, 0);
                    if (cal.getTimeInMillis() <= now) {
                        cal.set(Calendar.HOUR_OF_DAY, amHour + 12);
                    }
                    if (cal.getTimeInMillis() <= now) {
                        cal.add(Calendar.DAY_OF_MONTH, 1);
                        cal.set(Calendar.HOUR_OF_DAY,
                                hour == 12 ? 12 : amHour);
                        r.rolled = true;
                    }
                } else {
                    if (bare && hour == 12) hour = 12;
                    cal.set(Calendar.HOUR_OF_DAY, hour);
                    cal.set(Calendar.MINUTE, min);
                    cal.set(Calendar.SECOND, 0);
                    cal.set(Calendar.MILLISECOND, 0);
                    if (cal.getTimeInMillis() <= now) {
                        if (weekdayOf(raw) >= 0 && dayAdd < 0
                                && monthDay == null) {
                            cal.add(Calendar.DAY_OF_MONTH, 7);
                            r.rolled = true;
                        } else if (dayAdd == 0 || monthDay != null
                                || dayAdd < 0) {
                            // "আজ সকাল ১০টা" said after 10: today is
                            // impossible - roll to tomorrow, say so.
                            cal.add(Calendar.DAY_OF_MONTH, 1);
                            r.rolled = true;
                        }
                    }
                }
                r.when = cal.getTimeInMillis();
            } else if (dayAdd >= 0 || monthDay != null
                    || weekdayOf(raw) >= 0) {
                // Date/weekday but no clock time: remind 9 AM that
                // day (জুম্মা defaults to 12:30).
                if (monthDay != null) {
                    if (monthDay < cal.get(Calendar.DAY_OF_MONTH)) {
                        cal.add(Calendar.MONTH, 1);
                    }
                    cal.set(Calendar.DAY_OF_MONTH, monthDay);
                } else if (weekdayOf(raw) >= 0 && dayAdd < 0) {
                    int cur = cal.get(Calendar.DAY_OF_WEEK);
                    cal.add(Calendar.DAY_OF_MONTH,
                            (weekdayOf(raw) - cur + 7) % 7);
                } else {
                    cal.add(Calendar.DAY_OF_MONTH, dayAdd);
                }
                boolean jummah = has(raw, "জুম্মা", "jumma", "जुम्मा");
                cal.set(Calendar.HOUR_OF_DAY, jummah ? 12 : 9);
                cal.set(Calendar.MINUTE, jummah ? 30 : 0);
                cal.set(Calendar.SECOND, 0);
                cal.set(Calendar.MILLISECOND, 0);
                if (cal.getTimeInMillis() <= now) {
                    cal.add(Calendar.DAY_OF_MONTH, 1);
                    r.rolled = true;
                }
                r.when = cal.getTimeInMillis();
            }
        }

        if (r.when > 0) {
            r.eventWhen = r.when;
            if (r.advanceMin > 0) {
                r.when = r.when - r.advanceMin * 60_000L;
                if (r.when <= now) r.when = now + 60_000L;
            }
        }
        r.event = extractEvent(raw);
        if (r.event.isEmpty() && has(raw, "জুম্মা", "jumma")) {
            r.event = "জুম্মা";
        }
        return r;
    }

    /** Weekday mentioned (Calendar.DAY_OF_WEEK) or -1. জুম্মা=Friday. */
    static int weekdayOf(String raw) {
        String[][] days = {
                {"রবিবার", "robibar", "sunday", "रविवार", "ravivar"},
                {"সোমবার", "sombar", "monday", "सोमवार", "somvar"},
                {"মঙ্গলবার", "mongolbar", "tuesday", "मंगलवार", "mangalvar"},
                {"বুধবার", "budhbar", "wednesday", "बुधवार", "budhvar"},
                {"বৃহস্পতিবার", "brihospotibar", "thursday", "गुरुवार",
                        "guruvar"},
                {"শুক্রবার", "জুম্মা", "shukrobar", "jumma", "friday",
                        "शुक्रवार", "जुम्मा", "shukravar"},
                {"শনিবার", "shonibar", "saturday", "शनिवार", "shanivar"},
        };
        for (int i = 0; i < days.length; i++) {
            for (String w : days[i]) if (raw.contains(w)) return i + 1;
        }
        return -1;
    }

    /** Clock-only parse for edits ("৯টায় করে দাও"). */
    private static Result parseClockOnly(String raw, long now) {
        Result r = new Result();
        String s = digitsFromWords(raw);
        s = s.replaceAll("(\\d{1,2})\\s*(?:টায়|টাতে|টা)\\s+(\\d{1,2})\\s*মিনিটে?",
                "$1:$2টা");
        Matcher tm = Pattern.compile(
                "(সকাল|বিকেল|বিকাল|সন্ধ্যা|রাত|দুপুর|ভোর|sokal|bikel|"
                + "sondha|rat|dupur|सुबह|शाम|रात|दोपहर|subah|shaam|raat)?"
                + "\\s*(\\d{1,2})(?::(\\d{2}))?\\s*"
                + "(টায়|টাতে|টার|টা|am|pm|বাজে|baje|बजे)")
                .matcher(s);
        if (!tm.find()) return r;
        int hour = Integer.parseInt(tm.group(2));
        int min = tm.group(3) != null ? Integer.parseInt(tm.group(3)) : 0;
        String period = tm.group(1) == null ? "" : tm.group(1);
        String suffix = tm.group(4) == null ? "" : tm.group(4);
        if (hour > 23 || min > 59) return r;
        boolean bare = period.isEmpty()
                && !"am".equals(suffix) && !"pm".equals(suffix)
                && hour >= 1 && hour <= 12;
        if (!bare) hour = mapPeriodHour(period, suffix, hour);
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        if (bare) {
            int amHour = hour % 12;
            cal.set(Calendar.HOUR_OF_DAY, amHour);
            cal.set(Calendar.MINUTE, min);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (cal.getTimeInMillis() <= now) {
                cal.set(Calendar.HOUR_OF_DAY, amHour + 12);
            }
            if (cal.getTimeInMillis() <= now) {
                cal.add(Calendar.DAY_OF_MONTH, 1);
                cal.set(Calendar.HOUR_OF_DAY, hour == 12 ? 12 : amHour);
                r.rolled = true;
            }
        } else {
            cal.set(Calendar.HOUR_OF_DAY, hour);
            cal.set(Calendar.MINUTE, min);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (cal.getTimeInMillis() <= now) {
                cal.add(Calendar.DAY_OF_MONTH, 1);
                r.rolled = true;
            }
        }
        r.when = cal.getTimeInMillis();
        r.eventWhen = r.when;
        return r;
    }

    /** Event text = utterance minus trigger/time/date filler. */
    static String extractEvent(String raw) {
        String e = " " + raw + " ";
        String[] strip = {
                "মনে করিয়ে দিও", "মনে করিয়ে দেবে", "মনে করিয়ে দাও",
                "মনে করিয়ে দিস", "মনে করিয়ে", "মনে রাখো", "মনে রেখো",
                "মনে রাখ", "রিমাইন্ডার দাও", "রিমাইন্ডার", "অ্যালার্ম দাও",
                "এলার্ম দাও", "আলার্ম দাও", "অ্যালার্ম", "এলার্ম", "আলার্ম",
                "জাগিয়ে দিও", "জাগিয়ে দেবে", "জাগিয়ে দাও", "জাগাও",
                "remind me to", "remind me", "reminder", "set alarm",
                "alarm", "wake me", "याद दिला देना", "याद दिला दो",
                "याद दिलाना", "याद दिला", "रिमाइंडर", "अलार्म लगाओ",
                "अलार्म", "जगा देना", "जगाओ",
                "mone koriye dio", "mone koriye dao", "mone koriye",
                "yaad dila dena", "yaad dila do", "yaad dilana",
                "yaad dila", "jagiye dio", "jagao",
                "আগামীকাল", "কালকে", "কাল", "পরশু", "আজকে", "আজ",
                "tomorrow", "today", "कल", "आज", "परसों",
                "প্রতিদিন", "রোজ", "every day", "daily", "रोज", "हर दिन",
                "সকাল", "বিকেল", "বিকাল", "সন্ধ্যা", "রাত", "দুপুর", "ভোর",
                "sokal", "bikel", "sondha", "rat", "dupur",
                "सुबह", "शाम", "रात", "दोपहर", "subah", "shaam", "raat",
                "আচ্ছা", "তো", "please", "একটু", "আমাকে", "আমায়",
                "আগে জানিয়ে দিও", "আগে জানিয়ে", "আগে", "জানিয়ে দিও",
                "জানিয়ে", "প্রতি শুক্রবার", "শুক্রবার", "সোমবার", "মঙ্গলবার",
                "বুধবার", "বৃহস্পতিবার", "শনিবার", "রবিবার", "প্রতি",
                "friday", "monday", "tuesday", "wednesday", "thursday",
                "saturday", "sunday", "every week", "weekly",
                "शुक्रवार", "सोमवार", "मंगलवार", "बुधवार", "गुरुवार",
                "शनिवार", "रविवार", "पहले बता देना", "पहले",
                "age janiye dio", "age", "janiye", "জুম্মার", "kal", "kalke",
                "agamikal", "ajke", "aj", "parshu",
        };
        for (String w : strip) e = e.replace(" " + w + " ", " ");
        e = digitsFromWords(e.trim());
        // Drop leftover time/date fragments.
        e = e.replaceAll("\\d{1,2}\\s*:\\s*\\d{2}\\s*(am|pm)?", " ");
        e = e.replaceAll("\\d{1,2}\\s*(টায়|টাতে|টার|টা|am|pm|বাজে|baje|बजे|tay|tate|tar|ta)", " ");
        e = e.replaceAll("\\d+\\s*(মিনিট|ঘণ্টা|সেকেন্ড|minutes|minute|min|hours|hour|seconds|second|मिनट|घंटा|घंटे|सेकंड|ghonta|ghanta)\\s*(পর|পরে|বাদে|later|baad|pore|por)?", " ");
        e = e.replaceAll("\\d{1,2}\\s*(তারিখে|তারিখ|tarikhe)", " ");
        e = e.replaceAll("^\\s*(in|at|to|পর|পরে)\\s+", " ");
        e = e.replaceAll("^to\\s+", "");
        e = e.replaceAll(" +", " ").trim();
        // Leftover lone digits are not an event.
        if (e.matches("[\\d ]*")) e = "";
        return e;
    }
}
