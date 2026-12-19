package dev.fugu.discord.hub.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WhitelistAutoAddServiceTest {

    private static final String DISCORD_ID = "100000000000000001";
    private static final String OTHER_DISCORD_ID = "100000000000000002";

    private static final class FakeAuthority implements WhitelistAutoAddService.LinkAuthority {
        final Map<UUID, String> byUuid = new java.util.HashMap<>();
        final Map<String, UUID> byDiscord = new java.util.HashMap<>();
        Object managerToken = new Object();

        void replaceManagerToken() {
            managerToken = new Object();
        }
        boolean subscribed = true;
        int subscribedGeneration = 1;
        int currentGeneration = 1;

        void link(UUID uuid, String discordId) {
            byUuid.put(uuid, discordId);
            byDiscord.put(discordId, uuid);
        }

        void unlink(UUID uuid) {
            String discordId = byUuid.remove(uuid);
            if (discordId != null) {
                byDiscord.remove(discordId);
            }
        }

        @Override
        public Optional<String> discordIdOf(UUID minecraftUuid) {
            return Optional.ofNullable(byUuid.get(minecraftUuid));
        }

        @Override
        public Optional<UUID> uuidOfDiscord(String discordId) {
            return Optional.ofNullable(byDiscord.get(discordId));
        }

        @Override
        public boolean isSubscribedToCurrentGeneration() {
            return subscribed && subscribedGeneration == currentGeneration;
        }

        @Override
        public boolean isCurrentManager(Object token) {
            return token == managerToken;
        }

        @Override
        public long currentGeneration() {
            return currentGeneration;
        }
    }

    private static final class FakeWhitelist implements WhitelistAutoAddService.WhitelistPort {
        final Set<UUID> members = new LinkedHashSet<>();
        final Set<UUID> hiddenFromSnapshot = new LinkedHashSet<>();
        int setCalls;

        @Override
        public boolean isWhitelisted(UUID minecraftUuid) {
            return members.contains(minecraftUuid);
        }

        @Override
        public void setWhitelisted(UUID minecraftUuid, boolean whitelisted) {
            setCalls++;
            if (whitelisted) {
                members.add(minecraftUuid);
            } else {
                members.remove(minecraftUuid);
                hiddenFromSnapshot.remove(minecraftUuid);
            }
        }

        @Override
        public Set<UUID> snapshotWhitelistedUuids() {
            Set<UUID> snapshot = new LinkedHashSet<>(members);
            snapshot.removeAll(hiddenFromSnapshot);
            return snapshot;
        }
    }

    private static final class FakeHistory implements WhitelistAutoAddService.HistoryPort {
        final Deque<DiscordSrvLinkHistory.Result> queue = new ArrayDeque<>();
        DiscordSrvLinkHistory.Result defaultResult = firstLinkResult();
        boolean baselineOk = true;

        void enqueue(DiscordSrvLinkHistory.Result result) {
            queue.addLast(result);
        }

        @Override
        public DiscordSrvLinkHistory.Result evaluate(UUID minecraftUuid, String discordId) {
            return queue.isEmpty() ? defaultResult : queue.removeFirst();
        }

        @Override
        public boolean establishBaseline() {
            return baselineOk;
        }
    }

    private static DiscordSrvLinkHistory.Result firstLinkResult() {
        return new DiscordSrvLinkHistory.Result(
                DiscordSrvLinkHistory.Verdict.FIRST_LINK_CANDIDATE, 0, 0, 0, 0, false, true);
    }

    private static DiscordSrvLinkHistory.Result persistedPairResult() {
        return new DiscordSrvLinkHistory.Result(
                DiscordSrvLinkHistory.Verdict.ALREADY_LINKED_HISTORY, 1, 0, 1, 0, false, true);
    }

    private static final class CapturingLogger {
        final Logger logger = Logger.getAnonymousLogger();
        final List<String> messages = new CopyOnWriteArrayList<>();

        CapturingLogger() {
            logger.setUseParentHandlers(false);
            logger.addHandler(
                    new Handler() {
                        @Override
                        public void publish(LogRecord record) {
                            if (record != null && record.getMessage() != null) {
                                messages.add(record.getMessage());
                            }
                        }

                        @Override
                        public void flush() {}

                        @Override
                        public void close() {}
                    });
        }
    }

    private static OfflinePlayer playerProxy(UUID uuid) {
        return (OfflinePlayer)
                Proxy.newProxyInstance(
                        OfflinePlayer.class.getClassLoader(),
                        new Class<?>[] {OfflinePlayer.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return uuid;
                            }
                            Class<?> type = method.getReturnType();
                            if (!type.isPrimitive()) {
                                return null;
                            }
                            return type == boolean.class ? false : 0;
                        });
    }

    private record Fixture(
            WhitelistAutoAddService service,
            CapturingLogger cap,
            FakeAuthority authority,
            FakeWhitelist whitelist,
            FakeHistory history,
            AtomicBoolean enabled,
            Path stateFile,
            Path exclusionsFile) {}

    private Fixture newFixture(Path tempDir) {
        return newFixture(tempDir, true);
    }

    private Fixture newFixture(Path tempDir, boolean seed) {
        CapturingLogger cap = new CapturingLogger();
        FakeAuthority authority = new FakeAuthority();
        FakeWhitelist whitelist = new FakeWhitelist();
        FakeHistory history = new FakeHistory();
        AtomicBoolean enabled = new AtomicBoolean(true);
        Path stateFile = tempDir.resolve(WhitelistAutoAddService.STATE_FILE_NAME);
        Path exclusionsFile = tempDir.resolve(WhitelistAutoAddService.EXCLUSIONS_FILE_NAME);
        try {
            Files.createDirectories(tempDir);
            if (!Files.exists(exclusionsFile)) {
                writeExclusions(exclusionsFile, Set.of(), 0L);
            }
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        WhitelistAutoAddService service =
                new WhitelistAutoAddService(
                        cap.logger,
                        stateFile,
                        enabled::get,
                        authority,
                        whitelist,
                        history,
                        WhitelistAutoAddService.fileExclusionsPort(exclusionsFile));
        Fixture fixture =
                new Fixture(service, cap, authority, whitelist, history, enabled, stateFile, exclusionsFile);
        if (seed) {
            service.seedObserved(Optional.of(Set.of()));
        }
        return fixture;
    }

    private static WhitelistAutoAddService.LinkEventSnapshot snapshot(Fixture f, UUID uuid) {
        return new WhitelistAutoAddService.LinkEventSnapshot(
                f.history().evaluate(uuid, DISCORD_ID),
                f.authority().managerToken,
                f.authority().currentGeneration);
    }

    private static void writeExclusions(Path exclusionsFile, Set<UUID> uuids, Long sequence)
            throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set(
                "excluded-uuids",
                uuids.stream().map(UUID::toString).sorted().toList());
        if (sequence != null) {
            yaml.set("exclusions-sequence", sequence);
        }
        if (exclusionsFile.getParent() != null) {
            Files.createDirectories(exclusionsFile.getParent());
        }
        yaml.save(exclusionsFile.toFile());
    }

    @Test
    void grantsOnlyWithEventSnapshotAndPersistedPairEvidence(@TempDir Path tempDir) throws Exception {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.history().enqueue(firstLinkResult());
        f.history().enqueue(persistedPairResult());

        assertEquals(
                WhitelistAutoAddService.Outcome.GRANTED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertTrue(f.whitelist().members.contains(uuid));
        assertEquals(1, f.whitelist().setCalls);
        assertTrue(f.service().isAutoAdded(uuid));
        assertFalse(f.service().isPending(uuid));

        String stateText = Files.readString(f.stateFile());
        assertFalse(stateText.contains(DISCORD_ID));

        Fixture reloaded = newFixture(tempDir);
        reloaded.authority().link(uuid, DISCORD_ID);
        assertTrue(reloaded.service().isAutoAdded(uuid));
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_ALREADY_KNOWN,
                reloaded.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(reloaded, uuid)));
        assertEquals(0, reloaded.whitelist().setCalls);
    }

    @Test
    void eventWithoutSnapshotIsNotSubscribedAndNotTerminallyObserved(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);

        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_NOT_SUBSCRIBED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID));
        assertFalse(f.service().isObserved(uuid));
        assertTrue(f.whitelist().members.isEmpty());
    }

    @Test
    void disabledConfigObservesWithoutGrantingAndLaterEnableDoesNotBackfill(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        f.enabled().set(false);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);

        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_DISABLED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertTrue(f.whitelist().members.isEmpty());
        assertTrue(f.service().isObserved(uuid));

        f.enabled().set(true);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_ALREADY_KNOWN,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertTrue(f.whitelist().members.isEmpty());
        assertEquals(0, f.whitelist().setCalls);
    }

    @Test
    void unseededServiceRefusesAndUnknownSeedSnapshotStaysRetryable(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir, false);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_NOT_SEEDED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));

        assertFalse(f.service().seedObserved(Optional.empty()));
        assertTrue(f.service().isHealthy());
        assertFalse(f.service().isSeeded());
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_NOT_SEEDED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));

        assertTrue(f.service().seedObserved(Optional.of(Set.of())));
        assertTrue(f.service().isSeeded());
    }

    @Test
    void resetSeededForGenerationBlocksAddsUntilReseeded(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        assertTrue(f.service().isSeeded());
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);

        f.service().resetSeededForGeneration();
        assertFalse(f.service().isSeeded());
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_NOT_SEEDED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertTrue(f.whitelist().members.isEmpty());
        assertFalse(f.service().isObserved(uuid));

        assertTrue(f.service().seedObserved(Optional.of(Set.of())));
        assertTrue(f.service().isSeeded());
        f.history().enqueue(firstLinkResult());
        f.history().enqueue(persistedPairResult());
        assertEquals(
                WhitelistAutoAddService.Outcome.GRANTED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
    }

    @Test
    void seedMarksExistingLinksObservedWithoutAnyWhitelistWrite(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);

        assertTrue(f.service().seedObserved(Optional.of(Set.of(uuid))));
        assertTrue(f.whitelist().members.isEmpty());
        assertEquals(0, f.whitelist().setCalls);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_ALREADY_KNOWN,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
    }

    @Test
    void historyUnknownIsTransientAndLaterProvableLinkStillGrants(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.history().enqueue(DiscordSrvLinkHistory.Result.unknown());

        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_HISTORY_UNKNOWN,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertFalse(f.service().isObserved(uuid));

        f.history().enqueue(firstLinkResult());
        f.history().enqueue(persistedPairResult());
        assertEquals(
                WhitelistAutoAddService.Outcome.GRANTED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
    }

    @Test
    void alreadyLinkedHistorySnapshotSkipsAsNotFirstLink(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.history().enqueue(
                new DiscordSrvLinkHistory.Result(
                        DiscordSrvLinkHistory.Verdict.ALREADY_LINKED_HISTORY, 1, 0, 1, 0, false, true));
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_NOT_FIRST_LINK,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertTrue(f.whitelist().members.isEmpty());
        assertTrue(f.service().isObserved(uuid));
    }

    @Test
    void linkMismatchIsTransientAndDoesNotTerminallyObserve(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, OTHER_DISCORD_ID);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_LINK_MISMATCH,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertFalse(f.service().isObserved(uuid));

        f.authority().unlink(uuid);
        f.authority().link(uuid, DISCORD_ID);
        f.history().enqueue(firstLinkResult());
        f.history().enqueue(persistedPairResult());
        assertEquals(
                WhitelistAutoAddService.Outcome.GRANTED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
    }

    @Test
    void alreadyWhitelistedSkipsWithoutGrantCall(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.whitelist().members.add(uuid);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_ALREADY_WHITELISTED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertEquals(0, f.whitelist().setCalls);
    }

    @Test
    void excludedAndUnknownExclusionsSkip(@TempDir Path tempDir) throws Exception {
        Fixture f = newFixture(tempDir);
        UUID excluded = UUID.randomUUID();
        f.authority().link(excluded, DISCORD_ID);
        writeExclusions(f.exclusionsFile(), Set.of(excluded), 1L);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_EXCLUDED,
                f.service().onLinked(playerProxy(excluded), DISCORD_ID, snapshot(f, excluded)));
        assertTrue(f.whitelist().members.isEmpty());

        Fixture corrupt = newFixture(tempDir.resolve("corrupt"));
        UUID uuid = UUID.randomUUID();
        corrupt.authority().link(uuid, DISCORD_ID);
        Files.writeString(corrupt.exclusionsFile(), "excluded-uuids: not-a-list\n");
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_EXCLUSIONS_UNKNOWN,
                corrupt.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(corrupt, uuid)));
        assertTrue(corrupt.whitelist().members.isEmpty());
    }

    @Test
    void missingExclusionsFileIsUnknownNotEmpty(@TempDir Path tempDir) throws Exception {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        Files.delete(f.exclusionsFile());
        assertTrue(WhitelistAutoAddService.readExclusionsFile(f.exclusionsFile()).isEmpty());
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_EXCLUSIONS_UNKNOWN,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertTrue(f.whitelist().members.isEmpty());
        assertFalse(f.service().isObserved(uuid));
    }

    @Test
    void exclusionAfterIntentBlocksGrantKeepsPendingAndSurvivesStateRestore(@TempDir Path tempDir)
            throws Exception {
        PendingCase pending = preparedPending(tempDir);
        Fixture f = pending.fixture();
        writeExclusions(f.exclusionsFile(), Set.of(pending.uuid()), 1L);

        assertEquals(
                WhitelistAutoAddService.Outcome.PENDING_UNCONFIRMED,
                f.service().grantAfterIntent(pending.uuid(), DISCORD_ID, pending.snapshot()));
        assertTrue(f.whitelist().members.isEmpty());
        assertEquals(0, f.whitelist().setCalls);
        assertTrue(f.service().isPending(pending.uuid()));

        // Old state-file restore must not erase the independent exclusion source, the in-memory
        // pending intent, or the sequence watermark relationship.
        Files.writeString(
                f.stateFile(), "observed-uuids: []\npending-add-uuids: []\nauto-added-uuids: []\nstate-sequence: 0\n");
        assertTrue(
                WhitelistAutoAddService.readExclusionsFile(f.exclusionsFile())
                        .orElseThrow()
                        .contains(pending.uuid()));
        assertTrue(f.service().isPending(pending.uuid()));
    }

    @Test
    void exclusionsUnknownAfterIntentBlocksGrantAndKeepsPending(@TempDir Path tempDir) throws Exception {
        PendingCase pending = preparedPending(tempDir);
        Files.delete(pending.fixture().exclusionsFile());
        assertEquals(
                WhitelistAutoAddService.Outcome.PENDING_UNCONFIRMED,
                pending.fixture()
                        .service()
                        .grantAfterIntent(pending.uuid(), DISCORD_ID, pending.snapshot()));
        assertTrue(pending.fixture().whitelist().members.isEmpty());
        assertEquals(0, pending.fixture().whitelist().setCalls);
        assertTrue(pending.fixture().service().isPending(pending.uuid()));
    }

    @Test
    void historyBecomingUnknownOrUnpersistedAfterIntentBlocksGrant(@TempDir Path tempDir) throws Exception {
        PendingCase unknown = preparedPending(tempDir.resolve("unknown-after"));
        unknown.fixture().history().enqueue(DiscordSrvLinkHistory.Result.unknown());
        assertEquals(
                WhitelistAutoAddService.Outcome.PENDING_UNCONFIRMED,
                unknown.fixture()
                        .service()
                        .grantAfterIntent(unknown.uuid(), DISCORD_ID, unknown.snapshot()));
        assertTrue(unknown.fixture().service().isPending(unknown.uuid()));

        PendingCase unpersisted = preparedPending(tempDir.resolve("unpersisted"));
        unpersisted.fixture().history().enqueue(firstLinkResult());
        assertEquals(
                WhitelistAutoAddService.Outcome.PENDING_UNCONFIRMED,
                unpersisted.fixture()
                        .service()
                        .grantAfterIntent(unpersisted.uuid(), DISCORD_ID, unpersisted.snapshot()));
        assertTrue(unpersisted.fixture().whitelist().members.isEmpty());
    }

    @Test
    void disableSourceStopGenerationSwitchAndLinkRevocationAfterIntentAllBlockGrant(
            @TempDir Path tempDir) throws Exception {
        PendingCase disabled = preparedPending(tempDir.resolve("disabled"));
        disabled.fixture().enabled().set(false);
        assertPendingBlocked(disabled);

        PendingCase stopped = preparedPending(tempDir.resolve("stopped"));
        stopped.fixture().authority().subscribed = false;
        assertPendingBlocked(stopped);

        PendingCase switched = preparedPending(tempDir.resolve("switched"));
        switched.fixture().authority().currentGeneration = 2;
        assertPendingBlocked(switched);

        PendingCase managerSwitched = preparedPending(tempDir.resolve("manager-switched"));
        managerSwitched.fixture().authority().replaceManagerToken();
        assertPendingBlocked(managerSwitched);

        PendingCase revoked = preparedPending(tempDir.resolve("revoked"));
        revoked.fixture().authority().unlink(revoked.uuid());
        assertPendingBlocked(revoked);
    }

    @Test
    void rolledBackExclusionsSequenceReadsAsUnknown(@TempDir Path tempDir) throws Exception {
        Fixture f = newFixture(tempDir);
        UUID excluded = UUID.randomUUID();
        f.authority().link(excluded, DISCORD_ID);
        writeExclusions(f.exclusionsFile(), Set.of(excluded), 5L);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_EXCLUDED,
                f.service().onLinked(playerProxy(excluded), DISCORD_ID, snapshot(f, excluded)));

        // Restoring an older exclusions file (sequence regression) is detected via watermark.
        writeExclusions(f.exclusionsFile(), Set.of(), 3L);
        UUID second = UUID.randomUUID();
        f.authority().link(second, OTHER_DISCORD_ID);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_EXCLUSIONS_UNKNOWN,
                f.service().onLinked(playerProxy(second), OTHER_DISCORD_ID, snapshot(f, second)));
        assertTrue(f.whitelist().members.isEmpty());
    }

    @Test
    void missingGrantEvidenceViaOnLinkedLeavesPendingAcrossRestartWithoutRetry(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.whitelist().hiddenFromSnapshot.add(uuid);
        f.history().enqueue(firstLinkResult());
        f.history().enqueue(persistedPairResult());

        assertEquals(
                WhitelistAutoAddService.Outcome.PENDING_UNCONFIRMED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));
        assertEquals(1, f.whitelist().setCalls);
        assertTrue(f.service().isPending(uuid));

        Fixture restarted = newFixture(tempDir);
        restarted.authority().link(uuid, DISCORD_ID);
        assertTrue(restarted.service().isPending(uuid));
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_ALREADY_KNOWN,
                restarted.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(restarted, uuid)));
        assertEquals(0, restarted.whitelist().setCalls);
    }

    @Test
    void missingGrantEvidenceLeavesPendingAcrossRestartWithoutRetry(@TempDir Path tempDir) throws Exception {
        PendingCase pending = preparedPending(tempDir);
        Fixture f = pending.fixture();
        f.whitelist().hiddenFromSnapshot.add(pending.uuid());
        f.history().enqueue(persistedPairResult());

        assertEquals(
                WhitelistAutoAddService.Outcome.PENDING_UNCONFIRMED,
                f.service().grantAfterIntent(pending.uuid(), DISCORD_ID, pending.snapshot()));
        assertEquals(1, f.whitelist().setCalls);
        assertTrue(f.service().isPending(pending.uuid()));
        assertFalse(f.service().isAutoAdded(pending.uuid()));

        Fixture restarted = newFixture(tempDir);
        restarted.authority().link(pending.uuid(), DISCORD_ID);
        assertTrue(restarted.service().isPending(pending.uuid()));
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_ALREADY_KNOWN,
                restarted.service().onLinked(
                        playerProxy(pending.uuid()), DISCORD_ID, snapshot(restarted, pending.uuid())));
        assertEquals(0, restarted.whitelist().setCalls);
    }

    @Test
    void unlinkOnlyRecordsObservationAndNeverRemovesWhitelistEntry(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.whitelist().members.add(uuid);
        f.service().onUnlinked(uuid);
        assertTrue(f.whitelist().members.contains(uuid));
        assertEquals(0, f.whitelist().setCalls);
        assertTrue(f.service().isObserved(uuid));
    }

    @Test
    void corruptAndPartialStateFilesFailClosed(@TempDir Path tempDir) throws Exception {
        Path partialDir = tempDir.resolve("partial");
        Files.createDirectories(partialDir);
        Fixture partial = newFixture(partialDir, false);
        // Overwrite with a partial state (missing keys) plus its matching watermark.
        Files.writeString(
                partial.stateFile(), "observed-uuids: []\nstate-sequence: 1\n");
        Path watermark = partial.stateFile().resolveSibling("whitelist-auto-add-state.yml.watermark");
        Files.writeString(watermark, "1\n");
        assertFalse(newFixture(partialDir, false).service().isHealthy());

        Path garbageDir = tempDir.resolve("garbage");
        Files.createDirectories(garbageDir);
        Files.writeString(
                garbageDir.resolve("whitelist-auto-add-state.yml"), "observed-uuids: not-a-list\n");
        Fixture garbage = newFixture(garbageDir, false);
        assertFalse(garbage.service().isHealthy());
        UUID uuid = UUID.randomUUID();
        garbage.authority().link(uuid, DISCORD_ID);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_UNHEALTHY_STATE,
                garbage.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(garbage, uuid)));
    }

    @Test
    void stateRestoreWithStaleSequenceIsDetectedAfterRestart(@TempDir Path tempDir) throws Exception {
        Fixture f = newFixture(tempDir);
        String seededState = Files.readString(f.stateFile());
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.history().enqueue(firstLinkResult());
        f.history().enqueue(persistedPairResult());
        assertEquals(
                WhitelistAutoAddService.Outcome.GRANTED,
                f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid)));

        // Restoring only the old state file desyncs it from the independent watermark.
        Files.writeString(f.stateFile(), seededState);
        Fixture restarted = newFixture(tempDir, false);
        assertFalse(restarted.service().isHealthy());
        UUID second = UUID.randomUUID();
        restarted.authority().link(second, OTHER_DISCORD_ID);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_UNHEALTHY_STATE,
                restarted.service().onLinked(playerProxy(second), OTHER_DISCORD_ID, snapshot(restarted, second)));
        assertEquals(0, restarted.whitelist().setCalls);
    }

    @Test
    void nullPlayerSkipsSafely(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        assertEquals(
                WhitelistAutoAddService.Outcome.SKIPPED_NULL_PLAYER,
                f.service().onLinked(null, DISCORD_ID, null));
        f.service().onUnlinked(null);
    }

    @Test
    void logsNeverContainPlayerUuidOrDiscordId(@TempDir Path tempDir) {
        Fixture f = newFixture(tempDir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.history().enqueue(firstLinkResult());
        f.history().enqueue(persistedPairResult());
        f.service().onLinked(playerProxy(uuid), DISCORD_ID, snapshot(f, uuid));
        for (String message : f.cap().messages) {
            assertFalse(message.contains(uuid.toString()), message);
            assertFalse(message.contains(DISCORD_ID), message);
        }
    }

    @Test
    void readExclusionsDistinguishesMissingValidAndCorrupt(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("exclusions.yml");
        assertTrue(WhitelistAutoAddService.readExclusionsFile(file).isEmpty());

        UUID uuid = UUID.randomUUID();
        writeExclusions(file, Set.of(uuid), 7L);
        assertEquals(Optional.of(Set.of(uuid)), WhitelistAutoAddService.readExclusionsFile(file));
        assertEquals(
                7L,
                WhitelistAutoAddService.readExclusions(file).orElseThrow().sequence());

        Files.writeString(file, "excluded-uuids: [not-a-uuid]\n");
        assertTrue(WhitelistAutoAddService.readExclusionsFile(file).isEmpty());

        Files.writeString(file, "excluded-uuids: []\nexclusions-sequence: nope\n");
        assertTrue(WhitelistAutoAddService.readExclusions(file).isEmpty());

        // Sequence is mandatory and must be integral.
        Files.writeString(file, "excluded-uuids: []\n");
        assertTrue(WhitelistAutoAddService.readExclusions(file).isEmpty());
        Files.writeString(file, "excluded-uuids: []\nexclusions-sequence: 1.5\n");
        assertTrue(WhitelistAutoAddService.readExclusions(file).isEmpty());
    }

    @Test
    void brokenExclusionsWatermarkLatchesUnknownUntilRestart(@TempDir Path tempDir) throws Exception {
        Path exclusionsFile = tempDir.resolve("exclusions.yml");
        writeExclusions(exclusionsFile, Set.of(), 5L);
        Path watermark = exclusionsFile.resolveSibling("exclusions.yml.watermark");
        Files.createDirectories(watermark);

        WhitelistAutoAddService.ExclusionsPort port =
                WhitelistAutoAddService.fileExclusionsPort(exclusionsFile);
        assertTrue(port.readExcluded().isEmpty());

        // Repairing the watermark file does not clear the latch within the same port instance.
        Files.delete(watermark);
        Files.writeString(watermark, "5\n");
        assertTrue(port.readExcluded().isEmpty());

        // A fresh port (restart) reads the repaired watermark normally.
        WhitelistAutoAddService.ExclusionsPort restarted =
                WhitelistAutoAddService.fileExclusionsPort(exclusionsFile);
        assertTrue(restarted.readExcluded().isPresent());
    }

    @Test
    void exclusionsWatermarkWriteFailureLatchesUnknownOnWritePath(@TempDir Path tempDir)
            throws Exception {
        Path exclusionsFile = tempDir.resolve("exclusions.yml");
        writeExclusions(exclusionsFile, Set.of(), 1L);
        Path watermark = exclusionsFile.resolveSibling("exclusions.yml.watermark");

        WhitelistAutoAddService.ExclusionsPort port =
                WhitelistAutoAddService.fileExclusionsPort(exclusionsFile);
        assertTrue(port.readExcluded().isPresent());
        assertTrue(Files.isRegularFile(watermark));

        // Replace the watermark with a directory so the next high-water update cannot be written.
        Files.delete(watermark);
        Files.createDirectories(watermark);
        writeExclusions(exclusionsFile, Set.of(), 2L);
        assertTrue(port.readExcluded().isEmpty());

        // The latch holds even after the watermark path is repaired, within this instance.
        Files.delete(watermark);
        Files.writeString(watermark, "2\n");
        writeExclusions(exclusionsFile, Set.of(), 3L);
        assertTrue(port.readExcluded().isEmpty());

        WhitelistAutoAddService.ExclusionsPort restarted =
                WhitelistAutoAddService.fileExclusionsPort(exclusionsFile);
        assertTrue(restarted.readExcluded().isPresent());
    }

    @Test
    void grantFollowsRealAofAppendOrderFromEventSnapshotToPersistedPair(@TempDir Path tempDir)
            throws Exception {
        AppendOnlyFileAccountLinkManager manager = new AppendOnlyFileAccountLinkManager();
        Path aof = tempDir.resolve("accounts.aof");
        UUID other = UUID.randomUUID();
        Files.writeString(aof, OTHER_DISCORD_ID + " " + other + "\n");

        CapturingLogger cap = new CapturingLogger();
        FakeAuthority authority = new FakeAuthority();
        FakeWhitelist whitelist = new FakeWhitelist();
        AtomicBoolean enabled = new AtomicBoolean(true);
        Path exclusionsFile = tempDir.resolve(WhitelistAutoAddService.EXCLUSIONS_FILE_NAME);
        writeExclusions(exclusionsFile, Set.of(), 0L);
        WhitelistAutoAddService service =
                new WhitelistAutoAddService(
                        cap.logger,
                        tempDir.resolve(WhitelistAutoAddService.STATE_FILE_NAME),
                        enabled::get,
                        authority,
                        whitelist,
                        WhitelistAutoAddService.discordSrvHistoryPort(
                                () -> manager,
                                () -> "1.30.5",
                                () -> aof,
                                tempDir.resolve(WhitelistAutoAddService.BASELINE_FILE_NAME)),
                        WhitelistAutoAddService.fileExclusionsPort(exclusionsFile));
        assertTrue(service.seedObserved(WhitelistAutoAddService.linkedUuidsOf(manager)));
        assertTrue(service.establishLinkBaseline());

        UUID uuid = UUID.randomUUID();
        authority.link(uuid, DISCORD_ID);
        // Event-thread snapshot: DiscordSRV has not appended the new row yet.
        WhitelistAutoAddService.LinkEventSnapshot snapshot =
                new WhitelistAutoAddService.LinkEventSnapshot(
                        service.evaluateLinkHistory(uuid, DISCORD_ID),
                        authority.managerToken,
                        authority.currentGeneration);
        assertTrue(snapshot.history().isFirstLinkCandidate());

        // DiscordSRV then appends exactly the new pair row.
        Files.writeString(
                aof, DISCORD_ID + " " + uuid + "\n", java.nio.file.StandardOpenOption.APPEND);

        assertEquals(
                WhitelistAutoAddService.Outcome.GRANTED,
                service.onLinked(playerProxy(uuid), DISCORD_ID, snapshot));
        assertTrue(whitelist.members.contains(uuid));
        assertTrue(service.isAutoAdded(uuid));
    }

    /** Manager double whose reflective entry points fail with LinkageError (P3 regression). */
    @SuppressWarnings("unused")
    static final class LinkageThrowingManager {
        public String getDiscordId(UUID uuid) {
            throw new NoClassDefFoundError("simulated missing type");
        }

        public UUID getUuid(String discordId) {
            throw new LinkageError("simulated linkage failure");
        }

        public Map<String, UUID> getLinkedAccounts() {
            throw new NoClassDefFoundError("simulated missing type");
        }
    }

    @Test
    void reflectiveAdaptersKeepEmptyContractWhenManagerThrowsLinkageError() {
        LinkageThrowingManager manager = new LinkageThrowingManager();
        WhitelistAutoAddService.LinkAuthority authority =
                WhitelistAutoAddService.discordSrvAuthority(() -> manager, () -> true, () -> 3L);
        assertTrue(authority.discordIdOf(UUID.randomUUID()).isEmpty());
        assertTrue(authority.uuidOfDiscord(DISCORD_ID).isEmpty());
        assertTrue(WhitelistAutoAddService.linkedUuidsOf(manager).isEmpty());
    }

    // Manager double whose simple name matches the production append-only backend, so the
    // reflective production adapters can be exercised end to end.
    @SuppressWarnings("unused")
    static final class AppendOnlyFileAccountLinkManager {
        private final Map<String, UUID> accounts = new java.util.HashMap<>();

        public void putForTest(String discordId, UUID uuid) {
            accounts.put(discordId, uuid);
        }

        public String getDiscordId(UUID uuid) {
            for (Map.Entry<String, UUID> entry : accounts.entrySet()) {
                if (entry.getValue().equals(uuid)) {
                    return entry.getKey();
                }
            }
            return null;
        }

        public UUID getUuid(String discordId) {
            return accounts.get(discordId);
        }

        public Map<String, UUID> getLinkedAccounts() {
            return accounts;
        }
    }

    @Test
    void reflectiveProductionAdaptersWorkWithFakeManager(@TempDir Path tempDir) throws Exception {
        AppendOnlyFileAccountLinkManager manager = new AppendOnlyFileAccountLinkManager();
        UUID linked = UUID.randomUUID();
        manager.putForTest(DISCORD_ID, linked);

        WhitelistAutoAddService.LinkAuthority authority =
                WhitelistAutoAddService.discordSrvAuthority(() -> manager, () -> true, () -> 7L);
        assertEquals(Optional.of(DISCORD_ID), authority.discordIdOf(linked));
        assertEquals(Optional.of(linked), authority.uuidOfDiscord(DISCORD_ID));
        assertEquals(7L, authority.currentGeneration());
        assertTrue(authority.isCurrentManager(manager));
        assertFalse(authority.isCurrentManager(new Object()));
        assertEquals(Optional.of(Set.of(linked)), WhitelistAutoAddService.linkedUuidsOf(manager));
        assertTrue(WhitelistAutoAddService.linkedUuidsOf(null).isEmpty());

        Path aof = tempDir.resolve("accounts.aof");
        Files.writeString(aof, DISCORD_ID + " " + linked + "\n");
        Path baselineFile = tempDir.resolve(WhitelistAutoAddService.BASELINE_FILE_NAME);
        WhitelistAutoAddService.HistoryPort historyPort =
                WhitelistAutoAddService.discordSrvHistoryPort(
                        () -> manager, () -> "1.30.5", () -> aof, baselineFile);
        assertTrue(historyPort.establishBaseline());
        DiscordSrvLinkHistory.Result first =
                historyPort.evaluate(UUID.randomUUID(), OTHER_DISCORD_ID);
        assertEquals(DiscordSrvLinkHistory.Verdict.FIRST_LINK_CANDIDATE, first.verdict());
        DiscordSrvLinkHistory.Result linkedResult = historyPort.evaluate(linked, DISCORD_ID);
        assertEquals(DiscordSrvLinkHistory.Verdict.ALREADY_LINKED_HISTORY, linkedResult.verdict());
        assertEquals(1, linkedResult.pairLinkRows());
    }

    private record PendingCase(
            Fixture fixture,
            UUID uuid,
            WhitelistAutoAddService.LinkEventSnapshot snapshot) {}

    private PendingCase preparedPending(Path dir) throws Exception {
        Files.createDirectories(dir);
        Fixture f = newFixture(dir);
        UUID uuid = UUID.randomUUID();
        f.authority().link(uuid, DISCORD_ID);
        f.history().enqueue(firstLinkResult());
        WhitelistAutoAddService.LinkEventSnapshot snapshot = snapshot(f, uuid);
        assertEquals(
                WhitelistAutoAddService.Outcome.GRANTABLE,
                f.service().precheck(uuid, DISCORD_ID, snapshot));
        assertTrue(f.service().recordIntent(uuid));
        assertTrue(f.service().isPending(uuid));
        // Callers enqueue the stage-2 history result (persisted pair / unknown / ...) explicitly.
        return new PendingCase(f, uuid, snapshot);
    }

    private static void assertPendingBlocked(PendingCase pending) {
        Fixture f = pending.fixture();
        assertEquals(
                WhitelistAutoAddService.Outcome.PENDING_UNCONFIRMED,
                f.service().grantAfterIntent(pending.uuid(), DISCORD_ID, pending.snapshot()));
        assertTrue(f.whitelist().members.isEmpty());
        assertEquals(0, f.whitelist().setCalls);
        assertTrue(f.service().isPending(pending.uuid()));
        assertFalse(f.service().isAutoAdded(pending.uuid()));
    }
}
