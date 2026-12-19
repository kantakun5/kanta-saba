package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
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

    // ---- B-289: minimum-multiplier filter ----

    @Test
    void afterSettleEightArgOverloadExists() throws Exception {
        assertNotNull(
                SlotAnnounce.class.getDeclaredMethod(
                        "afterSettle",
                        JavaPlugin.class,
                        String.class,
                        SlotMath.SpinResult.class,
                        long.class,
                        long.class,
                        int.class,
                        DiscordSrvRelay.AnnounceConfig.class,
                        long.class));
        assertEquals(12L, SlotAnnounce.DEFAULT_MIN_MULT);
        assertEquals("slot-announce-min-mult", SlotAnnounce.MIN_MULT_CONFIG_KEY);
    }

    @Test
    void normalizeMinMultObjectAcceptsOnlyIntegralTypesAtLeastOne() {
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) null));
        assertEquals(1L, SlotAnnounce.normalizeMinMult((Object) Integer.valueOf(1)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Integer.valueOf(12)));
        assertEquals(50L, SlotAnnounce.normalizeMinMult((Object) Integer.valueOf(50)));
        assertEquals(51L, SlotAnnounce.normalizeMinMult((Object) Long.valueOf(51L)));
        assertEquals(
                Long.MAX_VALUE,
                SlotAnnounce.normalizeMinMult((Object) Long.valueOf(Long.MAX_VALUE)));
        assertEquals(7L, SlotAnnounce.normalizeMinMult((Object) Short.valueOf((short) 7)));
        assertEquals(3L, SlotAnnounce.normalizeMinMult((Object) Byte.valueOf((byte) 3)));

        // Below 1 falls back to the default, never to "announce everything".
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Integer.valueOf(0)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Integer.valueOf(-1)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Long.valueOf(Long.MIN_VALUE)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Short.valueOf((short) 0)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Byte.valueOf((byte) -1)));

        // Wrong types fall back to the default, even numeric-looking ones.
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) "1"));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) "12"));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Double.valueOf(12.0)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Double.valueOf(12.5)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Float.valueOf(12f)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Boolean.TRUE));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) List.of(12)));
        assertEquals(12L, SlotAnnounce.normalizeMinMult((Object) Map.of()));
    }

    @Test
    void normalizeMinMultLongFallsBackBelowOne() {
        assertEquals(1L, SlotAnnounce.normalizeMinMult(1L));
        assertEquals(12L, SlotAnnounce.normalizeMinMult(12L));
        assertEquals(Long.MAX_VALUE, SlotAnnounce.normalizeMinMult(Long.MAX_VALUE));
        assertEquals(12L, SlotAnnounce.normalizeMinMult(0L));
        assertEquals(12L, SlotAnnounce.normalizeMinMult(-1L));
        assertEquals(12L, SlotAnnounce.normalizeMinMult(Long.MIN_VALUE));
    }

    @Test
    void readMinMultAndServiceHelperNormalizeConfig() {
        assertEquals(12L, SlotAnnounce.readMinMult(null));
        assertEquals(12L, SlotService.announceMinMultOf(null));

        YamlConfiguration missing = new YamlConfiguration();
        assertEquals(12L, SlotAnnounce.readMinMult(missing));
        assertEquals(12L, SlotService.announceMinMultOf(missing));

        assertEquals(12L, SlotAnnounce.readMinMult(cfgWithMinMult(Integer.valueOf(12))));
        assertEquals(1L, SlotAnnounce.readMinMult(cfgWithMinMult(Integer.valueOf(1))));
        assertEquals(50L, SlotAnnounce.readMinMult(cfgWithMinMult(Integer.valueOf(50))));
        assertEquals(51L, SlotService.announceMinMultOf(cfgWithMinMult(Long.valueOf(51L))));
        assertEquals(12L, SlotAnnounce.readMinMult(cfgWithMinMult("1")));
        assertEquals(12L, SlotAnnounce.readMinMult(cfgWithMinMult("12")));
        assertEquals(12L, SlotAnnounce.readMinMult(cfgWithMinMult(Integer.valueOf(0))));
        assertEquals(12L, SlotAnnounce.readMinMult(cfgWithMinMult(Integer.valueOf(-5))));
        assertEquals(12L, SlotAnnounce.readMinMult(cfgWithMinMult(Double.valueOf(12.0))));
    }

    @Test
    void bundledConfigDeclaresDefaultMinMult() throws Exception {
        YamlConfiguration bundled;
        try (InputStream in =
                        Objects.requireNonNull(SlotAnnounceTest.class.getResourceAsStream("/config.yml"));
                InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            bundled = YamlConfiguration.loadConfiguration(reader);
        }
        assertTrue(bundled.contains(SlotAnnounce.MIN_MULT_CONFIG_KEY));
        assertEquals(
                Integer.valueOf(12),
                bundled.get(SlotAnnounce.MIN_MULT_CONFIG_KEY),
                "bundled raw value must be the integer 12");
        assertEquals(12L, SlotAnnounce.readMinMult(bundled));
        assertEquals(12L, SlotService.announceMinMultOf(bundled));
    }

    @Test
    void shouldAnnounceCoinUsesNormalizedThreshold() {
        long def = SlotAnnounce.DEFAULT_MIN_MULT;
        assertFalse(SlotAnnounce.shouldAnnounceCoin(2L, def));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(4L, def));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(8L, def));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(10L, def));
        assertTrue(SlotAnnounce.shouldAnnounceCoin(12L, def));
        assertTrue(SlotAnnounce.shouldAnnounceCoin(20L, def));
        assertTrue(SlotAnnounce.shouldAnnounceCoin(50L, def));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(0L, def));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(-1L, def));

        assertTrue(SlotAnnounce.shouldAnnounceCoin(2L, 1L));
        assertTrue(SlotAnnounce.shouldAnnounceCoin(8L, 8L));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(4L, 8L));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(50L, 51L));

        // Invalid thresholds normalize to 12 instead of announcing everything.
        assertFalse(SlotAnnounce.shouldAnnounceCoin(10L, 0L));
        assertTrue(SlotAnnounce.shouldAnnounceCoin(12L, 0L));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(10L, -3L));
        assertTrue(SlotAnnounce.shouldAnnounceCoin(12L, Long.MIN_VALUE));
        assertFalse(SlotAnnounce.shouldAnnounceCoin(50L, Long.MAX_VALUE));
    }

    @Test
    void announcementsForFiltersCoinByMultiplier() {
        // ×8 bell and ×10 firework are below the default ×12: no public announcement.
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.BELL), 10_000L, 80_000L, 2, 12L)
                        .isEmpty());
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.FIREWORK), 10_000L, 100_000L, 2, 12L)
                        .isEmpty());

        List<SlotAnnounce.OutboundAnnouncement> diamond =
                SlotAnnounce.announcementsFor(
                        "kanta", win(SlotMath.Symbol.DIAMOND), 10_000L, 120_000L, 2, 12L);
        assertEquals(1, diamond.size());
        String plain = diamond.get(0).plain();
        assertTrue(plain.startsWith("[スロット]"));
        assertTrue(plain.contains("kanta"));
        assertTrue(plain.contains("×12"));
        assertTrue(plain.contains("賭け金 100.00 → 1200.00"));
        assertNotNull(diamond.get(0).rich());
        assertThrows(UnsupportedOperationException.class, () -> diamond.add(diamond.get(0)));

        assertEquals(
                1,
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.GOLD), 10_000L, 200_000L, 2, 12L)
                        .size());
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.GOLD), 10_000L, 200_000L, 2, 12L)
                        .get(0)
                        .plain()
                        .contains("×20"));
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.TOTEM), 10_000L, 500_000L, 2, 12L)
                        .get(0)
                        .plain()
                        .contains("×50"));

        // Custom thresholds: 1 announces ×2, 51 suppresses even ×50.
        assertEquals(
                1,
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.APPLE), 10_000L, 20_000L, 2, 1L)
                        .size());
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.TOTEM), 10_000L, 500_000L, 2, 51L)
                        .isEmpty());

        // minMult 0 normalizes to 12: ×10 suppressed, ×12 passes.
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.FIREWORK), 10_000L, 100_000L, 2, 0L)
                        .isEmpty());
        assertEquals(
                1,
                SlotAnnounce.announcementsFor(
                                "kanta", win(SlotMath.Symbol.DIAMOND), 10_000L, 120_000L, 2, 0L)
                        .size());
    }

    @Test
    void announcementsForKeepsTicketShoutsIndependent() {
        // ×8 coin suppressed, Ultimate ticket still shouted (ticket only).
        List<SlotAnnounce.OutboundAnnouncement> bellUltimate =
                SlotAnnounce.announcementsFor(
                        "kanta",
                        win(SlotMath.Symbol.BELL, List.of(GachaTicketItems.Rarity.ULTIMATE)),
                        10_000L,
                        80_000L,
                        2,
                        12L);
        assertEquals(1, bellUltimate.size());
        assertTrue(bellUltimate.get(0).plain().contains("おまけで"));
        assertTrue(bellUltimate.get(0).plain().contains("チケット×3"));

        // Lose + Ultimate → ticket only (legacy behaviour kept).
        assertEquals(
                1,
                SlotAnnounce.announcementsFor(
                                "kanta", lose(GachaTicketItems.Rarity.ULTIMATE), 10_000L, 0L, 2, 12L)
                        .size());

        // ×20 + Ultimate → coin then ticket, in that order.
        List<SlotAnnounce.OutboundAnnouncement> goldUltimate =
                SlotAnnounce.announcementsFor(
                        "kanta",
                        win(SlotMath.Symbol.GOLD, List.of(GachaTicketItems.Rarity.ULTIMATE)),
                        10_000L,
                        200_000L,
                        2,
                        12L);
        assertEquals(2, goldUltimate.size());
        assertTrue(goldUltimate.get(0).plain().contains("×20"));
        assertTrue(goldUltimate.get(1).plain().contains("おまけで"));

        // Epic is below Ultimate: never shouted, with or without a coin win.
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta", lose(GachaTicketItems.Rarity.EPIC), 10_000L, 0L, 2, 12L)
                        .isEmpty());
        assertTrue(
                SlotAnnounce.announcementsFor(
                                "kanta",
                                win(SlotMath.Symbol.BELL, List.of(GachaTicketItems.Rarity.EPIC)),
                                10_000L,
                                80_000L,
                                2,
                                12L)
                        .isEmpty());

        // ×50 with minMult 51: coin suppressed, ticket still shouted.
        List<SlotAnnounce.OutboundAnnouncement> totemUltimate51 =
                SlotAnnounce.announcementsFor(
                        "kanta",
                        win(SlotMath.Symbol.TOTEM, List.of(GachaTicketItems.Rarity.ULTIMATE)),
                        10_000L,
                        500_000L,
                        2,
                        51L);
        assertEquals(1, totemUltimate51.size());
        assertTrue(totemUltimate51.get(0).plain().contains("おまけで"));

        // Null / blank guards yield an empty list.
        assertTrue(SlotAnnounce.announcementsFor("kanta", null, 1L, 1L, 2, 12L).isEmpty());
        assertTrue(
                SlotAnnounce.announcementsFor(null, win(SlotMath.Symbol.DIAMOND), 1L, 1L, 2, 12L)
                        .isEmpty());
        assertTrue(
                SlotAnnounce.announcementsFor("   ", win(SlotMath.Symbol.DIAMOND), 1L, 1L, 2, 12L)
                        .isEmpty());
        assertTrue(
                SlotAnnounce.announcementsFor("", win(SlotMath.Symbol.DIAMOND), 1L, 1L, 2, 12L)
                        .isEmpty());
    }

    @Test
    void deliverSuppressesSubThresholdCoinToSingleLocalLog() {
        FakeOutput fake = new FakeOutput();
        deliverTo(fake, win(SlotMath.Symbol.FIREWORK), 12L); // ×10
        assertEquals(0, fake.broadcasts.size());
        assertEquals(1, fake.localLogs.size());
        assertTrue(fake.localLogs.get(0).contains("×10"));
        assertTrue(fake.localLogs.get(0).contains("100.00"));

        FakeOutput atThreshold = new FakeOutput();
        deliverTo(atThreshold, win(SlotMath.Symbol.DIAMOND), 12L); // ×12
        assertEquals(1, atThreshold.broadcasts.size());
        assertEquals(
                0,
                atThreshold.localLogs.size(),
                "broadcast() already writes the single log line; no duplicate");
        assertTrue(atThreshold.broadcasts.get(0).plain().contains("×12"));

        // minMult 0 normalizes to 12 inside deliver as well.
        FakeOutput zero = new FakeOutput();
        deliverTo(zero, win(SlotMath.Symbol.FIREWORK), 0L);
        assertEquals(0, zero.broadcasts.size());
        assertEquals(1, zero.localLogs.size());
    }

    @Test
    void deliverBroadcastsTicketsIndependentlyAndInOrder() {
        FakeOutput bellUltimate = new FakeOutput();
        deliverTo(
                bellUltimate,
                win(SlotMath.Symbol.BELL, List.of(GachaTicketItems.Rarity.ULTIMATE)),
                12L);
        assertEquals(1, bellUltimate.broadcasts.size(), "ticket only");
        assertEquals(1, bellUltimate.localLogs.size(), "suppressed coin keeps its single local log");
        assertEquals(2, bellUltimate.events.size());
        assertTrue(
                bellUltimate.events.get(0).startsWith("L:"),
                "suppressed coin log precedes the ticket broadcast");
        assertTrue(bellUltimate.events.get(1).startsWith("B:"));

        FakeOutput goldUltimate = new FakeOutput();
        deliverTo(
                goldUltimate,
                win(SlotMath.Symbol.GOLD, List.of(GachaTicketItems.Rarity.ULTIMATE)),
                12L);
        assertEquals(2, goldUltimate.broadcasts.size());
        assertEquals(0, goldUltimate.localLogs.size());
        assertTrue(goldUltimate.broadcasts.get(0).plain().contains("×20"), "coin first");
        assertTrue(
                goldUltimate.broadcasts.get(1).plain().contains("おまけで"), "ticket second");

        FakeOutput loseUltimate = new FakeOutput();
        deliverTo(loseUltimate, lose(GachaTicketItems.Rarity.ULTIMATE), 12L);
        assertEquals(1, loseUltimate.broadcasts.size());
        assertEquals(0, loseUltimate.localLogs.size());

        FakeOutput loseEpic = new FakeOutput();
        deliverTo(loseEpic, lose(GachaTicketItems.Rarity.EPIC), 12L);
        assertEquals(0, loseEpic.broadcasts.size());
        assertEquals(0, loseEpic.localLogs.size());
    }

    @Test
    void deliverDoesNotRetryOrDuplicateWhenDiscordRejects() {
        // The fake models production broadcast() when the Discord gate rejects: MC shout
        // recorded, the single internal log line written, nothing retried or rerouted. deliver
        // must neither retry the broadcast nor add a second local log.
        DiscordRejectingOutput fake = new DiscordRejectingOutput();
        deliverTo(fake, win(SlotMath.Symbol.DIAMOND), 12L);
        assertEquals(1, fake.broadcastCalls);
        assertEquals(1, fake.mcShouts.size());
        assertEquals(1, fake.internalLogs.size());
        assertEquals(0, fake.logLocalCalls);
    }

    @Test
    void deliverGuardsNullInputs() {
        FakeOutput fake = new FakeOutput();
        SlotAnnounce.deliver(null, win(SlotMath.Symbol.DIAMOND), 1L, 1L, 2, 12L, fake);
        SlotAnnounce.deliver("kanta", null, 1L, 1L, 2, 12L, fake);
        SlotAnnounce.deliver("kanta", win(SlotMath.Symbol.DIAMOND), 1L, 1L, 2, 12L, null);
        assertTrue(fake.broadcasts.isEmpty());
        assertTrue(fake.localLogs.isEmpty());
    }

    @Test
    void legacyOverloadsDelegateWithDefaultMinMult() {
        TestPlugin plugin = newTestPlugin();
        Server installed = installRecordingServer();
        // Real delegation through the 6/7-arg overloads is mandatory: the recording Server must
        // be installable in this JVM. Fail loudly here instead of falling back to the fake seam.
        assertNotNull(installed, "recording Server を設置できること");
        try {
            // ×8 is below the default ×12: suppressed on the real 6/7-arg paths (no MC/Discord
            // broadcast, single local log). The plugin is never enabled, so DiscordSrvRelay.send
            // is a no-op and no real Discord traffic occurs.
            SERVER_BROADCASTS.clear();
            plugin.handler.infos.clear();
            SlotAnnounce.afterSettle(
                    plugin, "kanta", win(SlotMath.Symbol.BELL), 10_000L, 80_000L, 2);
            assertEquals(0, SERVER_BROADCASTS.size(), "6-arg ×8 must not broadcast");
            assertEquals(1, plugin.handler.infos.size(), "6-arg ×8 keeps the single local log");
            assertTrue(plugin.handler.infos.get(0).contains("×8"));

            plugin.handler.infos.clear();
            SlotAnnounce.afterSettle(
                    plugin,
                    "kanta",
                    win(SlotMath.Symbol.BELL),
                    10_000L,
                    80_000L,
                    2,
                    DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG);
            assertEquals(0, SERVER_BROADCASTS.size(), "7-arg ×8 must not broadcast");
            assertEquals(1, plugin.handler.infos.size(), "7-arg ×8 keeps the single local log");

            SERVER_BROADCASTS.clear();
            plugin.handler.infos.clear();
            SlotAnnounce.afterSettle(
                    plugin, "kanta", win(SlotMath.Symbol.DIAMOND), 10_000L, 120_000L, 2);
            assertEquals(1, SERVER_BROADCASTS.size(), "6-arg ×12 broadcasts once");
            assertEquals(
                    1, plugin.handler.infos.size(), "6-arg ×12 logs once (inside broadcast)");

            SERVER_BROADCASTS.clear();
            plugin.handler.infos.clear();
            SlotAnnounce.afterSettle(
                    plugin,
                    "kanta",
                    win(SlotMath.Symbol.DIAMOND),
                    10_000L,
                    120_000L,
                    2,
                    DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG);
            assertEquals(1, SERVER_BROADCASTS.size(), "7-arg ×12 broadcasts once");
            assertEquals(
                    1, plugin.handler.infos.size(), "7-arg ×12 logs once (inside broadcast)");
        } finally {
            uninstallRecordingServer();
            Server afterUninstall = Bukkit.getServer();
            assertTrue(
                    afterUninstall == null || afterUninstall == recordingServerProxy,
                    "uninstall 後も recording Server 以外が残っていないこと");
        }
    }

    @Test
    void announceSettingsPairsDestinationAndMinMultFromSameConfig() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("discord-announce-channel-id", "12345678901234567");
        cfg.set(SlotAnnounce.MIN_MULT_CONFIG_KEY, Integer.valueOf(20));
        SlotService.AnnounceSettings settings = SlotService.announceSettingsOf(cfg);
        assertEquals(20L, settings.minMult());
        assertEquals(DiscordSrvRelay.DestinationKind.EXPLICIT, settings.discord().kind());
        assertEquals("12345678901234567", settings.discord().channelId());

        // Missing keys: legacy destination + default multiplier.
        SlotService.AnnounceSettings missing =
                SlotService.announceSettingsOf(new YamlConfiguration());
        assertEquals(12L, missing.minMult());
        assertEquals(DiscordSrvRelay.DestinationKind.LEGACY, missing.discord().kind());

        // Invalid multiplier type falls back to 12; the destination read stays typed (B-285).
        YamlConfiguration bad = new YamlConfiguration();
        bad.set(SlotAnnounce.MIN_MULT_CONFIG_KEY, "20");
        bad.set("discord-announce-channel-id", Integer.valueOf(123));
        SlotService.AnnounceSettings badSettings = SlotService.announceSettingsOf(bad);
        assertEquals(12L, badSettings.minMult());
        assertEquals(DiscordSrvRelay.DestinationKind.INVALID, badSettings.discord().kind());

        YamlConfiguration negative = new YamlConfiguration();
        negative.set(SlotAnnounce.MIN_MULT_CONFIG_KEY, Integer.valueOf(-1));
        assertEquals(12L, SlotService.announceSettingsOf(negative).minMult());

        // Null config still yields the default multiplier (destination mirrors announceConfigOf).
        assertEquals(12L, SlotService.announceSettingsOf(null).minMult());
    }

    @Test
    void announceSettingsSnapshotIsUnaffectedByConfigReload() {
        YamlConfiguration before = new YamlConfiguration();
        before.set("discord-announce-channel-id", "");
        before.set(SlotAnnounce.MIN_MULT_CONFIG_KEY, Integer.valueOf(8));
        SlotService.AnnounceSettings snapshot = SlotService.announceSettingsOf(before);

        // Simulate a formal reload: a different config object with new values becomes current.
        YamlConfiguration after = new YamlConfiguration();
        after.set("discord-announce-channel-id", "12345678901234567");
        after.set(SlotAnnounce.MIN_MULT_CONFIG_KEY, Integer.valueOf(51));
        SlotService.AnnounceSettings reloaded = SlotService.announceSettingsOf(after);

        // The earlier snapshot keeps its own generation's pair (no mixed reads).
        assertEquals(8L, snapshot.minMult());
        assertEquals(DiscordSrvRelay.DestinationKind.LEGACY, snapshot.discord().kind());
        assertEquals(51L, reloaded.minMult());
        assertEquals(DiscordSrvRelay.DestinationKind.EXPLICIT, reloaded.discord().kind());

        // Mutating the source config afterwards does not rewrite the snapshot.
        before.set(SlotAnnounce.MIN_MULT_CONFIG_KEY, Integer.valueOf(99));
        assertEquals(8L, snapshot.minMult());
    }

    // ---- helpers ----

    private static SlotMath.SpinResult win(SlotMath.Symbol symbol) {
        return win(symbol, List.of());
    }

    private static SlotMath.SpinResult win(
            SlotMath.Symbol symbol, List<GachaTicketItems.Rarity> tickets) {
        return new SlotMath.SpinResult(
                new SlotMath.Symbol[] {symbol, symbol, symbol},
                symbol.profitMultiplier(),
                SlotMath.OutcomeKind.THREE_OF_A_KIND,
                tickets,
                false);
    }

    private static SlotMath.SpinResult lose(GachaTicketItems.Rarity... tickets) {
        return new SlotMath.SpinResult(
                new SlotMath.Symbol[] {
                    SlotMath.Symbol.APPLE, SlotMath.Symbol.BELL, SlotMath.Symbol.DIAMOND
                },
                0L,
                SlotMath.OutcomeKind.LOSE,
                List.of(tickets),
                false);
    }

    private static YamlConfiguration cfgWithMinMult(Object value) {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set(SlotAnnounce.MIN_MULT_CONFIG_KEY, value);
        return cfg;
    }

    private static void deliverTo(
            SlotAnnounce.AnnounceOutput output, SlotMath.SpinResult result, long minMult) {
        SlotAnnounce.deliver("kanta", result, 10_000L, 120_000L, 2, minMult, output);
    }

    private static final class FakeOutput implements SlotAnnounce.AnnounceOutput {
        final List<SlotAnnounce.OutboundAnnouncement> broadcasts = new ArrayList<>();
        final List<String> localLogs = new ArrayList<>();
        final List<String> events = new ArrayList<>();

        @Override
        public void broadcast(Component rich, String plain) {
            broadcasts.add(new SlotAnnounce.OutboundAnnouncement(rich, plain));
            events.add("B:" + plain);
        }

        @Override
        public void logLocal(String plain) {
            localLogs.add(plain);
            events.add("L:" + plain);
        }
    }

    /**
     * Test double modelling the production {@code broadcast(...)} contract when the Discord send
     * gate rejects the message: MC shout only, no resend/reroute. The Discord gate itself is
     * verified in {@code DiscordSrvRelayTest}; here we only verify that {@code deliver} neither
     * retries, duplicates the local log, nor double-sends.
     */
    private static final class DiscordRejectingOutput implements SlotAnnounce.AnnounceOutput {
        int broadcastCalls;
        final List<Component> mcShouts = new ArrayList<>();
        final List<String> internalLogs = new ArrayList<>();
        int logLocalCalls;

        @Override
        public void broadcast(Component rich, String plain) {
            broadcastCalls++;
            mcShouts.add(rich);
            internalLogs.add(plain);
        }

        @Override
        public void logLocal(String plain) {
            logLocalCalls++;
        }
    }

    private static final class RecordingHandler extends Handler {
        final List<String> infos = new ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            if (record.getLevel() == Level.INFO) {
                infos.add(record.getMessage());
            }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }

    /**
     * Never enabled, so {@code DiscordSrvRelay.send} is a no-op; logger records INFO lines.
     * Instances are allocated without running the {@code JavaPlugin} constructor (which requires
     * a plugin classloader), mirroring the other module tests in this repository.
     */
    private static final class TestPlugin extends JavaPlugin {
        RecordingHandler handler;
        private Logger recordingLogger;

        @Override
        public Logger getLogger() {
            return recordingLogger;
        }
    }

    private static TestPlugin newTestPlugin() {
        TestPlugin plugin = allocateTestPlugin();
        plugin.handler = new RecordingHandler();
        plugin.recordingLogger = new Logger("b289-slot-announce-test-" + System.nanoTime(), null) {};
        plugin.recordingLogger.setLevel(Level.ALL);
        plugin.recordingLogger.setUseParentHandlers(false);
        plugin.recordingLogger.addHandler(plugin.handler);
        return plugin;
    }

    private static TestPlugin allocateTestPlugin() {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            java.lang.reflect.Method allocate =
                    unsafeType.getMethod("allocateInstance", Class.class);
            return (TestPlugin) allocate.invoke(unsafe, TestPlugin.class);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to allocate TestPlugin", ex);
        }
    }

    private static final List<Object> SERVER_BROADCASTS = new ArrayList<>();
    private static final Logger RECORDING_SERVER_LOGGER = createRecordingServerLogger();
    private static Server recordingServerProxy;

    private static Logger createRecordingServerLogger() {
        Logger logger = Logger.getLogger("b289-recording-server");
        logger.setUseParentHandlers(false);
        return logger;
    }

    private static Server newRecordingServer() {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("broadcast")) {
                        SERVER_BROADCASTS.add(args != null && args.length > 0 ? args[0] : null);
                        return 0;
                    }
                    // Bukkit.setServer logs the install via getLogger().info(...) and builds its
                    // version message from getName()/getBukkitVersion(); returning null for these
                    // makes setServer fail after the static field was already overwritten.
                    if (name.equals("getLogger")) {
                        return RECORDING_SERVER_LOGGER;
                    }
                    if (name.equals("getName")) {
                        return "B289RecordingServer";
                    }
                    if (name.equals("getVersion")
                            || name.equals("getBukkitVersion")
                            || name.equals("getMinecraftVersion")) {
                        return "test";
                    }
                    if (name.equals("toString")) {
                        return "B289RecordingServer";
                    }
                    if (name.equals("hashCode")) {
                        return System.identityHashCode(proxy);
                    }
                    if (name.equals("equals")) {
                        return proxy == (args == null ? null : args[0]);
                    }
                    return defaultValue(method.getReturnType());
                };
        return (Server)
                Proxy.newProxyInstance(
                        SlotAnnounceTest.class.getClassLoader(),
                        new Class<?>[] {Server.class},
                        handler);
    }

    /**
     * Installs the recording {@code Server} once when the singleton is still free; returns
     * {@code null} when it is already owned by another server. The private static {@code server}
     * field is set directly by reflection instead of going through {@code Bukkit.setServer}:
     * setServer's install logging / version-message path (Paper ServerBuildInfo dependent) can
     * throw inside a unit test even though the field assignment itself already happened.
     */
    private static Server installRecordingServer() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            Object current = field.get(null);
            if (current != null) {
                return current == recordingServerProxy ? recordingServerProxy : null;
            }
            if (recordingServerProxy == null) {
                recordingServerProxy = newRecordingServer();
            }
            field.set(null, recordingServerProxy);
            return Bukkit.getServer() == recordingServerProxy ? recordingServerProxy : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    private static void uninstallRecordingServer() {
        // Best-effort restore so later tests in this JVM see no Bukkit server, as before.
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            field.set(null, null);
        } catch (Throwable ignored) {
            // If the field cannot be reset, the recording proxy stays installed and
            // installRecordingServer() will reuse it on the next call.
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }
}
