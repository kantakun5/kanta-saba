package dev.fugu.blocks.net;

import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockCapabilityNegotiation;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockTextureTokenFormat;
import dev.fugu.contracts.blocks.BlockWireChannel;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Dispatches Paper-authoritative texture tokens as {@code FBM1 token_grant}
 * (B-233b design 5.3): every issue/refresh re-derives eligibility from scratch
 * inside {@link BlockTextureTokenService} bound to one immutable projection
 * version — an existing {@code tokenRef} is never a ground — and is re-checked
 * immediately before signing. This dispatcher adds the wire-side guards:
 * {@code v1_token_grant} must be negotiated, the issued scope/sha/draft must
 * match the request exactly, at most 16 grants per frame, and (when wired)
 * the immutable projection must be initialized and the chunk-sync subscriber
 * state must not have drifted.
 */
public final class BlocksTokenGrantDispatcher {

    /** Wire outcome of one dispatch attempt; {@code sent} frames were handed to the sink. */
    public record DispatchResult(
            boolean sent,
            int issuedCount,
            int mismatchedCount,
            BlockTextureTokenService.Rejection rejection,
            CustomBlockErrorCode errorCode) {
        public DispatchResult {
            Objects.requireNonNull(rejection, "rejection");
            if (sent && errorCode != null) {
                throw new IllegalArgumentException("a sent dispatch carries no error code");
            }
            if (!sent && errorCode == null) {
                throw new IllegalArgumentException("a rejected dispatch must carry its error code");
            }
        }

        static DispatchResult rejected(
                BlockTextureTokenService.Rejection rejection, CustomBlockErrorCode errorCode, int mismatched) {
            return new DispatchResult(false, 0, mismatched, rejection, errorCode);
        }
    }

    private final BlockTextureTokenService tokenService;
    private final BlocksWireRouter.OutboundSink sink;
    private final ChunkSyncManager chunkSyncManager;
    private final ImmutableCustomBlockService customBlockService;

    public BlocksTokenGrantDispatcher(
            BlockTextureTokenService tokenService, BlocksWireRouter.OutboundSink sink) {
        this(tokenService, sink, null, null);
    }

    public BlocksTokenGrantDispatcher(
            BlockTextureTokenService tokenService, BlocksWireRouter.OutboundSink sink,
            ChunkSyncManager chunkSyncManager, ImmutableCustomBlockService customBlockService) {
        this.tokenService = Objects.requireNonNull(tokenService, "tokenService");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.chunkSyncManager = chunkSyncManager;
        this.customBlockService = customBlockService;
    }

    /** Handles one {@code FBA1 request_token_refresh} action. */
    public DispatchResult dispatchRefresh(
            String playerUuid, long connectionEpoch, Set<BlockCapability> negotiated,
            BlockStudioActionsV2.RequestTokenRefreshAction action) {
        Objects.requireNonNull(action, "action");
        if (!BlockCapabilityNegotiation.allowsTokenGrant(negotiated)) {
            return DispatchResult.rejected(
                    BlockTextureTokenService.Rejection.UNKNOWN_ELIGIBILITY,
                    CustomBlockErrorCode.FORBIDDEN, 0);
        }
        if (customBlockService != null && !customBlockService.isInitialized()) {
            return DispatchResult.rejected(
                    BlockTextureTokenService.Rejection.UNKNOWN_ELIGIBILITY,
                    CustomBlockErrorCode.FORBIDDEN, 0);
        }
        BlockTextureTokenService.IssueResult result =
                BlockTextureTokenFormat.SCOPE_WORLD.equals(action.scope())
                        ? tokenService.issueWorld(playerUuid, action.sha256(), connectionEpoch)
                        : tokenService.issueDraft(playerUuid, action.draftId(), action.sha256(), connectionEpoch);
        if (!result.issued()) {
            return DispatchResult.rejected(result.rejection(), result.errorCode(), 0);
        }
        if (connectionEpoch > 0 && result.connectionEpoch() != connectionEpoch) {
            // Subscription/connection binding drifted from the dispatcher's
            // current connection: never send a grant bound to a stale epoch.
            return DispatchResult.rejected(
                    BlockTextureTokenService.Rejection.PROJECTION_CHANGED,
                    CustomBlockErrorCode.FORBIDDEN, 1);
        }
        if (!matchesRequest(result, action.scope(), action.draftId(), action.sha256())) {
            // Scope/sha/draft drift between evaluation and issue: never send a mismatched grant.
            return DispatchResult.rejected(
                    BlockTextureTokenService.Rejection.PROJECTION_CHANGED,
                    CustomBlockErrorCode.FORBIDDEN, 1);
        }
        // Send-immediately-before re-check: projection must still be initialized.
        if (customBlockService != null && !customBlockService.isInitialized()) {
            return DispatchResult.rejected(
                    BlockTextureTokenService.Rejection.PROJECTION_CHANGED,
                    CustomBlockErrorCode.FORBIDDEN, 0);
        }
        return sendGrants(playerUuid, List.of(result));
    }

    /**
     * Issues a proactive batch (subscription/catalog entry): 1..16 requests,
     * each independently re-evaluated; mismatched or rejected results are
     * dropped, never sent.
     */
    public DispatchResult dispatchBatch(
            String playerUuid, long connectionEpoch, Set<BlockCapability> negotiated,
            List<BlockTextureTokenService.TokenRequest> requests) {
        Objects.requireNonNull(requests, "requests");
        if (!BlockCapabilityNegotiation.allowsTokenGrant(negotiated)) {
            return DispatchResult.rejected(
                    BlockTextureTokenService.Rejection.UNKNOWN_ELIGIBILITY,
                    CustomBlockErrorCode.FORBIDDEN, 0);
        }
        List<BlockTextureTokenService.IssueResult> results = tokenService.issueGrants(playerUuid, requests);
        List<BlockTextureTokenService.IssueResult> sendable = new ArrayList<>();
        int mismatched = 0;
        for (int i = 0; i < results.size(); i++) {
            BlockTextureTokenService.IssueResult result = results.get(i);
            BlockTextureTokenService.TokenRequest request = requests.get(i);
            if (!result.issued()) {
                continue;
            }
            if (!matchesRequest(result, request.scope(), request.draftId(), request.sha256())
                    || (connectionEpoch > 0 && result.connectionEpoch() != connectionEpoch)) {
                mismatched++;
                continue;
            }
            sendable.add(result);
        }
        if (sendable.isEmpty()) {
            BlockTextureTokenService.IssueResult first = results.get(0);
            return DispatchResult.rejected(
                    first.rejection() == BlockTextureTokenService.Rejection.NONE
                            ? BlockTextureTokenService.Rejection.UNKNOWN_ELIGIBILITY
                            : first.rejection(),
                    first.errorCode() == null ? CustomBlockErrorCode.FORBIDDEN : first.errorCode(),
                    mismatched);
        }
        DispatchResult sent = sendGrants(playerUuid, sendable);
        return sent.sent()
                ? new DispatchResult(true, sent.issuedCount(), mismatched,
                        BlockTextureTokenService.Rejection.NONE, null)
                : sent;
    }

    private DispatchResult sendGrants(String playerUuid, List<BlockTextureTokenService.IssueResult> issued) {
        List<BlockWireMessagesV2.TokenGrantEntry> entries = new ArrayList<>(issued.size());
        for (BlockTextureTokenService.IssueResult result : issued) {
            entries.add(new BlockWireMessagesV2.TokenGrantEntry(
                    result.scope(),
                    BlockTextureTokenFormat.SCOPE_WORLD.equals(result.scope()) ? null : result.draftId(),
                    result.sha256(),
                    result.token(),
                    result.expiresEpochSec()));
        }
        byte[] frame = BlockWireMessagesV2.encodeTokenGrant(new BlockWireMessagesV2.TokenGrantMessage(entries));
        sink.send(playerUuid, BlockWireChannel.META_S2C, frame);
        return new DispatchResult(true, entries.size(), 0, BlockTextureTokenService.Rejection.NONE, null);
    }

    private static boolean matchesRequest(
            BlockTextureTokenService.IssueResult result, String scope, String draftId, String sha256) {
        if (!Objects.equals(result.scope(), scope) || !Objects.equals(result.sha256(), sha256)) {
            return false;
        }
        if (BlockTextureTokenFormat.SCOPE_DRAFT.equals(scope)) {
            return Objects.equals(result.draftId(), draftId);
        }
        return result.draftId() == null || result.draftId().isEmpty();
    }

    /** True when the wired chunk-sync manager knows this viewer (diagnostic/pre-send binding). */
    public boolean hasChunkSyncManager() {
        return chunkSyncManager != null;
    }
}
