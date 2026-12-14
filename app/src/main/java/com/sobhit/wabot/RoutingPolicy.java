package com.sobhit.wabot;

/**
 * Pure-Java routing policy shared identically between live WaListenerService
 * and Tab 3 Simulator.
 */
final class RoutingPolicy {
    private RoutingPolicy() {
    }

    static final class Input {
        String mode = "DRAFT"; // DRAFT | AUTO | ALERT_ONLY | BUSY_TEMPLATE
        boolean contactEnabled = true;
        boolean overrideSchedule = false;
        boolean paused = false;
        boolean inSchedule = true;
        boolean held = false;
        boolean escalated = false;
        boolean confidential = false;
        boolean media = false;
        boolean hasUrl = false;
        boolean rateLimited = false;
        boolean hasBusyContext = false;
        boolean busyFallback = false;
        boolean aiConfigured = true;
    }

    static final class Decision {
        final String outcome; // IGNORED | HELD | ESCALATE | BLOCKED | ALERT_ONLY | RATE_LIMIT | BUSY_TEMPLATE
                              // | AUTO | DRAFT
        final String reason;
        final boolean callAi;
        final boolean useBusyTemplate;
        final boolean escalated;

        Decision(String outcome, String reason, boolean callAi, boolean useBusyTemplate, boolean escalated) {
            this.outcome = outcome;
            this.reason = reason;
            this.callAi = callAi;
            this.useBusyTemplate = useBusyTemplate;
            this.escalated = escalated;
        }
    }

    static Decision evaluate(Input in) {
        boolean isAuto = "AUTO".equals(in.mode);
        if (!in.contactEnabled) {
            return new Decision("IGNORED", "Contact is muted", false, false, false);
        }
        if (in.paused) {
            return new Decision("IGNORED", "CalmPing is paused or snoozed", false, false, false);
        }
        if (in.escalated) {
            return new Decision("ESCALATE", "Conflict escalation active — AI halted for 30 min", false, false, true);
        }
        if (!in.inSchedule && !in.overrideSchedule) {
            return new Decision("IGNORED", "Outside active hours window", false, false, false);
        }
        if (in.held) {
            return new Decision("HELD", "Paused briefly because you opened or dismissed this chat", false, false,
                    false);
        }
        if ("ALERT_ONLY".equals(in.mode)) {
            return new Decision("ALERT_ONLY", "Contact is set to Alert only", false, false, false);
        }
        if (in.confidential) {
            return new Decision("BLOCKED", "Confidential topic or custom blocklist — needs your reply", false, false,
                    false);
        }
        if (in.media) {
            if (isAuto) {
                if (in.hasBusyContext) {
                    return new Decision("BUSY_TEMPLATE", "Auto-sent Busy note for media/call", false, true, false);
                }
                return new Decision("AUTO", "Auto-reply fallback for media/call", false, false, false);
            }
            return new Decision("BLOCKED", "Media, missed call, or location held for review", false, false, false);
        }
        if (in.hasUrl && !isAuto) {
            return new Decision("BLOCKED", "Link held for review", false, false, false);
        }
        if (in.rateLimited) {
            return new Decision("RATE_LIMIT", "Hourly per-contact or global limit reached", false, false, false);
        }
        if ("BUSY_TEMPLATE".equals(in.mode)) {
            return new Decision("BUSY_TEMPLATE", "Busy note only mode (no AI used)", false, true, false);
        }
        if (!in.aiConfigured) {
            if (isAuto && in.hasBusyContext) {
                return new Decision("BUSY_TEMPLATE", "No AI configured — sent Busy note", false, true, false);
            }
            if (isAuto) {
                return new Decision("AUTO", "Auto-reply fallback (no AI configured)", false, false, false);
            }
            if (in.hasBusyContext && in.busyFallback) {
                return new Decision("BUSY_TEMPLATE", "No AI configured — drafted Busy template", false, true, false);
            }
            return new Decision("DRAFT", "AI provider or model not configured", true, false, false);
        }
        return new Decision(isAuto ? "AUTO" : "DRAFT",
                isAuto ? "Auto-send mode" : "Draft approval mode",
                true, false, false);
    }

    static String resolvePostAiOutcome(String mode, String rawReply, boolean blockedOutput,
            boolean hadError, boolean hasBusyContext, boolean busyFallback) {
        if (hadError || TextRules.isSkip(rawReply) || blockedOutput) {
            if ("AUTO".equals(mode)) {
                return hasBusyContext ? "BUSY_TEMPLATE" : "AUTO";
            }
            if (hadError)
                return "ERROR";
            if (blockedOutput)
                return "BLOCKED";
            return "SKIPPED";
        }
        return "AUTO".equals(mode) ? "AUTO" : "DRAFT";
    }
}