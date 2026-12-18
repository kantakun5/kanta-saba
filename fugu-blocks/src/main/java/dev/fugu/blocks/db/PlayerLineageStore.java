package dev.fugu.blocks.db;

import dev.fugu.blocks.model.PlayerAssetLineage;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Player asset lineage store (B-233b design 3.3): {@code player_asset_generations}
 * + {@code player_asset_gen_reservations} reads, the first-transaction atomic
 * generation+reservation creation, reservation state transitions, committed
 * generation promotion, {@code live_state_ver} computation/updating, the
 * 1-to-1 ActorLineageBijection check and phase-1 G0/G1/G2 classification.
 *
 * <p>Allocation/commit methods require an active caller transaction
 * ({@code BEGIN IMMEDIATE} via {@link BlocksDatabase#inImmediateTransaction}):
 * the generation-row creation (or next_alloc CAS) and the reservation INSERT
 * are one atomic unit -- an autoCommit connection is refused so a crash can
 * never leave a generation row without its reservation (or vice versa).
 *
 * <p>Lineage fingerprint (design 3.3):
 * {@code SHA256(CanonicalJson({actorUuid, opKind, attemptRefId, reservedGen,
 * prevCommittedGen, saveNonce, prevLineageFingerprint}))}. While
 * {@code min_committed_gen == 0} every reservation uses
 * {@code prevCommittedGen=0} and
 * {@code prevLineageFingerprint=GENESIS_LINEAGE_FINGERPRINT(actor)} -- a burned
 * NO_EFFECT generation never changes the lineage root.
 */
public final class PlayerLineageStore {
    private PlayerLineageStore() {}

    /** One {@code player_asset_generations} row. */
    public record GenerationRow(
            String actorUuid,
            long nextAllocGen,
            long minCommittedGen,
            String lastCommittedRefId,
            String lastCommittedFingerprint,
            String lastOpKind,
            String lastTrackedStateDigest,
            long updatedEpochMs) {}

    /** One {@code player_asset_gen_reservations} row. */
    public record ReservationRow(
            String actorUuid,
            long reservedGen,
            String opKind,
            String attemptRefId,
            String saveNonce,
            long prevCommittedGen,
            String prevLineageFingerprint,
            String lineageFingerprint,
            String reservationState,
            long createdEpochMs,
            long updatedEpochMs) {}

    /** 1-to-1 ActorLineageBijection outcome with human-readable violations. */
    public record BijectionResult(boolean holds, List<String> violations) {
        public BijectionResult {
            violations = List.copyOf(violations);
        }
    }

    /** Phase-1 genesis classification (G0 pure / G1 no-effect history / G2 current unexercised). */
    public enum Phase1Classification {
        G0,
        G1,
        G2,
        REJECT_PROBE_NOT_CLEAN,
        REJECT_GENERATION_MISMATCH,
        REJECT_BIJECTION,
        REJECT_LINEAGE_STATE
    }

    // ------------------------------------------------------------------ reads

    public static Optional<GenerationRow> findGeneration(Connection connection, String actorUuid)
            throws SQLException {
        validateUuid(actorUuid);
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT actor_uuid, next_alloc_gen, min_committed_gen, last_committed_ref_id,"
                        + " last_committed_fingerprint, last_op_kind, last_tracked_state_digest,"
                        + " updated_epoch_ms FROM player_asset_generations WHERE actor_uuid = ?")) {
            ps.setString(1, actorUuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new GenerationRow(
                        rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8)));
            }
        }
    }

    public static List<ReservationRow> listReservations(Connection connection, String actorUuid)
            throws SQLException {
        validateUuid(actorUuid);
        List<ReservationRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT actor_uuid, reserved_gen, op_kind, attempt_ref_id, save_nonce,"
                        + " prev_committed_gen, prev_lineage_fingerprint, lineage_fingerprint,"
                        + " reservation_state, created_epoch_ms, updated_epoch_ms"
                        + " FROM player_asset_gen_reservations WHERE actor_uuid = ? ORDER BY reserved_gen ASC")) {
            ps.setString(1, actorUuid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new ReservationRow(
                            rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getLong(6), rs.getString(7), rs.getString(8),
                            rs.getString(9), rs.getLong(10), rs.getLong(11)));
                }
            }
        }
        return out;
    }

    public static Optional<ReservationRow> findReservation(
            Connection connection, String actorUuid, long reservedGen) throws SQLException {
        for (ReservationRow row : listReservations(connection, actorUuid)) {
            if (row.reservedGen() == reservedGen) {
                return Optional.of(row);
            }
        }
        return Optional.empty();
    }

    // -------------------------------------------------------------- allocation

    /** Computes the lineage fingerprint for a prospective reservation (design 3.3 formula). */
    public static String computeLineageFingerprint(
            String actorUuid, String opKind, String attemptRefId, long reservedGen,
            long prevCommittedGen, String saveNonce, String prevLineageFingerprint) {
        validateUuid(actorUuid);
        validateOpKind(opKind);
        requireNonBlank(attemptRefId, "attemptRefId");
        requireNonBlank(saveNonce, "saveNonce");
        if (reservedGen < 1 || prevCommittedGen < 0 || prevCommittedGen >= reservedGen) {
            throw new IllegalArgumentException("reservedGen/prevCommittedGen range invalid");
        }
        if (!CustomBlockContract.isValidSha256(prevLineageFingerprint)) {
            throw new IllegalArgumentException("prevLineageFingerprint must be 64 lowercase hex");
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("actorUuid", actorUuid);
        canonical.put("opKind", opKind);
        canonical.put("attemptRefId", attemptRefId);
        canonical.put("reservedGen", reservedGen);
        canonical.put("prevCommittedGen", prevCommittedGen);
        canonical.put("saveNonce", saveNonce);
        canonical.put("prevLineageFingerprint", prevLineageFingerprint);
        return Sha256.hexOfUtf8(CanonicalJson.encode(canonical));
    }

    /**
     * Allocates the next reserved generation inside the caller's transaction.
     * First-ever allocation atomically creates the generation row
     * ({@code next_alloc_gen=2, min_committed_gen=0}) and reservation gen 1.
     * A pre-existing {@code (min=0,next=1)} row is advanced the same way.
     * Later allocations CAS {@code next_alloc_gen} and insert the reservation.
     * {@code expectedFingerprintOrNull} may pin the computed fingerprint; a
     * mismatch aborts the transaction content (exception before any INSERT of
     * the reservation -- caller rolls back).
     */
    public static ReservationRow allocateReservation(
            Connection connection, String actorUuid, String opKind,
            String attemptRefId, String saveNonce,
            String expectedFingerprintOrNull, long nowEpochMs) throws SQLException {
        requireInTransaction(connection);
        validateUuid(actorUuid);
        validateOpKind(opKind);
        requireNonBlank(attemptRefId, "attemptRefId");
        requireNonBlank(saveNonce, "saveNonce");
        if (nowEpochMs < 0) {
            throw new IllegalArgumentException("nowEpochMs must be >= 0");
        }
        Optional<GenerationRow> existing = findGeneration(connection, actorUuid);
        long reservedGen;
        long prevCommittedGen;
        String prevFingerprint;
        if (existing.isEmpty()) {
            reservedGen = 1L;
            prevCommittedGen = 0L;
            prevFingerprint = PlayerAssetLineage.genesisFingerprint(actorUuid);
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO player_asset_generations(actor_uuid, next_alloc_gen, min_committed_gen,"
                            + " last_committed_ref_id, last_committed_fingerprint, last_op_kind,"
                            + " last_tracked_state_digest, updated_epoch_ms)"
                            + " VALUES (?, 2, 0, NULL, NULL, NULL, NULL, ?)")) {
                ps.setString(1, actorUuid);
                ps.setLong(2, nowEpochMs);
                ps.executeUpdate();
            }
        } else {
            GenerationRow generation = existing.get();
            reservedGen = generation.nextAllocGen();
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE player_asset_generations SET next_alloc_gen = ?, updated_epoch_ms = ?"
                            + " WHERE actor_uuid = ? AND next_alloc_gen = ?")) {
                ps.setLong(1, reservedGen + 1);
                ps.setLong(2, nowEpochMs);
                ps.setString(3, actorUuid);
                ps.setLong(4, reservedGen);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                throw new IllegalStateException("next_alloc_gen CAS failed for actor " + actorUuid);
            }
            if (generation.minCommittedGen() == 0L) {
                prevCommittedGen = 0L;
                prevFingerprint = PlayerAssetLineage.genesisFingerprint(actorUuid);
            } else {
                prevCommittedGen = generation.minCommittedGen();
                prevFingerprint = generation.lastCommittedFingerprint();
                if (prevFingerprint == null) {
                    throw new IllegalStateException(
                            "committed generation without last_committed_fingerprint: " + actorUuid);
                }
            }
        }
        String fingerprint = computeLineageFingerprint(actorUuid, opKind, attemptRefId,
                reservedGen, prevCommittedGen, saveNonce, prevFingerprint);
        if (expectedFingerprintOrNull != null && !expectedFingerprintOrNull.equals(fingerprint)) {
            throw new IllegalArgumentException("lineage fingerprint mismatch: expected "
                    + expectedFingerprintOrNull + " computed " + fingerprint);
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO player_asset_gen_reservations(actor_uuid, reserved_gen, op_kind,"
                        + " attempt_ref_id, save_nonce, prev_committed_gen, prev_lineage_fingerprint,"
                        + " lineage_fingerprint, reservation_state, created_epoch_ms, updated_epoch_ms)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RESERVED', ?, ?)")) {
            ps.setString(1, actorUuid);
            ps.setLong(2, reservedGen);
            ps.setString(3, opKind);
            ps.setString(4, attemptRefId);
            ps.setString(5, saveNonce);
            ps.setLong(6, prevCommittedGen);
            ps.setString(7, prevFingerprint);
            ps.setString(8, fingerprint);
            ps.setLong(9, nowEpochMs);
            ps.setLong(10, nowEpochMs);
            ps.executeUpdate();
        }
        return new ReservationRow(actorUuid, reservedGen, opKind, attemptRefId, saveNonce,
                prevCommittedGen, prevFingerprint, fingerprint, "RESERVED", nowEpochMs, nowEpochMs);
    }

    /** Allocation with internally computed fingerprint (no pin). */
    public static ReservationRow allocateReservation(
            Connection connection, String actorUuid, String opKind,
            String attemptRefId, String saveNonce, long nowEpochMs) throws SQLException {
        return allocateReservation(connection, actorUuid, opKind, attemptRefId, saveNonce, null, nowEpochMs);
    }

    // ------------------------------------------------------------- transitions

    /** CAS reservation state transition; exactly one row must change. */
    public static ReservationRow transitionReservationState(
            Connection connection, String actorUuid, long reservedGen,
            String fromState, String toState, long nowEpochMs) throws SQLException {
        requireInTransaction(connection);
        validateUuid(actorUuid);
        requireNonBlank(fromState, "fromState");
        requireNonBlank(toState, "toState");
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE player_asset_gen_reservations SET reservation_state = ?, updated_epoch_ms = ?"
                        + " WHERE actor_uuid = ? AND reserved_gen = ? AND reservation_state = ?")) {
            ps.setString(1, toState);
            ps.setLong(2, nowEpochMs);
            ps.setString(3, actorUuid);
            ps.setLong(4, reservedGen);
            ps.setString(5, fromState);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("reservation state CAS failed: actor=" + actorUuid
                    + " gen=" + reservedGen + " from=" + fromState + " updated=" + updated);
        }
        return findReservation(connection, actorUuid, reservedGen)
                .orElseThrow(() -> new IllegalStateException("reservation vanished after transition"));
    }

    public static ReservationRow markSubmitted(Connection connection, String actorUuid, long reservedGen,
            long nowEpochMs) throws SQLException {
        return transitionReservationState(connection, actorUuid, reservedGen, "RESERVED", "SUBMITTED", nowEpochMs);
    }

    /** Pre-submit proven-unexercised close: RESERVED -> NO_EFFECT (generation stays burned). */
    public static ReservationRow markNoEffect(Connection connection, String actorUuid, long reservedGen,
            long nowEpochMs) throws SQLException {
        return transitionReservationState(connection, actorUuid, reservedGen, "RESERVED", "NO_EFFECT", nowEpochMs);
    }

    /** UNKNOWN quarantine from RESERVED or SUBMITTED (never back to NO_EFFECT afterwards). */
    public static ReservationRow markUnknown(Connection connection, String actorUuid, long reservedGen,
            long nowEpochMs) throws SQLException {
        requireInTransaction(connection);
        validateUuid(actorUuid);
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE player_asset_gen_reservations SET reservation_state = 'UNKNOWN', updated_epoch_ms = ?"
                        + " WHERE actor_uuid = ? AND reserved_gen = ?"
                        + " AND reservation_state IN ('RESERVED','SUBMITTED')")) {
            ps.setLong(1, nowEpochMs);
            ps.setString(2, actorUuid);
            ps.setLong(3, reservedGen);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("reservation UNKNOWN transition failed: actor=" + actorUuid
                    + " gen=" + reservedGen);
        }
        return findReservation(connection, actorUuid, reservedGen)
                .orElseThrow(() -> new IllegalStateException("reservation vanished after UNKNOWN"));
    }

    /**
     * Committed promotion in the caller's transaction: reservation
     * {@code SUBMITTED -> COMMITTED} plus generation
     * {@code min_committed_gen}/{@code last_*} alignment (design 3.3 step 6).
     * {@code trackedStateDigestOrNull} may be null (then {@code last_tracked_state_digest}
     * is left as-is only when min was already >= 1 -- for the first commit the
     * caller must supply it to satisfy the generation CHECK).
     */
    public static void commitGeneration(
            Connection connection, String actorUuid, long reservedGen,
            String committedRefId, String opKind, String trackedStateDigestOrNull,
            long nowEpochMs) throws SQLException {
        requireInTransaction(connection);
        validateUuid(actorUuid);
        validateOpKind(opKind);
        requireNonBlank(committedRefId, "committedRefId");
        ReservationRow reservation = findReservation(connection, actorUuid, reservedGen)
                .orElseThrow(() -> new IllegalStateException("reservation missing: gen=" + reservedGen));
        if (!"SUBMITTED".equals(reservation.reservationState())) {
            throw new IllegalStateException("commit requires SUBMITTED reservation, got "
                    + reservation.reservationState());
        }
        if (!opKind.equals(reservation.opKind())) {
            throw new IllegalArgumentException("opKind mismatch: caller=" + opKind
                    + " reservation=" + reservation.opKind());
        }
        GenerationRow generation = findGeneration(connection, actorUuid)
                .orElseThrow(() -> new IllegalStateException("generation row missing for committed reservation"));
        // Strict commit order (P1-5): the reservation must chain from the current
        // committed root -- prev_committed_gen == min_committed_gen (the next
        // generation in line to be committed). A reservation allocated against an
        // older root can never be promoted out of order.
        if (reservation.prevCommittedGen() != generation.minCommittedGen()) {
            throw new IllegalStateException("commit out of order: reservation prev_committed_gen="
                    + reservation.prevCommittedGen() + " != min_committed_gen=" + generation.minCommittedGen()
                    + " (gen=" + reservedGen + ")");
        }
        // No lower generation may still be unresolved (RESERVED/SUBMITTED): those
        // are not yet terminally resolved (NO_EFFECT/UNKNOWN quarantine closes a
        // lower attempt without moving the committed root, so they do not block).
        long unresolvedLower;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM player_asset_gen_reservations WHERE actor_uuid = ?"
                        + " AND reserved_gen < ? AND reservation_state IN ('RESERVED','SUBMITTED')")) {
            ps.setString(1, actorUuid);
            ps.setLong(2, reservedGen);
            try (ResultSet rs = ps.executeQuery()) {
                unresolvedLower = rs.next() ? rs.getLong(1) : 0L;
            }
        }
        if (unresolvedLower != 0L) {
            throw new IllegalStateException("commit blocked by " + unresolvedLower
                    + " unresolved lower generation(s) below gen=" + reservedGen);
        }
        String trackedDigest = trackedStateDigestOrNull;
        if (trackedDigest == null) {
            trackedDigest = generation.lastTrackedStateDigest();
        }
        if (trackedDigest != null && !CustomBlockContract.isValidSha256(trackedDigest)) {
            throw new IllegalArgumentException("trackedStateDigest must be 64 lowercase hex");
        }
        int genUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE player_asset_generations SET min_committed_gen = ?, last_committed_ref_id = ?,"
                        + " last_committed_fingerprint = ?, last_op_kind = ?, last_tracked_state_digest = ?,"
                        + " updated_epoch_ms = ? WHERE actor_uuid = ? AND min_committed_gen = ?"
                        + " AND min_committed_gen < ?")) {
            ps.setLong(1, reservedGen);
            ps.setString(2, committedRefId);
            ps.setString(3, reservation.lineageFingerprint());
            ps.setString(4, opKind);
            ps.setString(5, trackedDigest);
            ps.setLong(6, nowEpochMs);
            ps.setString(7, actorUuid);
            ps.setLong(8, reservation.prevCommittedGen());
            ps.setLong(9, reservedGen);
            genUpdated = ps.executeUpdate();
        }
        if (genUpdated != 1) {
            throw new IllegalStateException("generation commit CAS failed (min_committed_gen != prev_committed_gen): gen="
                    + reservedGen);
        }
        transitionReservationState(connection, actorUuid, reservedGen, "SUBMITTED", "COMMITTED", nowEpochMs);
    }

    // ------------------------------------------------------------ live_state_ver

    /**
     * {@code live_state_ver = SHA256(CanonicalLiveSaveState)} (design 3.3):
     * same-byte-count live-save change detection. The canonical byte form is
     * built by the live-state lanes; this store owns hashing/verification and
     * persisting the value onto attempt/intent rows.
     */
    public static String computeLiveStateVer(byte[] canonicalLiveSaveState) {
        Objects.requireNonNull(canonicalLiveSaveState, "canonicalLiveSaveState");
        return Sha256.hex(Sha256.digest(canonicalLiveSaveState));
    }

    public static boolean verifyLiveStateVer(String expectedLiveStateVer, byte[] canonicalLiveSaveState) {
        if (expectedLiveStateVer == null || canonicalLiveSaveState == null) {
            return false;
        }
        return expectedLiveStateVer.equals(computeLiveStateVer(canonicalLiveSaveState));
    }

    public static void updateAssetAttemptLiveStateVer(
            Connection connection, String attemptId, String liveStateVer) throws SQLException {
        requireInTransaction(connection);
        requireNonBlank(attemptId, "attemptId");
        validateSha(liveStateVer, "liveStateVer");
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE asset_attempts SET live_state_ver = ? WHERE attempt_id = ?")) {
            ps.setString(1, liveStateVer);
            ps.setString(2, attemptId);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("asset_attempts row missing for live_state_ver update: " + attemptId);
        }
    }

    public static void updatePlacedIntentLiveStateVer(
            Connection connection, String intentId, String liveStateVer) throws SQLException {
        requireInTransaction(connection);
        requireNonBlank(intentId, "intentId");
        validateSha(liveStateVer, "liveStateVer");
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE placed_block_intents SET live_state_ver = ? WHERE intent_id = ?")) {
            ps.setString(1, liveStateVer);
            ps.setString(2, intentId);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("placed_block_intents row missing for live_state_ver update: " + intentId);
        }
    }

    // --------------------------------------------------------------- bijection

    /**
     * ActorLineageBijection (design 3.3): every reservation pairs 1-to-1 with
     * its asset_attempt (DEBIT/GRANT) or placed_block_intent (PLACE) with
     * matching fields and an allowed state pair; reserved gens are contiguous
     * {@code 1..next_alloc_gen-1}; the prev-committed chain follows committed
     * reservations (NO_EFFECT gaps keep the previous committed root); no
     * orphan attempts/intents exist for the actor.
     */
    public static BijectionResult checkBijection(Connection connection, String actorUuid) throws SQLException {
        validateUuid(actorUuid);
        List<String> violations = new ArrayList<>();
        Optional<GenerationRow> generationOpt = findGeneration(connection, actorUuid);
        List<ReservationRow> reservations = listReservations(connection, actorUuid);

        if (generationOpt.isEmpty()) {
            if (!reservations.isEmpty()) {
                violations.add("reservations exist without player_asset_generations row");
            }
        } else {
            GenerationRow generation = generationOpt.get();
            long expectedCount = generation.nextAllocGen() - 1;
            if (reservations.size() != expectedCount) {
                violations.add("reservation count " + reservations.size()
                        + " != next_alloc_gen-1 (" + expectedCount + ")");
            }
            for (int i = 0; i < reservations.size(); i++) {
                if (reservations.get(i).reservedGen() != (long) (i + 1)) {
                    violations.add("reserved_gen not contiguous at index " + i
                            + ": " + reservations.get(i).reservedGen());
                    break;
                }
            }
        }

        String genesisFp = PlayerAssetLineage.genesisFingerprint(actorUuid);
        long expectedPrevCommitted = 0L;
        String expectedPrevFp = genesisFp;
        // Lowest generation still unresolved (RESERVED/SUBMITTED); -1 when none.
        // A COMMITTED reservation above it skipped an uncommitted lower generation.
        long lowestUnresolvedGen = -1L;
        for (ReservationRow reservation : reservations) {
            if (reservation.prevCommittedGen() != expectedPrevCommitted
                    || !expectedPrevFp.equals(reservation.prevLineageFingerprint())) {
                violations.add("prev lineage chain break at gen " + reservation.reservedGen()
                        + ": prev=(" + reservation.prevCommittedGen() + "," + reservation.prevLineageFingerprint()
                        + ") expected=(" + expectedPrevCommitted + "," + expectedPrevFp + ")");
            }
            if ("COMMITTED".equals(reservation.reservationState()) && lowestUnresolvedGen >= 0L) {
                violations.add("committed gen " + reservation.reservedGen()
                        + " skips unresolved lower gen " + lowestUnresolvedGen
                        + " (generation skip)");
            }
            String counterpartState = counterpartState(connection, reservation, violations);
            if (counterpartState != null && !allowedPair(reservation.reservationState(), counterpartState)) {
                violations.add("state pair not allowed at gen " + reservation.reservedGen() + ": reservation="
                        + reservation.reservationState() + " counterpart=" + counterpartState);
            }
            if ("COMMITTED".equals(reservation.reservationState())) {
                expectedPrevCommitted = reservation.reservedGen();
                expectedPrevFp = reservation.lineageFingerprint();
            } else if ("RESERVED".equals(reservation.reservationState())
                    || "SUBMITTED".equals(reservation.reservationState())) {
                if (lowestUnresolvedGen < 0L) {
                    lowestUnresolvedGen = reservation.reservedGen();
                }
            }
        }
        if (generationOpt.isPresent()
                && generationOpt.get().minCommittedGen() != expectedPrevCommitted) {
            violations.add("min_committed_gen=" + generationOpt.get().minCommittedGen()
                    + " != last committed reservation gen " + expectedPrevCommitted);
        }

        // Orphan counterparts for this actor.
        long orphanAttempts = count(connection,
                "SELECT COUNT(*) FROM asset_attempts a WHERE a.actor_uuid = ?"
                        + " AND NOT EXISTS (SELECT 1 FROM player_asset_gen_reservations r"
                        + " WHERE r.attempt_ref_id = a.attempt_id AND r.actor_uuid = a.actor_uuid)",
                actorUuid);
        if (orphanAttempts != 0) {
            violations.add("orphan asset_attempts rows for actor: " + orphanAttempts);
        }
        long orphanIntents = count(connection,
                "SELECT COUNT(*) FROM placed_block_intents i WHERE i.actor_uuid = ? AND i.op_kind = 'PLACE'"
                        + " AND NOT EXISTS (SELECT 1 FROM player_asset_gen_reservations r"
                        + " WHERE r.attempt_ref_id = i.intent_id AND r.actor_uuid = i.actor_uuid"
                        + " AND r.op_kind = 'PLACE')",
                actorUuid);
        if (orphanIntents != 0) {
            violations.add("orphan PLACE placed_block_intents rows for actor: " + orphanIntents);
        }
        return new BijectionResult(violations.isEmpty(), violations);
    }

    private static String counterpartState(
            Connection connection, ReservationRow reservation, List<String> violations) throws SQLException {
        if ("PLACE".equals(reservation.opKind())) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT op_kind, actor_uuid, expected_asset_gen, lineage_fingerprint, intent_state"
                            + " FROM placed_block_intents WHERE intent_id = ?")) {
                ps.setString(1, reservation.attemptRefId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        violations.add("missing PLACE intent counterpart for gen " + reservation.reservedGen());
                        return null;
                    }
                    if (!"PLACE".equals(rs.getString(1))
                            || !reservation.actorUuid().equals(rs.getString(2))
                            || !Objects.equals(rs.getObject(3) == null ? null : rs.getLong(3), reservation.reservedGen())
                            || !reservation.lineageFingerprint().equals(rs.getString(4))) {
                        violations.add("PLACE intent field mismatch at gen " + reservation.reservedGen());
                    }
                    return rs.getString(5);
                }
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT actor_uuid, action, expected_asset_gen, lineage_fingerprint, save_nonce, phase"
                        + " FROM asset_attempts WHERE attempt_id = ?")) {
            ps.setString(1, reservation.attemptRefId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    violations.add("missing asset_attempt counterpart for gen " + reservation.reservedGen());
                    return null;
                }
                if (!reservation.actorUuid().equals(rs.getString(1))
                        || !reservation.opKind().equals(rs.getString(2))
                        || rs.getLong(3) != reservation.reservedGen()
                        || !reservation.lineageFingerprint().equals(rs.getString(4))
                        || !reservation.saveNonce().equals(rs.getString(5))) {
                    violations.add("asset_attempt field mismatch at gen " + reservation.reservedGen());
                }
                return rs.getString(6);
            }
        }
    }

    private static boolean allowedPair(String reservationState, String counterpartState) {
        return switch (reservationState) {
            case "RESERVED" -> "PREPARED".equals(counterpartState) || "RESERVED".equals(counterpartState);
            case "SUBMITTED" -> "SUBMITTED".equals(counterpartState)
                    || "WORLD_OBSERVED".equals(counterpartState) || "MIRROR_PENDING".equals(counterpartState);
            case "COMMITTED" -> "PROVED".equals(counterpartState) || "COMMITTED".equals(counterpartState);
            case "NO_EFFECT" -> "NO_EFFECT".equals(counterpartState) || "ABORTED".equals(counterpartState);
            case "UNKNOWN" -> "UNKNOWN".equals(counterpartState);
            default -> false;
        };
    }

    // ------------------------------------------------------------ G0/G1/G2

    /**
     * Phase-1 (startup / pre-operation / PREPARED-unexercised) classification.
     * Requires {@code READABLE_CLEAN_NO_CUSTOM_MARKERS}; G2 additionally pins
     * the current attempt (max reserved gen, RESERVED pair, rest NO_EFFECT).
     * {@code currentAttemptRefIdOrNull} null disables the G2 branch.
     */
    public static Phase1Classification classifyPhase1(
            Connection connection, String actorUuid,
            PlayerDatProbeState probeState, String currentAttemptRefIdOrNull) throws SQLException {
        validateUuid(actorUuid);
        Objects.requireNonNull(probeState, "probeState");
        if (!probeState.isGenesisCandidate()) {
            return Phase1Classification.REJECT_PROBE_NOT_CLEAN;
        }
        Optional<GenerationRow> generationOpt = findGeneration(connection, actorUuid);
        List<ReservationRow> reservations = listReservations(connection, actorUuid);
        long actorPlaceOrAttemptRows = count(connection,
                "SELECT (SELECT COUNT(*) FROM asset_attempts WHERE actor_uuid = ?)"
                        + " + (SELECT COUNT(*) FROM placed_block_intents"
                        + " WHERE actor_uuid = ? AND op_kind = 'PLACE')",
                actorUuid, actorUuid);

        if (generationOpt.isEmpty()) {
            return (reservations.isEmpty() && actorPlaceOrAttemptRows == 0)
                    ? Phase1Classification.G0
                    : Phase1Classification.REJECT_GENERATION_MISMATCH;
        }
        GenerationRow generation = generationOpt.get();
        if (generation.minCommittedGen() == 0L && generation.nextAllocGen() == 1L
                && reservations.isEmpty() && actorPlaceOrAttemptRows == 0) {
            return Phase1Classification.G0;
        }
        if (generation.minCommittedGen() != 0L) {
            return Phase1Classification.REJECT_GENERATION_MISMATCH;
        }
        BijectionResult bijection = checkBijection(connection, actorUuid);
        if (!bijection.holds()) {
            return Phase1Classification.REJECT_BIJECTION;
        }
        if (reservations.isEmpty()) {
            return Phase1Classification.REJECT_LINEAGE_STATE;
        }
        // G2 first: current attempt is the max-gen RESERVED pair, all older are NO_EFFECT.
        if (currentAttemptRefIdOrNull != null) {
            ReservationRow last = reservations.get(reservations.size() - 1);
            boolean currentOk = currentAttemptRefIdOrNull.equals(last.attemptRefId())
                    && "RESERVED".equals(last.reservationState());
            boolean olderOk = true;
            for (int i = 0; i < reservations.size() - 1; i++) {
                if (!"NO_EFFECT".equals(reservations.get(i).reservationState())) {
                    olderOk = false;
                    break;
                }
            }
            if (currentOk && olderOk) {
                return Phase1Classification.G2;
            }
            if (currentAttemptRefIdOrNull.equals(last.attemptRefId())) {
                return Phase1Classification.REJECT_LINEAGE_STATE;
            }
        }
        boolean allNoEffect = reservations.stream()
                .allMatch(r -> "NO_EFFECT".equals(r.reservationState()));
        return allNoEffect ? Phase1Classification.G1 : Phase1Classification.REJECT_LINEAGE_STATE;
    }

    // ----------------------------------------------------------------- utils

    private static void requireInTransaction(Connection connection) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        if (connection.getAutoCommit()) {
            throw new IllegalStateException(
                    "lineage allocation/commit requires an explicit transaction "
                            + "(BlocksDatabase.inImmediateTransaction); autoCommit refused");
        }
    }

    private static void validateUuid(String actorUuid) {
        if (!CustomBlockContract.isValidCanonicalUuid(actorUuid)) {
            throw new IllegalArgumentException("actorUuid must be canonical lowercase UUID: " + actorUuid);
        }
    }

    private static void validateOpKind(String opKind) {
        if (!"PLACE".equals(opKind) && !"DEBIT".equals(opKind) && !"GRANT".equals(opKind)) {
            throw new IllegalArgumentException("opKind must be PLACE/DEBIT/GRANT: " + opKind);
        }
    }

    private static void validateSha(String value, String field) {
        if (!CustomBlockContract.isValidSha256(value)) {
            throw new IllegalArgumentException(field + " must be 64 lowercase hex");
        }
    }

    private static void requireNonBlank(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static long count(Connection connection, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }
}
