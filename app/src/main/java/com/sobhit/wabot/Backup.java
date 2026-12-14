package com.sobhit.wabot;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Passphrase-encrypted (PBKDF2 + AES-256-GCM) export/restore of durable settings & learned pairs.
 * API keys, ephemeral queues, live escalation/busy state, and offline .gguf models are excluded.
 */
final class Backup {
    private Backup() { }
    private static final byte[] MAGIC = "WABK1".getBytes(StandardCharsets.US_ASCII);
    private static final String[] FILES = {"learned.jsonl", "imported.jsonl"};
    static final int MAX_BACKUP_BYTES = 25 * 1024 * 1024; // 25 MB OOM defense on restore

    /** Shared exclusion rule enforced on both export and restore. */
    static boolean isExcludedKey(String k) {
        if (k == null || k.isEmpty()) return true;
        if (k.startsWith("sec_") || k.startsWith("u_") || k.startsWith("contactEscalatedUntil_")) return true;
        return "hb".equals(k)
                || "listenerUp".equals(k)
                || "snooze".equals(k)
                || "pausedUntil".equals(k)
                || "lastDrop".equals(k)
                || "busyReason".equals(k)
                || "busyStartedAt".equals(k)
                || "busyUntil".equals(k)
                || "escalationWindows".equals(k)
                || "lastOutcomes".equals(k)
                || "draftRev".equals(k)
                || "fgsErr".equals(k)
                || "localModelPath".equals(k);
    }

    private static SecretKeySpec derive(String pass, byte[] salt) throws Exception {
        char[] chars = pass.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, salt, 120000, 256);
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return new SecretKeySpec(f.generateSecret(spec).getEncoded(), "AES");
        } finally {
            Arrays.fill(chars, '\0');
            spec.clearPassword();
        }
    }

    static byte[] encrypt(byte[] plain, String pass) throws Exception {
        SecureRandom r = new SecureRandom();
        byte[] salt = new byte[16], iv = new byte[12];
        r.nextBytes(salt); r.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, derive(pass, salt), new GCMParameterSpec(128, iv));
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(MAGIC); o.write(salt); o.write(iv); o.write(c.doFinal(plain));
        return o.toByteArray();
    }

    static byte[] decrypt(byte[] blob, String pass) throws Exception {
        if (blob == null) throw new IOException("WABOT_BACKUP_CORRUPT: empty backup");
        if (blob.length > MAX_BACKUP_BYTES) throw new IOException("WABOT_BACKUP_CORRUPT: backup exceeds 25 MB limit");
        int h = MAGIC.length;
        if (blob.length < h + 28) throw new IOException("WABOT_BACKUP_CORRUPT: not a CalmPing backup");
        for (int i = 0; i < h; i++) if (blob[i] != MAGIC[i]) throw new IOException("WABOT_BACKUP_CORRUPT: invalid header");
        byte[] salt = new byte[16], iv = new byte[12];
        System.arraycopy(blob, h, salt, 0, 16);
        System.arraycopy(blob, h + 16, iv, 0, 12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, derive(pass, salt), new GCMParameterSpec(128, iv));
        try {
            return c.doFinal(blob, h + 28, blob.length - h - 28);
        } catch (AEADBadTagException bad) {
            throw new IOException("WABOT_BACKUP_BAD_PASSPHRASE: incorrect passphrase or corrupted backup file", bad);
        }
    }

    static byte[] readBounded(InputStream in) throws IOException {
        if (in == null) throw new IOException("WABOT_BACKUP_IO: could not open backup stream");
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > MAX_BACKUP_BYTES) throw new IOException("WABOT_BACKUP_CORRUPT: backup exceeds 25 MB limit");
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    static byte[] export(Context ctx, String pass) throws Exception {
        JSONArray prefs = new JSONArray();
        for (Map.Entry<String, ?> e : Prefs.sp(ctx).getAll().entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (isExcludedKey(k)) continue;
            String t = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Long ? "l" : v instanceof String ? "s" : null;
            if (t != null) prefs.put(new JSONObject().put("k", k).put("t", t).put("v", v));
        }
        JSONObject files = new JSONObject();
        for (String n : FILES) {
            File f = new File(ctx.getFilesDir(), n);
            if (!f.exists()) continue;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) sb.append(l).append('\n');
            }
            files.put(n, sb.toString());
        }
        JSONObject root = new JSONObject().put("v", 2).put("prefs", prefs).put("files", files);
        return encrypt(root.toString().getBytes(StandardCharsets.UTF_8), pass);
    }

    static void restore(Context ctx, byte[] blob, String pass) throws Exception {
        JSONObject root;
        try {
            root = new JSONObject(new String(decrypt(blob, pass), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw e;
        } catch (JSONException e) {
            throw new IOException("WABOT_BACKUP_CORRUPT: malformed backup payload", e);
        }
        JSONArray prefs = root.optJSONArray("prefs");
        JSONObject files = root.optJSONObject("files");
        if (prefs == null || files == null) {
            throw new IOException("WABOT_BACKUP_CORRUPT: missing prefs or files section");
        }

        // 1. Validate & stage sanitized JSONL files to .tmp before committing any state.
        File dir = ctx.getFilesDir();
        File[] staged = new File[FILES.length];
        boolean[] present = new boolean[FILES.length];
        try {
            for (int i = 0; i < FILES.length; i++) {
                String n = FILES[i];
                if (!files.has(n)) continue;
                present[i] = true;
                String sanitized = sanitizeJsonl(files.optString(n, ""));
                File tmp = new File(dir, n + ".restore.tmp");
                try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                    w.write(sanitized);
                }
                staged[i] = tmp;
            }
            // Swap staged files atomically
            for (int i = 0; i < FILES.length; i++) {
                File target = new File(dir, FILES[i]);
                if (!present[i]) {
                    target.delete();
                } else if (staged[i] != null) {
                    if (target.exists()) target.delete();
                    if (!staged[i].renameTo(target)) {
                        throw new IOException("WABOT_BACKUP_IO: could not write " + FILES[i]);
                    }
                    staged[i] = null;
                }
            }

            // 2. Commit restored Prefs atomically after JSONL swap succeeds
            SharedPreferences.Editor ed = Prefs.sp(ctx).edit();
            for (int i = 0; i < prefs.length(); i++) {
                JSONObject o = prefs.optJSONObject(i);
                if (o == null) continue;
                String k = o.optString("k", "");
                if (isExcludedKey(k)) continue;
                switch (o.optString("t", "s")) {
                    case "b": ed.putBoolean(k, o.optBoolean("v")); break;
                    case "i": ed.putInt(k, o.optInt("v")); break;
                    case "l": ed.putLong(k, o.optLong("v")); break;
                    default: ed.putString(k, o.optString("v", ""));
                }
            }
            ed.remove("pausedUntil");
            if (!ed.commit()) throw new IOException("WABOT_BACKUP_IO: preferences commit failed");
            ReplyEngine.reset();
        } finally {
            for (File tmp : staged) if (tmp != null && tmp.exists()) tmp.delete();
        }
    }

    private static String sanitizeJsonl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            try {
                JSONObject o = new JSONObject(trimmed);
                String in = TextRules.sanitizePromptText(o.optString("incoming", o.optString("i", "")));
                String rep = TextRules.sanitizePromptText(o.optString("r", ""));
                if (rep.isEmpty() && o.optJSONArray("reply") != null) {
                    JSONArray ra = o.optJSONArray("reply");
                    StringBuilder sb = new StringBuilder();
                    for (int j = 0; j < ra.length(); j++) {
                        if (j > 0) sb.append('\n');
                        sb.append(ra.optString(j, ""));
                    }
                    rep = TextRules.sanitizePromptText(sb.toString());
                }
                boolean neg = o.optBoolean("n", false);
                String tier = ReplyStore.normalizeTier(o.optString("tier", ""));
                if (!ReplyStore.isValidPair(in, rep)) continue;
                out.append(new JSONObject().put("i", in).put("r", rep).put("n", neg).put("tier", tier).toString())
                        .append('\n');
            } catch (JSONException ignored) { }
        }
        return out.toString();
    }
}
