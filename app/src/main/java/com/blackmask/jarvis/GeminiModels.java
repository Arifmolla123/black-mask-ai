package com.blackmask.jarvis;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dynamic Gemini model discovery (v4.9.82).
 *
 * Arif's key belongs to a NEW Google user: hardcoded
 * gemini-2.5-flash / gemini-2.5-flash-lite answer HTTP 404
 * "no longer available to new users", which killed song
 * recognition. Model names must never be trusted from code
 * again: ask Google which models THIS key may use
 * (GET /v1beta/models), rank them, cache the winner, and on a
 * 404 drop the dead model, rediscover and retry. Hardcoded
 * names below are only a last resort when discovery itself
 * cannot run (no net / list endpoint refused).
 *
 * Kinds: "song" (v4.9.82) and "vision" (v4.9.87, screen seeing).
 * Text chat, Live, screen-text reader, email and brain keep
 * their existing model paths untouched.
 * Blocking network calls - background threads only.
 */
public class GeminiModels {

    private static final String PREFS = "jarvis";
    private static final long LIST_TTL_MS = 24L * 60 * 60 * 1000;
    private static final long DEAD_TTL_MS = 7L * 24 * 60 * 60 * 1000;

    // Last-resort names, current generation first. Only used when
    // discovery fails; a successful list is the sole authority.
    private static final String[] SONG_FALLBACK = {
            "gemini-3.5-flash", "gemini-3.1-flash", "gemini-3-flash",
            "gemini-3.5-flash-lite", "gemini-3.1-flash-lite",
            "gemini-2.5-flash", "gemini-2.5-flash-lite"};

    /** Ranked candidate models for this key + kind, best first.
     * Cached winner first, then the discovered list ranked, or
     * hardcoded fallbacks when discovery could not run. */
    public static List<String> candidates(Context ctx, String key, String kind) {
        List<String> discovered = discoveredModels(ctx, key, false);
        return buildCandidates(ctx, kind, discovered);
    }

    /** Force a fresh discovery (after a 404) and rebuild. */
    public static List<String> rediscover(Context ctx, String key, String kind) {
        List<String> discovered = discoveredModels(ctx, key, true);
        return buildCandidates(ctx, kind, discovered);
    }

    private static List<String> buildCandidates(Context ctx, String kind,
                                                List<String> discovered) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> dead = deadSet(p, kind);
        List<String> out = new ArrayList<>();
        String good = p.getString(kind + "_model", "");
        boolean haveList = discovered != null && !discovered.isEmpty();
        if (!good.isEmpty() && !dead.contains(good)
                && (!haveList || discovered.contains(good))) {
            out.add(good);
        }
        if (haveList) {
            List<String> ranked = rank(discovered, true); // non-lite flash first: lite may reject audio/image
            for (String m : ranked) {
                if (!dead.contains(m) && !out.contains(m)) out.add(m);
                if (out.size() >= 8) break;
            }
            // A successful list is the authority: never append
            // hardcoded names Google did not offer this key -
            // those are exactly the ones that 404.
            return out;
        }
        String[] fb = SONG_FALLBACK;
        for (String m : fb) {
            if (!dead.contains(m) && !out.contains(m)) out.add(m);
        }
        return out;
    }

    /** Remember the model that just worked for this kind. */
    public static void markGood(Context ctx, String kind, String model) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(kind + "_model", model).apply();
    }

    /** A model answered 404 / rejected this kind of input: never
     * offer it again for this kind (for a week), and forget it
     * as the cached winner. */
    public static void markDead(Context ctx, String kind, String model) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> dead = deadSet(p, kind);
        dead.add(model);
        SharedPreferences.Editor e = p.edit()
                .putString("dead_" + kind + "_models", join(dead))
                .putLong("dead_" + kind + "_time", System.currentTimeMillis());
        if (model.equals(p.getString(kind + "_model", ""))) {
            e.remove(kind + "_model");
        }
        e.apply();
    }

    private static Set<String> deadSet(SharedPreferences p, String kind) {
        Set<String> out = new HashSet<>();
        long t = p.getLong("dead_" + kind + "_time", 0);
        if (System.currentTimeMillis() - t > DEAD_TTL_MS) return out;
        String s = p.getString("dead_" + kind + "_models", "");
        for (String m : s.split(",")) {
            if (!m.trim().isEmpty()) out.add(m.trim());
        }
        return out;
    }

    private static String join(Set<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String m : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(m);
        }
        return sb.toString();
    }

    /**
     * Models this key may call with generateContent, from
     * GET /v1beta/models (header auth - new AQ. keys are refused
     * as ?key= on some endpoints). Cached 24h in prefs; null when
     * discovery could not run at all.
     */
    private static synchronized List<String> discoveredModels(
            Context ctx, String key, boolean force) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long t = p.getLong("models_list_time", 0);
        String cached = p.getString("models_list", "");
        if (!force && !cached.isEmpty()
                && System.currentTimeMillis() - t < LIST_TTL_MS) {
            List<String> out = new ArrayList<>();
            for (String m : cached.split(",")) {
                if (!m.trim().isEmpty()) out.add(m.trim());
            }
            if (!out.isEmpty()) return out;
        }
        if (key == null || key.trim().isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://generativelanguage.googleapis.com"
                    + "/v1beta/models?pageSize=200");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("x-goog-api-key", key.trim());
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            if (conn.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONArray models = new JSONObject(sb.toString())
                    .optJSONArray("models");
            if (models == null) return null;
            List<String> out = new ArrayList<>();
            for (int i = 0; i < models.length(); i++) {
                JSONObject m = models.optJSONObject(i);
                if (m == null) continue;
                String name = m.optString("name", "");
                if (name.startsWith("models/")) name = name.substring(7);
                if (name.isEmpty()) continue;
                JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                boolean gen = false;
                if (methods != null) {
                    for (int j = 0; j < methods.length(); j++) {
                        if ("generateContent".equals(methods.optString(j))) {
                            gen = true;
                            break;
                        }
                    }
                }
                if (gen) out.add(name);
            }
            if (out.isEmpty()) return null;
            StringBuilder joined = new StringBuilder();
            for (String m : out) {
                if (joined.length() > 0) joined.append(',');
                joined.append(m);
            }
            p.edit().putString("models_list", joined.toString())
                    .putLong("models_list_time", System.currentTimeMillis())
                    .apply();
            return out;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Rank usable chat models, newest first. Excludes embedding /
     * image / video / TTS / live-only models. For audio, non-lite
     * flash wins (lite may reject audio). */
    static List<String> rank(List<String> models, boolean audio) {
        List<String> usable = new ArrayList<>();
        for (String m : models) {
            if (usable(m)) usable.add(m);
        }
        Collections.sort(usable, (a, b) ->
                Integer.compare(score(b, audio), score(a, audio)));
        return usable;
    }

    private static boolean usable(String name) {
        String n = name.toLowerCase(Locale.ENGLISH);
        if (!n.startsWith("gemini-")) return false;
        String[] banned = {"embedding", "imagen", "veo", "tts", "live",
                "native-audio", "image", "computer-use", "robotics",
                "deep-research", "lyria", "banana", "aqa", "learnlm",
                "audio", "dialog", "thinking-exp"};
        for (String b : banned) {
            if (n.contains(b)) return false;
        }
        return n.contains("flash") || n.contains("pro");
    }

    private static final Pattern VERSION =
            Pattern.compile("gemini-(\\d+)(?:\\.(\\d+))?");

    static int score(String name, boolean audio) {
        String n = name.toLowerCase(Locale.ENGLISH);
        int s = 0;
        Matcher m = VERSION.matcher(n);
        if (m.find()) {
            int major = Integer.parseInt(m.group(1));
            int minor = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            s += major * 100 + minor * 10;
        }
        if (n.contains("flash")) s += 30;
        if (n.contains("pro")) s += audio ? 20 : 10;
        if (n.contains("lite")) s += audio ? -25 : 12;
        if (n.contains("preview")) s -= 8;
        if (n.contains("exp")) s -= 15;
        // Dated snapshots (…-09-2025) age out first.
        if (n.matches(".*-\\d{2}-\\d{4}.*") || n.matches(".*-\\d{4}.*")) s -= 4;
        return s;
    }
}
