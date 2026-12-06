package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class HuntKomaBridgeTest {
    @Test
    void komaSettingsUsesDefaultsAndClampsUnsafeValues() {
        HuntKomaBridge.KomaSettings defaults =
                HuntKomaBridge.KomaSettings.fromConfig(new YamlConfiguration());
        assertTrue(defaults.enabled());
        assertEquals(60, defaults.autoOpenDelayTicks());
        assertEquals(20, defaults.selectSeconds());
        assertEquals(10, defaults.reselectSeconds());
        assertEquals(1.25d, defaults.mvpWeight());
        assertEquals(2, defaults.mvpBonusProofs());
        assertEquals(50, defaults.consolationCoins());
        assertEquals(1, defaults.consolationProofs());

        YamlConfiguration custom = new YamlConfiguration();
        custom.set("hunt.koma-battle.enabled", false);
        custom.set("hunt.koma-battle.auto-open-delay-ticks", -10);
        custom.set("hunt.koma-battle.select-seconds", 2);
        custom.set("hunt.koma-battle.reselect-seconds", 1);
        custom.set("hunt.koma-battle.mvp-weight", 1.5d);
        custom.set("hunt.koma-battle.mvp-bonus-proofs", -3);
        custom.set("hunt.koma-battle.consolation-coins", 80);
        custom.set("hunt.koma-battle.consolation-proofs", 2);
        HuntKomaBridge.KomaSettings parsed = HuntKomaBridge.KomaSettings.fromConfig(custom);
        assertFalse(parsed.enabled());
        assertEquals(0, parsed.autoOpenDelayTicks());
        assertEquals(5, parsed.selectSeconds());
        assertEquals(5, parsed.reselectSeconds());
        assertEquals(1.5d, parsed.mvpWeight());
        assertEquals(0, parsed.mvpBonusProofs());
        assertEquals(80, parsed.consolationCoins());
        assertEquals(2, parsed.consolationProofs());
    }

    @Test
    void softDependencyMethodsFailClosedWithoutServer() {
        assertFalse(HuntKomaBridge.isAvailable());
        assertFalse(HuntKomaBridge.isCombatAvailable());
        UUID p = UUID.fromString("00000000-0000-0000-0000-000000000011");
        assertFalse(HuntKomaBridge.grantMvpProofs(p, 2));
        HuntKomaLootPlanner.LootPlan plan =
                HuntKomaLootPlanner.plan("enc", "nikillum", "ニッキルム", 1, new Random(1));
        List<HuntKomaLootPlanner.ParticipantPlan> parts =
                HuntKomaLootPlanner.planParticipants(
                        List.of(p), Map.of(p, "Player1"), Optional.of(p), Optional.empty(), 1.25d, 2);
        assertNull(
                HuntKomaBridge.startHuntBattle(
                        "enc",
                        HuntKitKind.NIKILLUM,
                        HuntKomaBridge.KomaSettings.fromConfig(null),
                        parts,
                        plan,
                        new Random(1),
                        Logger.getLogger("test")));
    }

    @Test
    void combatAbsenceFallbacksPreventEmptyKomaSlots() {
        HuntKomaLootPlanner.PlannedEntry skill =
                new HuntKomaLootPlanner.PlannedEntry(
                        "e1",
                        HuntKomaLootPlanner.PlannedTier.MEDIUM,
                        HuntKomaLootPlanner.RewardKind.COMBAT_SKILL,
                        "高レア戦闘スキル枠",
                        null,
                        0,
                        0,
                        2,
                        true,
                        1,
                        List.of("中当たり枠"));
        HuntKomaLootPlanner.PlannedEntry proofs =
                new HuntKomaLootPlanner.PlannedEntry(
                        "e2",
                        HuntKomaLootPlanner.PlannedTier.MEDIUM,
                        HuntKomaLootPlanner.RewardKind.PROOFS_BUNDLE,
                        "狩人の証 ×5 束",
                        null,
                        0,
                        5,
                        0,
                        false,
                        0,
                        List.of("中当たり枠"));
        HuntKomaLootPlanner.PlannedEntry potion =
                new HuntKomaLootPlanner.PlannedEntry(
                        "e3",
                        HuntKomaLootPlanner.PlannedTier.SMALL,
                        HuntKomaLootPlanner.RewardKind.EXTREME_POTION,
                        "極端ポーション ×2",
                        null,
                        0,
                        0,
                        0,
                        false,
                        2,
                        List.of("小当たり枠"));

        assertEquals(skill, HuntKomaBridge.resolveEntryForAvailability(skill, true));
        assertEquals(proofs, HuntKomaBridge.resolveEntryForAvailability(proofs, true));

        HuntKomaLootPlanner.PlannedEntry fallbackSkill =
                HuntKomaBridge.resolveEntryForAvailability(skill, false);
        assertEquals(HuntKomaLootPlanner.RewardKind.GACHA_TICKET, fallbackSkill.kind());
        assertEquals("EPIC", fallbackSkill.gachaTicketRarity());
        assertEquals(1, fallbackSkill.gachaTicketCount());
        assertEquals(0, fallbackSkill.combatSkillRollTier());

        HuntKomaLootPlanner.PlannedEntry fallbackProofs =
                HuntKomaBridge.resolveEntryForAvailability(proofs, false);
        assertEquals(HuntKomaLootPlanner.RewardKind.GACHA_TICKET, fallbackProofs.kind());
        assertEquals("RARE", fallbackProofs.gachaTicketRarity());
        assertEquals(1, fallbackProofs.gachaTicketCount());
        assertEquals(0, fallbackProofs.proofs());

        assertEquals(potion, HuntKomaBridge.resolveEntryForAvailability(potion, false));
    }

    @Test
    void broadcastIncludesLegacyCompatibilityTextAndDynamicDelay() {
        assertEquals("即時オープン", HuntKomaBridge.formatAutoOpenHint(0));
        assertEquals("即時オープン", HuntKomaBridge.formatAutoOpenHint(-5));
        assertEquals("1秒後に自動オープン", HuntKomaBridge.formatAutoOpenHint(10));
        assertEquals("3秒後に自動オープン", HuntKomaBridge.formatAutoOpenHint(60));
        assertEquals("5秒後に自動オープン", HuntKomaBridge.formatAutoOpenHint(100));

        String normal = HuntKomaBridge.formatHuntKomaBroadcast("チョガス", 60, true);
        assertTrue(normal.contains("撃破！報酬"));
        assertTrue(normal.contains("3秒後に自動オープン"));
        assertTrue(normal.contains("/loot"));

        String immediate = HuntKomaBridge.formatHuntKomaBroadcast("ニッキルム", 0, false);
        assertTrue(immediate.contains("撃破！報酬"));
        assertTrue(immediate.contains("即時オープン"));
        assertTrue(immediate.contains("経済停止中"));
    }
}
