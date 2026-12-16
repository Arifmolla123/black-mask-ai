package com.blackmask.jarvis;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Number-dictation calling (v4.9.70): "কল করো নয় আট সাত ..." /
 * "9876543210 নম্বরে কল করো" / "call nine eight seven ..." dials the
 * spoken number itself, so Arif is never blocked by how a contact
 * name is saved. Digit words in Bengali, Hindi, English and Roman
 * Bengali/Hindi, typed digit strings, and mixed forms ("নয় আট
 * 76543210") all parse. A wrong-length number is NEVER dialed - the
 * caller says how many digits were heard and asks again.
 *
 * Pure Java (no Android types) so it can be unit-tested with javac. */
public final class DigitCallParser {

    private DigitCallParser() {}

    public static final class Result {
        /** True when this looks like "call <digits>" at all. */
        public final boolean attempt;
        /** Digits heard, in order ("" when not an attempt). */
        public final String digits;
        /** True when the length/prefix is a dialable Indian number. */
        public final boolean valid;
        /** Number to dial ("+91..." or the 10 digits), null if invalid. */
        public final String dial;
        /** Grouped form to announce: "98 7654 3210" / "+91 98 7654 3210". */
        public final String grouped;

        Result(boolean attempt, String digits, boolean valid, String dial, String grouped) {
            this.attempt = attempt;
            this.digits = digits;
            this.valid = valid;
            this.dial = dial;
            this.grouped = grouped;
        }
    }

    private static final Result NOT_ATTEMPT = new Result(false, "", false, null, "");

    private static final Map<String, Character> DIGIT_WORDS = new HashMap<>();
    static {
        String[][] words = {
            // Bengali
            {"শূন্য", "0"}, {"এক", "1"}, {"দুই", "2"}, {"তিন", "3"}, {"চার", "4"},
            {"পাঁচ", "5"}, {"পাচ", "5"}, {"ছয়", "6"}, {"ছয়", "6"}, {"সাত", "7"},
            {"আট", "8"}, {"নয়", "9"}, {"নয়", "9"},
            // Hindi
            {"शून्य", "0"}, {"एक", "1"}, {"दो", "2"}, {"तीन", "3"}, {"चार", "4"},
            {"पाँच", "5"}, {"पांच", "5"}, {"छह", "6"}, {"छे", "6"}, {"सात", "7"},
            {"आठ", "8"}, {"नौ", "9"},
            // English
            {"zero", "0"}, {"oh", "0"}, {"one", "1"}, {"two", "2"}, {"three", "3"},
            {"four", "4"}, {"five", "5"}, {"six", "6"}, {"seven", "7"},
            {"eight", "8"}, {"nine", "9"},
            // Roman Bengali / Hindi
            {"shunno", "0"}, {"shunya", "0"}, {"sunya", "0"}, {"ek", "1"},
            {"dui", "2"}, {"do", "2"}, {"tin", "3"}, {"teen", "3"}, {"char", "4"},
            {"chaar", "4"}, {"panch", "5"}, {"paanch", "5"}, {"pach", "5"},
            {"chhoy", "6"}, {"chhe", "6"}, {"chah", "6"}, {"sat", "7"}, {"saat", "7"},
            {"aat", "8"}, {"aath", "8"}, {"noy", "9"}, {"nau", "9"}, {"no", "9"},
        };
        for (String[] w : words) DIGIT_WORDS.put(w[0], w[1].charAt(0));
    }

    // Words that frame the command, not the number.
    private static boolean isFrameWord(String w) {
        switch (w) {
            case "কল": case "করো": case "কর": case "করে": case "দাও": case "ফোন":
            case "নম্বর": case "নম্বরে": case "নাম্বার": case "নাম্বারে": case "তে": case "এ":
            case "कॉल": case "करो": case "कर": case "फोन": case "नंबर": case "नम्बर":
            case "पर": case "पे": case "को":
            case "call": case "phone": case "number": case "numbar": case "nombor":
            case "koro": case "karo": case "kar": case "dao": case "please":
            case "ke": case "ko": case "mein": case "par": case "pe": case "to":
            case "the": case "a": case "আমার": case "amar": case "mera": case "meri":
            case "মানে": case "mane":
                return true;
            default:
                return false;
        }
    }

    private static boolean hasCallWord(String[] tokens) {
        for (String w : tokens) {
            if (w.equals("কল") || w.equals("कॉल") || w.equals("call")
                    || w.equals("ফোন") || w.equals("फोन") || w.equals("phone")) return true;
        }
        return false;
    }

    /** Parse a possible "call <spoken number>" command. */
    public static Result parse(String raw) {
        if (raw == null) return NOT_ATTEMPT;
        String s = raw.toLowerCase(Locale.ENGLISH);
        // Bengali / Devanagari digits -> 0-9.
        StringBuilder norm = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u09E6' && c <= '\u09EF') norm.append((char) ('0' + (c - '\u09E6')));
            else if (c >= '\u0966' && c <= '\u096F') norm.append((char) ('0' + (c - '\u0966')));
            else norm.append(c);
        }
        s = norm.toString().replaceAll("[?!।,.:;()\\[\\]{}'\"-]", " ");
        // Filler phrases whose words look like digits ("kar do" is not
        // the digit 2, "ek bar" is not the digit 1).
        s = s.replace(" kar do ", " karo ").replace(" ek bar ", " ")
                .replace(" ekbar ", " ");
        String[] tokens = s.trim().split("\\s+");
        if (!hasCallWord(tokens)) return NOT_ATTEMPT;

        StringBuilder digits = new StringBuilder();
        int repeat = 1; // "double nine" / "ডবল নয়"
        boolean sawDigit = false;
        for (String w : tokens) {
            if (w.isEmpty() || isFrameWord(w)) continue;
            if (w.equals("double") || w.equals("ডবল") || w.equals("डबल")) { repeat = 2; continue; }
            if (w.equals("triple") || w.equals("ট্রিপল") || w.equals("ट्रिपल")) { repeat = 3; continue; }
            String plusDigits = w.startsWith("+") ? w.substring(1) : w;
            if (!plusDigits.isEmpty() && plusDigits.matches("[0-9]+")) {
                for (int r = 0; r < repeat; r++) digits.append(plusDigits);
                repeat = 1;
                sawDigit = true;
                continue;
            }
            Character d = DIGIT_WORDS.get(w);
            if (d != null) {
                for (int r = 0; r < repeat; r++) digits.append(d.charValue());
                repeat = 1;
                sawDigit = true;
                continue;
            }
            // A real word that is not a digit: this is a name call
            // ("call Rahim", "বুজনকে কল করো"), not number dictation -
            // unless a long digit run was already heard, in which case
            // the extra word makes the number unclear: still an
            // attempt, but never dial it.
            if (digits.length() >= 7) {
                return new Result(true, digits.toString(), false, null, "");
            }
            return NOT_ATTEMPT;
        }
        if (!sawDigit || digits.length() < 3) return NOT_ATTEMPT;
        return validate(digits.toString());
    }

    /** Indian mobile lengths: 10, 0+10, 91+10, 091+10. Anything else
     * is reported back, never dialed. */
    static Result validate(String digits) {
        String ten = null;
        boolean country = false;
        if (digits.length() == 10) {
            ten = digits;
        } else if (digits.length() == 11 && digits.startsWith("0")) {
            ten = digits.substring(1);
        } else if (digits.length() == 12 && digits.startsWith("91")) {
            ten = digits.substring(2);
            country = true;
        } else if (digits.length() == 13 && digits.startsWith("091")) {
            ten = digits.substring(3);
            country = true;
        }
        if (ten == null) return new Result(true, digits, false, null, "");
        String grouped = ten.substring(0, 2) + " " + ten.substring(2, 6)
                + " " + ten.substring(6);
        if (country) grouped = "+91 " + grouped;
        String dial = country ? "+91" + ten : ten;
        return new Result(true, digits, true, dial, grouped);
    }
}
