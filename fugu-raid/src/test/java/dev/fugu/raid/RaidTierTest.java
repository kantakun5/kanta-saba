package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Unit tests for the 4-tier difficulty model and session storage. */
final class RaidTierTest {
    @Test
    void tierDefinitionsMatchLockedSpecification() {
        assertEquals(4, RaidTier.values().length);

        assertEquals("Tier 1 偵察", RaidTier.TIER_1.displayName());
        assertEquals(2, RaidTier.TIER_1.floors());
        assertEquals(900, RaidTier.TIER_1.durationSeconds());
        assertEquals(1_000L, RaidTier.TIER_1.entryCostCoins());
        assertEquals(600, RaidTier.TIER_1.cooldownSeconds());
        assertFalse(RaidTier.TIER_1.hasMutator());
        assertEquals("施設監督機「アイアン・ウォーデン」", RaidTier.TIER_1.bossName());
        assertEquals(10_000L, RaidTier.TIER_1.expectedTreasureMin());
        assertEquals(15_000L, RaidTier.TIER_1.expectedTreasureMax());
        assertEquals(2_000.0, RaidTier.TIER_1.soloBossHp(), 1e-9);

        assertEquals("Tier 2 潜入", RaidTier.TIER_2.displayName());
        assertEquals(3, RaidTier.TIER_2.floors());
        assertEquals(1_200, RaidTier.TIER_2.durationSeconds());
        assertEquals(5_000L, RaidTier.TIER_2.entryCostCoins());
        assertEquals(900, RaidTier.TIER_2.cooldownSeconds());
        assertFalse(RaidTier.TIER_2.hasMutator());
        assertEquals("古書庫の司書長「アーク・リッチ」", RaidTier.TIER_2.bossName());
        assertEquals(25_000L, RaidTier.TIER_2.expectedTreasureMin());
        assertEquals(40_000L, RaidTier.TIER_2.expectedTreasureMax());
        assertEquals(4_500.0, RaidTier.TIER_2.soloBossHp(), 1e-9);

        assertEquals("Tier 3 深層", RaidTier.TIER_3.displayName());
        assertEquals(3, RaidTier.TIER_3.floors());
        assertEquals(1_500, RaidTier.TIER_3.durationSeconds());
        assertEquals(15_000L, RaidTier.TIER_3.entryCostCoins());
        assertEquals(1_800, RaidTier.TIER_3.cooldownSeconds());
        assertTrue(RaidTier.TIER_3.hasMutator());
        assertEquals("炉心王「フォージ・タイタン」", RaidTier.TIER_3.bossName());
        assertEquals(50_000L, RaidTier.TIER_3.expectedTreasureMin());
        assertEquals(80_000L, RaidTier.TIER_3.expectedTreasureMax());
        assertEquals(8_000.0, RaidTier.TIER_3.soloBossHp(), 1e-9);

        assertEquals("Tier 4 深淵", RaidTier.TIER_4.displayName());
        assertEquals(4, RaidTier.TIER_4.floors());
        assertEquals(1_800, RaidTier.TIER_4.durationSeconds());
        assertEquals(35_000L, RaidTier.TIER_4.entryCostCoins());
        assertEquals(2_700, RaidTier.TIER_4.cooldownSeconds());
        assertTrue(RaidTier.TIER_4.hasMutator());
        assertEquals("深淵の監視者「ヴォイド・ソヴリン」", RaidTier.TIER_4.bossName());
        assertEquals(110_000L, RaidTier.TIER_4.expectedTreasureMin());
        assertEquals(180_000L, RaidTier.TIER_4.expectedTreasureMax());
        assertEquals(13_000.0, RaidTier.TIER_4.soloBossHp(), 1e-9);
    }

    @Test
    void cliArgumentParsingSupportsAliasesAndRejectsUnknown() {
        for (String raw : new String[] {"tier1", "TIER_1", "t1", "1", "  Tier-1  "}) {
            assertEquals(RaidTier.TIER_1, RaidTier.fromArg(raw), raw);
        }
        for (String raw : new String[] {"tier2", "TIER_2", "t2", "2"}) {
            assertEquals(RaidTier.TIER_2, RaidTier.fromArg(raw), raw);
        }
        for (String raw : new String[] {"tier3", "TIER_3", "t3", "3"}) {
            assertEquals(RaidTier.TIER_3, RaidTier.fromArg(raw), raw);
        }
        assertNull(RaidTier.fromArg(null));
        assertNull(RaidTier.fromArg(""));
        for (String raw : new String[] {"tier4", "TIER_4", "t4", "4", "  Tier-4  "}) {
            assertEquals(RaidTier.TIER_4, RaidTier.fromArg(raw), raw);
        }
        assertNull(RaidTier.fromArg("tier5"));
        assertNull(RaidTier.fromArg("abc"));
    }

    @Test
    void runSessionStoresAndResetsRaidTier() {
        RaidRunSession session = new RaidRunSession();
        assertNull(session.tier());
        assertTrue(session.beginStarting("R-tier", 42L, 1L, RaidTier.TIER_3));
        assertEquals(RaidTier.TIER_3, session.tier());
        assertTrue(session.activate(0L, RaidTier.TIER_3.durationSeconds()));
        assertEquals(1_500, session.durationSeconds());
        session.finishToIdle();
        assertNull(session.tier());
    }
}
