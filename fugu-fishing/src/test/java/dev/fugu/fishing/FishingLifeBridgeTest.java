package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.LifeSkillService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class FishingLifeBridgeTest {

    private static final Logger LOGGER = Logger.getLogger("FishingLifeBridgeTest");

    private static final class FakeLifeSkillService implements LifeSkillService {
        int level = 1;
        RuntimeException levelFailure;
        Error levelLinkageFailure;
        RuntimeException recordFailure;
        Error recordLinkageFailure;
        LifeSkillService.ActivityRecordStatus recordStatus = LifeSkillService.ActivityRecordStatus.ACCEPTED;
        final List<LifeSkillService.LifeActivityEvent> events = new ArrayList<>();

        @Override
        public int getJobLevel(UUID playerId, LifeJobKey job) {
            if (levelLinkageFailure != null) {
                throw levelLinkageFailure;
            }
            if (levelFailure != null) {
                throw levelFailure;
            }
            return level;
        }

        @Override
        public LifeSkillService.ActivityRecordResult recordActivity(LifeSkillService.LifeActivityEvent event) {
            events.add(event);
            if (recordLinkageFailure != null) {
                throw recordLinkageFailure;
            }
            if (recordFailure != null) {
                throw recordFailure;
            }
            LifeSkillService.ActivityRecordStatus effective = recordStatus;
            String effectiveReason;
            if (effective == LifeSkillService.ActivityRecordStatus.ACCEPTED) {
                effectiveReason = "OK";
            } else if (effective == LifeSkillService.ActivityRecordStatus.DUPLICATE) {
                effectiveReason = "DUPLICATE";
            } else if (effective == LifeSkillService.ActivityRecordStatus.DUPLICATE_CROSS_SOURCE) {
                effectiveReason = "DUPLICATE_CROSS_SOURCE";
            } else {
                effectiveReason = "SOURCE_NOT_REGISTERED";
            }
            return new LifeSkillService.ActivityRecordResult(
                    effective, effectiveReason, event.parentId().canonicalString(), Map.of());
        }
    }

    private static FishingLifeBridge bridgeWith(LifeSkillService service) {
        return new FishingLifeBridge(() -> service, Runnable::run, LOGGER);
    }

    @Test
    void sellBonusBpsIsZeroWithoutProviderAndMapsLevels() {
        UUID player = UUID.randomUUID();
        FishingLifeBridge disconnected = new FishingLifeBridge(() -> null, Runnable::run, LOGGER);
        assertFalse(disconnected.isConnected());
        assertEquals(0, disconnected.sellBonusBps(player));
        assertEquals(0, disconnected.sellBonusBps(null));

        FakeLifeSkillService fake = new FakeLifeSkillService();
        FishingLifeBridge bridge = bridgeWith(fake);
        assertTrue(bridge.isConnected());

        fake.level = 1;
        assertEquals(500, bridge.sellBonusBps(player));
        fake.level = 50;
        assertEquals(1242, bridge.sellBonusBps(player));
        fake.level = 100;
        assertEquals(2000, bridge.sellBonusBps(player));
        fake.level = 150;
        assertEquals(2000, bridge.sellBonusBps(player));
        fake.level = 0;
        assertEquals(0, bridge.sellBonusBps(player));
        fake.level = -3;
        assertEquals(0, bridge.sellBonusBps(player));
        assertEquals(0, bridge.sellBonusBps(null));
    }

    @Test
    void sellBonusBpsSwallowsProviderFailures() {
        UUID player = UUID.randomUUID();
        FakeLifeSkillService fake = new FakeLifeSkillService();
        fake.levelFailure = new IllegalStateException("boom");
        assertEquals(0, bridgeWith(fake).sellBonusBps(player));

        fake.levelFailure = null;
        fake.levelLinkageFailure = new LinkageError("boom");
        assertEquals(0, bridgeWith(fake).sellBonusBps(player));

        FishingLifeBridge throwingSupplier =
                new FishingLifeBridge(
                        () -> {
                            throw new IllegalStateException("supplier boom");
                        },
                        Runnable::run,
                        LOGGER);
        assertFalse(throwingSupplier.isConnected());
        assertEquals(0, throwingSupplier.sellBonusBps(player));
    }

    @Test
    void actionKeysCoverAllRarities() {
        assertEquals("fish_species_common", FishingLifeBridge.actionKeyFor(FishRarity.COMMON));
        assertEquals("fish_species_uncommon", FishingLifeBridge.actionKeyFor(FishRarity.UNCOMMON));
        assertEquals("fish_species_rare", FishingLifeBridge.actionKeyFor(FishRarity.RARE));
        assertEquals("fish_species_epic", FishingLifeBridge.actionKeyFor(FishRarity.EPIC));
        assertEquals("fish_species_legendary", FishingLifeBridge.actionKeyFor(FishRarity.LEGENDARY));
        assertThrows(IllegalArgumentException.class, () -> FishingLifeBridge.actionKeyFor(null));
    }

    @Test
    void recordCustomCatchBuildsCanonicalEvent() throws Exception {
        FakeLifeSkillService fake = new FakeLifeSkillService();
        FishingLifeBridge bridge = bridgeWith(fake);
        UUID player = UUID.fromString("12121212-1212-1212-1212-121212121212");
        UUID castId = UUID.fromString("34343434-3434-3434-3434-343434343434");
        Instant completedAt = Instant.parse("2026-12-19T03:00:00Z");

        bridge.recordCustomCatch(player, castId, "kuromaguro", FishRarity.RARE, completedAt);

        assertEquals(1, fake.events.size());
        LifeSkillService.LifeActivityEvent event = fake.events.get(0);
        assertEquals("fugu_fishing", event.sourceId());
        assertEquals("fish:" + player + ":" + castId, event.operationId());
        assertEquals(
                new LifeSkillService.CanonicalParentId("fishing", "cast", List.of(castId.toString())),
                event.parentId());
        assertEquals("fishing", event.parentId().domain());
        assertEquals("cast", event.parentId().entityKind());
        assertEquals(List.of(castId.toString()), event.parentId().components());
        assertEquals(
                Set.of(
                        LifeSkillService.RewardBranch.COIN_PAYOUT,
                        LifeSkillService.RewardBranch.JOB_XP,
                        LifeSkillService.RewardBranch.QUEST_PROGRESS),
                event.requestedBranches());
        assertFalse(event.requestedBranches().contains(LifeSkillService.RewardBranch.RUNE_XP));
        assertEquals(EnumSet.of(
                        LifeSkillService.RewardBranch.COIN_PAYOUT,
                        LifeSkillService.RewardBranch.JOB_XP,
                        LifeSkillService.RewardBranch.QUEST_PROGRESS),
                event.requestedBranches());
        assertEquals(player, event.playerId());
        assertEquals(LifeSkillService.LifeJobKey.ANGLER, event.job());
        assertEquals("fish_species_rare", event.actionKey());
        assertEquals(1, event.count());
        assertEquals(completedAt, event.completedAt());
        assertEquals(1, event.evidenceVersion());

        String material = "fishing:catch:v1:" + player + ":kuromaguro:" + FishRarity.RARE.name() + ":" + castId;
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
        StringBuilder expected = new StringBuilder(64);
        for (byte b : digest) {
            expected.append(String.format("%02x", b));
        }
        assertEquals(expected.toString(), event.evidenceDigest());
        assertEquals(64, event.evidenceDigest().length());
        assertTrue(event.evidenceDigest().matches("[0-9a-f]{64}"));

        // Deterministic: recording the same cast again yields the same digest.
        bridge.recordCustomCatch(player, castId, "kuromaguro", FishRarity.RARE, completedAt);
        assertEquals(2, fake.events.size());
        assertEquals(event.evidenceDigest(), fake.events.get(1).evidenceDigest());
        assertEquals(event.operationId(), fake.events.get(1).operationId());
    }

    @Test
    void recordCustomCatchDefersRecordActivityUntilQueuedTaskRuns() {
        FakeLifeSkillService fake = new FakeLifeSkillService();
        List<Runnable> queue = new ArrayList<>();
        FishingLifeBridge bridge = new FishingLifeBridge(() -> fake, queue::add, LOGGER);
        UUID player = UUID.randomUUID();
        UUID castId = UUID.randomUUID();

        bridge.recordCustomCatch(player, castId, "funa", FishRarity.COMMON, Instant.now());

        assertEquals(1, queue.size());
        assertEquals(0, fake.events.size());

        queue.get(0).run();

        assertEquals(1, fake.events.size());
    }

    @Test
    void recordCustomCatchIsNoOpForNullArguments() {
        FakeLifeSkillService fake = new FakeLifeSkillService();
        FishingLifeBridge bridge = bridgeWith(fake);
        UUID player = UUID.randomUUID();
        UUID castId = UUID.randomUUID();
        Instant now = Instant.now();

        bridge.recordCustomCatch(null, castId, "funa", FishRarity.COMMON, now);
        bridge.recordCustomCatch(player, null, "funa", FishRarity.COMMON, now);
        bridge.recordCustomCatch(player, castId, null, FishRarity.COMMON, now);
        bridge.recordCustomCatch(player, castId, "funa", null, now);
        bridge.recordCustomCatch(player, castId, "funa", FishRarity.COMMON, null);

        assertEquals(0, fake.events.size());
    }

    @Test
    void recordCustomCatchSwallowsProviderAndRunnerFailures() {
        UUID player = UUID.randomUUID();
        UUID castId = UUID.randomUUID();
        Instant now = Instant.now();

        FakeLifeSkillService throwing = new FakeLifeSkillService();
        throwing.recordFailure = new IllegalStateException("db down");
        assertDoesNotThrow(
                () -> bridgeWith(throwing).recordCustomCatch(player, castId, "funa", FishRarity.COMMON, now));

        FakeLifeSkillService linkageThrowing = new FakeLifeSkillService();
        linkageThrowing.recordLinkageFailure = new LinkageError("linkage down");
        assertDoesNotThrow(
                () -> bridgeWith(linkageThrowing).recordCustomCatch(player, castId, "funa", FishRarity.COMMON, now));

        FakeLifeSkillService rejected = new FakeLifeSkillService();
        rejected.recordStatus = LifeSkillService.ActivityRecordStatus.REJECTED;
        assertDoesNotThrow(
                () -> bridgeWith(rejected).recordCustomCatch(player, castId, "funa", FishRarity.COMMON, now));
        assertEquals(1, rejected.events.size());

        FishingLifeBridge runnerThrowing =
                new FishingLifeBridge(
                        () -> rejected,
                        task -> {
                            throw new IllegalStateException("runner down");
                        },
                        LOGGER);
        assertDoesNotThrow(
                () -> runnerThrowing.recordCustomCatch(player, castId, "funa", FishRarity.COMMON, now));

        FishingLifeBridge noProvider = new FishingLifeBridge(() -> null, Runnable::run, LOGGER);
        assertDoesNotThrow(
                () -> noProvider.recordCustomCatch(player, castId, "funa", FishRarity.COMMON, now));
    }
}
