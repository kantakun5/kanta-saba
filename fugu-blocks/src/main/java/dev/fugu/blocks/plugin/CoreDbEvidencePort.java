package dev.fugu.blocks.plugin;

import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@link SinkSettlementService.CoreEvidencePort} over an approved Core
 * inspection copy set (B-233b design 3.2, class-0 head gate): the running
 * {@code fugu-core.db} original is never opened from here. Any read failure
 * is {@code readable=false} (class 0 — nothing is confirmed, ever).
 */
public final class CoreDbEvidencePort implements SinkSettlementService.CoreEvidencePort {

    private final Supplier<SqliteReadOnlyOpener.InspectionCopySet> copySetSupplier;

    public CoreDbEvidencePort(Supplier<SqliteReadOnlyOpener.InspectionCopySet> copySetSupplier) {
        this.copySetSupplier = Objects.requireNonNull(copySetSupplier, "copySetSupplier");
    }

    @Override
    public SinkSettlementService.CoreEvidence readCommittedSink(
            String sinkIdempotencyKey, String buyerUuid, long amountMinor,
            String reasonCode, String deploymentId, long controlEpoch) {
        var copySet = copySetSupplier.get();
        if (copySet == null) {
            return SinkSettlementService.CoreEvidence.unreadable();
        }
        try {
            var verified = CoreSchemaVerifier.verifySinkOperation(
                    copySet, sinkIdempotencyKey, buyerUuid, amountMinor, reasonCode,
                    deploymentId, controlEpoch);
            long operationCount;
            try (Connection conn = SqliteReadOnlyOpener.openInspectionCopy(copySet);
                    PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*) FROM operations WHERE idempotency_key = ?")) {
                ps.setString(1, sinkIdempotencyKey);
                try (ResultSet rs = ps.executeQuery()) {
                    operationCount = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            return new SinkSettlementService.CoreEvidence(true, operationCount, verified.passed());
        } catch (SQLException ex) {
            return SinkSettlementService.CoreEvidence.unreadable();
        }
    }
}
