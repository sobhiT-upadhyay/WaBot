package com.sobhit.wabot;

import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tab 2: People & Presets.
 * Searchable expandable contact drawer cards with plain Mode labels, Relationship Presets,
 * merged Auto-send + RAM confirmation, PARTNER-gated Conflict Escalation Guard, and Contact Picker.
 */
final class PeopleTab {
    private static final String[] PRESET_IDS = {
            Prefs.PRESET_PARTNER, Prefs.PRESET_FAMILY, Prefs.PRESET_FRIEND, Prefs.PRESET_WORK, Prefs.PRESET_CUSTOM
    };
    private static final String[] PRESET_LABELS = {
            "Partner / Spouse", "Family / Elder", "Close Friend", "Work / Formal", "Custom"
    };
    private static final String[] MODE_IDS = {
            Prefs.MODE_DRAFT, Prefs.MODE_AUTO, Prefs.MODE_ALERT_ONLY, Prefs.MODE_BUSY_TEMPLATE
    };
    private static final String[] MODE_LABELS = {
            "Draft", "Auto-send", "Alert-only", "Busy note"
    };

    private final MainActivity act;
    private final ScrollView scrollView;
    private final LinearLayout root;
    private final ExecutorService lookupPool = Executors.newSingleThreadExecutor();
    private final Set<String> expandedIds = new HashSet<>();

    private EditText newContactField;
    private Button addBtn;
    private TextView countChip;
    private ViewGroup addPresetRow;
    private LinearLayout searchWrap;
    private LinearLayout listBox;
    private String selectedAddPreset = Prefs.PRESET_CUSTOM;
    private String searchQuery = "";
    private String pendingPhoneVerify;
    private String pendingPresetVerify = Prefs.PRESET_CUSTOM;

    PeopleTab(MainActivity act) {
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
        buildShell();
        renderContacts();
    }

    View view() { return UiKit.maxWidthContainer(act, scrollView); }

    void shutdown() { lookupPool.shutdownNow(); }

    void refresh() { renderContacts(); }

    void onPickedContact(final Uri contactUri) {
        if (contactUri == null) return;
        lookupPool.execute(() -> {
            String name = "";
            String number = "";
            try (Cursor c = act.getContentResolver().query(contactUri,
                    new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER},
                    null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String dn = c.getString(0);
                    String num = c.getString(1);
                    if (dn != null) name = dn.trim();
                    if (num != null) number = num.trim();
                }
            } catch (Exception ignored) { }
            final String fName = !name.isEmpty() ? name : number;
            final String fNum = number;
            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.isDestroyed()) return;
                if (fName.isEmpty()) {
                    act.toast("Could not read selected contact");
                    return;
                }
                commitContact(fName, fNum, selectedAddPreset);
            });
        });
    }

    void onContactsPermissionResult(boolean granted) {
        String p = pendingPhoneVerify;
        String preset = pendingPresetVerify;
        pendingPhoneVerify = null;
        if (p == null) return;
        if (granted) {
            addContactChecked(p, preset);
        } else {
            confirmAdd(p, p, preset, "Contacts access needed",
                    "Grant Contacts access in Settings to look up phone names locally, or add anyway for SMS / WhatsApp.");
        }
    }

    private void buildShell() {
        LinearLayout addCard = UiKit.card(act);

        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(0, 0, 0, UiKit.dp(act, 4));
        hdr.addView(UiKit.text(act, "Contacts", 16, UiKit.INK, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        countChip = UiKit.badgeChip(act, "0 active", UiKit.INK_SEC, UiKit.RAISED);
        hdr.addView(countChip);
        addCard.addView(hdr);

        TextView cap = UiKit.text(act,
                "Add contacts by name, @handle, or phone. New contacts start in Draft mode.",
                12.5f, UiKit.INK_SEC, false);
        cap.setPadding(0, 0, 0, UiKit.dp(act, 10));
        addCard.addView(cap);

        LinearLayout addRow = new LinearLayout(act);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        newContactField = UiKit.field(act, "Name, @handle, or phone", "", InputType.TYPE_CLASS_TEXT, 1);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        flp.rightMargin = UiKit.dp(act, 6);
        addRow.addView(newContactField, flp);

        Button pickBtn = UiKit.outlineButton(act, "Pick", v -> act.launchContactsPicker(), 44);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.rightMargin = UiKit.dp(act, 6);
        addRow.addView(pickBtn, plp);

        addBtn = UiKit.primaryButton(act, "Add", v -> onAddTapped());
        addRow.addView(addBtn);
        addCard.addView(addRow);

        TextView presetLbl = UiKit.text(act, "Relationship preset for new contact", 12, UiKit.INK_MUTED, true);
        presetLbl.setPadding(0, UiKit.dp(act, 10), 0, UiKit.dp(act, 6));
        addCard.addView(presetLbl);

        addPresetRow = UiKit.flowRow(act, 6, 6);
        rebuildAddPresetPills();
        addCard.addView(addPresetRow);

        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aclp.bottomMargin = UiKit.dp(act, 12);
        root.addView(addCard, aclp);

        searchWrap = UiKit.searchField(act, "Search contacts...", q -> {
            searchQuery = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
            renderContacts();
        });
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.bottomMargin = UiKit.dp(act, 12);
        root.addView(searchWrap, swlp);

        listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox);
    }

    private void rebuildAddPresetPills() {
        addPresetRow.removeAllViews();
        for (int i = 0; i < PRESET_IDS.length; i++) {
            final String pid = PRESET_IDS[i];
            boolean sel = pid.equals(selectedAddPreset);
            addPresetRow.addView(UiKit.pillButton(act, PRESET_LABELS[i], sel,
                    UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                        selectedAddPreset = pid;
                        rebuildAddPresetPills();
                    }));
        }
    }

    private void onAddTapped() {
        UiKit.hideKeyboardFromView(newContactField);
        UiKit.hideKeyboard(act);
        String raw = newContactField.getText().toString().trim();
        if (raw.isEmpty()) return;
        if (alreadyAdded(raw)) {
            act.toast("Already added");
            return;
        }
        if (!Prefs.looksLikePhone(raw)) {
            commitContact(raw, "", selectedAddPreset);
            return;
        }
        if (act.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingPhoneVerify = raw;
            pendingPresetVerify = selectedAddPreset;
            act.requestAppPermission(Manifest.permission.READ_CONTACTS, MainActivity.RC_PERM_CONTACTS);
            return;
        }
        addContactChecked(raw, selectedAddPreset);
    }

    private void addContactChecked(final String number, final String preset) {
        addBtn.setEnabled(false);
        lookupPool.execute(() -> {
            boolean inContacts = false, onWhatsApp = false;
            String displayName = "";
            if (act.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                Uri lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
                try (Cursor c = act.getContentResolver().query(lookupUri,
                        new String[]{ContactsContract.PhoneLookup.CONTACT_ID, ContactsContract.PhoneLookup.DISPLAY_NAME},
                        null, null, null)) {
                    while (c != null && c.moveToNext()) {
                        inContacts = true;
                        String id = c.getString(0);
                        String dn = c.getString(1);
                        if (displayName.isEmpty() && dn != null) displayName = dn.trim();
                        if (id != null && hasWhatsAppRawContact(id)) {
                            onWhatsApp = true;
                            if (dn != null && !dn.trim().isEmpty()) displayName = dn.trim();
                            break;
                        }
                    }
                } catch (Exception ignored) { }
            }
            final boolean found = inContacts, waSynced = onWhatsApp;
            final String resolved = !displayName.isEmpty() ? displayName : number;
            act.runOnUiThread(() -> {
                addBtn.setEnabled(true);
                if (act.isFinishing() || act.isDestroyed()) return;
                if (found && waSynced) {
                    if (alreadyAdded(resolved) || alreadyAdded(number)) {
                        attachPhoneIfMissing(resolved, number);
                        newContactField.setText("");
                        act.toast("Saved in contacts as " + resolved + " (already added)");
                    } else {
                        commitContact(resolved, number, preset);
                        act.toast("Added " + resolved);
                    }
                } else if (found) {
                    confirmAdd(resolved, number, preset, "Not synced as WhatsApp contact",
                            "Saved in phone contacts as " + resolved
                                    + ", without a detected WhatsApp raw sync. Works normally for SMS, Telegram, or Instagram. Add anyway?");
                } else {
                    confirmAdd(number, number, preset, "Number not in phone contacts",
                            number + " is not saved in your phone contacts. Add anyway? Works for SMS, WhatsApp, or any enabled app.");
                }
            });
        });
    }

    private boolean hasWhatsAppRawContact(String contactId) {
        try (Cursor rc = act.getContentResolver().query(ContactsContract.RawContacts.CONTENT_URI,
                new String[]{ContactsContract.RawContacts._ID},
                ContactsContract.RawContacts.CONTACT_ID + "=? AND ("
                        + ContactsContract.RawContacts.DELETED + "=0 OR "
                        + ContactsContract.RawContacts.DELETED + " IS NULL) AND ("
                        + ContactsContract.RawContacts.ACCOUNT_TYPE + "=? OR "
                        + ContactsContract.RawContacts.ACCOUNT_TYPE + "=?)",
                new String[]{contactId, "com.whatsapp", "com.whatsapp.w4b"}, null)) {
            return rc != null && rc.moveToFirst();
        } catch (Exception e) {
            return false;
        }
    }

    private void confirmAdd(final String entry, final String phone, final String preset, String title, String msg) {
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("Add", (d, w) -> commitContact(entry, phone, preset))
                .setNegativeButton("Cancel", null)
                .create());
    }

    private boolean alreadyAdded(String nameOrNum) {
        for (Prefs.Contact k : Prefs.contacts(act)) {
            if (Prefs.matchesContact(k, nameOrNum)) return true;
        }
        return false;
    }

    private void attachPhoneIfMissing(String resolved, String number) {
        if (number == null || number.isEmpty()) return;
        List<Prefs.Contact> cs = Prefs.contacts(act);
        for (Prefs.Contact k : cs) {
            if ((Prefs.matches(k.name, resolved) || Prefs.matches(k.name, number)) && k.phone.isEmpty()) {
                k.phone = number;
                Prefs.save(act, cs);
                renderContacts();
                return;
            }
        }
    }

    private void commitContact(String entry, String phone, String preset) {
        UiKit.hideKeyboardFromView(newContactField);
        UiKit.hideKeyboard(act);
        if (alreadyAdded(entry) || (phone != null && !phone.isEmpty() && alreadyAdded(phone))) {
            attachPhoneIfMissing(entry, phone);
            newContactField.setText("");
            act.toast("Already added as " + entry);
            return;
        }
        List<Prefs.Contact> cs = Prefs.contacts(act);
        Prefs.Contact created = Prefs.Contact.create(entry, phone, preset);
        cs.add(created);
        expandedIds.add(created.id);
        Prefs.save(act, cs);
        newContactField.setText("");
        renderContacts();
        act.refreshAll();
    }

    private void renderContacts() {
        listBox.removeAllViews();
        final List<Prefs.Contact> cs = Prefs.contacts(act);
        if (searchWrap != null) {
            searchWrap.setVisibility((cs.size() >= 3 || !searchQuery.isEmpty()) ? View.VISIBLE : View.GONE);
        }
        int active = 0;
        for (Prefs.Contact k : cs) if (k.enabled) active++;
        countChip.setText(active + " active");

        List<Prefs.Contact> filtered = new ArrayList<>();
        for (Prefs.Contact k : cs) {
            if (searchQuery.isEmpty() || matchesSearch(k, searchQuery)) filtered.add(k);
        }

        if (cs.isEmpty()) {
            LinearLayout empty = UiKit.card(act);
            empty.addView(UiKit.text(act, "No contacts added yet", 14.5f, UiKit.INK, true));
            TextView sub = UiKit.text(act,
                    "Add someone above (or tap Pick) to get started. Groups are always ignored.",
                    13, UiKit.INK_SEC, false);
            sub.setPadding(0, UiKit.dp(act, 4), 0, 0);
            empty.addView(sub);
            listBox.addView(empty);
            return;
        }
        if (filtered.isEmpty()) {
            LinearLayout empty = UiKit.card(act);
            empty.addView(UiKit.text(act, "No contacts matching \"" + searchQuery + "\"", 13.5f, UiKit.INK_MUTED, false));
            listBox.addView(empty);
            return;
        }

        long now = System.currentTimeMillis();
        for (int i = 0; i < filtered.size(); i++) {
            final Prefs.Contact k = filtered.get(i);
            View card = buildContactCard(cs, k, now);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < filtered.size() - 1) lp.bottomMargin = UiKit.dp(act, 10);
            listBox.addView(card, lp);
        }
    }

    private static boolean matchesSearch(Prefs.Contact k, String q) {
        return k.name.toLowerCase(Locale.ROOT).contains(q)
                || k.phone.toLowerCase(Locale.ROOT).contains(q)
                || k.preset.toLowerCase(Locale.ROOT).contains(q)
                || k.note.toLowerCase(Locale.ROOT).contains(q);
    }

    private View buildContactCard(final List<Prefs.Contact> allContacts, final Prefs.Contact k, long now) {
        final boolean expanded = expandedIds.contains(k.id);
        LinearLayout card = UiKit.card(act);

        // ---- Compact Summary Header Row
        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackground(UiKit.rippleRound(0x00000000, 0, 0, UiKit.dp(act, 8), 0x101F1B16));

        LinearLayout info = new LinearLayout(act);
        info.setOrientation(LinearLayout.VERTICAL);

        String title = (!k.phone.isEmpty() && !Prefs.matches(k.name, k.phone))
                ? k.name + " · " + k.phone : k.name;
        TextView nameTv = UiKit.text(act, title, 15.5f, k.enabled ? UiKit.INK : UiKit.INK_MUTED, true);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(nameTv);

        ViewGroup badges = UiKit.flowRow(act, 6, 4);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = UiKit.dp(act, 4);
        badges.addView(presetChip(k.preset));
        badges.addView(modeChip(k));
        info.addView(badges, blp);

        long escUntil = Prefs.contactEscalatedUntil(act, k.id);
        if (escUntil > now) {
            String untilStr = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(escUntil));
            TextView escSub = UiKit.text(act, "AI paused until " + untilStr + " (escalation active)",
                    12, UiKit.DANGER_TEXT, true);
            escSub.setPadding(0, UiKit.dp(act, 4), 0, 0);
            info.addView(escSub);
        } else {
            Prefs.Outcome out = Prefs.lastOutcome(act, k.id);
            if (out != null && !out.label.isEmpty()) {
                TextView outSub = UiKit.text(act, out.label + " · " + UiKit.relativeTime(out.t, now),
                        12, UiKit.INK_MUTED, false);
                outSub.setPadding(0, UiKit.dp(act, 4), 0, 0);
                info.addView(outSub);
            }
        }
        top.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        Switch enSw = UiKit.styledSwitch(act, k.enabled);
        enSw.setContentDescription("Enable replies for " + k.name);
        enSw.setOnCheckedChangeListener((v, checked) -> {
            k.enabled = checked;
            Prefs.save(act, allContacts);
            renderContacts();
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.rightMargin = UiKit.dp(act, 4);
        top.addView(enSw, slp);

        ImageButton expandBtn = new ImageButton(act);
        expandBtn.setImageResource(UiKit.icon(act, "ic_chevron"));
        expandBtn.setRotation(expanded ? 180f : 0f);
        expandBtn.setContentDescription(expanded ? "Collapse " + k.name : "Expand " + k.name);
        expandBtn.setBackground(UiKit.rippleRound(0x00000000, 0, 0, UiKit.dp(act, 8), 0x141F1B16));
        UiKit.touchTarget48(expandBtn);
        top.addView(expandBtn, new LinearLayout.LayoutParams(UiKit.dp(act, 38), UiKit.dp(act, 38)));
        card.addView(top);

        // ---- Expanded Drawer Details (kept attached for in-place expand/collapse)
        final LinearLayout drawer = new LinearLayout(act);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setVisibility(expanded ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = UiKit.dp(act, 10);

        View.OnClickListener toggleDrawer = v -> {
            boolean next = drawer.getVisibility() != View.VISIBLE;
            if (next) expandedIds.add(k.id);
            else expandedIds.remove(k.id);
            drawer.animate().cancel();
            if (next) {
                drawer.setVisibility(View.VISIBLE);
                if (!UiKit.reducedMotion(act)) {
                    drawer.setAlpha(0f);
                    drawer.setTranslationY(UiKit.dp(act, 6));
                    drawer.animate().alpha(1f).translationY(0f)
                            .setDuration(UiKit.DUR_BASE).setInterpolator(UiKit.EASE_OUT).start();
                } else {
                    drawer.setAlpha(1f);
                    drawer.setTranslationY(0f);
                }
            } else {
                drawer.setVisibility(View.GONE);
                drawer.setAlpha(1f);
                drawer.setTranslationY(0f);
            }
            expandBtn.animate().rotation(next ? 180f : 0f)
                    .setDuration(UiKit.DUR_FAST).setInterpolator(UiKit.EASE_OUT).start();
            expandBtn.setContentDescription((next ? "Collapse " : "Expand ") + k.name);
        };
        expandBtn.setOnClickListener(toggleDrawer);
        top.setOnClickListener(toggleDrawer);

        drawer.addView(UiKit.divider(act));

        if (escUntil > now) {
            Button resBtn = UiKit.outlineButton(act, "Resume AI early", v -> {
                Prefs.clearEscalation(act, k.id);
                renderContacts();
                act.refreshAll();
            }, 38);
            resBtn.setTextColor(UiKit.ACCENT_TEXT);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = UiKit.dp(act, 10);
            drawer.addView(resBtn, rlp);
        }

        // Mode selector
        TextView mLbl = UiKit.text(act, "Reply mode", 12.5f, UiKit.INK_SEC, true);
        mLbl.setPadding(0, UiKit.dp(act, 10), 0, UiKit.dp(act, 6));
        drawer.addView(mLbl);

        ViewGroup modeRow = UiKit.flowRow(act, 6, 6);
        for (int i = 0; i < MODE_IDS.length; i++) {
            final String mId = MODE_IDS[i];
            boolean sel = mId.equals(k.mode);
            int tint = Prefs.MODE_ALERT_ONLY.equals(mId) ? UiKit.WARN : UiKit.ACCENT;
            int textCol = Prefs.MODE_ALERT_ONLY.equals(mId) ? UiKit.WARN_TEXT : UiKit.ACCENT_TEXT;
            int softBg = Prefs.MODE_ALERT_ONLY.equals(mId) ? UiKit.WARN_SOFT : UiKit.ACCENT_SOFT;
            modeRow.addView(UiKit.pillButton(act, MODE_LABELS[i], sel, tint, textCol, softBg, v -> {
                if (mId.equals(k.mode)) return;
                if (Prefs.MODE_AUTO.equals(mId)) {
                    confirmAutoMode(allContacts, k);
                } else {
                    k.mode = mId;
                    k.syncLegacyFlags();
                    Prefs.save(act, allContacts);
                    renderContacts();
                }
            }));
        }
        drawer.addView(modeRow);

        // Preset selector
        TextView pLbl = UiKit.text(act, "Relationship preset", 12.5f, UiKit.INK_SEC, true);
        pLbl.setPadding(0, UiKit.dp(act, 12), 0, UiKit.dp(act, 6));
        drawer.addView(pLbl);

        ViewGroup presetRow = UiKit.flowRow(act, 6, 6);
        for (int i = 0; i < PRESET_IDS.length; i++) {
            final String pId = PRESET_IDS[i];
            boolean sel = pId.equals(k.preset);
            presetRow.addView(UiKit.pillButton(act, PRESET_LABELS[i], sel,
                    UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT, v -> {
                        if (pId.equals(k.preset)) return;
                        k.applyPresetDefaults(pId, false);
                        Prefs.save(act, allContacts);
                        renderContacts();
                    }));
        }
        drawer.addView(presetRow);

        drawer.addView(UiKit.divider(act), UiKit.lpMargins(act, ViewGroup.LayoutParams.MATCH_PARENT, 1, 0, 10, 0, 4));

        // PARTNER-only Conflict Escalation Guard toggle
        if (Prefs.PRESET_PARTNER.equals(k.preset)) {
            UiKit.switchRow(drawer, act, "Conflict Escalation Guard",
                    "Urgent alert + 30 min AI pause on distress words or 3+ spaced check-ins",
                    k.escalateOnDistress, on -> {
                        k.escalateOnDistress = on;
                        Prefs.save(act, allContacts);
                    });
        }

        UiKit.switchRow(drawer, act, "Override active hours",
                "Allow handling outside scheduled Active hours",
                k.overrideSchedule, on -> {
                    k.overrideSchedule = on;
                    Prefs.save(act, allContacts);
                    act.refreshAll();
                });

        UiKit.switchRow(drawer, act, "Prefix \"(auto-reply)\"",
                "Disclose automated replies clearly",
                k.tag, on -> {
                    k.tag = on;
                    Prefs.save(act, allContacts);
                });

        String noteText = k.note.isEmpty() ? "Add tone note" : "Tone note: " + k.note;
        Button noteBtn = UiKit.outlineButton(act, noteText, v -> openNoteDialog(allContacts, k), 40);
        noteBtn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        noteBtn.setTextColor(k.note.isEmpty() ? UiKit.INK_SEC : UiKit.INK);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = UiKit.dp(act, 8);
        drawer.addView(noteBtn, nlp);

        Button remBtn = UiKit.dangerButton(act, "Remove contact", v -> confirmRemove(allContacts, k));
        LinearLayout.LayoutParams rml = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rml.topMargin = UiKit.dp(act, 8);
        drawer.addView(remBtn, rml);

        card.addView(drawer, dlp);
        return card;
    }

    private void confirmAutoMode(final List<Prefs.Contact> allContacts, final Prefs.Contact k) {
        String guardNote = (Prefs.PRESET_PARTNER.equals(k.preset) && k.escalateOnDistress)
                ? " or Partner distress alerts."
                : ".";
        String msg = "Auto-send replies to non-confidential messages from " + k.name
                + " automatically, stopping only for confidential data" + guardNote;
        if (LocalLlm.isSupported() && LocalLlm.isTightRamForAuto(act)) {
            msg += "\n\nNote: This phone or model is tight on RAM — Qwen 0.5B or Busy status helps keep background replies fast.";
        }
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle("Enable Auto-send?")
                .setMessage(msg)
                .setPositiveButton("Enable Auto-send", (d, w) -> {
                    k.mode = Prefs.MODE_AUTO;
                    k.syncLegacyFlags();
                    Prefs.save(act, allContacts);
                    renderContacts();
                })
                .setNegativeButton("Cancel", null)
                .create());
    }

    private void openNoteDialog(final List<Prefs.Contact> allContacts, final Prefs.Contact k) {
        final EditText et = UiKit.field(act, "e.g. fiance, warm Hinglish; or: manager, formal only",
                k.note, InputType.TYPE_CLASS_TEXT, 2);
        LinearLayout wrap = new LinearLayout(act);
        wrap.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 12), UiKit.dp(act, 20), UiKit.dp(act, 4));
        wrap.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle("Tone note for " + k.name)
                .setView(wrap)
                .setPositiveButton("Save", (d, w) -> {
                    UiKit.hideKeyboardFromView(et);
                    UiKit.hideKeyboard(act);
                    k.note = et.getText().toString().trim();
                    Prefs.save(act, allContacts);
                    renderContacts();
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    UiKit.hideKeyboardFromView(et);
                    UiKit.hideKeyboard(act);
                })
                .create());
    }

    private void confirmRemove(final List<Prefs.Contact> allContacts, final Prefs.Contact k) {
        act.trackAndShow(new AlertDialog.Builder(act)
                .setTitle("Remove contact?")
                .setMessage("Remove " + k.name + " from CalmPing contacts?")
                .setPositiveButton("Remove", (d, w) -> {
                    allContacts.remove(k);
                    expandedIds.remove(k.id);
                    Prefs.save(act, allContacts);
                    renderContacts();
                    act.refreshAll();
                })
                .setNegativeButton("Cancel", null)
                .create());
    }

    private View presetChip(String preset) {
        String label = Prefs.PRESET_PARTNER.equals(preset) ? "Partner"
                : Prefs.PRESET_FAMILY.equals(preset) ? "Family"
                : Prefs.PRESET_WORK.equals(preset) ? "Work"
                : Prefs.PRESET_FRIEND.equals(preset) ? "Friend" : "Custom";
        int bg = Prefs.PRESET_PARTNER.equals(preset) ? UiKit.DANGER_SOFT : UiKit.RAISED;
        int fg = Prefs.PRESET_PARTNER.equals(preset) ? UiKit.DANGER_TEXT : UiKit.INK_SEC;
        return UiKit.badgeChip(act, label, fg, bg);
    }

    private View modeChip(Prefs.Contact k) {
        if (!k.enabled) {
            return UiKit.statusChip(act, "Muted", UiKit.INK_MUTED, UiKit.INK_MUTED, UiKit.RAISED);
        }
        if (Prefs.MODE_AUTO.equals(k.mode)) {
            return UiKit.statusChip(act, "Auto-send", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
        }
        if (Prefs.MODE_ALERT_ONLY.equals(k.mode)) {
            return UiKit.statusChip(act, "Alert-only", UiKit.WARN, UiKit.WARN_TEXT, UiKit.WARN_SOFT);
        }
        if (Prefs.MODE_BUSY_TEMPLATE.equals(k.mode)) {
            return UiKit.statusChip(act, "Busy note", UiKit.ACCENT, UiKit.ACCENT_TEXT, UiKit.ACCENT_SOFT);
        }
        return UiKit.statusChip(act, "Draft", UiKit.INK_SEC, UiKit.INK_SEC, UiKit.RAISED);
    }
}

