package com.sobhit.wabot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Restores NotificationListenerService binding and optional remoteMessaging foreground
 * service after device reboot, app update, or aggressive OEM task-swipe removal.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String act = intent.getAction();
        boolean isBoot = Intent.ACTION_BOOT_COMPLETED.equals(act);
        boolean isReplace = Intent.ACTION_MY_PACKAGE_REPLACED.equals(act);
        boolean isRebindCheck = WaListenerService.ACTION_REBIND_CHECK.equals(act);
        if (!isBoot && !isReplace && !isRebindCheck) return;
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        Prefs.ensureFgsDefaultMigrated(app);
        if (!WaListenerService.hasNotificationAccess(app)) return;
        if (isBoot || isReplace || !WaListenerService.alive) {
            WaListenerService.requestRebindSafe(app);
        }
        if (Prefs.keepListenerActive(app) && !WaListenerService.fgsActive) {
            WaListenerService.startFgs(app);
        }
    }
}
