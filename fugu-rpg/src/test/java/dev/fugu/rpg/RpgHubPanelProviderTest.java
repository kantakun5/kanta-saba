package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.rpg.catchup.CatchUpActivity;
import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.catchup.CatchUpLedger;
import dev.fugu.rpg.catchup.CatchUpSettings;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RpgHubPanelProviderTest {
    @TempDir
    Path dir;

    @Test
    void rendersProgressMetricsAndSections() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree = new AttackTreeService(dir.resolve("tree.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup.yml"), Logger.getGlobal());
        CatchUpSettings settings = new CatchUpSettings(true, 25, 500L, 3, 60L, 0.25d, true);
        long now = 10_000L;
        CatchUpActivity activity = new CatchUpActivity(60L);
        CatchUpBonus catchUp = new CatchUpBonus(settings, () -> 10, xpStore, ledger, activity, () -> now);

        UUID playerId = UUID.randomUUID();
        xpStore.add(playerId, 2_000L);
        catchUp.markActive(playerId, now);
        assertEquals("OK:ATK01", attackTree.tryUnlock(playerId, "ATK01", spService));

        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(
                        xpStore, spService, attackTree, catchUp, id -> RpgHubPanelProvider.Access.ALLOWED);
        assertEquals(Set.of("progress"), provider.supportedEntryIds());

        HubPanelView view = provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "progress")).join();
        assertEquals("progress", view.entryId());
        assertEquals(4, view.metrics().size());
        assertEquals("累計XP", view.metrics().get(0).label());
        assertEquals("2,000 XP", view.metrics().get(0).value());
        assertEquals("所持SP", view.metrics().get(1).label());
        assertEquals("1 SP", view.metrics().get(1).value());
        assertEquals("習得ノード", view.metrics().get(2).label());
        assertEquals("1 / 11", view.metrics().get(2).value());
        assertEquals("キャッチアップ倍率", view.metrics().get(3).label());
        assertTrue(view.metrics().get(3).value().startsWith("x1.")); // active catch-up bonus

        assertEquals(3, view.sections().size());
        assertEquals("XP進捗", view.sections().get(0).heading());
        assertEquals("SP・攻撃ツリー状況", view.sections().get(1).heading());
        assertEquals("キャッチアップボーナス詳細", view.sections().get(2).heading());
        assertTrue(view.sections().get(1).rows().stream().anyMatch(r -> r.label().contains("ATK01") && r.value().equals("習得済み")));
        assertTrue(view.sections().get(1).rows().stream().anyMatch(r -> r.label().contains("ATK02") && r.value().startsWith("解放可能")));
        assertTrue(view.actions().isEmpty());
    }

    @Test
    void deniesWhenPermissionMissing() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree = new AttackTreeService(dir.resolve("tree.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup.yml"), Logger.getGlobal());
        CatchUpBonus catchUp =
                new CatchUpBonus(CatchUpSettings.defaults(), () -> 1, xpStore, ledger, new CatchUpActivity(60L), () -> 1L);

        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(
                        xpStore, spService, attackTree, catchUp, id -> RpgHubPanelProvider.Access.DENIED);
        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "NoPerm", "progress")).join();
        assertEquals("権限なし", view.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, view.statusTone());
        assertFalse(view.sections().isEmpty());
    }
}
