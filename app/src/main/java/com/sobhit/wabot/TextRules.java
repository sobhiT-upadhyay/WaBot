package com.sobhit.wabot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java text rules (no Android classes) so they can be unit-tested on a
 * plain JVM.
 */
final class TextRules {
    private TextRules() {
    }

    static final Pattern BASE_BLOCK = Pattern.compile(
            "(?i)\\b(otp|password|passcode|pin|mpin|tpin|cvv|upi|ifsc|netbanking|transfer|loan|paisa|paise|udhaar|aadhaar?|pan\\s+card|passport|confidential|salary|(?:debit|credit|atm)\\s+card|bank\\s+(?:account|details?|info)|account\\s+(?:no|num|number|details?))\\b|\u20B9|\\b(?:rs\\.?|inr)\\s?\\d|\\b\\d+(?:\\.\\d+)?\\s*(?:k\\s+)?(?:rupaye?|rupay|rupees?)\\b");

    private static final Pattern HINGLISH_HINT = Pattern.compile(
            "(?i)(?:^|\\b)(kya|kaise|kaisa|kaun|kaha|kahan|kab|kyu|kyun|kal|aaj|abhi|haan|han|hnji|haanji|hanji|hlo|hlw|hlww|oky|okzz|nahi|nhi|bhai|bhaiya|bhabhi|yaar|jaan|babu|baby|ghar|ghr|pe|sb|sab|theek|thik|shi|khana|kha|liya|liye|bhej|bhejna|milte|bata|batao|bta|btana|kar|kr|krna|krle|krde|rha|raha|rahi|rhe|chalta|chlra|smjh|dhang|pauch|pahuch|pahuche|pahunch|syd|ekdm|pkka|phle|kb|jb|tb|ho|hai|hain|hu|hoon|tum|tu|aap|mera|meri|mere|tera|teri|chalo|chal|achha|accha|badhiya|sahi)(?:\\b|$)");

    static final Pattern URGENCY = Pattern.compile(
            "(?i)(?:^|\\b)(emergency|urgent|accident|hospital|bleeding|ambulance|crying|"
                    + "call\\s+me|call\\s+back|pick\\s+up|please\\s+reply|stuck|scared|help\\s+me|"
                    + "fight|breakup|tabiyat|bimar|ro\\s+rahi|ro\\s+raha|"
                    + "uthale|uthao|phone\\s+utha|kaha\\s+ho|kahan\\s+ho|jaldi\\s+call|zaroori|zaruri|"
                    + "(?:mom|mumma|mummy|dad|papa)\\b.{0,24}\\b(?:not\\s+well|sick|ill|pain|fever|doctor|serious|problem|tension)|"
                    + "(?:not\\s+well|sick|ill|pain|fever|doctor|serious)\\b.{0,24}\\b(?:mom|mumma|mummy|dad|papa))(?:\\b|$)");

    static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)(https?://|www\\.|wa\\.me/|t\\.me/)\\S*");

    static final Pattern LOCATION_PIN = Pattern.compile(
            "(?i)(\uD83D\uDCCD|\\bgeo:|live location|current location|\\blocation:\\s*https?://)");

    static final Pattern MEDIA = Pattern.compile(
            "(?i)^(\\d+ new messages?"
                    + "|missed (?:voice|video) call"
                    + "|(?:<media omitted>|(?:image|video|audio|sticker|gif|document)\\s+omitted)"
                    + "|(?:[^\\p{L}\\p{N}\\s]{1,6}\\s*)?sent\\s+(?:a|an)\\s+(?:sticker|photo|image|picture|video|gif|audio|voice\\s+message|document|file|contact|poll)(?:\\s*\\([^)]*\\))?"
                    + "|.*\\.vcf\\s*\\(file attached\\)"
                    + "|(?:[\uD83D\uDCF7\uD83C\uDFA4\uD83C\uDFA5\uD83D\uDCC4\uD83D\uDDBC\uD83D\uDCCA\uD83D\uDC64\uD83C\uDFB5]\uFE0F?\\s*)?"
                    + "(?:photo|photos|\\d+\\s+(?:photos?|videos?|stickers?|files?|documents?|items?)|video|audio|sticker|gif|document|poll|contact|voice message(?:\\s*\\([^)]*\\))?)"
                    + "|[\uD83D\uDCF7\uD83C\uDFA4\uD83C\uDFA5\uD83D\uDCC4\uD83D\uDDBC\uD83D\uDCCA\uD83D\uDC64\uD83C\uDFB5]\uFE0F?(?:\\s+[\\w.\\- ()]+\\.(?:apk|pdf|docx?|xlsx?|pptx?|zip|rar|png|jpe?g|webp|mp4|mp3|ogg|opus|wav|aac|vcf|csv|txt))?"
                    + "|[\\w.\\-]+\\.(?:apk|pdf|docx?|xlsx?|pptx?|zip|rar|vcf))$");

    private static final Pattern MEDIA_PREFIX = Pattern.compile(
            "^(?:[\uD83D\uDCF7\uD83C\uDFA4\uD83C\uDFA5\uD83D\uDCC4\uD83D\uDDBC\uD83D\uDCCA\uD83D\uDC64\uD83C\uDFB5\uD83D\uDCCD]\uFE0F?|\\[(?:photo|video|audio|sticker|gif|document|voice message)\\])\\s*",
            Pattern.CASE_INSENSITIVE);

    static final Pattern REPEAT_PHRASE = Pattern.compile(
            "(?i)\\b([\\p{L}\\p{N}]+(?:\\s+[\\p{L}\\p{N}]+){2,7})([.,!?\\s]+\\1)+\\b");

    private static final Pattern OPEN_QUESTION = Pattern.compile(
            "(?i)(?:^|\\b)(kaisa|kaise|kaisi|kya\\s+haal|kya\\s+scene|kya\\s+hua|k\\s+huyi|kya\\s+baat|kya\\s+chalta|kya\\s+chlra|kya\\s+chal\\s+raha|kya\\s+(?:bol|keh|khna|kiya|kar|kr)|how\\s+(?:are|is|r|do|did)|how's|hows|what(?:'s|\\s+is|\\s+are)\\s+(?:up|the)|whats\\s+up|kaha|kahan|kha\\s+(?:h|ho|pahuche)|kbtk|kidhar|where\\s+(?:are|r|is|you)|kab|kb|when\\s+(?:are|will|did)|kyu|kyun|why|kaun|kon|kis\\s+se|kisko|who|kitn[ae]|kons[aei]|which)(?:\\b|$)");
    private static final Pattern BARE_ACK = Pattern.compile(
            "(?i)^(haan|han|hn|ha|haan\\s+bhai|han\\s+bhai|haan\\s+yaar|haan\\s+ji|hanji|hnji|ji|yes|yeah|yep|ok|okay|hmm+)$");

    private static final Pattern PROFANITY = Pattern.compile(
            "(?i)(?:^|\\b)(bhaadu|bhadve|bhadwe|bhosdi(?:ke|wala|wale)?|bhsdk|chutiya(?:pa|panti)?|chutiye|chodu|chod|loda|lode|lauda|laude|lodu|lund|gandu|gand|madarchod|behenchod|randi|chinar|dalle|dalley|fuck(?:ing|ed|er)?|bitch|asshole|motherfucker)(?:\\b|$)");

    private static final Pattern CONFUSED_OR_SERIOUS = Pattern.compile(
            "(?i)(?:^|\\b)(dhang\\s+(?:se|m|mein)|samajh\\s+(?:nhi|nahi)|smjh\\s+(?:nhi|nahi)|kya\\s+baat\\s+(?:h|hai)|kya\\s+(?:khna|kehna|bol|kh\\s+rha|keh\\s+rha)|kya\\s+bakchodi|kis\\s+se\\s+baat|kon\\s+baat|kaun\\s+hai|gussa|naraz|upset|serious|sorry|pareshan|problem|issue|mazaak|mazak|chup|band\\s+kar|mat\\s+bol)(?:\\b|$)");

    private static final Pattern CONTROL_TOKENS = Pattern.compile("(?is)<\\|[^|>]*\\|>|<<<|>>>");
    private static final Pattern HARMONY_FINAL = Pattern.compile(
            "(?is)<\\|channel\\|>\\s*final(?:\\s*<\\|[^|>]*\\|>)*\\s*<\\|message\\|>");
    private static final Pattern ASSISTANT_BOILERPLATE = Pattern.compile(
            "(?i)\\b("
                    + "as an (?:ai|artificial intelligence|language model)"
                    + "|i(?:'m| am) an ai\\b"
                    + "|i do(?:n't| not) have (?:personal|access to|real[- ]time)"
                    + "|how (?:can|may) i (?:assist|help)(?:\\s+you)?(?:\\s+today)?"
                    + "|what can i help(?:\\s+you)? with"
                    + "|is there anything (?:specific )?(?:you(?:'d| would) like to (?:discuss|ask|talk about)|(?:else )?i can (?:help|assist))"
                    + "|let me know if you (?:need anything|have any questions)"
                    + "|feel free to ask"
                    + "|do not hesitate to ask"
                    + "|(?:i(?:'d| would) be )?happy to (?:help|assist)"
                    + ")\\b");

    private static final Pattern SECRET_BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._\\-+/=]{8,}");
    private static final Pattern SECRET_KEY_PREFIX = Pattern.compile(
            "(sk-proj-[A-Za-z0-9_-]{8,}|sk-ant-[A-Za-z0-9_-]{8,}|AIza[0-9A-Za-z_-]{12,}|sk-[A-Za-z0-9_-]{12,})");
    private static final Pattern SECRET_HEADER = Pattern
            .compile("(?i)(x-api-key|x-goog-api-key|authorization)\\s*[:=]\\s*[^\\s,;\"']+");
    private static final Pattern SECRET_QUERY = Pattern.compile("(?i)([?&](?:key|api_key|token)=)[A-Za-z0-9_%-]+");

    static boolean isSkip(String r) {
        return r == null || r.trim().isEmpty() || r.trim().toUpperCase(Locale.ROOT).startsWith("SKIP");
    }

    /**
     * Strip chat-template control tokens and fake prompt delimiters from untrusted
     * text.
     */
    static String sanitizePromptText(String s) {
        if (s == null)
            return "";
        return CONTROL_TOKENS.matcher(s).replaceAll("").trim();
    }

    /**
     * Strip reasoning blocks, channel tags, echoed persona labels, and robotic AI boilerplate.
     */
    static String cleanOutput(String t) {
        return cleanOutput(t, "");
    }

    static String cleanOutput(String t, String userName) {
        if (t == null)
            return "SKIP";
        // Handle Harmony reasoning channels (<|channel|>analysis vs <|channel|>final<|message|>)
        if (t.toLowerCase(Locale.ROOT).contains("<|channel|>")) {
            Matcher hm = HARMONY_FINAL.matcher(t);
            int finalStart = -1;
            while (hm.find()) finalStart = hm.end();
            if (finalStart < 0) return "SKIP";
            t = t.substring(finalStart);
        }
        // Strip closed/unclosed <think> blocks, plus pre-filled reasoning before stray </think>
        String lower = t.toLowerCase(Locale.ROOT);
        int closeThink = lower.lastIndexOf("</think>");
        int openThink = lower.indexOf("<think>");
        if (closeThink >= 0 && (openThink < 0 || closeThink < openThink)) {
            t = t.substring(closeThink + "</think>".length());
        }
        t = t.replaceAll("(?is)<think>.*?</think>", "")
                .replaceAll("(?is)<think>.*$", "");

        t = t.replaceAll("(?is)<\\|(im_end|endoftext|eot_id|im_start|return|call|end)\\|>.*$", "");
        t = CONTROL_TOKENS.matcher(t).replaceAll("")
                .replaceAll("(?is)\\n+\\s*(them|friend|user|assistant|bot|system|me)\\s*:.*$", "")
                .trim();
        String extra = (userName == null || userName.trim().isEmpty()) ? "" : "|" + Pattern.quote(userName.trim());
        t = t.replaceFirst("(?i)^(me|you|reply|assistant|bot|ai|suggested\\s+reply" + extra + ")\\s*:\\s*", "").trim();
        if (t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
            String inner = t.substring(1, t.length() - 1).trim();
            if (!inner.contains(t.substring(0, 1)))
                t = inner;
        }
        t = REPEAT_PHRASE.matcher(t).replaceAll("$1").trim();
        if (t.isEmpty() || isAssistantBoilerplate(t) || t.length() > 800 || (t.length() > 400 && !t.contains(" "))) {
            return "SKIP";
        }
        if (t.length() > 400) {
            return clip(t, 280);
        }
        return t;
    }

    static boolean isAssistantBoilerplate(String s) {
        return s != null && ASSISTANT_BOILERPLATE.matcher(s).find();
    }

    /**
     * True when a reply duplicates the bot's last reply verbatim or parrots a
     * non-trivial chunk of it.
     */
    static boolean isRepeatedReply(String reply, String lastMe) {
        String na = normReply(reply), nb = normReply(lastMe);
        if (na.isEmpty() || nb.isEmpty())
            return false;
        if (na.equals(nb))
            return true;
        String[] linesA = reply == null ? new String[0] : reply.split("\n");
        String[] linesB = lastMe == null ? new String[0] : lastMe.split("\n");
        if (linesA.length <= 2) {
            for (String la : linesA) {
                String nla = normReply(la);
                if (nla.length() < 7 || nla.split("\\s+").length < 2) continue;
                for (String lb : linesB) {
                    if (nla.equals(normReply(lb))) return true;
                }
            }
        }
        String[] wa = na.split("\\s+"), wb = nb.split("\\s+");
        if (na.length() < 15 || nb.length() < 15 || wa.length < 3 || wb.length < 3)
            return false;
        if (Math.min(na.length(), nb.length()) >= 18 && (na.contains(nb) || nb.contains(na)))
            return true;
        if (wa.length >= 4 && wb.length >= 4) {
            String padded = " " + nb + " ";
            for (int i = 0; i <= wa.length - 4; i++) {
                String g = wa[i] + " " + wa[i + 1] + " " + wa[i + 2] + " " + wa[i + 3];
                if (g.length() >= 18 && padded.contains(" " + g + " "))
                    return true;
            }
        }
        return false;
    }

    static boolean hasProfanity(String s) {
        return s != null && PROFANITY.matcher(s).find();
    }

    static boolean isConfusedOrSerious(String s) {
        return s != null && CONFUSED_OR_SERIOUS.matcher(s).find();
    }

    static boolean hasEmoji(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (isEmojiCodePoint(cp)) return true;
        }
        return false;
    }

    private static boolean isEmojiCodePoint(int cp) {
        return (cp >= 0x1F300 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF);
    }

    private static boolean isLaughEmoji(int cp) {
        return cp == 0x1F602 || cp == 0x1F923 || cp == 0x1F605 || cp == 0x1F606
                || cp == 0x1F601 || cp == 0x1F61C || cp == 0x1F61D || cp == 0x1F604
                || cp == 0x1F603 || cp == 0x1F643;
    }

    /**
     * Prevents multi-turn emoji loops (especially laughing emojis) and keeps work/family
     * or confused/serious replies clean.
     */
    static String cleanRepeatedEmoji(String reply, String incoming, String lastMe, String preset) {
        if (reply == null || reply.trim().isEmpty() || isSkip(reply)) return reply;
        String p = preset == null ? "CUSTOM" : preset.toUpperCase(Locale.ROOT);
        boolean work = "WORK".equals(p);
        boolean family = "FAMILY".equals(p);
        boolean confused = isConfusedOrSerious(incoming);
        boolean romanticIn = "PARTNER".equals(p) && incoming != null && (incoming.contains("\u2764")
                || incoming.toLowerCase(Locale.ROOT).matches("(?s).*\\b(love you|miss you|missing you)\\b.*"));
        boolean stripAll = work || (hasEmoji(lastMe) && !romanticIn)
                || (family && !hasEmoji(incoming));
        boolean stripLaugh = !stripAll && (confused || family);
        if (!stripAll && !stripLaugh) return reply;

        StringBuilder out = new StringBuilder();
        for (String rawLine : reply.split("\n")) {
            StringBuilder lb = new StringBuilder();
            for (int i = 0; i < rawLine.length(); ) {
                int cp = rawLine.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == 0xFE0F || cp == 0x200D) {
                    if (stripAll) continue;
                }
                if (stripAll && isEmojiCodePoint(cp)) continue;
                if (stripLaugh && isLaughEmoji(cp)) continue;
                lb.appendCodePoint(cp);
            }
            String cleaned = lb.toString().replaceAll(" {2,}", " ").replaceAll("\\s+([,.!?])", "$1").trim();
            if (!cleaned.isEmpty()) {
                if (out.length() > 0) out.append('\n');
                out.append(cleaned);
            }
        }
        String res = out.toString().trim();
        if (res.isEmpty()) return "SKIP";
        return res;
    }

    /** True when a bare yes/ok ack ("haan bhai", "ok") fails to answer an open question. */
    static boolean isBareAckForQuestion(String reply, String incoming) {
        String na = normReply(reply);
        if (na.isEmpty() || incoming == null || incoming.trim().isEmpty()) return false;
        return BARE_ACK.matcher(na).matches() && OPEN_QUESTION.matcher(incoming).find();
    }

    /**
     * True when a reply starts by echoing a non-trivial incoming message verbatim.
     */
    static boolean isEchoReply(String reply, String incoming) {
        String na = normReply(reply), ni = normReply(incoming);
        if (na.isEmpty() || ni.length() < 18 || ni.split("\\s+").length < 4)
            return false;
        return na.equals(ni) || (" " + na + " ").startsWith(" " + ni + " ");
    }

    private static String normReply(String s) {
        if (s == null)
            return "";
        return s.replaceFirst("(?i)^\\(auto-reply\\)\\s*", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .trim();
    }

    /** Split a reply into at most 3 unique short messages (one per line). */
    static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        if (text == null)
            return out;
        Set<String> seen = new HashSet<>();
        for (String l : text.split("\n")) {
            l = l.trim();
            if (!l.isEmpty() && seen.add(l.toLowerCase(Locale.ROOT)))
                out.add(l);
        }
        while (out.size() > 3) {
            String last = out.remove(out.size() - 1);
            out.set(out.size() - 1, out.get(out.size() - 1) + " " + last);
        }
        return out;
    }

    static boolean sensitive(String s, Pattern extra) {
        if (s == null)
            return false;
        return BASE_BLOCK.matcher(s).find() || (extra != null && extra.matcher(s).find());
    }

    static boolean containsUrl(String s) {
        return s != null && URL_PATTERN.matcher(s).find();
    }

    static boolean isUrgent(String s, Pattern customUrgency) {
        if (s == null || s.trim().isEmpty())
            return false;
        return URGENCY.matcher(s).find() || (customUrgency != null && customUrgency.matcher(s).find());
    }

    static boolean media(String s) {
        if (s == null)
            return false;
        String t = s.trim();
        if (t.isEmpty())
            return false;
        if (LOCATION_PIN.matcher(t).find())
            return true;
        return MEDIA.matcher(t).matches();
    }

    /**
     * Strips leading media icon/tag ONLY when conversational prose follows (never
     * drops pure media).
     */
    static String stripMediaCaptionPrefix(String s) {
        if (s == null)
            return "";
        String t = s.trim();
        if (t.isEmpty() || media(t))
            return t;
        Matcher m = MEDIA_PREFIX.matcher(t);
        if (m.find()) {
            String rest = t.substring(m.end()).trim();
            if (!rest.isEmpty())
                return rest;
        }
        return t;
    }

    static boolean isCountSummary(String s) {
        return s != null && s.trim().matches("(?i)\\d+ new messages?");
    }

    static boolean isGroupChat(boolean hasGroupFlag, boolean groupFlag, String title, String convTitle) {
        if (hasGroupFlag)
            return groupFlag;
        return convTitle != null && !convTitle.trim().isEmpty()
                && !convTitle.trim().equalsIgnoreCase(title == null ? "" : title.trim());
    }

    static String cleanTitle(String s) {
        if (s == null)
            return "";
        return s.replaceAll("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]", "")
                .replace('\u00A0', ' ').replace('\u202F', ' ')
                .replaceAll("(?i)\\s*\\(\\d+\\s+messages?\\)$", "")
                .trim();
    }

    static String stripSenderPrefix(String title, String text) {
        if (title == null || text == null)
            return text == null ? "" : text.trim();
        String t = title.trim(), body = text.trim();
        if (!t.isEmpty() && body.length() > t.length() + 1 && body.regionMatches(true, 0, t, 0, t.length())) {
            String rest = body.substring(t.length()).trim();
            if (rest.startsWith(":"))
                return rest.substring(1).trim();
        }
        return body;
    }

    /**
     * Comma-separated keywords -> case-insensitive whole-word pattern, or null if
     * empty.
     */
    static Pattern extraPattern(String csv) {
        if (csv == null)
            return null;
        StringBuilder sb = new StringBuilder();
        for (String w : csv.split(",")) {
            w = w.trim();
            if (w.isEmpty())
                continue;
            if (sb.length() > 0)
                sb.append('|');
            sb.append(Pattern.quote(w));
        }
        return sb.length() == 0 ? null : Pattern.compile("(?i)\\b(" + sb + ")\\b");
    }

    /**
     * Scrubs cloud API keys, bearer tokens, auth headers, and query keys before
     * logging/sharing.
     */
    static String redactSecrets(String s) {
        if (s == null || s.isEmpty())
            return "";
        String r = SECRET_KEY_PREFIX.matcher(s).replaceAll("[REDACTED]");
        r = SECRET_BEARER.matcher(r).replaceAll("Bearer [REDACTED]");
        r = SECRET_HEADER.matcher(r).replaceAll("$1=[REDACTED]");
        r = SECRET_QUERY.matcher(r).replaceAll("$1[REDACTED]");
        return r;
    }

    /**
     * Deterministic zero-LLM busy notice for BUSY_TEMPLATE mode or Busy fallback.
     */
    static String formatBusyTemplate(String reason, String untilFmt, String userName) {
        String cleanReason = (reason == null || reason.trim().isEmpty()) ? "Busy" : reason.trim();
        String timePart = (untilFmt != null && !untilFmt.trim().isEmpty())
                ? " till " + untilFmt.trim()
                : " right now";
        return cleanReason + timePart + " — saw your message, will reply/call once free";
    }

    static boolean looksHinglish(String s) {
        return s != null && HINGLISH_HINT.matcher(s).find();
    }

    /**
     * Concise, honest, non-repeating fallback reply used when Auto-send cannot use the LLM
     * (e.g. uncaptioned media/.apk/voice note, SKIP output, model error, or no AI configured).
     */
    static String autoFallbackReply(String preset, String incoming, String busyReason, String busyUntil,
                                    boolean isMedia, boolean hasUrl, String lastMe) {
        String p = preset == null ? "CUSTOM" : preset.toUpperCase(Locale.ROOT);
        boolean work = "WORK".equals(p);
        boolean partner = "PARTNER".equals(p);
        boolean family = "FAMILY".equals(p);
        boolean hinglish = !work && looksHinglish(incoming);

        String cleanReason = busyReason == null ? "" : busyReason.trim();
        String cleanUntil = busyUntil == null ? "" : busyUntil.trim();
        if (!cleanReason.isEmpty() || !cleanUntil.isEmpty()) {
            String primary = formatBusyTemplate(cleanReason, cleanUntil, "");
            if (!isRepeatedReply(primary, lastMe)) return primary;
            String r = cleanReason.isEmpty() ? "Busy" : cleanReason;
            String t = cleanUntil.isEmpty() ? " right now" : (" till " + cleanUntil);
            return "Still " + r.toLowerCase(Locale.ROOT) + t + " — will text you as soon as I'm free.";
        }

        String lo = incoming == null ? "" : incoming.toLowerCase(Locale.ROOT);
        String primary;
        String alt;
        if (isMedia) {
            if (lo.contains("missed") && lo.contains("call")) {
                primary = work ? "Missed your call just now — I'll call back shortly."
                        : (hinglish || family) ? "Missed call dekha abhi, thodi der mein call karta hu."
                        : "Missed your call, I'll call you back shortly.";
                alt = "Saw your missed call — calling you back in a bit.";
            } else if (LOCATION_PIN.matcher(incoming == null ? "" : incoming).find()) {
                primary = work ? "Received the location — I'll check it shortly."
                        : (hinglish || family) ? "Location mil gayi, abhi dekhta hu."
                        : "Got the location, checking it in a bit.";
                alt = "Saw the location you sent — will check shortly.";
            } else if (lo.contains("voice") || lo.contains("audio")) {
                primary = work ? "Got your voice note — will listen and reply shortly."
                        : (hinglish || family) ? "Voice note mil gaya, thodi der mein sunke reply karta hu."
                        : "Got your voice note, will listen in a bit and reply.";
                alt = "Will listen to your voice note shortly and get back.";
            } else if (lo.contains("document") || lo.contains(".apk") || lo.contains(".pdf")
                    || lo.contains(".doc") || lo.contains(".xls") || lo.contains(".zip") || lo.contains(".vcf")) {
                primary = work ? "Received the file, thanks — I'll check it shortly."
                        : (hinglish || family) ? "File mil gayi, thodi der mein check karta hu."
                        : "Got the file, I'll check it in a bit.";
                alt = "File received — will review shortly.";
            } else if (lo.contains("sticker") || lo.contains("gif")) {
                primary = work ? "Got it, thanks — will get back shortly."
                        : (hinglish || family) ? "Dekh liya, abhi thoda kaam me hu — thodi der mein baat karta hu."
                        : "Got your sticker — tied up right now, will reply in a bit.";
                alt = (hinglish || family) ? "Thodi der mein message karta hu." : "Saw your message — will reply shortly.";
            } else {
                primary = work ? "Got it, thanks — will check shortly."
                        : (hinglish || family) ? "Dekh liya, thodi der mein check karta hu."
                        : "Got it, will check it in a bit.";
                alt = "Saw what you sent — checking shortly.";
            }
        } else if (hasUrl) {
            primary = work ? "Got the link, thanks — I'll review it shortly."
                    : (hinglish || family) ? "Link mil gaya, thodi der mein dekhta hu."
                    : "Got the link, will check it out shortly.";
            alt = "Link received — checking it soon.";
        } else if (isConfusedOrSerious(incoming)) {
            primary = work ? "Sorry about the confusion — tied up right now and will clarify shortly."
                    : partner ? "Sorry if that was confusing — tied up right now, will call/text properly in a bit."
                    : (hinglish || family) ? "Kuch nahi, bas aise hi message tha — thodi der mein baat karta hu."
                    : "Nothing serious, just an old/random text — will catch up in a bit.";
            alt = (hinglish || family) ? "Abhi thoda kaam mein hu, free hoke baat karta hu."
                    : "Tied up briefly right now — will clarify in a bit.";
        } else if (lo.contains("ghar") || lo.contains("kaise") || lo.contains("kaisa") || lo.contains("kaisi")
                || lo.contains("how are") || lo.contains("kya haal")
                || lo.contains("what's up") || lo.contains("whats up")) {
            primary = work ? "Doing well, thanks! Tied up briefly and will follow up shortly."
                    : family ? (hinglish ? "Sab theek hai, abhi thoda kaam me hu — thodi der mein baat karta hu."
                            : "All good here — just tied up briefly and will get back shortly.")
                    : hinglish ? "Sab badhiya hai, bas abhi thoda kaam mein hu — thodi der mein baat karte hai."
                    : partner ? "Doing okay, just tied up right now — will message you properly soon."
                    : "Doing good! Just a bit busy right now, will catch up soon.";
            alt = (hinglish || family) ? "Sab theek hai yaha, free hote hi message karta hu."
                    : "All good here — wrapping something up and will text back shortly.";
        } else {
            primary = work ? "Got your message — I'm tied up right now and will get back shortly."
                    : family ? (hinglish ? "Haan ji, abhi thoda kaam me hu — thodi der mein reply karta hu."
                            : "Got your message, tied up right now — will reply shortly.")
                    : hinglish ? "Message dekh liya, abhi thoda busy hu — free hoke reply karta hu."
                    : partner ? "Saw your message, just tied up for a bit — I'll reply properly as soon as I'm free."
                    : "Got your message, tied up right now — will reply in a bit.";
            alt = (hinglish || family) ? "Abhi thoda kaam mein hu, thodi der mein text karta hu."
                    : "Saw your text — will get back to you shortly.";
        }
        return isRepeatedReply(primary, lastMe) ? alt : primary;
    }

    static String clip(String s, int max) {
        if (s == null || max <= 1)
            return "";
        String t = s.trim();
        if (t.length() <= max)
            return t;
        int end = max - 1;
        if (end > 0 && Character.isHighSurrogate(t.charAt(end - 1)))
            end--;
        return t.substring(0, end).trim() + "…";
    }

    static String clipTail(String s, int max) {
        if (s == null || max <= 1)
            return "";
        String t = s.trim();
        if (t.length() <= max)
            return t;
        int start = t.length() - max + 1;
        if (start < t.length() && Character.isLowSurrogate(t.charAt(start)))
            start++;
        return "…" + t.substring(start).trim();
    }
}
