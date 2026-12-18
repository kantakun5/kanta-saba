package dev.fugu.playerux.onboarding;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class OnboardingWireCodecTest {

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] unhex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    void goldenSnapshotFrame() {
        // flags: welcomeOfferAuto|hudVisible|traders|combat = 0x33; steps 0b101; PENDING=1; none=FF
        OnboardingWireCodec.Snapshot snapshot =
                new OnboardingWireCodec.Snapshot(
                        true, true, false, false, true, true, false, 0x05,
                        OnboardingState.RewardState.PENDING, -1);
        byte[] frame = OnboardingWireCodec.encodeSnapshot(snapshot);
        assertEquals("464f5331010000000501330501ff", hex(frame));
        OnboardingWireCodec.Snapshot decoded =
                OnboardingWireCodec.decodeSnapshot(unhex("464f5331010000000501330501ff")).snapshot();
        assertEquals(snapshot, decoded);
    }

    @Test
    void goldenSnapshotWithPendingToastThree() {
        // flags 0x33 (welcomeOfferAuto|hudVisible|traders|combat), steps 5, reward PENDING=1, pending 3
        String expected = "464f533101000000050133050103";
        OnboardingWireCodec.Snapshot snapshot =
                new OnboardingWireCodec.Snapshot(
                        true, true, false, false, true, true, false, 0x05,
                        OnboardingState.RewardState.PENDING, 3);
        assertEquals(expected, hex(OnboardingWireCodec.encodeSnapshot(snapshot)));
        assertEquals(
                snapshot, OnboardingWireCodec.decodeSnapshot(unhex(expected)).snapshot());
    }

    @Test
    void goldenWelcomeToastCelebrateAndC2sFrames() {
        assertEquals(
                "464f533101000000020200", hex(OnboardingWireCodec.encodeWelcomeOffer(0)));
        assertEquals(
                "464f533101000000020201", hex(OnboardingWireCodec.encodeWelcomeOffer(1)));
        assertEquals(
                "464f5331010000000703020003414243",
                hex(OnboardingWireCodec.encodeToastOffer(2, "ABC")));
        assertEquals(
                "464f533101000000020401", hex(OnboardingWireCodec.encodeCelebrate(true)));
        assertEquals("464f4331010000000110", hex(OnboardingWireCodec.encodeHubShown()));
        assertEquals("464f4331010000000111", hex(OnboardingWireCodec.encodeWelcomeShown()));
        assertEquals(
                "464f433101000000021205", hex(OnboardingWireCodec.encodeToastShown(5)));
        assertEquals(
                "464f433101000000021304",
                hex(OnboardingWireCodec.encodeToastSuppressed(4)));

        OnboardingWireCodec.ToastOfferDecode toast =
                OnboardingWireCodec.decodeToastOffer(unhex("464f5331010000000703020003414243"));
        assertEquals(2, toast.toastId());
        assertEquals("ABC", toast.text());
        assertEquals(
                new OnboardingWireCodec.C2SMessage(OnboardingWireCodec.TYPE_TOAST_SHOWN, 5),
                OnboardingWireCodec.decodeC2S(unhex("464f433101000000021205")));
    }

    @Test
    void roundTripsAllSnapshotVariants() {
        for (OnboardingState.RewardState reward : OnboardingState.RewardState.values()) {
            OnboardingWireCodec.Snapshot in =
                    new OnboardingWireCodec.Snapshot(
                            true, false, true, true, false, true, false, 7, reward, 3);
            assertEquals(in, OnboardingWireCodec.decodeSnapshot(
                    OnboardingWireCodec.encodeSnapshot(in)).snapshot());
        }
        String jp = "こんにちはトースト";
        byte[] frame = OnboardingWireCodec.encodeToastOffer(0, jp);
        assertEquals(jp, OnboardingWireCodec.decodeToastOffer(frame).text());
        assertTrue(frame.length <= 1024);
        assertEquals(
                jp.getBytes(StandardCharsets.UTF_8).length + 9 + 4, frame.length);
    }

    @Test
    void strictDecodeRejectsTampering() {
        byte[] good = OnboardingWireCodec.encodeHubShown();
        byte[] badMagic = good.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> OnboardingWireCodec.decodeC2S(badMagic));
        byte[] badVersion = good.clone();
        badVersion[4] = 2;
        assertThrows(
                IllegalArgumentException.class, () -> OnboardingWireCodec.decodeC2S(badVersion));
        byte[] trailing = new byte[good.length + 1];
        System.arraycopy(good, 0, trailing, 0, good.length);
        assertThrows(IllegalArgumentException.class, () -> OnboardingWireCodec.decodeC2S(trailing));
        assertThrows(
                IllegalArgumentException.class,
                () -> OnboardingWireCodec.decodeC2S(new byte[] {0x01, 0x02}));
        assertThrows(
                IllegalArgumentException.class,
                () -> OnboardingWireCodec.decodeC2S(new byte[0]));
        // Unknown type 0x7F and toastId 9 are rejected on the C2S path.
        assertThrows(
                IllegalArgumentException.class,
                () -> OnboardingWireCodec.decodeC2S(unhex("464f433101000000017f")));
        // 0x14 HIDE_MINI_HUD is not part of the v1 contract (client rejects it as unknown).
        assertThrows(
                IllegalArgumentException.class,
                () -> OnboardingWireCodec.decodeC2S(unhex("464f4331010000000114")));
        assertThrows(
                IllegalArgumentException.class,
                () -> OnboardingWireCodec.decodeC2S(unhex("464f433101000000021209")));
        // Oversize C2S frame (>256B) is rejected before header parsing of the body.
        byte[] oversize = new byte[300];
        System.arraycopy(good, 0, oversize, 0, good.length);
        assertThrows(IllegalArgumentException.class, () -> OnboardingWireCodec.decodeC2S(oversize));
        // Snapshot flags bit7 set is rejected.
        assertThrows(
                IllegalArgumentException.class,
                () -> OnboardingWireCodec.decodeSnapshot(unhex("464f5331010000000501830501ff")));
        // Encode-side validation.
        assertThrows(
                IllegalArgumentException.class, () -> OnboardingWireCodec.encodeToastOffer(6, "x"));
        assertThrows(
                IllegalArgumentException.class, () -> OnboardingWireCodec.encodeWelcomeOffer(2));
        assertThrows(
                IllegalArgumentException.class,
                () -> OnboardingWireCodec.encodeToastOffer(0, "x".repeat(513)));
        assertArrayEquals(good, OnboardingWireCodec.encodeHubShown());
    }
}
