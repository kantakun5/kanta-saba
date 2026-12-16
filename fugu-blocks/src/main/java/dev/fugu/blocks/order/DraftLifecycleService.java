package dev.fugu.blocks.order;

import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Draft lifecycle writes (B-233b design 5.1, boundary domain
 * {@code DRAFT_LIFECYCLE} / {@code EXTERNAL_ASSET}).
 *
 * <p>Every {@code block_drafts}/{@code generation_requests}/{@code draft_assets}
 * write goes through this service on the caller's single-writer transaction
 * (the plugin lane wraps calls in the anchored {@code LOCAL_COMMIT} /
 * 2-phase boundary). Frozen rules enforced here:
 *
 * <ul>
 *   <li>At most 3 concurrently valid drafts per owner; absolute 24h TTL from
 *       creation that edits/undo/redo/resubmits never extend.</li>
 *   <li>Strict 6,000 ms generation rate, persisted in
 *       {@code generation_requests.accepted_epoch_ms} across all of the
 *       owner's drafts; {@code now < last} (clock rollback) also fails closed.</li>
 *   <li>{@code processing_gen} is monotonic on generate/edit/cancel/script/
 *       rename; generation results apply only under the
 *       {@code (processing_gen, active_request_id)} CAS — a late result is
 *       marked {@code REJECTED_STALE} and never overwrites the draft.</li>
 *   <li>Cancel is a local PRE_BOUNDARY first ({@code processing_gen+1},
 *       {@code active_request_id=NULL}, request {@code CANCELLED}, short fence
 *       on {@code gencancel:<requestId>}); the Worker HTTP cancel dispatch
 *       happens afterwards through the handoff permit (plugin lane).</li>
 *   <li>Discard/expiry close the draft and flip {@code draft_assets} rows
 *       {@code OPEN -> CLOSED} in the same TX, but never remove a physically
 *       {@code STORED} row from the confirmed inventory. Gateway deletion
 *       freezes the full {@code (draft_id, sha256)} target set first
 *       ({@code delete_phase='SUBMITTED'}, inventory unchanged), and only a
 *       proved absence of every targeted file plus the whole directory
 *       ({@code ABSENT_PROVED}) releases them as one diff
 *       ({@code PROVED}/{@code RELEASED}).</li>
 *   <li>Empty scripts normalize to {@code script_json=NULL}; the mandatory
 *       {@link ScriptPolicyPort} (VM lane) validates non-empty scripts.</li>
 * </ul>
 */
public final class DraftLifecycleService {

    public enum TargetProof {
        PROVED,
        TARGET_SET_MISMATCH,
        NOT_PROVED_UNREADABLE,
        NOT_PROVED_PARTIAL_REMAINS,
        NOT_PROVED_DIRECTORY_REMAINS
    }

    public record DraftRow(
            String draftId, String ownerUuid, String displayName, long displayRev,
            long processingGen, String activeRequestId, long resolutionEdge, String physicsJson,
            String currentSha256, String currentTextureAstJson, String scriptJson, String status,
            String historyJson, long uniqueShaCount, long createdEpochSec, long expiresEpochSec,
            long updatedEpochSec) {}

    public record CreateCommand(
            String draftId, String ownerUuid, String displayName, long resolutionEdge,
            String physicsJson, long nowEpochSec) {}

    public record DiscardCommand(
            String draftId, String ownerUuid, Long expectedDisplayRev,
            Long expectedProcessingGen, long nowEpochSec) {}

    public record RenameCommand(
            String draftId, String ownerUuid, long expectedDisplayRev,
            long expectedProcessingGen, String newDisplayName, long nowEpochSec) {}

    public record UpdateScriptCommand(
            String draftId, String ownerUuid, long expectedDisplayRev,
            long expectedProcessingGen, String scriptJson, long nowEpochSec) {}

    public record GenerationSubmitCommand(
            String requestId, String draftId, String ownerUuid, String contentHash,
            long nowEpochSec, long nowEpochMs) {}

    public record GenerationSubmitResult(
            String requestId, String draftId, long processingGen, long acceptedEpochMs) {}

    public record GenerationResultCommand(
            String requestId, String draftId, String ownerUuid, long expectedProcessingGen,
            String resultSha256, String textureAstJson, long nowEpochSec) {}

    public record GenerationResultOutcome(boolean applied, boolean stale, DraftRow draft) {}

    public record CancelGenerationCommand(
            String draftId, String ownerUuid, String requestId, long expectedProcessingGen,
            String fenceId, String boundaryId, long stepGen, long nowEpochSec) {}

    public record CancelGenerationResult(
            String draftId, String requestId, long newProcessingGen, String boundaryId) {}

    /** One {@code (draft_id, sha256)} inventory object. */
    public record DraftAssetRef(String draftId, String sha256) {}

    public record MarkDeleteSubmittedCommand(
            String draftId, String boundaryId, String fenceId, long stepGen) {}

    public record ProveDeleteCommand(
            String draftId,
            List<DraftAssetRef> submittedSet,
            Map<String, GatewayDiskProbeState> probesBySha,
            boolean directoryAbsent,
            String fenceId,
            String boundaryId) {}

    public record ProofResult(TargetProof proof, int assetCount) {
        public boolean proved() {
            return proof == TargetProof.PROVED;
        }
    }

    private final ScriptPolicyPort scriptPolicyPort;

    /** The VM-lane script validator is mandatory; a null port is refused at construction (no silent skip). */
    public DraftLifecycleService(ScriptPolicyPort scriptPolicyPort) {
        this.scriptPolicyPort = Objects.requireNonNull(scriptPolicyPort, "scriptPolicyPort");
    }

    // ------------------------------------------------------------------- create

    public DraftRow createDraft(Connection connection, CreateCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        if (!CustomBlockContract.isValidCanonicalUuid(command.ownerUuid())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_UUID, null);
        }
        if (command.draftId() == null || command.draftId().isBlank() || command.draftId().length() > 64) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (command.resolutionEdge() != 16 && command.resolutionEdge() != 32 && command.resolutionEdge() != 64) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (count(connection,
                "SELECT COUNT(*) FROM block_drafts WHERE draft_id = ?", command.draftId()) > 0) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        long active = count(connection,
                "SELECT COUNT(*) FROM block_drafts WHERE owner_uuid = ?"
                        + " AND status NOT IN ('cancelled', 'expired') AND expires_epoch_sec > ?",
                command.ownerUuid(), String.valueOf(command.nowEpochSec()));
        if (active >= CustomBlockContract.MAX_DRAFTS_PER_PLAYER) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_LIMIT_EXCEEDED, null);
        }
        long expires = command.nowEpochSec() + CustomBlockContract.DRAFT_TTL_SECONDS;
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO block_drafts(draft_id, owner_uuid, display_name, display_rev,"
                        + " processing_gen, active_request_id, resolution_edge, physics_json,"
                        + " current_sha256, current_texture_ast_json, script_json, status,"
                        + " history_json, unique_sha_count, created_epoch_sec, expires_epoch_sec,"
                        + " updated_epoch_sec) VALUES (?, ?, ?, 0, 0, NULL, ?, ?, NULL, NULL, NULL,"
                        + " 'created', '[]', 0, ?, ?, ?)")) {
            ps.setString(1, command.draftId());
            ps.setString(2, command.ownerUuid());
            ps.setString(3, command.displayName());
            ps.setLong(4, command.resolutionEdge());
            ps.setString(5, command.physicsJson());
            ps.setLong(6, command.nowEpochSec());
            ps.setLong(7, expires);
            ps.setLong(8, command.nowEpochSec());
            ps.executeUpdate();
        }
        return requireDraft(connection, command.draftId());
    }

    public Optional<DraftRow> findDraft(Connection connection, String draftId) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        try (PreparedStatement ps = connection.prepareStatement(DRAFT_SELECT + " WHERE draft_id = ?")) {
            ps.setString(1, draftId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapDraft(rs)) : Optional.empty();
            }
        }
    }

    // ----------------------------------------------------------- discard / expiry

    /** Discard ({@code cancelled}) + {@code OPEN -> CLOSED} asset flip in one TX. */
    public DraftRow discardDraft(Connection connection, DiscardCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        DraftRow draft = requireDraft(connection, command.draftId());
        requireOwner(draft, command.ownerUuid());
        if ("cancelled".equals(draft.status()) || "expired".equals(draft.status())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        if (command.expectedDisplayRev() != null && command.expectedDisplayRev() != draft.displayRev()) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        if (command.expectedProcessingGen() != null
                && command.expectedProcessingGen() != draft.processingGen()) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        return closeDraft(connection, draft, "cancelled", command.nowEpochSec());
    }

    /**
     * Runtime expiry close of one draft (separate from the offline approved
     * sweep): no-op returning {@code false} while unexpired or already closed.
     */
    public boolean closeExpiredDraft(Connection connection, String draftId, long nowEpochSec)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        DraftRow draft = requireDraft(connection, draftId);
        if ("cancelled".equals(draft.status()) || "expired".equals(draft.status())
                || draft.expiresEpochSec() > nowEpochSec) {
            return false;
        }
        closeDraft(connection, draft, "expired", nowEpochSec);
        return true;
    }

    private DraftRow closeDraft(Connection connection, DraftRow draft, String status, long nowSec)
            throws SQLException {
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_drafts SET status = ?, processing_gen = processing_gen + 1,"
                        + " active_request_id = NULL, updated_epoch_sec = ? WHERE draft_id = ?")) {
            ps.setString(1, status);
            ps.setLong(2, nowSec);
            ps.setString(3, draft.draftId());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("draft close CAS failed for " + draft.draftId());
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE draft_assets SET delete_phase = 'CLOSED' WHERE draft_id = ?"
                        + " AND delete_phase = 'OPEN'")) {
            ps.setString(1, draft.draftId());
            ps.executeUpdate();
        }
        return requireDraft(connection, draft.draftId());
    }

    // --------------------------------------------------------------------- edit

    public DraftRow renameDraft(Connection connection, RenameCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        DraftRow draft = requireDraft(connection, command.draftId());
        requireOwner(draft, command.ownerUuid());
        requireEditable(draft, command.nowEpochSec());
        if (command.newDisplayName() == null || command.newDisplayName().isBlank()
                || command.newDisplayName().codePointCount(0, command.newDisplayName().length())
                        > CustomBlockContract.MAX_DISPLAY_NAME_CHARS) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_drafts SET display_name = ?, display_rev = display_rev + 1,"
                        + " processing_gen = processing_gen + 1, updated_epoch_sec = ?"
                        + " WHERE draft_id = ? AND display_rev = ? AND processing_gen = ?")) {
            ps.setString(1, command.newDisplayName());
            ps.setLong(2, command.nowEpochSec());
            ps.setString(3, command.draftId());
            ps.setLong(4, command.expectedDisplayRev());
            ps.setLong(5, command.expectedProcessingGen());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        return requireDraft(connection, command.draftId());
    }

    public DraftRow updateScript(Connection connection, UpdateScriptCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        DraftRow draft = requireDraft(connection, command.draftId());
        requireOwner(draft, command.ownerUuid());
        requireEditable(draft, command.nowEpochSec());
        String normalized = normalizeScriptJson(command.scriptJson());
        if (normalized != null && !scriptPolicyPort.isValid(normalized)) {
            throw new OrderRejectedException(CustomBlockErrorCode.SCRIPT_INVALID, null);
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_drafts SET script_json = ?, display_rev = display_rev + 1,"
                        + " processing_gen = processing_gen + 1, updated_epoch_sec = ?"
                        + " WHERE draft_id = ? AND display_rev = ? AND processing_gen = ?")) {
            ps.setString(1, normalized);
            ps.setLong(2, command.nowEpochSec());
            ps.setString(3, command.draftId());
            ps.setLong(4, command.expectedDisplayRev());
            ps.setLong(5, command.expectedProcessingGen());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        return requireDraft(connection, command.draftId());
    }

    /** Empty {@code nodes:[]} (or null/blank) normalizes to {@code NULL}. */
    public static String normalizeScriptJson(String raw) {
        if (raw == null || raw.isBlank() || "[]".equals(raw.trim())) {
            return null;
        }
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(raw);
            if (parsed instanceof Map<?, ?> map && map.get("nodes") instanceof List<?> nodes && nodes.isEmpty()) {
                return null;
            }
        } catch (RuntimeException ignored) {
            // Keep the original text; a wired policy validator rejects it.
        }
        return raw;
    }

    // --------------------------------------------------------------- generation

    /**
     * Generation submit PRE_BOUNDARY: strict 6,000 ms owner-wide rate from
     * {@code generation_requests.accepted_epoch_ms}, then
     * {@code SUBMITTED} request + {@code active_request_id} + bumped
     * {@code processing_gen} in the same TX. The Worker HTTP dispatch itself
     * happens after anchor read-back/handoff in the plugin lane.
     */
    public GenerationSubmitResult submitGeneration(Connection connection, GenerationSubmitCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        DraftRow draft = requireDraft(connection, command.draftId());
        requireOwner(draft, command.ownerUuid());
        requireEditable(draft, command.nowEpochSec());
        if (draft.activeRequestId() != null) {
            throw new OrderRejectedException(CustomBlockErrorCode.PLAYER_IN_FLIGHT, null);
        }
        Long lastAccepted = findLastAcceptedEpochMs(connection, command.ownerUuid());
        if (lastAccepted != null
                && command.nowEpochMs() - lastAccepted < CustomBlockContract.DRAFT_COOLDOWN_MS) {
            throw new OrderRejectedException(CustomBlockErrorCode.TRIGGER_BUDGET_EXCEEDED, null);
        }
        long newGen = draft.processingGen() + 1L;
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO generation_requests(request_id, owner_uuid, draft_id, processing_gen,"
                        + " content_hash, status, result_sha, accepted_epoch_ms, created_epoch_sec)"
                        + " VALUES (?, ?, ?, ?, ?, 'SUBMITTED', NULL, ?, ?)")) {
            ps.setString(1, command.requestId());
            ps.setString(2, command.ownerUuid());
            ps.setString(3, command.draftId());
            ps.setLong(4, newGen);
            ps.setString(5, command.contentHash());
            ps.setLong(6, command.nowEpochMs());
            ps.setLong(7, command.nowEpochSec());
            ps.executeUpdate();
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_drafts SET processing_gen = ?, active_request_id = ?, status = 'queued',"
                        + " updated_epoch_sec = ? WHERE draft_id = ? AND processing_gen = ?"
                        + " AND active_request_id IS NULL")) {
            ps.setLong(1, newGen);
            ps.setString(2, command.requestId());
            ps.setLong(3, command.nowEpochSec());
            ps.setString(4, command.draftId());
            ps.setLong(5, draft.processingGen());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        return new GenerationSubmitResult(command.requestId(), command.draftId(), newGen, command.nowEpochMs());
    }

    /**
     * Generation result application under
     * {@code (processing_gen, active_request_id)} CAS. A stale/late result is
     * marked {@code REJECTED_STALE} and discarded without touching the draft.
     */
    public GenerationResultOutcome applyGenerationResult(
            Connection connection, GenerationResultCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        DraftRow draft = requireDraft(connection, command.draftId());
        requireOwner(draft, command.ownerUuid());
        boolean casOk = draft.processingGen() == command.expectedProcessingGen()
                && command.requestId().equals(draft.activeRequestId())
                && !"cancelled".equals(draft.status())
                && !"expired".equals(draft.status())
                && draft.expiresEpochSec() > command.nowEpochSec();
        if (!casOk) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE generation_requests SET status = 'REJECTED_STALE'"
                            + " WHERE request_id = ? AND draft_id = ? AND status = 'SUBMITTED'")) {
                ps.setString(1, command.requestId());
                ps.setString(2, command.draftId());
                ps.executeUpdate();
            }
            return new GenerationResultOutcome(false, true, draft);
        }
        int requestUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE generation_requests SET status = 'COMPLETED', result_sha = ?"
                        + " WHERE request_id = ? AND draft_id = ? AND status = 'SUBMITTED'")) {
            ps.setString(1, command.resultSha256());
            ps.setString(2, command.requestId());
            ps.setString(3, command.draftId());
            requestUpdated = ps.executeUpdate();
        }
        if (requestUpdated != 1) {
            return new GenerationResultOutcome(false, true, draft);
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_drafts SET current_sha256 = ?, current_texture_ast_json = ?,"
                        + " status = 'ready', active_request_id = NULL, updated_epoch_sec = ?,"
                        + " unique_sha_count = MIN(32, COALESCE((SELECT COUNT(DISTINCT sha256)"
                        + " FROM draft_assets WHERE draft_id = ?"
                        + " AND status = 'STORED' AND put_phase = 'FINISHED'), 0))"
                        + " WHERE draft_id = ? AND processing_gen = ? AND active_request_id = ?")) {
            ps.setString(1, command.resultSha256());
            ps.setString(2, command.textureAstJson());
            ps.setLong(3, command.nowEpochSec());
            ps.setString(4, command.draftId());
            ps.setString(5, command.draftId());
            ps.setLong(6, command.expectedProcessingGen());
            ps.setString(7, command.requestId());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("generation result draft CAS failed for " + command.draftId());
        }
        return new GenerationResultOutcome(true, false, requireDraft(connection, command.draftId()));
    }

    /**
     * Local cancel PRE_BOUNDARY (design 2.2.3 {@code draft-cancel}): request
     * {@code CANCELLED} + {@code processing_gen+1} + {@code active=NULL}
     * durable first, short fence on {@code gencancel:<requestId>}. The plugin
     * lane then hands off and calls Worker
     * {@code POST /v1/blockgen/cancel}.
     */
    public CancelGenerationResult cancelGeneration(Connection connection, CancelGenerationCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        DraftRow draft = requireDraft(connection, command.draftId());
        requireOwner(draft, command.ownerUuid());
        if (!command.requestId().equals(draft.activeRequestId())
                || draft.processingGen() != command.expectedProcessingGen()) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        int requestUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE generation_requests SET status = 'CANCELLED'"
                        + " WHERE request_id = ? AND draft_id = ? AND status = 'SUBMITTED'")) {
            ps.setString(1, command.requestId());
            ps.setString(2, command.draftId());
            requestUpdated = ps.executeUpdate();
        }
        if (requestUpdated != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        String restoredStatus = draft.currentSha256() != null ? "ready" : "created";
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_drafts SET processing_gen = ?, active_request_id = NULL, status = ?,"
                        + " updated_epoch_sec = ? WHERE draft_id = ? AND processing_gen = ?"
                        + " AND active_request_id = ?")) {
            ps.setLong(1, command.expectedProcessingGen() + 1L);
            ps.setString(2, restoredStatus);
            ps.setLong(3, command.nowEpochSec());
            ps.setString(4, command.draftId());
            ps.setLong(5, command.expectedProcessingGen());
            ps.setString(6, command.requestId());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        ShortFenceGate.acquireShortTerm(connection, command.fenceId(), "gencancel:" + command.requestId(),
                "DRAFT_LIFECYCLE", command.draftId(), null, command.boundaryId(), command.stepGen());
        return new CancelGenerationResult(command.draftId(), command.requestId(),
                command.expectedProcessingGen() + 1L, command.boundaryId());
    }

    public record FailGenerationCommand(
            String requestId, String draftId, String ownerUuid, long expectedProcessingGen,
            long nowEpochSec) {}

    public record FailGenerationResult(
            String draftId, String requestId, long newProcessingGen, String status) {}

    /**
     * Worker-failure close of an in-flight generation: the SUBMITTED request
     * becomes {@code FAILED} and the draft returns to idle ({@code ready} when
     * a current texture exists, otherwise {@code failed}) with
     * {@code active_request_id=NULL} and a bumped {@code processing_gen}, so a
     * late result can never apply. A failure report for a superseded attempt
     * (stale request/gen) is a revision conflict and touches nothing — it can
     * never clear a newer in-flight generation.
     */
    public FailGenerationResult failGeneration(Connection connection, FailGenerationCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        DraftRow draft = requireDraft(connection, command.draftId());
        requireOwner(draft, command.ownerUuid());
        if (!command.requestId().equals(draft.activeRequestId())
                || draft.processingGen() != command.expectedProcessingGen()) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        int requestUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE generation_requests SET status = 'FAILED'"
                        + " WHERE request_id = ? AND draft_id = ? AND status = 'SUBMITTED'")) {
            ps.setString(1, command.requestId());
            ps.setString(2, command.draftId());
            requestUpdated = ps.executeUpdate();
        }
        if (requestUpdated != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        String restoredStatus = draft.currentSha256() != null ? "ready" : "failed";
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_drafts SET processing_gen = ?, active_request_id = NULL, status = ?,"
                        + " updated_epoch_sec = ? WHERE draft_id = ? AND processing_gen = ?"
                        + " AND active_request_id = ?")) {
            ps.setLong(1, command.expectedProcessingGen() + 1L);
            ps.setString(2, restoredStatus);
            ps.setLong(3, command.nowEpochSec());
            ps.setString(4, command.draftId());
            ps.setLong(5, command.expectedProcessingGen());
            ps.setString(6, command.requestId());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        return new FailGenerationResult(command.draftId(), command.requestId(),
                command.expectedProcessingGen() + 1L, restoredStatus);
    }

    // ------------------------------------------------------- gateway target set

    /**
     * Freezes every confirmed-inventory {@code (draft_id, sha256)} object of
     * the draft ({@code STORED}/{@code FINISHED}/{@code OPEN|CLOSED}), sorted
     * by sha for a deterministic set identity.
     */
    public List<DraftAssetRef> fixDraftAssetTargetSet(Connection connection, String draftId)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        requireDraft(connection, draftId);
        return listAssets(connection, draftId, "delete_phase IN ('OPEN', 'CLOSED')");
    }

    /**
     * DELETE PRE_BOUNDARY: freezes the target set and flips all rows to
     * {@code delete_phase='SUBMITTED'} without touching the confirmed
     * inventory (no status/capacity change), acquiring the short fence on
     * {@code draft:<draftId>}.
     */
    public List<DraftAssetRef> markTargetSetDeleteSubmitted(
            Connection connection, MarkDeleteSubmittedCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        List<DraftAssetRef> target = fixDraftAssetTargetSet(connection, command.draftId());
        if (target.isEmpty()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        ShortFenceGate.acquireShortTerm(connection, command.fenceId(), "draft:" + command.draftId(),
                "EXTERNAL_ASSET", command.draftId(), null, command.boundaryId(), command.stepGen());
        for (DraftAssetRef ref : target) {
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE draft_assets SET delete_phase = 'SUBMITTED' WHERE draft_id = ? AND sha256 = ?"
                            + " AND status = 'STORED' AND put_phase = 'FINISHED'"
                            + " AND delete_phase IN ('OPEN', 'CLOSED')")) {
                ps.setString(1, ref.draftId());
                ps.setString(2, ref.sha256());
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                throw new IllegalStateException("delete-submitted CAS failed for " + ref);
            }
        }
        return target;
    }

    /**
     * DELETE COMMITTED proof: the pre-fixed set must be unchanged, every
     * targeted file and the whole draft directory must be
     * {@code ABSENT_PROVED}; only then the whole set releases as one diff
     * ({@code PROVED}/{@code RELEASED}) and the fence awaits anchor. Any
     * partial/unreadable outcome changes nothing in the inventory.
     */
    public ProofResult proveTargetSetDeleted(Connection connection, ProveDeleteCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        List<DraftAssetRef> submitted = listAssets(connection, command.draftId(),
                "delete_phase = 'SUBMITTED'");
        if (submitted.isEmpty()) {
            // Consistent with the PRE path (markTargetSetDeleteSubmitted): an
            // empty target set can never be a PROVED whole-set absence.
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        List<DraftAssetRef> supplied = new ArrayList<>(
                command.submittedSet() == null ? List.of() : command.submittedSet());
        supplied.sort(Comparator.comparing(DraftAssetRef::sha256));
        if (!supplied.equals(submitted)) {
            return new ProofResult(TargetProof.TARGET_SET_MISMATCH, submitted.size());
        }
        Map<String, GatewayDiskProbeState> probes =
                command.probesBySha() == null ? Map.of() : command.probesBySha();
        for (DraftAssetRef ref : submitted) {
            GatewayDiskProbeState probe = probes.get(ref.sha256());
            if (probe == GatewayDiskProbeState.UNREADABLE_UNKNOWN) {
                return new ProofResult(TargetProof.NOT_PROVED_UNREADABLE, submitted.size());
            }
            if (probe != GatewayDiskProbeState.ABSENT_PROVED) {
                return new ProofResult(TargetProof.NOT_PROVED_PARTIAL_REMAINS, submitted.size());
            }
        }
        if (!command.directoryAbsent()) {
            return new ProofResult(TargetProof.NOT_PROVED_DIRECTORY_REMAINS, submitted.size());
        }
        for (DraftAssetRef ref : submitted) {
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE draft_assets SET delete_phase = 'PROVED', status = 'RELEASED'"
                            + " WHERE draft_id = ? AND sha256 = ? AND delete_phase = 'SUBMITTED'")) {
                ps.setString(1, ref.draftId());
                ps.setString(2, ref.sha256());
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                throw new IllegalStateException("delete-proved CAS failed for " + ref);
            }
        }
        ShortFenceGate.markCommittedAwaitingAnchor(connection, command.fenceId(), command.boundaryId());
        return new ProofResult(TargetProof.PROVED, submitted.size());
    }

    // ------------------------------------------------------------------ queries

    private static final String DRAFT_SELECT =
            "SELECT draft_id, owner_uuid, display_name, display_rev, processing_gen,"
                    + " active_request_id, resolution_edge, physics_json, current_sha256,"
                    + " current_texture_ast_json, script_json, status, history_json,"
                    + " unique_sha_count, created_epoch_sec, expires_epoch_sec, updated_epoch_sec"
                    + " FROM block_drafts";

    private static DraftRow mapDraft(ResultSet rs) throws SQLException {
        return new DraftRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                rs.getLong(5), rs.getString(6), rs.getLong(7), rs.getString(8), rs.getString(9),
                rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13), rs.getLong(14),
                rs.getLong(15), rs.getLong(16), rs.getLong(17));
    }

    private static DraftRow requireDraft(Connection c, String draftId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(DRAFT_SELECT + " WHERE draft_id = ?")) {
            ps.setString(1, draftId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null);
                }
                return mapDraft(rs);
            }
        }
    }

    private static List<DraftAssetRef> listAssets(Connection c, String draftId, String phaseFilter)
            throws SQLException {
        List<DraftAssetRef> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT draft_id, sha256 FROM draft_assets WHERE draft_id = ? AND status = 'STORED'"
                        + " AND put_phase = 'FINISHED' AND " + phaseFilter + " ORDER BY sha256 ASC")) {
            ps.setString(1, draftId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new DraftAssetRef(rs.getString(1), rs.getString(2)));
                }
            }
        }
        return out;
    }

    private static Long findLastAcceptedEpochMs(Connection c, String ownerUuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT MAX(accepted_epoch_ms) FROM generation_requests WHERE owner_uuid = ?")) {
            ps.setString(1, ownerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Object value = rs.getObject(1);
                return value == null ? null : rs.getLong(1);
            }
        }
    }

    private static void requireOwner(DraftRow draft, String ownerUuid) {
        if (!draft.ownerUuid().equals(ownerUuid)) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
        }
    }

    private static void requireEditable(DraftRow draft, long nowSec) {
        if ("cancelled".equals(draft.status())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        if ("expired".equals(draft.status()) || draft.expiresEpochSec() <= nowSec) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_EXPIRED, null);
        }
    }

    private static long count(Connection c, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }
}
