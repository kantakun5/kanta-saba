package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.playerux.PetBuildCatalog.Accessory;
import dev.fugu.playerux.PetBuildCatalog.BuildNode;
import dev.fugu.playerux.PetBuildCatalog.BuildPath;
import dev.fugu.playerux.PetBuildCatalog.EffectiveBonuses;
import dev.fugu.playerux.PetBuildCatalog.Personality;
import dev.fugu.playerux.PetEmoteWireCodec.PetEmoteAction;
import dev.fugu.playerux.PetEmoteWireCodec.PetEmoteEntry;
import dev.fugu.playerux.PetWireCodec.PetAction;
import dev.fugu.playerux.PetWireCodec.PetEntry;
import dev.fugu.playerux.PetWireCodec.PetSnapshot;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PetBuildAndArchiveTest {

    @Test
    void awakeningCostsAndLevelCapsMatchSpec() {
        long totalCoins = 0L;
        int totalShards = 0;
        int[] expectedCaps = {20, 25, 30, 35, 40, 50};
        for (int star = 0; star <= 5; star++) {
            assertEquals(expectedCaps[star], PetBuildCatalog.maxLevelForStars(star));
            assertEquals(star * 10, PetBuildCatalog.awakenStatBonusPct(star));
            assertEquals(star >= 3 ? 2 : 1, PetBuildCatalog.accessorySlotsUnlocked(star));
            if (star >= 1) {
                totalCoins += PetBuildCatalog.awakenCostCoins(star);
                totalShards += PetBuildCatalog.awakenCostShards(star);
            }
        }
        assertEquals(134_000L, totalCoins);
        assertEquals(19, totalShards);
        assertEquals(300_000L, PetBuildCatalog.coinsToMinor(3_000L, 2));
        assertFalse(PetBuildCatalog.canAwaken(19, 0));
        assertTrue(PetBuildCatalog.canAwaken(20, 0));
        assertFalse(PetBuildCatalog.canAwaken(24, 1));
        assertTrue(PetBuildCatalog.canAwaken(25, 1));
        assertFalse(PetBuildCatalog.canAwaken(50, 5));
    }

    @Test
    void awakenedXpCurveExtendsCleanlyBeyondLevel20() {
        assertEquals(PetRpgMath.xpToNextLevel(1, 20), PetBuildCatalog.xpToNextAwakenedLevel(1, 50));
        assertEquals(PetRpgMath.xpToNextLevel(19, 20), PetBuildCatalog.xpToNextAwakenedLevel(19, 50));
        assertTrue(PetBuildCatalog.xpToNextAwakenedLevel(20, 25) > 450);
        assertEquals(0, PetBuildCatalog.xpToNextAwakenedLevel(25, 25));
        PetRpgMath.BondProgress progress = PetBuildCatalog.addAwakenedBondXp(20, 0, 2_000, 25);
        assertTrue(progress.level() > 20);
        assertTrue(progress.level() <= 25);
        assertTrue(progress.leveledUp());
    }

    @Test
    void personalityDeterministicAndCoversAllSixTypes() {
        UUID fixed = UUID.fromString("12345678-1234-5678-9abc-def012345678");
        Personality first = Personality.deterministicFor(fixed);
        assertEquals(first, Personality.deterministicFor(fixed));
        EnumSet<Personality> seen = EnumSet.noneOf(Personality.class);
        for (int i = 0; i < 200; i++) {
            seen.add(Personality.deterministicFor(UUID.nameUUIDFromBytes(("pet-" + i).getBytes())));
        }
        assertEquals(Personality.values().length, seen.size());
    }

    @Test
    void buildNodesAndAccessoriesEnforceUnlocksAndComputeEffectiveBonuses() {
        // Locked Tier 4 node ignored at ★2
        EffectiveBonuses lockedT4 =
                PetBuildCatalog.computeBonuses(
                        20,
                        2,
                        Personality.BRAVE,
                        BuildPath.STRIKER,
                        List.of("STR_T1_A", "STR_T2_B", "STR_T3_A", "STR_T4_A"),
                        List.of("FANG_COLLAR", "CROWN_EMBLEM"),
                        true);
        // ★2 (+20% atk) + BRAVE (+10%) + STR_T1_A (+10%) + STR_T2_B (+12%) + FANG_COLLAR (+8%, slot 2 locked at ★2) + Happy (+10%)
        assertEquals(70, lockedT4.atkPct());
        assertEquals(22, lockedT4.executePct());
        // At ★3, slot 2 and T4 unlock!
        EffectiveBonuses unlockedT4 =
                PetBuildCatalog.computeBonuses(
                        32,
                        3,
                        Personality.BRAVE,
                        BuildPath.STRIKER,
                        List.of("STR_T1_A", "STR_T2_B", "STR_T3_A", "STR_T4_A"),
                        List.of("FANG_COLLAR", "CROWN_EMBLEM"),
                        true);
        // ★3 (+30%) + over20 (+12%) + BRAVE (+10%) + STR_T1_A (+10%) + STR_T2_B (+12%) + STR_T4_A (+18%) + FANG (+8%) + CROWN (+12%) + Happy (+10%)
        assertEquals(122, unlockedT4.atkPct());
        assertEquals(15, unlockedT4.critChancePct());
        assertEquals(8, unlockedT4.damageReductionPct());

        // Support + Fluffy Ribbon happy duration & petting cooldown reduction
        EffectiveBonuses sup =
                PetBuildCatalog.computeBonuses(
                        20,
                        3,
                        Personality.CLEVER,
                        BuildPath.SUPPORT,
                        List.of("SUP_T1_A", "SUP_T2_B", "SUP_T3_A", "SUP_T4_B"),
                        List.of("FLUFFY_RIBBON", "FAIRY_STONE"),
                        true);
        assertEquals(360, sup.happyDurationBonusSec());
        assertEquals(15, sup.pettingCooldownReductionSec());
        assertTrue(sup.bondXpMult() >= 1.54d);
        assertTrue(sup.hasSupportPulseHeal());
        assertEquals(3.0d, sup.rangeBonusBlocks());
    }

    @Test
    void archiveIsNonDestructiveAndPersistsAllGrowthFields(@TempDir Path dir) {
        Path file = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(file);
        UUID owner = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord rec =
                PetRecord.createNew(
                        petId, owner, EntityType.WOLF, "ポチ", "world", 10, 64, 20, 32.0, 40.0, Map.of("collarColor", "RED"));
        rec.setAwakeningStars(3);
        rec.setBondLevel(33);
        rec.setBondXp(140);
        rec.setBuildPath(BuildPath.GUARDIAN);
        rec.selectBuildNode(BuildNode.GRD_T1_A);
        rec.selectBuildNode(BuildNode.GRD_T2_B);
        rec.selectBuildNode(BuildNode.GRD_T3_A);
        rec.selectBuildNode(BuildNode.GRD_T4_B);
        assertTrue(rec.addOwnedAccessory(Accessory.GUARD_BROOCH));
        assertTrue(rec.addOwnedAccessory(Accessory.FLUFFY_RIBBON));
        assertTrue(rec.equipAccessory(Accessory.GUARD_BROOCH));
        assertTrue(rec.equipAccessory(Accessory.FLUFFY_RIBBON));
        assertFalse(rec.equipAccessory(Accessory.GUARD_BROOCH)); // no duplicate
        rec.setHappyUntilMs(9_999_999_999L);
        rec.setLastPettedAtMs(1_234_567L);
        rec.setArchived(true);
        Personality originalPersonality = rec.personality();

        store.putPet(rec);
        assertEquals(0, store.activeRegisteredCount(owner));
        assertEquals(1, store.archivedCount(owner));
        assertEquals(1, store.totalCount(owner));
        store.saveSync();

        PetRegistryStore reloaded = new PetRegistryStore(file);
        PetRecord loaded = reloaded.getPet(petId);
        assertNotNull(loaded);
        assertTrue(loaded.archived());
        assertEquals(3, loaded.awakeningStars());
        assertEquals(33, loaded.bondLevel());
        assertEquals(140, loaded.bondXp());
        assertEquals(originalPersonality, loaded.personality());
        assertEquals(BuildPath.GUARDIAN, loaded.buildPath());
        assertEquals(List.of("GRD_T1_A", "GRD_T2_B", "GRD_T3_A", "GRD_T4_B"), loaded.selectedNodes());
        assertEquals(Set.of("GUARD_BROOCH", "FLUFFY_RIBBON"), loaded.ownedAccessories());
        assertEquals(List.of("GUARD_BROOCH", "FLUFFY_RIBBON"), loaded.equippedAccessories());
        assertEquals(9_999_999_999L, loaded.happyUntilMs());
        assertEquals(1_234_567L, loaded.lastPettedAtMs());
        assertEquals("RED", loaded.appearance().get("collarColor"));

        // Unarchive restores count without losing anything
        loaded.setArchived(false);
        assertEquals(1, reloaded.activeRegisteredCount(owner));
        assertEquals(0, reloaded.archivedCount(owner));
    }

    @Test
    void wireCodecRoundTripsB201FieldsAndEmotePackets() {
        PetEntry entry =
                new PetEntry(
                        "pet-1",
                        "ポチ",
                        "WOLF",
                        "狼",
                        "WOLF_SPAWN_EGG",
                        PetSnapshot.STATUS_FOLLOWING,
                        "同行中",
                        PetSnapshot.BEHAVIOR_DEFENSIVE,
                        "防衛",
                        32,
                        180,
                        900,
                        45.0,
                        50.0,
                        "world",
                        1,
                        64,
                        2,
                        true,
                        true,
                        0,
                        "骨",
                        12.0,
                        2.0,
                        8,
                        5,
                        10,
                        0,
                        7.0,
                        15,
                        180,
                        140,
                        30,
                        "牙の出血",
                        4,
                        "desc",
                        "最大",
                        List.of(),
                        3,
                        35,
                        "BRAVE",
                        "勇敢",
                        "攻撃 +10%",
                        "STRIKER",
                        "猛攻",
                        List.of("STR_T1_A", "STR_T2_B", "STR_T3_A", "STR_T4_A"),
                        List.of("FANG_COLLAR", "FLUFFY_RIBBON"),
                        List.of("FANG_COLLAR"),
                        240,
                        15,
                        false);
        PetSnapshot snap =
                new PetSnapshot(
                        true, 7L, PetSnapshot.TAB_SKILL, "pet-1", 12, 4, true, 0, 0, "ok", List.of(entry), 55_000L, false, 2);
        PetSnapshot decoded = PetWireCodec.decodeSnapshotS2C(PetWireCodec.encodeSnapshotS2C(snap));
        assertEquals(55_000L, decoded.balanceCoins());
        assertEquals(2, decoded.archivedCount());
        assertFalse(decoded.showArchived());
        assertEquals(1, decoded.pets().size());
        PetEntry dp = decoded.pets().get(0);
        assertEquals(3, dp.awakeningStars());
        assertEquals(35, dp.maxBondLevel());
        assertEquals("BRAVE", dp.personality());
        assertEquals("STRIKER", dp.buildPath());
        assertEquals(List.of("STR_T1_A", "STR_T2_B", "STR_T3_A", "STR_T4_A"), dp.selectedNodes());
        assertEquals(List.of("FANG_COLLAR"), dp.equippedAccessories());
        assertEquals(240, dp.happyRemainingSec());

        // New C2S actions round-trip
        PetAction awaken = new PetAction(PetAction.TYPE_AWAKEN_PET, "pet-1", "", 7L);
        assertEquals(awaken, PetWireCodec.decodeActionC2S(PetWireCodec.encodeActionC2S(awaken)));
        PetAction buyAcc = new PetAction(PetAction.TYPE_BUY_ACCESSORY, "pet-1", "FLUFFY_RIBBON", 7L);
        assertEquals(buyAcc, PetWireCodec.decodeActionC2S(PetWireCodec.encodeActionC2S(buyAcc)));
        PetAction toggleArch = new PetAction(PetAction.TYPE_TOGGLE_ARCHIVED_VIEW, "", "ON", 7L);
        assertEquals(toggleArch, PetWireCodec.decodeActionC2S(PetWireCodec.encodeActionC2S(toggleArch)));

        // Emote C2S & S2C round-trip
        PetEmoteAction c2s = new PetEmoteAction(PetEmoteWireCodec.ACTION_ESCALATE_WASHI, "pet-1", 0.72d);
        PetEmoteAction c2sDec = PetEmoteWireCodec.decodeActionC2S(PetEmoteWireCodec.encodeActionC2S(c2s));
        assertEquals(c2s, c2sDec);

        List<PetEmoteEntry> entries =
                List.of(
                        new PetEmoteEntry(
                                "player-1",
                                "pet-1",
                                "WOLF",
                                PetEmoteWireCodec.PHASE_CLIMAX,
                                1.0d,
                                620,
                                1600,
                                true));
        List<PetEmoteEntry> s2cDec =
                PetEmoteWireCodec.decodeSnapshotS2C(PetEmoteWireCodec.encodeSnapshotS2C(entries));
        assertEquals(entries, s2cDec);
    }
}
