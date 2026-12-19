package dev.fugu.companion.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-275 Lane B3 レイド同期テスト: TierInfo の弱点任意フィールドの 12 引数互換と
 * RaidUiProtocolCodec の欠落時フォールバック／新キー round-trip。
 */
class BossWaveBRaidSyncTest {

    private static TierInfo legacyTier() {
        return new TierInfo(
                "TIER_1", "T1 廃棄施設", 3, 600, 500L, 120, 0L, false,
                "鉄腕ガーディアン", 4000L, 12000L, 245);
    }

    private static TierInfo weaknessTier() {
        return new TierInfo(
                "TIER_1", "T1 廃棄施設", 3, 600, 500L, 120, 0L, false,
                "鉄腕ガーディアン", 4000L, 12000L, 245, "LIGHTNING", "雷");
    }

    @Test
    void legacyTwelveArgTierInfoDefaultsWeaknessFields() {
        TierInfo legacy = legacyTier();
        assertEquals("", legacy.bossWeakness());
        assertEquals("", legacy.bossWeaknessDisplay());
        assertEquals("", legacy.bossWeaknessLabel());

        TierInfo extended =
                new TierInfo("TIER_1", "T1 廃棄施設", 3, 600, 500L, 120, 0L, false,
                        "鉄腕ガーディアン", 4000L, 12000L, 245, "", "");
        assertEquals(extended, legacy);
    }

    @Test
    void tierInfoWeaknessLabelPrefersDisplayThenCode() {
        assertEquals("雷", weaknessTier().bossWeaknessLabel());
        TierInfo codeOnly =
                new TierInfo("TIER_1", "T1", 1, 60, 0L, 0, 0L, false, "Boss", 0L, 0L, 0,
                        "ICE", "");
        assertEquals("ICE", codeOnly.bossWeaknessLabel());
        TierInfo nullSafe =
                new TierInfo("TIER_1", "T1", 1, 60, 0L, 0, 0L, false, "Boss", 0L, 0L, 0, null, null);
        assertEquals("", nullSafe.bossWeakness());
        assertEquals("", nullSafe.bossWeaknessDisplay());
    }

    private static RaidUiSnapshot snapshotWithTier(TierInfo tier) {
        return new RaidUiSnapshot(
                true, 1L, 0, false, 0L, 100L, "", false, "IDLE", false, "", "", "", 0L, 0,
                false, false, tier.id(), List.of(tier), false, false, false, 4,
                List.of(), List.of(), List.of(), 0, 0L, false,
                RaidUiSnapshot.PersonalStats.EMPTY, List.of(), List.of(), List.of(),
                "", "", List.of(), "", "info");
    }

    @Test
    void codecRoundTripsWeaknessKeysWhenPresent() {
        RaidUiSnapshot decoded =
                RaidUiProtocolCodec.decodeSnapshotS2C(
                        RaidUiProtocolCodec.encodeSnapshotS2C(snapshotWithTier(weaknessTier())));
        assertEquals("LIGHTNING", decoded.tiers().get(0).bossWeakness());
        assertEquals("雷", decoded.tiers().get(0).bossWeaknessDisplay());
        assertEquals("雷", decoded.tiers().get(0).bossWeaknessLabel());
    }

    @Test
    void codecOmitsWeaknessKeysWhenEmptyAndDecodesToEmpty() {
        byte[] wire = RaidUiProtocolCodec.encodeSnapshotS2C(snapshotWithTier(legacyTier()));
        String json = new String(wire, 5, wire.length - 5, StandardCharsets.UTF_8);
        assertFalse(json.contains("bossWeakness"), json);
        RaidUiSnapshot decoded = RaidUiProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals("", decoded.tiers().get(0).bossWeakness());
        assertEquals("", decoded.tiers().get(0).bossWeaknessDisplay());
    }

    @Test
    void codecDecodesHandCraftedNewKeysFromOldStyleWire() {
        // 弱点なしで符号化した旧形式 JSON へ新キーを差し込んだ形式も読めること
        byte[] wire = RaidUiProtocolCodec.encodeSnapshotS2C(snapshotWithTier(legacyTier()));
        String json = new String(wire, 5, wire.length - 5, StandardCharsets.UTF_8);
        String patched =
                json.replace(
                        "\"fastestClearSec\":245",
                        "\"fastestClearSec\":245,\"bossWeakness\":\"LIGHT\",\"bossWeaknessDisplay\":\"光\"");
        assertFalse(patched.equals(json), "差し込みが効いていること");
        byte[] patchedUtf8 = patched.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + patchedUtf8.length);
        buf.putInt(RaidUiProtocolCodec.MAGIC_S2C);
        buf.put((byte) 1);
        buf.put(patchedUtf8);
        RaidUiSnapshot decoded = RaidUiProtocolCodec.decodeSnapshotS2C(buf.array());
        assertEquals("LIGHT", decoded.tiers().get(0).bossWeakness());
        assertEquals("光", decoded.tiers().get(0).bossWeaknessDisplay());
        assertTrue(decoded.tiers().get(0).bossWeaknessLabel().equals("光"));
    }
}
