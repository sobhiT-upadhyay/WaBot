package com.sobhit.wabot;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.CalendarContract;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Reads the phone calendar (no accounts or OAuth) and reports only "busy until HH:mm", never event titles. */
final class CalendarStatus {
    private CalendarStatus() { }

    static long activeBusyEndMs(Context c) {
        if (c.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return 0L;
        long now = System.currentTimeMillis(), end = 0L;
        try (Cursor cur = CalendarContract.Instances.query(c.getContentResolver(),
                new String[]{CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY}, now, now + 1)) {
            while (cur != null && cur.moveToNext()) {
                if (cur.getInt(1) == 1) continue;                 // ignore all-day events
                end = Math.max(end, cur.getLong(0));
            }
        } catch (Exception e) { return 0L; }
        return end > now ? end : 0L;
    }

    static String busyUntilHHmm(Context c) {
        long end = activeBusyEndMs(c);
        return end <= 0 ? "" : new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(end));
    }

    static String describe(Context c) {
        String hhmm = busyUntilHHmm(c);
        return hhmm.isEmpty() ? "" : "Busy in a calendar event until " + hhmm + " (do not mention details).";
    }
}
