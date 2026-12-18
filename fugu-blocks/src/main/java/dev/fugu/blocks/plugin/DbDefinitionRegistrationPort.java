package dev.fugu.blocks.plugin;

import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.blocks.order.QuoteTerms;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.codec.Sha256;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * {@link SinkSettlementService.DefinitionRegistrationPort} implementation
 * (B-233b design 3.2 class-1 finalization): inside the caller's transaction,
 * creates {@code block_defs} (PRIVATE/ACTIVE, content_rev=1) plus the
 * optional {@code block_scripts} row from the draft, and binds the order's
 * {@code world_asset_uses} row to {@code BOUND_ACTIVE}. Any mismatch throws
 * {@link SQLException} so the whole settlement transaction rolls back.
 */
public final class DbDefinitionRegistrationPort implements SinkSettlementService.DefinitionRegistrationPort {

    private final DraftLifecycleService draftService;
    private final LongSupplier nowEpochMs;

    public DbDefinitionRegistrationPort(DraftLifecycleService draftService, LongSupplier nowEpochMs) {
        this.draftService = Objects.requireNonNull(draftService, "draftService");
        this.nowEpochMs = Objects.requireNonNull(nowEpochMs, "nowEpochMs");
    }

    private static void verifyTermsAgainstDraft(
            QuoteTerms terms, SinkSettlementService.RegistrationContext context,
            DraftLifecycleService.DraftRow draft, Connection connection, long nowSec)
            throws SQLException {
        drift("targetBlockDefId", terms.targetBlockDefId(), context.targetBlockDefId());
        drift("buyerUuid", terms.buyerUuid(), context.buyerUuid());
        drift("draftId", terms.draftId(), context.draftId());
        drift("textureSha256", terms.textureSha256(), context.textureSha256());
        drift("displayName", terms.draftDisplayName(), draft.displayName());
        drift("ownerUuid", context.buyerUuid(), draft.ownerUuid());
        if (terms.resolutionEdge() != draft.resolutionEdge()) {
            throw new SQLException("registration terms drift: resolutionEdge terms="
                    + terms.resolutionEdge() + " draft=" + draft.resolutionEdge());
        }
        if (terms.draftDisplayRev() == null || terms.draftDisplayRev() != draft.displayRev()) {
            throw new SQLException("registration terms drift: draftDisplayRev terms="
                    + terms.draftDisplayRev() + " draft=" + draft.displayRev());
        }
        if (terms.draftProcessingGen() == null || terms.draftProcessingGen() != draft.processingGen()) {
            throw new SQLException("registration terms drift: draftProcessingGen terms="
                    + terms.draftProcessingGen() + " draft=" + draft.processingGen());
        }
        drift("physicsCanonicalSha256",
                terms.physicsCanonicalSha256(), Sha256.hexOfUtf8(draft.physicsJson()));
        drift("textureSha256(current)", terms.textureSha256(), draft.currentSha256());
        String astSha = draft.currentTextureAstJson() == null
                ? null : Sha256.hexOfUtf8(draft.currentTextureAstJson());
        drift("textureAstSha256", terms.textureAstSha256(), astSha);
        boolean draftHasScript = draft.scriptJson() != null;
        if (terms.hasScript() != draftHasScript) {
            throw new SQLException("registration terms drift: hasScript terms="
                    + terms.hasScript() + " draft=" + draftHasScript);
        }
        String scriptSha = draftHasScript ? Sha256.hexOfUtf8(draft.scriptJson()) : null;
        drift("scriptCanonicalSha256", terms.scriptCanonicalSha256(), scriptSha);
        // Material terms embedded in the draft physics JSON must match the
        // frozen host/base-craft keys byte-for-byte.
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(draft.physicsJson());
            if (!(parsed instanceof java.util.Map<?, ?> map)) {
                throw new SQLException("registration draft physics_json is not an object");
            }
            drift("hostMaterialKey", terms.hostMaterialKey(),
                    map.get("hostMaterialKey") instanceof String s ? s : null);
            drift("baseCraftMaterialKey", terms.baseCraftMaterialKey(),
                    map.get("baseCraftMaterialKey") instanceof String s ? s : null);
        } catch (SQLException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new SQLException("registration draft physics_json unreadable", ex);
        }
        if (!"ready".equals(draft.status()) || (terms.draftStatus() != null
                && !terms.draftStatus().equals(draft.status()))) {
            throw new SQLException("registration terms drift: draft status terms="
                    + terms.draftStatus() + " draft=" + draft.status());
        }
        // Draft expiry fixation: the live draft expiry must equal the frozen
        // term and still be in the future at settlement time.
        drift("draftExpiresEpochSec", terms.draftExpiresEpochSec(), draft.expiresEpochSec());
        if (terms.draftExpiresEpochSec() == null || terms.draftExpiresEpochSec() <= nowSec) {
            throw new SQLException("registration terms drift: draftExpiresEpochSec expired terms="
                    + terms.draftExpiresEpochSec() + " draft=" + draft.expiresEpochSec()
                    + " nowSec=" + nowSec);
        }
        // draft_assets fixation (same TX): status, delete phase and byte size
        // of the current texture asset must match the frozen terms exactly,
        // and the Gateway copy must not have expired. Any drift or a missing
        // asset row aborts the whole settlement transaction.
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT bytes, gateway_expires_epoch_sec, delete_phase, status FROM draft_assets"
                        + " WHERE draft_id = ? AND sha256 = ?")) {
            ps.setString(1, context.draftId());
            ps.setString(2, draft.currentSha256());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("registration draft asset missing: draft="
                            + context.draftId() + " sha256=" + draft.currentSha256());
                }
                long assetBytes = rs.getLong(1);
                long gatewayExpires = rs.getLong(2);
                Long gatewayExpiresBoxed = rs.wasNull() ? null : gatewayExpires;
                String assetDeletePhase = rs.getString(3);
                String assetStatus = rs.getString(4);
                drift("draftAssetStatus", terms.draftAssetStatus(), assetStatus);
                drift("draftAssetDeletePhase", terms.draftAssetDeletePhase(), assetDeletePhase);
                drift("textureBytes", terms.textureBytes(), assetBytes);
                if (gatewayExpiresBoxed == null || gatewayExpiresBoxed <= nowSec) {
                    throw new SQLException("registration terms drift: draft asset gateway expiry="
                            + gatewayExpiresBoxed + " nowSec=" + nowSec);
                }
            }
        }
    }

    private static void drift(String field, Object termsValue, Object draftValue) throws SQLException {
        if (!Objects.equals(termsValue, draftValue)) {
            throw new SQLException("registration terms drift: " + field
                    + " terms=" + termsValue + " draft=" + draftValue);
        }
    }

    @Override
    public void registerFromPaidOrder(Connection connection, SinkSettlementService.RegistrationContext context)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(context, "context");
        QuoteTerms terms = QuoteTerms.fromCanonicalJson(context.termsJson());
        DraftLifecycleService.DraftRow draft = draftService.findDraft(connection, context.draftId())
                .orElseThrow(() -> new SQLException("registration draft missing: " + context.draftId()));
        // Re-verify every frozen term against the live draft row before
        // registering anything: display name, resolution, revisions, physics
        // (hash + host/base material keys), texture/AST hashes, script hash,
        // draft expiry and the draft_assets row (status/delete-phase/bytes)
        // must match the immutable quote terms exactly. Any drift aborts the
        // whole settlement transaction instead of blindly registering the
        // mutable draft row.
        long nowSec = nowEpochMs.getAsLong() / 1000L;
        verifyTermsAgainstDraft(terms, context, draft, connection, nowSec);
        int hasScript = draft.scriptJson() != null ? 1 : 0;
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO block_defs(block_def_id, creator_uuid, display_name, resolution_edge,"
                        + " texture_sha256, host_material_key, base_craft_material_key, physics_json,"
                        + " visibility, lifecycle_state, deleted_actor_kind, deleted_boundary_id,"
                        + " public_price_minor, has_script, revision, content_rev,"
                        + " created_epoch_sec, updated_epoch_sec)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?, 0, 1, ?, ?)")) {
            ps.setString(1, context.targetBlockDefId());
            ps.setString(2, context.buyerUuid());
            ps.setString(3, draft.displayName());
            ps.setLong(4, draft.resolutionEdge());
            ps.setString(5, context.textureSha256());
            ps.setString(6, terms.hostMaterialKey());
            ps.setString(7, terms.baseCraftMaterialKey());
            ps.setString(8, draft.physicsJson());
            // Visibility / lifecycle / public price come from the frozen
            // quote terms (REGISTER_PAID: PRIVATE/ACTIVE/default price).
            ps.setString(9, terms.expectedVisibility());
            ps.setString(10, terms.expectedLifecycleState());
            ps.setLong(11, terms.expectedPublicPriceMinor());
            ps.setInt(12, hasScript);
            ps.setLong(13, nowSec);
            ps.setLong(14, nowSec);
            ps.executeUpdate();
        }
        if (hasScript == 1) {
            BlockScriptAst ast = FuguBlocksRuntime.parseCanonicalScriptJson(draft.scriptJson());
            int steps = Math.min(ast.nodes().size(), 256);
            int maxChain = 0;
            Integer minPeriodic = null;
            for (BlockScriptAst.ScriptNode node : ast.nodes()) {
                maxChain = Math.max(maxChain, node.chainDepth());
                if (node.trigger() == BlockScriptAst.Trigger.ON_PERIODIC
                        && node.periodicIntervalTicks() != null) {
                    minPeriodic = minPeriodic == null
                            ? node.periodicIntervalTicks()
                            : Math.min(minPeriodic, node.periodicIntervalTicks());
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO block_scripts(block_def_id, script_version, script_json,"
                            + " estimated_steps, max_chain_depth, has_periodic, min_periodic_ticks, content_rev)"
                            + " VALUES (?, 1, ?, ?, ?, ?, ?, 1)")) {
                ps.setString(1, context.targetBlockDefId());
                ps.setString(2, draft.scriptJson());
                ps.setInt(3, steps);
                ps.setInt(4, Math.min(maxChain, 3));
                if (minPeriodic == null) {
                    ps.setInt(5, 0);
                    ps.setNull(6, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(5, 1);
                    ps.setInt(6, Math.max(10, minPeriodic));
                }
                ps.executeUpdate();
            }
        }
        int bound;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE world_asset_uses SET phase = 'BOUND_ACTIVE' WHERE order_id = ? AND sha256 = ?")) {
            ps.setString(1, context.orderId());
            ps.setString(2, context.textureSha256());
            bound = ps.executeUpdate();
        }
        if (bound != 1) {
            throw new SQLException("world_asset_uses bind failed for order " + context.orderId());
        }
    }
}
