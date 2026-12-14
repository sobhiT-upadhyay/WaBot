package com.sobhit.wabot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java tiered pair store, ingest hygiene filter, ranking engine, and bounded
 * offline prompt assembler (zero android.* and zero org.json.* dependencies).
 */
final class ReplyStore {
    static final int MAX_USER_PAIRS = 2000;
    static final int MAX_PAIR_CHARS = 400;
    static final int COMPACT_TOTAL_CHARS = 1350;

    enum Origin { ASSET, IMPORTED, LEARNED }

    static final class Entry {
        final String incoming;
        final String reply;
        final boolean neg;
        final String tier;     // partner | family | friend | work | general
        final Origin origin;
        final long ts;
        final Set<String> tokens;

        Entry(String incoming, String reply, boolean neg, String tier, Origin origin, long ts) {
            this.incoming = incoming;
            this.reply = reply;
            this.neg = neg;
            this.tier = tier;
            this.origin = origin;
            this.ts = ts;
            this.tokens = tok(incoming);
        }

        String dedupKey() {
            return tier + "\u0000" + (neg ? "1" : "0") + "\u0000"
                    + incoming.toLowerCase(Locale.ROOT) + "\u0000" + reply.toLowerCase(Locale.ROOT);
        }
    }

    static final Set<String> FILLER = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "hai", "hain", "hu", "hoon", "ho", "tha", "thi", "the", "ka", "ki", "ke", "ko", "me", "mein", "mai", "main",
            "se", "pe", "par", "ye", "yeh", "vo", "woh", "aur", "ya", "to", "toh", "na", "nhi", "nahi", "hn",
            "haan", "han", "ha", "kya", "kyu", "kyun", "kaise", "kr", "kar", "rha", "raha", "rhi", "rahi", "rahe",
            "tera", "teri", "tere", "mera", "meri", "mere", "apna", "apne", "mujhe", "tujhe", "isko", "usko",
            "tu", "tum", "aap", "bhai", "yaar", "bro",
            "what", "how", "when", "where", "why", "who", "an", "and", "or", "but", "is", "are", "was", "were",
            "be", "of", "in", "on", "at", "for", "from", "with", "about", "just", "you", "your", "my", "we",
            "they", "it", "this", "that", "do", "did", "does", "can", "will")));

    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, Integer> keyToIndex = new HashMap<>();

    static String normalizeTier(String raw) {
        if (raw == null) return "friend";
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if ("partner".equals(t) || "family".equals(t) || "friend".equals(t) || "work".equals(t) || "general".equals(t)) return t;
        return "friend";
    }

    static String tierForPreset(String preset) {
        if ("PARTNER".equalsIgnoreCase(preset)) return "partner";
        if ("FAMILY".equalsIgnoreCase(preset)) return "family";
        if ("WORK".equalsIgnoreCase(preset)) return "work";
        if ("CUSTOM".equalsIgnoreCase(preset)) return "general";
        return "friend";
    }

    static boolean isValidPair(String rawIn, String rawRep) {
        if (rawIn == null || rawRep == null) return false;
        String in = TextRules.sanitizePromptText(rawIn);
        String rep = TextRules.sanitizePromptText(rawRep);
        if (in.isEmpty() || rep.isEmpty()) return false;
        if (in.length() > MAX_PAIR_CHARS || rep.length() > MAX_PAIR_CHARS) return false;
        if (TextRules.REPEAT_PHRASE.matcher(in).find() || TextRules.REPEAT_PHRASE.matcher(rep).find()) return false;
        if (TextRules.isEchoReply(rep, in)) return false;
        if (TextRules.hasProfanity(in) || TextRules.hasProfanity(rep)) return false;
        return true;
    }

    synchronized boolean add(String rawIn, String rawRep, boolean neg, String rawTier, Origin origin, long ts) {
        if (rawIn == null || rawRep == null) return false;
        String in = TextRules.sanitizePromptText(rawIn);
        String rep = TextRules.sanitizePromptText(rawRep);
        if (!isValidPair(in, rep)) return false;
        if (!neg && TextRules.isSkip(rep)) return false;
        // User assets / learned entries respect normalized tier; untagged legacy user rows -> friend
        String tier = normalizeTier(rawTier);
        Entry e = new Entry(in, rep, neg, tier, origin, ts > 0 ? ts : System.currentTimeMillis());
        String key = e.dedupKey();
        if (keyToIndex.containsKey(key)) return false;
        entries.add(e);
        keyToIndex.put(key, entries.size() - 1);
        enforceCap();
        return true;
    }

    synchronized boolean removeUserEntry(String tier, boolean neg, String incoming, String reply) {
        String key = normalizeTier(tier) + "\u0000" + (neg ? "1" : "0") + "\u0000"
                + TextRules.sanitizePromptText(incoming).toLowerCase(Locale.ROOT) + "\u0000"
                + TextRules.sanitizePromptText(reply).toLowerCase(Locale.ROOT);
        boolean removed = false;
        List<Entry> kept = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            if (e.origin != Origin.ASSET && e.dedupKey().equals(key)) {
                removed = true;
                continue;
            }
            kept.add(e);
        }
        if (removed) replaceAll(kept);
        return removed;
    }

    synchronized List<Entry> userEntries(String tierFilter) {
        List<Entry> out = new ArrayList<>();
        String want = tierFilter == null || tierFilter.trim().isEmpty() || "all".equalsIgnoreCase(tierFilter)
                ? null : normalizeTier(tierFilter);
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (e.origin == Origin.ASSET) continue;
            if (want == null || want.equals(e.tier)) out.add(e);
        }
        return out;
    }

    synchronized List<Entry> allUserEntriesOldestFirst() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) if (e.origin != Origin.ASSET) out.add(e);
        return out;
    }

    synchronized void clearUserEntries() {
        List<Entry> assetsOnly = new ArrayList<>();
        for (Entry e : entries) if (e.origin == Origin.ASSET) assetsOnly.add(e);
        replaceAll(assetsOnly);
    }

    synchronized int size() { return entries.size(); }

    private void enforceCap() {
        int userCount = 0;
        for (Entry e : entries) if (e.origin != Origin.ASSET) userCount++;
        if (userCount <= MAX_USER_PAIRS) return;
        int drop = userCount - MAX_USER_PAIRS;
        List<Entry> kept = new ArrayList<>(entries.size() - drop);
        for (Entry e : entries) {
            if (e.origin != Origin.ASSET && drop > 0) {
                drop--;
                continue;
            }
            kept.add(e);
        }
        replaceAll(kept);
    }

    private void replaceAll(List<Entry> list) {
        entries.clear();
        keyToIndex.clear();
        for (Entry e : list) {
            String k = e.dedupKey();
            if (!keyToIndex.containsKey(k)) {
                entries.add(e);
                keyToIndex.put(k, entries.size() - 1);
            }
        }
    }

    static String normalizeToken(String w) {
        switch (w) {
            case "sb": return "sab";
            case "kr":
            case "krra": return "kar";
            case "krna": return "karna";
            case "krle": return "karle";
            case "krde": return "karde";
            case "krlo": return "karlo";
            case "krlu": return "karlu";
            case "krte": return "karte";
            case "krun":
            case "kru": return "karu";
            case "ky": return "kya";
            case "kb": return "kab";
            case "jb": return "jab";
            case "tb": return "tab";
            case "khn":
            case "kahan": return "kaha";
            case "rha": return "raha";
            case "rhi": return "rahi";
            case "rhe": return "rahe";
            case "chlra": return "chal";
            case "btao": return "batao";
            case "bta": return "bata";
            case "btana": return "batana";
            case "smjh":
            case "smj": return "samajh";
            case "thk":
            case "tik":
            case "thik": return "theek";
            case "shi":
            case "shii": return "sahi";
            case "acha":
            case "aacha":
            case "achha": return "accha";
            case "mst": return "mast";
            case "nhi": return "nahi";
            case "hn": return "haan";
            case "hnji":
            case "haanji": return "hanji";
            case "hlo":
            case "hlw":
            case "hlww":
            case "hloo": return "hello";
            case "oky":
            case "okzz":
            case "okji":
            case "ookzzz":
            case "okay": return "ok";
            case "syd":
            case "syad":
            case "sayd":
            case "sayad": return "shayad";
            case "phle":
            case "pehale": return "pehle";
            case "ekdm":
            case "ekdam": return "ekdum";
            case "pkka":
            case "pka": return "pakka";
            case "pauch":
            case "pauche":
            case "pahuch":
            case "pahuche":
            case "pahunche":
            case "pahucha": return "pahunch";
            case "toda": return "thoda";
            case "thodhi": return "thodi";
            case "bhaiyaa":
            case "bhaiyya": return "bhaiya";
            case "tention": return "tension";
            case "kaisa":
            case "kaisi":
            case "kese": return "kaise";
            case "kl": return "kal";
            case "kyu": return "kyun";
            case "yr": return "yaar";
            case "mrng": return "morning";
            case "nyt": return "night";
            case "bday": return "birthday";
            case "thx":
            case "tx": return "thanks";
            case "pls":
            case "plz": return "please";
            default: return w;
        }
    }

    static Set<String> tok(String s) {
        Set<String> t = new HashSet<>();
        if (s == null) return t;
        for (String w : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() > 1) t.add(normalizeToken(w));
        }
        return t;
    }

    static boolean hasNonFiller(Set<String> q) {
        for (String w : q) if (!FILLER.contains(w)) return true;
        return false;
    }

    static int nonFillerOverlap(Set<String> q, Set<String> doc) {
        int c = 0;
        for (String w : q) if (!FILLER.contains(w) && doc.contains(w)) c++;
        return c;
    }

    static double scoreOverlap(Set<String> q, Set<String> doc) {
        if (q.isEmpty() || doc.isEmpty()) return 0;
        double ov = 0;
        for (String w : q) if (doc.contains(w)) ov += FILLER.contains(w) ? 0.25 : 1.0;
        return ov / (1.0 + Math.sqrt(doc.size()));
    }

    static String formatPair(String in, String rep, int perSide) {
        if (perSide > 0) {
            in = TextRules.clip(in, perSide);
            rep = TextRules.clip(rep, perSide);
        }
        return "Them: " + in + "\nMe: " + rep + "\n\n";
    }

    synchronized String top(String incoming, String rawTier, boolean wantNeg, int k,
                            boolean needOverlap, int perSide) {
        String tier = normalizeTier(rawTier);
        final Set<String> q = tok(incoming);
        final boolean requireContentMatch = hasNonFiller(q);

        List<Entry> candidates = new ArrayList<>();
        int userForTier = 0;
        for (Entry e : entries) {
            if (e.neg == wantNeg && tier.equals(e.tier)) {
                if (!wantNeg && TextRules.isSkip(e.reply)) continue;
                candidates.add(e);
                if (e.origin != Origin.ASSET) userForTier++;
            }
        }
        if (candidates.isEmpty()) return "";

        final boolean boostUser = userForTier >= 3;
        final double[] score = new double[candidates.size()];
        Integer[] idx = new Integer[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            idx[i] = i;
            Entry e = candidates.get(i);
            double sc = scoreOverlap(q, e.tokens);
            if (requireContentMatch && nonFillerOverlap(q, e.tokens) < 1) sc = 0.0;
            if (sc > 0 && boostUser && e.origin != Origin.ASSET) sc += 0.35;
            score[i] = sc;
        }

        Arrays.sort(idx, (a, b) -> {
            int c = Double.compare(score[b], score[a]);
            if (c != 0) return c;
            if (score[a] > 0) {
                boolean ua = candidates.get(a).origin != Origin.ASSET;
                boolean ub = candidates.get(b).origin != Origin.ASSET;
                if (ua != ub) return ub ? 1 : -1;
                return Integer.compare(b, a);
            }
            boolean ua = candidates.get(a).origin != Origin.ASSET;
            boolean ub = candidates.get(b).origin != Origin.ASSET;
            if (ua != ub) return ub ? 1 : -1;
            if (ua) return Integer.compare(b, a);
            return Integer.compare(a, b);
        });

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(k, idx.length); i++) {
            if (needOverlap && score[idx[i]] <= 0) break;
            Entry e = candidates.get(idx[i]);
            sb.append(formatPair(e.incoming, e.reply, perSide));
        }
        return sb.toString();
    }

    /**
     * Assembles compact Offline system+user prompts strictly within COMPACT_TOTAL_CHARS (1,350),
     * preserving core rules + incoming + ct.note + Busy ETA first, then dynamically shedding
     * examples -> older history -> neg -> facts when constrained.
     */
    static String[] buildCompactPrompts(String me, String rulesCard, String note, String busyStatus,
                                        String facts, String hist, String examples, String negs,
                                        String incoming) {
        return buildCompactPrompts(me, rulesCard, note, busyStatus, facts, hist, examples, negs, "", incoming);
    }

    static String[] buildCompactPrompts(String me, String rulesCard, String note, String busyStatus,
                                        String facts, String hist, String examples, String negs,
                                        String lastMe, String incoming) {
        String cleanMe = TextRules.sanitizePromptText(me);
        String cMe = cleanMe.isEmpty() ? "Me" : TextRules.clip(cleanMe, 32);
        String cIncoming = TextRules.clip(TextRules.sanitizePromptText(incoming), 150);
        String cNote = TextRules.clip(TextRules.sanitizePromptText(note), 90);
        String cBusy = TextRules.clip(TextRules.sanitizePromptText(busyStatus), 80);
        String cRules = TextRules.clip(TextRules.sanitizePromptText(rulesCard), 360);

        String cFacts = TextRules.clip(TextRules.sanitizePromptText(facts), 130);
        String cHist = TextRules.clipTail(TextRules.sanitizePromptText(hist), 140);
        String cEx = TextRules.clip(examples == null ? "" : examples.trim(), 260);
        String cNeg = TextRules.clip(negs == null ? "" : negs.trim(), 80);
        String cLast = TextRules.clip(TextRules.sanitizePromptText(lastMe), 70);

        String header = "Reply directly as " + cMe + " in 1-2 short natural WhatsApp lines matching their language (Hinglish or English). "
                + "Match Style only — never echo insults, never repeat emojis, never invent facts/accusations, and do not output SKIP for casual messages. No quotes or name prefix.";
        String userPrompt = cIncoming;

        for (int pass = 0; pass < 6; pass++) {
            String sys = assembleCompactSystem(header, cRules, cNote, cBusy, cFacts, cHist, cEx, cNeg, cLast);
            if (sys.length() + userPrompt.length() <= COMPACT_TOTAL_CHARS) {
                return new String[]{sys, userPrompt};
            }
            if (pass == 0 && cEx.length() > 110) cEx = TextRules.clip(cEx, 110);
            else if (pass == 1 && !cEx.isEmpty()) cEx = "";
            else if (pass == 2 && cHist.length() > 70) cHist = TextRules.clipTail(cHist, 70);
            else if (pass == 3 && !cHist.isEmpty()) cHist = "";
            else if (pass == 4 && (!cNeg.isEmpty() || !cLast.isEmpty())) { cNeg = ""; cLast = ""; }
            else if (pass == 5 && !cFacts.isEmpty()) {
                int avail = Math.max(0, COMPACT_TOTAL_CHARS - userPrompt.length()
                        - assembleCompactSystem(header, cRules, cNote, cBusy, "", "", "", "", "").length() - 12);
                cFacts = avail > 16 ? TextRules.clip(cFacts, avail) : "";
            }
        }
        String sys = assembleCompactSystem(header, cRules, cNote, cBusy, cFacts, cHist, cEx, cNeg, cLast);
        if (sys.length() + userPrompt.length() > COMPACT_TOTAL_CHARS) {
            int maxSys = Math.max(80, COMPACT_TOTAL_CHARS - userPrompt.length());
            sys = TextRules.clip(sys, maxSys);
        }
        return new String[]{sys, userPrompt};
    }

    private static String assembleCompactSystem(String header, String rules, String note, String busy,
                                                String facts, String hist, String ex, String neg, String lastMe) {
        StringBuilder sb = new StringBuilder(header);
        if (!rules.isEmpty()) sb.append("\nStyle: ").append(rules);
        if (!note.isEmpty()) sb.append("\nContact: ").append(note);
        if (!busy.isEmpty()) sb.append("\nStatus: ").append(busy);
        if (!facts.isEmpty()) sb.append("\nFacts: ").append(facts);
        if (!hist.isEmpty()) sb.append("\nRecent:\n").append(hist);
        if (!ex.isEmpty()) sb.append("\nExamples:\n").append(ex);
        if (!neg.isEmpty()) sb.append("\nAvoid:\n").append(neg);
        if (!lastMe.isEmpty()) sb.append("\nAvoid repeat: ").append(lastMe);
        return sb.toString();
    }
}

