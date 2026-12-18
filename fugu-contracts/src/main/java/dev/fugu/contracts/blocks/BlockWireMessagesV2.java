package dev.fugu.contracts.blocks;

import static dev.fugu.contracts.blocks.BlockWireJsonSupport.newMap;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.optString;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.putIfNonNull;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqBool;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqInt;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqList;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqLong;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqObject;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqString;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * B-233b V2 S2C wire extensions (design 5.2): {@code FBS1} {@code server_hello} /
 * {@code draft_state} / {@code order_quote} / {@code order_result} /
 * {@code script_validation} / {@code studio_error}, {@code FBM1 token_grant},
 * {@code FBC1 chunk_snapshot_part} and the extended {@code FBD1 chunk_delta}.
 *
 * <p>The legacy codec in {@link BlockWireMessages} is untouched: the three legacy
 * 3-form {@code tokenRef}-optional messages ({@code catalog_page}, {@code draft_meta},
 * {@code meta_batch}) keep decoding exactly as before, and legacy chunk frames remain
 * available only on connections where {@code v1_chunk_split} was not negotiated.
 * Every new message validates its fields in its compact constructor; decoding checks
 * the negotiated-capability permission matrix and an exact per-kind key set.
 */
public final class BlockWireMessagesV2 {
    private BlockWireMessagesV2() {}

    public static final String KIND_SERVER_HELLO = "server_hello";
    public static final String KIND_DRAFT_STATE = "draft_state";
    public static final String KIND_ORDER_QUOTE = "order_quote";
    public static final String KIND_ORDER_RESULT = "order_result";
    public static final String KIND_SCRIPT_VALIDATION = "script_validation";
    public static final String KIND_STUDIO_ERROR = "studio_error";
    public static final String KIND_TOKEN_GRANT = "token_grant";
    public static final String KIND_CHUNK_SNAPSHOT_PART = "chunk_snapshot_part";
    // Extended deltas reuse the legacy kind name "chunk_delta" on FBD1 (design 5.2).

    public static final int MAX_SNAPSHOT_PARTS = 512;
    public static final int MAX_TOKEN_GRANTS = 16;
    public static final int MAX_SCRIPT_VALIDATION_REASONS = 32;

    // ----- FBS1 server_hello (sole unnegotiated exception: direct reply to client_hello) -----

    public record ServerHelloMessage(
            String requestId, long connectionEpoch, int protocolVersion,
            Set<BlockCapability> negotiatedCaps) {
        public ServerHelloMessage {
            BlockWireJsonSupport.requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
            if (connectionEpoch < 1) {
                throw new IllegalArgumentException("connectionEpoch must be >= 1");
            }
            if (protocolVersion != BlockWireProtocol.WIRE_VERSION) {
                throw new IllegalArgumentException("protocolVersion must be 1");
            }
            Objects.requireNonNull(negotiatedCaps, "negotiatedCaps");
            if (negotiatedCaps.size() > BlockCapability.MAX_NEGOTIATED_CAPS) {
                throw new IllegalArgumentException("negotiatedCaps exceeds 8 entries");
            }
            if (negotiatedCaps.contains(null)) {
                throw new IllegalArgumentException("negotiatedCaps must not contain null");
            }
            EnumSet<BlockCapability> copy = EnumSet.noneOf(BlockCapability.class);
            copy.addAll(negotiatedCaps);
            negotiatedCaps = Collections.unmodifiableSet(copy);
        }
    }

    // ----- FBS1 draft_state (v1_studio_v2 only) -----

    public record DraftStateMessage(
            String requestId, String draftId, long displayRev, long processingGen,
            String activeRequestId, String status, long expiresEpochSec, int uniqueShaCount) {
        public DraftStateMessage {
            BlockWireJsonSupport.requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
            BlockWireJsonSupport.requireToken(draftId, BlockWireProtocol.MAX_DRAFT_ID_BYTES, "draftId");
            if (displayRev < 0 || processingGen < 0 || expiresEpochSec < 0) {
                throw new IllegalArgumentException("displayRev/processingGen/expiresEpochSec must be >= 0");
            }
            if (activeRequestId != null) {
                BlockWireJsonSupport.requireToken(activeRequestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "activeRequestId");
            }
            if (status == null || !BlockWireMessages.ALLOWED_DRAFT_STATUSES.contains(status)) {
                throw new IllegalArgumentException("unknown draft status: " + status);
            }
            if (uniqueShaCount < 0 || uniqueShaCount > 32) {
                throw new IllegalArgumentException("uniqueShaCount must be in 0..32");
            }
        }
    }

    // ----- FBS1 order_quote (v1_studio_v2 only) -----

    public record OrderQuoteMessage(
            String requestId, String quoteId, BlockOrderKind orderKind, String targetBlockDefId,
            long expectedRevision, int quantity, long amountMinor, String currencyId,
            String baseMaterialKey, int baseMaterialCount, String deliveryMode,
            long expiresEpochSec, String termsFingerprint) {
        public OrderQuoteMessage {
            BlockWireJsonSupport.requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
            BlockWireJsonSupport.requireToken(quoteId, BlockWireProtocol.MAX_ORDER_ID_BYTES, "quoteId");
            BlockWireJsonSupport.requireNoPipe(quoteId, "quoteId");
            Objects.requireNonNull(orderKind, "orderKind");
            BlockWireJsonSupport.requireBlockDefId(targetBlockDefId);
            if (expectedRevision < 0) {
                throw new IllegalArgumentException("expectedRevision must be >= 0");
            }
            if (quantity != 16 && quantity != 64) {
                throw new IllegalArgumentException("quantity must be 16 or 64");
            }
            if (quantity != orderKind.fixedQuantity()) {
                throw new IllegalArgumentException(
                        "quantity " + quantity + " does not match orderKind " + orderKind);
            }
            CustomBlockContract.validatePublicStackPriceMinor(amountMinor);
            // Kind-fixed amounts mirrored from the block_orders DDL CHECK (P2-20):
            // REGISTER_PAID is one of the three registration tiers, coin mass
            // production is fixed, material/free kinds are zero, paid catalog
            // purchases are strictly positive.
            switch (orderKind) {
                case REGISTER_PAID -> {
                    if (amountMinor != 150_000L && amountMinor != 250_000L && amountMinor != 350_000L) {
                        throw new IllegalArgumentException(
                                "REGISTER_PAID amountMinor must be 150000, 250000 or 350000: " + amountMinor);
                    }
                }
                case MASS_PRODUCE_COIN -> {
                    if (amountMinor != 10_000L) {
                        throw new IllegalArgumentException(
                                "MASS_PRODUCE_COIN amountMinor must be 10000: " + amountMinor);
                    }
                }
                case MASS_PRODUCE_MATERIAL, CATALOG_BUY_FREE -> {
                    if (amountMinor != 0L) {
                        throw new IllegalArgumentException(
                                orderKind + " amountMinor must be 0: " + amountMinor);
                    }
                }
                case CATALOG_BUY_PAID -> {
                    if (amountMinor < 1L) {
                        throw new IllegalArgumentException(
                                "CATALOG_BUY_PAID amountMinor must be >= 1: " + amountMinor);
                    }
                }
            }
            if (!CustomBlockContract.CURRENCY_ID.value().equals(currencyId)) {
                throw new IllegalArgumentException("currencyId must be fugu_coin: " + currencyId);
            }
            if (orderKind.requiresBaseMaterial()) {
                requireMaterialKey(baseMaterialKey);
                if (baseMaterialCount != 64) {
                    throw new IllegalArgumentException("MASS_PRODUCE_MATERIAL requires baseMaterialCount == 64");
                }
            } else {
                if (baseMaterialKey != null) {
                    throw new IllegalArgumentException("baseMaterialKey is only allowed for MASS_PRODUCE_MATERIAL");
                }
                if (baseMaterialCount != 0) {
                    throw new IllegalArgumentException("baseMaterialCount must be 0 without a base material");
                }
            }
            if (!"EXPLICIT_CLAIM_ONLY".equals(deliveryMode)) {
                throw new IllegalArgumentException("deliveryMode must be EXPLICIT_CLAIM_ONLY");
            }
            if (expiresEpochSec < 0) {
                throw new IllegalArgumentException("expiresEpochSec must be >= 0");
            }
            BlockWireJsonSupport.requireSha(termsFingerprint);
        }
    }

    // ----- FBS1 order_result (v1_studio_v2 only) -----

    public record OrderResultMessage(
            String requestId, String orderId, String quoteId, BlockOrderStatus orderStatus, boolean queryable) {
        public OrderResultMessage {
            BlockWireJsonSupport.requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
            BlockWireJsonSupport.requireToken(orderId, BlockWireProtocol.MAX_ORDER_ID_BYTES, "orderId");
            BlockWireJsonSupport.requireNoPipe(orderId, "orderId");
            BlockWireJsonSupport.requireToken(quoteId, BlockWireProtocol.MAX_ORDER_ID_BYTES, "quoteId");
            BlockWireJsonSupport.requireNoPipe(quoteId, "quoteId");
            Objects.requireNonNull(orderStatus, "orderStatus");
        }
    }

    // ----- FBS1 script_validation (v1_studio_v2 only) -----

    public record ScriptValidationMessage(
            String requestId, String draftId, long baseRev, long processingGen,
            boolean valid, boolean normalizedEmpty, List<String> reasons) {
        public ScriptValidationMessage {
            BlockWireJsonSupport.requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
            BlockWireJsonSupport.requireToken(draftId, BlockWireProtocol.MAX_DRAFT_ID_BYTES, "draftId");
            if (baseRev < 0 || processingGen < 0) {
                throw new IllegalArgumentException("baseRev/processingGen must be >= 0");
            }
            if (reasons == null) {
                throw new IllegalArgumentException("reasons must not be null");
            }
            if (reasons.size() > MAX_SCRIPT_VALIDATION_REASONS) {
                throw new IllegalArgumentException("reasons exceeds 32 entries");
            }
            for (String reason : reasons) {
                if (reason == null) {
                    throw new IllegalArgumentException("reasons must not contain null");
                }
                BlockWireProtocol.validateUtf8ByteLength(reason, 128, "reason");
            }
            reasons = List.copyOf(reasons);
        }
    }

    // ----- FBS1 studio_error (v1_studio_v2 only; existing error codes + detail allow-list) -----

    public record StudioErrorMessage(String requestId, CustomBlockErrorCode error, String detail) {
        public StudioErrorMessage {
            BlockWireJsonSupport.requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
            Objects.requireNonNull(error, "error");
            StudioErrorDetail.requireAllowedPair(error, detail);
            if (detail != null) {
                BlockWireProtocol.validateUtf8ByteLength(detail, 64, "detail");
            }
        }
    }

    // ----- FBM1 token_grant (v1_token_grant only) -----

    public record TokenGrantEntry(
            String scope, String draftId, String sha256, String token, long expiresEpochSec) {
        public TokenGrantEntry {
            if (!BlockTextureTokenFormat.isValidScope(scope)) {
                throw new IllegalArgumentException("scope must be world or draft: " + scope);
            }
            if (BlockTextureTokenFormat.SCOPE_DRAFT.equals(scope)) {
                if (!BlockTextureTokenFormat.isValidDraftId(draftId)) {
                    throw new IllegalArgumentException("draft scope requires a valid draftId");
                }
            } else {
                if (draftId != null && !draftId.isEmpty()) {
                    throw new IllegalArgumentException("world scope must not carry a draftId");
                }
                draftId = null;
            }
            BlockWireJsonSupport.requireSha(sha256);
            BlockWireJsonSupport.requireToken(token, BlockTextureTokenFormat.MAX_TOKEN_GRANT_TOKEN_BYTES, "token");
            if (expiresEpochSec < 1) {
                throw new IllegalArgumentException("expiresEpochSec must be >= 1");
            }
        }
    }

    public record TokenGrantMessage(List<TokenGrantEntry> grants) {
        public TokenGrantMessage {
            if (grants == null || grants.isEmpty() || grants.size() > MAX_TOKEN_GRANTS) {
                throw new IllegalArgumentException("grants must contain 1..16 entries");
            }
            grants = List.copyOf(grants);
        }
    }

    // ----- FBC1 chunk_snapshot_part (v1_chunk_split only; totalParts 1..512) -----

    public record ChunkSnapshotPartMessage(
            String worldKey, int chunkX, int chunkZ, long chunkGen, long seq,
            long contentVersion, long subscriptionEpoch, boolean fullReset,
            int partIndex, int totalParts, List<String> palette,
            List<BlockWireMessages.ChunkBlockEntry> blocks) {
        public ChunkSnapshotPartMessage {
            BlockWireJsonSupport.requireWorldKey(worldKey);
            if (chunkGen < 0 || seq < 0 || contentVersion < 0) {
                throw new IllegalArgumentException("chunkGen/seq/contentVersion must be >= 0");
            }
            if (subscriptionEpoch < 1) {
                throw new IllegalArgumentException("subscriptionEpoch must be >= 1");
            }
            if (totalParts < 1 || totalParts > MAX_SNAPSHOT_PARTS) {
                throw new IllegalArgumentException("totalParts must be in 1..512");
            }
            if (partIndex < 0 || partIndex >= totalParts) {
                throw new IllegalArgumentException("partIndex must be in 0..totalParts-1");
            }
            if (fullReset != (partIndex == 0)) {
                throw new IllegalArgumentException("fullReset must be true exactly when partIndex == 0");
            }
            if (palette == null || palette.size() > BlockWireProtocol.MAX_CHUNK_PALETTE) {
                throw new IllegalArgumentException("palette size out of bounds");
            }
            palette = List.copyOf(palette);
            for (String defId : palette) {
                BlockWireJsonSupport.requireBlockDefId(defId);
            }
            if (new HashSet<>(palette).size() != palette.size()) {
                throw new IllegalArgumentException("part-local palette entries must be distinct");
            }
            if (blocks == null || blocks.size() > BlockWireProtocol.MAX_CHUNK_BLOCKS) {
                throw new IllegalArgumentException("blocks size out of bounds");
            }
            blocks = List.copyOf(blocks);
            Set<String> coords = new HashSet<>();
            for (BlockWireMessages.ChunkBlockEntry block : blocks) {
                if (block.paletteIndex() >= palette.size()) {
                    throw new IllegalArgumentException("paletteIndex out of part-local palette bounds");
                }
                BlockWireJsonSupport.requireInChunk(block.x(), block.z(), chunkX, chunkZ);
                if (!coords.add(block.x() + "," + block.y() + "," + block.z())) {
                    throw new IllegalArgumentException("duplicate block coordinate within part");
                }
            }
        }
    }

    // ----- FBD1 extended chunk_delta (v1_chunk_split only) -----

    public record ExtendedChunkDeltaMessage(
            String worldKey, int chunkX, int chunkZ, long chunkGen, long seq,
            boolean fullReset, long subscriptionEpoch, long baseContentVersion,
            long contentVersion, List<BlockWireMessages.DeltaEntry> changes) {
        public ExtendedChunkDeltaMessage {
            if (fullReset) {
                throw new IllegalArgumentException("chunk delta must not set fullReset");
            }
            BlockWireJsonSupport.requireWorldKey(worldKey);
            if (chunkGen < 0 || seq < 0) {
                throw new IllegalArgumentException("chunkGen/seq must be >= 0");
            }
            if (subscriptionEpoch < 1) {
                throw new IllegalArgumentException("subscriptionEpoch must be >= 1");
            }
            if (baseContentVersion < 0) {
                throw new IllegalArgumentException("baseContentVersion must be >= 0");
            }
            if (contentVersion <= baseContentVersion) {
                throw new IllegalArgumentException("contentVersion must be > baseContentVersion");
            }
            if (changes == null || changes.size() > BlockWireProtocol.MAX_DELTA_CHANGES) {
                throw new IllegalArgumentException("changes size out of bounds");
            }
            changes = List.copyOf(changes);
            for (BlockWireMessages.DeltaEntry change : changes) {
                BlockWireJsonSupport.requireInChunk(change.x(), change.z(), chunkX, chunkZ);
            }
        }
    }

    // ----- Encoding -----

    public static byte[] encodeServerHello(ServerHelloMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_SERVER_HELLO);
        map.put("requestId", message.requestId());
        map.put("connectionEpoch", message.connectionEpoch());
        map.put("protocolVersion", (long) message.protocolVersion());
        map.put("negotiatedCaps",
                new ArrayList<>(BlockCapabilityNegotiation.toWireNames(message.negotiatedCaps())));
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeDraftState(DraftStateMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_DRAFT_STATE);
        map.put("requestId", message.requestId());
        map.put("draftId", message.draftId());
        map.put("displayRev", message.displayRev());
        map.put("processingGen", message.processingGen());
        putIfNonNull(map, "activeRequestId", message.activeRequestId());
        map.put("status", message.status());
        map.put("expiresEpochSec", message.expiresEpochSec());
        map.put("uniqueShaCount", (long) message.uniqueShaCount());
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeOrderQuote(OrderQuoteMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_ORDER_QUOTE);
        map.put("requestId", message.requestId());
        map.put("quoteId", message.quoteId());
        map.put("orderKind", message.orderKind().name());
        map.put("targetBlockDefId", message.targetBlockDefId());
        map.put("expectedRevision", message.expectedRevision());
        map.put("quantity", (long) message.quantity());
        map.put("amountMinor", message.amountMinor());
        map.put("currencyId", message.currencyId());
        putIfNonNull(map, "baseMaterialKey", message.baseMaterialKey());
        map.put("baseMaterialCount", (long) message.baseMaterialCount());
        map.put("deliveryMode", message.deliveryMode());
        map.put("expiresEpochSec", message.expiresEpochSec());
        map.put("termsFingerprint", message.termsFingerprint());
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeOrderResult(OrderResultMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_ORDER_RESULT);
        map.put("requestId", message.requestId());
        map.put("orderId", message.orderId());
        map.put("quoteId", message.quoteId());
        map.put("orderStatus", message.orderStatus().name());
        map.put("queryable", message.queryable());
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeScriptValidation(ScriptValidationMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_SCRIPT_VALIDATION);
        map.put("requestId", message.requestId());
        map.put("draftId", message.draftId());
        map.put("baseRev", message.baseRev());
        map.put("processingGen", message.processingGen());
        map.put("valid", message.valid());
        map.put("normalizedEmpty", message.normalizedEmpty());
        map.put("reasons", new ArrayList<>(message.reasons()));
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeStudioError(StudioErrorMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_STUDIO_ERROR);
        map.put("requestId", message.requestId());
        map.put("error", message.error().name());
        putIfNonNull(map, "detail", message.detail());
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeTokenGrant(TokenGrantMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_TOKEN_GRANT);
        List<Object> grants = new ArrayList<>();
        for (TokenGrantEntry g : message.grants()) {
            Map<String, Object> item = newMap();
            item.put("scope", g.scope());
            putIfNonNull(item, "draftId", g.draftId());
            item.put("sha256", g.sha256());
            item.put("token", g.token());
            item.put("expiresEpochSec", g.expiresEpochSec());
            grants.add(item);
        }
        map.put("grants", grants);
        return BlockWireProtocol.encodeFrame(BlockWireChannel.META_S2C, map);
    }

    public static byte[] encodeChunkSnapshotPart(ChunkSnapshotPartMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", KIND_CHUNK_SNAPSHOT_PART);
        map.put("worldKey", message.worldKey());
        map.put("chunkX", (long) message.chunkX());
        map.put("chunkZ", (long) message.chunkZ());
        map.put("chunkGen", message.chunkGen());
        map.put("seq", message.seq());
        map.put("contentVersion", message.contentVersion());
        map.put("subscriptionEpoch", message.subscriptionEpoch());
        map.put("fullReset", message.fullReset());
        map.put("partIndex", (long) message.partIndex());
        map.put("totalParts", (long) message.totalParts());
        map.put("palette", new ArrayList<>(message.palette()));
        List<Object> blocks = new ArrayList<>();
        for (BlockWireMessages.ChunkBlockEntry b : message.blocks()) {
            Map<String, Object> item = newMap();
            item.put("x", (long) b.x());
            item.put("y", (long) b.y());
            item.put("z", (long) b.z());
            item.put("pal", (long) b.paletteIndex());
            item.put("rev", b.revision());
            item.put("state", (long) b.stateIndex());
            blocks.add(item);
        }
        map.put("blocks", blocks);
        return BlockWireProtocol.encodeFrame(BlockWireChannel.CHUNK_S2C, map);
    }

    public static byte[] encodeExtendedChunkDelta(ExtendedChunkDeltaMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = newMap();
        map.put("kind", BlockWireMessages.KIND_CHUNK_DELTA);
        map.put("worldKey", message.worldKey());
        map.put("chunkX", (long) message.chunkX());
        map.put("chunkZ", (long) message.chunkZ());
        map.put("chunkGen", message.chunkGen());
        map.put("seq", message.seq());
        map.put("fullReset", message.fullReset());
        map.put("subscriptionEpoch", message.subscriptionEpoch());
        map.put("baseContentVersion", message.baseContentVersion());
        map.put("contentVersion", message.contentVersion());
        List<Object> changes = new ArrayList<>();
        for (BlockWireMessages.DeltaEntry c : message.changes()) {
            Map<String, Object> item = newMap();
            item.put("x", (long) c.x());
            item.put("y", (long) c.y());
            item.put("z", (long) c.z());
            item.put("def", c.blockDefId());
            item.put("rev", c.revision());
            item.put("state", (long) c.stateIndex());
            changes.add(item);
        }
        map.put("changes", changes);
        return BlockWireProtocol.encodeFrame(BlockWireChannel.DELTA_S2C, map);
    }

    // ----- Decoding -----

    /** Decodes the sole unnegotiated exception frame; no capability check applies. */
    public static ServerHelloMessage decodeServerHello(byte[] frame) {
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "requestId", "connectionEpoch", "protocolVersion", "negotiatedCaps"));
        if (!KIND_SERVER_HELLO.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBS1 kind must be server_hello");
        }
        List<String> caps = new ArrayList<>();
        for (Object raw : reqList(map, "negotiatedCaps", BlockCapability.MAX_NEGOTIATED_CAPS)) {
            if (!(raw instanceof String s)) {
                throw new IllegalArgumentException("negotiatedCaps entries must be strings");
            }
            caps.add(s);
        }
        return new ServerHelloMessage(
                reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                reqLong(map, "connectionEpoch"),
                reqInt(map, "protocolVersion"),
                BlockCapabilityNegotiation.parseWireNames(caps, "negotiatedCaps"));
    }

    public static DraftStateMessage decodeDraftState(byte[] frame, Set<BlockCapability> negotiated) {
        requireStudioV2(negotiated);
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "requestId", "draftId", "displayRev", "processingGen",
                        "activeRequestId", "status", "expiresEpochSec", "uniqueShaCount"));
        if (!KIND_DRAFT_STATE.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBS1 kind must be draft_state");
        }
        return new DraftStateMessage(
                reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                reqLong(map, "displayRev"), reqLong(map, "processingGen"),
                optString(map, "activeRequestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                reqString(map, "status", 32),
                reqLong(map, "expiresEpochSec"),
                reqInt(map, "uniqueShaCount"));
    }

    public static OrderQuoteMessage decodeOrderQuote(byte[] frame, Set<BlockCapability> negotiated) {
        requireStudioV2(negotiated);
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "requestId", "quoteId", "orderKind", "targetBlockDefId",
                        "expectedRevision", "quantity", "amountMinor", "currencyId",
                        "baseMaterialKey", "baseMaterialCount", "deliveryMode",
                        "expiresEpochSec", "termsFingerprint"));
        if (!KIND_ORDER_QUOTE.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBS1 kind must be order_quote");
        }
        return new OrderQuoteMessage(
                reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                reqString(map, "quoteId", BlockWireProtocol.MAX_ORDER_ID_BYTES),
                BlockOrderKind.fromWireName(reqString(map, "orderKind", 32)),
                reqString(map, "targetBlockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                reqLong(map, "expectedRevision"),
                reqInt(map, "quantity"),
                reqLong(map, "amountMinor"),
                reqString(map, "currencyId", 64),
                optString(map, "baseMaterialKey", BlockWireProtocol.MAX_HOST_MATERIAL_KEY_BYTES),
                reqInt(map, "baseMaterialCount"),
                reqString(map, "deliveryMode", 64),
                reqLong(map, "expiresEpochSec"),
                reqString(map, "termsFingerprint", 64));
    }

    public static OrderResultMessage decodeOrderResult(byte[] frame, Set<BlockCapability> negotiated) {
        requireStudioV2(negotiated);
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "requestId", "orderId", "quoteId", "orderStatus", "queryable"));
        if (!KIND_ORDER_RESULT.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBS1 kind must be order_result");
        }
        return new OrderResultMessage(
                reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                reqString(map, "orderId", BlockWireProtocol.MAX_ORDER_ID_BYTES),
                reqString(map, "quoteId", BlockWireProtocol.MAX_ORDER_ID_BYTES),
                BlockOrderStatus.fromWireName(reqString(map, "orderStatus", 32)),
                reqBool(map, "queryable"));
    }

    public static ScriptValidationMessage decodeScriptValidation(byte[] frame, Set<BlockCapability> negotiated) {
        requireStudioV2(negotiated);
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "requestId", "draftId", "baseRev", "processingGen",
                        "valid", "normalizedEmpty", "reasons"));
        if (!KIND_SCRIPT_VALIDATION.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBS1 kind must be script_validation");
        }
        List<String> reasons = new ArrayList<>();
        for (Object raw : reqList(map, "reasons", MAX_SCRIPT_VALIDATION_REASONS)) {
            if (!(raw instanceof String s)) {
                throw new IllegalArgumentException("reasons entries must be strings");
            }
            reasons.add(s);
        }
        return new ScriptValidationMessage(
                reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                reqLong(map, "baseRev"), reqLong(map, "processingGen"),
                reqBool(map, "valid"), reqBool(map, "normalizedEmpty"), reasons);
    }

    public static StudioErrorMessage decodeStudioError(byte[] frame, Set<BlockCapability> negotiated) {
        requireStudioV2(negotiated);
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "requestId", "error", "detail"));
        if (!KIND_STUDIO_ERROR.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBS1 kind must be studio_error");
        }
        String errorName = reqString(map, "error", 64);
        CustomBlockErrorCode error;
        try {
            error = CustomBlockErrorCode.valueOf(errorName);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("unknown studio_error error code: " + errorName);
        }
        return new StudioErrorMessage(
                reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                error,
                optString(map, "detail", 64));
    }

    public static TokenGrantMessage decodeTokenGrant(byte[] frame, Set<BlockCapability> negotiated) {
        if (!BlockCapabilityNegotiation.allowsTokenGrant(negotiated)) {
            throw new IllegalArgumentException("token_grant requires v1_token_grant");
        }
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.META_S2C, frame,
                Set.of("kind", "grants"));
        if (!KIND_TOKEN_GRANT.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBM1 kind must be token_grant");
        }
        List<TokenGrantEntry> grants = new ArrayList<>();
        for (Object raw : reqList(map, "grants", MAX_TOKEN_GRANTS)) {
            Map<String, Object> item = reqObject(raw, Set.of("scope", "draftId", "sha256", "token", "expiresEpochSec"));
            grants.add(new TokenGrantEntry(
                    reqString(item, "scope", 16),
                    optString(item, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                    reqString(item, "sha256", 64),
                    reqString(item, "token", BlockTextureTokenFormat.MAX_TOKEN_GRANT_TOKEN_BYTES),
                    reqLong(item, "expiresEpochSec")));
        }
        return new TokenGrantMessage(grants);
    }

    public static ChunkSnapshotPartMessage decodeChunkSnapshotPart(byte[] frame, Set<BlockCapability> negotiated) {
        if (!BlockCapabilityNegotiation.allowsChunkSplitFrames(negotiated)) {
            throw new IllegalArgumentException("chunk_snapshot_part requires v1_chunk_split");
        }
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.CHUNK_S2C, frame,
                Set.of("kind", "worldKey", "chunkX", "chunkZ", "chunkGen", "seq",
                        "contentVersion", "subscriptionEpoch", "fullReset", "partIndex",
                        "totalParts", "palette", "blocks"));
        if (!KIND_CHUNK_SNAPSHOT_PART.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBC1 kind must be chunk_snapshot_part");
        }
        List<String> palette = new ArrayList<>();
        for (Object raw : reqList(map, "palette", BlockWireProtocol.MAX_CHUNK_PALETTE)) {
            if (!(raw instanceof String s)) {
                throw new IllegalArgumentException("palette entries must be strings");
            }
            palette.add(s);
        }
        List<BlockWireMessages.ChunkBlockEntry> blocks = new ArrayList<>();
        for (Object raw : reqList(map, "blocks", BlockWireProtocol.MAX_CHUNK_BLOCKS)) {
            Map<String, Object> item = reqObject(raw, Set.of("x", "y", "z", "pal", "rev", "state"));
            blocks.add(new BlockWireMessages.ChunkBlockEntry(
                    reqInt(item, "x"), reqInt(item, "y"), reqInt(item, "z"),
                    reqInt(item, "pal"), reqLong(item, "rev"), reqInt(item, "state")));
        }
        return new ChunkSnapshotPartMessage(
                reqString(map, "worldKey", BlockWireProtocol.MAX_WORLD_KEY_BYTES),
                reqInt(map, "chunkX"), reqInt(map, "chunkZ"),
                reqLong(map, "chunkGen"), reqLong(map, "seq"),
                reqLong(map, "contentVersion"), reqLong(map, "subscriptionEpoch"),
                reqBool(map, "fullReset"),
                reqInt(map, "partIndex"), reqInt(map, "totalParts"),
                palette, blocks);
    }

    /** Extended delta decode; legacy-schema frames on a split connection are rejected. */
    public static ExtendedChunkDeltaMessage decodeExtendedChunkDelta(byte[] frame, Set<BlockCapability> negotiated) {
        if (!BlockCapabilityNegotiation.allowsChunkSplitFrames(negotiated)) {
            throw new IllegalArgumentException("extended chunk_delta requires v1_chunk_split");
        }
        Map<String, Object> map = BlockWireProtocol.decodeFrame(BlockWireChannel.DELTA_S2C, frame,
                Set.of("kind", "worldKey", "chunkX", "chunkZ", "chunkGen", "seq", "fullReset",
                        "subscriptionEpoch", "baseContentVersion", "contentVersion", "changes"));
        if (!BlockWireMessages.KIND_CHUNK_DELTA.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBD1 kind must be chunk_delta");
        }
        return new ExtendedChunkDeltaMessage(
                reqString(map, "worldKey", BlockWireProtocol.MAX_WORLD_KEY_BYTES),
                reqInt(map, "chunkX"), reqInt(map, "chunkZ"),
                reqLong(map, "chunkGen"), reqLong(map, "seq"), reqBool(map, "fullReset"),
                reqLong(map, "subscriptionEpoch"), reqLong(map, "baseContentVersion"),
                reqLong(map, "contentVersion"),
                deltaChangesFrom(map));
    }

    /**
     * Capability-aware {@code FBD1} decode: split-negotiated connections accept only the
     * extended schema; all others accept only the legacy schema (existing decoder).
     */
    public static Object decodeChunkDelta(byte[] frame, Set<BlockCapability> negotiated) {
        Objects.requireNonNull(negotiated, "negotiated");
        if (BlockCapabilityNegotiation.allowsChunkSplitFrames(negotiated)) {
            return decodeExtendedChunkDelta(frame, negotiated);
        }
        return BlockWireMessages.decodeChunkDelta(frame);
    }

    /**
     * Unified {@code FBS1} V2 decode dispatching on {@code kind}. Legacy kinds delegate to
     * the untouched legacy codec; {@code server_hello} is always permitted (direct reply);
     * the five studio kinds require {@code v1_studio_v2}.
     */
    public static Object decodeStudioFrameV2(byte[] frame, Set<BlockCapability> negotiated) {
        Objects.requireNonNull(negotiated, "negotiated");
        Map<String, Object> peek = BlockWireProtocol.decodeFrame(
                BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "page", "totalPages", "tokenExpiresEpochSec", "tokenRef", "items",
                        "draftId", "draftRev", "blockDefId", "textureSha256", "resolutionEdge",
                        "status", "balanceMinor",
                        "requestId", "connectionEpoch", "protocolVersion", "negotiatedCaps",
                        "displayRev", "processingGen", "activeRequestId", "expiresEpochSec", "uniqueShaCount",
                        "quoteId", "orderKind", "targetBlockDefId", "expectedRevision", "quantity",
                        "amountMinor", "currencyId", "baseMaterialKey", "baseMaterialCount",
                        "deliveryMode", "termsFingerprint",
                        "orderId", "orderStatus", "queryable",
                        "baseRev", "valid", "normalizedEmpty", "reasons",
                        "error", "detail"));
        String kind = reqString(peek, "kind", 32);
        return switch (kind) {
            case BlockWireMessages.KIND_CATALOG_PAGE, BlockWireMessages.KIND_DRAFT_META ->
                    BlockWireMessages.decodeStudioFrame(frame);
            case KIND_SERVER_HELLO -> decodeServerHello(frame);
            case KIND_DRAFT_STATE -> decodeDraftState(frame, negotiated);
            case KIND_ORDER_QUOTE -> decodeOrderQuote(frame, negotiated);
            case KIND_ORDER_RESULT -> decodeOrderResult(frame, negotiated);
            case KIND_SCRIPT_VALIDATION -> decodeScriptValidation(frame, negotiated);
            case KIND_STUDIO_ERROR -> decodeStudioError(frame, negotiated);
            default -> throw new IllegalArgumentException("unknown FBS1 kind: " + kind);
        };
    }

    private static List<BlockWireMessages.DeltaEntry> deltaChangesFrom(Map<String, Object> map) {
        List<BlockWireMessages.DeltaEntry> changes = new ArrayList<>();
        for (Object raw : reqList(map, "changes", BlockWireProtocol.MAX_DELTA_CHANGES)) {
            Map<String, Object> item = reqObject(raw, Set.of("x", "y", "z", "def", "rev", "state"));
            Object def = item.get("def");
            String defId = def == null ? null : reqString(item, "def", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES);
            changes.add(new BlockWireMessages.DeltaEntry(
                    reqInt(item, "x"), reqInt(item, "y"), reqInt(item, "z"),
                    defId, reqLong(item, "rev"), reqInt(item, "state")));
        }
        return changes;
    }

    private static void requireStudioV2(Set<BlockCapability> negotiated) {
        if (!BlockCapabilityNegotiation.allowsStudioV2S2cFrame(negotiated)) {
            throw new IllegalArgumentException("frame requires v1_studio_v2");
        }
    }

    private static void requireMaterialKey(String value) {
        if (value == null || value.isBlank()
                || BlockWireProtocol.utf8Length(value) > BlockWireProtocol.MAX_HOST_MATERIAL_KEY_BYTES) {
            throw new IllegalArgumentException("invalid baseMaterialKey: " + value);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == ':' || c == '.' || c == '/';
            if (!ok) {
                throw new IllegalArgumentException("baseMaterialKey contains illegal char: " + value);
            }
        }
        if (!value.contains(":")) {
            throw new IllegalArgumentException("baseMaterialKey must be namespaced: " + value);
        }
    }
}
