package com.sobhit.wabot;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Plain-JVM dual-flavor unit tests for pure logic.
 * Run via: tests/run_tests.ps1 (Windows) or tests/run_tests.sh (Linux/macOS).
 */
public class LogicTest {
    static int fails = 0;

    static void eq(String name, Object got, Object want) {
        boolean ok = String.valueOf(got).equals(String.valueOf(want));
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + " -> " + got + (ok ? "" : "   (wanted " + want + ")"));
    }

    public static void main(String[] a) throws Exception {
        // ------------------------------------------------------------------ baseline 92 assertions
        // contact matching
        eq("name case-insensitive", Prefs.matches("Rahul", "rahul"), true);
        eq("number +91 spaces", Prefs.matches("9876543210", "+91 98765 43210"), true);
        eq("different numbers", Prefs.matches("9876543210", "9876543211"), false);
        eq("name vs number", Prefs.matches("Rahul", "9876543210"), false);
        eq("handle @ match", Prefs.matches("@rahul", "Rahul"), true);
        eq("invisible lrm phone match", Prefs.matches("\u200e+91 98765 43210", "9876543210"), true);
        eq("unread count stripped match", Prefs.matches("\u200eRahul (2 messages)", "Rahul"), true);
        eq("provider order openai primary", ReplyEngine.providerOrder("openai", true, false, true, true, true), "[openai, gemini, claude]");
        eq("provider order no fallback", ReplyEngine.providerOrder("openai", false, false, true, true, true), "[openai]");
        eq("provider order fallback missing primary", ReplyEngine.providerOrder("openai", true, false, true, false, false), "[gemini]");
        eq("provider order local offline only", ReplyEngine.providerOrder("local", false, true, false, false, false), "[local]");
        eq("provider order local with fallback", ReplyEngine.providerOrder("local", true, true, true, false, false), "[local, gemini]");
        eq("provider order local missing", ReplyEngine.providerOrder("local", true, false, true, false, false), "[gemini]");
        eq("appKey telegram web", Prefs.appKey("org.telegram.messenger.web"), "org.telegram.messenger");
        eq("appKey samsung sms", Prefs.appKey("com.samsung.android.messaging"), "com.google.android.apps.messaging");
        eq("appLabel telegram web", Prefs.appLabel("org.telegram.messenger.web"), "Telegram");
        eq("knownApp telegram web", Prefs.isKnownApp("org.telegram.messenger.web"), true);
        eq("knownApp other blocked", Prefs.isKnownApp("com.android.systemui"), false);
        eq("logName whatsapp", Prefs.logName("com.whatsapp", "Rahul"), "Rahul");
        eq("logName instagram", Prefs.logName("com.instagram.android", "rahul"), "rahul · Instagram");
        eq("phone check valid", Prefs.looksLikePhone("+91 98765 43210"), true);
        eq("phone check too short", Prefs.looksLikePhone("12345"), false);
        eq("phone check punctuation", Prefs.looksLikePhone("---"), false);
        eq("phone check name", Prefs.looksLikePhone("Rahul"), false);
        Prefs.Contact dual = new Prefs.Contact();
        dual.name = "Rahul";
        dual.phone = "9876543210";
        eq("matchesContact by name", Prefs.matchesContact(dual, "Rahul"), true);
        eq("matchesContact by phone", Prefs.matchesContact(dual, "+91 98765 43210"), true);
        eq("matchesContact mismatch", Prefs.matchesContact(dual, "Amit"), false);
        eq("appKey aosp mms", Prefs.appKey("com.android.mms"), "com.google.android.apps.messaging");

        // schedule window
        eq("window inside", Prefs.inWindow(23 * 60, 22 * 60, 8 * 60), true);
        eq("window after midnight", Prefs.inWindow(3 * 60, 22 * 60, 8 * 60), true);
        eq("window outside", Prefs.inWindow(12 * 60, 22 * 60, 8 * 60), false);
        eq("window same-day inside", Prefs.inWindow(10 * 60, 9 * 60, 17 * 60), true);
        eq("window same-day outside", Prefs.inWindow(18 * 60, 9 * 60, 17 * 60), false);

        // output rules
        eq("skip plain", TextRules.isSkip("SKIP"), true);
        eq("skip lower+dot", TextRules.isSkip("skip."), true);
        eq("normal reply not skip", TextRules.isSkip("haan yaar"), false);
        eq("strip Me:", TextRules.cleanOutput("Me: haan yaar"), "haan yaar");
        eq("strip end token + quotes", TextRules.cleanOutput("\"haan bhai\"<|im_end|>"), "haan bhai");
        eq("strip name + single quotes", TextRules.cleanOutput("Sobhit: 'theek hai'", "Sobhit"), "theek hai");
        eq("strip end token + fake Them turn", TextRules.cleanOutput("Reply: haan bhai\nThem: aur bata<|im_end|>"), "haan bhai");
        eq("collapse intra-line stutter loop", TextRules.cleanOutput("yaar. bandi se lagati hai. bandi se lagati hai."), "yaar. bandi se lagati hai.");
        eq("keep natural 2-word double", TextRules.cleanOutput("ok ok"), "ok ok");
        eq("empty cleaned reply -> SKIP", TextRules.cleanOutput("Me: <|im_end|>"), "SKIP");
        eq("too long -> SKIP", TextRules.cleanOutput(new String(new char[500]).replace('\0', 'a')), "SKIP");
        eq("repeat multi-word reply blocked",
                TextRules.isRepeatedReply("haan yaar, kitne baje 😅, theek hai, pakka. bandi se lagati hai",
                        "haan yaar, kitne baje 😅, theek hai, pakka. bandi se lagati hai."),
                true);
        eq("repeat shared 4-word clause blocked",
                TextRules.isRepeatedReply("Aacha ji, bhai! bandi se lagati hai",
                        "nothing kya kkar rhe ho tum, yaar. bandi se lagati hai"),
                true);
        eq("repeat with auto-reply tag blocked",
                TextRules.isRepeatedReply("kuch khaas nahi bas chill", "(auto-reply) kuch khaas nahi bas chill"),
                true);
        eq("exact short repeat blocked", TextRules.isRepeatedReply("haan bhai", "haan bhai"), true);
        eq("distinct short ack allowed", TextRules.isRepeatedReply("haan", "haan bhai"), false);
        eq("bare ack blocked for open question", TextRules.isBareAckForQuestion("haan bhai", "kaisa h bhai"), true);
        eq("real answer allowed for open question", TextRules.isBareAckForQuestion("sab badhiya bhai", "kaisa h bhai"), false);
        eq("short yes allowed for yes/no question", TextRules.isBareAckForQuestion("haan", "khana khaya?"), false);
        eq("distinct reply allowed",
                TextRules.isRepeatedReply("bas chill kar raha hu", "haan yaar, kitne baje, theek hai, pakka"),
                false);
        eq("echo long incoming blocked",
                TextRules.isEchoReply("nothing kya kkar rhe ho tum, yaar.", "nothing kya kkar rhe ho tum"),
                true);
        eq("short greeting echo allowed", TextRules.isEchoReply("good morning yaar", "good morning"), false);
        eq("clip head keeps short", TextRules.clip("hello", 10), "hello");
        eq("clip head truncates", TextRules.clip("abcdef", 4), "abc…");
        eq("clip avoids lone surrogate", TextRules.clip("a\uD83D\uDE05b", 3), "a…");
        eq("clip tail keeps newest", TextRules.clipTail("old\nnew", 4), "…new");
        eq("clipTail avoids lone surrogate", TextRules.clipTail("x\uD83D\uDE05ab", 4), "…ab");
        eq("formatPair keeps reply on long msg", ReplyEngine.formatPair("aaaaaaaaaa", "ok", 5), "Them: aaaa…\nMe: ok\n\n");
        Set<String> lapQ = ReplyEngine.tok("laptop charge nahi ho raha");
        eq("topic match beats filler overlap",
                ReplyEngine.scoreOverlap(lapQ, ReplyEngine.tok("charge pe lagaya?"))
                        > ReplyEngine.scoreOverlap(lapQ, ReplyEngine.tok("abhi ghar nahi ho raha")),
                true);
        eq("greetings keep positive overlap",
                ReplyEngine.scoreOverlap(ReplyEngine.tok("how are you?"), ReplyEngine.tok("how are you?")) > 0,
                true);
        eq("split 2 lines", TextRules.split("haan\nkitne baje").size(), 2);
        eq("split dedupes repeated lines", TextRules.split("haan bhai\nHaan Bhai\nkya hua").size(), 2);
        eq("split caps at 3", TextRules.split("a\nb\nc\nd\ne").size(), 3);
        eq("sensitive otp", TextRules.sensitive("share your OTP", null), true);
        eq("sensitive rupee", TextRules.sensitive("send \u20B9500", null), true);
        eq("not sensitive", TextRules.sensitive("kal milte hai", null), false);
        eq("extra keyword", TextRules.sensitive("is it a secret?", TextRules.extraPattern("secret, boss")), true);
        eq("extra keyword none", TextRules.extraPattern("  , "), null);
        eq("media photo", TextRules.media("Photo"), true);
        eq("media voice", TextRules.media("Voice message (0:12)"), true);
        eq("text not media", TextRules.media("photo kab bhejega"), false);
        eq("count summary", TextRules.isCountSummary("3 new messages"), true);
        eq("group flag false overrides convTitle", TextRules.isGroupChat(true, false, "Rahul", "Rahul"), false);
        eq("group flag true skips", TextRules.isGroupChat(true, true, "Rahul", "Trip"), true);
        eq("legacy group no flag", TextRules.isGroupChat(false, false, "Rahul", "Trip"), true);
        eq("legacy dm matching title", TextRules.isGroupChat(false, false, "Rahul", "Rahul"), false);
        eq("cleaned lrm conv title dm", TextRules.isGroupChat(false, false, "+91 98765 43210", TextRules.cleanTitle("\u200e+91 98765 43210")), false);
        eq("strip sender prefix", TextRules.stripSenderPrefix("Rahul", "Rahul: kya haal"), "kya haal");
        eq("keep unprefixed text", TextRules.stripSenderPrefix("Rahul", "kal milte"), "kal milte");
        eq("held inside 30s window", Prefs.isHeld(100_000L + 15_000L, 100_000L, 30), true);
        eq("held expired after 30s", Prefs.isHeld(100_000L + 30_000L, 100_000L, 30), false);
        eq("held disabled at 0s", Prefs.isHeld(100_000L + 5_000L, 100_000L, 0), false);
        eq("held never active", Prefs.isHeld(100_000L, 0L, 30), false);

        // chat import (Android + iOS formats, multi-line, media, system lines)
        List<String> chat = Arrays.asList(
                "12/10/2026, 9:41 pm - Messages and calls are end-to-end encrypted.",
                "12/10/2026, 9:41 pm - Rahul: bhai kal milte hai?",
                "12/10/2026, 9:42 pm - Sobhit: haan yaar",
                "12/10/2026, 9:42 pm - Sobhit: kitne baje",
                "12/10/2026, 9:44 pm - Rahul: 6 baje office ke baad",
                "check https://example.com/x call 9876543210",
                "12/10/2026, 9:45 pm - Sobhit: <Media omitted>",
                "12/10/2026, 9:45 pm - Sobhit: theek hai, pakka",
                "[13/10/2026, 10:05:12 PM] Amit: Did you push the PR?",
                "[13/10/2026, 10:06:40 PM] Sobhit: yes, pushed just now.");
        ChatImporter.Result r = ChatImporter.parse(chat, "Sobhit");
        eq("import pair count", r.pairs.size(), 3);
        eq("import burst joined", r.pairs.get(0)[1], "haan yaar\nkitne baje");
        eq("import multiline + anonymized", r.pairs.get(1)[0], "6 baje office ke baad\ncheck <URL> call <PHONE>");
        eq("import media skipped", r.pairs.get(1)[1], "theek hai, pakka");
        eq("import iOS format", r.pairs.get(2)[0], "Did you push the PR?");
        eq("import wrong name", ChatImporter.parse(chat, "Nobody").pairs.size(), 0);
        eq("import senders seen", r.senders.keySet(), "[Rahul, Sobhit, Amit]");

        // encrypted backup
        byte[] plain = "{\"prefs\":[],\"files\":{}}".getBytes(StandardCharsets.UTF_8);
        byte[] blob = Backup.encrypt(plain, "correct horse");
        eq("backup roundtrip", new String(Backup.decrypt(blob, "correct horse"), StandardCharsets.UTF_8), new String(plain, StandardCharsets.UTF_8));
        boolean threw = false;
        try { Backup.decrypt(blob, "wrong pass"); } catch (Exception e) { threw = true; }
        eq("backup wrong passphrase rejected", threw, true);
        eq("backup not plaintext", new String(blob, StandardCharsets.ISO_8859_1).contains("prefs"), false);

        // ------------------------------------------------------------------ new v2 production assertions
        // TextRules enhancements
        eq("no hardcoded Sobhit in 1-arg cleanOutput", TextRules.cleanOutput("Sobhit: haan yaar"), "Sobhit: haan yaar");
        eq("cleanOutput strips explicit userName", TextRules.cleanOutput("Alex: ok bye", "Alex"), "ok bye");
        eq("sanitizePromptText removes delimiters", TextRules.sanitizePromptText("<<<hello world>>> <|im_start|>"), "hello world");
        eq("sanitizePromptText trims control tokens", TextRules.sanitizePromptText("<<<hi|> <|im_start|>"), "hi|>");
        String secretSample = "ERR AIzaSyA1234567890abcd sk-proj-99887766aabb Authorization: Bearer tok12345678 ?key=mySecretKey9";
        String redacted = TextRules.redactSecrets(secretSample);
        eq("redactSecrets removes google key", redacted.contains("AIzaSyA"), false);
        eq("redactSecrets removes openai key", redacted.contains("sk-proj-"), false);
        eq("redactSecrets removes bearer token", redacted.contains("tok12345678"), false);
        eq("redactSecrets removes query key", redacted.contains("mySecretKey9"), false);

        eq("containsUrl case-insensitive HTTPS", TextRules.containsUrl("open HTTPS://example.com now"), true);
        eq("containsUrl wa.me", TextRules.containsUrl("ping wa.me/919876543210"), true);
        eq("containsUrl normal text", TextRules.containsUrl("kal 5 baje milte"), false);

        eq("location pin matches", TextRules.media("\uD83D\uDCCD Live location"), true);
        eq("geo location matches", TextRules.media("geo:28.61,77.20"), true);
        eq("captioned photo allowed", TextRules.media("\uD83D\uDCF7 reached office"), false);
        eq("stripMediaCaptionPrefix strips caption tag", TextRules.stripMediaCaptionPrefix("\uD83D\uDCF7 reached office"), "reached office");
        eq("stripMediaCaptionPrefix preserves pure media", TextRules.stripMediaCaptionPrefix("\uD83D\uDCF7"), "\uD83D\uDCF7");

        eq("urgency English hospital", TextRules.isUrgent("please call me hospital emergency", null), true);
        eq("urgency Hinglish crying", TextRules.isUrgent("yaar main ro rahi hu phone utha", null), true);
        eq("urgency custom keyword", TextRules.isUrgent("stuck at clinic", TextRules.extraPattern("clinic, flight")), true);
        eq("urgency non-match", TextRules.isUrgent("khana kha liya?", null), false);

        eq("formatBusyTemplate w/ reason & time",
                TextRules.formatBusyTemplate("Driving", "18:30", "Alex").contains("Driving till 18:30"), true);
        eq("formatBusyTemplate default",
                TextRules.formatBusyTemplate("", "", "").contains("Busy right now"), true);

        // EscalationTracker (10s coalesce, 180s window, 30m lock, repost guard, active reset)
        EscalationTracker.State esc = new EscalationTracker.State();
        eq("repost rawWhen=0 ignored", EscalationTracker.recordTurn(esc, 100_000L, 0L, "hi", "hi", 0L, false, true), false);
        eq("turn 1 ok", EscalationTracker.recordTurn(esc, 100_000L, 100_000L, "hey", "", 0L, false, true), false);
        eq("turn 2 coalesce <10s", EscalationTracker.recordTurn(esc, 109_999L, 109_999L, "listening?", "hey", 0L, false, true), false);
        eq("coalesced stays turnCount 1", esc.turnCount, 1);
        eq("turn 2 spaced >=10s", EscalationTracker.recordTurn(esc, 120_000L, 120_000L, "kya hua", "listening?", 0L, false, true), false);
        eq("turnCount incremented to 2", esc.turnCount, 2);
        eq("turn 3 spaced escalates!", EscalationTracker.recordTurn(esc, 140_000L, 140_000L, "batao", "kya hua", 0L, false, true), true);
        eq("lock stays active within 30m", EscalationTracker.recordTurn(esc, 200_000L, 200_000L, "ok", "batao", 0L, false, true), true);

        EscalationTracker.State escWindow = new EscalationTracker.State();
        EscalationTracker.recordTurn(escWindow, 100_000L, 100_000L, "a", "", 0L, false, true);
        EscalationTracker.recordTurn(escWindow, 120_000L, 120_000L, "b", "a", 0L, false, true);
        EscalationTracker.recordTurn(escWindow, 120_000L + 185_000L, 305_000L, "c", "b", 0L, false, true);
        eq("window >180s resets count", escWindow.turnCount, 1);

        EscalationTracker.State escActive = new EscalationTracker.State();
        EscalationTracker.recordTurn(escActive, 100_000L, 100_000L, "a", "", 0L, false, true);
        EscalationTracker.recordTurn(escActive, 120_000L, 120_000L, "b", "a", 0L, false, true);
        EscalationTracker.recordTurn(escActive, 140_000L, 140_000L, "c", "b", 130_000L, false, true);
        eq("userActiveAt >= lastTurnAt resets", escActive.turnCount, 1);

        EscalationTracker.State escDisabled = new EscalationTracker.State();
        eq("escalate disabled never triggers", EscalationTracker.recordTurn(escDisabled, 100_000L, 100_000L, "emergency!", "", 0L, true, false), false);

        // RoutingPolicy
        RoutingPolicy.Input rp = new RoutingPolicy.Input();
        rp.mode = Prefs.MODE_AUTO;
        rp.inSchedule = false;
        eq("outside schedule ignored", RoutingPolicy.evaluate(rp).outcome, "IGNORED");
        rp.overrideSchedule = true;
        eq("overrideSchedule allows auto", RoutingPolicy.evaluate(rp).outcome, "AUTO");
        rp.escalated = true;
        eq("escalated overrides auto -> ESCALATE", RoutingPolicy.evaluate(rp).outcome, "ESCALATE");
        rp.escalated = false;
        rp.held = true;
        eq("held -> HELD", RoutingPolicy.evaluate(rp).outcome, "HELD");
        rp.held = false;
        rp.mode = Prefs.MODE_ALERT_ONLY;
        eq("alert only -> ALERT_ONLY", RoutingPolicy.evaluate(rp).outcome, "ALERT_ONLY");
        rp.mode = Prefs.MODE_BUSY_TEMPLATE;
        eq("busy template zero-AI", RoutingPolicy.evaluate(rp).outcome, "BUSY_TEMPLATE");
        eq("postAi busy SKIP -> BUSY_TEMPLATE", RoutingPolicy.resolvePostAiOutcome(Prefs.MODE_AUTO, "SKIP", false, false, true, true), "BUSY_TEMPLATE");
        eq("postAi auto SKIP w/o busy -> AUTO", RoutingPolicy.resolvePostAiOutcome(Prefs.MODE_AUTO, "SKIP", false, false, false, false), "AUTO");
        eq("postAi auto error -> AUTO", RoutingPolicy.resolvePostAiOutcome(Prefs.MODE_AUTO, "", false, true, false, false), "AUTO");
        eq("postAi auto badOutput -> AUTO", RoutingPolicy.resolvePostAiOutcome(Prefs.MODE_AUTO, "otp 1234", true, false, false, false), "AUTO");
        eq("postAi draft SKIP -> SKIPPED", RoutingPolicy.resolvePostAiOutcome(Prefs.MODE_DRAFT, "SKIP", false, false, true, false), "SKIPPED");
        eq("postAi error w/o fallback -> ERROR", RoutingPolicy.resolvePostAiOutcome(Prefs.MODE_DRAFT, "", false, true, true, true), "ERROR");

        // Confidential-only Auto-send guarantee vs Draft strict gates
        eq("sensitive bank details", TextRules.sensitive("please send bank details", null), true);
        eq("sensitive IFSC", TextRules.sensitive("share IFSC code", null), true);
        eq("sensitive Aadhaar", TextRules.sensitive("upload Aadhaar copy", null), true);
        eq("sensitive INR amount", TextRules.sensitive("transfer INR 500", null), true);
        eq("sensitive passcode", TextRules.sensitive("enter passcode", null), true);
        eq("normal hinglish not sensitive", TextRules.sensitive("ghar pe sb kaise h ?", null), false);
        eq("media bare apk matches", TextRules.media("app-offline-debug.apk"), true);
        eq("media emoji pdf matches", TextRules.media("\uD83D\uDCC4 report.pdf"), true);
        eq("media sentence not media", TextRules.media("check report.pdf please"), false);
        eq("looksHinglish true", TextRules.looksHinglish("ghar pe sb kaise h ?"), true);
        eq("looksHinglish false", TextRules.looksHinglish("Could you share the update?"), false);

        RoutingPolicy.Input autoMedia = new RoutingPolicy.Input();
        autoMedia.mode = Prefs.MODE_AUTO;
        autoMedia.media = true;
        eq("auto uncaptioned media replies automatically", RoutingPolicy.evaluate(autoMedia).outcome, "AUTO");
        autoMedia.hasBusyContext = true;
        eq("auto media w/ busy replies BUSY_TEMPLATE", RoutingPolicy.evaluate(autoMedia).outcome, "BUSY_TEMPLATE");

        RoutingPolicy.Input autoUrl = new RoutingPolicy.Input();
        autoUrl.mode = Prefs.MODE_AUTO;
        autoUrl.hasUrl = true;
        eq("auto non-confidential link allowed", RoutingPolicy.evaluate(autoUrl).outcome, "AUTO");

        RoutingPolicy.Input autoNoAi = new RoutingPolicy.Input();
        autoNoAi.mode = Prefs.MODE_AUTO;
        autoNoAi.aiConfigured = false;
        eq("auto without AI falls back to AUTO", RoutingPolicy.evaluate(autoNoAi).outcome, "AUTO");

        RoutingPolicy.Input autoConf = new RoutingPolicy.Input();
        autoConf.mode = Prefs.MODE_AUTO;
        autoConf.confidential = true;
        eq("auto confidential stops -> BLOCKED", RoutingPolicy.evaluate(autoConf).outcome, "BLOCKED");

        RoutingPolicy.Input draftMedia = new RoutingPolicy.Input();
        draftMedia.mode = Prefs.MODE_DRAFT;
        draftMedia.media = true;
        eq("draft media still held -> BLOCKED", RoutingPolicy.evaluate(draftMedia).outcome, "BLOCKED");

        RoutingPolicy.Input draftUrl = new RoutingPolicy.Input();
        draftUrl.mode = Prefs.MODE_DRAFT;
        draftUrl.hasUrl = true;
        eq("draft link still held -> BLOCKED", RoutingPolicy.evaluate(draftUrl).outcome, "BLOCKED");

        String fbApk = TextRules.autoFallbackReply(Prefs.PRESET_FRIEND, "app-offline-debug.apk", "", "", true, false, "");
        eq("autoFallback apk Hindi ack", fbApk.contains("File") || fbApk.contains("Got"), true);
        String fbBusy = TextRules.autoFallbackReply(Prefs.PRESET_PARTNER, "kaha ho?", "In a meeting", "18:00", false, false, "");
        eq("autoFallback busy uses status", fbBusy.contains("In a meeting till 18:00"), true);
        String fbNoRepeat = TextRules.autoFallbackReply(Prefs.PRESET_FRIEND, "ghar pe sb kaise h ?", "", "", false, false,
                "Sab badhiya hai, bas abhi thoda kaam mein hu — thodi der mein baat karte hai.");
        eq("autoFallback rotates alt to avoid repeat", fbNoRepeat.equals("Sab theek hai yaha, free hote hi message karta hu."), true);

        // ReplyStore (tier isolation, user >= 3 boost, nonFillerOverlap >= 1, 2000 cap, 1350 compact budget)
        ReplyStore store = new ReplyStore();
        store.add("report kab bhejoge", "sending the report by 5 pm", false, "work", ReplyStore.Origin.ASSET, 1L);
        store.add("khana kha liya babu", "haan jaan just finished", false, "partner", ReplyStore.Origin.ASSET, 2L);
        eq("tier isolation work excludes partner", store.top("khana babu", "work", false, 3, true, 0), "");
        eq("contentful mismatch filtered out", store.top("laptop broken today", "work", false, 3, true, 0), "");
        eq("filler-only query keeps matches", store.top("haan ji", "partner", false, 3, false, 0).contains("jaan"), true);

        // Cap enforcement at 2000 user pairs while preserving assets
        ReplyStore bigStore = new ReplyStore();
        bigStore.add("starter asset hello", "hi there asset", false, "friend", ReplyStore.Origin.ASSET, 1L);
        for (int i = 0; i < 2005; i++) {
            bigStore.add("topic_" + i + " check", "reply_" + i + " ok", false, "friend", ReplyStore.Origin.LEARNED, 100L + i);
        }
        eq("store enforces 2000 user cap + preserves asset", bigStore.size(), 2001);
        eq("oldest user pair evicted", bigStore.userEntries("friend").get(bigStore.userEntries("friend").size() - 1).incoming, "topic_5 check");

        // Compact budget <= 1350
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 80; i++) huge.append("very long detail line ").append(i).append('\n');
        String[] compact = ReplyStore.buildCompactPrompts("Alex", huge.toString(), "fiance, warm",
                "Driving till 19:00", huge.toString(), huge.toString(), huge.toString(), huge.toString(), "kaha ho jaan?");
        eq("compact prompt within 1350 budget", compact[0].length() + compact[1].length() <= ReplyStore.COMPACT_TOTAL_CHARS, true);
        eq("compact prompt preserves note & status", compact[0].contains("fiance, warm") && compact[0].contains("Driving till 19:00"), true);

        // DraftLogic
        List<DraftLogic.Item> items = new ArrayList<>();
        DraftLogic.Item d1 = new DraftLogic.Item();
        d1.id = "d1"; d1.unifiedKey = "u1"; d1.kind = DraftLogic.KIND_DRAFT; d1.source = DraftLogic.SRC_AI; d1.status = DraftLogic.ST_OPEN; d1.createdAt = 100L; d1.expiresAt = 999_999L;
        DraftLogic.Item n1 = new DraftLogic.Item();
        n1.id = "n1"; n1.unifiedKey = "u1"; n1.kind = DraftLogic.KIND_NEEDS_YOU; n1.source = DraftLogic.SRC_ALERT; n1.status = DraftLogic.ST_OPEN; n1.createdAt = 101L; n1.expiresAt = 999_999L;
        items.add(d1);
        items.add(n1);
        DraftLogic.supersedeOpenDrafts(items, "u1");
        eq("supersede marks DRAFT dismissed", d1.status, DraftLogic.ST_DISMISSED);
        eq("supersede keeps NEEDS_YOU open", n1.status, DraftLogic.ST_OPEN);
        eq("canTrainFrom AI draft only", DraftLogic.canTrainFrom(d1), true);
        d1.source = DraftLogic.SRC_BUSY_TEMPLATE;
        eq("canTrainFrom excludes busy template", DraftLogic.canTrainFrom(d1), false);
        eq("formatWaMeUrl international", DraftLogic.formatWaMeUrl("+91 98765-43210"), "https://wa.me/919876543210");
        eq("formatWaMeUrl rejects trunk zero", DraftLogic.formatWaMeUrl("09876543210"), null);
        eq("valid guide anchor", DraftLogic.isValidGuideAnchor("WABOT_LOCAL_OOM"), true);
        eq("reject bad guide anchor", DraftLogic.isValidGuideAnchor("../bad#x"), false);
        eq("unread advance chronological", DraftLogic.isUnreadAdvance(1000L, "a", 1001L, "b"), true);
        eq("unread skip equal older", DraftLogic.isUnreadAdvance(1000L, "a", 1000L, "a"), false);
        eq("removal CLICK sets hold & clearEsc", DraftLogic.applyRemoval(DraftLogic.RemovalKind.CLICK, 50_000L, 10_000L).clearEscalation, true);
        eq("removal CANCEL_ALL skips hold", DraftLogic.applyRemoval(DraftLogic.RemovalKind.CANCEL_ALL, 50_000L, 10_000L).setHold, false);
        eq("removal within 20s self-send ignored", DraftLogic.applyRemoval(DraftLogic.RemovalKind.CANCEL, 25_000L, 10_000L).setHold, false);
        eq("partialBurstRemainder", DraftLogic.partialBurstRemainder(Arrays.asList("one", "two", "three"), 1), "two\nthree");

        // Prefs Contact presets & default models
        Prefs.Contact partner = Prefs.Contact.create("Jaan", "9876543210", Prefs.PRESET_PARTNER);
        eq("partner preset enables escalation", partner.escalateOnDistress, true);
        eq("partner preset enables auto-reply tag", partner.tag, true);
        eq("default gemini model", Prefs.defaultModelForProvider("gemini"), "gemini-3.5-flash-lite");

        // Backup exclusion & size/header guards
        eq("backup excludes sec_ key", Backup.isExcludedKey("sec_gemini"), true);
        eq("backup excludes escalation key", Backup.isExcludedKey("contactEscalatedUntil_123"), true);
        eq("backup keeps contacts key", Backup.isExcludedKey("contacts"), false);
        boolean badHeader = false;
        try { Backup.decrypt("BADHEADER1234567890123456789012345".getBytes(StandardCharsets.UTF_8), "pass"); }
        catch (IOException e) { badHeader = e.getMessage() != null && e.getMessage().contains("WABOT_BACKUP_CORRUPT"); }
        eq("backup rejects invalid magic with WABOT_BACKUP_CORRUPT", badHeader, true);
        byte[] okStream = Backup.readBounded(new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)));
        eq("readBounded reads normal payload", okStream.length, 3);

        // Cloud error formatter (reflection keeps test cross-flavor compatible on cloud & offline outdirs)
        if (CloudLlm.isSupported()) {
            Method m = CloudLlm.class.getDeclaredMethod("formatHttpError",
                    String.class, String.class, int.class, String.class, String.class);
            m.setAccessible(true);
            String err404 = (String) m.invoke(null, "gemini", "gemini-bad", 404,
                    "model missing sk-proj-topsecret99", "req_99");
            eq("cloud 404 -> MODEL_NOT_FOUND + secret redacted",
                    err404.contains("WABOT_CLOUD_MODEL_NOT_FOUND") && !err404.contains("sk-proj-"), true);
            String err429 = (String) m.invoke(null, "openai", "gpt-5-mini", 429, "rate limit", "");
            eq("cloud 429 -> RATE_LIMIT", err429.contains("WABOT_CLOUD_RATE_LIMIT"), true);
        }

        // Hinglish SMS shorthand retrieval, SKIP hygiene & casual retry regression checks
        ReplyStore hinglishStore = new ReplyStore();
        hinglishStore.add("ghar pe sab kaise hai?", "sab badhiya bhai, tu bata?", false, "friend", ReplyStore.Origin.ASSET, 1L);
        hinglishStore.add("bad query skipped", "SKIP", false, "friend", ReplyStore.Origin.ASSET, 2L);
        eq("SMS shorthand sb/kaise matches sab", hinglishStore.top("ghar pe sb kaise h ?", "friend", false, 2, true, 120).contains("badhiya"), true);
        hinglishStore.add("bhai kaisa hai", "ekdum badhiya bhai", false, "friend", ReplyStore.Origin.ASSET, 3L);
        eq("kaisa h bhai matches bhai kaisa hai", hinglishStore.top("kaisa h bhai", "friend", false, 2, true, 120).contains("ekdum badhiya"), true);
        eq("autoFallback answers kaisa h bhai",
                TextRules.autoFallbackReply(Prefs.PRESET_FRIEND, "kaisa h bhai", "", "", false, false, "").contains("Sab badhiya"),
                true);
        eq("positive SKIP entry excluded from store", hinglishStore.size(), 2);
        eq("compact prompt avoids SKIP bailout on casual chats",
                compact[0].contains("do not output SKIP for casual messages") && !compact[0].contains("or unsure"), true);

        String retrySys = ReplyEngine.fallbackRetrySystemPrompt("Sobhit", "In a meeting until 18:00", "haan bhai");
        eq("retry prompt never skips + preserves status & lastMe",
                retrySys.contains("Never output SKIP") && retrySys.contains("In a meeting until 18:00") && retrySys.contains("haan bhai"), true);

        String longProse = "Haan bhai ghar pe sab bilkul theek hai, mummy papa bhi badhiya hain aur aaj thoda kaam zyada tha office mein. "
                + "Abhi evening mein thoda free hua hu, dinner ke baad aaram se baat karte hain. "
                + "Tu bata tera din kaisa raha aur sab kaam time pe khatam hua ya abhi bhi busy hai? "
                + "Weekend pe milne ka plan banate hain agar sab log free honge toh pakka milenge aur bahut saari baatein karenge yaar. "
                + "Bas abhi ghar pahunch ke thodi der rest karunga fir message karta hu tumhe aaram se.";
        String cleanedProse = TextRules.cleanOutput(longProse);
        eq("cleanOutput clips long multi-word prose instead of SKIP",
                !TextRules.isSkip(cleanedProse) && cleanedProse.length() <= 281, true);

        // Background listener persistent-notification default OFF migration & rebind action contracts
        eq("fgs migration hides persistent notification when not user-enabled",
                Prefs.shouldDisableFgsOnMigration(false, false), true);
        eq("fgs migration respects explicit user ON toggle",
                Prefs.shouldDisableFgsOnMigration(false, true), false);
        eq("fgs v2 migration is one-shot once already migrated",
                Prefs.shouldDisableFgsOnMigration(true, false), false);
        eq("rebind check action constant intact",
                WaListenerService.ACTION_REBIND_CHECK, "com.sobhit.wabot.REBIND_CHECK");
        eq("send timeout watchdog configured cleanly",
                WaListenerService.SEND_TIMEOUT_MS, 5000L);
        eq("selectFreeFormInputIndex prefers free-form non-data input over data-only index 0",
                DraftLogic.selectFreeFormInputIndex(
                        new boolean[]{true, true},
                        new boolean[]{true, false}),
                1);
        eq("selectFreeFormInputIndex skips choices-only non-free-form slot",
                DraftLogic.selectFreeFormInputIndex(
                        new boolean[]{false, true},
                        new boolean[]{false, false}),
                1);
        eq("selectFreeFormInputIndex falls back cleanly when empty",
                DraftLogic.selectFreeFormInputIndex(new boolean[0], new boolean[0]),
                -1);

        // Reasoning/channel scrubbing, assistant-boilerplate rejection, CUSTOM fallback & offline GPT preset
        eq("cleanOutput extracts Harmony final channel",
                TextRules.cleanOutput("<|start|>assistant<|channel|>analysis<|message|>plan casual reply<|end|><|start|>assistant<|channel|>final<|message|>haan bhai sab badhiya<|return|>"),
                "haan bhai sab badhiya");
        eq("cleanOutput rejects unclosed Harmony analysis -> SKIP",
                TextRules.cleanOutput("<|start|>assistant<|channel|>analysis<|message|>still thinking"),
                "SKIP");
        eq("cleanOutput strips closed think block",
                TextRules.cleanOutput("<think>think step</think>\nsab badhiya yaar"),
                "sab badhiya yaar");
        eq("cleanOutput strips prefilled think closing tag",
                TextRules.cleanOutput("internal thought\n</think>\nhaan bhai"),
                "haan bhai");
        eq("cleanOutput rejects unclosed think block -> SKIP",
                TextRules.cleanOutput("<think>truncated thought"),
                "SKIP");
        eq("cleanOutput strips Assistant/User turn noise",
                TextRules.cleanOutput("Assistant: haan bhai\nUser: aur bata"),
                "haan bhai");
        eq("cleanOutput rejects robotic assistant boilerplate -> SKIP",
                TextRules.cleanOutput("Hey there! How's everything going? Is there anything specific you'd like to discuss or ask about?"),
                "SKIP");
        eq("cleanOutput rejects As an AI -> SKIP",
                TextRules.cleanOutput("As an AI language model, I don't have personal feelings."),
                "SKIP");
        eq("cleanOutput preserves normal human help text",
                TextRules.cleanOutput("haan bhai, kuch help chahiye kya?"),
                "haan bhai, kuch help chahiye kya?");
        eq("cleanOutput preserves normal English reach-home ask",
                TextRules.cleanOutput("hey all good, let me know when you reach home"),
                "hey all good, let me know when you reach home");

        String friendRule210 = "Text like a close friend: casual lowercase Hinglish or English (2-10 words/line, max 2 lines). "
                + "Match their language. Never sound like an AI assistant or invent plans outside Facts/Status.";
        String[] compactWithRule = ReplyStore.buildCompactPrompts(huge.toString(), friendRule210, "", "", "", "", "", "", "haan bhai", "hey bro");
        eq("compact prompt bounds huge userName + keeps full 210c rule",
                compactWithRule[0].contains("Never sound like an AI assistant")
                        && compactWithRule[0].contains("Avoid repeat: haan bhai")
                        && compactWithRule[0].length() + compactWithRule[1].length() <= ReplyStore.COMPACT_TOTAL_CHARS,
                true);

        ReplyStore tierFallbackStore = new ReplyStore();
        tierFallbackStore.add("hey bro", "hey bro, all good?\nwhat's up?", false, "friend", ReplyStore.Origin.ASSET, 1L);
        tierFallbackStore.add("bhai kaisa hai", "ekdum badhiya bhai\ntu bata?", false, "friend", ReplyStore.Origin.ASSET, 2L);
        tierFallbackStore.add("pls share report", "sharing by EOD", false, "work", ReplyStore.Origin.ASSET, 3L);
        eq("CUSTOM general tier falls back to friend examples when empty",
                ReplyEngine.selectExamples(tierFallbackStore, "hey bro", "general", 2, 120).contains("what's up?"),
                true);
        eq("work tier stays isolated from friend examples",
                ReplyEngine.selectExamples(tierFallbackStore, "hey bro", "work", 2, 120).contains("what's up?"),
                false);
        tierFallbackStore.add("gym kab jaoge", "shaam 7 baje", false, "general", ReplyStore.Origin.LEARNED, 4L);
        eq("general tier uses its own trained examples first once added",
                ReplyEngine.selectExamples(tierFallbackStore, "gym kab", "general", 2, 120).contains("shaam 7 baje"),
                true);
        eq("unrelated general entry does not shadow overlapping friend example",
                ReplyEngine.selectExamples(tierFallbackStore, "kaisa h bhai", "general", 2, 120).contains("ekdum badhiya"),
                true);

        eq("offline GPT displayName + preset parity",
                LocalLlm.isSupported()
                        ? (LocalLlm.presetUrl(2).contains("GPT-5-Distill-llama3.2-3B-Instruct-Q4_K_M.gguf")
                        && "GPT 3B".equals(LocalLlm.displayName("GPT-5-Distill-llama3.2-3B-Instruct-Q4_K_M.gguf"))
                        && "Qwen 0.5B".equals(LocalLlm.displayName("qwen2.5-0.5b-instruct-q4_k_m.gguf"))
                        && "GPT-OSS".equals(LocalLlm.displayName("gpt-oss-20b-Q4_K_M.gguf")))
                        : LocalLlm.presetUrl(2).isEmpty(),
                true);
        eq("LocalLlm selectModel & listModels signature parity",
                LocalLlm.class.getDeclaredMethod("selectModel", android.content.Context.class, String.class) != null
                        && LocalLlm.class.getDeclaredMethod("listModels", android.content.Context.class) != null
                        && LocalLlm.class.getDeclaredMethod("deleteModel", android.content.Context.class, String.class) != null,
                true);

        // Live-chat hardening: sticker/.vcf/location media, emoji streak breaker, contextual urgency, profanity & FAMILY tier
        eq("media sticker with emoji matches", TextRules.media("\uD83D\uDC9F Sent a sticker"), true);
        eq("media vcf attachment matches", TextRules.media("Sample Contact.vcf (file attached)"), true);
        eq("media location url matches", TextRules.media("location: https://maps.google.com/?q=1,2"), true);

        eq("casual mom mention not urgent", TextRules.isUrgent("Mummy mujhe daat rahi thi", null), false);
        eq("casual parents question not urgent", TextRules.isUrgent("aapke mummy papa kaise hai", null), false);
        eq("parent illness hospital urgent", TextRules.isUrgent("papa not well hospital", null), true);

        eq("sensitive hinglish rupay blocked", TextRules.sensitive("500 rupay bhej de", null), true);
        eq("profanity flagged", TextRules.hasProfanity("kya kiya bhaadu"), true);
        eq("normal hinglish not profanity", TextRules.hasProfanity("kaisa h bhai"), false);
        eq("ReplyStore rejects profane pair", ReplyStore.isValidPair("kya hua?", "kuch nahi bhaadu"), false);

        eq("cleanRepeatedEmoji breaks consecutive laugh streak",
                TextRules.cleanRepeatedEmoji("kuch nahi \uD83D\uDE02", "kya chalta", "tu bata \uD83D\uDE02", Prefs.PRESET_FRIEND),
                "kuch nahi");
        eq("cleanRepeatedEmoji returns SKIP when only laugh remains on confused msg",
                TextRules.cleanRepeatedEmoji("\uD83D\uDE02", "dhang se bata", "", Prefs.PRESET_FRIEND),
                "SKIP");
        eq("cleanRepeatedEmoji keeps romantic heart on love you",
                TextRules.cleanRepeatedEmoji("love you too \u2764\uFE0F", "love you", "good morning \u2764\uFE0F", Prefs.PRESET_PARTNER),
                "love you too \u2764\uFE0F");
        eq("cleanRepeatedEmoji keeps FAMILY clean",
                TextRules.cleanRepeatedEmoji("haan ji theek hai \uD83D\uDE02", "khana kha liya?", "", Prefs.PRESET_FAMILY),
                "haan ji theek hai");
        eq("cleanRepeatedEmoji strips emoji from WORK",
                TextRules.cleanRepeatedEmoji("Noted, will check \uD83D\uDE05", "update?", "", Prefs.PRESET_WORK),
                "Noted, will check");

        eq("multiline repeat line detected",
                TextRules.isRepeatedReply("tension mat le yaar \uD83D\uDE05\nkya hua?", "kya hua? \uD83D\uDE05"),
                true);
        eq("bare ack blocked for kya chalta", TextRules.isBareAckForQuestion("haan bhai", "Kya chalta"), true);
        eq("bare ack blocked for dhang m bta", TextRules.isBareAckForQuestion("haan", "Dhang m bta kya baat h"), true);

        eq("autoFallback sticker honest reply",
                TextRules.autoFallbackReply(Prefs.PRESET_FRIEND, "\uD83D\uDC9F Sent a sticker", "", "", true, false, "").contains("Sent a sticker"),
                false);
        eq("autoFallback confused msg calm reply",
                TextRules.autoFallbackReply(Prefs.PRESET_FRIEND, "Smjh nhi aa rha kya khna chah rha h", "", "", false, false, "").contains("Kuch nahi"),
                true);
        eq("autoFallback FAMILY respectful Hinglish",
                TextRules.autoFallbackReply(Prefs.PRESET_FAMILY, "ghar pe sb kaise h?", "", "", false, false, "").contains("theek"),
                true);

        Set<String> smsNorm = ReplyStore.tok("hnji thik shi khn kb smjh pauche hlo oky");
        eq("SMS Hinglish tokens normalized",
                smsNorm.contains("hanji") && smsNorm.contains("theek") && smsNorm.contains("sahi")
                        && smsNorm.contains("kaha") && smsNorm.contains("kab") && smsNorm.contains("samajh")
                        && smsNorm.contains("pahunch") && smsNorm.contains("hello") && smsNorm.contains("ok"),
                true);

        Prefs.Contact fam = Prefs.Contact.create("Elder", "", Prefs.PRESET_FAMILY);
        eq("FAMILY preset defaults clean",
                Prefs.PRESET_FAMILY.equals(fam.preset) && !fam.escalateOnDistress && !fam.tag && "family".equals(fam.tier()),
                true);
        eq("FAMILY tier stays isolated from friend examples",
                ReplyEngine.selectExamples(tierFallbackStore, "hey bro", "family", 2, 120),
                "");

        String retryFam = ReplyEngine.fallbackRetrySystemPrompt("Sobhit", Prefs.PRESET_FAMILY, "", "");
        eq("4-arg retry prompt adapts for FAMILY",
                retryFam.contains("Never output SKIP") && retryFam.contains("respectful family tone"),
                true);
        String retryWork = ReplyEngine.fallbackRetrySystemPrompt("Sobhit", Prefs.PRESET_WORK, "", "");
        eq("4-arg retry prompt adapts for WORK",
                retryWork.contains("Never output SKIP") && retryWork.contains("professional"),
                true);

        List<String> dirtyChat = Arrays.asList(
                "12/10/2026, 9:41 pm - Elder: ",
                "12/10/2026, 9:41 pm - Elder: \uD83D\uDC4D",
                "12/10/2026, 9:42 pm - Elder: \uD83D\uDC9F Sent a sticker",
                "12/10/2026, 9:43 pm - Elder: khana kha liya? <This message was edited>",
                "12/10/2026, 9:44 pm - Sobhit: haan ji kha liya <This message was edited>",
                "12/10/2026, 9:45 pm - Elder: OTP 482910 hai",
                "12/10/2026, 9:46 pm - Sobhit: ok received",
                "12/10/2026, 9:47 pm - Elder: key AIzaSyA1234567890abcdef",
                "12/10/2026, 9:48 pm - Sobhit: got it",
                "12/10/2026, 9:49 pm - Elder: 500 rupay bhej dena",
                "12/10/2026, 9:50 pm - Sobhit: bhej diya",
                "12/10/2026, 9:51 pm - Elder: gate lock kar diya?",
                "12/10/2026, 9:52 pm - Sobhit: haan ji kar diya");
        ChatImporter.Result cleanImp = ChatImporter.parse(dirtyChat, "Sobhit");
        eq("ChatImporter strips edited tag & blocks OTP/key/money/empty/sticker pairs",
                cleanImp.pairs.size() == 2
                        && "khana kha liya?".equals(cleanImp.pairs.get(0)[0])
                        && "haan ji kha liya".equals(cleanImp.pairs.get(0)[1])
                        && "gate lock kar diya?".equals(cleanImp.pairs.get(1)[0]),
                true);

        // Voice Fingerprint extraction (Step 2)
        eq("voiceFingerprint empty on tiny import",
                ChatImporter.extractVoiceFingerprint(cleanImp.pairs), "");
        List<String[]> hinglishPairs = Arrays.asList(
                new String[]{"kya scene", "haan bhai sab badhiya"},
                new String[]{"khana khaya", "haan accha tha\ntu bata"},
                new String[]{"free hai", "haan bas 5 min <URL>"},
                new String[]{"kaha hai", "abhi ghar pe hu <PHONE>"},
                new String[]{"milte hai", "haan done hai bhai"});
        String hFp = ChatImporter.extractVoiceFingerprint(hinglishPairs);
        eq("voiceFingerprint detects lowercase Hinglish + words without placeholders",
                hFp.startsWith("Voice: ") && hFp.contains("lowercase") && hFp.contains("Hinglish")
                        && hFp.contains("no periods") && hFp.contains("no emojis")
                        && hFp.contains("haan") && !hFp.contains("url") && !hFp.contains("phone"),
                true);
        List<String[]> engPairs = Arrays.asList(
                new String[]{"Hi", "Doing great, thanks."},
                new String[]{"Update?", "Will send shortly."},
                new String[]{"Call?", "Let us talk at five."},
                new String[]{"Status?", "Everything is on track."},
                new String[]{"Thanks", "Happy to help anytime."});
        String eFp = ChatImporter.extractVoiceFingerprint(engPairs);
        eq("voiceFingerprint detects English with periods & no emojis",
                eFp.contains("English") && !eFp.contains("no periods") && !eFp.contains("lowercase")
                        && eFp.contains("no emojis"),
                true);

        if (fails > 0) {
            System.out.println("\nWABOT_TEST_ASSERTION_FAILED: " + fails + " failing checks");
        } else {
            System.out.println("\nALL PASS");
        }
        System.exit(fails == 0 ? 0 : 1);
    }
}
