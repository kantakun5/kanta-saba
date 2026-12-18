package dev.fugu.blocks.harness.p3probe;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.api.blocks.CustomBlockService;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.harness.p3probe.P3Support.Checks;
import dev.fugu.blocks.harness.p3probe.P3Support.Live;
import dev.fugu.blocks.order.OrderRejectedException;
import dev.fugu.contracts.blocks.BlockTextureTokenFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;

/**
 * P3-ADMIN-DELETE-BLOCKED / P3-DELETE-ADMIN / P3-TOKEN-OBSERVE /
 * P3-TOMBSTONE-BREAK / P3-FINAL. Token values are never written to any
 * result, log or state file: only lengths, expiry and verification verdicts
 * are recorded.
 */
final class P3CasesAdmin {

    private P3CasesAdmin() {}

    // ---------------------------------------------- P3-ADMIN-DELETE-BLOCKED

    static Map<String, Object> p3AdminDeleteBlocked(Live ctx, Checks checks, String label) {
        String def1Id;
        Map<String, Object> defBefore;
        List<Map<String, Object>> placedBefore;
        Map<String, Object> walBefore = P3Support.walFacts(ctx);
        Long checkpointBefore;
        try {
            var facts = P3Support.mergeDbDefsIntoState(ctx);
            def1Id = facts.def1Id();
            defBefore = P3Support.defRow(ctx, def1Id);
            placedBefore = def1Id == null ? List.of() : P3Support.placedRowsForDef(ctx, def1Id);
            checkpointBefore = P3Support.qLongObj(ctx,
                    "SELECT MAX(anchor_seq) FROM integrity_checkpoints");
        } catch (Throwable ex) {
            checks.failWithException("admin_blocked_rejected", "before snapshot", ex);
            return P3Support.afterImage(ctx, label, Map.of());
        }
        Long revisionBefore = defBefore == null ? null
                : P3Support.asLong(defBefore.get("revision"));
        Throwable failure = null;
        String failureCode = null;
        String failureDetail = null;
        try {
            ctx.studioPort.adminTombstone(P3Support.ADMIN_UUID, def1Id, 5L, "p3-admin-blocked");
        } catch (Throwable ex) {
            failure = ex;
            if (ex instanceof OrderRejectedException rejected) {
                failureCode = rejected.errorCode() == null ? null : rejected.errorCode().name();
                failureDetail = rejected.detail();
            }
        }
        Map<String, Object> defAfter = null;
        List<Map<String, Object>> placedAfter = List.of();
        Long checkpointAfter = null;
        try {
            defAfter = P3Support.defRow(ctx, def1Id);
            placedAfter = def1Id == null ? List.of() : P3Support.placedRowsForDef(ctx, def1Id);
            checkpointAfter = P3Support.qLongObj(ctx,
                    "SELECT MAX(anchor_seq) FROM integrity_checkpoints");
        } catch (Throwable ex) {
            checks.failWithException("admin_blocked_def_unchanged", "after snapshot", ex);
        }
        Map<String, Object> walAfter = P3Support.walFacts(ctx);

        checks.add("admin_blocked_rejected", failure != null, P3Support.obs(
                "def1Id", def1Id, "adminUuid", P3Support.ADMIN_UUID,
                "expectedRevision", Long.valueOf(5L),
                "exceptionClass", failure == null ? null : failure.getClass().getName(),
                "errorCode", failureCode, "detail", failureDetail,
                "exception", failure == null ? null : P3Support.err(failure)));

        boolean defUnchanged = defAfter != null
                && "ACTIVE".equals(defAfter.get("lifecycle_state"))
                && Objects.equals(P3Support.asLong(defAfter.get("revision")), revisionBefore)
                && defAfter.get("deleted_actor_kind") == null
                && defAfter.get("deleted_boundary_id") == null;
        checks.add("admin_blocked_def_unchanged", defUnchanged, P3Support.obs(
                "lifecycleBefore", defBefore == null ? null : defBefore.get("lifecycle_state"),
                "lifecycleAfter", defAfter == null ? null : defAfter.get("lifecycle_state"),
                "revisionBefore", revisionBefore,
                "revisionAfter", defAfter == null ? null : defAfter.get("revision"),
                "deletedActorKindAfter", defAfter == null ? null
                        : defAfter.get("deleted_actor_kind")));

        boolean placedUnchanged = Objects.equals(placedBefore, placedAfter);
        checks.add("admin_blocked_placed_unchanged", placedUnchanged, P3Support.obs(
                "placedRowsBefore", Long.valueOf(placedBefore.size()),
                "placedRowsAfter", Long.valueOf(placedAfter.size()),
                "placedRows", placedAfter));

        // Production truth: a six-condition ABORT still anchors a PRE + ABORTED
        // pair for del:<def>:<rev>:p3-admin-blocked (the definition/placements
        // are untouched, but two checkpoint/WAL rows are appended). The check
        // therefore pins that exact aborted pair instead of a frozen sequence.
        String boundary = "del:" + def1Id + ":" + revisionBefore + ":p3-admin-blocked";
        Map<String, Object> pair = null;
        try {
            pair = P3Support.checkpointPair(ctx, boundary);
        } catch (Exception ex) {
            pair = P3Support.obs("boundaryId", boundary, "error", P3Support.err(ex));
        }
        boolean pairOk = pair != null && Boolean.TRUE.equals(pair.get("pre"))
                && "ABORTED".equals(pair.get("committedOutcome"));
        checks.add("admin_blocked_checkpoint_aborted_pair", pairOk, P3Support.obs(
                "boundaryId", boundary, "checkpointPair", pair,
                "checkpointMaxBefore", checkpointBefore, "checkpointMaxAfter", checkpointAfter));
        boolean walOk = P3Support.walFactsValid(walBefore) && P3Support.walFactsValid(walAfter)
                && checkpointBefore != null && checkpointAfter != null
                && checkpointAfter.longValue() == checkpointBefore.longValue() + 2L
                && P3Support.num(walAfter, "walLastSeq", -1L)
                        == P3Support.num(walBefore, "walLastSeq", -1L) + 2L
                && P3Support.num(walAfter, "walLines", -1L)
                        == P3Support.num(walBefore, "walLines", -1L) + 2L;
        checks.add("admin_blocked_wal_aborted_pair", walOk, P3Support.obs(
                "walLastSeqBefore", walBefore.get("walLastSeq"),
                "walLastSeqAfter", walAfter.get("walLastSeq"),
                "walLinesBefore", walBefore.get("walLines"),
                "walLinesAfter", walAfter.get("walLines"),
                "note", "PRE+ABORTED anchor pair appended; committed definition state unchanged"));
        return P3Support.afterImage(ctx, label, Map.of());
    }

    // ----------------------------------------------------- P3-DELETE-ADMIN

    static Map<String, Object> p3DeleteAdmin(Live ctx, Checks checks, String label) {
        String def2Id;
        Map<String, Object> defBefore;
        Map<String, Object> walBefore = P3Support.walFacts(ctx);
        try {
            var facts = P3Support.mergeDbDefsIntoState(ctx);
            def2Id = facts.def2Id();
            defBefore = P3Support.defRow(ctx, def2Id);
        } catch (Throwable ex) {
            checks.failWithException("admin_delete_succeeded", "before snapshot", ex);
            return P3Support.afterImage(ctx, label, Map.of());
        }
        Long revisionBefore = defBefore == null ? null
                : P3Support.asLong(defBefore.get("revision"));
        String receipt = null;
        Throwable failure = null;
        try {
            receipt = ctx.studioPort.adminTombstone(
                    P3Support.ADMIN_UUID, def2Id, 0L, "p3-admin-del");
        } catch (Throwable ex) {
            failure = ex;
        }
        checks.add("admin_delete_succeeded", failure == null, P3Support.obs(
                "def2Id", def2Id, "adminUuid", P3Support.ADMIN_UUID,
                "receipt", receipt, "exception",
                failure == null ? null : P3Support.err(failure)));
        Map<String, Object> defAfter = null;
        List<Map<String, Object>> placed = List.of();
        try {
            defAfter = P3Support.defRow(ctx, def2Id);
            placed = def2Id == null ? List.of() : P3Support.placedRowsForDef(ctx, def2Id);
        } catch (Throwable ex) {
            checks.failWithException("admin_delete_def_state", "after snapshot", ex);
        }
        String boundaryAfter = defAfter == null ? null
                : P3Support.asString(defAfter.get("deleted_boundary_id"));
        boolean defOk = defAfter != null
                && "DELETED_TOMBSTONE".equals(defAfter.get("lifecycle_state"))
                && Objects.equals(P3Support.asLong(defAfter.get("revision")), Long.valueOf(1L))
                && Objects.equals(defAfter.get("deleted_actor_kind"), "ADMIN")
                && boundaryAfter != null
                && boundaryAfter.startsWith("del:" + def2Id + ":0:");
        checks.add("admin_delete_def_state", defOk, P3Support.obs(
                "def2Id", def2Id, "revisionBefore", revisionBefore,
                "lifecycleAfter", defAfter == null ? null : defAfter.get("lifecycle_state"),
                "revisionAfter", defAfter == null ? null : defAfter.get("revision"),
                "deletedActorKind", defAfter == null ? null
                        : defAfter.get("deleted_actor_kind"),
                "deletedBoundaryId", boundaryAfter));
        boolean allPending = !placed.isEmpty() && placed.stream()
                .allMatch(row -> "TOMBSTONE_PENDING".equals(row.get("cell_state")));
        checks.add("admin_delete_placed_pending", allPending, P3Support.obs(
                "placedRows", placed,
                "pendingCount", Long.valueOf(placed.stream()
                        .filter(r -> "TOMBSTONE_PENDING".equals(r.get("cell_state"))).count())));
        Map<String, Object> pair = null;
        try {
            pair = P3Support.checkpointPair(ctx, boundaryAfter);
        } catch (Exception ex) {
            pair = P3Support.obs("boundaryId", boundaryAfter, "error", P3Support.err(ex));
        }
        boolean pairOk = pair != null && Boolean.TRUE.equals(pair.get("pre"))
                && "COMMITTED".equals(pair.get("committedOutcome"));
        checks.add("admin_delete_checkpoint_pair", pairOk,
                pair == null ? P3Support.obs("boundaryId", boundaryAfter) : pair);
        Map<String, Object> walAfter = P3Support.walFacts(ctx);
        checks.add("admin_delete_wal_advanced",
                P3Support.walFactsValid(walBefore) && P3Support.walFactsValid(walAfter)
                        && P3Support.num(walAfter, "walLastSeq", -1L)
                        > P3Support.num(walBefore, "walLastSeq", -1L),
                P3Support.obs("walLastSeqBefore", walBefore.get("walLastSeq"),
                        "walLastSeqAfter", walAfter.get("walLastSeq")));
        return P3Support.afterImage(ctx, label, Map.of());
    }

    // ---------------------------------------------------- P3-TOKEN-OBSERVE

    static Map<String, Object> p3TokenObserve(Live ctx, Checks checks, String label) {
        String botUuid = P3Support.fugubotUuid();
        String sha = null;
        String def1Id = null;
        try {
            Map<String, Object> state = P3Support.loadSharedState(P3Support.probeDir());
            String stateSha = P3Support.stateString(state, "sha1");
            var facts = P3Support.resolveDefFacts(ctx, state);
            def1Id = facts.def1Id();
            sha = facts.sha1();
            if (stateSha == null || stateSha.isBlank() || sha != null && !stateSha.equals(sha)) {
                if (sha != null) {
                    Map<String, Object> updates = new LinkedHashMap<>();
                    updates.put("sha1", sha);
                    if (def1Id != null) {
                        updates.put("def1Id", def1Id);
                    }
                    if (facts.def1Revision() != null) {
                        updates.put("def1Revision", facts.def1Revision());
                    }
                    P3Support.mergeSharedState(P3Support.probeDir(), updates);
                }
            } else {
                sha = stateSha;
            }
        } catch (Throwable ex) {
            checks.failWithException("token_snapshot_present", "resolve def1 sha", ex);
            return P3Support.afterImage(ctx, label, Map.of());
        }
        var eligibility = ctx.tokenEligibilityPort;
        Optional<BlockTextureTokenService.WorldSnapshot> first = Optional.empty();
        Optional<BlockTextureTokenService.WorldSnapshot> second = Optional.empty();
        try {
            first = eligibility.worldSnapshot(botUuid, sha);
            second = eligibility.worldSnapshot(botUuid, sha);
        } catch (Throwable ex) {
            checks.failWithException("token_snapshot_present", "worldSnapshot x2", ex);
        }
        boolean present = first.isPresent() && second.isPresent()
                && !first.get().unknown() && !second.get().unknown();
        Set<String> grounds1 = new TreeSet<>();
        Set<String> grounds2 = new TreeSet<>();
        if (first.isPresent()) {
            first.get().grounds().forEach(g -> grounds1.add(g.name()));
        }
        if (second.isPresent()) {
            second.get().grounds().forEach(g -> grounds2.add(g.name()));
        }
        boolean stable = present
                && first.get().projectionGen() == second.get().projectionGen()
                && first.get().connectionEpoch() == second.get().connectionEpoch()
                && first.get().subscriptionEpoch() == second.get().subscriptionEpoch();
        checks.add("token_snapshot_present", present, P3Support.obs(
                "def1Id", def1Id, "sha1", sha, "playerUuid", botUuid,
                "firstPresent", Boolean.valueOf(first.isPresent()),
                "secondPresent", Boolean.valueOf(second.isPresent())));
        checks.add("token_projection_stable", stable, P3Support.obs(
                "projectionGen", first.isPresent()
                        ? Long.valueOf(first.get().projectionGen()) : null,
                "projectionGen2", second.isPresent()
                        ? Long.valueOf(second.get().projectionGen()) : null,
                "connectionEpoch", first.isPresent()
                        ? Long.valueOf(first.get().connectionEpoch()) : null,
                "subscriptionEpoch", first.isPresent()
                        ? Long.valueOf(first.get().subscriptionEpoch()) : null));
        boolean groundsOk = present && grounds1.contains("SUBSCRIBER")
                && grounds1.contains("CREATOR") && !grounds1.contains("PUBLIC_CATALOG");
        checks.add("token_grounds_subscriber_creator", groundsOk, P3Support.obs(
                "grounds", new ArrayList<>(grounds1), "grounds2", new ArrayList<>(grounds2)));

        // Issuance x2 (token values stay in memory only).
        BlockTextureTokenService service = null;
        BlockTextureTokenService.IssueResult issue1 = null;
        BlockTextureTokenService.IssueResult issue2 = null;
        try {
            service = new BlockTextureTokenService(ctx.config.textureTokenMasterSecret(),
                    ctx.config.deploymentId(), eligibility,
                    () -> System.currentTimeMillis() / 1000L);
            issue1 = service.issueWorld(botUuid, sha);
            issue2 = service.issueWorld(botUuid, sha);
        } catch (Throwable ex) {
            checks.failWithException("token_issue_world_twice", "issueWorld x2", ex);
        }
        boolean issuedTwice = issue1 != null && issue2 != null
                && issue1.issued() && issue2.issued();
        checks.add("token_issue_world_twice", issuedTwice, P3Support.obs(
                "issued1", Boolean.valueOf(issue1 != null && issue1.issued()),
                "issued2", Boolean.valueOf(issue2 != null && issue2.issued()),
                "rejection1", issue1 == null ? null : issue1.rejection(),
                "rejection2", issue2 == null ? null : issue2.rejection()));
        Set<String> issueGrounds1 = new TreeSet<>();
        Set<String> issueGrounds2 = new TreeSet<>();
        if (issue1 != null && issue1.grounds() != null) {
            issue1.grounds().forEach(g -> issueGrounds1.add(g.name()));
        }
        if (issue2 != null && issue2.grounds() != null) {
            issue2.grounds().forEach(g -> issueGrounds2.add(g.name()));
        }
        checks.add("token_grounds_match_snapshot",
                issuedTwice && issueGrounds1.equals(grounds1) && issueGrounds2.equals(grounds2),
                P3Support.obs("issueGrounds1", new ArrayList<>(issueGrounds1),
                        "issueGrounds2", new ArrayList<>(issueGrounds2),
                        "snapshotGrounds", new ArrayList<>(grounds1)));
        long length1 = issue1 == null || issue1.token() == null ? -1L
                : issue1.token().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        long length2 = issue2 == null || issue2.token() == null ? -1L
                : issue2.token().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        checks.add("token_length_within_cap", issuedTwice && length1 >= 0L && length1 <= 640L
                        && length2 >= 0L && length2 <= 640L,
                P3Support.obs("tokenLength1", Long.valueOf(length1),
                        "tokenLength2", Long.valueOf(length2),
                        "expiresEpochSec1", issue1 == null ? null
                                : Long.valueOf(issue1.expiresEpochSec())));
        boolean verifyOk = false;
        long verifyExp = -1L;
        String verifyError = null;
        try {
            if (issuedTwice) {
                long now = System.currentTimeMillis() / 1000L;
                var verified1 = BlockTextureTokenFormat.verify(
                        ctx.config.textureTokenMasterSecret(), issue1.token(),
                        ctx.config.deploymentId(), BlockTextureTokenFormat.SCOPE_WORLD, "", sha, now);
                var verified2 = BlockTextureTokenFormat.verify(
                        ctx.config.textureTokenMasterSecret(), issue2.token(),
                        ctx.config.deploymentId(), BlockTextureTokenFormat.SCOPE_WORLD, "", sha, now);
                verifyOk = verified1.ok() && verified2.ok();
                if (verified1.claims().isPresent()) {
                    verifyExp = verified1.claims().get().exp();
                }
                verifyError = verified1.ok() ? null : verified1.error().orElse("unknown");
            }
        } catch (Throwable ex) {
            verifyError = P3Support.err(ex);
        }
        checks.add("token_verify_valid", verifyOk && verifyExp > 0L, P3Support.obs(
                "verified", Boolean.valueOf(verifyOk), "exp", Long.valueOf(verifyExp),
                "error", verifyError, "scope", BlockTextureTokenFormat.SCOPE_WORLD));
        return P3Support.afterImage(ctx, label, Map.of());
    }

    // -------------------------------------------------- P3-TOMBSTONE-BREAK

    private static final class BreakResult {
        String error;
        boolean cancelled;
        String typeBefore;
        String typeAfterImmediate;
    }

    private static int[] placementCoordsByName(Live ctx, String placementName) {
        Map<String, Object> placements =
                P3Support.placementsFromState(P3Support.loadSharedState(P3Support.probeDir()));
        Object value = placements.get(placementName);
        if (value instanceof Map<?, ?> placement) {
            Object px = placement.get("x");
            Object py = placement.get("y");
            Object pz = placement.get("z");
            if (px instanceof Number && py instanceof Number && pz instanceof Number) {
                return new int[] {((Number) px).intValue(), ((Number) py).intValue(),
                        ((Number) pz).intValue()};
            }
        }
        return null;
    }

    private static int[] tombstoneCoords(Live ctx, String placementName, String defId) {
        Map<String, Object> placements =
                P3Support.placementsFromState(P3Support.loadSharedState(P3Support.probeDir()));
        Object value = placements.get(placementName);
        if (value instanceof Map<?, ?> placement) {
            Object px = placement.get("x");
            Object py = placement.get("y");
            Object pz = placement.get("z");
            if (px instanceof Number && py instanceof Number && pz instanceof Number) {
                return new int[] {((Number) px).intValue(), ((Number) py).intValue(),
                        ((Number) pz).intValue()};
            }
        }
        try {
            List<Map<String, Object>> rows = P3Support.placedRowsForDef(ctx, defId);
            if (!rows.isEmpty()) {
                Map<String, Object> first = rows.get(0);
                return new int[] {((Number) first.get("x")).intValue(),
                        ((Number) first.get("y")).intValue(),
                        ((Number) first.get("z")).intValue()};
            }
        } catch (Exception ignored) {
            // Missing coords are reported by the caller check.
        }
        return null;
    }

    static Map<String, Object> p3TombstoneBreak(Live ctx, Checks checks, String label) {
        String def1Id;
        String def2Id;
        try {
            var facts = P3Support.mergeDbDefsIntoState(ctx);
            def1Id = facts.def1Id();
            def2Id = facts.def2Id();
        } catch (Throwable ex) {
            checks.failWithException("tombstone_a1_event_cancelled", "resolve defs", ex);
            return P3Support.afterImage(ctx, label, Map.of());
        }
        int[] a1 = tombstoneCoords(ctx, "A1", def1Id);
        int[] b1 = tombstoneCoords(ctx, "B1", def2Id);
        int[] a3 = placementCoordsByName(ctx, "A3");
        int[] b2 = placementCoordsByName(ctx, "B2");
        if (a1 == null || b1 == null) {
            checks.add("tombstone_a1_event_cancelled", false, P3Support.obs(
                    "stage", "tombstone coords missing",
                    "a1", a1 == null ? null : a1[0] + "," + a1[1] + "," + a1[2],
                    "b1", b1 == null ? null : b1[0] + "," + b1[1] + "," + b1[2]));
            return P3Support.afterImage(ctx, label, Map.of());
        }
        String worldUuid = ctx.world().uuid();
        tombstoneOne(ctx, checks, "a1", a1, def1Id, worldUuid);
        tombstoneOne(ctx, checks, "b1", b1, def2Id, worldUuid);

        boolean remainingPending = true;
        List<Object> remaining = new ArrayList<>();
        try {
            // After A1/B1 stones, every surviving placed row of both deleted
            // defs (A3 for def1, B2 for def2) must stay TOMBSTONE_PENDING.
            for (String defId : new String[] {def1Id, def2Id}) {
                List<Map<String, Object>> rows = P3Support.placedRowsForDef(ctx, defId);
                if (rows.isEmpty()) {
                    remainingPending = false;
                }
                for (Map<String, Object> row : rows) {
                    remaining.add(P3Support.obs("defId", defId,
                            "coords", row.get("x") + "," + row.get("y") + "," + row.get("z"),
                            "state", row.get("cell_state"),
                            "placementId", row.get("placement_id")));
                    if (!"TOMBSTONE_PENDING".equals(row.get("cell_state"))) {
                        remainingPending = false;
                    }
                }
            }
        } catch (Throwable ex) {
            remainingPending = false;
            remaining.add(P3Support.obs("exception", P3Support.err(ex)));
        }
        checks.add("tombstone_remaining_pending", remainingPending,
                P3Support.obs("remaining", remaining));

        Map<String, int[]> cells = new LinkedHashMap<>();
        cells.put("A1", a1);
        cells.put("B1", b1);
        if (a3 != null) {
            cells.put("A3", a3);
        }
        if (b2 != null) {
            cells.put("B2", b2);
        }
        return P3Support.afterImage(ctx, label, cells);
    }

    private static void tombstoneOne(Live ctx, Checks checks, String tag, int[] coords,
            String defId, String worldUuid) {
        String prefix = "tombstone_" + tag.toLowerCase(Locale.ROOT) + "_";
        Map<String, Object> walBefore = P3Support.walFacts(ctx);
        BreakResult main = new BreakResult();
        try {
            main = P3Support.callMain(ctx.probe, () -> {
                BreakResult out = new BreakResult();
                try {
                    Player player = P3Support.findBotPlayerMain(ctx);
                    if (player == null || !player.isOnline()) {
                        out.error = "player_offline";
                        return out;
                    }
                    World world = Bukkit.getWorlds().get(0);
                    Block block = world.getBlockAt(coords[0], coords[1], coords[2]);
                    out.typeBefore = block.getType().name();
                    BlockBreakEvent event = new BlockBreakEvent(block, player);
                    Bukkit.getPluginManager().callEvent(event);
                    out.cancelled = event.isCancelled();
                    out.typeAfterImmediate = block.getType().name();
                    return out;
                } catch (Throwable ex) {
                    out.error = P3Support.err(ex);
                    return out;
                }
            });
        } catch (Throwable ex) {
            main.error = P3Support.err(ex);
        }
        checks.add(prefix + "event_cancelled", main.error == null && main.cancelled,
                P3Support.obs("defId", defId,
                        "coords", coords[0] + "," + coords[1] + "," + coords[2],
                        "error", main.error, "cancelled", Boolean.valueOf(main.cancelled),
                        "typeBefore", main.typeBefore,
                        "typeAfterImmediate", main.typeAfterImmediate));

        Map<String, Object> placed = null;
        Map<String, Object> intent = null;
        Map<String, Object> pair = null;
        String worldType = null;
        long deadline = System.currentTimeMillis() + 30_000L;
        while (System.currentTimeMillis() < deadline) {
            boolean pairOkSeen = false;
            boolean walOkSeen = false;
            try {
                placed = P3Support.placedRowAt(ctx, worldUuid, coords[0], coords[1], coords[2]);
                intent = P3Support.intentForCell(ctx, worldUuid, coords[0], coords[1], coords[2],
                        "TOMBSTONE_STONE");
                worldType = null;
                if (placed == null) {
                    worldType = P3Support.callMain(ctx.probe, () -> Bukkit.getWorlds().get(0)
                            .getBlockAt(coords[0], coords[1], coords[2]).getType().name());
                }
                // Re-query the checkpoint pair AFTER the main-thread world
                // read: capturing it before that call could reuse a PRE-only
                // pair while the committed boundary lands during the call.
                pair = null;
                if (intent != null) {
                    pair = P3Support.checkpointPair(ctx,
                            P3Support.asString(intent.get("boundary_id")));
                    pairOkSeen = pair != null && Boolean.TRUE.equals(pair.get("pre"))
                            && "COMMITTED".equals(pair.get("committedOutcome"));
                }
                // Fresh WAL read only once the other conditions hold; the
                // poll may break only when WAL and checkpoint both reflect
                // the committed TOMBSTONE_STONE boundary (a PRE-only WAL
                // advance must not satisfy wal_advanced).
                if (placed == null && intent != null
                        && "COMMITTED".equals(intent.get("intent_state"))
                        && "STONE".equals(worldType) && pairOkSeen) {
                    Map<String, Object> walSeen = P3Support.walFacts(ctx);
                    walOkSeen = P3Support.walFactsValid(walBefore)
                            && P3Support.walFactsValid(walSeen)
                            && P3Support.num(walSeen, "walLastSeq", -1L)
                                    > P3Support.num(walBefore, "walLastSeq", -1L)
                            && P3Support.num(walSeen, "walLines", -1L)
                                    > P3Support.num(walBefore, "walLines", -1L);
                }
            } catch (Exception ignored) {
                // Keep polling until the deadline.
            }
            boolean done = placed == null && intent != null
                    && "COMMITTED".equals(intent.get("intent_state"))
                    && "STONE".equals(worldType) && pairOkSeen && walOkSeen;
            if (done) {
                break;
            }
            P3Support.sleepQuietly(250L);
        }
        // Fresh final reads so the verdicts below never reuse a stale
        // pair/intent/world observation captured before the last world call.
        try {
            Map<String, Object> freshPlaced =
                    P3Support.placedRowAt(ctx, worldUuid, coords[0], coords[1], coords[2]);
            Map<String, Object> freshIntent = P3Support.intentForCell(
                    ctx, worldUuid, coords[0], coords[1], coords[2], "TOMBSTONE_STONE");
            String freshWorldType = null;
            if (freshPlaced == null) {
                freshWorldType = P3Support.callMain(ctx.probe, () -> Bukkit.getWorlds().get(0)
                        .getBlockAt(coords[0], coords[1], coords[2]).getType().name());
            }
            Map<String, Object> freshPair = null;
            if (freshIntent != null) {
                freshPair = P3Support.checkpointPair(ctx,
                        P3Support.asString(freshIntent.get("boundary_id")));
            }
            placed = freshPlaced;
            intent = freshIntent;
            worldType = freshWorldType;
            pair = freshPair;
        } catch (Exception ignored) {
            // Keep the last poll-observed state; the checks below decide.
        }
        Map<String, Object> walAfter = P3Support.walFacts(ctx);
        checks.add(prefix + "stone_replaced", placed == null && "STONE".equals(worldType),
                P3Support.obs("placedRowPresent", Boolean.valueOf(placed != null),
                        "worldType", worldType, "typeBefore", main.typeBefore));
        checks.add(prefix + "intent_committed", intent != null
                        && "COMMITTED".equals(intent.get("intent_state")),
                P3Support.obs("intentId", intent == null ? null : intent.get("intent_id"),
                        "intentState", intent == null ? null : intent.get("intent_state"),
                        "boundaryId", intent == null ? null : intent.get("boundary_id")));
        boolean pairOk = pair != null && Boolean.TRUE.equals(pair.get("pre"))
                && "COMMITTED".equals(pair.get("committedOutcome"));
        checks.add(prefix + "checkpoint_pair", pairOk,
                pair == null ? P3Support.obs("boundaryId", null) : pair);
        checks.add(prefix + "wal_advanced",
                P3Support.walFactsValid(walBefore) && P3Support.walFactsValid(walAfter)
                        && P3Support.num(walAfter, "walLastSeq", -1L)
                        > P3Support.num(walBefore, "walLastSeq", -1L)
                        && P3Support.num(walAfter, "walLines", -1L)
                        > P3Support.num(walBefore, "walLines", -1L),
                P3Support.obs("walLastSeqBefore", walBefore.get("walLastSeq"),
                        "walLastSeqAfter", walAfter.get("walLastSeq"),
                        "walLinesBefore", walBefore.get("walLines"),
                        "walLinesAfter", walAfter.get("walLines")));
    }

    // --------------------------------------------------------------- P3-FINAL

    static Map<String, Object> p3Final(Live ctx, Checks checks, String label) {
        var classification = ctx.runtime.lastClassification();
        checks.add("final_gate_open", ctx.runtime.gateState() != null
                        && ctx.runtime.gateState().isOpen(),
                P3Support.obs("gateState", String.valueOf(ctx.runtime.gateState())));
        checks.add("final_runtime_running", ctx.runtime.isRunning(),
                P3Support.obs("runtimeState", String.valueOf(ctx.runtime.state()),
                        "isRunning", Boolean.valueOf(ctx.runtime.isRunning())));
        checks.add("final_no_halt", ctx.runtime.haltReason() == null,
                P3Support.obs("haltReason", ctx.runtime.haltReason()));
        checks.add("final_classification_normal",
                classification != null && classification.isNormalStart(),
                P3Support.obs("primaryHaltCode", classification == null ? null
                                : classification.primaryHaltCode().haltCode(),
                        "action", classification == null ? null : classification.action()));
        try {
            Object[] facts = P3Support.callMain(ctx.probe, () -> {
                var services = Bukkit.getServicesManager();
                var reg = services.getRegistration(CustomBlockService.class);
                var spiReg = services.getRegistration(CustomBlockMapQuerySpi.class);
                String provider = reg == null || reg.getPlugin() == null ? null
                        : reg.getPlugin().getName();
                return new Object[] {Boolean.valueOf(reg != null), provider,
                        Boolean.valueOf(spiReg != null)};
            });
            boolean registered = (Boolean) facts[0];
            String provider = (String) facts[1];
            boolean spiRegistered = (Boolean) facts[2];
            checks.add("final_custom_block_service_registered",
                    registered && "FuguBlocks".equals(provider)
                            && ctx.customBlockService.isInitialized()
                            && !spiRegistered && !ctx.runtime.isMapQuerySpiRegistered(),
                    P3Support.obs("registered", Boolean.valueOf(registered),
                            "providerPlugin", provider, "spiRegistered",
                            Boolean.valueOf(spiRegistered),
                            "initialized", Boolean.valueOf(ctx.customBlockService.isInitialized()),
                            "snapshotAnchorSeq", Long.valueOf(
                                    ctx.customBlockService.currentSnapshot().anchorSeq()),
                            "definitionCount", Long.valueOf(
                                    ctx.customBlockService.currentSnapshot().definitionsById().size()),
                            "placedCellCount", Long.valueOf(
                                    ctx.customBlockService.currentSnapshot().placedByCell().size())));
        } catch (Throwable ex) {
            checks.failWithException("final_custom_block_service_registered", "services", ex);
        }
        checks.add("probe_ready", true, P3Support.obs(
                "runId", P3Support.trimToNull(System.getProperty(P3Support.PROP_RUN_ID)),
                "runExecutionId", P3Support.trimToNull(
                        System.getProperty(P3Support.PROP_RUN_EXECUTION_ID)),
                "note", "FUGU_P3_PROBE_READY logged at enable; clean stop follows"));
        return P3Support.afterImage(ctx, label, Map.of());
    }

}
