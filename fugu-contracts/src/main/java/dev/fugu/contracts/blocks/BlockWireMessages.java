package dev.fugu.contracts.blocks;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Typed Block Studio wire messages (FBS1/FBA1/FBM1/FBC1/FBD1). Every record validates its
 * fields (ids, hashes, count caps, string byte caps, chunk-coordinate consistency) in its
 * compact constructor, so an instance that exists can always be framed within the byte cap;
 * decoding additionally rejects unknown keys and unknown kind/action values fail-closed.
 */
public final class BlockWireMessages {
    private BlockWireMessages() {}

    public static final String KIND_CATALOG_PAGE = "catalog_page";
    public static final String KIND_DRAFT_META = "draft_meta";
    public static final String KIND_META_BATCH = "meta_batch";
    public static final String KIND_CHUNK_SNAPSHOT = "chunk_snapshot";
    public static final String KIND_CHUNK_DELTA = "chunk_delta";

    public static final Set<String> ALLOWED_STUDIO_ACTIONS = Set.of(
            "open_studio", "list_catalog", "select_block", "generate", "edit_region",
            "cancel", "buy_block", "list_public", "delist", "next_page", "prev_page");
    public static final Set<String> ALLOWED_DRAFT_STATUSES = Set.of(
            "created", "queued", "running", "ready", "failed", "cancelled", "expired");

    // ----- FBS1 catalog / draft meta -----

    public record CatalogEntry(
            String blockDefId,
            String displayName,
            String textureSha256,
            String hostMaterialKey,
            int resolutionEdge,
            long priceMinor,
            long revision) {
        public CatalogEntry {
            requireBlockDefId(blockDefId);
            requireDisplayName(displayName);
            requireSha(textureSha256);
            requireHostKey(hostMaterialKey);
            BlockResolution.fromEdge(resolutionEdge);
            CustomBlockContract.validatePublicStackPriceMinor(priceMinor);
            if (revision < 0) {
                throw new IllegalArgumentException("revision must be >= 0");
            }
        }
    }

    public record CatalogPageMessage(
            int page,
            int totalPages,
            List<CatalogEntry> items,
            long tokenExpiresEpochSec,
            String tokenRef) {
        public CatalogPageMessage {
            if (page < 0 || totalPages < 0 || totalPages < page) {
                throw new IllegalArgumentException("invalid page/totalPages");
            }
            items = requireCount(items, BlockWireProtocol.MAX_CATALOG_PAGE_ITEMS, "items");
            if (tokenExpiresEpochSec < 0) {
                throw new IllegalArgumentException("tokenExpiresEpochSec must be >= 0");
            }
            requireRef(tokenRef, "tokenRef");
        }
    }

    public record DraftMetaMessage(
            String draftId,
            long draftRev,
            String blockDefId,
            String textureSha256,
            int resolutionEdge,
            String status,
            long tokenExpiresEpochSec,
            String tokenRef,
            Long balanceMinor) {
        public DraftMetaMessage {
            requireToken(draftId, BlockWireProtocol.MAX_DRAFT_ID_BYTES, "draftId");
            if (draftRev < 0) {
                throw new IllegalArgumentException("draftRev must be >= 0");
            }
            if (blockDefId != null) {
                requireBlockDefId(blockDefId);
            }
            if (textureSha256 != null) {
                requireSha(textureSha256);
            }
            BlockResolution.fromEdge(resolutionEdge);
            if (status == null || !ALLOWED_DRAFT_STATUSES.contains(status)) {
                throw new IllegalArgumentException("unknown draft status: " + status);
            }
            if (tokenExpiresEpochSec < 0) {
                throw new IllegalArgumentException("tokenExpiresEpochSec must be >= 0");
            }
            requireRef(tokenRef, "tokenRef");
            if (balanceMinor != null && balanceMinor < 0) {
                throw new IllegalArgumentException("balanceMinor must be >= 0");
            }
        }
    }

    // ----- FBM1 meta batch -----

    public record MetaEntry(
            String blockDefId,
            String displayName,
            String textureSha256,
            String hostMaterialKey,
            int resolutionEdge,
            long revision,
            String visibility,
            String lifecycleState,
            long updatedEpochSec) {
        public MetaEntry {
            requireBlockDefId(blockDefId);
            requireDisplayName(displayName);
            requireSha(textureSha256);
            requireHostKey(hostMaterialKey);
            BlockResolution.fromEdge(resolutionEdge);
            if (revision < 0 || updatedEpochSec < 0) {
                throw new IllegalArgumentException("revision/updatedEpochSec must be >= 0");
            }
            if (!"PRIVATE".equals(visibility) && !"PUBLIC".equals(visibility)) {
                throw new IllegalArgumentException("unknown visibility: " + visibility);
            }
            if (!"ACTIVE".equals(lifecycleState) && !"DELETED_TOMBSTONE".equals(lifecycleState)) {
                throw new IllegalArgumentException("unknown lifecycleState: " + lifecycleState);
            }
        }
    }

    public record MetaBatchMessage(
            List<MetaEntry> items, long tokenExpiresEpochSec, String tokenRef) {
        public MetaBatchMessage {
            items = requireCount(items, BlockWireProtocol.MAX_META_ITEMS, "items");
            if (tokenExpiresEpochSec < 0) {
                throw new IllegalArgumentException("tokenExpiresEpochSec must be >= 0");
            }
            requireRef(tokenRef, "tokenRef");
        }
    }

    // ----- FBC1 chunk snapshot / FBD1 delta -----

    public record ChunkBlockEntry(int x, int y, int z, int paletteIndex, long revision, int stateIndex) {
        public ChunkBlockEntry {
            if (revision < 0) {
                throw new IllegalArgumentException("revision must be >= 0");
            }
            if (stateIndex < 0 || stateIndex > 255) {
                throw new IllegalArgumentException("stateIndex must be in 0..255");
            }
            if (paletteIndex < 0) {
                throw new IllegalArgumentException("paletteIndex must be >= 0");
            }
        }
    }

    public record ChunkSnapshotMessage(
            String worldKey,
            int chunkX,
            int chunkZ,
            long chunkGen,
            long seq,
            boolean fullReset,
            List<String> palette,
            List<ChunkBlockEntry> blocks) {
        public ChunkSnapshotMessage {
            requireWorldKey(worldKey);
            if (chunkGen < 0 || seq < 0) {
                throw new IllegalArgumentException("chunkGen/seq must be >= 0");
            }
            if (palette == null || palette.size() > BlockWireProtocol.MAX_CHUNK_PALETTE) {
                throw new IllegalArgumentException("palette size out of bounds");
            }
            palette = List.copyOf(palette);
            for (String defId : palette) {
                requireBlockDefId(defId);
            }
            if (new HashSet<>(palette).size() != palette.size()) {
                throw new IllegalArgumentException("palette entries must be distinct");
            }
            blocks = requireCount(blocks, BlockWireProtocol.MAX_CHUNK_BLOCKS, "blocks");
            for (ChunkBlockEntry block : blocks) {
                if (block.paletteIndex() >= palette.size()) {
                    throw new IllegalArgumentException("paletteIndex out of palette bounds");
                }
                requireInChunk(block.x(), block.z(), chunkX, chunkZ);
            }
        }
    }

    /** One delta change. blockDefId null means the custom block was removed from this cell. */
    public record DeltaEntry(
            int x, int y, int z, String blockDefId, long revision, int stateIndex) {
        public DeltaEntry {
            if (blockDefId != null) {
                requireBlockDefId(blockDefId);
            }
            if (revision < 0) {
                throw new IllegalArgumentException("revision must be >= 0");
            }
            if (stateIndex < 0 || stateIndex > 255) {
                throw new IllegalArgumentException("stateIndex must be in 0..255");
            }
        }

        public boolean isRemoval() {
            return blockDefId == null;
        }
    }

    public record ChunkDeltaMessage(
            String worldKey,
            int chunkX,
            int chunkZ,
            long chunkGen,
            long seq,
            boolean fullReset,
            List<DeltaEntry> changes) {
        public ChunkDeltaMessage {
            // Deltas never carry a palette reset (see BlockWireSyncRules.evaluateDelta).
            if (fullReset) {
                throw new IllegalArgumentException("chunk delta must not set fullReset");
            }
            requireWorldKey(worldKey);
            if (chunkGen < 0 || seq < 0) {
                throw new IllegalArgumentException("chunkGen/seq must be >= 0");
            }
            changes = requireCount(changes, BlockWireProtocol.MAX_DELTA_CHANGES, "changes");
            for (DeltaEntry change : changes) {
                requireInChunk(change.x(), change.z(), chunkX, chunkZ);
            }
        }
    }

    // ----- FBA1 studio action (C2S) -----

    public record StudioActionMessage(
            String action,
            String requestId,
            String draftId,
            long baseRev,
            String face,
            Integer x0,
            Integer y0,
            Integer x1,
            Integer y1,
            String prompt,
            String orderId,
            String termsFingerprint,
            int page) {
        public StudioActionMessage {
            if (action == null || !ALLOWED_STUDIO_ACTIONS.contains(action)) {
                throw new IllegalArgumentException("unknown studio action: " + action);
            }
            requireToken(requestId, BlockWireProtocol.MAX_REQUEST_ID_BYTES, "requestId");
            if (draftId != null) {
                requireToken(draftId, BlockWireProtocol.MAX_DRAFT_ID_BYTES, "draftId");
            }
            if (baseRev < 0 || page < 0) {
                throw new IllegalArgumentException("baseRev/page must be >= 0");
            }
            if (face != null) {
                BlockFace6.fromWireName(face);
            }
            boolean hasRect = x0 != null || y0 != null || x1 != null || y1 != null;
            if (hasRect && (x0 == null || y0 == null || x1 == null || y1 == null)) {
                throw new IllegalArgumentException("rect must supply x0,y0,x1,y1 together");
            }
            if (hasRect) {
                if (face == null) {
                    throw new IllegalArgumentException("rect requires face");
                }
                FaceRect rect = new FaceRect(BlockFace6.fromWireName(face), x0, y0, x1, y1);
                // No resolution travels on FBA1, but no face is ever wider than the R64 edge.
                if (rect.x1() > 63 || rect.y1() > 63) {
                    throw new IllegalArgumentException("rect exceeds the maximum face edge 64");
                }
            }
            if (prompt != null) {
                if (prompt.codePointCount(0, prompt.length()) > CustomBlockContract.MAX_PROMPT_CHARS) {
                    throw new IllegalArgumentException("prompt exceeds 240 chars");
                }
                BlockWireProtocol.validateUtf8ByteLength(prompt, BlockWireProtocol.MAX_PROMPT_BYTES, "prompt");
            }
            if (orderId != null) {
                requireToken(orderId, BlockWireProtocol.MAX_ORDER_ID_BYTES, "orderId");
            }
            if (termsFingerprint != null) {
                requireSha(termsFingerprint);
            }
        }

        public FaceRect rect() {
            if (x0 == null) {
                return null;
            }
            return new FaceRect(BlockFace6.fromWireName(face), x0, y0, x1, y1);
        }
    }

    // ----- Encoding -----

    public static byte[] encodeCatalogPage(CatalogPageMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", KIND_CATALOG_PAGE);
        map.put("page", (long) message.page());
        map.put("totalPages", (long) message.totalPages());
        map.put("tokenExpiresEpochSec", message.tokenExpiresEpochSec());
        putIfNonNull(map, "tokenRef", message.tokenRef());
        List<Object> items = new ArrayList<>();
        for (CatalogEntry e : message.items()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("blockDefId", e.blockDefId());
            item.put("displayName", e.displayName());
            item.put("textureSha256", e.textureSha256());
            item.put("hostMaterialKey", e.hostMaterialKey());
            item.put("resolutionEdge", (long) e.resolutionEdge());
            item.put("priceMinor", e.priceMinor());
            item.put("revision", e.revision());
            items.add(item);
        }
        map.put("items", items);
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeDraftMeta(DraftMetaMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", KIND_DRAFT_META);
        map.put("draftId", message.draftId());
        map.put("draftRev", message.draftRev());
        putIfNonNull(map, "blockDefId", message.blockDefId());
        putIfNonNull(map, "textureSha256", message.textureSha256());
        map.put("resolutionEdge", (long) message.resolutionEdge());
        map.put("status", message.status());
        map.put("tokenExpiresEpochSec", message.tokenExpiresEpochSec());
        putIfNonNull(map, "tokenRef", message.tokenRef());
        putIfNonNull(map, "balanceMinor", message.balanceMinor());
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_S2C, map);
    }

    public static byte[] encodeMetaBatch(MetaBatchMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", KIND_META_BATCH);
        map.put("tokenExpiresEpochSec", message.tokenExpiresEpochSec());
        putIfNonNull(map, "tokenRef", message.tokenRef());
        List<Object> items = new ArrayList<>();
        for (MetaEntry e : message.items()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("blockDefId", e.blockDefId());
            item.put("displayName", e.displayName());
            item.put("textureSha256", e.textureSha256());
            item.put("hostMaterialKey", e.hostMaterialKey());
            item.put("resolutionEdge", (long) e.resolutionEdge());
            item.put("revision", e.revision());
            item.put("visibility", e.visibility());
            item.put("lifecycleState", e.lifecycleState());
            item.put("updatedEpochSec", e.updatedEpochSec());
            items.add(item);
        }
        map.put("items", items);
        return BlockWireProtocol.encodeFrame(BlockWireChannel.META_S2C, map);
    }

    public static byte[] encodeChunkSnapshot(ChunkSnapshotMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", KIND_CHUNK_SNAPSHOT);
        map.put("worldKey", message.worldKey());
        map.put("chunkX", (long) message.chunkX());
        map.put("chunkZ", (long) message.chunkZ());
        map.put("chunkGen", message.chunkGen());
        map.put("seq", message.seq());
        map.put("fullReset", message.fullReset());
        map.put("palette", new ArrayList<>(message.palette()));
        List<Object> blocks = new ArrayList<>();
        for (ChunkBlockEntry b : message.blocks()) {
            Map<String, Object> item = new LinkedHashMap<>();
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

    public static byte[] encodeChunkDelta(ChunkDeltaMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", KIND_CHUNK_DELTA);
        map.put("worldKey", message.worldKey());
        map.put("chunkX", (long) message.chunkX());
        map.put("chunkZ", (long) message.chunkZ());
        map.put("chunkGen", message.chunkGen());
        map.put("seq", message.seq());
        map.put("fullReset", message.fullReset());
        List<Object> changes = new ArrayList<>();
        for (DeltaEntry c : message.changes()) {
            Map<String, Object> item = new LinkedHashMap<>();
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

    public static byte[] encodeStudioAction(StudioActionMessage message) {
        Objects.requireNonNull(message, "message");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("action", message.action());
        map.put("requestId", message.requestId());
        putIfNonNull(map, "draftId", message.draftId());
        map.put("baseRev", message.baseRev());
        putIfNonNull(map, "face", message.face());
        if (message.x0() != null) {
            map.put("x0", (long) message.x0());
            map.put("y0", (long) message.y0());
            map.put("x1", (long) message.x1());
            map.put("y1", (long) message.y1());
        }
        putIfNonNull(map, "prompt", message.prompt());
        putIfNonNull(map, "orderId", message.orderId());
        putIfNonNull(map, "termsFingerprint", message.termsFingerprint());
        map.put("page", (long) message.page());
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_C2S, map);
    }

    // ----- Decoding -----

    /** Decodes an FBS1 frame into a CatalogPageMessage or DraftMetaMessage (by kind). */
    public static Object decodeStudioFrame(byte[] frame) {
        Map<String, Object> map = BlockWireProtocol.decodeFrame(
                BlockWireChannel.STUDIO_S2C, frame,
                Set.of("kind", "page", "totalPages", "tokenExpiresEpochSec", "tokenRef", "items",
                        "draftId", "draftRev", "blockDefId", "textureSha256", "resolutionEdge",
                        "status", "balanceMinor"));
        String kind = reqString(map, "kind", 32);
        // Per-kind allow-lists: keys valid for the other FBS1 kind are still unknown here.
        Set<String> kindKeys = switch (kind) {
            case KIND_CATALOG_PAGE -> Set.of(
                    "kind", "page", "totalPages", "tokenExpiresEpochSec", "tokenRef", "items");
            case KIND_DRAFT_META -> Set.of(
                    "kind", "draftId", "draftRev", "blockDefId", "textureSha256", "resolutionEdge",
                    "status", "tokenExpiresEpochSec", "tokenRef", "balanceMinor");
            default -> throw new IllegalArgumentException("unknown FBS1 kind: " + kind);
        };
        for (String key : map.keySet()) {
            if (!kindKeys.contains(key)) {
                throw new IllegalArgumentException("unknown wire key for kind " + kind + ": " + key);
            }
        }
        return switch (kind) {
            case KIND_CATALOG_PAGE -> catalogPageFrom(map);
            case KIND_DRAFT_META -> draftMetaFrom(map);
            default -> throw new IllegalArgumentException("unreachable kind: " + kind);
        };
    }

    public static CatalogPageMessage decodeCatalogPage(byte[] frame) {
        Object decoded = decodeStudioFrame(frame);
        if (!(decoded instanceof CatalogPageMessage page)) {
            throw new IllegalArgumentException("FBS1 frame is not a catalog_page");
        }
        return page;
    }

    public static DraftMetaMessage decodeDraftMeta(byte[] frame) {
        Object decoded = decodeStudioFrame(frame);
        if (!(decoded instanceof DraftMetaMessage meta)) {
            throw new IllegalArgumentException("FBS1 frame is not a draft_meta");
        }
        return meta;
    }

    public static MetaBatchMessage decodeMetaBatch(byte[] frame) {
        Map<String, Object> map = BlockWireProtocol.decodeFrame(
                BlockWireChannel.META_S2C, frame,
                Set.of("kind", "items", "tokenExpiresEpochSec", "tokenRef"));
        if (!KIND_META_BATCH.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBM1 kind must be meta_batch");
        }
        List<MetaEntry> items = new ArrayList<>();
        for (Object raw : reqList(map, "items", BlockWireProtocol.MAX_META_ITEMS)) {
            Map<String, Object> item = reqObject(raw,
                    Set.of("blockDefId", "displayName", "textureSha256", "hostMaterialKey",
                            "resolutionEdge", "revision", "visibility", "lifecycleState", "updatedEpochSec"));
            items.add(new MetaEntry(
                    reqString(item, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                    reqString(item, "displayName", BlockWireProtocol.MAX_DISPLAY_NAME_BYTES),
                    reqString(item, "textureSha256", 64),
                    reqString(item, "hostMaterialKey", BlockWireProtocol.MAX_HOST_MATERIAL_KEY_BYTES),
                    reqInt(item, "resolutionEdge"),
                    reqLong(item, "revision"),
                    reqString(item, "visibility", 16),
                    reqString(item, "lifecycleState", 32),
                    reqLong(item, "updatedEpochSec")));
        }
        return new MetaBatchMessage(items, reqLong(map, "tokenExpiresEpochSec"), optString(map, "tokenRef", BlockWireProtocol.MAX_TOKEN_REF_BYTES));
    }

    public static ChunkSnapshotMessage decodeChunkSnapshot(byte[] frame) {
        Map<String, Object> map = BlockWireProtocol.decodeFrame(
                BlockWireChannel.CHUNK_S2C, frame,
                Set.of("kind", "worldKey", "chunkX", "chunkZ", "chunkGen", "seq", "fullReset", "palette", "blocks"));
        if (!KIND_CHUNK_SNAPSHOT.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBC1 kind must be chunk_snapshot");
        }
        List<String> palette = new ArrayList<>();
        for (Object raw : reqList(map, "palette", BlockWireProtocol.MAX_CHUNK_PALETTE)) {
            if (!(raw instanceof String s)) {
                throw new IllegalArgumentException("palette entries must be strings");
            }
            palette.add(s);
        }
        List<ChunkBlockEntry> blocks = new ArrayList<>();
        for (Object raw : reqList(map, "blocks", BlockWireProtocol.MAX_CHUNK_BLOCKS)) {
            Map<String, Object> item = reqObject(raw, Set.of("x", "y", "z", "pal", "rev", "state"));
            blocks.add(new ChunkBlockEntry(
                    reqInt(item, "x"), reqInt(item, "y"), reqInt(item, "z"),
                    reqInt(item, "pal"), reqLong(item, "rev"), reqInt(item, "state")));
        }
        return new ChunkSnapshotMessage(
                reqString(map, "worldKey", BlockWireProtocol.MAX_WORLD_KEY_BYTES),
                reqInt(map, "chunkX"), reqInt(map, "chunkZ"),
                reqLong(map, "chunkGen"), reqLong(map, "seq"), reqBool(map, "fullReset"),
                palette, blocks);
    }

    public static ChunkDeltaMessage decodeChunkDelta(byte[] frame) {
        Map<String, Object> map = BlockWireProtocol.decodeFrame(
                BlockWireChannel.DELTA_S2C, frame,
                Set.of("kind", "worldKey", "chunkX", "chunkZ", "chunkGen", "seq", "fullReset", "changes"));
        if (!KIND_CHUNK_DELTA.equals(reqString(map, "kind", 32))) {
            throw new IllegalArgumentException("FBD1 kind must be chunk_delta");
        }
        List<DeltaEntry> changes = new ArrayList<>();
        for (Object raw : reqList(map, "changes", BlockWireProtocol.MAX_DELTA_CHANGES)) {
            Map<String, Object> item = reqObject(raw, Set.of("x", "y", "z", "def", "rev", "state"));
            Object def = item.get("def");
            String defId = def == null ? null : reqString(item, "def", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES);
            changes.add(new DeltaEntry(
                    reqInt(item, "x"), reqInt(item, "y"), reqInt(item, "z"),
                    defId, reqLong(item, "rev"), reqInt(item, "state")));
        }
        return new ChunkDeltaMessage(
                reqString(map, "worldKey", BlockWireProtocol.MAX_WORLD_KEY_BYTES),
                reqInt(map, "chunkX"), reqInt(map, "chunkZ"),
                reqLong(map, "chunkGen"), reqLong(map, "seq"), reqBool(map, "fullReset"),
                changes);
    }

    public static StudioActionMessage decodeStudioAction(byte[] frame) {
        Map<String, Object> map = BlockWireProtocol.decodeFrame(
                BlockWireChannel.STUDIO_C2S, frame,
                Set.of("action", "requestId", "draftId", "baseRev", "face", "x0", "y0", "x1", "y1",
                        "prompt", "orderId", "termsFingerprint", "page"));
        // Range-checked via optInt/reqInt: values above Integer.MAX_VALUE are rejected,
        // never silently truncated by a narrowing cast.
        Integer page = optInt(map, "page");
        return new StudioActionMessage(
                reqString(map, "action", 32),
                reqString(map, "requestId", BlockWireProtocol.MAX_REQUEST_ID_BYTES),
                optString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                optLong(map, "baseRev", 0L),
                optString(map, "face", 16),
                optInt(map, "x0"), optInt(map, "y0"), optInt(map, "x1"), optInt(map, "y1"),
                optString(map, "prompt", BlockWireProtocol.MAX_PROMPT_BYTES),
                optString(map, "orderId", BlockWireProtocol.MAX_ORDER_ID_BYTES),
                optString(map, "termsFingerprint", 64),
                page == null ? 0 : page);
    }

    // ----- Frame-level helpers shared with tests / downstream lanes -----

    /** Worst-case frame size helper: encodes and returns the real byte length. */
    public static int encodedLength(byte[] frame) {
        return frame == null ? 0 : frame.length;
    }

    private static CatalogPageMessage catalogPageFrom(Map<String, Object> map) {
        List<CatalogEntry> items = new ArrayList<>();
        for (Object raw : reqList(map, "items", BlockWireProtocol.MAX_CATALOG_PAGE_ITEMS)) {
            Map<String, Object> item = reqObject(raw,
                    Set.of("blockDefId", "displayName", "textureSha256", "hostMaterialKey",
                            "resolutionEdge", "priceMinor", "revision"));
            items.add(new CatalogEntry(
                    reqString(item, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                    reqString(item, "displayName", BlockWireProtocol.MAX_DISPLAY_NAME_BYTES),
                    reqString(item, "textureSha256", 64),
                    reqString(item, "hostMaterialKey", BlockWireProtocol.MAX_HOST_MATERIAL_KEY_BYTES),
                    reqInt(item, "resolutionEdge"),
                    reqLong(item, "priceMinor"),
                    reqLong(item, "revision")));
        }
        return new CatalogPageMessage(
                reqInt(map, "page"), reqInt(map, "totalPages"), items,
                reqLong(map, "tokenExpiresEpochSec"),
                optString(map, "tokenRef", BlockWireProtocol.MAX_TOKEN_REF_BYTES));
    }

    private static DraftMetaMessage draftMetaFrom(Map<String, Object> map) {
        return new DraftMetaMessage(
                reqString(map, "draftId", BlockWireProtocol.MAX_DRAFT_ID_BYTES),
                reqLong(map, "draftRev"),
                optString(map, "blockDefId", BlockWireProtocol.MAX_BLOCK_DEF_ID_BYTES),
                optString(map, "textureSha256", 64),
                reqInt(map, "resolutionEdge"),
                reqString(map, "status", 32),
                reqLong(map, "tokenExpiresEpochSec"),
                optString(map, "tokenRef", BlockWireProtocol.MAX_TOKEN_REF_BYTES),
                optLongBoxed(map, "balanceMinor"));
    }

    // ----- Field validation helpers -----

    private static void putIfNonNull(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static <T> List<T> requireCount(List<T> list, int max, String field) {
        if (list == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        if (list.size() > max) {
            throw new IllegalArgumentException(field + " exceeds count cap " + max + ": " + list.size());
        }
        return List.copyOf(list);
    }

    private static void requireBlockDefId(String value) {
        if (!CustomBlockContract.isValidBlockDefId(value)) {
            throw new IllegalArgumentException("invalid blockDefId: " + value);
        }
    }

    private static void requireDisplayName(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("displayName must be non-blank");
        }
        if (value.codePointCount(0, value.length()) > CustomBlockContract.MAX_DISPLAY_NAME_CHARS) {
            throw new IllegalArgumentException("displayName exceeds 64 chars");
        }
        BlockWireProtocol.validateUtf8ByteLength(value, BlockWireProtocol.MAX_DISPLAY_NAME_BYTES, "displayName");
    }

    private static void requireSha(String value) {
        if (!CustomBlockContract.isValidSha256(value)) {
            throw new IllegalArgumentException("invalid sha256: " + value);
        }
    }

    private static void requireHostKey(String value) {
        if (value == null || value.isBlank()
                || BlockWireProtocol.utf8Length(value) > BlockWireProtocol.MAX_HOST_MATERIAL_KEY_BYTES) {
            throw new IllegalArgumentException("invalid hostMaterialKey: " + value);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == ':' || c == '.' || c == '/';
            if (!ok) {
                throw new IllegalArgumentException("hostMaterialKey contains illegal char: " + value);
            }
        }
        if (!value.contains(":")) {
            throw new IllegalArgumentException("hostMaterialKey must be namespaced: " + value);
        }
    }

    private static void requireWorldKey(String value) {
        if (value == null || value.isBlank()
                || BlockWireProtocol.utf8Length(value) > BlockWireProtocol.MAX_WORLD_KEY_BYTES
                || !value.contains(":")) {
            throw new IllegalArgumentException("invalid worldKey: " + value);
        }
    }

    private static void requireRef(String value, String field) {
        if (value != null) {
            requireToken(value, BlockWireProtocol.MAX_TOKEN_REF_BYTES, field);
        }
    }

    private static void requireToken(String value, int maxBytes, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must be non-blank");
        }
        BlockWireProtocol.validateUtf8ByteLength(value, maxBytes, field);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(field + " must not contain whitespace/control chars");
            }
        }
    }

    private static void requireInChunk(int x, int z, int chunkX, int chunkZ) {
        if (Math.floorDiv(x, 16) != chunkX || Math.floorDiv(z, 16) != chunkZ) {
            throw new IllegalArgumentException(
                    "block (" + x + "," + z + ") is outside chunk (" + chunkX + "," + chunkZ + ")");
        }
    }

    // ----- Strict map extraction -----

    private static String reqString(Map<String, Object> map, String key, int maxBytes) {
        Object v = map.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("missing/invalid string field: " + key);
        }
        BlockWireProtocol.validateUtf8ByteLength(s, maxBytes, key);
        return s;
    }

    private static String optString(Map<String, Object> map, String key, int maxBytes) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return reqString(map, key, maxBytes);
    }

    private static long reqLong(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Long l)) {
            throw new IllegalArgumentException("missing/invalid integer field: " + key);
        }
        return l;
    }

    private static long optLong(Map<String, Object> map, String key, long defaultValue) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return defaultValue;
        }
        return reqLong(map, key);
    }

    /** Nullable variant of {@link #optLong}: absent and explicit JSON null both yield null. */
    private static Long optLongBoxed(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return reqLong(map, key);
    }

    private static int reqInt(Map<String, Object> map, String key) {
        long v = reqLong(map, key);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("integer field out of int range: " + key);
        }
        return (int) v;
    }

    private static Integer optInt(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return reqInt(map, key);
    }

    private static boolean reqBool(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Boolean b)) {
            throw new IllegalArgumentException("missing/invalid boolean field: " + key);
        }
        return b;
    }

    private static List<Object> reqList(Map<String, Object> map, String key, int maxCount) {
        Object v = map.get(key);
        if (!(v instanceof List<?> list)) {
            throw new IllegalArgumentException("missing/invalid array field: " + key);
        }
        if (list.size() > maxCount) {
            throw new IllegalArgumentException(key + " exceeds count cap " + maxCount + ": " + list.size());
        }
        @SuppressWarnings("unchecked")
        List<Object> out = (List<Object>) list;
        return out;
    }

    private static Map<String, Object> reqObject(Object raw, Set<String> allowedKeys) {
        if (!(raw instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("expected JSON object entry");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) m;
        for (String key : map.keySet()) {
            if (!allowedKeys.contains(key)) {
                throw new IllegalArgumentException("unknown wire key: " + key);
            }
        }
        return map;
    }
}
