package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.RuneTreeRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-305 Lane 2: combat store preservation, RPG migration gates, and degraded-side-effect blocks. */
final class CombatB305StoreAndMigrationPreservationTest {
    private static final String PROTECTION_MESSAGE = "戦闘データの読み込み異常により保護中のため操作できません";

    private static PlayerCombatStore newStore(Path dir) {
        return new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
    }

    private static PlayerCombatStore degradedStore(Path dir) throws Exception {
        Files.writeString(dir.resolve("players.yml"), "players: [not-a-map]\n", StandardCharsets.UTF_8);
        PlayerCombatStore store = newStore(dir);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());
        return store;
    }

    private static List<Path> corruptCopies(Path dir) throws Exception {
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(p -> p.getFileName().toString().startsWith("players.yml.corrupt-"))
                    .sorted()
                    .toList();
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }

    private static Player stubPlayer(UUID id, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUniqueId" -> {
                                    return id;
                                }
                                case "sendMessage" -> {
                                    if (args != null && args.length > 0 && args[0] != null) {
                                        messages.add(String.valueOf(args[0]));
                                    }
                                    return null;
                                }
                                case "isOnline" -> {
                                    return false;
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                case "hashCode" -> {
                                    return id.hashCode();
                                }
                                case "toString" -> {
                                    return "StubPlayer[" + id + "]";
                                }
                                default -> {
                                    return defaultValue(method.getReturnType());
                                }
                            }
                        });
    }

    /** Recording sink for {@link LifeRuneXpProvider}; everything resolves offline. */
    private static final class RecordingSink implements LifeRuneXpProvider.Sink {
        final AtomicInteger onlineCalls = new AtomicInteger();
        final AtomicInteger offlineCalls = new AtomicInteger();
        final AtomicLong onlineTotal = new AtomicLong();
        final AtomicLong offlineTotal = new AtomicLong();

        @Override
        public boolean isOnline(UUID playerId) {
            return false;
        }

        @Override
        public void grantOnline(UUID playerId, long amount) {
            onlineCalls.incrementAndGet();
            onlineTotal.addAndGet(amount);
        }

        @Override
        public void grantOffline(UUID playerId, long amount) {
            offlineCalls.incrementAndGet();
            offlineTotal.addAndGet(amount);
        }

        int totalCalls() {
            return onlineCalls.get() + offlineCalls.get();
        }
    }

    @Test
    void corruptRegularFileIsPreservedVerbatimAndOriginalUntouched(@TempDir Path dir) throws Exception {
        byte[] original = "players: [not-a-map]\n".getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("players.yml"), original);

        PlayerCombatStore store = newStore(dir);
        store.load();

        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());
        assertFalse(store.ensureHealthy());
        assertEquals(
                new String(original, StandardCharsets.UTF_8),
                Files.readString(dir.resolve("players.yml"), StandardCharsets.UTF_8),
                "original corrupt file must never be moved or overwritten");
        List<Path> copies = corruptCopies(dir);
        assertEquals(1, copies.size());
        assertTrue(copies.get(0).getFileName().toString().startsWith("players.yml.corrupt-"));
        assertEquals(new String(original, StandardCharsets.UTF_8),
                Files.readString(copies.get(0), StandardCharsets.UTF_8));

        assertFalse(store.trySaveAll());
        assertEquals(
                new String(original, StandardCharsets.UTF_8),
                Files.readString(dir.resolve("players.yml"), StandardCharsets.UTF_8));
        assertEquals(1, corruptCopies(dir).size(), "suppressed save must not add more copies");
    }

    @Test
    void repeatedDegradedLoadsCreateDistinctPreservationCopies(@TempDir Path dir) throws Exception {
        String original = "players: [not-a-map]\n";
        Files.writeString(dir.resolve("players.yml"), original, StandardCharsets.UTF_8);
        PlayerCombatStore store = newStore(dir);

        store.load();
        store.load();

        List<Path> copies = corruptCopies(dir);
        assertEquals(2, copies.size(), "each degraded load preserves its own non-overwriting copy");
        for (Path copy : copies) {
            assertEquals(original, Files.readString(copy, StandardCharsets.UTF_8));
        }
        assertEquals(original, Files.readString(dir.resolve("players.yml"), StandardCharsets.UTF_8));
    }

    @Test
    void directoryPlayersYmlDegradesWithoutPreservationCopy(@TempDir Path dir) throws Exception {
        Files.createDirectory(dir.resolve("players.yml"));
        PlayerCombatStore store = newStore(dir);
        assertFalse(store.isLoadedSuccessfully(), "pure getter before any load");
        assertEquals(0L, store.loadGeneration());

        assertFalse(store.ensureHealthy());
        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());
        assertTrue(corruptCopies(dir).isEmpty(), "non-regular files get no preservation copy");
        assertFalse(store.trySaveAll());
        assertTrue(Files.isDirectory(dir.resolve("players.yml")));
        assertNull(store.get(UUID.randomUUID()));
    }

    @Test
    void trySaveAllPersistsWithReadbackAndEmptyStoreWritesCanonicalEmpty(@TempDir Path dir)
            throws Exception {
        PlayerCombatStore store = newStore(dir);
        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());
        assertTrue(store.ensureHealthy(), "absent file lazily loads as canonical empty");

        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.combatXp(4_321L);
        store.save(data);
        assertTrue(store.trySaveAll());

        String saved = Files.readString(dir.resolve("players.yml"), StandardCharsets.UTF_8);
        assertTrue(saved.contains(id.toString()));
        assertTrue(saved.contains("4321"));

        PlayerCombatStore reloaded = newStore(dir);
        reloaded.load();
        assertTrue(reloaded.isLoadedSuccessfully());
        assertNotNull(reloaded.get(id));
        assertEquals(4_321L, reloaded.get(id).combatXp());

        Path emptyDir = Files.createDirectories(dir.resolve("empty"));
        PlayerCombatStore emptyStore = newStore(emptyDir);
        assertTrue(emptyStore.ensureHealthy());
        assertTrue(emptyStore.trySaveAll());
        assertEquals(
                "players: {}\n", Files.readString(emptyDir.resolve("players.yml"), StandardCharsets.UTF_8),
                "empty store must never write a 0-byte file");
    }

    @Test
    void trySaveAllReturnsFalseWhenParentIsBlockedByFile(@TempDir Path dir) throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "blocker", StandardCharsets.UTF_8);
        PlayerCombatStore store = new PlayerCombatStore(blocker.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.ensureHealthy(), "path under a file counts as truly uncreated");

        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.combatXp(10L);
        store.save(data);

        assertFalse(store.trySaveAll());
        assertFalse(Files.exists(blocker.resolve("players.yml")));
    }

    @Test
    void bridgeReadinessWithoutPluginReflectsAvailableLookups() {
        UUID id = UUID.randomUUID();

        RpgTreeBridge disconnected = new RpgTreeBridge();
        assertFalse(disconnected.isAvailable());
        assertFalse(disconnected.isLifetimeXpReady());
        assertFalse(disconnected.isAttackTreeReady());
        assertEquals(0L, disconnected.liveLifetimeXp(id));
        assertTrue(disconnected.legacyAttackUnlocks(id).isEmpty());

        RpgTreeBridge both = new RpgTreeBridge(uuid -> 12_345L, uuid -> Set.of("ATK01"));
        assertTrue(both.isLifetimeXpReady());
        assertTrue(both.isAttackTreeReady());
        assertEquals(12_345L, both.liveLifetimeXp(id));
        assertEquals(Set.of("ATK01"), both.legacyAttackUnlocks(id));

        RpgTreeBridge xpOnly = new RpgTreeBridge(uuid -> 999L, null);
        assertTrue(xpOnly.isLifetimeXpReady());
        assertFalse(xpOnly.isAttackTreeReady(), "attack tree source unavailable means not ready");
        assertEquals(999L, xpOnly.liveLifetimeXp(id));
        assertTrue(xpOnly.legacyAttackUnlocks(id).isEmpty());

        RpgTreeBridge unlockOnly = new RpgTreeBridge(null, uuid -> Set.of("ATK02"));
        assertFalse(unlockOnly.isLifetimeXpReady());
        assertTrue(unlockOnly.isAttackTreeReady());
        assertEquals(0L, unlockOnly.liveLifetimeXp(id));
        assertEquals(Set.of("ATK02"), unlockOnly.legacyAttackUnlocks(id));
    }

    @Test
    void syncAndMigrateDoesNotStampMigratedWhenAttackTreeNotReadyThenMigratesAfterRecovery(
            @TempDir Path dir) {
        PlayerCombatStore store = newStore(dir);
        UUID id = UUID.randomUUID();

        CombatTreeService attackDegraded = new CombatTreeService(store, null,
                new RpgTreeBridge(uuid -> 100_000L, null));
        attackDegraded.syncAndMigrate(id);
        CombatPlayer data = store.get(id);
        assertNotNull(data);
        assertFalse(data.rpgMigrated(), "must never stamp migrated from an unready attack tree");
        assertTrue(data.passives().isEmpty());
        assertEquals(100_000L, data.migratedLifetimeXp(), "ready lifetime merge still applies");
        assertEquals(100_000L, data.lifeXp());

        CombatTreeService recovered = new CombatTreeService(store, null,
                new RpgTreeBridge(uuid -> 100_000L, uuid -> Set.of("ATK01", "ATK02")));
        recovered.syncAndMigrate(id);
        assertTrue(data.rpgMigrated());
        assertTrue(data.passives().containsAll(Set.of("ATK01", "ATK02")));
        assertEquals(100_000L, data.migratedLifetimeXp());
    }

    @Test
    void lifetimeXpNotReadyNeverOverwritesSeededLifetimeXp(@TempDir Path dir) {
        PlayerCombatStore store = newStore(dir);
        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.migratedLifetimeXp(50_000L);
        data.lifeXp(50_000L);
        store.save(data);

        CombatTreeService notReady = new CombatTreeService(store, null, new RpgTreeBridge());
        notReady.syncAndMigrate(id);
        assertFalse(data.rpgMigrated());
        assertEquals(50_000L, data.migratedLifetimeXp());
        assertEquals(50_000L, data.lifeXp());

        assertTrue(notReady.totalSp(id) > 0);
        assertTrue(notReady.lifePoolTotalSp(id) > 0);
        assertEquals(50_000L, data.migratedLifetimeXp(), "0 XP must never overwrite stored lifetime");
        assertEquals(50_000L, data.lifeXp());
    }

    @Test
    void degradedStoreBlocksTreeAndClassOperationsWithoutSideEffects(@TempDir Path dir)
            throws Exception {
        PlayerCombatStore store = degradedStore(dir);
        assertFalse(store.ensureHealthy());
        UUID id = UUID.randomUUID();
        CombatTreeService tree = new CombatTreeService(store, null,
                new RpgTreeBridge(uuid -> 1_000L, uuid -> Set.of("ATK01")));

        assertEquals(PROTECTION_MESSAGE, tree.unlockRune(id, "g_c_atk1").message());
        assertFalse(tree.unlockRune(id, "g_c_atk1").ok());
        assertEquals(PROTECTION_MESSAGE, tree.toggleRuneEquip(id, "g_c_atk1", false).message());
        assertEquals(
                PROTECTION_MESSAGE,
                tree.respecRunePool(id, RuneTreeRegistry.Pool.COMBAT, null, false).message());
        assertEquals(PROTECTION_MESSAGE, tree.respec(id, false).message());
        assertEquals(PROTECTION_MESSAGE, tree.unlock(id, "ATK01").message());
        assertEquals(0, tree.grantCombatXp(id, 500L));
        assertEquals(0, tree.grantLifeXp(id, 500L));
        assertEquals(0, tree.grantJobXp(id, CombatJob.HUNTER, 500L));
        assertNull(store.get(id), "no transient row may be inserted while degraded");

        List<String> messages = new ArrayList<>();
        Player player = stubPlayer(id, messages);
        ClassService classService = new ClassService(store, null, null);
        assertFalse(classService.select(player, CombatJob.HUNTER));
        assertFalse(classService.unlock(player, "ATK01"));
        assertTrue(messages.stream().anyMatch(m -> m.contains("保護中")));
        assertFalse(
                messages.stream().anyMatch(m -> m.contains("戦闘ジョブ:")),
                "no fake job-change success notice while degraded");
        assertNull(store.get(id));
    }

    @Test
    void lifeRuneXpProviderDoesNotConsumeDedupEntryWhileStoreDegraded(@TempDir Path dir)
            throws Exception {
        PlayerCombatStore store = degradedStore(dir);
        CombatTreeService tree = new CombatTreeService(store, null, null);
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(tree, sink);
        UUID id = UUID.randomUUID();

        provider.grantLifeRuneXp(id, 30L, "life_quest", "b305-op-1");
        assertEquals(0, sink.totalCalls());

        Files.writeString(dir.resolve("players.yml"), "players: {}\n", StandardCharsets.UTF_8);
        store.load();
        assertTrue(store.ensureHealthy());

        provider.grantLifeRuneXp(id, 30L, "life_quest", "b305-op-1");
        assertEquals(1, sink.totalCalls(), "same operationId must survive the degraded window");
        assertEquals(30L, sink.offlineTotal.get());
        provider.grantLifeRuneXp(id, 30L, "life_quest", "b305-op-1");
        assertEquals(1, sink.totalCalls(), "dedup still applies after a successful grant");
    }

    @Test
    void raidTomeWhileDegradedFallsBackOrFailsClosedNeverVirtual(@TempDir Path dir) throws Exception {
        PlayerCombatStore store = degradedStore(dir);
        CombatConfig config = new CombatConfig(new YamlConfiguration());
        CombatTreeService tree = new CombatTreeService(store, null, null);
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, tree, null, null);
        UUID id = UUID.randomUUID();
        Player player = stubPlayer(id, new ArrayList<>());

        RaidCombatRewardService.SkillRollResult fallback =
                service.openSealedSkillTome(player, 3, true, "b305-k1", new Random(1L), ignored -> true);
        assertTrue(fallback.ok());
        assertEquals("FALLBACK_MAIL_OR_INVENTORY", fallback.placement());
        assertNotEquals("VIRTUAL_STORAGE", fallback.placement());
        assertNull(store.get(id));

        RaidCombatRewardService.SkillRollResult failed =
                service.openSealedSkillTome(player, 2, false, "b305-k2", new Random(2L), ignored -> false);
        assertFalse(failed.ok(), "caller must retain the sealed tome");
        assertEquals("FAILED", failed.placement());

        assertFalse(service.grantRaidExtractionBonus(id, 350L, 4));
        assertNull(store.get(id));
    }

    @Test
    void raidVirtualStorageRollsBackWhenPersistFails(@TempDir Path dir) throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "blocker", StandardCharsets.UTF_8);
        PlayerCombatStore store = new PlayerCombatStore(blocker.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.ensureHealthy());
        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.job(CombatJob.MAGE);

        CombatConfig config = new CombatConfig(new YamlConfiguration());
        CombatTreeService tree = new CombatTreeService(store, null, null);
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, tree, null, null);
        Player player = stubPlayer(id, new ArrayList<>());

        RaidCombatRewardService.SkillRollResult fallback =
                service.openSealedSkillTome(player, 3, true, "b305-k3", new Random(3L), ignored -> true);
        assertTrue(fallback.ok());
        assertEquals("FALLBACK_MAIL_OR_INVENTORY", fallback.placement());
        assertTrue(data.storage().isEmpty(), "unsaved virtual addition must be rolled back");

        RaidCombatRewardService.SkillRollResult failed =
                service.openSealedSkillTome(player, 2, false, "b305-k4", new Random(4L), ignored -> false);
        assertFalse(failed.ok());
        assertEquals("FAILED", failed.placement());
        assertTrue(data.storage().isEmpty());

        assertFalse(service.grantRaidExtractionBonus(id, 350L, 4));
        assertEquals(0L, data.combatXp());
        assertEquals(0L, data.jobXp(CombatJob.MAGE));
        assertEquals(0, data.proofs());
    }

    @Test
    void healthyRaidVirtualStorageStillPersistsViaTrySaveAll(@TempDir Path dir) throws Exception {
        PlayerCombatStore store = newStore(dir);
        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.job(CombatJob.MAGE);
        store.save(data);

        CombatConfig config = new CombatConfig(new YamlConfiguration());
        CombatTreeService tree = new CombatTreeService(store, null, null);
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, tree, null, null);
        Player player = stubPlayer(id, new ArrayList<>());

        RaidCombatRewardService.SkillRollResult result =
                service.openSealedSkillTome(player, 3, true, "b305-k5", new Random(5L), ignored -> false);
        assertTrue(result.ok());
        assertEquals("VIRTUAL_STORAGE", result.placement());

        PlayerCombatStore reloaded = newStore(dir);
        reloaded.load();
        assertNotNull(reloaded.get(id));
        assertEquals(1, reloaded.get(id).storage().size());
        assertEquals(result.skillId(), reloaded.get(id).storage().get(0).item().skillId());
    }

    @Test
    void raidExtractionBonusRollsBackAllFieldsAndSendsNoNoticeWhenPersistFails(@TempDir Path dir)
            throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "blocker", StandardCharsets.UTF_8);
        PlayerCombatStore store = new PlayerCombatStore(blocker.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.ensureHealthy());
        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.job(CombatJob.WARRIOR);
        data.combatXp(100L);
        data.jobXp(CombatJob.WARRIOR, 100L);
        data.proofs(10);
        data.passivePoints(7);
        data.migratedLifetimeXp(5_000L);
        store.save(data);

        CombatConfig config = new CombatConfig(new YamlConfiguration());
        CombatTreeService tree =
                new CombatTreeService(store, null, new RpgTreeBridge(uuid -> 9_000L, null));
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, tree, null, null);
        List<String> messages = new ArrayList<>();
        Player online = onlineStubPlayer(id, messages);

        boolean granted;
        try (FakeServerScope scope = installFakeServer(Map.of(id, online))) {
            granted = service.grantRaidExtractionBonus(id, 350L, 4);
        }
        assertFalse(granted);
        assertEquals(100L, data.combatXp());
        assertEquals(100L, data.jobXp(CombatJob.WARRIOR));
        assertEquals(10, data.proofs());
        assertEquals(7, data.passivePoints());
        assertEquals(
                5_000L,
                data.migratedLifetimeXp(),
                "lifetime merged during the failed grant must be rolled back");
        assertTrue(messages.isEmpty(), "no XP notice may precede a failed persist: " + messages);
    }

    @Test
    void raidExtractionBonusNotifiesOnlinePlayerOnlyAfterPersistSucceeds(@TempDir Path dir) {
        PlayerCombatStore store = newStore(dir);
        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.job(CombatJob.WARRIOR);

        CombatConfig config = new CombatConfig(new YamlConfiguration());
        CombatTreeService tree = new CombatTreeService(store, null, null);
        RaidCombatRewardServiceImpl service =
                new RaidCombatRewardServiceImpl(config, store, tree, null, null);
        List<String> messages = new ArrayList<>();
        Player online = onlineStubPlayer(id, messages);

        boolean granted;
        try (FakeServerScope scope = installFakeServer(Map.of(id, online))) {
            granted = service.grantRaidExtractionBonus(id, 350L, 4);
        }
        assertTrue(granted);
        assertEquals(350L, data.combatXp());
        assertEquals(350L, data.jobXp(CombatJob.WARRIOR));
        assertEquals(4, data.proofs());
        assertTrue(
                messages.stream().anyMatch(m -> m.contains("[戦闘XP] +350 (レイド脱出)")),
                messages.toString());
        assertTrue(messages.stream().anyMatch(m -> m.contains("ジョブSP +1")), messages.toString());

        PlayerCombatStore reloaded = newStore(dir);
        reloaded.load();
        assertNotNull(reloaded.get(id));
        assertEquals(350L, reloaded.get(id).combatXp());
        assertEquals(4, reloaded.get(id).proofs());
    }

    @Test
    void degradedParticipationPaySkipsVirtualStorageRetainsRewardAndPreservesPity(@TempDir Path dir)
            throws Exception {
        PlayerCombatStore store = newStore(dir);
        UUID id = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(id);
        data.job(CombatJob.HUNTER);
        data.combatXp(1_000L);
        data.proofs(5);
        data.pity(7);
        store.save(data);
        assertTrue(store.trySaveAll());

        Files.writeString(dir.resolve("players.yml"), "players: [broken\n", StandardCharsets.UTF_8);
        store.load();
        assertFalse(store.ensureHealthy());
        assertNotNull(store.get(id), "failed load leaves the previously loaded row in place");

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("crazy.drop-chance", 0.0);
        CombatParticipationService participation =
                new CombatParticipationService(null, new CombatConfig(yaml), store, null);
        participation.setTreeService(new CombatTreeService(store, null, null));
        // mailbox/itemFactory intentionally unset: the durable fallback fails closed.

        List<String> messages = new ArrayList<>();
        Player online = onlineStubPlayer(id, messages);
        try (FakeServerScope scope = installFakeServer(Map.of(id, online))) {
            participation.onHuntBossDefeated(UUID.randomUUID(), null, List.of(id));
        }

        assertEquals(1_000L, data.combatXp(), "unsaved XP must never be granted while degraded");
        assertEquals(5, data.proofs(), "unsaved proofs must never be granted while degraded");
        assertEquals(7, data.pity(), "pity ceiling progress must stay unchanged on fallback failure");
        assertTrue(data.storage().isEmpty(), "virtual storage must be skipped while degraded");
        assertTrue(
                messages.stream()
                        .anyMatch(
                                m ->
                                        m.contains(
                                                "戦闘データ保護モード中かつ郵便退避に失敗したためスキル報酬を保留しました")),
                messages.toString());
        assertFalse(messages.stream().anyMatch(m -> m.contains("戦闘XP +600")), messages.toString());
        assertFalse(messages.stream().anyMatch(m -> m.contains("狩人の証 +3")), messages.toString());
        assertFalse(messages.stream().anyMatch(m -> m.contains("仮想倉庫満杯")), messages.toString());

        var def = CombatSkills.byId(HunterSkills.RAPID).orElseThrow();
        List<String> degradedFailed =
                CombatParticipationService.buildRewardParts(
                        0,
                        false,
                        0L,
                        0,
                        0,
                        0,
                        CombatParticipationService.DropPlacement.FAILED,
                        Rarity.RARE,
                        def,
                        false);
        assertEquals(
                List.of("戦闘データ保護モード中かつ郵便退避に失敗したためスキル報酬を保留しました"),
                degradedFailed);
        List<String> degradedFallback =
                CombatParticipationService.buildRewardParts(
                        0,
                        false,
                        0L,
                        0,
                        0,
                        0,
                        CombatParticipationService.DropPlacement.FALLBACK_MAIL_OR_INVENTORY,
                        Rarity.RARE,
                        def,
                        false);
        assertTrue(degradedFallback.stream().anyMatch(p -> p.contains("スキル(所持品/郵便)")));
        assertFalse(degradedFallback.stream().anyMatch(p -> p.contains("戦闘XP")));
        assertFalse(degradedFallback.stream().anyMatch(p -> p.contains("狩人の証")));
        List<String> healthyFailed =
                CombatParticipationService.buildRewardParts(
                        0,
                        false,
                        0L,
                        0,
                        0,
                        0,
                        CombatParticipationService.DropPlacement.FAILED,
                        Rarity.RARE,
                        def,
                        true);
        assertTrue(healthyFailed.stream().anyMatch(p -> p.contains("仮想倉庫満杯")));
    }

    @Test
    void zeroBytePlayersYmlIsPreservedVerbatimAsCorruptCopy(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("players.yml");
        Files.write(file, new byte[0]);

        PlayerCombatStore store = newStore(dir);
        store.load();

        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());
        assertFalse(store.ensureHealthy());
        assertEquals(0L, Files.size(file), "0-byte original must be left untouched");
        List<Path> copies = corruptCopies(dir);
        assertEquals(1, copies.size());
        assertTrue(copies.get(0).getFileName().toString().startsWith("players.yml.corrupt-"));
        assertEquals(0L, Files.size(copies.get(0)), "preservation copy must be verbatim 0 bytes");

        assertFalse(store.trySaveAll());
        assertEquals(0L, Files.size(file));
        assertEquals(1, corruptCopies(dir).size());
    }

    @Test
    void symlinkPlayersYmlIsRejectedOrNonRegularFallbackDegrades(@TempDir Path dir) throws Exception {
        Path link = dir.resolve("players.yml");
        Path target = dir.resolve("real-players.yml");
        Files.writeString(target, "players: {}\n", StandardCharsets.UTF_8);
        boolean symlinkCreated;
        try {
            Files.createSymbolicLink(link, target);
            symlinkCreated = true;
        } catch (Exception ex) {
            // Windows without the symlink privilege: fall through to the non-regular branch below.
            symlinkCreated = false;
        }

        PlayerCombatStore store = newStore(dir);
        if (symlinkCreated) {
            assertTrue(Files.isSymbolicLink(link));
            assertFalse(
                    Files.isRegularFile(link, LinkOption.NOFOLLOW_LINKS),
                    "load() must reject the link itself via the NOFOLLOW regular-file check");
            assertFalse(store.ensureHealthy());
            assertFalse(store.isLoadedSuccessfully());
            assertEquals(0L, store.loadGeneration());
            assertNull(store.get(UUID.randomUUID()));
            assertTrue(corruptCopies(dir).isEmpty(), "non-regular paths get no preservation copy");
            assertFalse(store.trySaveAll());
            assertEquals("players: {}\n", Files.readString(target, StandardCharsets.UTF_8));
            assertTrue(Files.isSymbolicLink(link));
        } else {
            Files.deleteIfExists(link);
            Files.createDirectory(link);
            assertFalse(Files.isRegularFile(link, LinkOption.NOFOLLOW_LINKS));
            assertFalse(store.ensureHealthy());
            assertFalse(store.isLoadedSuccessfully());
            assertEquals(0L, store.loadGeneration());
            assertTrue(corruptCopies(dir).isEmpty());
            assertFalse(store.trySaveAll());
            assertTrue(Files.isDirectory(link));
        }
    }

    private static Player onlineStubPlayer(UUID id, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUniqueId" -> {
                                    return id;
                                }
                                case "isOnline" -> {
                                    return true;
                                }
                                case "sendMessage" -> {
                                    if (args != null && args.length > 0 && args[0] != null) {
                                        messages.add(String.valueOf(args[0]));
                                    }
                                    return null;
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                case "hashCode" -> {
                                    return id.hashCode();
                                }
                                case "toString" -> {
                                    return "OnlineStubPlayer[" + id + "]";
                                }
                                default -> {
                                    return defaultValue(method.getReturnType());
                                }
                            }
                        });
    }

    private static FakeServerScope installFakeServer(Map<UUID, Player> online) {
        Server fake =
                (Server)
                        Proxy.newProxyInstance(
                                Server.class.getClassLoader(),
                                new Class<?>[] {Server.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getPlayer" -> {
                                                if (args != null && args.length > 0 && args[0] instanceof UUID uuid) {
                                                    yield online.get(uuid);
                                                }
                                                yield null;
                                            }
                                            case "getOnlinePlayers" -> new ArrayList<>(online.values());
                                            case "isPrimaryThread" -> true;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> System.identityHashCode(proxy);
                                            case "toString" -> "FakeBukkitServer";
                                            default -> defaultValue(method.getReturnType());
                                        });
        return new FakeServerScope(fake);
    }

    private static final class FakeServerScope implements AutoCloseable {
        private final Server previous;

        FakeServerScope(Server fake) {
            try {
                Field field = Bukkit.class.getDeclaredField("server");
                field.setAccessible(true);
                this.previous = (Server) field.get(null);
                field.set(null, fake);
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException("cannot install fake Bukkit server", ex);
            }
        }

        @Override
        public void close() {
            try {
                Field field = Bukkit.class.getDeclaredField("server");
                field.setAccessible(true);
                field.set(null, previous);
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException("cannot restore Bukkit server", ex);
            }
        }
    }
}
