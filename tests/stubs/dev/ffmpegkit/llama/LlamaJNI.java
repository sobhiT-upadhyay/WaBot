package dev.ffmpegkit.llama;

/**
 * Pure-JVM compile & test stub matching dev.ffmpegkit-maintained:llama-android:0.1.1
 * so offline flavor compiles cleanly under tests/run_tests.ps1 & tests/run_tests.sh.
 */
public final class LlamaJNI {
    public static final LlamaJNI INSTANCE = new LlamaJNI();

    private LlamaJNI() { }

    public long nativeLoadModel(String path, int ctxSize, int threads, int gpuLayers) {
        return 0L;
    }

    public void nativeReleaseModel(long handle) {
    }

    public String nativeComplete(long handle, String prompt, String systemPrompt,
                                 int maxTokens, float temperature, float topP,
                                 int topK, int seed) {
        return "";
    }

    public float[] nativeEmbed(long handle, String text) {
        return new float[0];
    }

    public String nativeGetSystemInfo() {
        return "jvm-stub";
    }
}

