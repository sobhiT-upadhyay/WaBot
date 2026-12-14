package com.sobhit.wabot;

import android.content.Context;
import android.net.Uri;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Stub for the lightweight cloud build: zero external native or AI libraries. */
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

    static final AtomicInteger waitingLiveReplies = new AtomicInteger(0);

    private LocalLlm() { }

    static boolean isSupported() { return false; }
    static boolean isReady(Context c) { return false; }
    static boolean isBusy() { return false; }
    static boolean isEngineContended() { return false; }
    static boolean isWarmedUp() { return false; }
    static boolean isHeavyModel(Context c) { return false; }
    static String busyStatus() { return ""; }
    static String warmupLabel() { return "Idle"; }
    static String fitBadgeText(Context c) { return ""; }
    static boolean isTightRamForAuto(Context c) { return false; }
    static void setListener(ProgressListener l) { }
    static String statusSummary(Context c) { return ""; }
    static String displayName(String fileName) { return ""; }
    static List<ModelInfo> listModels(Context c) { return Collections.emptyList(); }
    static boolean selectModel(Context c, String path) { return false; }
    static String presetUrl(int idx) { return ""; }
    static void warmupAsync(Context c) { }
    static void warmupAsync(Context c, boolean notifyErrors) { }
    static ReplyEngine.Result generate(Context c, String system, String user) throws Exception {
        return generate(c, system, user, 0.45f);
    }
    static ReplyEngine.Result generate(Context c, String system, String user, float temp) throws Exception {
        throw new IOException("Offline model not included in cloud build");
    }
    static void cancelImport() { }
    static void importFile(Context c, Uri uri) throws Exception { }
    static void deleteModel(Context c) { }
    static boolean deleteModel(Context c, String path) { return false; }
    static void close() { }
}
