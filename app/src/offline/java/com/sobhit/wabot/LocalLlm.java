package com.sobhit.wabot;

import android.app.ActivityManager;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;
import dev.ffmpegkit.llama.LlamaJNI;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Airgapped on-device GGUF inference + local file manager (zero java.net usage, zero INTERNET permission).
 * All native handle lifecycle calls serialize strictly under fair ENGINE_LOCK with live-reply priority.
 */
final class LocalLlm {
    interface ProgressListener { void onProgress(String status); }

    static final class ModelInfo {
        final String path, name;
        final long sizeMb;
        final boolean active, heavy;

        ModelInfo(String path, String name, long sizeMb, boolean active, boolean heavy) {
            this.path = path;
            this.name = name;
            this.sizeMb = sizeMb;
            this.active = active;
            this.heavy = heavy;
        }
    }

    private static final String[] PRESET_URLS = {
            "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf?download=true",
            "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf?download=true",
            "https://huggingface.co/Jackrong/GPT-5-Distill-llama3.2-3B-Instruct-GGUF/resolve/main/GPT-5-Distill-llama3.2-3B-Instruct-Q4_K_M.gguf?download=true"
    };

    private static final int MAX_TOKENS = 128;
    private static final ReentrantLock ENGINE_LOCK = new ReentrantLock(true);
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    static final AtomicInteger waitingLiveReplies = new AtomicInteger(0);

    private static volatile ProgressListener listener;
    private static volatile String busyStatus = "";
    private static volatile String warmupLabel = "Idle";
    private static volatile String oomBlockedPath = "";
    private static volatile boolean cancelRequested = false;
    private static volatile long handle = 0;
    private static volatile String loadedPath = "";

    private LocalLlm() { }

    static boolean isSupported() { return true; }
    static boolean isBusy() { return BUSY.get(); }
    static boolean isEngineContended() { return waitingLiveReplies.get() > 0 || ENGINE_LOCK.isLocked(); }
    static boolean isWarmedUp() { return handle != 0; }
    static String busyStatus() { return busyStatus; }
    static String warmupLabel() { return handle != 0 ? "Loaded" : warmupLabel; }
    static void setListener(ProgressListener l) { listener = l; }
    static String presetUrl(int idx) { return idx >= 0 && idx < PRESET_URLS.length ? PRESET_URLS[idx] : ""; }
    static void cancelImport() { cancelRequested = true; }

    static String displayName(String fileName) {
        if (fileName == null || fileName.trim().isEmpty()) return "Offline model";
        String base = fileName.trim();
        String lo = base.toLowerCase(Locale.ROOT);
        if (lo.contains("gpt") && lo.contains("oss")) return "GPT-OSS";
        if (lo.contains("gpt") && lo.contains("3b")) return "GPT 3B";
        if (lo.contains("qwen") && lo.contains("0.5b")) return "Qwen 0.5B";
        if (lo.contains("qwen") && lo.contains("1.5b")) return "Qwen 1.5B";
        if (lo.contains("qwen") && lo.contains("3b")) return "Qwen 3B";
        if (lo.endsWith(".gguf")) base = base.substring(0, base.length() - 5);
        base = base.replaceAll("(?i)[-_]q[0-9]_[a-z0-9_]+$", "")
                .replaceAll("(?i)[-_]instruct$", "");
        return TextRules.clip(base, 22);
    }

    private static File modelsDir(Context c) {
        File d = new File(c.getFilesDir(), "models");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File modelFile(Context c) {
        String p = Prefs.localModelPath(c);
        if (!p.isEmpty()) {
            File f = new File(p);
            if (f.isFile() && f.length() > 1_000_000L) return f;
        }
        File[] list = modelsDir(c).listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".gguf"));
        if (list != null && list.length > 0) {
            Arrays.sort(list, Comparator.comparingLong(File::length).thenComparing(File::getName));
            for (File f : list) {
                if (f.isFile() && f.length() > 1_000_000L) {
                    Prefs.setLocalModelPath(c, f.getAbsolutePath());
                    return f;
                }
            }
        }
        return null;
    }

    static List<ModelInfo> listModels(Context c) {
        List<ModelInfo> out = new ArrayList<>();
        File[] list = modelsDir(c).listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".gguf"));
        if (list == null || list.length == 0) return out;
        File active = modelFile(c);
        String activePath = active == null ? "" : active.getAbsolutePath();
        long ramMb = totalRamMb(c);
        Arrays.sort(list, Comparator.comparingLong(File::length).thenComparing(File::getName));
        for (File f : list) {
            if (!f.isFile() || f.length() <= 1_000_000L) continue;
            long sizeMb = Math.max(1L, f.length() / (1024L * 1024L));
            out.add(new ModelInfo(f.getAbsolutePath(), f.getName(), sizeMb,
                    f.getAbsolutePath().equals(activePath), isHeavySizeMb(sizeMb, ramMb)));
        }
        return out;
    }

    static boolean selectModel(Context c, String path) {
        if (BUSY.get() || path == null || path.trim().isEmpty()) return false;
        File dir = modelsDir(c);
        File target = new File(path);
        if (!target.isFile() || target.length() <= 1_000_000L) return false;
        File parent = target.getParentFile();
        if (parent == null || !parent.getAbsolutePath().equals(dir.getAbsolutePath())) return false;
        if (!target.getName().toLowerCase(Locale.ROOT).endsWith(".gguf")) return false;
        ENGINE_LOCK.lock();
        try {
            if (!target.getAbsolutePath().equals(loadedPath)) {
                closeLocked();
            }
            oomBlockedPath = "";
            Prefs.setLocalModelPath(c, target.getAbsolutePath());
        } finally {
            ENGINE_LOCK.unlock();
        }
        warmupAsync(c, true);
        return true;
    }

    static boolean isReady(Context c) { return modelFile(c) != null; }

    static long totalRamMb(Context c) {
        try {
            ActivityManager am = c.getSystemService(ActivityManager.class);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem > 0) return mi.totalMem / (1024L * 1024L);
            }
        } catch (Exception ignored) { }
        return 4096L;
    }

    /** Classifies context window against Linux kernel-reported totalMem (carveout-adjusted). */
    static int recommendedCtxSize(Context c) {
        long ramMb = totalRamMb(c);
        if (ramMb < 4915L) return 1024;
        if (ramMb < 6963L) return 1536;
        return 2048;
    }

    static boolean isTightRamForAuto(Context c) {
        File f = modelFile(c);
        long sizeMb = f == null ? 0 : f.length() / (1024L * 1024L);
        return totalRamMb(c) < 4915L || sizeMb > 800L;
    }

    private static boolean isHeavySizeMb(long sizeMb, long ramMb) {
        return (sizeMb > 2500L && ramMb < 9216L) || (sizeMb > 800L && ramMb < 6963L);
    }

    static boolean isHeavyModel(Context c) {
        File f = modelFile(c);
        long sizeMb = f == null ? 0 : f.length() / (1024L * 1024L);
        return isHeavySizeMb(sizeMb, totalRamMb(c));
    }

    static String fitBadgeText(Context c) {
        File f = modelFile(c);
        if (f == null) {
            long freeMb = modelsDir(c).getFreeSpace() / (1024L * 1024L);
            return freeMb < 600L ? "Low storage (" + freeMb + " MB free)" : "No model";
        }
        long sizeMb = Math.max(1L, f.length() / (1024L * 1024L));
        String label = displayName(f.getName());
        if (isHeavyModel(c)) {
            return sizeMb > 1500L
                    ? "Heavy (" + label + " · 8 GB+ RAM)"
                    : "Large (" + label + " · Use Draft)";
        }
        if (totalRamMb(c) < 4915L) return "Recommended (" + label + ")";
        return "Ready (" + label + ")";
    }

    static String statusSummary(Context c) {
        File f = modelFile(c);
        if (f == null) return "No offline .gguf model loaded";
        long mb = Math.max(1, f.length() / (1024L * 1024L));
        return f.getName() + " · " + mb + " MB · ctx " + recommendedCtxSize(c);
    }

    static void warmupAsync(Context c) {
        warmupAsync(c, false);
    }

    static void warmupAsync(Context c, boolean notifyErrors) {
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            if (waitingLiveReplies.get() > 0) return;
            File f = modelFile(app);
            if (f == null) return;
            String path = f.getAbsolutePath();
            if (handle != 0 && path.equals(loadedPath)) {
                notifyListenerOnly("WARMUP_DONE");
                return;
            }
            if (!ENGINE_LOCK.tryLock()) return;
            try {
                if (waitingLiveReplies.get() > 0) return;
                if (notifyErrors && path.equals(oomBlockedPath)) {
                    oomBlockedPath = "";
                } else if (path.equals(oomBlockedPath)) {
                    return;
                }
                warmupLabel = "Loading...";
                notifyListenerOnly("WARMUP_START");
                ensureLoadedLocked(app, f);
                warmupLabel = "Loaded";
                notifyListenerOnly("WARMUP_DONE");
            } catch (OutOfMemoryError oom) {
                oomBlockedPath = path;
                closeLocked();
                notifyListenerOnly(notifyErrors
                        ? ("ERR:Not enough RAM to load " + displayName(f.getName()) + " — try Qwen 0.5B or Draft mode")
                        : "WARMUP_DONE");
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? "Could not load offline model" : t.getMessage();
                if (t instanceof IOException && msg.contains("WABOT_LOCAL_OOM")) {
                    oomBlockedPath = path;
                }
                closeLocked();
                notifyListenerOnly(notifyErrors ? ("ERR:" + msg) : "WARMUP_DONE");
            } finally {
                ENGINE_LOCK.unlock();
            }
        }, "wabot-warmup").start();
    }

    static ReplyEngine.Result generate(Context c, String system, String user) throws Exception {
        return generate(c, system, user, 0.45f);
    }

    static ReplyEngine.Result generate(Context c, String system, String user, float temp) throws Exception {
        File f = modelFile(c);
        if (f == null) throw new IOException("No offline .gguf model loaded. Pick one in CalmPing Offline first.");
        String path = f.getAbsolutePath();
        if (path.equals(oomBlockedPath)) {
            throw new IOException("WABOT_LOCAL_OOM: " + f.getName() + " previously ran out of memory — select another model or Warm up");
        }
        ENGINE_LOCK.lock();
        try {
            ensureLoadedLocked(c, f);
            String raw = LlamaJNI.INSTANCE.nativeComplete(handle, user, system, MAX_TOKENS, temp, 0.85f, 30, -1);
            if (raw == null || raw.trim().isEmpty()) {
                throw new IOException("WABOT_LLM_EMPTY_RESPONSE: Empty response from offline model");
            }
            JSONObject o = new JSONObject(raw);
            if (o.has("error")) {
                String err = o.optString("error", "Offline inference failed");
                if (err.contains("context") || err.contains("decode")) closeLocked();
                throw new IOException(err);
            }
            ReplyEngine.Result r = new ReplyEngine.Result();
            String txt = o.optString("text", "").trim();
            if (txt.isEmpty()) throw new IOException("WABOT_LLM_EMPTY_RESPONSE: Empty text from offline model");
            r.text = txt;
            r.in = o.optInt("promptTokens", 0);
            r.out = o.optInt("tokensGenerated", 0);
            warmupLabel = "Loaded";
            return r;
        } catch (JSONException je) {
            throw new IOException("WABOT_LLM_EMPTY_RESPONSE: Invalid output from offline model", je);
        } catch (OutOfMemoryError oom) {
            oomBlockedPath = path;
            closeLocked();
            throw new IOException("WABOT_LOCAL_OOM: Not enough RAM to run " + f.getName() + " — switch to Qwen 0.5B or Draft mode", oom);
        } catch (UnsatisfiedLinkError e) {
            throw new IOException("64-bit ARM64 device required for on-device AI", e);
        } finally {
            ENGINE_LOCK.unlock();
        }
    }

    private static void ensureLoadedLocked(Context c, File f) throws IOException {
        String path = f.getAbsolutePath();
        if (handle != 0 && path.equals(loadedPath)) return;
        closeLocked();
        int ctxSize = recommendedCtxSize(c);
        int threads = Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
        long h = LlamaJNI.INSTANCE.nativeLoadModel(path, ctxSize, threads, 0);
        if (h == 0) {
            throw new IOException("WABOT_LOCAL_OOM: Failed to load " + f.getName() + " (low RAM or invalid GGUF)");
        }
        handle = h;
        loadedPath = path;
    }

    static void importFile(Context c, Uri uri) throws Exception {
        if (!BUSY.compareAndSet(false, true)) throw new IOException("Model import already in progress");
        Context app = c.getApplicationContext();
        cancelRequested = false;
        File dir = modelsDir(app);
        File tmp = null;
        boolean imported = false;
        try {
            Meta meta = queryMeta(app, uri);
            String name = meta.name.isEmpty() ? "custom-model.gguf" : meta.name;
            if (!name.toLowerCase(Locale.ROOT).endsWith(".gguf")) name = name + ".gguf";
            name = name.replaceAll("[^A-Za-z0-9._-]", "_");
            if (meta.size > 0 && dir.getFreeSpace() < meta.size + 100_000_000L) {
                long needMb = (meta.size + 100_000_000L) / (1024L * 1024L);
                throw new IOException("Need ~" + needMb + " MB free storage to import " + name);
            }
            tmp = new File(dir, name + ".tmp");
            if (tmp.exists()) tmp.delete();
            notifyProgress("Checking " + name + "...");
            try (InputStream raw = app.getContentResolver().openInputStream(uri)) {
                if (raw == null) throw new IOException("Could not open selected file");
                byte[] magic = new byte[4];
                int h = 0;
                while (h < 4) {
                    int k = raw.read(magic, h, 4 - h);
                    if (k <= 0) break;
                    h += k;
                }
                if (h < 4 || magic[0] != 'G' || magic[1] != 'G' || magic[2] != 'U' || magic[3] != 'F') {
                    throw new IOException("Selected file is not a valid .gguf model");
                }
                notifyProgress("Importing " + name + "...");
                try (InputStream in = new BufferedInputStream(raw, 65536);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), 65536)) {
                    out.write(magic, 0, 4);
                    byte[] buf = new byte[32768];
                    long copied = 4;
                    int lastPct = -1;
                    long lastMbBucket = -1;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelRequested) throw new InterruptedIOException("Import cancelled");
                        out.write(buf, 0, n);
                        copied += n;
                        if (meta.size > 0) {
                            int pct = (int) Math.min(99, (copied * 100L) / meta.size);
                            if (pct != lastPct) {
                                lastPct = pct;
                                notifyProgress("Importing " + (copied / (1024L * 1024L)) + " / "
                                        + (meta.size / (1024L * 1024L)) + " MB (" + pct + "%)");
                            }
                        } else {
                            long mbBucket = copied / (10L * 1024L * 1024L);
                            if (mbBucket != lastMbBucket) {
                                lastMbBucket = mbBucket;
                                notifyProgress("Importing " + (copied / (1024L * 1024L)) + " MB...");
                            }
                        }
                    }
                    if (copied < 1_000_000L) throw new IOException("File is too small to be a GGUF model");
                }
            }
            swapActiveModel(app, tmp, new File(dir, name));
            oomBlockedPath = "";
            imported = true;
        } catch (Exception e) {
            if (tmp != null && tmp.exists()) tmp.delete();
            throw e;
        } finally {
            busyStatus = "";
            BUSY.set(false);
        }
        if (imported) warmupAsync(app, true);
    }

    static void deleteModel(Context c) {
        deleteModel(c, null);
    }

    static boolean deleteModel(Context c, String targetPath) {
        if (BUSY.get()) return false;
        ENGINE_LOCK.lock();
        try {
            File f = (targetPath != null && !targetPath.isEmpty()) ? new File(targetPath) : modelFile(c);
            if (f == null) {
                Prefs.setLocalModelPath(c, "");
                return false;
            }
            String delPath = f.getAbsolutePath();
            if (delPath.equals(loadedPath)) closeLocked();
            if (delPath.equals(oomBlockedPath)) oomBlockedPath = "";
            boolean deleted = !f.exists() || f.delete();
            File[] leftovers = modelsDir(c).listFiles((d, n) -> n.endsWith(".tmp"));
            if (leftovers != null) for (File t : leftovers) t.delete();
            if (delPath.equals(Prefs.localModelPath(c)) || targetPath == null) {
                Prefs.setLocalModelPath(c, "");
                if (modelFile(c) == null) Prefs.setLocalModelPath(c, "");
            }
            return deleted;
        } finally {
            ENGINE_LOCK.unlock();
        }
    }

    static void close() {
        ENGINE_LOCK.lock();
        try {
            closeLocked();
        } finally {
            ENGINE_LOCK.unlock();
        }
    }

    private static void closeLocked() {
        if (handle != 0) {
            try { LlamaJNI.INSTANCE.nativeReleaseModel(handle); } catch (Throwable e) { Log.w("WaBot", "release", e); }
            handle = 0;
        }
        loadedPath = "";
        warmupLabel = "Idle";
    }

    private static void notifyProgress(String status) {
        busyStatus = status;
        notifyListenerOnly(status);
    }

    private static void notifyListenerOnly(String status) {
        ProgressListener l = listener;
        if (l != null) l.onProgress(status);
    }

    private static void swapActiveModel(Context c, File tmp, File target) throws IOException {
        ENGINE_LOCK.lock();
        try {
            closeLocked();
            if (target.exists() && !target.delete()) {
                throw new IOException("Could not replace existing model file");
            }
            if (!tmp.renameTo(target)) throw new IOException("Could not save model file");
            Prefs.setLocalModelPath(c, target.getAbsolutePath());
        } finally {
            ENGINE_LOCK.unlock();
        }
    }

    private static class Meta { String name = ""; long size = -1; }

    private static Meta queryMeta(Context c, Uri uri) {
        Meta m = new Meta();
        try (Cursor cur = c.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String n = cur.getString(0);
                if (n != null && !n.trim().isEmpty()) m.name = n.trim();
                if (!cur.isNull(1)) m.size = cur.getLong(1);
            }
        } catch (Exception ignored) { }
        return m;
    }
}
