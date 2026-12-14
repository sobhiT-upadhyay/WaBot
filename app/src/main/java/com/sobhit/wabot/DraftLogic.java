package com.sobhit.wabot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

/**
 * Pure-Java Pending Queue, cancel/removal state, wa.me validation, and cursor logic
 * (zero android.* and zero org.json.* dependencies).
 */
final class DraftLogic {
    private DraftLogic() { }

    static final long TTL_MS = 24L * 3600_000L;
    static final int MAX_ITEMS = 50;

    static final String KIND_DRAFT = "DRAFT";
    static final String KIND_NEEDS_YOU = "NEEDS_YOU";

    static final String SRC_AI = "AI";
    static final String SRC_BUSY_TEMPLATE = "BUSY_TEMPLATE";
    static final String SRC_ALERT = "ALERT";

    static final String ST_OPEN = "OPEN";
    static final String ST_SENT = "SENT";
    static final String ST_DISMISSED = "DISMISSED";

    enum RemovalKind { CLICK, CANCEL, CANCEL_ALL, APP_CANCEL, OTHER }

    static final class RemovalDecision {
        final boolean setHold;
        final boolean clearEscalation;
        RemovalDecision(boolean setHold, boolean clearEscalation) {
            this.setHold = setHold;
            this.clearEscalation = clearEscalation;
        }
    }

    static final class Item {
        String id = "";
        String unifiedKey = "";
        String contactId = "";
        String kind = KIND_DRAFT;        // DRAFT | NEEDS_YOU
        String source = SRC_AI;          // AI | BUSY_TEMPLATE | ALERT
        String status = ST_OPEN;         // OPEN | SENT | DISMISSED
        String pkg = "";                 // raw sbn.getPackageName()
        String title = "";
        String phone = "";
        String incoming = "";
        String draft = "";
        String reason = "";
        String preset = "CUSTOM";
        long createdAt;
        long expiresAt;
        long copiedAt;
    }

    /** True only when learning positive/negative style feedback from this queue item is safe. */
    static boolean canTrainFrom(Item it) {
        return it != null && KIND_DRAFT.equals(it.kind) && SRC_AI.equals(it.source);
    }

    /**
     * Marks any OPEN DRAFT items for the unified contact/chat key as DISMISSED (superseding old draft
     * without negative training) and returns the IDs of displaced items.
     */
    static List<String> supersedeOpenDrafts(List<Item> items, String unifiedKey) {
        List<String> displaced = new ArrayList<>();
        if (items == null || unifiedKey == null || unifiedKey.isEmpty()) return displaced;
        for (Item it : items) {
            if (ST_OPEN.equals(it.status) && KIND_DRAFT.equals(it.kind) && unifiedKey.equals(it.unifiedKey)) {
                it.status = ST_DISMISSED;
                displaced.add(it.id);
            }
        }
        return displaced;
    }

    /** Drops expired items and prunes resolved items oldest-first to stay within MAX_ITEMS (50). */
    static void pruneAndCap(List<Item> items, long now) {
        if (items == null) return;
        Iterator<Item> it = items.iterator();
        while (it.hasNext()) {
            Item x = it.next();
            if (x.expiresAt > 0 && now > x.expiresAt) it.remove();
        }
        if (items.size() <= MAX_ITEMS) return;
        // Sort resolved oldest-first ahead of open items to evict resolved rows before open rows.
        List<Item> resolved = new ArrayList<>();
        List<Item> open = new ArrayList<>();
        for (Item x : items) {
            if (ST_OPEN.equals(x.status)) open.add(x);
            else resolved.add(x);
        }
        Comparator<Item> byAgeAsc = (a, b) -> Long.compare(a.createdAt, b.createdAt);
        Collections.sort(resolved, byAgeAsc);
        Collections.sort(open, byAgeAsc);

        int toRemove = items.size() - MAX_ITEMS;
        for (Item x : resolved) {
            if (toRemove <= 0) break;
            items.remove(x);
            toRemove--;
        }
        for (Item x : open) {
            if (toRemove <= 0) break;
            items.remove(x);
            toRemove--;
        }
    }

    /** Exact Hold & Conflict Escalation removal semantics. */
    static RemovalDecision applyRemoval(RemovalKind kind, long removedAt, long lastSentAt) {
        boolean notSelfSend = (removedAt - Math.max(0L, lastSentAt)) > 20_000L;
        if (!notSelfSend) return new RemovalDecision(false, false);
        switch (kind) {
            case CLICK:
                return new RemovalDecision(true, true);
            case CANCEL:
            case APP_CANCEL:
                return new RemovalDecision(true, false);
            case CANCEL_ALL:
            case OTHER:
            default:
                return new RemovalDecision(false, false);
        }
    }

    /** Joins any remaining unsent burst parts so mid-burst partial send never drops text. */
    static String partialBurstRemainder(List<String> parts, int sentCount) {
        if (parts == null || sentCount < 0 || sentCount >= parts.size()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = sentCount; i < parts.size(); i++) {
            String p = parts.get(i);
            if (p == null || p.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(p.trim());
        }
        return sb.toString();
    }

    /** Returns validated international wa.me URL or null (rejects domestic trunk-0 / short strings). */
    static String formatWaMeUrl(String rawPhone) {
        if (rawPhone == null) return null;
        String clean = TextRules.cleanTitle(rawPhone);
        if (clean.isEmpty()) return null;
        boolean hasPlus = clean.startsWith("+");
        String digits = clean.replaceAll("\\D", "");
        if (digits.isEmpty() || digits.startsWith("0")) return null;
        if (hasPlus) {
            return digits.length() >= 8 ? "https://wa.me/" + digits : null;
        }
        return digits.length() >= 11 ? "https://wa.me/" + digits : null;
    }

    /** Safe fragment identifier check for GuideActivity EXTRA_ANCHOR. */
    static boolean isValidGuideAnchor(String anchor) {
        return anchor != null && anchor.matches("^[A-Za-z0-9_-]+$");
    }

    /** Selects the best free-form RemoteInput index before falling back to any input. */
    static int selectFreeFormInputIndex(boolean[] allowFreeForm, boolean[] dataOnly) {
        if (allowFreeForm == null || allowFreeForm.length == 0) return -1;
        int n = allowFreeForm.length;
        for (int i = 0; i < n; i++) {
            boolean isData = dataOnly != null && i < dataOnly.length && dataOnly[i];
            if (allowFreeForm[i] && !isData) return i;
        }
        for (int i = 0; i < n; i++) {
            boolean isData = dataOnly != null && i < dataOnly.length && dataOnly[i];
            if (!isData) return i;
        }
        return 0;
    }

    /** Cursor comparator for scanning all unread EXTRA_MESSAGES entries in chronological order. */
    static boolean isUnreadAdvance(long prevTime, String prevText, long msgTime, String msgText) {
        if (msgText == null || msgText.trim().isEmpty()) return false;
        String mt = msgText.trim();
        if (prevTime == 0L && prevText == null) return true;
        if (msgTime > prevTime) return true;
        if (msgTime == prevTime) {
            return !mt.equals(prevText == null ? "" : prevText.trim());
        }
        return false;
    }
}

