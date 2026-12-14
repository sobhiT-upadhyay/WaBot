package com.sobhit.wabot;

import android.Manifest;
import android.app.*;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.util.Pair;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Core NotificationListenerService pipeline:
 *
 *   [Notification] -> cancel pending appCancelCheck -> matchContact (Prefs/ContactsContract)
 *     -> Conflict Escalation check (URGENCY / 3x spaced turns) BEFORE burst timer (P0 #5)
 *     -> Pending buf + 45s non-refcounted WakeLock -> burst timer (2..6s)
 *     -> RoutingPolicy.evaluate() -> ReplyEngine (Cloud/Local LLM or BUSY_TEMPLATE)
 *     -> DraftStore (pending_queue.json) + LIVE_ACTIONS (RemoteInput) + async sendBurst(gen, cb)
 *
 * Notification ID isolation:
 *   - DRAFT / NEEDS_YOU: item.id.hashCode()
 *   - ESCALATE:          (ct.id + "|escalate").hashCode()
 *   - Auto-replies:      (unifiedKey + "|auto").hashCode()
 *   - FGS persistent:    1001 on channel "wabot_fgs"
 */
public class WaListenerService extends NotificationListenerService {
    static final String EXTRA_STOP_FGS = "com.sobhit.wabot.STOP_FGS";
    static final String ACTION_REBIND_CHECK = "com.sobhit.wabot.REBIND_CHECK";
    static final String CHANNEL_GENERAL = "wabot";
    static final String CHANNEL_AUTO = "wabot_auto";
    static final String CHANNEL_URGENT = "urgent_partner_v1";
    static final String CHANNEL_URGENT_DND = "urgent_partner_dnd_v1";
    static final String CHANNEL_FGS = "wabot_fgs";
    static final int FGS_NOTIF_ID = 1001;
    static final long SEND_TIMEOUT_MS = 5000L;
    private static final int REBIND_ALARM_RC = 2001;

    static class Pending {
        volatile Notification.Action action;
        volatile String sbnKey = "";
        volatile String pkg = "", title = "", logName = "", phone = "", contactId = "";
        final StringBuilder buf = new StringBuilder();           // main thread only
        volatile String lastIncoming = "", lastCursorText = "";
        volatile long lastCursorWhen, lastSentAt, userActiveAt, processStartedAt;
        volatile int gen;                                        // bumped on every new incoming / escalation
        final Set<String> sentParts = Collections.newSetFromMap(new ConcurrentHashMap<>());
        Runnable timer;
        PowerManager.WakeLock wakeLock;
    }

    interface SendCallback {
        void onComplete(String errMsg);
    }

    interface BurstCallback {
        void onSettled(int sentCount, int totalCount, String errMsg);
    }

    static final Map<String, Pending> CACHE = new ConcurrentHashMap<>();
    static final Map<String, Notification.Action> LIVE_ACTIONS = new ConcurrentHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile WaListenerService activeInstance;
    static volatile boolean alive;
    static volatile boolean fgsActive;
    private static volatile Runnable healthListener;
    private static Runnable pendingDisconnect;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final ExecutorService lookupPool = Executors.newSingleThreadExecutor();
    private final Map<String, Deque<Long>> calls = new HashMap<>();              // main thread only
    private final Map<String, Runnable> appCancelChecks = new HashMap<>();      // main thread only

    static void setHealthListener(Runnable r) { healthListener = r; }

    private static void notifyHealthChanged() {
        Runnable r = healthListener;
        if (r != null) MAIN.post(r);
    }

    static boolean hasNotificationAccess(Context c) {
        if (c == null) return false;
        try {
            String en = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
            return en != null && en.contains(c.getPackageName());
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isBatteryOptimizationOff(Context c) {
        if (c == null) return true;
        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            return pm == null || pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Exception ignored) {
            return true;
        }
    }

    static void requestRebindSafe(Context c) {
        if (c == null || !hasNotificationAccess(c)) return;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        try {
            requestRebind(new ComponentName(app, WaListenerService.class));
        } catch (Exception ignored) { }
    }

    static void scheduleRebindCheck(Context c, long delayMs) {
        if (c == null || !hasNotificationAccess(c)) return;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        try {
            AlarmManager am = app.getSystemService(AlarmManager.class);
            if (am == null) return;
            Intent i = new Intent(app, BootReceiver.class).setAction(ACTION_REBIND_CHECK);
            PendingIntent pi = PendingIntent.getBroadcast(app, REBIND_ALARM_RC, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + Math.max(500L, delayMs), pi);
        } catch (Exception ignored) { }
    }

    static void cancelRebindCheck(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        try {
            AlarmManager am = app.getSystemService(AlarmManager.class);
            if (am == null) return;
            Intent i = new Intent(app, BootReceiver.class).setAction(ACTION_REBIND_CHECK);
            PendingIntent pi = PendingIntent.getBroadcast(app, REBIND_ALARM_RC, i,
                    PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            if (pi != null) am.cancel(pi);
        } catch (Exception ignored) { }
    }

    private static void ensureChannels(NotificationManager nm) {
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_GENERAL, "CalmPing Drafts & Alerts", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_AUTO, "Auto-replies", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_URGENT, "Urgent Partner Alerts", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_FGS, "Background Listener Status", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public void onCreate() {
        super.onCreate();
        activeInstance = this;
        Prefs.ensureFgsDefaultMigrated(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        ensureChannels(nm);
        if (nm != null && !Prefs.keepListenerActive(this)) {
            nm.cancel(FGS_NOTIF_ID);
        }
    }

    static void startFgs(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (!Prefs.keepListenerActive(app) || !hasNotificationAccess(app)) return;
        try {
            if (c instanceof Activity && !Prefs.fgsErr(app).isEmpty()) {
                Prefs.setFgsErr(app, "");
            }
            app.startForegroundService(new Intent(app, WaListenerService.class));
        } catch (IllegalStateException | SecurityException e) {
            Log.w("WaBot", "WABOT_FGS_START_FAILED", e);
            if (c instanceof Activity || isBatteryOptimizationOff(app)) {
                Prefs.setFgsErr(app, "WABOT_FGS_START_FAILED: " + e.getMessage());
            }
        }
    }

    static void stopFgs(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        WaListenerService inst = activeInstance;
        if (inst != null) {
            try { inst.stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception ignored) { }
        }
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(FGS_NOTIF_ID);
        if (!fgsActive) return;
        try {
            app.startService(new Intent(app, WaListenerService.class).putExtra(EXTRA_STOP_FGS, true));
        } catch (Exception ignored) { }
    }

    static void syncFgsState(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (Prefs.keepListenerActive(app) && hasNotificationAccess(app)) {
            if (fgsActive) refreshFgsNotification(app);
            else startFgs(c);
        } else {
            stopFgs(app);
        }
    }

    static void refreshFgsNotification(Context c) {
        if (c == null || !fgsActive) return;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        if (!Prefs.keepListenerActive(app) || !hasNotificationAccess(app)) return;
        try {
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm != null) {
                ensureChannels(nm);
                nm.notify(FGS_NOTIF_ID, buildFgsNotification(app));
            }
        } catch (Exception ignored) { }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Prefs.ensureFgsDefaultMigrated(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        ensureChannels(nm);
        boolean stopReq = intent != null && intent.getBooleanExtra(EXTRA_STOP_FGS, false);
        boolean shouldRun = !stopReq && Prefs.keepListenerActive(this) && hasNotificationAccess(this);
        if (!shouldRun) {
            if (!fgsActive) {
                try {
                    Notification fgs = buildFgsNotification(this);
                    if (Build.VERSION.SDK_INT >= 34) {
                        startForeground(FGS_NOTIF_ID, fgs, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
                    } else {
                        startForeground(FGS_NOTIF_ID, fgs);
                    }
                } catch (Exception ignored) { }
            }
            fgsActive = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            if (nm != null) nm.cancel(FGS_NOTIF_ID);
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        try {
            if (!Prefs.fgsErr(this).isEmpty()) Prefs.setFgsErr(this, "");
            Notification fgs = buildFgsNotification(this);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(FGS_NOTIF_ID, fgs, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
            } else {
                startForeground(FGS_NOTIF_ID, fgs);
            }
            fgsActive = true;
            return START_STICKY;
        } catch (IllegalStateException | SecurityException e) {
            Log.w("WaBot", "WABOT_FGS_START_FAILED", e);
            fgsActive = false;
            Prefs.setFgsErr(this, "WABOT_FGS_START_FAILED: " + e.getMessage());
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
    }

    private static Notification buildFgsNotification(Context c) {
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        int icon = UiKit.icon(app, "ic_wabot_notif");
        Intent open = new Intent(app, MainActivity.class)
                .putExtra(MainActivity.EXTRA_TAB, 0)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(app, FGS_NOTIF_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String appName = CloudLlm.isSupported() ? "CalmPing" : "CalmPing Offline";
        boolean pausedFlag = Prefs.pausedFlag(app);
        boolean snoozed = !pausedFlag && System.currentTimeMillis() < Prefs.snoozeUntil(app);
        String title = pausedFlag ? (appName + " paused")
                : snoozed ? (appName + " snoozed")
                : (appName + " active");
        String text = pausedFlag ? "Replies paused · Tap to open and resume"
                : snoozed ? "Replies snoozed · Tap to open"
                : "Listening in background · Auto-replies & drafts ready";
        int color = (pausedFlag || snoozed) ? UiKit.WARN : 0xFF2563EB;
        return new Notification.Builder(app, CHANNEL_FGS)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_email)
                .setColor(color)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build();
    }

    // ---- health
    @Override public void onListenerConnected() {
        activeInstance = this;
        alive = true;
        Prefs.ensureFgsDefaultMigrated(this);
        cancelRebindCheck(this);
        if (pendingDisconnect != null) { MAIN.removeCallbacks(pendingDisconnect); pendingDisconnect = null; }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel("_sys".hashCode());
        Prefs.sp(this).edit().putBoolean("listenerUp", true).putLong("hb", System.currentTimeMillis()).commit();
        syncFgsState(this);
        notifyHealthChanged();
        if (LocalLlm.isSupported()) LocalLlm.warmupAsync(this);
    }

    @Override public void onListenerDisconnected() {
        alive = false;
        Prefs.sp(this).edit().putBoolean("listenerUp", false).commit();
        notifyHealthChanged();
        if (pendingDisconnect != null) MAIN.removeCallbacks(pendingDisconnect);
        final Context app = getApplicationContext();
        pendingDisconnect = () -> {
            if (!alive) {
                String appName = CloudLlm.isSupported() ? "CalmPing" : "CalmPing Offline";
                postSimpleAlert(app, appName,
                        "Listener disconnected. Open " + appName + " -> Rebind, and set Battery = Unrestricted.",
                        "_sys".hashCode(), CHANNEL_GENERAL, 0);
            }
        };
        MAIN.postDelayed(pendingDisconnect, 4000);
        requestRebindSafe(this);
        if (hasNotificationAccess(this)) {
            scheduleRebindCheck(this, 1500L);
        }
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Context app = getApplicationContext() != null ? getApplicationContext() : this;
        if (!hasNotificationAccess(app)) return;
        requestRebindSafe(app);
        if (Prefs.keepListenerActive(app) && !fgsActive) startFgs(app);
        scheduleRebindCheck(app, 1500L);
    }

    @Override public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        alive = false;
        fgsActive = false;
        pool.shutdownNow();
        lookupPool.shutdownNow();
        MAIN.removeCallbacksAndMessages(null);
        for (Pending p : CACHE.values()) {
            releaseWakeLock(p, -1);
        }
        LocalLlm.close();
        if (hasNotificationAccess(this)) {
            scheduleRebindCheck(this, 1500L);
        }
        notifyHealthChanged();
        super.onDestroy();
    }

    // ---- removal & cancel correlation
    static boolean isUserRemovalReason(int reason) {
        return reason == REASON_CLICK || reason == REASON_CANCEL || reason == REASON_CANCEL_ALL;
    }

    static boolean isAppCancelReason(int reason) {
        return reason == REASON_APP_CANCEL || reason == REASON_APP_CANCEL_ALL;
    }

    static DraftLogic.RemovalKind toRemovalKind(int reason) {
        if (reason == REASON_CLICK) return DraftLogic.RemovalKind.CLICK;
        if (reason == REASON_CANCEL) return DraftLogic.RemovalKind.CANCEL;
        if (reason == REASON_CANCEL_ALL) return DraftLogic.RemovalKind.CANCEL_ALL;
        if (reason == REASON_APP_CANCEL || reason == REASON_APP_CANCEL_ALL) return DraftLogic.RemovalKind.APP_CANCEL;
        return DraftLogic.RemovalKind.OTHER;
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap, int reason) {
        if (sbn == null || sbn.getNotification() == null) return;
        final String pkg = sbn.getPackageName();
        if (!Prefs.appEnabled(this, pkg)) return;
        if (!isUserRemovalReason(reason) && !isAppCancelReason(reason)) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || n.extras == null) return;
        final String title = extractTitle(n.extras, pkg);
        if (title.isEmpty()) return;
        final long removedAt = System.currentTimeMillis();
        final DraftLogic.RemovalKind rk = toRemovalKind(reason);
        final String rawAliasKey = fallbackCacheKey(pkg, title);

        lookupPool.execute(() -> {
            Prefs.Contact ct = matchContact(this, title);
            final String uKey = unifiedKey(pkg, ct, title);
            MAIN.post(() -> handleRemovalOnMain(uKey, rawAliasKey, ct, rk, removedAt));
        });
    }

    private void handleRemovalOnMain(String uKey, String rawAliasKey, Prefs.Contact ct,
                                     DraftLogic.RemovalKind rk, long removedAt) {
        Pending p = findPending(uKey, rawAliasKey);
        if (rk == DraftLogic.RemovalKind.APP_CANCEL) {
            Runnable old = appCancelChecks.remove(uKey);
            if (old != null) MAIN.removeCallbacks(old);
            Runnable check = () -> {
                appCancelChecks.remove(uKey);
                applyRemovalDecision(findPending(uKey, rawAliasKey), ct, rk, removedAt);
            };
            appCancelChecks.put(uKey, check);
            MAIN.postDelayed(check, 1500L);
            return;
        }
        applyRemovalDecision(p, ct, rk, removedAt);
    }

    private void applyRemovalDecision(Pending p, Prefs.Contact ct, DraftLogic.RemovalKind rk, long removedAt) {
        long lastSent = p == null ? 0L : p.lastSentAt;
        DraftLogic.RemovalDecision dec = DraftLogic.applyRemoval(rk, removedAt, lastSent);
        if (dec.setHold && p != null) {
            p.userActiveAt = removedAt;
        }
        if (dec.clearEscalation && ct != null) {
            Prefs.clearEscalation(this, ct.id);
            DraftLogic.Item esc = DraftStore.findOpenEscalation(this, ct.id);
            if (esc != null) {
                DraftStore.markStatus(this, esc.id, DraftLogic.ST_DISMISSED);
                NotificationManager nm = getSystemService(NotificationManager.class);
                if (nm != null) nm.cancel((ct.id + "|escalate").hashCode());
                LIVE_ACTIONS.remove(esc.id);
            }
        }
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) return;
        final String pkg = sbn.getPackageName();
        final String app = Prefs.appLabel(pkg);
        if (!Prefs.appEnabled(this, pkg)) {
            if (Prefs.isKnownApp(pkg)) drop("App off: " + app);
            return;
        }
        final Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || n.extras == null) return;
        final Bundle e = n.extras;
        final String title = extractTitle(e, pkg);
        CharSequence conv = e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        String cleanConv = TextRules.cleanTitle(conv == null ? null : conv.toString());
        if (TextRules.isGroupChat(e.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION),
                e.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION), title, cleanConv)) {
            drop("Group ignored (" + app + (title.isEmpty() ? "" : ": " + title) + ")");
            return;
        }
        if (title.isEmpty()) { drop("No readable sender (" + app + ")"); return; }

        final Notification.Action act = replyAction(n);
        final String sbnKey = sbn.getKey() == null ? "" : sbn.getKey();
        final long rawWhen = n.when;
        final long fallbackTime = rawWhen > 0 ? rawWhen : sbn.getPostTime();
        final String rawAliasKey = fallbackCacheKey(pkg, title);
        cancelPendingAppCheck(rawAliasKey);

        lookupPool.execute(() -> {
            final Prefs.Contact ct = matchContact(this, title);
            final String uKey = unifiedKey(pkg, ct, title);
            MAIN.post(() -> ingestOnMain(pkg, app, title, ct, uKey, rawAliasKey, e, n, act, sbnKey, rawWhen, fallbackTime));
        });
    }

    private void cancelPendingAppCheck(String key) {
        Runnable r = appCancelChecks.remove(key);
        if (r != null) MAIN.removeCallbacks(r);
    }

    private void ingestOnMain(String pkg, String app, String title, Prefs.Contact ct, String uKey,
                              String rawAliasKey, Bundle e, Notification n, Notification.Action act,
                              String sbnKey, long rawWhen, long fallbackTime) {
        cancelPendingAppCheck(uKey);
        cancelPendingAppCheck(rawAliasKey);

        long now = System.currentTimeMillis();
        Prefs.syncBusyExpiry(this, now);

        if (ct == null) { drop("Not in Contacts: " + title + " (" + app + ")"); return; }
        if (!ct.enabled) { drop("Contact off: " + title + " (" + app + ")"); return; }
        if (Prefs.paused(this)) { drop("Paused (" + app + ": " + title + ")"); return; }
        if (!Prefs.inSchedule(this) && !ct.overrideSchedule) {
            drop("Outside schedule (" + app + ": " + title + ")");
            return;
        }

        final Pending p = CACHE.computeIfAbsent(uKey, k -> new Pending());
        if (act != null) p.action = act;
        if (!sbnKey.isEmpty()) p.sbnKey = sbnKey;
        p.pkg = pkg;
        p.title = title;
        p.logName = Prefs.logName(pkg, title);
        p.phone = ct.phone;
        p.contactId = ct.id;

        List<MsgEntry> unread = extractUnreadMessages(e, title, rawWhen, fallbackTime, p);
        if (unread.isEmpty()) {
            if (p.lastIncoming.isEmpty()) drop("No readable message (" + app + ")");
            return;
        }

        List<String> freshLines = new ArrayList<>();
        long latestWhen = p.lastCursorWhen;
        String latestText = p.lastCursorText;
        for (MsgEntry me : unread) {
            if (now - p.lastSentAt < 20_000L && p.sentParts.contains(me.text)) {
                latestWhen = Math.max(latestWhen, me.time);
                latestText = me.text;
                continue;
            }
            freshLines.add(me.text);
            latestWhen = Math.max(latestWhen, me.time);
            latestText = me.text;
        }
        p.lastCursorWhen = latestWhen;
        p.lastCursorText = latestText;
        if (freshLines.isEmpty()) return;

        String combined = String.join("\n", freshLines);
        String prevIncoming = p.lastIncoming;
        p.lastIncoming = combined;
        Prefs.setTransientStr(this, "lastDrop", "");

        // 1. Conflict Escalation check BEFORE burst timer
        boolean escalateEnabled = Prefs.PRESET_PARTNER.equals(ct.preset) && ct.escalateOnDistress;
        boolean alreadyEscalated = Prefs.contactEscalatedUntil(this, ct.id) > now;
        boolean urgentKeyword = escalateEnabled && TextRules.isUrgent(combined, Prefs.customUrgencyPattern(this));
        EscalationTracker.State escState = Prefs.escalationState(this, ct.id);
        boolean escalated = alreadyEscalated;
        if (escalateEnabled && !alreadyEscalated) {
            for (String line : freshLines) {
                boolean lineUrgent = TextRules.isUrgent(line, Prefs.customUrgencyPattern(this));
                if (EscalationTracker.recordTurn(escState, now, rawWhen, line, prevIncoming, p.userActiveAt, lineUrgent, true)) {
                    escalated = true;
                }
            }
            Prefs.saveEscalationState(this, ct.id, escState);
        }

        if (escalated) {
            if (p.timer != null) MAIN.removeCallbacks(p.timer);
            p.gen++;
            p.buf.setLength(0);
            releaseWakeLock(p, -1);

            if (!TextRules.media(combined) && !TextRules.sensitive(combined, Prefs.extraBlock(this))) {
                History.add(this, uKey, "them", combined);
            }
            boolean updated = DraftStore.appendEscalationMessage(this, ct.id, pkg, combined, now);
            DraftLogic.Item escItem;
            if (!updated) {
                escItem = new DraftLogic.Item();
                escItem.id = ct.id + "|escalate";
                escItem.unifiedKey = uKey;
                escItem.contactId = ct.id;
                escItem.kind = DraftLogic.KIND_NEEDS_YOU;
                escItem.source = DraftLogic.SRC_ALERT;
                escItem.status = DraftLogic.ST_OPEN;
                escItem.pkg = pkg;
                escItem.title = title;
                escItem.phone = ct.phone;
                escItem.incoming = combined;
                escItem.draft = "";
                escItem.reason = "ESCALATE";
                escItem.preset = ct.preset;
                escItem.createdAt = now;
                escItem.expiresAt = now + DraftLogic.TTL_MS;
                DraftStore.upsert(this, escItem);
            } else {
                escItem = DraftStore.findOpenEscalation(this, ct.id);
            }
            Notification.Action escAct = act != null ? act : p.action;
            if (escItem != null && escAct != null) LIVE_ACTIONS.put(escItem.id, escAct);

            if (!alreadyEscalated) {
                String why = urgentKeyword ? "Urgent partner message" : "3+ quick check-ins from " + title;
                ActivityLog.add(this, p.logName, "ESCALATE", combined, why, ct.preset);
            }
            Prefs.recordOutcome(this, ct.id, "Escalated", now);
            if (escItem != null) postEscalationNotification(this, escItem, escAct != null);
            return;
        }

        // Note: if app lacks RemoteInput quick-reply AND mode is AUTO/DRAFT, check before queueing (still alert if confidential)
        Notification.Action liveCheckedAct = act != null ? act : refreshLiveAction(p, p.action);
        if (liveCheckedAct == null && (Prefs.MODE_AUTO.equals(ct.mode) || Prefs.MODE_DRAFT.equals(ct.mode))
                && !TextRules.sensitive(combined, Prefs.extraBlock(this))) {
            drop("No quick-reply button (" + app + ": " + title + ")");
            return;
        }

        // 2. Normal incoming burst coalescing + WakeLock
        p.gen++;
        acquireOrRefreshWakeLock(this, p, uKey);
        if (p.buf.length() > 0) p.buf.append("\n");
        p.buf.append(combined);
        if (p.timer != null) MAIN.removeCallbacks(p.timer);
        final String ctId = ct.id;
        p.timer = () -> process(uKey, title, ctId, p);
        MAIN.postDelayed(p.timer, Prefs.burstWaitSec(this) * 1000L);
    }

    private static final class MsgEntry {
        final long time;
        final String text;
        MsgEntry(long time, String text) { this.time = time; this.text = text; }
    }

    private static List<MsgEntry> extractUnreadMessages(Bundle e, String title, long rawWhen,
                                                        long fallbackTime, Pending p) {
        List<MsgEntry> out = new ArrayList<>();
        Parcelable[] msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0) {
            for (Parcelable item : msgs) {
                if (!(item instanceof Bundle)) continue;
                Bundle mb = (Bundle) item;
                String mt = TextRules.stripSenderPrefix(title, s(mb.getCharSequence("text")));
                if (mt.isEmpty() || TextRules.isCountSummary(mt)) continue;
                long t = mb.getLong("time", fallbackTime);
                if (DraftLogic.isUnreadAdvance(p.lastCursorWhen, p.lastCursorText, t, mt)) {
                    out.add(new MsgEntry(t, mt));
                }
            }
            if (!out.isEmpty()) return out;
        }
        String text = s(e.getCharSequence(Notification.EXTRA_TEXT));
        if (text.isEmpty()) text = s(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
        text = TextRules.stripSenderPrefix(title, text);
        if (text.isEmpty() || TextRules.isCountSummary(text)) return out;
        if (rawWhen == 0L && text.equals(p.lastIncoming)) return out;
        if (DraftLogic.isUnreadAdvance(p.lastCursorWhen, p.lastCursorText, fallbackTime, text)) {
            out.add(new MsgEntry(fallbackTime, text));
        }
        return out;
    }

    private void process(final String key, final String title, final String ctId, final Pending p) {
        final String incoming = p.buf.toString();
        final int gen = p.gen;
        long now = System.currentTimeMillis();
        p.processStartedAt = now;
        Prefs.syncBusyExpiry(this, now);

        Prefs.Contact ct = Prefs.findById(this, ctId);
        if (ct == null) ct = matchContact(this, title);
        if (ct == null) { clear(p, gen); releaseWakeLock(p, gen); return; }

        int hold = Prefs.holdSeconds(this);
        RoutingPolicy.Input in = new RoutingPolicy.Input();
        in.mode = ct.mode;
        in.contactEnabled = ct.enabled;
        in.overrideSchedule = ct.overrideSchedule;
        in.paused = Prefs.paused(this);
        in.inSchedule = Prefs.inSchedule(this);
        in.held = Prefs.isHeld(now, p.userActiveAt, hold);
        in.escalated = Prefs.contactEscalatedUntil(this, ct.id) > now;
        String promptCheck = TextRules.stripMediaCaptionPrefix(incoming);
        in.confidential = TextRules.sensitive(promptCheck, Prefs.extraBlock(this));
        in.media = TextRules.media(incoming);
        in.hasUrl = TextRules.containsUrl(promptCheck);
        in.rateLimited = !allowCall(key);
        in.hasBusyContext = ReplyEngine.hasBusyContext(this, now);
        in.busyFallback = Prefs.busyFallback(this);
        in.aiConfigured = ReplyEngine.isAiConfigured(this);

        RoutingPolicy.Decision dec = RoutingPolicy.evaluate(in);

        if ("IGNORED".equals(dec.outcome)) {
            drop(dec.reason + " (" + title + ")");
            clear(p, gen);
            releaseWakeLock(p, gen);
            return;
        }
        if ("HELD".equals(dec.outcome)) {
            ActivityLog.add(this, p.logName, "HELD", incoming,
                    "Held " + hold + " sec after you opened or dismissed this chat", ct.preset);
            Prefs.recordOutcome(this, ct.id, "Held", now);
            finish(key, p, gen, incoming);
            releaseWakeLock(p, gen);
            return;
        }
        if ("ESCALATE".equals(dec.outcome)) {
            clear(p, gen);
            releaseWakeLock(p, gen);
            return;
        }
        if ("ALERT_ONLY".equals(dec.outcome) || "BLOCKED".equals(dec.outcome) || "RATE_LIMIT".equals(dec.outcome)) {
            enqueueNeedsYou(this, key, p.pkg, title, ct, incoming, "", dec.outcome);
            ActivityLog.add(this, p.logName, dec.outcome, incoming, dec.reason, ct.preset);
            Prefs.recordOutcome(this, ct.id, dec.outcome.equals("BLOCKED") ? "Confidential"
                    : dec.outcome.equals("RATE_LIMIT") ? "Rate limit" : "Alert only", now);
            if ("BLOCKED".equals(dec.outcome)) clear(p, gen); else finish(key, p, gen, incoming);
            releaseWakeLock(p, gen);
            return;
        }
        if (dec.useBusyTemplate) {
            String tmpl = ReplyEngine.busyTemplateForCurrentState(this, now);
            deliver(key, title, ct, p, gen, incoming, tmpl, DraftLogic.SRC_BUSY_TEMPLATE);
            return;
        }
        if (!dec.callAi && "AUTO".equals(dec.outcome)) {
            String fb = ReplyEngine.autoFallbackForCurrentState(this, key, ct.preset, incoming, now);
            deliver(key, title, ct, p, gen, incoming, fb, DraftLogic.SRC_AI);
            return;
        }

        final String promptIncoming = TextRules.stripMediaCaptionPrefix(incoming);
        final Prefs.Contact contactSnapshot = ct;
        pool.execute(() -> {
            boolean countedLocal = false;
            if (!CloudLlm.isSupported() || "local".equals(Prefs.primaryProvider(this))) {
                LocalLlm.waitingLiveReplies.incrementAndGet();
                countedLocal = true;
            }
            try {
                acquireOrRefreshWakeLock(this, p, key);
                final String r = ReplyEngine.get(this).reply(
                        this, key, contactSnapshot.note, contactSnapshot.preset, promptIncoming, false).text;
                if (p.gen != gen) return;
                final boolean badOutput = TextRules.sensitive(r, Prefs.extraBlock(this))
                        || TextRules.containsUrl(r) || TextRules.hasProfanity(r);
                final String postOutcome = RoutingPolicy.resolvePostAiOutcome(
                        contactSnapshot.mode, r, badOutput, false,
                        ReplyEngine.hasBusyContext(this, System.currentTimeMillis()), Prefs.busyFallback(this));
                MAIN.post(() -> {
                    if (p.gen != gen) return;
                    long ts = System.currentTimeMillis();
                    if ("BUSY_TEMPLATE".equals(postOutcome)) {
                        String tmpl = ReplyEngine.busyTemplateForCurrentState(this, ts);
                        deliver(key, title, contactSnapshot, p, gen, incoming, tmpl, DraftLogic.SRC_BUSY_TEMPLATE);
                    } else if ("BLOCKED".equals(postOutcome) || "SKIPPED".equals(postOutcome)) {
                        String logDetail = "SKIPPED".equals(postOutcome) && TextRules.isSkip(r)
                                ? "Model returned SKIP — tap Retry AI or reply in Needs Reply"
                                : r;
                        enqueueNeedsYou(this, key, p.pkg, title, contactSnapshot, incoming, "", postOutcome);
                        ActivityLog.add(this, p.logName, postOutcome, incoming, logDetail, contactSnapshot.preset);
                        Prefs.recordOutcome(this, contactSnapshot.id,
                                "BLOCKED".equals(postOutcome) ? "Confidential" : "Skipped", ts);
                        finish(key, p, gen, incoming);
                        releaseWakeLock(p, gen);
                    } else {
                        String finalReply = (TextRules.isSkip(r) || badOutput)
                                ? ReplyEngine.autoFallbackForCurrentState(this, key, contactSnapshot.preset, incoming, ts)
                                : r;
                        deliver(key, title, contactSnapshot, p, gen, incoming, finalReply, DraftLogic.SRC_AI);
                    }
                });
            } catch (Throwable ex) {
                Log.e("WaBot", "reply failed", ex);
                final String errMsg = TextRules.redactSecrets(String.valueOf(ex.getMessage()));
                MAIN.post(() -> {
                    if (p.gen != gen) return;
                    long ts = System.currentTimeMillis();
                    String errOutcome = RoutingPolicy.resolvePostAiOutcome(
                            contactSnapshot.mode, "", false, true,
                            ReplyEngine.hasBusyContext(this, ts), Prefs.busyFallback(this));
                    if ("BUSY_TEMPLATE".equals(errOutcome)) {
                        String tmpl = ReplyEngine.busyTemplateForCurrentState(this, ts);
                        deliver(key, title, contactSnapshot, p, gen, incoming, tmpl, DraftLogic.SRC_BUSY_TEMPLATE);
                    } else if ("AUTO".equals(errOutcome)) {
                        String fb = ReplyEngine.autoFallbackForCurrentState(
                                this, key, contactSnapshot.preset, incoming, ts);
                        deliver(key, title, contactSnapshot, p, gen, incoming, fb, DraftLogic.SRC_AI);
                    } else {
                        enqueueNeedsYou(this, key, p.pkg, title, contactSnapshot, incoming, "", "ERROR");
                        ActivityLog.add(this, p.logName, "ERROR", incoming, errMsg, contactSnapshot.preset);
                        Prefs.recordOutcome(this, contactSnapshot.id, "Error", ts);
                        finish(key, p, gen, incoming);
                        releaseWakeLock(p, gen);
                    }
                });
            } finally {
                if (countedLocal) LocalLlm.waitingLiveReplies.decrementAndGet();
            }
        });
    }

    private void deliver(final String key, final String title, final Prefs.Contact ct, final Pending p,
                         final int gen, final String incoming, final String r, final String source) {
        if (p.gen != gen) { releaseWakeLock(p, gen); return; }
        Prefs.Contact latest = Prefs.findById(this, ct.id);
        if (latest == null) latest = ct;
        if (!latest.enabled || Prefs.paused(this) || Prefs.contactEscalatedUntil(this, latest.id) > System.currentTimeMillis()) {
            clear(p, gen);
            releaseWakeLock(p, gen);
            return;
        }
        final List<String> parts = TextRules.split(r);
        if (parts.isEmpty()) { finish(key, p, gen, incoming); releaseWakeLock(p, gen); return; }
        if (latest.tag && DraftLogic.SRC_AI.equals(source)) {
            parts.set(0, "(auto-reply) " + parts.get(0));
        }
        final String full = String.join("\n", parts);
        boolean autoSend = Prefs.MODE_AUTO.equals(latest.mode) || Prefs.MODE_BUSY_TEMPLATE.equals(latest.mode);

        if (autoSend) {
            long delayMs = Prefs.replyDelaySec(this) * 1000L;
            final String ctId = latest.id;
            final String logPreset = latest.preset;
            final Notification.Action act = p.action;
            Runnable sendTask = () -> {
                long checkNow = System.currentTimeMillis();
                Prefs.Contact c2 = Prefs.findById(this, ctId);
                boolean stillAuto = c2 != null && c2.enabled && !Prefs.paused(this)
                        && (Prefs.MODE_AUTO.equals(c2.mode) || Prefs.MODE_BUSY_TEMPLATE.equals(c2.mode))
                        && Prefs.contactEscalatedUntil(this, ctId) <= checkNow;
                if (p.gen != gen || !stillAuto) {
                    releaseWakeLock(p, gen);
                    return;
                }
                int hold = Prefs.holdSeconds(this);
                if (p.userActiveAt > p.processStartedAt && Prefs.isHeld(checkNow, p.userActiveAt, hold)) {
                    ActivityLog.add(this, p.logName, "HELD", incoming,
                            "Held " + hold + " sec after you opened or dismissed this chat", logPreset);
                    Prefs.recordOutcome(this, ctId, "Held", checkNow);
                    finish(key, p, gen, incoming);
                    releaseWakeLock(p, gen);
                    return;
                }
                Notification.Action targetAct = refreshLiveAction(p, p.action != null ? p.action : act);
                sendBurst(this, targetAct, p, gen, parts, (sentCount, totalCount, errMsg) -> {
                    long now = System.currentTimeMillis();
                    finish(key, p, gen, incoming);
                    releaseWakeLock(p, gen);
                    if (sentCount == totalCount) {
                        String kind = DraftLogic.SRC_BUSY_TEMPLATE.equals(source) ? "BUSY_TEMPLATE" : "SENT_AUTO";
                        ActivityLog.add(this, p.logName, kind, incoming, full, logPreset);
                        History.add(this, key, "me", full);
                        Prefs.recordOutcome(this, ctId,
                                DraftLogic.SRC_BUSY_TEMPLATE.equals(source) ? "Sent busy note" : "Sent auto-reply", now);
                        postAutoReplyNotification(this, key, p.logName, incoming, full);
                    } else if (sentCount > 0) {
                        String sentPrefix = String.join("\n", parts.subList(0, sentCount));
                        String remainder = DraftLogic.partialBurstRemainder(parts, sentCount);
                        History.add(this, key, "me", sentPrefix);
                        ActivityLog.add(this, p.logName, "ERROR", incoming,
                                "WABOT_PARTIAL_SEND: sent " + sentCount + "/" + totalCount + " lines (" + errMsg + ")", logPreset);
                        Prefs.recordOutcome(this, ctId, "Partial send", now);
                        enqueueNeedsYou(this, key, p.pkg, title, c2, incoming, remainder, "ERROR");
                    } else {
                        String detail = (errMsg != null && errMsg.startsWith("WABOT_"))
                                ? errMsg
                                : ("WABOT_IPC_EXPIRED: auto-send failed (" + errMsg + ")");
                        ActivityLog.add(this, p.logName, "ERROR", incoming, detail, logPreset);
                        Prefs.recordOutcome(this, ctId, "Send failed", now);
                        enqueueNeedsYou(this, key, p.pkg, title, c2, incoming, full, "ERROR");
                    }
                });
            };
            if (delayMs <= 0L) sendTask.run(); else MAIN.postDelayed(sendTask, delayMs);
        } else {
            // DRAFT mode -> supersede any prior OPEN draft for this chat without negative training
            long now = System.currentTimeMillis();
            DraftLogic.Item item = new DraftLogic.Item();
            item.id = UUID.randomUUID().toString();
            item.unifiedKey = key;
            item.contactId = latest.id;
            item.kind = DraftLogic.KIND_DRAFT;
            item.source = source;
            item.status = DraftLogic.ST_OPEN;
            item.pkg = p.pkg;
            item.title = title;
            item.phone = latest.phone;
            item.incoming = incoming;
            item.draft = full;
            item.reason = "DRAFT";
            item.preset = latest.preset;
            item.createdAt = now;
            item.expiresAt = now + DraftLogic.TTL_MS;

            List<String> displaced = DraftStore.supersedeAndInsert(this, item);
            NotificationManager nm = getSystemService(NotificationManager.class);
            for (String oldId : displaced) {
                LIVE_ACTIONS.remove(oldId);
                if (nm != null) nm.cancel(oldId.hashCode());
            }
            if (p.action != null) LIVE_ACTIONS.put(item.id, p.action);
            ActivityLog.add(this, p.logName, "DRAFT", incoming, full, latest.preset);
            Prefs.recordOutcome(this, latest.id, "Draft ready", now);
            postQueueNotification(this, item, p.action != null);
            finish(key, p, gen, incoming);
            releaseWakeLock(p, gen);
        }
    }

    private void enqueueNeedsYou(Context c, String key, String rawPkg, String title, Prefs.Contact ct,
                                 String incoming, String draft, String reason) {
        long now = System.currentTimeMillis();
        DraftLogic.Item item = new DraftLogic.Item();
        item.id = UUID.randomUUID().toString();
        item.unifiedKey = key;
        item.contactId = ct.id;
        item.kind = DraftLogic.KIND_NEEDS_YOU;
        item.source = DraftLogic.SRC_ALERT;
        item.status = DraftLogic.ST_OPEN;
        item.pkg = rawPkg;
        item.title = title;
        item.phone = ct.phone;
        item.incoming = incoming;
        item.draft = draft == null ? "" : draft;
        item.reason = reason;
        item.preset = ct.preset;
        item.createdAt = now;
        item.expiresAt = now + DraftLogic.TTL_MS;
        DraftStore.upsert(c, item);
        Pending p = CACHE.get(key);
        Notification.Action act = p == null ? null : p.action;
        if (act != null) LIVE_ACTIONS.put(item.id, act);
        postQueueNotification(c, item, act != null);
    }

    private void clear(Pending p, int gen) { if (p.gen == gen) p.buf.setLength(0); }

    private void finish(String key, Pending p, int gen, String incoming) {
        if (p.gen != gen) return;
        p.buf.setLength(0);
        if (!TextRules.media(incoming) && !TextRules.sensitive(incoming, Prefs.extraBlock(this))) {
            History.add(this, key, "them", incoming);
        }
    }

    private boolean allowCall(String key) {
        long now = System.currentTimeMillis();
        Deque<Long> mine = calls.computeIfAbsent(key, k -> new ArrayDeque<>());
        int total = 0;
        for (Deque<Long> d : calls.values()) {
            while (!d.isEmpty() && now - d.peekFirst() > 3600000L) d.pollFirst();
            total += d.size();
        }
        if (mine.size() >= Prefs.maxPerContact(this) || total >= Prefs.maxTotal(this)) return false;
        mine.addLast(now);
        return true;
    }

    // ---- wake locks
    static void acquireOrRefreshWakeLock(Context c, Pending p, String key) {
        if (p == null) return;
        try {
            if (p.wakeLock == null) {
                PowerManager pm = c.getSystemService(PowerManager.class);
                if (pm == null) return;
                p.wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wabot:" + key);
                p.wakeLock.setReferenceCounted(false);
            }
            p.wakeLock.acquire(45_000L);
        } catch (Throwable ignored) { }
    }

    static void releaseWakeLock(Pending p, int expectedGen) {
        if (p == null) return;
        if (expectedGen >= 0 && p.gen != expectedGen) return;
        try {
            if (p.wakeLock != null && p.wakeLock.isHeld()) p.wakeLock.release();
        } catch (Throwable ignored) { }
    }

    // ---- sending
    static Notification.Action refreshLiveAction(Pending p, Notification.Action fallback) {
        WaListenerService svc = activeInstance;
        if (svc != null && p != null) {
            try {
                StatusBarNotification[] active = svc.getActiveNotifications();
                if (active != null) {
                    String key = p.sbnKey;
                    if (key != null && !key.isEmpty()) {
                        for (StatusBarNotification sbn : active) {
                            if (sbn == null || sbn.getNotification() == null) continue;
                            if (!key.equals(sbn.getKey())) continue;
                            Notification n = sbn.getNotification();
                            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                            Notification.Action found = replyAction(n);
                            if (found != null) {
                                p.action = found;
                                return found;
                            }
                        }
                    }
                    if (p.pkg != null && !p.pkg.isEmpty() && p.title != null && !p.title.isEmpty()) {
                        for (StatusBarNotification sbn : active) {
                            if (sbn == null || sbn.getNotification() == null) continue;
                            if (!p.pkg.equals(sbn.getPackageName())) continue;
                            Notification n = sbn.getNotification();
                            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || n.extras == null) continue;
                            if (p.title.equalsIgnoreCase(extractTitle(n.extras, p.pkg))) {
                                Notification.Action found = replyAction(n);
                                if (found != null) {
                                    p.action = found;
                                    if (sbn.getKey() != null && !sbn.getKey().isEmpty()) p.sbnKey = sbn.getKey();
                                    return found;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
        }
        return fallback;
    }

    static void sendWithActionAsync(final Context c, final Notification.Action act, final Pending p,
                                    final String text, final SendCallback cb) {
        final Notification.Action liveAct = refreshLiveAction(p, act);
        if (liveAct == null || liveAct.actionIntent == null) {
            if (cb != null) cb.onComplete("chat notification expired");
            return;
        }
        RemoteInput[] ri = liveAct.getRemoteInputs();
        if (ri == null || ri.length == 0) {
            if (cb != null) cb.onComplete("quick reply unavailable");
            return;
        }
        boolean[] allowFree = new boolean[ri.length];
        boolean[] dataOnly = new boolean[ri.length];
        for (int idx = 0; idx < ri.length; idx++) {
            RemoteInput item = ri[idx];
            allowFree[idx] = item != null && item.getAllowFreeFormInput();
            dataOnly[idx] = item == null || item.isDataOnly();
        }
        int targetIdx = DraftLogic.selectFreeFormInputIndex(allowFree, dataOnly);
        if (targetIdx < 0 || ri[targetIdx] == null || ri[targetIdx].getResultKey() == null) {
            if (cb != null) cb.onComplete("quick reply unavailable");
            return;
        }
        RemoteInput targetRi = ri[targetIdx];

        Bundle b = new Bundle();
        b.putCharSequence(targetRi.getResultKey(), text);
        Intent i = new Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        RemoteInput.addResultsToIntent(new RemoteInput[]{targetRi}, i, b);
        if (Build.VERSION.SDK_INT >= 28) {
            RemoteInput.setResultsSource(i, RemoteInput.SOURCE_FREE_FORM_INPUT);
        }

        Bundle opts = null;
        if (Build.VERSION.SDK_INT >= 34) {
            opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle();
        }

        final AtomicBoolean settled = new AtomicBoolean(false);
        final Runnable[] timeoutHolder = new Runnable[1];
        timeoutHolder[0] = () -> {
            if (settled.compareAndSet(false, true) && cb != null) {
                cb.onComplete("WABOT_IPC_TIMEOUT: Android/OEM blocked background reply dispatch — allow Battery Unrestricted, Autostart & Background pop-ups");
            }
        };
        final PendingIntent.OnFinished onFinished = (pendingIntent, intent, resultCode, resultData, resultExtras) -> {
            MAIN.removeCallbacks(timeoutHolder[0]);
            if (settled.compareAndSet(false, true) && cb != null) {
                cb.onComplete(null);
            }
        };

        Context sendCtx = (c instanceof Activity) ? c : (activeInstance != null ? activeInstance : c);
        try {
            MAIN.postDelayed(timeoutHolder[0], SEND_TIMEOUT_MS);
            liveAct.actionIntent.send(sendCtx, 0, i, onFinished, MAIN, null, opts);
            if (p != null) {
                if (p.sentParts.size() > 30) p.sentParts.clear();
                p.sentParts.add(text);
                p.lastSentAt = System.currentTimeMillis();
            }
        } catch (PendingIntent.CanceledException e) {
            MAIN.removeCallbacks(timeoutHolder[0]);
            if (settled.compareAndSet(false, true) && cb != null) {
                cb.onComplete("WABOT_IPC_EXPIRED: chat notification expired");
            }
        } catch (SecurityException e) {
            MAIN.removeCallbacks(timeoutHolder[0]);
            Log.e("WaBot", "send blocked", e);
            if (settled.compareAndSet(false, true) && cb != null) {
                cb.onComplete("WABOT_IPC_EXPIRED: background permission blocked (" + e.getMessage() + ")");
            }
        } catch (Exception e) {
            MAIN.removeCallbacks(timeoutHolder[0]);
            Log.e("WaBot", "send failed", e);
            if (settled.compareAndSet(false, true) && cb != null) {
                cb.onComplete(e.getMessage() == null ? "chat notification expired" : e.getMessage());
            }
        }
    }

    /** Async multi-part burst sender; always invokes cb once settled, even if cancelled/expired mid-burst. */
    static void sendBurst(final Context c, final Notification.Action act, final Pending p, final int gen,
                          final List<String> parts, final BurstCallback cb) {
        if (parts == null || parts.isEmpty()) {
            if (cb != null) cb.onSettled(0, 0, "empty message");
            return;
        }
        sendPartRecursive(c, act, p, gen, parts, 0, 0, cb);
    }

    private static void sendPartRecursive(final Context c, final Notification.Action act, final Pending p,
                                          final int gen, final List<String> parts, final int index,
                                          final int sentSoFar, final BurstCallback cb) {
        if (p != null && gen >= 0 && p.gen != gen) {
            if (cb != null) cb.onSettled(sentSoFar, parts.size(), "superseded by newer message");
            return;
        }
        if (index > 0 && Prefs.paused(c)) {
            if (cb != null) cb.onSettled(sentSoFar, parts.size(), "paused mid-burst");
            return;
        }
        if (p != null) acquireOrRefreshWakeLock(c, p, "burst");
        final int total = parts.size();
        sendWithActionAsync(c, act, p, parts.get(index), err -> {
            if (err != null) {
                if (cb != null) cb.onSettled(sentSoFar, total, err);
                return;
            }
            final int nextSent = sentSoFar + 1;
            if (index + 1 >= total) {
                if (cb != null) cb.onSettled(nextSent, total, null);
                return;
            }
            long gap = Math.min(10_000L, 1500L + parts.get(index + 1).length() * 60L);
            MAIN.postDelayed(() -> sendPartRecursive(c, act, p, gen, parts, index + 1, nextSent, cb), gap);
        });
    }

    // ---- notifications & intents
    static Intent resolveOpenChatIntent(Context c, String rawPkg, String phone) {
        if (c == null) return null;
        PackageManager pm = c.getPackageManager();
        if (pm == null || rawPkg == null || rawPkg.isEmpty()) return null;
        boolean isWa = "com.whatsapp".equals(rawPkg) || "com.whatsapp.w4b".equals(rawPkg);
        if (isWa) {
            String url = DraftLogic.formatWaMeUrl(phone);
            if (url != null) {
                Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .setPackage(rawPkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (view.resolveActivity(pm) != null) return view;
            }
        }
        Intent launch = pm.getLaunchIntentForPackage(rawPkg);
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return launch;
        }
        return null;
    }

    private static PendingIntent tabIntent(Context c, int tabIndex, int reqCode) {
        Intent i = new Intent(c, MainActivity.class)
                .putExtra(MainActivity.EXTRA_TAB, tabIndex)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, reqCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void postQueueNotification(Context c, DraftLogic.Item item, boolean hasLiveAction) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        int nid = item.id.hashCode();
        int icon = UiKit.icon(c, "ic_wabot_notif");
        boolean isDraft = DraftLogic.KIND_DRAFT.equals(item.kind);

        String title = item.title.isEmpty() ? Prefs.appLabel(item.pkg) : item.title;
        String body = isDraft
                ? ("Draft: " + item.draft + "\n(they said: " + item.incoming + ")")
                : (humanReason(item.reason) + ": " + item.incoming
                + (item.draft.isEmpty() ? "" : "\nDraft: " + item.draft));

        Notification pub = new Notification.Builder(c, CHANNEL_GENERAL)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_email)
                .setColor(0xFF2563EB)
                .setContentTitle(isDraft ? "Draft ready" : "Message needs you")
                .setContentText("Tap to open CalmPing")
                .build();

        Notification.Builder nb = new Notification.Builder(c, CHANNEL_GENERAL)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_email)
                .setColor(isDraft ? 0xFF2563EB : UiKit.WARN)
                .setContentTitle(title)
                .setContentText(body)
                .setPublicVersion(pub)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(tabIntent(c, 0, nid))
                .setAutoCancel(true);

        if (isDraft) {
            nb.addAction(action(c, "Send", "send", item.id, item.contactId, false));
            nb.addAction(action(c, "Edit", "edit", item.id, item.contactId, true));
            nb.addAction(action(c, "Discard", "discard", item.id, item.contactId, false));
        } else {
            if (hasLiveAction) {
                nb.addAction(action(c, "Reply", "reply", item.id, item.contactId, true));
            }
            Intent openChat = resolveOpenChatIntent(c, item.pkg, item.phone);
            if (openChat != null) {
                PendingIntent openPi = PendingIntent.getActivity(c, (item.id + "|open").hashCode(), openChat,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                nb.addAction(new Notification.Action.Builder(null, "Open Chat", openPi).build());
            }
            nb.addAction(action(c, "Dismiss", "dismiss", item.id, item.contactId, false));
        }
        nm.notify(nid, nb.build());
    }

    static void postEscalationNotification(Context c, DraftLogic.Item item, boolean hasLiveAction) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        String channel = CHANNEL_URGENT;
        if (nm.isNotificationPolicyAccessGranted()) {
            NotificationChannel dnd = nm.getNotificationChannel(CHANNEL_URGENT_DND);
            if (dnd == null) {
                dnd = new NotificationChannel(CHANNEL_URGENT_DND, "Urgent Partner Alerts (Bypass DND)", NotificationManager.IMPORTANCE_HIGH);
                dnd.setBypassDnd(true);
                nm.createNotificationChannel(dnd);
            }
            channel = CHANNEL_URGENT_DND;
        }
        int nid = (item.contactId + "|escalate").hashCode();
        int icon = UiKit.icon(c, "ic_wabot_notif");

        Notification pub = new Notification.Builder(c, channel)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_alert)
                .setColor(UiKit.DANGER)
                .setContentTitle("Partner alert — tap to open")
                .setContentText("CalmPing paused AI for this chat")
                .build();

        Notification.Builder nb = new Notification.Builder(c, channel)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_alert)
                .setColor(UiKit.DANGER)
                .setContentTitle(item.title + " needs you now")
                .setContentText(item.incoming)
                .setPublicVersion(pub)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setStyle(new Notification.BigTextStyle().bigText(item.incoming + "\n\nAI replies paused for 30 min."))
                .setContentIntent(tabIntent(c, 0, nid))
                .setAutoCancel(true);

        if (hasLiveAction) {
            nb.addAction(action(c, "Reply", "reply", item.id, item.contactId, true));
        }
        Intent openChat = resolveOpenChatIntent(c, item.pkg, item.phone);
        if (openChat != null) {
            PendingIntent openPi = PendingIntent.getActivity(c, (item.id + "|open").hashCode(), openChat,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nb.addAction(new Notification.Action.Builder(null, "Open Chat", openPi).build());
        }
        nb.addAction(action(c, "Resume AI", "resume_ai", item.id, item.contactId, false));
        nm.notify(nid, nb.build());
    }

    private static void postAutoReplyNotification(Context c, String unifiedKey, String logName,
                                                  String incoming, String full) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        int nid = (unifiedKey + "|auto").hashCode();
        int icon = UiKit.icon(c, "ic_wabot_notif");

        Notification pub = new Notification.Builder(c, CHANNEL_AUTO)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_email)
                .setColor(0xFF2563EB)
                .setContentTitle("Auto-reply sent")
                .setContentText("Tap to open Activity")
                .build();

        // Auto-replies notification opens MainActivity Tab 4 (Activity & Data)
        Notification.Builder nb = new Notification.Builder(c, CHANNEL_AUTO)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_email)
                .setColor(0xFF2563EB)
                .setContentTitle(logName)
                .setContentText("Auto-replied: " + full)
                .setPublicVersion(pub)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setStyle(new Notification.BigTextStyle().bigText("Auto-replied: " + full + "\n(they said: " + incoming + ")"))
                .setContentIntent(tabIntent(c, 3, nid))
                .setAutoCancel(true);
        nb.addAction(action(c, "Pause all", "pause", unifiedKey, "", false));
        nm.notify(nid, nb.build());
    }

    private static void postSimpleAlert(Context c, String title, String body, int nid, String channel, int tabIdx) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        int icon = UiKit.icon(c, "ic_wabot_notif");
        Notification.Builder nb = new Notification.Builder(c, channel)
                .setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_dialog_alert)
                .setColor(UiKit.WARN)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(tabIntent(c, tabIdx, nid))
                .setAutoCancel(true);
        nm.notify(nid, nb.build());
    }

    private static Notification.Action action(Context c, String label, String op, String draftId,
                                              String contactId, boolean input) {
        Intent i = new Intent(c, SendReceiver.class)
                .setAction("wabot." + op)
                .setData(Uri.parse("wabot://" + op + "/" + Uri.encode(draftId)))
                .putExtra(SendReceiver.EXTRA_OP, op)
                .putExtra(SendReceiver.EXTRA_DRAFT_ID, draftId)
                .putExtra(SendReceiver.EXTRA_CONTACT_ID, contactId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (input ? (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0) : PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pi = PendingIntent.getBroadcast(c, (op + "|" + draftId).hashCode(), i, flags);
        Notification.Action.Builder b = new Notification.Action.Builder(null, label, pi);
        if (input) b.addRemoteInput(new RemoteInput.Builder("edit").setLabel("Reply").build());
        return b.build();
    }

    private static String humanReason(String reason) {
        if ("BLOCKED".equals(reason)) return "Confidential topic";
        if ("ALERT_ONLY".equals(reason)) return "Alert only";
        if ("RATE_LIMIT".equals(reason)) return "Rate limit";
        if ("SKIPPED".equals(reason)) return "Needs your reply";
        if ("ERROR".equals(reason)) return "Reply error";
        if ("ESCALATE".equals(reason)) return "Partner urgent alert";
        return "Needs you";
    }

    // ---- contacts & identity
    static String unifiedKey(String pkg, Prefs.Contact ct, String title) {
        String idPart = ct != null && !ct.id.isEmpty()
                ? ct.id
                : TextRules.cleanTitle(title).toLowerCase(Locale.ROOT);
        return Prefs.appKey(pkg) + "|" + idPart;
    }

    private static String fallbackCacheKey(String pkg, String title) {
        return Prefs.appKey(pkg) + "|" + TextRules.cleanTitle(title).toLowerCase(Locale.ROOT);
    }

    private Pending findPending(String uKey, String rawAliasKey) {
        Pending p = CACHE.get(uKey);
        if (p == null && rawAliasKey != null) p = CACHE.get(rawAliasKey);
        return p;
    }

    private void drop(String why) { Prefs.setTransientStr(this, "lastDrop", why); }

    static Prefs.Contact matchContact(Context c, String title) {
        Prefs.Contact ct = Prefs.find(c, title);
        if (ct != null || title == null || title.trim().isEmpty()) return ct;
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null;
        if (Prefs.looksLikePhone(title)) {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(title));
            try (Cursor cur = c.getContentResolver().query(uri,
                    new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
                while (cur != null && cur.moveToNext()) {
                    String dn = cur.getString(0);
                    if (dn != null) {
                        ct = Prefs.find(c, dn);
                        if (ct != null) return ct;
                    }
                }
            } catch (Exception ignored) { }
        } else {
            String clean = TextRules.cleanTitle(title);
            if (!clean.isEmpty()) {
                Uri uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(clean));
                try (Cursor cur = c.getContentResolver().query(uri,
                        new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                        null, null, null)) {
                    while (cur != null && cur.moveToNext()) {
                        String dn = TextRules.cleanTitle(cur.getString(0));
                        String num = cur.getString(1);
                        if (dn.equalsIgnoreCase(clean) && num != null) {
                            ct = Prefs.find(c, num);
                            if (ct != null) return ct;
                        }
                    }
                } catch (Exception ignored) { }
            }
        }
        return null;
    }

    private static String extractTitle(Bundle e, String pkg) {
        String title = TextRules.cleanTitle(s(e.getCharSequence(Notification.EXTRA_TITLE)));
        if (title.isEmpty() || title.equalsIgnoreCase(Prefs.appLabel(pkg))) {
            Parcelable[] msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (msgs != null && msgs.length > 0 && msgs[msgs.length - 1] instanceof Bundle) {
                Bundle last = (Bundle) msgs[msgs.length - 1];
                CharSequence sn = last.getCharSequence("sender");
                if (sn == null && Build.VERSION.SDK_INT >= 28) {
                    Object sp = last.get("sender_person");
                    if (sp instanceof Person) sn = ((Person) sp).getName();
                }
                String clean = TextRules.cleanTitle(s(sn));
                if (!clean.isEmpty()) return clean;
            }
        }
        return title;
    }

    private static Notification.Action replyAction(Notification n) {
        if (n == null) return null;
        if (Build.VERSION.SDK_INT >= 28 && n.actions != null) {
            for (Notification.Action a : n.actions) {
                if (a != null && a.getSemanticAction() == Notification.Action.SEMANTIC_ACTION_REPLY
                        && hasFreeFormRI(a)) return a;
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            Pair<RemoteInput, Notification.Action> pair = n.findRemoteInputActionPair(true);
            if (pair != null && pair.second != null && hasRI(pair.second)) return pair.second;
        }
        if (n.actions != null) {
            for (Notification.Action a : n.actions) if (a != null && hasFreeFormRI(a)) return a;
            for (Notification.Action a : n.actions) if (a != null && hasRI(a)) return a;
        }
        for (Notification.Action a : new Notification.WearableExtender(n).getActions()) {
            if (a != null && hasFreeFormRI(a)) return a;
        }
        for (Notification.Action a : new Notification.WearableExtender(n).getActions()) {
            if (a != null && hasRI(a)) return a;
        }
        return null;
    }

    private static boolean hasFreeFormRI(Notification.Action a) {
        if (a == null || a.actionIntent == null) return false;
        RemoteInput[] ris = a.getRemoteInputs();
        if (ris == null || ris.length == 0) return false;
        for (RemoteInput r : ris) {
            if (r != null && r.getAllowFreeFormInput() && !r.isDataOnly()) return true;
        }
        return false;
    }

    private static boolean hasRI(Notification.Action a) {
        return a != null && a.actionIntent != null
                && a.getRemoteInputs() != null && a.getRemoteInputs().length > 0;
    }
    private static String s(CharSequence c) { return c == null ? "" : c.toString().trim(); }
}
