package dev.fugu.companion.client.update;

import java.util.Optional;

/**
 * Patch-notes channel for the Windows installer / Companion pack.
 * Latest pointer lives on knt5.com; Discord is not the distribution path.
 */
public final class ClientChannel {
    public static final String DEFAULT_CHANNEL_URL = "https://www.knt5.com/client/latest.json";
    public static final String DEFAULT_PAGE_URL = "https://www.knt5.com/#install";

    public record Snapshot(
            String installerVersion,
            String downloadUrl,
            String pageUrl,
            String notes,
            String companionVersion,
            String companionFilename,
            String companionUrl,
            String companionPath,
            String companionSha256,
            long companionSizeBytes,
            String fabricApiVersion,
            String fabricApiFilename,
            String fabricApiUrl,
            String fabricApiPath,
            String fabricApiSha256,
            long fabricApiSizeBytes) {

        public Snapshot {
            installerVersion = installerVersion == null ? "" : installerVersion;
            downloadUrl = downloadUrl == null ? "" : downloadUrl;
            pageUrl = pageUrl == null ? "" : pageUrl;
            notes = notes == null ? "" : notes;
            companionVersion = companionVersion == null ? "" : companionVersion;
            companionFilename = companionFilename == null ? "" : companionFilename;
            companionUrl = companionUrl == null ? "" : companionUrl;
            companionPath = companionPath == null ? "" : companionPath;
            companionSha256 = companionSha256 == null ? "" : companionSha256;
            fabricApiVersion = fabricApiVersion == null ? "" : fabricApiVersion;
            fabricApiFilename = fabricApiFilename == null ? "" : fabricApiFilename;
            fabricApiUrl = fabricApiUrl == null ? "" : fabricApiUrl;
            fabricApiPath = fabricApiPath == null ? "" : fabricApiPath;
            fabricApiSha256 = fabricApiSha256 == null ? "" : fabricApiSha256;
        }

        /** Legacy constructor kept for existing callers. */
        public Snapshot(String installerVersion, String downloadUrl, String pageUrl, String notes) {
            this(
                    installerVersion,
                    downloadUrl,
                    pageUrl,
                    notes,
                    "",
                    "",
                    "",
                    "",
                    "",
                    0L,
                    "",
                    "",
                    "",
                    "",
                    "",
                    0L);
        }
    }

    private ClientChannel() {}

    public static Optional<Snapshot> parse(String json) {
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        String ver = extractString(json, "installerVersion");
        if (ver == null || ver.isBlank()) {
            return Optional.empty();
        }
        String page = extractString(json, "pageUrl");
        if (page == null || page.isBlank()) {
            page = DEFAULT_PAGE_URL;
        }
        String dl = extractString(json, "downloadUrl");
        if (dl == null || dl.isBlank()) {
            String path = extractString(json, "downloadPath");
            if (path != null && !path.isBlank()) {
                dl = "https://www.knt5.com/" + path.replaceFirst("^/", "");
            }
        }
        String notes = extractString(json, "notes");
        String companionVersion = trimOrEmpty(extractString(json, "companionVersion"));
        String companionFilename = trimOrEmpty(extractString(json, "companionFilename"));
        String companionPath = trimOrEmpty(extractString(json, "companionPath"));
        String companionUrl = trimOrEmpty(extractString(json, "companionUrl"));
        if (companionUrl.isEmpty() && !companionPath.isEmpty()) {
            companionUrl = "https://www.knt5.com/" + companionPath.replaceFirst("^/", "");
        }
        String fabricApiVersion = trimOrEmpty(extractString(json, "fabricApiVersion"));
        String fabricApiFilename = trimOrEmpty(extractString(json, "fabricApiFilename"));
        String fabricApiPath = trimOrEmpty(extractString(json, "fabricApiPath"));
        String fabricApiUrl = trimOrEmpty(extractString(json, "fabricApiUrl"));
        if (fabricApiUrl.isEmpty() && !fabricApiPath.isEmpty()) {
            fabricApiUrl = "https://www.knt5.com/" + fabricApiPath.replaceFirst("^/", "");
        }
        return Optional.of(
                new Snapshot(
                        ver.trim(),
                        dl,
                        page,
                        notes,
                        companionVersion,
                        companionFilename,
                        companionUrl,
                        companionPath,
                        trimOrEmpty(extractString(json, "companionSha256")),
                        extractLong(json, "companionSizeBytes"),
                        fabricApiVersion,
                        fabricApiFilename,
                        fabricApiUrl,
                        fabricApiPath,
                        trimOrEmpty(extractString(json, "fabricApiSha256")),
                        extractLong(json, "fabricApiSizeBytes")));
    }

    public static boolean isNewer(String remoteVersion, String localVersion) {
        return compareSemver(remoteVersion, localVersion) > 0;
    }

    /**
     * Numeric semver compare ({@code major.minor.patch}). Missing local is {@code 0.0.0}.
     * Extra suffix after {@code -} is ignored.
     */
    public static int compareSemver(String left, String right) {
        int[] a = parseSemver(left);
        int[] b = parseSemver(right);
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) {
                return Integer.compare(a[i], b[i]);
            }
        }
        return 0;
    }

    static int[] parseSemver(String raw) {
        int[] out = new int[] {0, 0, 0};
        if (raw == null || raw.isBlank()) {
            return out;
        }
        String core = raw.trim();
        int dash = core.indexOf('-');
        if (dash >= 0) {
            core = core.substring(0, dash);
        }
        int plus = core.indexOf('+');
        if (plus >= 0) {
            core = core.substring(0, plus);
        }
        String[] parts = core.split("\\.");
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            String digits = parts[i].replaceAll("[^0-9]", "");
            if (!digits.isEmpty()) {
                try {
                    out[i] = Integer.parseInt(digits);
                } catch (NumberFormatException ignored) {
                    out[i] = 0;
                }
            }
        }
        return out;
    }

    static String extractString(String json, String key) {
        if (json == null) {
            return null;
        }
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int start = i + needle.length();
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        if (start >= json.length() || json.charAt(start) != '"') {
            return null;
        }
        start++;
        StringBuilder sb = new StringBuilder();
        boolean escape = false;
        for (int p = start; p < json.length(); p++) {
            char c = json.charAt(p);
            if (escape) {
                sb.append(c);
                escape = false;
                continue;
            }
            if (c == '\\') {
                escape = true;
                continue;
            }
            if (c == '"') {
                return sb.toString();
            }
            sb.append(c);
        }
        return null;
    }

    /** Sizes may be JSON numbers or quoted numbers; absent/invalid values become {@code 0}. */
    static long extractLong(String json, String key) {
        if (json == null) {
            return 0L;
        }
        String text = extractString(json, key);
        String raw = text;
        if (raw == null) {
            String needle = "\"" + key + "\":";
            int i = json.indexOf(needle);
            if (i < 0) {
                return 0L;
            }
            int start = i + needle.length();
            while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
                start++;
            }
            int end = start;
            while (end < json.length()
                    && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
                end++;
            }
            if (end <= start) {
                return 0L;
            }
            raw = json.substring(start, end);
        }
        if (raw == null) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
