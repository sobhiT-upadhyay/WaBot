package com.sobhit.wabot;

import android.Manifest;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tab 3: Voice & AI.
 * Hosts Offline/Cloud engine controls, editable Model IDs, Keystore read-error separation,
 * auto-saved discrete switches, sticky-dirty behavior form, and dry-run Simulator.
 */
final class VoiceAiTab {
    private static final int TEXT = InputType.TYPE_CLASS_TEXT;
    private static final int NUM = InputType.TYPE_CLASS_NUMBER;
    private static final int PASS = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;

    private static final String[] SIM_SCENARIOS = {
            "Single message", "3 quick texts (1 burst)", "3 spaced texts (escalation)"
    };
    private static final String[] SIM_MODES = {
            Prefs.MODE_DRAFT, Prefs.MODE_AUTO, Prefs.MODE_BUSY_TEMPLATE, Prefs.MODE_ALERT_ONLY
    };
    private static final String[] SIM_MODE_LABELS = {
            "Draft", "Auto-send", "Busy note", "Alert-only"
    };

    private final MainActivity act;
    private final LinearLayout container;
    private final ScrollView scrollView;
    private final LinearLayout root;
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private LinearLayout stickyBar;

    // Cloud UI refs
    private Button[] providerBtns;
    private EditText fGeminiKey, fClaudeKey, fOpenaiKey, fActiveModel;
    private TextView gemKeyStateTv, claKeyStateTv, oaiKeyStateTv, gemErrTv, claErrTv, oaiErrTv;
    private TextView modelLblTv, savedModelChip;
    private Button btnClearGem, btnClearCla, btnClearOai;

    // Offline UI refs
    private LinearLayout localDlSection, localModelsSection;
    private ViewGroup localModelsRow;
    private TextView localStatusTv, localFitTv, localWarmupTv, localModelsLabelTv;
    private ProgressBar localProgress;
    private Button btnDl0, btnDl1, btnDl2, btnPickGguf, btnWarmup, btnDelGguf, btnDlCancel, btnToggleDl;
    private boolean localDlExpanded;
    private volatile boolean importPending;

    // Discrete controls
    private Switch fgsSwitch;
    private Button btnSchedStart, btnSchedEnd;
    private boolean syncingDiscrete;

    // Sticky-dirty form fields + baseline snapshot
    private EditText fUserName, fHold, fBurstWait, fReplyDelay, fPerContact, fTotal, fUrgency, fFacts, fStyle;
    private String baseUserName, baseHold, baseBurstWait, baseReplyDelay, basePerContact, baseTotal,
            baseUrgency, baseFacts, baseStyle;
    private boolean dirty;
    private boolean hydratingForm;

    // Simulator state & views
    private LinearLayout simBody;
    private ImageView simChevron;
    private boolean simExpanded;
    private ViewGroup simTargetRow, simModeRow, simScenarioRow;
    private EditText simMessageEt;
    private LinearLayout simWarnBanner, simOutputBox;
    private TextView simResultText;
    private Button simRunBtn;
    private String simSelectedContactId = ""; // "" -> raw preset
    private String simPreset = Prefs.PRESET_PARTNER;
    private String simMode = Prefs.MODE_DRAFT;
    private int simScenarioIdx = 0;
    private volatile boolean simRunning;

    VoiceAiTab(MainActivity act) {
        this.act = act;
        this.container = new LinearLayout(act);
        this.container.setOrientation(LinearLayout.VERTICAL);

        this.scrollView = new ScrollView(act);
        this.scrollView.setFillViewport(true);
        UiKit.polishScroll(this.scrollView);
        this.scrollView.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        this.root = new LinearLayout(act);
        this.root.setOrientation(LinearLayout.VERTICAL);
        this.root.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 14), UiKit.dp(act, 16), UiKit.dp(act, 14));
        UiKit.installFocusSink(this.root);
        this.scrollView.addView(this.root);

        buildEngineCard();
        buildDiscreteControlsCard();
        buildDirtyFormCard();
        buildSimulatorCard();

        View maxScroll = UiKit.maxWidthContainer(act, scrollView);
        container.addView(maxScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        stickyBar = UiKit.stickySaveBar(act, "Unsaved Voice & Rule changes", this::discardEdits, () -> saveForm(true));
        stickyBar.setVisibility(View.GONE);
        container.addView(stickyBar);

        hydrateFormFromPrefs();
        if (CloudLlm.isSupported()) refreshKeyStatusesAsync();
        if (LocalLlm.isSupported()) {
            attachLocalListener();
            syncModelUi();
        }
    }

    View view() { return container; }

    boolean isDirty() { return dirty; }

    void shutdown() {
        LocalLlm.setListener(null);
        ioPool.shutdownNow();
    }

    void onResume() {
        syncDiscreteSwitches();
        rebuildSimTargets();
        if (CloudLlm.isSupported()) refreshKeyStatusesAsync();
        if (LocalLlm.isSupported()) {
            attachLocalListener();
            syncModelUi();
        }
    }

    void onPause() {
        LocalLlm.setListener(null);
    }

    void syncDiscreteSwitches() {
        if (fgsSwitch != null) {
            syncingDiscrete = true;
            fgsSwitch.setChecked(Prefs.keepListenerActive(act));
            syncingDiscrete = false;
        }
    }

    void refreshSimulatorContacts() {
        rebuildSimTargets();
        if (LocalLlm.isSupported()) syncModelUi();
    }

    void handleModelImportUri(final Uri u) {
        if (u == null || importPending || LocalLlm.isBusy()) return;
        importPending = true;
        syncModelUi();
        ioPool.execute(() -> {
            try {
                LocalLlm.importFile(act.getApplicationContext(), u);
                Prefs.setPrimaryProvider(act, "local");
                importPending = false;
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    act.toast("Offline model imported");
                    act.refreshAll();
                });
            } catch (Exception e) {
                act.toast("Model import failed: " + e.getMessage());
            } finally {
                importPending = false;
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    syncModelUi();
                });
            }
        });
    }

    // ------------------------------------------------------------------ 1. Engine Card
    private void buildEngineCard() {
        LinearLayout card = UiKit.card(act);
        TextView hdr = UiKit.text(act, CloudLlm.isSupported() ? "Cloud AI Engine" : "On-device Offline AI", 16, UiKit.INK, true);
        hdr.setPadding(0, 0, 0, UiKit.dp(act, 4));
        card.addView(hdr);

        if (LocalLlm.isSupported()) buildLocalModelSection(card);
        if (CloudLlm.isSupported()) buildCloudSection(card);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(act, 14);
        root.addView(card, lp);
    }

    private void buildLocalModelSection(LinearLayout box) {
        LinearLayout chips = new LinearLayout(act);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.addView(UiKit.badgeChip(act, "Offline · No internet", UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT),
                UiKit.lpMargins(act, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 6, 0));
        localFitTv = UiKit.badgeChip(act, LocalLlm.fitBadgeText(act), UiKit.INK_SEC, UiKit.RAISED);
        chips.addView(localFitTv);
        box.addView(chips);

        localStatusTv = UiKit.text(act, LocalLlm.statusSummary(act), 12.5f, UiKit.ACCENT_TEXT, false);
        UiKit.makeMono(localStatusTv);
        localStatusTv.setPadding(0, UiKit.dp(act, 8), 0, UiKit.dp(act, 2));
        box.addView(localStatusTv);

        localWarmupTv = UiKit.text(act, "Memory: " + LocalLlm.warmupLabel(), 12, UiKit.INK_MUTED, false);
        localWarmupTv.setPadding(0, 0, 0, UiKit.dp(act, 6));
        box.addView(localWarmupTv);

        localProgress = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        localProgress.setIndeterminate(true);
        localProgress.setVisibility(View.GONE);
        box.addView(localProgress, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 8));

        localModelsSection = new LinearLayout(act);
        localModelsSection.setOrientation(LinearLayout.VERTICAL);
        localModelsLabelTv = UiKit.text(act, "Installed models (tap to choose)", 12.5f, UiKit.INK_SEC, true);
        localModelsLabelTv.setPadding(0, UiKit.dp(act, 2), 0, UiKit.dp(act, 6));
        localModelsSection.addView(localModelsLabelTv);
        localModelsRow = UiKit.flowRow(act, 6, 6);
        localModelsSection.addView(localModelsRow);
        localModelsSection.setVisibility(View.GONE);
        box.addView(localModelsSection, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 8));

        localDlSection = new LinearLayout(act);
        localDlSection.setOrientation(LinearLayout.VERTICAL);
        TextView cap = UiKit.text(act,
                "Download Qwen 2.5 or GPT 3B (GPT-5 Distill) GGUF in your browser (Qwen 0.5B fits 4–6 GB RAM; GPT 3B needs 8 GB+ RAM), then tap Add .gguf.",
                12.5f, UiKit.INK_SEC, false);
        cap.setPadding(0, 0, 0, UiKit.dp(act, 10));
        localDlSection.addView(cap);

        ViewGroup dlRow = UiKit.flowRow(act, 8, 8);
        btnDl0 = UiKit.primaryButton(act, "Get Qwen 0.5B (469 MB)", v -> openPresetUrl(0));
        dlRow.addView(btnDl0);
        btnDl1 = UiKit.secondaryButton(act, "Get Qwen 1.5B (1.04 GB)", v -> openPresetUrl(1), 44);
        dlRow.addView(btnDl1);
        btnDl2 = UiKit.secondaryButton(act, "Get GPT 3B (1.9 GB)", v -> openPresetUrl(2), 44);
        dlRow.addView(btnDl2);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.bottomMargin = UiKit.dp(act, 4);
        localDlSection.addView(dlRow, dlp);
        box.addView(localDlSection);

        ViewGroup actRow = UiKit.flowRow(act, 8, 8);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = UiKit.dp(act, 6);
        btnPickGguf = UiKit.outlineButton(act, "Pick .gguf", v -> {
            if (isModelBusy()) return;
            act.launchModelPicker();
        }, 40);
        actRow.addView(btnPickGguf);

        btnWarmup = UiKit.outlineButton(act, "Warm up", v -> {
            if (isModelBusy() || !LocalLlm.isReady(act) || LocalLlm.isWarmedUp()) return;
            LocalLlm.warmupAsync(act, true);
            act.toast("Loading model into memory...");
        }, 40);
        actRow.addView(btnWarmup);

        btnDelGguf = UiKit.outlineButton(act, "Delete", v -> confirmDeleteModel(), 40);
        btnDelGguf.setTextColor(UiKit.DANGER_TEXT);
        actRow.addView(btnDelGguf);

        btnToggleDl = UiKit.outlineButton(act, "Get models", v -> {
            localDlExpanded = !localDlExpanded;
            syncModelUi();
        }, 40);
        actRow.addView(btnToggleDl);

        btnDlCancel = UiKit.outlineButton(act, "Cancel", v -> LocalLlm.cancelImport(), 40);
        btnDlCancel.setVisibility(View.GONE);
        actRow.addView(btnDlCancel);

        box.addView(actRow, alp);
    }

    private void confirmDeleteModel() {
        if (isModelBusy() || !LocalLlm.isReady(act)) return;
        List<LocalLlm.ModelInfo> models = LocalLlm.listModels(act);
        String activePath = "";
        String activeName = "the selected .gguf model";
        for (LocalLlm.ModelInfo m : models) {
            if (m.active) {
                activePath = m.path;
                activeName = m.name;
                break;
            }
        }
        final String delPath = activePath;
        final String delLabel = LocalLlm.displayName(activeName);
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle("Delete offline model?")
                .setMessage("Remove " + activeName + " from CalmPing Offline storage?")
                .setPositiveButton("Delete", (d, w) -> {
                    btnDelGguf.setEnabled(false);
                    ioPool.execute(() -> {
                        LocalLlm.deleteModel(act.getApplicationContext(), delPath);
                        act.runOnUiThread(() -> {
                            if (act.isFinishing() || act.isDestroyed()) return;
                            syncModelUi();
                            act.refreshAll();
                            act.toast("Deleted " + delLabel);
                        });
                    });
                })
                .setNegativeButton("Cancel", null)
                .create());
    }

    private void onModelPillClicked(final LocalLlm.ModelInfo m) {
        if (isModelBusy()) return;
        if (m.active) {
            if (!LocalLlm.isWarmedUp()) {
                LocalLlm.warmupAsync(act, true);
                act.toast("Loading " + LocalLlm.displayName(m.name) + "...");
            }
            return;
        }
        ioPool.execute(() -> {
            boolean ok = LocalLlm.selectModel(act.getApplicationContext(), m.path);
            if (ok) Prefs.setPrimaryProvider(act, "local");
            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.isDestroyed()) return;
                syncModelUi();
                act.refreshAll();
                if (ok) {
                    String note = m.heavy ? " (Heavy for this RAM — Draft mode recommended)" : "";
                    act.toast("Selected " + LocalLlm.displayName(m.name) + note);
                } else {
                    act.toast("Could not switch model — try importing again");
                }
            });
        });
    }

    private static String formatSizeMb(long sizeMb) {
        return sizeMb >= 1024L
                ? String.format(Locale.US, "%.2f GB", sizeMb / 1024f)
                : (sizeMb + " MB");
    }

    private void openPresetUrl(int idx) {
        String u = LocalLlm.presetUrl(idx);
        if (u.isEmpty()) return;
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
            act.toast("Downloading in browser — when done, tap Add .gguf");
        } catch (ActivityNotFoundException e) {
            act.toast("No browser found — download a .gguf model and tap Add .gguf");
        }
    }

    private void attachLocalListener() {
        LocalLlm.setListener(status -> act.runOnUiThread(() -> {
            if (act.isFinishing() || act.isDestroyed()) return;
            if ("WARMUP_START".equals(status) || "WARMUP_DONE".equals(status)) {
                syncModelUi();
                return;
            }
            if (status != null && status.startsWith("ERR:")) {
                act.toast(status.substring(4));
                syncModelUi();
                return;
            }
            if (LocalLlm.isBusy() || importPending) {
                if (localStatusTv != null && status != null && !status.isEmpty()) {
                    localStatusTv.setTextColor(UiKit.WARN_TEXT);
                    localStatusTv.setText(status);
                }
                if (localProgress != null) localProgress.setVisibility(View.VISIBLE);
                return;
            }
            syncModelUi();
        }));
    }

    private boolean isModelBusy() { return simRunning || importPending || LocalLlm.isBusy(); }

    private void syncModelUi() {
        if (!LocalLlm.isSupported() || localStatusTv == null) return;
        boolean busy = isModelBusy();
        boolean importing = importPending || LocalLlm.isBusy();
        boolean ready = LocalLlm.isReady(act);
        boolean warmed = ready && LocalLlm.isWarmedUp();
        if (busy) act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (importing) {
            String s = LocalLlm.busyStatus();
            localStatusTv.setTextColor(UiKit.WARN_TEXT);
            localStatusTv.setText(s.isEmpty() ? "Importing model..." : s);
        } else {
            localStatusTv.setTextColor(ready ? UiKit.ACCENT_TEXT : UiKit.WARN_TEXT);
            localStatusTv.setText(LocalLlm.statusSummary(act));
        }
        if (localWarmupTv != null) localWarmupTv.setText("Memory: " + LocalLlm.warmupLabel());
        if (localFitTv != null) {
            localFitTv.setText(LocalLlm.fitBadgeText(act));
            boolean heavy = ready && LocalLlm.isHeavyModel(act);
            localFitTv.setTextColor(heavy ? UiKit.WARN_TEXT : ready ? UiKit.ACCENT_TEXT : UiKit.INK_SEC);
            localFitTv.setBackground(UiKit.roundRect(
                    heavy ? UiKit.WARN_SOFT : ready ? UiKit.ACCENT_SOFT : UiKit.RAISED, 0, 0, UiKit.dp(act, 6)));
        }
        if (localProgress != null) localProgress.setVisibility(importing ? View.VISIBLE : View.GONE);
        if (localModelsSection != null && localModelsRow != null) {
            List<LocalLlm.ModelInfo> models = LocalLlm.listModels(act);
            if (models.isEmpty()) {
                localModelsSection.setVisibility(View.GONE);
                localModelsRow.removeAllViews();
            } else {
                localModelsSection.setVisibility(View.VISIBLE);
                if (localModelsLabelTv != null) {
                    localModelsLabelTv.setText(models.size() > 1
                            ? "Installed models (" + models.size() + " · tap to switch)"
                            : "Installed model");
                }
                localModelsRow.removeAllViews();
                for (final LocalLlm.ModelInfo m : models) {
                    String label = LocalLlm.displayName(m.name) + " · " + formatSizeMb(m.sizeMb);
                    Button pill = UiKit.pillButton(act, label, m.active,
                            UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> onModelPillClicked(m));
                    pill.setEnabled(!busy);
                    localModelsRow.addView(pill);
                }
            }
        }
        if (localDlSection != null) localDlSection.setVisibility((!ready || localDlExpanded) ? View.VISIBLE : View.GONE);
        if (btnToggleDl != null) {
            btnToggleDl.setVisibility(ready && !importing ? View.VISIBLE : View.GONE);
            btnToggleDl.setText(localDlExpanded ? "Hide downloads" : "Get models");
        }
        if (btnDl0 != null) btnDl0.setEnabled(!busy);
        if (btnDl1 != null) btnDl1.setEnabled(!busy);
        if (btnDl2 != null) btnDl2.setEnabled(!busy);
        if (btnPickGguf != null) {
            btnPickGguf.setEnabled(!busy);
            btnPickGguf.setText(ready ? "Add .gguf" : "Pick .gguf");
        }
        if (btnWarmup != null) {
            boolean warming = ready && !warmed && "Loading...".equals(LocalLlm.warmupLabel());
            btnWarmup.setText(warmed ? "Loaded" : warming ? "Loading..." : "Warm up");
            boolean canWarm = !busy && ready && !warmed && !warming;
            btnWarmup.setEnabled(canWarm);
            btnWarmup.setAlpha(warmed ? 0.65f : canWarm ? 1f : 0.45f);
        }
        if (btnDelGguf != null) {
            btnDelGguf.setVisibility(ready ? View.VISIBLE : View.GONE);
            btnDelGguf.setEnabled(!busy && ready);
        }
        if (btnDlCancel != null) btnDlCancel.setVisibility(importing ? View.VISIBLE : View.GONE);
    }

    private void buildCloudSection(LinearLayout box) {
        TextView pl = UiKit.text(act, "Primary AI provider", 13, UiKit.INK_SEC, true);
        pl.setPadding(0, UiKit.dp(act, 6), 0, UiKit.dp(act, 6));
        box.addView(pl);

        LinearLayout pRow = new LinearLayout(act);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        pRow.setPadding(0, 0, 0, UiKit.dp(act, 10));
        final String[] ids = {"gemini", "claude", "openai"};
        final String[] names = {"Gemini", "Claude", "ChatGPT"};
        providerBtns = new Button[ids.length];
        for (int i = 0; i < ids.length; i++) {
            final String pid = ids[i];
            Button b = UiKit.outlineButton(act, names[i], v -> {
                Prefs.setPrimaryProvider(act, pid);
                styleProviderButtons();
                syncModelEditorToActiveProvider();
            }, 40);
            providerBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i < ids.length - 1) lp.rightMargin = UiKit.dp(act, 6);
            pRow.addView(b, lp);
        }
        box.addView(pRow);

        // Editable provider Model ID
        LinearLayout modelHdr = new LinearLayout(act);
        modelHdr.setOrientation(LinearLayout.HORIZONTAL);
        modelHdr.setGravity(Gravity.CENTER_VERTICAL);
        modelLblTv = UiKit.text(act, "Model ID", 13, UiKit.INK_SEC, true);
        modelHdr.addView(modelLblTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        savedModelChip = UiKit.badgeChip(act, "Saved", UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
        modelHdr.addView(savedModelChip);
        box.addView(modelHdr);

        fActiveModel = UiKit.field(act, "Provider model ID", "", TEXT, 1);
        UiKit.makeMono(fActiveModel);
        fActiveModel.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (savedModelChip == null) return;
                String prov = Prefs.primaryProvider(act);
                String saved = Prefs.modelForProvider(act, prov);
                String cur = s == null ? "" : s.toString().replaceAll("[\\r\\n]", "").trim();
                if (!cur.equals(saved)) {
                    savedModelChip.setText("Unsaved");
                    savedModelChip.setTextColor(UiKit.WARN_TEXT);
                    savedModelChip.setBackground(UiKit.roundRect(UiKit.WARN_SOFT, 0, 0, UiKit.dp(act, 6)));
                } else {
                    String def = Prefs.defaultModelForProvider(prov);
                    savedModelChip.setText("Saved · " + (saved.equals(def) ? "Default" : "Custom"));
                    savedModelChip.setTextColor(UiKit.ACCENT_TEXT);
                    savedModelChip.setBackground(UiKit.roundRect(UiKit.ACCENT_SOFT, 0, 0, UiKit.dp(act, 6)));
                }
            }
        });
        box.addView(fActiveModel, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 6, 0, 6));

        ViewGroup modelBtns = UiKit.flowRow(act, 8, 8);
        modelBtns.addView(UiKit.secondaryButton(act, "Save model ID", v -> {
            UiKit.hideKeyboard(act);
            String prov = Prefs.primaryProvider(act);
            String val = fActiveModel.getText().toString().replaceAll("[\\r\\n]", "").trim();
            if (val.isEmpty()) val = Prefs.defaultModelForProvider(prov);
            Prefs.setModelForProvider(act, prov, val);
            syncModelEditorToActiveProvider();
            act.toast("Model set to " + val);
        }, 38));
        modelBtns.addView(UiKit.outlineButton(act, "Reset to default", v -> {
            UiKit.hideKeyboard(act);
            String prov = Prefs.primaryProvider(act);
            Prefs.setModelForProvider(act, prov, "");
            syncModelEditorToActiveProvider();
            act.toast("Reset to " + Prefs.defaultModelForProvider(prov));
        }, 38));
        box.addView(modelBtns);

        UiKit.switchRow(box, act, "Fallback to other providers",
                "Tries other saved providers if primary returns an error",
                Prefs.fallback(act), on -> Prefs.setBool(act, "fallback", on));

        box.addView(UiKit.divider(act), UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, 1, 0, 8, 0, 10));

        // API key rows (blank masked inputs with Unsaved badge + disabled Clear when empty + Keystore errors)
        fGeminiKey = UiKit.field(act, "Enter Gemini API key", "", PASS, 1);
        gemKeyStateTv = UiKit.badgeChip(act, "Not set", UiKit.INK_MUTED, UiKit.RAISED);
        gemErrTv = UiKit.text(act, "", 12, UiKit.DANGER_TEXT, true);
        btnClearGem = UiKit.outlineButton(act, "Clear", v -> clearApiKey("gemini"), 36);
        addKeyBlock(box, "Gemini API key", fGeminiKey, gemKeyStateTv, gemErrTv, btnClearGem);

        fClaudeKey = UiKit.field(act, "Enter Claude API key", "", PASS, 1);
        claKeyStateTv = UiKit.badgeChip(act, "Not set", UiKit.INK_MUTED, UiKit.RAISED);
        claErrTv = UiKit.text(act, "", 12, UiKit.DANGER_TEXT, true);
        btnClearCla = UiKit.outlineButton(act, "Clear", v -> clearApiKey("claude"), 36);
        addKeyBlock(box, "Claude API key", fClaudeKey, claKeyStateTv, claErrTv, btnClearCla);

        fOpenaiKey = UiKit.field(act, "Enter ChatGPT API key", "", PASS, 1);
        oaiKeyStateTv = UiKit.badgeChip(act, "Not set", UiKit.INK_MUTED, UiKit.RAISED);
        oaiErrTv = UiKit.text(act, "", 12, UiKit.DANGER_TEXT, true);
        btnClearOai = UiKit.outlineButton(act, "Clear", v -> clearApiKey("openai"), 36);
        addKeyBlock(box, "ChatGPT API key", fOpenaiKey, oaiKeyStateTv, oaiErrTv, btnClearOai);

        Button saveKeys = UiKit.primaryButton(act, "Save API keys", v -> saveApiKeys());
        box.addView(saveKeys, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 12, 0, 0));

        styleProviderButtons();
        syncModelEditorToActiveProvider();
    }

    private void addKeyBlock(LinearLayout parent, String title, final EditText field,
                             final TextView stateChip, TextView errTv, Button clearBtn) {
        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(0, UiKit.dp(act, 8), 0, UiKit.dp(act, 4));
        hdr.addView(UiKit.text(act, title, 13, UiKit.INK_SEC, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hdr.addView(stateChip);
        parent.addView(hdr);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        flp.rightMargin = UiKit.dp(act, 6);
        row.addView(field, flp);
        clearBtn.setTextColor(UiKit.DANGER_TEXT);
        row.addView(clearBtn);
        parent.addView(row);

        errTv.setVisibility(View.GONE);
        errTv.setPadding(0, UiKit.dp(act, 3), 0, 0);
        parent.addView(errTv);

        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (s != null && s.length() > 0) {
                    stateChip.setText("Unsaved");
                    stateChip.setTextColor(UiKit.WARN_TEXT);
                    stateChip.setBackground(UiKit.roundRect(UiKit.WARN_SOFT, 0, 0, UiKit.dp(act, 6)));
                } else {
                    refreshKeyStatusesAsync();
                }
            }
        });
    }

    private void refreshKeyStatusesAsync() {
        ioPool.execute(() -> {
            final KeyState g = readKeyState("gemini");
            final KeyState c = readKeyState("claude");
            final KeyState o = readKeyState("openai");
            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.isDestroyed()) return;
                applyKeyState(fGeminiKey, gemKeyStateTv, gemErrTv, btnClearGem, g, "Enter Gemini API key");
                applyKeyState(fClaudeKey, claKeyStateTv, claErrTv, btnClearCla, c, "Enter Claude API key");
                applyKeyState(fOpenaiKey, oaiKeyStateTv, oaiErrTv, btnClearOai, o, "Enter ChatGPT API key");
            });
        });
    }

    private KeyState readKeyState(String prov) {
        boolean hasCipher = SecureStore.hasCiphertext(act, prov);
        if (!hasCipher) return new KeyState(false, false, "");
        try {
            String val = SecureStore.getOrThrow(act, prov);
            return new KeyState(!val.isEmpty(), false, "");
        } catch (Exception e) {
            return new KeyState(true, true, e.getMessage() == null ? "WABOT_KEYSTORE_READ_FAILED" : e.getMessage());
        }
    }

    private void applyKeyState(EditText et, TextView chip, TextView errTv, Button clrBtn, KeyState ks, String emptyHint) {
        if (et == null) return;
        boolean hasTyped = et.getText().length() > 0;
        et.setHint(ks.readError ? "Keystore error — re-enter key to replace"
                : ks.present ? "Saved — leave blank to keep" : emptyHint);
        if (!hasTyped) {
            if (ks.readError) {
                chip.setText("Keystore error");
                chip.setTextColor(UiKit.DANGER_TEXT);
                chip.setBackground(UiKit.roundRect(UiKit.DANGER_SOFT, 0, 0, UiKit.dp(act, 6)));
            } else if (ks.present) {
                chip.setText("Saved");
                chip.setTextColor(UiKit.ACCENT_TEXT);
                chip.setBackground(UiKit.roundRect(UiKit.ACCENT_SOFT, 0, 0, UiKit.dp(act, 6)));
            } else {
                chip.setText("Not set");
                chip.setTextColor(UiKit.INK_MUTED);
                chip.setBackground(UiKit.roundRect(UiKit.RAISED, 0, 0, UiKit.dp(act, 6)));
            }
        }
        if (ks.readError) {
            errTv.setVisibility(View.VISIBLE);
            errTv.setText(ks.error);
        } else {
            errTv.setVisibility(View.GONE);
            errTv.setText("");
        }
        clrBtn.setEnabled(ks.present || hasTyped);
        clrBtn.setAlpha((ks.present || hasTyped) ? 1f : 0.45f);
    }

    private void clearApiKey(final String prov) {
        ioPool.execute(() -> {
            try {
                if ("gemini".equals(prov)) Prefs.setGeminiKey(act, "");
                else if ("claude".equals(prov)) Prefs.setClaudeKey(act, "");
                else Prefs.setOpenaiKey(act, "");
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if ("gemini".equals(prov)) fGeminiKey.setText("");
                    else if ("claude".equals(prov)) fClaudeKey.setText("");
                    else fOpenaiKey.setText("");
                    refreshKeyStatusesAsync();
                    act.refreshAll();
                    act.toast("API key cleared");
                });
            } catch (Exception e) {
                act.toast("Failed to clear key: " + e.getMessage());
            }
        });
    }

    private void saveApiKeys() {
        UiKit.hideKeyboard(act);
        final String gk = fGeminiKey.getText().toString().trim();
        final String ck = fClaudeKey.getText().toString().trim();
        final String ok = fOpenaiKey.getText().toString().trim();
        if (gk.isEmpty() && ck.isEmpty() && ok.isEmpty()) {
            act.toast("No new key text entered (existing keys kept)");
            return;
        }
        ioPool.execute(() -> {
            try {
                if (!gk.isEmpty()) Prefs.setGeminiKey(act, gk);
                if (!ck.isEmpty()) Prefs.setClaudeKey(act, ck);
                if (!ok.isEmpty()) Prefs.setOpenaiKey(act, ok);
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    fGeminiKey.setText("");
                    fClaudeKey.setText("");
                    fOpenaiKey.setText("");
                    refreshKeyStatusesAsync();
                    act.refreshAll();
                    act.toast("API keys encrypted & saved");
                });
            } catch (Exception e) {
                act.toast("Failed to save key: " + e.getMessage());
            }
        });
    }

    private void styleProviderButtons() {
        if (providerBtns == null) return;
        String cur = Prefs.primaryProvider(act);
        String[] ids = {"gemini", "claude", "openai"};
        for (int i = 0; i < ids.length; i++) {
            boolean active = ids[i].equals(cur);
            Button b = providerBtns[i];
            if (b == null) continue;
            b.setTextColor(active ? 0xFFFFFFFF : UiKit.INK);
            b.setBackground(active
                    ? UiKit.rippleRound(UiKit.ACCENT, 0, 0, UiKit.dp(act, 8), 0x29FFFFFF)
                    : UiKit.rippleRound(UiKit.CARD, UiKit.HAIRLINE_STRONG, UiKit.dp(act, 1), UiKit.dp(act, 8), 0x141F1B16));
        }
    }

    private void syncModelEditorToActiveProvider() {
        if (fActiveModel == null) return;
        String prov = Prefs.primaryProvider(act);
        String label = "claude".equals(prov) ? "Claude" : "openai".equals(prov) ? "ChatGPT" : "Gemini";
        String cur = Prefs.modelForProvider(act, prov);
        String def = Prefs.defaultModelForProvider(prov);
        modelLblTv.setText("Model ID (" + label + ")");
        savedModelChip.setText("Saved · " + (cur.equals(def) ? "Default" : "Custom"));
        savedModelChip.setTextColor(UiKit.ACCENT_TEXT);
        savedModelChip.setBackground(UiKit.roundRect(UiKit.ACCENT_SOFT, 0, 0, UiKit.dp(act, 6)));
        fActiveModel.setText(cur);
    }

    // ------------------------------------------------------------------ 4. Collapsible Reply Preview Simulator
    private void buildSimulatorCard() {
        LinearLayout card = UiKit.card(act);

        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setMinimumHeight(UiKit.dp(act, 48));
        hdr.setBackground(UiKit.rippleRound(0x00000000, 0, 0, UiKit.dp(act, 8), 0x101F1B16));
        hdr.setContentDescription("Reply Preview, " + (simExpanded ? "expanded" : "collapsed"));

        LinearLayout hdrTxt = new LinearLayout(act);
        hdrTxt.setOrientation(LinearLayout.VERTICAL);
        hdrTxt.addView(UiKit.text(act, "Reply Preview", 16, UiKit.INK, true));
        TextView cap = UiKit.text(act, "Test saved settings against a sample message",
                12.5f, UiKit.INK_SEC, false);
        cap.setPadding(0, UiKit.dp(act, 2), 0, 0);
        hdrTxt.addView(cap);
        hdr.addView(hdrTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        simChevron = new ImageView(act);
        simChevron.setImageResource(UiKit.icon(act, "ic_chevron"));
        simChevron.setRotation(simExpanded ? 180f : 0f);
        hdr.addView(simChevron, new LinearLayout.LayoutParams(UiKit.dp(act, 18), UiKit.dp(act, 18)));
        card.addView(hdr);

        simBody = new LinearLayout(act);
        simBody.setOrientation(LinearLayout.VERTICAL);
        simBody.setVisibility(simExpanded ? View.VISIBLE : View.GONE);

        TextView tgtLbl = UiKit.text(act, "Contact or preset", 12, UiKit.INK_MUTED, true);
        tgtLbl.setPadding(0, UiKit.dp(act, 12), 0, UiKit.dp(act, 6));
        simBody.addView(tgtLbl);
        simTargetRow = UiKit.flowRow(act, 6, 6);
        simBody.addView(simTargetRow);

        TextView mLbl = UiKit.text(act, "Mode", 12, UiKit.INK_MUTED, true);
        mLbl.setPadding(0, UiKit.dp(act, 10), 0, UiKit.dp(act, 6));
        simBody.addView(mLbl);
        simModeRow = UiKit.flowRow(act, 6, 6);
        rebuildSimModes();
        simBody.addView(simModeRow);

        TextView sLbl = UiKit.text(act, "Burst scenario", 12, UiKit.INK_MUTED, true);
        sLbl.setPadding(0, UiKit.dp(act, 10), 0, UiKit.dp(act, 6));
        simBody.addView(sLbl);
        simScenarioRow = UiKit.flowRow(act, 6, 6);
        rebuildSimScenarios();
        simBody.addView(simScenarioRow);

        simWarnBanner = UiKit.innerCard(act);
        simWarnBanner.setBackground(UiKit.roundRect(UiKit.WARN_SOFT, UiKit.WARN, UiKit.dp(act, 1), UiKit.dp(act, 10)));
        simWarnBanner.setVisibility(View.GONE);
        simBody.addView(simWarnBanner, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));

        simMessageEt = UiKit.field(act, "Sample incoming message (e.g. kaha ho?)",
                "kaha pahuncha? everything ok?", TEXT, 2);
        simBody.addView(simMessageEt, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 10));

        simRunBtn = UiKit.primaryButton(act, "Test Reply", v -> runSimulation());
        simBody.addView(simRunBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        simOutputBox = UiKit.innerCard(act);
        simOutputBox.setVisibility(View.GONE);
        simResultText = UiKit.text(act, "", 13, UiKit.INK, false);
        simOutputBox.addView(simResultText);
        simBody.addView(simOutputBox, UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));

        card.addView(simBody);
        hdr.setOnClickListener(v -> {
            UiKit.hideKeyboard(act);
            simExpanded = !simExpanded;
            simBody.animate().cancel();
            if (simExpanded) {
                simBody.setVisibility(View.VISIBLE);
                if (!UiKit.reducedMotion(act)) {
                    simBody.setAlpha(0f);
                    simBody.setTranslationY(UiKit.dp(act, 6));
                    simBody.animate().alpha(1f).translationY(0f)
                            .setDuration(UiKit.DUR_BASE).setInterpolator(UiKit.EASE_OUT).start();
                } else {
                    simBody.setAlpha(1f);
                    simBody.setTranslationY(0f);
                }
            } else {
                simBody.setVisibility(View.GONE);
                simBody.setAlpha(1f);
                simBody.setTranslationY(0f);
            }
            simChevron.animate().rotation(simExpanded ? 180f : 0f)
                    .setDuration(UiKit.DUR_FAST).setInterpolator(UiKit.EASE_OUT).start();
            hdr.setContentDescription("Reply Preview, " + (simExpanded ? "expanded" : "collapsed"));
            if (simExpanded) {
                scrollView.post(() -> scrollView.smoothScrollTo(0, card.getTop()));
            }
        });

        rebuildSimTargets();
        root.addView(card);
    }

    private void rebuildSimTargets() {
        if (simTargetRow == null) return;
        simTargetRow.removeAllViews();
        List<Prefs.Contact> cs = Prefs.contacts(act);
        if (!cs.isEmpty()) {
            for (final Prefs.Contact ct : cs) {
                boolean sel = ct.id.equals(simSelectedContactId);
                String lbl = ct.name + " (" + ct.preset.toLowerCase(Locale.US) + ")";
                simTargetRow.addView(UiKit.pillButton(act, lbl, sel,
                        UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                            simSelectedContactId = ct.id;
                            simPreset = ct.preset;
                            simMode = ct.mode;
                            rebuildSimTargets();
                            rebuildSimModes();
                            updateSimBanner();
                        }));
            }
        }
        String[] rawPresets = {Prefs.PRESET_PARTNER, Prefs.PRESET_FAMILY, Prefs.PRESET_FRIEND, Prefs.PRESET_WORK};
        String[] rawLabels = cs.isEmpty()
                ? new String[]{"Partner (Sample)", "Family (Sample)", "Friend (Sample)", "Work (Sample)"}
                : new String[]{"Preset: Partner", "Preset: Family", "Preset: Friend", "Preset: Work"};
        for (int i = 0; i < rawPresets.length; i++) {
            final String rp = rawPresets[i];
            boolean sel = simSelectedContactId.isEmpty() && rp.equals(simPreset);
            simTargetRow.addView(UiKit.pillButton(act, rawLabels[i], sel,
                    UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                        simSelectedContactId = "";
                        simPreset = rp;
                        rebuildSimTargets();
                        updateSimBanner();
                    }));
        }
        updateSimBanner();
    }

    private void rebuildSimModes() {
        if (simModeRow == null) return;
        simModeRow.removeAllViews();
        for (int i = 0; i < SIM_MODES.length; i++) {
            final String m = SIM_MODES[i];
            boolean sel = m.equals(simMode);
            simModeRow.addView(UiKit.pillButton(act, SIM_MODE_LABELS[i], sel,
                    UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                        simMode = m;
                        rebuildSimModes();
                    }));
        }
    }

    private void rebuildSimScenarios() {
        if (simScenarioRow == null) return;
        simScenarioRow.removeAllViews();
        for (int i = 0; i < SIM_SCENARIOS.length; i++) {
            final int idx = i;
            boolean sel = simScenarioIdx == idx;
            simScenarioRow.addView(UiKit.pillButton(act, SIM_SCENARIOS[i], sel,
                    UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                        simScenarioIdx = idx;
                        rebuildSimScenarios();
                    }));
        }
    }

    private void updateSimBanner() {
        if (simWarnBanner == null) return;
        simWarnBanner.removeAllViews();
        List<String> notes = new ArrayList<>();
        Prefs.Contact selected = Prefs.findById(act, simSelectedContactId);
        if (selected != null && !selected.enabled) notes.add("Contact is muted (Enabled OFF)");
        if (Prefs.paused(act)) notes.add("CalmPing is currently paused/snoozed");
        boolean ov = selected != null && selected.overrideSchedule;
        if (!Prefs.inSchedule(act) && !ov) notes.add("Outside Active hours window");
        if (notes.isEmpty()) {
            simWarnBanner.setVisibility(View.GONE);
        } else {
            simWarnBanner.setVisibility(View.VISIBLE);
            simWarnBanner.addView(UiKit.text(act, "Note: " + TextUtils.join(" · ", notes),
                    12.5f, UiKit.WARN_TEXT, true));
        }
    }

    private void runSimulation() {
        UiKit.hideKeyboard(act);
        if (simRunning) return;
        String sample = simMessageEt.getText().toString().trim();
        if (sample.isEmpty()) sample = "kaha ho? call me";
        final String incoming = sample;
        final Prefs.Contact ctSnap = Prefs.findById(act, simSelectedContactId);
        final String usePreset = ctSnap != null ? ctSnap.preset : simPreset;
        final String useMode = simMode;
        final String useNote = ctSnap != null ? ctSnap.note : "";
        final boolean useEnabled = ctSnap == null || ctSnap.enabled;
        final boolean useOverride = ctSnap != null && ctSnap.overrideSchedule;
        final boolean escalateOn = Prefs.PRESET_PARTNER.equals(usePreset)
                && (ctSnap == null || ctSnap.escalateOnDistress);
        final int scenario = simScenarioIdx;

        simRunning = true;
        simRunBtn.setEnabled(false);
        simRunBtn.setText("Testing...");
        simRunBtn.setAlpha(0.7f);
        simOutputBox.setVisibility(View.VISIBLE);
        simOutputBox.removeAllViews();
        simResultText = UiKit.text(act, "Simulating...", 13, UiKit.INK_SEC, false);
        simOutputBox.addView(simResultText);

        ioPool.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                // 1. Ephemeral Conflict Escalation check (zero Prefs writes)
                EscalationTracker.State eph = new EscalationTracker.State();
                boolean escalated = false;
                java.util.regex.Pattern customUrg = Prefs.customUrgencyPattern(act);
                if (escalateOn) {
                    if (scenario == 0) {
                        escalated = EscalationTracker.recordTurn(eph, t0, t0, incoming, "", 0L,
                                TextRules.isUrgent(incoming, customUrg), true);
                    } else if (scenario == 1) {
                        // 3 quick bursts spaced 3s (< 10s coalesce -> stays 1 turn unless urgent keyword)
                        for (int b = 0; b < 3; b++) {
                            if (EscalationTracker.recordTurn(eph, t0 + b * 3_000L, t0 + b * 3_000L, incoming, "", 0L,
                                    TextRules.isUrgent(incoming, customUrg), true)) escalated = true;
                        }
                    } else {
                        // 3 spaced turns 25s apart (>= 10s turn increment -> escalates!)
                        for (int b = 0; b < 3; b++) {
                            if (EscalationTracker.recordTurn(eph, t0 + b * 25_000L, t0 + b * 25_000L, incoming, "", 0L,
                                    TextRules.isUrgent(incoming, customUrg), true)) escalated = true;
                        }
                    }
                }

                // 2. Shared pure RoutingPolicy check
                java.util.regex.Pattern extraBlock = Prefs.extraBlock(act);
                String promptCheck = TextRules.stripMediaCaptionPrefix(incoming);
                RoutingPolicy.Input in = new RoutingPolicy.Input();
                in.mode = useMode;
                in.contactEnabled = useEnabled;
                in.overrideSchedule = useOverride;
                in.paused = Prefs.paused(act);
                in.inSchedule = Prefs.inSchedule(act);
                in.held = false;
                in.escalated = escalated;
                in.confidential = TextRules.sensitive(promptCheck, extraBlock);
                in.media = TextRules.media(incoming);
                in.hasUrl = TextRules.containsUrl(promptCheck);
                in.rateLimited = false;
                in.hasBusyContext = ReplyEngine.hasBusyContext(act, t0);
                in.busyFallback = Prefs.busyFallback(act);
                in.aiConfigured = ReplyEngine.isAiConfigured(act);

                RoutingPolicy.Decision dec = RoutingPolicy.evaluate(in);
                String finalOutcome = dec.outcome;
                String previewReply = "";
                long ms = 0L;

                if (dec.useBusyTemplate) {
                    previewReply = ReplyEngine.busyTemplateForCurrentState(act, t0);
                } else if (!dec.callAi && "AUTO".equals(dec.outcome)) {
                    previewReply = ReplyEngine.autoFallbackForCurrentState(act, "_sim", usePreset, incoming, t0);
                } else if (dec.callAi) {
                    try {
                        ReplyEngine.Result r = ReplyEngine.get(act).reply(act, "_sim", useNote, usePreset, promptCheck, true);
                        ms = System.currentTimeMillis() - t0;
                        boolean badOut = TextRules.sensitive(r.text, extraBlock)
                                || TextRules.containsUrl(r.text);
                        finalOutcome = RoutingPolicy.resolvePostAiOutcome(
                                useMode, r.text, badOut, false, in.hasBusyContext, in.busyFallback);
                        if ("BUSY_TEMPLATE".equals(finalOutcome)) {
                            previewReply = ReplyEngine.busyTemplateForCurrentState(act, System.currentTimeMillis());
                        } else if ("AUTO".equals(finalOutcome) && (TextRules.isSkip(r.text) || badOut)) {
                            previewReply = ReplyEngine.autoFallbackForCurrentState(
                                    act, "_sim", usePreset, incoming, System.currentTimeMillis());
                        } else {
                            previewReply = r.text;
                        }
                    } catch (Exception aiEx) {
                        if (!Prefs.MODE_AUTO.equals(useMode)) throw aiEx;
                        ms = System.currentTimeMillis() - t0;
                        finalOutcome = RoutingPolicy.resolvePostAiOutcome(
                                useMode, "", false, true, in.hasBusyContext, in.busyFallback);
                        if ("BUSY_TEMPLATE".equals(finalOutcome)) {
                            previewReply = ReplyEngine.busyTemplateForCurrentState(act, System.currentTimeMillis());
                        } else {
                            finalOutcome = "AUTO";
                            previewReply = ReplyEngine.autoFallbackForCurrentState(
                                    act, "_sim", usePreset, incoming, System.currentTimeMillis());
                        }
                    }
                }

                final String outOutcome = finalOutcome;
                final String outPreview = previewReply;
                final String outReason = dec.reason;
                final long elapsed = ms;

                act.runOnUiThread(() -> {
                    simRunning = false;
                    simRunBtn.setEnabled(true);
                    simRunBtn.setText("Test Reply");
                    simRunBtn.setAlpha(1f);
                    if (act.isFinishing() || act.isDestroyed()) return;
                    renderSimSuccess(outOutcome, outReason, outPreview, elapsed);
                });
            } catch (Exception e) {
                final String err = TextRules.redactSecrets(e.getMessage() == null ? "Simulation failed" : e.getMessage());
                act.runOnUiThread(() -> {
                    simRunning = false;
                    simRunBtn.setEnabled(true);
                    simRunBtn.setText("Test Reply");
                    simRunBtn.setAlpha(1f);
                    if (act.isFinishing() || act.isDestroyed()) return;
                    simOutputBox.removeAllViews();
                    simOutputBox.addView(UiKit.text(act, "Provider/Engine error (dry run):\n" + err,
                            13, UiKit.DANGER_TEXT, true));
                });
            }
        });
    }

    private void renderSimSuccess(String outcome, String reason, String preview, long ms) {
        simOutputBox.removeAllViews();
        int tint = ("AUTO".equals(outcome) || "BUSY_TEMPLATE".equals(outcome)) ? UiKit.ACCENT
                : "ESCALATE".equals(outcome) ? UiKit.DANGER : UiKit.WARN;
        int txtCol = ("AUTO".equals(outcome) || "BUSY_TEMPLATE".equals(outcome)) ? UiKit.ACCENT_TEXT
                : "ESCALATE".equals(outcome) ? UiKit.DANGER_TEXT : UiKit.WARN_TEXT;
        int soft = ("AUTO".equals(outcome) || "BUSY_TEMPLATE".equals(outcome)) ? UiKit.ACCENT_SOFT
                : "ESCALATE".equals(outcome) ? UiKit.DANGER_SOFT : UiKit.WARN_SOFT;

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        String outcomeLabel = "AUTO".equals(outcome) ? "Auto-send"
                : "BUSY_TEMPLATE".equals(outcome) ? "Busy note"
                : "ESCALATE".equals(outcome) ? "Partner Alert"
                : "BLOCKED".equals(outcome) ? "Confidential"
                : "DRAFT".equals(outcome) ? "Draft"
                : outcome;
        top.addView(UiKit.statusChip(act, outcomeLabel, tint, txtCol, soft));
        if (ms > 0) {
            TextView t = UiKit.text(act, "  " + ms + " ms", 12, UiKit.INK_MUTED, false);
            UiKit.makeTabular(t);
            top.addView(t);
        }
        simOutputBox.addView(top);

        TextView rTv = UiKit.text(act, reason, 12.5f, UiKit.INK_SEC, false);
        rTv.setPadding(0, UiKit.dp(act, 6), 0, 0);
        simOutputBox.addView(rTv);

        if (!preview.isEmpty() && !"SKIP".equalsIgnoreCase(preview)) {
            TextView pTv = UiKit.text(act, "Preview: \"" + preview + "\"", 13.5f, UiKit.INK, true);
            pTv.setPadding(0, UiKit.dp(act, 6), 0, 0);
            simOutputBox.addView(pTv);
        }
    }

    // ------------------------------------------------------------------ 3. Auto-Saved Discrete Controls
    private void buildDiscreteControlsCard() {
        LinearLayout card = UiKit.card(act);
        card.addView(UiKit.text(act, "Automation & Monitored Apps", 16, UiKit.INK, true));
        TextView cap = UiKit.text(act, "Switches below apply immediately.", 12.5f, UiKit.INK_SEC, false);
        cap.setPadding(0, UiKit.dp(act, 2), 0, UiKit.dp(act, 6));
        card.addView(cap);

        UiKit.switchRow(card, act, "Require phone unlock", "Lock CalmPing behind biometrics or PIN",
                Prefs.getBool(act, "appLock", false), on -> Prefs.setBool(act, "appLock", on));

        UiKit.switchRow(card, act, "Check phone calendar", "Shares busy clock time only, never event titles",
                Prefs.getBool(act, "useCal", false), on -> {
                    Prefs.setBool(act, "useCal", on);
                    if (on && act.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                        act.requestAppPermission(Manifest.permission.READ_CALENDAR, MainActivity.RC_PERM_CALENDAR);
                    }
                });

        UiKit.switchRow(card, act, "Active hours window", "Only reply inside this range (wraps past midnight)",
                Prefs.scheduleOn(act), on -> {
                    Prefs.setBool(act, "scheduleOn", on);
                    act.refreshAll();
                });

        LinearLayout times = new LinearLayout(act);
        times.setOrientation(LinearLayout.HORIZONTAL);
        times.setPadding(0, UiKit.dp(act, 4), 0, UiKit.dp(act, 10));
        btnSchedStart = UiKit.outlineButton(act, "Start: " + fmtHm(Prefs.schedStart(act)),
                v -> pickTime("schedStart", btnSchedStart, "Start: ", 22 * 60), 40);
        UiKit.makeTabular(btnSchedStart);
        LinearLayout.LayoutParams t1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        t1.rightMargin = UiKit.dp(act, 8);
        times.addView(btnSchedStart, t1);

        btnSchedEnd = UiKit.outlineButton(act, "End: " + fmtHm(Prefs.schedEnd(act)),
                v -> pickTime("schedEnd", btnSchedEnd, "End: ", 8 * 60), 40);
        UiKit.makeTabular(btnSchedEnd);
        times.addView(btnSchedEnd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(times);

        fgsSwitch = UiKit.switchRow(card, act, "Persistent background notification",
                "Off by default to hide the status-bar banner — turn on only if your phone kills CalmPing after closing",
                Prefs.keepListenerActive(act), on -> {
                    if (syncingDiscrete) return;
                    Prefs.setKeepListenerUserOn(act, on);
                    Prefs.setKeepListenerActive(act, on);
                    WaListenerService.syncFgsState(act);
                    if (on && !WaListenerService.hasNotificationAccess(act)) {
                        act.toast("Saved — activates once Notification access (Setup #1) is enabled");
                    }
                });

        UiKit.switchRow(card, act, "Busy status fallback",
                "When Busy Status is on, share it in Auto-send if AI cannot reply",
                Prefs.busyFallback(act), on -> Prefs.setBusyFallback(act, on));

        card.addView(UiKit.divider(act), UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, 1, 0, 8, 0, 8));
        card.addView(UiKit.text(act, "Monitored apps", 14, UiKit.INK_SEC, true));
        for (final String[] a : Prefs.APPS) {
            UiKit.switchRow(card, act, a[1], null,
                    Prefs.appEnabled(act, a[0]), on -> Prefs.setBool(act, "app_" + a[0], on));
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(act, 14);
        root.addView(card, lp);
    }

    private void pickTime(final String key, final Button b, final String prefix, int def) {
        int cur = Prefs.getInt(act, key, def);
        new TimePickerDialog(act, (view, h, m) -> {
            Prefs.setInt(act, key, h * 60 + m);
            b.setText(prefix + fmtHm(h * 60 + m));
            act.refreshAll();
        }, cur / 60, cur % 60, true).show();
    }

    // ------------------------------------------------------------------ 3. Reply Style & Timing
    private void buildDirtyFormCard() {
        LinearLayout card = UiKit.card(act);
        card.addView(UiKit.text(act, "Reply Style & Timing", 16, UiKit.INK, true));
        TextView cap = UiKit.text(act, "Edits use the bottom Save bar.",
                12.5f, UiKit.INK_SEC, false);
        cap.setPadding(0, UiKit.dp(act, 2), 0, UiKit.dp(act, 8));
        card.addView(cap);

        fUserName = labeledField(card, "Reply as (your name)", "e.g. Alex", TEXT, 1);
        fHold = numericRow(card, "Pause after your reply (sec)", "Hold replies right after you open a chat (0–3600)", Prefs.DEFAULT_HOLD_SEC);
        fBurstWait = numericRow(card, "Message grouping wait (sec)", "Combine multi-bubble bursts before replying (2–6s)", Prefs.DEFAULT_BURST_WAIT_SEC);
        fReplyDelay = numericRow(card, "Auto-send delay (sec)", "Pause before sending auto-reply (0–8s)", Prefs.DEFAULT_REPLY_DELAY_SEC);
        fPerContact = numericRow(card, "Max replies per contact / hr", "Per-contact hourly cap (default 20)", 20);
        fTotal = numericRow(card, "Max total replies / hr", "Global hourly cap across chats (default 60)", 60);
        fUrgency = labeledField(card, "Partner urgency keywords", "Extra comma-separated escalation triggers (e.g. clinic, flight)", TEXT, 1);
        fFacts = labeledField(card, "Facts the bot may share", "Work hours, city, usual commute/schedule", TEXT, 3);
        fStyle = labeledField(card, "Global style override", "Optional tone notes (Partner & Work safety bounds always stay on)", TEXT, 4);

        attachDirtyWatchers(fUserName, fHold, fBurstWait, fReplyDelay, fPerContact, fTotal, fUrgency, fFacts, fStyle);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(act, 14);
        root.addView(card, lp);
    }

    private EditText labeledField(LinearLayout card, String labelText, String hint, int type, int lines) {
        TextView l = UiKit.text(act, labelText, 13, UiKit.INK_SEC, true);
        l.setPadding(0, UiKit.dp(act, 10), 0, UiKit.dp(act, 4));
        card.addView(l);
        EditText e = UiKit.field(act, hint, "", type, lines);
        card.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private EditText numericRow(LinearLayout card, String labelText, String subtitle, int hintVal) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, UiKit.dp(act, 6), 0, UiKit.dp(act, 6));

        LinearLayout left = new LinearLayout(act);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(UiKit.text(act, labelText, 14, UiKit.INK, false));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = UiKit.text(act, subtitle, 12, UiKit.INK_MUTED, false);
            sub.setPadding(0, UiKit.dp(act, 2), 0, 0);
            left.addView(sub);
        }
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        llp.rightMargin = UiKit.dp(act, 12);
        row.addView(left, llp);

        EditText e = UiKit.field(act, String.valueOf(hintVal), "", NUM, 1);
        e.setSingleLine(true);
        e.setGravity(Gravity.CENTER);
        e.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 10), UiKit.dp(act, 10), UiKit.dp(act, 10));
        e.setMinimumWidth(UiKit.dp(act, 88));
        e.setMaxWidth(UiKit.dp(act, 148));
        UiKit.makeTabular(e);
        row.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
        return e;
    }

    private void attachDirtyWatchers(EditText... fields) {
        TextWatcher tw = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (hydratingForm) return;
                recomputeDirty();
            }
        };
        for (EditText e : fields) e.addTextChangedListener(tw);
    }

    void hydrateFormFromPrefs() {
        hydratingForm = true;
        baseUserName = Prefs.userName(act);
        baseHold = String.valueOf(Prefs.holdSeconds(act));
        baseBurstWait = String.valueOf(Prefs.burstWaitSec(act));
        baseReplyDelay = String.valueOf(Prefs.replyDelaySec(act));
        basePerContact = String.valueOf(Prefs.maxPerContact(act));
        baseTotal = String.valueOf(Prefs.maxTotal(act));
        baseUrgency = Prefs.urgencyKeywords(act);
        baseFacts = Prefs.getStr(act, "facts", "");
        baseStyle = Prefs.getStr(act, "style", "");

        fUserName.setText(baseUserName); fUserName.setError(null);
        fHold.setText(baseHold); fHold.setError(null);
        fBurstWait.setText(baseBurstWait); fBurstWait.setError(null);
        fReplyDelay.setText(baseReplyDelay); fReplyDelay.setError(null);
        fPerContact.setText(basePerContact); fPerContact.setError(null);
        fTotal.setText(baseTotal); fTotal.setError(null);
        fUrgency.setText(baseUrgency);
        fFacts.setText(baseFacts);
        fStyle.setText(baseStyle);
        hydratingForm = false;
        setDirtyState(false);
    }

    private void recomputeDirty() {
        boolean changed = !str(fUserName).equals(baseUserName)
                || !str(fHold).equals(baseHold)
                || !str(fBurstWait).equals(baseBurstWait)
                || !str(fReplyDelay).equals(baseReplyDelay)
                || !str(fPerContact).equals(basePerContact)
                || !str(fTotal).equals(baseTotal)
                || !str(fUrgency).equals(baseUrgency)
                || !str(fFacts).equals(baseFacts)
                || !str(fStyle).equals(baseStyle);
        setDirtyState(changed);
    }

    private void setDirtyState(boolean next) {
        dirty = next;
        UiKit.animateStickyBar(stickyBar, next);
        act.updateNavIndicators();
    }

    void discardEdits() {
        UiKit.hideKeyboard(act);
        hydrateFormFromPrefs();
        act.toast("Edits discarded");
    }

    boolean saveForm(boolean showToast) {
        UiKit.hideKeyboard(act);
        Integer hold = parseBounded(fHold, 0, 3600, "0–3600 sec");
        Integer burst = parseBounded(fBurstWait, 2, 6, "2–6 sec");
        Integer delay = parseBounded(fReplyDelay, 0, 8, "0–8 sec");
        Integer perCt = parseBounded(fPerContact, 1, 99_999_999, "1+");
        Integer tot = parseBounded(fTotal, 1, 99_999_999, "1+");

        if (hold == null || burst == null || delay == null || perCt == null || tot == null) {
            EditText firstBad = hold == null ? fHold : burst == null ? fBurstWait
                    : delay == null ? fReplyDelay : perCt == null ? fPerContact : fTotal;
            firstBad.requestFocus();
            act.toast("WABOT_INVALID_SETTING: Fix highlighted numbers before saving");
            return false;
        }

        String un = TextRules.sanitizePromptText(str(fUserName));
        String urg = TextRules.sanitizePromptText(str(fUrgency));
        String fct = TextRules.sanitizePromptText(str(fFacts));
        String sty = TextRules.sanitizePromptText(str(fStyle));

        Prefs.setStr(act, "userName", un);
        Prefs.setInt(act, "holdSeconds", hold);
        Prefs.setInt(act, "burstWaitSec", burst);
        Prefs.setInt(act, "replyDelaySec", delay);
        Prefs.setInt(act, "maxPerContact", perCt);
        Prefs.setInt(act, "maxTotal", tot);
        Prefs.setStr(act, "urgencyKeywords", urg);
        Prefs.setStr(act, "facts", fct);
        Prefs.setStr(act, "style", sty);

        hydrateFormFromPrefs();
        if (showToast) act.toast("Voice & routing settings saved");
        return true;
    }

    private static Integer parseBounded(EditText e, int min, int max, String errMsg) {
        String s = e.getText().toString().trim();
        try {
            int v = Integer.parseInt(s);
            if (v < min || v > max) {
                e.setError("Must be " + errMsg);
                return null;
            }
            e.setError(null);
            return v;
        } catch (NumberFormatException ex) {
            e.setError("Enter a number (" + errMsg + ")");
            return null;
        }
    }

    private static String str(EditText e) { return e == null ? "" : e.getText().toString().trim(); }

    private static String fmtHm(int m) {
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private static final class KeyState {
        final boolean present;
        final boolean readError;
        final String error;
        KeyState(boolean present, boolean readError, String error) {
            this.present = present;
            this.readError = readError;
            this.error = error;
        }
    }
}
