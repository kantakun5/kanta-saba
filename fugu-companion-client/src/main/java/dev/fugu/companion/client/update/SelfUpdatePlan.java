package dev.fugu.companion.client.update;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure validation of a self-update target taken from {@link ClientChannel.Snapshot}.
 * Invalid Companion data yields no plan (caller falls back to the legacy page notice);
 * invalid Fabric API data only drops that optional patch.
 */
public final class SelfUpdatePlan {
    public static final long MAX_COMPANION_BYTES = 100L * 1024 * 1024;
    public static final long MAX_FABRIC_API_BYTES = 20L * 1024 * 1024;

    public record Patch(String filename, String url, String sha256, long sizeBytes) {
        public Patch {
            filename = filename == null ? "" : filename.trim();
            url = url == null ? "" : url.trim();
            sha256 = sha256 == null ? "" : sha256.trim().toLowerCase(Locale.ROOT);
        }
    }

    public record Plan(
            String currentVersion, String targetVersion, Patch companion, Optional<Patch> fabricApi) {
        public Plan {
            currentVersion = currentVersion == null ? "" : currentVersion.trim();
            targetVersion = targetVersion == null ? "" : targetVersion.trim();
            fabricApi = fabricApi == null ? Optional.empty() : fabricApi;
        }

        public List<Patch> patches() {
            List<Patch> out = new ArrayList<>(2);
            if (companion != null) {
                out.add(companion);
            }
            fabricApi.ifPresent(out::add);
            return List.copyOf(out);
        }
    }

    private SelfUpdatePlan() {}

    public static Optional<Plan> create(ClientChannel.Snapshot snapshot, String currentModVersion) {
        if (snapshot == null || currentModVersion == null || currentModVersion.isBlank()) {
            return Optional.empty();
        }
        String target = snapshot.companionVersion() == null ? "" : snapshot.companionVersion().trim();
        if (target.isEmpty() || !isSafeVersionToken(target)) {
            return Optional.empty();
        }
        if (!ClientChannel.isNewer(target, currentModVersion.trim())) {
            return Optional.empty();
        }
        Optional<Patch> companion =
                validPatch(
                        snapshot.companionFilename(),
                        snapshot.companionUrl(),
                        snapshot.companionSha256(),
                        snapshot.companionSizeBytes(),
                        MAX_COMPANION_BYTES);
        if (companion.isEmpty()) {
            return Optional.empty();
        }
        Optional<Patch> fabricApi =
                validPatch(
                        snapshot.fabricApiFilename(),
                        snapshot.fabricApiUrl(),
                        snapshot.fabricApiSha256(),
                        snapshot.fabricApiSizeBytes(),
                        MAX_FABRIC_API_BYTES);
        return Optional.of(
                new Plan(currentModVersion.trim(), target, companion.get(), fabricApi));
    }

    private static Optional<Patch> validPatch(
            String filename, String url, String sha256, long sizeBytes, long maxBytes) {
        if (!isValidJarFilename(filename)
                || !isValidDownloadUrl(url)
                || !isValidSha256(sha256)
                || sizeBytes <= 0
                || sizeBytes > maxBytes) {
            return Optional.empty();
        }
        return Optional.of(
                new Patch(filename.trim(), url.trim(), sha256.trim(), sizeBytes));
    }

    public static boolean isValidDownloadUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String value = raw.trim();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == '\\') {
                return false;
            }
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        String host = uri.getHost();
        if (host == null
                || !("www.knt5.com".equalsIgnoreCase(host) || "knt5.com".equalsIgnoreCase(host))) {
            return false;
        }
        if (uri.getUserInfo() != null) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return false;
        }
        if (uri.getFragment() != null || uri.getRawQuery() != null) {
            return false;
        }
        String path = uri.getPath();
        if (path == null || path.length() <= 1 || !path.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return false;
        }
        return true;
    }

    public static boolean isValidJarFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return false;
            }
        }
        String name = raw.trim();
        if (name.length() <= 4 || name.contains("..")) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c < 0x20 || c == 0x7f || "<>:\"|?*".indexOf(c) >= 0) {
                return false;
            }
        }
        if (isWindowsReservedName(name)) {
            return false;
        }
        return name.toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    /** Windows device names stay reserved even with an extension (CON.jar, nul.txt, ...). */
    public static boolean isWindowsReservedName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String base = name.trim().split("\\.", 2)[0].toUpperCase(Locale.ROOT);
        return switch (base) {
            case "CON", "PRN", "AUX", "NUL",
                    "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
                    "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9" -> true;
            default -> false;
        };
    }

    public static boolean isValidSha256(String raw) {
        if (raw == null) {
            return false;
        }
        String value = raw.trim();
        if (value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** Version tokens end up in directory names; keep them traversal-safe. */
    public static boolean isSafeVersionToken(String raw) {
        if (raw == null || raw.isBlank() || raw.contains("..")) {
            return false;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ok =
                    (c >= 'a' && c <= 'z')
                            || (c >= 'A' && c <= 'Z')
                            || (c >= '0' && c <= '9')
                            || c == '.'
                            || c == '-'
                            || c == '+'
                            || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
