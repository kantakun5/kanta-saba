package dev.fugu.api.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockVisibility;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CustomBlockServiceContractTest {
    private static final String ACTOR = "11111111-1111-1111-1111-111111111111";
    private static final String OTHER = "22222222-2222-2222-2222-222222222222";
    private static final String WORLD = "33333333-3333-3333-3333-333333333333";
    private static final String SHA = "0123456789abcdef".repeat(4);

    private static BlockPhysicsSpec physics() {
        return new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    }

    private static CustomBlockSummary summary(
            String id, BlockVisibility visibility, BlockLifecycleState lifecycle, long revision) {
        return new CustomBlockSummary(
                id, "Block " + id, ACTOR, SHA, "minecraft:white_concrete",
                BlockResolution.R16, physics(), visibility, lifecycle, revision,
                20_000L, 1_700_000_000L, 1_700_000_100L);
    }

    /** In-memory fake implementing the SPI snapshot contract for these tests. */
    private static final class FakeService implements CustomBlockService {
        final Map<String, CustomBlockSummary> byId = new HashMap<>();

        FakeService() {
            byId.put("public_block", summary("public_block", BlockVisibility.PUBLIC, BlockLifecycleState.ACTIVE, 3L));
            byId.put("private_block", summary("private_block", BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L));
            byId.put("tomb_block", summary("tomb_block", BlockVisibility.PUBLIC, BlockLifecycleState.DELETED_TOMBSTONE, 2L));
            // FOUND summary whose lifecycle is a tombstone (management path, not a status).
            byId.put("found_tomb_block", summary("found_tomb_block", BlockVisibility.PUBLIC, BlockLifecycleState.DELETED_TOMBSTONE, 2L));
            byId.put("also_public", summary("also_public", BlockVisibility.PUBLIC, BlockLifecycleState.ACTIVE, 9L));
        }

        @Override
        public BlockLookupResult<CustomBlockSummary> lookupByBlockDefId(String blockDefId) {
            if (blockDefId == null) {
                return BlockLookupResult.unknown();
            }
            if (blockDefId.equals("unloaded_block")) {
                return BlockLookupResult.unloaded();
            }
            if (blockDefId.equals("unknown_block")) {
                return BlockLookupResult.unknown();
            }
            if (blockDefId.equals("tomb_block")) {
                return BlockLookupResult.deletedTombstone();
            }
            CustomBlockSummary found = byId.get(blockDefId);
            return found == null ? BlockLookupResult.notFound() : BlockLookupResult.found(found);
        }

        @Override
        public BlockLookupResult<CustomBlockSummary> lookupPlacedBlock(PlacedBlockSnapshot placed) {
            if (placed.blockDefId().equals("unloaded_block")) {
                return BlockLookupResult.unloaded();
            }
            CustomBlockSummary found = byId.get(placed.blockDefId());
            return found == null ? BlockLookupResult.notFound() : BlockLookupResult.found(found);
        }

        @Override
        public List<PublicCatalogBlockView> listPublicCatalogPage(int page, int pageSize) {
            if (page < 0 || pageSize < 1 || pageSize > MAX_CATALOG_PAGE_SIZE) {
                throw new IllegalArgumentException("page/pageSize out of bounds");
            }
            List<CustomBlockSummary> visible = byId.values().stream()
                    .filter(CustomBlockSummary::isPublicActive)
                    .sorted(Comparator.comparing(CustomBlockSummary::blockDefId))
                    .toList();
            int from = page * pageSize;
            if (from >= visible.size()) {
                return List.of();
            }
            int to = Math.min(visible.size(), from + pageSize);
            List<PublicCatalogBlockView> out = new ArrayList<>();
            for (CustomBlockSummary s : visible.subList(from, to)) {
                out.add(PublicCatalogBlockView.fromSummary(s));
            }
            return out;
        }

        @Override
        public TransferEligibility evaluateTransferEligibility(TransferQuery query) {
            return evaluateTransferEligibilityDefault(query);
        }
    }

    @Test
    void lookupStatusSeparationAndInvariants() {
        BlockLookupResult<String> found = BlockLookupResult.found("v");
        assertTrue(found.isFound());
        assertFalse(found.isFailClosedRequired());
        assertEquals("v", found.requireFoundValue());

        BlockLookupResult<String> notFound = BlockLookupResult.notFound();
        assertEquals(LookupStatus.NOT_FOUND, notFound.status());
        assertFalse(notFound.isFound());
        assertFalse(notFound.isFailClosedRequired());
        assertThrows(IllegalStateException.class, notFound::requireFoundValue);

        for (BlockLookupResult<String> r : List.<BlockLookupResult<String>>of(
                BlockLookupResult.unloaded(), BlockLookupResult.unknown(), BlockLookupResult.deletedTombstone())) {
            assertTrue(r.isFailClosedRequired(), String.valueOf(r.status()));
            assertEquals(null, r.value());
        }
        assertTrue(LookupStatus.UNLOADED.isFailClosedRequired());
        assertTrue(LookupStatus.UNKNOWN.isFailClosedRequired());
        assertTrue(LookupStatus.DELETED_TOMBSTONE.isFailClosedRequired());
        assertFalse(LookupStatus.NOT_FOUND.isFailClosedRequired());

        assertThrows(NullPointerException.class, () -> BlockLookupResult.found(null));
        assertThrows(IllegalArgumentException.class,
                () -> new BlockLookupResult<>(LookupStatus.FOUND, null));
        assertThrows(IllegalArgumentException.class,
                () -> new BlockLookupResult<>(LookupStatus.UNLOADED, "stale"));
    }

    @Test
    void summaryValidationAndPublicActive() {
        CustomBlockSummary pub = summary("public_block", BlockVisibility.PUBLIC, BlockLifecycleState.ACTIVE, 3L);
        assertTrue(pub.isPublicActive());
        assertFalse(summary("x_block", BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L).isPublicActive());
        assertFalse(summary("y_block", BlockVisibility.PUBLIC, BlockLifecycleState.DELETED_TOMBSTONE, 1L).isPublicActive());
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                "Bad Id", "n", ACTOR, SHA, "minecraft:stone", BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                "ok_block", "n", "not-a-uuid", SHA, "minecraft:stone", BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                "ok_block", "n", ACTOR, "XYZ", "minecraft:stone", BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                "ok_block", "n", ACTOR, SHA, "minecraft:stone", BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, -1L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                "ok_block", "n", ACTOR, SHA, "minecraft:stone", BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 10_000_000_001L, 0L, 0L));
        // hostMaterialKey must be a strict namespaced key [a-z0-9_.-]+:[a-z0-9_./-]+.
        for (String badHost : new String[] {
            "Minecraft:stone", "minecraftstone", ":stone", "minecraft:", "minecraft:Stone",
            "minecraft:stone block", "minecraft:stone:extra", ""
        }) {
            assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                    "ok_block", "n", ACTOR, SHA, badHost, BlockResolution.R16, physics(),
                    BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 0L, 0L, 0L), badHost);
        }
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                "ok_block", "n", ACTOR, SHA, null, BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 0L, 0L, 0L));
        // updatedEpochSec must not precede createdEpochSec.
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockSummary(
                "ok_block", "n", ACTOR, SHA, "minecraft:stone", BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 0L, 100L, 99L));
        new CustomBlockSummary(
                "ok_block", "n", ACTOR, SHA, "minecraft:stone", BlockResolution.R16, physics(),
                BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L, 0L, 100L, 100L);
    }

    @Test
    void publicCatalogViewRejectsNonPublicStructurally() {
        CustomBlockSummary pub = summary("public_block", BlockVisibility.PUBLIC, BlockLifecycleState.ACTIVE, 3L);
        PublicCatalogBlockView view = PublicCatalogBlockView.fromSummary(pub);
        assertEquals("public_block", view.blockDefId());
        assertEquals(pub.displayName(), view.displayName());
        assertEquals(SHA, view.textureSha256());
        assertEquals(20_000L, view.priceMinor());
        assertEquals(3L, view.revision());

        assertThrows(IllegalArgumentException.class, () -> PublicCatalogBlockView.fromSummary(
                summary("private_block", BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L)));
        assertThrows(IllegalArgumentException.class, () -> PublicCatalogBlockView.fromSummary(
                summary("tomb_block", BlockVisibility.PUBLIC, BlockLifecycleState.DELETED_TOMBSTONE, 1L)));
        assertThrows(IllegalArgumentException.class, () -> PublicCatalogBlockView.fromSummary(
                summary("dead_private", BlockVisibility.PRIVATE, BlockLifecycleState.DELETED_TOMBSTONE, 1L)));
        assertTrue(PublicCatalogBlockView.tryFromSummary(
                summary("private_block", BlockVisibility.PRIVATE, BlockLifecycleState.ACTIVE, 1L)).isEmpty());

        // The creator UUID is structurally absent from the public projection.
        for (Field field : PublicCatalogBlockView.class.getDeclaredFields()) {
            assertFalse(field.getName().contains("creator"), field.getName());
            assertFalse(field.getName().contains("Creator"), field.getName());
        }
    }

    @Test
    void placedSnapshotChunkConsistency() {
        PlacedBlockSnapshot snap = new PlacedBlockSnapshot(
                WORLD, "minecraft:overworld", -1, 2, 7L, -1, 64, 32,
                "public_block", 3L, "minecraft:white_concrete", 0);
        assertEquals(-1, snap.chunkX());
        assertThrows(IllegalArgumentException.class, () -> new PlacedBlockSnapshot(
                WORLD, "minecraft:overworld", 0, 2, 7L, -1, 64, 32,
                "public_block", 3L, "minecraft:white_concrete", 0));
        assertThrows(IllegalArgumentException.class, () -> new PlacedBlockSnapshot(
                WORLD, "minecraft:overworld", 0, 0, 7L, 0, 320, 0,
                "public_block", 3L, "minecraft:white_concrete", 0));
        assertThrows(IllegalArgumentException.class, () -> new PlacedBlockSnapshot(
                "bad-uuid", "minecraft:overworld", 0, 0, 7L, 0, 64, 0,
                "public_block", 3L, "minecraft:white_concrete", 0));
        // worldKey / hostMaterialKey must be strict namespaced keys.
        for (String badKey : new String[] {"Minecraft:overworld", "overworld", "minecraft:", ":overworld", "minecraft:Overworld"}) {
            assertThrows(IllegalArgumentException.class, () -> new PlacedBlockSnapshot(
                    WORLD, badKey, 0, 0, 7L, 0, 64, 0,
                    "public_block", 3L, "minecraft:white_concrete", 0), badKey);
        }
        for (String badHost : new String[] {"stone", "Minecraft:stone", "minecraft:", "minecraft:Stone"}) {
            assertThrows(IllegalArgumentException.class, () -> new PlacedBlockSnapshot(
                    WORLD, "minecraft:overworld", 0, 0, 7L, 0, 64, 0,
                    "public_block", 3L, badHost, 0), badHost);
        }
        assertThrows(IllegalArgumentException.class, () -> new PlacedBlockSnapshot(
                WORLD, null, 0, 0, 7L, 0, 64, 0,
                "public_block", 3L, "minecraft:white_concrete", 0));

        FakeService service = new FakeService();
        assertTrue(service.lookupPlacedBlock(snap).isFound());
        PlacedBlockSnapshot unloadedSnap = new PlacedBlockSnapshot(
                WORLD, "minecraft:overworld", 0, 0, 1L, 0, 64, 0,
                "unloaded_block", 1L, "minecraft:stone", 0);
        assertTrue(service.lookupPlacedBlock(unloadedSnap).isFailClosedRequired());
    }

    @Test
    void transferQueryValidation() {
        TransferQuery q = new TransferQuery("public_block", 3L, ACTOR, OTHER, "order-1", TransferAction.BUY);
        assertEquals("order-1", q.orderId());
        // Single-party inquiries may omit counterparty/order.
        new TransferQuery("public_block", 3L, ACTOR, null, null, TransferAction.LIST);
        assertThrows(IllegalArgumentException.class, () -> new TransferQuery(
                "public_block", 3L, ACTOR, ACTOR, "o1", TransferAction.BUY));
        assertThrows(IllegalArgumentException.class, () -> new TransferQuery(
                "public_block", -1L, ACTOR, OTHER, "o1", TransferAction.BUY));
        assertThrows(IllegalArgumentException.class, () -> new TransferQuery(
                "Bad", 3L, ACTOR, OTHER, "o1", TransferAction.BUY));
        assertThrows(IllegalArgumentException.class, () -> new TransferQuery(
                "public_block", 3L, "nope", OTHER, "o1", TransferAction.BUY));
        assertThrows(IllegalArgumentException.class, () -> new TransferQuery(
                "public_block", 3L, ACTOR, OTHER, " ", TransferAction.BUY));
    }

    @Test
    void transferEligibilityForcesRecheck() {
        TransferEligibility allowed = new TransferEligibility(
                true, null, null, LookupStatus.FOUND, BlockVisibility.PUBLIC,
                BlockLifecycleState.ACTIVE, 3L, false, SettlementPrecedence.NOT_APPLICABLE);
        assertTrue(allowed.recheckRequiredAtCommit());
        assertTrue(allowed.isRecheckRequiredAtCommit());

        // Advisory-allowed requires ACTIVE lifecycle, non-null visibility and observedRevision >= 0.
        assertThrows(IllegalArgumentException.class, () -> new TransferEligibility(
                true, null, null, LookupStatus.FOUND, BlockVisibility.PUBLIC,
                null, 3L, true, SettlementPrecedence.NOT_APPLICABLE));
        assertThrows(IllegalArgumentException.class, () -> new TransferEligibility(
                true, null, null, LookupStatus.FOUND, BlockVisibility.PUBLIC,
                BlockLifecycleState.DELETED_TOMBSTONE, 3L, true, SettlementPrecedence.NOT_APPLICABLE));
        assertThrows(IllegalArgumentException.class, () -> new TransferEligibility(
                true, null, null, LookupStatus.FOUND, null,
                BlockLifecycleState.ACTIVE, 3L, true, SettlementPrecedence.NOT_APPLICABLE));
        assertThrows(IllegalArgumentException.class, () -> new TransferEligibility(
                true, null, null, LookupStatus.FOUND, BlockVisibility.PUBLIC,
                BlockLifecycleState.ACTIVE, -1L, true, SettlementPrecedence.NOT_APPLICABLE));
        TransferEligibility allowedZero = new TransferEligibility(
                true, null, null, LookupStatus.FOUND, BlockVisibility.PRIVATE,
                BlockLifecycleState.ACTIVE, 0L, true, SettlementPrecedence.NOT_APPLICABLE);
        assertEquals(0L, allowedZero.observedRevision());

        assertThrows(IllegalArgumentException.class, () -> new TransferEligibility(
                true, "SOME_CODE", "no", LookupStatus.FOUND, BlockVisibility.PUBLIC,
                BlockLifecycleState.ACTIVE, 3L, true, SettlementPrecedence.NOT_APPLICABLE));
        assertThrows(IllegalArgumentException.class, () -> new TransferEligibility(
                false, null, null, LookupStatus.NOT_FOUND, null, null, -1L, true,
                SettlementPrecedence.NOT_APPLICABLE));
        assertThrows(IllegalArgumentException.class, () -> new TransferEligibility(
                true, null, null, LookupStatus.NOT_FOUND, null, null, -1L, true,
                SettlementPrecedence.NOT_APPLICABLE));
        assertEquals(SettlementPrecedence.PRE_SETTLEMENT_CANCEL_OR_REFUND,
                SettlementPrecedence.valueOf("PRE_SETTLEMENT_CANCEL_OR_REFUND"));
        assertEquals(SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER,
                SettlementPrecedence.valueOf("POST_SETTLEMENT_DELIVER_TO_BUYER"));
        assertEquals(SettlementPrecedence.NOT_APPLICABLE,
                SettlementPrecedence.valueOf("NOT_APPLICABLE"));
    }

    @Test
    void serviceFakeHonoursStateSeparationAndProjection() {
        FakeService service = new FakeService();
        assertEquals(24, CustomBlockService.MAX_CATALOG_PAGE_SIZE);

        // Owner/management lookup can see the private summary...
        BlockLookupResult<CustomBlockSummary> priv = service.lookupByBlockDefId("private_block");
        assertTrue(priv.isFound());
        assertEquals(BlockVisibility.PRIVATE, priv.requireFoundValue().visibility());

        // ...but the public projection cannot.
        BlockLookupResult<PublicCatalogBlockView> privPub = service.lookupPublicCatalogBlock("private_block");
        assertEquals(LookupStatus.NOT_FOUND, privPub.status());
        assertFalse(privPub.isFound());
        assertEquals(null, privPub.value());

        assertTrue(service.lookupPublicCatalogBlock("public_block").isFound());
        assertEquals(LookupStatus.UNLOADED, service.lookupPublicCatalogBlock("unloaded_block").status());
        assertTrue(service.lookupPublicCatalogBlock("unloaded_block").isFailClosedRequired());
        assertEquals(LookupStatus.UNKNOWN, service.lookupPublicCatalogBlock("unknown_block").status());
        assertEquals(LookupStatus.DELETED_TOMBSTONE, service.lookupPublicCatalogBlock("tomb_block").status());
        // A FOUND summary whose lifecycle is a tombstone is DELETED_TOMBSTONE to the public
        // projection (fail-closed), while the management lookup still sees the summary.
        assertTrue(service.lookupByBlockDefId("found_tomb_block").isFound());
        assertEquals(LookupStatus.DELETED_TOMBSTONE,
                service.lookupPublicCatalogBlock("found_tomb_block").status());
        assertTrue(service.lookupPublicCatalogBlock("found_tomb_block").isFailClosedRequired());
        assertEquals(LookupStatus.NOT_FOUND, service.lookupPublicCatalogBlock("missing_block").status());

        List<PublicCatalogBlockView> page = service.listPublicCatalogPage(0, 24);
        List<String> ids = page.stream().map(PublicCatalogBlockView::blockDefId).toList();
        assertEquals(List.of("also_public", "public_block"), ids);
        assertThrows(IllegalArgumentException.class, () -> service.listPublicCatalogPage(0, 25));
        assertThrows(IllegalArgumentException.class, () -> service.listPublicCatalogPage(0, 0));
        assertTrue(service.listPublicCatalogPage(99, 24).isEmpty());
    }

    @Test
    void serviceAdvisoryEligibilityAndRecheck() {
        FakeService service = new FakeService();

        TransferEligibility ok = service.evaluateTransferEligibility(
                new TransferQuery("public_block", 3L, ACTOR, OTHER, "order-1", TransferAction.BUY));
        assertTrue(ok.advisoryAllowed());
        assertTrue(ok.recheckRequiredAtCommit());
        assertEquals(3L, ok.observedRevision());
        assertEquals(BlockVisibility.PUBLIC, ok.effectiveVisibility());
        assertEquals(SettlementPrecedence.NOT_APPLICABLE, ok.settlementPrecedence());

        // Alias delegates to the same advisory evaluation.
        assertTrue(service.checkTransferEligibility(
                new TransferQuery("public_block", 3L, ACTOR, OTHER, "order-1", TransferAction.BUY))
                .advisoryAllowed());

        TransferEligibility notPublic = service.evaluateTransferEligibility(
                new TransferQuery("private_block", 1L, ACTOR, OTHER, "order-2", TransferAction.BUY));
        assertFalse(notPublic.advisoryAllowed());
        assertEquals("NOT_PUBLIC", notPublic.rejectCode());
        assertEquals(BlockVisibility.PRIVATE, notPublic.effectiveVisibility());
        assertEquals(SettlementPrecedence.PRE_SETTLEMENT_CANCEL_OR_REFUND, notPublic.settlementPrecedence());
        assertTrue(notPublic.recheckRequiredAtCommit());

        // Non-public blocks: SELL / TRANSFER_OWNERSHIP are also PUBLIC-required, and their
        // rejection is still pre-settlement (cancel/refund)...
        for (TransferAction action : new TransferAction[] {
            TransferAction.LIST, TransferAction.SELL, TransferAction.TRANSFER_OWNERSHIP
        }) {
            TransferEligibility rejected = service.evaluateTransferEligibility(
                    new TransferQuery("private_block", 1L, ACTOR, OTHER, "order-p", action));
            assertFalse(rejected.advisoryAllowed(), String.valueOf(action));
            assertEquals("NOT_PUBLIC", rejected.rejectCode(), String.valueOf(action));
            assertEquals(SettlementPrecedence.PRE_SETTLEMENT_CANCEL_OR_REFUND,
                    rejected.settlementPrecedence(), String.valueOf(action));
        }
        // ...while DELIVER / RECEIVE after settlement must deliver to the buyer.
        for (TransferAction action : new TransferAction[] {
            TransferAction.DELIVER, TransferAction.RECEIVE
        }) {
            TransferEligibility rejected = service.evaluateTransferEligibility(
                    new TransferQuery("private_block", 1L, ACTOR, OTHER, "order-p", action));
            assertFalse(rejected.advisoryAllowed(), String.valueOf(action));
            assertEquals("NOT_PUBLIC", rejected.rejectCode(), String.valueOf(action));
            assertEquals(SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER,
                    rejected.settlementPrecedence(), String.valueOf(action));
            assertTrue(rejected.recheckRequiredAtCommit());
        }
        // DELIST is the only action allowed against a private block.
        TransferEligibility delist = service.evaluateTransferEligibility(
                new TransferQuery("private_block", 1L, ACTOR, null, null, TransferAction.DELIST));
        assertTrue(delist.advisoryAllowed());
        assertEquals(BlockVisibility.PRIVATE, delist.effectiveVisibility());
        // Public blocks pass SELL / TRANSFER_OWNERSHIP too.
        assertTrue(service.evaluateTransferEligibility(
                new TransferQuery("public_block", 3L, ACTOR, OTHER, "order-s", TransferAction.SELL))
                .advisoryAllowed());
        assertTrue(service.evaluateTransferEligibility(
                new TransferQuery("public_block", 3L, ACTOR, OTHER, "order-t", TransferAction.TRANSFER_OWNERSHIP))
                .advisoryAllowed());

        // Privatised + revision advanced at the same time: visibility wins over the revision
        // conflict for every PUBLIC-required action (observed revision is 1, query expects 99).
        TransferEligibility privDeliver = service.evaluateTransferEligibility(
                new TransferQuery("private_block", 99L, ACTOR, OTHER, "order-x", TransferAction.DELIVER));
        assertEquals("NOT_PUBLIC", privDeliver.rejectCode());
        assertEquals(SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER, privDeliver.settlementPrecedence());
        TransferEligibility privReceive = service.evaluateTransferEligibility(
                new TransferQuery("private_block", 99L, ACTOR, OTHER, "order-x", TransferAction.RECEIVE));
        assertEquals("NOT_PUBLIC", privReceive.rejectCode());
        assertEquals(SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER, privReceive.settlementPrecedence());
        TransferEligibility privBuy = service.evaluateTransferEligibility(
                new TransferQuery("private_block", 99L, ACTOR, OTHER, "order-x", TransferAction.BUY));
        assertEquals("NOT_PUBLIC", privBuy.rejectCode());
        assertEquals(SettlementPrecedence.PRE_SETTLEMENT_CANCEL_OR_REFUND, privBuy.settlementPrecedence());
        // DELIST is exempt from the public check, so it still surfaces the revision conflict.
        TransferEligibility privDelist = service.evaluateTransferEligibility(
                new TransferQuery("private_block", 99L, ACTOR, null, null, TransferAction.DELIST));
        assertEquals("TRANSFER_REVISION_CONFLICT", privDelist.rejectCode());
        assertEquals(1L, privDelist.observedRevision());

        TransferEligibility conflict = service.evaluateTransferEligibility(
                new TransferQuery("public_block", 2L, ACTOR, OTHER, "order-3", TransferAction.BUY));
        assertEquals("TRANSFER_REVISION_CONFLICT", conflict.rejectCode());
        assertEquals(3L, conflict.observedRevision());
        assertEquals(SettlementPrecedence.PRE_SETTLEMENT_CANCEL_OR_REFUND, conflict.settlementPrecedence());

        // PUBLIC maintained, revision-only mismatch: precedence follows the action exactly
        // like the NOT_PUBLIC branch (DELIVER/RECEIVE post-settlement, DELIST not applicable).
        TransferEligibility conflictDeliver = service.evaluateTransferEligibility(
                new TransferQuery("public_block", 99L, ACTOR, OTHER, "order-r", TransferAction.DELIVER));
        assertEquals("TRANSFER_REVISION_CONFLICT", conflictDeliver.rejectCode());
        assertEquals(SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER,
                conflictDeliver.settlementPrecedence());
        TransferEligibility conflictReceive = service.evaluateTransferEligibility(
                new TransferQuery("public_block", 99L, ACTOR, OTHER, "order-r", TransferAction.RECEIVE));
        assertEquals("TRANSFER_REVISION_CONFLICT", conflictReceive.rejectCode());
        assertEquals(SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER,
                conflictReceive.settlementPrecedence());
        TransferEligibility conflictBuy = service.evaluateTransferEligibility(
                new TransferQuery("public_block", 99L, ACTOR, OTHER, "order-r", TransferAction.BUY));
        assertEquals("TRANSFER_REVISION_CONFLICT", conflictBuy.rejectCode());
        assertEquals(SettlementPrecedence.PRE_SETTLEMENT_CANCEL_OR_REFUND,
                conflictBuy.settlementPrecedence());
        TransferEligibility conflictDelist = service.evaluateTransferEligibility(
                new TransferQuery("public_block", 99L, ACTOR, null, null, TransferAction.DELIST));
        assertEquals("TRANSFER_REVISION_CONFLICT", conflictDelist.rejectCode());
        assertEquals(SettlementPrecedence.NOT_APPLICABLE, conflictDelist.settlementPrecedence());
        assertEquals(3L, conflictDelist.observedRevision());

        // FOUND summary with a tombstone lifecycle fails closed in transfer evaluation too.
        TransferEligibility foundTomb = service.evaluateTransferEligibility(
                new TransferQuery("found_tomb_block", 2L, ACTOR, OTHER, "order-tomb", TransferAction.BUY));
        assertFalse(foundTomb.advisoryAllowed());
        assertEquals("BLOCK_TOMBSTONE", foundTomb.rejectCode());
        assertEquals(LookupStatus.FOUND, foundTomb.lookupStatus());
        assertEquals(BlockLifecycleState.DELETED_TOMBSTONE, foundTomb.lifecycleState());

        assertEquals("BLOCK_UNLOADED", service.evaluateTransferEligibility(
                new TransferQuery("unloaded_block", 1L, ACTOR, OTHER, "o", TransferAction.BUY)).rejectCode());
        assertEquals("BLOCK_UNKNOWN_STATE", service.evaluateTransferEligibility(
                new TransferQuery("unknown_block", 1L, ACTOR, OTHER, "o", TransferAction.BUY)).rejectCode());
        assertEquals("BLOCK_TOMBSTONE", service.evaluateTransferEligibility(
                new TransferQuery("tomb_block", 2L, ACTOR, OTHER, "o", TransferAction.BUY)).rejectCode());
        assertEquals("BLOCK_NOT_FOUND", service.evaluateTransferEligibility(
                new TransferQuery("missing_block", 1L, ACTOR, OTHER, "o", TransferAction.BUY)).rejectCode());
        assertEquals(LookupStatus.DELETED_TOMBSTONE, service.evaluateTransferEligibility(
                new TransferQuery("tomb_block", 2L, ACTOR, OTHER, "o", TransferAction.BUY)).lookupStatus());
    }

    @Test
    void spiIsPureJava() {
        List<Class<?>> spiClasses = List.of(
                LookupStatus.class,
                BlockLookupResult.class,
                CustomBlockSummary.class,
                PublicCatalogBlockView.class,
                PlacedBlockSnapshot.class,
                TransferAction.class,
                TransferQuery.class,
                SettlementPrecedence.class,
                TransferEligibility.class,
                CustomBlockService.class);
        assertEquals(10, spiClasses.size());
        for (Class<?> clazz : spiClasses) {
            assertTrue(clazz.getPackageName().startsWith("dev.fugu.api.blocks"), clazz.getName());
            assertPureJavaTypes(clazz);
        }
    }

    /** No Bukkit/Paper/Minecraft/Fabric type may appear in fields, generics, methods or ctors. */
    private static void assertPureJavaTypes(Class<?> clazz) {
        List<String> typeNames = new ArrayList<>();
        typeNames.add(clazz.getSuperclass() == null ? "" : clazz.getSuperclass().getName());
        for (Class<?> iface : clazz.getInterfaces()) {
            typeNames.add(iface.getName());
        }
        for (Field field : clazz.getDeclaredFields()) {
            typeNames.add(field.getType().getName());
            typeNames.add(field.getGenericType().getTypeName());
        }
        for (java.lang.reflect.Method method : clazz.getDeclaredMethods()) {
            typeNames.add(method.getReturnType().getName());
            typeNames.add(method.getGenericReturnType().getTypeName());
            for (Class<?> param : method.getParameterTypes()) {
                typeNames.add(param.getName());
            }
            for (java.lang.reflect.Type param : method.getGenericParameterTypes()) {
                typeNames.add(param.getTypeName());
            }
        }
        for (java.lang.reflect.Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            for (Class<?> param : ctor.getParameterTypes()) {
                typeNames.add(param.getName());
            }
            for (java.lang.reflect.Type param : ctor.getGenericParameterTypes()) {
                typeNames.add(param.getTypeName());
            }
        }
        for (java.lang.reflect.RecordComponent component : recordComponentsOf(clazz)) {
            typeNames.add(component.getType().getName());
            typeNames.add(component.getGenericType().getTypeName());
        }
        for (String typeName : typeNames) {
            String lower = typeName.toLowerCase(java.util.Locale.ROOT);
            assertFalse(lower.contains("bukkit"), clazz.getName() + " -> " + typeName);
            assertFalse(lower.contains("papermc"), clazz.getName() + " -> " + typeName);
            assertFalse(lower.contains("paper"), clazz.getName() + " -> " + typeName);
            assertFalse(lower.contains("minecraft"), clazz.getName() + " -> " + typeName);
            assertFalse(lower.contains("fabric"), clazz.getName() + " -> " + typeName);
        }
    }

    private static java.lang.reflect.RecordComponent[] recordComponentsOf(Class<?> clazz) {
        return clazz.isRecord() ? clazz.getRecordComponents() : new java.lang.reflect.RecordComponent[0];
    }
}
