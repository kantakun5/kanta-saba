package dev.fugu.blocks.order;

import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Canonical quote terms (B-233b design 3.1): all 11 fixed categories encoded as
 * one canonical UTF-8 JSON byte string. {@code terms_fingerprint =
 * SHA256(canonical bytes)}; the byte string is copied verbatim into
 * {@code block_orders.immutable_terms_json} at confirm time, so no field may be
 * added, dropped or reformatted after quote creation ({@code '|'} is forbidden
 * in every string field).
 *
 * <ol>
 *   <li>subject/role ({@code buyerUuid}, {@code sellerUuid?}, {@code actorRole})</li>
 *   <li>order kind ({@code orderKind})</li>
 *   <li>target definition ({@code targetBlockDefId}; the planned id for
 *       {@code REGISTER_PAID}, uniquely reserved by {@code uq_quote_register_def})</li>
 *   <li>definition revision/visibility/price/state fixation</li>
 *   <li>draft fixation ({@code REGISTER_PAID} only)</li>
 *   <li>texture fixation ({@code textureSha256}, {@code textureBytes}, {@code resolutionEdge})</li>
 *   <li>physics/AST/script/host fixation</li>
 *   <li>quantity ({@code 16} or {@code 64})</li>
 *   <li>amount ({@code fugu_coin}, scale {@code 2}, {@code amountMinor})</li>
 *   <li>base material ({@code MASS_PRODUCE_MATERIAL}: key + {@code 64}, else null + {@code 0})</li>
 *   <li>delivery ({@code EXPLICIT_CLAIM_ONLY}, claimant = buyer)</li>
 * </ol>
 *
 * <p>Category 7 hashes are derived from the stored JSON text
 * ({@code SHA256(physics_json)} etc.) so confirm-time re-quoting can rebuild
 * the exact same terms from the draft/definition rows alone. For
 * {@code REGISTER_PAID} the draft {@code physics_json} must therefore carry
 * {@code hostMaterialKey} and {@code baseCraftMaterialKey} string members.
 */
public record QuoteTerms(
        String buyerUuid,
        String sellerUuid,
        String actorRole,
        BlockOrderKind orderKind,
        String targetBlockDefId,
        long expectedRevision,
        int contentRev,
        String expectedVisibility,
        String expectedLifecycleState,
        long expectedPublicPriceMinor,
        String draftId,
        Long draftDisplayRev,
        Long draftProcessingGen,
        String draftDisplayName,
        String draftStatus,
        Long draftExpiresEpochSec,
        String draftAssetStatus,
        String draftAssetDeletePhase,
        String textureSha256,
        long textureBytes,
        int resolutionEdge,
        String hostMaterialKey,
        String baseCraftMaterialKey,
        String physicsCanonicalSha256,
        String textureAstSha256,
        String scriptCanonicalSha256,
        boolean hasScript,
        int quantity,
        String currencyId,
        int currencyScale,
        long amountMinor,
        String baseMaterialKey,
        int baseMaterialCount,
        String deliveryMode,
        String claimantUuid) {

    public static final String ROLE_DRAFT_OWNER = "DRAFT_OWNER";
    public static final String ROLE_CREATOR = "CREATOR";
    public static final String ROLE_BUYER = "BUYER";
    public static final String DELIVERY_EXPLICIT_CLAIM_ONLY = "EXPLICIT_CLAIM_ONLY";
    private static final Set<String> ROLES = Set.of(ROLE_DRAFT_OWNER, ROLE_CREATOR, ROLE_BUYER);

    public QuoteTerms {
        Objects.requireNonNull(buyerUuid, "buyerUuid");
        Objects.requireNonNull(actorRole, "actorRole");
        Objects.requireNonNull(orderKind, "orderKind");
        Objects.requireNonNull(targetBlockDefId, "targetBlockDefId");
        Objects.requireNonNull(expectedVisibility, "expectedVisibility");
        Objects.requireNonNull(expectedLifecycleState, "expectedLifecycleState");
        Objects.requireNonNull(textureSha256, "textureSha256");
        Objects.requireNonNull(hostMaterialKey, "hostMaterialKey");
        Objects.requireNonNull(baseCraftMaterialKey, "baseCraftMaterialKey");
        Objects.requireNonNull(physicsCanonicalSha256, "physicsCanonicalSha256");
        Objects.requireNonNull(currencyId, "currencyId");
        Objects.requireNonNull(deliveryMode, "deliveryMode");
        Objects.requireNonNull(claimantUuid, "claimantUuid");
        // NOTE: fields are assigned only after the compact body runs, so
        // validation must read the constructor parameters, not this.*.
        validateFields(buyerUuid, sellerUuid, actorRole, orderKind, targetBlockDefId,
                expectedRevision, contentRev, expectedVisibility, expectedLifecycleState,
                expectedPublicPriceMinor, draftId, draftDisplayRev, draftProcessingGen,
                draftDisplayName, draftStatus, draftExpiresEpochSec, draftAssetStatus,
                draftAssetDeletePhase, textureSha256, textureBytes, resolutionEdge,
                hostMaterialKey, baseCraftMaterialKey, physicsCanonicalSha256,
                textureAstSha256, scriptCanonicalSha256, hasScript, quantity, currencyId,
                currencyScale, amountMinor, baseMaterialKey, baseMaterialCount,
                deliveryMode, claimantUuid);
    }

    private static void validateFields(
            String buyerUuid, String sellerUuid, String actorRole, BlockOrderKind orderKind,
            String targetBlockDefId, long expectedRevision, int contentRev,
            String expectedVisibility, String expectedLifecycleState, long expectedPublicPriceMinor,
            String draftId, Long draftDisplayRev, Long draftProcessingGen, String draftDisplayName,
            String draftStatus, Long draftExpiresEpochSec, String draftAssetStatus,
            String draftAssetDeletePhase, String textureSha256, long textureBytes, int resolutionEdge,
            String hostMaterialKey, String baseCraftMaterialKey, String physicsCanonicalSha256,
            String textureAstSha256, String scriptCanonicalSha256, boolean hasScript, int quantity,
            String currencyId, int currencyScale, long amountMinor, String baseMaterialKey,
            int baseMaterialCount, String deliveryMode, String claimantUuid) {
        if (!CustomBlockContract.isValidCanonicalUuid(buyerUuid)) {
            throw new IllegalArgumentException("buyerUuid must be a canonical lowercase UUID");
        }
        if (!buyerUuid.equals(claimantUuid)) {
            throw new IllegalArgumentException("claimantUuid must equal buyerUuid (EXPLICIT_CLAIM_ONLY)");
        }
        if (sellerUuid != null && !CustomBlockContract.isValidCanonicalUuid(sellerUuid)) {
            throw new IllegalArgumentException("sellerUuid must be a canonical lowercase UUID or null");
        }
        if (!ROLES.contains(actorRole)) {
            throw new IllegalArgumentException("actorRole must be one of " + ROLES);
        }
        switch (orderKind) {
            case REGISTER_PAID -> {
                if (sellerUuid != null) {
                    throw new IllegalArgumentException("REGISTER_PAID requires sellerUuid == null");
                }
                if (!ROLE_DRAFT_OWNER.equals(actorRole)) {
                    throw new IllegalArgumentException("REGISTER_PAID requires actorRole DRAFT_OWNER");
                }
                if (amountMinor != CustomBlockContract.REGISTER_FEE_16_MINOR
                        && amountMinor != CustomBlockContract.REGISTER_FEE_32_MINOR
                        && amountMinor != CustomBlockContract.REGISTER_FEE_64_OR_SCRIPT_MINOR) {
                    throw new IllegalArgumentException("REGISTER_PAID amountMinor must be a registration fee");
                }
                if (draftId == null || draftDisplayRev == null || draftProcessingGen == null
                        || draftDisplayName == null || !"ready".equals(draftStatus)
                        || draftExpiresEpochSec == null || !"STORED".equals(draftAssetStatus)
                        || !"OPEN".equals(draftAssetDeletePhase)) {
                    throw new IllegalArgumentException("REGISTER_PAID requires full draft fixation (category 5)");
                }
                if (baseMaterialKey != null || baseMaterialCount != 0) {
                    throw new IllegalArgumentException("REGISTER_PAID requires base material null/0");
                }
            }
            case MASS_PRODUCE_COIN, MASS_PRODUCE_MATERIAL -> {
                if (sellerUuid != null) {
                    throw new IllegalArgumentException(orderKind + " requires sellerUuid == null");
                }
                if (!ROLE_CREATOR.equals(actorRole)) {
                    throw new IllegalArgumentException(orderKind + " requires actorRole CREATOR");
                }
            }
            case CATALOG_BUY_PAID, CATALOG_BUY_FREE -> {
                if (sellerUuid == null || sellerUuid.equals(buyerUuid)) {
                    throw new IllegalArgumentException(orderKind + " requires sellerUuid != buyerUuid");
                }
                if (!ROLE_BUYER.equals(actorRole)) {
                    throw new IllegalArgumentException(orderKind + " requires actorRole BUYER");
                }
            }
        }
        if (orderKind == BlockOrderKind.MASS_PRODUCE_COIN && amountMinor != CustomBlockContract.MASS_PRODUCE_FEE_MINOR) {
            throw new IllegalArgumentException("MASS_PRODUCE_COIN amountMinor must be the mass-produce fee");
        }
        if ((orderKind == BlockOrderKind.MASS_PRODUCE_MATERIAL || orderKind == BlockOrderKind.CATALOG_BUY_FREE) && amountMinor != 0L) {
            throw new IllegalArgumentException(orderKind + " requires amountMinor == 0");
        }
        if (orderKind == BlockOrderKind.CATALOG_BUY_PAID && (amountMinor < 1L
                || amountMinor > CustomBlockContract.MAX_PUBLIC_STACK_PRICE_MINOR)) {
            throw new IllegalArgumentException("CATALOG_BUY_PAID amountMinor out of range");
        }
        if (orderKind != BlockOrderKind.MASS_PRODUCE_MATERIAL && (baseMaterialKey != null || baseMaterialCount != 0)) {
            throw new IllegalArgumentException(orderKind + " requires base material null/0");
        }
        if (orderKind == BlockOrderKind.MASS_PRODUCE_MATERIAL
                && (baseMaterialKey == null || baseMaterialKey.isBlank() || baseMaterialCount != 64)) {
            throw new IllegalArgumentException("MASS_PRODUCE_MATERIAL requires base material key + 64");
        }
        if (orderKind != BlockOrderKind.REGISTER_PAID && (draftId != null || draftDisplayRev != null
                || draftProcessingGen != null || draftDisplayName != null || draftStatus != null
                || draftExpiresEpochSec != null || draftAssetStatus != null || draftAssetDeletePhase != null)) {
            throw new IllegalArgumentException(orderKind + " requires all draft fixation fields null");
        }
        if (!CustomBlockContract.isValidBlockDefId(targetBlockDefId)) {
            throw new IllegalArgumentException("targetBlockDefId must match [a-z0-9_-]{3,48}");
        }
        if (expectedRevision < 0 || contentRev != 1) {
            throw new IllegalArgumentException("expectedRevision >= 0 and contentRev == 1 required");
        }
        if (!"PRIVATE".equals(expectedVisibility) && !"PUBLIC".equals(expectedVisibility)) {
            throw new IllegalArgumentException("expectedVisibility must be PRIVATE or PUBLIC");
        }
        if (!"ACTIVE".equals(expectedLifecycleState)) {
            throw new IllegalArgumentException("expectedLifecycleState must be ACTIVE at quote time");
        }
        if (expectedPublicPriceMinor < 0
                || expectedPublicPriceMinor > CustomBlockContract.MAX_PUBLIC_STACK_PRICE_MINOR) {
            throw new IllegalArgumentException("expectedPublicPriceMinor out of range");
        }
        if (!CustomBlockContract.isValidSha256(textureSha256)
                || !CustomBlockContract.isValidSha256(physicsCanonicalSha256)) {
            throw new IllegalArgumentException("texture/physics hashes must be 64 lowercase hex");
        }
        if (textureAstSha256 != null && !CustomBlockContract.isValidSha256(textureAstSha256)) {
            throw new IllegalArgumentException("textureAstSha256 must be 64 lowercase hex or null");
        }
        if (scriptCanonicalSha256 != null && !CustomBlockContract.isValidSha256(scriptCanonicalSha256)) {
            throw new IllegalArgumentException("scriptCanonicalSha256 must be 64 lowercase hex or null");
        }
        if (hasScript != (scriptCanonicalSha256 != null)) {
            throw new IllegalArgumentException("hasScript must agree with scriptCanonicalSha256 presence");
        }
        if (textureBytes < 1 || textureBytes > CustomBlockContract.MAX_PNG_BYTES) {
            throw new IllegalArgumentException("textureBytes out of range 1.." + CustomBlockContract.MAX_PNG_BYTES);
        }
        if (resolutionEdge != 16 && resolutionEdge != 32 && resolutionEdge != 64) {
            throw new IllegalArgumentException("resolutionEdge must be 16, 32 or 64");
        }
        if (hostMaterialKey.isBlank() || baseCraftMaterialKey.isBlank()) {
            throw new IllegalArgumentException("host/base-craft material keys must not be blank");
        }
        if (quantity != orderKind.fixedQuantity()) {
            throw new IllegalArgumentException("quantity must be " + orderKind.fixedQuantity() + " for " + orderKind);
        }
        if (!"fugu_coin".equals(currencyId) || currencyScale != CustomBlockContract.CURRENCY_SCALE) {
            throw new IllegalArgumentException("currency must be fugu_coin with scale 2");
        }
        if (!DELIVERY_EXPLICIT_CLAIM_ONLY.equals(deliveryMode)) {
            throw new IllegalArgumentException("deliveryMode must be EXPLICIT_CLAIM_ONLY");
        }
        for (String value : stringFields(buyerUuid, sellerUuid, actorRole, targetBlockDefId,
                expectedVisibility, expectedLifecycleState, draftId, draftDisplayName, draftStatus,
                draftAssetStatus, draftAssetDeletePhase, textureSha256, hostMaterialKey,
                baseCraftMaterialKey, physicsCanonicalSha256, textureAstSha256,
                scriptCanonicalSha256, currencyId, baseMaterialKey, deliveryMode, claimantUuid)) {
            if (value != null && value.contains("|")) {
                throw new IllegalArgumentException("quote term string fields must not contain '|'");
            }
        }
    }

    private static String[] stringFields(
            String buyerUuid, String sellerUuid, String actorRole, String targetBlockDefId,
            String expectedVisibility, String expectedLifecycleState, String draftId,
            String draftDisplayName, String draftStatus, String draftAssetStatus,
            String draftAssetDeletePhase, String textureSha256, String hostMaterialKey,
            String baseCraftMaterialKey, String physicsCanonicalSha256, String textureAstSha256,
            String scriptCanonicalSha256, String currencyId, String baseMaterialKey,
            String deliveryMode, String claimantUuid) {
        return new String[] {buyerUuid, sellerUuid, actorRole, targetBlockDefId, expectedVisibility,
            expectedLifecycleState, draftId, draftDisplayName, draftStatus, draftAssetStatus,
            draftAssetDeletePhase, textureSha256, hostMaterialKey, baseCraftMaterialKey,
            physicsCanonicalSha256, textureAstSha256, scriptCanonicalSha256, currencyId,
            baseMaterialKey, deliveryMode, claimantUuid};
    }

    /** The canonical map behind {@link #canonicalJson()} (sorted-key encoding). */
    public Map<String, Object> toCanonicalMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("buyerUuid", buyerUuid);
        m.put("sellerUuid", sellerUuid);
        m.put("actorRole", actorRole);
        m.put("orderKind", orderKind.name());
        m.put("targetBlockDefId", targetBlockDefId);
        m.put("expectedRevision", expectedRevision);
        m.put("contentRev", (long) contentRev);
        m.put("expectedVisibility", expectedVisibility);
        m.put("expectedLifecycleState", expectedLifecycleState);
        m.put("expectedPublicPriceMinor", expectedPublicPriceMinor);
        m.put("draftId", draftId);
        m.put("draftDisplayRev", draftDisplayRev);
        m.put("draftProcessingGen", draftProcessingGen);
        m.put("draftDisplayName", draftDisplayName);
        m.put("draftStatus", draftStatus);
        m.put("draftExpiresEpochSec", draftExpiresEpochSec);
        m.put("draftAssetStatus", draftAssetStatus);
        m.put("draftAssetDeletePhase", draftAssetDeletePhase);
        m.put("textureSha256", textureSha256);
        m.put("textureBytes", textureBytes);
        m.put("resolutionEdge", (long) resolutionEdge);
        m.put("hostMaterialKey", hostMaterialKey);
        m.put("baseCraftMaterialKey", baseCraftMaterialKey);
        m.put("physicsCanonicalSha256", physicsCanonicalSha256);
        m.put("textureAstSha256", textureAstSha256);
        m.put("scriptCanonicalSha256", scriptCanonicalSha256);
        m.put("hasScript", hasScript);
        m.put("quantity", (long) quantity);
        m.put("currencyId", currencyId);
        m.put("currencyScale", (long) currencyScale);
        m.put("amountMinor", amountMinor);
        m.put("baseMaterialKey", baseMaterialKey);
        m.put("baseMaterialCount", (long) baseMaterialCount);
        m.put("deliveryMode", deliveryMode);
        m.put("claimantUuid", claimantUuid);
        return m;
    }

    /** Byte-identical string copied into {@code block_orders.immutable_terms_json}. */
    public String canonicalJson() {
        return CanonicalJson.encode(toCanonicalMap());
    }

    /** {@code SHA256(canonicalJson UTF-8)} as 64 lowercase hex. */
    public String fingerprint() {
        return Sha256.hexOfUtf8(canonicalJson());
    }

    /** Strict parse of a stored canonical terms string. */
    public static QuoteTerms fromCanonicalJson(String canonicalJson) {
        Objects.requireNonNull(canonicalJson, "canonicalJson");
        Object parsed = BlockWireProtocol.parseStrictJson(canonicalJson);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("quote terms JSON must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) map;
        Builder b = new Builder();
        b.buyerUuid(str(m, "buyerUuid"));
        b.sellerUuid(str(m, "sellerUuid"));
        b.actorRole(str(m, "actorRole"));
        b.orderKind(BlockOrderKind.fromWireName(str(m, "orderKind")));
        b.targetBlockDefId(str(m, "targetBlockDefId"));
        b.expectedRevision(longVal(m, "expectedRevision"));
        b.contentRev((int) longVal(m, "contentRev"));
        b.expectedVisibility(str(m, "expectedVisibility"));
        b.expectedLifecycleState(str(m, "expectedLifecycleState"));
        b.expectedPublicPriceMinor(longVal(m, "expectedPublicPriceMinor"));
        b.draftId(str(m, "draftId"));
        b.draftDisplayRev(longOrNull(m, "draftDisplayRev"));
        b.draftProcessingGen(longOrNull(m, "draftProcessingGen"));
        b.draftDisplayName(str(m, "draftDisplayName"));
        b.draftStatus(str(m, "draftStatus"));
        b.draftExpiresEpochSec(longOrNull(m, "draftExpiresEpochSec"));
        b.draftAssetStatus(str(m, "draftAssetStatus"));
        b.draftAssetDeletePhase(str(m, "draftAssetDeletePhase"));
        b.textureSha256(str(m, "textureSha256"));
        b.textureBytes(longVal(m, "textureBytes"));
        b.resolutionEdge((int) longVal(m, "resolutionEdge"));
        b.hostMaterialKey(str(m, "hostMaterialKey"));
        b.baseCraftMaterialKey(str(m, "baseCraftMaterialKey"));
        b.physicsCanonicalSha256(str(m, "physicsCanonicalSha256"));
        b.textureAstSha256(str(m, "textureAstSha256"));
        b.scriptCanonicalSha256(str(m, "scriptCanonicalSha256"));
        b.hasScript(boolVal(m, "hasScript"));
        b.quantity((int) longVal(m, "quantity"));
        b.currencyId(str(m, "currencyId"));
        b.currencyScale((int) longVal(m, "currencyScale"));
        b.amountMinor(longVal(m, "amountMinor"));
        b.baseMaterialKey(str(m, "baseMaterialKey"));
        b.baseMaterialCount((int) longVal(m, "baseMaterialCount"));
        b.deliveryMode(str(m, "deliveryMode"));
        b.claimantUuid(str(m, "claimantUuid"));
        return b.build();
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return null;
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("quote term " + key + " must be a string");
        }
        return s;
    }

    private static long longVal(Map<String, Object> m, String key) {
        Long v = longOrNull(m, key);
        if (v == null) {
            throw new IllegalArgumentException("quote term " + key + " must be a number");
        }
        return v;
    }

    private static Long longOrNull(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        throw new IllegalArgumentException("quote term " + key + " must be a number");
    }

    private static boolean boolVal(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException("quote term " + key + " must be a boolean");
    }

    /** Fluent builder with the fixed currency/delivery defaults. */
    public static final class Builder {
        private String buyerUuid;
        private String sellerUuid;
        private String actorRole;
        private BlockOrderKind orderKind;
        private String targetBlockDefId;
        private long expectedRevision;
        private int contentRev = 1;
        private String expectedVisibility;
        private String expectedLifecycleState;
        private long expectedPublicPriceMinor;
        private String draftId;
        private Long draftDisplayRev;
        private Long draftProcessingGen;
        private String draftDisplayName;
        private String draftStatus;
        private Long draftExpiresEpochSec;
        private String draftAssetStatus;
        private String draftAssetDeletePhase;
        private String textureSha256;
        private long textureBytes;
        private int resolutionEdge;
        private String hostMaterialKey;
        private String baseCraftMaterialKey;
        private String physicsCanonicalSha256;
        private String textureAstSha256;
        private String scriptCanonicalSha256;
        private boolean hasScript;
        private int quantity;
        private String currencyId = "fugu_coin";
        private int currencyScale = CustomBlockContract.CURRENCY_SCALE;
        private long amountMinor;
        private String baseMaterialKey;
        private int baseMaterialCount;
        private String deliveryMode = DELIVERY_EXPLICIT_CLAIM_ONLY;
        private String claimantUuid;

        public Builder buyerUuid(String v) { this.buyerUuid = v; return this; }
        public Builder sellerUuid(String v) { this.sellerUuid = v; return this; }
        public Builder actorRole(String v) { this.actorRole = v; return this; }
        public Builder orderKind(BlockOrderKind v) { this.orderKind = v; return this; }
        public Builder targetBlockDefId(String v) { this.targetBlockDefId = v; return this; }
        public Builder expectedRevision(long v) { this.expectedRevision = v; return this; }
        public Builder contentRev(int v) { this.contentRev = v; return this; }
        public Builder expectedVisibility(String v) { this.expectedVisibility = v; return this; }
        public Builder expectedLifecycleState(String v) { this.expectedLifecycleState = v; return this; }
        public Builder expectedPublicPriceMinor(long v) { this.expectedPublicPriceMinor = v; return this; }
        public Builder draftId(String v) { this.draftId = v; return this; }
        public Builder draftDisplayRev(Long v) { this.draftDisplayRev = v; return this; }
        public Builder draftProcessingGen(Long v) { this.draftProcessingGen = v; return this; }
        public Builder draftDisplayName(String v) { this.draftDisplayName = v; return this; }
        public Builder draftStatus(String v) { this.draftStatus = v; return this; }
        public Builder draftExpiresEpochSec(Long v) { this.draftExpiresEpochSec = v; return this; }
        public Builder draftAssetStatus(String v) { this.draftAssetStatus = v; return this; }
        public Builder draftAssetDeletePhase(String v) { this.draftAssetDeletePhase = v; return this; }
        public Builder textureSha256(String v) { this.textureSha256 = v; return this; }
        public Builder textureBytes(long v) { this.textureBytes = v; return this; }
        public Builder resolutionEdge(int v) { this.resolutionEdge = v; return this; }
        public Builder hostMaterialKey(String v) { this.hostMaterialKey = v; return this; }
        public Builder baseCraftMaterialKey(String v) { this.baseCraftMaterialKey = v; return this; }
        public Builder physicsCanonicalSha256(String v) { this.physicsCanonicalSha256 = v; return this; }
        public Builder textureAstSha256(String v) { this.textureAstSha256 = v; return this; }
        public Builder scriptCanonicalSha256(String v) { this.scriptCanonicalSha256 = v; return this; }
        public Builder hasScript(boolean v) { this.hasScript = v; return this; }
        public Builder quantity(int v) { this.quantity = v; return this; }
        public Builder currencyId(String v) { this.currencyId = v; return this; }
        public Builder currencyScale(int v) { this.currencyScale = v; return this; }
        public Builder amountMinor(long v) { this.amountMinor = v; return this; }
        public Builder baseMaterialKey(String v) { this.baseMaterialKey = v; return this; }
        public Builder baseMaterialCount(int v) { this.baseMaterialCount = v; return this; }
        public Builder deliveryMode(String v) { this.deliveryMode = v; return this; }
        public Builder claimantUuid(String v) { this.claimantUuid = v; return this; }

        public QuoteTerms build() {
            return new QuoteTerms(buyerUuid, sellerUuid, actorRole, orderKind, targetBlockDefId,
                    expectedRevision, contentRev, expectedVisibility, expectedLifecycleState,
                    expectedPublicPriceMinor, draftId, draftDisplayRev, draftProcessingGen,
                    draftDisplayName, draftStatus, draftExpiresEpochSec, draftAssetStatus,
                    draftAssetDeletePhase, textureSha256, textureBytes, resolutionEdge,
                    hostMaterialKey, baseCraftMaterialKey, physicsCanonicalSha256,
                    textureAstSha256, scriptCanonicalSha256, hasScript, quantity, currencyId,
                    currencyScale, amountMinor, baseMaterialKey, baseMaterialCount,
                    deliveryMode, claimantUuid);
        }
    }
}
