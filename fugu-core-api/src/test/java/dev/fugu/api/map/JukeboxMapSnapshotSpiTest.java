package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JukeboxMapSnapshotSpiTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000021");

    private static JukeboxMapSnapshotSpi.JukeboxSessionSnapshot snapshot(
            JukeboxMapSnapshotSpi.JukeboxMode mode, byte[] viz) {
        return new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                "session-1",
                mode,
                OWNER,
                "owner",
                "world",
                1.0,
                64.0,
                2.0,
                16.0,
                "Track",
                "Artist",
                "",
                "",
                100L,
                1_000L,
                false,
                viz);
    }

    @Test
    void enumShapeAndVanillaDiscAllowsEmptyHashes() {
        assertEquals(3, JukeboxMapSnapshotSpi.JukeboxMode.values().length);
        assertEquals(2, JukeboxMapSnapshotSpi.JukeboxMediaKind.values().length);
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot vanilla =
                snapshot(JukeboxMapSnapshotSpi.JukeboxMode.VANILLA_DISC, new byte[0]);
        assertEquals("", vanilla.audioHash());
        assertEquals("", vanilla.coverHash());
        assertEquals(0, vanilla.vizSample8().length);
        assertEquals(8, JukeboxMapSnapshotSpi.JukeboxSessionSnapshot.MAX_VIZ_SAMPLE_BYTES);
    }

    @Test
    void vizSample8IsDefensivelyCopiedBothWays() {
        byte[] source = new byte[] {1, 2, 3, 4, 5, 6, 7, 8};
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot session =
                snapshot(JukeboxMapSnapshotSpi.JukeboxMode.PLACED, source);
        source[0] = 99;
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, session.vizSample8());

        byte[] leaked = session.vizSample8();
        leaked[0] = 42;
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, session.vizSample8());
    }

    @Test
    void vizSample8LengthBoundariesAndNull() {
        assertEquals(
                8,
                snapshot(JukeboxMapSnapshotSpi.JukeboxMode.PLACED, new byte[8]).vizSample8().length);
        assertThrows(
                IllegalArgumentException.class,
                () -> snapshot(JukeboxMapSnapshotSpi.JukeboxMode.PLACED, new byte[9]));
        assertThrows(
                NullPointerException.class,
                () -> snapshot(JukeboxMapSnapshotSpi.JukeboxMode.PLACED, null));
    }

    @Test
    void sessionEqualsHashCodeCoverVizContent() {
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot first =
                snapshot(JukeboxMapSnapshotSpi.JukeboxMode.BACKPACK, new byte[] {1, 2, 3});
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot same =
                snapshot(JukeboxMapSnapshotSpi.JukeboxMode.BACKPACK, new byte[] {1, 2, 3});
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot differentViz =
                snapshot(JukeboxMapSnapshotSpi.JukeboxMode.BACKPACK, new byte[] {1, 2, 4});

        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertNotEquals(first, differentViz);
        assertTrue(first.toString().contains("session-1"));
        assertTrue(first.toString().contains("[1, 2, 3]"));
    }

    @Test
    void sessionValidatesRangesAndNulls() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                Double.NaN, 0, 0, 1,
                                "t", "a", "h", "c",
                                0, 0, false, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                0, 0, 0, -1,
                                "t", "a", "h", "c",
                                0, 0, false, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                0, 0, 0, Double.POSITIVE_INFINITY,
                                "t", "a", "h", "c",
                                0, 0, false, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                0, 0, 0, 1,
                                "t", "a", "h", "c",
                                -1, 0, false, new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                0, 0, 0, 1,
                                "t", "a", "h", "c",
                                0, -1, false, new byte[0]));
        assertThrows(
                NullPointerException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                null,
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                0, 0, 0, 1,
                                "t", "a", "h", "c",
                                0, 0, false, new byte[0]));
        assertThrows(
                NullPointerException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s", null, OWNER, "o", "w",
                                0, 0, 0, 1,
                                "t", "a", "h", "c",
                                0, 0, false, new byte[0]));
        assertThrows(
                NullPointerException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                null, "o", "w",
                                0, 0, 0, 1,
                                "t", "a", "h", "c",
                                0, 0, false, new byte[0]));
        assertThrows(
                NullPointerException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                0, 0, 0, 1,
                                null, "a", "h", "c",
                                0, 0, false, new byte[0]));
        assertThrows(
                NullPointerException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot(
                                "s",
                                JukeboxMapSnapshotSpi.JukeboxMode.PLACED,
                                OWNER, "o", "w",
                                0, 0, 0, 1,
                                "t", "a", null, "c",
                                0, 0, false, new byte[0]));
    }

    @Test
    void readTokenResultCouplesAllowedFlagWithTokenPresence() {
        // Valid boundaries: denied without a token, allowed with one, expiresAtMs == 0.
        JukeboxMapSnapshotSpi.JukeboxReadTokenResult denied =
                new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(false, "denied", "", "hash", 0L);
        assertFalse(denied.allowed());
        JukeboxMapSnapshotSpi.JukeboxReadTokenResult allowed =
                new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(true, "", "tok", "hash", 0L);
        assertTrue(allowed.allowed());

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(
                                false, "denied", "tok", "hash", 0L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(
                                true, "", "", "hash", 0L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(
                                true, "", "tok", "hash", -1L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(
                                false, "denied", "", "hash", -1L));

        // toString must never leak the bearer token.
        JukeboxMapSnapshotSpi.JukeboxReadTokenResult secret =
                new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(
                        true, "", "super-secret-token-xyz", "hash", 999L);
        assertFalse(secret.toString().contains("super-secret-token-xyz"));
        assertTrue(secret.toString().contains("bearerToken=<redacted>"));
    }

    @Test
    void readTokenResultNullChecksAndSpiStub() {
        JukeboxMapSnapshotSpi.JukeboxReadTokenResult allowed =
                new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(true, "", "token", "hash", 999L);
        assertEquals("token", allowed.bearerToken());
        assertThrows(
                NullPointerException.class,
                () -> new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(true, null, "t", "h", 0));
        assertThrows(
                NullPointerException.class,
                () -> new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(true, "", null, "h", 0));
        assertThrows(
                NullPointerException.class,
                () -> new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(true, "", "t", null, 0));

        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot session =
                snapshot(JukeboxMapSnapshotSpi.JukeboxMode.PLACED, new byte[] {9});
        JukeboxMapSnapshotSpi spi =
                new JukeboxMapSnapshotSpi() {
                    @Override
                    public List<JukeboxSessionSnapshot> snapshotActiveSessions() {
                        return List.of(session);
                    }

                    @Override
                    public JukeboxReadTokenResult mintReadToken(
                            UUID viewerMcUuid, String sessionId, JukeboxMediaKind kind, long nowMs) {
                        return allowed;
                    }
                };
        assertEquals(List.of(session), spi.snapshotActiveSessions());
        assertEquals(
                allowed,
                spi.mintReadToken(
                        OWNER, "session-1", JukeboxMapSnapshotSpi.JukeboxMediaKind.AUDIO, 0L));
    }
}
