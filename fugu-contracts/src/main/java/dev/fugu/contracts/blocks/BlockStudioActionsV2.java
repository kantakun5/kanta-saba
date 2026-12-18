package dev.fugu.contracts.blocks;

import static dev.fugu.contracts.blocks.BlockWireJsonSupport.newMap;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.optInt;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.optString;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.putIfNonNull;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqBool;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqInt;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqList;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqLong;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqObject;
import static dev.fugu.contracts.blocks.BlockWireJsonSupport.reqString;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * B-233b V2 {@code FBA1} (C2S) studio actions (design 5.2): the new 16 operations plus
 * the generation-carrying {@code v1_studio_v2} schemas of the existing
 * {@code generate} / {@code edit_region} / {@code cancel} trio.
 *
 * <p>Every action has an exact, per-action key set: unknown keys are rejected, and keys
 * that belong to a different action or schema generation are rejected rather than
 * ignored. Notable strict separations:
 * <ul>
 *   <li>Public trio: {@code publish_block} (PRIVATE&rarr;PUBLIC), {@code unpublish_block}
 *       (PUBLIC&rarr;PRIVATE) and {@code set_public_price} (price only, never visibility)
 *       are three distinct actions with distinct key sets — no implicit publish.</li>
 *   <li>{@code request_chunk_resync} has two schemas discriminated by the negotiated
 *       capability, never by guessing: legacy single-{@code seq} only on
 *       {@code v1_studio_v2} connections without {@code v1_chunk_split}; the extended
 *       {@code (subscriptionEpoch, baseMissing, hintContentVersion? |
 *       appliedContentVersion+appliedSeq)} schema only on {@code v1_chunk_split}
 *       connections. Cross-schema keys are unknown-key rejections in both directions.</li>
 *   <li>{@code chunk_sync_ack} (R3/N01) is the recovery-apply confirmation for
 *       {@code v1_chunk_split} connections only; acceptance additionally requires the
 *       authoritative expected tuple (see {@link ChunkSyncAckExpectation}).</li>
 *   <li>{@code activeRequestId} exists only in the V2 {@code cancel} schema;
 *       {@code generate} / {@code edit_region} V2 schemas reject it as an unknown key.</li>
 * </ul>
 *
 * <p>The legacy 11-action codec ({@link BlockWireMessages#decodeStudioAction}) is
 * untouched; {@link #decodeActionV2} deliberately rejects the eight legacy-only actions
 * so routers must choose the decoder by negotiated capability, not by payload sniffing.
 * Script node {@code launchSpeed}/{@code teleportDistance} travel as canonical decimal
 * strings ({@link CanonicalDecimal}); JSON numbers for them are rejected.
 */
public final class BlockStudioActionsV2 {
    private BlockStudioActionsV2() {}

    public static final String ACTION_CLIENT_HELLO = "client_hello";
    public static final String ACTION_CREATE_DRAFT = "create_draft";
    public static final String ACTION_UPDATE_DRAFT_SCRIPT = "update_draft_script";
    public static final String ACTION_UNDO_DRAFT = "undo_draft";
    public static final String ACTION_REDO_DRAFT = "redo_draft";
    public static final String ACTION_DISCARD_DRAFT = "discard_draft";
    public static final String ACTION_REQUEST_QUOTE = "request_quote";
    public static final String ACTION_CONFIRM_ORDER = "confirm_order";
    public static final String ACTION_CLAIM_ORDER = "claim_order";
    public static final String ACTION_PUBLISH_BLOCK = "publish_block";
    public static final String ACTION_UNPUBLISH_BLOCK = "unpublish_block";
    public static final String ACTION_SET_PUBLIC_PRICE = "set_public_price";
    public static final String ACTION_DELETE_BLOCK = "delete_block";
    public static final String ACTION_REQUEST_CHUNK_RESYNC = "request_chunk_resync";
    public static final String ACTION_CHUNK_SYNC_ACK = "chunk_sync_ack";
    public static final String ACTION_REQUEST_TOKEN_REFRESH = "request_token_refresh";

    /** The 16 new operations (design 5.2 table). */
    public static final Set<String> NEW_ACTION_NAMES = Set.of(
            ACTION_CLIENT_HELLO, ACTION_CREATE_DRAFT, ACTION_UPDATE_DRAFT_SCRIPT,
            ACTION_UNDO_DRAFT, ACTION_REDO_DRAFT, ACTION_DISCARD_DRAFT,
            ACTION_REQUEST_QUOTE, ACTION_CONFIRM_ORDER, ACTION_CLAIM_ORDER,
            ACTION_PUBLISH_BLOCK, ACTION_UNPUBLISH_BLOCK, ACTION_SET_PUBLIC_PRICE,
            ACTION_DELETE_BLOCK, ACTION_REQUEST_CHUNK_RESYNC, ACTION_CHUNK_SYNC_ACK,
            ACTION_REQUEST_TOKEN_REFRESH);

    /** Existing trio with generation-carrying V2 schemas (studio_v2 connections only). */
    public static final Set<String> GENERATION_EXTENDED_ACTION_NAMES =
            Set.of("generate", "edit_region", "cancel");

    public sealed interface Action {
        String action();
        String requestId();
    }

    // ----- Records -----

    public record ClientHelloAction(String requestId, Set<BlockCapability> caps) implements Action {
        public ClientHelloAction {
            requireRequestId(requestId);
            Objects.requireNonNull(caps, "caps");
            caps = BlockCapabilityNegotiation.parseWireNames(
                    BlockCapabilityNegotiation.toWireNames(caps), "caps");
        }

        @Override public String action() { return ACTION_CLIENT_HELLO; }
    }

    public record CreateDraftAction(
            String requestId, int resolutionEdge, BlockPhysicsSpec physics, String displayName)
            implements Action {
        public CreateDraftAction {
            requireRequestId(requestId);
            BlockResolution.fromEdge(resolutionEdge);
            Objects.requireNonNull(physics, "physics");
            if (displayName == null || displayName.isBlank()) {
                throw new IllegalArgumentException("displayName must be non-blank");
            }
            if (displayName.codePointCount(0, displayName.length()) > CustomBlockContract.MAX_DISPLAY_NAME_CHARS) {
                throw new IllegalArgumentException("displayName exceeds 64 chars");
            }
            BlockWireProtocol.validateUtf8ByteLength(
                    displayName, BlockWireProtocol.MAX_DISPLAY_NAME_BYTES, "displayName");
        }

        @Override public String action() { return ACTION_CREATE_DRAFT; }
    }

    public record UpdateDraftScriptAction(
            String requestId, String draftId, long baseRev, long processingGen,
            int scriptVersion, BlockScriptAst script) implements Action {
        public UpdateDraftScriptAction {
            requireRequestId(requestId);
            requireDraftId(draftId);
            requireNonNegative(baseRev, "baseRev");
            requireNonNegative(processingGen, "processingGen");
            Objects.requireNonNull(script, "script");
            if (scriptVersion != BlockScriptAst.SCRIPT_VERSION) {
                throw new IllegalArgumentException("scriptVersion must be 1");
            }
            if (script.scriptVersion() != scriptVersion) {
                throw new IllegalArgumentException("script.scriptVersion must equal scriptVersion");
            }
            script.validate();
        }

        @Override public String action() { return ACTION_UPDATE_DRAFT_SCRIPT; }
    }

    public record UndoDraftAction(String requestId, String draftId, long baseRev, long processingGen)
            implements Action {
        public UndoDraftAction {
            requireRequestId(requestId);
            requireDraftId(draftId);
            requireNonNegative(baseRev, "baseRev");
            requireNonNegative(processingGen, "processingGen");
        }

        @Override public String action() { return ACTION_UNDO_DRAFT; }
    }

    public record RedoDraftAction(String requestId, String draftId, long baseRev, long processingGen)
            implements Action {
        public RedoDraftAction {
            requireRequestId(requestId);
            requireDraftId(draftId);
            requireNonNegative(baseRev, "baseRev");
            requireNonNegative(processingGen, "processingGen");
        }

        @Override public String action() { return ACTION_REDO_DRAFT; }
    }

    public record DiscardDraftAction(String requestId, String draftId, long baseRev, long processingGen)
            implements Action {
        public DiscardDraftAction {
            requireRequestId(requestId);
            requireDraftId(draftId);
            requireNonNegative(baseRev, "baseRev");
            requireNonNegative(processingGen, "processingGen");
        }

        @Override public String action() { return ACTION_DISCARD_DRAFT; }
    }

    public record RequestQuoteAction(
            String requestId, BlockOrderKind orderKind, long baseRev,
            String draftId, Long processingGen, String blockDefId) implements Action {
        public RequestQuoteAction {
            requireRequestId(requestId);
            Objects.requireNonNull(orderKind, "orderKind");
            requireNonNegative(baseRev, "baseRev");
            if (orderKind == BlockOrderKind.REGISTER_PAID) {
                requireDraftId(draftId);
                if (processingGen == null || processingGen < 0) {
                    throw new IllegalArgumentException("REGISTER_PAID requires processingGen >= 0");
                }
                if (blockDefId != null) {
                    throw new IllegalArgumentException("REGISTER_PAID must not carry blockDefId");
                }
            } else {
                BlockWireJsonSupport.requireBlockDefId(blockDefId);
                if (draftId != null || processingGen != null) {
                    throw new IllegalArgumentException(
                            "non-REGISTER_PAID quote must not carry draftId/processingGen");
                }
            }
        }

        @Override public String action() { return ACTION_REQUEST_QUOTE; }
    }

    public record ConfirmOrderAction(String requestId, String quoteId, String termsFingerprint)
            implements Action {
        public ConfirmOrderAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireToken(quoteId, BlockWireProtocol.MAX_ORDER_ID_BYTES, "quoteId");
            BlockWireJsonSupport.requireNoPipe(quoteId, "quoteId");
            BlockWireJsonSupport.requireSha(termsFingerprint);
        }

        @Override public String action() { return ACTION_CONFIRM_ORDER; }
    }

    public record ClaimOrderAction(String requestId, String orderId) implements Action {
        public ClaimOrderAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireToken(orderId, BlockWireProtocol.MAX_ORDER_ID_BYTES, "orderId");
            BlockWireJsonSupport.requireNoPipe(orderId, "orderId");
        }

        @Override public String action() { return ACTION_CLAIM_ORDER; }
    }

    public record PublishBlockAction(String requestId, String blockDefId, long baseRev, long priceMinor)
            implements Action {
        public PublishBlockAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireBlockDefId(blockDefId);
            requireNonNegative(baseRev, "baseRev");
            CustomBlockContract.validatePublicStackPriceMinor(priceMinor);
        }

        @Override public String action() { return ACTION_PUBLISH_BLOCK; }
    }

    public record UnpublishBlockAction(String requestId, String blockDefId, long baseRev) implements Action {
        public UnpublishBlockAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireBlockDefId(blockDefId);
            requireNonNegative(baseRev, "baseRev");
        }

        @Override public String action() { return ACTION_UNPUBLISH_BLOCK; }
    }

    public record SetPublicPriceAction(
            String requestId, String blockDefId, long baseRev, long priceMinor,
            BlockVisibility expectedVisibility) implements Action {
        public SetPublicPriceAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireBlockDefId(blockDefId);
            requireNonNegative(baseRev, "baseRev");
            CustomBlockContract.validatePublicStackPriceMinor(priceMinor);
            Objects.requireNonNull(expectedVisibility, "expectedVisibility");
        }

        @Override public String action() { return ACTION_SET_PUBLIC_PRICE; }
    }

    public record DeleteBlockAction(String requestId, String blockDefId, long baseRev) implements Action {
        public DeleteBlockAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireBlockDefId(blockDefId);
            requireNonNegative(baseRev, "baseRev");
        }

        @Override public String action() { return ACTION_DELETE_BLOCK; }
    }

    /** Legacy single-{@code seq} resync schema (studio_v2 without chunk_split only). */
    public record LegacyRequestChunkResyncAction(
            String requestId, String worldKey, int chunkX, int chunkZ, long chunkGen, long seq)
            implements Action {
        public LegacyRequestChunkResyncAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireWorldKey(worldKey);
            requireNonNegative(chunkGen, "chunkGen");
            requireNonNegative(seq, "seq");
        }

        @Override public String action() { return ACTION_REQUEST_CHUNK_RESYNC; }
    }

    /**
     * Extended resync schema (chunk_split only). {@code baseMissing=true} forbids
     * {@code appliedContentVersion}/{@code appliedSeq} (optional diagnostic
     * {@code hintContentVersion} only, never a delta base); {@code baseMissing=false}
     * requires both applied values and forbids the hint.
     */
    public record ExtendedRequestChunkResyncAction(
            String requestId, String worldKey, int chunkX, int chunkZ, long chunkGen,
            long subscriptionEpoch, boolean baseMissing,
            Long hintContentVersion, Long appliedContentVersion, Long appliedSeq) implements Action {
        public ExtendedRequestChunkResyncAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireWorldKey(worldKey);
            requireNonNegative(chunkGen, "chunkGen");
            if (subscriptionEpoch < 1) {
                throw new IllegalArgumentException("subscriptionEpoch must be >= 1");
            }
            if (baseMissing) {
                if (appliedContentVersion != null || appliedSeq != null) {
                    throw new IllegalArgumentException(
                            "baseMissing=true forbids appliedContentVersion/appliedSeq");
                }
                if (hintContentVersion != null && hintContentVersion < 0) {
                    throw new IllegalArgumentException("hintContentVersion must be >= 0");
                }
            } else {
                if (appliedContentVersion == null || appliedContentVersion < 0) {
                    throw new IllegalArgumentException("baseMissing=false requires appliedContentVersion >= 0");
                }
                if (appliedSeq == null || appliedSeq < 0) {
                    throw new IllegalArgumentException("baseMissing=false requires appliedSeq >= 0");
                }
                if (hintContentVersion != null) {
                    throw new IllegalArgumentException("baseMissing=false forbids hintContentVersion");
                }
            }
        }

        @Override public String action() { return ACTION_REQUEST_CHUNK_RESYNC; }
    }

    /** Recovery-apply confirmation at confirmation point 1 (chunk_split only, R3/N01). */
    public record ChunkSyncAckAction(
            String requestId, String worldKey, int chunkX, int chunkZ,
            long subscriptionEpoch, long chunkGen, long appliedSeq, long appliedContentVersion)
            implements Action {
        public ChunkSyncAckAction {
            requireRequestId(requestId);
            BlockWireJsonSupport.requireWorldKey(worldKey);
            if (subscriptionEpoch < 1) {
                throw new IllegalArgumentException("subscriptionEpoch must be >= 1");
            }
            requireNonNegative(chunkGen, "chunkGen");
            requireNonNegative(appliedSeq, "appliedSeq");
            requireNonNegative(appliedContentVersion, "appliedContentVersion");
        }

        @Override public String action() { return ACTION_CHUNK_SYNC_ACK; }

        public ChunkSyncAckExpectation.ChunkSyncAckValues toValues() {
            return new ChunkSyncAckExpectation.ChunkSyncAckValues(
                    subscriptionEpoch, chunkGen, appliedSeq, appliedContentVersion);
        }
    }

    public record RequestTokenRefreshAction(
            String requestId, String scope, String sha256, String tokenRef, String draftId)
            implements Action {
        public RequestTokenRefreshAction {
            requireRequestId(requestId);
            if (!BlockTextureTokenFormat.isValidScope(scope)) {
                throw new IllegalArgumentException("scope must be world or draft: " + scope);
            }
            BlockWireJsonSupport.requireSha(sha256);
            BlockWireJsonSupport.requireToken(tokenRef, BlockWireProtocol.MAX_TOKEN_REF_BYTES, "tokenRef");
            if (BlockTextureTokenFormat.SCOPE_DRAFT.equals(scope)) {
                if (!BlockTextureTokenFormat.isValidDraftId(draftId)) {
                    throw new IllegalArgumentException("draft scope requires a valid draftId");
                }
            } else if (draftId != null) {
                throw new IllegalArgumentException("world scope must not carry draftId");
            }
        }

        @Override public String action() { return ACTION_REQUEST_TOKEN_REFRESH; }
    }

    // ----- Generation-extended existing trio (v1_studio_v2 connections only) -----

    /** V2 {@code generate}: carries {@code processingGen}; {@code activeRequestId} is forbidden. */
    public record GenerateV2Action(
            String requestId, String draftId, long baseRev, long processingGen, String prompt)
            implements Action {
        public GenerateV2Action {
            requireRequestId(requestId);
            requireDraftId(draftId);
            requireNonNegative(baseRev, "baseRev");
            requireNonNegative(processingGen, "processingGen");
            if (prompt == null || prompt.isBlank()) {
                throw new IllegalArgumentException("generate requires a non-blank prompt");
            }
            if (prompt.codePointCount(0, prompt.length()) > CustomBlockContract.MAX_PROMPT_CHARS) {
                throw new IllegalArgumentException("prompt exceeds 240 chars");
            }
            BlockWireProtocol.validateUtf8ByteLength(prompt, BlockWireProtocol.MAX_PROMPT_BYTES, "prompt");
        }

        @Override public String action() { return "generate"; }
    }

    /** V2 {@code edit_region}: carries {@code processingGen}; {@code activeRequestId} is forbidden. */
    public record EditRegionV2Action(
            String requestId, String draftId, long baseRev, long processingGen,
            BlockFace6 face, int x0, int y0, int x1, int y1) implements Action {
        public EditRegionV2Action {
            requireRequestId(requestId);
            requireDraftId(draftId);
            requireNonNegative(baseRev, "baseRev");
            requireNonNegative(processingGen, "processingGen");
            Objects.requireNonNull(face, "face");
            FaceRect rect = new FaceRect(face, x0, y0, x1, y1);
            if (rect.x1() > 63 || rect.y1() > 63) {
                throw new IllegalArgumentException("rect exceeds the maximum face edge 64");
            }
        }

        @Override public String action() { return "edit_region"; }
    }

    /** V2 {@code cancel}: the only generation-extended action carrying {@code activeRequestId}. */
    public record CancelV2Action(
            String requestId, String draftId, long baseRev, long processingGen, String activeRequestId)
            implements Action {
        public CancelV2Action {
            requireRequestId(requestId);
            requireDraftId(draftId);
            requireNonNegative(baseRev, "baseRev");
            requireNonNegative(processingGen, "processingGen");
            BlockWireJsonSupport.requireToken(
                    activeRequestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "activeRequestId");
        }

        @Override public String action() { return "cancel"; }
    }

    // ----- Capability matrix -----

    /**
     * Whether {@code action} may be received on a connection with the given negotiated
     * capabilities. {@code request_chunk_resync} is allowed in its legacy schema only
     * with {@code v1_studio_v2} and without {@code v1_chunk_split}, and in its extended
     * schema only with {@code v1_chunk_split}; the decoder enforces the schema match.
     */
    public static boolean isAllowedOnConnection(String action, Set<BlockCapability> negotiated) {
        Objects.requireNonNull(negotiated, "negotiated");
        if (action == null) {
            return false;
        }
        boolean studio = BlockCapabilityNegotiation.isStudioV2Negotiated(negotiated);
        boolean split = BlockCapabilityNegotiation.isChunkSplitNegotiated(negotiated);
        boolean tokenGrant = BlockCapabilityNegotiation.isTokenGrantNegotiated(negotiated);
        return switch (action) {
            case ACTION_CLIENT_HELLO -> true;
            case ACTION_CREATE_DRAFT, ACTION_UPDATE_DRAFT_SCRIPT, ACTION_UNDO_DRAFT,
                    ACTION_REDO_DRAFT, ACTION_DISCARD_DRAFT, ACTION_REQUEST_QUOTE,
                    ACTION_CONFIRM_ORDER, ACTION_CLAIM_ORDER, ACTION_PUBLISH_BLOCK,
                    ACTION_UNPUBLISH_BLOCK, ACTION_SET_PUBLIC_PRICE, ACTION_DELETE_BLOCK,
                    "generate", "edit_region", "cancel" -> studio;
            case ACTION_REQUEST_CHUNK_RESYNC -> split || studio;
            case ACTION_CHUNK_SYNC_ACK -> split;
            case ACTION_REQUEST_TOKEN_REFRESH -> tokenGrant;
            default -> false;
        };
    }

    // ----- Encoding -----

    public static byte[] encode(Action action) {
        Objects.requireNonNull(action, "action");
        Map<String, Object> map = newMap();
        map.put("action", action.action());
        map.put("requestId", action.requestId());
        if (action instanceof ClientHelloAction a) {
            map.put("caps", new ArrayList<>(BlockCapabilityNegotiation.toWireNames(a.caps())));
        } else if (action instanceof CreateDraftAction a) {
            map.put("resolution", (long) a.resolutionEdge());
            map.put("physics", physicsMap(a.physics()));
            map.put("displayName", a.displayName());
        } else if (action instanceof UpdateDraftScriptAction a) {
            map.put("draftId", a.draftId());
            map.put("baseRev", a.baseRev());
            map.put("processingGen", a.processingGen());
            map.put("scriptVersion", (long) a.scriptVersion());
            map.put("nodes", nodesToObjects(a.script().nodes()));
        } else if (action instanceof UndoDraftAction a) {
            putDraftGen(map, a.draftId(), a.baseRev(), a.processingGen());
        } else if (action instanceof RedoDraftAction a) {
            putDraftGen(map, a.draftId(), a.baseRev(), a.processingGen());
        } else if (action instanceof DiscardDraftAction a) {
            putDraftGen(map, a.draftId(), a.baseRev(), a.processingGen());
        } else if (action instanceof RequestQuoteAction a) {
            map.put("orderKind", a.orderKind().name());
            map.put("baseRev", a.baseRev());
            putIfNonNull(map, "draftId", a.draftId());
            if (a.processingGen() != null) {
                map.put("processingGen", a.processingGen());
            }
            putIfNonNull(map, "blockDefId", a.blockDefId());
        } else if (action instanceof ConfirmOrderAction a) {
            map.put("quoteId", a.quoteId());
            map.put("termsFingerprint", a.termsFingerprint());
        } else if (action instanceof ClaimOrderAction a) {
            map.put("orderId", a.orderId());
        } else if (action instanceof PublishBlockAction a) {
            map.put("blockDefId", a.blockDefId());
            map.put("baseRev", a.baseRev());
            map.put("priceMinor", a.priceMinor());
        } else if (action instanceof UnpublishBlockAction a) {
            map.put("blockDefId", a.blockDefId());
            map.put("baseRev", a.baseRev());
        } else if (action instanceof SetPublicPriceAction a) {
            map.put("blockDefId", a.blockDefId());
            map.put("baseRev", a.baseRev());
            map.put("priceMinor", a.priceMinor());
            map.put("expectedVisibility", a.expectedVisibility().name());
        } else if (action instanceof DeleteBlockAction a) {
            map.put("blockDefId", a.blockDefId());
            map.put("baseRev", a.baseRev());
        } else if (action instanceof LegacyRequestChunkResyncAction a) {
            putChunkRef(map, a.worldKey(), a.chunkX(), a.chunkZ(), a.chunkGen());
            map.put("seq", a.seq());
        } else if (action instanceof ExtendedRequestChunkResyncAction a) {
            putChunkRef(map, a.worldKey(), a.chunkX(), a.chunkZ(), a.chunkGen());
            map.put("subscriptionEpoch", a.subscriptionEpoch());
            map.put("baseMissing", a.baseMissing());
            putIfNonNull(map, "hintContentVersion", a.hintContentVersion());
            putIfNonNull(map, "appliedContentVersion", a.appliedContentVersion());
            putIfNonNull(map, "appliedSeq", a.appliedSeq());
        } else if (action instanceof ChunkSyncAckAction a) {
            putChunkRef(map, a.worldKey(), a.chunkX(), a.chunkZ(), a.chunkGen());
            map.put("subscriptionEpoch", a.subscriptionEpoch());
            map.put("appliedSeq", a.appliedSeq());
            map.put("appliedContentVersion", a.appliedContentVersion());
        } else if (action instanceof RequestTokenRefreshAction a) {
            map.put("scope", a.scope());
            map.put("sha256", a.sha256());
            map.put("tokenRef", a.tokenRef());
            putIfNonNull(map, "draftId", a.draftId());
        } else if (action instanceof GenerateV2Action a) {
            putDraftGen(map, a.draftId(), a.baseRev(), a.processingGen());
            map.put("prompt", a.prompt());
        } else if (action instanceof EditRegionV2Action a) {
            putDraftGen(map, a.draftId(), a.baseRev(), a.processingGen());
            map.put("face", a.face().name());
            map.put("x0", (long) a.x0());
            map.put("y0", (long) a.y0());
            map.put("x1", (long) a.x1());
            map.put("y1", (long) a.y1());
        } else if (action instanceof CancelV2Action a) {
            putDraftGen(map, a.draftId(), a.baseRev(), a.processingGen());
            map.put("activeRequestId", a.activeRequestId());
        }
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_C2S, map);
    }

    // ----- Decoding -----

    private static final Set<String> ALL_KEYS = Set.of(
            "action", "requestId", "caps", "resolution", "physics", "displayName",
            "draftId", "baseRev", "processingGen", "scriptVersion", "nodes",
            "orderKind", "blockDefId", "quoteId", "termsFingerprint", "orderId",
            "priceMinor", "expectedVisibility", "worldKey", "chunkX", "chunkZ", "chunkGen",
            "seq", "subscriptionEpoch", "baseMissing", "hintContentVersion",
            "appliedContentVersion", "appliedSeq", "scope", "sha256", "tokenRef",
            "prompt", "face", "x0", "y0", "x1", "y1", "activeRequestId");

    private static final Set<String> NODE_KEYS = Set.of(
            "trigger", "condition", "action", "periodicIntervalTicks", "chancePercent",
            "playerRadius", "message", "soundId", "particleId", "effectId",
            "effectAmplifier", "effectDurationSeconds", "launchSpeed", "teleportDistance",
            "durationTicks", "chainDepth");

    /**
     * Decodes a V2 {@code FBA1} frame under the negotiated-capability permission matrix.
     * Capability is checked before schema parsing so an unnegotiated action is rejected
     * outright; each action then enforces its exact key set.
     */
    public static Action decodeActionV2(byte[] frame, Set<BlockCapability> negotiated) {
        Objects.requireNonNull(negotiated, "negotiated");
        Map<String, Object> map = BlockWireProtocol.decodeFrame(
                BlockWireChannel.STUDIO_C2S, frame, ALL_KEYS);
        String action = reqString(map, "action", 64);
        String requestId = reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES);
        if (!isAllowedOnConnection(action, negotiated)) {
            throw new IllegalArgumentException(
                    "action " + action + " is not permitted for the negotiated capabilities");
        }
        return switch (action) {
            case ACTION_CLIENT_HELLO -> clientHelloFrom(map, requestId);
            case ACTION_CREATE_DRAFT -> createDraftFrom(map, requestId);
            case ACTION_UPDATE_DRAFT_SCRIPT -> updateScriptFrom(map, requestId);
            case ACTION_UNDO_DRAFT -> {
                requireExact(map, Set.of("action", "requestId", "draftId", "baseRev", "processingGen"));
                yield new UndoDraftAction(requestId,
                        reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "processingGen"));
            }
            case ACTION_REDO_DRAFT -> {
                requireExact(map, Set.of("action", "requestId", "draftId", "baseRev", "processingGen"));
                yield new RedoDraftAction(requestId,
                        reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "processingGen"));
            }
            case ACTION_DISCARD_DRAFT -> {
                requireExact(map, Set.of("action", "requestId", "draftId", "baseRev", "processingGen"));
                yield new DiscardDraftAction(requestId,
                        reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "processingGen"));
            }
            case ACTION_REQUEST_QUOTE -> requestQuoteFrom(map, requestId);
            case ACTION_CONFIRM_ORDER -> {
                requireExact(map, Set.of("action", "requestId", "quoteId", "termsFingerprint"));
                yield new ConfirmOrderAction(requestId,
                        reqString(map, "quoteId", BlockWireProtocol.MAX_ORDER_ID_BYTES),
                        reqString(map, "termsFingerprint", 64));
            }
            case ACTION_CLAIM_ORDER -> {
                requireExact(map, Set.of("action", "requestId", "orderId"));
                yield new ClaimOrderAction(requestId,
                        reqString(map, "orderId", BlockWireProtocol.MAX_ORDER_ID_BYTES));
            }
            case ACTION_PUBLISH_BLOCK -> {
                requireExact(map, Set.of("action", "requestId", "blockDefId", "baseRev", "priceMinor"));
                yield new PublishBlockAction(requestId,
                        reqString(map, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "priceMinor"));
            }
            case ACTION_UNPUBLISH_BLOCK -> {
                requireExact(map, Set.of("action", "requestId", "blockDefId", "baseRev"));
                yield new UnpublishBlockAction(requestId,
                        reqString(map, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                        reqLong(map, "baseRev"));
            }
            case ACTION_SET_PUBLIC_PRICE -> {
                requireExact(map, Set.of("action", "requestId", "blockDefId", "baseRev",
                        "priceMinor", "expectedVisibility"));
                yield new SetPublicPriceAction(requestId,
                        reqString(map, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "priceMinor"),
                        parseVisibility(reqString(map, "expectedVisibility", 16)));
            }
            case ACTION_DELETE_BLOCK -> {
                requireExact(map, Set.of("action", "requestId", "blockDefId", "baseRev"));
                yield new DeleteBlockAction(requestId,
                        reqString(map, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                        reqLong(map, "baseRev"));
            }
            case ACTION_REQUEST_CHUNK_RESYNC -> resyncFrom(map, requestId, negotiated);
            case ACTION_CHUNK_SYNC_ACK -> {
                requireExact(map, Set.of("action", "requestId", "worldKey", "chunkX", "chunkZ",
                        "chunkGen", "subscriptionEpoch", "appliedSeq", "appliedContentVersion"));
                yield new ChunkSyncAckAction(requestId,
                        reqString(map, "worldKey", BlockWireProtocol.MAX_WORLD_KEY_BYTES),
                        reqInt(map, "chunkX"), reqInt(map, "chunkZ"),
                        reqLong(map, "subscriptionEpoch"), reqLong(map, "chunkGen"),
                        reqLong(map, "appliedSeq"), reqLong(map, "appliedContentVersion"));
            }
            case ACTION_REQUEST_TOKEN_REFRESH -> {
                // draftId is allowed only for draft scope; the record enforces the pairing,
                // and the exact set still forbids every other action's keys.
                requireExact(map, Set.of("action", "requestId", "scope", "sha256", "tokenRef"),
                        Set.of("action", "requestId", "scope", "sha256", "tokenRef", "draftId"));
                yield new RequestTokenRefreshAction(requestId,
                        reqString(map, "scope", 16),
                        reqString(map, "sha256", 64),
                        reqString(map, "tokenRef", BlockWireProtocol.MAX_TOKEN_REF_BYTES),
                        optString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES));
            }
            case "generate" -> {
                requireExact(map, Set.of("action", "requestId", "draftId", "baseRev", "processingGen", "prompt"));
                yield new GenerateV2Action(requestId,
                        reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "processingGen"),
                        optString(map, "prompt", BlockWireProtocol.MAX_PROMPT_BYTES));
            }
            case "edit_region" -> {
                requireExact(map, Set.of("action", "requestId", "draftId", "baseRev", "processingGen",
                        "face", "x0", "y0", "x1", "y1"));
                yield new EditRegionV2Action(requestId,
                        reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "processingGen"),
                        BlockFace6.fromWireName(reqString(map, "face", 16)),
                        reqInt(map, "x0"), reqInt(map, "y0"), reqInt(map, "x1"), reqInt(map, "y1"));
            }
            case "cancel" -> {
                requireExact(map, Set.of("action", "requestId", "draftId", "baseRev",
                        "processingGen", "activeRequestId"));
                yield new CancelV2Action(requestId,
                        reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                        reqLong(map, "baseRev"), reqLong(map, "processingGen"),
                        reqString(map, "activeRequestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES));
            }
            default -> throw new IllegalArgumentException(
                    "action " + action + " has no V2 schema (use the legacy decoder)");
        };
    }

    private static ClientHelloAction clientHelloFrom(Map<String, Object> map, String requestId) {
        requireExact(map, Set.of("action", "requestId", "caps"));
        List<String> caps = new ArrayList<>();
        for (Object raw : reqList(map, "caps", BlockCapability.MAX_NEGOTIATED_CAPS)) {
            if (!(raw instanceof String s)) {
                throw new IllegalArgumentException("caps entries must be strings");
            }
            caps.add(s);
        }
        return new ClientHelloAction(requestId, BlockCapabilityNegotiation.parseWireNames(caps, "caps"));
    }

    private static CreateDraftAction createDraftFrom(Map<String, Object> map, String requestId) {
        requireExact(map, Set.of("action", "requestId", "resolution", "physics", "displayName"));
        Map<String, Object> physics = reqObject(map.get("physics"),
                Set.of("renderLayer", "lightLevel", "redstoneConductive", "toolKind",
                        "hardnessTier", "blastTier", "pistonPolicy"));
        BlockWireJsonSupport.requireExactKeys(physics,
                Set.of("renderLayer", "lightLevel", "redstoneConductive", "toolKind",
                        "hardnessTier", "blastTier", "pistonPolicy"),
                Set.of("renderLayer", "lightLevel", "redstoneConductive", "toolKind",
                        "hardnessTier", "blastTier", "pistonPolicy"));
        BlockPhysicsSpec spec = new BlockPhysicsSpec(
                parseEnum(BlockRenderLayer.class, reqString(physics, "renderLayer", 32)),
                reqInt(physics, "lightLevel"),
                reqBool(physics, "redstoneConductive"),
                parseEnum(BlockToolKind.class, reqString(physics, "toolKind", 32)),
                parseEnum(BlockHardnessTier.class, reqString(physics, "hardnessTier", 32)),
                parseEnum(BlockBlastTier.class, reqString(physics, "blastTier", 32)),
                parseEnum(BlockPistonPolicy.class, reqString(physics, "pistonPolicy", 32)));
        return new CreateDraftAction(requestId,
                reqInt(map, "resolution"), spec,
                reqString(map, "displayName", BlockWireProtocol.MAX_DISPLAY_NAME_BYTES));
    }

    private static UpdateDraftScriptAction updateScriptFrom(Map<String, Object> map, String requestId) {
        requireExact(map, Set.of("action", "requestId", "draftId", "baseRev",
                "processingGen", "scriptVersion", "nodes"));
        int scriptVersion = reqInt(map, "scriptVersion");
        List<BlockScriptAst.ScriptNode> nodes = new ArrayList<>();
        for (Object raw : reqList(map, "nodes", CustomBlockContract.MAX_SCRIPT_NODES)) {
            nodes.add(nodeFrom(reqObject(raw, NODE_KEYS)));
        }
        BlockScriptAst script = new BlockScriptAst(scriptVersion, nodes);
        return new UpdateDraftScriptAction(requestId,
                reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                reqLong(map, "baseRev"), reqLong(map, "processingGen"),
                scriptVersion, script);
    }

    private static RequestQuoteAction requestQuoteFrom(Map<String, Object> map, String requestId) {
        BlockOrderKind kind = BlockOrderKind.fromWireName(reqString(map, "orderKind", 32));
        if (kind == BlockOrderKind.REGISTER_PAID) {
            requireExact(map, Set.of("action", "requestId", "orderKind", "baseRev", "draftId", "processingGen"));
        } else {
            requireExact(map, Set.of("action", "requestId", "orderKind", "baseRev", "blockDefId"));
        }
        return new RequestQuoteAction(requestId, kind, reqLong(map, "baseRev"),
                optString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                BlockWireJsonSupport.optLongBoxed(map, "processingGen"),
                optString(map, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES));
    }

    private static Action resyncFrom(Map<String, Object> map, String requestId, Set<BlockCapability> negotiated) {
        boolean split = BlockCapabilityNegotiation.isChunkSplitNegotiated(negotiated);
        if (split) {
            // Extended schema only; legacy "seq" and every other key are unknown here.
            requireExact(map, Set.of("action", "requestId", "worldKey", "chunkX", "chunkZ",
                    "chunkGen", "subscriptionEpoch", "baseMissing"),
                    Set.of("action", "requestId", "worldKey", "chunkX", "chunkZ",
                            "chunkGen", "subscriptionEpoch", "baseMissing",
                            "hintContentVersion", "appliedContentVersion", "appliedSeq"));
            boolean baseMissing = reqBool(map, "baseMissing");
            return new ExtendedRequestChunkResyncAction(requestId,
                    reqString(map, "worldKey", BlockWireProtocol.MAX_WORLD_KEY_BYTES),
                    reqInt(map, "chunkX"), reqInt(map, "chunkZ"),
                    reqLong(map, "chunkGen"), reqLong(map, "subscriptionEpoch"),
                    baseMissing,
                    BlockWireJsonSupport.optLongBoxed(map, "hintContentVersion"),
                    BlockWireJsonSupport.optLongBoxed(map, "appliedContentVersion"),
                    BlockWireJsonSupport.optLongBoxed(map, "appliedSeq"));
        }
        // Legacy schema only (studio_v2 already checked). Extended keys are unknown here.
        requireExact(map, Set.of("action", "requestId", "worldKey", "chunkX", "chunkZ", "chunkGen", "seq"));
        return new LegacyRequestChunkResyncAction(requestId,
                reqString(map, "worldKey", BlockWireProtocol.MAX_WORLD_KEY_BYTES),
                reqInt(map, "chunkX"), reqInt(map, "chunkZ"),
                reqLong(map, "chunkGen"), reqLong(map, "seq"));
    }

    // ----- Script node wire conversion (canonical decimal strings only) -----

    private static List<Object> nodesToObjects(List<BlockScriptAst.ScriptNode> nodes) {
        List<Object> out = new ArrayList<>();
        for (BlockScriptAst.ScriptNode n : nodes) {
            Map<String, Object> item = newMap();
            item.put("trigger", n.trigger().name());
            item.put("condition", n.condition().name());
            item.put("action", n.action().name());
            if (n.periodicIntervalTicks() != null) {
                item.put("periodicIntervalTicks", (long) n.periodicIntervalTicks());
            }
            if (n.chancePercent() != null) {
                item.put("chancePercent", (long) n.chancePercent());
            }
            if (n.playerRadius() != null) {
                item.put("playerRadius", (long) n.playerRadius());
            }
            putIfNonNull(item, "message", n.message());
            putIfNonNull(item, "soundId", n.soundId());
            putIfNonNull(item, "particleId", n.particleId());
            putIfNonNull(item, "effectId", n.effectId());
            if (n.effectAmplifier() != null) {
                item.put("effectAmplifier", (long) n.effectAmplifier());
            }
            if (n.effectDurationSeconds() != null) {
                item.put("effectDurationSeconds", (long) n.effectDurationSeconds());
            }
            if (n.launchSpeed() != null) {
                item.put("launchSpeed", CanonicalDecimal.format(n.launchSpeed()));
            }
            if (n.teleportDistance() != null) {
                item.put("teleportDistance", CanonicalDecimal.format(n.teleportDistance()));
            }
            if (n.durationTicks() != null) {
                item.put("durationTicks", (long) n.durationTicks());
            }
            item.put("chainDepth", (long) n.chainDepth());
            out.add(item);
        }
        return out;
    }

    private static BlockScriptAst.ScriptNode nodeFrom(Map<String, Object> item) {
        BlockWireJsonSupport.requireExactKeys(item,
                Set.of("trigger", "condition", "action", "chainDepth"), NODE_KEYS);
        // launchSpeed/teleportDistance MUST be canonical decimal strings: a JSON number
        // (Long from the integer-only grammar, or a rejected float) fails reqString.
        // Bounds are enforced at the string stage with exact BigDecimal comparison
        // (requireLaunchSpeed <= 1.6 / requireTeleportDistance <= 8): values such as
        // "1.6000000000000001" round to exactly 1.6 as a double and would otherwise
        // slip past the later double-based AST bound check.
        Double launch = null;
        if (item.containsKey("launchSpeed")) {
            String text = CanonicalDecimal.requireLaunchSpeed(
                    reqString(item, "launchSpeed", 64));
            launch = CanonicalDecimal.toDoubleBounded(text);
        }
        Double teleport = null;
        if (item.containsKey("teleportDistance")) {
            String text = CanonicalDecimal.requireTeleportDistance(
                    reqString(item, "teleportDistance", 64));
            teleport = CanonicalDecimal.toDoubleBounded(text);
        }
        return new BlockScriptAst.ScriptNode(
                BlockScriptAst.Trigger.fromWireName(reqString(item, "trigger", 32)),
                BlockScriptAst.Condition.fromWireName(reqString(item, "condition", 32)),
                BlockScriptAst.ActionKind.fromWireName(reqString(item, "action", 32)),
                optInt(item, "periodicIntervalTicks"),
                optInt(item, "chancePercent"),
                optInt(item, "playerRadius"),
                optString(item, "message", 512),
                optString(item, "soundId", 128),
                optString(item, "particleId", 128),
                optString(item, "effectId", 128),
                optInt(item, "effectAmplifier"),
                optInt(item, "effectDurationSeconds"),
                launch, teleport,
                optInt(item, "durationTicks"),
                reqInt(item, "chainDepth"));
    }

    // ----- Helpers -----

    private static void requireExact(Map<String, Object> map, Set<String> allowedAndRequired) {
        requireExact(map, allowedAndRequired, allowedAndRequired);
    }

    private static void requireExact(Map<String, Object> map, Set<String> required, Set<String> allowed) {
        BlockWireJsonSupport.requireExactKeys(map, required, allowed);
    }

    private static Map<String, Object> physicsMap(BlockPhysicsSpec p) {
        Map<String, Object> map = newMap();
        map.put("renderLayer", p.renderLayer().name());
        map.put("lightLevel", (long) p.lightLevel());
        map.put("redstoneConductive", p.redstoneConductive());
        map.put("toolKind", p.toolKind().name());
        map.put("hardnessTier", p.hardnessTier().name());
        map.put("blastTier", p.blastTier().name());
        map.put("pistonPolicy", p.pistonPolicy().name());
        return map;
    }

    private static void putDraftGen(Map<String, Object> map, String draftId, long baseRev, long processingGen) {
        map.put("draftId", draftId);
        map.put("baseRev", baseRev);
        map.put("processingGen", processingGen);
    }

    private static void putChunkRef(Map<String, Object> map, String worldKey, int chunkX, int chunkZ, long chunkGen) {
        map.put("worldKey", worldKey);
        map.put("chunkX", (long) chunkX);
        map.put("chunkZ", (long) chunkZ);
        map.put("chunkGen", chunkGen);
    }

    private static BlockVisibility parseVisibility(String name) {
        try {
            return BlockVisibility.valueOf(name);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("unknown expectedVisibility: " + name);
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String name) {
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("unknown " + type.getSimpleName() + ": " + name);
        }
    }

    private static void requireRequestId(String requestId) {
        BlockWireJsonSupport.requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
    }

    private static void requireDraftId(String draftId) {
        BlockWireJsonSupport.requireToken(draftId, BlockWireProtocol.MAX_DRAFT_ID_BYTES, "draftId");
    }

    private static void requireNonNegative(long value, String field) {
        if (value < 0) {
            throw new IllegalArgumentException(field + " must be >= 0");
        }
    }
}
