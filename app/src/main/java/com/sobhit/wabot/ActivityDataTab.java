package com.sobhit.wabot;

import android.app.AlertDialog;
import android.net.Uri;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tab 4: Activity & Data.
 * Segmented sub-panels:
 *   0 = Activity (shared ActivityRenderer with Share/Clear, filters, pagination)
 *   1 = Learned (Learned Replies Inspector w/ tier filter, row delete, clear all)
 *   2 = Safety (fixed urgency info + sticky-dirty extraBlock editor)
 *   3 = Backup & Import (required tier selector .txt importer + passphrase-encrypted .wabk)
 */
final class ActivityDataTab {
    private static final int SUB_ACTIVITY = 0;
    private static final int SUB_LEARNED = 1;
    private static final int SUB_SAFETY = 2;
    private static final int SUB_BACKUP = 3;

    private static final String[] SUB_LABELS = {"Activity", "Learned", "Safety", "Backup"};
    private static final String[] TIER_FILTERS = {"all", "partner", "family", "friend", "work", "general"};
    private static final String[] TIER_FILTER_LABELS = {"All", "Partner", "Family", "Friend", "Work", "General"};
    private static final String[] IMPORT_TIER_IDS = {"partner", "family", "friend", "work", "general"};
    private static final String[] IMPORT_TIER_LABELS = {
            "Partner / Spouse", "Family / Elder", "Close Friend", "Work / Formal", "General / Custom"
    };

    private final MainActivity act;
    private final LinearLayout container;
    private final ViewGroup segmentRow;
    private final FrameLayout contentFrame;
    private final ScrollView scrollView;
    private final LinearLayout scrollRoot;
    private final LinearLayout activityContainer, learnedContainer, safetyContainer, backupContainer;
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final ActivityRenderer.State activityState = new ActivityRenderer.State();

    private int activeSub = SUB_ACTIVITY;

    // Learned Inspector
    private ViewGroup learnedFilterRow;
    private LinearLayout learnedListBox;
    private TextView learnedSummaryTv;
    private String learnedTierFilter = "all";
    private int learnedLimit = 25;
    private volatile int learnedGen;

    // Safety sticky-dirty blocklist form
    private EditText fExtraBlock;
    private String baseExtraBlock = "";
    private boolean dirty;
    private boolean hydratingSafety;
    private LinearLayout stickyBar;

    // Backup & Chat Importer (required explicit tier selector)
    private EditText impNameEt, backupPassEt;
    private ViewGroup importTierRow;
    private TextView importTierPromptTv;
    private String selectedImportTier = "";
    private String pendingExportPass = "";
    private String pendingRestorePass = "";

    ActivityDataTab(MainActivity act) {
        this.act = act;
        this.container = new LinearLayout(act);
        this.container.setOrientation(LinearLayout.VERTICAL);

        LinearLayout segWrap = new LinearLayout(act);
        segWrap.setOrientation(LinearLayout.VERTICAL);
        segWrap.setBackgroundColor(UiKit.BG);
        segWrap.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 10), UiKit.dp(act, 16), UiKit.dp(act, 8));
        this.segmentRow = UiKit.flowRow(act, 6, 6);
        segWrap.addView(this.segmentRow);
        container.addView(UiKit.maxWidthContainer(act, segWrap));
        container.addView(UiKit.divider(act));

        this.contentFrame = new FrameLayout(act);
        this.scrollView = new ScrollView(act);
        this.scrollView.setFillViewport(true);
        UiKit.polishScroll(this.scrollView);
        this.scrollView.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        this.scrollRoot = new LinearLayout(act);
        this.scrollRoot.setOrientation(LinearLayout.VERTICAL);
        this.scrollRoot.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 14), UiKit.dp(act, 16), UiKit.dp(act, 14));
        UiKit.installFocusSink(this.scrollRoot);
        this.scrollView.addView(this.scrollRoot);

        this.activityContainer = new LinearLayout(act);
        this.activityContainer.setOrientation(LinearLayout.VERTICAL);
        this.learnedContainer = new LinearLayout(act);
        this.learnedContainer.setOrientation(LinearLayout.VERTICAL);
        this.safetyContainer = new LinearLayout(act);
        this.safetyContainer.setOrientation(LinearLayout.VERTICAL);
        this.backupContainer = new LinearLayout(act);
        this.backupContainer.setOrientation(LinearLayout.VERTICAL);

        this.scrollRoot.addView(activityContainer);
        this.scrollRoot.addView(learnedContainer);
        this.scrollRoot.addView(safetyContainer);
        this.scrollRoot.addView(backupContainer);

        buildLearnedPanel();
        buildSafetyPanel();
        buildBackupPanel();

        this.contentFrame.addView(UiKit.maxWidthContainer(act, scrollView),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        container.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        stickyBar = UiKit.stickySaveBar(act, "Unsaved Safety blocklist changes",
                this::discardEdits, () -> saveBlocklist(true));
        stickyBar.setVisibility(View.GONE);
        container.addView(stickyBar);

        hydrateSafetyFromPrefs();
        rebuildSegments();
        syncSubVisibility();
        renderActivity();
    }

    View view() { return container; }

    boolean isDirty() { return dirty; }

    void shutdown() { ioPool.shutdownNow(); }

    void refresh() {
        rebuildSegments();
        if (activeSub == SUB_ACTIVITY) renderActivity();
        else if (activeSub == SUB_LEARNED) loadLearnedAsync();
    }

    void refreshActivityOnly() {
        if (activeSub == SUB_ACTIVITY) renderActivity();
    }

    void onResume() {
        // Re-render Activity / Learned if visible; NEVER overwrite unsaved Safety blocklist typing.
        if (activeSub == SUB_ACTIVITY) renderActivity();
        else if (activeSub == SUB_LEARNED) loadLearnedAsync();
        if (impNameEt != null && impNameEt.getText().length() == 0) {
            String un = Prefs.userName(act);
            if (!un.isEmpty()) impNameEt.setText(un);
        }
    }

    private void switchSub(int idx) {
        UiKit.hideKeyboard(act);
        activeSub = idx;
        rebuildSegments();
        syncSubVisibility();
        scrollView.scrollTo(0, 0);
        if (idx == SUB_ACTIVITY) renderActivity();
        else if (idx == SUB_LEARNED) loadLearnedAsync();
    }

    private void rebuildSegments() {
        segmentRow.removeAllViews();
        for (int i = 0; i < SUB_LABELS.length; i++) {
            final int idx = i;
            String lbl = SUB_LABELS[i] + ((i == SUB_SAFETY && dirty) ? " *" : "");
            boolean sel = activeSub == i;
            int tint = (i == SUB_SAFETY && dirty) ? UiKit.WARN : UiKit.ACCENT;
            int textCol = (i == SUB_SAFETY && dirty) ? UiKit.WARN_TEXT : UiKit.ACCENT_TEXT;
            int soft = (i == SUB_SAFETY && dirty) ? UiKit.WARN_SOFT : UiKit.ACCENT_SOFT;
            segmentRow.addView(UiKit.pillButton(act, lbl, sel, tint, textCol, soft, v -> switchSub(idx)));
        }
    }

    private void syncSubVisibility() {
        activityContainer.setVisibility(activeSub == SUB_ACTIVITY ? View.VISIBLE : View.GONE);
        learnedContainer.setVisibility(activeSub == SUB_LEARNED ? View.VISIBLE : View.GONE);
        safetyContainer.setVisibility(activeSub == SUB_SAFETY ? View.VISIBLE : View.GONE);
        backupContainer.setVisibility(activeSub == SUB_BACKUP ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------------ Sub 0: Activity
    private void renderActivity() {
        ActivityRenderer.render(act, activityContainer, activityState, true, this::renderActivity);
    }

    // ------------------------------------------------------------------ Sub 1: Learned Inspector
    private void buildLearnedPanel() {
        LinearLayout topCard = UiKit.card(act);
        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.addView(UiKit.text(act, "Learned Style", 16, UiKit.INK, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button clrAll = UiKit.outlineButton(act, "Clear all", v -> confirmClearAllLearned(), 36);
        clrAll.setTextColor(UiKit.DANGER_TEXT);
        hdr.addView(clrAll);
        topCard.addView(hdr);

        TextView cap = UiKit.text(act,
                "Approving, editing, discarding drafts, and imported .txt chats build these per-tier examples. Built-in starter examples stay untouched.",
                12.5f, UiKit.INK_SEC, false);
        cap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        topCard.addView(cap);

        learnedFilterRow = UiKit.flowRow(act, 6, 6);
        rebuildLearnedFilterPills();
        topCard.addView(learnedFilterRow);

        learnedSummaryTv = UiKit.text(act, "", 12, UiKit.INK_MUTED, false);
        UiKit.makeMono(learnedSummaryTv);
        learnedSummaryTv.setPadding(0, UiKit.dp(act, 10), 0, 0);
        topCard.addView(learnedSummaryTv);

        learnedContainer.addView(topCard, UiKit.lpMargins(act,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));

        learnedListBox = new LinearLayout(act);
        learnedListBox.setOrientation(LinearLayout.VERTICAL);
        learnedContainer.addView(learnedListBox);
    }

    private void rebuildLearnedFilterPills() {
        learnedFilterRow.removeAllViews();
        for (int i = 0; i < TIER_FILTERS.length; i++) {
            final String tf = TIER_FILTERS[i];
            boolean sel = tf.equals(learnedTierFilter);
            learnedFilterRow.addView(UiKit.pillButton(act, TIER_FILTER_LABELS[i], sel,
                    UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                        learnedTierFilter = tf;
                        learnedLimit = 25;
                        rebuildLearnedFilterPills();
                        loadLearnedAsync();
                    }));
        }
    }

    private void loadLearnedAsync() {
        final int gen = ++learnedGen;
        if (learnedListBox.getChildCount() == 0) {
            learnedListBox.addView(UiKit.text(act, "Loading learned replies...", 13, UiKit.INK_MUTED, false));
        } else {
            learnedListBox.setAlpha(0.6f);
        }
        final String tf = learnedTierFilter;
        ioPool.execute(() -> {
            final List<ReplyStore.Entry> list = ReplyEngine.get(act).userEntries(tf);
            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.isDestroyed() || gen != learnedGen) return;
                learnedListBox.setAlpha(1f);
                renderLearnedEntries(list);
            });
        });
    }

    private void renderLearnedEntries(List<ReplyStore.Entry> list) {
        learnedListBox.removeAllViews();
        int posCount = 0, negCount = 0;
        for (ReplyStore.Entry e : list) {
            if (e.neg) negCount++;
            else posCount++;
        }
        learnedSummaryTv.setText(list.size() + " saved entries  ·  " + posCount + " good  ·  " + negCount + " avoided");

        if (list.isEmpty()) {
            LinearLayout empty = UiKit.card(act);
            empty.addView(UiKit.text(act, "No user-learned or imported pairs yet", 14.5f, UiKit.INK, true));
            TextView sub = UiKit.text(act,
                    "Send/Edit/Discard drafts or import a WhatsApp .txt export in Backup to teach CalmPing your wording.",
                    13, UiKit.INK_SEC, false);
            sub.setPadding(0, UiKit.dp(act, 4), 0, 0);
            empty.addView(sub);
            learnedListBox.addView(empty);
            return;
        }

        int shown = Math.min(learnedLimit, list.size());
        for (int i = 0; i < shown; i++) {
            final ReplyStore.Entry e = list.get(i);
            LinearLayout card = UiKit.card(act);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < shown - 1) clp.bottomMargin = UiKit.dp(act, 10);

            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            ViewGroup chips = UiKit.flowRow(act, 6, 4);
            chips.addView(e.neg
                    ? UiKit.statusChip(act, "Avoided reply", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT)
                    : UiKit.statusChip(act, "Good example", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT));
            String tierLabel = e.tier.isEmpty() ? "General"
                    : e.tier.substring(0, 1).toUpperCase(Locale.US) + e.tier.substring(1);
            chips.addView(UiKit.badgeChip(act, tierLabel, UiKit.INK_SEC, UiKit.RAISED));
            chips.addView(UiKit.badgeChip(act, e.origin == ReplyStore.Origin.IMPORTED ? "Imported" : "Learned",
                    UiKit.INK_MUTED, UiKit.INPUT_BG));
            top.addView(chips, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            Button delBtn = UiKit.outlineButton(act, "Delete", v -> deleteSingleEntry(e), 34);
            delBtn.setTextColor(UiKit.DANGER_TEXT);
            top.addView(delBtn);
            card.addView(top);

            LinearLayout inBox = new LinearLayout(act);
            inBox.setOrientation(LinearLayout.VERTICAL);
            inBox.setBackground(UiKit.roundRect(UiKit.INPUT_BG, 0, 0, UiKit.dp(act, 8)));
            inBox.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
            inBox.addView(UiKit.text(act, "Them", 11.5f, UiKit.INK_MUTED, true));
            inBox.addView(UiKit.text(act, e.incoming, 13.5f, UiKit.INK, false));
            card.addView(inBox, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 8, 0, 6));

            LinearLayout repBox = new LinearLayout(act);
            repBox.setOrientation(LinearLayout.HORIZONTAL);
            View bar = new View(act);
            int barCol = e.neg ? UiKit.WARN_TEXT : UiKit.ACCENT_TEXT;
            bar.setBackground(UiKit.roundRect(barCol, 0, 0, UiKit.dp(act, 2)));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(UiKit.dp(act, 3), ViewGroup.LayoutParams.MATCH_PARENT);
            blp.rightMargin = UiKit.dp(act, 10);
            repBox.addView(bar, blp);

            LinearLayout repTxt = new LinearLayout(act);
            repTxt.setOrientation(LinearLayout.VERTICAL);
            repTxt.addView(UiKit.text(act, e.neg ? "Avoided phrasing" : "Your phrasing", 11.5f, barCol, true));
            repTxt.addView(UiKit.text(act, e.reply, 13.5f, UiKit.INK, false));
            repBox.addView(repTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            card.addView(repBox);

            learnedListBox.addView(card, clp);
        }

        if (list.size() > shown) {
            int rem = list.size() - shown;
            Button more = UiKit.outlineButton(act, "Show more (" + rem + " remaining)", v -> {
                learnedLimit += 25;
                loadLearnedAsync();
            }, 44);
            learnedListBox.addView(more, UiKit.lpMargins(act,
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));
        }
    }

    private void deleteSingleEntry(final ReplyStore.Entry e) {
        ioPool.execute(() -> {
            ReplyEngine.get(act).deleteUserEntry(e);
            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.isDestroyed()) return;
                act.toast("Entry deleted (built-in examples preserved)");
                loadLearnedAsync();
            });
        });
    }

    private void confirmClearAllLearned() {
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle("Clear learned style?")
                .setMessage("Delete all learned replies, imported WhatsApp pairs, and recent conversation memory? Built-in starter examples remain intact.")
                .setPositiveButton("Clear all", (d, w) -> ioPool.execute(() -> {
                    ReplyEngine.clearLearned(act);
                    History.clear(act);
                    for (String t : new String[]{"partner", "family", "friend", "work", "general"}) {
                        Prefs.setVoiceProfile(act, t, "");
                    }
                    act.runOnUiThread(() -> {
                        if (act.isFinishing() || act.isDestroyed()) return;
                        act.toast("Cleared all learned replies & history");
                        loadLearnedAsync();
                    });
                }))
                .setNegativeButton("Cancel", null)
                .create());
    }

    // ------------------------------------------------------------------ Sub 2: Safety
    private void buildSafetyPanel() {
        LinearLayout builtIn = UiKit.card(act);
        builtIn.addView(UiKit.text(act, "Safety Guards", 16, UiKit.INK, true));
        TextView cap = UiKit.text(act,
                "Confidential data and Partner distress never auto-send without you.",
                12.5f, UiKit.INK_SEC, false);
        cap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 6));
        builtIn.addView(cap);

        addSafetyItem(builtIn, false, "Confidential data & financials",
                "OTP, password, PIN, CVV, UPI, bank details, IFSC, Aadhaar, PAN, passport, salary, loan/money amounts always alert you instead of auto-sending.");
        addSafetyItem(builtIn, true, "Links & uncaptioned media",
                "Wait for you in Draft and Alert-only modes. In Auto-send mode, non-confidential texts, links, and media still get a reply automatically.");
        addSafetyItem(builtIn, true, "Partner urgency & Conflict Guard",
                "English and Hinglish distress cues (emergency, hospital, crying, breakup, tabiyat, bimar, ro rahi/raha, phone utha, kaha ho) pause Partner AI and alert you immediately.");

        safetyContainer.addView(builtIn, UiKit.lpMargins(act,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));

        LinearLayout custom = UiKit.card(act);
        custom.addView(UiKit.text(act, "Custom Keyword Blocklist", 16, UiKit.INK, true));
        TextView cCap = UiKit.text(act,
                "Comma-separated words treated as confidential (stops Auto-send and alerts you).",
                12.5f, UiKit.INK_SEC, false);
        cCap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 8));
        custom.addView(cCap);

        TextView lbl = UiKit.text(act, "Confidential keywords", 13, UiKit.INK_SEC, true);
        lbl.setPadding(0, 0, 0, UiKit.dp(act, 4));
        custom.addView(lbl);

        fExtraBlock = UiKit.field(act, "e.g. salary, passport, landlord, contract", "", InputType.TYPE_CLASS_TEXT, 2);
        fExtraBlock.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (hydratingSafety) return;
                setDirtyState(!currentExtraBlock().equals(baseExtraBlock));
            }
        });
        custom.addView(fExtraBlock, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        safetyContainer.addView(custom);
    }

    private void addSafetyItem(LinearLayout parent, boolean addTopDivider, String title, String desc) {
        if (addTopDivider) {
            parent.addView(UiKit.divider(act), UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, 1, 0, 6, 0, 6));
        }
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 4));
        row.addView(UiKit.text(act, title, 14, UiKit.INK, true));
        TextView d = UiKit.text(act, desc, 12.5f, UiKit.INK_SEC, false);
        d.setPadding(0, UiKit.dp(act, 2), 0, 0);
        row.addView(d);
        parent.addView(row);
    }

    private String currentExtraBlock() {
        return fExtraBlock == null ? "" : fExtraBlock.getText().toString().trim();
    }

    private void hydrateSafetyFromPrefs() {
        hydratingSafety = true;
        baseExtraBlock = Prefs.getStr(act, "extraBlock", "").trim();
        if (fExtraBlock != null) fExtraBlock.setText(baseExtraBlock);
        hydratingSafety = false;
        setDirtyState(false);
    }

    private void setDirtyState(boolean next) {
        dirty = next;
        UiKit.animateStickyBar(stickyBar, next);
        rebuildSegments();
        act.updateNavIndicators();
    }

    void discardEdits() {
        UiKit.hideKeyboard(act);
        hydrateSafetyFromPrefs();
        act.toast("Edits discarded");
    }

    boolean saveBlocklist(boolean showToast) {
        UiKit.hideKeyboard(act);
        String clean = TextRules.sanitizePromptText(currentExtraBlock());
        Prefs.setStr(act, "extraBlock", clean);
        hydrateSafetyFromPrefs();
        if (showToast) act.toast("Safety blocklist saved");
        return true;
    }

    // ------------------------------------------------------------------ Sub 3: Backup & Chat Importer
    private void buildBackupPanel() {
        // 1. WhatsApp Chat Importer
        LinearLayout impCard = UiKit.card(act);
        impCard.addView(UiKit.text(act, "Import WhatsApp Chat (.txt)", 16, UiKit.INK, true));
        TextView icap = UiKit.text(act,
                "Teach CalmPing from an exported 1-on-1 chat. Choose the exact Relationship tier so partner, family, friend, and work tones never mix.",
                12.5f, UiKit.INK_SEC, false);
        icap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        impCard.addView(icap);

        TextView nLbl = UiKit.text(act, "Your display name inside the chat export", 13, UiKit.INK_SEC, true);
        nLbl.setPadding(0, 0, 0, UiKit.dp(act, 4));
        impCard.addView(nLbl);
        impNameEt = UiKit.field(act, "Exact sender name (e.g. Alex)", Prefs.userName(act), InputType.TYPE_CLASS_TEXT, 1);
        impCard.addView(impNameEt, UiKit.lpMargins(act,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 10));

        importTierPromptTv = UiKit.text(act, "Relationship tier (required)", 13, UiKit.INK_SEC, true);
        importTierPromptTv.setPadding(0, 0, 0, UiKit.dp(act, 6));
        impCard.addView(importTierPromptTv);

        importTierRow = UiKit.flowRow(act, 6, 6);
        rebuildImportTierPills();
        impCard.addView(importTierRow, UiKit.lpMargins(act,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));

        Button pickChatBtn = UiKit.primaryButton(act, "Choose WhatsApp .txt", v -> startChatImportFlow());
        impCard.addView(pickChatBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        backupContainer.addView(impCard, UiKit.lpMargins(act,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));

        // 2. Encrypted Backup (.wabk)
        LinearLayout bkCard = UiKit.card(act);
        bkCard.addView(UiKit.text(act, "Encrypted Backup (.wabk)", 16, UiKit.INK, true));
        TextView bCap = UiKit.text(act,
                "Exports contacts, schedules, rules, and learned pairs with AES-256 encryption. API keys, offline models, and active locks stay only on this phone.",
                12.5f, UiKit.INK_SEC, false);
        bCap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        bkCard.addView(bCap);

        TextView pLbl = UiKit.text(act, "Passphrase", 13, UiKit.INK_SEC, true);
        pLbl.setPadding(0, 0, 0, UiKit.dp(act, 4));
        bkCard.addView(pLbl);
        backupPassEt = UiKit.field(act, "Enter backup/restore passphrase", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 1);
        bkCard.addView(backupPassEt, UiKit.lpMargins(act,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 10));

        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button expBtn = UiKit.secondaryButton(act, "Export .wabk", v -> startBackupExport(), 44);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        eLp.rightMargin = UiKit.dp(act, 8);
        btnRow.addView(expBtn, eLp);

        Button resBtn = UiKit.outlineButton(act, "Restore .wabk", v -> startBackupRestore(), 44);
        btnRow.addView(resBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bkCard.addView(btnRow);
        backupContainer.addView(bkCard, UiKit.lpMargins(act,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 12));

        // 3. Offline Guide Shortcut
        LinearLayout helpCard = UiKit.card(act);
        helpCard.addView(UiKit.text(act, "Help & Error Reference", 16, UiKit.INK, true));
        TextView hCap = UiKit.text(act,
                "Step-by-step Android Restricted Settings help, Conflict Guard rules, and full WABOT_* error lookup.",
                12.5f, UiKit.INK_SEC, false);
        hCap.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        helpCard.addView(hCap);
        helpCard.addView(UiKit.outlineButton(act, "Open Setup & Error Guide", v -> act.openGuide(""), 44),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        backupContainer.addView(helpCard);
    }

    private void rebuildImportTierPills() {
        importTierRow.removeAllViews();
        for (int i = 0; i < IMPORT_TIER_IDS.length; i++) {
            final String tid = IMPORT_TIER_IDS[i];
            final String tLabel = IMPORT_TIER_LABELS[i];
            boolean sel = tid.equals(selectedImportTier);
            importTierRow.addView(UiKit.pillButton(act, tLabel, sel,
                    UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                        selectedImportTier = tid;
                        importTierPromptTv.setTextColor(UiKit.INK_SEC);
                        importTierPromptTv.setText("Relationship tier: " + tLabel);
                        rebuildImportTierPills();
                    }));
        }
    }

    private void startChatImportFlow() {
        String me = impNameEt.getText().toString().trim();
        if (me.isEmpty()) {
            impNameEt.setError("Enter your name as it appears in the .txt export");
            impNameEt.requestFocus();
            act.toast("Enter your display name inside the chat export first");
            return;
        }
        impNameEt.setError(null);
        if (selectedImportTier.isEmpty()) {
            importTierPromptTv.setTextColor(UiKit.DANGER_TEXT);
            importTierPromptTv.setText("Choose a relationship tier first (Partner / Family / Friend / Work / General):");
            act.toast("Select a Relationship tier before importing");
            return;
        }
        UiKit.hideKeyboard(act);
        act.launchChatImport();
    }

    void onChatImportUri(final Uri u) {
        if (u == null) return;
        final String me = impNameEt.getText().toString().trim();
        final String tier = selectedImportTier.isEmpty() ? "general" : selectedImportTier;
        ioPool.execute(() -> {
            try {
                List<String> lines = new ArrayList<>();
                try (InputStream raw = act.getContentResolver().openInputStream(u)) {
                    if (raw == null) throw new IllegalStateException("Could not open selected file");
                    BufferedReader br = new BufferedReader(new InputStreamReader(raw, StandardCharsets.UTF_8));
                    String line;
                    while ((line = br.readLine()) != null && lines.size() < 40_000) lines.add(line);
                }
                final ChatImporter.Result r = ChatImporter.parse(lines, me);
                if (r.pairs.isEmpty()) {
                    final String senders = r.senders.isEmpty()
                            ? "No chat lines parsed — export as WhatsApp 'Without Media' .txt."
                            : "Found senders: " + TextUtils.join(", ", r.senders.keySet());
                    act.runOnUiThread(() -> {
                        if (act.isFinishing() || act.isDestroyed()) return;
                        act.trackAndShow(new AlertDialog.Builder(act)
                                .setTitle("WABOT_IMPORT_NO_MESSAGES")
                                .setMessage("No replies found for \"" + me + "\".\n\n" + senders)
                                .setPositiveButton("OK", null)
                                .create());
                    });
                    return;
                }
                final int added = ReplyEngine.get(act.getApplicationContext()).importPairs(r.pairs, tier);
                final String fp = ChatImporter.extractVoiceFingerprint(r.pairs);
                if (!fp.isEmpty()) Prefs.setVoiceProfile(act.getApplicationContext(), tier, fp);
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    act.toast("Imported " + added + " pairs into " + tier + " tier"
                            + (fp.isEmpty() ? "" : " · voice profile updated"));
                    if (activeSub == SUB_LEARNED) loadLearnedAsync();
                });
            } catch (Exception e) {
                act.toast("Chat import failed: " + e.getMessage());
            }
        });
    }

    private void startBackupExport() {
        String pass = backupPassEt.getText().toString();
        if (pass.trim().isEmpty()) {
            backupPassEt.setError("Enter a passphrase");
            act.toast("Enter a passphrase to encrypt backup");
            return;
        }
        backupPassEt.setError(null);
        UiKit.hideKeyboard(act);
        pendingExportPass = pass;
        act.launchBackupExport();
    }

    private void startBackupRestore() {
        String pass = backupPassEt.getText().toString();
        if (pass.trim().isEmpty()) {
            backupPassEt.setError("Enter the backup passphrase");
            act.toast("Enter passphrase first");
            return;
        }
        backupPassEt.setError(null);
        UiKit.hideKeyboard(act);
        pendingRestorePass = pass;
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle("Restore encrypted backup?")
                .setMessage("This replaces contacts, schedules, safety blocklists, and learned pairs on this device. API keys and offline models are left untouched.")
                .setPositiveButton("Choose .wabk", (d, w) -> act.launchBackupRestore())
                .setNegativeButton("Cancel", (d, w) -> pendingRestorePass = "")
                .create());
    }

    void onBackupExportUri(final Uri u) {
        final String pass = pendingExportPass;
        pendingExportPass = "";
        if (u == null || pass.isEmpty()) return;
        ioPool.execute(() -> {
            try {
                byte[] blob = Backup.export(act.getApplicationContext(), pass);
                try (OutputStream os = act.getContentResolver().openOutputStream(u)) {
                    if (os == null) throw new IllegalStateException("WABOT_BACKUP_IO: could not open output file");
                    os.write(blob);
                }
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if (backupPassEt != null) backupPassEt.setText("");
                    act.toast("Encrypted backup saved (" + (blob.length / 1024 + 1) + " KB)");
                });
            } catch (Exception e) {
                act.toast("Backup export failed: " + e.getMessage());
            }
        });
    }

    void onBackupRestoreUri(final Uri u) {
        final String pass = pendingRestorePass;
        pendingRestorePass = "";
        if (u == null || pass.isEmpty()) return;
        ioPool.execute(() -> {
            try {
                byte[] blob;
                try (InputStream in = act.getContentResolver().openInputStream(u)) {
                    blob = Backup.readBounded(in);
                }
                Backup.restore(act.getApplicationContext(), blob, pass);
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if (backupPassEt != null) backupPassEt.setText("");
                    act.toast("Backup restored — reloading");
                    act.recreate();
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "WABOT_BACKUP_CORRUPT" : e.getMessage();
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    act.trackAndShow(new AlertDialog.Builder(act)
                            .setTitle("Backup restore failed")
                            .setMessage(msg)
                            .setPositiveButton("OK", null)
                            .create());
                });
            }
        });
    }
}

