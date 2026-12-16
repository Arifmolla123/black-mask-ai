package com.blackmask.jarvis;

import android.app.Notification;
import android.app.RemoteInput;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.Calendar;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Reads WhatsApp / Telegram / Messenger messages aloud (when the "Read
 * notifications aloud" toggle is on in Settings) and remembers the last
 * sender so the user can say "reply <text>".
 *
 * Auto-reply (v4.9.16-19, More Settings, below App Lock): when the toggle
 * is on, an incoming direct message gets an automatic reply, sent through
 * the notification's own reply button - the same official way a smartwatch
 * replies. No WhatsApp / Telegram login, no bot: it answers as the owner,
 * from the owner's own phone.
 *
 * Rules (v4.9.19), per sender per 30 minutes:
 * - At most 4 replies. The first 3 answer on the topic of the message
 *   (AI: Gemini key if saved, else the free keyless AI), in the same
 *   language the sender wrote in - no setting needed. The 4th reply
 *   closes the chat: "My owner is not here. I am AI."
 * - "Who are you?" (English, Bengali or Hindi, script or Roman letters)
 *   is answered with just "I am Black Mask AI." in that language.
 * - Per-app choice: WhatsApp, Telegram, Messenger, Instagram and
 *   Facebook can each be switched on or off in More Settings.
 * - Schedule: it can be limited to set hours (e.g. only at night).
 * - The owner can write his own reply text, and choose to always use
 *   it instead of the AI replies.
 * - Groups: off by default; the owner picks which groups get replies
 *   (only groups seen in notifications can be listed).
 * - Contacts: once the owner picks contacts, only those contacts get
 *   replies - plus unknown numbers, if that box is ticked. Matching is
 *   by number as well as by name (v4.9.20): the name the picker stored
 *   and the name WhatsApp shows can differ, but the number is the same.
 * - Diagnosis (v4.9.20): the last message the service saw, and why it
 *   was answered or skipped, are shown in More Settings, so a missing
 *   reply can be traced without guessing.
 * - It never answers the owner's own messages: the same words are
 *   never answered twice within a minute (WhatsApp re-posts its
 *   notifications, and the owner's sent messages show up as
 *   notifications too), and it stays quiet while the owner is online
 *   in a chat app himself (the accessibility service remembers when a
 *   chat app was last on screen - needs auto-tap on).
 * - v4.9.55 duplicate fix: summary notifications are ignored, the
 *   reply slot is reserved atomically before the AI call (parallel
 *   threads used to all reply to one message), MessagingStyle
 *   timestamps and a text hash dedupe re-posts, our own last reply
 *   is recognised as an echo, and replies to one sender keep a 15s
 *   gap. Photo/sticker/gif/video/voice messages are detected; a
 *   notification picture + saved Gemini key is actually seen by the
 *   AI, other media is acknowledged without pretending. Emoji reach
 *   the AI and it may answer with fitting emoji.
 * - v4.9.56 owner presence + language + smarter answers: if the
 *   owner's own message shows in the conversation (he replied from
 *   the notification shade or outside WhatsApp), or he taps/swipes
 *   the chat notification himself, the AI stays quiet in that chat
 *   for 10 / 5 minutes. Every reply also waits ~10s before sending
 *   and re-checks, so a reply the owner sends in that window wins.
 *   Replies mirror the sender's exact language AND script (Hinglish
 *   stays Roman Hindi, Banglish stays Roman Bengali, Urdu, English,
 *   mixed - all mirrored), use the last few messages as context,
 *   and answer any question properly, not just small talk.
 * - Group messages are skipped unless group replies are on and the
 *   group is picked. If the AI cannot be reached, the fixed away-line
 *   (or the owner's own reply text) is sent instead, in the sender's
 *   language.
 *
 * The user must also enable notification access once:
 * Settings -> Notifications -> Notification access -> Black Mask AI.
 */
public class BlackMaskNotificationService extends NotificationListenerService {

    /** Fixed lines, one set per language: 0=English, 1=Bengali, 2=Hindi. */
    private static final String[] AWAY_TEXT = {
            "I am Black Mask AI — my owner is not online right now.",
            "আমি Black Mask AI — আমার মালিক এখন অনলাইনে নেই।",
            "मैं Black Mask AI हूँ — मेरा मालिक अभी ऑनलाइन नहीं है।"};
    private static final String[] WHO_TEXT = {
            "I am Black Mask AI.",
            "আমি Black Mask AI।",
            "मैं Black Mask AI हूँ।"};
    private static final String[] CLOSING_TEXT = {
            "My owner is not here. I am AI.",
            "আমার মালিক নেই, আমি AI।",
            "मेरा मालिक नहीं है, मैं AI हूँ।"};
    private static final long REPLY_COOLDOWN_MS = 30 * 60 * 1000;
    private static final int MAX_REPLIES_PER_WINDOW = 4;
    /** Same words answered twice within this long = one re-posted
     * notification, not a new message. */
    private static final long DEDUPE_MS = 60 * 1000;
    /** The owner was in a chat app this recently: he is online himself.
     * v4.9.56: widened 30s -> 60s. */
    private static final long ONLINE_MS = 60 * 1000;
    /** Owner's own message seen in a chat: AI quiet there this long. */
    private static final long OWNER_SELF_MS = 10 * 60 * 1000;
    /** Owner tapped/swiped the chat notification: AI quiet this long. */
    private static final long OWNER_TOUCH_MS = 5 * 60 * 1000;
    /** Wait before actually sending, then re-check owner presence, so
     * a reply the owner sends himself in this window wins (v4.9.56). */
    private static final long PRESEND_WAIT_MS = 10 * 1000;
    /** Minimum gap between two replies to the same sender (v4.9.55). */
    private static final long REPLY_GAP_MS = 15 * 1000;
    /** Longest a reply thread waits out the gap before giving up. */
    private static final long GAP_WAIT_MAX_MS = 75 * 1000;

    /** Guards the per-sender counter/dedupe state (v4.9.55). Every
     * notification spawns its own thread, and the old code read the
     * count, then wrote it back only AFTER the slow AI call - so 3-4
     * parallel threads all saw count 0 and all replied to one message
     * (and the 4-per-30-min cap burst to 11+ once). Now a reply slot
     * is reserved atomically under this lock BEFORE the AI is asked. */
    private static final Object REPLY_LOCK = new Object();

    /** Cached contact names/numbers for the contact filter (10 min). */
    private static Set<String> cachedNames = null;
    private static Set<String> cachedNumbers = null;
    private static long cachedAt = 0;

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg != null && pkg.equals(getPackageName())) return;
        SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        CharSequence title = n.extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = n.extras.getCharSequence(Notification.EXTRA_TEXT);
        if (title == null || text == null) return;
        String sender = title.toString().trim();
        String msg = text.toString().trim();
        if (sender.isEmpty() || msg.isEmpty()) return;
        if (sender.contains("Black Mask")) return;
        // All-message summary (v4.9.74): record today's incoming
        // notifications from every app (not our own / system, not
        // group summaries or ongoing players). OTP/bank/password
        // text is hidden inside BrainStrong, never stored.
        boolean groupSummary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
        boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
        if (!groupSummary && !ongoing) {
            BrainStrong.recordMessage(this, pkg, sender, msg);
        }
        if (!isChatPkg(pkg)) return;
        // Remember the last message seen, so the owner can check in
        // More Settings whether the app saw a message at all (v4.9.20:
        // this is the first thing to look at when a reply is missing).
        String seenText = sender + ": " + (msg.length() > 40 ? msg.substring(0, 40) + "…" : msg);
        p.edit().putString("autoreply_last_seen", seenText)
                .putLong("autoreply_last_seen_at", System.currentTimeMillis()).apply();
        // Day plan (v4.9.73): today's message count + sender names
        // only - never the message text.
        BrainAdvance.noteMessageSender(this, sender);
        // Remember groups we have seen, so the group picker can list them.
        CharSequence conv = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        if (conv != null) {
            String g = normalizeGroupName(conv.toString());
            if (!g.isEmpty()) {
                Set<String> seen = new HashSet<>(p.getStringSet("autoreply_groups_seen", new HashSet<>()));
                if (seen.add(g)) {
                    p.edit().putStringSet("autoreply_groups_seen", seen).apply();
                }
            }
        }
        // v4.9.56: the newest message in this conversation is the
        // OWNER's own (he replied from the shade / outside the app):
        // mark the chat owner-active and never answer over him. Our
        // own AI reply also shows up as a self message - that one is
        // recognised by its text and does NOT count as the owner.
        CharSequence convTitle = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        String convKey = convKey(pkg, sender,
                convTitle != null ? convTitle.toString().trim() : null);
        String selfText = selfMessageText(n);
        if (selfText != null) {
            String lastReply = p.getString(convKey + "_lastreply", "");
            String pendingReply = p.getString(convKey + "_pendingreply", "");
            if ((!lastReply.isEmpty()
                    && normalizeText(selfText).equals(normalizeText(lastReply)))
                    || (!pendingReply.isEmpty()
                    && normalizeText(selfText).equals(normalizeText(pendingReply)))) {
                noteCheck(p, "echo");
            } else {
                markOwner(p, convKey, OWNER_SELF_MS);
                noteCheck(p, "owner");
            }
            return;
        }
        if (p.getBoolean("read_notif", false)) {
            p.edit().putString("last_notif_sender", sender).putString("last_notif_text", msg).apply();
            JarvisService.speakText(this, sender + " বলছে: " + msg);
        }
        if (p.getBoolean("autoreply_on", false) && isAppEnabled(p, pkg)) {
            // The smart reply needs the network: never on this thread.
            new Thread(() -> autoReply(n, p, pkg, sender, msg)).start();
        }
    }

    /** Is auto-reply switched on for this app? */
    private static boolean isAppEnabled(SharedPreferences p, String pkg) {
        if ("com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg)) {
            return p.getBoolean("autoreply_app_whatsapp", true);
        }
        if ("org.telegram.messenger".equals(pkg)) {
            return p.getBoolean("autoreply_app_telegram", true);
        }
        if ("com.facebook.orca".equals(pkg)) {
            return p.getBoolean("autoreply_app_messenger", true);
        }
        if ("com.instagram.android".equals(pkg)) {
            return p.getBoolean("autoreply_app_instagram", true);
        }
        if ("com.facebook.katana".equals(pkg)) {
            return p.getBoolean("autoreply_app_facebook", true);
        }
        return false;
    }

    private static boolean isChatPkg(String pkg) {
        return "com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg)
                || "org.telegram.messenger".equals(pkg)
                || "com.facebook.orca".equals(pkg)
                || "com.instagram.android".equals(pkg)
                || "com.facebook.katana".equals(pkg);
    }

    /** Per-conversation prefs key - the same formula autoReply uses,
     * so owner-presence marks land on the chat they belong to. */
    private static String convKey(String pkg, String sender, String groupName) {
        return "autoreply_" + (pkg + "|" + (groupName != null
                ? "g|" + normalizeGroupName(groupName) : sender)).hashCode();
    }

    /** Mark a conversation owner-active: no AI replies there until
     * the time runs out (v4.9.56). */
    private static void markOwner(SharedPreferences p, String key, long quietMs) {
        try {
            p.edit().putLong(key + "_owneruntil",
                    System.currentTimeMillis() + quietMs).apply();
        } catch (Exception ignored) {}
    }

    private static boolean ownerActive(SharedPreferences p, String key) {
        return System.currentTimeMillis() < p.getLong(key + "_owneruntil", 0);
    }

    /** Is this MessagingStyle message the owner's own? WhatsApp /
     * Telegram / Messenger leave the sender empty (or "You") for own
     * messages in the notification. */
    private static boolean isSelfBundle(Bundle b, String selfName) {
        try {
            CharSequence sender = b.getCharSequence("sender");
            if (sender == null || sender.toString().trim().isEmpty()) return true;
            String name = sender.toString().trim();
            if (name.equalsIgnoreCase("you")) return true;
            return selfName != null && name.equalsIgnoreCase(selfName.trim());
        } catch (Exception e) {
            return false;
        }
    }

    /** Text of the newest message if it is the owner's own, else
     * null (v4.9.56). Null also when the app sends no MessagingStyle
     * messages - then self-detection simply cannot see it. */
    private static String selfMessageText(Notification n) {
        try {
            Parcelable[] msgs = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (msgs == null || msgs.length == 0) return null;
            Object last = msgs[msgs.length - 1];
            if (!(last instanceof Bundle)) return null;
            Bundle b = (Bundle) last;
            CharSequence selfName = n.extras.getCharSequence("android.selfDisplayName");
            if (!isSelfBundle(b, selfName != null ? selfName.toString() : null)) return null;
            CharSequence text = b.getCharSequence("text");
            return text != null ? text.toString() : "";
        } catch (Exception e) {
            return null;
        }
    }

    /** The last few messages of the conversation, oldest first, as
     * "Them: ..." / "You: ..." lines for AI context (v4.9.56).
     * Capped hard: the free AI is called with a GET URL. */
    private static String conversationContext(Notification n, String body) {
        try {
            Parcelable[] msgs = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (msgs == null || msgs.length == 0) return "";
            CharSequence selfNameCs = n.extras.getCharSequence("android.selfDisplayName");
            String selfName = selfNameCs != null ? selfNameCs.toString() : null;
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, msgs.length - 6);
            for (int i = from; i < msgs.length; i++) {
                if (!(msgs[i] instanceof Bundle)) continue;
                Bundle b = (Bundle) msgs[i];
                CharSequence text = b.getCharSequence("text");
                if (text == null) continue;
                String t = text.toString().trim();
                if (t.isEmpty()) continue;
                // The newest message is the one being answered.
                if (i == msgs.length - 1 && normalizeText(t).equals(normalizeText(body))) continue;
                if (t.length() > 160) t = t.substring(0, 160) + "…";
                sb.append(isSelfBundle(b, selfName) ? "You: " : "Them: ").append(t).append("\n");
                if (sb.length() > 700) break;
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** The owner tapped or swiped a chat notification himself: he is
     * handling that chat, so the AI stays quiet there for 5 minutes
     * (v4.9.56). Only user-driven removals count - app-cancelled
     * updates (new message arriving, our own reply) must not
     * suppress anything. Reason codes: 1=click, 2=user swipe,
     * 3=clear-all; app cancels are 8/9 and are ignored here. */
    @Override
    public void onNotificationRemoved(StatusBarNotification sbn,
            RankingMap rankingMap, int reason) {
        try {
            if (sbn == null) return;
            if (reason != REASON_CLICK && reason != REASON_CANCEL
                    && reason != REASON_CANCEL_ALL) return;
            String pkg = sbn.getPackageName();
            if (!isChatPkg(pkg)) return;
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null) return;
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            CharSequence title = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            if (title == null) return;
            CharSequence conv = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            String key = convKey(pkg, title.toString().trim(),
                    conv != null ? conv.toString().trim() : null);
            markOwner(getSharedPreferences("jarvis", MODE_PRIVATE), key, OWNER_TOUCH_MS);
        } catch (Exception ignored) {}
    }

    /** Inside the set hours? Off means any time. Handles overnight
     * windows (e.g. 22:00-07:00). */
    private static boolean inSchedule(SharedPreferences p) {
        if (!p.getBoolean("autoreply_sched_on", false)) return true;
        int start = p.getInt("autoreply_sched_start", 22 * 60);
        int end = p.getInt("autoreply_sched_end", 7 * 60);
        Calendar c = Calendar.getInstance();
        int now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        if (start <= end) return now >= start && now < end;
        return now >= start || now < end;
    }

    /** WhatsApp sometimes titles a group notification with the unread
     * count, e.g. "ONLY FOR DEVLOPER (2 messages)" - the same group
     * then looks like three different groups, and only the ticked
     * variant gets replies. Strip a trailing "(...digits...)" so one
     * group is one group. (v4.9.21) */
    public static String normalizeGroupName(String g) {
        if (g == null) return "";
        g = g.trim();
        if (g.endsWith(")")) {
            int open = g.lastIndexOf('(');
            if (open > 0) {
                String inside = g.substring(open + 1, g.length() - 1);
                boolean hasDigit = false;
                for (int i = 0; i < inside.length(); i++) {
                    char c = inside.charAt(i);
                    if ((c >= '0' && c <= '9') || (c >= '\u09E6' && c <= '\u09EF')) {
                        hasDigit = true;
                        break;
                    }
                }
                if (hasDigit) g = g.substring(0, open).trim();
            }
        }
        return g;
    }

    /** Is this group in the picked set? Both sides are normalized,
     * so an old "(2 messages)" entry still matches. */
    private static boolean containsGroup(Set<String> groups, String name) {
        String n = normalizeGroupName(name);
        for (String g : groups) {
            if (normalizeGroupName(g).equals(n)) return true;
        }
        return false;
    }

    /** The owner's own reply text in the sender's language, if he
     * wrote one for it (v4.9.21): English, Bengali or Hindi. Falls
     * back to any reply he wrote, then to the old single text. */
    private static String customReplyForLang(SharedPreferences p, int lang) {
        String c = p.getString(lang == 1 ? "autoreply_custom_bn"
                : lang == 2 ? "autoreply_custom_hi" : "autoreply_custom_en", "").trim();
        if (!c.isEmpty()) return c;
        for (String key : new String[]{"autoreply_custom_en", "autoreply_custom_bn",
                "autoreply_custom_hi", "autoreply_custom_text"}) {
            String v = p.getString(key, "").trim();
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    /** The owner's own answer for this message, if it matches one of
     * his question-answer pairs (v4.9.22): the message contains the
     * question text (case-insensitive, extra spaces ignored). */
    private String qaReply(SharedPreferences p, String body) {
        Set<String> saved = p.getStringSet("autoreply_qa", null);
        if (saved == null || saved.isEmpty()) return null;
        String norm = normalizeText(body);
        for (String e : saved) {
            int nl = e.indexOf('\n');
            if (nl <= 0) continue;
            String q = normalizeText(e.substring(0, nl));
            if (!q.isEmpty() && norm.contains(q)) return e.substring(nl + 1).trim();
        }
        return null;
    }

    /** Lowercase, trimmed, single spaces - for matching messages
     * against the owner's questions. */
    private static String normalizeText(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ENGLISH).trim().replaceAll("\\s+", " ");
    }

    /** Remember why the last message was answered or skipped, so the
     * owner can see it in More Settings (v4.9.20). The code is mapped
     * to the owner's language there. */
    private static void noteCheck(SharedPreferences p, String code) {
        try {
            p.edit().putString("autoreply_last_check", code)
                    .putLong("autoreply_last_check_at", System.currentTimeMillis()).apply();
        } catch (Exception ignored) {}
    }

    /** One automatic reply to a direct message. See the class comment
     * for the full rules. v4.9.55: the reply slot is RESERVED under
     * REPLY_LOCK before the AI is asked, so parallel notification
     * threads can no longer all reply to one message or race past the
     * 4-per-30-min cap. */
    private void autoReply(Notification n, SharedPreferences p,
            String pkg, String sender, String msg) {
        try {
            // Summary notifications ("5 messages from 2 chats") are not
            // a message - never answer them (v4.9.55).
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) { noteCheck(p, "summary"); return; }
            if (msg.contains("Black Mask AI")) { noteCheck(p, "echo"); return; } // our own echo
            if (!inSchedule(p)) { noteCheck(p, "schedule"); return; }
            CharSequence conv = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            boolean isGroup = conv != null;
            String groupName = isGroup ? conv.toString().trim() : null;
            if (isGroup) {
                if (!p.getBoolean("autoreply_groups_on", false)) { noteCheck(p, "group"); return; }
                Set<String> groups = p.getStringSet("autoreply_groups", null);
                if (groups == null || !containsGroup(groups, groupName)) { noteCheck(p, "group"); return; }
            }
            // The owner is online in a chat app himself: stay quiet,
            // he can answer himself. Only the first 30 seconds after
            // he leaves count as online (v4.9.24: was 1 minute). The
            // reason names the app and when he was last in it, so the
            // owner can see exactly why no reply went.
            long chatFg = p.getLong("chat_fg_time", 0);
            if (System.currentTimeMillis() - chatFg < ONLINE_MS) {
                noteCheck(p, "online:" + p.getString("chat_fg_pkg", "com.whatsapp") + ":" + chatFg);
                return;
            }
            // Contact filter: only active once the owner picks contacts.
            if (!isGroup) {
                Set<String> selected = p.getStringSet("autoreply_contacts", null);
                if (selected != null && !selected.isEmpty() && contactsAvailable()) {
                    boolean isSel = isSelectedSender(sender, selected);
                    boolean isUnknown = !isKnownSender(sender);
                    boolean unknownOn = p.getBoolean("autoreply_unknown_on", true);
                    if (!isSel && !(isUnknown && unknownOn)) { noteCheck(p, "not-selected"); return; }
                }
            }
            // Group messages arrive as "SenderName: message".
            String body = msg;
            if (isGroup) {
                int colon = msg.indexOf(": ");
                if (colon > 0) body = msg.substring(colon + 2).trim();
                if (body.isEmpty()) body = msg;
            }
            // Photo / sticker / emoji handling (v4.9.55).
            MediaInfo media = mediaInfo(n, body);
            int lang = detectReplyLang(body);
            if (lang == 0 && media.kind != null && !hasBnHiScript(body)
                    && normalizeText(body).split(" ").length <= 4) {
                // A bare "📷 Photo" label says nothing about the
                // sender's language - use the owner's chosen language.
                lang = CommandEngine.getPreferredLang(this);
            } else if (lang == 0 && !hasAnyLetter(body)) {
                // Emoji-only message: same fallback.
                lang = CommandEngine.getPreferredLang(this);
            }
            String key = convKey(pkg, sender, isGroup ? groupName : null);
            // The owner himself is active in this chat (he replied
            // from outside the app, or tapped its notification):
            // never answer over him (v4.9.56).
            if (ownerActive(p, key)) { noteCheck(p, "owner"); return; }
            int hash = (normalizeText(msg) + "|" + (media.kind == null ? "" : media.kind)).hashCode();

            // Reserve one reply slot atomically. Waits out the 15s gap
            // (outside the lock) instead of dropping a genuine second
            // message, then re-checks every guard.
            int countAtReserve = 0;
            long prevReplyAt = 0;
            long waitDeadline = System.currentTimeMillis() + GAP_WAIT_MAX_MS;
            while (true) {
                long waitMs = 0;
                synchronized (REPLY_LOCK) {
                    long now = System.currentTimeMillis();
                    if (ownerActive(p, key)) { noteCheck(p, "owner"); return; }
                    // Our own last reply coming back as a notification.
                    String lastReply = p.getString(key + "_lastreply", "");
                    if (!lastReply.isEmpty()
                            && normalizeText(msg).equals(normalizeText(lastReply))) {
                        noteCheck(p, "echo");
                        return;
                    }
                    long storedMsgTime = p.getLong(key + "_lastmsgtime", 0);
                    boolean sameHash = hash == p.getInt(key + "_hash", 0)
                            && !p.getString(key + "_lastmsg", "").isEmpty();
                    // MessagingStyle timestamp: a re-post carries the
                    // same (or older) timestamp as the message already
                    // answered - not a new message.
                    if (media.msgTime > 0 && storedMsgTime > 0
                            && (media.msgTime < storedMsgTime
                            || (media.msgTime == storedMsgTime && sameHash))) {
                        noteCheck(p, "dedupe");
                        return;
                    }
                    // Same words within a minute: a re-posted
                    // notification (or the owner's own sent message).
                    // A genuinely newer message timestamp overrides it.
                    if (sameHash && now - p.getLong(key + "_lastat", 0) < DEDUPE_MS
                            && !(media.msgTime > storedMsgTime && media.msgTime > 0)) {
                        noteCheck(p, "dedupe");
                        return;
                    }
                    long windowStart = p.getLong(key + "_window", 0);
                    int count = p.getInt(key + "_count", 0);
                    if (now - windowStart >= REPLY_COOLDOWN_MS) {
                        windowStart = now;
                        count = 0;
                    }
                    if (count >= MAX_REPLIES_PER_WINDOW) { noteCheck(p, "cap"); return; }
                    prevReplyAt = p.getLong(key + "_lastreplyat", 0);
                    long gapWait = prevReplyAt + REPLY_GAP_MS - now;
                    if (gapWait > 0 && now < waitDeadline) {
                        waitMs = gapWait;
                    } else if (gapWait > 0) {
                        noteCheck(p, "gap");
                        return;
                    } else {
                        // Reserve NOW, before the slow AI call.
                        countAtReserve = count;
                        p.edit().putLong(key + "_window", windowStart)
                                .putInt(key + "_count", count + 1)
                                .putString(key + "_lastmsg", msg)
                                .putInt(key + "_hash", hash)
                                .putLong(key + "_lastat", now)
                                .putLong(key + "_lastreplyat", now)
                                .putLong(key + "_lastmsgtime",
                                        Math.max(storedMsgTime, media.msgTime))
                                .apply();
                    }
                }
                if (waitMs <= 0) break;
                try { Thread.sleep(Math.min(waitMs, 5000)); } catch (Exception ignored) {}
            }

            String custom = customReplyForLang(p, lang);
            boolean useCustom = p.getBoolean("autoreply_custom_use", false) && !custom.isEmpty();
            String reply;
            String qa = media.kind == null ? qaReply(p, body) : null;
            if (qa != null) {
                reply = qa; // the owner's own answer for this question
            } else if (media.kind == null && isWhoAreYou(body)) {
                reply = WHO_TEXT[lang];
            } else if (countAtReserve >= MAX_REPLIES_PER_WINDOW - 1) {
                reply = CLOSING_TEXT[lang]; // 4th reply: close the chat
            } else if (useCustom) {
                reply = custom;
            } else {
                boolean ownerLangFallback = (media.kind != null && !hasBnHiScript(body)
                        && normalizeText(body).split(" ").length <= 4)
                        || !hasAnyLetter(body);
                reply = smartReply(body, lang, media,
                        conversationContext(n, body), ownerLangFallback);
                if (reply == null) reply = custom.isEmpty() ? AWAY_TEXT[lang] : custom;
            }
            // v4.9.56: wait ~10s before sending, then re-check. If
            // the owner replied himself in this window (from the
            // shade / outside the app), his reply wins and the AI
            // sends nothing - the reserved slot is given back.
            synchronized (REPLY_LOCK) {
                p.edit().putString(key + "_pendingreply", reply).apply();
            }
            try { Thread.sleep(PRESEND_WAIT_MS); } catch (Exception ignored) {}
            if (ownerActive(p, key)) {
                rollbackSlot(p, key, prevReplyAt);
                clearPending(p, key);
                noteCheck(p, "owner");
                return;
            }
            // The owner may have come online while we waited / asked
            // the AI: stay quiet and give the slot back.
            long chatFg2 = p.getLong("chat_fg_time", 0);
            if (System.currentTimeMillis() - chatFg2 < ONLINE_MS) {
                rollbackSlot(p, key, prevReplyAt);
                clearPending(p, key);
                noteCheck(p, "online:" + p.getString("chat_fg_pkg", "com.whatsapp") + ":" + chatFg2);
                return;
            }
            if (!sendReply(n, reply)) {
                rollbackSlot(p, key, prevReplyAt);
                clearPending(p, key);
                noteCheck(p, "no-button");
                return;
            }
            synchronized (REPLY_LOCK) {
                p.edit().putString(key + "_lastreply", reply)
                        .remove(key + "_pendingreply").apply();
            }
            noteCheck(p, "replied:" + sender);
        } catch (Exception ignored) {}
    }

    /** Give a reserved reply slot back (no reply button, or the owner
     * came online): the cap counts replies actually sent. */
    private static void clearPending(SharedPreferences p, String key) {
        synchronized (REPLY_LOCK) {
            p.edit().remove(key + "_pendingreply").apply();
        }
    }

    private static void rollbackSlot(SharedPreferences p, String key, long prevReplyAt) {
        synchronized (REPLY_LOCK) {
            int count = p.getInt(key + "_count", 0);
            p.edit().putInt(key + "_count", Math.max(0, count - 1))
                    .putLong(key + "_lastreplyat", prevReplyAt)
                    .apply();
        }
    }

    private static boolean hasBnHiScript(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\u0980' && c <= '\u09FF') || (c >= '\u0900' && c <= '\u097F')) return true;
        }
        return false;
    }

    private static boolean hasAnyLetter(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) return true;
        }
        return false;
    }

    /** What media (if any) this message carries (v4.9.55). */
    private static class MediaInfo {
        String kind;      // photo/sticker/gif/video/voice/audio/document/location, or null
        Bitmap bitmap;    // notification picture, when the app included one
        long msgTime;     // MessagingStyle timestamp of the latest message, or 0
    }

    /** Detect a photo/sticker/gif/video/voice message from the
     * notification: MessagingStyle mime type first, then the text
     * label WhatsApp/Telegram/Messenger show ("📷 Photo", "Sticker",
     * "sent a photo"...), in English, Bengali and Hindi. Also picks up
     * the BigPictureStyle bitmap and the latest message timestamp. */
    private static MediaInfo mediaInfo(Notification n, String body) {
        MediaInfo mi = new MediaInfo();
        try {
            Bundle ex = n.extras;
            Object pic = ex.get(Notification.EXTRA_PICTURE);
            if (pic instanceof Bitmap) mi.bitmap = (Bitmap) pic;
            Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (msgs != null && msgs.length > 0) {
                Object last = msgs[msgs.length - 1];
                if (last instanceof Bundle) {
                    Bundle b = (Bundle) last;
                    mi.msgTime = b.getLong("timestamp", 0);
                    String mime = b.getString("type");
                    if (mime != null) {
                        String m = mime.toLowerCase(Locale.ENGLISH);
                        if (m.equals("image/webp")) mi.kind = "sticker";
                        else if (m.startsWith("image/")) mi.kind = "photo";
                        else if (m.startsWith("video/")) mi.kind = "video";
                        else if (m.startsWith("audio/")) mi.kind = "voice";
                        else if (m.startsWith("application/")) mi.kind = "document";
                    }
                }
            }
        } catch (Exception ignored) {}
        if (mi.kind == null) mi.kind = mediaKindFromText(body);
        if (mi.kind == null && mi.bitmap != null) mi.kind = "photo";
        return mi;
    }

    /** Media kind from the notification text label, or null for a
     * plain text message. Anchored to label shapes so an ordinary
     * sentence containing the word "photo" is not misread. */
    private static String mediaKindFromText(String body) {
        if (body == null) return null;
        String s = body.trim();
        String low = s.toLowerCase(Locale.ENGLISH);
        // Messenger style: "sent a photo." / "sent a sticker." ...
        if (low.contains("sent a sticker")) return "sticker";
        if (low.contains("sent a photo") || low.contains("sent an image")) return "photo";
        if (low.contains("sent a gif")) return "gif";
        if (low.contains("sent a video")) return "video";
        if (low.contains("sent a voice")) return "voice";
        if (low.contains("sent a location")) return "location";
        if (low.contains("sent an attachment") || low.contains("sent a file")) return "document";
        // Emoji-led labels: "📷 Photo", "🎥 Video", "🎤 Voice message"...
        if (s.startsWith("📷") || s.startsWith("📸") || s.startsWith("🖼")) return "photo";
        if (s.startsWith("🎥") || s.startsWith("📹") || s.startsWith("🎬")) return "video";
        if (s.startsWith("🎤")) return "voice";
        if (s.startsWith("🎵") || s.startsWith("🎧") || s.startsWith("🎶")) return "audio";
        if (s.startsWith("📄") || s.startsWith("📎") || s.startsWith("📁")) return "document";
        if (s.startsWith("📍")) return "location";
        if (s.startsWith("🎞")) return "gif";
        // Bare labels (Telegram / WhatsApp without emoji), en/bn/hi.
        String[][] labels = {
                {"sticker", "স্টিকার", "स्टिकर"},
                {"photo", "ছবি", "फ़ोटो", "फोटो"},
                {"gif", "জিফ"},
                {"voice message", "ভয়েস মেসেজ", "वॉइस मैसेज", "वॉयस मैसेज"},
                {"video message", "video", "ভিডিও", "वीडियो"},
                {"audio", "অডিও", "ऑडियो"},
                {"document", "ডকুমেন্ট", "दस्तावेज़", "दस्तावेज"},
                {"location", "লোকেশন", "लोकेशन"},
        };
        String[] kinds = {"sticker", "photo", "gif", "voice", "video", "audio", "document", "location"};
        for (int i = 0; i < labels.length; i++) {
            for (String label : labels[i]) {
                if (low.equals(label) || low.startsWith(label + " ")
                        || low.startsWith(label + "•") || low.startsWith(label + "(")
                        || low.startsWith(label + ":")) {
                    return kinds[i];
                }
            }
        }
        return null;
    }

    /** Answer the message like a smart assistant (v4.9.56): mirror
     * the sender's exact language AND script - Hinglish stays Roman
     * Hindi, Banglish stays Roman Bengali, Bengali/Devanagari/Urdu/
     * English/mixed all mirrored, never translated into another
     * script. Any question gets a real answer, with the last few
     * messages as context. Only a bare media label or an emoji-only
     * message (no language to mirror) falls back to the owner's
     * chosen language. Emoji are passed through and explained; a
     * photo with a notification picture + a saved Gemini key is
     * actually SEEN (v4.9.55); other media is acknowledged without
     * pretending to see/hear it. Returns null when the AI cannot be
     * reached. */
    private String smartReply(String msg, int lang, MediaInfo media,
            String context, boolean ownerLangFallback) {
        try {
            String langName = lang == 1 ? "Bengali (Bengali script)"
                    : lang == 2 ? "Hindi (Devanagari script)" : "English";
            String languageRule = ownerLangFallback
                    ? "Reply in " + langName + ". "
                    : "First detect the language AND script of the sender's latest message, "
                    + "then reply in EXACTLY that language and script, with the same style, "
                    + "formality and slang level. Examples: Hinglish (Hindi in Roman letters) "
                    + "-> reply in Roman Hindi; Banglish (Bengali in Roman letters) -> reply in "
                    + "Roman Bengali; Bengali script -> Bengali script; Devanagari -> Devanagari; "
                    + "Urdu script -> Urdu; English -> English; a mix of languages -> the same mix. "
                    + "Never translate the reply into a different language or script. ";
            String base = "You are Black Mask AI, a smart and helpful AI assistant replying in a chat "
                    + "for your owner, who is not online right now. "
                    + languageRule
                    + "Answer ANY question the sender asks - general knowledge, maths, advice, "
                    + "explanations, anything - with a real, correct, helpful answer: direct answer "
                    + "first, then a short explanation if needed. Keep the length natural for chat: "
                    + "short for small talk, up to 4-5 lines for a real question, never an essay. "
                    + "Use the recent conversation below for context when it helps. "
                    + "Do not pretend to be the owner. Do not make promises for the owner. "
                    + "Do not ask for personal details. If asked about yourself, you are Black Mask AI. "
                    + "The message may contain emoji - understand what the emoji mean and how the "
                    + "sender feels, and you may use 1-2 fitting emoji in your reply. ";
            String ctxBlock = (context == null || context.isEmpty()) ? ""
                    : "Recent conversation (Them = sender, You = owner/AI):\n" + context + "\n";
            String out = null;
            if (media != null && media.kind != null && media.bitmap != null
                    && CommandEngine.hasGeminiKey(this)) {
                // A real picture we can look at.
                String prompt = base + ctxBlock
                        + "The sender sent the attached " + media.kind + ". Look at it and react to what it actually shows, naturally and warmly. "
                        + "Mention one real detail from it so the sender knows it was seen, and say your owner will see it when he is back. "
                        + "Notification text: \"" + msg + "\"";
                out = CommandEngine.aiImageReply(this, media.bitmap, prompt);
            }
            if (out == null) {
                String prompt;
                if (media != null && media.kind != null) {
                    // No picture to look at (sticker content, voice,
                    // video, or no Gemini key): acknowledge honestly.
                    prompt = base + ctxBlock
                            + "[The sender sent a " + media.kind + ". You cannot see or hear it. "
                            + "Acknowledge the " + media.kind + " warmly in one short line and say your owner will see it when he is back. "
                            + "Do NOT describe or guess what it shows.] "
                            + "Notification text: \"" + msg + "\"";
                } else {
                    prompt = base + ctxBlock
                            + "Sender's latest message: \"" + msg + "\"";
                }
                out = CommandEngine.aiChatReply(this, prompt);
            }
            if (out == null) return null;
            out = out.trim().replaceAll("^[\"\u201C\u201D]+|[\"\u201C\u201D]+$", "").trim();
            if (out.isEmpty()) return null;
            if (out.length() > 700) {
                int cut = out.lastIndexOf(' ', 700);
                out = out.substring(0, cut > 400 ? cut : 700).trim() + "…";
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Which language did the sender write in? 0=English, 1=Bengali,
     * 2=Hindi. Script first, then Roman-letter words. */
    private static int detectReplyLang(String msg) {
        for (int i = 0; i < msg.length(); i++) {
            char c = msg.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return 1; // Bengali script
            if (c >= '\u0900' && c <= '\u097F') return 2; // Devanagari
        }
        String[] words = msg.toLowerCase(Locale.ENGLISH).split("[^a-z]+");
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (inList(BN_ROMAN, w)) return 1;
            if (inList(HI_ROMAN, w)) return 2;
        }
        return 0;
    }

    private static boolean inList(String[] arr, String w) {
        for (String s : arr) if (s.equals(w)) return true;
        return false;
    }

    /** Roman-letter Bengali words. Short ambiguous ones (a, o, na)
     * are left out on purpose. */
    private static final String[] BN_ROMAN = {
            "ami", "tumi", "apni", "tui", "kemon", "kemn", "acho", "aacho",
            "korcho", "koro", "korbe", "ki", "kothay", "kothai", "bhalo",
            "valo", "tomake", "amake", "ekhon", "akhon", "nei", "achi",
            "keno", "kokhon", "kobe", "bolcho", "amar", "tomar", "khub",
            "onek", "thik", "ache", "jabo", "asbo", "kotha", "kemonacho"};

    /** Roman-letter Hindi words. */
    private static final String[] HI_ROMAN = {
            "tum", "aap", "kaise", "kaisa", "kaisi", "kya", "hai", "ho",
            "mera", "meri", "mere", "naam", "nam", "kaun", "kahan", "kaha",
            "abhi", "nahi", "nahin", "theek", "karo", "batao", "accha",
            "acha", "bahut", "bohot", "kab", "mujhe", "tumhe", "tumhara",
            "tumhari", "aapka", "aapki", "kyu", "kyun", "main", "mai",
            "hun", "hoon", "raha", "rahi", "kaisa"};

    /** "Who are you?" in English, Bengali or Hindi, in script or Roman
     * letters - "what is your name?" counts too. */
    private static boolean isWhoAreYou(String msg) {
        String m = msg.toLowerCase(Locale.ENGLISH).trim();
        for (String q : new String[]{
                "who are you", "who r u", "who are u", "who r you",
                "who is this", "who's this", "who is it",
                "what is your name", "whats your name", "what's your name",
                "তুমি কে", "তুই কে", "আপনি কে",
                "তোমার নাম কি", "তোমার নাম কী", "আপনার নাম কি",
                "tumi ke", "tui ke", "apni ke", "ke tumi",
                "tomar nam ki", "tomar naam ki", "tumar nam ki",
                "tum kaun", "tu kaun", "aap kaun",
                "तुम कौन", "तू कौन", "आप कौन",
                "tumhara naam", "aapka naam", "तुम्हारा नाम", "आपका नाम"}) {
            if (m.contains(q)) return true;
        }
        return false;
    }

    /** Can we read contacts? If not, the contact filter stays off. */
    private boolean contactsAvailable() {
        try {
            return checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    private static synchronized void ensureContacts(BlackMaskNotificationService svc) {
        if (cachedNames != null && System.currentTimeMillis() - cachedAt < 10 * 60 * 1000) return;
        cachedNames = CommandEngine.allContactNames(svc);
        cachedNumbers = CommandEngine.allContactNumbers(svc);
        cachedAt = System.currentTimeMillis();
    }

    /** Is this sender saved in contacts? A number title is matched by
     * its last 10 digits, a name title by the display name. */
    private boolean isKnownSender(String sender) {
        try {
            ensureContacts(this);
            String d = CommandEngine.digitsOnly(sender);
            if (d.length() >= 7) {
                String tail = d.length() > 10 ? d.substring(d.length() - 10) : d;
                for (String n : cachedNumbers) {
                    String t2 = n.length() > 10 ? n.substring(n.length() - 10) : n;
                    if (t2.equals(tail)) return true;
                }
                return false;
            }
            for (String n : cachedNames) {
                if (n.equalsIgnoreCase(sender.trim())) return true;
            }
            return false;
        } catch (Exception e) {
            return true; // fail open: reply as before
        }
    }

    /** Is this sender one of the picked contacts? First by name, then
     * by number: the name the picker stored and the name WhatsApp
     * shows can differ (SIM copy vs Google copy, nickname, extra
     * spaces), but the number is the same. (v4.9.20: name-only matching
     * was the bug - a picked contact whose WhatsApp name differed by
     * one letter was treated as "not selected" and never answered.) */
    private boolean isSelectedSender(String sender, Set<String> selected) {
        try {
            ensureContacts(this);
            String d = CommandEngine.digitsOnly(sender);
            if (d.length() >= 7) {
                String tail = tail10(d);
                for (String name : selected) {
                    String num = CommandEngine.findContactNumber(this, name);
                    if (num == null) continue;
                    if (tail10(CommandEngine.digitsOnly(num)).equals(tail)) return true;
                }
                return false;
            }
            for (String name : selected) {
                if (name.equalsIgnoreCase(sender.trim())) return true;
            }
            // Same person, different name: look the sender up in
            // contacts and compare numbers instead.
            String senderNum = CommandEngine.findContactNumber(this, sender.trim());
            if (senderNum != null) {
                String st = tail10(CommandEngine.digitsOnly(senderNum));
                for (String name : selected) {
                    String num = CommandEngine.findContactNumber(this, name);
                    if (num == null) continue;
                    if (tail10(CommandEngine.digitsOnly(num)).equals(st)) return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** Last 10 digits of a number, for comparing numbers. */
    private static String tail10(String digits) {
        return digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
    }

    /** Send text through the notification's own reply button (RemoteInput)
     * - the official Android quick-reply path, the same one a smartwatch
     * uses. Returns false when the notification has no reply button
     * (e.g. a missed-call notice). */
    private boolean sendReply(Notification n, String text) {
        try {
            if (n.actions == null) return false;
            for (Notification.Action action : n.actions) {
                RemoteInput[] inputs = action.getRemoteInputs();
                if (inputs == null || inputs.length == 0) continue;
                Intent intent = new Intent();
                Bundle results = new Bundle();
                results.putCharSequence(inputs[0].getResultKey(), text);
                RemoteInput.addResultsToIntent(inputs, intent, results);
                action.actionIntent.send(this, 0, intent);
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }
}
