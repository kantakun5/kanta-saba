package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockScriptAst.ActionKind;
import dev.fugu.contracts.blocks.BlockScriptAst.Condition;
import dev.fugu.contracts.blocks.BlockScriptAst.ScriptNode;
import dev.fugu.contracts.blocks.BlockScriptAst.Trigger;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BlockStudioActionsV2Test {
    private static final String SHA = "a".repeat(64);
    private static final Set<BlockCapability> BASE = Set.of(BlockCapability.V1_BASE);
    private static final Set<BlockCapability> STUDIO =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2);
    private static final Set<BlockCapability> TOKEN =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_TOKEN_GRANT);
    private static final Set<BlockCapability> SPLIT =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT);
    private static final Set<BlockCapability> STUDIO_SPLIT =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2, BlockCapability.V1_CHUNK_SPLIT);

    private static byte[] c2sFrame(Map<String, Object> map) {
        return BlockWireProtocol.encodeFrame(BlockWireChannel.STUDIO_C2S, map);
    }

    private static Map<String, Object> baseMap(String action) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("action", action);
        map.put("requestId", "req-1");
        return map;
    }

    private static BlockPhysicsSpec spec() {
        return new BlockPhysicsSpec(BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    }

    @Test
    void clientHelloRoundTripOnBaseConnection() {
        BlockStudioActionsV2.ClientHelloAction action = new BlockStudioActionsV2.ClientHelloAction(
                "req-hello", EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2,
                        BlockCapability.V1_CHUNK_SPLIT));
        assertEquals(action, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(action), BASE));
        Map<String, Object> forged = baseMap("client_hello");
        forged.put("caps", List.of("v1_base", "v1_future"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forged), BASE));
        Map<String, Object> forgedDup = baseMap("client_hello");
        forgedDup.put("caps", List.of("v1_base", "v1_base"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forgedDup), BASE));
    }

    @Test
    void createDraftRequiresStudioV2AndStrictPhysics() {
        BlockStudioActionsV2.CreateDraftAction action = new BlockStudioActionsV2.CreateDraftAction(
                "req-c", 32, spec(), "My Block");
        assertEquals(action, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(action), STUDIO));
        assertThrows(IllegalArgumentException.class, () -> BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(action), BASE));
        assertThrows(IllegalArgumentException.class, () -> new BlockStudioActionsV2.CreateDraftAction(
                "r", 15, spec(), "x"));

        Map<String, Object> forged = baseMap("create_draft");
        forged.put("resolution", 32L);
        forged.put("displayName", "x");
        Map<String, Object> physics = new LinkedHashMap<>();
        physics.put("renderLayer", "GLOWING");
        physics.put("lightLevel", 0L);
        physics.put("redstoneConductive", false);
        physics.put("toolKind", "ANY");
        physics.put("hardnessTier", "NORMAL");
        physics.put("blastTier", "NORMAL");
        physics.put("pistonPolicy", "MOVABLE");
        forged.put("physics", physics);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forged), STUDIO));
    }

    @Test
    void updateDraftScriptUsesCanonicalDecimalStringsOnly() {
        BlockScriptAst script = BlockScriptAst.of(List.of(
                ScriptNode.launch(Trigger.ON_INTERACT, Condition.ALWAYS, 1.6),
                ScriptNode.teleport(Trigger.ON_BREAK, Condition.ALWAYS, 8.0),
                ScriptNode.message(Trigger.ON_PLACE, Condition.ALWAYS, "hello")));
        BlockStudioActionsV2.UpdateDraftScriptAction action =
                new BlockStudioActionsV2.UpdateDraftScriptAction("req-u", "draft-1", 2L, 3L, 1, script);
        byte[] frame = BlockStudioActionsV2.encode(action);
        String json = BlockWireProtocol.decodeFrameToJson(BlockWireChannel.STUDIO_C2S, frame);
        assertTrue(json.contains("\"launchSpeed\":\"1.6\""), json);
        assertTrue(json.contains("\"teleportDistance\":\"8\""), json);
        assertFalse(json.contains("\"launchSpeed\":1"), json);
        assertEquals(action, BlockStudioActionsV2.decodeActionV2(frame, STUDIO));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, BASE));

        // Empty nodes are the normalized form and stay legal.
        BlockStudioActionsV2.UpdateDraftScriptAction empty =
                new BlockStudioActionsV2.UpdateDraftScriptAction("req-u2", "draft-1", 0L, 0L, 1, BlockScriptAst.of(List.of()));
        assertEquals(empty, BlockStudioActionsV2.decodeActionV2(BlockStudioActionsV2.encode(empty), STUDIO));
    }

    @Test
    void updateDraftScriptRejectsNumericAndNonCanonicalDecimals() {
        // Numeric launchSpeed (integer JSON number) must be rejected.
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("trigger", "ON_INTERACT");
        node.put("condition", "ALWAYS");
        node.put("action", "LAUNCH");
        node.put("launchSpeed", 1L);
        node.put("chainDepth", 0L);
        Map<String, Object> forged = baseMap("update_draft_script");
        forged.put("draftId", "draft-1");
        forged.put("baseRev", 0L);
        forged.put("processingGen", 0L);
        forged.put("scriptVersion", 1L);
        forged.put("nodes", List.of(node));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forged), STUDIO));

        // Non-canonical string forms.
        for (String bad : new String[] {"1.60", "1.0", "0", "01.5", "1e0", ".5"}) {
            Map<String, Object> badNode = new LinkedHashMap<>(node);
            badNode.put("launchSpeed", bad);
            Map<String, Object> badFrame = baseMap("update_draft_script");
            badFrame.put("draftId", "draft-1");
            badFrame.put("baseRev", 0L);
            badFrame.put("processingGen", 0L);
            badFrame.put("scriptVersion", 1L);
            badFrame.put("nodes", List.of(badNode));
            assertThrows(IllegalArgumentException.class,
                    () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(badFrame), STUDIO), bad);
        }

        // Fractional JSON number: rejected by the integer-only strict grammar itself.
        String rawJson = "{\"action\":\"update_draft_script\",\"requestId\":\"r\",\"draftId\":\"draft-1\","
                + "\"baseRev\":0,\"processingGen\":0,\"scriptVersion\":1,\"nodes\":[{"
                + "\"trigger\":\"ON_INTERACT\",\"condition\":\"ALWAYS\",\"action\":\"LAUNCH\","
                + "\"launchSpeed\":1.5,\"chainDepth\":0}]}";
        // Hand-build the frame: encodeFrameJson itself would refuse the float up front,
        // but a hostile peer can still put these bytes on the wire.
        byte[] jsonBytes = rawJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] rawFrame = new byte[BlockWireProtocol.HEADER_BYTES + jsonBytes.length];
        rawFrame[0] = 'F';
        rawFrame[1] = 'B';
        rawFrame[2] = 'A';
        rawFrame[3] = '1';
        rawFrame[4] = 1;
        System.arraycopy(jsonBytes, 0, rawFrame, BlockWireProtocol.HEADER_BYTES, jsonBytes.length);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(rawFrame, STUDIO));

        // Canonical but over the launch bound (AST validation).
        Map<String, Object> overNode = new LinkedHashMap<>(node);
        overNode.put("launchSpeed", "1.7");
        Map<String, Object> over = baseMap("update_draft_script");
        over.put("draftId", "draft-1");
        over.put("baseRev", 0L);
        over.put("processingGen", 0L);
        over.put("scriptVersion", 1L);
        over.put("nodes", List.of(overNode));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(over), STUDIO));

        // String-stage BigDecimal bounds (P2-19): "1.6000000000000001" is exactly
        // 1.6 as a double (AST check would pass) but exceeds 1.6 exactly.
        Map<String, Object> precisionNode = new LinkedHashMap<>(node);
        precisionNode.put("launchSpeed", "1.6000000000000001");
        Map<String, Object> precision = baseMap("update_draft_script");
        precision.put("draftId", "draft-1");
        precision.put("baseRev", 0L);
        precision.put("processingGen", 0L);
        precision.put("scriptVersion", 1L);
        precision.put("nodes", List.of(precisionNode));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(precision), STUDIO));

        // Same for teleportDistance: "8.0000000000000001" is exactly 8.0 as a double.
        Map<String, Object> teleportNode = new LinkedHashMap<>(node);
        teleportNode.remove("launchSpeed");
        teleportNode.put("action", "TELEPORT");
        teleportNode.put("teleportDistance", "8.0000000000000001");
        Map<String, Object> teleport = baseMap("update_draft_script");
        teleport.put("draftId", "draft-1");
        teleport.put("baseRev", 0L);
        teleport.put("processingGen", 0L);
        teleport.put("scriptVersion", 1L);
        teleport.put("nodes", List.of(teleportNode));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(teleport), STUDIO));
    }

    @Test
    void draftLifecycleActionsAreStrict() {
        BlockStudioActionsV2.Action undo = new BlockStudioActionsV2.UndoDraftAction("r1", "draft-1", 2L, 3L);
        assertEquals(undo, BlockStudioActionsV2.decodeActionV2(BlockStudioActionsV2.encode(undo), STUDIO));
        BlockStudioActionsV2.Action redo = new BlockStudioActionsV2.RedoDraftAction("r2", "draft-1", 2L, 3L);
        assertEquals(redo, BlockStudioActionsV2.decodeActionV2(BlockStudioActionsV2.encode(redo), STUDIO));
        BlockStudioActionsV2.Action discard = new BlockStudioActionsV2.DiscardDraftAction("r3", "draft-1", 2L, 3L);
        assertEquals(discard, BlockStudioActionsV2.decodeActionV2(BlockStudioActionsV2.encode(discard), STUDIO));

        Map<String, Object> missingGen = baseMap("undo_draft");
        missingGen.put("draftId", "draft-1");
        missingGen.put("baseRev", 2L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(missingGen), STUDIO));

        Map<String, Object> extra = baseMap("discard_draft");
        extra.put("draftId", "draft-1");
        extra.put("baseRev", 2L);
        extra.put("processingGen", 3L);
        extra.put("activeRequestId", "nope");
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(extra), STUDIO));
    }

    @Test
    void requestQuoteSchemasSeparateByOrderKind() {
        BlockStudioActionsV2.RequestQuoteAction register = new BlockStudioActionsV2.RequestQuoteAction(
                "r", BlockOrderKind.REGISTER_PAID, 4L, "draft-1", 5L, null);
        byte[] registerFrame = BlockStudioActionsV2.encode(register);
        String registerJson = BlockWireProtocol.decodeFrameToJson(BlockWireChannel.STUDIO_C2S, registerFrame);
        assertFalse(registerJson.contains("blockDefId"), registerJson);
        assertEquals(register, BlockStudioActionsV2.decodeActionV2(registerFrame, STUDIO));

        BlockStudioActionsV2.RequestQuoteAction catalog = new BlockStudioActionsV2.RequestQuoteAction(
                "r", BlockOrderKind.CATALOG_BUY_FREE, 2L, null, null, "my-block-1");
        assertEquals(catalog, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(catalog), STUDIO));

        // Cross-schema keys are rejected in both directions.
        Map<String, Object> registerWithDef = baseMap("request_quote");
        registerWithDef.put("orderKind", "REGISTER_PAID");
        registerWithDef.put("baseRev", 4L);
        registerWithDef.put("draftId", "draft-1");
        registerWithDef.put("processingGen", 5L);
        registerWithDef.put("blockDefId", "my-block-1");
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(registerWithDef), STUDIO));

        Map<String, Object> catalogWithDraft = baseMap("request_quote");
        catalogWithDraft.put("orderKind", "CATALOG_BUY_FREE");
        catalogWithDraft.put("baseRev", 2L);
        catalogWithDraft.put("blockDefId", "my-block-1");
        catalogWithDraft.put("draftId", "draft-1");
        catalogWithDraft.put("processingGen", 5L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(catalogWithDraft), STUDIO));

        assertThrows(IllegalArgumentException.class, () -> new BlockStudioActionsV2.RequestQuoteAction(
                "r", BlockOrderKind.REGISTER_PAID, 0L, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(catalog), BASE));
        assertEquals(5, BlockOrderKind.values().length);
    }

    @Test
    void confirmAndClaimRoundTrip() {
        BlockStudioActionsV2.Action confirm =
                new BlockStudioActionsV2.ConfirmOrderAction("r", "quote-1", SHA);
        assertEquals(confirm, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(confirm), STUDIO));
        BlockStudioActionsV2.Action claim = new BlockStudioActionsV2.ClaimOrderAction("r", "order-1");
        assertEquals(claim, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(claim), STUDIO));
        assertThrows(IllegalArgumentException.class,
                () -> new BlockStudioActionsV2.ConfirmOrderAction("r", "quote-1", "not-hex"));
        assertThrows(IllegalArgumentException.class,
                () -> new BlockStudioActionsV2.ClaimOrderAction("r", "order|1"));
    }

    @Test
    void publicTrioIsStrictlySeparated() {
        BlockStudioActionsV2.Action publish =
                new BlockStudioActionsV2.PublishBlockAction("r", "my-block-1", 3L, 20_000L);
        assertEquals(publish, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(publish), STUDIO));
        BlockStudioActionsV2.Action unpublish =
                new BlockStudioActionsV2.UnpublishBlockAction("r", "my-block-1", 3L);
        assertEquals(unpublish, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(unpublish), STUDIO));
        BlockStudioActionsV2.Action setPrice = new BlockStudioActionsV2.SetPublicPriceAction(
                "r", "my-block-1", 3L, 0L, BlockVisibility.PUBLIC);
        assertEquals(setPrice, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(setPrice), STUDIO));

        // publish must not carry expectedVisibility; unpublish must not carry a price;
        // set_public_price must declare expectedVisibility explicitly (no implicit publish).
        Map<String, Object> publishForged = baseMap("publish_block");
        publishForged.put("blockDefId", "my-block-1");
        publishForged.put("baseRev", 3L);
        publishForged.put("priceMinor", 20_000L);
        publishForged.put("expectedVisibility", "PUBLIC");
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(publishForged), STUDIO));

        Map<String, Object> unpublishForged = baseMap("unpublish_block");
        unpublishForged.put("blockDefId", "my-block-1");
        unpublishForged.put("baseRev", 3L);
        unpublishForged.put("priceMinor", 0L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(unpublishForged), STUDIO));

        Map<String, Object> setPriceForged = baseMap("set_public_price");
        setPriceForged.put("blockDefId", "my-block-1");
        setPriceForged.put("baseRev", 3L);
        setPriceForged.put("priceMinor", 100L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(setPriceForged), STUDIO));

        assertThrows(IllegalArgumentException.class, () -> new BlockStudioActionsV2.PublishBlockAction(
                "r", "my-block-1", 0L, 10_000_000_001L));
    }

    @Test
    void deleteBlockRoundTrip() {
        BlockStudioActionsV2.Action delete =
                new BlockStudioActionsV2.DeleteBlockAction("r", "my-block-1", 7L);
        assertEquals(delete, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(delete), STUDIO));
        assertThrows(IllegalArgumentException.class, () -> BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(delete), BASE));
    }

    private static Map<String, Object> resyncBase() {
        Map<String, Object> map = baseMap("request_chunk_resync");
        map.put("worldKey", "minecraft:overworld");
        map.put("chunkX", 1L);
        map.put("chunkZ", -2L);
        map.put("chunkGen", 4L);
        return map;
    }

    @Test
    void legacyResyncSchemaOnlyOnStudioWithoutSplit() {
        BlockStudioActionsV2.LegacyRequestChunkResyncAction legacy =
                new BlockStudioActionsV2.LegacyRequestChunkResyncAction(
                        "r", "minecraft:overworld", 1, -2, 4L, 9L);
        byte[] frame = BlockStudioActionsV2.encode(legacy);
        assertEquals(legacy, BlockStudioActionsV2.decodeActionV2(frame, STUDIO));
        // Split connections reject the legacy schema outright.
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, SPLIT));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, STUDIO_SPLIT));
        // Base-only connections have no resync action in the new schema set.
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, BASE));
        // Extended keys on a legacy connection are unknown-key rejections.
        Map<String, Object> forged = resyncBase();
        forged.put("seq", 9L);
        forged.put("subscriptionEpoch", 1L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forged), STUDIO));
    }

    @Test
    void extendedResyncSchemaOnlyOnSplitConnections() {
        BlockStudioActionsV2.ExtendedRequestChunkResyncAction missingBase =
                new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                        "r", "minecraft:overworld", 1, -2, 4L, 3L, true, 40L, null, null);
        byte[] frame = BlockStudioActionsV2.encode(missingBase);
        assertEquals(missingBase, BlockStudioActionsV2.decodeActionV2(frame, SPLIT));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, STUDIO));

        BlockStudioActionsV2.ExtendedRequestChunkResyncAction based =
                new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                        "r", "minecraft:overworld", 1, -2, 4L, 3L, false, null, 40L, 12L);
        assertEquals(based, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(based), SPLIT));

        // baseMissing=true must not carry applied values (record + wire).
        assertThrows(IllegalArgumentException.class,
                () -> new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                        "r", "minecraft:overworld", 1, -2, 4L, 3L, true, null, 40L, null));
        Map<String, Object> forgedMissing = resyncBase();
        forgedMissing.put("subscriptionEpoch", 3L);
        forgedMissing.put("baseMissing", true);
        forgedMissing.put("appliedSeq", 12L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forgedMissing), SPLIT));
        // baseMissing=false requires both applied values and forbids the hint.
        Map<String, Object> forgedBased = resyncBase();
        forgedBased.put("subscriptionEpoch", 3L);
        forgedBased.put("baseMissing", false);
        forgedBased.put("appliedContentVersion", 40L);
        forgedBased.put("hintContentVersion", 41L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forgedBased), SPLIT));
        // Legacy seq on a split connection is an unknown key.
        Map<String, Object> legacyOnSplit = resyncBase();
        legacyOnSplit.put("seq", 9L);
        legacyOnSplit.put("subscriptionEpoch", 3L);
        legacyOnSplit.put("baseMissing", true);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(legacyOnSplit), SPLIT));
        // subscriptionEpoch must be >= 1.
        assertThrows(IllegalArgumentException.class,
                () -> new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                        "r", "minecraft:overworld", 1, -2, 4L, 0L, true, null, null, null));
    }

    @Test
    void chunkSyncAckRequiresSplitAndAllSevenKeys() {
        BlockStudioActionsV2.ChunkSyncAckAction ack = new BlockStudioActionsV2.ChunkSyncAckAction(
                "r", "minecraft:overworld", 1, -2, 3L, 4L, 12L, 40L);
        byte[] frame = BlockStudioActionsV2.encode(ack);
        assertEquals(ack, BlockStudioActionsV2.decodeActionV2(frame, SPLIT));
        assertEquals(ack, BlockStudioActionsV2.decodeActionV2(frame, STUDIO_SPLIT));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, STUDIO));
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, BASE));

        Map<String, Object> forged = baseMap("chunk_sync_ack");
        forged.put("worldKey", "minecraft:overworld");
        forged.put("chunkX", 1L);
        forged.put("chunkZ", -2L);
        forged.put("chunkGen", 4L);
        forged.put("subscriptionEpoch", 3L);
        forged.put("appliedSeq", 12L);
        // appliedContentVersion missing -> reject.
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forged), SPLIT));

        assertEquals(new ChunkSyncAckExpectation.ChunkSyncAckValues(3L, 4L, 12L, 40L), ack.toValues());
    }

    @Test
    void tokenRefreshScopesAreStrict() {
        BlockStudioActionsV2.RequestTokenRefreshAction world =
                new BlockStudioActionsV2.RequestTokenRefreshAction("r", "world", SHA, "tok-ref-1", null);
        assertEquals(world, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(world), TOKEN));
        assertThrows(IllegalArgumentException.class, () -> BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(world), STUDIO));
        BlockStudioActionsV2.RequestTokenRefreshAction draft =
                new BlockStudioActionsV2.RequestTokenRefreshAction("r", "draft", SHA, "tok-ref-1", "draft-1");
        assertEquals(draft, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(draft), TOKEN));
        assertThrows(IllegalArgumentException.class,
                () -> new BlockStudioActionsV2.RequestTokenRefreshAction("r", "world", SHA, "tok", "draft-1"));
        assertThrows(IllegalArgumentException.class,
                () -> new BlockStudioActionsV2.RequestTokenRefreshAction("r", "draft", SHA, "tok", null));
    }

    @Test
    void generationExtendedTrioSeparatesActiveRequestId() {
        BlockStudioActionsV2.GenerateV2Action generate = new BlockStudioActionsV2.GenerateV2Action(
                "r", "draft-1", 2L, 3L, "a red cube");
        assertEquals(generate, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(generate), STUDIO));
        assertThrows(IllegalArgumentException.class, () -> BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(generate), BASE));

        // activeRequestId is forbidden on generate (cancel only).
        Map<String, Object> forgedGenerate = baseMap("generate");
        forgedGenerate.put("draftId", "draft-1");
        forgedGenerate.put("baseRev", 2L);
        forgedGenerate.put("processingGen", 3L);
        forgedGenerate.put("prompt", "x");
        forgedGenerate.put("activeRequestId", "worker-1");
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(forgedGenerate), STUDIO));

        // Missing processingGen is rejected by the V2 schema (legacy uses the old decoder).
        Map<String, Object> legacyShaped = baseMap("generate");
        legacyShaped.put("draftId", "draft-1");
        legacyShaped.put("baseRev", 2L);
        legacyShaped.put("prompt", "x");
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(legacyShaped), STUDIO));

        BlockStudioActionsV2.EditRegionV2Action edit = new BlockStudioActionsV2.EditRegionV2Action(
                "r", "draft-1", 2L, 3L, BlockFace6.UP, 0, 0, 15, 15);
        assertEquals(edit, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(edit), STUDIO));

        BlockStudioActionsV2.CancelV2Action cancel = new BlockStudioActionsV2.CancelV2Action(
                "r", "draft-1", 2L, 3L, "worker-req-9");
        assertEquals(cancel, BlockStudioActionsV2.decodeActionV2(
                BlockStudioActionsV2.encode(cancel), STUDIO));
        Map<String, Object> cancelNoActive = baseMap("cancel");
        cancelNoActive.put("draftId", "draft-1");
        cancelNoActive.put("baseRev", 2L);
        cancelNoActive.put("processingGen", 3L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(cancelNoActive), STUDIO));
    }

    @Test
    void legacyActionsRoundTripThroughLegacyCodecOnly() {
        BlockWireMessages.StudioActionMessage legacy = new BlockWireMessages.StudioActionMessage(
                "generate", "req-legacy", "draft-1", 2L, null, null, null, null, null,
                "a blue sphere", null, null, 0);
        byte[] frame = BlockWireMessages.encodeStudioAction(legacy);
        assertEquals(legacy, BlockWireMessages.decodeStudioAction(frame));
        // The V2 decoder requires processingGen on studio connections: separation is explicit.
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(frame, STUDIO));
    }

    @Test
    void actionMatrixAndUnknownActions() {
        assertEquals(16, BlockStudioActionsV2.NEW_ACTION_NAMES.size());
        assertTrue(BlockStudioActionsV2.isAllowedOnConnection("client_hello", BASE));
        assertTrue(BlockStudioActionsV2.isAllowedOnConnection("publish_block", STUDIO));
        assertFalse(BlockStudioActionsV2.isAllowedOnConnection("publish_block", BASE));
        assertTrue(BlockStudioActionsV2.isAllowedOnConnection("chunk_sync_ack", SPLIT));
        assertFalse(BlockStudioActionsV2.isAllowedOnConnection("chunk_sync_ack", STUDIO));
        assertTrue(BlockStudioActionsV2.isAllowedOnConnection("request_token_refresh", TOKEN));
        assertFalse(BlockStudioActionsV2.isAllowedOnConnection("buy_block", EnumSet.allOf(BlockCapability.class)));

        Map<String, Object> unknown = baseMap("buy_block");
        unknown.put("baseRev", 0L);
        unknown.put("page", 0L);
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(unknown), EnumSet.allOf(BlockCapability.class)));
        Map<String, Object> future = baseMap("dance_party");
        assertThrows(IllegalArgumentException.class,
                () -> BlockStudioActionsV2.decodeActionV2(c2sFrame(future), EnumSet.allOf(BlockCapability.class)));
    }
}
