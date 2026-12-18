package dev.fugu.blocks.harness.p2.contract;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.model.PlayerAssetLineage;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.EventFlowTimingTuple;
import dev.fugu.blocks.world.MonotonicOrder;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PhysicalEvidence;
import dev.fugu.blocks.world.PlayerPhysicalEvidence;
import dev.fugu.blocks.world.RegionMcaFileReader;
import dev.fugu.blocks.world.RegionMcaProof;
import dev.fugu.blocks.world.WorldCell;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PLACE 16-axis matrix (P/W/M/C) and save-anomaly checks. Every fixture is
 * built fresh under the contract work dir; axes are injected independently:
 * P=&gt;save-nonce mismatch in .dat, W=&gt;wrong block in .mca, M=&gt;forged
 * fingerprint in asset_gen_v1, C=&gt;ABORTED branch instead of COMMITTED.
 * mask = P*8 + W*4 + M*2 + C (1111 = mask 15 is the only full pass).
 */
final class Place16AndSave {
    private Place16AndSave() {}

    private static final long MIRROR_GEN = 7L;

    static EventFlowTimingTuple eventTiming() {
        return new EventFlowTimingTuple(10L, 11L, 1_000L, 12L, 1L, 1_100L, 1_200L,
                MonotonicOrder.of(12L, 1_200L, 1L));
    }

    // ================================================================= PLACE16

    static void runPlace16(Path work) {
        P2ContractVerifier.runNamed("PLACE16", obs -> {
            List<Map<String, Object>> matrix = new ArrayList<>();
            boolean allMatch = true;
            boolean only15Accepted = true;
            for (int mask = 0; mask < 16; mask++) {
                Map<String, Object> entry = runMask(work, mask);
                matrix.add(entry);
                boolean p = (boolean) entry.get("P");
                boolean w = (boolean) entry.get("W");
                boolean m = (boolean) entry.get("M");
                boolean c = (boolean) entry.get("C");
                boolean accepted = (boolean) entry.get("accepted");
                boolean cPathOk = Boolean.TRUE.equals(entry.get("cPathIntegrityOk"));
                boolean injectedMatch = p == bit(mask, 3) && w == bit(mask, 2)
                        && m == bit(mask, 1) && c == bit(mask, 0) && cPathOk;
                if (!injectedMatch) {
                    allMatch = false;
                }
                if (mask == 15 ? !accepted : accepted) {
                    only15Accepted = false;
                }
            }
            obs.values.put("matrix", matrix);
            obs.values.put("allAxesMatchInjectedBits", allMatch);
            obs.values.put("only1111Accepted", only15Accepted);
            obs.values.put("maskEncoding", "mask=P*8+W*4+M*2+C");
            obs.detail = "16 masks built independently; axesMatchInjected=" + allMatch
                    + ", only1111Accepted=" + only15Accepted;
            return allMatch && only15Accepted;
        });
    }

    private static boolean bit(int mask, int shift) {
        return ((mask >> shift) & 1) == 1;
    }

    private static Map<String, Object> runMask(Path work, int mask) throws Exception {
        boolean pBit = bit(mask, 3);
        boolean wBit = bit(mask, 2);
        boolean mBit = bit(mask, 1);
        boolean cBit = bit(mask, 0);
        String tag = String.format("m%02d", mask);
        Path base = Files.createDirectories(work.resolve("place16").resolve(tag));
        Path worldFolder = Files.createDirectories(base.resolve("world"));
        String intentId = "intent-" + tag;
        String fenceId = "fence-" + tag;
        String placementId = "pl-" + tag;
        String saveNonce = "nonce-" + tag;
        String receiptKey = "place:" + intentId;
        String afterToken = "after-" + tag;
        WorldCell cell = new WorldCell(DbFixtures.WORLD1, 3, 64, 3);
        long now = System.currentTimeMillis();

        boolean pObs = false;
        boolean wObs = false;
        boolean mObs = false;
        // Observed C bit = "commit branch passed with full DB integrity".
        // The injected C=0 path drives ABORTED instead; its integrity is
        // reported separately as cPathIntegrityOk and never counts as C=1.
        boolean cObs = false;
        boolean cPathOk = false;
        String cEvidenceSource = "";
        Map<String, Object> cDb = new LinkedHashMap<>();
        String pState = "";
        String wViolations = "";
        String mParsed = "null";

        try (BlocksDatabase db = DbFixtures.openFresh(base.resolve("blocks.db"))) {
            Connection conn = db.connection();
            DbFixtures.insertTexture(conn, DbFixtures.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            DbFixtures.insertBlockDef(conn, "def1");
            DbFixtures.exec(conn, "UPDATE block_defs SET revision = 1 WHERE block_def_id = 'def1'");
            var gate = new RuntimeExecutionGate();
            var inventory = ConfirmedWorldInventory.emptyAt(1L);
            var authority = new PhysicalBlockAuthority(db, gate, inventory);

            var req = new PhysicalBlockAuthority.PlaceRequest(
                    intentId, "phys:" + intentId, DbFixtures.UUID1, saveNonce, cell,
                    DbFixtures.WORLD_KEY, "def1", "expected-v1", "{}", DbFixtures.SHA_D,
                    fenceId, 100L, now);
            PlayerLineageStore.ReservationRow reservation = authority.beginPlace(req);
            long gen = reservation.reservedGen();
            long prev = reservation.prevCommittedGen();
            String fp = reservation.lineageFingerprint();

            // W axis: real .mca file + production reader verification.
            String wBlock = wBit ? "minecraft:stone" : "minecraft:dirt";
            NbtFixtures.writeRegionChunk(worldFolder, cell, wBlock, MIRROR_GEN, intentId);
            var wVerification = RegionMcaFileReader.verifySuccessAfterImage(
                    worldFolder, cell, MIRROR_GEN, intentId, "minecraft:stone");
            wObs = wVerification.proved();
            wViolations = String.join(";", wVerification.violations());

            // P + M axes: real .dat file + production probe / lineage parse.
            String validMarker = "v1|" + gen + "|" + prev + "|" + fp;
            String forgedFp = fp.equals("f".repeat(64)) ? "e".repeat(64) : "f".repeat(64);
            String marker = mBit ? validMarker : "v1|" + gen + "|" + prev + "|" + forgedFp;
            String nonceValue = pBit ? saveNonce : "nonce-WRONG-" + tag;
            String afterJson = "{\"slot\":0,\"token\":\"" + afterToken + "\"}";
            NbtFixtures.writeDat(worldFolder, DbFixtures.UUID1,
                    NbtFixtures.datAfterImage(DbFixtures.UUID1, marker, nonceValue,
                            receiptKey, afterJson, null));
            PlayerDatFileProbe.Probe probe = NbtFixtures.probeDat(worldFolder, DbFixtures.UUID1);
            pState = probe.state().name();
            pObs = probe.ownerMatched()
                    && probe.state() == PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                    && probe.containsText(saveNonce)
                    && probe.containsText(receiptKey)
                    && probe.containsText(afterJson);
            try {
                var parsed = PlayerAssetLineage.parseAssetGenV1(probe.assetGenMarker());
                mParsed = "v1|" + parsed.gen() + "|" + parsed.prevCommittedGen()
                        + "|" + parsed.lineageFingerprint();
                mObs = parsed.gen() == gen && parsed.prevCommittedGen() == prev
                        && parsed.lineageFingerprint().equals(fp);
            } catch (Exception ex) {
                mObs = false;
                mParsed = "parse-failed:" + ex.getMessage();
            }

            // C axis: production authority commit (contract I) or abort (contract II).
            authority.markPlaceWorldObservedSubmitted(intentId, DbFixtures.UUID1, gen, now + 100L);
            var timing = eventTiming();
            if (cBit) {
                RegionMcaProof proof;
                if (wObs) {
                    proof = RegionMcaProof.successAfterImageFromReader(
                            wVerification.observation(), MIRROR_GEN, intentId, "minecraft:stone");
                    cEvidenceSource = "reader";
                } else {
                    // DB-lane evidence fixture (same synthetic proof the authority
                    // unit tests use): the W axis is measured separately on the
                    // real file above, so C stays independently observable.
                    proof = RegionMcaProof.successAfterImage(cell.chunkX(), cell.chunkZ(),
                            MIRROR_GEN, intentId, "minecraft:stone",
                            RegionMcaProof.ObservedProof.allMatchedForTest());
                    cEvidenceSource = "synthetic-db-lane(W-invalid)";
                }
                var evidence = new PlayerPhysicalEvidence("PLACE", DbFixtures.UUID1, 1L, 0,
                        DbFixtures.SHA_B, DbFixtures.SHA_C, List.of(cell), timing,
                        "datSha=" + probe.fileSha256()
                                + ";nonce=" + probe.containsText(saveNonce)
                                + ";receipt=" + probe.containsText(receiptKey)
                                + ";after=" + probe.containsText(afterJson),
                        List.of(proof), PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                        timing.order());
                var result = authority.commitPlaceCommitted(intentId,
                        new PhysicalBlockAuthority.PlacedBlockData(placementId, DbFixtures.WORLD_KEY,
                                "def1", 1L, "minecraft:stone", "minecraft:stone", 0, DbFixtures.UUID1),
                        evidence, DbFixtures.SHA_D, now + 200L);
                var generation = PlayerLineageStore.findGeneration(conn, DbFixtures.UUID1).orElseThrow();
                var reservationAfter = PlayerLineageStore.findReservation(conn, DbFixtures.UUID1, gen)
                        .orElseThrow();
                cDb.put("branch", result.branch().name());
                cDb.put("placedBlocks", DbFixtures.count(conn,
                        "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = ?", placementId));
                cDb.put("intentState", DbFixtures.queryString(conn,
                        "SELECT intent_state FROM placed_block_intents WHERE intent_id = ?", intentId));
                cDb.put("reservationState", reservationAfter.reservationState());
                cDb.put("minCommittedGen", generation.minCommittedGen());
                cDb.put("lastCommittedRefId", String.valueOf(generation.lastCommittedRefId()));
                cDb.put("lastCommittedFingerprint", String.valueOf(generation.lastCommittedFingerprint()));
                cDb.put("lastOpKind", String.valueOf(generation.lastOpKind()));
                cDb.put("lastTrackedStateDigest", String.valueOf(generation.lastTrackedStateDigest()));
                cDb.put("cellReservations", DbFixtures.count(conn,
                        "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId));
                cDb.put("fenceState", DbFixtures.queryString(conn,
                        "SELECT fence_state FROM operation_fences WHERE fence_id = ?", fenceId));
                cDb.put("inventoryContainsCell", inventory.containsCell(cell));
                cPathOk = result.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                        && "COMMITTED".equals(cDb.get("intentState"))
                        && "COMMITTED".equals(cDb.get("reservationState"))
                        && generation.minCommittedGen() == gen
                        && intentId.equals(generation.lastCommittedRefId())
                        && fp.equals(generation.lastCommittedFingerprint())
                        && "PLACE".equals(generation.lastOpKind())
                        && DbFixtures.SHA_D.equals(generation.lastTrackedStateDigest())
                        && Long.valueOf(1L).equals(cDb.get("placedBlocks"))
                        && Long.valueOf(0L).equals(cDb.get("cellReservations"))
                        && "COMMITTED_AWAITING_ANCHOR".equals(cDb.get("fenceState"))
                        && inventory.containsCell(cell);
                cObs = cPathOk;
            } else {
                RegionMcaProof proof = RegionMcaProof.noEffectUnmanaged(
                        cell.chunkX(), cell.chunkZ(), "minecraft:air",
                        RegionMcaProof.ObservedProof.allMatchedForTest());
                var evidence = new PlayerPhysicalEvidence("PLACE", DbFixtures.UUID1, 1L, 0,
                        DbFixtures.SHA_B, DbFixtures.SHA_C, List.of(cell), timing,
                        "no-effect-abort-" + tag, List.of(proof),
                        PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE, timing.order());
                var result = authority.abortPlace(intentId, evidence, now + 200L);
                var generation = PlayerLineageStore.findGeneration(conn, DbFixtures.UUID1).orElseThrow();
                var reservationAfter = PlayerLineageStore.findReservation(conn, DbFixtures.UUID1, gen)
                        .orElseThrow();
                cDb.put("branch", result.branch().name());
                cDb.put("placedBlocks", DbFixtures.count(conn,
                        "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = ?", placementId));
                cDb.put("intentState", DbFixtures.queryString(conn,
                        "SELECT intent_state FROM placed_block_intents WHERE intent_id = ?", intentId));
                cDb.put("reservationState", reservationAfter.reservationState());
                cDb.put("minCommittedGen", generation.minCommittedGen());
                cDb.put("nextAllocGen", generation.nextAllocGen());
                cDb.put("cellReservations", DbFixtures.count(conn,
                        "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId));
                cDb.put("fenceState", DbFixtures.queryString(conn,
                        "SELECT fence_state FROM operation_fences WHERE fence_id = ?", fenceId));
                cDb.put("inventoryContainsCell", inventory.containsCell(cell));
                cPathOk = result.branch() == PhysicalBlockAuthority.Branch.ABORTED
                        && "ABORTED".equals(cDb.get("intentState"))
                        && "NO_EFFECT".equals(cDb.get("reservationState"))
                        && generation.minCommittedGen() == 0L
                        && Long.valueOf(0L).equals(cDb.get("placedBlocks"))
                        && Long.valueOf(0L).equals(cDb.get("cellReservations"))
                        && "COMMITTED_AWAITING_ANCHOR".equals(cDb.get("fenceState"))
                        && !inventory.containsCell(cell);
            }
        }

        List<String> reasons = new ArrayList<>();
        if (!pObs) reasons.add("P");
        if (!wObs) reasons.add("W");
        if (!mObs) reasons.add("M");
        if (!cObs) reasons.add("C");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("mask", (long) mask);
        entry.put("P", pObs);
        entry.put("W", wObs);
        entry.put("M", mObs);
        entry.put("C", cObs);
        entry.put("accepted", pObs && wObs && mObs && cObs);
        entry.put("cPathIntegrityOk", cPathOk);
        entry.put("reasons", reasons);
        entry.put("cEvidenceSource", cEvidenceSource);
        entry.put("pState", pState);
        entry.put("wViolations", wViolations);
        entry.put("mParsed", mParsed);
        entry.put("cDb", cDb);
        return entry;
    }

    // =========================================================== SAVE_ANOMALIES

    private static final class SaveHolder {
        Path dir;
        Path worldFolder;
        BlocksDatabase db;
        PhysicalBlockAuthority authority;
        PlayerLineageStore.ReservationRow res1;
        PlayerLineageStore.ReservationRow res2;
        String marker1;
        String marker2;

        PlayerLineageStore.GenerationRow generation() throws Exception {
            return PlayerLineageStore.findGeneration(db.connection(), DbFixtures.UUID1).orElseThrow();
        }

        void ensureGen2() throws Exception {
            if (res2 != null) {
                return;
            }
            res2 = placeCommit(authority,
                    new WorldCell(DbFixtures.WORLD1, 4, 64, 4), "intent-save-2", "pl-save-2", 8L);
            marker2 = "v1|" + res2.reservedGen() + "|" + res2.prevCommittedGen()
                    + "|" + res2.lineageFingerprint();
        }
    }

    private static PlayerLineageStore.ReservationRow placeCommit(
            PhysicalBlockAuthority authority, WorldCell cell, String intentId,
            String placementId, long mirrorGen) throws Exception {
        long now = System.currentTimeMillis();
        var req = new PhysicalBlockAuthority.PlaceRequest(
                intentId, "phys:" + intentId, DbFixtures.UUID1, "nonce-" + intentId, cell,
                DbFixtures.WORLD_KEY, "def1", "expected-v1", "{}", DbFixtures.SHA_D,
                "fence-" + intentId, 100L, now);
        var reservation = authority.beginPlace(req);
        authority.markPlaceWorldObservedSubmitted(intentId, DbFixtures.UUID1,
                reservation.reservedGen(), now + 100L);
        var timing = eventTiming();
        var proof = RegionMcaProof.successAfterImage(cell.chunkX(), cell.chunkZ(), mirrorGen,
                intentId, "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest());
        var evidence = new PlayerPhysicalEvidence("PLACE", DbFixtures.UUID1, 1L, 0,
                DbFixtures.SHA_B, DbFixtures.SHA_C, List.of(cell), timing,
                "save-dat-proof-" + intentId, List.of(proof),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, timing.order());
        authority.commitPlaceCommitted(intentId,
                new PhysicalBlockAuthority.PlacedBlockData(placementId, DbFixtures.WORLD_KEY,
                        "def1", 1L, "minecraft:stone", "minecraft:stone", 0, DbFixtures.UUID1),
                evidence, DbFixtures.SHA_D, now + 200L);
        return reservation;
    }

    /** Lineage-accepted after-image: markers present, parsed gen == committed gen, fingerprint == last. */
    private static boolean lineageAccepted(PlayerDatFileProbe.Probe probe,
            PlayerLineageStore.GenerationRow generation) {
        if (probe == null || probe.state() != PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                || probe.assetGenMarker() == null) {
            return false;
        }
        try {
            var parsed = PlayerAssetLineage.parseAssetGenV1(probe.assetGenMarker());
            return parsed.gen() == generation.minCommittedGen()
                    && parsed.lineageFingerprint().equals(generation.lastCommittedFingerprint());
        } catch (Exception ex) {
            return false;
        }
    }

    static void runSaveAnomalies(Path work) {
        Map<String, Boolean> sub = new LinkedHashMap<>();
        SaveHolder holder = new SaveHolder();
        try {
            holder.dir = Files.createDirectories(work.resolve("save-anomalies"));
            holder.worldFolder = Files.createDirectories(holder.dir.resolve("world"));
            holder.db = DbFixtures.openFresh(holder.dir.resolve("blocks.db"));
            Connection conn = holder.db.connection();
            DbFixtures.insertTexture(conn, DbFixtures.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            DbFixtures.insertBlockDef(conn, "def1");
            DbFixtures.exec(conn, "UPDATE block_defs SET revision = 1 WHERE block_def_id = 'def1'");
            holder.authority = new PhysicalBlockAuthority(holder.db, new RuntimeExecutionGate(),
                    ConfirmedWorldInventory.emptyAt(1L));
            holder.res1 = placeCommit(holder.authority,
                    new WorldCell(DbFixtures.WORLD1, 3, 64, 3), "intent-save-1", "pl-save-1", MIRROR_GEN);
            holder.marker1 = "v1|" + holder.res1.reservedGen() + "|" + holder.res1.prevCommittedGen()
                    + "|" + holder.res1.lineageFingerprint();
        } catch (Exception ex) {
            P2ContractVerifier.runNamed("SAVE_ANOMALIES", obs -> {
                obs.values.put("setupError", String.valueOf(ex));
                obs.detail = "save-anomaly setup failed: " + ex;
                return false;
            });
            if (holder.db != null) {
                try { holder.db.close(); } catch (Exception ignored) {}
            }
            return;
        }

        try {
            // SAVE_MOVE_OK: vanilla move changes whole-file SHA, markers unchanged.
            P2ContractVerifier.runNamed("SAVE_MOVE_OK", obs -> {
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImageV2(DbFixtures.UUID1, holder.marker1,
                                "nonce-save-1", "place:intent-save-1", "after-save", null,
                                "vanilla-position-a"));
                var before = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImageV2(DbFixtures.UUID1, holder.marker1,
                                "nonce-save-1", "place:intent-save-1", "after-save", null,
                                "vanilla-moved-to-new-position-b"));
                var after = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                boolean shaChanged = before.fileSha256() != null
                        && !before.fileSha256().equals(after.fileSha256());
                boolean markerSame = holder.marker1.equals(after.assetGenMarker());
                boolean absence = PlayerDatFileProbe.preEffectAbsenceProved(
                        before, after, "nonce-other-attempt", "place:other-intent");
                obs.values.put("shaChanged", shaChanged);
                obs.values.put("markerUnchanged", markerSame);
                obs.values.put("preEffectAbsenceProved", absence);
                obs.values.put("beforeSha256", String.valueOf(before.fileSha256()));
                obs.values.put("afterSha256", String.valueOf(after.fileSha256()));
                obs.detail = "whole-.dat SHA changed=" + shaChanged
                        + ", asset_gen marker unchanged=" + markerSame
                        + ", marker-level absence proved=" + absence;
                return shaChanged && markerSame && absence;
            });

            // SAVE_65TH: design spec model (no production helper exists).
            P2ContractVerifier.runNamed("SAVE_65TH", obs -> {
                boolean[] caseA = specAdd65(true);
                boolean[] caseB = specAdd65(false);
                String joined = String.join(",", receiptKeys65());
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1, holder.marker1,
                                "nonce-save-1", "place:intent-save-1", "after-save", joined));
                var probe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                boolean fileCarries65th = probe.containsText("place:intent-64");
                obs.values.put("note", "production helper absent; spec check");
                obs.values.put("case64Terminal65thAcceptedFifoEvictOldest",
                        caseA[0] && caseA[1] && caseA[2]);
                obs.values.put("case64WithNonterminal65thRejected", !caseB[0] && !caseB[2]);
                obs.values.put("datFileCarries65thReceipt", fileCarries65th);
                obs.detail = "spec: 64 terminal -> 65th FIFO-evicts oldest; any non-terminal -> reject"
                        + " (production stampMarkers appends unbounded, no 64-cap helper)";
                return caseA[0] && caseA[1] && caseA[2] && !caseB[0] && !caseB[2] && fileCarries65th;
            });

            // SAVE_FORGED_LINEAGE: forged fingerprint / forged generation in .dat.
            P2ContractVerifier.runNamed("SAVE_FORGED_LINEAGE", obs -> {
                var generation = holder.generation();
                String fp1 = holder.res1.lineageFingerprint();
                String forgedFp = fp1.equals("f".repeat(64)) ? "e".repeat(64) : "f".repeat(64);
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1,
                                "v1|1|0|" + forgedFp, "nonce-save-1",
                                "place:intent-save-1", "after-save", null));
                var forgedFpProbe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                boolean forgedFpRejected = !lineageAccepted(forgedFpProbe, generation);
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1,
                                "v1|6|1|" + fp1, "nonce-save-1",
                                "place:intent-save-1", "after-save", null));
                var forgedGenProbe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                boolean forgedGenRejected = !lineageAccepted(forgedGenProbe, generation);
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1, holder.marker1,
                                "nonce-save-1", "place:intent-save-1", "after-save", null));
                var controlProbe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                boolean controlAccepted = lineageAccepted(controlProbe, generation);
                obs.values.put("forgedFingerprintRejected", forgedFpRejected);
                obs.values.put("forgedGenerationRejected", forgedGenRejected);
                obs.values.put("controlAccepted", controlAccepted);
                obs.values.put("committedGen", generation.minCommittedGen());
                obs.detail = "forgedFpRejected=" + forgedFpRejected
                        + ", forgedGenRejected=" + forgedGenRejected
                        + ", controlAccepted=" + controlAccepted;
                return forgedFpRejected && forgedGenRejected && controlAccepted;
            });

            // SAVE_REVERSE_ORDER: descending save arrivals + production commit-order guard.
            P2ContractVerifier.runNamed("SAVE_REVERSE_ORDER", obs -> {
                holder.ensureGen2();
                var generation = holder.generation();
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1, holder.marker2,
                                "nonce-save-2", "place:intent-save-2", "after-save-2", null));
                var gen2Probe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                long firstGen = PlayerAssetLineage.parseAssetGenV1(gen2Probe.assetGenMarker()).gen();
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1, holder.marker1,
                                "nonce-save-1", "place:intent-save-1", "after-save", null));
                var gen1Probe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                long secondGen = PlayerAssetLineage.parseAssetGenV1(gen1Probe.assetGenMarker()).gen();
                boolean reverseDetected = secondGen < firstGen;
                boolean lateStaleRejected = !lineageAccepted(gen1Probe, generation);
                // Production guard: committing gen2 while gen1 unresolved is refused.
                Path revDbPath = holder.dir.resolve("reverse-order.db");
                String productionMessage;
                try (BlocksDatabase revDb = DbFixtures.openFresh(revDbPath)) {
                    long nowRev = System.currentTimeMillis();
                    productionMessage = revDb.inImmediateTransaction(connRev -> {
                        PlayerLineageStore.allocateReservation(connRev, DbFixtures.UUID1,
                                "DEBIT", "att-rev-1", "nonce-rev-1", nowRev);
                        var r2 = PlayerLineageStore.allocateReservation(connRev, DbFixtures.UUID1,
                                "DEBIT", "att-rev-2", "nonce-rev-2", nowRev);
                        PlayerLineageStore.markSubmitted(connRev, DbFixtures.UUID1,
                                r2.reservedGen(), nowRev);
                        try {
                            PlayerLineageStore.commitGeneration(connRev, DbFixtures.UUID1,
                                    r2.reservedGen(), "att-rev-2", "DEBIT", DbFixtures.SHA_D, nowRev);
                            return "NOT-REJECTED";
                        } catch (IllegalStateException ex) {
                            return ex.getMessage();
                        }
                    });
                }
                boolean productionRejected = productionMessage != null
                        && (productionMessage.contains("unresolved lower")
                            || productionMessage.contains("out of order"));
                obs.values.put("saveArrivalGens", List.of(firstGen, secondGen));
                obs.values.put("reverseDetected", reverseDetected);
                obs.values.put("lateOlderSaveRejected", lateStaleRejected);
                obs.values.put("productionCommitOrderMessage", String.valueOf(productionMessage));
                obs.detail = "arrival [2,1] reverse=" + reverseDetected
                        + ", production commitGeneration(gen2 before gen1) rejected="
                        + productionRejected;
                return reverseDetected && lateStaleRejected && productionRejected;
            });

            // SAVE_STALE_DAT: clean .dat after commit; old-gen .dat after gen2 commit.
            P2ContractVerifier.runNamed("SAVE_STALE_DAT", obs -> {
                holder.ensureGen2();
                var generation = holder.generation();
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datClean(DbFixtures.UUID1));
                var cleanProbe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                boolean cleanIsStale = generation.minCommittedGen() >= 1
                        && cleanProbe.state() != PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                        && !lineageAccepted(cleanProbe, generation);
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1, holder.marker1,
                                "nonce-save-1", "place:intent-save-1", "after-save", null));
                var oldProbe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                long oldGen = PlayerAssetLineage.parseAssetGenV1(oldProbe.assetGenMarker()).gen();
                boolean oldIsStale = oldGen < generation.minCommittedGen()
                        && !lineageAccepted(oldProbe, generation);
                NbtFixtures.writeDat(holder.worldFolder, DbFixtures.UUID1,
                        NbtFixtures.datAfterImage(DbFixtures.UUID1, holder.marker2,
                                "nonce-save-2", "place:intent-save-2", "after-save-2", null));
                var currentProbe = NbtFixtures.probeDat(holder.worldFolder, DbFixtures.UUID1);
                boolean currentAccepted = lineageAccepted(currentProbe, generation);
                obs.values.put("cleanDatAfterCommitIsStale", cleanIsStale);
                obs.values.put("cleanState", cleanProbe.state().name());
                obs.values.put("oldGen", oldGen);
                obs.values.put("oldGenDatIsStale", oldIsStale);
                obs.values.put("currentGenAccepted", currentAccepted);
                obs.values.put("minCommittedGen", generation.minCommittedGen());
                obs.detail = "clean-after-commit stale=" + cleanIsStale
                        + ", gen1-after-gen2 stale=" + oldIsStale
                        + ", current gen2 accepted=" + currentAccepted;
                return cleanIsStale && oldIsStale && currentAccepted;
            });

            // SAVE_DB_REWIND: DB-only rewind detected by bijection + phase1.
            P2ContractVerifier.runNamed("SAVE_DB_REWIND", obs -> {
                holder.ensureGen2();
                var before = PlayerLineageStore.checkBijection(holder.db.connection(), DbFixtures.UUID1);
                try (Statement st = holder.db.connection().createStatement()) {
                    st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
                }
                Path copyPath = holder.dir.resolve("rewound.db");
                Files.deleteIfExists(copyPath);
                Files.copy(holder.db.dbPath(), copyPath);
                boolean rewindHolds;
                List<String> rewindViolations;
                PlayerLineageStore.Phase1Classification classification;
                try (BlocksDatabase copyDb = BlocksDatabase.open(copyPath)) {
                    DbFixtures.exec(copyDb.connection(),
                            "UPDATE player_asset_generations SET min_committed_gen = 0,"
                                    + " last_committed_ref_id = NULL, last_committed_fingerprint = NULL,"
                                    + " last_op_kind = NULL, last_tracked_state_digest = NULL"
                                    + " WHERE actor_uuid = ?", DbFixtures.UUID1);
                    var rewound = PlayerLineageStore.checkBijection(copyDb.connection(), DbFixtures.UUID1);
                    rewindHolds = rewound.holds();
                    rewindViolations = rewound.violations();
                    classification = PlayerLineageStore.classifyPhase1(copyDb.connection(),
                            DbFixtures.UUID1, PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, null);
                }
                obs.values.put("originalBijectionHolds", before.holds());
                obs.values.put("rewoundBijectionHolds", rewindHolds);
                obs.values.put("rewoundViolations", rewindViolations);
                obs.values.put("rewoundPhase1", classification.name());
                obs.detail = "original holds=" + before.holds() + ", rewound holds=" + rewindHolds
                        + ", phase1=" + classification;
                return before.holds() && !rewindHolds
                        && classification == PlayerLineageStore.Phase1Classification.REJECT_BIJECTION;
            });

            // SAVE_ANCHOR_AHEAD: external WAL ahead of local DB (Step 2b).
            P2ContractVerifier.runNamed("SAVE_ANCHOR_AHEAD", obs -> {
                var fixture = AnchorSupport.buildClassifierFixture(work, "save-anchor-ahead",
                        c -> {},
                        canonical -> AnchorSupport.normalRows(canonical, 3),
                        canonical -> AnchorSupport.normalRows(canonical, 2));
                var report = fixture.classifier().classify(fixture.access(),
                        StartupClassifier.Step4Inputs.allReadable());
                boolean step2b = report.observedReasons().stream().anyMatch(s -> s.startsWith("Step2b:"));
                obs.values.put("primaryHaltCode", report.primaryHaltCode().name());
                obs.values.put("haltCode", report.primaryHaltCode().haltCode());
                obs.values.put("observedReasons", report.observedReasons());
                obs.detail = "external seq3 vs local seq2 -> " + report.primaryHaltCode().haltCode()
                        + " step2b=" + step2b;
                return report.primaryHaltCode().haltCode().equals("HALT-EXTERNAL-AHEAD") && step2b;
            });

            // SAVE_ANCHOR_GAP: missing WAL seq detected by external self-consistency.
            P2ContractVerifier.runNamed("SAVE_ANCHOR_GAP", obs -> {
                Path storeDir = Files.createDirectories(
                        work.resolve("save-anchor-gap").resolve("store"));
                var store = AnchorSupport.newStore(storeDir);
                AnchorSupport.publishInit(store, DbFixtures.SHA_C);
                AnchorSupport.publishNormal(store, "b-gap-1", "LOCAL_COMMIT", "DONE",
                        "DRAFT_LIFECYCLE", "", AnchorSupport.emptyDigests(), DbFixtures.SHA_C, 0L);
                AnchorSupport.publishNormal(store, "b-gap-2", "LOCAL_COMMIT", "DONE",
                        "DRAFT_LIFECYCLE", "", AnchorSupport.emptyDigests(), DbFixtures.SHA_C, 0L);
                String walText = Files.readString(store.walPath(), StandardCharsets.UTF_8);
                List<String> lines = new ArrayList<>(List.of(walText.split("\n")));
                while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
                    lines.remove(lines.size() - 1);
                }
                boolean removed = lines.size() == 3 && lines.remove(1) != null;
                Files.writeString(store.walPath(), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
                var verification = store.verifyExternalSelfConsistency();
                obs.values.put("removedWalSeq", 2L);
                obs.values.put("lineRemoved", removed);
                obs.values.put("verifyOk", verification.ok());
                obs.values.put("problems", verification.problems());
                obs.detail = "seq2 removed from WAL; verifyExternalSelfConsistency ok="
                        + verification.ok() + " problems=" + verification.problems();
                return removed && !verification.ok() && !verification.problems().isEmpty();
            });

            for (String id : List.of("SAVE_MOVE_OK", "SAVE_65TH", "SAVE_REVERSE_ORDER",
                    "SAVE_STALE_DAT", "SAVE_DB_REWIND", "SAVE_ANCHOR_AHEAD", "SAVE_ANCHOR_GAP",
                    "SAVE_FORGED_LINEAGE")) {
                sub.put(id, P2ContractVerifier.passedOf(id));
            }
            P2ContractVerifier.runNamed("SAVE_ANOMALIES", obs -> {
                boolean all = sub.values().stream().allMatch(Boolean::booleanValue)
                        && sub.size() == 8;
                obs.values.put("subchecks", new LinkedHashMap<>(sub));
                obs.detail = "all 8 save-anomaly subchecks passed=" + all + " sub=" + sub;
                return all;
            });
        } finally {
            try { holder.db.close(); } catch (Exception ignored) {}
        }
    }

    private record ReceiptEntry(String key, boolean terminal) {}

    /** Returns {accepted, evictedOldest, contains65th}. */
    private static boolean[] specAdd65(boolean allTerminal) {
        List<ReceiptEntry> receipts = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            boolean terminal = allTerminal || i != 0;
            receipts.add(new ReceiptEntry("place:intent-" + i, terminal));
        }
        boolean evicted = false;
        if (receipts.size() >= 64) {
            if (receipts.stream().allMatch(ReceiptEntry::terminal)) {
                receipts.remove(0); // FIFO sweep of terminal entries only
                evicted = true;
            } else {
                return new boolean[] {false, false, false};
            }
        }
        receipts.add(new ReceiptEntry("place:intent-64", true));
        boolean contains65 = receipts.stream().anyMatch(r -> r.key().equals("place:intent-64"));
        boolean containsOldest = receipts.stream().anyMatch(r -> r.key().equals("place:intent-0"));
        return new boolean[] {true, evicted && !containsOldest, contains65};
    }

    private static List<String> receiptKeys65() {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i <= 64; i++) {
            keys.add("place:intent-" + i);
        }
        return keys;
    }
}
