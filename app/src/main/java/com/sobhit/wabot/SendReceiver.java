package com.sobhit.wabot;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Handles Send / Edit / Reply / Discard / Dismiss / Resume AI / Pause all
 * notification actions.
 */
public class SendReceiver extends BroadcastReceiver {
    static final String EXTRA_OP = "op";
    static final String EXTRA_DRAFT_ID = "draftId";
    static final String EXTRA_CONTACT_ID = "contactId";
    private static final ExecutorService IO_POOL = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(final Context c, final Intent i) {
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                handle(c, i);
            } catch (Exception e) {
                toast(c, "CalmPing error: " + e.getMessage());
            } finally {
                pr.finish();
            }
        }).start();
    }

    private void handle(Context c, Intent i) {
        final Context app = c.getApplicationContext();
        final String op = i.getStringExtra(EXTRA_OP);
        final String draftId = i.getStringExtra(EXTRA_DRAFT_ID);
        final String contactId = i.getStringExtra(EXTRA_CONTACT_ID);
        final NotificationManager nm = app.getSystemService(NotificationManager.class);

        if ("pause".equals(op)) {
            Prefs.setPaused(app, true);
            WaListenerService.refreshFgsNotification(app);
            if (draftId != null && nm != null)
                nm.cancel((draftId + "|auto").hashCode());
            toast(app, "CalmPing paused");
            return;
        }

        if ("resume_ai".equals(op)) {
            String targetCtId = contactId;
            if ((targetCtId == null || targetCtId.isEmpty()) && draftId != null) {
                DraftLogic.Item it = DraftStore.get(app, draftId);
                if (it != null)
                    targetCtId = it.contactId;
            }
            if (targetCtId != null && !targetCtId.isEmpty()) {
                Prefs.clearEscalation(app, targetCtId);
                DraftLogic.Item esc = DraftStore.findOpenEscalation(app, targetCtId);
                if (esc != null) {
                    DraftStore.markStatus(app, esc.id, DraftLogic.ST_DISMISSED);
                    WaListenerService.LIVE_ACTIONS.remove(esc.id);
                    if (nm != null)
                        nm.cancel((targetCtId + "|escalate").hashCode());
                }
            }
            toast(app, "AI resumed");
            return;
        }

        final DraftLogic.Item item = DraftStore.get(app, draftId);
        if ("dismiss".equals(op)) {
            if (item != null) {
                DraftStore.markStatus(app, item.id, DraftLogic.ST_DISMISSED);
                WaListenerService.LIVE_ACTIONS.remove(item.id);
                if (nm != null)
                    nm.cancel(item.id.hashCode());
            }
            return;
        }

        if ("discard".equals(op)) {
            if (item == null)
                return;
            DraftStore.markStatus(app, item.id, DraftLogic.ST_DISMISSED);
            WaListenerService.LIVE_ACTIONS.remove(item.id);
            if (nm != null)
                nm.cancel(item.id.hashCode());
            Prefs.Contact ct = resolveContact(app, item);
            String preset = ct != null ? ct.preset : item.preset;
            String tier = ct != null ? ct.tier() : ReplyStore.tierForPreset(preset);
            String logContact = Prefs.logName(item.pkg, item.title);
            ActivityLog.add(app, logContact, "DISCARDED", item.incoming, item.draft, preset);
            if (DraftLogic.canTrainFrom(item) && !item.draft.isEmpty()) {
                ReplyEngine.get(app).addNegative(item.incoming, strip(item.draft), tier);
            }
            return;
        }

        // Send / Edit / Reply
        if (item == null) {
            toast(app, "Draft expired — open CalmPing");
            return;
        }
        final WaListenerService.Pending p = WaListenerService.CACHE.get(item.unifiedKey);
        final Notification.Action act = WaListenerService.refreshLiveAction(
                p, WaListenerService.LIVE_ACTIONS.get(item.id));
        if (act == null) {
            if (nm != null)
                nm.cancel(item.id.hashCode());
            item.reason = "ERROR";
            DraftStore.upsert(app, item);
            Prefs.bumpDraftRev(app);
            toast(app, "WABOT_IPC_EXPIRED: Chat notification cleared — open CalmPing to Copy & Open Chat");
            return;
        }

        Prefs.Contact ct = resolveContact(app, item);
        if (Prefs.paused(app) || ct == null || !ct.enabled) {
            toast(app, "CalmPing is paused or contact muted");
            return;
        }

        String text = item.draft;
        String kind = "SENT_APPROVED";
        if ("edit".equals(op) || "reply".equals(op)) {
            Bundle r = RemoteInput.getResultsFromIntent(i);
            CharSequence e = r == null ? null : r.getCharSequence("edit");
            if (e == null || e.toString().trim().isEmpty())
                return;
            text = e.toString().trim();
            kind = "SENT_EDITED";
            if ("edit".equals(op) && DraftLogic.canTrainFrom(item) && !item.draft.isEmpty()) {
                ReplyEngine.get(app).addNegative(item.incoming, strip(item.draft), ct.tier());
            }
        }

        final String finalText = text;
        final String finalKind = kind;
        final List<String> parts = TextRules.split(text);
        final int expectedGen = p == null ? -1 : p.gen;
        final CountDownLatch latch = new CountDownLatch(1);
        final String logContact = Prefs.logName(item.pkg, item.title);
        final Prefs.Contact finalCt = ct;

        new Handler(Looper.getMainLooper()).post(() -> {
            WaListenerService.sendBurst(app, act, p, expectedGen, parts, (sentCount, totalCount, errMsg) -> {
                IO_POOL.execute(() -> {
                    try {
                        long now = System.currentTimeMillis();
                        if (sentCount == totalCount && totalCount > 0) {
                            DraftStore.markStatus(app, item.id, DraftLogic.ST_SENT);
                            WaListenerService.LIVE_ACTIONS.remove(item.id);
                            if (nm != null) {
                                nm.cancel(item.id.hashCode());
                                if ("ESCALATE".equals(item.reason))
                                    nm.cancel((item.contactId + "|escalate").hashCode());
                            }
                            ActivityLog.add(app, logContact, finalKind, item.incoming, finalText, finalCt.preset);
                            History.add(app, item.unifiedKey, "me", finalText);
                            Prefs.recordOutcome(app, finalCt.id,
                                    "SENT_EDITED".equals(finalKind) ? "Sent edited" : "Sent draft", now);
                            if (DraftLogic.canTrainFrom(item)) {
                                ReplyEngine.get(app).addPositive(item.incoming, strip(finalText), finalCt.tier());
                            }
                            toast(app, "Sent");
                        } else if (sentCount > 0) {
                            String sentPrefix = String.join("\n", parts.subList(0, sentCount));
                            String rem = DraftLogic.partialBurstRemainder(parts, sentCount);
                            History.add(app, item.unifiedKey, "me", sentPrefix);
                            item.draft = rem;
                            item.kind = DraftLogic.KIND_NEEDS_YOU;
                            item.source = DraftLogic.SRC_ALERT;
                            item.reason = "ERROR";
                            DraftStore.upsert(app, item);
                            ActivityLog.add(app, logContact, "ERROR", item.incoming,
                                    "WABOT_PARTIAL_SEND: sent " + sentCount + "/" + totalCount + " (" + errMsg + ")",
                                    finalCt.preset);
                            toast(app, "WABOT_PARTIAL_SEND: Remaining lines saved in CalmPing");
                        } else {
                            WaListenerService.LIVE_ACTIONS.remove(item.id);
                            if (nm != null)
                                nm.cancel(item.id.hashCode());
                            item.draft = finalText;
                            item.reason = "ERROR";
                            DraftStore.upsert(app, item);
                            String detail = (errMsg != null && errMsg.startsWith("WABOT_"))
                                    ? errMsg
                                    : ("WABOT_IPC_EXPIRED: manual send failed (" + errMsg + ")");
                            ActivityLog.add(app, logContact, "ERROR", item.incoming, detail, finalCt.preset);
                            Prefs.bumpDraftRev(app);
                            boolean isTimeout = detail.startsWith("WABOT_IPC_TIMEOUT");
                            toast(app, isTimeout
                                    ? "WABOT_IPC_TIMEOUT: Reply blocked by phone background limits — open CalmPing for App Permissions or Copy & Open Chat"
                                    : "WABOT_IPC_EXPIRED: Chat notification cleared — open CalmPing to Copy & Open Chat");
                        }
                    } finally {
                        latch.countDown();
                    }
                });
            });
        });

        try {
            latch.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    private static Prefs.Contact resolveContact(Context c, DraftLogic.Item item) {
        Prefs.Contact ct = Prefs.findById(c, item.contactId);
        return ct != null ? ct : WaListenerService.matchContact(c, item.title);
    }

    private static String strip(String t) {
        return t == null ? "" : t.replaceFirst("^\\(auto-reply\\) ", "");
    }

    private static void toast(final Context c, final String m) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, m, Toast.LENGTH_LONG).show());
    }
}
