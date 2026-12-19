package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

class SlotAnnounceTest {
    @Test
    void coinPlainIncludesPlayerAndPayout() {
        String line = SlotAnnounce.coinPlain("kanta", "トーテム | トーテム | トーテム", 50L, "100.00", "5000.00");
        assertTrue(line.contains("kanta"));
        assertTrue(line.contains("×50"));
        assertTrue(line.contains("トーテム"));
        assertTrue(line.startsWith("[スロット]"));
    }

    @Test
    void ticketPlainIncludesRarity() {
        String line = SlotAnnounce.ticketPlain("kanta", "アルティメット", 3);
        assertTrue(line.contains("kanta"));
        assertTrue(line.contains("アルティメット"));
        assertTrue(line.contains("×3"));
    }

    @Test
    void stripSectionRemovesLegacyColor() {
        assertEquals("アルティメット", SlotAnnounce.stripSection("§5アルティメット"));
    }

    @Test
    void ticketDisplayLineIsTriple() {
        SlotMath.SpinResult result =
                new SlotMath.SpinResult(
                        new SlotMath.Symbol[] {
                            SlotMath.Symbol.APPLE, SlotMath.Symbol.BELL, SlotMath.Symbol.TOTEM
                        },
                        0L,
                        SlotMath.OutcomeKind.LOSE,
                        java.util.List.of(GachaTicketItems.Rarity.DIRT),
                        false);
        assertEquals("ダート | ダート | ダート", result.ticketDisplayLine());
    }

    @Test
    void afterSettleKeepsLegacySignatureAndAddsDestinationOverload() throws Exception {
        // B-285: the legacy 6-arg signature stays for compatibility; the 7-arg overload
        // additionally carries the configured Discord announce destination.
        assertNotNull(
                SlotAnnounce.class.getDeclaredMethod(
                        "afterSettle",
                        JavaPlugin.class,
                        String.class,
                        SlotMath.SpinResult.class,
                        long.class,
                        long.class,
                        int.class));
        assertNotNull(
                SlotAnnounce.class.getDeclaredMethod(
                        "afterSettle",
                        JavaPlugin.class,
                        String.class,
                        SlotMath.SpinResult.class,
                        long.class,
                        long.class,
                        int.class,
                        DiscordSrvRelay.AnnounceConfig.class));
        assertNotNull(
                DiscordSrvRelay.class.getDeclaredMethod(
                        "send", JavaPlugin.class, String.class, String.class));
        assertNotNull(
                DiscordSrvRelay.class.getDeclaredMethod(
                        "send",
                        JavaPlugin.class,
                        String.class,
                        DiscordSrvRelay.AnnounceConfig.class));
    }
}
