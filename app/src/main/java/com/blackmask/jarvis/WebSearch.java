package com.blackmask.jarvis;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plain-HTTP web search (v4.9.76, Arif's ask: "না পেলে গুগল/ক্রোমে
 * সার্চ করে খুঁজে দিতে পারছে না" - when the AI cannot find a company
 * email, search the web for it). No API key, no dependencies:
 * DuckDuckGo's HTML endpoint first (it returns real result text,
 * including published support addresses), Bing as fallback.
 * Blocking - call on a background thread.
 */
public class WebSearch {

    private static final Pattern EMAIL_RE =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

    /** Fetch one search-results page as stripped text ("" on failure). */
    public static String searchText(String query) {
        String[] urls;
        try {
            String q = URLEncoder.encode(query, "UTF-8");
            urls = new String[]{
                    "https://html.duckduckgo.com/html/?q=" + q,
                    "https://www.bing.com/search?q=" + q};
        } catch (Exception e) {
            return "";
        }
        for (String u : urls) {
            String html = fetch(u);
            if (html == null || html.length() < 500) continue;
            String text = stripHtml(html);
            // A consent/captcha page has almost no result text.
            if (text.length() > 400) return text;
        }
        return "";
    }

    private static String fetch(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept-Language", "en-IN,en;q=0.9");
            if (conn.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0 && sb.length() < 600000) {
                sb.append(buf, 0, n);
            }
            br.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static String stripHtml(String html) {
        String s = html.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ")
                .replaceAll("(?s)<[^>]+>", " ");
        s = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#x27;", "'")
                .replace("&nbsp;", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /**
     * Search the web for a company's official support email.
     * Returns ranked candidates (best first, max 3): addresses on a
     * domain containing the company name win, care/support/help
     * local parts win, noreply/example/placeholder are dropped.
     */
    public static List<String> searchCompanyEmails(String company) {
        List<String> out = new ArrayList<>();
        if (company == null || company.trim().isEmpty()) return out;
        String token = company.toLowerCase(Locale.ENGLISH)
                .replaceAll("[^a-z0-9]", "");
        Map<String, Integer> scored = new LinkedHashMap<>();
        String[] queries = {
                company + " customer care email official",
                company + " support email contact India"};
        for (String query : queries) {
            String text = searchText(query);
            if (text.isEmpty()) continue;
            Matcher m = EMAIL_RE.matcher(text);
            while (m.find()) {
                String email = m.group().toLowerCase(Locale.ENGLISH);
                if (isJunk(email)) continue;
                int score = score(email, token);
                Integer old = scored.get(email);
                if (old == null || score > old) scored.put(email, score);
            }
            // A confident official-domain hit is enough; do not
            // burn a second slow search on a slow net.
            for (int s : scored.values()) if (s >= 90) break;
            boolean strong = false;
            for (int s : scored.values()) if (s >= 90) strong = true;
            if (strong) break;
        }
        List<Map.Entry<String, Integer>> list =
                new ArrayList<>(scored.entrySet());
        list.sort((a, b) -> b.getValue() - a.getValue());
        for (Map.Entry<String, Integer> e : list) {
            if (out.size() >= 3) break;
            out.add(e.getKey());
        }
        return out;
    }

    static boolean isJunk(String email) {
        String local = email.substring(0, email.indexOf('@'));
        String domain = email.substring(email.indexOf('@') + 1);
        return local.contains("noreply") || local.contains("no-reply")
                || local.contains("donotreply") || local.contains("do-not-reply")
                || local.equals("example") || local.equals("test")
                || domain.contains("example.") || domain.contains("domain.com")
                || domain.contains("email.com") || domain.contains("yourdomain")
                || domain.endsWith(".png") || domain.endsWith(".jpg")
                || domain.endsWith(".gif") || domain.endsWith(".css")
                || domain.endsWith(".js");
    }

    static int score(String email, String companyToken) {
        String local = email.substring(0, email.indexOf('@'));
        String domain = email.substring(email.indexOf('@') + 1)
                .replaceAll("[^a-z0-9]", "");
        int s = 0;
        if (!companyToken.isEmpty() && domain.contains(companyToken)) s += 60;
        if (local.equals("care") || local.equals("support")
                || local.equals("help") || local.equals("contact")
                || local.contains("customercare") || local.contains("customer.care")
                || local.contains("customersupport")) s += 35;
        else if (local.contains("care") || local.contains("support")
                || local.contains("help") || local.contains("contact")
                || local.contains("service")) s += 20;
        if (domain.endsWith("govin") || domain.endsWith("nicin")) s -= 15;
        return s;
    }
}
