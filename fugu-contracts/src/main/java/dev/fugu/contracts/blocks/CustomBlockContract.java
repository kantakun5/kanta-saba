package dev.fugu.contracts.blocks;

import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.money.Money;
import java.util.Objects;

/**
 * Single source of truth for Block Studio names, prices and finite budgets (B-233a Lane A1).
 * Pure Java: no Bukkit/Paper types. PDC key strings are the values the Paper lane must use when
 * it creates its {@code NamespacedKey}s in Wave 2.
 */
public final class CustomBlockContract {
    private CustomBlockContract() {}

    // ----- PDC keys (stored values; see Wave 2 for NamespacedKey construction) -----
    public static final String PDC_BLOCK_DEF_ID = "fugu_blocks:block_def_id";
    public static final String PDC_BLOCK_REV = "fugu_blocks:block_rev";
    public static final String PDC_CREATOR_UUID = "fugu_blocks:creator_uuid";
    public static final String PDC_CHUNK_PALETTE_V1 = "fugu_blocks:chunk_palette_v1";
    public static final String PDC_CHUNK_GEN = "fugu_blocks:chunk_gen";

    // ----- Currency (APR-01) -----
    public static final CurrencyId CURRENCY_ID = new CurrencyId("fugu_coin");
    public static final int CURRENCY_SCALE = 2;
    public static final long MINOR_PER_COIN = 100L;

    // ----- Prices, all in minor units (APR-03/04/05) -----
    public static final long REGISTER_FEE_16_MINOR = 150_000L;
    public static final long REGISTER_FEE_32_MINOR = 250_000L;
    /** 64x64 or scripted; also the hard cap when both conditions apply (no double charge). */
    public static final long REGISTER_FEE_64_OR_SCRIPT_MINOR = 350_000L;
    public static final int REGISTER_INITIAL_GRANT_COUNT = 16;
    public static final int MASS_PRODUCE_COUNT = 64;
    public static final long MASS_PRODUCE_FEE_MINOR = 10_000L;
    public static final long DEFAULT_PUBLIC_STACK_PRICE_MINOR = 20_000L;
    public static final long MAX_PUBLIC_STACK_PRICE_MINOR = 10_000_000_000L;
    /** Public-catalog sales tax: 0 bps (0%). Kept separate from AH 5% / sign-shop 2% / auction 2% / trade 0%. */
    public static final int PUBLIC_CATALOG_TAX_BPS = 0;

    // ----- Finite budgets (design memo section 2.2; every item is an independent cap) -----
    // World placement / script runtime
    public static final int MAX_PNG_BYTES = 65_536;
    public static final int MAX_BLOCKS_PER_CHUNK = 512;
    public static final int MAX_PERIODIC_SCRIPTS_PER_CHUNK = 16;
    public static final int MAX_GLOBAL_TRIGGERS_PER_TICK = 64;
    public static final int MAX_SCRIPT_NODES = 32;
    public static final int MAX_SCRIPT_STEPS = 256;
    public static final int MAX_SCRIPT_CHAIN_DEPTH = 3;
    public static final int MIN_PERIODIC_INTERVAL_TICKS = 10;
    // Drafts
    public static final int MAX_DRAFTS_PER_PLAYER = 3;
    public static final long DRAFT_COOLDOWN_MS = 6_000L;
    public static final long DRAFT_TTL_SECONDS = 86_400L;
    // Worker execution
    public static final int WORKER_MAX_CONCURRENT_INFERENCE = 2;
    public static final int WORKER_MAX_CONCURRENT_RASTER = 8;
    public static final int WORKER_MAX_QUEUE_DEPTH = 32;
    public static final int WORKER_MAX_IN_FLIGHT_PER_PLAYER = 1;
    public static final int WORKER_MAX_REQUEST_BODY_BYTES = 524_288;
    /**
     * Worker timeout envelopes (B-267; B-268e): the xhigh effort upper bounds
     * ({@link BlockGenEffort#XHIGH}). Lower efforts use their own profile values in
     * {@link BlockGenEffort}; these constants are the envelope caps.
     */
    public static final long WORKER_INFERENCE_TIMEOUT_MS = 370_000L;
    public static final long WORKER_TOTAL_DEADLINE_MS = 390_000L;
    /** Worker HTTP client cap (B-268e): xhigh request deadline 400s + 20s headroom. */
    public static final long WORKER_CLIENT_HTTP_TIMEOUT_MS = 420_000L;
    public static final int WORKER_IDEMPOTENCY_CACHE_MAX_ENTRIES = 128;
    public static final long WORKER_IDEMPOTENCY_TTL_SECONDS = 300L;
    // Gateway storage / sweep / reads
    public static final long GATEWAY_MEMORY_LRU_MAX_BYTES = 16L * 1024 * 1024;
    public static final long GATEWAY_WORLD_DISK_MAX_BYTES = 1024L * 1024 * 1024;
    public static final long GATEWAY_DRAFT_DISK_MAX_BYTES = 256L * 1024 * 1024;
    public static final int GATEWAY_DRAFT_MAX_REVISIONS = 32;
    public static final int GATEWAY_MAX_TEMP_FILES = 64;
    public static final long GATEWAY_SWEEP_INTERVAL_SECONDS = 60L;
    public static final int GATEWAY_SWEEP_BATCH_LIMIT = 512;
    public static final int GATEWAY_MAX_CONCURRENT_READS_GLOBAL = 64;
    public static final int GATEWAY_MAX_CONCURRENT_READS_PER_SUBJECT = 8;
    // Companion client
    public static final long CLIENT_GPU_CACHE_MAX_BYTES = 64L * 1024 * 1024;

    // ----- Model / texture / prompt bounds shared by AST and wire validation -----
    public static final int MODEL_UNITS_PER_CELL = 16;
    public static final int MIN_MODEL_FOOTPRINT_CELLS = 1;
    public static final int MAX_MODEL_FOOTPRINT_CELLS = 16;
    public static final int MAX_MODEL_HEIGHT_CELLS = 8;
    public static final int MIN_MODEL_VERTICES = 3;
    public static final int MAX_MODEL_VERTICES = 1024;
    public static final int MIN_MODEL_POLYGONS = 1;
    public static final int MAX_MODEL_POLYGONS = 2048;
    public static final int MIN_MODEL_MATERIALS = 1;
    public static final int MAX_MODEL_MATERIALS = 32;
    public static final int MAX_MODEL_TEXTURE_OPS_PER_MATERIAL = 32;
    public static final int MAX_MODEL_EFFECTS = 64;
    public static final int MAX_MODEL_CATALOG_ITEMS = 32;
    public static final int MAX_MODEL_EMISSIVE = 255;
    public static final int MAX_MODEL_EFFECT_RADIUS = 64;
    public static final int MIN_MODEL_EFFECT_RADIUS = 1;
    public static final int MAX_MODEL_PARTICLE_COUNT = 32;
    public static final int MIN_MODEL_PARTICLE_COUNT = 1;
    public static final int MAX_MODEL_PARTICLE_SPREAD = 32;
    public static final int MIN_MODEL_EFFECT_PERIOD_TICKS = 2;
    public static final int MAX_MODEL_EFFECT_PERIOD_TICKS = 200;
    public static final int MIN_MODEL_DUTY_PERCENT = 1;
    public static final int MAX_MODEL_DUTY_PERCENT = 99;
    public static final int MAX_MODEL_ITEM_ID_CHARS = 96;
    public static final int MAX_MODEL_JSON_CHARS = 200_000;
    public static final int MAX_PROMPT_CHARS = 240;
    public static final int MAX_DISPLAY_NAME_CHARS = 64;

    // ----- Money conversion / pricing -----

    /**
     * Coins -> minor with exact arithmetic. Negative input is rejected; overflow propagates as
     * {@link ArithmeticException} from {@link Math#multiplyExact}.
     */
    public static long coinsToMinorExact(long coins) {
        if (coins < 0) {
            throw new IllegalArgumentException("coins must be >= 0: " + coins);
        }
        return Math.multiplyExact(coins, MINOR_PER_COIN);
    }

    /** Minor -> {@link Money} in {@link #CURRENCY_ID}. Negative amounts are rejected. */
    public static Money minorToMoney(long minor) {
        if (minor < 0) {
            throw new IllegalArgumentException("minor must be >= 0: " + minor);
        }
        return new Money(CURRENCY_ID, minor);
    }

    /** Minor -> coins, requiring an exact whole-coin amount. */
    public static long minorToCoinsExact(long minor) {
        if (minor < 0) {
            throw new IllegalArgumentException("minor must be >= 0: " + minor);
        }
        if (minor % MINOR_PER_COIN != 0L) {
            throw new IllegalArgumentException("minor is not a whole coin multiple: " + minor);
        }
        return minor / MINOR_PER_COIN;
    }

    /**
     * One-time registration fee (100% sink, includes {@link #REGISTER_INITIAL_GRANT_COUNT}
     * blocks). The 64-or-script fee is a cap: scripted 64x64 blocks never pay double.
     */
    public static long registrationFeeMinor(BlockResolution resolution, boolean hasScript) {
        Objects.requireNonNull(resolution, "resolution");
        if (hasScript || resolution == BlockResolution.R64) {
            return REGISTER_FEE_64_OR_SCRIPT_MINOR;
        }
        return switch (resolution) {
            case R16 -> REGISTER_FEE_16_MINOR;
            case R32 -> REGISTER_FEE_32_MINOR;
            case R64 -> REGISTER_FEE_64_OR_SCRIPT_MINOR;
        };
    }

    /** Validates a public-stack price (0 allowed). Returns the validated value. */
    public static long validatePublicStackPriceMinor(long priceMinor) {
        if (priceMinor < 0) {
            throw new IllegalArgumentException("public stack price must be >= 0: " + priceMinor);
        }
        if (priceMinor > MAX_PUBLIC_STACK_PRICE_MINOR) {
            throw new IllegalArgumentException(
                    "public stack price exceeds cap " + MAX_PUBLIC_STACK_PRICE_MINOR + ": " + priceMinor);
        }
        return priceMinor;
    }

    public static boolean isValidPublicStackPriceMinor(long priceMinor) {
        return priceMinor >= 0 && priceMinor <= MAX_PUBLIC_STACK_PRICE_MINOR;
    }

    // ----- Strict validators -----

    /** 64 lowercase hex characters (SHA-256 hex). */
    public static boolean isValidSha256(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** Canonical lowercase UUID: 8-4-4-4-12 hex groups separated by hyphens (36 chars). */
    public static boolean isValidCanonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        for (int i = 0; i < 36; i++) {
            char c = value.charAt(i);
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (c != '-') {
                    return false;
                }
            } else {
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
                if (!hex) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Block definition id: {@code [a-z0-9_-]{3,48}}. */
    public static boolean isValidBlockDefId(String value) {
        if (value == null || value.length() < 3 || value.length() > 48) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
