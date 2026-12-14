package com.sobhit.wabot;

/**
 * Pure-Java turn-coalescing conflict escalation tracker (zero Android dependencies).
 * Rapid multi-bubble bursts arriving < 10s apart coalesce into one conversational turn,
 * whereas >= 3 spaced turns inside 180s or any explicit distress keyword escalates for 30m.
 */
final class EscalationTracker {
    private EscalationTracker() { }

    static final long COALESCE_MS = 10_000L;
    static final long WINDOW_MS = 180_000L;
    static final long ESCALATION_MS = 30 * 60 * 1000L;

    static final class State {
        long lastTurnAt;
        int turnCount;
        long escalatedUntil;

        State() { }
        State(long lastTurnAt, int turnCount, long escalatedUntil) {
            this.lastTurnAt = lastTurnAt;
            this.turnCount = turnCount;
            this.escalatedUntil = escalatedUntil;
        }
    }

    /**
     * Records one incoming message against per-contact escalation state.
     *
     * @return true if Conflict Escalation is active after processing this message.
     */
    static boolean recordTurn(State st, long now, long rawNotifWhen, String text, String prevIncoming,
                              long userActiveAt, boolean urgencyMatch, boolean escalateEnabled) {
        if (st == null || !escalateEnabled) return false;
        if (st.escalatedUntil > now) return true;

        // Clear stale escalation timestamps once expired.
        if (st.escalatedUntil > 0 && st.escalatedUntil <= now) st.escalatedUntil = 0L;

        // Guard against identical notification reposts with zero notification timestamp.
        if (rawNotifWhen == 0L && text != null && text.equals(prevIncoming) && !urgencyMatch) {
            return false;
        }

        if ((st.lastTurnAt > 0 && userActiveAt >= st.lastTurnAt)
                || (st.lastTurnAt > 0 && now - st.lastTurnAt > WINDOW_MS)) {
            st.turnCount = 0;
            st.lastTurnAt = 0L;
        }

        if (urgencyMatch) {
            st.turnCount = Math.max(st.turnCount + 1, 3);
            st.lastTurnAt = Math.max(st.lastTurnAt, now);
            st.escalatedUntil = now + ESCALATION_MS;
            return true;
        }

        if (st.lastTurnAt > 0 && now - st.lastTurnAt < COALESCE_MS) {
            st.lastTurnAt = Math.max(st.lastTurnAt, now);
            return false;
        }

        st.turnCount++;
        st.lastTurnAt = Math.max(st.lastTurnAt, now);
        if (st.turnCount >= 3) {
            st.escalatedUntil = now + ESCALATION_MS;
            return true;
        }
        return false;
    }

    static void clear(State st) {
        if (st == null) return;
        st.turnCount = 0;
        st.lastTurnAt = 0L;
        st.escalatedUntil = 0L;
    }
}

