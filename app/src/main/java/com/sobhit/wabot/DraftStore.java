package com.sobhit.wabot;

import android.content.Context;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thread-safe atomic persistence for Pending Queue items (`pending_queue.json`).
 * Quarantines corrupt files to `.corrupt` (`WABOT_QUEUE_CORRUPT`) rather than crashing.
 */
final class DraftStore {
    private DraftStore() { }
    private static final String FILE = "pending_queue.json";

    private static File file(Context c) { return new File(c.getFilesDir(), FILE); }

    private static synchronized List<DraftLogic.Item> loadLocked(Context c) {
        List<DraftLogic.Item> list = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return list;
        try {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) sb.append(l);
            }
            JSONArray a = new JSONArray(sb.toString());
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                DraftLogic.Item it = new DraftLogic.Item();
                it.id = o.optString("id", "");
                it.unifiedKey = o.optString("unifiedKey", "");
                it.contactId = o.optString("contactId", "");
                it.kind = o.optString("kind", DraftLogic.KIND_DRAFT);
                it.source = o.optString("source", DraftLogic.SRC_AI);
                it.status = o.optString("status", DraftLogic.ST_OPEN);
                it.pkg = o.optString("pkg", "");
                it.title = o.optString("title", "");
                it.phone = o.optString("phone", "");
                it.incoming = o.optString("incoming", "");
                it.draft = o.optString("draft", "");
                it.reason = o.optString("reason", "");
                it.preset = Prefs.normalizePreset(o.optString("preset", Prefs.PRESET_CUSTOM));
                it.createdAt = o.optLong("createdAt", 0L);
                it.expiresAt = o.optLong("expiresAt", it.createdAt + DraftLogic.TTL_MS);
                it.copiedAt = o.optLong("copiedAt", 0L);
                if (!it.id.isEmpty()) list.add(it);
            }
        } catch (Exception e) {
            Log.e("WaBot", "WABOT_QUEUE_CORRUPT: resetting queue", e);
            File corrupt = new File(c.getFilesDir(), FILE + ".corrupt." + System.currentTimeMillis());
            f.renameTo(corrupt);
            list.clear();
        }
        return list;
    }

    private static synchronized void saveLocked(Context c, List<DraftLogic.Item> list) {
        long now = System.currentTimeMillis();
        DraftLogic.pruneAndCap(list, now);
        File target = file(c);
        File tmp = new File(c.getFilesDir(), FILE + ".tmp");
        try {
            JSONArray a = new JSONArray();
            for (DraftLogic.Item it : list) {
                a.put(new JSONObject()
                        .put("id", it.id)
                        .put("unifiedKey", it.unifiedKey)
                        .put("contactId", it.contactId)
                        .put("kind", it.kind)
                        .put("source", it.source)
                        .put("status", it.status)
                        .put("pkg", it.pkg)
                        .put("title", it.title)
                        .put("phone", it.phone)
                        .put("incoming", it.incoming)
                        .put("draft", it.draft)
                        .put("reason", it.reason)
                        .put("preset", it.preset)
                        .put("createdAt", it.createdAt)
                        .put("expiresAt", it.expiresAt)
                        .put("copiedAt", it.copiedAt));
            }
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                w.write(a.toString());
            }
            if (target.exists() && !target.delete()) {
                // ignore; try atomic rename overwrite on Linux
            }
            if (!tmp.renameTo(target)) {
                try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8)) {
                    w.write(a.toString());
                }
                tmp.delete();
            }
            Prefs.bumpDraftRev(c);
        } catch (Exception e) {
            Log.e("WaBot", "DraftStore save failed", e);
            if (tmp.exists()) tmp.delete();
        }
    }

    static synchronized List<DraftLogic.Item> openItems(Context c) {
        long now = System.currentTimeMillis();
        List<DraftLogic.Item> all = loadLocked(c);
        DraftLogic.pruneAndCap(all, now);
        List<DraftLogic.Item> open = new ArrayList<>();
        for (DraftLogic.Item it : all) {
            if (DraftLogic.ST_OPEN.equals(it.status)) open.add(it);
        }
        // Escalations pinned first, then newest createdAt first
        Collections.sort(open, (a, b) -> {
            boolean ea = "ESCALATE".equals(a.reason);
            boolean eb = "ESCALATE".equals(b.reason);
            if (ea != eb) return ea ? -1 : 1;
            return Long.compare(b.createdAt, a.createdAt);
        });
        return open;
    }

    static synchronized DraftLogic.Item get(Context c, String id) {
        if (id == null || id.isEmpty()) return null;
        for (DraftLogic.Item it : loadLocked(c)) if (id.equals(it.id)) return it;
        return null;
    }

    static synchronized DraftLogic.Item findOpenEscalation(Context c, String contactId) {
        if (contactId == null || contactId.isEmpty()) return null;
        for (DraftLogic.Item it : loadLocked(c)) {
            if (DraftLogic.ST_OPEN.equals(it.status) && "ESCALATE".equals(it.reason)
                    && contactId.equals(it.contactId)) {
                return it;
            }
        }
        return null;
    }

    static synchronized List<String> supersedeAndInsert(Context c, DraftLogic.Item item) {
        List<DraftLogic.Item> all = loadLocked(c);
        List<String> displaced = DraftLogic.supersedeOpenDrafts(all, item.unifiedKey);
        all.add(item);
        saveLocked(c, all);
        return displaced;
    }

    static synchronized void upsert(Context c, DraftLogic.Item item) {
        List<DraftLogic.Item> all = loadLocked(c);
        boolean found = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(item.id)) {
                all.set(i, item);
                found = true;
                break;
            }
        }
        if (!found) all.add(item);
        saveLocked(c, all);
    }

    static synchronized boolean appendEscalationMessage(Context c, String contactId, String rawPkg,
                                                        String incomingLine, long now) {
        List<DraftLogic.Item> all = loadLocked(c);
        for (DraftLogic.Item it : all) {
            if (DraftLogic.ST_OPEN.equals(it.status) && "ESCALATE".equals(it.reason)
                    && contactId.equals(it.contactId)) {
                if (rawPkg != null && !rawPkg.isEmpty()) it.pkg = rawPkg;
                if (incomingLine != null && !incomingLine.trim().isEmpty()) {
                    it.incoming = it.incoming.isEmpty() ? incomingLine.trim()
                            : (it.incoming + "\n" + incomingLine.trim());
                }
                it.expiresAt = now + DraftLogic.TTL_MS;
                saveLocked(c, all);
                return true;
            }
        }
        return false;
    }

    static synchronized void markStatus(Context c, String id, String status) {
        List<DraftLogic.Item> all = loadLocked(c);
        for (DraftLogic.Item it : all) {
            if (it.id.equals(id)) {
                it.status = status;
                saveLocked(c, all);
                return;
            }
        }
    }

    static synchronized void markCopied(Context c, String id, long now) {
        List<DraftLogic.Item> all = loadLocked(c);
        for (DraftLogic.Item it : all) {
            if (it.id.equals(id)) {
                it.copiedAt = now;
                saveLocked(c, all);
                return;
            }
        }
    }

    static synchronized boolean hasOpenPartnerSince(Context c, long sinceMs) {
        for (DraftLogic.Item it : openItems(c)) {
            if (Prefs.PRESET_PARTNER.equals(it.preset) && it.createdAt >= sinceMs) return true;
        }
        return false;
    }

    static synchronized int countOpenPartner(Context c) {
        int count = 0;
        for (DraftLogic.Item it : openItems(c)) {
            if (Prefs.PRESET_PARTNER.equals(it.preset)) count++;
        }
        return count;
    }

    static synchronized void clearAll(Context c) {
        file(c).delete();
        Prefs.bumpDraftRev(c);
    }
}

