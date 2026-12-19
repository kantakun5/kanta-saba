package dev.fugu.blocks.anchor;

import dev.fugu.blocks.model.GatewayDiskProbeEvidence;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Gateway real-disk probe (B-233b design 2.2.2): observes
 * {@code --blocks-root/world/<sha256>.png} or
 * {@code --blocks-root/draft/<draftId>/...} directly on disk and maps the
 * result onto {@link GatewayDiskProbeState}. Only real-disk primary values
 * (bytes, SHA-256, PNG strip dimensions, draft meta triple) enter the
 * evidence; Blocks-derived expiry/generation values are excluded by design.
 *
 * <p>Root/file absence conventions: a missing file under an existing root is
 * {@code ABSENT_PROVED}; a missing/unreadable root or any I/O failure is
 * {@code UNREADABLE_UNKNOWN} (class-0 head stop). Symlinks are never followed.
 */
public final class GatewayDiskFileProbe implements ExternalEvidenceReader.AreaProbe {

    private final Path blocksRoot;
    private final String relPath;
    private final boolean draft;

    public GatewayDiskFileProbe(Path blocksRoot, String relPath, boolean draft) {
        if (blocksRoot == null) {
            throw new IllegalArgumentException("blocksRoot must not be null");
        }
        if (relPath == null || relPath.isBlank()) {
            throw new IllegalArgumentException("relPath must not be blank");
        }
        this.blocksRoot = blocksRoot.toAbsolutePath().normalize();
        this.relPath = relPath;
        this.draft = draft;
    }

    public static GatewayDiskFileProbe world(Path blocksRoot, String sha256) {
        return new GatewayDiskFileProbe(blocksRoot, "world/" + sha256 + ".png", false);
    }

    public static GatewayDiskFileProbe draftFile(Path blocksRoot, String draftId, String sha256) {
        return new GatewayDiskFileProbe(
                blocksRoot, "draft/" + draftId + "/" + sha256 + ".png", true);
    }

    /** Direct model-level observation (also usable by the startup classifier lane). */
    public GatewayDiskProbeEvidence observe() {
        Path root = blocksRoot;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root)) {
            return GatewayDiskProbeEvidence.unreadableUnknown(relPath);
        }
        Path target = root.resolve(relPath).normalize();
        if (!target.startsWith(root)) {
            return GatewayDiskProbeEvidence.presentCorruptOrMismatch(relPath, 0L, null, 0, 0);
        }
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return GatewayDiskProbeEvidence.absentProved(relPath);
        }
        if (Files.isSymbolicLink(target) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return GatewayDiskProbeEvidence.presentCorruptOrMismatch(relPath, 0L, null, 0, 0);
        }
        try {
            byte[] bytes = Files.readAllBytes(target);
            String sha = Sha256.hex(Sha256.digest(bytes));
            int[] dims = pngDimensions(bytes);
            if (dims == null) {
                return GatewayDiskProbeEvidence.presentCorruptOrMismatch(relPath, bytes.length, sha, 0, 0);
            }
            if (draft) {
                Path meta = target.resolveSibling("meta.properties");
                if (!Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(meta)) {
                    return GatewayDiskProbeEvidence.presentCorruptOrMismatch(
                            relPath, bytes.length, sha, dims[0], dims[1]);
                }
                Properties props = new Properties();
                try (var reader = Files.newBufferedReader(meta, StandardCharsets.UTF_8)) {
                    props.load(reader);
                }
                String owner = props.getProperty("ownerUuid");
                long created = parseLongOr(props.getProperty("createdEpochSec"), -1L);
                long expires = parseLongOr(props.getProperty("expiresEpochSec"), -1L);
                if (owner == null || created < 0 || expires < 0) {
                    return GatewayDiskProbeEvidence.presentCorruptOrMismatch(
                            relPath, bytes.length, sha, dims[0], dims[1]);
                }
                try {
                    return GatewayDiskProbeEvidence.presentVerifiedDraft(
                            relPath, bytes.length, sha, dims[0], dims[1], owner, created, expires);
                } catch (IllegalArgumentException ex) {
                    return GatewayDiskProbeEvidence.presentCorruptOrMismatch(
                            relPath, bytes.length, sha, dims[0], dims[1]);
                }
            }
            try {
                return GatewayDiskProbeEvidence.presentVerifiedWorld(
                        relPath, bytes.length, sha, dims[0], dims[1]);
            } catch (IllegalArgumentException ex) {
                // Readable file whose dimensions are not a valid 6W x W strip.
                return GatewayDiskProbeEvidence.presentCorruptOrMismatch(
                        relPath, bytes.length, sha, dims[0], dims[1]);
            }
        } catch (IOException | RuntimeException ex) {
            return GatewayDiskProbeEvidence.unreadableUnknown(relPath);
        }
    }

    @Override
    public ExternalEvidenceReader.AreaEvidence probe(ExternalEvidenceReader.EvidenceRequest request) {
        GatewayDiskProbeEvidence evidence = observe();
        String canonical = evidence.state().name()
                + "|" + evidence.relPath()
                + "|" + evidence.diskBytes()
                + "|" + evidence.diskSha256()
                + "|" + evidence.pngWidth() + "x" + evidence.pngHeight()
                + "|" + evidence.metaOwnerUuid()
                + "|" + evidence.metaCreatedEpochSec()
                + "|" + evidence.metaExpiresEpochSec();
        String digest = Sha256.hexOfUtf8(canonical);
        boolean readable = evidence.state() != GatewayDiskProbeState.UNREADABLE_UNKNOWN;
        return new ExternalEvidenceReader.AreaEvidence(
                IndependentEvidenceArea.GATEWAY,
                readable,
                evidence.state().name(),
                // N-9: the real disk-observed generation, derived deterministically
                // from the observed file state above. It is never the caller's
                // expected generation, so the publish-gate CAS really detects
                // a Gateway file state change between capture and publish.
                observedGenFromDigest(digest),
                digest,
                readable ? java.util.Set.of() : java.util.Set.of(
                        "UNREADABLE_UNKNOWN:GATEWAY:" + request.targetId()));
    }

    /**
     * Deterministic real-observed generation derived from an evidence digest:
     * the first 15 hex digits (60 bits, always {@code >= 0} and far below the
     * {@code Long.MAX_VALUE - 1} cross-area conflict sentinel). Identical disk
     * state yields the identical generation; any observed change (state,
     * bytes, SHA-256, dimensions, meta triple) yields a different one.
     */
    static long observedGenFromDigest(String digestSha256) {
        if (digestSha256 == null || digestSha256.length() < 15) {
            return 0L;
        }
        try {
            return Long.parseUnsignedLong(digestSha256.substring(0, 15), 16);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /** PNG IHDR dimensions, or null when the bytes are not a PNG with an IHDR. */
    static int[] pngDimensions(byte[] bytes) {
        if (bytes.length < 24) {
            return null;
        }
        int[] magic = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < magic.length; i++) {
            if ((bytes[i] & 0xFF) != magic[i]) {
                return null;
            }
        }
        // IHDR chunk type at offset 12..15 must be "IHDR"; width/height BE at 16/20.
        if (bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') {
            return null;
        }
        int w = ((bytes[16] & 0xFF) << 24) | ((bytes[17] & 0xFF) << 16)
                | ((bytes[18] & 0xFF) << 8) | (bytes[19] & 0xFF);
        int h = ((bytes[20] & 0xFF) << 24) | ((bytes[21] & 0xFF) << 16)
                | ((bytes[22] & 0xFF) << 8) | (bytes[23] & 0xFF);
        return new int[] {w, h};
    }

    private static long parseLongOr(String value, long fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
