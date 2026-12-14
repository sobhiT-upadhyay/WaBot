package com.sobhit.wabot;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-Java WhatsApp export parser (Android and iOS formats) -> (incoming, reply) pairs. */
final class ChatImporter {
    private ChatImporter() { }

    private static final Pattern LINE = Pattern.compile(
            "^\\[?(\\d{1,2}[/.\\-]\\d{1,2}[/.\\-]\\d{2,4}),?\\s+(\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s?[APap][Mm])?)\\]?\\s*(?:-\\s)?(.*)$");
    private static final Set<String> SKIP = new HashSet<>(Arrays.asList(
            "<media omitted>", "image omitted", "video omitted", "audio omitted", "sticker omitted", "gif omitted",
            "document omitted", "this message was deleted", "you deleted this message", "null", "<this message was edited>"));
    private static final Pattern EDITED_SUFFIX = Pattern.compile("(?i)\\s*<this message was edited>$");
    private static final Pattern URL = Pattern.compile("(?i)https?://\\S+");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.-]+");
    private static final Pattern PHONE = Pattern.compile("\\+?\\d[\\d\\s\\-]{8,}\\d");

    static class Result {
        final List<String[]> pairs = new ArrayList<>();                 // {incoming, reply}
        final Map<String, Integer> senders = new LinkedHashMap<>();     // who appears, and how often
    }

    static String anonymize(String t) {
        if (t == null) return "";
        t = TextRules.sanitizePromptText(t);
        t = TextRules.redactSecrets(t);
        t = URL.matcher(t).replaceAll("<URL>");
        t = EMAIL.matcher(t).replaceAll("<EMAIL>");
        return PHONE.matcher(t).replaceAll("<PHONE>");
    }

    private static boolean shouldSkipLine(String rawText) {
        if (rawText == null) return true;
        String t = rawText.trim();
        if (t.isEmpty()) return true;
        if (SKIP.contains(t.toLowerCase(Locale.ROOT))) return true;
        if (TextRules.media(t)) return true;
        if (TextRules.sensitive(t, null) || TextRules.hasProfanity(t)) return true;
        if (!t.equals(TextRules.redactSecrets(t))) return true;
        return t.replaceAll("[^\\p{L}\\p{N}]+", "").isEmpty();
    }

    static Result parse(List<String> lines, String me) {
        Result res = new Result();
        if (lines == null) return res;
        List<String[]> msgs = new ArrayList<>();                         // {sender, text}
        for (String raw : lines) {
            if (raw == null) continue;
            String line = raw.replace("\u200e", "").replace("\u200f", "").replace('\u202f', ' ').trim();
            Matcher m = LINE.matcher(line);
            if (m.matches()) {
                String rest = m.group(3).trim();
                int ix = rest.indexOf(": ");
                if (ix < 0) continue;                                    // system message
                String body = EDITED_SUFFIX.matcher(rest.substring(ix + 2).trim()).replaceAll("").trim();
                msgs.add(new String[]{rest.substring(0, ix).trim(), body});
            } else if (!msgs.isEmpty() && !line.isEmpty()) {
                String cont = EDITED_SUFFIX.matcher(line).replaceAll("").trim();
                if (!cont.isEmpty()) msgs.get(msgs.size() - 1)[1] += "\n" + cont; // continuation line
            }
        }
        String targetMe = me == null ? "" : me.trim();
        List<String> turnSender = new ArrayList<>();
        List<List<String>> turnMsgs = new ArrayList<>();
        for (String[] m : msgs) {
            if (shouldSkipLine(m[1])) {
                if (!targetMe.isEmpty() && !m[0].equalsIgnoreCase(targetMe)
                        && !turnSender.isEmpty() && !turnSender.get(turnSender.size() - 1).isEmpty()) {
                    turnSender.add("");
                    turnMsgs.add(Collections.emptyList());
                }
                continue;
            }
            res.senders.merge(m[0], 1, Integer::sum);
            int n = turnSender.size();
            if (n > 0 && turnSender.get(n - 1).equals(m[0])) turnMsgs.get(n - 1).add(m[1]);
            else { turnSender.add(m[0]); turnMsgs.add(new ArrayList<>(Collections.singletonList(m[1]))); }
        }
        for (int i = 1; i < turnSender.size(); i++) {
            String prevSender = turnSender.get(i - 1);
            if (!targetMe.isEmpty() && turnSender.get(i).equalsIgnoreCase(targetMe)
                    && !prevSender.isEmpty() && !prevSender.equalsIgnoreCase(targetMe)) {
                String in = anonymize(String.join("\n", turnMsgs.get(i - 1)));
                String rep = anonymize(String.join("\n", turnMsgs.get(i)));
                if (ReplyStore.isValidPair(in, rep)
                        && !TextRules.sensitive(in, null) && !TextRules.sensitive(rep, null)
                        && !TextRules.hasProfanity(in) && !TextRules.hasProfanity(rep)) {
                    res.pairs.add(new String[]{in, rep});
                }
            }
        }
        return res;
    }

    /**
     * Extracts a compact 1-line personal voice fingerprint from a user's imported replies.
     * Returns empty string when fewer than 5 pairs are available to avoid noisy overfitting.
     */
    static String extractVoiceFingerprint(List<String[]> pairs) {
        if (pairs == null || pairs.size() < 5) return "";
        int n = 0, totalWords = 0, multiLine = 0, lowerStart = 0, endPeriod = 0, hinglish = 0, withEmoji = 0;
        Map<String, Integer> freq = new LinkedHashMap<>();
        Set<String> stop = new HashSet<>(Arrays.asList(
                "the", "and", "for", "you", "your", "that", "this", "with", "are", "was", "have", "not",
                "but", "url", "phone", "email", "redacted"));
        for (String[] p : pairs) {
            if (p == null || p.length < 2 || p[1] == null) continue;
            String rep = p[1].trim();
            if (rep.isEmpty()) continue;
            n++;
            if (rep.contains("\n")) multiLine++;
            char first = rep.charAt(0);
            if (Character.isLetter(first) && Character.isLowerCase(first)) lowerStart++;
            if (rep.endsWith(".")) endPeriod++;
            if (TextRules.looksHinglish(rep)) hinglish++;
            if (TextRules.hasEmoji(rep)) withEmoji++;
            String cleaned = rep.replaceAll("<[A-Z]+>", " ");
            String[] words = cleaned.split("\\s+");
            for (String w : words) {
                if (!w.isEmpty()) totalWords++;
                String tok = w.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
                if (tok.length() >= 2 && !stop.contains(tok) && !TextRules.hasProfanity(tok)) {
                    freq.merge(tok, 1, Integer::sum);
                }
            }
        }
        if (n < 5) return "";
        int avg = Math.round((float) totalWords / n);
        String len = avg <= 4 ? "very short (1-4w)" : avg <= 8 ? "short (5-8w)" : "medium (" + avg + "w avg)";
        String bubbles = multiLine * 4 >= n ? ", 1-2 short lines" : ", 1 line";
        String casing = lowerStart * 4 >= n * 3 ? ", lowercase" : "";
        String punct = endPeriod * 10 <= n * 1.5 ? ", no periods" : "";
        String lang = hinglish * 5 >= n * 3 ? ", Hinglish" : hinglish * 5 <= n ? ", English" : ", mixed Hinglish/English";
        String emoji = withEmoji == 0 ? ", no emojis" : withEmoji * 4 < n ? ", rare emojis" : ", uses emojis";

        List<Map.Entry<String, Integer>> top = new ArrayList<>(freq.entrySet());
        top.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder sig = new StringBuilder();
        int added = 0;
        for (Map.Entry<String, Integer> e : top) {
            if (e.getValue() < 2 || added >= 5) break;
            if (added > 0) sig.append(", ");
            sig.append(e.getKey());
            added++;
        }
        String out = "Voice: " + len + bubbles + casing + punct + lang + emoji
                + (added > 0 ? "; words: " + sig : "");
        return TextRules.clip(out, 140);
    }
}
