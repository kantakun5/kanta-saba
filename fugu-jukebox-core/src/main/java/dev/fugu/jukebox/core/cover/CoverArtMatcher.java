package dev.fugu.jukebox.core.cover;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cover-art query normalization, unofficial-version filtering, candidate scoring
 * (duration diff <= 8000ms and normalized title/artist similarity >= 0.55),
 * and yt-dlp official square thumbnail validation.
 */
public final class CoverArtMatcher {
    public static final long MAX_DURATION_DIFF_MS = 8_000L;
    public static final double MIN_SIMILARITY = 0.55;
    public static final double MAX_SQUARE_ASPECT_DIFF = 0.05;
    public static final int MIN_SQUARE_DIMENSION_PX = 300;

    public record NormalizedQuery(String artist, String title, String cleanedRaw) {
        public NormalizedQuery {
            artist = artist == null ? "" : artist;
            title = title == null ? "" : title;
            cleanedRaw = cleanedRaw == null ? "" : cleanedRaw;
        }
    }

    public record CoverCandidate(String artist, String title, long durationMs, String imageUrl) {
        public CoverCandidate {
            artist = artist == null ? "" : artist;
            title = title == null ? "" : title;
            imageUrl = imageUrl == null ? "" : imageUrl;
        }
    }

    public record MatchScore(boolean accepted, double similarity, long durationDiffMs, String rejectReason) {
    }

    // Bracketed noise tags: [MV], (Official Video), 【歌詞付き】, 「Official Audio」, etc.
    private static final Pattern BRACKETED_NOISE = Pattern.compile(
            "(?i)([\\[\\(\\{【〔『（])\\s*(?:" +
                    "official\\s*(?:music\\s*)?(?:video|audio|mv|m/v|pv|visualizer|lyric\\s*video|lyrics)" +
                    "|music\\s*video|lyric\\s*video|lyrics?|mv|m/v|pv|audio|visualizer" +
                    "|hd|4k|8k|1080p|720p|60fps|hq|full(?:\\s*ver(?:sion)?)?|short\\s*ver(?:sion)?" +
                    "|歌詞付き|歌詞付|歌詞|字幕付き|字幕|公式(?:mv|動画)?|高音質|高画質|フル" +
                    ")\\s*([\\]\\)\\}】〕』）])"
    );

    // Trailing unbracketed noise markers
    private static final Pattern TRAILING_NOISE = Pattern.compile(
            "(?i)(?:\\s*[-|/]\\s*|\\s+)(?:" +
                    "official\\s*(?:music\\s*)?(?:video|audio|mv|m/v|pv|visualizer|lyric\\s*video)" +
                    "|music\\s*video|lyric\\s*video|official\\s*channel" +
                    "|\\bhd\\b|\\b4k\\b|\\b8k\\b|\\b1080p\\b|\\b60fps\\b" +
                    ")\\s*$"
    );

    private static final Pattern UPLOADER_SUFFIX = Pattern.compile(
            "(?i)(?:\\s*-\\s*topic$|\\s*vevo$|\\s*official(?:\\s*(?:channel|music))?$|\\s*公式(?:チャンネル)?$)"
    );

    // Japanese / CJK unofficial markers (substring match safe)
    private static final String[] CJK_UNOFFICIAL_KEYWORDS = {
            "歌ってみた", "うたってみた", "弾いてみた", "ひいてみた", "叩いてみた", "吹いてみた", "踊ってみた",
            "作業用bgm", "作業用", "ピアノ", "オルゴール", "チップチューン", "カラオケ",
            "カバー", "リミックス", "アレンジ", "ナイトコア", "メドレー", "耳コピ"
    };

    // ASCII unofficial markers requiring non-alphanumeric word boundaries to avoid false positives (e.g. Madeon, Discovery)
    private static final Pattern ASCII_UNOFFICIAL_PATTERN = Pattern.compile(
            "(?i)(?:^|[^a-z0-9])(?:" +
                    "cover(?:ed|s)?|remix(?:ed|es)?|nightcore|arranged|arrange(?:ment)?|mad" +
                    "|acoustic\\s*ver(?:sion|\\.)?|piano\\s*ver(?:sion|\\.)?" +
                    "|sped\\s*up|speed\\s*up|slowed(?:\\s*(?:\\+|&|and)\\s*reverb)?" +
                    "|8d\\s*audio|mashup|bootleg|karaoke|off\\s*vocal|bass\\s*boosted|8-?bit" +
                    ")(?:$|[^a-z0-9])"
    );

    private static final Pattern JAPANESE_QUOTE_PAIR = Pattern.compile("^(.+?)\\s*「([^」]+)」\\s*$");
    private static final Pattern DASH_SEPARATOR = Pattern.compile("\\s+[-–—―]\\s+");
    private static final Pattern SLASH_SEPARATOR = Pattern.compile("\\s+/\\s+");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern NON_ALNUM_OR_CJK = Pattern.compile("[^\\p{L}\\p{Nd}]+");

    private CoverArtMatcher() {
    }

    public static NormalizedQuery normalizeQuery(String rawTitle, String uploaderOrArtist) {
        String cleanedTitle = stripNoise(rawTitle);
        String cleanedUploader = cleanUploader(uploaderOrArtist);

        if (cleanedTitle.isEmpty()) {
            return new NormalizedQuery(cleanedUploader, "", "");
        }

        // Pattern 1: Artist「Title」
        Matcher jpQuote = JAPANESE_QUOTE_PAIR.matcher(cleanedTitle);
        if (jpQuote.matches()) {
            String artist = jpQuote.group(1).trim();
            String title = jpQuote.group(2).trim();
            if (!artist.isEmpty() && !title.isEmpty()) {
                return new NormalizedQuery(artist, title, cleanedTitle);
            }
        }

        // Pattern 2: Artist - Title (standard dash separator)
        Matcher dash = DASH_SEPARATOR.matcher(cleanedTitle);
        if (dash.find()) {
            String left = cleanedTitle.substring(0, dash.start()).trim();
            String right = cleanedTitle.substring(dash.end()).trim();
            if (!left.isEmpty() && !right.isEmpty()) {
                return new NormalizedQuery(left, right, cleanedTitle);
            }
        }

        // Pattern 3: Artist / Title
        Matcher slash = SLASH_SEPARATOR.matcher(cleanedTitle);
        if (slash.find()) {
            String left = cleanedTitle.substring(0, slash.start()).trim();
            String right = cleanedTitle.substring(slash.end()).trim();
            if (!left.isEmpty() && !right.isEmpty()) {
                return new NormalizedQuery(left, right, cleanedTitle);
            }
        }

        return new NormalizedQuery(cleanedUploader, cleanedTitle, cleanedTitle);
    }

    /**
     * Detects unofficial versions (covers, utattemita, remixes, nightcore, MAD, piano, sped up, etc.)
     * for which automatic official cover-art web search should be skipped.
     */
    public static boolean isUnofficialVersion(String rawTitle, String uploaderOrArtist) {
        return containsUnofficialMarker(rawTitle) || containsUnofficialMarker(uploaderOrArtist);
    }

    public static MatchScore scoreCandidate(
            NormalizedQuery query,
            long targetDurationMs,
            CoverCandidate candidate
    ) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(candidate, "candidate");

        long durationDiff = (targetDurationMs > 0L && candidate.durationMs() > 0L)
                ? Math.abs(targetDurationMs - candidate.durationMs())
                : 0L;
        if (targetDurationMs > 0L && candidate.durationMs() > 0L && durationDiff > MAX_DURATION_DIFF_MS) {
            return new MatchScore(false, 0.0, durationDiff, "duration_diff_exceeded");
        }

        double titleSim = similarity(query.title(), candidate.title());
        double combined;
        if (!query.artist().isEmpty() && !candidate.artist().isEmpty()) {
            double artistSim = similarity(query.artist(), candidate.artist());
            double direct = 0.65 * titleSim + 0.35 * artistSim;
            // Also test swapped Artist/Title order (common on YouTube) with slight preference for direct order
            double swappedTitle = similarity(query.artist(), candidate.title());
            double swappedArtist = similarity(query.title(), candidate.artist());
            double swapped = (0.65 * swappedTitle + 0.35 * swappedArtist) * 0.95;
            combined = Math.max(direct, swapped);
        } else {
            combined = titleSim;
        }

        if (combined < MIN_SIMILARITY) {
            return new MatchScore(false, combined, durationDiff, "similarity_below_threshold");
        }
        return new MatchScore(true, combined, durationDiff, "");
    }

    /**
     * Validates a yt-dlp thumbnail as an official square album artwork:
     * |w - h| / max(w, h) <= 0.05 and min(w, h) >= 300.
     */
    public static boolean isOfficialSquareThumbnail(int width, int height) {
        if (width <= 0 || height <= 0) {
            return false;
        }
        int min = Math.min(width, height);
        int max = Math.max(width, height);
        if (min < MIN_SQUARE_DIMENSION_PX) {
            return false;
        }
        return ((double) Math.abs(width - height) / (double) max) <= MAX_SQUARE_ASPECT_DIFF;
    }

    public static double similarity(String a, String b) {
        String na = canonicalForComparison(a);
        String nb = canonicalForComparison(b);
        if (na.isEmpty() || nb.isEmpty()) {
            return 0.0;
        }
        if (na.equals(nb)) {
            return 1.0;
        }
        int maxLen = Math.max(na.length(), nb.length());
        int dist = levenshtein(na, nb);
        double levSim = 1.0 - ((double) dist / (double) maxLen);
        double diceSim = bigramDice(na, nb);
        return Math.max(0.0, Math.min(1.0, 0.5 * levSim + 0.5 * diceSim));
    }

    private static boolean containsUnofficialMarker(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String norm = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String kw : CJK_UNOFFICIAL_KEYWORDS) {
            if (norm.contains(kw)) {
                return true;
            }
        }
        return ASCII_UNOFFICIAL_PATTERN.matcher(norm).find();
    }

    private static String stripNoise(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        // Iteratively remove stacked noise tags like "[MV] (Official Video) [4K]"
        String prev;
        do {
            prev = s;
            s = BRACKETED_NOISE.matcher(s).replaceAll(" ");
            s = TRAILING_NOISE.matcher(s).replaceAll("");
            s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        } while (!s.equals(prev));
        return s;
    }

    private static String cleanUploader(String uploader) {
        if (uploader == null || uploader.isBlank()) {
            return "";
        }
        String s = Normalizer.normalize(uploader, Normalizer.Form.NFKC).trim();
        s = UPLOADER_SUFFIX.matcher(s).replaceAll("").trim();
        return MULTI_SPACE.matcher(s).replaceAll(" ").trim();
    }

    private static String canonicalForComparison(String s) {
        if (s == null || s.isBlank()) {
            return "";
        }
        String norm = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return NON_ALNUM_OR_CJK.matcher(norm).replaceAll("");
    }

    private static int levenshtein(String a, String b) {
        int n = a.length();
        int m = b.length();
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            curr[0] = i;
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = (ca == b.charAt(j - 1)) ? 0 : 1;
                int del = prev[j] + 1;
                int ins = curr[j - 1] + 1;
                int sub = prev[j - 1] + cost;
                curr[j] = Math.min(Math.min(del, ins), sub);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[m];
    }

    private static double bigramDice(String a, String b) {
        if (a.length() < 2 || b.length() < 2) {
            return a.equals(b) ? 1.0 : 0.0;
        }
        Set<String> setA = new HashSet<>();
        for (int i = 0; i < a.length() - 1; i++) {
            setA.add(a.substring(i, i + 2));
        }
        Set<String> setB = new HashSet<>();
        for (int i = 0; i < b.length() - 1; i++) {
            setB.add(b.substring(i, i + 2));
        }
        int overlap = 0;
        for (String bg : setA) {
            if (setB.contains(bg)) {
                overlap++;
            }
        }
        return (2.0 * overlap) / (setA.size() + setB.size());
    }
}
