package dev.fugu.companion.client.alchemy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.alchemy.AlchemySnapshot.ActiveEffect;
import dev.fugu.companion.client.alchemy.AlchemySnapshot.FuguEntry;
import dev.fugu.companion.client.alchemy.AlchemySnapshot.VanillaEntry;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class AlchemyProtocolCodecTest {

    @Test
    void snapshotS2CRoundTripsEveryFieldByteExactIncludingLongShopPrice() {
        long largeShopPrice = 3_500_000_000L;
        AlchemySnapshot snap =
                new AlchemySnapshot(
                        true,
                        42L,
                        AlchemySnapshot.TAB_VANILLA,
                        "magnet",
                        5,
                        "熟練錬金術師",
                        840,
                        1200,
                        18,
                        17,
                        23,
                        false,
                        false,
                        true,
                        3,
                        true,
                        "素材 2/6・完成予定: 回収マグネットの霊薬",
                        List.of("redstone_block", "iron_ingot"),
                        true,
                        "回収マグネットの霊薬",
                        15221016,
                        List.of(
                                new FuguEntry(
                                        "magnet",
                                        "回収マグネットの霊薬",
                                        "回収マグネット",
                                        "半径8mのドロップを足元へ穏やかに吸い寄せ",
                                        "60秒・他人のピックアップ遅延中アイテムは除外",
                                        60,
                                        78,
                                        largeShopPrice,
                                        15221016,
                                        true,
                                        4,
                                        true,
                                        List.of("redstone_block", "iron_ingot"),
                                        List.of("レッドストーンブロック", "鉄インゴット"),
                                        true)),
                        List.of(
                                new VanillaEntry(
                                        "swiftness",
                                        "俊敏のポーション",
                                        "移動速度上昇",
                                        3402751,
                                        List.of("nether_wart", "sugar"),
                                        List.of("ネザーウォート", "砂糖"),
                                        "赤石:延長 / 光石:II / 火薬:投擲 / 竜息:残留",
                                        true)),
                        List.of(
                                new ActiveEffect(
                                        "magnet",
                                        "回収マグネットの霊薬",
                                        42,
                                        60,
                                        15221016)),
                        "テスト通知 \"OK\"\\ok");

        byte[] encoded = AlchemyProtocolCodec.encodeSnapshotS2C(snap);
        ByteBuffer buf = ByteBuffer.wrap(encoded);
        assertEquals(AlchemyProtocolCodec.MAGIC_S2C, buf.getInt());
        assertEquals(1, Byte.toUnsignedInt(buf.get()));

        AlchemySnapshot decoded = AlchemyProtocolCodec.decodeSnapshotS2C(encoded);
        assertEquals(snap, decoded);
        assertEquals(largeShopPrice, decoded.findFugu("magnet").shopPrice());
        assertNotNull(decoded.findVanilla("swiftness"));
    }

    @Test
    void actionC2SRoundTripsAllValidVariants() {
        List<AlchemyAction> valid =
                List.of(
                        AlchemyAction.open(AlchemySnapshot.TAB_DEX),
                        AlchemyAction.switchTab(AlchemySnapshot.TAB_CAULDRON),
                        AlchemyAction.select("ore_sonar"),
                        AlchemyAction.brewFugu("moon_leap"),
                        AlchemyAction.brewVanilla("swiftness", AlchemyAction.MOD_EXTENDED),
                        AlchemyAction.clearEffect("magnet"),
                        AlchemyAction.clearAll(),
                        AlchemyAction.toggleMinigame(),
                        AlchemyAction.stirNearby(),
                        AlchemyAction.refundNearby(),
                        AlchemyAction.close());
        for (AlchemyAction action : valid) {
            assertTrue(action.isValid(), "Expected valid: " + action);
            byte[] bytes = AlchemyProtocolCodec.encodeActionC2S(action);
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            assertEquals(AlchemyProtocolCodec.MAGIC_C2S, buf.getInt());
            assertEquals(1, Byte.toUnsignedInt(buf.get()));
            AlchemyAction decoded = AlchemyProtocolCodec.decodeActionC2S(bytes);
            assertEquals(action, decoded);
        }
    }

    @Test
    void rejectsInvalidHeadersOversizedPayloadsAndBadActions() {
        byte[] validS2c = AlchemyProtocolCodec.encodeSnapshotS2C(AlchemySnapshot.EMPTY);
        // Corrupt magic
        byte[] badMagic = validS2c.clone();
        badMagic[0] = 'X';
        assertThrows(
                IllegalArgumentException.class,
                () -> AlchemyProtocolCodec.decodeSnapshotS2C(badMagic));

        // Corrupt version
        byte[] badVersion = validS2c.clone();
        badVersion[4] = 2;
        assertThrows(
                IllegalArgumentException.class,
                () -> AlchemyProtocolCodec.decodeSnapshotS2C(badVersion));

        // Too short / null
        assertThrows(
                IllegalArgumentException.class,
                () -> AlchemyProtocolCodec.decodeSnapshotS2C(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> AlchemyProtocolCodec.decodeSnapshotS2C(new byte[] {'F', 'A', 'L', '1', 1}));

        // Oversized C2S
        byte[] oversizedC2s = new byte[AlchemyProtocolCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedC2s)
                .putInt(AlchemyProtocolCodec.MAGIC_C2S)
                .put((byte) 1)
                .put("{}".getBytes(StandardCharsets.UTF_8));
        assertThrows(
                IllegalArgumentException.class,
                () -> AlchemyProtocolCodec.decodeActionC2S(oversizedC2s));

        // Invalid action combinations
        assertFalse(new AlchemyAction("DROP_TABLE", "", "", "").isValid());
        assertFalse(new AlchemyAction("SWITCH_TAB", "INVALID_TAB", "", "").isValid());
        assertFalse(new AlchemyAction("SWITCH_TAB", "", "", "").isValid());
        assertFalse(new AlchemyAction("SELECT", "", "", "").isValid());
        assertFalse(new AlchemyAction("SELECT", "", "Bad-Id!", "").isValid());
        assertFalse(new AlchemyAction("BREW_FUGU", "", "a".repeat(65), "").isValid());
        assertFalse(new AlchemyAction("BREW_VANILLA", "", "swiftness", "HYPER").isValid());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        AlchemyProtocolCodec.encodeActionC2S(
                                new AlchemyAction("SELECT", "", "invalid;id", "")));
    }

    @Test
    void clientStateUpdatesCloseSuppressionAndResetsCleanly() {
        AlchemyClientState state = AlchemyClientState.get();
        state.reset();
        assertFalse(state.snapshot().open());
        assertEquals(AlchemyAction.MOD_NONE, state.vanillaModifier());
        assertFalse(state.isAutoOpenSuppressed(1_000_000L));

        long t0 = 5_000_000_000L;
        state.markLocalClose(t0);
        assertTrue(state.isAutoOpenSuppressed(t0 + 200_000_000L));
        assertTrue(state.isAutoOpenSuppressed(t0 + AlchemyClientState.CLOSE_SUPPRESS_NANOS - 1L));
        assertFalse(state.isAutoOpenSuppressed(t0 + AlchemyClientState.CLOSE_SUPPRESS_NANOS));

        // Receiving open=false snapshot clears suppression immediately
        state.markLocalClose(t0);
        assertTrue(state.isAutoOpenSuppressed(t0 + 100_000_000L));
        state.onSnapshotBytes(AlchemyProtocolCodec.encodeSnapshotS2C(AlchemySnapshot.EMPTY));
        assertFalse(state.isAutoOpenSuppressed(t0 + 100_000_000L));

        // Explicit clearCloseSuppression clears suppression immediately
        state.markLocalClose(t0);
        state.clearCloseSuppression();
        assertFalse(state.isAutoOpenSuppressed(t0 + 100_000_000L));

        AlchemySnapshot snap =
                new AlchemySnapshot(
                        true,
                        7L,
                        AlchemySnapshot.TAB_DEX,
                        "ore_sonar",
                        2,
                        "初級錬金術師",
                        50,
                        200,
                        8,
                        4,
                        23,
                        false,
                        false,
                        true,
                        2,
                        false,
                        "",
                        List.of(),
                        false,
                        "",
                        0x385DC6,
                        List.of(),
                        List.of(),
                        List.of(),
                        "");
        state.onSnapshotBytes(AlchemyProtocolCodec.encodeSnapshotS2C(snap));
        assertTrue(state.snapshot().open());
        assertEquals("ore_sonar", state.effectiveSelectedId());
        state.cycleVanillaModifier();
        assertEquals(AlchemyAction.MOD_EXTENDED, state.vanillaModifier());
        state.reset();
        assertFalse(state.snapshot().open());
        assertEquals("", state.effectiveSelectedId());
        assertEquals(AlchemyAction.MOD_NONE, state.vanillaModifier());
    }

    @Test
    void cauldronAnimatorIsDeterministicAndRespectsReduceMotion() {
        AlchemyCauldronAnimator a1 = new AlchemyCauldronAnimator(12345L);
        AlchemyCauldronAnimator a2 = new AlchemyCauldronAnimator(12345L);
        for (int i = 0; i < 40; i++) {
            a1.tick(0.05f, 0xE83E8C, true, false);
            a2.tick(0.05f, 0xE83E8C, true, false);
        }
        assertEquals(a1.swirlAngleRad(), a2.swirlAngleRad(), 1e-6f);
        assertEquals(a1.particles().size(), a2.particles().size());
        assertTrue(a1.particles().size() > 0);
        assertTrue(a1.particles().size() <= AlchemyCauldronAnimator.MAX_PARTICLES);

        // reduceMotion clears particles and freezes waves/bobbing
        a1.tick(0.05f, 0xE83E8C, true, true);
        assertTrue(a1.particles().isEmpty());
        assertEquals(0f, a1.liquidWavePx(3, true, true), 1e-6f);
        assertEquals(0f, a1.bobOffsetPx(true), 1e-6f);
    }
}
