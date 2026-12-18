package dev.fugu.blocks.harness;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lane V external, non-circular evidence verifier (B-233b design 6.2 layers 1-3).
 *
 * <p>Reads only the three-layer manifests ({@code base-manifest.json} /
 * {@code run-init-manifest.json} / {@code run-evidence.json}), the sealed
 * baseline manifest, and the core-test summary. It never trusts a PASS word in
 * the evidence: every check below is recomputed from fields, and any missing
 * field is a FAIL, not a skip. In particular:
 * <ul>
 *   <li>layer-1 {@code configProfileId} is a reusable 64-hex identifier;
 *       {@code unified-resource-pack.enabled=false} must be pinned false;</li>
 *   <li>layer-2 {@code runExecutionId} != sealed {@code sealedRestoreSetId}, and
 *       copying a sealed baseline must not have mutated the sealed id;</li>
 *   <li>layer-3 separates "original writes = 0" from the disposable-copy Core
 *       {@code control_contract} update, which is counted on its own line and
 *       never merged into the original-write count;</li>
 *   <li>process-stop / resource-pack-not-listening / zero-egress /
 *       shared-port-non-access claims must be present as explicit fields;</li>
 *   <li>credential material (Bearer tokens, Authorization headers, api-key
 *       shapes) anywhere in the evidence is an automatic FAIL;</li>
 *   <li>the {@code :fugu-core-plugin:test} summary must separate
 *       {@code excluded_by_policy = 10}; a summary that calls that run
 *       "all tests PASS" is rejected.</li>
 * </ul>
 *
 * <p>Manifests are parsed with a strict JSON parser (patrol P-3): duplicate
 * object keys are rejected, trailing content is rejected, and every field is
 * read from the parsed hierarchy with its JSON type enforced — never by
 * first-match regex extraction over the raw text. The core-test summary is a
 * plain-text log, so its all-pass mislabel check is structural instead: the
 * report is split into task entries/sections and an all-pass claim coexisting
 * with {@code excluded_by_policy > 0} in the {@code :fugu-core-plugin:test}
 * entry (or in the report preamble, or in a sectionless flat report) is
 * rejected regardless of character distance. Exit code 0 = all checks pass,
 * 1 = any FAIL, 2 = usage.
 */
public final class ExternalEvidenceVerifier {

    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern EXCLUDED_BY_POLICY =
            Pattern.compile("excluded_by_policy\\s*[=:]\\s*(\\d+)");
    private static final Pattern ALL_PASS_JA = Pattern.compile("全件\\s*PASS");
    private static final Pattern ALL_PASS_EN =
            Pattern.compile("(?i)\\ball\\b[\\s\\S]{0,12}?\\bpass(?:ed|es)?\\b");
    private static final Pattern TASK_HEADER = Pattern.compile(
            "^\\s*>?\\s*(?:Task\\s+)?:?[A-Za-z_][A-Za-z0-9_.-]*(?::[A-Za-z0-9_.-]+)+\\b.*$");
    private static final Set<Integer> FORBIDDEN_PORTS =
            Set.of(8787, 28895, 25565, 1123, 1124, 1125, 25575, 25576, 25577);

    private final List<String> failures = new ArrayList<>();
    private final List<String> passes = new ArrayList<>();

    public boolean verify(Path baseManifest, Path runInitManifest, Path runEvidence,
                          Path sealedManifest, Path coreTestSummary) throws IOException {
        String baseText = Files.readString(baseManifest, StandardCharsets.UTF_8);
        String initText = Files.readString(runInitManifest, StandardCharsets.UTF_8);
        String evidenceText = Files.readString(runEvidence, StandardCharsets.UTF_8);
        String sealedText = sealedManifest == null ? null
                : Files.readString(sealedManifest, StandardCharsets.UTF_8);
        String summary = coreTestSummary == null ? null
                : Files.readString(coreTestSummary, StandardCharsets.UTF_8);

        // ---- Strict JSON parse (duplicate keys / trailing data rejected) ----
        Map<String, Object> base = parseJsonObjectOrNull(baseText,
                "L1 base-manifest is strict JSON (duplicate keys rejected)");
        Map<String, Object> init = parseJsonObjectOrNull(initText,
                "L2 run-init-manifest is strict JSON (duplicate keys rejected)");
        Map<String, Object> evidence = parseJsonObjectOrNull(evidenceText,
                "L3 run-evidence is strict JSON (duplicate keys rejected)");
        Map<String, Object> sealed = null;
        if (sealedText != null) {
            sealed = parseJsonObjectOrNull(sealedText,
                    "sealed baseline manifest is strict JSON (duplicate keys rejected)");
        }
        if (base == null || init == null || evidence == null
                || (sealedText != null && sealed == null)) {
            return finish();
        }

        // ---- Layer 1: configProfileId + pinned artifacts -------------------
        String configProfileId = stringField(base, "configProfileId");
        check(configProfileId != null && HEX64.matcher(configProfileId).matches(),
                "L1 configProfileId is 64-hex", "configProfileId=" + configProfileId);
        Map<String, String> artifactsByName = new LinkedHashMap<>();
        Map<String, String> artifactsListByName = new LinkedHashMap<>();
        Object artifactsNode = base.get("artifacts");
        boolean artifactsArrayValid = artifactsNode instanceof List<?> artifactList
                && !artifactList.isEmpty();
        check(artifactsArrayValid, "L1 artifacts array present and non-empty",
                "artifacts=" + (artifactsNode == null ? "missing"
                        : artifactsNode.getClass().getSimpleName()));
        if (artifactsNode instanceof List<?> artifactList) {
            for (Object item : artifactList) {
                Map<String, Object> artifact = asObject(item);
                if (artifact == null) {
                    continue;
                }
                String name = stringField(artifact, "name");
                String sha = stringField(artifact, "sha256");
                if (name != null && sha != null) {
                    artifactsListByName.put(name, sha);
                    artifactsByName.put(name, sha);
                }
            }
        }
        for (String artifact : List.of("paper", "fuguCore", "fuguBlocks", "vaultUnlocked",
                "blockgenWorker", "mediaGateway", "mockAi")) {
            if (!artifactsByName.containsKey(artifact)) {
                String flatSha = stringField(base, artifact + "Sha256");
                if (flatSha != null) {
                    artifactsByName.put(artifact, flatSha);
                }
            }
            String sha = artifactsByName.get(artifact);
            check(sha != null && HEX64.matcher(sha).matches(),
                    "L1 artifact sha256 present: " + artifact, artifact + "Sha256=" + sha);
        }
        // Always recompute against the artifacts array: never skip when the
        // array is missing/empty/unparseable, and never pass on the
        // empty-map digest alone.
        String recomputed = recomputeConfigProfileId(artifactsListByName);
        check(artifactsArrayValid && !artifactsListByName.isEmpty()
                        && configProfileId != null && configProfileId.equals(recomputed),
                "L1 configProfileId matches recomputed artifact pins",
                "configProfileId=" + configProfileId + " recomputed=" + recomputed);
        check(Boolean.FALSE.equals(boolField(base, "unifiedResourcePackEnabled")),
                "L1 unified-resource-pack.enabled=false pinned",
                "unifiedResourcePackEnabled=" + boolField(base, "unifiedResourcePackEnabled"));

        // ---- Layer 2: runExecutionId vs sealedRestoreSetId -----------------
        String runExecutionId = stringField(init, "runExecutionId");
        String sealedRestoreSetId = stringField(init, "sealedRestoreSetId");
        check(nonBlank(runExecutionId), "L2 runExecutionId present", "runExecutionId=" + runExecutionId);
        check(nonBlank(sealedRestoreSetId), "L2 sealedRestoreSetId present",
                "sealedRestoreSetId=" + sealedRestoreSetId);
        check(runExecutionId != null && !runExecutionId.equals(sealedRestoreSetId),
                "L2 runExecutionId != sealedRestoreSetId (copy must not mutate seal)",
                "run=" + runExecutionId + " sealed=" + sealedRestoreSetId);
        String initConfigProfileId = stringField(init, "configProfileId");
        check(configProfileId != null && configProfileId.equals(initConfigProfileId),
                "L2 configProfileId matches L1 configProfileId",
                "l1=" + configProfileId + " l2=" + initConfigProfileId);
        if (sealed != null) {
            String sealedInBaseline = stringField(sealed, "sealedRestoreSetId");
            check(sealedRestoreSetId != null && sealedRestoreSetId.equals(sealedInBaseline),
                    "L2 sealed id matches sealed baseline manifest (unmutated on copy)",
                    "init=" + sealedRestoreSetId + " baseline=" + sealedInBaseline);
            String initMode = stringField(init, "initMode");
            check(!"INIT_EMPTY".equals(initMode) || sealedInBaseline == null
                            || sealedInBaseline.equals(sealedRestoreSetId),
                    "L2 INIT_EMPTY is the only mode that may mint a new sealed id",
                    "initMode=" + initMode);
        }
        String profile = stringField(init, "profile");
        boolean multi = profile != null && profile.contains("MULTI");
        String faultKind = stringField(init, "injectedFaultKind");
        if (multi) {
            check("MULTI_FAULT_REPORT_TEST".equals(faultKind),
                    "L2 MULTI profile requires injectedFaultKind=MULTI_FAULT_REPORT_TEST",
                    "injectedFaultKind=" + faultKind);
        } else {
            check(nonBlank(profile), "L2 profile present", "profile=" + profile);
            if (profile != null && !isBaselineProfile(profile)) {
                Object injectedFault = init.get("injectedFault");
                check(isValidInjectedFault(injectedFault),
                        "L2 single-fault profiles pin exactly one injectedFault",
                        "profile=" + profile + " injectedFault=" + describeInjectedFault(injectedFault, init));
            }
        }
        check(profile == null || !"C-ALLOW".equals(profile),
                "L2 C-ALLOW is unconditionally refused in Wave 2 (APR-27)",
                "profile=" + profile);
        // Ports: layer-2 must declare dedicated loopback ports, none shared.
        List<Long> declaredPorts = new ArrayList<>();
        Map<String, Object> portsMap = asObject(init.get("ports"));
        if (portsMap != null) {
            for (Object value : portsMap.values()) {
                if (value instanceof Long port) {
                    declaredPorts.add(port);
                }
            }
        } else {
            collectNumericValues(init, "port", declaredPorts);
        }
        for (Long port : declaredPorts) {
            check(port >= 0 && port <= 65535 && !FORBIDDEN_PORTS.contains(port.intValue()),
                    "L2 port is not a shared/server port: " + port, "port=" + port);
        }
        check(!declaredPorts.isEmpty(), "L2 dedicated loopback ports declared",
                "no port fields found");
        check(isIsolatedWorkDir(stringField(init, "workDir")),
                "L2 workDir isolated under b233b-live-<runId> (never a shared slot)",
                "workDir=" + stringField(init, "workDir"));

        // ---- Layer 3: evidence separation ----------------------------------
        String evidenceRunId = stringField(evidence, "runExecutionId");
        check(runExecutionId != null && runExecutionId.equals(evidenceRunId),
                "L3 evidence bound to runExecutionId", "evidenceRun=" + evidenceRunId);
        Long originalWrites = longField(evidence, "originalWrites");
        check(originalWrites != null && originalWrites == 0L,
                "L3 original writes == 0 (originals/shared/prod untouched)",
                "originalWrites=" + originalWrites);
        Long coreCopyUpdates = longField(evidence, "coreControlContractUpdatesOnCopy");
        check(coreCopyUpdates != null && coreCopyUpdates >= 0,
                "L3 disposable-copy Core control_contract updates counted separately",
                "coreControlContractUpdatesOnCopy=" + coreCopyUpdates);
        check(Boolean.TRUE.equals(boolField(evidence, "allOwnedProcessesStopped")),
                "L3 all owned processes stopped", "allOwnedProcessesStopped="
                        + boolField(evidence, "allOwnedProcessesStopped"));
        check(Boolean.FALSE.equals(boolField(evidence, "resourcePackListening")),
                "L3 resource pack not listening", "resourcePackListening="
                        + boolField(evidence, "resourcePackListening"));
        Long egress = longField(evidence, "externalEgressConnections");
        check(egress != null && egress == 0L,
                "L3 external egress connections == 0", "externalEgressConnections=" + egress);
        Long shared8787 = longField(evidence, "sharedGateway8787Accesses");
        Long realAi = longField(evidence, "realAi28895Accesses");
        check(shared8787 != null && shared8787 == 0L,
                "L3 shared gateway 8787 accesses == 0", "sharedGateway8787Accesses=" + shared8787);
        check(realAi != null && realAi == 0L,
                "L3 real AI 28895 accesses == 0", "realAi28895Accesses=" + realAi);
        if (profile != null && profile.startsWith("N-INNER")) {
            check(hasKeyRecursive(evidence, "priorGatePassedLog"),
                    "L3 inner-gate run carries prior-gate measured log", "profile=" + profile);
        }
        if (profile != null && profile.contains("C-DENY-INNER")) {
            check(hasKeyRecursive(evidence, "pluginLoadOrderLog"),
                    "L3 C-DENY-INNER carries measured plugin load-order log",
                    "profile=" + profile);
        }
        if (profile != null && profile.equals("N-INNER-07")) {
            check(Boolean.FALSE.equals(boolField(evidence, "layer1Modified")),
                    "L3 N-INNER-07 layer-1 unmodified (rank 7 reached without layer-1 tamper)",
                    "layer1Modified field missing/false-not-shown");
        }
        check(!credentialLeak(base) && !credentialLeak(init) && !credentialLeak(evidence)
                        && (sealed == null || !credentialLeak(sealed)),
                "L1-L3 no credential material (Bearer/Authorization/api-key shapes)",
                "credential-shaped token found in manifests");

        // ---- Core regression boundary (R11b) --------------------------------
        if (summary != null) {
            verifyCoreTestSummary(summary);
        }

        return finish();
    }

    /**
     * Structural (not proximity-heuristic) all-pass mislabel detection: the
     * summary is split into task-entry sections. An all-pass claim inside the
     * {@code :fugu-core-plugin:test} entry, in the report preamble, or anywhere
     * in a sectionless flat report coexisting with
     * {@code excluded_by_policy > 0} is rejected, however far apart the two
     * tokens are.
     */
    private void verifyCoreTestSummary(String summary) {
        List<Long> excludedValues = excludedByPolicyValues(summary);
        check(excludedValues.contains(10L),
                "CORE excluded_by_policy = 10 fully separated",
                "excluded_by_policy values=" + excludedValues);
        boolean excludedPositive = excludedValues.stream().anyMatch(v -> v > 0);

        StringBuilder preamble = new StringBuilder();
        List<SummarySection> sections = new ArrayList<>();
        String currentHeader = null;
        boolean currentCore = false;
        StringBuilder currentText = null;
        for (String rawLine : summary.split("\\R", -1)) {
            String line = rawLine.startsWith("\uFEFF") ? rawLine.substring(1) : rawLine;
            if (TASK_HEADER.matcher(line).matches()) {
                if (currentHeader != null) {
                    sections.add(new SummarySection(currentHeader, currentText.toString(), currentCore));
                }
                currentHeader = line.trim();
                currentCore = currentHeader.contains("fugu-core-plugin:test");
                currentText = new StringBuilder(line).append('\n');
            } else if (currentHeader == null) {
                preamble.append(line).append('\n');
            } else {
                currentText.append(line).append('\n');
            }
        }
        if (currentHeader != null) {
            sections.add(new SummarySection(currentHeader, currentText.toString(), currentCore));
        }

        boolean coreSectionConflict = false;
        for (SummarySection section : sections) {
            if (!section.corePlugin()) {
                continue;
            }
            boolean sectionAllPass = allPassClaim(section.text());
            boolean sectionExcluded = excludedByPolicyValues(section.text())
                    .stream().anyMatch(v -> v > 0);
            if (sectionAllPass && (sectionExcluded || excludedPositive)) {
                coreSectionConflict = true;
            }
        }
        boolean preambleConflict = allPassClaim(preamble.toString()) && excludedPositive;
        boolean flatConflict = sections.isEmpty() && excludedPositive && allPassClaim(summary);
        check(!coreSectionConflict && !preambleConflict && !flatConflict,
                "CORE run containing excluded methods is never labelled all-pass",
                "coreEntryConflict=" + coreSectionConflict
                        + " preambleConflict=" + preambleConflict
                        + " flatReportConflict=" + flatConflict
                        + " excludedByPolicy=" + excludedValues);

        for (String method : List.of("liveWorldFolderUsesModernLayoutWhenPresent",
                "writesClaimedAndNosaveEvidence", "UnifiedResourcePackHostTest")) {
            check(summary.contains(method),
                    "CORE excluded method named: " + method, "method not named in summary");
        }
    }

    private record SummarySection(String header, String text, boolean corePlugin) {}

    private boolean finish() {
        passes.forEach(p -> System.out.println("VERIFY_PASS " + p));
        failures.forEach(f -> System.out.println("VERIFY_FAIL " + f));
        System.out.printf(Locale.ROOT, "VERIFY_RESULT verdict=%s passes=%d failures=%d%n",
                failures.isEmpty() ? "PASS" : "FAIL", passes.size(), failures.size());
        return failures.isEmpty();
    }

    private void check(boolean condition, String label, String detail) {
        if (condition) {
            passes.add(label);
        } else {
            failures.add(label + " [" + detail + "]");
        }
    }

    private static boolean isBaselineProfile(String profile) {
        return profile.startsWith("BASELINE-") || profile.startsWith("SEEDED-")
                || profile.equals("P1-PREFLIGHT");
    }

    /** Single-fault pin must carry content: non-blank string or non-empty object. */
    private static boolean isValidInjectedFault(Object value) {
        if (value instanceof String s) {
            return !s.isBlank();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return false;
    }

    private static String describeInjectedFault(Object value, Map<String, Object> init) {
        if (value == null) {
            return init.containsKey("injectedFault") ? "null" : "missing";
        }
        if (value instanceof String s) {
            return "string(length=" + s.length() + ")";
        }
        if (value instanceof Map<?, ?> map) {
            return "object(size=" + map.size() + ")";
        }
        return value.getClass().getSimpleName();
    }

    private static List<Long> excludedByPolicyValues(String text) {
        List<Long> values = new ArrayList<>();
        Matcher m = EXCLUDED_BY_POLICY.matcher(text);
        while (m.find()) {
            try {
                values.add(Long.parseLong(m.group(1)));
            } catch (NumberFormatException ignored) {
                // A non-numeric excluded_by_policy token simply does not count.
            }
        }
        return values;
    }

    private static boolean allPassClaim(String text) {
        return ALL_PASS_JA.matcher(text).find() || ALL_PASS_EN.matcher(text).find();
    }

    /**
     * Strict workDir isolation: the raw value must be an absolute path whose
     * normalized form ends with the segment chain
     * {@code opencode / b233b-live-<runId> / <profile>} (segment-boundary
     * match via {@link Path} names, never substring containment), contains no
     * shared-slot / production / distribution segment, and — when it claims to
     * live under {@code %LOCALAPPDATA%} — really is under
     * {@code %LOCALAPPDATA%\Temp\opencode} ({@link Path#startsWith(Path)} is
     * segment-aware).
     */
    private static boolean isIsolatedWorkDir(String workDir) {
        if (workDir == null || workDir.isBlank()) {
            return false;
        }
        Path raw = Path.of(workDir);
        if (!raw.isAbsolute()) {
            return false;
        }
        Path normalized = raw.toAbsolutePath().normalize();
        for (Path segment : normalized) {
            String name = segment.toString();
            if (name.equals("slot-1") || name.equals("slot-2") || name.equals("slot-3")
                    || name.equalsIgnoreCase("distribution") || name.contains("26.2 - ")) {
                return false;
            }
        }
        Path parent = normalized.getParent();
        Path grandParent = parent == null ? null : parent.getParent();
        if (parent == null || parent.getFileName() == null
                || grandParent == null || grandParent.getFileName() == null
                || normalized.getFileName() == null
                || normalized.getFileName().toString().isBlank()) {
            return false;
        }
        if (!parent.getFileName().toString().startsWith("b233b-live-")) {
            return false;
        }
        if (!grandParent.getFileName().toString().equals("opencode")) {
            return false;
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            Path localRoot = Path.of(localAppData).toAbsolutePath().normalize();
            Path tempRoot = localRoot.resolve("Temp").resolve("opencode").normalize();
            if (normalized.startsWith(localRoot) && !normalized.startsWith(tempRoot)) {
                return false;
            }
        }
        return true;
    }

    private static String recomputeConfigProfileId(Map<String, String> artifactsByName) {
        String canonical = artifactsByName.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + ":" + e.getValue())
                .reduce((a, b) -> a + "\n" + b)
                .orElse("");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static boolean credentialLeak(Object node) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (credentialShaped(String.valueOf(entry.getKey()), true)) {
                    return true;
                }
                if (credentialLeak(entry.getValue())) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof List<?> list) {
            for (Object item : list) {
                if (credentialLeak(item)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof String value) {
            return credentialShaped(value, false);
        }
        return false;
    }

    private static boolean credentialShaped(String text, boolean isKey) {
        String t = text.toLowerCase(Locale.ROOT);
        if (t.contains("bearer ") || t.contains("authorization") || t.contains("api-key")
                || t.contains("api_key") || t.contains("webhook")) {
            return true;
        }
        if (!isKey && t.startsWith("sk-")) {
            return true;
        }
        return isKey && (t.equals("secret") || t.equals("password"));
    }

    private static boolean nonBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static boolean hasKeyRecursive(Object node, String key) {
        if (node instanceof Map<?, ?> map) {
            if (map.containsKey(key)) {
                return true;
            }
            for (Object value : map.values()) {
                if (hasKeyRecursive(value, key)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof List<?> list) {
            for (Object item : list) {
                if (hasKeyRecursive(item, key)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectNumericValues(Object node, String key, List<Long> out) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (key.equals(entry.getKey()) && entry.getValue() instanceof Long number) {
                    out.add(number);
                }
                collectNumericValues(entry.getValue(), key, out);
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                collectNumericValues(item, key, out);
            }
        }
    }

    // ---- Strict JSON model access (parsed hierarchy, typed fields) ---------

    private Map<String, Object> parseJsonObjectOrNull(String text, String label) {
        try {
            return parseJsonObject(text);
        } catch (JsonException e) {
            check(false, label, e.getMessage());
            return null;
        }
    }

    private static Map<String, Object> parseJsonObject(String text) {
        JsonParser parser = new JsonParser(text);
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (!parser.atEnd()) {
            throw new JsonException("trailing content after JSON value at offset " + parser.pos);
        }
        Map<String, Object> object = asObject(value);
        if (object == null) {
            throw new JsonException("root value must be a JSON object");
        }
        return object;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                return null;
            }
        }
        return (Map<String, Object>) map;
    }

    private static String stringField(Map<String, Object> object, String field) {
        Object value = object.get(field);
        return value instanceof String s ? s : null;
    }

    private static Long longField(Map<String, Object> object, String field) {
        Object value = object.get(field);
        return value instanceof Long l ? l : null;
    }

    private static Boolean boolField(Map<String, Object> object, String field) {
        Object value = object.get(field);
        return value instanceof Boolean b ? b : null;
    }

    private static final class JsonException extends RuntimeException {
        JsonException(String message) {
            super(message);
        }
    }

    /**
     * Minimal strict JSON parser: objects reject duplicate keys, arrays and
     * nesting are depth-capped, strings reject unescaped control characters,
     * numbers follow the JSON grammar (integral values become {@link Long}),
     * and the caller rejects trailing content.
     */
    private static final class JsonParser {
        private static final int MAX_DEPTH = 100;

        private final String text;
        private int pos;

        JsonParser(String text) {
            this.text = text;
            // Tolerate a single UTF-8 BOM: PS 5.1 Set-Content -Encoding UTF8
            // (how the supervisor writes manifests) emits one.
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                pos = 1;
            }
        }

        boolean atEnd() {
            return pos >= text.length();
        }

        void skipWhitespace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw error("JSON nesting too deep");
            }
            skipWhitespace();
            if (atEnd()) {
                throw error("unexpected end of JSON");
            }
            char c = text.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (tryConsume('}')) {
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth + 1);
                if (map.containsKey(key)) {
                    throw error("duplicate key \"" + key + "\" in JSON object");
                }
                map.put(key, value);
                skipWhitespace();
                if (tryConsume('}')) {
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> parseArray(int depth) {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (tryConsume(']')) {
                return list;
            }
            while (true) {
                list.add(parseValue(depth + 1));
                skipWhitespace();
                if (tryConsume(']')) {
                    return list;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (atEnd()) {
                    throw error("unterminated JSON string");
                }
                char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    sb.append(parseEscape());
                } else if (c < 0x20) {
                    throw error("unescaped control character in JSON string");
                } else {
                    sb.append(c);
                }
            }
        }

        private char parseEscape() {
            if (atEnd()) {
                throw error("unterminated JSON escape");
            }
            char e = text.charAt(pos++);
            return switch (e) {
                case '"' -> '"';
                case '\\' -> '\\';
                case '/' -> '/';
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'u' -> parseUnicodeEscape();
                default -> throw error("invalid JSON escape \\" + e);
            };
        }

        private char parseUnicodeEscape() {
            if (pos + 4 > text.length()) {
                throw error("truncated \\u escape");
            }
            String hex = text.substring(pos, pos + 4);
            pos += 4;
            try {
                return (char) Integer.parseInt(hex, 16);
            } catch (NumberFormatException ex) {
                throw error("invalid \\u escape \"" + hex + "\"");
            }
        }

        private Object parseNumber() {
            int start = pos;
            tryConsume('-');
            if (atEnd()) {
                throw error("invalid JSON number");
            }
            char first = text.charAt(pos);
            if (first == '0') {
                pos++;
            } else if (first >= '1' && first <= '9') {
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            } else {
                throw error("invalid JSON number");
            }
            boolean fractional = false;
            if (!atEnd() && text.charAt(pos) == '.') {
                fractional = true;
                pos++;
                if (atEnd() || !Character.isDigit(text.charAt(pos))) {
                    throw error("invalid JSON fraction");
                }
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            if (!atEnd() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
                fractional = true;
                pos++;
                if (!atEnd() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
                    pos++;
                }
                if (atEnd() || !Character.isDigit(text.charAt(pos))) {
                    throw error("invalid JSON exponent");
                }
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            String token = text.substring(start, pos);
            try {
                return fractional ? (Object) Double.valueOf(token) : (Object) Long.valueOf(token);
            } catch (NumberFormatException ex) {
                throw error("JSON number out of range \"" + token + "\"");
            }
        }

        private Object parseLiteral(String literal, Object value) {
            if (!text.startsWith(literal, pos)) {
                throw error("invalid JSON literal");
            }
            pos += literal.length();
            return value;
        }

        private void expect(char expected) {
            skipWhitespace();
            if (atEnd() || text.charAt(pos) != expected) {
                throw error("expected '" + expected + "'");
            }
            pos++;
        }

        private boolean tryConsume(char candidate) {
            if (!atEnd() && text.charAt(pos) == candidate) {
                pos++;
                return true;
            }
            return false;
        }

        private JsonException error(String message) {
            return new JsonException(message + " at offset " + pos);
        }
    }

    public static void main(String[] args) throws Exception {
        Path base = null;
        Path init = null;
        Path evidence = null;
        Path sealed = null;
        Path summary = null;
        try {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--base" -> base = Path.of(args[++i]);
                    case "--init" -> init = Path.of(args[++i]);
                    case "--evidence" -> evidence = Path.of(args[++i]);
                    case "--sealed-manifest" -> sealed = Path.of(args[++i]);
                    case "--core-test-summary" -> summary = Path.of(args[++i]);
                    case "--help", "-h" -> {
                        System.out.println("usage: ExternalEvidenceVerifier --base <base-manifest.json>"
                                + " --init <run-init-manifest.json> --evidence <run-evidence.json>"
                                + " [--sealed-manifest <seeded-baseline-*.json>]"
                                + " [--core-test-summary <gradle-test.log>]");
                        return;
                    }
                    default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
                }
            }
            if (base == null || init == null || evidence == null) {
                throw new IllegalArgumentException("--base/--init/--evidence are required");
            }
        } catch (Exception e) {
            System.err.println("VERIFY_USAGE_FAIL " + e.getMessage());
            System.exit(2);
        }
        boolean ok = new ExternalEvidenceVerifier().verify(base, init, evidence, sealed, summary);
        System.exit(ok ? 0 : 1);
    }
}
