package com.sobhit.wabot;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** All user controls live here. Safe defaults: paused, draft mode, only WhatsApp, keys encrypted. */
public class Prefs {
    static final String MODE_DRAFT = "DRAFT";
    static final String MODE_AUTO = "AUTO";
    static final String MODE_ALERT_ONLY = "ALERT_ONLY";
    static final String MODE_BUSY_TEMPLATE = "BUSY_TEMPLATE";

    static final String PRESET_PARTNER = "PARTNER";
    static final String PRESET_FAMILY = "FAMILY";
    static final String PRESET_FRIEND = "FRIEND";
    static final String PRESET_WORK = "WORK";
    static final String PRESET_CUSTOM = "CUSTOM";

    static final String DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite";
    static final String DEFAULT_CLAUDE_MODEL = "claude-sonnet-5-5";
    static final String DEFAULT_OPENAI_MODEL = "gpt-5-mini";

    static final int DEFAULT_HOLD_SEC = 30;
    static final int DEFAULT_BURST_WAIT_SEC = 6;
    static final int DEFAULT_REPLY_DELAY_SEC = 3;

    static class Contact {
        String id = "";
        String name = "";
        String phone = "";
        boolean enabled = true;
        String mode = MODE_DRAFT;      // DRAFT | AUTO | ALERT_ONLY | BUSY_TEMPLATE
        String preset = PRESET_CUSTOM; // PARTNER | FAMILY | FRIEND | WORK | CUSTOM
        boolean overrideSchedule = false;
        boolean escalateOnDistress = false;
        boolean tag = false;           // prefix replies with "(auto-reply)"
        String note = "";              // per-contact tone / relationship notes

        // Legacy mirrored flags retained for compatibility where referenced
        boolean auto = false;
        boolean vip = false;

        String tier() { return ReplyStore.tierForPreset(preset); }

        static Contact create(String name, String phone, String preset) {
            Contact k = new Contact();
            k.id = UUID.randomUUID().toString();
            k.name = name == null ? "" : name.trim();
            k.phone = phone == null ? "" : phone.trim();
            k.applyPresetDefaults(preset, true);
            return k;
        }

        void applyPresetDefaults(String newPreset, boolean initial) {
            String p = normalizePreset(newPreset);
            this.preset = p;
            if (PRESET_PARTNER.equals(p)) {
                this.escalateOnDistress = true;
                this.tag = true; // Partner defaults to transparent auto-reply disclosure
            } else {
                this.escalateOnDistress = false;
                if (!initial) this.tag = false;
            }
        }

        void syncLegacyFlags() {
            this.auto = MODE_AUTO.equals(mode);
            this.vip = MODE_ALERT_ONLY.equals(mode);
        }
    }

    static final class Outcome {
        final String label;
        final long t;
        Outcome(String label, long t) { this.label = label; this.t = t; }
    }

    static final String[][] APPS = {
            {"com.whatsapp", "WhatsApp"}, {"com.whatsapp.w4b", "WhatsApp Business"},
            {"org.telegram.messenger", "Telegram"}, {"com.instagram.android", "Instagram"},
            {"com.facebook.orca", "Messenger"}, {"com.google.android.apps.messaging", "SMS"}};

    static SharedPreferences sp(Context c) {
        Context app = c.getApplicationContext();
        return (app != null ? app : c).getSharedPreferences("bot", Context.MODE_PRIVATE);
    }

    // ---- generic helpers
    static String getStr(Context c, String k, String d) { return sp(c).getString(k, d); }
    static void setStr(Context c, String k, String v) { sp(c).edit().putString(k, v).commit(); }
    static void setTransientStr(Context c, String k, String v) { sp(c).edit().putString(k, v).apply(); }
    static boolean getBool(Context c, String k, boolean d) { return sp(c).getBoolean(k, d); }
    static void setBool(Context c, String k, boolean v) { sp(c).edit().putBoolean(k, v).commit(); }
    static int getInt(Context c, String k, int d) { return sp(c).getInt(k, d); }
    static void setInt(Context c, String k, int v) { sp(c).edit().putInt(k, v).commit(); }
    static long getLong(Context c, String k, long d) { return sp(c).getLong(k, d); }
    static void setLong(Context c, String k, long v) { sp(c).edit().putLong(k, v).commit(); }

    static String voiceProfile(Context c, String tier) {
        return getStr(c, "vp_" + ReplyStore.normalizeTier(tier), "");
    }
    static void setVoiceProfile(Context c, String tier, String profile) {
        setStr(c, "vp_" + ReplyStore.normalizeTier(tier), profile == null ? "" : profile.trim());
    }

    // ---- API keys (encrypted) & editable model IDs
    static String geminiKey(Context c) {
        String k = SecureStore.get(c, "gemini");
        if (k.isEmpty()) {                                         // migrate old plaintext key
            String old = sp(c).getString("key", "");
            if (!old.isEmpty()) {
                try { SecureStore.put(c, "gemini", old); sp(c).edit().remove("key").commit(); return old; }
                catch (Exception ignored) { return ""; }
            }
        }
        return k;
    }
    static void setGeminiKey(Context c, String v) throws Exception { SecureStore.put(c, "gemini", v); }
    static String claudeKey(Context c) { return SecureStore.get(c, "claude"); }
    static void setClaudeKey(Context c, String v) throws Exception { SecureStore.put(c, "claude", v); }
    static String openaiKey(Context c) { return SecureStore.get(c, "openai"); }
    static void setOpenaiKey(Context c, String v) throws Exception { SecureStore.put(c, "openai", v); }

    static String defaultModelForProvider(String p) {
        if ("claude".equals(p)) return DEFAULT_CLAUDE_MODEL;
        if ("openai".equals(p)) return DEFAULT_OPENAI_MODEL;
        return DEFAULT_GEMINI_MODEL;
    }

    static String modelForProvider(Context c, String p) {
        String key = "claude".equals(p) ? "claudeModel" : "openai".equals(p) ? "openaiModel" : "geminiModel";
        String val = getStr(c, key, "").trim();
        return val.isEmpty() ? defaultModelForProvider(p) : val;
    }

    static void setModelForProvider(Context c, String p, String model) {
        String key = "claude".equals(p) ? "claudeModel" : "openai".equals(p) ? "openaiModel" : "geminiModel";
        String clean = model == null ? "" : model.replaceAll("[\\r\\n]", "").trim();
        setStr(c, key, clean);
    }

    static String localModelPath(Context c) { return getStr(c, "localModelPath", ""); }
    static void setLocalModelPath(Context c, String p) { setStr(c, "localModelPath", p == null ? "" : p); }
    static boolean claudePrimary(Context c) { return getBool(c, "claudePrimary", false); }
    static String primaryProvider(Context c) {
        if (!CloudLlm.isSupported()) return "local";
        String p = getStr(c, "primaryProvider", "");
        if (!p.isEmpty() && (!"local".equals(p) || LocalLlm.isSupported())) return p;
        if (claudePrimary(c)) return "claude";
        return LocalLlm.isSupported() ? "local" : "gemini";
    }
    static void setPrimaryProvider(Context c, String p) {
        setStr(c, "primaryProvider", p);
        setBool(c, "claudePrimary", "claude".equals(p));
    }
    static boolean fallback(Context c) { return CloudLlm.isSupported() && getBool(c, "fallback", true); }

    // ---- master switch, snooze, schedule
    static boolean pausedFlag(Context c) { return getBool(c, "paused", true); }
    static long snoozeUntil(Context c) { return sp(c).getLong("snooze", 0); }
    static boolean paused(Context c) { return pausedFlag(c) || System.currentTimeMillis() < snoozeUntil(c); }
    static void setPaused(Context c, boolean v) {
        SharedPreferences.Editor e = sp(c).edit().putBoolean("paused", v);
        if (!v) e.putLong("snooze", 0);
        e.commit();
    }
    static void snoozeUntil(Context c, long when) { sp(c).edit().putLong("snooze", when).commit(); }

    static boolean scheduleOn(Context c) { return getBool(c, "scheduleOn", false); }
    static int schedStart(Context c) { return getInt(c, "schedStart", 22 * 60); }
    static int schedEnd(Context c) { return getInt(c, "schedEnd", 8 * 60); }
    static boolean inWindow(int now, int start, int end) {
        if (start == end) return true;
        return start < end ? (now >= start && now < end) : (now >= start || now < end);
    }
    static boolean inSchedule(Context c) {
        if (!scheduleOn(c)) return true;
        Calendar cal = Calendar.getInstance();
        return inWindow(cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE), schedStart(c), schedEnd(c));
    }

    // ---- busy context, reconnect, FGS & draft rev
    static String busyReason(Context c) { return getStr(c, "busyReason", "").trim(); }
    static long busyStartedAt(Context c) { return getLong(c, "busyStartedAt", 0L); }
    static long busyUntil(Context c) { return getLong(c, "busyUntil", 0L); }
    static boolean isBusyActive(Context c, long now) { return busyUntil(c) > now; }

    static void startBusy(Context c, String reason, long untilMs, long now) {
        long existingStart = busyStartedAt(c);
        long start = (isBusyActive(c, now) && existingStart > 0) ? existingStart : now;
        sp(c).edit()
                .putString("busyReason", reason == null ? "Busy" : reason.trim())
                .putLong("busyStartedAt", start)
                .putLong("busyUntil", Math.max(now + 60_000L, untilMs))
                .commit();
    }

    static void extendBusy30m(Context c, long now) {
        long base = Math.max(now, busyUntil(c));
        long start = busyStartedAt(c);
        if (start <= 0) start = now;
        String r = busyReason(c);
        if (r.isEmpty()) r = "Busy";
        sp(c).edit()
                .putString("busyReason", r)
                .putLong("busyStartedAt", start)
                .putLong("busyUntil", base + 30 * 60_000L)
                .commit();
    }

    static void clearBusy(Context c, long now) {
        long started = busyStartedAt(c);
        boolean keepReconnect = shouldRetainReconnect(c, started, now);
        SharedPreferences.Editor ed = sp(c).edit()
                .putString("busyReason", "")
                .putLong("busyUntil", 0L);
        if (!keepReconnect) ed.putLong("busyStartedAt", 0L);
        ed.commit();
    }

    static boolean syncBusyExpiry(Context c, long now) {
        long until = busyUntil(c);
        long started = busyStartedAt(c);
        boolean expiredNow = false;
        if (until > 0 && now >= until) {
            clearBusy(c, now);
            expiredNow = true;
        } else if (until <= 0 && started > 0 && !shouldRetainReconnect(c, started, now)) {
            sp(c).edit().putLong("busyStartedAt", 0L).commit();
        }
        return expiredNow;
    }

    private static boolean shouldRetainReconnect(Context c, long started, long now) {
        if (started <= 0 || now - started > DraftLogic.TTL_MS) return false;
        return ActivityLog.hasPartnerEventSince(c, started) || DraftStore.hasOpenPartnerSince(c, started);
    }

    static void dismissReconnectSummary(Context c) {
        sp(c).edit().putLong("busyStartedAt", 0L).commit();
    }

    static boolean busyFallback(Context c) { return getBool(c, "busyFallback", false); }
    static void setBusyFallback(Context c, boolean v) { setBool(c, "busyFallback", v); }

    static boolean keepListenerActive(Context c) { return getBool(c, "keepListenerActive", false); }
    static void setKeepListenerActive(Context c, boolean v) { setBool(c, "keepListenerActive", v); }

    static boolean keepListenerUserOn(Context c) { return getBool(c, "keepListenerUserOn", false); }
    static void setKeepListenerUserOn(Context c, boolean on) { setBool(c, "keepListenerUserOn", on); }

    static boolean shouldDisableFgsOnMigration(boolean alreadyMigratedV2, boolean userExplicitlyEnabled) {
        return !alreadyMigratedV2 && !userExplicitlyEnabled;
    }

    static void ensureFgsDefaultMigrated(Context c) {
        if (c == null) return;
        SharedPreferences s = sp(c);
        boolean migratedV2 = s.getBoolean("fgsOffMigrated_v2", false);
        if (migratedV2) return;
        boolean userOn = s.getBoolean("keepListenerUserOn", false);
        SharedPreferences.Editor ed = s.edit().putBoolean("fgsOffMigrated_v2", true);
        if (shouldDisableFgsOnMigration(false, userOn)) {
            ed.putBoolean("keepListenerActive", false);
            String err = s.getString("fgsErr", "");
            if (err != null && err.startsWith("WABOT_FGS_START_FAILED")) {
                ed.putString("fgsErr", "");
            }
        }
        ed.commit();
    }

    static String fgsErr(Context c) { return getStr(c, "fgsErr", ""); }
    static void setFgsErr(Context c, String err) { setStr(c, "fgsErr", err == null ? "" : err); }

    static int draftRev(Context c) { return getInt(c, "draftRev", 0); }
    static void bumpDraftRev(Context c) { setInt(c, "draftRev", draftRev(c) + 1); }

    // ---- behaviour
    static String userName(Context c) { return getStr(c, "userName", "").trim(); }

    static int holdSeconds(Context c) {
        SharedPreferences s = sp(c);
        if (s.contains("holdSeconds")) return Math.max(0, Math.min(3600, s.getInt("holdSeconds", DEFAULT_HOLD_SEC)));
        if (s.contains("holdMinutes")) return Math.max(0, Math.min(3600, s.getInt("holdMinutes", 0) * 60));
        return DEFAULT_HOLD_SEC;
    }

    static boolean isHeld(long now, long userActiveAt, int holdSec) {
        return holdSec > 0 && userActiveAt > 0 && now - userActiveAt < holdSec * 1000L;
    }

    static int burstWaitSec(Context c) {
        int v = getInt(c, "burstWaitSec", DEFAULT_BURST_WAIT_SEC);
        return Math.max(2, Math.min(6, v));
    }

    static int replyDelaySec(Context c) {
        int v = getInt(c, "replyDelaySec", DEFAULT_REPLY_DELAY_SEC);
        return Math.max(0, Math.min(8, v));
    }

    static int maxPerContact(Context c) { return Math.max(1, getInt(c, "maxPerContact", 20)); }
    static int maxTotal(Context c) { return Math.max(1, getInt(c, "maxTotal", 60)); }
    static Pattern extraBlock(Context c) { return TextRules.extraPattern(getStr(c, "extraBlock", "")); }
    static String urgencyKeywords(Context c) { return getStr(c, "urgencyKeywords", "").trim(); }
    static Pattern customUrgencyPattern(Context c) { return TextRules.extraPattern(urgencyKeywords(c)); }

    static String appKey(String pkg) {
        if ("org.telegram.messenger.web".equals(pkg) || "org.thunderdog.challegram".equals(pkg))
            return "org.telegram.messenger";
        if ("com.instagram.lite".equals(pkg)) return "com.instagram.android";
        if ("com.samsung.android.messaging".equals(pkg) || "com.android.mms".equals(pkg))
            return "com.google.android.apps.messaging";
        return pkg;
    }

    static boolean isKnownApp(String pkg) {
        String k = appKey(pkg);
        for (String[] a : APPS) if (a[0].equals(k)) return true;
        return false;
    }

    static boolean appEnabled(Context c, String pkg) {
        return isKnownApp(pkg) && getBool(c, "app_" + appKey(pkg), true);
    }

    static String appLabel(String pkg) {
        String k = appKey(pkg);
        for (String[] a : APPS) if (a[0].equals(k)) return a[1];
        return k;
    }

    static String logName(String pkg, String title) {
        return appKey(pkg).startsWith("com.whatsapp") ? title : title + " · " + appLabel(pkg);
    }

    // ---- usage meter
    static synchronized void addUsage(Context c, int in, int out) {
        SharedPreferences s = sp(c);
        s.edit().putLong("u_calls", s.getLong("u_calls", 0) + 1)
                .putLong("u_in", s.getLong("u_in", 0) + in).putLong("u_out", s.getLong("u_out", 0) + out).apply();
    }

    // ---- escalation windows & per-contact escalation timestamps
    static long contactEscalatedUntil(Context c, String contactId) {
        if (contactId == null || contactId.isEmpty()) return 0L;
        return getLong(c, "contactEscalatedUntil_" + contactId, 0L);
    }

    static void setContactEscalatedUntil(Context c, String contactId, long until) {
        if (contactId == null || contactId.isEmpty()) return;
        setLong(c, "contactEscalatedUntil_" + contactId, until);
    }

    static synchronized EscalationTracker.State escalationState(Context c, String contactId) {
        EscalationTracker.State st = new EscalationTracker.State();
        if (contactId == null || contactId.isEmpty()) return st;
        st.escalatedUntil = contactEscalatedUntil(c, contactId);
        try {
            JSONObject map = new JSONObject(getStr(c, "escalationWindows", "{}"));
            JSONObject entry = map.optJSONObject(contactId);
            if (entry != null) {
                st.lastTurnAt = entry.optLong("lastTurnAt", 0L);
                st.turnCount = entry.optInt("turnCount", 0);
            }
        } catch (JSONException ignored) { }
        return st;
    }

    static synchronized void saveEscalationState(Context c, String contactId, EscalationTracker.State st) {
        if (contactId == null || contactId.isEmpty() || st == null) return;
        try {
            JSONObject map = new JSONObject(getStr(c, "escalationWindows", "{}"));
            if (st.turnCount <= 0 && st.lastTurnAt <= 0) {
                map.remove(contactId);
            } else {
                map.put(contactId, new JSONObject()
                        .put("lastTurnAt", st.lastTurnAt)
                        .put("turnCount", st.turnCount));
            }
            sp(c).edit()
                    .putString("escalationWindows", map.toString())
                    .putLong("contactEscalatedUntil_" + contactId, st.escalatedUntil)
                    .apply();
        } catch (JSONException ignored) { }
    }

    static synchronized void clearEscalation(Context c, String contactId) {
        if (contactId == null || contactId.isEmpty()) return;
        EscalationTracker.State st = new EscalationTracker.State();
        saveEscalationState(c, contactId, st);
    }

    // ---- bounded LRU per-contact lastOutcomes (cap 20, keyed by ct.id)
    static synchronized void recordOutcome(Context c, String contactId, String label, long now) {
        if (contactId == null || contactId.isEmpty() || label == null || label.isEmpty()) return;
        try {
            JSONObject map = new JSONObject(getStr(c, "lastOutcomes", "{}"));
            map.put(contactId, new JSONObject().put("l", label).put("t", now));
            if (map.length() > 20) {
                List<String> keys = new ArrayList<>();
                Iterator<String> it = map.keys();
                while (it.hasNext()) keys.add(it.next());
                Collections.sort(keys, Comparator.comparingLong(k -> {
                    JSONObject o = map.optJSONObject(k);
                    return o == null ? 0L : o.optLong("t", 0L);
                }));
                for (int i = 0; i < keys.size() - 20; i++) map.remove(keys.get(i));
            }
            setStr(c, "lastOutcomes", map.toString());
        } catch (JSONException ignored) { }
    }

    static synchronized Outcome lastOutcome(Context c, String contactId) {
        if (contactId == null || contactId.isEmpty()) return null;
        try {
            JSONObject map = new JSONObject(getStr(c, "lastOutcomes", "{}"));
            JSONObject o = map.optJSONObject(contactId);
            if (o != null) return new Outcome(o.optString("l", ""), o.optLong("t", 0L));
        } catch (JSONException ignored) { }
        return null;
    }

    // ---- contacts + legacy v1 -> v2 migration
    static String normalizeMode(String raw) {
        if (MODE_AUTO.equals(raw) || MODE_ALERT_ONLY.equals(raw)
                || MODE_BUSY_TEMPLATE.equals(raw) || MODE_DRAFT.equals(raw)) return raw;
        return MODE_DRAFT;
    }

    static String normalizePreset(String raw) {
        if (PRESET_PARTNER.equals(raw) || PRESET_FAMILY.equals(raw) || PRESET_FRIEND.equals(raw)
                || PRESET_WORK.equals(raw) || PRESET_CUSTOM.equals(raw)) return raw;
        return PRESET_CUSTOM;
    }

    static synchronized List<Contact> contacts(Context c) {
        List<Contact> out = new ArrayList<>();
        SharedPreferences sp = sp(c);
        try {
            String raw = sp.getString("contacts", null);
            if (raw == null) {                                   // migrate old comma-separated allowlist
                JSONArray m = new JSONArray();
                for (String x : sp.getString("allow", "").split(",")) {
                    x = x.trim();
                    if (!x.isEmpty()) m.put(new JSONObject().put("name", x));
                }
                raw = m.toString();
                sp.edit().putString("contacts", raw).commit();
            }
            JSONArray a = new JSONArray(raw);
            boolean migrated = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Contact k = new Contact();
                k.name = o.getString("name");
                k.phone = o.optString("phone", "");
                k.enabled = o.optBoolean("enabled", true);
                if (o.has("id") && !o.optString("id", "").isEmpty()) {
                    k.id = o.optString("id");
                } else {
                    k.id = UUID.nameUUIDFromBytes((i + "|" + k.name + "|" + k.phone)
                            .getBytes(StandardCharsets.UTF_8)).toString();
                    migrated = true;
                }
                if (o.has("mode")) {
                    k.mode = normalizeMode(o.optString("mode", MODE_DRAFT));
                } else {
                    boolean oldVip = o.optBoolean("vip", false);
                    boolean oldAuto = o.optBoolean("auto", false);
                    k.mode = oldVip ? MODE_ALERT_ONLY : oldAuto ? MODE_AUTO : MODE_DRAFT;
                    migrated = true;
                }
                if (o.has("preset")) {
                    k.preset = normalizePreset(o.optString("preset", PRESET_CUSTOM));
                } else {
                    k.preset = PRESET_CUSTOM;
                    migrated = true;
                }
                k.overrideSchedule = o.optBoolean("overrideSchedule", false);
                k.escalateOnDistress = o.has("escalateOnDistress")
                        ? o.optBoolean("escalateOnDistress", false)
                        : PRESET_PARTNER.equals(k.preset);
                k.tag = o.optBoolean("tag", false);
                k.note = o.optString("note", "");
                k.syncLegacyFlags();
                out.add(k);
            }
            if (migrated) save(c, out);
        } catch (JSONException ignored) { }
        return out;
    }

    static synchronized void save(Context c, List<Contact> list) {
        JSONArray a = new JSONArray();
        try {
            for (Contact k : list) {
                if (k.id == null || k.id.isEmpty()) k.id = UUID.randomUUID().toString();
                k.mode = normalizeMode(k.mode);
                k.preset = normalizePreset(k.preset);
                k.syncLegacyFlags();
                a.put(new JSONObject()
                        .put("id", k.id)
                        .put("name", k.name)
                        .put("phone", k.phone == null ? "" : k.phone)
                        .put("enabled", k.enabled)
                        .put("mode", k.mode)
                        .put("preset", k.preset)
                        .put("overrideSchedule", k.overrideSchedule)
                        .put("escalateOnDistress", k.escalateOnDistress)
                        .put("auto", k.auto)
                        .put("vip", k.vip)
                        .put("tag", k.tag)
                        .put("note", k.note == null ? "" : k.note));
            }
        } catch (JSONException ignored) { }
        sp(c).edit().putString("contacts", a.toString()).commit();
    }

    static Contact findById(Context c, String id) {
        if (id == null || id.isEmpty()) return null;
        for (Contact k : contacts(c)) if (id.equals(k.id)) return k;
        return null;
    }

    static Contact find(Context c, String title) {
        for (Contact k : contacts(c)) if (matchesContact(k, title)) return k;
        return null;
    }

    static boolean matchesContact(Contact k, String title) {
        return k != null && (matches(k.name, title)
                || (k.phone != null && !k.phone.isEmpty() && matches(k.phone, title)));
    }

    /** Names/@handles match case-insensitively; phone numbers match on the last 10 digits. */
    static boolean matches(String a, String b) {
        a = TextRules.cleanTitle(a).toLowerCase(Locale.ROOT);
        b = TextRules.cleanTitle(b).toLowerCase(Locale.ROOT);
        if (a.equals(b)) return true;
        String na = a.startsWith("@") ? a.substring(1) : a, nb = b.startsWith("@") ? b.substring(1) : b;
        if (!na.isEmpty() && na.equals(nb)) return true;
        if (!isPhone(a) || !isPhone(b)) return false;
        String da = a.replaceAll("\\D", ""), db = b.replaceAll("\\D", "");
        if (da.length() < 7 || db.length() < 7) return false;
        if (da.length() >= 10 && db.length() >= 10)
            return da.substring(da.length() - 10).equals(db.substring(db.length() - 10));
        return da.equals(db);
    }

    static boolean isPhone(String s) { return TextRules.cleanTitle(s).matches("[+\\d\\s\\-()]+"); }
    static boolean looksLikePhone(String s) {
        String clean = TextRules.cleanTitle(s);
        return !clean.isEmpty() && isPhone(clean) && clean.replaceAll("\\D", "").length() >= 7;
    }
}
