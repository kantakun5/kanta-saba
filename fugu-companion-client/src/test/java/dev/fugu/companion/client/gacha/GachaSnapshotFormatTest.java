package dev.fugu.companion.client.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.companion.client.gacha.GachaSnapshot.BandHint;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-279 B-8 (EC93/EC94): {@code formatCoins} honors the real currency scale 0..6 (no longer
 * clamped to 4), and {@code rarityBandHintJaFromConfig} generates the band hint from the S2C
 * {@code bandHints}/{@code enchantMaxLevel} tail when present, falling back to the legacy fixed
 * wording on old servers. C-07: a one-sided band collapsed to zero also falls back.
 */
class GachaSnapshotFormatTest {

    @Test
    void formatCoinsSupportsScaleZeroToSix() {
        assertEquals("100", GachaSnapshot.formatCoins(100L, 0));
        assertEquals("1.5", GachaSnapshot.formatCoins(15L, 1));
        assertEquals("1,234", GachaSnapshot.formatCoins(123_400L, 2));
        assertEquals("1,234.50", GachaSnapshot.formatCoins(123_450L, 2));
        assertEquals("¥100", GachaSnapshot.formatYen(10_000L, 2));
        assertEquals("12.345", GachaSnapshot.formatCoins(12_345L, 3));
        assertEquals("1.2345", GachaSnapshot.formatCoins(12_345L, 4));
        assertEquals("1.23456", GachaSnapshot.formatCoins(123_456L, 5));
        assertEquals("123.456789", GachaSnapshot.formatCoins(123_456_789L, 6));
        assertEquals("0.000001", GachaSnapshot.formatCoins(1L, 6));
    }

    @Test
    void nonDefaultServerPricesFormatFromSnapshotValues() {
        // Fix-5 B-7 material: display must use the server's effective prices carried in the
        // snapshot (here pull=12345 / ticket=23456 minor at scale 2), never a fixed 100C.
        GachaSnapshot snap =
                new GachaSnapshot(
                        true, 6L, 1L, 50_000L, 2, 12_345L, 23_456L, 3, 50, 1, 5, 0,
                        false, false, List.of(), "COMMON", "IDLE", "COMMON",
                        false, false, false, List.of(), List.of(), false, 0L, 0L, 0L, "");
        assertEquals(12_345L, snap.pullCostMinor());
        assertEquals(23_456L, snap.ticketCostMinor());
        assertEquals("¥123.45", GachaSnapshot.formatYen(snap.pullCostMinor(), snap.scale()));
        assertEquals("¥234.56", GachaSnapshot.formatYen(snap.ticketCostMinor(), snap.scale()));
        assertEquals("123.45", GachaSnapshot.formatCoins(snap.pullCostMinor(), snap.scale()));
        assertEquals("234.56", GachaSnapshot.formatCoins(snap.ticketCostMinor(), snap.scale()));
    }

    @Test
    void formatCoinsClampsOutOfRangeScaleToZeroToSix() {
        assertEquals("100", GachaSnapshot.formatCoins(100L, -3));
        // Scale 9 clamps to the real maximum of 6 (previously clamped to 4).
        assertEquals("1.234567", GachaSnapshot.formatCoins(1_234_567L, 9));
    }

    @Test
    void bandHintFallsBackToLegacyWordingWithoutConfig() {
        assertEquals(
                GachaSnapshot.rarityBandHintJa("COMMON"),
                GachaSnapshot.EMPTY.rarityBandHintJaFromConfig("COMMON"));
        assertEquals(
                "主帯 Lv.1〜9 / 上振れ Lv.10",
                GachaSnapshot.EMPTY.rarityBandHintJaFromConfig("COMMON"));
        assertEquals(
                GachaSnapshot.rarityBandHintJa("GOKUJO"),
                GachaSnapshot.EMPTY.rarityBandHintJaFromConfig("GOKUJO"));
    }

    @Test
    void bandHintGeneratedFromServerConfig() {
        GachaSnapshot snap =
                GachaSnapshot.EMPTY.withBandHints(
                        List.of(
                                new BandHint("COMMON", 1, 9, 10, 10),
                                new BandHint("EPIC", 70, 150, 151, 280),
                                new BandHint("GOKUJO", 0, 0, 0, 0)));
        assertEquals("主帯 Lv.1〜9 / 上振れ Lv.10", snap.rarityBandHintJaFromConfig("COMMON"));
        assertEquals("主帯 Lv.70〜150 / 上振れ Lv.151〜280", snap.rarityBandHintJaFromConfig("EPIC"));
        // GOKUJO carries no real band (all zeros) -> legacy fixed wording.
        assertEquals(
                GachaSnapshot.rarityBandHintJa("GOKUJO"), snap.rarityBandHintJaFromConfig("GOKUJO"));
        // Rarity the server did not describe -> legacy default wording.
        assertEquals(
                GachaSnapshot.rarityBandHintJa("UNKNOWN"), snap.rarityBandHintJaFromConfig("UNKNOWN"));
    }

    @Test
    void bandHintClipsUpsideToEnchantMaxLevel() {
        GachaSnapshot snap =
                GachaSnapshot.EMPTY.withBandHints(
                                List.of(new BandHint("MORIMORI", 1500, 1850, 1851, 3000)))
                        .withEnchantMaxLevel(2048);
        assertEquals(
                "主帯 Lv.1500〜1850 / 上振れ Lv.1851〜2048",
                snap.rarityBandHintJaFromConfig("MORIMORI"));
    }

    @Test
    void bandHintFallsBackToLegacyWhenOneSideCollapsedToZero() {
        // C-07: only the main band collapsed (0,0) while upside survives -> legacy wording,
        // never "主帯 Lv.0 / 上振れ Lv.N".
        GachaSnapshot mainCollapsed =
                GachaSnapshot.EMPTY.withBandHints(List.of(new BandHint("COMMON", 0, 0, 10, 10)));
        assertEquals(
                GachaSnapshot.rarityBandHintJa("COMMON"),
                mainCollapsed.rarityBandHintJaFromConfig("COMMON"));
        assertEquals(
                "主帯 Lv.1〜9 / 上振れ Lv.10", mainCollapsed.rarityBandHintJaFromConfig("COMMON"));
        // C-07: only the upside band collapsed -> legacy wording as well.
        GachaSnapshot upsideCollapsed =
                GachaSnapshot.EMPTY.withBandHints(List.of(new BandHint("COMMON", 1, 9, 0, 0)));
        assertEquals(
                GachaSnapshot.rarityBandHintJa("COMMON"),
                upsideCollapsed.rarityBandHintJaFromConfig("COMMON"));
    }

    @Test
    void bandHintLookupIsCaseInsensitiveAndNullSafe() {
        GachaSnapshot snap =
                GachaSnapshot.EMPTY.withBandHints(List.of(new BandHint("rare", 28, 58, 59, 95)));
        assertEquals("主帯 Lv.28〜58 / 上振れ Lv.59〜95", snap.rarityBandHintJaFromConfig("RARE"));
        assertEquals(
                GachaSnapshot.rarityBandHintJa(null), snap.rarityBandHintJaFromConfig(null));
    }
}
