package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.contracts.error.FuguErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDeathEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CombatParticipationTest {
    @Test
    void onDeathIgnoresCancelledEvents() throws Exception {
        var method =
                CombatParticipationService.class.getMethod("onDeath", EntityDeathEvent.class);
        var annotation = method.getAnnotation(org.bukkit.event.EventHandler.class);
        assertEquals(EventPriority.MONITOR, annotation.priority());
        assertTrue(annotation.ignoreCancelled());
    }

    @Test
    void virtualStorageFullFallsBackAndPreservesPityWhenDeliveryFails() {
        SkillItem item = new SkillItem(HunterSkills.RAPID, 2, Rarity.RARE, 1, Map.of());

        CombatPlayer normal = new CombatPlayer(UUID.randomUUID());
        normal.pity(15);
        assertEquals(
                CombatParticipationService.DropPlacement.VIRTUAL_STORAGE,
                CombatParticipationService.grantDroppedSkill(normal, item, 0, ignored -> false));
        assertEquals(0, normal.pity());
        assertEquals(1, normal.storage().size());

        CombatPlayer fullWithFallback = new CombatPlayer(UUID.randomUUID());
        fullWithFallback.addSkill(item);
        fullWithFallback.pity(19);
        assertEquals(
                CombatParticipationService.DropPlacement.FALLBACK_MAIL_OR_INVENTORY,
                CombatParticipationService.grantDroppedSkill(fullWithFallback, item, 1, ignored -> true));
        assertEquals(0, fullWithFallback.pity());
        assertEquals(1, fullWithFallback.storage().size());

        CombatPlayer fullAndFallbackFailed = new CombatPlayer(UUID.randomUUID());
        fullAndFallbackFailed.addSkill(item);
        fullAndFallbackFailed.pity(19);
        assertEquals(
                CombatParticipationService.DropPlacement.FAILED,
                CombatParticipationService.grantDroppedSkill(fullAndFallbackFailed, item, 1, ignored -> false));
        assertEquals(20, fullAndFallbackFailed.pity());
        assertEquals(1, fullAndFallbackFailed.storage().size());
    }

    @Test
    void combatRewardsCoreInactiveMessageAndSummaryPartsMatch() {
        String inactive = CombatRewards.coreInactiveMessage(35);
        assertFalse(inactive.contains("保留"));
        assertTrue(inactive.contains("停止中"));
        assertTrue(inactive.contains("35"));
        assertEquals("§cコイン付与失敗: INTERNAL", CombatRewards.failureMessage(FuguErrorCode.INTERNAL, null));
        assertEquals("§cコイン付与失敗: 内部エラー", CombatRewards.failureMessage(null, new RuntimeException("x")));

        var def = CombatSkills.byId(HunterSkills.RAPID).orElseThrow();
        List<String> withoutCoins =
                CombatParticipationService.buildRewardParts(
                        35,
                        false,
                        80L,
                        0,
                        0,
                        0,
                        CombatParticipationService.DropPlacement.VIRTUAL_STORAGE,
                        Rarity.RARE,
                        def);
        assertFalse(withoutCoins.stream().anyMatch(part -> part.contains("コイン")));
        assertTrue(withoutCoins.stream().anyMatch(part -> part.contains("戦闘XP +80")));

        List<String> withCoins =
                CombatParticipationService.buildRewardParts(
                        35, true, 80L, 0, 0, 0, null, null, null);
        assertTrue(withCoins.contains("コイン 35"));
    }

    @Test
    void offMainCallbacksNeverRunBukkitDirectlyWhenPluginDisabled() {
        boolean[] combatFlags = {false, false, false};
        assertFalse(
                CombatRewards.dispatchOnMain(
                        false,
                        false,
                        () -> combatFlags[0] = true,
                        () -> combatFlags[1] = true,
                        () -> combatFlags[2] = true));
        assertFalse(combatFlags[0]);
        assertFalse(combatFlags[1]);
        assertTrue(combatFlags[2]);

        boolean[] mailboxFlags = {false, false, false};
        assertFalse(
                MailboxRewards.dispatchOnMain(
                        false,
                        false,
                        () -> mailboxFlags[0] = true,
                        () -> mailboxFlags[1] = true,
                        () -> mailboxFlags[2] = true));
        assertFalse(mailboxFlags[0]);
        assertFalse(mailboxFlags[1]);
        assertTrue(mailboxFlags[2]);
    }

    @Test
    void mailboxBlocksDropForSpectatorOrDeadAndPropagatesPersistFailure(@TempDir Path dir) throws Exception {
        assertTrue(MailboxRewards.canDropAtFeet(true, false, false));
        assertFalse(MailboxRewards.canDropAtFeet(false, false, false));
        assertFalse(MailboxRewards.canDropAtFeet(true, true, false));
        assertFalse(MailboxRewards.canDropAtFeet(true, false, true));

        UUID playerId = UUID.randomUUID();
        Path okDir = dir.resolve("ok");
        MailboxRewards okMailbox = new MailboxRewards(okDir.toFile(), Logger.getAnonymousLogger(), null);
        assertTrue(okMailbox.persistPendingEncoded(playerId, "dGVzdA=="));
        assertTrue(Files.isRegularFile(okDir.resolve("pending-rewards.yml")));

        // Force savePendingYaml failure by making pending-rewards.yml a directory
        Path badDir = dir.resolve("bad");
        Files.createDirectories(badDir.resolve("pending-rewards.yml"));
        MailboxRewards failingMailbox = new MailboxRewards(badDir.toFile(), Logger.getAnonymousLogger(), null);
        assertFalse(failingMailbox.persistPendingEncoded(playerId, "dGVzdA=="));

        CombatPlayer data = new CombatPlayer(playerId);
        SkillItem item = new SkillItem(HunterSkills.RAPID, 2, Rarity.RARE, 1, Map.of());
        data.addSkill(item);
        data.pity(19);
        assertEquals(
                CombatParticipationService.DropPlacement.FAILED,
                CombatParticipationService.grantDroppedSkill(
                        data, item, 1, ignored -> failingMailbox.persistPendingEncoded(playerId, "dGVzdA==")));
        assertEquals(20, data.pity());
    }
}
