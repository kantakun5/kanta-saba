package dev.fugu.tv.core.runtime;

import java.util.Locale;
import java.util.Optional;

/**
 * Supply-chain ledger entry for a helper binary. Archive and extracted-executable
 * digests are tracked separately, and an unconfirmed pin fails closed: automatic
 * download is only allowed for the Windows x64 user-directory candidate with
 * both pins confirmed. Other platforms are {@link PlacementPolicy#USER_PATH_ONLY}.
 */
public record TvBinaryManifest(
        String toolId,
        String version,
        String providerUrlOrEmpty,
        String licenseName,
        OsFamily osFamily,
        ProcessorArch processorArch,
        PlacementPolicy placementPolicy,
        String archiveSha256Hex,
        String executableSha256Hex,
        String archiveUrlOrEmpty) {

    public enum OsFamily {
        WINDOWS,
        MACOS,
        LINUX,
        OTHER
    }

    public enum ProcessorArch {
        X64,
        ARM64,
        OTHER,
        ANY
    }

    public enum PlacementPolicy {
        AUTO_USER_DIR_CANDIDATE,
        USER_PATH_ONLY
    }

    public TvBinaryManifest {
        toolId = toolId == null ? "" : toolId.trim();
        version = version == null ? "" : version.trim();
        providerUrlOrEmpty = providerUrlOrEmpty == null ? "" : providerUrlOrEmpty.trim();
        licenseName = licenseName == null ? "" : licenseName.trim();
        osFamily = osFamily == null ? OsFamily.OTHER : osFamily;
        processorArch = processorArch == null ? ProcessorArch.OTHER : processorArch;
        placementPolicy = placementPolicy == null ? PlacementPolicy.USER_PATH_ONLY : placementPolicy;
        archiveSha256Hex = normalizeDigest(archiveSha256Hex);
        executableSha256Hex = normalizeDigest(executableSha256Hex);
        archiveUrlOrEmpty = archiveUrlOrEmpty == null ? "" : archiveUrlOrEmpty.trim();
    }

    public static PlacementPolicy placementPolicyFor(String osName, String archName) {
        OsFamily os = parseOs(osName);
        ProcessorArch arch = parseArch(archName);
        return (os == OsFamily.WINDOWS && arch == ProcessorArch.X64)
                ? PlacementPolicy.AUTO_USER_DIR_CANDIDATE
                : PlacementPolicy.USER_PATH_ONLY;
    }

    public static OsFamily parseOs(String osName) {
        if (osName == null) {
            return OsFamily.OTHER;
        }
        String normalized = osName.trim().toLowerCase(Locale.ROOT);
        if (normalized.contains("windows")) {
            return OsFamily.WINDOWS;
        }
        if (normalized.contains("mac") || normalized.contains("darwin")) {
            return OsFamily.MACOS;
        }
        if (normalized.contains("linux")) {
            return OsFamily.LINUX;
        }
        return OsFamily.OTHER;
    }

    public static ProcessorArch parseArch(String archName) {
        if (archName == null) {
            return ProcessorArch.OTHER;
        }
        String normalized = archName.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("x86_64") || normalized.equals("amd64") || normalized.equals("x64")) {
            return ProcessorArch.X64;
        }
        if (normalized.equals("aarch64") || normalized.equals("arm64")) {
            return ProcessorArch.ARM64;
        }
        return ProcessorArch.OTHER;
    }

    public static TvBinaryManifest forOperatingSystem(String toolId, String version, String providerUrlOrEmpty,
            String licenseName, String osName, String archName, String archiveSha256Hex,
            String executableSha256Hex, String archiveUrlOrEmpty) {
        return new TvBinaryManifest(toolId, version, providerUrlOrEmpty, licenseName,
                parseOs(osName), parseArch(archName), placementPolicyFor(osName, archName),
                archiveSha256Hex, executableSha256Hex, archiveUrlOrEmpty);
    }

    public static TvBinaryManifest windowsX64Candidate(String toolId, String version, String providerUrlOrEmpty,
            String licenseName, String archiveSha256Hex, String executableSha256Hex, String archiveUrlOrEmpty) {
        return new TvBinaryManifest(toolId, version, providerUrlOrEmpty, licenseName,
                OsFamily.WINDOWS, ProcessorArch.X64, PlacementPolicy.AUTO_USER_DIR_CANDIDATE,
                archiveSha256Hex, executableSha256Hex, archiveUrlOrEmpty);
    }

    public boolean isArchivePinConfirmed() {
        return isValidSha256Hex(archiveSha256Hex);
    }

    public boolean isExecutablePinConfirmed() {
        return isValidSha256Hex(executableSha256Hex);
    }

    /** Fail-closed: unconfirmed pins, a non-Windows-x64 placement, or a blank/non-HTTPS archive URL all disable auto-download. */
    public boolean isAutoDownloadAllowed() {
        return placementPolicy == PlacementPolicy.AUTO_USER_DIR_CANDIDATE
                && osFamily == OsFamily.WINDOWS
                && processorArch == ProcessorArch.X64
                && isArchivePinConfirmed()
                && isExecutablePinConfirmed()
                && archiveUrlOrEmpty != null
                && archiveUrlOrEmpty.toLowerCase(Locale.ROOT).startsWith("https://");
    }

    public static boolean isValidSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeDigest(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    public static Optional<TvBinaryManifest> findForOperatingSystem(java.util.List<TvBinaryManifest> manifests,
            String osName, String archName) {
        if (manifests == null) {
            return Optional.empty();
        }
        OsFamily os = parseOs(osName);
        ProcessorArch arch = parseArch(archName);
        for (TvBinaryManifest manifest : manifests) {
            if (manifest != null && manifest.osFamily() == os && manifest.processorArch() == arch) {
                return Optional.of(manifest);
            }
        }
        return Optional.empty();
    }
}
