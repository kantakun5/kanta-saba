package dev.fugu.companion.client.onboarding;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.Celebrate;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.HubShown;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.OnboardingSnapshot;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.S2c;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.Snapshot;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.ToastOffer;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.ToastShown;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.ToastSuppressed;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.WelcomeOffer;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.WelcomeShown;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Golden vectors were computed independently from the frame spec
 * ({@code [magic BE][version=1][bodyLen BE][type][fields...]}) and fixed here as hex so both ends
 * of the wire must agree byte-for-byte.
 */
class OnboardingProtocolCodecTest {
    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static OnboardingSnapshot sampleSnapshot() {
        // flags: welcomeOfferAuto(1) + hudVisible(2) + traders(16) + combat(32) = 0x33
        return new OnboardingSnapshot(true, true, false, false, true, true, false, 5, 1, 3);
    }

    @Test
    void goldenVectorsS2c() {
        assertArrayEquals(hex("464f533101000000050133050103"),
                OnboardingProtocolCodec.encodeS2c(new Snapshot(sampleSnapshot())));
        assertEquals(new Snapshot(sampleSnapshot()),
                OnboardingProtocolCodec.decodeS2c(hex("464f533101000000050133050103")).orElseThrow());

        assertArrayEquals(hex("464f5331010000000501000000ff"),
                OnboardingProtocolCodec.encodeS2c(new Snapshot(OnboardingSnapshot.EMPTY)));

        assertArrayEquals(hex("464f533101000000020201"),
                OnboardingProtocolCodec.encodeS2c(new WelcomeOffer(1)));
        assertArrayEquals(hex("464f533101000000020200"),
                OnboardingProtocolCodec.encodeS2c(new WelcomeOffer(0)));
        assertEquals(new WelcomeOffer(1),
                OnboardingProtocolCodec.decodeS2c(hex("464f533101000000020201")).orElseThrow());

        assertArrayEquals(hex("464f5331010000000703020003414243"),
                OnboardingProtocolCodec.encodeS2c(new ToastOffer(2, "ABC")));
        assertEquals(new ToastOffer(2, "ABC"),
                OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000703020003414243")).orElseThrow());

        // 魚 = U+9B5A -> UTF-8 E9 AD 9A
        assertArrayEquals(hex("464f5331010000000703050003e9ad9a"),
                OnboardingProtocolCodec.encodeS2c(new ToastOffer(5, "魚")));
        assertEquals(new ToastOffer(5, "魚"),
                OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000703050003e9ad9a")).orElseThrow());

        assertArrayEquals(hex("464f533101000000020401"),
                OnboardingProtocolCodec.encodeS2c(new Celebrate(true)));
        assertArrayEquals(hex("464f533101000000020400"),
                OnboardingProtocolCodec.encodeS2c(new Celebrate(false)));
    }

    @Test
    void goldenVectorsC2s() {
        assertArrayEquals(hex("464f4331010000000110"),
                OnboardingProtocolCodec.encodeC2s(new HubShown()));
        assertArrayEquals(hex("464f4331010000000111"),
                OnboardingProtocolCodec.encodeC2s(new WelcomeShown()));
        assertArrayEquals(hex("464f433101000000021204"),
                OnboardingProtocolCodec.encodeC2s(new ToastShown(4)));
        assertArrayEquals(hex("464f433101000000021300"),
                OnboardingProtocolCodec.encodeC2s(new ToastSuppressed(0)));
        assertEquals(new HubShown(),
                OnboardingProtocolCodec.decodeC2s(hex("464f4331010000000110")).orElseThrow());
        assertEquals(new ToastSuppressed(0),
                OnboardingProtocolCodec.decodeC2s(hex("464f433101000000021300")).orElseThrow());
    }

    @Test
    void roundTripsEveryMessageKind() {
        List<S2c> s2c = List.of(
                new Snapshot(new OnboardingSnapshot(false, true, true, true, false, true, true, 7, 3, 0)),
                new Snapshot(OnboardingSnapshot.EMPTY),
                new WelcomeOffer(0),
                new WelcomeOffer(1),
                new ToastOffer(0, ""),
                new ToastOffer(5, "全56種の魚図鑑"),
                new ToastOffer(3, "a".repeat(512)),
                new Celebrate(true),
                new Celebrate(false));
        for (S2c msg : s2c) {
            byte[] encoded = OnboardingProtocolCodec.encodeS2c(msg);
            assertTrue(encoded.length <= OnboardingProtocolCodec.MAX_S2C_BYTES, msg.toString());
            assertEquals(Optional.of(msg), OnboardingProtocolCodec.decodeS2c(encoded), msg.toString());
        }
        List<OnboardingProtocolCodec.C2s> c2s = List.of(
                new HubShown(), new WelcomeShown(), new ToastShown(0), new ToastShown(5),
                new ToastSuppressed(2));
        for (OnboardingProtocolCodec.C2s msg : c2s) {
            byte[] encoded = OnboardingProtocolCodec.encodeC2s(msg);
            assertTrue(encoded.length <= OnboardingProtocolCodec.MAX_C2S_BYTES, msg.toString());
            assertEquals(Optional.of(msg), OnboardingProtocolCodec.decodeC2s(encoded), msg.toString());
        }
    }

    @Test
    void snapshotAccessors() {
        OnboardingSnapshot s = sampleSnapshot();
        assertTrue(s.stepDone(0));
        assertEquals(false, s.stepDone(1));
        assertTrue(s.stepDone(2));
        assertEquals(false, s.stepDone(3));
        assertEquals(false, s.allStepsDone());
        assertTrue(s.miniHudVisible());
        assertTrue(s.capabilitiesNormal());
        assertTrue(new OnboardingSnapshot(
                false, true, false, false, false, false, false, 7, 0, -1).allStepsDone());
        assertEquals(false, new OnboardingSnapshot(
                false, true, false, true, false, false, false, 0, 0, -1).miniHudVisible());
        // Capability gate (mirrors fabric OnboardingSnapshotView): either capability missing
        // suppresses the mini-HUD even when hudVisible && !hidden && !completed.
        assertEquals(false, new OnboardingSnapshot(
                false, true, false, false, false, true, false, 0, 0, -1).miniHudVisible(),
                "traders unavailable suppresses mini-HUD");
        assertEquals(false, new OnboardingSnapshot(
                false, true, false, false, true, false, false, 0, 0, -1).miniHudVisible(),
                "combat unavailable suppresses mini-HUD");
        assertEquals(false, new OnboardingSnapshot(
                false, true, false, false, false, false, false, 0, 0, -1).capabilitiesNormal());
        assertTrue(new OnboardingSnapshot(
                false, true, false, false, true, true, false, 0, 0, -1).capabilitiesNormal());
    }

    @Test
    void decodeRejectsFrameCorruption() {
        byte[] good = OnboardingProtocolCodec.encodeS2c(new Snapshot(sampleSnapshot()));

        assertTrue(OnboardingProtocolCodec.decodeS2c(null).isEmpty());
        assertTrue(OnboardingProtocolCodec.decodeS2c(new byte[0]).isEmpty());
        assertTrue(OnboardingProtocolCodec.decodeS2c(new byte[9]).isEmpty());

        byte[] badMagic = good.clone();
        badMagic[0] ^= 0x01;
        assertTrue(OnboardingProtocolCodec.decodeS2c(badMagic).isEmpty(), "magic");

        byte[] c2sMagic = good.clone();
        System.arraycopy(hex("464f4331"), 0, c2sMagic, 0, 4);
        assertTrue(OnboardingProtocolCodec.decodeS2c(c2sMagic).isEmpty(), "wrong-direction magic");

        byte[] badVersion = good.clone();
        badVersion[4] = 2;
        assertTrue(OnboardingProtocolCodec.decodeS2c(badVersion).isEmpty(), "version 2");
        byte[] version0 = good.clone();
        version0[4] = 0;
        assertTrue(OnboardingProtocolCodec.decodeS2c(version0).isEmpty(), "version 0");

        byte[] bodyLenPlus = good.clone();
        bodyLenPlus[8]++;
        assertTrue(OnboardingProtocolCodec.decodeS2c(bodyLenPlus).isEmpty(), "bodyLen too large");
        byte[] bodyLenMinus = good.clone();
        bodyLenMinus[8]--;
        assertTrue(OnboardingProtocolCodec.decodeS2c(bodyLenMinus).isEmpty(), "bodyLen too small");

        byte[] surplus = java.util.Arrays.copyOf(good, good.length + 1);
        assertTrue(OnboardingProtocolCodec.decodeS2c(surplus).isEmpty(), "surplus byte");
        byte[] truncated = java.util.Arrays.copyOf(good, good.length - 1);
        assertTrue(OnboardingProtocolCodec.decodeS2c(truncated).isEmpty(), "truncated");

        byte[] oversize = new byte[OnboardingProtocolCodec.MAX_S2C_BYTES + 1];
        System.arraycopy(good, 0, oversize, 0, good.length);
        assertTrue(OnboardingProtocolCodec.decodeS2c(oversize).isEmpty(), "oversize");

        // Unknown types, including the C2S type space on the S2C channel and vice versa.
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f533101000000017f")).isEmpty(), "type 0x7f");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000110")).isEmpty(), "type 0x10 on s2c");
        assertTrue(OnboardingProtocolCodec.decodeC2s(hex("464f4331010000000101")).isEmpty(), "type 0x01 on c2s");
        assertTrue(OnboardingProtocolCodec.decodeC2s(hex("464f4331010000000114")).isEmpty(),
                "0x14 is not part of v1");
    }

    @Test
    void decodeRejectsOutOfRangeFields() {
        // Snapshot: flags bit7, stepsMask 8, rewardState 4, pendingToast 6 and 0xFE.
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000501800000ff")).isEmpty(), "flag bit7");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000501000800ff")).isEmpty(), "steps 8");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000501000004ff")).isEmpty(), "reward 4");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f533101000000050100000006")).isEmpty(), "pending 6");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000501000000fe")).isEmpty(), "pending fe");
        // Snapshot with a surplus body byte (bodyLen 6).
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000601000000ff00")).isEmpty(), "snap surplus");
        // WelcomeOffer reason 2 / 255, Celebrate byte 2.
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f533101000000020202")).isEmpty(), "reason 2");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000202ff")).isEmpty(), "reason ff");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f533101000000020402")).isEmpty(), "celebrate 2");
        // ToastOffer id 6, HubShown with a payload byte, ToastShown id 6 / missing id.
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000703060003414243")).isEmpty(), "toast id 6");
        assertTrue(OnboardingProtocolCodec.decodeC2s(hex("464f433101000000021000")).isEmpty(), "hub surplus");
        assertTrue(OnboardingProtocolCodec.decodeC2s(hex("464f433101000000021206")).isEmpty(), "toastshown id 6");
        assertTrue(OnboardingProtocolCodec.decodeC2s(hex("464f4331010000000112")).isEmpty(), "toastshown no id");
    }

    @Test
    void decodeRejectsBadToastStrings() {
        // Declared length longer than the body, and shorter (surplus bytes inside the body).
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000703020004414243")).isEmpty(),
                "string len 4, body has 3");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000703020002414243")).isEmpty(),
                "string len 2, body has 3");
        // Invalid UTF-8: 0xFF, overlong encoding C0 AF, lone continuation 80.
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000503000001ff")).isEmpty(), "0xff");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f5331010000000603000002c0af")).isEmpty(), "overlong");
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f533101000000050300000180")).isEmpty(), "continuation");
        // Body too short to even hold the 2-byte length.
        assertTrue(OnboardingProtocolCodec.decodeS2c(hex("464f533101000000020300")).isEmpty(), "no length");
        // Declared length above the 512-byte cap (513 bytes of 'a').
        byte[] big = new byte[9 + 1 + 1 + 2 + 513];
        System.arraycopy(hex("464f53310100000205"), 0, big, 0, 9);
        big[9] = 0x03;
        big[10] = 0x00;
        big[11] = 0x02;
        big[12] = 0x01;
        java.util.Arrays.fill(big, 13, big.length, (byte) 'a');
        assertTrue(OnboardingProtocolCodec.decodeS2c(big).isEmpty(), "513-byte text");
    }

    @Test
    void encodeRejectsInvalidMessages() {
        assertThrows(IllegalArgumentException.class, () -> OnboardingProtocolCodec.encodeS2c(null));
        assertThrows(IllegalArgumentException.class, () -> OnboardingProtocolCodec.encodeC2s(null));
        assertThrows(IllegalArgumentException.class,
                () -> new OnboardingSnapshot(false, false, false, false, false, false, false, 8, 0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new OnboardingSnapshot(false, false, false, false, false, false, false, -1, 0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new OnboardingSnapshot(false, false, false, false, false, false, false, 0, 4, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new OnboardingSnapshot(false, false, false, false, false, false, false, 0, 0, 6));
        assertThrows(IllegalArgumentException.class,
                () -> new OnboardingSnapshot(false, false, false, false, false, false, false, 0, 0, -2));
        assertThrows(IllegalArgumentException.class, () -> new WelcomeOffer(2));
        assertThrows(IllegalArgumentException.class, () -> new ToastOffer(6, "x"));
        assertThrows(IllegalArgumentException.class, () -> new ToastOffer(-1, "x"));
        assertThrows(IllegalArgumentException.class, () -> new ToastOffer(0, null));
        assertThrows(IllegalArgumentException.class, () -> new ToastShown(6));
        assertThrows(IllegalArgumentException.class, () -> new ToastSuppressed(-1));
        assertThrows(IllegalArgumentException.class, () -> new Snapshot(null));
        // 171 Japanese chars = 513 UTF-8 bytes > 512 cap; 170 chars + "ab" = exactly 512 is fine.
        assertThrows(IllegalArgumentException.class, () -> new ToastOffer(0, "あ".repeat(171)));
        assertEquals(512, ("あ".repeat(170) + "ab").getBytes(StandardCharsets.UTF_8).length);
        assertTrue(OnboardingProtocolCodec.decodeS2c(
                OnboardingProtocolCodec.encodeS2c(new ToastOffer(1, "あ".repeat(170) + "ab"))).isPresent());
    }
}
