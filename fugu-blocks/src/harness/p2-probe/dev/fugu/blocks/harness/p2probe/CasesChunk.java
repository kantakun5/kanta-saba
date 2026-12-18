package dev.fugu.blocks.harness.p2probe;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.api.blocks.CustomBlockService;
import dev.fugu.api.blocks.PlacedBlockSnapshot;
import dev.fugu.blocks.model.SubscriberSyncState;
import dev.fugu.blocks.sync.ChunkKey;
import dev.fugu.blocks.sync.ChunkSubscriberSession;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.sync.OutboundFrame;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Checks;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Live;
import dev.fugu.contracts.blocks.BlockWireMessages;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Bukkit;

/**
 * P2-N01 (live split/legacy chunk sync through the wire clients) and
 * P2-CONTRACT (non-destructive live-state confirmation), plan section 3
 * rows 10-11. The probe drives only the server side (ChunkSyncManager and
 * the router); the wire clients drive ACK/resync/reconnect from their side,
 * and this handler polls the public session state to advance.
 */
final class CasesChunk {

    private CasesChunk() {}

    private static String describe(ChunkSubscriberSession session) {
        if (session == null) {
            return "null";
        }
        return session.connectionEpoch() + "/" + session.subscriptionEpoch() + "/"
                + session.state() + "/seq=" + session.lastSentSeq()
                + "/gen=" + session.syncedChunkGen()
                + "/applied=" + session.appliedContentVersion()
                + "/split=" + session.isChunkSplitNegotiated();
    }

    private static ChunkSubscriberSession currentSession(ChunkSyncManager manager, String uuid,
            ChunkKey key) {
        ChunkSubscriberSession best = null;
        for (var session : manager.sessionsForViewer(uuid)) {
            if (key != null && !session.chunkKey().equals(key)) {
                continue;
            }
            if (best == null
                    || session.subscriptionEpoch() > best.subscriptionEpoch()
                    || (session.subscriptionEpoch() == best.subscriptionEpoch()
                            && session.connectionEpoch() > best.connectionEpoch())) {
                best = session;
            }
        }
        return best;
    }

    private static ChunkSubscriberSession currentSessionForChunk(ChunkSyncManager manager,
            String uuid, ChunkKey key, long excludedSubscriptionEpoch) {
        ChunkSubscriberSession best = null;
        for (var session : manager.sessionsForViewer(uuid)) {
            if (!session.chunkKey().equals(key)) {
                continue;
            }
            if (session.subscriptionEpoch() == excludedSubscriptionEpoch) {
                continue;
            }
            if (best == null || session.subscriptionEpoch() > best.subscriptionEpoch()) {
                best = session;
            }
        }
        return best;
    }

    private static List<String> describes(List<ChunkSubscriberSession> sessions) {
        List<String> out = new ArrayList<>();
        for (var session : sessions) {
            out.add(describe(session));
        }
        return out;
    }

    private static String frameKind(OutboundFrame frame) {
        if (frame instanceof OutboundFrame.SnapshotPart) {
            return "SnapshotPart";
        }
        if (frame instanceof OutboundFrame.LegacySnapshot) {
            return "LegacySnapshot";
        }
        if (frame instanceof OutboundFrame.ExtendedDelta) {
            return "ExtendedDelta";
        }
        if (frame instanceof OutboundFrame.LegacyDelta) {
            return "LegacyDelta";
        }
        return frame.getClass().getSimpleName();
    }

    static void p2N01ChunkSync(Live ctx, Checks checks) {
        ChunkSyncManager manager = ctx.chunkSyncManager;
        long startMs = System.currentTimeMillis();
        long overallDeadline = startMs + 88_000L;
        Set<Long> observedSplitEpochs = new LinkedHashSet<>();
        String splitUuid;
        String legacyUuid;
        try {
            splitUuid = ctx.playerUuid("fugubot1");
            legacyUuid = ctx.playerUuid("fugubot2");
        } catch (Throwable ex) {
            checks.failWithException("both_viewer_sessions_discovered", "resolve players", ex);
            return;
        }

        // Discover a chunk both viewers are subscribed to.
        ChunkKey chosen = null;
        List<ChunkSubscriberSession> splitSessions = List.of();
        List<ChunkSubscriberSession> legacySessions = List.of();
        long discoverDeadline = Math.min(overallDeadline, startMs + 25_000L);
        while (System.currentTimeMillis() < discoverDeadline && chosen == null) {
            splitSessions = manager.sessionsForViewer(splitUuid);
            legacySessions = manager.sessionsForViewer(legacyUuid);
            for (var session : splitSessions) {
                observedSplitEpochs.add(Long.valueOf(session.subscriptionEpoch()));
            }
            Set<ChunkKey> legacyKeys = new LinkedHashSet<>();
            for (var legacy : legacySessions) {
                legacyKeys.add(legacy.chunkKey());
            }
            // The wire client's headless first attempt targets the chunk of the
            // first chunk_snapshot_part frame it receives on connection 1,
            // which corresponds to the earliest split subscription epoch.
            // Choose the common chunk with the smallest split subscription
            // epoch (ties broken deterministically by chunk coordKey) so the
            // probe and wire client always converge on the same chunk.
            ChunkSubscriberSession bestCandidate = null;
            for (var session : splitSessions) {
                if (!legacyKeys.contains(session.chunkKey())) {
                    continue;
                }
                if (currentSession(manager, legacyUuid, session.chunkKey()) == null) {
                    continue;
                }
                if (bestCandidate == null
                        || session.subscriptionEpoch() < bestCandidate.subscriptionEpoch()
                        || (session.subscriptionEpoch() == bestCandidate.subscriptionEpoch()
                            && session.chunkKey().coordKey()
                                    .compareTo(bestCandidate.chunkKey().coordKey()) < 0)) {
                    bestCandidate = session;
                }
            }
            if (bestCandidate != null) {
                chosen = bestCandidate.chunkKey();
            }
            if (chosen == null) {
                sleepQuietly(100L);
            }
        }
        if (chosen == null) {
            checks.add("both_viewer_sessions_discovered", false, ProbeSupport.obs(
                    "splitUuid", splitUuid, "legacyUuid", legacyUuid,
                    "splitSessions", describes(splitSessions),
                    "legacySessions", describes(legacySessions),
                    "observedSplitEpochs", new ArrayList<>(observedSplitEpochs),
                    "elapsedMs", Long.valueOf(System.currentTimeMillis() - startMs)));
            return;
        }
        final ChunkKey key = chosen;
        var splitAtDiscovery = currentSession(manager, splitUuid, key);
        var legacyAtDiscovery = currentSession(manager, legacyUuid, key);
        long initialSplitEpoch = splitAtDiscovery == null ? -1L
                : splitAtDiscovery.subscriptionEpoch();
        checks.add("both_viewer_sessions_discovered",
                splitAtDiscovery != null && legacyAtDiscovery != null,
                ProbeSupport.obs("chunkKey", key.coordKey(), "splitUuid", splitUuid,
                        "legacyUuid", legacyUuid,
                        "splitSession", describe(splitAtDiscovery),
                        "legacySession", describe(legacyAtDiscovery),
                        "splitNegotiatedCaps",
                        String.valueOf(ctx.router.negotiatedCaps(splitUuid)),
                        "legacyNegotiatedCaps",
                        String.valueOf(ctx.router.negotiatedCaps(legacyUuid))));

        // (1) Legacy is ACTIVE without ACK-wait.
        long legacySeqAtStart = legacyAtDiscovery == null ? -1L
                : legacyAtDiscovery.lastSentSeq();
        checks.add("legacy_active_without_ack_wait",
                legacyAtDiscovery != null
                        && legacyAtDiscovery.state() == SubscriberSyncState.ACTIVE
                        && !legacyAtDiscovery.isChunkSplitNegotiated(),
                ProbeSupport.obs("legacySession", describe(legacyAtDiscovery),
                        "splitSession", describe(splitAtDiscovery)));

        // (2) While the real wire split subscription awaits its point-1 ACK,
        //     a delta attempt must be withheld and never queued. No synthetic
        //     probe subscription is accepted as a substitute.
        boolean withheldDone = false;
        Map<String, Object> withheldObserved = ProbeSupport.obs();
        try {
            long withholdDeadline = Math.min(overallDeadline, System.currentTimeMillis() + 10_000L);
            ChunkSubscriberSession awaiting = null;
            ChunkSubscriberSession lastSeen = null;
            while (System.currentTimeMillis() < withholdDeadline) {
                var current = currentSession(manager, splitUuid, key);
                if (current != null) {
                    lastSeen = current;
                    observedSplitEpochs.add(Long.valueOf(current.subscriptionEpoch()));
                    if (current.state() == SubscriberSyncState.AWAITING_RECOVERY_ACK) {
                        awaiting = current;
                        break;
                    }
                    if (current.state() == SubscriberSyncState.ACTIVE) {
                        break;
                    }
                }
                sleepQuietly(50L);
            }
            final int dummyX = key.chunkX() * 16 + 15;
            final int dummyY = 63;
            final int dummyZ = key.chunkZ() * 16 + 15;
            final String dummyDef = "p2-withheld-dummy";
            final long dummyRev = 1L;
            final int dummyState = 0;
            var dummy = new BlockWireMessages.DeltaEntry(
                    dummyX, dummyY, dummyZ, dummyDef, dummyRev, dummyState);
            if (awaiting != null) {
                long base = awaiting.appliedContentVersion() >= 0L
                        ? awaiting.appliedContentVersion() : 0L;
                var result = manager.sendDelta(awaiting.key(), List.of(dummy), base);
                withheldDone = !result.sent() && result.frames().isEmpty()
                        && awaiting.state() == SubscriberSyncState.AWAITING_RECOVERY_ACK;
                withheldObserved = ProbeSupport.obs(
                        "sessionSource", "wire_subscription",
                        "session", describe(awaiting),
                        "stateAfterAttempt", awaiting.state(),
                        "sent", Boolean.valueOf(result.sent()),
                        "frames", Long.valueOf(result.frames().size()),
                        "reason", result.reason(),
                        "wireSubscriptionEpoch", Long.valueOf(awaiting.subscriptionEpoch()),
                        "dummyBlockDefId", dummyDef,
                        "dummyX", Long.valueOf(dummyX),
                        "dummyY", Long.valueOf(dummyY),
                        "dummyZ", Long.valueOf(dummyZ),
                        "dummyRevision", Long.valueOf(dummyRev),
                        "dummyStateIndex", Long.valueOf(dummyState),
                        "withheldDummyCrossCheckedAgainstWireReport",
                        "P2EvidenceVerifier checks split-report receivedFrames[].changes for absence");
            } else {
                withheldObserved = ProbeSupport.obs(
                        "sessionSource", "wire_subscription",
                        "observedState", lastSeen == null ? "missing" : describe(lastSeen),
                        "error", "wire split session was not AWAITING_RECOVERY_ACK when probe reached stage 2");
            }
        } catch (Throwable ex) {
            withheldObserved = ProbeSupport.obs("exception", ProbeSupport.err(ex));
        }
        checks.add("split_awaiting_delta_withheld", withheldDone, withheldObserved);

        // (3) Wait for the wire split session to reach ACTIVE on its fresh seq.
        List<String> transitions = new ArrayList<>();
        String lastTransition = null;
        boolean splitActive = false;
        long splitSeqAtActive = -1L;
        long stage3Deadline = Math.min(overallDeadline, startMs + 40_000L);
        while (System.currentTimeMillis() < stage3Deadline) {
            var current = currentSession(manager, splitUuid, key);
            if (current != null) {
                observedSplitEpochs.add(Long.valueOf(current.subscriptionEpoch()));
                String marker = current.subscriptionEpoch() + ":" + current.state() + ":"
                        + current.lastSentSeq();
                if (!marker.equals(lastTransition)) {
                    lastTransition = marker;
                    if (transitions.size() < 24) {
                        transitions.add(marker);
                    }
                }
                if (current.subscriptionEpoch() == initialSplitEpoch
                        && current.state() == SubscriberSyncState.ACTIVE) {
                    splitActive = true;
                    splitSeqAtActive = current.lastSentSeq();
                    break;
                }
            }
            sleepQuietly(50L);
        }
        var splitNow = currentSession(manager, splitUuid, key);
        checks.add("split_resync_fresh_seq_then_active",
                splitActive && splitSeqAtActive >= 1L,
                ProbeSupport.obs("initialSubscriptionEpoch",
                                Long.valueOf(initialSplitEpoch),
                        "sessionNow", describe(splitNow),
                        "lastSentSeqAtActive", Long.valueOf(splitSeqAtActive),
                        "transitionsObserved", transitions,
                        "elapsedMs", Long.valueOf(System.currentTimeMillis() - startMs)));
        if (!splitActive) {
            return;
        }

        // (4) Point 2: server change + delta on the ACKed base, really sent (FBD1).
        long sharedGenBeforeDelta;
        long sharedVersionBeforeDelta;
        try {
            var sharedBefore = manager.requireSharedChunk(key);
            sharedGenBeforeDelta = sharedBefore.chunkGen();
            sharedVersionBeforeDelta = sharedBefore.contentVersion();
            var newBlock = chooseNewBlock(ctx, manager, key, sharedBefore);
            List<PlacedBlockSnapshot> newBlocks = new ArrayList<>(sharedBefore.blocks());
            newBlocks.add(newBlock);
            var sharedAfter = manager.applyServerChunkChange(key, newBlocks);
            var splitSession = currentSession(manager, splitUuid, key);
            var delta = manager.sendDelta(splitSession.key(),
                    List.of(new BlockWireMessages.DeltaEntry(newBlock.x(), newBlock.y(),
                            newBlock.z(), newBlock.blockDefId(), newBlock.revision(),
                            newBlock.stateIndex())),
                    sharedVersionBeforeDelta);
            List<String> frameDescs = new ArrayList<>();
            for (var frame : delta.frames()) {
                frameDescs.add(frameKind(frame) + ":seq=" + frame.seq() + ":gen="
                        + frame.chunkGen() + ":base="
                        + frame.record().baseContentVersion() + ":version="
                        + frame.record().contentVersion());
            }
            if (delta.sent()) {
                ctx.router.sendChunkFrames(splitUuid, delta.frames());
            }
            var legacyNow = currentSession(manager, legacyUuid, key);
            checks.add("point2_fresh_delta_sent_after_ack",
                    delta.sent() && delta.frames().size() == 1
                            && delta.frames().get(0) instanceof OutboundFrame.ExtendedDelta
                            && sharedAfter.contentVersion() == sharedVersionBeforeDelta + 1L,
                    ProbeSupport.obs("chunkGenBefore", Long.valueOf(sharedGenBeforeDelta),
                            "contentVersionBefore", Long.valueOf(sharedVersionBeforeDelta),
                            "contentVersionAfter", Long.valueOf(sharedAfter.contentVersion()),
                            "newBlockCoord", newBlock.x() + "," + newBlock.y() + "," + newBlock.z(),
                            "newBlockDefId", newBlock.blockDefId(),
                            "deltaSent", Boolean.valueOf(delta.sent()),
                            "deltaReason", delta.reason(), "frames", frameDescs,
                            "splitSession", describe(currentSession(manager, splitUuid, key)),
                            "legacySession", describe(legacyNow),
                            "legacySeqBeforeDelta", Long.valueOf(legacySeqAtStart)));
        } catch (Throwable ex) {
            checks.failWithException("point2_fresh_delta_sent_after_ack", "delta stage", ex);
            return;
        }

        // (5) Anchor-proved shared chunkGen propagation to both capabilities.
        long newChunkGen;
        long newChunkVersion = -1L;
        try {
            var sharedBefore = manager.requireSharedChunk(key);
            newChunkGen = sharedBefore.chunkGen() + 1L;
            newChunkVersion = sharedBefore.contentVersion() + 1L;
            long newVersion = newChunkVersion;
            var propagation = manager.applySharedChunkGenAfterAnchorProved(key, newChunkGen,
                    newVersion, sharedBefore.mirrorGen(), sharedBefore.blocks(),
                    System.currentTimeMillis());
            Map<String, Object> perViewer = ProbeSupport.obs();
            boolean splitOk = false;
            boolean legacyOk = false;
            for (var entry : propagation) {
                String viewer = entry.sessionKey().viewerUuid();
                List<String> kinds = new ArrayList<>();
                for (var frame : entry.frames()) {
                    kinds.add(frameKind(frame) + ":seq=" + frame.seq() + ":gen="
                            + frame.chunkGen());
                }
                ctx.router.sendChunkFrames(viewer, entry.frames());
                if (viewer.equals(splitUuid)) {
                    splitOk = entry.stateAfter() == SubscriberSyncState.AWAITING_RECOVERY_ACK
                            && !entry.frames().isEmpty()
                            && entry.frames().stream()
                                    .allMatch(f -> f instanceof OutboundFrame.SnapshotPart);
                    perViewer.put("splitStateAfter", entry.stateAfter());
                    perViewer.put("splitFrames", kinds);
                } else if (viewer.equals(legacyUuid)) {
                    legacyOk = entry.stateAfter() == SubscriberSyncState.ACTIVE
                            && !entry.frames().isEmpty()
                            && entry.frames().stream()
                                    .allMatch(f -> f instanceof OutboundFrame.LegacySnapshot);
                    perViewer.put("legacyStateAfter", entry.stateAfter());
                    perViewer.put("legacyFrames", kinds);
                }
            }
            Map<String, Object> observed = ProbeSupport.obs(
                    "chunkGenBefore", Long.valueOf(sharedBefore.chunkGen()),
                    "newChunkGen", Long.valueOf(newChunkGen),
                    "newContentVersion", Long.valueOf(newVersion),
                    "sharedChunkGenNow",
                    Long.valueOf(manager.requireSharedChunk(key).chunkGen()),
                    "splitSessionNow", describe(currentSession(manager, splitUuid, key)),
                    "legacySessionNow", describe(currentSession(manager, legacyUuid, key)));
            observed.putAll(perViewer);
            checks.add("shared_gen_propagation_split_awaiting_legacy_active",
                    splitOk && legacyOk, observed);
        } catch (Throwable ex) {
            checks.failWithException("shared_gen_propagation_split_awaiting_legacy_active",
                    "gen propagation", ex);
            return;
        }

        // (6a) Split ACKs the new generation and returns to ACTIVE.
        boolean newGenActive = false;
        long newGenSeqAtActive = -1L;
        long stage6Deadline = Math.min(overallDeadline, startMs + 62_000L);
        while (System.currentTimeMillis() < stage6Deadline) {
            var current = currentSession(manager, splitUuid, key);
            if (current != null) {
                observedSplitEpochs.add(Long.valueOf(current.subscriptionEpoch()));
                if (current.state() == SubscriberSyncState.ACTIVE
                        && current.syncedChunkGen() == newChunkGen) {
                    newGenActive = true;
                    newGenSeqAtActive = current.lastSentSeq();
                    break;
                }
            }
            sleepQuietly(50L);
        }
        checks.add("split_new_gen_ack_active", newGenActive, ProbeSupport.obs(
                "newChunkGen", Long.valueOf(newChunkGen),
                "newChunkVersion", Long.valueOf(newChunkVersion),
                "newGenSeqAtActive", Long.valueOf(newGenSeqAtActive),
                "splitSessionNow", describe(currentSession(manager, splitUuid, key)),
                "elapsedMs", Long.valueOf(System.currentTimeMillis() - startMs)));
        if (!newGenActive) {
            return;
        }

        // (6a-2) Old-generation chunkGen report: the server must branch to the
        // current generation's split full image (fresh seq) without comparing
        // the old seq to lastSentSeq and without suspending the subscriber;
        // the client ACKs that fresh snapshot and returns ACTIVE.
        boolean oldGenAwaitingObserved = false;
        boolean oldGenRecoveredActive = false;
        long oldGenFreshSeq = -1L;
        String oldGenAwaitingDesc = null;
        String oldGenRecoveredDesc = null;
        long oldGenDeadline = Math.min(overallDeadline, System.currentTimeMillis() + 15_000L);
        while (System.currentTimeMillis() < oldGenDeadline) {
            var current = currentSession(manager, splitUuid, key);
            if (current != null) {
                observedSplitEpochs.add(Long.valueOf(current.subscriptionEpoch()));
                if (current.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
                    break;
                }
                if (!oldGenAwaitingObserved) {
                    if (current.state() == SubscriberSyncState.AWAITING_RECOVERY_ACK
                            && current.syncedChunkGen() == newChunkGen
                            && current.lastSentSeq() > newGenSeqAtActive) {
                        oldGenAwaitingObserved = true;
                        oldGenFreshSeq = current.lastSentSeq();
                        oldGenAwaitingDesc = describe(current);
                    }
                } else if (current.state() == SubscriberSyncState.ACTIVE
                        && current.syncedChunkGen() == newChunkGen
                        && current.lastSentSeq() == oldGenFreshSeq
                        && current.appliedContentVersion() == newChunkVersion) {
                    oldGenRecoveredActive = true;
                    oldGenRecoveredDesc = describe(current);
                    break;
                }
            }
            sleepQuietly(25L);
        }
        checks.add("old_gen_resync_recovers_current_gen_active",
                oldGenAwaitingObserved && oldGenRecoveredActive,
                ProbeSupport.obs(
                        "newChunkGen", Long.valueOf(newChunkGen),
                        "newChunkVersion", Long.valueOf(newChunkVersion),
                        "newGenSeqAtActive", Long.valueOf(newGenSeqAtActive),
                        "oldGenAwaitingObserved", Boolean.valueOf(oldGenAwaitingObserved),
                        "oldGenFreshSeq", Long.valueOf(oldGenFreshSeq),
                        "oldGenRecoveredActive", Boolean.valueOf(oldGenRecoveredActive),
                        "awaitingSession", oldGenAwaitingDesc,
                        "recoveredSession", oldGenRecoveredDesc,
                        "splitSessionNow", describe(currentSession(manager, splitUuid, key)),
                        "sharedChunkGenNow",
                        Long.valueOf(manager.requireSharedChunk(key).chunkGen()),
                        "elapsedMs", Long.valueOf(System.currentTimeMillis() - startMs)));
        if (!oldGenRecoveredActive) {
            return;
        }

        // (6b) The client's future appliedSeq report suspends only split.
        var trackedSplit = currentSession(manager, splitUuid, key);
        boolean suspendedObserved = false;
        long stage6bDeadline = Math.min(overallDeadline, startMs + 80_000L);
        while (System.currentTimeMillis() < stage6bDeadline) {
            var current = currentSession(manager, splitUuid, key);
            if (current != null) {
                trackedSplit = current;
                observedSplitEpochs.add(Long.valueOf(current.subscriptionEpoch()));
                if (current.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
                    suspendedObserved = true;
                    break;
                }
            } else if (trackedSplit != null
                    && trackedSplit.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
                suspendedObserved = true;
                break;
            }
            sleepQuietly(25L);
        }
        var legacyAfterFuture = currentSession(manager, legacyUuid, key);
        long sharedGenAfterFuture = manager.requireSharedChunk(key).chunkGen();
        checks.add("future_applied_seq_suspends_split_only",
                suspendedObserved && sharedGenAfterFuture == newChunkGen
                        && legacyAfterFuture != null
                        && legacyAfterFuture.state() == SubscriberSyncState.ACTIVE,
                ProbeSupport.obs("splitSessionTracked", describe(trackedSplit),
                        "splitSessionNow", describe(currentSession(manager, splitUuid, key)),
                        "legacySessionNow", describe(legacyAfterFuture),
                        "sharedChunkGen", Long.valueOf(sharedGenAfterFuture),
                        "expectedChunkGen", Long.valueOf(newChunkGen),
                        "elapsedMs", Long.valueOf(System.currentTimeMillis() - startMs)));
        if (!suspendedObserved) {
            return;
        }

        // (7) Reconnect cycles: new epoch ACTIVE, baseMissing limit suspends
        //     it, a further new epoch returns to ACTIVE.
        ChunkSubscriberSession reconnect1 = null;
        boolean reconnect1Active = false;
        boolean reconnect1Suspended = false;
        boolean reconnect2Active = false;
        ChunkSubscriberSession reconnect2 = null;
        long stage7Deadline = overallDeadline;
        // Phase A: first reconnect session (new epoch) reaches ACTIVE.
        while (System.currentTimeMillis() < stage7Deadline && reconnect1 == null) {
            reconnect1 = currentSessionForChunk(manager, splitUuid, key, initialSplitEpoch);
            if (reconnect1 != null) {
                observedSplitEpochs.add(Long.valueOf(reconnect1.subscriptionEpoch()));
            } else {
                sleepQuietly(50L);
            }
        }
        if (reconnect1 != null) {
            while (System.currentTimeMillis() < stage7Deadline) {
                observedSplitEpochs.add(Long.valueOf(reconnect1.subscriptionEpoch()));
                if (reconnect1.state() == SubscriberSyncState.ACTIVE) {
                    reconnect1Active = true;
                    break;
                }
                if (reconnect1.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
                    reconnect1Suspended = true;
                    break;
                }
                var live = manager.session(reconnect1.key());
                if (live.isPresent()) {
                    reconnect1 = live.get();
                }
                sleepQuietly(25L);
            }
        }
        // Phase B: the same reconnect1 session exhausts baseMissing recovery.
        if (reconnect1 != null && reconnect1Active) {
            while (System.currentTimeMillis() < stage7Deadline) {
                if (reconnect1.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
                    reconnect1Suspended = true;
                    break;
                }
                var live = manager.session(reconnect1.key());
                if (live.isPresent()) {
                    reconnect1 = live.get();
                }
                sleepQuietly(25L);
            }
        }
        // Phase C: a further new subscription epoch returns to ACTIVE.
        if (reconnect1Suspended) {
            long reconnect1Epoch = reconnect1.subscriptionEpoch();
            while (System.currentTimeMillis() < stage7Deadline) {
                var candidate = currentSessionForChunk(manager, splitUuid, key, initialSplitEpoch);
                if (candidate != null
                        && candidate.subscriptionEpoch() != reconnect1Epoch) {
                    reconnect2 = candidate;
                    break;
                }
                if (candidate != null) {
                    observedSplitEpochs.add(Long.valueOf(candidate.subscriptionEpoch()));
                }
                sleepQuietly(50L);
            }
            if (reconnect2 != null) {
                while (System.currentTimeMillis() < stage7Deadline) {
                    observedSplitEpochs.add(Long.valueOf(reconnect2.subscriptionEpoch()));
                    if (reconnect2.state() == SubscriberSyncState.ACTIVE) {
                        reconnect2Active = true;
                        break;
                    }
                    var live = manager.session(reconnect2.key());
                    if (live.isPresent()) {
                        reconnect2 = live.get();
                    }
                    sleepQuietly(25L);
                }
            }
        }
        checks.add("resubscribe_base_missing_limit_then_active",
                reconnect1 != null && reconnect1Active && reconnect1Suspended
                        && reconnect2 != null && reconnect2Active,
                ProbeSupport.obs("initialSubscriptionEpoch", Long.valueOf(initialSplitEpoch),
                        "reconnect1Session", describe(reconnect1),
                        "reconnect1ActiveObserved", Boolean.valueOf(reconnect1Active),
                        "reconnect1SuspendedObserved", Boolean.valueOf(reconnect1Suspended),
                        "reconnect2Session", describe(reconnect2),
                        "reconnect2ActiveObserved", Boolean.valueOf(reconnect2Active),
                        "observedSplitEpochs", new ArrayList<>(observedSplitEpochs),
                        "legacySessionNow",
                        describe(currentSession(manager, legacyUuid, key)),
                        "sharedChunkGen",
                        Long.valueOf(manager.requireSharedChunk(key).chunkGen()),
                        "elapsedMs", Long.valueOf(System.currentTimeMillis() - startMs)));
    }

    private static PlacedBlockSnapshot chooseNewBlock(Live ctx, ChunkSyncManager manager,
            ChunkKey key, ChunkSyncManager.SharedChunk shared) {
        Set<String> occupied = new LinkedHashSet<>();
        String defId = "def1";
        long revision = 1L;
        String worldUuid = ctx.world().uuid();
        if (!shared.blocks().isEmpty()) {
            var first = shared.blocks().get(0);
            defId = first.blockDefId();
            revision = first.revision();
            worldUuid = first.worldUuid();
        }
        for (var block : shared.blocks()) {
            occupied.add(block.x() + "," + block.z());
        }
        for (int localX = 0; localX < 16; localX++) {
            for (int localZ = 0; localZ < 16; localZ++) {
                int x = key.chunkX() * 16 + localX;
                int z = key.chunkZ() * 16 + localZ;
                if (!occupied.contains(x + "," + z)) {
                    return new PlacedBlockSnapshot(worldUuid, key.worldKey(), key.chunkX(),
                            key.chunkZ(), shared.chunkGen(), x, 64, z, defId, revision,
                            "minecraft:stone", 0);
                }
            }
        }
        throw new IllegalStateException("no free cell in chunk " + key.coordKey());
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    // ----------------------------------------------------------- P2-CONTRACT

    static void p2Contract(Live ctx, Checks checks) {
        try {
            String runtimeState = String.valueOf(ctx.runtime.state());
            List<Object> passedRanks = new ArrayList<>();
            boolean chainPassed = false;
            long executedCount = -1L;
            Object firstFailureCode = null;
            var chain = ctx.runtime.chainResult();
            if (chain != null) {
                for (Integer rank : chain.passedRanks()) {
                    passedRanks.add(rank);
                }
                chainPassed = chain.passed();
                executedCount = chain.executed().size();
                if (chain.firstFailure() != null) {
                    firstFailureCode = chain.firstFailure().gateCode();
                }
            }
            checks.add("contract_runtime_running", "RUNNING".equals(runtimeState),
                    ProbeSupport.obs("runtimeState", runtimeState,
                            "gateState", ctx.runtime.gateState(),
                            "isRunning", Boolean.valueOf(ctx.runtime.isRunning())));
            checks.add("contract_gates_1_to_7_passed",
                    chainPassed && passedRanks.equals(List.of(1, 2, 3, 4, 5, 6, 7)),
                    ProbeSupport.obs("passedRanks", passedRanks,
                            "chainPassed", Boolean.valueOf(chainPassed),
                            "executedCount", Long.valueOf(executedCount),
                            "firstFailureGateCode", firstFailureCode));

            Object registration = ProbeSupport.callMain(ctx.probe, () -> {
                var services = Bukkit.getServicesManager();
                var serviceReg = services.getRegistration(CustomBlockService.class);
                var spiReg = services.getRegistration(CustomBlockMapQuerySpi.class);
                String providerPlugin = null;
                if (serviceReg != null && serviceReg.getPlugin() != null) {
                    providerPlugin = serviceReg.getPlugin().getName();
                }
                return new Object[] {Boolean.valueOf(serviceReg != null), providerPlugin,
                        Boolean.valueOf(spiReg != null)};
            });
            Object[] registrationValues = (Object[]) registration;
            boolean serviceRegistered = (Boolean) registrationValues[0];
            String providerPlugin = (String) registrationValues[1];
            boolean spiRegistered = (Boolean) registrationValues[2];
            checks.add("contract_custom_block_service_registered", serviceRegistered,
                    ProbeSupport.obs("serviceRegistered", Boolean.valueOf(serviceRegistered),
                            "providerPlugin", providerPlugin,
                            "customBlockServiceInitialized",
                            Boolean.valueOf(ctx.customBlockService.isInitialized()),
                            "snapshotAnchorSeq",
                            Long.valueOf(ctx.customBlockService.currentSnapshot().anchorSeq())));
            checks.add("contract_map_query_spi_unregistered",
                    !spiRegistered && !ctx.runtime.isMapQuerySpiRegistered(),
                    ProbeSupport.obs("mapQuerySpiServiceRegistered",
                                    Boolean.valueOf(spiRegistered),
                            "runtimeMapQuerySpiRegistered",
                            Boolean.valueOf(ctx.runtime.isMapQuerySpiRegistered()),
                            "mapQuerySpiConstant",
                            Boolean.valueOf(dev.fugu.blocks.world.ImmutableCustomBlockService
                                    .MAP_QUERY_SPI_REGISTERED)));
            checks.add("contract_custom_block_snapshot_initialized",
                    ctx.customBlockService.isInitialized(),
                    ProbeSupport.obs("initialized",
                            Boolean.valueOf(ctx.customBlockService.isInitialized()),
                            "anchorSeq",
                            Long.valueOf(ctx.customBlockService.currentSnapshot().anchorSeq()),
                            "definitionCount",
                            Long.valueOf(ctx.customBlockService.currentSnapshot()
                                    .definitionsById().size()),
                            "placedCellCount",
                            Long.valueOf(ctx.customBlockService.currentSnapshot()
                                    .placedByCell().size())));
        } catch (Throwable ex) {
            checks.failWithException("contract_runtime_running", "P2-CONTRACT stage", ex);
        }
    }
}
