package com.sobhit.wabot;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.ContactsContract;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/**
 * Navigation host managing the 4 persistent workspace tabs:
 *   0 = Home
 *   1 = People
 *   2 = Voice & AI
 *   3 = Activity & Data
 */
public class MainActivity extends Activity {
    static final String EXTRA_TAB = "com.sobhit.wabot.TAB";
    static final int RC_PERM_NOTIF = 1, RC_PERM_CALENDAR = 2, RC_PERM_CONTACTS = 3;

    private static final int RC_PICK_CONTACT = 10, RC_IMPORT_CHAT = 11, RC_EXPORT = 12,
            RC_IMPORT_BACKUP = 13, RC_UNLOCK = 14, RC_IMPORT_MODEL = 16;

    private static final String[] TAB_LABELS = {"Home", "People", "Voice & AI", "Activity"};
    private static final String[] TAB_ICONS = {"ic_tab_home", "ic_tab_people", "ic_tab_voice", "ic_activity"};

    static long unlockedUntil;
    static boolean unlocked(Context c) {
        return !Prefs.getBool(c, "appLock", false) || System.currentTimeMillis() < unlockedUntil;
    }

    private LinearLayout shell, bottomNavBar;
    private FrameLayout tabHost, navHost;
    private HomeTab homeTab;
    private PeopleTab peopleTab;
    private VoiceAiTab voiceAiTab;
    private ActivityDataTab activityDataTab;
    private View[] tabViews;
    private int activeTab = 0;

    private SharedPreferences.OnSharedPreferenceChangeListener prefListener;
    private final List<AlertDialog> openDialogs = new ArrayList<>();
    private ViewTreeObserver.OnGlobalLayoutListener imeLayoutListener;
    private boolean imeVisible;
    private float downRawX, downRawY;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.ensureFgsDefaultMigrated(this);
        shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(UiKit.BG);
        UiKit.installFocusSink(shell);

        // Top bar: Guide action only
        Button guideBtn = UiKit.outlineButton(this, "Guide", v -> openGuide(""), 36);
        guideBtn.setCompoundDrawablesWithIntrinsicBounds(UiKit.icon(this, "ic_guide"), 0, 0, 0);
        guideBtn.setCompoundDrawablePadding(UiKit.dp(this, 6));
        guideBtn.setPadding(UiKit.dp(this, 10), 0, UiKit.dp(this, 10), 0);
        shell.addView(UiKit.topBar(this, LocalLlm.isSupported() ? "CalmPing Offline" : "CalmPing", guideBtn, false));

        tabHost = new FrameLayout(this);
        tabHost.setBackgroundColor(UiKit.BG);

        homeTab = new HomeTab(this);
        peopleTab = new PeopleTab(this);
        voiceAiTab = new VoiceAiTab(this);
        activityDataTab = new ActivityDataTab(this);

        tabViews = new View[]{
                homeTab.view(), peopleTab.view(), voiceAiTab.view(), activityDataTab.view()
        };
        for (View v : tabViews) {
            tabHost.addView(v, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        shell.addView(tabHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        navHost = new FrameLayout(this);
        shell.addView(navHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(shell);

        imeLayoutListener = this::syncImeNavVisibility;
        shell.getViewTreeObserver().addOnGlobalLayoutListener(imeLayoutListener);
        shell.setOnApplyWindowInsetsListener((v, insets) -> {
            v.post(this::syncImeNavVisibility);
            return v.onApplyWindowInsets(insets);
        });

        int initTab = getIntent() != null ? getIntent().getIntExtra(EXTRA_TAB, 0) : 0;
        performTabSwitch(clampTab(initTab));

        // Strong field reference prevents SharedPreferences WeakHashMap GC
        prefListener = (sp, key) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if ("draftRev".equals(key) || "fgsErr".equals(key) || "paused".equals(key)
                    || "snooze".equals(key) || "busyUntil".equals(key) || "busyReason".equals(key)
                    || "hb".equals(key)) {
                homeTab.refresh();
                if (activeTab == 3) activityDataTab.refreshActivityOnly();
            } else if ("keepListenerActive".equals(key) || "listenerUp".equals(key)) {
                voiceAiTab.syncDiscreteSwitches();
                homeTab.refresh();
            }
        });
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(prefListener);
        WaListenerService.setHealthListener(() -> runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) homeTab.refresh();
        }));
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (shell != null) shell.post(() -> UiKit.hideKeyboard(this));
        int tab = intent != null ? intent.getIntExtra(EXTRA_TAB, -1) : -1;
        if (tab >= 0 && tab <= 3) {
            switchTab(tab, true);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (Prefs.getBool(this, "appLock", false) && System.currentTimeMillis() >= unlockedUntil) {
            KeyguardManager km = getSystemService(KeyguardManager.class);
            Intent i = km == null ? null : km.createConfirmDeviceCredentialIntent("CalmPing", "Unlock to manage CalmPing");
            if (i != null) {
                shell.setVisibility(View.INVISIBLE);
                startActivityForResult(i, RC_UNLOCK);
                return;
            }
        }
        shell.setVisibility(View.VISIBLE);
        Prefs.ensureFgsDefaultMigrated(this);
        if (WaListenerService.hasNotificationAccess(this)) {
            if (!WaListenerService.alive) WaListenerService.requestRebindSafe(this);
            WaListenerService.syncFgsState(this);
        }
        shell.post(() -> {
            UiKit.hideKeyboard(this);
            if (shell != null) shell.requestFocus();
            syncImeNavVisibility();
        });
        homeTab.refresh();
        peopleTab.refresh();
        voiceAiTab.onResume();
        activityDataTab.onResume();
        updateNavIndicators();
    }

    @Override protected void onPause() {
        UiKit.hideKeyboard(this);
        super.onPause();
        voiceAiTab.onPause();
    }

    @Override protected void onDestroy() {
        WaListenerService.setHealthListener(null);
        if (shell != null && imeLayoutListener != null) {
            shell.getViewTreeObserver().removeOnGlobalLayoutListener(imeLayoutListener);
            imeLayoutListener = null;
        }
        if (prefListener != null) {
            Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(prefListener);
            prefListener = null;
        }
        for (AlertDialog d : new ArrayList<>(openDialogs)) {
            try { if (d != null && d.isShowing()) d.dismiss(); } catch (Exception ignored) { }
        }
        openDialogs.clear();
        homeTab.shutdown();
        peopleTab.shutdown();
        voiceAiTab.shutdown();
        activityDataTab.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (activeTab == 2 && voiceAiTab.isDirty()) {
            promptLeaveTab3(0, true);
            return;
        }
        if (activeTab == 3 && activityDataTab.isDirty()) {
            promptLeaveTab4(0, true);
            return;
        }
        if (activeTab != 0) {
            switchTab(0, true);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ Tab & Dirty Guard Navigation
    void switchTab(int rawIdx, boolean bypassDirtyGuard) {
        int idx = clampTab(rawIdx);
        if (idx == activeTab) {
            if (idx == 0) homeTab.refresh();
            else if (idx == 1) peopleTab.refresh();
            else if (idx == 3) activityDataTab.refresh();
            return;
        }
        if (!bypassDirtyGuard) {
            if (activeTab == 2 && voiceAiTab.isDirty()) {
                promptLeaveTab3(idx, false);
                return;
            }
            if (activeTab == 3 && activityDataTab.isDirty()) {
                promptLeaveTab4(idx, false);
                return;
            }
        }
        performTabSwitch(idx);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && shell != null) {
            shell.post(() -> {
                View cur = getCurrentFocus();
                if (!(cur instanceof EditText)) {
                    UiKit.hideKeyboard(this);
                }
                syncImeNavVisibility();
            });
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downRawX = ev.getRawX();
            downRawY = ev.getRawY();
        }
        boolean res = super.dispatchTouchEvent(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
            View cur = getCurrentFocus();
            if (imeVisible || cur instanceof EditText) {
                int slop = ViewConfiguration.get(this).getScaledTouchSlop();
                if (Math.abs(ev.getRawX() - downRawX) <= slop * 2f
                        && Math.abs(ev.getRawY() - downRawY) <= slop * 2f
                        && !isTouchInsideVisibleEditText(getWindow().getDecorView(), ev.getRawX(), ev.getRawY())) {
                    UiKit.hideKeyboard(this);
                    if (shell != null) shell.requestFocus();
                    syncImeNavVisibility();
                }
            }
        }
        return res;
    }

    private void syncImeNavVisibility() {
        if (shell == null || navHost == null) return;
        boolean nextIme = false;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsets wi = shell.getRootWindowInsets();
            if (wi != null) nextIme = wi.isVisible(WindowInsets.Type.ime());
        }
        if (!nextIme) {
            Rect r = new Rect();
            shell.getWindowVisibleDisplayFrame(r);
            int totalH = shell.getRootView().getHeight();
            if (totalH > 0) nextIme = (totalH - r.bottom) > totalH * 0.15;
        }
        if (nextIme != imeVisible) {
            imeVisible = nextIme;
            navHost.setVisibility(nextIme ? View.GONE : View.VISIBLE);
        }
    }

    private static boolean isTouchInsideVisibleEditText(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (v instanceof EditText) {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            return rawX >= loc[0] && rawX <= loc[0] + v.getWidth()
                    && rawY >= loc[1] && rawY <= loc[1] + v.getHeight();
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (isTouchInsideVisibleEditText(vg.getChildAt(i), rawX, rawY)) return true;
            }
        }
        return false;
    }

    private void performTabSwitch(int idx) {
        UiKit.hideKeyboard(this);
        int prevTab = activeTab;
        int nextTab = clampTab(idx);
        boolean changed = nextTab != prevTab;
        int dir = nextTab > prevTab ? 1 : -1;
        activeTab = nextTab;
        for (int i = 0; i < tabViews.length; i++) {
            if (i != activeTab) {
                tabViews[i].clearFocus();
                tabViews[i].animate().cancel();
                tabViews[i].setVisibility(View.GONE);
            } else {
                View cur = tabViews[i];
                cur.animate().cancel();
                cur.setVisibility(View.VISIBLE);
                if (changed && !UiKit.reducedMotion(this)) {
                    cur.setAlpha(0.88f);
                    cur.setTranslationX(dir * UiKit.dp(this, 8));
                    cur.setTranslationY(0f);
                    cur.animate().alpha(1f).translationX(0f)
                            .setDuration(UiKit.DUR_FAST).setInterpolator(UiKit.EASE_OUT).start();
                } else {
                    cur.setAlpha(1f);
                    cur.setTranslationX(0f);
                    cur.setTranslationY(0f);
                }
            }
        }
        if (shell != null) {
            shell.requestFocus();
            shell.post(() -> {
                UiKit.hideKeyboard(this);
                syncImeNavVisibility();
            });
        }
        if (activeTab == 0) homeTab.refresh();
        else if (activeTab == 1) peopleTab.refresh();
        else if (activeTab == 2) voiceAiTab.refreshSimulatorContacts();
        else if (activeTab == 3) activityDataTab.refresh();
        updateNavIndicators();
    }

    private void promptLeaveTab3(final int targetTab, final boolean finishAfter) {
        trackAndShow(new AlertDialog.Builder(this)
                .setTitle("Unsaved changes")
                .setMessage("Save your Voice & Routing edits before leaving?")
                .setPositiveButton("Save & continue", (d, w) -> {
                    if (voiceAiTab.saveForm(true)) {
                        if (finishAfter) finish();
                        else performTabSwitch(targetTab);
                    }
                })
                .setNeutralButton("Discard", (d, w) -> {
                    voiceAiTab.discardEdits();
                    if (finishAfter) finish();
                    else performTabSwitch(targetTab);
                })
                .setNegativeButton("Cancel", null)
                .create());
    }

    private void promptLeaveTab4(final int targetTab, final boolean finishAfter) {
        trackAndShow(new AlertDialog.Builder(this)
                .setTitle("Unsaved Safety blocklist")
                .setMessage("Save your custom blocklist keywords before leaving?")
                .setPositiveButton("Save & continue", (d, w) -> {
                    if (activityDataTab.saveBlocklist(true)) {
                        if (finishAfter) finish();
                        else performTabSwitch(targetTab);
                    }
                })
                .setNeutralButton("Discard", (d, w) -> {
                    activityDataTab.discardEdits();
                    if (finishAfter) finish();
                    else performTabSwitch(targetTab);
                })
                .setNegativeButton("Cancel", null)
                .create());
    }

    void refreshAll() {
        homeTab.refresh();
        peopleTab.refresh();
        voiceAiTab.refreshSimulatorContacts();
        activityDataTab.refresh();
        updateNavIndicators();
    }

    void updateNavIndicators() {
        if (navHost == null || homeTab == null || voiceAiTab == null || activityDataTab == null) return;
        boolean[] dirtyTabs = {false, false, voiceAiTab.isDirty(), activityDataTab.isDirty()};
        if (bottomNavBar == null) {
            bottomNavBar = UiKit.bottomNav(this, TAB_LABELS, TAB_ICONS, activeTab,
                    homeTab.pendingCount(), dirtyTabs, idx -> switchTab(idx, false));
            navHost.addView(bottomNavBar,
                    new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            UiKit.updateBottomNav(bottomNavBar, TAB_LABELS, activeTab, homeTab.pendingCount(), dirtyTabs);
        }
    }

    private static int clampTab(int idx) {
        return Math.max(0, Math.min(3, idx));
    }

    // ------------------------------------------------------------------ Shared Activity Helpers & Pickers
    void toast(final String m) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) Toast.makeText(this, m, Toast.LENGTH_LONG).show();
        });
    }

    void trackAndShow(final AlertDialog dlg) {
        if (dlg == null || isFinishing() || isDestroyed()) return;
        openDialogs.add(dlg);
        dlg.setOnCancelListener(d -> {
            View cur = dlg.getCurrentFocus();
            if (cur != null) UiKit.hideKeyboardFromView(cur);
            UiKit.hideKeyboard(this);
        });
        dlg.setOnDismissListener(d -> {
            openDialogs.remove(dlg);
            if (shell != null) {
                shell.post(() -> {
                    UiKit.hideKeyboard(this);
                    shell.requestFocus();
                    syncImeNavVisibility();
                });
                shell.postDelayed(() -> {
                    UiKit.hideKeyboard(this);
                    syncImeNavVisibility();
                }, 100);
            }
        });
        dlg.show();
    }

    void openGuide(String anchor) {
        Intent i = new Intent(this, GuideActivity.class);
        if (anchor != null && !anchor.isEmpty()) i.putExtra(GuideActivity.EXTRA_ANCHOR, anchor);
        startActivity(i);
    }

    void requestAppPermission(String permission, int reqCode) {
        requestPermissions(new String[]{permission}, reqCode);
    }

    void launchContactsPicker() {
        try {
            startActivityForResult(
                    new Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI),
                    RC_PICK_CONTACT);
        } catch (ActivityNotFoundException e) {
            toast("WABOT_INTENT_UNAVAILABLE: No contacts picker app available");
        }
    }

    void launchModelPicker() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), RC_IMPORT_MODEL);
        } catch (ActivityNotFoundException e) {
            toast("WABOT_INTENT_UNAVAILABLE: No file picker app available");
        }
    }

    void launchChatImport() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), RC_IMPORT_CHAT);
        } catch (ActivityNotFoundException e) {
            toast("WABOT_INTENT_UNAVAILABLE: No file picker app available");
        }
    }

    void launchBackupExport() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE, "calmping-backup.wabk"), RC_EXPORT);
        } catch (ActivityNotFoundException e) {
            toast("WABOT_INTENT_UNAVAILABLE: No file saver app available");
        }
    }

    void launchBackupRestore() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), RC_IMPORT_BACKUP);
        } catch (ActivityNotFoundException e) {
            toast("WABOT_INTENT_UNAVAILABLE: No file picker app available");
        }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        boolean granted = grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED;
        if (req == RC_PERM_CONTACTS) {
            peopleTab.onContactsPermissionResult(granted);
        } else if (req == RC_PERM_NOTIF && granted) {
            WaListenerService.syncFgsState(this);
        }
        homeTab.refresh();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == RC_UNLOCK) {
            if (res == RESULT_OK) {
                unlockedUntil = System.currentTimeMillis() + 120_000L;
                shell.setVisibility(View.VISIBLE);
            } else {
                finish();
            }
            return;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        if (req == RC_PICK_CONTACT) peopleTab.onPickedContact(u);
        else if (req == RC_IMPORT_MODEL) voiceAiTab.handleModelImportUri(u);
        else if (req == RC_IMPORT_CHAT) activityDataTab.onChatImportUri(u);
        else if (req == RC_EXPORT) activityDataTab.onBackupExportUri(u);
        else if (req == RC_IMPORT_BACKUP) activityDataTab.onBackupRestoreUri(u);
    }
}
