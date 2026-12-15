package dev.fugu.blocks.anchor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Stage 2 Round 2 N-9: the Gateway area probe returns the real
 * disk-observed generation (derived from the observed file state), never
 * the caller's expected generation, so the {@link AnchorPublishGate}
 * generation CAS genuinely rejects a Gateway file that changed between
 * capture and publish.
 */
class GatewayDiskFileProbeTest {
    @TempDir
    Path tempDir;

    /** Minimal PNG bytes with a valid IHDR (96x16 strip): the probe reads magic + IHDR. */
    private static byte[] pngBytes(int width, int height, byte fill) {
        byte[] bytes = new byte[40];
        int[] magic = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < magic.length; i++) {
            bytes[i] = (byte) magic[i];
        }
        bytes[11] = 13;
        bytes[12] = 'I';
        bytes[13] = 'H';
        bytes[14] = 'D';
        bytes[15] = 'R';
        bytes[16] = (byte) (width >>> 24);
        bytes[17] = (byte) (width >>> 16);
        bytes[18] = (byte) (width >>> 8);
        bytes[19] = (byte) width;
        bytes[20] = (byte) (height >>> 24);
        bytes[21] = (byte) (height >>> 16);
        bytes[22] = (byte) (height >>> 8);
        bytes[23] = (byte) height;
        bytes[24] = 8;
        for (int i = 25; i < bytes.length; i++) {
            bytes[i] = fill;
        }
        return bytes;
    }

    private static ExternalEvidenceReader.EvidenceRequest request(long expectedGen) {
        return new ExternalEvidenceReader.EvidenceRequest("bnd-1", 0L, 0L, expectedGen);
    }

    @Test
    void probeObservedGenIsDiskDerivedNotExpectedEchoAndTracksContent() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("gw-root"));
        Path worldDir = Files.createDirectories(root.resolve("world"));
        byte[] png = pngBytes(96, 16, (byte) 0);
        String sha = Sha256.hex(Sha256.digest(png));
        Files.write(worldDir.resolve(sha + ".png"), png);
        var probe = GatewayDiskFileProbe.world(root, sha);

        var first = probe.probe(request(111L));
        assertEquals(IndependentEvidenceArea.GATEWAY, first.area());
        assertTrue(first.readable(), first.probeState());
        assertEquals(GatewayDiskProbeState.PRESENT_VERIFIED.name(), first.probeState());
        assertNotEquals(111L, first.targetObservedGen(),
                "observed generation must come from the disk, not from the request expectation");

        var second = probe.probe(request(222L));
        assertEquals(first.targetObservedGen(), second.targetObservedGen(),
                "identical disk state yields the identical observed generation for any expectation");
        assertEquals(first.evidenceDigestSha256(), second.evidenceDigestSha256());

        // Same dimensions/size, different content: the observed generation moves.
        byte[] changed = pngBytes(96, 16, (byte) 9);
        String changedSha = Sha256.hex(Sha256.digest(changed));
        Files.write(worldDir.resolve(changedSha + ".png"), changed);
        var changedProbe = GatewayDiskFileProbe.world(root, changedSha);
        var third = changedProbe.probe(request(111L));
        assertNotEquals(first.targetObservedGen(), third.targetObservedGen());
        assertNotEquals(first.evidenceDigestSha256(), third.evidenceDigestSha256());
    }

    @Test
    void anchorPublishGateCasRejectsWhenGatewayFileChangedAfterCapture() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("gw-root"));
        Path worldDir = Files.createDirectories(root.resolve("world"));
        byte[] png = pngBytes(96, 16, (byte) 0);
        String sha = Sha256.hex(Sha256.digest(png));
        Files.write(worldDir.resolve(sha + ".png"), png);
        var probe = GatewayDiskFileProbe.world(root, sha);
        long capturedGen = probe.probe(request(0L)).targetObservedGen();

        var gate = new RuntimeExecutionGate();
        var reader = DelegatingExternalEvidenceReader.of(IndependentEvidenceArea.GATEWAY, probe);
        var permit = gate.grantPermit(
                "bnd-1", "INIT_EMPTY_PUBLISH", "INIT",
                EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "bnd-1", true).orElseThrow();
        var command = AnchorPublishGate.PublishCommand.builder(reader, request(capturedGen), permit)
                .expectedTargetObservedGen(capturedGen)
                .checkpointFactory(evidence -> null)
                .inventoryBaseAnchorSeq(1L)
                .build();

        // Unchanged disk state: the CAS sees the captured generation and
        // proceeds past it (the null checkpoint factory then halts the
        // publish, which proves the generation check itself passed).
        var wal = new ExternalWalStore(tempDir.resolve("wal-unchanged"), directory -> {});
        var publishGate = new AnchorPublishGate(wal, gate);
        var unchanged = publishGate.publishWithEvidence(command);
        assertNotEquals(AnchorPublishGate.PublishStatus.REJECTED_TARGET_GENERATION_MISMATCH,
                unchanged.status(), unchanged.detail());

        // Disk state changes after capture: the same expected generation is
        // now rejected by the CAS instead of matching itself.
        byte[] changed = pngBytes(96, 16, (byte) 9);
        String changedSha = Sha256.hex(Sha256.digest(changed));
        Files.write(worldDir.resolve(changedSha + ".png"), changed);
        var changedProbe = GatewayDiskFileProbe.world(root, changedSha);
        var changedReader = DelegatingExternalEvidenceReader.of(
                IndependentEvidenceArea.GATEWAY, changedProbe);
        var gate2 = new RuntimeExecutionGate();
        var permit2 = gate2.grantPermit(
                "bnd-1", "INIT_EMPTY_PUBLISH", "INIT",
                EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "bnd-1", true).orElseThrow();
        var wal2 = new ExternalWalStore(tempDir.resolve("wal-changed"), directory -> {});
        var command2 = AnchorPublishGate.PublishCommand.builder(changedReader, request(capturedGen), permit2)
                .expectedTargetObservedGen(capturedGen)
                .checkpointFactory(evidence -> null)
                .inventoryBaseAnchorSeq(1L)
                .build();
        var changedResult = new AnchorPublishGate(wal2, gate2).publishWithEvidence(command2);
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_TARGET_GENERATION_MISMATCH,
                changedResult.status(), changedResult.detail());
    }
}
