package com.sobhit.wabot;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Last few turns per contact, because a notification only ever shows the newest message. */
final class History {
    private History() { }
    private static final int MAX = 10;

    private static SharedPreferences sp(Context c) {
        SharedPreferences s = c.getSharedPreferences("hist", Context.MODE_PRIVATE);
        if (s.getInt("_v", 0) < 2) s.edit().clear().putInt("_v", 2).apply();
        return s;
    }

    static synchronized void add(Context c, String key, String who, String text) {
        String clean = TextRules.sanitizePromptText(text);
        if (clean.isEmpty() || TextRules.hasProfanity(clean)) return;
        try {
            JSONArray a = new JSONArray(sp(c).getString(key, "[]"));
            a.put(new JSONObject().put("w", who).put("t", clean));
            JSONArray out = new JSONArray();
            for (int i = Math.max(0, a.length() - MAX); i < a.length(); i++) out.put(a.get(i));
            sp(c).edit().putString(key, out.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static synchronized String recent(Context c, String key) {
        StringBuilder sb = new StringBuilder();
        try {
            JSONArray a = new JSONArray(sp(c).getString(key, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String t = TextRules.sanitizePromptText(o.optString("t", ""));
                if (t.isEmpty() || TextRules.media(t) || TextRules.sensitive(t, null) || TextRules.hasProfanity(t)) continue;
                sb.append("me".equals(o.optString("w")) ? "Me: " : "Them: ").append(t).append("\n");
            }
        } catch (JSONException ignored) { }
        return sb.toString().trim();
    }

    static synchronized String lastMe(Context c, String key) {
        if (key == null || key.isEmpty()) return "";
        try {
            JSONArray a = new JSONArray(sp(c).getString(key, "[]"));
            for (int i = a.length() - 1; i >= 0; i--) {
                JSONObject o = a.getJSONObject(i);
                if ("me".equals(o.optString("w"))) return TextRules.sanitizePromptText(o.optString("t", ""));
            }
        } catch (JSONException ignored) { }
        return "";
    }

    static synchronized void clear(Context c) {
        c.getSharedPreferences("hist", Context.MODE_PRIVATE).edit().clear().putInt("_v", 2).apply();
    }
}
