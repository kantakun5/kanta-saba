package dev.fugu.life.consent;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * JDBC-backed safety-revocation store (spec 3.6.5, N2): appends one row to
 * {@code life_consent_safety_revocations} and the matching {@code life_audit_log}
 * row ({@code category='CONSENT_SAFETY_REVOKED'}) in a single transaction on the
 * given standard {@link Connection}. The connection is caller-owned: this store
 * never closes it and depends on no driver-specific API, so a closed or read-only
 * connection simply fails the append (the in-memory force-stop in
 * {@code ConsentService} has already happened by then and is never rolled back).
 * The audit row's {@code recorded_at_ms} is fixed to {@code 0} (diagnostic only):
 * revocation order is carried solely by the monotone {@code revocation_seq}.
 */
public final class SqliteSafetyRevocationStore implements SafetyRevocationStore {

    private final Connection connection;

    public SqliteSafetyRevocationStore(Connection connection) {
        this.connection = Objects.requireNonNull(connection, "connection");
    }

    @Override
    public synchronized SafetyRevocation append(String consentId, UUID playerUuid, String bindingKey,
                                                SafetyTrigger triggerKind, String terminatedState,
                                                long revokedEffectBindingEpoch) {
        Objects.requireNonNull(consentId, "consentId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(bindingKey, "bindingKey");
        Objects.requireNonNull(triggerKind, "triggerKind");
        Objects.requireNonNull(terminatedState, "terminatedState");
        if (revokedEffectBindingEpoch < 1) {
            throw new IllegalArgumentException("revokedEffectBindingEpoch must be >= 1");
        }
        if (!terminatedState.equals("REVOKED") && !terminatedState.equals("REVOKED_STOPPED")) {
            throw new IllegalArgumentException("terminatedState must be REVOKED or REVOKED_STOPPED");
        }
        boolean wasAutoCommit;
        try {
            wasAutoCommit = connection.getAutoCommit();
        } catch (SQLException e) {
            throw new IllegalStateException("safety revocation connection unavailable", e);
        }
        boolean ownTransaction = wasAutoCommit;
        Savepoint savepoint = null;
        try {
            if (ownTransaction) {
                connection.setAutoCommit(false);
            } else {
                savepoint = connection.setSavepoint();
            }
            // Single-statement allocation: MAX(revocation_seq)+1 is computed under the
            // same write lock as the insert itself, so two connections cannot allocate
            // the same seq from a stale pre-read; RETURNING reports the row just written.
            long revocationSeq;
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO life_consent_safety_revocations(consent_id, revocation_seq, player_uuid, "
                        + "binding_key, trigger_kind, terminated_state, revoked_effect_binding_epoch) "
                        + "SELECT ?, COALESCE(MAX(revocation_seq), 0) + 1, ?, ?, ?, ?, ? "
                        + "FROM life_consent_safety_revocations "
                        + "RETURNING revocation_seq")) {
                ps.setString(1, consentId);
                ps.setString(2, playerUuid.toString().toLowerCase(Locale.ROOT));
                ps.setString(3, bindingKey);
                ps.setString(4, triggerKind.name());
                ps.setString(5, terminatedState);
                ps.setLong(6, revokedEffectBindingEpoch);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("safety revocation insert returned no revocation_seq");
                    }
                    revocationSeq = rs.getLong(1);
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO life_audit_log(recorded_at_ms, category, business_or_entity_id, "
                        + "player_uuid, reason_code, detail_json) "
                        + "VALUES(0,'CONSENT_SAFETY_REVOKED',?,?,?,?)")) {
                ps.setString(1, consentId);
                ps.setString(2, playerUuid.toString().toLowerCase(Locale.ROOT));
                ps.setString(3, "SAFETY_REVOKED");
                ps.setString(4, detailJson(consentId, revocationSeq, bindingKey, triggerKind,
                    terminatedState, revokedEffectBindingEpoch));
                ps.executeUpdate();
            }
            if (ownTransaction) {
                connection.commit();
            } else if (savepoint != null) {
                connection.releaseSavepoint(savepoint);
            }
            return new SafetyRevocation(consentId, revocationSeq, playerUuid, bindingKey,
                triggerKind, terminatedState, revokedEffectBindingEpoch);
        } catch (SQLException e) {
            rollbackQuietly(ownTransaction, savepoint, e);
            throw new IllegalStateException("failed to append safety revocation", e);
        } finally {
            if (ownTransaction) {
                restoreAutoCommitQuietly();
            }
        }
    }

    @Override
    public synchronized List<SafetyRevocation> all() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT consent_id, revocation_seq, player_uuid, binding_key, trigger_kind, "
                     + "terminated_state, revoked_effect_binding_epoch "
                     + "FROM life_consent_safety_revocations ORDER BY revocation_seq ASC")) {
            List<SafetyRevocation> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new SafetyRevocation(rs.getString(1), rs.getLong(2),
                    UUID.fromString(rs.getString(3)), rs.getString(4),
                    SafetyTrigger.valueOf(rs.getString(5)), rs.getString(6), rs.getLong(7)));
            }
            return List.copyOf(rows);
        } catch (SQLException e) {
            throw new IllegalStateException("failed to read safety revocations", e);
        }
    }

    private void rollbackQuietly(boolean ownTransaction, Savepoint savepoint, SQLException primary) {
        try {
            if (ownTransaction) {
                connection.rollback();
            } else if (savepoint != null) {
                connection.rollback(savepoint);
            }
        } catch (SQLException rollbackFailure) {
            primary.addSuppressed(rollbackFailure);
        }
    }

    private void restoreAutoCommitQuietly() {
        try {
            connection.setAutoCommit(true);
        } catch (SQLException ignored) {
            // Connection already unavailable; the original append outcome stands.
        }
    }

    private static String detailJson(String consentId, long revocationSeq, String bindingKey,
                                     SafetyTrigger triggerKind, String terminatedState,
                                     long revokedEffectBindingEpoch) {
        return "{\"consentId\":\"" + escapeJson(consentId) + "\""
            + ",\"revocationSeq\":" + revocationSeq
            + ",\"bindingKey\":\"" + escapeJson(bindingKey) + "\""
            + ",\"triggerKind\":\"" + triggerKind.name() + "\""
            + ",\"terminatedState\":\"" + escapeJson(terminatedState) + "\""
            + ",\"revokedEffectBindingEpoch\":" + revokedEffectBindingEpoch + "}";
    }

    private static String escapeJson(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
