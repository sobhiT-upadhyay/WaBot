package com.sobhit.wabot;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Cloud LLM HTTP client used only in the cloud flavor. */
final class CloudLlm {
    private CloudLlm() { }

    static boolean isSupported() { return true; }

    static ReplyEngine.Result call(String p, String gk, String ck, String ok, String model,
                                   String system, String user) throws Exception {
        String chosen = (model == null || model.trim().isEmpty())
                ? Prefs.defaultModelForProvider(p)
                : model.trim();
        return "claude".equals(p) ? callClaude(ck, chosen, system, user)
                : "openai".equals(p) ? callOpenAi(ok, chosen, system, user)
                : callGemini(gk, chosen, system, user);
    }

    private static ReplyEngine.Result callGemini(String key, String model, String system, String user) throws Exception {
        JSONObject genCfg = new JSONObject().put("maxOutputTokens", 200);
        if (model.startsWith("gemini-2.")) {
            genCfg.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
        } else if (model.startsWith("gemini-3.")) {
            genCfg.put("thinkingConfig", new JSONObject().put("thinkingLevel", "MINIMAL"));
        }
        JSONObject body = new JSONObject()
                .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))))
                .put("contents", new JSONArray().put(new JSONObject().put("role", "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", user)))))
                .put("generationConfig", genCfg);
        String resp = post("gemini", model,
                "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent",
                new String[][]{{"x-goog-api-key", key}, {"content-type", "application/json"}}, body.toString());
        JSONObject root = new JSONObject(resp);
        ReplyEngine.Result r = new ReplyEngine.Result();
        JSONObject um = root.optJSONObject("usageMetadata");
        if (um != null) { r.in = um.optInt("promptTokenCount"); r.out = um.optInt("candidatesTokenCount"); }
        JSONArray cands = root.optJSONArray("candidates");
        JSONObject content = cands == null || cands.length() == 0 ? null : cands.getJSONObject(0).optJSONObject("content");
        JSONArray parts = content == null ? null : content.optJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        if (parts != null) {
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null || part.optBoolean("thought", false)) continue;
                sb.append(part.optString("text", ""));
            }
        }
        String txt = sb.toString();
        if (txt.trim().isEmpty()) {
            throw new IOException("WABOT_LLM_EMPTY_RESPONSE: Gemini returned empty text for " + model);
        }
        r.text = txt;
        return r;
    }

    private static ReplyEngine.Result callClaude(String key, String model, String system, String user) throws Exception {
        // Sampling parameters omitted intentionally so Claude 4.7+/5.x models accept the request cleanly.
        JSONObject body = new JSONObject().put("model", model).put("max_tokens", 200).put("system", system)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", user)));
        String resp = post("claude", model, "https://api.anthropic.com/v1/messages",
                new String[][]{{"x-api-key", key}, {"anthropic-version", "2023-06-01"}, {"content-type", "application/json"}},
                body.toString());
        JSONObject root = new JSONObject(resp);
        ReplyEngine.Result r = new ReplyEngine.Result();
        JSONObject u = root.optJSONObject("usage");
        if (u != null) { r.in = u.optInt("input_tokens"); r.out = u.optInt("output_tokens"); }
        JSONArray content = root.optJSONArray("content");
        StringBuilder sb = new StringBuilder();
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject block = content.optJSONObject(i);
                if (block == null) continue;
                String type = block.optString("type", "");
                if (type.isEmpty() || "text".equals(type)) {
                    String bt = block.optString("text", "");
                    if (!bt.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(bt);
                    }
                }
            }
        }
        String txt = sb.toString();
        if (txt.trim().isEmpty()) {
            throw new IOException("WABOT_LLM_EMPTY_RESPONSE: Claude returned empty text for " + model);
        }
        r.text = txt;
        return r;
    }

    private static ReplyEngine.Result callOpenAi(String key, String model, String system, String user) throws Exception {
        JSONObject body = new JSONObject()
                .put("model", model)
                .put("max_completion_tokens", 500)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", system))
                        .put(new JSONObject().put("role", "user").put("content", user)));
        String lo = model.toLowerCase(java.util.Locale.ROOT);
        if (lo.startsWith("gpt-5")) {
            body.put("reasoning_effort", "minimal");
        } else if (lo.startsWith("o1") || lo.startsWith("o3") || lo.startsWith("o4")) {
            body.put("reasoning_effort", "low");
        }
        String resp = post("openai", model, "https://api.openai.com/v1/chat/completions",
                new String[][]{{"Authorization", "Bearer " + key}, {"content-type", "application/json"}},
                body.toString());
        JSONObject root = new JSONObject(resp);
        ReplyEngine.Result r = new ReplyEngine.Result();
        JSONObject u = root.optJSONObject("usage");
        if (u != null) { r.in = u.optInt("prompt_tokens"); r.out = u.optInt("completion_tokens"); }
        JSONArray ch = root.optJSONArray("choices");
        JSONObject msg = ch == null || ch.length() == 0 ? null : ch.getJSONObject(0).optJSONObject("message");
        String txt = (msg == null || msg.isNull("content")) ? "" : msg.optString("content", "");
        if (txt.trim().isEmpty()) {
            throw new IOException("WABOT_LLM_EMPTY_RESPONSE: OpenAI returned empty text for " + model);
        }
        r.text = txt;
        return r;
    }

    /** Formats HTTP provider failures into redacted WABOT_CLOUD_* diagnostics (pure helper, unit-tested). */
    static String formatHttpError(String provider, String model, int code, String rawBody, String requestId) {
        String detail = extractProviderErrorMessage(rawBody);
        String reqTag = (requestId != null && !requestId.trim().isEmpty()) ? " [req:" + requestId.trim() + "]" : "";
        String codeTag;
        String hint;
        if (code == 400 || code == 404) {
            codeTag = "WABOT_CLOUD_MODEL_NOT_FOUND";
            hint = "Model ID rejected (HTTP " + code + ") for " + provider + " (" + model
                    + ") — edit model ID or Reset to default in Voice & AI";
        } else if (code == 401 || code == 403) {
            codeTag = "WABOT_CLOUD_AUTH";
            hint = "Invalid or unauthorized API key (HTTP " + code + ") for " + provider;
        } else if (code == 429) {
            codeTag = "WABOT_CLOUD_RATE_LIMIT";
            hint = "Provider rate limit / quota exceeded (HTTP 429) for " + provider;
        } else {
            codeTag = "WABOT_CLOUD_UPSTREAM";
            hint = "Upstream provider error (HTTP " + code + ") for " + provider;
        }
        String msg = codeTag + ": " + hint + reqTag + (detail.isEmpty() ? "" : " — " + detail);
        return TextRules.clip(TextRules.redactSecrets(msg), 260);
    }

    private static String extractProviderErrorMessage(String rawBody) {
        if (rawBody == null || rawBody.trim().isEmpty()) return "";
        try {
            JSONObject root = new JSONObject(rawBody);
            JSONObject err = root.optJSONObject("error");
            if (err != null && !err.optString("message", "").isEmpty()) {
                return err.optString("message");
            }
            if (!root.optString("message", "").isEmpty()) return root.optString("message");
        } catch (Exception ignored) { }
        return rawBody.replaceAll("\\s+", " ").trim();
    }

    private static String post(String provider, String model, String url, String[][] headers, String body) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setRequestMethod("POST");
            for (String[] hd : headers) h.setRequestProperty(hd[0], hd[1]);
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            h.setDoOutput(true);
            try (OutputStream os = h.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
            int code = h.getResponseCode();
            String resp = readAll(code >= 400 ? h.getErrorStream() : h.getInputStream());
            if (code >= 400) {
                String reqId = h.getHeaderField("x-request-id");
                if (reqId == null) reqId = h.getHeaderField("request-id");
                throw new IOException(formatHttpError(provider, model, code, resp, reqId));
            }
            return resp;
        } finally {
            h.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }
}
