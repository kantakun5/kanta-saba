package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.money.Money;
import org.junit.jupiter.api.Test;

class CustomBlockContractTest {

    @Test
    void currencyAndPdcConstants() {
        assertEquals("fugu_coin", CustomBlockContract.CURRENCY_ID.value());
        assertEquals(2, CustomBlockContract.CURRENCY_SCALE);
        assertEquals(100L, CustomBlockContract.MINOR_PER_COIN);
        assertEquals("fugu_blocks:block_def_id", CustomBlockContract.PDC_BLOCK_DEF_ID);
        assertEquals("fugu_blocks:block_rev", CustomBlockContract.PDC_BLOCK_REV);
        assertEquals("fugu_blocks:creator_uuid", CustomBlockContract.PDC_CREATOR_UUID);
        assertEquals("fugu_blocks:chunk_palette_v1", CustomBlockContract.PDC_CHUNK_PALETTE_V1);
        assertEquals("fugu_blocks:chunk_gen", CustomBlockContract.PDC_CHUNK_GEN);
    }

    @Test
    void registrationFeeIsCappedNotDoubled() {
        assertEquals(150_000L, CustomBlockContract.REGISTER_FEE_16_MINOR);
        assertEquals(250_000L, CustomBlockContract.REGISTER_FEE_32_MINOR);
        assertEquals(350_000L, CustomBlockContract.REGISTER_FEE_64_OR_SCRIPT_MINOR);
        assertEquals(150_000L, CustomBlockContract.registrationFeeMinor(BlockResolution.R16, false));
        assertEquals(250_000L, CustomBlockContract.registrationFeeMinor(BlockResolution.R32, false));
        assertEquals(350_000L, CustomBlockContract.registrationFeeMinor(BlockResolution.R64, false));
        assertEquals(350_000L, CustomBlockContract.registrationFeeMinor(BlockResolution.R16, true));
        // 64x64 + script still pays the single cap, never double.
        assertEquals(350_000L, CustomBlockContract.registrationFeeMinor(BlockResolution.R64, true));
        assertThrows(NullPointerException.class,
                () -> CustomBlockContract.registrationFeeMinor(null, false));
    }

    @Test
    void priceConstantsAndTaxSeparation() {
        assertEquals(16, CustomBlockContract.REGISTER_INITIAL_GRANT_COUNT);
        assertEquals(64, CustomBlockContract.MASS_PRODUCE_COUNT);
        assertEquals(10_000L, CustomBlockContract.MASS_PRODUCE_FEE_MINOR);
        assertEquals(20_000L, CustomBlockContract.DEFAULT_PUBLIC_STACK_PRICE_MINOR);
        assertEquals(10_000_000_000L, CustomBlockContract.MAX_PUBLIC_STACK_PRICE_MINOR);
        assertEquals(0, CustomBlockContract.PUBLIC_CATALOG_TAX_BPS);
    }

    @Test
    void coinConversionExactAndOverflow() {
        assertEquals(150_000L, CustomBlockContract.coinsToMinorExact(1500L));
        assertEquals(0L, CustomBlockContract.coinsToMinorExact(0L));
        assertEquals(10_000L, CustomBlockContract.coinsToMinorExact(100L));
        assertThrows(IllegalArgumentException.class, () -> CustomBlockContract.coinsToMinorExact(-1L));
        assertThrows(ArithmeticException.class,
                () -> CustomBlockContract.coinsToMinorExact(Long.MAX_VALUE));
        Money money = CustomBlockContract.minorToMoney(20_000L);
        assertEquals(CustomBlockContract.CURRENCY_ID, money.currencyId());
        assertEquals(20_000L, money.amountMinor());
        assertThrows(IllegalArgumentException.class, () -> CustomBlockContract.minorToMoney(-1L));
        assertEquals(1500L, CustomBlockContract.minorToCoinsExact(150_000L));
        assertThrows(IllegalArgumentException.class, () -> CustomBlockContract.minorToCoinsExact(150_001L));
        assertThrows(IllegalArgumentException.class, () -> CustomBlockContract.minorToCoinsExact(-100L));
    }

    @Test
    void publicPriceValidation() {
        assertEquals(0L, CustomBlockContract.validatePublicStackPriceMinor(0L));
        assertEquals(20_000L, CustomBlockContract.validatePublicStackPriceMinor(20_000L));
        assertEquals(10_000_000_000L,
                CustomBlockContract.validatePublicStackPriceMinor(10_000_000_000L));
        assertThrows(IllegalArgumentException.class,
                () -> CustomBlockContract.validatePublicStackPriceMinor(-1L));
        assertThrows(IllegalArgumentException.class,
                () -> CustomBlockContract.validatePublicStackPriceMinor(10_000_000_001L));
        assertTrue(CustomBlockContract.isValidPublicStackPriceMinor(0L));
        assertFalse(CustomBlockContract.isValidPublicStackPriceMinor(-5L));
        assertFalse(CustomBlockContract.isValidPublicStackPriceMinor(10_000_000_001L));
    }

    @Test
    void finiteBudgetsAreSeparated() {
        assertEquals(65_536, CustomBlockContract.MAX_PNG_BYTES);
        assertEquals(512, CustomBlockContract.MAX_BLOCKS_PER_CHUNK);
        assertEquals(16, CustomBlockContract.MAX_PERIODIC_SCRIPTS_PER_CHUNK);
        assertEquals(64, CustomBlockContract.MAX_GLOBAL_TRIGGERS_PER_TICK);
        assertEquals(32, CustomBlockContract.MAX_SCRIPT_NODES);
        assertEquals(256, CustomBlockContract.MAX_SCRIPT_STEPS);
        assertEquals(3, CustomBlockContract.MAX_SCRIPT_CHAIN_DEPTH);
        assertEquals(10, CustomBlockContract.MIN_PERIODIC_INTERVAL_TICKS);
        assertEquals(3, CustomBlockContract.MAX_DRAFTS_PER_PLAYER);
        assertEquals(6_000L, CustomBlockContract.DRAFT_COOLDOWN_MS);
        assertEquals(86_400L, CustomBlockContract.DRAFT_TTL_SECONDS);
        // Worker: hold-limit (3 drafts) must not be conflated with in-flight/concurrency caps.
        assertEquals(2, CustomBlockContract.WORKER_MAX_CONCURRENT_INFERENCE);
        assertEquals(8, CustomBlockContract.WORKER_MAX_CONCURRENT_RASTER);
        assertEquals(32, CustomBlockContract.WORKER_MAX_QUEUE_DEPTH);
        assertEquals(1, CustomBlockContract.WORKER_MAX_IN_FLIGHT_PER_PLAYER);
        assertEquals(524_288, CustomBlockContract.WORKER_MAX_REQUEST_BODY_BYTES);
        assertEquals(250_000L, CustomBlockContract.WORKER_INFERENCE_TIMEOUT_MS);
        assertEquals(270_000L, CustomBlockContract.WORKER_TOTAL_DEADLINE_MS);
        assertEquals(300_000L, CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS);
        assertEquals(128, CustomBlockContract.WORKER_IDEMPOTENCY_CACHE_MAX_ENTRIES);
        assertEquals(300L, CustomBlockContract.WORKER_IDEMPOTENCY_TTL_SECONDS);
        assertEquals(16L * 1024 * 1024, CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES);
        assertEquals(1024L * 1024 * 1024, CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES);
        assertEquals(256L * 1024 * 1024, CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES);
        assertEquals(32, CustomBlockContract.GATEWAY_DRAFT_MAX_REVISIONS);
        assertEquals(64, CustomBlockContract.GATEWAY_MAX_TEMP_FILES);
        assertEquals(60L, CustomBlockContract.GATEWAY_SWEEP_INTERVAL_SECONDS);
        assertEquals(512, CustomBlockContract.GATEWAY_SWEEP_BATCH_LIMIT);
        assertEquals(64, CustomBlockContract.GATEWAY_MAX_CONCURRENT_READS_GLOBAL);
        assertEquals(8, CustomBlockContract.GATEWAY_MAX_CONCURRENT_READS_PER_SUBJECT);
        assertEquals(64L * 1024 * 1024, CustomBlockContract.CLIENT_GPU_CACHE_MAX_BYTES);
    }

    @Test
    void strictValidators() {
        assertTrue(CustomBlockContract.isValidSha256("a".repeat(64)));
        assertTrue(CustomBlockContract.isValidSha256("0123456789abcdef".repeat(4)));
        assertFalse(CustomBlockContract.isValidSha256("A".repeat(64)));
        assertFalse(CustomBlockContract.isValidSha256("a".repeat(63)));
        assertFalse(CustomBlockContract.isValidSha256("g".repeat(64)));
        assertFalse(CustomBlockContract.isValidSha256(null));

        assertTrue(CustomBlockContract.isValidCanonicalUuid("11111111-1111-1111-1111-111111111111"));
        assertTrue(CustomBlockContract.isValidCanonicalUuid("01234567-89ab-cdef-0123-456789abcdef"));
        assertFalse(CustomBlockContract.isValidCanonicalUuid("11111111-1111-1111-1111-11111111111A"));
        assertFalse(CustomBlockContract.isValidCanonicalUuid("11111111111111111111111111111111"));
        assertFalse(CustomBlockContract.isValidCanonicalUuid(null));

        assertTrue(CustomBlockContract.isValidBlockDefId("abc"));
        assertTrue(CustomBlockContract.isValidBlockDefId("my_block-1"));
        assertTrue(CustomBlockContract.isValidBlockDefId("a".repeat(48)));
        assertFalse(CustomBlockContract.isValidBlockDefId("ab"));
        assertFalse(CustomBlockContract.isValidBlockDefId("a".repeat(49)));
        assertFalse(CustomBlockContract.isValidBlockDefId("MyBlock"));
        assertFalse(CustomBlockContract.isValidBlockDefId("my/block"));
        assertFalse(CustomBlockContract.isValidBlockDefId(null));
    }

    @Test
    void domainEnumsAndPhysics() {
        assertEquals(0, BlockFace6.UP.index());
        assertEquals(1, BlockFace6.DOWN.index());
        assertEquals(2, BlockFace6.NORTH.index());
        assertEquals(3, BlockFace6.SOUTH.index());
        assertEquals(4, BlockFace6.EAST.index());
        assertEquals(5, BlockFace6.WEST.index());
        assertEquals(BlockFace6.NORTH, BlockFace6.fromIndex(2));
        assertThrows(IllegalArgumentException.class, () -> BlockFace6.fromIndex(6));
        assertThrows(IllegalArgumentException.class, () -> BlockFace6.fromWireName("UPPER"));
        assertEquals(6, BlockFace6.stripOrder().length);

        assertEquals(16, BlockResolution.R16.edge());
        assertEquals(32, BlockResolution.R32.edge());
        assertEquals(64, BlockResolution.R64.edge());
        assertEquals(BlockResolution.R32, BlockResolution.fromEdge(32));
        assertThrows(IllegalArgumentException.class, () -> BlockResolution.fromEdge(24));

        BlockPhysicsSpec spec = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 15, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.HARD, BlockBlastTier.STRONG, BlockPistonPolicy.MOVABLE);
        assertTrue(spec.matchesExactly(spec));
        assertFalse(spec.matchesExactly(null));
        assertThrows(IllegalArgumentException.class, () -> new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 16, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.HARD, BlockBlastTier.STRONG, BlockPistonPolicy.MOVABLE));
        assertThrows(IllegalArgumentException.class, () -> new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, -1, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.HARD, BlockBlastTier.STRONG, BlockPistonPolicy.MOVABLE));

        FaceRect rect = new FaceRect(BlockFace6.UP, 0, 0, 15, 15);
        rect.validateFor(BlockResolution.R16);
        assertEquals(16, rect.width());
        assertThrows(IllegalArgumentException.class,
                () -> new FaceRect(BlockFace6.UP, 0, 0, 16, 0).validateFor(BlockResolution.R16));
        assertFalse(new FaceRect(BlockFace6.UP, 0, 0, 16, 0).isValidFor(BlockResolution.R16));
    }

    @Test
    void modelConstants() {
        assertEquals(16, CustomBlockContract.MODEL_UNITS_PER_CELL);
        assertEquals(1, CustomBlockContract.MIN_MODEL_FOOTPRINT_CELLS);
        assertEquals(16, CustomBlockContract.MAX_MODEL_FOOTPRINT_CELLS);
        assertEquals(8, CustomBlockContract.MAX_MODEL_HEIGHT_CELLS);
        assertEquals(128, CustomBlockContract.MAX_MODEL_HEIGHT_CELLS * CustomBlockContract.MODEL_UNITS_PER_CELL);
        assertEquals(3, CustomBlockContract.MIN_MODEL_VERTICES);
        assertEquals(1024, CustomBlockContract.MAX_MODEL_VERTICES);
        assertEquals(1, CustomBlockContract.MIN_MODEL_POLYGONS);
        assertEquals(2048, CustomBlockContract.MAX_MODEL_POLYGONS);
        assertEquals(1, CustomBlockContract.MIN_MODEL_MATERIALS);
        assertEquals(32, CustomBlockContract.MAX_MODEL_MATERIALS);
        assertEquals(32, CustomBlockContract.MAX_MODEL_TEXTURE_OPS_PER_MATERIAL);
        assertEquals(200_000, CustomBlockContract.MAX_MODEL_JSON_CHARS);
        // B-268 model effects / catalog bounds.
        assertEquals(64, CustomBlockContract.MAX_MODEL_EFFECTS);
        assertEquals(32, CustomBlockContract.MAX_MODEL_CATALOG_ITEMS);
        assertEquals(255, CustomBlockContract.MAX_MODEL_EMISSIVE);
        assertEquals(64, CustomBlockContract.MAX_MODEL_EFFECT_RADIUS);
        assertEquals(1, CustomBlockContract.MIN_MODEL_EFFECT_RADIUS);
        assertEquals(32, CustomBlockContract.MAX_MODEL_PARTICLE_COUNT);
        assertEquals(1, CustomBlockContract.MIN_MODEL_PARTICLE_COUNT);
        assertEquals(32, CustomBlockContract.MAX_MODEL_PARTICLE_SPREAD);
        assertEquals(2, CustomBlockContract.MIN_MODEL_EFFECT_PERIOD_TICKS);
        assertEquals(200, CustomBlockContract.MAX_MODEL_EFFECT_PERIOD_TICKS);
        assertEquals(1, CustomBlockContract.MIN_MODEL_DUTY_PERCENT);
        assertEquals(99, CustomBlockContract.MAX_MODEL_DUTY_PERCENT);
        assertEquals(96, CustomBlockContract.MAX_MODEL_ITEM_ID_CHARS);
    }

    @Test
    void errorCodeTable() {
        assertEquals(413, CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED.httpStatus());
        assertEquals(429, CustomBlockErrorCode.WORKER_BUSY.httpStatus());
        assertEquals(507, CustomBlockErrorCode.STORAGE_QUOTA_EXCEEDED.httpStatus());
        assertEquals(422, CustomBlockErrorCode.MODEL_AST_INVALID.httpStatus());
        assertEquals(422, CustomBlockErrorCode.MODEL_HASH_MISMATCH.httpStatus());
        assertEquals(422, CustomBlockErrorCode.PNG_DIMENSION_INVALID.httpStatus());
        assertEquals(422, CustomBlockErrorCode.PNG_CORRUPT.httpStatus());
        assertEquals(422, CustomBlockErrorCode.PNG_HASH_MISMATCH.httpStatus());
        for (String name : new String[] {
            "INVALID_ARGUMENT", "UNSUPPORTED_PHYSICS", "MODEL_AST_INVALID", "MODEL_HASH_MISMATCH",
            "SCRIPT_INVALID",
            "BLOCK_TOMBSTONE", "BLOCK_UNLOADED", "BLOCK_UNKNOWN_STATE", "NOT_PUBLIC",
            "TRANSFER_REVISION_CONFLICT", "WIRE_FRAME_TOO_LARGE", "WIRE_UNKNOWN_KEY",
            "WIRE_RESYNC_REQUIRED", "DRAFT_LIMIT_EXCEEDED", "TIMEOUT", "BODY_TOO_LARGE"
        }) {
            assertEquals(name, CustomBlockErrorCode.valueOf(name).name());
        }
    }
}
