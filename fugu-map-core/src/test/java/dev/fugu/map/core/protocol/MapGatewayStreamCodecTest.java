package dev.fugu.map.core.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapGatewayHmacAuth.Challenge;
import dev.fugu.map.core.protocol.MapGatewayHmacAuth.Role;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec.Frame;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec.GatewayOp;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MapGatewayStreamCodecTest {
    private static final byte[] NONCE = new byte[32];
    private static final byte[] MAC = new byte[32];

    static {
        Arrays.fill(NONCE, (byte) 7);
        Arrays.fill(MAC, (byte) 9);
    }

    private static Frame frame(GatewayOp op) {
        return switch (op) {
            case AUTH_CHALLENGE -> new Frame(op, 1, 1000L, "deploy-1", "", NONCE, new byte[0], new byte[0]);
            case AUTH_RESPONSE -> new Frame(op, 2, 1000L, "deploy-1", "", NONCE, MAC, new byte[] { 1 });
            default -> new Frame(op, 3, 1000L, "deploy-1", "corr-1", new byte[0], new byte[0], new byte[] { 4, 5 });
        };
    }

    @Test
    void roundTripEveryOp() {
        for (GatewayOp op : GatewayOp.values()) {
            Frame f = frame(op);
            assertEquals(f, MapGatewayStreamCodec.decode(MapGatewayStreamCodec.encode(f)), op.name());
        }
        assertEquals(10, GatewayOp.values().length);
    }

    @Test
    void nonceMacShapeValidation() {
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.AUTH_CHALLENGE, 0, 0, "d", "",
                new byte[31], new byte[0], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.AUTH_CHALLENGE, 0, 0, "d", "",
                NONCE, MAC, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.AUTH_RESPONSE, 0, 0, "d", "",
                NONCE, new byte[31], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.HEARTBEAT, 0, 0, "d", "",
                NONCE, new byte[0], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.HEARTBEAT, 0, 0, "d", "",
                new byte[0], MAC, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.HEARTBEAT, -1, 0, "d", "",
                new byte[0], new byte[0], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.HEARTBEAT, 0, -1, "d", "",
                new byte[0], new byte[0], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new Frame(GatewayOp.HEARTBEAT, 0, 0, "", "",
                new byte[0], new byte[0], new byte[0]));
    }

    @Test
    void strictDecodeRejections() {
        byte[] good = MapGatewayStreamCodec.encode(frame(GatewayOp.HEARTBEAT));
        byte[] badMagic = good.clone();
        badMagic[2] ^= 4;
        assertThrows(IllegalArgumentException.class, () -> MapGatewayStreamCodec.decode(badMagic));
        byte[] badVersion = good.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> MapGatewayStreamCodec.decode(badVersion));
        byte[] badOp = good.clone();
        badOp[5] = 42;
        assertThrows(IllegalArgumentException.class, () -> MapGatewayStreamCodec.decode(badOp));
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayStreamCodec.decode(Arrays.copyOf(good, good.length + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayStreamCodec.decode(Arrays.copyOf(good, good.length - 1)));
        byte[] oversize = Arrays.copyOf(good, MapProtocolConstants.MAX_FMG1_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> MapGatewayStreamCodec.decode(oversize));
        assertThrows(IllegalArgumentException.class, () -> MapGatewayStreamCodec.encode(
                new Frame(GatewayOp.FULL_SYNC, 0, 0, "d", "", new byte[0], new byte[0],
                        new byte[MapProtocolConstants.MAX_FMG1_BYTES])));
    }

    // ---- HMAC auth ----

    private static final byte[] SECRET = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] WRONG_SECRET = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8);

    @Test
    void bidirectionalChallengeResponse() {
        MapGatewayHmacAuth paper = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.PAPER);
        MapGatewayHmacAuth gateway = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.GATEWAY);

        Challenge paperChallenge = paper.createChallenge(1_000_000L);
        assertEquals(32, paperChallenge.nonce().length);
        byte[] gatewayNonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac = gateway.computeResponse(paperChallenge, gatewayNonce, 1_000_000L);
        assertEquals(32, mac.length);
        assertTrue(paper.verifyResponse(paperChallenge, gatewayNonce, mac, 1_000_000L));

        Challenge gatewayChallenge = gateway.createChallenge(2_000_000L);
        byte[] paperNonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac2 = paper.computeResponse(gatewayChallenge, paperNonce, 2_000_000L);
        assertTrue(gateway.verifyResponse(gatewayChallenge, paperNonce, mac2, 2_000_000L));
    }

    @Test
    void sameRoleReflectionAttackRejected() {
        // P1-3 regression: the default constructor fixes Role.PAPER, so two default
        // peers must NOT be able to answer each other's challenges (reflection).
        MapGatewayHmacAuth a = new MapGatewayHmacAuth(SECRET, "deploy-1");
        MapGatewayHmacAuth b = new MapGatewayHmacAuth(SECRET, "deploy-1");
        Challenge ownChallenge = a.createChallenge(5_000L);
        byte[] nonce = MapGatewayHmacAuth.generateNonce();
        assertThrows(IllegalArgumentException.class, () -> b.computeResponse(ownChallenge, nonce, 5_000L));
        assertFalse(b.verifyResponse(ownChallenge, nonce, MAC, 5_000L));

        // And only the challenger's own role may verify: PAPER must not verify a
        // GATEWAY-issued challenge even with a MAC minted by PAPER as responder.
        MapGatewayHmacAuth paper = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.PAPER);
        MapGatewayHmacAuth gateway = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.GATEWAY);
        Challenge gwChallenge = gateway.createChallenge(6_000L);
        byte[] paperNonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac = paper.computeResponse(gwChallenge, paperNonce, 6_000L);
        assertTrue(gateway.verifyResponse(gwChallenge, paperNonce, mac, 6_000L));
        assertFalse(paper.verifyResponse(gwChallenge, paperNonce, mac, 6_000L));
        assertThrows(IllegalArgumentException.class,
                () -> gateway.computeResponse(gwChallenge, paperNonce, 6_000L));
    }

    @Test
    void lengthPrefixedPartsPreventBoundaryCollisions() {
        // P1-3 regression: these two configurations collide under naive
        // separator concatenation (deployment "ab" + nonce vs deployment "a" +
        // nonce starting "b\0..."), but length-prefixing keeps MACs distinct.
        byte[] challengeNonce1 = new byte[32];
        Arrays.fill(challengeNonce1, (byte) 3);
        byte[] challengeNonce2 = new byte[32];
        challengeNonce2[0] = (byte) 'b';
        challengeNonce2[1] = 0;
        System.arraycopy(challengeNonce1, 0, challengeNonce2, 2, 30);
        byte[] responderNonce = new byte[32];
        Arrays.fill(responderNonce, (byte) 9);

        Challenge c1 = new Challenge(challengeNonce1, "ab", 7_000L, Role.PAPER);
        Challenge c2 = new Challenge(challengeNonce2, "a", 7_000L, Role.PAPER);
        byte[] mac1 = new MapGatewayHmacAuth(SECRET, "ab", Role.GATEWAY)
                .computeResponse(c1, responderNonce, 7_000L);
        byte[] mac2 = new MapGatewayHmacAuth(SECRET, "a", Role.GATEWAY)
                .computeResponse(c2, responderNonce, 7_000L);
        assertFalse(Arrays.equals(mac1, mac2));

        // Deployment ids containing ':' and NUL still round-trip legitimately...
        String tricky = "dep:0\u0000x";
        MapGatewayHmacAuth paper = new MapGatewayHmacAuth(SECRET, tricky, Role.PAPER);
        MapGatewayHmacAuth gateway = new MapGatewayHmacAuth(SECRET, tricky, Role.GATEWAY);
        Challenge c = paper.createChallenge(8_000L);
        byte[] nonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac = gateway.computeResponse(c, nonce, 8_000L);
        assertTrue(paper.verifyResponse(c, nonce, mac, 8_000L));
        // ...but a MAC minted for the tricky deployment never verifies elsewhere.
        Challenge shifted = new Challenge(c.nonce(), "dep", 8_000L, Role.PAPER);
        assertFalse(new MapGatewayHmacAuth(SECRET, "dep", Role.PAPER)
                .verifyResponse(shifted, nonce, mac, 8_000L));
    }

    @Test
    void tamperingFailsClosed() {
        MapGatewayHmacAuth paper = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.PAPER);
        MapGatewayHmacAuth gateway = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.GATEWAY);
        Challenge c = paper.createChallenge(10_000L);
        byte[] nonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac = gateway.computeResponse(c, nonce, 10_000L);

        byte[] badNonce = nonce.clone();
        badNonce[0] ^= 1;
        assertFalse(paper.verifyResponse(c, badNonce, mac, 10_000L));

        byte[] badMac = mac.clone();
        badMac[31] ^= 1;
        assertFalse(paper.verifyResponse(c, nonce, badMac, 10_000L));

        MapGatewayHmacAuth impostor = new MapGatewayHmacAuth(WRONG_SECRET, "deploy-1", Role.GATEWAY);
        byte[] forged = impostor.computeResponse(c, nonce, 10_000L);
        assertFalse(paper.verifyResponse(c, nonce, forged, 10_000L));
    }

    @Test
    void timeWindowIsPlusMinus30SecondsInclusive() {
        MapGatewayHmacAuth paper = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.PAPER);
        MapGatewayHmacAuth gateway = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.GATEWAY);
        Challenge c = paper.createChallenge(100_000L);
        byte[] nonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac = gateway.computeResponse(c, nonce, 100_000L);
        assertTrue(paper.verifyResponse(c, nonce, mac, 100_000L + 30_000L));
        assertTrue(paper.verifyResponse(c, nonce, mac, 100_000L - 30_000L));
        assertFalse(paper.verifyResponse(c, nonce, mac, 100_000L + 30_001L));
        assertFalse(paper.verifyResponse(c, nonce, mac, 100_000L - 30_001L));
        assertThrows(IllegalArgumentException.class,
                () -> gateway.computeResponse(c, nonce, 100_000L + 30_001L));
    }

    @Test
    void deploymentMismatchFails() {
        MapGatewayHmacAuth paper = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.PAPER);
        MapGatewayHmacAuth other = new MapGatewayHmacAuth(SECRET, "deploy-2", Role.GATEWAY);
        Challenge c = paper.createChallenge(0L);
        byte[] nonce = MapGatewayHmacAuth.generateNonce();
        assertThrows(IllegalArgumentException.class, () -> other.computeResponse(c, nonce, 0L));
        // A MAC minted under deploy-1 must not verify against a deploy-2 verifier.
        MapGatewayHmacAuth gateway = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.GATEWAY);
        byte[] mac = gateway.computeResponse(c, nonce, 0L);
        assertFalse(other.verifyResponse(c, nonce, mac, 0L));
    }

    @Test
    void malformedAuthInputsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new MapGatewayHmacAuth(new byte[15], "d"));
        assertThrows(IllegalArgumentException.class, () -> new MapGatewayHmacAuth(SECRET, ""));
        assertThrows(IllegalArgumentException.class, () -> new Challenge(new byte[31], "d", 0L, Role.PAPER));
        assertThrows(IllegalArgumentException.class, () -> new Challenge(NONCE, "d", -1L, Role.PAPER));

        MapGatewayHmacAuth paper = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.PAPER);
        Challenge c1 = paper.createChallenge(0L);
        Challenge c2 = paper.createChallenge(0L);
        assertFalse(Arrays.equals(c1.nonce(), c2.nonce()));
        assertThrows(IllegalArgumentException.class, () -> paper.computeResponse(c1, new byte[16], 0L));
        assertFalse(paper.verifyResponse(c1, new byte[16], MAC, 0L));
        assertFalse(paper.verifyResponse(c1, NONCE, new byte[31], 0L));
        assertFalse(paper.verifyResponse(null, NONCE, MAC, 0L));
        assertTrue(MapGatewayHmacAuth.constantTimeEquals(MAC, MAC.clone()));
        assertFalse(MapGatewayHmacAuth.constantTimeEquals(MAC, NONCE));
        // defensive copies: mutating the constructor array must not change behaviour
        byte[] mutable = SECRET.clone();
        MapGatewayHmacAuth auth = new MapGatewayHmacAuth(mutable, "deploy-1");
        mutable[0] = 'X';
        Challenge c = auth.createChallenge(0L);
        byte[] nonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac = new MapGatewayHmacAuth(SECRET, "deploy-1", Role.GATEWAY).computeResponse(c, nonce, 0L);
        // auth was built with role PAPER (default) and c is PAPER too; MAC domain binds challenger role only,
        // and both sides share the secret, so verification is symmetric.
        assertTrue(auth.verifyResponse(c, nonce, mac, 0L));
    }
}
