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
            String companionVersion) {
        public Snapshot(String installerVersion, String downloadUrl, String pageUrl, String notes) {
            this(installerVersion, downloadUrl, pageUrl, notes, "");
        }
    }

    public record UpdateInfo(
            String localVersion, String remoteVersion, String pageUrl, String notes) {}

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
        String companionVer = extractString(json, "companionVersion");
        if (companionVer == null || companionVer.isBlank()) {
            companionVer = extractCompanionVersionFromFilename(extractString(json, "companionFilename"));
        }
        return Optional.of(
                new Snapshot(ver.trim(), dl, page, notes, companionVer == null ? "" : companionVer.trim()));
    }

    public static String extractCompanionVersionFromFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "";
        }
        String name = filename.trim();
        if (name.endsWith(".jar")) {
            name = name.substring(0, name.length() - 4);
        }
        int dash = name.indexOf('-');
        if (dash >= 0 && dash + 1 < name.length()) {
            String candidate = name.substring(dash + 1).trim();
            if (!candidate.isEmpty() && Character.isDigit(candidate.charAt(0))) {
                return candidate;
            }
        }
        return "";
    }

    /**
     * Compares remote snapshot against installer version (if installed via installer) or
     * real Companion mod version (for manual JAR users without {@code install.properties}).
     */
    public static Optional<UpdateInfo> evaluateUpdate(
            Snapshot latest, String installerVersion, String modVersion) {
        if (latest == null) {
            return Optional.empty();
        }
        boolean hasInstallerVersion =
                installerVersion != null
                        && !installerVersion.isBlank()
                        && !"0.0.0".equals(installerVersion.trim());
        String local;
        String remote;
        if (hasInstallerVersion) {
            local = installerVersion.trim();
            remote = latest.installerVersion();
        } else {
            local = (modVersion == null || modVersion.isBlank()) ? "0.0.0" : modVersion.trim();
            remote =
                    (latest.companionVersion() != null && !latest.companionVersion().isBlank())
                            ? latest.companionVersion()
                            : latest.installerVersion();
        }
        if (!isNewer(remote, local)) {
            return Optional.empty();
        }
        String page =
                latest.pageUrl() == null || latest.pageUrl().isBlank()
                        ? DEFAULT_PAGE_URL
                        : latest.pageUrl();
        String notes = latest.notes() == null ? "" : latest.notes();
        return Optional.of(new UpdateInfo(local, remote, page, notes));
    }

    public static boolean isNewer(String remoteVersion, String localVersion) {
        return compareSemver(remoteVersion, localVersion) > 0;
    }

    /**
     * Numeric semver compare ({@code major.minor.patch}) plus natural alphanumeric comparison of
     * optional {@code -suffix} (e.g. {@code -S9 < -S10}). Missing local is {@code 0.0.0}.
     */
    public static int compareSemver(String left, String right) {
        int[] a = parseSemver(left);
        int[] b = parseSemver(right);
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) {
                return Integer.compare(a[i], b[i]);
            }
        }
        return compareSuffix(extractSuffix(left), extractSuffix(right));
    }

    private static String extractSuffix(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String core = raw.trim();
        int plus = core.indexOf('+');
        if (plus >= 0) {
            core = core.substring(0, plus);
        }
        int dash = core.indexOf('-');
        if (dash < 0 || dash + 1 >= core.length()) {
            return "";
        }
        return core.substring(dash + 1).trim();
    }

    private static int compareSuffix(String left, String right) {
        if (left.equalsIgnoreCase(right)) {
            return 0;
        }
        if (left.isEmpty()) {
            return 1;
        }
        if (right.isEmpty()) {
            return -1;
        }
        int i = 0;
        int j = 0;
        while (i < left.length() && j < right.length()) {
            char cl = left.charAt(i);
            char cr = right.charAt(j);
            boolean dl = Character.isDigit(cl);
            boolean dr = Character.isDigit(cr);
            if (dl && dr) {
                int iEnd = i;
                while (iEnd < left.length() && Character.isDigit(left.charAt(iEnd))) {
                    iEnd++;
                }
                int jEnd = j;
                while (jEnd < right.length() && Character.isDigit(right.charAt(jEnd))) {
                    jEnd++;
                }
                int cmp = compareNumericTokens(left.substring(i, iEnd), right.substring(j, jEnd));
                if (cmp != 0) {
                    return cmp;
                }
                i = iEnd;
                j = jEnd;
            } else if (dl != dr) {
                return dl ? -1 : 1;
            } else {
                char ul = Character.toLowerCase(cl);
                char ur = Character.toLowerCase(cr);
                if (ul != ur) {
                    return Character.compare(ul, ur);
                }
                i++;
                j++;
            }
        }
        return Integer.compare(left.length() - i, right.length() - j);
    }

    private static int compareNumericTokens(String a, String b) {
        String sa = stripLeadingZeros(a);
        String sb = stripLeadingZeros(b);
        if (sa.length() != sb.length()) {
            return Integer.compare(sa.length(), sb.length());
        }
        return sa.compareTo(sb);
    }

    private static String stripLeadingZeros(String s) {
        int idx = 0;
        while (idx < s.length() - 1 && s.charAt(idx) == '0') {
            idx++;
        }
        return s.substring(idx);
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
}
