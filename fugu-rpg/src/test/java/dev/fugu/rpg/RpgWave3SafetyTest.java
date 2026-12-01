package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.rpg.catchup.CatchUpLedger;
import dev.fugu.rpg.hunt.HuntBossKit;
import dev.fugu.rpg.hunt.HuntGuardListener;
import dev.fugu.rpg.hunt.HuntKitKind;
import dev.fugu.rpg.hunt.HuntRewardOutbox;
import dev.fugu.rpg.hunt.HuntRewards;
import dev.fugu.rpg.hunt.HuntService;
import dev.fugu.rpg.hunt.HuntSettlementStore;
import dev.fugu.rpg.hunt.HuntSpawner;
import dev.fugu.rpg.hunt.HuntTicketTable;
import dev.fugu.rpg.jobskill.EncounterGate;
import dev.fugu.rpg.jobskill.JobSkillModes;
import dev.fugu.rpg.jobskill.JobSkillVeinListener;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W3-C fugu-rpg fixes (BUG-036..040, BUG-087..089). */
final class RpgWave3SafetyTest {
    @Test
    void bug036HuntRewardOutboxPersistsIdempotentlyAcrossRestart(@TempDir Path dir) {
        Logger log = Logger.getLogger("rpg-wave3-test");
        HuntRewardOutbox outbox = new HuntRewardOutbox(dir.toFile(), log);
        UUID playerId = UUID.randomUUID();
        HuntRewardOutbox.Entry entry =
                new HuntRewardOutbox.Entry(
                        "hunt:enc1:" + playerId + ":base",
                        playerId,
                        HuntRewardOutbox.Kind.BUNDLE,
                        "hunt_base",
                        12000L,
                        HuntTicketTable.Ticket.RARE);
        assertTrue(outbox.enqueue(entry));
        // Duplicate idempotency key does not duplicate.
        assertTrue(outbox.enqueue(entry));
        assertEquals(1, outbox.size());

        HuntRewardOutbox reloaded = new HuntRewardOutbox(dir.toFile(), log);
        assertEquals(1, reloaded.size());
        HuntRewardOutbox.Entry restored = reloaded.snapshot().get(0);
        assertEquals(entry.idempotencyKey(), restored.idempotencyKey());
        assertEquals(HuntTicketTable.Ticket.RARE, restored.ticket());
        assertEquals(12000L, restored.minor());

        assertTrue(reloaded.remove(entry.idempotencyKey()));
        assertEquals(0, new HuntRewardOutbox(dir.toFile(), log).size());
    }

    @Test
    void bug036OutboxSaveFailureKeepsRewardInMemoryAndRetries(@TempDir Path dir) throws Exception {
        Logger log = Logger.getLogger("rpg-wave3-test");
        // A regular file where the data folder should be makes every atomic write fail.
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "x");
        HuntRewardOutbox outbox = new HuntRewardOutbox(blocked.toFile(), log);
        UUID playerId = UUID.randomUUID();
        HuntRewardOutbox.Entry entry =
                new HuntRewardOutbox.Entry(
                        "hunt:enc9:" + playerId + ":base",
                        playerId,
                        HuntRewardOutbox.Kind.BUNDLE,
                        "hunt_base",
                        9000L,
                        HuntTicketTable.Ticket.EPIC);

        assertFalse(outbox.enqueue(entry), "save failure must be reported to the caller");
        assertEquals(1, outbox.size(), "the reward must stay in memory instead of being lost");
        assertTrue(outbox.isDirty());
        assertFalse(
                HuntRewards.pendingMessage("Core 未ACTIVE", false).contains("再送キューへ保管"),
                "an unsaved reward must not be announced as stored");
        assertTrue(HuntRewards.pendingMessage("Core 未ACTIVE", true).contains("再送キューへ保管"));

        // Storage recovers (before the encounter state is discarded): the retry persists the reward.
        Files.delete(blocked);
        assertTrue(outbox.retrySave());
        assertFalse(outbox.isDirty());

        HuntRewardOutbox reloaded = new HuntRewardOutbox(blocked.toFile(), log);
        assertEquals(1, reloaded.size());
        assertEquals(entry.idempotencyKey(), reloaded.snapshot().get(0).idempotencyKey());
        assertEquals(9000L, reloaded.snapshot().get(0).minor());
    }

    @Test
    void bug036SettlementHoldsEncounterUntilRewardsAreDurableThenConverges(@TempDir Path dir)
            throws Exception {
        Logger log = Logger.getLogger("rpg-wave3-settlement");
        Path data = dir.resolve("data");
        Files.createDirectories(data);
        // Only the OUTBOX temp write is broken; the settlement record can still be saved.
        Path outboxBlocker = blockOutboxTemp(data);

        Server previous = Bukkit.getServer();
        installStubServer(log, Map.of());
        try {
            YamlConfiguration config = new YamlConfiguration();
            EncounterGate gate = new EncounterGate();
            // Null plugin collaborators are safe: settlement never spawns or schedules anything.
            HuntService service =
                    new HuntService(gate, new JobSkillModes(null), data.toFile(), config, log);
            UUID playerId = UUID.randomUUID();
            String encounterId = "enc-settle-1";
            UUID bossId = UUID.randomUUID();
            gate.startMembers(List.of(playerId));
            seedEncounter(service, encounterId, bossId, playerId, 500.0d);

            // Core is not ACTIVE (services empty) and the outbox disk write fails.
            service.onBossDeath(bossId);

            assertTrue(service.active(), "the encounter must stay alive while rewards are unsaved");
            assertTrue(service.settlementPending(), "settlement must stay pending");
            assertTrue(gate.isInEncounter(playerId), "participants must stay in the encounter gate");
            assertEquals(
                    1, statsOf(service).size(), "participant stats must survive the pending settlement");
            assertTrue(
                    Files.isRegularFile(data.resolve(HuntSettlementStore.FILE_NAME)),
                    "the decided settlement must be durable before any grant");
            HuntRewards rewards = rewardsOf(service);
            assertEquals(1, rewards.outboxSize(), "the base reward is held in memory");
            assertFalse(rewards.retryOutbox(), "the outbox is still dirty");

            // Re-entering the settlement while storage is broken must not duplicate the reward.
            service.onBossDeath(bossId);
            assertFalse(service.retryPendingSettlement(), "still unsaved");
            assertTrue(service.settlementPending());
            assertEquals(1, rewards.outboxSize(), "no duplicate enqueue for the same idempotency key");
            assertTrue(gate.isInEncounter(playerId));

            // Disk recovers: the ticker retry persists the outbox and only then closes the encounter.
            Files.delete(outboxBlocker);
            invokeTick(service);

            assertFalse(service.settlementPending(), "settlement completed after the disk recovered");
            assertFalse(service.active(), "encounter cleared only once every reward was durable");
            assertFalse(gate.isInEncounter(playerId), "encounter gate cleared with the encounter");
            assertTrue(statsOf(service).isEmpty(), "participant stats cleared only at completion");
            assertFalse(
                    Files.exists(data.resolve(HuntSettlementStore.FILE_NAME)),
                    "the settlement record is deleted only at completion");

            HuntRewardOutbox reloaded = new HuntRewardOutbox(data.toFile(), log);
            List<String> keys = new ArrayList<>();
            for (HuntRewardOutbox.Entry entry : reloaded.snapshot()) {
                keys.add(entry.idempotencyKey());
            }
            assertEquals(2, keys.size(), "base + damage MVP queued exactly once each");
            assertEquals(1, keys.stream().filter(k -> k.endsWith(":base")).count());
            assertEquals(1, keys.stream().filter(k -> k.endsWith(":mvp-damage")).count());
        } finally {
            restoreServer(previous);
        }
    }

    @Test
    void bug036OutboxSaveFailureSurvivesHardCrashAndRestartViaSettlementStore(@TempDir Path dir)
            throws Exception {
        Logger log = Logger.getLogger("rpg-wave3-restart");
        Path data = dir.resolve("data");
        Files.createDirectories(data);
        Path outboxBlocker = blockOutboxTemp(data);
        YamlConfiguration config = new YamlConfiguration();

        Server previous = Bukkit.getServer();
        installStubServer(log, Map.of());
        try {
            UUID playerId = UUID.randomUUID();
            String encounterId = "enc-restart-1";
            UUID bossId = UUID.randomUUID();

            EncounterGate gate = new EncounterGate();
            gate.startMembers(List.of(playerId));
            HuntService service =
                    new HuntService(gate, new JobSkillModes(null), data.toFile(), config, log);
            seedEncounter(service, encounterId, bossId, playerId, 500.0d);
            service.onBossDeath(bossId);

            assertTrue(service.active(), "encounter held while the outbox is unsaved");
            assertTrue(service.settlementPending());
            assertTrue(Files.isRegularFile(data.resolve(HuntSettlementStore.FILE_NAME)));

            // HARD CRASH: drop every in-memory object; nothing is carried over by hand.
            service = null;
            gate = null;
            System.gc();

            EncounterGate restartedGate = new EncounterGate();
            HuntService restarted =
                    new HuntService(
                            restartedGate, new JobSkillModes(null), data.toFile(), config, log);
            assertTrue(
                    restarted.settlementPending(),
                    "the settlement record must restore the unfinished encounter");
            assertFalse(restarted.active(), "no live boss survives a restart");
            assertTrue(
                    restarted.start("restart probe").contains("精算中"),
                    "a new fight must be rejected while the settlement is pending");

            // Disk recovers: the ticker persists the unsaved reward with the SAME idem keys.
            Files.delete(outboxBlocker);
            invokeTick(restarted);

            assertFalse(restarted.settlementPending(), "restored settlement completed");
            assertFalse(
                    Files.exists(data.resolve(HuntSettlementStore.FILE_NAME)),
                    "settlement record cleared only after the outbox write succeeded");

            HuntRewardOutbox reloaded = new HuntRewardOutbox(data.toFile(), log);
            List<String> keys = new ArrayList<>();
            for (HuntRewardOutbox.Entry entry : reloaded.snapshot()) {
                keys.add(entry.idempotencyKey());
            }
            assertEquals(2, keys.size());
            assertEquals(
                    "hunt:enc-restart-1:" + playerId + ":base",
                    keys.stream().filter(k -> k.endsWith(":base")).findFirst().orElseThrow());
            assertEquals(
                    "hunt:enc-restart-1:" + playerId + ":mvp-damage",
                    keys.stream().filter(k -> k.endsWith(":mvp-damage")).findFirst().orElseThrow());
        } finally {
            restoreServer(previous);
        }
    }

    @Test
    void bug036RestartResumesOnlyTheUnsavedRewards(@TempDir Path dir) throws Exception {
        Logger log = Logger.getLogger("rpg-wave3-mixed");
        Path data = dir.resolve("data");
        Files.createDirectories(data);
        Path outboxBlocker = blockOutboxTemp(data);
        YamlConfiguration config = new YamlConfiguration();

        UUID settledPlayer = UUID.randomUUID();
        UUID unsavedPlayer = UUID.randomUUID();
        AtomicInteger settledPlayerGrants = new AtomicInteger();
        Map<Class<?>, Object> services = coreServices(settledPlayer, settledPlayerGrants);

        Server previous = Bukkit.getServer();
        installStubServer(log, services);
        try {
            String encounterId = "enc-mixed-1";
            UUID bossId = UUID.randomUUID();
            EncounterGate gate = new EncounterGate();
            gate.startMembers(List.of(settledPlayer, unsavedPlayer));
            HuntService service =
                    new HuntService(gate, new JobSkillModes(null), data.toFile(), config, log);
            seedEncounter(
                    service,
                    encounterId,
                    bossId,
                    Map.of(settledPlayer, 100.0d, unsavedPlayer, 500.0d));

            service.onBossDeath(bossId);

            assertTrue(service.settlementPending());
            assertEquals(1, settledPlayerGrants.get(), "CORE player settled on the first pass");
            HuntRewards rewards = rewardsOf(service);
            assertEquals(1, rewards.outboxSize(), "only the unsaved player's base leg is in memory");

            // HARD CRASH + restart.
            service = null;
            gate = null;
            EncounterGate restartedGate = new EncounterGate();
            HuntService restarted =
                    new HuntService(
                            restartedGate, new JobSkillModes(null), data.toFile(), config, log);
            assertTrue(restarted.settlementPending());

            Files.delete(outboxBlocker);
            invokeTick(restarted);
            assertFalse(restarted.settlementPending());
            assertEquals(
                    1,
                    settledPlayerGrants.get(),
                    "an already-settled player must not be granted again after restart");

            HuntRewardOutbox reloaded = new HuntRewardOutbox(data.toFile(), log);
            List<String> keys = new ArrayList<>();
            for (HuntRewardOutbox.Entry entry : reloaded.snapshot()) {
                keys.add(entry.idempotencyKey());
            }
            assertEquals(2, keys.size(), "only the unsaved player's legs are queued");
            assertTrue(
                    keys.stream().allMatch(k -> k.contains(unsavedPlayer.toString())),
                    "no outbox leg for the already-settled player: " + keys);
            assertEquals(1, keys.stream().filter(k -> k.endsWith(":base")).count());
            assertEquals(1, keys.stream().filter(k -> k.endsWith(":mvp-damage")).count());
        } finally {
            restoreServer(previous);
        }
    }

    @Test
    void bug036SettlementStoreRoundTripsAndClearsOnlyWhenGone(@TempDir Path dir) {
        Logger log = Logger.getLogger("rpg-wave3-store");
        Path data = dir.resolve("data");
        HuntSettlementStore store = new HuntSettlementStore(data.toFile(), log);
        assertNull(store.load(), "no record before an encounter ends");

        UUID player = UUID.randomUUID();
        UUID bystander = UUID.randomUUID();
        HuntSettlementStore.Snapshot snapshot =
                new HuntSettlementStore.Snapshot(
                        "enc-store",
                        List.of(
                                new HuntSettlementStore.Intent(
                                        player, "alice", 120, "RARE", true, false)),
                        List.of(new HuntSettlementStore.NonParticipant(bystander, "bob")),
                        Set.of("hunt:enc-store:" + player + ":base"),
                        Set.of(player + ":base"));
        assertTrue(store.save(snapshot));

        HuntSettlementStore.Snapshot loaded = new HuntSettlementStore(data.toFile(), log).load();
        assertNotNull(loaded, "the record must survive a restart");
        assertEquals("enc-store", loaded.encounterId());
        assertEquals(1, loaded.intents().size());
        HuntSettlementStore.Intent intent = loaded.intents().get(0);
        assertEquals(player, intent.playerId());
        assertEquals("alice", intent.playerName());
        assertEquals(120, intent.coins());
        assertEquals("RARE", intent.ticket());
        assertTrue(intent.damageMvp());
        assertFalse(intent.supportMvp());
        assertEquals(1, loaded.nonParticipants().size());
        assertEquals(bystander, loaded.nonParticipants().get(0).playerId());
        assertTrue(loaded.settledLegs().contains("hunt:enc-store:" + player + ":base"));
        assertTrue(loaded.notified().contains(player + ":base"));

        // A failing save hook must report failure instead of pretending the record is durable.
        HuntSettlementStore failing =
                new HuntSettlementStore(
                        data.resolve(HuntSettlementStore.FILE_NAME).toFile(), log, (f, s) -> false);
        assertFalse(failing.save(snapshot));

        assertTrue(store.clear());
        assertFalse(store.exists());
        assertNull(new HuntSettlementStore(data.toFile(), log).load());
    }

    /** Breaks only {@code hunt-reward-outbox.yml.tmp} so the settlement record still saves. */
    private static Path blockOutboxTemp(Path data) throws Exception {        Path blocker = data.resolve("hunt-reward-outbox.yml.tmp");
        Files.createDirectories(blocker);
        return blocker;
    }

    /** Core is ACTIVE and only {@code settledPlayer} gets OK results; others fall back to the outbox. */
    private static Map<Class<?>, Object> coreServices(UUID settledPlayer, AtomicInteger grants) {
        ControlContext context = new ControlContext(new DeploymentId("dep-test"), 1L);
        ControlPlaneService control =
                (ControlPlaneService)
                        Proxy.newProxyInstance(
                                ControlPlaneService.class.getClassLoader(),
                                new Class<?>[] {ControlPlaneService.class},
                                (p, m, a) ->
                                        "status".equals(m.getName())
                                                ? new ControlPlaneService.StatusResult(
                                                        FuguErrorCode.OK,
                                                        CoreLocalState.ACTIVE,
                                                        Optional.of(context))
                                                : defaultValue(m.getReturnType()));
        CurrencyService currency =
                (CurrencyService)
                        Proxy.newProxyInstance(
                                CurrencyService.class.getClassLoader(),
                                new Class<?>[] {CurrencyService.class},
                                (p, m, a) -> {
                                    if ("postSourceReward".equals(m.getName())) {
                                        CurrencyService.PostingRequest request =
                                                (CurrencyService.PostingRequest) a[0];
                                        if (request.playerId().value().equals(settledPlayer.toString())) {
                                            grants.incrementAndGet();
                                            return CurrencyService.PostingResult.committed(
                                                    new OperationId("op-currency"), false);
                                        }
                                        return CurrencyService.PostingResult.error(
                                                FuguErrorCode.QUEUE_FULL);
                                    }
                                    return defaultValue(m.getReturnType());
                                });
        OperationService operations =
                (OperationService)
                        Proxy.newProxyInstance(
                                OperationService.class.getClassLoader(),
                                new Class<?>[] {OperationService.class},
                                (p, m, a) -> {
                                    if ("executeReward".equals(m.getName())) {
                                        OperationService.RewardOperationRequest request =
                                                (OperationService.RewardOperationRequest) a[0];
                                        if (request.playerId().value().equals(settledPlayer.toString())) {
                                            grants.incrementAndGet();
                                            return OperationService.OperationResult.ok(
                                                    new OperationId("op-reward"),
                                                    OperationStatus.COMMITTED,
                                                    "ent-1",
                                                    false);
                                        }
                                        return OperationService.OperationResult.error(
                                                FuguErrorCode.QUEUE_FULL);
                                    }
                                    return defaultValue(m.getReturnType());
                                });
        Map<Class<?>, Object> services = new HashMap<>();
        services.put(ControlPlaneService.class, control);
        services.put(CurrencyService.class, currency);
        services.put(OperationService.class, operations);
        return services;
    }

    /** Replaces Bukkit's server field without {@code Bukkit.setServer} (which needs Paper runtime). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void installStubServer(Logger log, Map<Class<?>, Object> services) {
        PluginManager pluginManager =
                (PluginManager)
                        Proxy.newProxyInstance(
                                PluginManager.class.getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "isPluginEnabled" -> false;
                                            case "getPlugin" -> null;
                                            default -> defaultValue(m.getReturnType());
                                        });
        ServicesManager servicesManager =
                (ServicesManager)
                        Proxy.newProxyInstance(
                                ServicesManager.class.getClassLoader(),
                                new Class<?>[] {ServicesManager.class},
                                (p, m, a) -> {
                                    if ("getRegistration".equals(m.getName())) {
                                        Object provider = services.get((Class<?>) a[0]);
                                        if (provider == null) {
                                            return null;
                                        }
                                        return new RegisteredServiceProvider(
                                                (Class) a[0], provider, ServicePriority.Normal, null);
                                    }
                                    if ("load".equals(m.getName())) {
                                        return services.get((Class<?>) a[0]);
                                    }
                                    return defaultValue(m.getReturnType());
                                });
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                Server.class.getClassLoader(),
                                new Class<?>[] {Server.class},
                                (p, m, a) ->
                                        switch (m.getName()) {
                                            case "getPlayer", "getEntity", "getWorld" -> null;
                                            case "getOnlinePlayers", "getWorlds" -> List.of();
                                            case "getPluginManager" -> pluginManager;
                                            case "getServicesManager" -> servicesManager;
                                            case "getLogger" -> log;
                                            case "getName", "getVersion", "getBukkitVersion" -> "test";
                                            default -> defaultValue(m.getReturnType());
                                        });
        setBukkitServer(server);
    }

    private static void setBukkitServer(Server server) {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            field.set(null, server);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("cannot install headless Bukkit server", ex);
        }
    }

    private static void restoreServer(Server previous) {
        setBukkitServer(previous);
    }

    private static HuntRewards rewardsOf(HuntService service) throws Exception {
        Field field = HuntService.class.getDeclaredField("rewards");
        field.setAccessible(true);
        return (HuntRewards) field.get(service);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> statsOf(HuntService service) throws Exception {
        Field field = HuntService.class.getDeclaredField("stats");
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(service);
    }

    private static void seedEncounter(
            HuntService service, String encounterId, UUID bossId, UUID playerId, double damage)
            throws Exception {
        seedEncounter(service, encounterId, bossId, Map.of(playerId, damage));
    }

    @SuppressWarnings("unchecked")
    private static void seedEncounter(
            HuntService service, String encounterId, UUID bossId, Map<UUID, Double> damages)
            throws Exception {
        // Null plugin is fine here: the kit only stores it and shutdown() resolves the boss via
        // Bukkit, which the stub server answers with null.
        HuntSpawner spawner = new HuntSpawner(null);
        HuntBossKit kit =
                new HuntBossKit(
                        null,
                        spawner,
                        encounterId,
                        bossId,
                        List.of(),
                        id -> true,
                        HuntKitKind.NIKILLUM);

        Field activeField = HuntService.class.getDeclaredField("active");
        activeField.setAccessible(true);
        Class<?> activeClass = activeField.getType();
        Constructor<?> activeCtor =
                activeClass.getDeclaredConstructor(
                        String.class,
                        UUID.class,
                        List.class,
                        long.class,
                        HuntBossKit.class,
                        List.class);
        activeCtor.setAccessible(true);
        activeField.set(
                service,
                activeCtor.newInstance(
                        encounterId,
                        bossId,
                        List.of(),
                        System.currentTimeMillis(),
                        kit,
                        List.of()));

        Field statsField = HuntService.class.getDeclaredField("stats");
        statsField.setAccessible(true);
        Map<UUID, Object> stats = (Map<UUID, Object>) statsField.get(service);
        Class<?> statsClass = Class.forName("dev.fugu.rpg.hunt.HuntService$Stats");
        Constructor<?> statsCtor = statsClass.getDeclaredConstructor(long.class, long.class);
        statsCtor.setAccessible(true);
        Field damageField = statsClass.getDeclaredField("damage");
        damageField.setAccessible(true);
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Double> e : damages.entrySet()) {
            Object stat = statsCtor.newInstance(now, now);
            damageField.setDouble(stat, e.getValue());
            stats.put(e.getKey(), stat);
        }
    }

    private static void invokeTick(HuntService service) throws Exception {
        Method tick = HuntService.class.getDeclaredMethod("tick");
        tick.setAccessible(true);
        tick.invoke(service);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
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
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    @Test
    void bug037UnloadedNullBossIsNeverConfirmedDead() {
        assertFalse(HuntService.isBossConfirmedDead(null));
        LivingEntity alive =
                (LivingEntity)
                        Proxy.newProxyInstance(
                                LivingEntity.class.getClassLoader(),
                                new Class<?>[] {LivingEntity.class},
                                (p, m, a) -> "isDead".equals(m.getName()) ? false : null);
        LivingEntity dead =
                (LivingEntity)
                        Proxy.newProxyInstance(
                                LivingEntity.class.getClassLoader(),
                                new Class<?>[] {LivingEntity.class},
                                (p, m, a) -> "isDead".equals(m.getName()) ? true : null);
        assertFalse(HuntService.isBossConfirmedDead(alive));
        assertTrue(HuntService.isBossConfirmedDead(dead));
    }

    @Test
    void bug038OrphanHuntEntityClassificationProtectsActiveAndFlagsLeftovers() {
        UUID bossId = UUID.randomUUID();
        UUID addId = UUID.randomUUID();
        UUID orphanId = UUID.randomUUID();
        Entity activeBoss = stubEntity(bossId, Set.of(HuntSpawner.BOSS_TAG, HuntSpawner.ENCOUNTER_TAG));
        Entity activeAdd = stubEntity(addId, Set.of(HuntSpawner.ADD_TAG, HuntSpawner.ENCOUNTER_TAG));
        Entity orphanBoss = stubEntity(orphanId, Set.of(HuntSpawner.BOSS_TAG, HuntSpawner.ENCOUNTER_TAG));
        Entity normalMob = stubEntity(UUID.randomUUID(), Set.of());

        assertFalse(HuntService.isOrphanHuntEntity(activeBoss, bossId, List.of(addId)));
        assertFalse(HuntService.isOrphanHuntEntity(activeAdd, bossId, List.of(addId)));
        assertTrue(HuntService.isOrphanHuntEntity(orphanBoss, bossId, List.of(addId)));
        assertTrue(HuntService.isOrphanHuntEntity(activeBoss, null, List.of()));
        assertFalse(HuntService.isOrphanHuntEntity(normalMob, null, List.of()));
    }

    @Test
    void bug039ActiveArenaTerrainBlockedForNonParticipants() {
        // Non-participants in Survival/Adventure inside active arena are blocked.
        assertTrue(HuntGuardListener.shouldBlockTerrain(true, true, true));
        assertFalse(HuntGuardListener.shouldBlockTerrain(false, true, true));
        assertFalse(HuntGuardListener.shouldBlockTerrain(true, false, true));
        assertFalse(HuntGuardListener.shouldBlockTerrain(true, true, false));
    }

    @Test
    void bug040VeinStopsWhenToolBreaksOrSwaps() {
        assertTrue(JobSkillVeinListener.canContinueTool("DIAMOND_PICKAXE", "DIAMOND_PICKAXE", 100, 1561));
        assertFalse(JobSkillVeinListener.canContinueTool("DIAMOND_PICKAXE", "DIAMOND_PICKAXE", 1561, 1561));
        assertFalse(JobSkillVeinListener.canContinueTool("DIAMOND_PICKAXE", "AIR", 0, 0));
        assertFalse(JobSkillVeinListener.canContinueTool("DIAMOND_PICKAXE", null, 0, 0));
        assertFalse(JobSkillVeinListener.canContinueTool("DIAMOND_PICKAXE", "STICK", 0, 0));
    }

    @Test
    void bug087CommandTeleportEscapeIsCancelled() {
        assertTrue(HuntGuardListener.shouldCancelEscapeTeleport(PlayerTeleportEvent.TeleportCause.COMMAND));
        assertTrue(HuntGuardListener.shouldCancelEscapeTeleport(PlayerTeleportEvent.TeleportCause.ENDER_PEARL));
        assertTrue(HuntGuardListener.shouldCancelEscapeTeleport(PlayerTeleportEvent.TeleportCause.NETHER_PORTAL));
        assertFalse(HuntGuardListener.shouldCancelEscapeTeleport(PlayerTeleportEvent.TeleportCause.PLUGIN));
    }

    @Test
    void bug089CatchUpLedgerAndLifetimeXpFlushAtomically(@TempDir Path dir) {
        Logger log = Logger.getLogger("rpg-catchup-test");
        Path catchupFile = dir.resolve("catch-up.yml");
        Path lifetimeFile = dir.resolve("lifetime-xp.yml");
        UUID p = UUID.randomUUID();

        CatchUpLedger ledger = new CatchUpLedger(catchupFile, log);
        LifetimeXpStore lifetime = new LifetimeXpStore(lifetimeFile, log);
        assertFalse(ledger.isDirty());
        ledger.add(p, 250L);
        lifetime.add(p, 500L);
        assertTrue(ledger.isDirty());
        assertTrue(lifetime.isDirty());

        ledger.flushIfDirty();
        lifetime.flushIfDirty();
        assertFalse(ledger.isDirty());
        assertFalse(lifetime.isDirty());

        CatchUpLedger reloadedLedger = new CatchUpLedger(catchupFile, log);
        reloadedLedger.load();
        LifetimeXpStore reloadedLifetime = new LifetimeXpStore(lifetimeFile, log);
        reloadedLifetime.load();
        assertEquals(250L, reloadedLedger.get(p));
        assertEquals(500L, reloadedLifetime.get(p));
    }

    private static Entity stubEntity(UUID id, Set<String> tags) {
        return (Entity)
                Proxy.newProxyInstance(
                        Entity.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getScoreboardTags" -> tags;
                                    default -> null;
                                });
    }
}
