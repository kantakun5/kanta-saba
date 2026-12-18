package dev.fugu.blocks.verify;

import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Layer-2 {@code upstream-drain-attestation.json} verifier (B-233b design
 * 1.2 rank 7 / 6.2): proves the upstream side drained every receiver before
 * the {@code ControlPlane} switch. The attestation is layer-2 runtime
 * evidence (never part of the layer-1 {@code configProfileId}), carries an
 * expiry, and is bound by SHA-256 over its canonical field source to the
 * expected deployment / control epoch / config profile / run execution /
 * upstream controller. Any mismatch, expiry, missing drain flag or digest
 * failure is {@code GATE_INNER_UPSTREAM_DRAIN_UNPROVED} territory: fail closed.
 */
public final class UpstreamDrainAttestationVerifier {
    private UpstreamDrainAttestationVerifier() {}

    public static final String GATE_CODE = "GATE_INNER_UPSTREAM_DRAIN_UNPROVED";
    public static final String REQUIRED_DRAIN_STATE = "DRAINED";

    /**
     * Expected binding values supplied by the plugin/supervisor lanes.
     * {@code expectedAdmissionGen} (nullable) pins the attestation's
     * {@code admissionGen} when non-null; null skips that one comparison.
     */
    public record Expected(
            String deploymentId,
            long controlEpoch,
            String configProfileId,
            String runExecutionId,
            String upstreamControllerId,
            long nowEpochSec,
            Long expectedAdmissionGen) {

        public Expected {
            requireValue(deploymentId, "deploymentId");
            requireValue(configProfileId, "configProfileId");
            requireValue(runExecutionId, "runExecutionId");
            requireValue(upstreamControllerId, "upstreamControllerId");
            if (controlEpoch < 0 || nowEpochSec < 0) {
                throw new IllegalArgumentException("controlEpoch/nowEpochSec must be >= 0");
            }
            if (expectedAdmissionGen != null && expectedAdmissionGen < 0) {
                throw new IllegalArgumentException("expectedAdmissionGen must be >= 0");
            }
        }

        /** Legacy constructor without an admissionGen expectation (compatible with existing callers). */
        public Expected(
                String deploymentId,
                long controlEpoch,
                String configProfileId,
                String runExecutionId,
                String upstreamControllerId,
                long nowEpochSec) {
            this(deploymentId, controlEpoch, configProfileId, runExecutionId, upstreamControllerId,
                    nowEpochSec, null);
        }

        /** Copy with an exact admissionGen expectation. */
        public Expected withAdmissionGen(long admissionGen) {
            return new Expected(deploymentId, controlEpoch, configProfileId, runExecutionId,
                    upstreamControllerId, nowEpochSec, admissionGen);
        }

        private static void requireValue(String value, String field) {
            if (value == null || value.isBlank() || value.contains("|") || value.contains("\n")) {
                throw new IllegalArgumentException(field + " must be a non-blank token without '|'");
            }
        }
    }

    /** Parsed attestation fields (proof digest excluded from the canonical source). */
    public record Attestation(
            String attestationId,
            String deploymentId,
            long controlEpoch,
            String configProfileId,
            String runExecutionId,
            String upstreamControllerId,
            String drainState,
            boolean allReceiversDrained,
            boolean blocksAdmissionClosed,
            long admissionGen,
            long issuedEpochSec,
            long expiresEpochSec,
            String proofSha256,
            String proofHmacSha256) {

        /** Legacy constructor without an HMAC proof (null HMAC). */
        public Attestation(
                String attestationId,
                String deploymentId,
                long controlEpoch,
                String configProfileId,
                String runExecutionId,
                String upstreamControllerId,
                String drainState,
                boolean allReceiversDrained,
                boolean blocksAdmissionClosed,
                long admissionGen,
                long issuedEpochSec,
                long expiresEpochSec,
                String proofSha256) {
            this(attestationId, deploymentId, controlEpoch, configProfileId, runExecutionId,
                    upstreamControllerId, drainState, allReceiversDrained, blocksAdmissionClosed,
                    admissionGen, issuedEpochSec, expiresEpochSec, proofSha256, null);
        }
    }

    public record VerificationResult(
            boolean passed, List<String> problems, Attestation attestation) {

        public VerificationResult {
            problems = List.copyOf(problems);
        }

        public String gateCode() {
            return passed ? null : GATE_CODE;
        }
    }

    /**
     * Canonical proof source: every field except {@code proofSha256}, joined
     * in this fixed order. The supervisor computes the same source; tests use
     * {@link #mintJson} to fabricate valid attestations.
     */
    public static String canonicalProofSource(
            String attestationId,
            String deploymentId,
            long controlEpoch,
            String configProfileId,
            String runExecutionId,
            String upstreamControllerId,
            String drainState,
            boolean allReceiversDrained,
            boolean blocksAdmissionClosed,
            long admissionGen,
            long issuedEpochSec,
            long expiresEpochSec) {
        return String.join("|",
                "upstream-drain-attestation-v1",
                attestationId,
                deploymentId,
                Long.toString(controlEpoch),
                configProfileId,
                runExecutionId,
                upstreamControllerId,
                drainState,
                Boolean.toString(allReceiversDrained),
                Boolean.toString(blocksAdmissionClosed),
                Long.toString(admissionGen),
                Long.toString(issuedEpochSec),
                Long.toString(expiresEpochSec));
    }

    public static String computeProofSha256(
            String attestationId, String deploymentId, long controlEpoch,
            String configProfileId, String runExecutionId, String upstreamControllerId,
            String drainState, boolean allReceiversDrained, boolean blocksAdmissionClosed,
            long admissionGen, long issuedEpochSec, long expiresEpochSec) {
        return Sha256.hexOfUtf8(canonicalProofSource(
                attestationId, deploymentId, controlEpoch, configProfileId, runExecutionId,
                upstreamControllerId, drainState, allReceiversDrained, blocksAdmissionClosed,
                admissionGen, issuedEpochSec, expiresEpochSec));
    }

    /** HMAC-SHA256 (lowercase hex) of a canonical proof source under {@code hmacSecret}. */
    public static String computeProofHmacSha256(byte[] hmacSecret, String canonicalProofSource) {
        Objects.requireNonNull(hmacSecret, "hmacSecret");
        Objects.requireNonNull(canonicalProofSource, "canonicalProofSource");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacSecret, "HmacSHA256"));
            byte[] raw = mac.doFinal(canonicalProofSource.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : raw) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }

    /** HMAC over the canonical proof source built from the attestation fields. */
    public static String computeProofHmacSha256(
            byte[] hmacSecret,
            String attestationId, String deploymentId, long controlEpoch,
            String configProfileId, String runExecutionId, String upstreamControllerId,
            String drainState, boolean allReceiversDrained, boolean blocksAdmissionClosed,
            long admissionGen, long issuedEpochSec, long expiresEpochSec) {
        return computeProofHmacSha256(hmacSecret, canonicalProofSource(
                attestationId, deploymentId, controlEpoch, configProfileId, runExecutionId,
                upstreamControllerId, drainState, allReceiversDrained, blocksAdmissionClosed,
                admissionGen, issuedEpochSec, expiresEpochSec));
    }

    /** Mints a correctly proofed attestation JSON (supervisor/test fixture). */
    public static String mintJson(
            String attestationId, String deploymentId, long controlEpoch,
            String configProfileId, String runExecutionId, String upstreamControllerId,
            String drainState, boolean allReceiversDrained, boolean blocksAdmissionClosed,
            long admissionGen, long issuedEpochSec, long expiresEpochSec) {
        String proof = computeProofSha256(
                attestationId, deploymentId, controlEpoch, configProfileId, runExecutionId,
                upstreamControllerId, drainState, allReceiversDrained, blocksAdmissionClosed,
                admissionGen, issuedEpochSec, expiresEpochSec);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("attestationId", attestationId);
        fields.put("deploymentId", deploymentId);
        fields.put("controlEpoch", controlEpoch);
        fields.put("configProfileId", configProfileId);
        fields.put("runExecutionId", runExecutionId);
        fields.put("upstreamControllerId", upstreamControllerId);
        fields.put("drainState", drainState);
        fields.put("allReceiversDrained", allReceiversDrained);
        fields.put("blocksAdmissionClosed", blocksAdmissionClosed);
        fields.put("admissionGen", admissionGen);
        fields.put("issuedEpochSec", issuedEpochSec);
        fields.put("expiresEpochSec", expiresEpochSec);
        fields.put("proofSha256", proof);
        return flatJson(fields);
    }

    /** Mints an HMAC-sealed attestation JSON (supervisor/test fixture). */
    public static String mintJson(
            String attestationId, String deploymentId, long controlEpoch,
            String configProfileId, String runExecutionId, String upstreamControllerId,
            String drainState, boolean allReceiversDrained, boolean blocksAdmissionClosed,
            long admissionGen, long issuedEpochSec, long expiresEpochSec,
            byte[] hmacSecret) {
        Objects.requireNonNull(hmacSecret, "hmacSecret");
        String proof = computeProofSha256(
                attestationId, deploymentId, controlEpoch, configProfileId, runExecutionId,
                upstreamControllerId, drainState, allReceiversDrained, blocksAdmissionClosed,
                admissionGen, issuedEpochSec, expiresEpochSec);
        String hmac = computeProofHmacSha256(hmacSecret,
                attestationId, deploymentId, controlEpoch, configProfileId, runExecutionId,
                upstreamControllerId, drainState, allReceiversDrained, blocksAdmissionClosed,
                admissionGen, issuedEpochSec, expiresEpochSec);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("attestationId", attestationId);
        fields.put("deploymentId", deploymentId);
        fields.put("controlEpoch", controlEpoch);
        fields.put("configProfileId", configProfileId);
        fields.put("runExecutionId", runExecutionId);
        fields.put("upstreamControllerId", upstreamControllerId);
        fields.put("drainState", drainState);
        fields.put("allReceiversDrained", allReceiversDrained);
        fields.put("blocksAdmissionClosed", blocksAdmissionClosed);
        fields.put("admissionGen", admissionGen);
        fields.put("issuedEpochSec", issuedEpochSec);
        fields.put("expiresEpochSec", expiresEpochSec);
        fields.put("proofSha256", proof);
        fields.put("proofHmacSha256", hmac);
        return flatJson(fields);
    }

    /** Exact attestation key set (13 proofed fields + optional HMAC field). */
    private static final Set<String> ATTESTATION_KEYS = Set.of(
            "attestationId", "deploymentId", "controlEpoch", "configProfileId", "runExecutionId",
            "upstreamControllerId", "drainState", "allReceiversDrained", "blocksAdmissionClosed",
            "admissionGen", "issuedEpochSec", "expiresEpochSec", "proofSha256", "proofHmacSha256");

    /** Verifies an attestation file (layer-2 path from config). */
    public static VerificationResult verify(Path attestationPath, Expected expected) {
        return verify(attestationPath, expected, null, false);
    }

    /** Verifies an attestation file including its HMAC-SHA256 proof under {@code hmacSecret}. */
    public static VerificationResult verify(Path attestationPath, Expected expected, byte[] hmacSecret) {
        if (hmacSecret == null || hmacSecret.length == 0) {
            return new VerificationResult(false, List.of("hmac-secret-missing"), null);
        }
        return verify(attestationPath, expected, hmacSecret, true);
    }

    private static VerificationResult verify(
            Path attestationPath, Expected expected, byte[] hmacSecret, boolean secretSupplied) {
        Objects.requireNonNull(attestationPath, "attestationPath");
        Objects.requireNonNull(expected, "expected");
        if (!Files.isRegularFile(attestationPath, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(attestationPath)) {
            return new VerificationResult(
                    false, List.of("attestation-file-missing-or-not-regular"), null);
        }
        String json;
        try {
            json = Files.readString(attestationPath, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return new VerificationResult(
                    false, List.of("attestation-unreadable:" + ex.getMessage()), null);
        }
        return verifyJsonInternal(json, expected, hmacSecret, secretSupplied);
    }

    /**
     * Default strict verification: unknown keys rejected, admissionGen pinned
     * when expected, proofSha256 recomputed. An attestation carrying an HMAC
     * field fails here because no secret was supplied to verify it.
     */
    public static VerificationResult verifyJson(String json, Expected expected) {
        return verifyJsonInternal(json, expected, null, false);
    }

    /** Verification including HMAC-SHA256 proof checking under {@code hmacSecret}. */
    public static VerificationResult verifyJson(String json, Expected expected, byte[] hmacSecret) {
        if (hmacSecret == null || hmacSecret.length == 0) {
            return new VerificationResult(false, List.of("hmac-secret-missing"), null);
        }
        return verifyJsonInternal(json, expected, hmacSecret, true);
    }

    private static VerificationResult verifyJsonInternal(
            String json, Expected expected, byte[] hmacSecret, boolean secretSupplied) {
        Objects.requireNonNull(expected, "expected");
        List<String> problems = new ArrayList<>();
        Attestation attestation;
        try {
            Map<String, Object> f = parseFlatJson(json);
            for (String key : f.keySet()) {
                if (!ATTESTATION_KEYS.contains(key)) {
                    throw new IllegalArgumentException("unknown attestation key: " + key);
                }
            }
            attestation = new Attestation(
                    reqString(f, "attestationId"),
                    reqString(f, "deploymentId"),
                    reqLong(f, "controlEpoch"),
                    reqString(f, "configProfileId"),
                    reqString(f, "runExecutionId"),
                    reqString(f, "upstreamControllerId"),
                    reqString(f, "drainState"),
                    reqBool(f, "allReceiversDrained"),
                    reqBool(f, "blocksAdmissionClosed"),
                    reqLong(f, "admissionGen"),
                    reqLong(f, "issuedEpochSec"),
                    reqLong(f, "expiresEpochSec"),
                    reqString(f, "proofSha256"),
                    optString(f, "proofHmacSha256"));
        } catch (RuntimeException ex) {
            return new VerificationResult(
                    false, List.of("attestation-parse-failed:" + ex.getMessage()), null);
        }

        if (!attestation.deploymentId().equals(expected.deploymentId())) {
            problems.add("deployment-mismatch");
        }
        if (attestation.controlEpoch() != expected.controlEpoch()) {
            problems.add("control-epoch-mismatch");
        }
        if (!attestation.configProfileId().equals(expected.configProfileId())) {
            problems.add("config-profile-mismatch");
        }
        if (!attestation.runExecutionId().equals(expected.runExecutionId())) {
            problems.add("run-execution-mismatch");
        }
        if (!attestation.upstreamControllerId().equals(expected.upstreamControllerId())) {
            problems.add("upstream-controller-mismatch");
        }
        if (!REQUIRED_DRAIN_STATE.equals(attestation.drainState())) {
            problems.add("drain-state-not-drained:" + attestation.drainState());
        }
        if (!attestation.allReceiversDrained()) {
            problems.add("receivers-not-all-drained");
        }
        if (!attestation.blocksAdmissionClosed()) {
            problems.add("blocks-admission-not-closed");
        }
        if (attestation.expiresEpochSec() <= attestation.issuedEpochSec()) {
            problems.add("attestation-window-invalid");
        }
        if (expected.nowEpochSec() < attestation.issuedEpochSec()) {
            problems.add("attestation-not-yet-valid");
        }
        if (expected.nowEpochSec() >= attestation.expiresEpochSec()) {
            problems.add("attestation-expired");
        }
        String recomputed = computeProofSha256(
                attestation.attestationId(), attestation.deploymentId(), attestation.controlEpoch(),
                attestation.configProfileId(), attestation.runExecutionId(),
                attestation.upstreamControllerId(), attestation.drainState(),
                attestation.allReceiversDrained(), attestation.blocksAdmissionClosed(),
                attestation.admissionGen(), attestation.issuedEpochSec(),
                attestation.expiresEpochSec());
        if (!recomputed.equals(attestation.proofSha256())) {
            problems.add("proof-sha256-mismatch");
        }
        if (expected.expectedAdmissionGen() != null
                && attestation.admissionGen() != expected.expectedAdmissionGen().longValue()) {
            problems.add("admission-gen-mismatch:expected=" + expected.expectedAdmissionGen()
                    + ",actual=" + attestation.admissionGen());
        }
        if (secretSupplied) {
            if (attestation.proofHmacSha256() == null) {
                problems.add("proof-hmac-missing");
            } else {
                String expectedHmac = computeProofHmacSha256(hmacSecret,
                        attestation.attestationId(), attestation.deploymentId(),
                        attestation.controlEpoch(), attestation.configProfileId(),
                        attestation.runExecutionId(), attestation.upstreamControllerId(),
                        attestation.drainState(), attestation.allReceiversDrained(),
                        attestation.blocksAdmissionClosed(), attestation.admissionGen(),
                        attestation.issuedEpochSec(), attestation.expiresEpochSec());
                boolean hmacOk = MessageDigest.isEqual(
                        expectedHmac.getBytes(StandardCharsets.UTF_8),
                        attestation.proofHmacSha256().getBytes(StandardCharsets.UTF_8));
                if (!hmacOk) {
                    problems.add("proof-hmac-mismatch");
                }
            }
        } else if (attestation.proofHmacSha256() != null) {
            // Strict default: an HMAC field that cannot be verified (no secret
            // supplied) is never silently ignored.
            problems.add("proof-hmac-unverified-no-secret");
        }
        return new VerificationResult(problems.isEmpty(), problems, attestation);
    }

    // ------------------------------------------------------------- flat json

    static String flatJson(Map<String, Object> fields) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(jsonString(e.getKey())).append(':');
            Object v = e.getValue();
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Number || v instanceof Boolean) {
                sb.append(v.toString());
            } else {
                sb.append(jsonString(v.toString()));
            }
        }
        return sb.append('}').toString();
    }

    static String jsonString(String value) {
        StringBuilder sb = new StringBuilder("\"");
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
        return sb.append('"').toString();
    }

    static Map<String, Object> parseFlatJson(String json) {
        if (json == null) {
            throw new IllegalArgumentException("json must not be null");
        }
        Cursor c = new Cursor(json);
        c.skipWs();
        c.expect('{');
        Map<String, Object> map = new LinkedHashMap<>();
        c.skipWs();
        if (c.peekIs('}')) {
            c.pos++;
            c.skipWs();
            c.requireEnd();
            return map;
        }
        while (true) {
            c.skipWs();
            String key = c.parseString();
            if (map.containsKey(key)) {
                throw new IllegalArgumentException("duplicate key: " + key);
            }
            c.skipWs();
            c.expect(':');
            c.skipWs();
            map.put(key, c.parseValue());
            c.skipWs();
            if (c.peekIs(',')) {
                c.pos++;
                continue;
            }
            c.expect('}');
            break;
        }
        c.skipWs();
        c.requireEnd();
        return map;
    }

    private static final class Cursor {
        private final String s;
        private int pos;

        Cursor(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        boolean peekIs(char c) {
            return pos < s.length() && s.charAt(pos) == c;
        }

        void expect(char c) {
            if (!peekIs(c)) {
                throw new IllegalArgumentException("expected '" + c + "' at " + pos);
            }
            pos++;
        }

        void requireEnd() {
            if (pos != s.length()) {
                throw new IllegalArgumentException("trailing characters at " + pos);
            }
        }

        Object parseValue() {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("unexpected end");
            }
            char c = s.charAt(pos);
            if (c == '"') {
                return parseString();
            }
            if (c == 'n') {
                expectLiteral("null");
                return null;
            }
            if (c == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (c == '-' || Character.isDigit(c)) {
                int start = pos;
                if (peekIs('-')) {
                    pos++;
                }
                if (pos >= s.length() || !Character.isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("bad integer at " + start);
                }
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
                if (pos < s.length() && ".eE".indexOf(s.charAt(pos)) >= 0) {
                    throw new IllegalArgumentException("non-integer number at " + start);
                }
                return Long.parseLong(s.substring(start, pos));
            }
            throw new IllegalArgumentException("unsupported value at " + pos);
        }

        private void expectLiteral(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("bad literal at " + pos);
            }
            pos += literal.length();
        }

        String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= s.length()) {
                    throw new IllegalArgumentException("unterminated string");
                }
                char ch = s.charAt(pos++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\') {
                    if (pos >= s.length()) {
                        throw new IllegalArgumentException("bad escape");
                    }
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("unsupported escape: \\" + e);
                    }
                } else {
                    sb.append(ch);
                }
            }
        }
    }

    private static String reqString(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("field " + key + " must be a string");
        }
        return s;
    }

    private static String optString(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v == null) {
            return null;
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("field " + key + " must be a string or null");
        }
        return s;
    }

    private static long reqLong(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Long n)) {
            throw new IllegalArgumentException("field " + key + " must be an integer");
        }
        return n;
    }

    private static boolean reqBool(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Boolean b)) {
            throw new IllegalArgumentException("field " + key + " must be a boolean");
        }
        return b;
    }
}
