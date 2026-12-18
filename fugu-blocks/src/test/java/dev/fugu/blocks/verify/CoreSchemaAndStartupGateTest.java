package dev.fugu.blocks.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.compat.VaultEconomyGate;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Core V1..V14 real schema + INIT_EMPTY 31-table/7-seed template, pre-send
 * {@code expected_core_payload_hash} parity with CurrencyCore, SINK two-leg
 * verification through an approved inspection copy only, layer-2 upstream
 * drain attestation, and the rank 1..7 startup gate chain (order enforced,
 * fail-closed, measured pass log only).
 */
class CoreSchemaAndStartupGateTest {

    @TempDir
    Path tempDir;

    private static final String BUYER = "123e4567-e89b-42d3-a456-426614174000";
    private static final Set<String> INTEGER_COLUMNS = Set.of(
            "version", "scale", "amount_contract_version", "control_epoch",
            "amount_minor", "balance_minor", "definition_version",
            "cumulative_online_ms", "pending_15", "pending_60", "claimed_15", "claimed_60",
            "target_n", "slot_index", "progress", "cumulative_uptime_ms", "current_day",
            "quantity", "jev_paused_until_epoch_sec", "marked_epoch_sec",
            "reputation", "count", "used", "posting_id", "id");

    @FunctionalInterface
    private interface SqlWork {
        void run(Connection connection) throws Exception;
    }

    /** Creates a fresh Core-shaped DB with the INIT_EMPTY seed template + customizer rows. */
    private Path createCoreDb(String name, SqlWork customizer) throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve(name));
        Path dbPath = dir.resolve("fugu-core.db");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            try (Statement st = connection.createStatement()) {
                for (var entry : CoreSchemaVerifier.EXPECTED_COLUMNS.entrySet()) {
                    StringBuilder ddl = new StringBuilder("CREATE TABLE \"")
                            .append(entry.getKey()).append("\" (");
                    boolean first = true;
                    for (String column : entry.getValue()) {
                        if (!first) {
                            ddl.append(", ");
                        }
                        first = false;
                        ddl.append('"').append(column).append("\" ");
                        if ("price".equals(column)) {
                            ddl.append("REAL");
                        } else if (INTEGER_COLUMNS.contains(column)) {
                            ddl.append("INTEGER");
                        } else {
                            ddl.append("TEXT");
                        }
                    }
                    ddl.append(')');
                    st.execute(ddl.toString());
                }
            }
            try (Statement st = connection.createStatement()) {
                for (int version = 1; version <= 14; version++) {
                    st.executeUpdate("INSERT INTO schema_history(version, description, applied_at_utc) "
                            + "VALUES (" + version + ", '"
                            + CoreSchemaVerifier.EXPECTED_SCHEMA_HISTORY.get(version - 1)
                            + "', '2026-01-01T00:00:00Z')");
                }
                st.executeUpdate("INSERT INTO control_contract(id, deployment_id, control_epoch,"
                        + " core_local_state, updated_at_utc) VALUES (1, 'dep-test', 3, 'ACTIVE', '2026-01-01T00:00:00Z')");
                st.executeUpdate("INSERT INTO currencies(currency_id, scale, amount_contract_version)"
                        + " VALUES ('fugu_coin', 2, 1)");
                st.executeUpdate("INSERT INTO accounts(account_id, player_id, account_kind, currency_id)"
                        + " VALUES ('system:source', NULL, 'SOURCE', 'fugu_coin')");
                st.executeUpdate("INSERT INTO accounts(account_id, player_id, account_kind, currency_id)"
                        + " VALUES ('system:sink', NULL, 'SINK', 'fugu_coin')");
                // Real FuguCore.open() seeds these two zero-balance system
                // balance_projections rows alongside the fixture accounts.
                st.executeUpdate("INSERT INTO balance_projections(account_id, currency_id, balance_minor)"
                        + " VALUES ('system:source', 'fugu_coin', 0)");
                st.executeUpdate("INSERT INTO balance_projections(account_id, currency_id, balance_minor)"
                        + " VALUES ('system:sink', 'fugu_coin', 0)");
                st.executeUpdate("INSERT INTO server_day_state(id, cumulative_uptime_ms, current_day,"
                        + " updated_at_utc) VALUES (1, 0, 1, '1970-01-01T00:00:00Z')");
                st.executeUpdate("INSERT INTO price_oracle_control(id, jev_paused_until_epoch_sec)"
                        + " VALUES (1, 0)");
                // Full frozen seed set (BASE_TABLE + oracle-base.csv union), P2-16.
                try (var ps = connection.prepareStatement(
                        "INSERT INTO price_oracle_catalog(target_id, price, version,"
                                + " updated_epoch_sec, last_proposal_id, updated_by)"
                                + " VALUES (?, ?, 0, 100, 'seed', 'core-seed')")) {
                    for (var seed : CoreSchemaVerifier.EXPECTED_PRICE_ORACLE_SEED_PRICES.entrySet()) {
                        ps.setString(1, seed.getKey());
                        ps.setDouble(2, seed.getValue());
                        ps.executeUpdate();
                    }
                }
            }
            customizer.run(connection);
        }
        return dbPath;
    }

    private SqliteReadOnlyOpener.InspectionCopySet copySetFor(Path original, String name) throws Exception {
        Path copyDir = Files.createDirectories(tempDir.resolve(name + "-copy"));
        Path copy = copyDir.resolve("fugu-core.db");
        Files.copy(original, copy);
        return new SqliteReadOnlyOpener.InspectionCopySet(
                "insp-" + name, "gen-" + name, copy, original);
    }

    @Test
    void initialEmpty31Tables7SeedsPassViaInspectionCopy() throws Exception {
        Path original = createCoreDb("core-init", connection -> {});
        var copySet = copySetFor(original, "core-init");
        var result = CoreSchemaVerifier.verifyInitialEmpty(
                original, copySet, new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertTrue(result.passed(), result.problems().toString());
        assertEquals(31, result.tableCounts().size());
        assertEquals(14L, (long) result.tableCounts().get("schema_history"));
        assertEquals(1L, (long) result.tableCounts().get("currencies"));
        assertEquals(2L, (long) result.tableCounts().get("accounts"));
        assertEquals(2L, (long) result.tableCounts().get("balance_projections"));
        assertEquals((long) CoreSchemaVerifier.EXPECTED_PRICE_ORACLE_SEED_PRICES.size(),
                (long) result.tableCounts().get("price_oracle_catalog"));
        assertEquals(0L, (long) result.tableCounts().get("operations"));
        // The original was never opened by the verifier.
        assertFalse(Files.exists(original.resolveSibling("fugu-core.db-wal")));
    }

    @Test
    void initialEmptyRejectsBusinessRowsAndBlocksLayerB() throws Exception {
        Path original = createCoreDb("core-dirty", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO operations(operation_id, idempotency_key, payload_hash,"
                        + " status, deployment_id, control_epoch, player_id, created_at_utc) VALUES"
                        + " ('op-1', 'fugu-blocks:sink:order-1', '" + "a".repeat(64)
                        + "', 'COMMITTED', 'dep-test', 3, '" + BUYER + "', '2026-01-01T00:00:00Z')");
                st.executeUpdate("INSERT INTO postings(operation_id, account_id, currency_id,"
                        + " amount_minor, leg_kind) VALUES ('op-1', 'system:sink', 'fugu_coin', 100, 'SINK')");
            }
        });
        var copySet = copySetFor(original, "core-dirty");
        var result = CoreSchemaVerifier.verifyInitialEmpty(
                original, copySet, new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(result.passed());
        assertTrue(result.problems().stream()
                .anyMatch(p -> p.contains("business-table-not-empty:operations")),
                result.problems().toString());
        assertTrue(result.problems().stream().anyMatch(p -> p.contains("layerB")),
                result.problems().toString());
    }

    @Test
    void initialEmptyRejectsMissingTableAndSeedDrift() throws Exception {
        Path original = createCoreDb("core-drift", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE currencies SET scale = 3");
                st.executeUpdate("INSERT INTO accounts(account_id, player_id, account_kind, currency_id)"
                        + " VALUES ('player:x', '" + BUYER + "', 'PLAYER', 'fugu_coin')");
            }
        });
        var copySet = copySetFor(original, "core-drift");
        var result = CoreSchemaVerifier.verifyInitialEmpty(
                original, copySet, new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(result.passed());
        assertTrue(result.problems().stream().anyMatch(p -> p.contains("currencies")),
                result.problems().toString());
        assertTrue(result.problems().stream().anyMatch(p -> p.contains("accounts")),
                result.problems().toString());
    }

    @Test
    void initialEmptyRejectsCatalogAndSeedDrift() throws Exception {
        // P2-16: repriced catalog seed.
        Path repriced = createCoreDb("core-cat-price", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE price_oracle_catalog SET price = price + 1"
                        + " WHERE target_id = 'minecraft:diamond'");
            }
        });
        var repricedResult = CoreSchemaVerifier.verifyInitialEmpty(
                repriced, copySetFor(repriced, "core-cat-price"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(repricedResult.passed());
        assertTrue(repricedResult.problems().stream()
                        .anyMatch(p -> p.contains("price_oracle_catalog-seed-set-mismatch")),
                repricedResult.problems().toString());

        // Missing catalog seed row.
        Path missingRow = createCoreDb("core-cat-missing", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("DELETE FROM price_oracle_catalog WHERE target_id = 'minecraft:stone'");
            }
        });
        var missingResult = CoreSchemaVerifier.verifyInitialEmpty(
                missingRow, copySetFor(missingRow, "core-cat-missing"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(missingResult.passed());
        assertTrue(missingResult.problems().stream()
                        .anyMatch(p -> p.contains("price_oracle_catalog-seed-set-mismatch")
                                && p.contains("missing=1")),
                missingResult.problems().toString());

        // Extra (seed-shaped but unlisted) catalog row.
        Path extraRow = createCoreDb("core-cat-extra", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO price_oracle_catalog(target_id, price, version,"
                        + " updated_epoch_sec, last_proposal_id, updated_by)"
                        + " VALUES ('minecraft:fake_item', 1.0, 0, 100, 'seed', 'core-seed')");
            }
        });
        var extraResult = CoreSchemaVerifier.verifyInitialEmpty(
                extraRow, copySetFor(extraRow, "core-cat-extra"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(extraResult.passed());
        assertTrue(extraResult.problems().stream()
                        .anyMatch(p -> p.contains("price_oracle_catalog-seed-set-mismatch")
                                && p.contains("extra=1")),
                extraResult.problems().toString());

        // server_day_state drift: wrong current_day under id=1.
        Path dayDrift = createCoreDb("core-day-drift", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE server_day_state SET current_day = 2 WHERE id = 1");
            }
        });
        var dayResult = CoreSchemaVerifier.verifyInitialEmpty(
                dayDrift, copySetFor(dayDrift, "core-day-drift"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(dayResult.passed());
        assertTrue(dayResult.problems().stream()
                        .anyMatch(p -> p.contains("server_day_state-template-mismatch")),
                dayResult.problems().toString());

        // control_contract under a non-1 id (count is still 1).
        Path controlDrift = createCoreDb("core-control-drift", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE control_contract SET id = 2 WHERE id = 1");
            }
        });
        var controlResult = CoreSchemaVerifier.verifyInitialEmpty(
                controlDrift, copySetFor(controlDrift, "core-control-drift"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(controlResult.passed());
        assertTrue(controlResult.problems().stream()
                        .anyMatch(p -> p.contains("control_contract-missing-id-1")),
                controlResult.problems().toString());
    }

    @Test
    void initialEmptyAllowsPositiveUptimeWithDay1() throws Exception {
        // Real Paper run + clean stop flush advances cumulative_uptime_ms
        // while current_day stays 1: that is still the INIT_EMPTY template.
        Path original = createCoreDb("core-uptime-positive", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE server_day_state SET cumulative_uptime_ms = 123456,"
                        + " current_day = 1 WHERE id = 1");
            }
        });
        var result = CoreSchemaVerifier.verifyInitialEmpty(
                original, copySetFor(original, "core-uptime-positive"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertTrue(result.passed(), result.problems().toString());
    }

    @Test
    void initialEmptyRejectsNegativeUptime() throws Exception {
        Path original = createCoreDb("core-uptime-negative", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE server_day_state SET cumulative_uptime_ms = -1"
                        + " WHERE id = 1");
            }
        });
        var result = CoreSchemaVerifier.verifyInitialEmpty(
                original, copySetFor(original, "core-uptime-negative"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(result.passed());
        assertTrue(result.problems().stream()
                        .anyMatch(p -> p.contains("server_day_state-template-mismatch")),
                result.problems().toString());
    }

    @Test
    void initialEmptyRejectsExtraNonZeroOrMissingBalanceProjection() throws Exception {
        // Extra projection row.
        Path extra = createCoreDb("core-balance-extra", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO balance_projections(account_id, currency_id,"
                        + " balance_minor) VALUES ('player:x', 'fugu_coin', 0)");
            }
        });
        var extraResult = CoreSchemaVerifier.verifyInitialEmpty(
                extra, copySetFor(extra, "core-balance-extra"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(extraResult.passed());
        assertTrue(extraResult.problems().stream()
                        .anyMatch(p -> p.contains("balance_projections")),
                extraResult.problems().toString());

        // Non-zero balance on a seeded system row.
        Path nonZero = createCoreDb("core-balance-nonzero", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE balance_projections SET balance_minor = 100"
                        + " WHERE account_id = 'system:sink'");
            }
        });
        var nonZeroResult = CoreSchemaVerifier.verifyInitialEmpty(
                nonZero, copySetFor(nonZero, "core-balance-nonzero"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(nonZeroResult.passed());
        assertTrue(nonZeroResult.problems().stream()
                        .anyMatch(p -> p.contains("balance_projections-template-mismatch")),
                nonZeroResult.problems().toString());

        // Missing seeded system row.
        Path missing = createCoreDb("core-balance-missing", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("DELETE FROM balance_projections"
                        + " WHERE account_id = 'system:source'");
            }
        });
        var missingResult = CoreSchemaVerifier.verifyInitialEmpty(
                missing, copySetFor(missing, "core-balance-missing"),
                new CoreSchemaVerifier.ExpectedControl("dep-test", 3L));
        assertFalse(missingResult.passed());
        assertTrue(missingResult.problems().stream()
                        .anyMatch(p -> p.contains("balance_projections")),
                missingResult.problems().toString());
    }

    @Test
    void directOriginalWalVerificationIsRefused() throws Exception {
        Path original = createCoreDb("core-direct", connection -> {});
        assertThrows(IllegalStateException.class,
                () -> CoreSchemaVerifier.verifyInitialEmptyDirectPath(original));
        assertThrows(IllegalStateException.class,
                () -> SqliteReadOnlyOpener.openRunningCoreDbOriginalWal(original));
        assertThrows(NullPointerException.class,
                () -> CoreSchemaVerifier.verifyInitialEmpty(
                        original,
                        (SqliteReadOnlyOpener.InspectionCopySet) null,
                        new CoreSchemaVerifier.ExpectedControl("dep-test", 3L)));
    }

    @Test
    void expectedCorePayloadHashMatchesCurrencyCoreFormula() {
        String key = "fugu-blocks:sink:order-9";
        String expected = Sha256.hexOfUtf8(
                "sink|" + key + "|" + BUYER + "|fugu_coin|150000|register_paid");
        assertEquals(expected, CoreSchemaVerifier.computeExpectedCorePayloadHash(
                key, BUYER, 150000L, "register_paid"));
        assertTrue(CoreSchemaVerifier.matchesExpectedCorePayloadHash(
                expected, key, BUYER, 150000L, "register_paid"));
        assertFalse(CoreSchemaVerifier.matchesExpectedCorePayloadHash(
                expected, key, BUYER, 250000L, "register_paid"));
        // Null reason is normalised to "" exactly like CurrencyCore.
        assertEquals(
                CoreSchemaVerifier.computeExpectedCorePayloadHash(key, BUYER, 100L, ""),
                CoreSchemaVerifier.computeExpectedCorePayloadHash(key, BUYER, 100L, null));
    }

    @Test
    void sinkOperationTwoLegsVerifiedViaCopySetOnly() throws Exception {
        String key = "fugu-blocks:sink:order-9";
        String hash = CoreSchemaVerifier.computeExpectedCorePayloadHash(
                key, BUYER, 150000L, "register_paid");
        Path original = createCoreDb("core-sink", connection -> {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("INSERT INTO accounts(account_id, player_id, account_kind, currency_id)"
                        + " VALUES ('" + BUYER + "', '" + BUYER + "', 'PLAYER', 'fugu_coin')");
                st.executeUpdate("INSERT INTO operations(operation_id, idempotency_key, payload_hash,"
                        + " status, deployment_id, control_epoch, player_id, created_at_utc) VALUES"
                        + " ('op-sink-1', '" + key + "', '" + hash + "', 'COMMITTED', 'dep-test', 3,"
                        + " '" + BUYER + "', '2026-01-01T00:00:00Z')");
                st.executeUpdate("INSERT INTO postings(operation_id, account_id, currency_id,"
                        + " amount_minor, leg_kind) VALUES ('op-sink-1', '" + BUYER
                        + "', 'fugu_coin', -150000, 'SINK')");
                st.executeUpdate("INSERT INTO postings(operation_id, account_id, currency_id,"
                        + " amount_minor, leg_kind) VALUES ('op-sink-1', 'system:sink',"
                        + " 'fugu_coin', 150000, 'SINK')");
            }
        });
        var copySet = copySetFor(original, "core-sink");
        var ok = CoreSchemaVerifier.verifySinkOperation(
                copySet, key, BUYER, 150000L, "register_paid", "dep-test", 3L);
        assertTrue(ok.passed(), ok.problems().toString());

        // Tamper one leg in the copy: verification must fail.
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + copySet.dbPath())) {
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("UPDATE postings SET amount_minor = -149999"
                        + " WHERE account_id = '" + BUYER + "'");
            }
        }
        var broken = CoreSchemaVerifier.verifySinkOperation(
                copySet, key, BUYER, 150000L, "register_paid", "dep-test", 3L);
        assertFalse(broken.passed());
        assertTrue(broken.problems().stream().anyMatch(p -> p.contains("legs")),
                broken.problems().toString());
    }

    // ------------------------------------------------------ upstream attestation

    private static UpstreamDrainAttestationVerifier.Expected expectedAttestation(long now) {
        return new UpstreamDrainAttestationVerifier.Expected(
                "dep-test", 3L, "cfg-1", "run-1", "controller-1", now);
    }

    private static String validAttestationJson() {
        return UpstreamDrainAttestationVerifier.mintJson(
                "att-1", "dep-test", 3L, "cfg-1", "run-1", "controller-1",
                "DRAINED", true, true, 5L, 1000L, 2000L);
    }

    @Test
    void upstreamDrainAttestationValidAndBindingMismatchesFail() throws Exception {
        var ok = UpstreamDrainAttestationVerifier.verifyJson(
                validAttestationJson(), expectedAttestation(1500L));
        assertTrue(ok.passed(), ok.problems().toString());
        assertEquals(null, ok.gateCode());

        Path file = tempDir.resolve("upstream-drain-attestation.json");
        Files.writeString(file, validAttestationJson());
        assertTrue(UpstreamDrainAttestationVerifier.verify(file, expectedAttestation(1500L))
                .passed());
        assertFalse(UpstreamDrainAttestationVerifier.verify(
                tempDir.resolve("missing.json"), expectedAttestation(1500L)).passed());

        var expired = UpstreamDrainAttestationVerifier.verifyJson(
                validAttestationJson(), expectedAttestation(2000L));
        assertFalse(expired.passed());
        assertTrue(expired.problems().stream().anyMatch(p -> p.contains("expired")));
        assertEquals("GATE_INNER_UPSTREAM_DRAIN_UNPROVED", expired.gateCode());

        var wrongProfile = UpstreamDrainAttestationVerifier.verifyJson(
                validAttestationJson(),
                new UpstreamDrainAttestationVerifier.Expected(
                        "dep-test", 3L, "cfg-other", "run-1", "controller-1", 1500L));
        assertFalse(wrongProfile.passed());
        assertTrue(wrongProfile.problems().stream().anyMatch(p -> p.contains("config-profile")));

        String notDrained = UpstreamDrainAttestationVerifier.mintJson(
                "att-2", "dep-test", 3L, "cfg-1", "run-1", "controller-1",
                "DRAINING", true, true, 5L, 1000L, 2000L);
        var drainState = UpstreamDrainAttestationVerifier.verifyJson(
                notDrained, expectedAttestation(1500L));
        assertFalse(drainState.passed());
        assertTrue(drainState.problems().stream().anyMatch(p -> p.contains("drain-state")));

        String tamperedProof = validAttestationJson().replaceFirst(
                "\"proofSha256\":\"[0-9a-f]", "\"proofSha256\":\"0");
        if (tamperedProof.equals(validAttestationJson())) {
            tamperedProof = validAttestationJson().replaceFirst(
                    "\"proofSha256\":\"", "\"proofSha256\":\"0");
        }
        var proof = UpstreamDrainAttestationVerifier.verifyJson(
                tamperedProof, expectedAttestation(1500L));
        assertFalse(proof.passed());
        assertTrue(proof.problems().stream().anyMatch(p -> p.contains("proof")),
                proof.problems().toString());
    }

    @Test
    void upstreamDrainAttestationStrictKeysAdmissionGenAndHmac() {
        // P2-18: unknown keys rejected.
        String valid = validAttestationJson();
        String withUnknown = valid.substring(0, valid.length() - 1) + ",\"evilKey\":1}";
        var unknown = UpstreamDrainAttestationVerifier.verifyJson(
                withUnknown, expectedAttestation(1500L));
        assertFalse(unknown.passed());
        assertTrue(unknown.problems().stream().anyMatch(p -> p.contains("unknown")
                || p.contains("evilKey")), unknown.problems().toString());

        // admissionGen pinned expectation.
        var genMismatch = UpstreamDrainAttestationVerifier.verifyJson(
                valid, expectedAttestation(1500L).withAdmissionGen(6L));
        assertFalse(genMismatch.passed());
        assertTrue(genMismatch.problems().stream().anyMatch(p -> p.contains("admission-gen")),
                genMismatch.problems().toString());
        assertTrue(UpstreamDrainAttestationVerifier.verifyJson(
                valid, expectedAttestation(1500L).withAdmissionGen(5L)).passed());

        // HMAC-sealed attestation: correct secret passes, wrong/missing fails,
        // and the no-secret default refuses to ignore the HMAC field.
        byte[] secret = "test-hmac-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String sealed = UpstreamDrainAttestationVerifier.mintJson(
                "att-1", "dep-test", 3L, "cfg-1", "run-1", "controller-1",
                "DRAINED", true, true, 5L, 1000L, 2000L, secret);
        assertTrue(UpstreamDrainAttestationVerifier.verifyJson(
                sealed, expectedAttestation(1500L), secret).passed());
        var wrongSecret = UpstreamDrainAttestationVerifier.verifyJson(
                sealed, expectedAttestation(1500L),
                "other-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertFalse(wrongSecret.passed());
        assertTrue(wrongSecret.problems().stream().anyMatch(p -> p.contains("hmac")),
                wrongSecret.problems().toString());
        var noSecretDefault = UpstreamDrainAttestationVerifier.verifyJson(
                sealed, expectedAttestation(1500L));
        assertFalse(noSecretDefault.passed());
        assertTrue(noSecretDefault.problems().stream()
                .anyMatch(p -> p.contains("hmac-unverified")), noSecretDefault.problems().toString());
        // Secret supplied but attestation carries no HMAC field: fail.
        var hmacRequired = UpstreamDrainAttestationVerifier.verifyJson(
                valid, expectedAttestation(1500L), secret);
        assertFalse(hmacRequired.passed());
        assertTrue(hmacRequired.problems().stream().anyMatch(p -> p.contains("hmac-missing")),
                hmacRequired.problems().toString());
        // Empty secret is a verification failure, not a silent pass.
        assertFalse(UpstreamDrainAttestationVerifier.verifyJson(
                sealed, expectedAttestation(1500L), new byte[0]).passed());
        // Tampered HMAC value fails even with the right secret.
        String tamperedHmac = sealed.replaceFirst(
                "\"proofHmacSha256\":\"[0-9a-f]", "\"proofHmacSha256\":\"0");
        if (tamperedHmac.equals(sealed)) {
            tamperedHmac = sealed.replaceFirst("\"proofHmacSha256\":\"", "\"proofHmacSha256\":\"0");
        }
        var tampered = UpstreamDrainAttestationVerifier.verifyJson(
                tamperedHmac, expectedAttestation(1500L), secret);
        assertFalse(tampered.passed());
        assertTrue(tampered.problems().stream().anyMatch(p -> p.contains("hmac-mismatch")),
                tampered.problems().toString());
    }

    @Test
    void upstreamDrainAttestationPathMissingSecretFailsClosed() throws Exception {
        Path file = tempDir.resolve("upstream-drain-attestation-hmac.json");
        Files.writeString(file, validAttestationJson());

        var nullSecret = UpstreamDrainAttestationVerifier.verify(
                file, expectedAttestation(1500L), null);
        assertFalse(nullSecret.passed());
        assertEquals(List.of("hmac-secret-missing"), nullSecret.problems());
        assertEquals(null, nullSecret.attestation());

        var emptySecret = UpstreamDrainAttestationVerifier.verify(
                file, expectedAttestation(1500L), new byte[0]);
        assertFalse(emptySecret.passed());
        assertEquals(List.of("hmac-secret-missing"), emptySecret.problems());
        assertEquals(null, emptySecret.attestation());
    }

    // ------------------------------------------------------------ gate chain

    private static StartupGateChain.SimpleGate countingGate(
            int rank, boolean pass, List<Integer> calls) {
        return new StartupGateChain.SimpleGate(rank, () -> {
            calls.add(rank);
            return pass
                    ? StartupGateChain.GateOutcome.pass()
                    : StartupGateChain.GateOutcome.fail(
                            StartupGateChain.codeForRank(rank), "fail-" + rank);
        });
    }

    @Test
    void gateChainStopsAtFirstFailureAndOnlyLogsRealPasses() {
        List<Integer> calls = new ArrayList<>();
        List<String> log = new ArrayList<>();
        var chain = StartupGateChain.of(log::add,
                countingGate(1, true, calls),
                countingGate(2, true, calls),
                countingGate(3, false, calls),
                countingGate(4, true, calls),
                countingGate(5, true, calls),
                countingGate(6, true, calls),
                countingGate(7, true, calls));
        var result = chain.run();
        assertFalse(result.passed());
        assertEquals(List.of(1, 2), result.passedRanks());
        assertEquals(List.of(1, 2, 3), calls, "later gates must never be evaluated");
        assertEquals(3, result.executed().size());
        assertEquals(StartupGateChain.CODE_RANK3, result.firstFailure().gateCode());
        assertEquals(List.of(
                "GATE_PASSED rank=1", "GATE_PASSED rank=2", "GATE_FAILED rank=3 code="
                        + StartupGateChain.CODE_RANK3), log);
    }

    @Test
    void gateChainAllPassAndConstructionOrderEnforced() {
        List<Integer> calls = new ArrayList<>();
        List<String> log = new ArrayList<>();
        var chain = StartupGateChain.of(log::add,
                countingGate(1, true, calls), countingGate(2, true, calls),
                countingGate(3, true, calls), countingGate(4, true, calls),
                countingGate(5, true, calls), countingGate(6, true, calls),
                countingGate(7, true, calls));
        var result = chain.run();
        assertTrue(result.passed());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), result.passedRanks());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), calls);
        assertEquals(7, log.size());

        assertThrows(IllegalArgumentException.class, () -> StartupGateChain.of(
                countingGate(2, true, calls), countingGate(1, true, calls),
                countingGate(3, true, calls), countingGate(4, true, calls),
                countingGate(5, true, calls), countingGate(6, true, calls),
                countingGate(7, true, calls)));
        assertThrows(IllegalArgumentException.class, () -> StartupGateChain.of(
                countingGate(1, true, calls), countingGate(2, true, calls),
                countingGate(3, true, calls), countingGate(4, true, calls),
                countingGate(5, true, calls), countingGate(6, true, calls)));
    }

    @Test
    void gateChainRewritesNoncanonicalFailureCodes() {
        // P2-17: a rank-3 gate reporting another rank's code is rewritten to
        // the canonical rank-3 code (original preserved in reasons).
        List<Integer> calls = new ArrayList<>();
        var wrongCode = new StartupGateChain.SimpleGate(3, () -> {
            calls.add(3);
            return StartupGateChain.GateOutcome.fail(
                    StartupGateChain.CODE_RANK2, "wrong-rank-code");
        });
        var chain = StartupGateChain.of(
                countingGate(1, true, calls), countingGate(2, true, calls), wrongCode,
                countingGate(4, true, calls), countingGate(5, true, calls),
                countingGate(6, true, calls), countingGate(7, true, calls));
        var result = chain.run();
        assertFalse(result.passed());
        assertEquals(StartupGateChain.CODE_RANK3, result.firstFailure().gateCode());
        assertTrue(result.firstFailure().reasons().stream()
                        .anyMatch(r -> r.contains("noncanonical-gate-code:"
                                + StartupGateChain.CODE_RANK2)),
                result.firstFailure().reasons().toString());
        assertEquals(List.of(1, 2, 3), calls);

        // Canonical sets per rank (rank 5 two-choice, rank 2 observed code).
        assertEquals(Set.of(StartupGateChain.CODE_RANK5_ANCHOR, StartupGateChain.CODE_RANK5_RESIDUAL),
                StartupGateChain.canonicalCodesForRank(5));
        assertTrue(StartupGateChain.isCanonicalFailureCode(2, "OBSERVED_DEPENDENCY_LOAD_HALT"));
        assertFalse(StartupGateChain.isCanonicalFailureCode(3, StartupGateChain.CODE_RANK2));
        assertFalse(StartupGateChain.isCanonicalFailureCode(5, StartupGateChain.CODE_RANK3));
    }

    @Test
    void gateChainKeepsCanonicalRank2ObservedAndRank5ResidualCodes() {
        List<Integer> calls = new ArrayList<>();
        // Rank 2 observed dependency-load halt passes canonical validation as-is.
        var rank2 = StartupGateChain.rank2VaultGate(
                () -> VaultEconomyGate.Observation.OBSERVED_DEPENDENCY_LOAD_HALT);
        var chain2 = StartupGateChain.of(
                countingGate(1, true, calls), rank2,
                countingGate(3, true, calls), countingGate(4, true, calls),
                countingGate(5, true, calls), countingGate(6, true, calls),
                countingGate(7, true, calls));
        var result2 = chain2.run();
        assertFalse(result2.passed());
        assertEquals("OBSERVED_DEPENDENCY_LOAD_HALT", result2.firstFailure().gateCode());

        // Rank 5 residual code is canonical and survives unchanged.
        var residualReport = StartupClassificationReport.halt(
                HaltCode.RESIDUAL_UNFINISHED,
                List.of(HaltCode.RESIDUAL_UNFINISHED.haltCode()), List.of());
        var rank5 = StartupGateChain.rank5ClassificationGate(() -> residualReport);
        var chain5 = StartupGateChain.of(
                countingGate(1, true, calls), countingGate(2, true, calls),
                countingGate(3, true, calls), countingGate(4, true, calls), rank5,
                countingGate(6, true, calls), countingGate(7, true, calls));
        var result5 = chain5.run();
        assertFalse(result5.passed());
        assertEquals(StartupGateChain.CODE_RANK5_RESIDUAL, result5.firstFailure().gateCode());
        assertEquals(List.of(1, 2, 3, 4), result5.passedRanks());
    }

    @Test
    void gateChainAdaptersMapRank2Rank5Rank7Codes() {
        // Rank 2: dependency-load halt is its own observed code, never a pass.
        var rank2Halt = StartupGateChain.rank2VaultGate(
                () -> VaultEconomyGate.Observation.OBSERVED_DEPENDENCY_LOAD_HALT).evaluate();
        assertFalse(rank2Halt.passed());
        assertEquals("OBSERVED_DEPENDENCY_LOAD_HALT", rank2Halt.gateCode());
        var rank2Ready = StartupGateChain.rank2VaultGate(
                () -> VaultEconomyGate.Observation.VAULT_READY).evaluate();
        assertTrue(rank2Ready.passed());

        // Rank 5: NORMAL_START passes; residual maps to the residual code.
        var rank5Ok = StartupGateChain.rank5ClassificationGate(
                StartupClassificationReport::normalStart).evaluate();
        assertTrue(rank5Ok.passed());
        var residualReport = StartupClassificationReport.halt(
                HaltCode.RESIDUAL_UNFINISHED,
                List.of(HaltCode.RESIDUAL_UNFINISHED.haltCode()), List.of());
        var rank5Residual = StartupGateChain.rank5ClassificationGate(
                () -> residualReport).evaluate();
        assertFalse(rank5Residual.passed());
        assertEquals(StartupGateChain.CODE_RANK5_RESIDUAL, rank5Residual.gateCode());

        // Rank 7: attestation verdict maps onto the drain gate code.
        var rank7Ok = StartupGateChain.rank7UpstreamDrainGate(
                () -> UpstreamDrainAttestationVerifier.verifyJson(
                        validAttestationJson(), expectedAttestation(1500L))).evaluate();
        assertTrue(rank7Ok.passed());
        var rank7Bad = StartupGateChain.rank7UpstreamDrainGate(
                () -> UpstreamDrainAttestationVerifier.verifyJson(
                        validAttestationJson(), expectedAttestation(9999L))).evaluate();
        assertFalse(rank7Bad.passed());
        assertEquals(StartupGateChain.CODE_RANK7, rank7Bad.gateCode());
    }
}
