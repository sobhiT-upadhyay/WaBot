package com.sobhit.wabot;

import android.content.Context;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Local audit trail of everything the bot received, drafted, sent or skipped. Capped at ~500 entries. */
final class ActivityLog {
    private ActivityLog() { }

    static class Entry {
        long t;
        String contact = "";
        String kind = "";
        String incoming = "";
        String reply = "";
        String preset = "";
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "activity.jsonl"); }

    static void add(Context c, String contact, String kind, String incoming, String reply) {
        add(c, contact, kind, incoming, reply, "");
    }

    static synchronized void add(Context c, String contact, String kind, String incoming, String reply, String preset) {
        try {
            File f = file(c);
            String normKind = "ALERT".equals(kind) ? "ALERT_ONLY" : (kind == null ? "" : kind);
            String cleanReply = "ERROR".equals(normKind)
                    ? TextRules.redactSecrets(reply == null ? "" : reply)
                    : (reply == null ? "" : reply);
            JSONObject o = new JSONObject()
                    .put("t", System.currentTimeMillis())
                    .put("c", contact == null ? "" : contact)
                    .put("k", normKind)
                    .put("i", incoming == null ? "" : incoming)
                    .put("r", cleanReply)
                    .put("p", preset == null ? "" : preset);
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
                w.write(o.toString() + "\n");
            }
            if (f.length() > 400000) trim(f);
        } catch (Exception ignored) { }
    }

    private static void trim(File f) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) lines.add(l);
        }
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, false), StandardCharsets.UTF_8)) {
            for (int i = Math.max(0, lines.size() - 500); i < lines.size(); i++) w.write(lines.get(i) + "\n");
        }
    }

    /** Newest first. */
    static synchronized List<Entry> all(Context c) {
        List<Entry> out = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                try {
                    JSONObject o = new JSONObject(l);
                    Entry e = new Entry();
                    e.t = o.optLong("t");
                    e.contact = o.optString("c");
                    String k = o.optString("k");
                    e.kind = "ALERT".equals(k) ? "ALERT_ONLY" : k;
                    e.incoming = o.optString("i");
                    e.reply = "ERROR".equals(e.kind) ? TextRules.redactSecrets(o.optString("r")) : o.optString("r");
                    e.preset = o.optString("p", "");
                    out.add(e);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        Collections.reverse(out);
        return out;
    }

    static boolean isHandledKind(String kind) {
        return "SENT_AUTO".equals(kind)
                || "SENT_APPROVED".equals(kind)
                || "SENT_EDITED".equals(kind)
                || "BUSY_TEMPLATE".equals(kind);
    }

    static synchronized boolean hasPartnerEventSince(Context c, long sinceMs) {
        for (Entry e : all(c)) {
            if (e.t < sinceMs) break;
            if (Prefs.PRESET_PARTNER.equals(e.preset)) return true;
        }
        return false;
    }

    static synchronized int countPartnerHandledSince(Context c, long sinceMs) {
        int count = 0;
        for (Entry e : all(c)) {
            if (e.t < sinceMs) break;
            if (Prefs.PRESET_PARTNER.equals(e.preset) && isHandledKind(e.kind)) count++;
        }
        return count;
    }

    static synchronized String latestPartnerContactSince(Context c, long sinceMs) {
        for (Entry e : all(c)) {
            if (e.t < sinceMs) break;
            if (Prefs.PRESET_PARTNER.equals(e.preset) && !e.contact.isEmpty()) return e.contact;
        }
        return "";
    }

    static synchronized void clear(Context c) { file(c).delete(); }
}
