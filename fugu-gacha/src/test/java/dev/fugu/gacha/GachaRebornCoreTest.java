package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.gacha.GachaWireCodec.GachaAction;
import dev.fugu.gacha.GachaWireCodec.GachaSnapshot;
import dev.fugu.gacha.GachaWireCodec.PullOutcome;
import dev.fugu.gacha.GachaWireCodec.TicketStock;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GachaRebornCoreTest {

    @Test
    void wireCodecSnapshotRoundTripMultiOutcomeJapaneseAndFlags() {
        List<TicketStock> tickets = new ArrayList<>();
        int idx = 1;
        for (GachaTicketItems.Rarity r : GachaPullService.RARITY_LADDER) {
            tickets.add(
                    new TicketStock(
                            r.name(),
                            GachaPullService.stripLegacyFormatting(r.rarityLabel()),
                            idx++,
                            GachaCompanionBridge.rarityColorRgb(r)));
        }
        List<String> reelStrip = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            reelStrip.add(i == 12 ? "NETHERITE_SWORD" : "DIAMOND");
        }
        List<PullOutcome> outcomes = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            outcomes.add(
                    new PullOutcome(
                            "DIAMOND_PICKAXE",
                            "ダイヤモンドのツルハシ",
                            "効率強化",
                            75 + i * 10,
                            "EPIC",
                            "EPIC",
                            i == 7,
                            false,
                            false,
                            ""));
        }
        outcomes.add(
                new PullOutcome(
                        "NETHERITE_SWORD",
                        "ネザライトの剣",
                        "ダメージ増加",
                        1850,
                        "MYTHIC",
                        "MORIMORI",
                        false,
                        true,
                        false,
                        ""));
        outcomes.add(
                new PullOutcome(
                        "NETHER_STAR",
                        "Discord Nitro 1ヶ月",
                        "極上抽選",
                        0,
                        "GOKUJO",
                        "GOKUJO",
                        false,
                        false,
                        true,
                        "Discord Nitro 1ヶ月"));

        GachaSnapshot snap =
                new GachaSnapshot(
                        true,
                        42L,
                        7L,
                        1_234_567L,
                        2,
                        10_000L,
                        10_000L,
                        89,
                        90,
                        3,
                        5,
                        2,
                        true,
                        false,
                        tickets,
                        "MORIMORI",
                        "MULTI_REVEAL",
                        "GOKUJO",
                        true,
                        true,
                        true,
                        reelStrip,
                        outcomes,
                        true,
                        6_000_000L,
                        4_000_000L,
                        4_000_000L,
                        "✦ 昇格演出! \"極上\" \\ OK");

        byte[] encoded = GachaWireCodec.encodeSnapshotS2C(snap);
        ByteBuffer header = ByteBuffer.wrap(encoded);
        assertEquals(GachaWireCodec.MAGIC_S2C, header.getInt());
        assertEquals(0x46474331, GachaWireCodec.MAGIC_S2C);
        assertEquals(GachaWireCodec.PROTOCOL_VERSION, Byte.toUnsignedInt(header.get()));

        GachaSnapshot decoded = GachaWireCodec.decodeSnapshotS2C(encoded);
        assertTrue(decoded.open());
        assertEquals(42L, decoded.seq());
        assertEquals(7L, decoded.eventId());
        assertEquals(1_234_567L, decoded.balanceMinor());
        assertEquals(2, decoded.scale());
        assertEquals(10_000L, decoded.pullCostMinor());
        assertEquals(10_000L, decoded.ticketCostMinor());
        assertEquals(89, decoded.pityCount());
        assertEquals(90, decoded.pityThreshold());
        assertEquals(3, decoded.dailyBought());
        assertEquals(5, decoded.dailyCap());
        assertEquals(2, decoded.pendingCount());
        assertTrue(decoded.hasResumeSession());
        assertFalse(decoded.inFlight());
        assertEquals(11, decoded.tickets().size());
        assertEquals("MORIMORI", decoded.tickets().get(9).rarity());
        assertEquals("かんたもりもり", decoded.tickets().get(9).labelJa());
        assertEquals("極上", decoded.tickets().get(10).labelJa());
        assertEquals("MORIMORI", decoded.selectedRarity());
        assertEquals("MULTI_REVEAL", decoded.animPhase());
        assertEquals("GOKUJO", decoded.showcaseTier());
        assertTrue(decoded.fakeoutUpgrade());
        assertTrue(decoded.pityTriggered());
        assertTrue(decoded.freeSpinTriggered());
        assertEquals(16, decoded.reelStripMaterials().size());
        assertEquals("NETHERITE_SWORD", decoded.reelStripMaterials().get(12));
        assertEquals(10, decoded.outcomes().size());
        assertTrue(decoded.outcomes().get(7).pity());
        assertTrue(decoded.outcomes().get(8).freeSpin());
        assertEquals("ネザライトの剣", decoded.outcomes().get(8).itemNameJa());
        assertEquals("ダメージ増加", decoded.outcomes().get(8).enchantNameJa());
        assertEquals(1850, decoded.outcomes().get(8).enchantLevel());
        assertTrue(decoded.outcomes().get(9).gokujoWin());
        assertEquals("Discord Nitro 1ヶ月", decoded.outcomes().get(9).gokujoPrizeName());
        assertTrue(decoded.canReroll());
        assertEquals(6_000_000L, decoded.rerollItemCostMinor());
        assertEquals(4_000_000L, decoded.rerollEnchantCostMinor());
        assertEquals(4_000_000L, decoded.rerollLevelCostMinor());
        assertEquals("✦ 昇格演出! \"極上\" \\ OK", decoded.notice());
    }

    @Test
    void wireCodecActionC2SRoundTripAndRejections() {
        List<GachaAction> validActions =
                List.of(
                        new GachaAction("OPEN", "", 0),
                        new GachaAction("select_rarity", "epic", 0),
                        new GachaAction("PULL_COIN", "", 0),
                        new GachaAction("OPEN_TICKET", "RARE", 1),
                        new GachaAction("OPEN_MULTI", "COMMON", 10),
                        new GachaAction("BUY_TICKET", "COMMON", 5),
                        new GachaAction("CLAIM", "", 0),
                        new GachaAction("RESUME", "", 0),
                        new GachaAction("CLASSIC", "", 0),
                        new GachaAction("CLOSE", "", 0));
        for (GachaAction act : validActions) {
            byte[] wire = GachaWireCodec.encodeActionC2S(act);
            ByteBuffer buf = ByteBuffer.wrap(wire);
            assertEquals(GachaWireCodec.MAGIC_C2S, buf.getInt());
            assertEquals(0x46474B31, GachaWireCodec.MAGIC_C2S);
            assertEquals(1, Byte.toUnsignedInt(buf.get()));
            GachaAction decoded = GachaWireCodec.decodeActionC2S(wire);
            assertEquals(act, decoded);
        }

        // Wrong magic / cross-channel magic
        byte[] validC2S = GachaWireCodec.encodeActionC2S(new GachaAction("OPEN", "", 0));
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeSnapshotS2C(validC2S));

        byte[] badMagic = validC2S.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(badMagic));

        // Unsupported version
        byte[] badVer = validC2S.clone();
        badVer[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(badVer));
        badVer[4] = 0;
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(badVer));

        // Truncated / empty / null
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(null));
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(new byte[5]));
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeSnapshotS2C(new byte[4]));

        // Oversize payloads
        byte[] oversizedC2S = new byte[GachaWireCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedC2S).putInt(GachaWireCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(oversizedC2S));

        byte[] oversizedS2C = new byte[GachaWireCodec.MAX_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedS2C).putInt(GachaWireCodec.MAGIC_S2C).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeSnapshotS2C(oversizedS2C));

        // Malformed UTF-8 payload
        byte[] badUtf8 =
                new byte[] {
                    0x46, 0x47, 0x4B, 0x31, 0x01, '{', '"', 't', (byte) 0xFF, (byte) 0xFE, '"', '}'
                };
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(badUtf8));

        // Unknown actions & invalid bounds
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaWireCodec.encodeActionC2S(new GachaAction("HACK_OP", "", 0)));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaWireCodec.encodeActionC2S(new GachaAction("SELECT_RARITY", "", 0)));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaWireCodec.encodeActionC2S(new GachaAction("OPEN_MULTI", "COMMON", 11)));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaWireCodec.encodeActionC2S(new GachaAction("OPEN_MULTI", "COMMON", -1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaWireCodec.encodeActionC2S(new GachaAction("BUY_TICKET", "COMMON", 6)));

        // Wire unknown action rejected on decode
        byte[] unknownWire = rawFrame(GachaWireCodec.MAGIC_C2S, 1, "{\"type\":\"UNKNOWN_CMD\"}");
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(unknownWire));

        // Trailing garbage JSON rejected
        byte[] trailingWire = rawFrame(GachaWireCodec.MAGIC_C2S, 1, "{\"type\":\"OPEN\"} garbage");
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(trailingWire));

        // Non-string JSON values rejected by asString
        byte[] nonStringType = rawFrame(GachaWireCodec.MAGIC_C2S, 1, "{\"type\":123}");
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(nonStringType));
        byte[] nonStringRarity = rawFrame(GachaWireCodec.MAGIC_C2S, 1, "{\"type\":\"OPEN\",\"rarity\":42}");
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeActionC2S(nonStringRarity));

        // Channels do not collide with Casino channels
        assertEquals("fugu:gacha_s2c", GachaWireCodec.S2C_CHANNEL);
        assertEquals("fugu:gacha_c2s", GachaWireCodec.C2S_CHANNEL);
        assertNotEquals(CasinoWireCodec.S2C_CHANNEL, GachaWireCodec.S2C_CHANNEL);
        assertNotEquals(CasinoWireCodec.C2S_CHANNEL, GachaWireCodec.C2S_CHANNEL);
    }

    @Test
    void showcaseTierClassificationAndFakeoutUpgradeRules() {
        assertEquals("COMMON", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.DIRT, 3, false, false));
        assertEquals("UNCOMMON", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.COMMON, 10, true, false));
        assertEquals("UNCOMMON", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.UNCOMMON, 20, false, false));
        assertEquals("RARE", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.UNCOMMON, 40, true, false));
        assertEquals("RARE", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.RARE, 40, false, false));
        assertEquals("EPIC", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.RARE, 80, true, false));
        assertEquals("EPIC", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.EPIC, 120, false, false));
        assertEquals("EPIC", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.ULTIMATE, 350, false, false));
        assertEquals("LEGENDARY", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.ULTIMATE, 550, true, false));
        assertEquals("LEGENDARY", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.LEGENDARY, 900, false, false));
        assertEquals("MYTHIC", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.LEGENDARY, 1500, true, false));
        assertEquals("MYTHIC", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.MORIMORI, 1700, false, false));
        assertEquals("COMMON", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.GOKUJO, 0, false, false));
        assertEquals("GOKUJO", GachaPullService.classifyOutcomeTier(GachaTicketItems.Rarity.GOKUJO, 0, false, true));

        List<PullOutcome> mixed =
                List.of(
                        new PullOutcome("COAL", "石炭", "耐久力", 5, "COMMON", "COMMON", false, false, false, ""),
                        new PullOutcome("DIAMOND", "ダイヤ", "修繕", 600, "LEGENDARY", "LEGENDARY", false, false, false, ""),
                        new PullOutcome("IRON_INGOT", "鉄", "効率強化", 40, "RARE", "RARE", false, false, false, ""));
        assertEquals("LEGENDARY", GachaPullService.highestShowcaseTier(mixed));
        assertEquals("DIAMOND", GachaPullService.bestOutcome(mixed).material());

        // Low tiers without pity/Lv>=500 NEVER fakeout
        assertFalse(GachaPullService.isFakeoutEligible("COMMON", 10, false, false));
        assertFalse(GachaPullService.isFakeoutEligible("UNCOMMON", 30, false, false));
        assertFalse(GachaPullService.isFakeoutEligible("RARE", 90, false, false));
        assertFalse(GachaPullService.rollFakeoutUpgrade("RARE", 90, false, false, 0.0));

        // EPIC is eligible with probabilistic roll
        assertTrue(GachaPullService.isFakeoutEligible("EPIC", 120, false, false));
        assertTrue(GachaPullService.rollFakeoutUpgrade("EPIC", 120, false, false, 0.10));
        assertFalse(GachaPullService.rollFakeoutUpgrade("EPIC", 120, false, false, 0.80));

        // LEGENDARY / Lv>=500 eligible with higher chance
        assertTrue(GachaPullService.isFakeoutEligible("LEGENDARY", 600, false, false));
        assertTrue(GachaPullService.rollFakeoutUpgrade("LEGENDARY", 600, false, false, 0.50));
        assertFalse(GachaPullService.rollFakeoutUpgrade("LEGENDARY", 600, false, false, 0.90));
        assertTrue(GachaPullService.isFakeoutEligible("COMMON", 500, false, false));

        // MYTHIC, pityTriggered, and gokujoWin ALWAYS trigger dramatic fakeout
        assertTrue(GachaPullService.rollFakeoutUpgrade("MYTHIC", 1800, false, false, 0.99));
        assertTrue(GachaPullService.rollFakeoutUpgrade("COMMON", 10, true, false, 0.99));
        assertTrue(GachaPullService.rollFakeoutUpgrade("GOKUJO", 0, false, true, 0.99));
    }

    @Test
    void multiOpenClampingGokujoProtectionAndAutoPick() {
        assertEquals(1, GachaPullService.clampBatchCount(-10));
        assertEquals(1, GachaPullService.clampBatchCount(0));
        assertEquals(1, GachaPullService.clampBatchCount(1));
        assertEquals(5, GachaPullService.clampBatchCount(5));
        assertEquals(10, GachaPullService.clampBatchCount(10));
        assertEquals(10, GachaPullService.clampBatchCount(64));

        // Gokujo allows single open (<=1) but strictly blocks multi-open (>1)
        assertTrue(GachaPullService.isMultiOpenAllowed(GachaTicketItems.Rarity.COMMON, 10));
        assertTrue(GachaPullService.isMultiOpenAllowed(GachaTicketItems.Rarity.MORIMORI, 10));
        assertTrue(GachaPullService.isMultiOpenAllowed(GachaTicketItems.Rarity.GOKUJO, 1));
        assertFalse(GachaPullService.isMultiOpenAllowed(GachaTicketItems.Rarity.GOKUJO, 2));
        assertFalse(GachaPullService.isMultiOpenAllowed(GachaTicketItems.Rarity.GOKUJO, 10));
        assertFalse(GachaPullService.isMultiOpenAllowed(null, 1));

        // Auto-pick selects highest-count non-GOKUJO rarity
        Map<GachaTicketItems.Rarity, Integer> onlyGokujo = new EnumMap<>(GachaTicketItems.Rarity.class);
        onlyGokujo.put(GachaTicketItems.Rarity.GOKUJO, 50);
        assertEquals(Optional.empty(), GachaPullService.pickBestAutoOpenRarity(onlyGokujo));

        Map<GachaTicketItems.Rarity, Integer> held = new EnumMap<>(GachaTicketItems.Rarity.class);
        held.put(GachaTicketItems.Rarity.GOKUJO, 99);
        held.put(GachaTicketItems.Rarity.COMMON, 4);
        held.put(GachaTicketItems.Rarity.RARE, 9);
        held.put(GachaTicketItems.Rarity.EPIC, 2);
        assertEquals(Optional.of(GachaTicketItems.Rarity.RARE), GachaPullService.pickBestAutoOpenRarity(held));

        // Rarity aliases and full ladder coverage
        assertEquals(Optional.of(GachaTicketItems.Rarity.MORIMORI), GachaPullService.parseRarity("KANTAMORIMORI"));
        assertEquals(Optional.of(GachaTicketItems.Rarity.MORIMORI), GachaPullService.parseRarity("morimori"));
        assertEquals(Optional.of(GachaTicketItems.Rarity.MORIMORI), GachaPullService.parseRarity("かんたもりもり"));
        assertEquals(Optional.of(GachaTicketItems.Rarity.GOKUJO), GachaPullService.parseRarity("極上"));
        assertEquals(Optional.empty(), GachaPullService.parseRarity("NOT_A_RARITY"));

        Set<GachaTicketItems.Rarity> ladderSet = new HashSet<>(GachaPullService.RARITY_LADDER);
        assertEquals(GachaTicketItems.Rarity.values().length, GachaPullService.RARITY_LADDER.size());
        assertEquals(GachaTicketItems.Rarity.values().length, ladderSet.size());
        for (GachaTicketItems.Rarity r : GachaTicketItems.Rarity.values()) {
            int rgb = GachaCompanionBridge.rarityColorRgb(r);
            assertTrue(rgb > 0 && rgb <= 0xFFFFFF, "invalid rgb for " + r);
        }
    }

    @Test
    void gachaMenuGuiConstantsCasinoRoutingAndPluginYml() throws Exception {
        assertEquals("casino", GachaMenuGui.CASINO);
        assertEquals("open10", GachaMenuGui.OPEN10);
        assertEquals(19, GachaMenuGui.SLOT_OPEN10);
        assertEquals(22, GachaMenuGui.SLOT_CASINO);
        assertEquals("pull", GachaMenuGui.PULL);
        assertEquals("buy1", GachaMenuGui.BUY1);
        assertEquals("buy5", GachaMenuGui.BUY5);
        assertEquals("claim", GachaMenuGui.CLAIM);
        assertEquals("resume", GachaMenuGui.RESUME);
        assertEquals("odds", GachaMenuGui.ODDS);
        assertEquals("pity", GachaMenuGui.PITY);
        assertEquals("pack", GachaMenuGui.PACK);
        assertEquals("blackjack", GachaMenuGui.BJ);
        assertEquals("coinflip", GachaMenuGui.CF);
        assertEquals("slot", GachaMenuGui.SLOT);
        assertEquals("close", GachaMenuGui.CLOSE);

        String listenerSrc = Files.readString(Path.of("src/main/java/dev/fugu/gacha/GachaMenusListener.java"));
        assertTrue(listenerSrc.contains("case GachaMenuGui.CASINO -> GachaGuiItems.run(menu.plugin(), player, \"casino\");"));
        assertTrue(listenerSrc.contains("case GachaMenuGui.OPEN10 -> GachaGuiItems.run(menu.plugin(), player, \"gacha open10\");"));

        String yml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(yml.contains("open10|classic"));

        String pluginSrc = Files.readString(Path.of("src/main/java/dev/fugu/gacha/FuguGachaPlugin.java"));
        assertTrue(pluginSrc.contains("FuguGacha enabled (reel+shop+chest+craft9+D-028/031 + coinflip + blackjack="));
    }

    private static byte[] rawFrame(int magic, int version, String json) {
        byte[] utf = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + utf.length);
        buf.putInt(magic);
        buf.put((byte) version);
        buf.put(utf);
        return buf.array();
    }
}
