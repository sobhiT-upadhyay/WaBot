package com.sobhit.wabot;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tab 1: Home Dashboard.
 * Strict visual priority: Escalations -> Critical Health -> Pending Queue -> Reconnect
 * -> Hero/Snooze + Busy ETA -> Conditional Setup (8/8).
 */
final class HomeTab {
    private static final String[] BUSY_REASONS = {
            "In a meeting", "Driving", "At work", "Sleeping", "Studying", "Custom"
    };

    private final MainActivity act;
    private final ScrollView scrollView;
    private final LinearLayout root;
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final ExecutorService aiPool = Executors.newSingleThreadExecutor();

    private boolean snoozeExpanded;
    private boolean setupForcedOpen;
    private boolean rebindPending;
    private volatile int openPendingCount;
    private volatile int renderGen;

    HomeTab(MainActivity act) {
        this.act = act;
        this.scrollView = new ScrollView(act);
        this.scrollView.setFillViewport(true);
        UiKit.polishScroll(this.scrollView);
        this.scrollView.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        this.root = new LinearLayout(act);
        this.root.setOrientation(LinearLayout.VERTICAL);
        this.root.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 14), UiKit.dp(act, 16), UiKit.dp(act, 14));
        UiKit.installFocusSink(this.root);
        this.scrollView.addView(this.root);
    }

    View view() { return UiKit.maxWidthContainer(act, scrollView); }

    int pendingCount() { return openPendingCount; }

    void shutdown() {
        ioPool.shutdownNow();
        aiPool.shutdownNow();
    }

    void refresh() {
        final int gen = ++renderGen;
        ioPool.execute(() -> {
            long now = System.currentTimeMillis();
            Prefs.syncBusyExpiry(act, now);

            List<DraftLogic.Item> open = DraftStore.openItems(act);
            List<DraftLogic.Item> escalated = new ArrayList<>();
            List<DraftLogic.Item> queue = new ArrayList<>();
            for (DraftLogic.Item it : open) {
                if ("ESCALATE".equals(it.reason)) escalated.add(it);
                else queue.add(it);
            }
            openPendingCount = open.size();

            boolean aiReady = ReplyEngine.isAiConfigured(act);
            boolean hasBusyFallbackContact = hasBusyTemplateContact();
            List<Prefs.Contact> contacts = Prefs.contacts(act);
            boolean hasPartner = false;
            int scheduleOverrideCount = 0;
            for (Prefs.Contact ct : contacts) {
                if (Prefs.PRESET_PARTNER.equals(ct.preset)) hasPartner = true;
                if (ct.overrideSchedule) scheduleOverrideCount++;
            }

            long busyStart = Prefs.busyStartedAt(act);
            boolean busyActive = Prefs.isBusyActive(act, now);
            int reconHandled = (!busyActive && busyStart > 0) ? ActivityLog.countPartnerHandledSince(act, busyStart) : 0;
            int reconWaiting = (!busyActive && busyStart > 0) ? DraftStore.countOpenPartner(act) : 0;
            String reconLatestContact = (!busyActive && busyStart > 0) ? ActivityLog.latestPartnerContactSince(act, busyStart) : "";
            DraftLogic.Item reconPartnerDraft = findLatestOpenPartner(open);
            String calBusyUntil = (!busyActive && Prefs.getBool(act, "useCal", false))
                    ? CalendarStatus.busyUntilHHmm(act) : "";
            String busyTemplatePreview = busyActive ? ReplyEngine.busyTemplateForCurrentState(act, now) : "";

            final HomeSnapshot snap = new HomeSnapshot(
                    now, escalated, queue, open.size(), aiReady, hasBusyFallbackContact,
                    contacts.size(), hasPartner, scheduleOverrideCount,
                    busyStart, busyActive, reconHandled, reconWaiting, reconLatestContact,
                    reconPartnerDraft, calBusyUntil, busyTemplatePreview);

            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.isDestroyed() || gen != renderGen) return;
                renderSnapshot(snap);
                act.updateNavIndicators();
            });
        });
    }

    private boolean hasBusyTemplateContact() {
        for (Prefs.Contact ct : Prefs.contacts(act)) {
            if (ct.enabled && Prefs.MODE_BUSY_TEMPLATE.equals(ct.mode)) return true;
        }
        return false;
    }

    private static DraftLogic.Item findLatestOpenPartner(List<DraftLogic.Item> open) {
        for (DraftLogic.Item it : open) {
            if (Prefs.PRESET_PARTNER.equals(it.preset)) return it;
        }
        return null;
    }

    private void renderSnapshot(HomeSnapshot s) {
        root.removeAllViews();

        // 1. Pinned Escalated Partner Distress Cards (2dp DANGER stroke)
        for (DraftLogic.Item esc : s.escalated) {
            addBlock(buildEscalationCard(esc, s.now));
        }

        // 2. Critical System Health Banners (FGS Error / Disconnected / DND)
        String fgsErr = Prefs.fgsErr(act);
        if (!fgsErr.isEmpty()) {
            addBlock(buildFgsErrorCard(fgsErr));
        }

        boolean accessOk = WaListenerService.hasNotificationAccess(act);
        boolean listenerOk = WaListenerService.alive;
        if (accessOk && !listenerOk) {
            addBlock(buildDisconnectedCard());
            if (!rebindPending) {
                rebindPending = true;
                root.postDelayed(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    rebindPending = false;
                    if (!WaListenerService.alive) {
                        WaListenerService.requestRebindSafe(act);
                    }
                }, 600);
            }
        }

        NotificationManager nm = act.getSystemService(NotificationManager.class);
        if (s.hasPartner && nm != null && !nm.isNotificationPolicyAccessGranted()) {
            addBlock(buildDndPromptCard());
        }

        // 3. Pending Queue (Drafts & Non-Escalated Needs You)
        if (!s.queue.isEmpty()) {
            addBlock(buildQueueSection(s.queue, s.now));
        }

        // 4. Reconnect Summary Card ("While You Were Away")
        if (s.busyStart > 0 && !s.busyActive && (s.reconHandled > 0 || s.reconWaiting > 0)) {
            addBlock(buildReconnectCard(s));
        }

        // 5. Compact Hero Card + Folded Quick Snooze
        addBlock(buildHeroCard(s));

        // 6. Your Status / Busy ETA Card
        addBlock(buildBusyCard(s));

        // 7. Conditional Setup Checklist (shown when < 8/8 or toggled open via footer chip)
        renderSetupSection(s, accessOk, listenerOk);

        int count = root.getChildCount();
        if (count > 0) {
            View last = root.getChildAt(count - 1);
            if (last.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) last.getLayoutParams()).bottomMargin = 0;
            }
        }
    }

    private void addBlock(View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(act, 14);
        root.addView(v, lp);
    }

    // ---- 1. Pinned Escalation Card
    private View buildEscalationCard(final DraftLogic.Item item, long now) {
        LinearLayout card = UiKit.alertCard(act, UiKit.CARD, UiKit.DANGER, 2);

        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        String name = item.title.isEmpty() ? Prefs.appLabel(item.pkg) : item.title;
        TextView escNameTv = UiKit.text(act, name, 16, UiKit.INK, true);
        escNameTv.setSingleLine(true);
        escNameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams enLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        enLp.rightMargin = UiKit.dp(act, 8);
        hdr.addView(escNameTv, enLp);
        hdr.addView(UiKit.statusChip(act, "Partner Alert", UiKit.DANGER, UiKit.DANGER_TEXT, UiKit.DANGER_SOFT));
        card.addView(hdr);

        String subTime = Prefs.appLabel(item.pkg) + " · " + UiKit.relativeTime(item.createdAt, now) + " · AI paused";
        TextView sub = UiKit.text(act, subTime, 12, UiKit.INK_MUTED, false);
        sub.setPadding(0, UiKit.dp(act, 2), 0, UiKit.dp(act, 8));
        card.addView(sub);

        boolean hasLive = WaListenerService.LIVE_ACTIONS.containsKey(item.id);
        View ipcChip = ipcCapabilityChip(hasLive, !item.draft.isEmpty());
        if (ipcChip != null) card.addView(ipcChip);

        LinearLayout msgBox = new LinearLayout(act);
        msgBox.setOrientation(LinearLayout.VERTICAL);
        msgBox.setBackground(UiKit.roundRect(UiKit.DANGER_SOFT, 0, 0, UiKit.dp(act, 10)));
        msgBox.setPadding(UiKit.dp(act, 12), UiKit.dp(act, 10), UiKit.dp(act, 12), UiKit.dp(act, 10));
        msgBox.addView(UiKit.text(act, item.incoming, 14, UiKit.INK, false));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = UiKit.dp(act, 8);
        card.addView(msgBox, mlp);

        ViewGroup btns = UiKit.flowRow(act, 8, 8);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = UiKit.dp(act, 12);

        if (hasLive) {
            btns.addView(UiKit.primaryButton(act, "Reply", v -> openCustomReplyDialog(item, false)));
        }
        btns.addView(UiKit.secondaryButton(act, "Open Chat", v -> launchOpenChat(item.pkg, item.phone), 44));
        Button resume = UiKit.outlineButton(act, "Resume AI", v -> resumeAiForItem(item), 44);
        resume.setTextColor(UiKit.ACCENT_TEXT);
        btns.addView(resume);
        card.addView(btns, blp);
        return card;
    }

    // ---- 2. Critical Banners
    private View buildFgsErrorCard(String err) {
        LinearLayout card = UiKit.alertCard(act, UiKit.WARN_SOFT, UiKit.WARN, 1);
        card.addView(UiKit.text(act, "Background listener couldn't start", 14.5f, UiKit.WARN_TEXT, true));
        TextView msg = UiKit.text(act, err, 12.5f, UiKit.INK, false);
        msg.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        card.addView(msg);

        ViewGroup row = UiKit.flowRow(act, 8, 8);
        row.addView(UiKit.secondaryButton(act, "Retry", v -> {
            WaListenerService.syncFgsState(act);
            refresh();
        }, 38));
        row.addView(UiKit.outlineButton(act, "Open Guide", v -> act.openGuide("WABOT_FGS_START_FAILED"), 38));
        row.addView(UiKit.outlineButton(act, "Dismiss", v -> {
            Prefs.setFgsErr(act, "");
            refresh();
        }, 38));
        card.addView(row);
        return card;
    }

    private View buildDisconnectedCard() {
        LinearLayout card = UiKit.alertCard(act, UiKit.WARN_SOFT, UiKit.WARN, 1);
        card.addView(UiKit.text(act, "Listener service disconnected", 14.5f, UiKit.WARN_TEXT, true));
        TextView msg = UiKit.text(act,
                "Android or your phone's battery manager stopped the listener after closing. Tap Rebind, set Battery = Unrestricted, enable Autostart, and lock CalmPing in Recents.",
                13, UiKit.INK, false);
        msg.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        card.addView(msg);

        ViewGroup row = UiKit.flowRow(act, 8, 8);
        row.addView(UiKit.secondaryButton(act, "Rebind", v -> triggerRebindFlow(), 40));
        row.addView(UiKit.outlineButton(act, "Battery settings", v ->
                openSettingsSafe(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        "Open Battery settings for CalmPing manually"), 40));
        row.addView(UiKit.outlineButton(act, "Autostart / App Info", v -> openAutostartOrAppInfo(), 40));
        card.addView(row);
        return card;
    }

    private View buildDndPromptCard() {
        LinearLayout card = UiKit.alertCard(act, UiKit.CARD, UiKit.WARN, 1);
        card.addView(UiKit.text(act, "Allow Do Not Disturb bypass for Partner alerts", 14, UiKit.INK, true));
        TextView sub = UiKit.text(act, "Let escalated Partner emergencies ring even when Do Not Disturb is active.",
                12.5f, UiKit.INK_SEC, false);
        sub.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        card.addView(sub);

        ViewGroup row = UiKit.flowRow(act, 8, 8);
        row.addView(UiKit.outlineButton(act, "Grant DND access", v -> {
            try { act.startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); }
            catch (Exception e) { act.toast("Open Sound & Do Not Disturb settings manually"); }
        }, 38));
        row.addView(UiKit.outlineButton(act, "How it works", v -> act.openGuide("conflict-escalation"), 38));
        card.addView(row);
        return card;
    }

    // ---- 3. Pending Queue
    private View buildQueueSection(List<DraftLogic.Item> queue, long now) {
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(UiKit.dp(act, 2), 0, UiKit.dp(act, 2), UiKit.dp(act, 8));
        hdr.addView(UiKit.text(act, "Needs Reply", 16, UiKit.INK, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hdr.addView(UiKit.badgeChip(act, queue.size() + " open", UiKit.WARN_TEXT, UiKit.WARN_SOFT));
        wrap.addView(hdr);

        for (int i = 0; i < queue.size(); i++) {
            DraftLogic.Item it = queue.get(i);
            View card = buildQueueCard(it, now);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < queue.size() - 1) lp.bottomMargin = UiKit.dp(act, 10);
            wrap.addView(card, lp);
        }
        return wrap;
    }

    private View buildQueueCard(final DraftLogic.Item item, long now) {
        LinearLayout card = UiKit.card(act);
        boolean isDraft = DraftLogic.KIND_DRAFT.equals(item.kind);
        boolean hasLive = WaListenerService.LIVE_ACTIONS.containsKey(item.id);

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        String title = item.title.isEmpty() ? Prefs.appLabel(item.pkg) : item.title;
        TextView qTitleTv = UiKit.text(act, title, 15.5f, UiKit.INK, true);
        qTitleTv.setSingleLine(true);
        qTitleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams qtLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        qtLp.rightMargin = UiKit.dp(act, 8);
        top.addView(qTitleTv, qtLp);
        top.addView(queueOutcomeChip(item));
        card.addView(top);

        TextView meta = UiKit.text(act, Prefs.appLabel(item.pkg) + " · " + UiKit.relativeTime(item.createdAt, now),
                12, UiKit.INK_MUTED, false);
        meta.setPadding(0, UiKit.dp(act, 2), 0, UiKit.dp(act, 8));
        card.addView(meta);

        View ipcChip = ipcCapabilityChip(hasLive, !item.draft.isEmpty());
        if (ipcChip != null) card.addView(ipcChip);

        if (!isDraft || "ERROR".equals(item.reason)) {
            String hint = reasonHint(item);
            if (!hint.isEmpty()) {
                TextView rHint = UiKit.text(act, hint, 12.5f,
                        "ERROR".equals(item.reason) ? UiKit.DANGER_TEXT : UiKit.INK_SEC, false);
                rHint.setPadding(0, UiKit.dp(act, 6), 0, 0);
                card.addView(rHint);
            }
        }

        if (!item.incoming.isEmpty()) {
            LinearLayout inBox = new LinearLayout(act);
            inBox.setOrientation(LinearLayout.VERTICAL);
            inBox.setBackground(UiKit.roundRect(UiKit.INPUT_BG, 0, 0, UiKit.dp(act, 8)));
            inBox.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
            inBox.addView(UiKit.text(act, "Incoming", 11.5f, UiKit.INK_MUTED, true));
            inBox.addView(UiKit.text(act, item.incoming, 13.5f, UiKit.INK, false));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.topMargin = UiKit.dp(act, 8);
            card.addView(inBox, ilp);
        }

        if (!item.draft.isEmpty()) {
            LinearLayout dBox = new LinearLayout(act);
            dBox.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = UiKit.dp(act, 8);

            View bar = new View(act);
            bar.setBackground(UiKit.roundRect(UiKit.ACCENT, 0, 0, UiKit.dp(act, 2)));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(UiKit.dp(act, 3), ViewGroup.LayoutParams.MATCH_PARENT);
            blp.rightMargin = UiKit.dp(act, 10);
            dBox.addView(bar, blp);

            LinearLayout txt = new LinearLayout(act);
            txt.setOrientation(LinearLayout.VERTICAL);
            txt.addView(UiKit.text(act, DraftLogic.SRC_BUSY_TEMPLATE.equals(item.source) ? "Busy template draft" : "Suggested reply",
                    11.5f, UiKit.ACCENT_TEXT, true));
            txt.addView(UiKit.text(act, item.draft, 14, UiKit.INK, false));
            dBox.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            card.addView(dBox, dlp);
        }

        ViewGroup actions = UiKit.flowRow(act, 8, 8);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = UiKit.dp(act, 12);

        if (isDraft) {
            if (hasLive) {
                Button sendBtn = UiKit.primaryButton(act, "Send", null);
                sendBtn.setOnClickListener(v -> {
                    UiKit.haptic(v, true);
                    sendBtn.setEnabled(false);
                    sendBtn.setText("Sending...");
                    sendBtn.setAlpha(0.7f);
                    sendQueueItem(item, item.draft, "SENT_APPROVED");
                });
                actions.addView(sendBtn);
                actions.addView(UiKit.secondaryButton(act, "Edit & Send", v -> openCustomReplyDialog(item, true), 44));
            }
            actions.addView(UiKit.outlineButton(act, "Copy & Open Chat", v -> copyDraftAndOpenChat(item), 44));
            if ("ERROR".equals(item.reason)) {
                actions.addView(UiKit.outlineButton(act, "App Permissions", v -> openBackgroundPermissions(), 44));
            }
            if (item.copiedAt > 0) {
                Button doneBtn = UiKit.outlineButton(act, "Mark as Sent", v -> confirmSentManually(item), 44);
                doneBtn.setTextColor(UiKit.ACCENT_TEXT);
                actions.addView(doneBtn);
                actions.addView(UiKit.outlineButton(act, "Dismiss", v -> dismissNeutral(item), 44));
            }
            Button dis = UiKit.outlineButton(act, item.copiedAt > 0 ? "Discard Draft" : "Discard",
                    v -> discardWithFeedback(item), 44);
            dis.setTextColor(UiKit.DANGER_TEXT);
            actions.addView(dis);
        } else {
            // Non-escalation NEEDS_YOU
            if (hasLive) {
                actions.addView(UiKit.primaryButton(act, "Reply", v -> openCustomReplyDialog(item, false)));
            }
            if (("SKIPPED".equals(item.reason) || "ERROR".equals(item.reason))
                    && item.draft.isEmpty() && ReplyEngine.isAiConfigured(act)) {
                Button retryBtn = UiKit.secondaryButton(act, "Retry AI", null, 44);
                retryBtn.setOnClickListener(v -> retryAiForItem(item, retryBtn));
                actions.addView(retryBtn);
            }
            if (!item.draft.isEmpty()) {
                actions.addView(UiKit.secondaryButton(act, "Copy & Open Chat", v -> copyDraftAndOpenChat(item), 44));
            } else {
                actions.addView(UiKit.outlineButton(act, "Open Chat", v -> launchOpenChat(item.pkg, item.phone), 44));
            }
            if ("ERROR".equals(item.reason) && !item.draft.isEmpty()) {
                actions.addView(UiKit.outlineButton(act, "App Permissions", v -> openBackgroundPermissions(), 44));
            }
            if (item.copiedAt > 0) {
                Button doneBtn = UiKit.outlineButton(act, "Mark as Sent", v -> confirmSentManually(item), 44);
                doneBtn.setTextColor(UiKit.ACCENT_TEXT);
                actions.addView(doneBtn);
            }
            actions.addView(UiKit.outlineButton(act, "Dismiss", v -> dismissNeutral(item), 44));
        }

        card.addView(actions, alp);
        return card;
    }

    private View ipcCapabilityChip(boolean hasLive, boolean hasDraft) {
        if (hasLive) return null;
        return hasDraft
                ? UiKit.statusChip(act, "Notification cleared — Copy & Open Chat", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT)
                : UiKit.statusChip(act, "Notification cleared — Open Chat", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT);
    }

    private static String reasonHint(DraftLogic.Item item) {
        String reason = item == null ? "" : item.reason;
        if ("SKIPPED".equals(reason)) return "Reply manually or tap Retry AI.";
        if ("BLOCKED".equals(reason)) return "Confidential topic — needs your personal reply.";
        if ("RATE_LIMIT".equals(reason)) return "Hourly auto-reply cap reached for this chat.";
        if ("ALERT_ONLY".equals(reason)) return "Contact is set to Alert-only mode.";
        if ("ERROR".equals(reason)) {
            return (item != null && !item.draft.isEmpty())
                    ? "Direct reply failed — check App Permissions or tap Copy & Open Chat."
                    : "AI reply failed — tap Retry AI or reply manually.";
        }
        return "";
    }

    private View queueOutcomeChip(DraftLogic.Item item) {
        if ("ERROR".equals(item.reason)) {
            return UiKit.statusChip(act, "Error", UiKit.DANGER, UiKit.DANGER_TEXT, UiKit.DANGER_SOFT);
        }
        if (DraftLogic.KIND_DRAFT.equals(item.kind)) {
            return UiKit.statusChip(act, "Draft", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
        }
        String label = "BLOCKED".equals(item.reason) ? "Confidential"
                : "RATE_LIMIT".equals(item.reason) ? "Rate limit"
                : "ALERT_ONLY".equals(item.reason) ? "Alert only"
                : "SKIPPED".equals(item.reason) ? "Skipped" : "Needs you";
        return UiKit.statusChip(act, label, UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT);
    }

    // ---- 4. Reconnect Summary Card
    private View buildReconnectCard(HomeSnapshot s) {
        LinearLayout card = UiKit.alertCard(act, UiKit.ACCENT_SOFT, UiKit.ACCENT, 1);
        SimpleDateFormat hhmm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        String window = hhmm.format(new Date(s.busyStart)) + "–" + hhmm.format(new Date(s.now));
        card.addView(UiKit.text(act, "While You Were Away (" + window + ")", 15, UiKit.INK, true));

        String summary = s.reconHandled + " Partner " + (s.reconHandled == 1 ? "reply" : "replies") + " handled · "
                + s.reconWaiting + " waiting";
        TextView sub = UiKit.text(act, summary, 13.5f, UiKit.ACCENT_TEXT, true);
        sub.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        card.addView(sub);

        ViewGroup row = UiKit.flowRow(act, 8, 8);
        if (s.reconPartnerDraft != null) {
            row.addView(UiKit.primaryButton(act, "Copy & Open Partner Chat", v -> copyDraftAndOpenChat(s.reconPartnerDraft)));
        } else if (!s.reconLatestContact.isEmpty()) {
            Prefs.Contact partner = Prefs.find(act, s.reconLatestContact);
            if (partner != null) {
                row.addView(UiKit.primaryButton(act, "Open " + partner.name + "'s Chat",
                        v -> launchOpenChat("com.whatsapp", partner.phone)));
            }
        }
        row.addView(UiKit.outlineButton(act, "Dismiss Summary", v -> {
            Prefs.dismissReconnectSummary(act);
            refresh();
        }, 44));
        card.addView(row);
        return card;
    }

    // ---- 5. Compact Hero + Folded Quick Snooze
    private View buildHeroCard(HomeSnapshot s) {
        LinearLayout card = UiKit.card(act);
        long snooze = Prefs.snoozeUntil(act);
        boolean paused = Prefs.pausedFlag(act);
        boolean snoozed = !paused && s.now < snooze;

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, 0, 0, UiKit.dp(act, 10));

        LinearLayout left = new LinearLayout(act);
        left.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleRow = new LinearLayout(act);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = UiKit.dot(act, paused ? UiKit.DANGER : snoozed ? UiKit.WARN : UiKit.ACCENT);
        ((LinearLayout.LayoutParams) dot.getLayoutParams()).rightMargin = UiKit.dp(act, 8);
        titleRow.addView(dot);

        String title = paused ? "Paused"
                : snoozed ? ("Snoozed until " + fmtHm(minutesOfDay(snooze)))
                : "Active";
        titleRow.addView(UiKit.text(act, title, 20, UiKit.INK, true));
        left.addView(titleRow);

        String overrideNote = s.scheduleOverrideCount > 0
                ? " (" + s.scheduleOverrideCount + (s.scheduleOverrideCount == 1 ? " contact overrides" : " contacts override") + ")"
                : "";
        String subText;
        String drop = Prefs.getStr(act, "lastDrop", "");
        if (paused) subText = "All auto-replies and drafts are stopped";
        else if (snoozed) subText = "Replies resume automatically at " + fmtHm(minutesOfDay(snooze));
        else if (!drop.isEmpty()) subText = "Last ignored: " + drop;
        else if (Prefs.scheduleOn(act)) {
            subText = "Active " + fmtHm(Prefs.schedStart(act)) + "–" + fmtHm(Prefs.schedEnd(act)) + overrideNote;
        } else if (LocalLlm.isSupported() && "local".equals(Prefs.primaryProvider(act)) && LocalLlm.isReady(act)) {
            subText = "Listening offline on device";
        } else {
            subText = "Listening for " + s.contactCount + (s.contactCount == 1 ? " contact" : " contacts");
        }
        TextView subTv = UiKit.text(act, subText, 13, UiKit.INK_SEC, false);
        subTv.setPadding(UiKit.dp(act, 14), UiKit.dp(act, 2), 0, 0);
        left.addView(subTv);
        top.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(top);

        card.addView(UiKit.divider(act));

        LinearLayout swWrap = new LinearLayout(act);
        swWrap.setOrientation(LinearLayout.VERTICAL);
        swWrap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 4));
        UiKit.switchRow(swWrap, act, "Pause all replies", "Instantly stops auto-replies and drafts",
                paused, on -> {
                    Prefs.setPaused(act, on);
                    WaListenerService.syncFgsState(act);
                    refresh();
                });
        card.addView(swWrap);

        // Compact Quick snooze foldout (auto-open only while snoozed or toggled)
        boolean showSnooze = snoozed || snoozeExpanded;
        LinearLayout snHdr = new LinearLayout(act);
        snHdr.setOrientation(LinearLayout.HORIZONTAL);
        snHdr.setGravity(Gravity.CENTER_VERTICAL);
        snHdr.setMinimumHeight(UiKit.dp(act, 48));
        snHdr.setBackground(UiKit.rippleRound(0x00000000, 0, 0, UiKit.dp(act, 8), 0x101F1B16));
        snHdr.setContentDescription("Quick snooze, " + (showSnooze ? "expanded" : "collapsed"));
        snHdr.addView(UiKit.text(act, "Quick snooze", 13, UiKit.INK_SEC, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView chv = new ImageView(act);
        chv.setImageResource(UiKit.icon(act, "ic_chevron"));
        chv.setRotation(showSnooze ? 180f : 0f);
        snHdr.addView(chv, new LinearLayout.LayoutParams(UiKit.dp(act, 16), UiKit.dp(act, 16)));
        card.addView(snHdr);

        final ViewGroup row = UiKit.flowRow(act, 6, 6);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = UiKit.dp(act, 6);
        row.addView(UiKit.pillButton(act, "1h", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT,
                v -> applySnooze(System.currentTimeMillis() + 3600_000L)));
        row.addView(UiKit.pillButton(act, "4h", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT,
                v -> applySnooze(System.currentTimeMillis() + 4 * 3600_000L)));
        row.addView(UiKit.pillButton(act, "Till 08:00", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
            Calendar c = Calendar.getInstance();
            c.set(Calendar.HOUR_OF_DAY, 8);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            if (c.getTimeInMillis() <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_YEAR, 1);
            applySnooze(c.getTimeInMillis());
        }));
        Button clr = UiKit.pillButton(act, "Clear", snoozed, UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT,
                v -> applySnooze(0));
        clr.setEnabled(snoozed);
        clr.setAlpha(snoozed ? 1f : 0.45f);
        row.addView(clr);
        row.setVisibility(showSnooze ? View.VISIBLE : View.GONE);
        card.addView(row, rlp);

        snHdr.setOnClickListener(v -> {
            boolean next = row.getVisibility() != View.VISIBLE;
            snoozeExpanded = next;
            row.animate().cancel();
            if (next) {
                row.setVisibility(View.VISIBLE);
                if (!UiKit.reducedMotion(act)) {
                    row.setAlpha(0f);
                    row.setTranslationY(UiKit.dp(act, 4));
                    row.animate().alpha(1f).translationY(0f)
                            .setDuration(UiKit.DUR_FAST).setInterpolator(UiKit.EASE_OUT).start();
                } else {
                    row.setAlpha(1f);
                    row.setTranslationY(0f);
                }
            } else {
                row.setVisibility(View.GONE);
                row.setAlpha(1f);
                row.setTranslationY(0f);
            }
            chv.animate().rotation(next ? 180f : 0f)
                    .setDuration(UiKit.DUR_FAST).setInterpolator(UiKit.EASE_OUT).start();
            snHdr.setContentDescription("Quick snooze, " + (next ? "expanded" : "collapsed"));
        });

        return card;
    }

    private void applySnooze(long until) {
        Prefs.snoozeUntil(act, until);
        WaListenerService.syncFgsState(act);
        snoozeExpanded = until > 0;
        act.toast(until == 0 ? "Snooze cancelled" : "Snoozed until " + fmtHm(minutesOfDay(until)));
        refresh();
    }

    // ---- 6. Your Status / Busy ETA Card
    private View buildBusyCard(HomeSnapshot s) {
        LinearLayout card = UiKit.card(act);
        String activeReason = Prefs.busyReason(act);

        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.addView(UiKit.text(act, "Busy Status", 16, UiKit.INK, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (s.busyActive) {
            String until = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(Prefs.busyUntil(act)));
            hdr.addView(UiKit.statusChip(act, "Until " + until, UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT));
        }
        card.addView(hdr);

        TextView sub = UiKit.text(act,
                "Share what you're doing and when you'll be back.",
                12.5f, UiKit.INK_SEC, false);
        sub.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        card.addView(sub);

        if (s.busyActive && Prefs.paused(act)) {
            LinearLayout warn = UiKit.innerCard(act);
            warn.setBackground(UiKit.roundRect(UiKit.WARN_SOFT, UiKit.WARN, UiKit.dp(act, 1), UiKit.dp(act, 10)));
            warn.addView(UiKit.text(act, "CalmPing is currently paused — Busy status won't auto-reply until you resume.",
                    12.5f, UiKit.WARN_TEXT, true));
            Button res = UiKit.outlineButton(act, "Resume replies", v -> {
                Prefs.setPaused(act, false);
                WaListenerService.syncFgsState(act);
                refresh();
            }, 36);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = UiKit.dp(act, 8);
            warn.addView(res, rlp);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.bottomMargin = UiKit.dp(act, 10);
            card.addView(warn, wlp);
        }

        ViewGroup reasonPills = UiKit.flowRow(act, 6, 6);
        for (final String label : BUSY_REASONS) {
            boolean isCustom = "Custom".equals(label);
            boolean sel = s.busyActive && (isCustom ? isCustomBusyReason(activeReason) : label.equalsIgnoreCase(activeReason));
            reasonPills.addView(UiKit.pillButton(act, label, sel, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                if (isCustom) openCustomBusyDialog(activeReason);
                else {
                    long curUntil = Prefs.busyUntil(act);
                    long targetUntil = curUntil > System.currentTimeMillis()
                            ? curUntil
                            : System.currentTimeMillis() + 60 * 60_000L;
                    Prefs.startBusy(act, label, targetUntil, System.currentTimeMillis());
                    refresh();
                }
            }));
        }
        card.addView(reasonPills);

        ViewGroup durRow = UiKit.flowRow(act, 6, 6);
        LinearLayout.LayoutParams drp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        drp.topMargin = UiKit.dp(act, 8);
        String chosenReason = activeReason.isEmpty() ? "Busy" : activeReason;
        durRow.addView(UiKit.pillButton(act, "30m", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT,
                v -> setBusyDuration(chosenReason, 30)));
        durRow.addView(UiKit.pillButton(act, "1h", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT,
                v -> setBusyDuration(chosenReason, 60)));
        durRow.addView(UiKit.pillButton(act, "2h", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT,
                v -> setBusyDuration(chosenReason, 120)));
        durRow.addView(UiKit.pillButton(act, "Pick time", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT,
                v -> pickBusyClock(chosenReason)));
        if (s.busyActive) {
            durRow.addView(UiKit.pillButton(act, "+30m", false, UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT, v -> {
                Prefs.extendBusy30m(act, System.currentTimeMillis());
                refresh();
            }));
            Button freeBtn = UiKit.pillButton(act, "I'm free", false, UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                Prefs.clearBusy(act, System.currentTimeMillis());
                refresh();
            });
            freeBtn.setTextColor(UiKit.INK);
            freeBtn.setBackground(UiKit.rippleRound(UiKit.RAISED, UiKit.HAIRLINE_STRONG, UiKit.dp(act, 1), UiKit.dp(act, 999), 0x161F1B16));
            durRow.addView(freeBtn);
        }
        card.addView(durRow, drp);

        if (s.busyActive && !s.busyTemplatePreview.isEmpty()) {
            TextView prev = UiKit.text(act, "Will reply: \"" + s.busyTemplatePreview + "\"", 12.5f, UiKit.ACCENT_TEXT, false);
            prev.setPadding(0, UiKit.dp(act, 10), 0, 0);
            card.addView(prev);
        } else if (!s.calBusyUntil.isEmpty()) {
            TextView cal = UiKit.text(act, "Calendar fallback active: busy until " + s.calBusyUntil,
                    12.5f, UiKit.INK_SEC, false);
            cal.setPadding(0, UiKit.dp(act, 10), 0, 0);
            card.addView(cal);
        }

        return card;
    }

    private static boolean isCustomBusyReason(String reason) {
        if (reason == null || reason.isEmpty()) return false;
        for (String r : BUSY_REASONS) {
            if (!"Custom".equals(r) && r.equalsIgnoreCase(reason)) return false;
        }
        return true;
    }

    private void setBusyDuration(String reason, int minutes) {
        long now = System.currentTimeMillis();
        Prefs.startBusy(act, reason, now + minutes * 60_000L, now);
        refresh();
    }

    private void pickBusyClock(final String reason) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.MINUTE, 60);
        TimePickerDialog dlg = new TimePickerDialog(act, (v, h, m) -> {
            Calendar target = Calendar.getInstance();
            target.set(Calendar.HOUR_OF_DAY, h);
            target.set(Calendar.MINUTE, m);
            target.set(Calendar.SECOND, 0);
            if (target.getTimeInMillis() <= System.currentTimeMillis()) target.add(Calendar.DAY_OF_YEAR, 1);
            Prefs.startBusy(act, reason, target.getTimeInMillis(), System.currentTimeMillis());
            refresh();
        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true);
        dlg.show();
    }

    private void openCustomBusyDialog(String current) {
        final EditText et = UiKit.field(act, "e.g. At the gym, On a call", current, InputType.TYPE_CLASS_TEXT, 1);
        LinearLayout wrap = new LinearLayout(act);
        wrap.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 12), UiKit.dp(act, 20), UiKit.dp(act, 4));
        wrap.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle("Custom busy reason")
                .setView(wrap)
                .setPositiveButton("Set busy (1h)", (d, w) -> {
                    UiKit.hideKeyboardFromView(et);
                    UiKit.hideKeyboard(act);
                    String txt = et.getText().toString().trim();
                    if (!txt.isEmpty()) {
                        long now = System.currentTimeMillis();
                        Prefs.startBusy(act, txt, now + 60 * 60_000L, now);
                        refresh();
                    }
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    UiKit.hideKeyboardFromView(et);
                    UiKit.hideKeyboard(act);
                })
                .create());
    }

    // ---- 7. Conditional Setup Checklist (8/8)
    private void renderSetupSection(HomeSnapshot s, boolean accessOk, boolean listenerOk) {
        boolean notifOk = Build.VERSION.SDK_INT < 33
                || act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean contactsOk = act.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        PowerManager pm = act.getSystemService(PowerManager.class);
        boolean batteryOk = pm == null || pm.isIgnoringBatteryOptimizations(act.getPackageName());
        boolean step5Ok = s.aiReady || (Prefs.busyFallback(act) && s.hasBusyFallbackContact);
        boolean contactOk = s.contactCount > 0;
        boolean unpausedOk = !Prefs.paused(act);

        int pass = (accessOk ? 1 : 0) + (notifOk ? 1 : 0) + (contactsOk ? 1 : 0) + (batteryOk ? 1 : 0)
                + (step5Ok ? 1 : 0) + (listenerOk ? 1 : 0) + (contactOk ? 1 : 0) + (unpausedOk ? 1 : 0);
        boolean allOk = pass == 8;

        if (allOk && !setupForcedOpen) {
            LinearLayout compact = UiKit.card(act);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            ImageView ic = new ImageView(act);
            ic.setImageResource(UiKit.icon(act, "ic_check"));
            LinearLayout.LayoutParams icp = new LinearLayout.LayoutParams(UiKit.dp(act, 18), UiKit.dp(act, 18));
            icp.rightMargin = UiKit.dp(act, 10);
            row.addView(ic, icp);

            LinearLayout txtCol = new LinearLayout(act);
            txtCol.setOrientation(LinearLayout.VERTICAL);
            txtCol.addView(UiKit.text(act, "Setup complete", 14.5f, UiKit.INK, true));
            txtCol.addView(UiKit.text(act, "All checks active · Tap to review", 12, UiKit.INK_MUTED, false));
            row.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            row.addView(UiKit.badgeChip(act, "8/8", UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT));

            ImageView chv = new ImageView(act);
            chv.setImageResource(UiKit.icon(act, "ic_chevron"));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(UiKit.dp(act, 16), UiKit.dp(act, 16));
            clp.leftMargin = UiKit.dp(act, 8);
            row.addView(chv, clp);

            compact.addView(row);
            compact.setBackground(UiKit.rippleRound(UiKit.CARD, UiKit.HAIRLINE, UiKit.dp(act, 1), UiKit.dp(act, 14), 0x121F1B16));
            compact.setClickable(true);
            compact.setFocusable(true);
            compact.setContentDescription("Setup complete, 8 of 8 checks active. Tap to review.");
            compact.setOnClickListener(v -> {
                setupForcedOpen = true;
                refresh();
            });
            addBlock(compact);
            return;
        }

        LinearLayout card = UiKit.card(act);
        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(0, 0, 0, UiKit.dp(act, 10));

        ImageView ic = new ImageView(act);
        ic.setImageResource(UiKit.icon(act, allOk ? "ic_check" : "ic_alert"));
        LinearLayout.LayoutParams icp = new LinearLayout.LayoutParams(UiKit.dp(act, 18), UiKit.dp(act, 18));
        icp.rightMargin = UiKit.dp(act, 8);
        hdr.addView(ic, icp);

        hdr.addView(UiKit.text(act, allOk ? "Setup complete" : "Setup needed", 16, UiKit.INK, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hdr.addView(UiKit.badgeChip(act, pass + "/8", allOk ? UiKit.ACCENT_TEXT : UiKit.WARN_TEXT,
                allOk ? UiKit.ACCENT_SOFT : UiKit.WARN_SOFT));
        if (allOk) {
            Button hide = UiKit.outlineButton(act, "Hide", v -> {
                setupForcedOpen = false;
                refresh();
            }, 34);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.leftMargin = UiKit.dp(act, 8);
            hdr.addView(hide, hlp);
        }
        card.addView(hdr);

        // 1/8 Notification access (Restricted settings 2-line helper)
        card.addView(checkRowWithRestrictedHelp(accessOk));
        // 2/8 Notifications
        card.addView(checkRow("2. Draft notifications", notifOk, "Allow",
                () -> act.requestAppPermission(Manifest.permission.POST_NOTIFICATIONS, MainActivity.RC_PERM_NOTIF)));
        // 3/8 Contacts
        card.addView(checkRow("3. Contacts access", contactsOk, "Allow",
                () -> act.requestAppPermission(Manifest.permission.READ_CONTACTS, MainActivity.RC_PERM_CONTACTS)));
        // 4/8 Battery optimization
        card.addView(checkRow("4. Battery optimization off", batteryOk, "Open",
                () -> openSettingsSafe(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        "Open Battery settings for CalmPing manually")));
        // 5/8 AI configured or Busy template active -> cross-tab jump to Tab 3
        String step5Label = CloudLlm.isSupported()
                ? "5. Cloud API key saved (or Busy template)"
                : "5. Offline model or Busy template";
        card.addView(checkRow(step5Label, step5Ok, "Set up", () -> act.switchTab(2, true)));
        // 6/8 Listener connected
        card.addView(checkRow("6. Listener service connected", listenerOk, "Rebind", this::triggerRebindFlow));
        // 7/8 Contact added -> cross-tab jump to Tab 2
        card.addView(checkRow("7. At least one contact added", contactOk, "Add", () -> act.switchTab(1, true)));
        // 8/8 Unpaused
        card.addView(checkRow("8. Not paused (master switch off)", unpausedOk, "Resume", () -> {
            Prefs.setPaused(act, false);
            WaListenerService.syncFgsState(act);
            refresh();
        }));

        addBlock(card);
    }

    private View checkRowWithRestrictedHelp(boolean ok) {
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 6));

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = new ImageView(act);
        ic.setImageResource(UiKit.icon(act, ok ? "ic_check" : "ic_alert"));
        LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(UiKit.dp(act, 18), UiKit.dp(act, 18));
        iclp.rightMargin = UiKit.dp(act, 10);
        top.addView(ic, iclp);
        top.addView(UiKit.text(act, "1. Notification access", 13.5f, ok ? UiKit.INK_SEC : UiKit.INK, !ok),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!ok) {
            top.addView(UiKit.outlineButton(act, "Open", v ->
                    openSettingsSafe(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                            "Open Notification Access in Android Settings"), 36));
        }
        wrap.addView(top);

        if (!ok) {
            TextView hint = UiKit.text(act, "Greyed out? App Info -> ⋮ -> Allow restricted settings",
                    12, UiKit.INK_MUTED, false);
            hint.setPadding(UiKit.dp(act, 28), UiKit.dp(act, 2), 0, UiKit.dp(act, 4));
            wrap.addView(hint);

            Button appInfo = UiKit.outlineButton(act, "Allow Restricted Settings", v -> {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", act.getPackageName(), null));
                act.startActivity(i);
            }, 34);
            LinearLayout.LayoutParams ailp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ailp.leftMargin = UiKit.dp(act, 28);
            wrap.addView(appInfo, ailp);
        }
        return wrap;
    }

    private View checkRow(String label, boolean ok, String fixLabel, final Runnable onFix) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(UiKit.dp(act, 38));
        row.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 4));

        ImageView ic = new ImageView(act);
        ic.setImageResource(UiKit.icon(act, ok ? "ic_check" : "ic_alert"));
        LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(UiKit.dp(act, 18), UiKit.dp(act, 18));
        iclp.rightMargin = UiKit.dp(act, 10);
        row.addView(ic, iclp);

        row.addView(UiKit.text(act, label, 13.5f, ok ? UiKit.INK_SEC : UiKit.INK, !ok),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!ok && onFix != null) {
            row.addView(UiKit.outlineButton(act, fixLabel, v -> onFix.run(), 34));
        }
        return row;
    }

    // ---- Queue Actions
    private void retryAiForItem(final DraftLogic.Item item, final Button retryBtn) {
        retryBtn.setEnabled(false);
        retryBtn.setText("Generating...");
        aiPool.execute(() -> {
            final Context app = act.getApplicationContext();
            try {
                Prefs.Contact ct = Prefs.findById(app, item.contactId);
                String note = ct != null ? ct.note : "";
                String preset = ct != null ? ct.preset : item.preset;
                boolean isAuto = ct != null && Prefs.MODE_AUTO.equals(ct.mode);
                String promptIn = TextRules.stripMediaCaptionPrefix(item.incoming);
                boolean confidential = TextRules.sensitive(promptIn, Prefs.extraBlock(app));
                if (confidential || (!isAuto && (TextRules.media(item.incoming) || TextRules.containsUrl(promptIn)))) {
                    act.runOnUiThread(() -> {
                        if (act.isFinishing() || act.isDestroyed()) return;
                        retryBtn.setEnabled(true);
                        retryBtn.setText("Retry AI");
                        act.toast(confidential ? "Confidential topic — reply manually" : "Held by safety rules — reply manually");
                    });
                    return;
                }
                ReplyEngine.Result res = ReplyEngine.get(app).reply(
                        app, item.unifiedKey, note, preset, promptIn, false);
                String txt = res == null ? "" : res.text;
                boolean badOut = TextRules.isSkip(txt)
                        || TextRules.sensitive(txt, Prefs.extraBlock(app))
                        || (!isAuto && TextRules.containsUrl(txt));
                if (badOut && isAuto) {
                    txt = ReplyEngine.autoFallbackForCurrentState(
                            app, item.unifiedKey, preset, item.incoming, System.currentTimeMillis());
                    badOut = false;
                }
                if (!badOut) {
                    if (ct != null && ct.tag) txt = "(auto-reply) " + txt;
                    item.draft = txt;
                    item.kind = DraftLogic.KIND_DRAFT;
                    item.source = DraftLogic.SRC_AI;
                    item.reason = "DRAFT";
                    DraftStore.upsert(app, item);
                    ActivityLog.add(app, Prefs.logName(item.pkg, item.title), "DRAFT",
                            item.incoming, txt, preset);
                    act.runOnUiThread(() -> {
                        if (act.isFinishing() || act.isDestroyed()) return;
                        act.toast("Draft ready to review or send");
                        refresh();
                    });
                } else {
                    act.runOnUiThread(() -> {
                        if (act.isFinishing() || act.isDestroyed()) return;
                        retryBtn.setEnabled(true);
                        retryBtn.setText("Retry AI");
                        act.toast("AI could not generate a safe reply — tap Reply");
                    });
                }
            } catch (Exception e) {
                final String msg = TextRules.redactSecrets(e.getMessage() == null ? "Retry failed" : e.getMessage());
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    retryBtn.setEnabled(true);
                    retryBtn.setText("Retry AI");
                    act.toast(msg);
                });
            }
        });
    }

    private void openCustomReplyDialog(final DraftLogic.Item item, final boolean isEdit) {
        final EditText et = UiKit.field(act, "Write your reply...", item.draft, InputType.TYPE_CLASS_TEXT, 3);
        LinearLayout wrap = new LinearLayout(act);
        wrap.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 12), UiKit.dp(act, 20), UiKit.dp(act, 4));
        wrap.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle((isEdit ? "Edit draft for " : "Reply to ") + (item.title.isEmpty() ? Prefs.appLabel(item.pkg) : item.title))
                .setView(wrap)
                .setPositiveButton("Send", (d, w) -> {
                    UiKit.hideKeyboardFromView(et);
                    UiKit.hideKeyboard(act);
                    String txt = et.getText().toString().trim();
                    if (!txt.isEmpty()) sendQueueItem(item, txt, isEdit ? "SENT_EDITED" : "SENT_APPROVED");
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    UiKit.hideKeyboardFromView(et);
                    UiKit.hideKeyboard(act);
                })
                .create());
    }

    private void sendQueueItem(final DraftLogic.Item item, final String replyText, final String logKind) {
        final WaListenerService.Pending p = WaListenerService.CACHE.get(item.unifiedKey);
        final Notification.Action actHandle = WaListenerService.refreshLiveAction(
                p, WaListenerService.LIVE_ACTIONS.get(item.id));
        if (actHandle == null) {
            act.toast("Chat notification cleared — tap Copy & Open Chat to paste");
            refresh();
            return;
        }
        final List<String> parts = TextRules.split(replyText);
        final int expectedGen = p == null ? -1 : p.gen;
        final String logName = Prefs.logName(item.pkg, item.title);
        final String cleanOld = item.draft == null ? "" : item.draft.replaceFirst("^\\(auto-reply\\) ", "");
        final String cleanNew = replyText.replaceFirst("^\\(auto-reply\\) ", "");

        WaListenerService.sendBurst(act.getApplicationContext(), actHandle, p, expectedGen, parts,
                (sentCount, totalCount, errMsg) -> ioPool.execute(() -> {
                    long now = System.currentTimeMillis();
                    Context app = act.getApplicationContext();
                    NotificationManager nm = app.getSystemService(NotificationManager.class);
                    Prefs.Contact ct = Prefs.findById(app, item.contactId);
                    String preset = ct != null ? ct.preset : item.preset;
                    String tier = ct != null ? ct.tier() : ReplyStore.tierForPreset(preset);

                    if (sentCount == totalCount && totalCount > 0) {
                        if ("SENT_EDITED".equals(logKind) && DraftLogic.canTrainFrom(item) && !cleanOld.isEmpty()) {
                            ReplyEngine.get(app).addNegative(item.incoming, cleanOld, tier);
                        }
                        DraftStore.markStatus(app, item.id, DraftLogic.ST_SENT);
                        WaListenerService.LIVE_ACTIONS.remove(item.id);
                        if (nm != null) {
                            nm.cancel(item.id.hashCode());
                            if ("ESCALATE".equals(item.reason)) {
                                Prefs.clearEscalation(app, item.contactId);
                                nm.cancel((item.contactId + "|escalate").hashCode());
                            }
                        }
                        ActivityLog.add(app, logName, logKind, item.incoming, replyText, preset);
                        History.add(app, item.unifiedKey, "me", replyText);
                        if (!item.contactId.isEmpty()) {
                            Prefs.recordOutcome(app, item.contactId,
                                    "SENT_EDITED".equals(logKind) ? "Sent edited" : "Sent draft", now);
                        }
                        if (DraftLogic.canTrainFrom(item)) {
                            ReplyEngine.get(app).addPositive(item.incoming, cleanNew, tier);
                        }
                        act.toast("Sent");
                    } else if (sentCount > 0) {
                        String sentPrefix = String.join("\n", parts.subList(0, sentCount));
                        String rem = DraftLogic.partialBurstRemainder(parts, sentCount);
                        History.add(app, item.unifiedKey, "me", sentPrefix);
                        item.draft = rem;
                        item.kind = DraftLogic.KIND_NEEDS_YOU;
                        item.source = DraftLogic.SRC_ALERT;
                        item.reason = "ERROR";
                        DraftStore.upsert(app, item);
                        ActivityLog.add(app, logName, "ERROR", item.incoming,
                                "WABOT_PARTIAL_SEND: sent " + sentCount + "/" + totalCount + " (" + errMsg + ")", preset);
                        act.toast("WABOT_PARTIAL_SEND: Remaining lines saved in Queue");
                    } else {
                        WaListenerService.LIVE_ACTIONS.remove(item.id);
                        if (nm != null) nm.cancel(item.id.hashCode());
                        item.draft = replyText;
                        item.reason = "ERROR";
                        DraftStore.upsert(app, item);
                        String detail = (errMsg != null && errMsg.startsWith("WABOT_"))
                                ? errMsg
                                : ("WABOT_IPC_EXPIRED: manual send failed (" + errMsg + ")");
                        ActivityLog.add(app, logName, "ERROR", item.incoming, detail, preset);
                        Prefs.bumpDraftRev(app);
                        act.toast(detail.startsWith("WABOT_IPC_TIMEOUT")
                                ? "WABOT_IPC_TIMEOUT: Blocked by background limits — check App Permissions or Copy & Open Chat"
                                : "WABOT_IPC_EXPIRED: Notification cleared — tap Copy & Open Chat");
                    }
                    refresh();
                }));
    }

    private void copyDraftAndOpenChat(final DraftLogic.Item item) {
        String cleanDraft = (item.draft == null ? "" : item.draft).replaceFirst("^\\(auto-reply\\) ", "").trim();
        if (!cleanDraft.isEmpty()) {
            ClipboardManager cm = act.getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("CalmPing reply", cleanDraft));
            ioPool.execute(() -> DraftStore.markCopied(act.getApplicationContext(), item.id, System.currentTimeMillis()));
            act.toast("Copied reply to clipboard — paste in chat");
        }
        launchOpenChat(item.pkg, item.phone);
        refresh();
    }

    private void confirmSentManually(final DraftLogic.Item item) {
        ioPool.execute(() -> {
            Context app = act.getApplicationContext();
            DraftStore.markStatus(app, item.id, DraftLogic.ST_SENT);
            WaListenerService.LIVE_ACTIONS.remove(item.id);
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(item.id.hashCode());
            Prefs.Contact ct = Prefs.findById(app, item.contactId);
            String preset = ct != null ? ct.preset : item.preset;
            String tier = ct != null ? ct.tier() : ReplyStore.tierForPreset(preset);
            String clean = item.draft == null ? "" : item.draft.replaceFirst("^\\(auto-reply\\) ", "").trim();
            ActivityLog.add(app, Prefs.logName(item.pkg, item.title), "SENT_APPROVED", item.incoming, clean, preset);
            if (!clean.isEmpty()) {
                History.add(app, item.unifiedKey, "me", clean);
                if (DraftLogic.canTrainFrom(item)) {
                    ReplyEngine.get(app).addPositive(item.incoming, clean, tier);
                }
            }
            if (!item.contactId.isEmpty()) Prefs.recordOutcome(app, item.contactId, "Sent manually", System.currentTimeMillis());
            act.toast("Marked as sent");
            refresh();
        });
    }

    private void dismissNeutral(final DraftLogic.Item item) {
        ioPool.execute(() -> {
            Context app = act.getApplicationContext();
            DraftStore.markStatus(app, item.id, DraftLogic.ST_DISMISSED);
            WaListenerService.LIVE_ACTIONS.remove(item.id);
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(item.id.hashCode());
            refresh();
        });
    }

    private void discardWithFeedback(final DraftLogic.Item item) {
        ioPool.execute(() -> {
            Context app = act.getApplicationContext();
            DraftStore.markStatus(app, item.id, DraftLogic.ST_DISMISSED);
            WaListenerService.LIVE_ACTIONS.remove(item.id);
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(item.id.hashCode());
            Prefs.Contact ct = Prefs.findById(app, item.contactId);
            String preset = ct != null ? ct.preset : item.preset;
            String tier = ct != null ? ct.tier() : ReplyStore.tierForPreset(preset);
            String clean = item.draft == null ? "" : item.draft.replaceFirst("^\\(auto-reply\\) ", "").trim();
            ActivityLog.add(app, Prefs.logName(item.pkg, item.title), "DISCARDED", item.incoming, item.draft, preset);
            if (DraftLogic.canTrainFrom(item) && !clean.isEmpty()) {
                ReplyEngine.get(app).addNegative(item.incoming, clean, tier);
            }
            if (!item.contactId.isEmpty()) Prefs.recordOutcome(app, item.contactId, "Discarded", System.currentTimeMillis());
            act.toast("Draft discarded");
            refresh();
        });
    }

    private void resumeAiForItem(final DraftLogic.Item item) {
        ioPool.execute(() -> {
            Context app = act.getApplicationContext();
            Prefs.clearEscalation(app, item.contactId);
            DraftStore.markStatus(app, item.id, DraftLogic.ST_DISMISSED);
            WaListenerService.LIVE_ACTIONS.remove(item.id);
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.cancel(item.id.hashCode());
                nm.cancel((item.contactId + "|escalate").hashCode());
            }
            act.toast("AI resumed for this contact");
            refresh();
        });
    }

    private void launchOpenChat(String rawPkg, String phone) {
        Intent target = WaListenerService.resolveOpenChatIntent(act, rawPkg, phone);
        if (target == null) {
            act.toast("WABOT_INTENT_UNAVAILABLE: Could not launch chat app directly");
            return;
        }
        try {
            act.startActivity(target);
        } catch (Exception e) {
            act.toast("WABOT_INTENT_UNAVAILABLE: " + e.getMessage());
        }
    }

    private void triggerRebindFlow() {
        WaListenerService.requestRebindSafe(act);
        WaListenerService.syncFgsState(act);
        act.toast("Reconnecting listener...");
        root.postDelayed(() -> {
            if (act.isFinishing() || act.isDestroyed()) return;
            if (WaListenerService.alive) {
                refresh();
                act.toast("Listener reconnected");
            } else {
                openSettingsSafe(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                        "Open Notification Access in Settings and toggle CalmPing OFF then ON");
            }
        }, 800);
    }

    private void openAutostartOrAppInfo() {
        PackageManager pm = act.getPackageManager();
        Intent[] oemIntents = new Intent[]{
                new Intent().setComponent(new ComponentName(
                        "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
                        .putExtra("packageName", act.getPackageName()),
                new Intent("miui.intent.action.APP_PERM_EDITOR")
                        .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                        .putExtra("extra_pkgname", act.getPackageName()),
                new Intent().setComponent(new ComponentName(
                        "com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")),
                new Intent().setComponent(new ComponentName(
                        "com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
                new Intent().setComponent(new ComponentName(
                        "com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"))
        };
        for (Intent candidate : oemIntents) {
            try {
                if (pm != null && candidate.resolveActivity(pm) != null) {
                    act.startActivity(candidate);
                    return;
                }
            } catch (Exception ignored) { }
        }
        openSettingsSafe(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", act.getPackageName(), null)),
                "Open Android App Info -> Battery & Autostart manually");
    }

    private void openBackgroundPermissions() {
        PackageManager pm = act.getPackageManager();
        Intent[] oemIntents = new Intent[]{
                new Intent("miui.intent.action.APP_PERM_EDITOR")
                        .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                        .putExtra("extra_pkgname", act.getPackageName()),
                new Intent().setComponent(new ComponentName(
                        "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
                        .putExtra("packageName", act.getPackageName())
        };
        for (Intent candidate : oemIntents) {
            try {
                if (pm != null && candidate.resolveActivity(pm) != null) {
                    act.startActivity(candidate);
                    return;
                }
            } catch (Exception ignored) { }
        }
        openSettingsSafe(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", act.getPackageName(), null)),
                "Open Android App Info -> Other permissions & Battery manually");
    }

    private void openSettingsSafe(Intent intent, String fallbackToast) {
        try {
            act.startActivity(intent);
        } catch (Exception e) {
            act.toast(fallbackToast);
        }
    }

    private static int minutesOfDay(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    }

    private static String fmtHm(int m) {
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private static final class HomeSnapshot {
        final long now;
        final List<DraftLogic.Item> escalated;
        final List<DraftLogic.Item> queue;
        final int totalOpen;
        final boolean aiReady;
        final boolean hasBusyFallbackContact;
        final int contactCount;
        final boolean hasPartner;
        final int scheduleOverrideCount;
        final long busyStart;
        final boolean busyActive;
        final int reconHandled;
        final int reconWaiting;
        final String reconLatestContact;
        final DraftLogic.Item reconPartnerDraft;
        final String calBusyUntil;
        final String busyTemplatePreview;

        HomeSnapshot(long now, List<DraftLogic.Item> escalated, List<DraftLogic.Item> queue, int totalOpen,
                     boolean aiReady, boolean hasBusyFallbackContact, int contactCount, boolean hasPartner,
                     int scheduleOverrideCount, long busyStart, boolean busyActive, int reconHandled,
                     int reconWaiting, String reconLatestContact, DraftLogic.Item reconPartnerDraft,
                     String calBusyUntil, String busyTemplatePreview) {
            this.now = now;
            this.escalated = escalated;
            this.queue = queue;
            this.totalOpen = totalOpen;
            this.aiReady = aiReady;
            this.hasBusyFallbackContact = hasBusyFallbackContact;
            this.contactCount = contactCount;
            this.hasPartner = hasPartner;
            this.scheduleOverrideCount = scheduleOverrideCount;
            this.busyStart = busyStart;
            this.busyActive = busyActive;
            this.reconHandled = reconHandled;
            this.reconWaiting = reconWaiting;
            this.reconLatestContact = reconLatestContact;
            this.reconPartnerDraft = reconPartnerDraft;
            this.calBusyUntil = calBusyUntil;
            this.busyTemplatePreview = busyTemplatePreview;
        }
    }
}

