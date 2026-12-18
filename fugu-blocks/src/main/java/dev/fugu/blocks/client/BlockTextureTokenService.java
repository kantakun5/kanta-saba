package dev.fugu.blocks.client;

import dev.fugu.contracts.blocks.BlockTextureTokenFormat;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Paper-authoritative block-texture read-token issuer (B-233b design 5.3).
 * Signing delegates to {@link BlockTextureTokenFormat} (byte-identical with
 * the unmodified Gateway verifier); this service owns eligibility.
 *
 * <p>Every issuance/refresh re-derives eligibility from scratch bound to one
 * immutable projection version — never from an existing {@code tokenRef}:
 * <ul>
 *   <li>{@code world}: all three grounds ({@code SUBSCRIBER},
 *       {@code PUBLIC_CATALOG}, {@code CREATOR}) are re-evaluated; the token
 *       issues when the surviving ground set is non-empty (losing one ground
 *       while another survives still issues, with the surviving set audited
 *       in the result), and refuses {@code FORBIDDEN} when it is empty.</li>
 *   <li>{@code draft}: owner + draft valid/unexpired + sha is the current or
 *       an effective Undo/Redo-history member + the
 *       {@code (draft_id, sha256)} asset is {@code STORED}/{@code OPEN} with
 *       a live gateway expiry — all required.</li>
 *   <li>Immediately before signing, the snapshot is re-read and
 *       {@code projectionGen}/{@code connectionEpoch}/{@code subscriptionEpoch}
 *       must be unchanged; any drift refuses without signing.</li>
 *   <li>Unknown/unavailable eligibility (empty snapshot or {@code unknown})
 *       refuses {@code FORBIDDEN}. Expiry clamps to
 *       {@code min(now+300, gatewayExpiry)}; batches are capped at 16 grants
 *       and every token at 640 UTF-8 bytes (the {@code token_grant} wire cap).</li>
 * </ul>
 */
public final class BlockTextureTokenService {

    public static final int MAX_GRANTS = 16;
    public static final int MAX_TOKEN_BYTES = BlockTextureTokenFormat.MAX_TOKEN_GRANT_TOKEN_BYTES;

    public enum Ground {
        SUBSCRIBER,
        PUBLIC_CATALOG,
        CREATOR
    }

    /** Immutable-projection eligibility snapshot for one world sha. */
    public record WorldSnapshot(
            long projectionGen,
            long connectionEpoch,
            long subscriptionEpoch,
            boolean unknown,
            Set<Ground> grounds,
            long gatewayExpiresEpochSec) {
        public WorldSnapshot {
            grounds = grounds == null || grounds.isEmpty()
                    ? Set.of()
                    : Set.copyOf(EnumSet.copyOf(grounds));
        }
    }

    /** Immutable-projection eligibility snapshot for one draft sha. */
    public record DraftSnapshot(
            long projectionGen,
            long connectionEpoch,
            boolean unknown,
            boolean owner,
            boolean draftValid,
            boolean shaInCurrentOrHistory,
            boolean assetStoredOpenUnexpired,
            long gatewayExpiresEpochSec) {}

    /**
     * Eligibility source port (plugin/sync lane): each call must return a
     * fresh snapshot of the current projection; {@code Optional.empty()} or
     * {@code unknown=true} means eligibility cannot be established.
     */
    public interface TokenEligibilityPort {
        Optional<WorldSnapshot> worldSnapshot(String playerUuid, String sha256);

        Optional<DraftSnapshot> draftSnapshot(String playerUuid, String draftId, String sha256);
    }

    public enum Rejection {
        NONE,
        INVALID_UUID,
        INVALID_SHA256,
        INVALID_DRAFT_ID,
        UNKNOWN_ELIGIBILITY,
        NO_GROUNDS,
        FORBIDDEN_DRAFT,
        PROJECTION_CHANGED,
        EXPIRED,
        TOKEN_TOO_LARGE
    }

    /**
     * @param connectionEpoch connection epoch of the re-read eligibility snapshot the token was bound to (0 = none)
     * @param subscriptionEpoch subscription epoch of that snapshot (world scope; 0 for draft)
     */
    public record IssueResult(
            boolean issued,
            String token,
            String scope,
            String draftId,
            String sha256,
            long expiresEpochSec,
            Set<Ground> grounds,
            Rejection rejection,
            CustomBlockErrorCode errorCode,
            long connectionEpoch,
            long subscriptionEpoch) {
        static IssueResult issuedToken(
                String token, String scope, String draftId, String sha256, long exp, Set<Ground> grounds) {
            return issuedToken(token, scope, draftId, sha256, exp, grounds, 0L, 0L);
        }

        static IssueResult issuedToken(
                String token, String scope, String draftId, String sha256, long exp, Set<Ground> grounds,
                long connectionEpoch, long subscriptionEpoch) {
            return new IssueResult(true, token, scope, draftId, sha256, exp,
                    grounds == null ? Set.of() : Set.copyOf(grounds), Rejection.NONE, null,
                    connectionEpoch, subscriptionEpoch);
        }

        static IssueResult rejected(
                String scope, String draftId, String sha256, Rejection rejection, CustomBlockErrorCode code) {
            return new IssueResult(false, null, scope, draftId, sha256, 0L, Set.of(), rejection, code, 0L, 0L);
        }
    }

    public record TokenRequest(String scope, String draftId, String sha256) {}

    private final String masterSecret;
    private final String deploymentId;
    private final TokenEligibilityPort eligibility;
    private final LongSupplier clockEpochSec;

    public BlockTextureTokenService(
            String masterSecret, String deploymentId,
            TokenEligibilityPort eligibility, LongSupplier clockEpochSec) {
        if (masterSecret == null || masterSecret.isEmpty()) {
            throw new IllegalArgumentException("masterSecret must not be empty");
        }
        if (deploymentId == null || deploymentId.isBlank()) {
            throw new IllegalArgumentException("deploymentId must not be blank");
        }
        this.masterSecret = masterSecret;
        this.deploymentId = deploymentId;
        this.eligibility = Objects.requireNonNull(eligibility, "eligibility");
        this.clockEpochSec = Objects.requireNonNull(clockEpochSec, "clockEpochSec");
    }

    /** Unbound issuance (tests/direct callers): no dispatcher connection epoch to match. */
    public IssueResult issueWorld(String playerUuid, String sha256) {
        return issueWorld(playerUuid, sha256, 0L);
    }

    /**
     * Dispatcher-bound issuance: when {@code expectedConnectionEpoch > 0} the
     * re-read snapshot's connection epoch must equal it exactly — a token
     * evaluated under a stale (pre-reconnect / pre-re-hello) connection is
     * never signed for the current one.
     */
    public IssueResult issueWorld(String playerUuid, String sha256, long expectedConnectionEpoch) {
        if (!CustomBlockContract.isValidCanonicalUuid(playerUuid)) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                    Rejection.INVALID_UUID, CustomBlockErrorCode.INVALID_UUID);
        }
        if (!CustomBlockContract.isValidSha256(sha256)) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                    Rejection.INVALID_SHA256, CustomBlockErrorCode.INVALID_SHA256);
        }
        Optional<WorldSnapshot> first;
        Optional<WorldSnapshot> second;
        long exp;
        try {
            first = eligibility.worldSnapshot(playerUuid, sha256);
            if (first == null || first.isEmpty() || first.get().unknown()) {
                return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                        Rejection.UNKNOWN_ELIGIBILITY, CustomBlockErrorCode.FORBIDDEN);
            }
            if (first.get().grounds().isEmpty()) {
                return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                        Rejection.NO_GROUNDS, CustomBlockErrorCode.FORBIDDEN);
            }
            exp = clampedExpiry(first.get().gatewayExpiresEpochSec());
            if (exp <= clockEpochSec.getAsLong()) {
                return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                        Rejection.EXPIRED, CustomBlockErrorCode.TOKEN_EXPIRED);
            }
            // Signature-immediately-before re-check: same projection binding.
            second = eligibility.worldSnapshot(playerUuid, sha256);
        } catch (RuntimeException ex) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                    Rejection.UNKNOWN_ELIGIBILITY, CustomBlockErrorCode.FORBIDDEN);
        }
        if (second == null || second.isEmpty() || second.get().unknown()
                || second.get().grounds().isEmpty()
                || second.get().projectionGen() != first.get().projectionGen()
                || second.get().connectionEpoch() != first.get().connectionEpoch()
                || second.get().subscriptionEpoch() != first.get().subscriptionEpoch()
                || (expectedConnectionEpoch > 0
                        && second.get().connectionEpoch() != expectedConnectionEpoch)) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                    Rejection.PROJECTION_CHANGED, CustomBlockErrorCode.FORBIDDEN);
        }
        // Expiry is re-verified on the re-read snapshot, never carried over
        // from the first read: a gateway expiry that lapsed (or moved into
        // the past) between the two reads refuses issuance.
        exp = clampedExpiry(second.get().gatewayExpiresEpochSec());
        if (exp <= clockEpochSec.getAsLong()) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                    Rejection.EXPIRED, CustomBlockErrorCode.TOKEN_EXPIRED);
        }
        String token = BlockTextureTokenFormat.issueWorld(
                masterSecret, deploymentId, playerUuid, sha256, exp);
        if (token.getBytes(StandardCharsets.UTF_8).length > MAX_TOKEN_BYTES) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_WORLD, "", sha256,
                    Rejection.TOKEN_TOO_LARGE, CustomBlockErrorCode.TOKEN_INVALID);
        }
        return IssueResult.issuedToken(token, BlockTextureTokenFormat.SCOPE_WORLD, "", sha256, exp,
                second.get().grounds(), second.get().connectionEpoch(), second.get().subscriptionEpoch());
    }

    /** Unbound issuance (tests/direct callers): no dispatcher connection epoch to match. */
    public IssueResult issueDraft(String playerUuid, String draftId, String sha256) {
        return issueDraft(playerUuid, draftId, sha256, 0L);
    }

    /** Dispatcher-bound draft issuance (see {@link #issueWorld(String, String, long)}). */
    public IssueResult issueDraft(
            String playerUuid, String draftId, String sha256, long expectedConnectionEpoch) {
        if (!CustomBlockContract.isValidCanonicalUuid(playerUuid)) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                    Rejection.INVALID_UUID, CustomBlockErrorCode.INVALID_UUID);
        }
        if (!BlockTextureTokenFormat.isValidDraftId(draftId)) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                    Rejection.INVALID_DRAFT_ID, CustomBlockErrorCode.INVALID_ARGUMENT);
        }
        if (!CustomBlockContract.isValidSha256(sha256)) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                    Rejection.INVALID_SHA256, CustomBlockErrorCode.INVALID_SHA256);
        }
        Optional<DraftSnapshot> first;
        Optional<DraftSnapshot> second;
        long exp;
        try {
            first = eligibility.draftSnapshot(playerUuid, draftId, sha256);
            if (first == null || first.isEmpty() || first.get().unknown()) {
                return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                        Rejection.UNKNOWN_ELIGIBILITY, CustomBlockErrorCode.FORBIDDEN);
            }
            if (!draftEligible(first.get())) {
                return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                        Rejection.FORBIDDEN_DRAFT, CustomBlockErrorCode.FORBIDDEN);
            }
            exp = clampedExpiry(first.get().gatewayExpiresEpochSec());
            if (exp <= clockEpochSec.getAsLong()) {
                return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                        Rejection.EXPIRED, CustomBlockErrorCode.TOKEN_EXPIRED);
            }
            second = eligibility.draftSnapshot(playerUuid, draftId, sha256);
        } catch (RuntimeException ex) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                    Rejection.UNKNOWN_ELIGIBILITY, CustomBlockErrorCode.FORBIDDEN);
        }
        if (second == null || second.isEmpty() || second.get().unknown()
                || !draftEligible(second.get())
                || second.get().projectionGen() != first.get().projectionGen()
                || second.get().connectionEpoch() != first.get().connectionEpoch()
                || (expectedConnectionEpoch > 0
                        && second.get().connectionEpoch() != expectedConnectionEpoch)) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                    Rejection.PROJECTION_CHANGED, CustomBlockErrorCode.FORBIDDEN);
        }
        // Re-read expiry is authoritative for draft tokens too.
        exp = clampedExpiry(second.get().gatewayExpiresEpochSec());
        if (exp <= clockEpochSec.getAsLong()) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                    Rejection.EXPIRED, CustomBlockErrorCode.TOKEN_EXPIRED);
        }
        String token = BlockTextureTokenFormat.issueDraft(
                masterSecret, deploymentId, playerUuid, draftId, sha256, exp);
        if (token.getBytes(StandardCharsets.UTF_8).length > MAX_TOKEN_BYTES) {
            return IssueResult.rejected(BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256,
                    Rejection.TOKEN_TOO_LARGE, CustomBlockErrorCode.TOKEN_INVALID);
        }
        return IssueResult.issuedToken(token, BlockTextureTokenFormat.SCOPE_DRAFT, draftId, sha256, exp,
                Set.of(), second.get().connectionEpoch(), 0L);
    }

    /** Batch issuance capped at {@link #MAX_GRANTS} (wire {@code token_grant} 1..16). */
    public List<IssueResult> issueGrants(String playerUuid, List<TokenRequest> requests) {
        Objects.requireNonNull(requests, "requests");
        if (requests.isEmpty() || requests.size() > MAX_GRANTS) {
            throw new IllegalArgumentException("token_grant batch must contain 1.." + MAX_GRANTS + " requests");
        }
        java.util.ArrayList<IssueResult> results = new java.util.ArrayList<>(requests.size());
        for (TokenRequest request : requests) {
            Objects.requireNonNull(request, "request");
            if (BlockTextureTokenFormat.SCOPE_WORLD.equals(request.scope())) {
                results.add(issueWorld(playerUuid, request.sha256()));
            } else if (BlockTextureTokenFormat.SCOPE_DRAFT.equals(request.scope())) {
                results.add(issueDraft(playerUuid, request.draftId(), request.sha256()));
            } else {
                results.add(IssueResult.rejected(request.scope(), request.draftId(), request.sha256(),
                        Rejection.INVALID_DRAFT_ID, CustomBlockErrorCode.INVALID_ARGUMENT));
            }
        }
        return List.copyOf(results);
    }

    /** Gateway-compatible verification delegate (same rules as the Gateway). */
    public BlockTextureTokenFormat.Result verify(
            String token, String scope, String draftId, String sha256, long nowEpochSec) {
        return BlockTextureTokenFormat.verify(
                masterSecret, token, deploymentId, scope, draftId, sha256, nowEpochSec);
    }

    private long clampedExpiry(long gatewayExpiresEpochSec) {
        long now = clockEpochSec.getAsLong();
        long paperCap = now + BlockTextureTokenFormat.DEFAULT_TTL_SECONDS;
        return gatewayExpiresEpochSec > 0 ? Math.min(paperCap, gatewayExpiresEpochSec) : paperCap;
    }

    private static boolean draftEligible(DraftSnapshot snapshot) {
        return snapshot.owner()
                && snapshot.draftValid()
                && snapshot.shaInCurrentOrHistory()
                && snapshot.assetStoredOpenUnexpired();
    }
}
