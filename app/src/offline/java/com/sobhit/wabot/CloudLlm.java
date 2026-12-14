package com.sobhit.wabot;

import java.io.IOException;

/** Airgap stub for CalmPing Offline: zero network code compiled in. */
final class CloudLlm {
    private CloudLlm() { }

    static boolean isSupported() { return false; }

    static ReplyEngine.Result call(String p, String gk, String ck, String ok, String model,
                                   String system, String user) throws Exception {
        throw new IOException("Cloud AI is disabled in CalmPing Offline");
    }
}
