package dev.fugu.blocks.harness.p2probe;

import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.DatProbeContext;
import dev.fugu.blocks.model.PlayerDatProbeEvaluation;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.order.OrderRejectedException;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PhysicalEvidence;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Checks;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Live;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.WorldInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * P2-08: live PlayerDatFileProbe states, pre-effect absence, evaluation
 * contexts, PlayerLineageStore G0/G1/G2/commit/bijection, first-transaction
 * atomicity for PLACE/DEBIT/GRANT and GRANT PREPARED NO_EFFECT recovery
 * (plan section 3 row 8). No halt is injected in this case.
 */
final class CasesPlayer {

    private static final String FIXTURE_UUID = "123e4567-e89b-42d3-a456-426614174000";
    private static final String FIXTURE_OTHER = "123e4567-e89b-42d3-a456-426614174099";

    private CasesPlayer() {}

    private static Map<String, Object> merge(Map<String, Object> a, Map<String, Object> b) {
        Map<String, Object> merged = ProbeSupport.obs();
        merged.putAll(a);
        merged.putAll(b);
        return merged;
    }

    private static void deleteTree(Path root) throws Exception {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static Path fixtureDatFile(Path worldDir, String uuid) {
        return worldDir.resolve("playerdata").resolve(uuid + ".dat");
    }

    private static Optional<PlayerLineageStore.GenerationRow> generation(Live ctx, String actor)
            throws Exception {
        synchronized (ctx.database) {
            return PlayerLineageStore.findGeneration(ctx.database.connection(), actor);
        }
    }

    private static PlayerLineageStore.Phase1Classification classify(Live ctx, String actor,
            PlayerDatProbeState probeState, String currentAttempt) throws Exception {
        synchronized (ctx.database) {
            return PlayerLineageStore.classifyPhase1(ctx.database.connection(), actor, probeState,
                    currentAttempt);
        }
    }

    private static PlayerLineageStore.BijectionResult bijection(Live ctx, String actor)
            throws Exception {
        synchronized (ctx.database) {
            return PlayerLineageStore.checkBijection(ctx.database.connection(), actor);
        }
    }

    private static Map<String, Object> generationObs(Live ctx, String actor) throws Exception {
        var gen = generation(ctx, actor);
        if (gen.isEmpty()) {
            return ProbeSupport.obs("generationPresent", Boolean.FALSE);
        }
        var row = gen.get();
        return ProbeSupport.obs("generationPresent", Boolean.TRUE,
                "nextAllocGen", Long.valueOf(row.nextAllocGen()),
                "minCommittedGen", Long.valueOf(row.minCommittedGen()),
                "lastOpKind", row.lastOpKind(), "lastCommittedRefId", row.lastCommittedRefId());
    }

    static void p2_08PlayerR01(Live ctx, Checks checks) {
        boolean vanillaAbsenceProved = datFixtureStages(ctx, checks);
        onlineDatStage(ctx, checks);
        evaluationStages(checks);
        lineageStages(ctx, checks, vanillaAbsenceProved);
        finalDatFixtureStage(checks);
    }

    /** Record the final on-disk fixture SHA(s) after all .dat mutation stages. */
    private static void finalDatFixtureStage(Checks checks) {
        Path probeDir = Path.of(System.getProperty(P2ProbePlugin.PROP_PROBE_DIR, "."))
                .toAbsolutePath().normalize();
        Path worldDir = probeDir.resolve("dat-fixtures-p208");
        Map<String, Object> files = ProbeSupport.obs();
        try {
            if (Files.isDirectory(worldDir)) {
                try (Stream<Path> walk = Files.walk(worldDir)) {
                    for (Path path : walk.filter(Files::isRegularFile).sorted().toList()) {
                        String rel = worldDir.relativize(path).toString().replace('\\', '/');
                        String sha = Sha256.hex(Sha256.digest(Files.readAllBytes(path)));
                        files.put(rel, sha);
                    }
                }
            }
            checks.add("dat_fixture_final_disk_hashes", !files.isEmpty(),
                    ProbeSupport.obs("files", files, "worldDir", worldDir.toString()));
        } catch (Throwable ex) {
            checks.failWithException("dat_fixture_final_disk_hashes", "final dat fixture snapshot", ex);
        }
    }

    // ------------------------------------------------------- .dat fixtures

    private static boolean datFixtureStages(Live ctx, Checks checks) {
        Path probeDir = Path.of(System.getProperty(P2ProbePlugin.PROP_PROBE_DIR, "."))
                .toAbsolutePath().normalize();
        Path worldDir = probeDir.resolve("dat-fixtures-p208");
        PlayerDatFileProbe probe = new PlayerDatFileProbe();
        Path datFile = fixtureDatFile(worldDir, FIXTURE_UUID);
        try {
            deleteTree(worldDir);
            Files.createDirectories(datFile.getParent());
        } catch (Throwable ex) {
            checks.failWithException("dat_absent_state", "fixture setup", ex);
            return false;
        }

        try {
            var absent = probe.probe(worldDir, FIXTURE_UUID);
            checks.add("dat_absent_state",
                    absent.state() == PlayerDatProbeState.FILE_ABSENT && absent.fileSha256() == null,
                    ProbeSupport.obs("state", absent.state(), "fileSha256", absent.fileSha256(),
                            "ownerMatched", Boolean.valueOf(absent.ownerMatched())));
        } catch (Throwable ex) {
            checks.failWithException("dat_absent_state", "absent probe", ex);
        }

        try {
            ProbeSupport.writeGzippedDat(datFile,
                    ProbeSupport.datRoot(FIXTURE_UUID, "vanilla player data"));
            var clean = probe.probe(worldDir, FIXTURE_UUID);
            checks.add("dat_clean_state",
                    clean.state() == PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS
                            && clean.ownerMatched() && clean.assetGenMarker() == null,
                    ProbeSupport.obs("state", clean.state(), "fileSha256", clean.fileSha256(),
                            "ownerMatched", Boolean.valueOf(clean.ownerMatched())));
        } catch (Throwable ex) {
            checks.failWithException("dat_clean_state", "clean probe", ex);
        }

        try {
            String marker = "fugu_blocks:asset_gen_v1 v1|3|2|" + "a".repeat(64)
                    + " fugu_blocks:save_barrier_nonce nonce-att-9";
            ProbeSupport.writeGzippedDat(datFile,
                    ProbeSupport.datRoot(FIXTURE_UUID, marker));
            var marked = probe.probe(worldDir, FIXTURE_UUID);
            String expectedGen = "v1|3|2|" + "a".repeat(64);
            checks.add("dat_markers_state",
                    marked.state() == PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                            && expectedGen.equals(marked.assetGenMarker())
                            && marked.containsText("nonce-att-9"),
                    ProbeSupport.obs("state", marked.state(), "assetGenMarker",
                            marked.assetGenMarker(), "fileSha256", marked.fileSha256(),
                            "containsNonce", Boolean.valueOf(marked.containsText("nonce-att-9"))));
        } catch (Throwable ex) {
            checks.failWithException("dat_markers_state", "markers probe", ex);
        }

        try {
            ProbeSupport.writeGzippedDat(datFile,
                    ProbeSupport.datRoot(FIXTURE_OTHER, "someone else"));
            var mismatch = probe.probe(worldDir, FIXTURE_UUID);
            checks.add("dat_owner_mismatch_state",
                    mismatch.state() == PlayerDatProbeState.OWNER_MISMATCH
                            && !mismatch.ownerMatched(),
                    ProbeSupport.obs("state", mismatch.state(), "ownerMatched",
                            Boolean.valueOf(mismatch.ownerMatched()),
                            "fileSha256", mismatch.fileSha256()));
        } catch (Throwable ex) {
            checks.failWithException("dat_owner_mismatch_state", "owner probe", ex);
        }

        try {
            Files.write(datFile, "not gzip at all".getBytes(StandardCharsets.UTF_8));
            var corrupt = probe.probe(worldDir, FIXTURE_UUID);
            checks.add("dat_corrupt_state",
                    corrupt.state() == PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE,
                    ProbeSupport.obs("state", corrupt.state(), "fileSha256",
                            corrupt.fileSha256()));
        } catch (Throwable ex) {
            checks.failWithException("dat_corrupt_state", "corrupt probe", ex);
        }

        // preEffectAbsenceProved: marker-level, not whole-file hash.
        boolean vanillaProved = false;
        try {
            ProbeSupport.writeGzippedDat(datFile,
                    ProbeSupport.datRoot(FIXTURE_UUID, "vanilla v1 position"));
            var before = probe.probe(worldDir, FIXTURE_UUID);
            ProbeSupport.writeGzippedDat(datFile,
                    ProbeSupport.datRoot(FIXTURE_UUID, "vanilla v2 moved elsewhere"));
            var afterVanilla = probe.probe(worldDir, FIXTURE_UUID);
            vanillaProved = PlayerDatFileProbe.preEffectAbsenceProved(before, afterVanilla,
                    "nonce-att-1", "o1:att-1");
            boolean shaChanged = !Objects.equals(before.fileSha256(), afterVanilla.fileSha256());
            checks.add("pre_effect_absence_vanilla_save_true",
                    vanillaProved && shaChanged,
                    ProbeSupport.obs("beforeSha256", before.fileSha256(), "afterSha256",
                            afterVanilla.fileSha256(), "shaChanged", Boolean.valueOf(shaChanged),
                            "preEffectAbsenceProved", Boolean.valueOf(vanillaProved),
                            "beforeState", before.state(), "afterState", afterVanilla.state()));

            ProbeSupport.writeGzippedDat(datFile, ProbeSupport.datRoot(FIXTURE_UUID,
                    "fugu_blocks:save_barrier_nonce nonce-att-1"));
            var afterNonce = probe.probe(worldDir, FIXTURE_UUID);
            boolean nonceProved = PlayerDatFileProbe.preEffectAbsenceProved(before, afterNonce,
                    "nonce-att-1", "o1:att-1");
            checks.add("pre_effect_absence_nonce_false",
                    !nonceProved,
                    ProbeSupport.obs("afterState", afterNonce.state(),
                            "preEffectAbsenceProved", Boolean.valueOf(nonceProved),
                            "afterContainsNonce",
                            Boolean.valueOf(afterNonce.containsText("nonce-att-1"))));

            ProbeSupport.writeGzippedDat(datFile,
                    ProbeSupport.datRoot(FIXTURE_UUID, "receipt o1:att-1 vanilla"));
            var afterReceipt = probe.probe(worldDir, FIXTURE_UUID);
            boolean receiptProved = PlayerDatFileProbe.preEffectAbsenceProved(before, afterReceipt,
                    "nonce-att-1", "o1:att-1");
            checks.add("pre_effect_absence_receipt_false",
                    !receiptProved,
                    ProbeSupport.obs("afterState", afterReceipt.state(),
                            "preEffectAbsenceProved", Boolean.valueOf(receiptProved),
                            "afterContainsReceipt",
                            Boolean.valueOf(afterReceipt.containsText("o1:att-1"))));

            ProbeSupport.writeGzippedDat(datFile, ProbeSupport.datRoot(FIXTURE_UUID,
                    "fugu_blocks:asset_gen_v1 v1|1|0|" + "b".repeat(64)));
            var gen1 = probe.probe(worldDir, FIXTURE_UUID);
            ProbeSupport.writeGzippedDat(datFile, ProbeSupport.datRoot(FIXTURE_UUID,
                    "fugu_blocks:asset_gen_v1 v1|2|1|" + "c".repeat(64)));
            var gen2 = probe.probe(worldDir, FIXTURE_UUID);
            boolean genProvedFalse = !PlayerDatFileProbe.preEffectAbsenceProved(gen1, gen2,
                    "nonce-x", "o1:att-2");
            boolean genSameTrue = PlayerDatFileProbe.preEffectAbsenceProved(gen1, gen1,
                    "nonce-x", "o1:att-2");
            checks.add("pre_effect_absence_asset_gen_change_false",
                    genProvedFalse && genSameTrue,
                    ProbeSupport.obs("gen1Marker", gen1.assetGenMarker(), "gen2Marker",
                            gen2.assetGenMarker(), "changedProved", Boolean.valueOf(!genProvedFalse),
                            "sameImageProved", Boolean.valueOf(genSameTrue)));
        } catch (Throwable ex) {
            checks.failWithException("pre_effect_absence_vanilla_save_true",
                    "pre-effect stages", ex);
        }
        return vanillaProved;
    }

    private static void onlineDatStage(Live ctx, Checks checks) {
        try {
            record Online(String uuid, Path worldFolder) {}
            Online found = null;
            long deadline = System.currentTimeMillis() + 20_000L;
            while (found == null && System.currentTimeMillis() < deadline) {
                found = ProbeSupport.callMain(ctx.probe, () -> {
                    Player player = Bukkit.getPlayerExact("fugubot1");
                    if (player == null || !player.isOnline()) {
                        return null;
                    }
                    return new Online(player.getUniqueId().toString(),
                            player.getWorld().getWorldFolder().toPath());
                });
                if (found == null) {
                    Thread.sleep(250L);
                }
            }
            if (found == null) {
                checks.add("online_fugubot1_dat_after_save", false,
                        ProbeSupport.obs("playerName", "fugubot1", "online", Boolean.FALSE,
                                "waitedMs", Long.valueOf(20_000L)));
                return;
            }
            PlayerDatFileProbe probe = new PlayerDatFileProbe();
            var beforeSave = probe.probe(found.worldFolder(), found.uuid());
            ProbeSupport.callMain(ctx.probe, () -> {
                Player player = Bukkit.getPlayerExact("fugubot1");
                if (player != null) {
                    player.saveData();
                }
                return null;
            });
            var afterSave = probe.probe(found.worldFolder(), found.uuid());
            checks.add("online_fugubot1_dat_after_save",
                    afterSave.state().isReadableOwnerMatched() && afterSave.ownerMatched(),
                    ProbeSupport.obs("playerName", "fugubot1", "online", Boolean.TRUE,
                            "uuid", found.uuid(), "beforeSaveState", beforeSave.state(),
                            "beforeSaveSha256", beforeSave.fileSha256(),
                            "afterSaveState", afterSave.state(),
                            "afterSaveSha256", afterSave.fileSha256(),
                            "afterSaveOwnerMatched",
                            Boolean.valueOf(afterSave.ownerMatched()),
                            "afterSaveAssetGenMarker", afterSave.assetGenMarker()));
        } catch (Throwable ex) {
            checks.failWithException("online_fugubot1_dat_after_save", "online .dat", ex);
        }
    }

    private static void evaluationStages(Checks checks) {
        var startup = PlayerDatProbeEvaluation.evaluate(
                PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 0L,
                DatProbeContext.STARTUP_OR_PHASE1, false);
        checks.add("evaluation_gen0_markers_startup_contradiction",
                startup == PlayerDatProbeEvaluation.Disposition.GENESIS_CONTRADICTION,
                ProbeSupport.obs("disposition", startup, "context", "STARTUP_OR_PHASE1",
                        "minCommittedGen", Long.valueOf(0L)));
        var phase2 = PlayerDatProbeEvaluation.evaluate(
                PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 0L,
                DatProbeContext.RUNNING_PHASE2_AFTER_SUBMIT, true);
        checks.add("evaluation_gen0_markers_phase2_candidate",
                phase2 == PlayerDatProbeEvaluation.Disposition.PHASE2_LINEAGE_CANDIDATE,
                ProbeSupport.obs("disposition", phase2, "context", "RUNNING_PHASE2_AFTER_SUBMIT",
                        "minCommittedGen", Long.valueOf(0L),
                        "phase2SingleSubmittedExactMatch", Boolean.TRUE));
        var halted = PlayerDatProbeEvaluation.evaluate(
                PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, 0L,
                DatProbeContext.HALTED_OR_STEP3_OBSERVATION_ONLY, false);
        checks.add("evaluation_gen0_markers_halted_readonly",
                halted == PlayerDatProbeEvaluation.Disposition.READONLY_OBSERVATION_ONLY,
                ProbeSupport.obs("disposition", halted,
                        "context", "HALTED_OR_STEP3_OBSERVATION_ONLY",
                        "minCommittedGen", Long.valueOf(0L)));
    }

    // ------------------------------------------------------------- lineage

    private static void lineageStages(Live ctx, Checks checks, boolean preEffectProved) {
        String actorL = ProbeSupport.probeActor(8);
        String actorPlace = ProbeSupport.probeActor(28);
        String actorDebit = ProbeSupport.probeActor(29);
        String actorGrant = ProbeSupport.probeActor(30);
        String actorViolation = ProbeSupport.probeActor(31);
        String actorRollback = ProbeSupport.probeActor(32);
        String defId = "defp208";
        WorldInfo world;
        try {
            world = ctx.world();
            ProbeSupport.ensureTextureAndDef(ctx, defId, actorL);
        } catch (Throwable ex) {
            checks.failWithException("lineage_fixture_def_ensured", "ensure def08", ex);
            return;
        }

        // G0 -> PLACE (RESERVED) -> G2 -> abort -> G1 + bijection -> place2 commit.
        try {
            var g0 = classify(ctx, actorL, PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS,
                    null);
            checks.add("lineage_g0_before_any_allocation",
                    g0 == PlayerLineageStore.Phase1Classification.G0
                            && generation(ctx, actorL).isEmpty(),
                    merge(ProbeSupport.obs("classification", g0), generationObs(ctx, actorL)));

            WorldCell cell1 = new WorldCell(world.uuid(), 110, 64, 110);
            String intent1 = "p2o8-lineage-1";
            var reservation1 = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intent1, "phys:" + intent1, actorL,
                            "nonce-" + intent1, cell1, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intent1, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            var g2 = classify(ctx, actorL, PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS,
                    intent1);
            checks.add("lineage_g2_current_attempt_reserved",
                    g2 == PlayerLineageStore.Phase1Classification.G2,
                    merge(ProbeSupport.obs("classification", g2, "intentId", intent1,
                                    "reservedGen", Long.valueOf(reservation1.reservedGen())),
                            generationObs(ctx, actorL)));

            ctx.physicalAuthority.abortPlace(intent1,
                    ProbeSupport.placeEvidence(cell1, intent1, actorL,
                            PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            ProbeSupport.withdrawalTiming(), 0L),
                            ProbeSupport.nowMs());
            var g1 = classify(ctx, actorL, PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS,
                    null);
            var bijection1 = bijection(ctx, actorL);
            checks.add("lineage_g1_after_no_effect_and_bijection_holds",
                    g1 == PlayerLineageStore.Phase1Classification.G1 && bijection1.holds(),
                    merge(ProbeSupport.obs("classification", g1, "bijectionHolds",
                                    Boolean.valueOf(bijection1.holds()),
                                    "bijectionViolations", bijection1.violations()),
                            generationObs(ctx, actorL)));

            WorldCell cell2 = new WorldCell(world.uuid(), 111, 64, 110);
            String intent2 = "p2o8-lineage-2";
            var reservation2 = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intent2, "phys:" + intent2, actorL,
                            "nonce-" + intent2, cell2, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intent2, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            ctx.physicalAuthority.markPlaceWorldObservedSubmitted(intent2, actorL,
                    reservation2.reservedGen(), ProbeSupport.nowMs());
            ctx.physicalAuthority.commitPlaceCommitted(intent2,
                    new PhysicalBlockAuthority.PlacedBlockData("pl-p2o8-lineage-2", world.key(),
                            defId, 1L, "minecraft:stone", "minecraft:stone", 0, actorL),
                    ProbeSupport.placeEvidence(cell2, intent2, actorL,
                            PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                            ProbeSupport.eventTiming(), 7L),
                    ProbeSupport.SHA_D, ProbeSupport.nowMs());
            var bijection2 = bijection(ctx, actorL);
            var genAfterCommit = generation(ctx, actorL);
            checks.add("lineage_commit_generation_and_bijection",
                    bijection2.holds() && genAfterCommit.isPresent()
                            && genAfterCommit.get().minCommittedGen() == reservation2.reservedGen(),
                    merge(ProbeSupport.obs("bijectionHolds", Boolean.valueOf(bijection2.holds()),
                                    "bijectionViolations", bijection2.violations(),
                                    "committedGen", Long.valueOf(reservation2.reservedGen())),
                            generationObs(ctx, actorL)));
        } catch (Throwable ex) {
            checks.failWithException("lineage_g0_before_any_allocation", "lineage stages", ex);
        }

        // Bijection violation is detected on a counterparty-less reservation.
        try {
            ctx.database.inImmediateTransactionVoid(conn ->
                    PlayerLineageStore.allocateReservation(conn, actorViolation, "DEBIT",
                            "att-p208-violation", "nonce-p208-violation", ProbeSupport.nowMs()));
            var violation = bijection(ctx, actorViolation);
            checks.add("bijection_violation_detected",
                    !violation.holds() && !violation.violations().isEmpty(),
                    ProbeSupport.obs("bijectionHolds", Boolean.valueOf(violation.holds()),
                            "violations", violation.violations()));
        } catch (Throwable ex) {
            checks.failWithException("bijection_violation_detected", "violation stage", ex);
        }

        // First PLACE for a fresh actor: parent row + reservation in one transaction.
        try {
            boolean priorEmpty = generation(ctx, actorPlace).isEmpty();
            WorldCell cell = new WorldCell(world.uuid(), 112, 64, 110);
            String intentId = "p2o8-first-place";
            var reservation = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intentId, "phys:" + intentId,
                            actorPlace, "nonce-" + intentId, cell, world.key(), defId,
                            "expected-v1", "{}", ProbeSupport.SHA_D, "fence-" + intentId,
                            ProbeSupport.nowSec(), ProbeSupport.nowMs()));
            var gen = generation(ctx, actorPlace);
            long cellReservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId);
            checks.add("first_place_1tx_atomic_parent_reservation",
                    priorEmpty && reservation.reservedGen() == 1L && gen.isPresent()
                            && gen.get().nextAllocGen() == 2L && gen.get().minCommittedGen() == 0L
                            && cellReservations == 1L,
                    merge(ProbeSupport.obs("intentId", intentId, "reservedGen",
                                    Long.valueOf(reservation.reservedGen()),
                                    "cellReservations", Long.valueOf(cellReservations)),
                            generationObs(ctx, actorPlace)));
            ctx.physicalAuthority.abortPlace(intentId,
                    ProbeSupport.placeEvidence(cell, intentId, actorPlace,
                            PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            ProbeSupport.withdrawalTiming(), 0L),
                            ProbeSupport.nowMs());
        } catch (Throwable ex) {
            checks.failWithException("first_place_1tx_atomic_parent_reservation",
                    "first PLACE stage", ex);
        }

        debitStage(ctx, checks, actorDebit, actorRollback, defId, preEffectProved);
        grantStage(ctx, checks, actorGrant, defId, preEffectProved);
    }

    private static void insertQuoteAndOrder(Live ctx, String quoteId, String orderId, String kind,
            String status, String buyer, String defId, long amountMinor, long quantity,
            String baseMaterialKey, long baseMaterialCount) throws Exception {
        ctx.database.inImmediateTransactionVoid(conn -> {
            ProbeSupport.exec(conn,
                    "INSERT INTO block_quotes(quote_id, buyer_uuid, order_kind,"
                            + " target_block_def_id, base_material_key, base_material_count,"
                            + " terms_json, terms_fingerprint, expires_epoch_sec,"
                            + " consumed_order_id, created_epoch_sec)"
                            + " VALUES (?, ?, ?, ?, ?, ?, '{}', ?, 4102444800, NULL, ?)",
                    quoteId, buyer, kind, defId, baseMaterialKey, Long.valueOf(baseMaterialCount),
                    ProbeSupport.SHA_B, Long.valueOf(ProbeSupport.nowSec()));
            ProbeSupport.exec(conn,
                    "INSERT INTO block_orders(order_id, order_kind, order_status, buyer_uuid,"
                            + " seller_uuid, block_def_id, draft_id, quote_id, submit_request_id,"
                            + " immutable_terms_json, currency_id, currency_scale, reason_code,"
                            + " deployment_id, control_epoch, step_gen, expected_revision,"
                            + " amount_minor, quantity, base_material_key, base_material_count,"
                            + " terms_fingerprint, quote_expires_epoch_sec, sink_idempotency_key,"
                            + " expected_core_payload_hash, hold_idempotency_key,"
                            + " capture_idempotency_key, release_idempotency_key, core_operation_id,"
                            + " material_attempt_id, delivery_attempt_id, terminal_reason,"
                            + " created_epoch_sec, updated_epoch_sec)"
                            + " VALUES (?, ?, ?, ?, NULL, ?, NULL, ?, ?, '{}', 'fugu_coin', 2,"
                            + " 'ok', ?, ?, 0, 0, ?, ?, ?, ?, ?, 4102444800, NULL, NULL, NULL,"
                            + " NULL, NULL, NULL, NULL, NULL, NULL, ?, ?)",
                    orderId, kind, status, buyer, defId, quoteId, "sub-" + orderId,
                    ctx.config.deploymentId(), Long.valueOf(ctx.config.controlEpoch()),
                    Long.valueOf(amountMinor), Long.valueOf(quantity), baseMaterialKey,
                    Long.valueOf(baseMaterialCount), ProbeSupport.SHA_B,
                    Long.valueOf(ProbeSupport.nowSec()), Long.valueOf(ProbeSupport.nowSec()));
            ProbeSupport.exec(conn,
                    "UPDATE block_quotes SET consumed_order_id = ? WHERE quote_id = ?",
                    orderId, quoteId);
        });
    }

    private static void debitStage(Live ctx, Checks checks, String actorDebit,
            String actorRollback, String defId, boolean preEffectProved) {
        String orderId = "o-p208-debit";
        String attemptId = "att-p208-debit1";
        try {
            insertQuoteAndOrder(ctx, "q-p208-debit", orderId, "MASS_PRODUCE_MATERIAL", "CREATED",
                    actorDebit, defId, 0L, 64L, "minecraft:stone", 64L);
            var g0 = classify(ctx, actorDebit,
                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, null);
            var begin = ctx.database.inImmediateTransaction(conn ->
                    ctx.deliveryGrantService.beginAttempt(conn,
                            new dev.fugu.blocks.order.DeliveryGrantService.BeginCommand(
                                    attemptId, "asset:" + attemptId, "fence-" + attemptId, orderId,
                                    actorDebit, dev.fugu.blocks.order.DeliveryGrantService.OP_DEBIT,
                                    "session-p2", "nonce-" + attemptId, "receipt-" + attemptId,
                                    ProbeSupport.SHA_E, "{}", "{}",
                                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 1L,
                                    ProbeSupport.nowSec(), ProbeSupport.nowMs(), false)));
            String orderStatus = ProbeSupport.qString(ctx,
                    "SELECT order_status FROM block_orders WHERE order_id = ?", orderId);
            String attemptPhase = ProbeSupport.qString(ctx,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = ?", attemptId);
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actorDebit,
                    Long.valueOf(begin.reservedGen()));
            String shortFence = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-" + attemptId);
            String longFence = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-" + attemptId + "-long");
            var gen = generation(ctx, actorDebit);
            checks.add("first_debit_1tx_atomic_parent_reservation",
                    g0 == PlayerLineageStore.Phase1Classification.G0
                            && begin.reservedGen() == 1L && gen.isPresent()
                            && gen.get().nextAllocGen() == 2L && gen.get().minCommittedGen() == 0L
                            && "PREPARED".equals(attemptPhase)
                            && "RESERVED".equals(reservationState)
                            && "MATERIAL_DEBITING".equals(orderStatus)
                            && "ACTIVE".equals(shortFence) && "ACTIVE".equals(longFence),
                    merge(ProbeSupport.obs("orderId", orderId, "attemptId", attemptId,
                                    "phase1BeforeBegin", g0,
                                    "reservedGen", Long.valueOf(begin.reservedGen()),
                                    "orderStatusAfter", begin.orderStatusAfter(),
                                    "orderStatusInDb", orderStatus, "attemptPhase", attemptPhase,
                                    "reservationState", reservationState,
                                    "shortFenceState", shortFence, "longFenceState", longFence),
                            generationObs(ctx, actorDebit)));

            var closed = ctx.database.inImmediateTransaction(conn ->
                    ctx.deliveryGrantService.closeNoEffectPrepared(conn,
                            new dev.fugu.blocks.order.DeliveryGrantService.NoEffectCommand(
                                    orderId, attemptId, "asset:" + attemptId,
                                    "fence-" + attemptId, actorDebit,
                                    dev.fugu.blocks.order.DeliveryGrantService.OP_DEBIT,
                                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS,
                                    preEffectProved, ProbeSupport.nowSec(),
                                    ProbeSupport.nowMs())));
            String closedPhase = ProbeSupport.qString(ctx,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = ?", attemptId);
            String closedLongFence = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-" + attemptId + "-long");
            checks.add("debit_prepared_no_effect_close",
                    "CANCELLED_PRE_SETTLEMENT".equals(closed.orderStatusAfter())
                            && "NO_EFFECT".equals(closedPhase)
                            && "RELEASED".equals(closedLongFence) && preEffectProved,
                    ProbeSupport.obs("orderStatusAfter", closed.orderStatusAfter(),
                            "attemptPhase", closedPhase, "longFenceState", closedLongFence,
                            "preEffectAbsenceProvedSupplied", Boolean.valueOf(preEffectProved)));
        } catch (Throwable ex) {
            checks.failWithException("first_debit_1tx_atomic_parent_reservation",
                    "DEBIT stage", ex);
        }

        // A rejected first DEBIT begin creates no parent/reservation/attempt rows.
        try {
            String order2 = "o-p208-debit-rollback";
            insertQuoteAndOrder(ctx, "q-p208-debit-rollback", order2, "MASS_PRODUCE_MATERIAL",
                    "CREATED", actorRollback, defId, 0L, 64L, "minecraft:stone", 64L);
            Throwable failure = null;
            try {
                ctx.database.inImmediateTransaction(conn ->
                        ctx.deliveryGrantService.beginAttempt(conn,
                                new dev.fugu.blocks.order.DeliveryGrantService.BeginCommand(
                                        "att-p208-debit-rollback", "asset:att-p208-debit-rollback",
                                        "fence-att-p208-debit-rollback", order2, actorRollback,
                                        dev.fugu.blocks.order.DeliveryGrantService.OP_DEBIT,
                                        "session-p2", "nonce-att-p208-debit-rollback",
                                        "receipt-att-p208-debit-rollback", ProbeSupport.SHA_E,
                                        "{}", "{}", PlayerDatProbeState.FILE_ABSENT, 1L,
                                        ProbeSupport.nowSec(), ProbeSupport.nowMs(), false)));
            } catch (Throwable ex) {
                failure = ex;
            }
            long reservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM player_asset_gen_reservations WHERE actor_uuid = ?",
                    actorRollback);
            long attempts = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM asset_attempts WHERE actor_uuid = ?", actorRollback);
            String orderStatus = ProbeSupport.qString(ctx,
                    "SELECT order_status FROM block_orders WHERE order_id = ?", order2);
            checks.add("debit_begin_rejected_rolls_back_atomically",
                    failure instanceof OrderRejectedException && generation(ctx, actorRollback).isEmpty()
                            && reservations == 0L && attempts == 0L
                            && "CREATED".equals(orderStatus),
                    ProbeSupport.obs("exception", ProbeSupport.err(failure),
                            "generationPresent",
                            Boolean.valueOf(generation(ctx, actorRollback).isPresent()),
                            "reservationRows", Long.valueOf(reservations),
                            "attemptRows", Long.valueOf(attempts), "orderStatus", orderStatus));
        } catch (Throwable ex) {
            checks.failWithException("debit_begin_rejected_rolls_back_atomically",
                    "DEBIT rollback stage", ex);
        }
    }

    private static void grantStage(Live ctx, Checks checks, String actorGrant, String defId,
            boolean preEffectProved) {
        String orderId = "o-p208-grant";
        String attempt1 = "att-p208-grant1";
        String attempt2 = "att-p208-grant2";
        try {
            insertQuoteAndOrder(ctx, "q-p208-grant", orderId, "MASS_PRODUCE_COIN",
                    "PAID_PENDING_DELIVERY", actorGrant, defId, 10_000L, 64L, null, 0L);
            ctx.database.inImmediateTransactionVoid(conn -> ShortFenceGate.acquireLongTerm(conn,
                    "fence-long-" + orderId, "order:" + orderId, "ORDER", orderId, orderId,
                    "pay:" + orderId + ":1:a1", 1L));
            var g0 = classify(ctx, actorGrant,
                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, null);
            var begin = ctx.database.inImmediateTransaction(conn ->
                    ctx.deliveryGrantService.beginAttempt(conn,
                            new dev.fugu.blocks.order.DeliveryGrantService.BeginCommand(
                                    attempt1, "asset:" + attempt1, "fence-" + attempt1, orderId,
                                    actorGrant, dev.fugu.blocks.order.DeliveryGrantService.OP_GRANT,
                                    "session-p2", "nonce-" + attempt1, "receipt-" + attempt1,
                                    ProbeSupport.SHA_E, "{}", "{}",
                                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 2L,
                                    ProbeSupport.nowSec(), ProbeSupport.nowMs(), true)));
            var g2 = classify(ctx, actorGrant,
                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, attempt1);
            String orderStatus = ProbeSupport.qString(ctx,
                    "SELECT order_status FROM block_orders WHERE order_id = ?", orderId);
            String attemptPhase = ProbeSupport.qString(ctx,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = ?", attempt1);
            var gen = generation(ctx, actorGrant);
            checks.add("first_grant_1tx_atomic_g2",
                    g0 == PlayerLineageStore.Phase1Classification.G0
                            && g2 == PlayerLineageStore.Phase1Classification.G2
                            && begin.reservedGen() == 1L && gen.isPresent()
                            && gen.get().nextAllocGen() == 2L && gen.get().minCommittedGen() == 0L
                            && "PREPARED".equals(attemptPhase)
                            && "DELIVERING".equals(orderStatus),
                    merge(ProbeSupport.obs("orderId", orderId, "attemptId", attempt1,
                                    "phase1BeforeBegin", g0, "phase1AfterBegin", g2,
                                    "reservedGen", Long.valueOf(begin.reservedGen()),
                                    "orderStatusAfter", begin.orderStatusAfter(),
                                    "attemptPhase", attemptPhase),
                            generationObs(ctx, actorGrant)));

            var closed = ctx.database.inImmediateTransaction(conn ->
                    ctx.deliveryGrantService.closeNoEffectPrepared(conn,
                            new dev.fugu.blocks.order.DeliveryGrantService.NoEffectCommand(
                                    orderId, attempt1, "asset:" + attempt1, "fence-" + attempt1,
                                    actorGrant,
                                    dev.fugu.blocks.order.DeliveryGrantService.OP_GRANT,
                                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS,
                                    preEffectProved, ProbeSupport.nowSec(),
                                    ProbeSupport.nowMs())));
            String closedPhase = ProbeSupport.qString(ctx,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = ?", attempt1);
            String closedReservation = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actorGrant,
                    Long.valueOf(begin.reservedGen()));
            String deliveryAttempt = ProbeSupport.qString(ctx,
                    "SELECT delivery_attempt_id FROM block_orders WHERE order_id = ?", orderId);
            String longFence = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-long-" + orderId);
            String shortFence = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-" + attempt1);
            checks.add("grant_prepared_no_effect_restores_paid_pending",
                    "PAID_PENDING_DELIVERY".equals(closed.orderStatusAfter())
                            && "NO_EFFECT".equals(closedPhase)
                            && "NO_EFFECT".equals(closedReservation)
                            && deliveryAttempt == null && "ACTIVE".equals(longFence)
                            && "COMMITTED_AWAITING_ANCHOR".equals(shortFence)
                            && preEffectProved,
                    ProbeSupport.obs("orderStatusAfter", closed.orderStatusAfter(),
                            "attemptPhase", closedPhase, "reservationState", closedReservation,
                            "deliveryAttemptId", deliveryAttempt, "longFenceState", longFence,
                            "shortFenceState", shortFence,
                            "preEffectAbsenceProvedSupplied", Boolean.valueOf(preEffectProved)));

            var second = ctx.database.inImmediateTransaction(conn ->
                    ctx.deliveryGrantService.beginAttempt(conn,
                            new dev.fugu.blocks.order.DeliveryGrantService.BeginCommand(
                                    attempt2, "asset:" + attempt2, "fence-" + attempt2, orderId,
                                    actorGrant, dev.fugu.blocks.order.DeliveryGrantService.OP_GRANT,
                                    "session-p2", "nonce-" + attempt2, "receipt-" + attempt2,
                                    ProbeSupport.SHA_E, "{}", "{}",
                                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 2L,
                                    ProbeSupport.nowSec(), ProbeSupport.nowMs(), true)));
            String secondPhase = ProbeSupport.qString(ctx,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = ?", attempt2);
            String longFenceAfter = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-long-" + orderId);
            String firstShortFenceAfter = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-" + attempt1);
            checks.add("grant_rebegin_fresh_attempt_generation_right_kept",
                    second.reservedGen() == 2L && "PREPARED".equals(secondPhase)
                            && "ACTIVE".equals(longFenceAfter)
                            && "RELEASED".equals(firstShortFenceAfter),
                    ProbeSupport.obs("secondAttemptId", attempt2, "secondReservedGen",
                            Long.valueOf(second.reservedGen()), "secondPhase", secondPhase,
                            "orderStatusAfter", second.orderStatusAfter(),
                            "longFenceState", longFenceAfter,
                            "firstShortFenceStateAfterRebegin", firstShortFenceAfter));
        } catch (Throwable ex) {
            checks.failWithException("first_grant_1tx_atomic_g2", "GRANT stage", ex);
        }
    }
}
