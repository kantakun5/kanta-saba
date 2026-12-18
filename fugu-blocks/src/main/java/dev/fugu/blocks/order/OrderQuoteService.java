package dev.fugu.blocks.order;

import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.BlockOrderStatus;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.codec.Sha256;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Role-branched canonical quoting and order confirmation (B-233b design
 * 3.1/2.2.3 {@code QUOTE_ORDER} {@code LOCAL_COMMIT} boundary).
 *
 * <p>All methods run on the caller's single-writer transaction connection
 * (the plugin lane wraps them in the anchored {@code LOCAL_COMMIT} boundary;
 * anchor/checkpoint publication itself belongs to the anchor lane). Frozen
 * rules enforced here:
 *
 * <ul>
 *   <li>Role split: {@code REGISTER_PAID} = draft owner only (draft
 *       {@code ready}, unexpired, no active generation, planned def id
 *       uniquely reserved, {@code seller_uuid} null); {@code MASS_PRODUCE_*}
 *       = creator only on an {@code ACTIVE} def ({@code seller_uuid} null);
 *       {@code CATALOG_BUY_FREE} = buyer only, never the creator (self-purchase
 *       is {@code FORBIDDEN}/{@code SELF_PURCHASE_USE_MASS_PRODUCE}), on a
 *       {@code PUBLIC+ACTIVE+price==0} def with {@code seller = creator}.</li>
 *   <li>{@code CATALOG_BUY_PAID} is closed from day one (APR-17): quote and
 *       confirm always reject {@code FORBIDDEN} /
 *       {@code PAID_CATALOG_HOLD_DISABLED_UNPROVED}; there is no bypass flag.</li>
 *   <li>Quote terms fix all 11 categories ({@link QuoteTerms}); confirm
 *       rebuilds the terms from the current draft/def rows and only on a
 *       byte-identical canonical match copies {@code terms_json} verbatim into
 *       {@code immutable_terms_json} (INSERT order, UPDATE quote
 *       {@code consumed_order_id} with {@code rows == 1}, INSERT event — one
 *       transaction, FK-consistent). Any change rejects with
 *       {@code REQUOTE_REQUIRED} without consuming the quote.</li>
 *   <li>Replay on {@code (buyer_uuid, submit_request_id)} returns the stored
 *       order only when quote id, fingerprint, buyer and the full stored
 *       contract all match; any difference is {@code IDEMPOTENCY_CONFLICT}.</li>
 * </ul>
 */
public final class OrderQuoteService {

    public static final String DETAIL_REQUOTE_REQUIRED = "REQUOTE_REQUIRED";
    public static final String DETAIL_PAID_HOLD_DISABLED = "PAID_CATALOG_HOLD_DISABLED_UNPROVED";
    public static final String DETAIL_SELF_PURCHASE = "SELF_PURCHASE_USE_MASS_PRODUCE";
    public static final String DETAIL_WORLD_ASSET_UNPROVED = "WORLD_ASSET_UNPROVED";

    private final ScriptPolicyPort scriptPolicyPort;

    /** The VM-lane script validator is mandatory; a null port is refused at construction (no silent skip). */
    public OrderQuoteService(ScriptPolicyPort scriptPolicyPort) {
        this.scriptPolicyPort = Objects.requireNonNull(scriptPolicyPort, "scriptPolicyPort");
    }

    // ---------------------------------------------------------------- records

    public record CreateQuoteCommand(
            String quoteId,
            String actorUuid,
            BlockOrderKind orderKind,
            String draftId,
            String targetBlockDefId,
            long expiresEpochSec,
            long nowEpochSec) {}

    /** Visible {@code FBS1 order_quote} fields (design 5.2). */
    public record QuoteResult(
            String quoteId,
            BlockOrderKind orderKind,
            String targetBlockDefId,
            long expectedRevision,
            int quantity,
            long amountMinor,
            String currencyId,
            String baseMaterialKey,
            int baseMaterialCount,
            String deliveryMode,
            long expiresEpochSec,
            String termsFingerprint) {}

    public record ConfirmOrderCommand(
            String orderId,
            String quoteId,
            String buyerUuid,
            String submitRequestId,
            String termsFingerprint,
            String reasonCode,
            String deploymentId,
            long controlEpoch,
            long nowEpochSec) {}

    public record OrderResult(
            String orderId,
            String quoteId,
            BlockOrderStatus status,
            boolean replayed) {}

    private record BuiltTerms(QuoteTerms terms, String scriptJson) {}

    private record QuoteRow(
            String quoteId, String buyerUuid, String orderKind, String targetBlockDefId,
            String baseMaterialKey, long baseMaterialCount, String termsJson,
            String termsFingerprint, long expiresEpochSec, String consumedOrderId) {}

    private record ExistingOrder(
            String orderId, String quoteId, String termsFingerprint,
            String immutableTermsJson, String orderStatus) {}

    // ------------------------------------------------------------------- quote

    public QuoteResult createQuote(Connection connection, CreateQuoteCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(command.orderKind(), "orderKind");
        // APR-17 closed gate first: no quote, no hold, no bypass, ever.
        if (command.orderKind() == BlockOrderKind.CATALOG_BUY_PAID) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, DETAIL_PAID_HOLD_DISABLED);
        }
        requireQuoteId(command.quoteId());
        if (!CustomBlockContract.isValidCanonicalUuid(command.actorUuid())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_UUID, null);
        }
        if (command.expiresEpochSec <= command.nowEpochSec()) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (findQuote(connection, command.quoteId()).isPresent()) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        BuiltTerms built = switch (command.orderKind()) {
            case REGISTER_PAID -> buildRegisterTerms(
                    connection, command.actorUuid(), command.draftId(), command.targetBlockDefId(),
                    command.nowEpochSec());
            case MASS_PRODUCE_COIN, MASS_PRODUCE_MATERIAL, CATALOG_BUY_FREE -> buildDefTerms(
                    connection, command.orderKind(), command.actorUuid(), command.targetBlockDefId());
            case CATALOG_BUY_PAID -> throw new OrderRejectedException(
                    CustomBlockErrorCode.FORBIDDEN, DETAIL_PAID_HOLD_DISABLED);
        };
        if (built.terms().hasScript() && !scriptPolicyPort.isValid(built.scriptJson())) {
            throw new OrderRejectedException(CustomBlockErrorCode.SCRIPT_INVALID, null);
        }
        QuoteTerms terms = built.terms();
        if (terms.orderKind() == BlockOrderKind.REGISTER_PAID) {
            if (defExists(connection, terms.targetBlockDefId())) {
                throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
            }
            if (count(connection,
                    "SELECT COUNT(*) FROM block_quotes WHERE order_kind = 'REGISTER_PAID'"
                            + " AND target_block_def_id = ?",
                    terms.targetBlockDefId()) > 0) {
                throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO block_quotes(quote_id, buyer_uuid, order_kind, target_block_def_id,"
                        + " base_material_key, base_material_count, terms_json, terms_fingerprint,"
                        + " expires_epoch_sec, consumed_order_id, created_epoch_sec)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?)")) {
            ps.setString(1, command.quoteId());
            ps.setString(2, terms.buyerUuid());
            ps.setString(3, terms.orderKind().name());
            ps.setString(4, terms.targetBlockDefId());
            ps.setString(5, terms.baseMaterialKey());
            ps.setLong(6, terms.baseMaterialCount());
            ps.setString(7, terms.canonicalJson());
            ps.setString(8, terms.fingerprint());
            ps.setLong(9, command.expiresEpochSec());
            ps.setLong(10, command.nowEpochSec());
            ps.executeUpdate();
        }
        return new QuoteResult(command.quoteId(), terms.orderKind(), terms.targetBlockDefId(),
                terms.expectedRevision(), terms.quantity(), terms.amountMinor(), terms.currencyId(),
                terms.baseMaterialKey(), terms.baseMaterialCount(), terms.deliveryMode(),
                command.expiresEpochSec(), terms.fingerprint());
    }

    // ----------------------------------------------------------------- confirm

    public OrderResult confirmOrder(Connection connection, ConfirmOrderCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        requireOrderId(command.orderId());
        requireQuoteId(command.quoteId());
        if (!CustomBlockContract.isValidCanonicalUuid(command.buyerUuid())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_UUID, null);
        }
        if (command.submitRequestId() == null || command.submitRequestId().isBlank()
                || command.submitRequestId().length() > 64) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (command.reasonCode() == null || command.reasonCode().contains("|")) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (command.deploymentId() == null || command.deploymentId().isBlank() || command.controlEpoch() < 0) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        QuoteRow quote = findQuote(connection, command.quoteId())
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null));
        BlockOrderKind kind = BlockOrderKind.fromWireName(quote.orderKind());
        // APR-17: even a somehow-persisted paid-catalog quote can never confirm.
        if (kind == BlockOrderKind.CATALOG_BUY_PAID) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, DETAIL_PAID_HOLD_DISABLED);
        }
        // Idempotent replay: full contract must match, otherwise conflict.
        Optional<ExistingOrder> existing = findOrderBySubmit(
                connection, command.buyerUuid(), command.submitRequestId());
        if (existing.isPresent()) {
            ExistingOrder order = existing.get();
            boolean fullMatch = order.quoteId().equals(command.quoteId())
                    && order.termsFingerprint().equals(command.termsFingerprint())
                    && quote.termsFingerprint().equals(command.termsFingerprint())
                    && order.immutableTermsJson().equals(quote.termsJson())
                    && Sha256.hexOfUtf8(order.immutableTermsJson()).equals(command.termsFingerprint());
            if (!fullMatch) {
                throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
            }
            return new OrderResult(order.orderId(), order.quoteId(),
                    BlockOrderStatus.fromWireName(order.orderStatus()), true);
        }
        if (!quote.buyerUuid().equals(command.buyerUuid())) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        if (quote.consumedOrderId() != null) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        if (!quote.termsFingerprint().equals(command.termsFingerprint())) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        if (quote.expiresEpochSec() <= command.nowEpochSec()) {
            throw requote(kind);
        }
        QuoteTerms storedTerms;
        try {
            storedTerms = QuoteTerms.fromCanonicalJson(quote.termsJson());
        } catch (RuntimeException ex) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        if (!Sha256.hexOfUtf8(quote.termsJson()).equals(quote.termsFingerprint())
                || !storedTerms.fingerprint().equals(quote.termsFingerprint())) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        // Full-contract re-check: any single changed field forces a re-quote
        // and leaves the quote unconsumed.
        QuoteTerms current;
        BuiltTerms rebuilt;
        try {
            rebuilt = rebuildCurrentTerms(connection, storedTerms, command.nowEpochSec());
            current = rebuilt.terms();
        } catch (OrderRejectedException ex) {
            throw requote(kind);
        }
        if (current.hasScript() && !scriptPolicyPort.isValid(rebuilt.scriptJson())) {
            throw new OrderRejectedException(CustomBlockErrorCode.SCRIPT_INVALID, null);
        }
        if (!current.canonicalJson().equals(quote.termsJson())) {
            throw requote(kind);
        }
        if (kind == BlockOrderKind.REGISTER_PAID
                && defExists(connection, storedTerms.targetBlockDefId())) {
            throw requote(kind);
        }
        if (count(connection, "SELECT COUNT(*) FROM block_orders WHERE order_id = ?",
                command.orderId()) > 0) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        // FK-consistent single transaction sequence (design 2.2.3): order with
        // verbatim terms copy -> consume quote (rows == 1) -> event row.
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO block_orders(order_id, order_kind, order_status, buyer_uuid, seller_uuid,"
                        + " block_def_id, draft_id, quote_id, submit_request_id, immutable_terms_json,"
                        + " currency_id, currency_scale, reason_code, deployment_id, control_epoch,"
                        + " step_gen, expected_revision, amount_minor, quantity, base_material_key,"
                        + " base_material_count, terms_fingerprint, quote_expires_epoch_sec,"
                        + " sink_idempotency_key, expected_core_payload_hash, hold_idempotency_key,"
                        + " capture_idempotency_key, release_idempotency_key, core_operation_id,"
                        + " material_attempt_id, delivery_attempt_id, terminal_reason,"
                        + " created_epoch_sec, updated_epoch_sec)"
                        + " VALUES (?, ?, 'CREATED', ?, ?, ?, ?, ?, ?, ?, 'fugu_coin', 2, ?, ?, ?,"
                        + " 0, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,"
                        + " NULL, ?, ?)")) {
            ps.setString(1, command.orderId());
            ps.setString(2, storedTerms.orderKind().name());
            ps.setString(3, storedTerms.buyerUuid());
            ps.setString(4, storedTerms.sellerUuid());
            ps.setString(5, storedTerms.targetBlockDefId());
            ps.setString(6, storedTerms.draftId());
            ps.setString(7, command.quoteId());
            ps.setString(8, command.submitRequestId());
            ps.setString(9, storedTerms.canonicalJson());
            ps.setString(10, command.reasonCode());
            ps.setString(11, command.deploymentId());
            ps.setLong(12, command.controlEpoch());
            ps.setLong(13, storedTerms.expectedRevision());
            ps.setLong(14, storedTerms.amountMinor());
            ps.setLong(15, storedTerms.quantity());
            ps.setString(16, storedTerms.baseMaterialKey());
            ps.setLong(17, storedTerms.baseMaterialCount());
            ps.setString(18, storedTerms.fingerprint());
            ps.setLong(19, quote.expiresEpochSec());
            ps.setLong(20, command.nowEpochSec());
            ps.setLong(21, command.nowEpochSec());
            ps.executeUpdate();
        }
        int consumed;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_quotes SET consumed_order_id = ?"
                        + " WHERE quote_id = ? AND consumed_order_id IS NULL")) {
            ps.setString(1, command.orderId());
            ps.setString(2, command.quoteId());
            consumed = ps.executeUpdate();
        }
        if (consumed != 1) {
            throw new OrderRejectedException(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, null);
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO block_order_events(order_id, boundary_id, from_status, to_status,"
                        + " detail_code, created_epoch_sec) VALUES (?, NULL, NULL, 'CREATED', 'ORDER_CREATED', ?)")) {
            ps.setString(1, command.orderId());
            ps.setLong(2, command.nowEpochSec());
            ps.executeUpdate();
        }
        return new OrderResult(command.orderId(), command.quoteId(), BlockOrderStatus.CREATED, false);
    }

    // ------------------------------------------------------------- term builders

    private BuiltTerms rebuildCurrentTerms(Connection connection, QuoteTerms stored, long nowSec)
            throws SQLException {
        return switch (stored.orderKind()) {
            case REGISTER_PAID -> buildRegisterTerms(
                    connection, stored.buyerUuid(), stored.draftId(), stored.targetBlockDefId(), nowSec);
            case MASS_PRODUCE_COIN, MASS_PRODUCE_MATERIAL, CATALOG_BUY_FREE -> buildDefTerms(
                    connection, stored.orderKind(), stored.buyerUuid(), stored.targetBlockDefId());
            case CATALOG_BUY_PAID -> throw new OrderRejectedException(
                    CustomBlockErrorCode.FORBIDDEN, DETAIL_PAID_HOLD_DISABLED);
        };
    }

    private BuiltTerms buildRegisterTerms(
            Connection connection, String actorUuid, String draftId, String targetDefId, long nowSec)
            throws SQLException {
        if (draftId == null || draftId.isBlank()) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null);
        }
        if (!CustomBlockContract.isValidBlockDefId(targetDefId)) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_BLOCK_DEF_ID, null);
        }
        DraftSnapshot draft = findDraft(connection, draftId)
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
        if (!draft.ownerUuid().equals(actorUuid)) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        if (draft.expiresEpochSec() <= nowSec || "expired".equals(draft.status())) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_EXPIRED, null);
        }
        if ("cancelled".equals(draft.status()) || !"ready".equals(draft.status())) {
            throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
        }
        if (draft.activeRequestId() != null) {
            throw new OrderRejectedException(CustomBlockErrorCode.PLAYER_IN_FLIGHT, null);
        }
        if (!CustomBlockContract.isValidSha256(draft.currentSha256())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, DETAIL_WORLD_ASSET_UNPROVED);
        }
        DraftAssetSnapshot asset = findDraftAsset(connection, draftId, draft.currentSha256())
                .orElseThrow(() -> new OrderRejectedException(
                        CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, DETAIL_WORLD_ASSET_UNPROVED));
        if (!"STORED".equals(asset.status()) || !"OPEN".equals(asset.deletePhase())
                || asset.gatewayExpiresEpochSec() == null || asset.gatewayExpiresEpochSec() <= nowSec) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, DETAIL_WORLD_ASSET_UNPROVED);
        }
        String hostKey;
        String baseCraftKey;
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(draft.physicsJson());
            if (!(parsed instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("physics_json must be an object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) map;
            hostKey = m.get("hostMaterialKey") instanceof String s ? s : null;
            baseCraftKey = m.get("baseCraftMaterialKey") instanceof String s ? s : null;
        } catch (RuntimeException ex) {
            throw new OrderRejectedException(CustomBlockErrorCode.UNSUPPORTED_PHYSICS, null);
        }
        if (hostKey == null || hostKey.isBlank() || baseCraftKey == null || baseCraftKey.isBlank()) {
            throw new OrderRejectedException(CustomBlockErrorCode.UNSUPPORTED_PHYSICS, null);
        }
        boolean hasScript = draft.scriptJson() != null;
        QuoteTerms terms = new QuoteTerms.Builder()
                .buyerUuid(actorUuid)
                .sellerUuid(null)
                .actorRole(QuoteTerms.ROLE_DRAFT_OWNER)
                .orderKind(BlockOrderKind.REGISTER_PAID)
                .targetBlockDefId(targetDefId)
                .expectedRevision(0L)
                .contentRev(1)
                .expectedVisibility("PRIVATE")
                .expectedLifecycleState("ACTIVE")
                .expectedPublicPriceMinor(CustomBlockContract.DEFAULT_PUBLIC_STACK_PRICE_MINOR)
                .draftId(draftId)
                .draftDisplayRev(draft.displayRev())
                .draftProcessingGen(draft.processingGen())
                .draftDisplayName(draft.displayName())
                .draftStatus(draft.status())
                .draftExpiresEpochSec(draft.expiresEpochSec())
                .draftAssetStatus(asset.status())
                .draftAssetDeletePhase(asset.deletePhase())
                .textureSha256(draft.currentSha256())
                .textureBytes(asset.bytes())
                .resolutionEdge((int) draft.resolutionEdge())
                .hostMaterialKey(hostKey)
                .baseCraftMaterialKey(baseCraftKey)
                .physicsCanonicalSha256(Sha256.hexOfUtf8(draft.physicsJson()))
                .textureAstSha256(draft.currentTextureAstJson() == null
                        ? null : Sha256.hexOfUtf8(draft.currentTextureAstJson()))
                .scriptCanonicalSha256(hasScript ? Sha256.hexOfUtf8(draft.scriptJson()) : null)
                .hasScript(hasScript)
                .quantity(BlockOrderKind.REGISTER_PAID.fixedQuantity())
                .amountMinor(CustomBlockContract.registrationFeeMinor(
                        BlockResolution.fromEdge((int) draft.resolutionEdge()), hasScript))
                .claimantUuid(actorUuid)
                .build();
        return new BuiltTerms(terms, draft.scriptJson());
    }

    private BuiltTerms buildDefTerms(
            Connection connection, BlockOrderKind kind, String actorUuid, String targetDefId)
            throws SQLException {
        if (!CustomBlockContract.isValidBlockDefId(targetDefId)) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_BLOCK_DEF_ID, null);
        }
        DefSnapshot def = findDef(connection, targetDefId)
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null));
        if ("DELETED_TOMBSTONE".equals(def.lifecycleState())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_TOMBSTONE, null);
        }
        if (!"ACTIVE".equals(def.lifecycleState())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        String seller = null;
        String role;
        long amount;
        String baseMaterialKey = null;
        int baseMaterialCount = 0;
        switch (kind) {
            case MASS_PRODUCE_COIN -> {
                if (!def.creatorUuid().equals(actorUuid)) {
                    throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
                }
                role = QuoteTerms.ROLE_CREATOR;
                amount = CustomBlockContract.MASS_PRODUCE_FEE_MINOR;
            }
            case MASS_PRODUCE_MATERIAL -> {
                if (!def.creatorUuid().equals(actorUuid)) {
                    throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
                }
                role = QuoteTerms.ROLE_CREATOR;
                amount = 0L;
                baseMaterialKey = def.baseCraftMaterialKey();
                baseMaterialCount = 64;
            }
            case CATALOG_BUY_FREE -> {
                if (def.creatorUuid().equals(actorUuid)) {
                    throw new OrderRejectedException(
                            CustomBlockErrorCode.FORBIDDEN, DETAIL_SELF_PURCHASE);
                }
                if (!"PUBLIC".equals(def.visibility())) {
                    throw new OrderRejectedException(CustomBlockErrorCode.NOT_PUBLIC, null);
                }
                if (def.publicPriceMinor() != 0L) {
                    throw new OrderRejectedException(CustomBlockErrorCode.TRANSFER_NOT_ELIGIBLE, null);
                }
                role = QuoteTerms.ROLE_BUYER;
                seller = def.creatorUuid();
                amount = 0L;
            }
            default -> throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, DETAIL_PAID_HOLD_DISABLED);
        }
        Long textureBytes = findTextureBytes(connection, def.textureSha256());
        if (textureBytes == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, DETAIL_WORLD_ASSET_UNPROVED);
        }
        String scriptJson = null;
        String scriptSha = null;
        boolean hasScript = def.hasScript() != 0L;
        if (hasScript) {
            scriptJson = findScriptJson(connection, def.blockDefId());
            if (scriptJson == null) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
            }
            scriptSha = Sha256.hexOfUtf8(scriptJson);
        }
        QuoteTerms terms = new QuoteTerms.Builder()
                .buyerUuid(actorUuid)
                .sellerUuid(seller)
                .actorRole(role)
                .orderKind(kind)
                .targetBlockDefId(def.blockDefId())
                .expectedRevision(def.revision())
                .contentRev((int) def.contentRev())
                .expectedVisibility(def.visibility())
                .expectedLifecycleState(def.lifecycleState())
                .expectedPublicPriceMinor(def.publicPriceMinor())
                .textureSha256(def.textureSha256())
                .textureBytes(textureBytes)
                .resolutionEdge((int) def.resolutionEdge())
                .hostMaterialKey(def.hostMaterialKey())
                .baseCraftMaterialKey(def.baseCraftMaterialKey())
                .physicsCanonicalSha256(Sha256.hexOfUtf8(def.physicsJson()))
                .textureAstSha256(null)
                .scriptCanonicalSha256(scriptSha)
                .hasScript(hasScript)
                .quantity(kind.fixedQuantity())
                .amountMinor(amount)
                .baseMaterialKey(baseMaterialKey)
                .baseMaterialCount(baseMaterialCount)
                .claimantUuid(actorUuid)
                .build();
        return new BuiltTerms(terms, scriptJson);
    }

    // ------------------------------------------------------------------ queries

    private record DraftSnapshot(
            String ownerUuid, String displayName, long displayRev, long processingGen,
            String activeRequestId, long resolutionEdge, String physicsJson, String currentSha256,
            String currentTextureAstJson, String scriptJson, String status, long expiresEpochSec) {}

    private record DraftAssetSnapshot(
            long bytes, Long gatewayExpiresEpochSec, String deletePhase, String status) {}

    private record DefSnapshot(
            String blockDefId, String creatorUuid, long resolutionEdge, String textureSha256,
            String hostMaterialKey, String baseCraftMaterialKey, String physicsJson,
            String visibility, String lifecycleState, long publicPriceMinor, long hasScript,
            long revision, long contentRev) {}

    private static Optional<DraftSnapshot> findDraft(Connection c, String draftId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT owner_uuid, display_name, display_rev, processing_gen, active_request_id,"
                        + " resolution_edge, physics_json, current_sha256, current_texture_ast_json,"
                        + " script_json, status, expires_epoch_sec FROM block_drafts WHERE draft_id = ?")) {
            ps.setString(1, draftId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new DraftSnapshot(rs.getString(1), rs.getString(2), rs.getLong(3),
                        rs.getLong(4), rs.getString(5), rs.getLong(6), rs.getString(7), rs.getString(8),
                        rs.getString(9), rs.getString(10), rs.getString(11), rs.getLong(12)));
            }
        }
    }

    private static Optional<DraftAssetSnapshot> findDraftAsset(Connection c, String draftId, String sha)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT bytes, gateway_expires_epoch_sec, delete_phase, status FROM draft_assets"
                        + " WHERE draft_id = ? AND sha256 = ?")) {
            ps.setString(1, draftId);
            ps.setString(2, sha);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Object exp = rs.getObject(2);
                return Optional.of(new DraftAssetSnapshot(rs.getLong(1),
                        exp == null ? null : rs.getLong(2), rs.getString(3), rs.getString(4)));
            }
        }
    }

    private static Optional<DefSnapshot> findDef(Connection c, String defId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT block_def_id, creator_uuid, resolution_edge, texture_sha256, host_material_key,"
                        + " base_craft_material_key, physics_json, visibility, lifecycle_state,"
                        + " public_price_minor, has_script, revision, content_rev"
                        + " FROM block_defs WHERE block_def_id = ?")) {
            ps.setString(1, defId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new DefSnapshot(rs.getString(1), rs.getString(2), rs.getLong(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getString(8), rs.getString(9), rs.getLong(10), rs.getLong(11),
                        rs.getLong(12), rs.getLong(13)));
            }
        }
    }

    private static Long findTextureBytes(Connection c, String sha) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT bytes FROM world_texture_assets WHERE sha256 = ?")) {
            ps.setString(1, sha);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static String findScriptJson(Connection c, String defId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT script_json FROM block_scripts WHERE block_def_id = ?")) {
            ps.setString(1, defId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static Optional<QuoteRow> findQuote(Connection c, String quoteId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT quote_id, buyer_uuid, order_kind, target_block_def_id, base_material_key,"
                        + " base_material_count, terms_json, terms_fingerprint, expires_epoch_sec,"
                        + " consumed_order_id FROM block_quotes WHERE quote_id = ?")) {
            ps.setString(1, quoteId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new QuoteRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getLong(6), rs.getString(7),
                        rs.getString(8), rs.getLong(9), rs.getString(10)));
            }
        }
    }

    private static Optional<ExistingOrder> findOrderBySubmit(Connection c, String buyer, String submitId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT order_id, quote_id, terms_fingerprint, immutable_terms_json, order_status"
                        + " FROM block_orders WHERE buyer_uuid = ? AND submit_request_id = ?")) {
            ps.setString(1, buyer);
            ps.setString(2, submitId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new ExistingOrder(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)));
            }
        }
    }

    private static boolean defExists(Connection c, String defId) throws SQLException {
        return count(c, "SELECT COUNT(*) FROM block_defs WHERE block_def_id = ?", defId) > 0;
    }

    private static long count(Connection c, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static OrderRejectedException requote(BlockOrderKind kind) {
        CustomBlockErrorCode code = kind == BlockOrderKind.REGISTER_PAID
                ? CustomBlockErrorCode.DRAFT_REVISION_CONFLICT
                : CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT;
        return new OrderRejectedException(code, DETAIL_REQUOTE_REQUIRED);
    }

    private static void requireQuoteId(String quoteId) {
        if (quoteId == null || quoteId.isBlank() || quoteId.length() > 64 || quoteId.contains("|")) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
    }

    private static void requireOrderId(String orderId) {
        if (orderId == null || orderId.isBlank() || orderId.length() > 64 || orderId.contains("|")) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
    }
}
