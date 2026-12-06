package dev.fugu.lounge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class LoungeGeometryTest {

    @Test
    void allFourFacingsMaintainRightHandedBasisAndRoundtripTransforms() {
        BlockPos origin = new BlockPos(10, 64, -20);
        for (Facing f : Facing.values()) {
            // Right-handed: right x up = normal -> (rightX, 0, rightZ) x (0, 1, 0) = (-rightZ, 0, rightX)
            assertEquals(f.modX(), -f.rightZ(), "right x up != normal X for " + f);
            assertEquals(f.modZ(), f.rightX(), "right x up != normal Z for " + f);

            // Billiard local <-> world roundtrip
            Vec3 local = new Vec3(0.73, 0.056, -0.42);
            Vec3 world = LoungeGeometry.billiardLocalToWorld(origin, f, local.x(), local.y(), local.z());
            Vec3 roundtrip = LoungeGeometry.billiardWorldToLocal(origin, f, world);
            assertEquals(local.x(), roundtrip.x(), 1e-9);
            assertEquals(local.y(), roundtrip.y(), 1e-9);
            assertEquals(local.z(), roundtrip.z(), 1e-9);

            // Dartboard local (u, v) <-> world roundtrip
            double u = 0.45;
            double v = -0.62;
            Vec3 dartWorld = LoungeGeometry.dartLocalToWorld(origin, f, u, v);
            Vec2 dartRt = LoungeGeometry.dartWorldToLocal(origin, f, dartWorld);
            assertEquals(u, dartRt.u(), 1e-9);
            assertEquals(v, dartRt.v(), 1e-9);

            // Dart face center is wallFace + 0.15m along normal
            Vec3 wallFace = LoungeGeometry.dartWallFaceCenter(origin, f);
            Vec3 boardFace = LoungeGeometry.dartBoardFaceCenter(origin, f);
            assertEquals(wallFace.x() + 0.15 * f.modX(), boardFace.x(), 1e-9);
            assertEquals(wallFace.y(), boardFace.y(), 1e-9);
            assertEquals(wallFace.z() + 0.15 * f.modZ(), boardFace.z(), 1e-9);
        }
    }

    @Test
    void billiardFootprintAndClearanceAreExactAndDisjoint() {
        BlockPos origin = new BlockPos(0, 64, 0);
        for (Facing f : Facing.values()) {
            List<BlockPos> footprint = LoungeGeometry.billiardFootprint(origin, f);
            List<BlockPos> support = LoungeGeometry.billiardSupportFloor(origin, f);
            List<BlockPos> bodyAir = LoungeGeometry.billiardBodyAir(origin, f);
            List<BlockPos> clearance = LoungeGeometry.billiardClearanceBlocks(origin, f);

            assertEquals(6, Set.copyOf(footprint).size());
            assertEquals(6, Set.copyOf(support).size());
            assertEquals(12, Set.copyOf(bodyAir).size());
            assertEquals(28, Set.copyOf(clearance).size());
            Set<BlockPos> bodySet = new HashSet<>(bodyAir);
            for (BlockPos c : clearance) {
                assertFalse(bodySet.contains(c));
            }

            List<BlockPos> dartClear = LoungeGeometry.dartCabinetClearance(origin, f);
            assertEquals(6, Set.copyOf(dartClear).size());
        }
    }

    @Test
    void loungeConfigParsesAndClampsCoinScaleAndDisallowedWorlds() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("currency", "fugu_coin");
        yaml.set("prices.billiards-coins", 15000);
        yaml.set("prices.darts-coins", 5000);
        yaml.set("placement-limits.billiards", 99);
        yaml.set("placement-limits.darts", 0);
        yaml.set("wager.stakes-coins", List.of(0, 100, 500, 1000, 5000, 999999));
        yaml.set("wager.max-wager-coins", 50000);
        yaml.set("wager.reconnect-grace-seconds", 2);
        yaml.set("disallowed-world-prefixes", List.of("fugu_raid"));

        LoungeConfig cfg = LoungeConfig.from(yaml);
        assertEquals("fugu_coin", cfg.currency());
        assertEquals(1_500_000L, cfg.billiardsPriceMinor());
        assertEquals(500_000L, cfg.dartsPriceMinor());
        assertEquals(50, cfg.billiardsLimit());
        assertEquals(1, cfg.dartsLimit());
        assertEquals(List.of(0L, 100L, 500L, 1000L, 5000L), cfg.wagerStakesCoins());
        assertEquals(5, cfg.reconnectGraceSeconds());
        assertTrue(cfg.isDisallowedWorld("fugu_raid_arena"));
        assertFalse(cfg.isDisallowedWorld("world"));
        assertEquals(800_000L, cfg.cardTablePriceMinor());
        assertEquals(2_000_000L, cfg.pokerTablePriceMinor());
        assertEquals(3, cfg.maxCardTablesPerPlayer());
        assertEquals(2, cfg.maxPokerTablesPerPlayer());
        assertEquals(800_000L, cfg.priceMinorFor(LoungeType.CARD_TABLE));
        assertEquals(2_000_000L, cfg.priceMinorFor(LoungeType.POKER_TABLE));
        assertEquals(3, cfg.maxPerPlayerFor(LoungeType.CARD_TABLE));
        assertEquals(2, cfg.maxPerPlayerFor(LoungeType.POKER_TABLE));
    }

    @Test
    void loungeTypeParsesCardAndPokerAliases() {
        assertEquals(LoungeType.CARD_TABLE, LoungeType.parse("card"));
        assertEquals(LoungeType.CARD_TABLE, LoungeType.parse("card_table"));
        assertEquals(LoungeType.CARD_TABLE, LoungeType.parse("cards"));
        assertEquals(LoungeType.CARD_TABLE, LoungeType.parse("uno"));
        assertEquals(LoungeType.CARD_TABLE, LoungeType.parse("trump"));
        assertEquals(LoungeType.POKER_TABLE, LoungeType.parse("poker"));
        assertEquals(LoungeType.POKER_TABLE, LoungeType.parse("poker_table"));
        assertEquals(LoungeType.POKER_TABLE, LoungeType.parse("holdem"));
    }

    @Test
    void cardTable2x2AndPokerTable3x2GeometryMatchAcrossAllFourFacings() {
        BlockPos origin = new BlockPos(10, 64, -20);
        for (Facing f : Facing.values()) {
            List<BlockPos> cardFoot = LoungeGeometry.cardTableFootprint(origin, f);
            List<BlockPos> cardSup = LoungeGeometry.cardTableSupportFloor(origin, f);
            List<BlockPos> cardAir = LoungeGeometry.cardTableBodyAir(origin, f);
            List<BlockPos> cardClear = LoungeGeometry.cardTableClearanceBlocks(origin, f);

            assertEquals(4, Set.copyOf(cardFoot).size());
            assertEquals(4, Set.copyOf(cardSup).size());
            assertEquals(8, Set.copyOf(cardAir).size());
            assertEquals(24, Set.copyOf(cardClear).size());
            Set<BlockPos> cardBodySet = new HashSet<>(cardAir);
            for (BlockPos c : cardClear) {
                assertFalse(cardBodySet.contains(c));
            }

            Vec3 cardLocal = new Vec3(-0.22, 0.12, 0.35);
            Vec3 cardWorld = LoungeGeometry.cardTableLocalToWorld(origin, f, cardLocal.x(), cardLocal.y(), cardLocal.z());
            Vec3 cardRt = LoungeGeometry.cardTableWorldToLocal(origin, f, cardWorld);
            assertEquals(cardLocal.x(), cardRt.x(), 1e-9);
            assertEquals(cardLocal.y(), cardRt.y(), 1e-9);
            assertEquals(cardLocal.z(), cardRt.z(), 1e-9);

            assertEquals(LoungeGeometry.billiardFootprint(origin, f), LoungeGeometry.pokerFootprint(origin, f));
            assertEquals(LoungeGeometry.billiardSupportFloor(origin, f), LoungeGeometry.pokerSupportFloor(origin, f));
            assertEquals(LoungeGeometry.billiardBodyAir(origin, f), LoungeGeometry.pokerBodyAir(origin, f));
            assertEquals(LoungeGeometry.billiardClearanceBlocks(origin, f), LoungeGeometry.pokerClearanceBlocks(origin, f));
            assertEquals(LoungeGeometry.billiardTableCenter(origin, f), LoungeGeometry.pokerTableCenter(origin, f));
        }
    }
}
