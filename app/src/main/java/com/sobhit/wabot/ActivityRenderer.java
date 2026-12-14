package com.sobhit.wabot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared Activity feed renderer used by both Tab 4 (ActivityDataTab) and standalone ActivityLogActivity.
 * Supports 6-category filtering, 25-row incremental pagination, secret-redacted Share, and ESCALATE chips.
 */
final class ActivityRenderer {
    static final int FILTER_ALL = 0;
    static final int FILTER_SENT = 1;
    static final int FILTER_DRAFT = 2;
    static final int FILTER_HELD = 3;
    static final int FILTER_BLOCKED = 4;
    static final int FILTER_ESCALATE = 5;

    private static final String[] FILTER_LABELS = {
            "All", "Sent", "Drafts", "Held", "Blocked", "Urgent"
    };

    static final class State {
        int filter = FILTER_ALL;
        int limit = 25;
    }

    private ActivityRenderer() { }

    static void render(final Activity act, final LinearLayout container, final State st,
                       final boolean includeToolbarActions, final Runnable onRefresh) {
        container.removeAllViews();
        final List<ActivityLog.Entry> all = ActivityLog.all(act);
        Map<String, Integer> counts = new HashMap<>();
        for (ActivityLog.Entry e : all) counts.merge(e.kind, 1, Integer::sum);

        int auto = counts.getOrDefault("SENT_AUTO", 0) + counts.getOrDefault("BUSY_TEMPLATE", 0);
        int ap = counts.getOrDefault("SENT_APPROVED", 0);
        int ed = counts.getOrDefault("SENT_EDITED", 0);
        int di = counts.getOrDefault("DISCARDED", 0);
        int held = counts.getOrDefault("HELD", 0);
        int err = counts.getOrDefault("ERROR", 0);
        int needs = counts.getOrDefault("ALERT_ONLY", 0) + counts.getOrDefault("ALERT", 0)
                + counts.getOrDefault("BLOCKED", 0) + counts.getOrDefault("SKIPPED", 0)
                + counts.getOrDefault("RATE_LIMIT", 0) + counts.getOrDefault("ESCALATE", 0);
        int reviewed = ap + ed + di;

        // ---- Overview Card
        LinearLayout overview = UiKit.card(act);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.bottomMargin = UiKit.dp(act, 14);

        if (reviewed > 0) {
            int pct = 100 * ap / reviewed;
            TextView big = UiKit.text(act, pct + "%", 28, UiKit.INK, true);
            UiKit.makeTabular(big);
            overview.addView(big);
            TextView sub = UiKit.text(act, "Drafts approved without edits (" + ap + " of " + reviewed + ")", 13, UiKit.INK_SEC, false);
            sub.setPadding(0, UiKit.dp(act, 2), 0, UiKit.dp(act, 12));
            overview.addView(sub);
        } else {
            TextView big = UiKit.text(act, String.valueOf(all.size()), 28, UiKit.INK, true);
            UiKit.makeTabular(big);
            overview.addView(big);
            TextView sub = UiKit.text(act, "Handled events", 13, UiKit.INK_SEC, false);
            sub.setPadding(0, UiKit.dp(act, 2), 0, UiKit.dp(act, 12));
            overview.addView(sub);
        }

        overview.addView(UiKit.divider(act));

        LinearLayout r1 = new LinearLayout(act);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        addMetricColumn(act, r1, "Auto-sent", auto, UiKit.ACCENT_TEXT, true);
        addMetricColumn(act, r1, "Approved", ap, UiKit.INK, true);
        addMetricColumn(act, r1, "Edited", ed, UiKit.INK, false);
        overview.addView(r1);

        overview.addView(UiKit.divider(act));

        LinearLayout r2 = new LinearLayout(act);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        addMetricColumn(act, r2, "Held", held, UiKit.INK_SEC, true);
        addMetricColumn(act, r2, "Needs you", needs, needs > 0 ? UiKit.WARN_TEXT : UiKit.INK_SEC, true);
        addMetricColumn(act, r2, "Errors", err, err > 0 ? UiKit.DANGER_TEXT : UiKit.INK_SEC, false);
        overview.addView(r2);

        overview.addView(UiKit.divider(act));

        SharedPreferences sp = Prefs.sp(act);
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        String label = CloudLlm.isSupported() ? " lifetime API calls  ·  " : " lifetime local replies  ·  ";
        String usage = nf.format(sp.getLong("u_calls", 0)) + label
                + nf.format(sp.getLong("u_in", 0)) + " in / "
                + nf.format(sp.getLong("u_out", 0)) + " out tokens";
        TextView uTv = UiKit.text(act, usage, 12, UiKit.INK_MUTED, false);
        UiKit.makeMono(uTv);
        uTv.setPadding(0, UiKit.dp(act, 10), 0, 0);
        overview.addView(uTv);

        container.addView(overview, olp);

        // ---- Filter & Header Row
        LinearLayout hdrRow = new LinearLayout(act);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);
        hdrRow.setPadding(UiKit.dp(act, 2), 0, 0, UiKit.dp(act, 8));
        hdrRow.addView(UiKit.text(act, "Recent events", 14.5f, UiKit.INK_SEC, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        if (includeToolbarActions) {
            Button shareBtn = UiKit.outlineButton(act, "Share", v -> shareLog(act, all), 34);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.rightMargin = UiKit.dp(act, 6);
            hdrRow.addView(shareBtn, slp);

            Button clearBtn = UiKit.outlineButton(act, "Clear", v -> confirmClear(act, () -> {
                st.limit = 25;
                if (onRefresh != null) onRefresh.run();
            }), 34);
            clearBtn.setTextColor(UiKit.DANGER_TEXT);
            hdrRow.addView(clearBtn);
        }
        container.addView(hdrRow);

        ViewGroup pills = UiKit.flowRow(act, 6, 6);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.bottomMargin = UiKit.dp(act, 12);
        for (int i = 0; i < FILTER_LABELS.length; i++) {
            final int fIdx = i;
            boolean sel = st.filter == i;
            int tint = i == FILTER_ESCALATE ? UiKit.DANGER : UiKit.ACCENT;
            int textCol = i == FILTER_ESCALATE ? UiKit.DANGER_TEXT : UiKit.ACCENT_TEXT;
            int softBg = i == FILTER_ESCALATE ? UiKit.DANGER_SOFT : UiKit.ACCENT_SOFT;
            pills.addView(UiKit.pillButton(act, FILTER_LABELS[i], sel, tint, textCol, softBg, v -> {
                st.filter = fIdx;
                st.limit = 25;
                if (onRefresh != null) onRefresh.run();
            }));
        }
        container.addView(pills, plp);

        List<ActivityLog.Entry> filtered = new ArrayList<>();
        for (ActivityLog.Entry e : all) {
            if (matchesFilter(e.kind, st.filter)) filtered.add(e);
        }

        if (all.isEmpty()) {
            LinearLayout empty = UiKit.card(act);
            empty.addView(UiKit.text(act, "No messages logged yet", 14, UiKit.INK_MUTED, false));
            container.addView(empty);
            return;
        }
        if (filtered.isEmpty()) {
            LinearLayout empty = UiKit.card(act);
            empty.addView(UiKit.text(act, "No matching events in \"" + FILTER_LABELS[st.filter] + "\"",
                    14, UiKit.INK_SEC, false));
            Button showAll = UiKit.outlineButton(act, "Show all events", v -> {
                st.filter = FILTER_ALL;
                if (onRefresh != null) onRefresh.run();
            }, 38);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = UiKit.dp(act, 10);
            empty.addView(showAll, blp);
            container.addView(empty);
            return;
        }

        SimpleDateFormat df = new SimpleDateFormat("dd MMM · HH:mm", Locale.getDefault());
        int shown = Math.min(st.limit, filtered.size());
        for (int i = 0; i < shown; i++) {
            ActivityLog.Entry e = filtered.get(i);
            LinearLayout card = UiKit.card(act);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < shown - 1 || filtered.size() > shown) {
                clp.bottomMargin = UiKit.dp(act, 10);
            }

            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.setPadding(0, 0, 0, UiKit.dp(act, 10));

            TextView who = UiKit.text(act, e.contact.isEmpty() ? "System" : e.contact, 14.5f, UiKit.INK, true);
            who.setSingleLine(true);
            who.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            wlp.rightMargin = UiKit.dp(act, 8);
            top.addView(who, wlp);

            View chip = kindChip(act, e.kind);
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chLp.rightMargin = UiKit.dp(act, 8);
            top.addView(chip, chLp);

            TextView ts = UiKit.text(act, df.format(new Date(e.t)), 11.5f, UiKit.INK_MUTED, false);
            UiKit.makeMono(ts);
            ts.setSingleLine(true);
            ts.setGravity(Gravity.END);
            top.addView(ts, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            card.addView(top);

            if (!e.incoming.isEmpty()) {
                LinearLayout inBox = new LinearLayout(act);
                inBox.setOrientation(LinearLayout.VERTICAL);
                inBox.setBackground(UiKit.roundRect(UiKit.INPUT_BG, 0, 0, UiKit.dp(act, 8)));
                inBox.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
                inBox.addView(UiKit.text(act, "Incoming", 11.5f, UiKit.INK_MUTED, true));
                TextView body = UiKit.text(act, e.incoming, 13.5f, UiKit.INK, false);
                body.setPadding(0, UiKit.dp(act, 2), 0, 0);
                inBox.addView(body);
                card.addView(inBox);
            }

            if (!e.reply.isEmpty()) {
                LinearLayout repRow = new LinearLayout(act);
                repRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = UiKit.dp(act, 8);

                View bar = new View(act);
                boolean isErr = "ERROR".equals(e.kind) || "ESCALATE".equals(e.kind);
                boolean isNote = "HELD".equals(e.kind) || "BLOCKED".equals(e.kind)
                        || "ALERT_ONLY".equals(e.kind) || "ALERT".equals(e.kind)
                        || "RATE_LIMIT".equals(e.kind) || "SKIPPED".equals(e.kind);
                int barColor = isErr ? UiKit.DANGER_TEXT : isNote ? UiKit.WARN_TEXT : UiKit.ACCENT_TEXT;
                bar.setBackground(UiKit.roundRect(barColor, 0, 0, UiKit.dp(act, 2)));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(UiKit.dp(act, 3), ViewGroup.LayoutParams.MATCH_PARENT);
                blp.rightMargin = UiKit.dp(act, 10);
                repRow.addView(bar, blp);

                LinearLayout repText = new LinearLayout(act);
                repText.setOrientation(LinearLayout.VERTICAL);
                String repLabel = "ERROR".equals(e.kind) ? "Error" : isNote || "ESCALATE".equals(e.kind) ? "Reason" : "Reply";
                repText.addView(UiKit.text(act, repLabel, 11.5f, barColor, true));
                String bodyText = ("SKIPPED".equals(e.kind) && TextRules.isSkip(e.reply))
                        ? "Model skipped reply — open Needs Reply to respond"
                        : e.reply;
                TextView rbody = UiKit.text(act, bodyText, 13.5f, UiKit.INK, false);
                rbody.setPadding(0, UiKit.dp(act, 2), 0, 0);
                repText.addView(rbody);
                repRow.addView(repText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                card.addView(repRow, rlp);
            }

            container.addView(card, clp);
        }

        if (filtered.size() > shown) {
            int rem = filtered.size() - shown;
            Button more = UiKit.outlineButton(act, "Show more (" + rem + " remaining)", v -> {
                st.limit += 25;
                if (onRefresh != null) onRefresh.run();
            }, 44);
            container.addView(more, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    static boolean matchesFilter(String kind, int filter) {
        if (filter == FILTER_ALL) return true;
        if (filter == FILTER_SENT) {
            return "SENT_AUTO".equals(kind) || "SENT_APPROVED".equals(kind)
                    || "SENT_EDITED".equals(kind) || "BUSY_TEMPLATE".equals(kind);
        }
        if (filter == FILTER_DRAFT) return "DRAFT".equals(kind) || "DISCARDED".equals(kind);
        if (filter == FILTER_HELD) return "HELD".equals(kind);
        if (filter == FILTER_BLOCKED) {
            return "BLOCKED".equals(kind) || "SKIPPED".equals(kind)
                    || "ERROR".equals(kind) || "RATE_LIMIT".equals(kind);
        }
        if (filter == FILTER_ESCALATE) {
            return "ESCALATE".equals(kind) || "ALERT_ONLY".equals(kind) || "ALERT".equals(kind);
        }
        return true;
    }

    static void shareLog(Context c, List<ActivityLog.Entry> entries) {
        String text = TextRules.redactSecrets(dump(entries));
        c.startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
                "Share log"));
    }

    static void confirmClear(final Activity act, final Runnable afterClear) {
        AlertDialog dlg = new AlertDialog.Builder(act)
                .setMessage("Delete the activity log?")
                .setPositiveButton("Delete", (d, w) -> {
                    ActivityLog.clear(act);
                    if (afterClear != null) afterClear.run();
                })
                .setNegativeButton("Cancel", null)
                .create();
        if (act instanceof MainActivity) ((MainActivity) act).trackAndShow(dlg);
        else dlg.show();
    }

    private static void addMetricColumn(Context c, LinearLayout row, String label, int count, int numColor, boolean addDivider) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(UiKit.dp(c, 8), UiKit.dp(c, 10), UiKit.dp(c, 8), UiKit.dp(c, 10));

        TextView n = UiKit.text(c, String.valueOf(count), 19, numColor, true);
        UiKit.makeTabular(n);
        col.addView(n);

        TextView l = UiKit.text(c, label, 12, UiKit.INK_MUTED, false);
        l.setPadding(0, UiKit.dp(c, 2), 0, 0);
        col.addView(l);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (addDivider) {
            View vDiv = new View(c);
            vDiv.setBackgroundColor(UiKit.HAIRLINE);
            row.addView(vDiv, new LinearLayout.LayoutParams(Math.max(1, UiKit.dp(c, 1)), ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    static LinearLayout kindChip(Context c, String k) {
        switch (k) {
            case "SENT_AUTO": return UiKit.statusChip(c, "Auto", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
            case "BUSY_TEMPLATE": return UiKit.statusChip(c, "Busy note", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
            case "SENT_APPROVED": return UiKit.statusChip(c, "Approved", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
            case "SENT_EDITED": return UiKit.statusChip(c, "Edited", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
            case "DRAFT": return UiKit.statusChip(c, "Draft", UiKit.INK_SEC, UiKit.INK_SEC, UiKit.RAISED);
            case "DISCARDED": return UiKit.statusChip(c, "Discarded", UiKit.INK_MUTED, UiKit.INK_MUTED, UiKit.RAISED);
            case "HELD": return UiKit.statusChip(c, "Held", UiKit.INK_SEC, UiKit.INK_SEC, UiKit.RAISED);
            case "ESCALATE": return UiKit.statusChip(c, "Escalate", UiKit.DANGER, UiKit.DANGER_TEXT, UiKit.DANGER_SOFT);
            case "ALERT_ONLY":
            case "ALERT": return UiKit.statusChip(c, "Alert only", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT);
            case "BLOCKED": return UiKit.statusChip(c, "Confidential", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT);
            case "SKIPPED": return UiKit.statusChip(c, "Skipped", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT);
            case "RATE_LIMIT": return UiKit.statusChip(c, "Rate limit", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT);
            case "ERROR": return UiKit.statusChip(c, "Error", UiKit.DANGER, UiKit.DANGER_TEXT, UiKit.DANGER_SOFT);
            default: return UiKit.statusChip(c, k.toLowerCase(Locale.US), UiKit.INK_MUTED, UiKit.INK_SEC, UiKit.RAISED);
        }
    }

    static String dump(List<ActivityLog.Entry> es) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
        StringBuilder sb = new StringBuilder();
        for (ActivityLog.Entry e : es) {
            sb.append(f.format(new Date(e.t))).append(" | ").append(e.contact).append(" | ").append(e.kind)
                    .append("\n  them: ").append(e.incoming).append("\n  me: ").append(e.reply).append("\n");
        }
        return sb.toString();
    }
}

