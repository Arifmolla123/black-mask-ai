package com.blackmask.jarvis;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Contact name matching for voice call / WhatsApp / SMS (v4.9.70).
 *
 * Arif saves many contacts with STYLIZED names (fancy Unicode fonts
 * like 𝓡𝓪𝓱𝓲𝓶, 𝕽𝖆𝖍𝖎𝖒, ★Rahim★, emoji around the name). The old
 * lookup did a raw SQL LIKE plus a fuzzy match on the raw first word,
 * so a spoken plain name never matched the stylized one - and the
 * fuzzy stage could silently pick a different, plain-named contact
 * and dial the WRONG number.
 *
 * This matcher normalizes both sides (NFKC turns fancy mathematical
 * letters back into plain ones, decorative symbols/emoji are dropped,
 * small-cap and lookalike letters are mapped, Bengali/Hindi names are
 * also compared transliterated to Latin), scores every candidate,
 * and only auto-dials a confident winner. Close or weak matches are
 * returned as AMBIGUOUS so the caller ASKS first instead of dialing.
 *
 * Pure Java (no Android types) so it can be unit-tested with javac. */
public final class ContactMatcher {

    private ContactMatcher() {}

    public static final int NONE = 0;
    public static final int CONFIDENT = 1;
    public static final int AMBIGUOUS = 2;

    /** One scored candidate: display name as saved, raw number, score. */
    public static final class Candidate {
        public final String displayName;
        public final String number;
        public final int score;
        Candidate(String displayName, String number, int score) {
            this.displayName = displayName;
            this.number = number;
            this.score = score;
        }
    }

    public static final class Result {
        public final int status;
        /** Best first; for AMBIGUOUS these are the choices to ask about. */
        public final List<Candidate> candidates;
        Result(int status, List<Candidate> candidates) {
            this.status = status;
            this.candidates = candidates;
        }
    }

    // Small-cap and lookalike letters NFKC does not decompose.
    private static final String LOOKALIKES =
            "ᴀaʙbᴄcᴅdᴇeꜰfɢgʜhɪiᴊjᴋkʟlᴍmɴnᴏoᴘpꞯqʀrꜱsᴛtᴜuᴠvᴡwʏyᴢz"
            // Cyrillic homoglyphs used in fancy names.
            + "аaеeоoрpсcхxуyкkмmнhтtвbѕsіiјjһhԁd"
            // Cherokee / Tai / Mongolian lookalikes fancy-font
            // generators substitute for Latin letters.
            + "ꭱrꭺaꮋhꮖiꮇmꪖaꪹr꠸iᠻf"
            // Superscript / modifier letters fancy names use.
            + "ᵃaᵇbᶜcᵈdᵉeᶠfᵍgʰhⁱiʲjᵏkˡlᵐmⁿnᵒoᵖpʳrˢsᵗtᵘuᵛvʷwˣxʸyᶻz"
            // Subscript letters.
            + "ₐaₑeₕhᵢiⱼjₖkₗlₘmₙnₒoₚpᵣrₛsₜtᵤuᵥvₓx"
            // Accented letters NFD does not decompose.
            + "øođdłlðdþt";

    private static char lookalike(char c) {
        int i = LOOKALIKES.indexOf(c);
        if (i >= 0 && i % 2 == 0) return LOOKALIKES.charAt(i + 1);
        return c;
    }

    /** Plain form of a name for comparison: fancy letters become plain
     * (NFKC), small-caps/lookalikes are mapped, Latin accents are
     * stripped, emoji and decorative symbols become spaces, Bengali /
     * Hindi vowel signs are kept, case and spacing are folded, and a
     * trailing Bengali/Hindi case suffix ("রহিমকে", "राहुलको") is cut. */
    public static String normalizeName(String s) {
        if (s == null) return "";
        String nfkc = Normalizer.normalize(s, Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < nfkc.length(); ) {
            int cp = nfkc.codePointAt(i);
            i += Character.charCount(cp);
            // Regional-indicator letters (🇷🇦...) -> a-z.
            if (cp >= 0x1F1E6 && cp <= 0x1F1FF) {
                out.append((char) ('a' + (cp - 0x1F1E6)));
                continue;
            }
            if (cp > 0xFFFF) { out.append(' '); continue; }
            // Variation selectors / joiners from emoji decoration.
            if (cp == 0xFE0E || cp == 0xFE0F || cp == 0x200D || cp == 0x200C) continue;
            // Latin combining accents (decomposed form: u + U+0301).
            // Precomposed ú is stripped by the NFD branch below, but a
            // name saved decomposed (Bu\u0301ja\u0300n\u0303) kept its
            // marks and never matched the spoken plain name (v4.9.70).
            if ((cp >= 0x0300 && cp <= 0x036F) || (cp >= 0x1AB0 && cp <= 0x1AFF)
                    || (cp >= 0x1DC0 && cp <= 0x1DFF) || (cp >= 0x20D0 && cp <= 0x20FF)
                    || (cp >= 0xFE20 && cp <= 0xFE2F)) continue;
            // Ligatures NFD leaves alone.
            if (cp == 'ß') { out.append("ss"); continue; }
            if (cp == 'æ' || cp == 'Æ') { out.append("ae"); continue; }
            if (cp == 'œ' || cp == 'Œ') { out.append("oe"); continue; }
            char c = lookalike((char) cp);
            // Strip accents from Latin letters only; Indic combining
            // marks are part of the spelling and must survive.
            if (c <= 0x024F || (c >= 0x1E00 && c <= 0x1EFF)) {
                String d = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD);
                for (int j = 0; j < d.length(); j++) {
                    char dc = d.charAt(j);
                    int type = Character.getType(dc);
                    if (type == Character.NON_SPACING_MARK
                            || type == Character.ENCLOSING_MARK) continue;
                    // Punctuation between letters (R.a.h.i.m) becomes a
                    // space - the letters-only form then rejoins it.
                    out.append(Character.isLetterOrDigit(dc) ? dc : ' ');
                }
                continue;
            }
            int type = Character.getType(c);
            if (Character.isLetterOrDigit(c)
                    || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK) {
                out.append(c);
            } else {
                out.append(' ');
            }
        }
        String r = out.toString().toLowerCase(Locale.ENGLISH)
                .replaceAll(" +", " ").trim();
        // Spoken case suffix glued to the name: রহিমকে -> রহিম,
        // राहुलको -> राहुल, রহিমের -> রহিম. Only when a real name
        // remains, so short names are never eaten.
        for (String suf : new String[]{"দেরকে", "কে", "রে", "দের", "এর", "को", "का", "की"}) {
            if (r.endsWith(suf) && r.length() - suf.length() >= 3
                    && !r.contains(" ")) {
                r = r.substring(0, r.length() - suf.length()).trim();
                break;
            }
        }
        return r;
    }

    /** Sound-alike folding for Latin forms: Bengali/Hindi spelling
     * variants of the same name (Rahim/Rohim stay apart, but
     * Sharif/Sorif, Bhai/Vai, Ph/F, double letters) compare equal. */
    static String foldLatin(String s) {
        String r = s;
        r = r.replace("chh", "ch").replace("ph", "f").replace("bh", "b")
                .replace("dh", "d").replace("th", "t").replace("kh", "k")
                .replace("gh", "g").replace("jh", "j").replace("sh", "s")
                .replace("zh", "j").replace("z", "j").replace("v", "b")
                .replace("w", "b").replace("ee", "i").replace("oo", "u")
                .replace("aa", "a").replace("ai", "e").replace("au", "o")
                .replace("ou", "o").replace("ei", "e").replace("y", "i")
                // Bengali o/u vowel slip: বোজন (bojan) is বুজন (bujan).
                .replace("o", "u");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < r.length(); i++) {
            char c = r.charAt(i);
            if (i > 0 && c == r.charAt(i - 1) && c != ' ') continue;
            sb.append(c);
        }
        return sb.toString();
    }

    /** All comparable forms of a name: normalized as-is, plus the
     * Latin transliteration when it is Bengali/Hindi script. */
    static Set<String> forms(String rawName) {
        Set<String> out = new LinkedHashSet<>();
        String n = normalizeName(rawName);
        if (!n.isEmpty()) out.add(n);
        String latin = normalizeName(transliterateIndic(n));
        if (!latin.isEmpty()) out.add(latin);
        // Letters-only form (v4.9.70): symbols/spaces BETWEEN letters
        // (B.u.j.a.n, B★u★j★a★n, "Bu jan") compare equal to "bujan".
        for (String f : new ArrayList<>(out)) {
            String flat = f.replace(" ", "");
            if (!flat.isEmpty()) out.add(flat);
        }
        return out;
    }

    // Kinship words Arif prefixes to a name ("দিদি বুজনকে কল করো",
    // "bujan didi ke call koro"). They describe the relation, not the
    // saved name - when a real name remains, they are dropped from the
    // query so "Didi Bujan" finds the contact saved as Bújàñ instead
    // of matching nothing (or a different "Didi" contact).
    private static final Set<String> KINSHIP = new LinkedHashSet<>(java.util.Arrays.asList(
            "দিদি", "দাদা", "ভাই", "বোন", "মা", "বাবা", "কাকা", "মামা", "খালা", "ফুপু",
            "दीदी", "दादा", "भाई", "बहन", "माँ", "पापा",
            "didi", "dada", "bhai", "bon", "behen", "maa", "baba", "papa",
            "kaka", "mama", "khala", "fupu", "amar", "আমার", "मेरा", "मेरी", "mera", "meri"));

    static String stripKinship(String rawName) {
        // Leading kinship only ("দিদি বুজন", "amar didi bujan").
        // Trailing kinship is often part of the saved name itself
        // ("Rahim Bhai") and must not be cut.
        String n = normalizeName(rawName);
        String[] parts = n.split(" ");
        int i = 0;
        while (i < parts.length - 1 && KINSHIP.contains(parts[i])) i++;
        if (i == 0) return rawName;
        StringBuilder sb = new StringBuilder();
        for (; i < parts.length; i++) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    private static boolean isLatin(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x0980 && c <= 0x09FF) || (c >= 0x0900 && c <= 0x097F)) return false;
        }
        return true;
    }

    static int levenshtein(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1),
                        d[i - 1][j - 1] + cost);
            }
        }
        return d[a.length()][b.length()];
    }

    /** Score one query form against one contact form, 0-100. */
    private static int scoreForm(String q, String c) {
        if (q.isEmpty() || c.isEmpty()) return 0;
        if (q.equals(c)) return 100;
        boolean latin = isLatin(q) && isLatin(c);
        String qf = latin ? foldLatin(q) : q;
        String cf = latin ? foldLatin(c) : c;
        if (qf.equals(cf)) return 95;
        String[] qt = qf.split(" ");
        String[] ct = cf.split(" ");
        // Every spoken word is a whole word of the saved name
        // ("rahim" -> "rahim bhai", "rahim bhai" -> "rahim bhai jan").
        boolean allTokens = true;
        for (String w : qt) {
            boolean found = false;
            for (String cw : ct) if (cw.equals(w)) { found = true; break; }
            if (!found) { allTokens = false; break; }
        }
        if (allTokens) return qt.length == ct.length ? 95 : 88;
        // Saved name's words all appear in what was spoken
        // ("didi bujan" -> contact "bujan"): the specific name was
        // said, the extra word is relation/filler (v4.9.70).
        boolean contactInQuery = true;
        for (String cw : ct) {
            boolean found = false;
            for (String w : qt) if (cw.equals(w)) { found = true; break; }
            if (!found) { contactInQuery = false; break; }
        }
        if (contactInQuery && ct.length < qt.length) return 84;
        // Consonant skeleton (v4.9.70): recognizer vowel slips
        // (bujun/bujan, bojan/bujan) keep the same consonants.
        if (latin) {
            String qs = qf.replaceAll("[aeiou ]", "");
            String cs = cf.replaceAll("[aeiou ]", "");
            if (qs.length() >= 3 && qs.equals(cs)
                    && Math.abs(qf.length() - cf.length()) <= 2) return 90;
        }
        // Spoken name is the start of the saved name ("rahim" ->
        // "rahimuddin"): plausible, never auto-dial on this alone
        // when another candidate is close.
        if (cf.startsWith(qf)) return 80;
        if (qf.startsWith(cf)) return 78;
        // First-word closeness for recognizer slips.
        int d = levenshtein(qt[0], ct[0]);
        if (d == 1 && qt[0].length() >= 3) return 75;
        if (d == 2 && qt[0].length() >= 5) return 65;
        int df = levenshtein(qf.replace(" ", ""), cf.replace(" ", ""));
        if (df == 1 && qf.length() >= 4) return 72;
        if (df == 2 && qf.length() >= 6) return 62;
        return 0;
    }

    /** Score a spoken name against a saved contact name, 0-100. */
    public static int score(String spokenName, String contactName) {
        int best = 0;
        Set<String> queries = forms(spokenName);
        queries.addAll(forms(stripKinship(spokenName)));
        for (String q : queries) {
            for (String c : forms(contactName)) {
                best = Math.max(best, scoreForm(q, c));
            }
        }
        return best;
    }

    /** Pick the contact for a spoken name from [displayName, number]
     * pairs. CONFIDENT only for a clear winner; close or weak matches
     * come back AMBIGUOUS so the caller asks instead of dialing a
     * possibly wrong number. */
    public static Result pick(List<String[]> contacts, String spokenName) {
        List<Candidate> scored = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String[] pair : contacts) {
            if (pair == null || pair.length < 2) continue;
            String disp = pair[0] == null ? "" : pair[0].trim();
            String num = pair[1] == null ? "" : pair[1].trim();
            if (disp.isEmpty() || num.isEmpty()) continue;
            int sc = score(spokenName, disp);
            if (sc < 60) continue;
            String key = normalizeName(disp) + "|" + num.replaceAll("[^0-9]", "");
            if (!seen.add(key)) continue;
            scored.add(new Candidate(disp, num, sc));
        }
        scored.sort((a, b) -> b.score - a.score);
        if (scored.isEmpty()) return new Result(NONE, scored);
        Candidate top = scored.get(0);
        // Same saved name, several numbers: always ask which one.
        List<Candidate> choices = new ArrayList<>();
        for (Candidate c : scored) {
            // A strong rival (Rahim Bhai at 88 next to exact Rahim)
            // still asks - Arif may have meant the longer name.
            if (choices.size() < 3
                    && (c.score >= top.score - 7 || c.score >= 85)) choices.add(c);
        }
        if (top.score >= 85 && choices.size() == 1) {
            return new Result(CONFIDENT, scored.subList(0, 1));
        }
        if (top.score >= 60) return new Result(AMBIGUOUS, choices);
        return new Result(NONE, new ArrayList<>());
    }

    /** Name as it should be spoken back: plain letters, so TTS does
     * not spell out a stylized name letter by letter. */
    public static String spokenName(String displayName) {
        String n = normalizeName(displayName);
        if (n.isEmpty()) return displayName == null ? "" : displayName;
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

/** Bengali/Hindi -> Latin with the inherent vowel kept: রহিম is
     * "rahim", not "rhim" - a consonant followed by another consonant
     * carries an "a" (র + হিম). Without this, spoken Bengali names
     * never exactly matched contacts saved in English/stylized form. */
    public static String transliterateIndic(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            out.append(transliterateRaw(String.valueOf(c)));
            boolean consonant = (c >= 0x0995 && c <= 0x09B9)
                    || (c >= 0x09DC && c <= 0x09DF)
                    || (c >= 0x0915 && c <= 0x0939)
                    || (c >= 0x0958 && c <= 0x095F);
            if (consonant && i + 1 < s.length()) {
                char n = s.charAt(i + 1);
                boolean nextConsonant = (n >= 0x0995 && n <= 0x09B9)
                        || (n >= 0x09DC && n <= 0x09DF)
                        || (n >= 0x0915 && n <= 0x0939)
                        || (n >= 0x0958 && n <= 0x095F);
                if (nextConsonant) out.append('a');
            }
        }
        return out.toString();
    }

    private static String transliterateRaw(String s) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        switch (c) {
            case 'অ': case 'আ': out.append("a"); break;
            case 'ই': case 'ঈ': case 'ি': case 'ী': out.append("i"); break;
            case 'উ': case 'ঊ': case 'ু': case 'ূ': out.append("u"); break;
            case 'ঋ': case 'ৃ': out.append("ri"); break;
            case 'এ': case 'ে': out.append("e"); break;
            case 'ঐ': case 'ৈ': out.append("oi"); break;
            case 'ও': case 'ো': out.append("o"); break;
            case 'ঔ': case 'ৌ': out.append("ou"); break;
            case 'া': out.append("a"); break;
            case 'ং': out.append("ng"); break;
            case 'ঃ': out.append("h"); break;
            case 'ক': out.append("k"); break;
            case 'খ': out.append("kh"); break;
            case 'গ': out.append("g"); break;
            case 'ঘ': out.append("gh"); break;
            case 'ঙ': out.append("ng"); break;
            case 'চ': out.append("ch"); break;
            case 'ছ': out.append("chh"); break;
            case 'জ': out.append("j"); break;
            case 'ঝ': out.append("jh"); break;
            case 'ঞ': case 'ণ': case 'ন': out.append("n"); break;
            case 'ট': out.append("t"); break;
            case 'ঠ': out.append("th"); break;
            case 'ড': out.append("d"); break;
            case 'ঢ': out.append("dh"); break;
            case 'ত': out.append("t"); break;
            case 'থ': out.append("th"); break;
            case 'দ': out.append("d"); break;
            case 'ধ': out.append("dh"); break;
            case 'প': out.append("p"); break;
            case 'ফ': out.append("ph"); break;
            case 'ব': out.append("b"); break;
            case 'ভ': out.append("bh"); break;
            case 'ম': out.append("m"); break;
            case 'য': out.append("y"); break;
            case 'র': case '\u09DC': out.append("r"); break;
            case 'ল': out.append("l"); break;
            case 'শ': case 'ষ': out.append("sh"); break;
            case 'স': out.append("s"); break;
            case 'হ': out.append("h"); break;
            case '\u09DD': out.append("rh"); break;
            case '\u09DF': out.append("y"); break;
            case 'ৎ': out.append("t"); break;
            case 'अ': case 'आ': out.append("a"); break;
            case 'इ': case 'ई': case 'ि': case 'ी': out.append("i"); break;
            case 'उ': case 'ऊ': case 'ु': case 'ू': out.append("u"); break;
            case 'ऋ': case 'ृ': out.append("ri"); break;
            case 'ए': case 'े': out.append("e"); break;
            case 'ऐ': case 'ै': out.append("ai"); break;
            case 'ओ': case 'ो': out.append("o"); break;
            case 'औ': case 'ौ': out.append("au"); break;
            case 'ा': out.append("a"); break;
            case 'ं': out.append("ng"); break;
            case 'ः': out.append("h"); break;
            case 'क': out.append("k"); break;
            case 'ख': out.append("kh"); break;
            case 'ग': out.append("g"); break;
            case 'घ': out.append("gh"); break;
            case 'ङ': out.append("ng"); break;
            case 'च': out.append("ch"); break;
            case 'छ': out.append("chh"); break;
            case 'ज': out.append("j"); break;
            case 'झ': out.append("jh"); break;
            case 'ञ': out.append("n"); break;
            case 'ट': out.append("t"); break;
            case 'ठ': out.append("th"); break;
            case 'ड': out.append("d"); break;
            case 'ढ': out.append("dh"); break;
            case 'त': out.append("t"); break;
            case 'थ': out.append("th"); break;
            case 'द': out.append("d"); break;
            case 'ध': out.append("dh"); break;
            case 'प': out.append("p"); break;
            case 'फ': out.append("ph"); break;
            case 'ब': out.append("b"); break;
            case 'भ': out.append("bh"); break;
            case 'म': out.append("m"); break;
            case 'य': out.append("y"); break;
            case 'र': out.append("r"); break;
            case 'ल': out.append("l"); break;
            case 'श': case 'ष': out.append("sh"); break;
            case 'स': out.append("s"); break;
            case 'ह': out.append("h"); break;
            case '\u095C': out.append("r"); break;
            case '\u095D': out.append("rh"); break;
            default:
                // Virama, nukta and chandrabindu are silent.
                if (c == '্' || c == '्' || c == 'ঁ' || c == 'ँ' || c == '়' || c == '़') break;
                out.append(c);
                break;
        }
    }
    return out.toString();
}
}
