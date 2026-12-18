package dev.fugu.tv.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Two-system launch-intent resolution (general vs verify) deciding the mutually
 * exclusive DB open mode before tv.db is opened. Unknown/mixed states fail closed.
 * Note: {@code immutable=1} is NOT an external-write exclusion mechanism; the
 * restart-check mode relies on the harness whole-period exclusivity precondition.
 */
public final class LaunchIntentResolver {

    public record LaunchIntent(
            String intentKind, String phase, String bootLabel, String outerRunId, String stage,
            String launchNonce, String expectedDeploymentId,
            String previousBootInstanceId, String previousReceiptAPath, String previousReceiptASha256,
            String previousReceiptBPath, String previousReceiptBSha256,
            Map<String, String> rawStrings, boolean hasPhaseKey) {}

    public record Resolution(
            DbOpenMode mode, LaunchIntent intent, String reason,
            String launchNonce, String evidenceDirName, String evidenceLabel,
            Path evidenceDir, boolean harnessEvidence) {
        public String dbMode() {
            return mode.dbMode();
        }
    }

    private LaunchIntentResolver() {}

    /** General-HARNESS boot labels are a closed enum (design section 3.2). */
    private static final Set<String> GENERAL_BOOT_LABELS = Set.of("general-off", "general-on");
    private static final Set<String> KNOWN_VERIFY_INTENT_FILES = Set.of(
            ".verify-launch-intent-main.json", ".verify-launch-intent-restart-check.json");
    /** Strict launch-nonce / boot-instance token form: no path separators, dots or whitespace. */
    private static final Pattern STRICT_TOKEN = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    public static boolean strictToken(String value) {
        return value != null && STRICT_TOKEN.matcher(value).matches()
                && !value.contains("/") && !value.contains("\\") && !value.contains("..");
    }

    private static boolean nonBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** Any `.verify-launch-intent*.json` other than the two known phase files fails closed. */
    private static boolean hasUnknownVerifyIntent(Path stageDir) {
        if (stageDir == null || !Files.isDirectory(stageDir)) {
            return false;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(stageDir)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                if (name.startsWith(".verify-launch-intent") && name.endsWith(".json")
                        && !KNOWN_VERIFY_INTENT_FILES.contains(name)) {
                    return true;
                }
            }
        } catch (IOException e) {
            return true;
        }
        return false;
    }

    public static Resolution resolve(Path stageDir, Path pluginDataDir, TvBuildMetadata meta,
            boolean verifyConfigEnabled, Map<String, String> env) {
        Path generalFile = stageDir.resolve(".fugu-tv-general-launch-intent.json");
        Path mainFile = stageDir.resolve(".verify-launch-intent-main.json");
        Path restartFile = stageDir.resolve(".verify-launch-intent-restart-check.json");
        boolean hasGeneral = Files.isRegularFile(generalFile);
        boolean hasMain = Files.isRegularFile(mainFile);
        boolean hasRestart = Files.isRegularFile(restartFile);
        boolean unknownVerifyIntent = hasUnknownVerifyIntent(stageDir);
        boolean anyVerifyEnv = env != null && env.keySet().stream().anyMatch(k -> k.startsWith("FUGU_TV_VERIFY_"));
        String envPhase = env == null ? null : env.get("FUGU_TV_VERIFY_PHASE");

        if (!meta.verifyHarnessCompiled()) {
            // General JAR: any verify signal (env, known or unknown intent file) fails closed.
            if (anyVerifyEnv || hasMain || hasRestart || unknownVerifyIntent) {
                return fail("general jar received verify env/intent");
            }
            if (!hasGeneral) {
                return new Resolution(DbOpenMode.OPEN_RW_NORMAL, null, "standalone",
                        "standalone", "general", "general",
                        pluginDataDir.resolve("runtime-receipts"), false);
            }
            LaunchIntent intent = readIntent(generalFile);
            if (intent == null || !"general".equals(intent.intentKind()) || intent.hasPhaseKey()
                    || intent.bootLabel() == null || !GENERAL_BOOT_LABELS.contains(intent.bootLabel())
                    || !nonBlank(intent.outerRunId()) || !nonBlank(intent.stage())
                    || !nonBlank(intent.expectedDeploymentId()) || !strictToken(intent.launchNonce())) {
                return fail("invalid general launch intent");
            }
            return new Resolution(DbOpenMode.OPEN_RW_NORMAL, intent, "general harness",
                    intent.launchNonce(), "general", intent.bootLabel(),
                    stageDir.resolve("evidence/general"), true);
        }

        // Verify JAR
        if (!verifyConfigEnabled) {
            return fail("verify jar but verify-harness config disabled");
        }
        if (hasGeneral) {
            return fail("verify jar received general intent");
        }
        if (unknownVerifyIntent) {
            return fail("unknown verify launch intent file present");
        }
        // Two-system mixing (main + restart-check present together) is never resolved by precedence.
        if (hasMain && hasRestart) {
            return fail("mixed verify launch intents main+restart-check");
        }
        if (hasRestart) {
            LaunchIntent intent = readIntent(restartFile);
            if (intent == null || !"verify".equals(intent.intentKind()) || !"restart-check".equals(intent.phase())
                    || !"restart-check".equals(envPhase)
                    || !nonBlank(intent.outerRunId()) || !nonBlank(intent.stage())
                    || !nonBlank(intent.expectedDeploymentId()) || !strictToken(intent.launchNonce())
                    || !strictToken(intent.previousBootInstanceId())
                    || !nonBlank(intent.previousReceiptAPath()) || !nonBlank(intent.previousReceiptASha256())
                    || !nonBlank(intent.previousReceiptBPath()) || !nonBlank(intent.previousReceiptBSha256())) {
                return fail("restart-check intent/env mismatch");
            }
            String why = verifyRestartPreconditions(stageDir, pluginDataDir, intent);
            if (why != null) {
                return fail(why);
            }
            return new Resolution(DbOpenMode.OPEN_RO_IMMUTABLE_RESTART_CHECK, intent, "restart-check",
                    intent.launchNonce(), "restart-check", "restart-check",
                    stageDir.resolve("evidence/restart-check"), true);
        }
        if (!hasMain) {
            return fail("verify main intent missing");
        }
        LaunchIntent intent = readIntent(mainFile);
        if (intent == null || !"verify".equals(intent.intentKind()) || !"main".equals(intent.phase())
                || !"main".equals(envPhase)
                || !nonBlank(intent.outerRunId()) || !nonBlank(intent.stage())
                || !nonBlank(intent.expectedDeploymentId()) || !strictToken(intent.launchNonce())) {
            return fail("verify main intent/env mismatch");
        }
        return new Resolution(DbOpenMode.OPEN_RW_VERIFY_MAIN, intent, "verify main",
                intent.launchNonce(), "main", "main", stageDir.resolve("evidence/main"), true);
    }

    private static String verifyRestartPreconditions(Path stageDir, Path pluginDataDir, LaunchIntent intent) {
        Path db = pluginDataDir.resolve("tv.db");
        if (!Files.isRegularFile(db)) {
            return "restart-check tv.db missing";
        }
        for (String suffix : new String[] {"-wal", "-shm", "-journal"}) {
            if (Files.exists(pluginDataDir.resolve("tv.db" + suffix))) {
                return "restart-check sidecar present: " + suffix;
            }
        }
        if (intent.previousReceiptAPath() == null || intent.previousReceiptBPath() == null
                || intent.previousReceiptASha256() == null || intent.previousReceiptBSha256() == null) {
            return "restart-check previous receipt fields missing";
        }
        try {
            Path mainEvidence = stageDir.resolve("evidence/main").toRealPath();
            Path aReal = Path.of(intent.previousReceiptAPath()).toRealPath();
            Path bReal = Path.of(intent.previousReceiptBPath()).toRealPath();
            if (!aReal.startsWith(mainEvidence) || !bReal.startsWith(mainEvidence)) {
                return "previous receipts outside evidence/main";
            }
            if (!EvidenceReceipts.sha256Hex(aReal).equals(intent.previousReceiptASha256())) {
                return "receipt A sha mismatch";
            }
            if (!EvidenceReceipts.sha256Hex(bReal).equals(intent.previousReceiptBSha256())) {
                return "receipt B sha mismatch";
            }
            String bJson = Files.readString(bReal, StandardCharsets.UTF_8);
            Map<String, String> bStrings = EvidenceReceipts.parseStrings(bJson);
            Map<String, Boolean> bBools = EvidenceReceipts.parseBooleans(bJson);
            Map<String, Long> bLongs = EvidenceReceipts.parseLongs(bJson);
            if (!intent.previousReceiptASha256().equals(bStrings.get("receiptASha256"))) {
                return "receipt B receiptASha256 mismatch";
            }
            if (!intent.previousBootInstanceId().equals(bStrings.get("bootInstanceId"))) {
                return "receipt B bootInstanceId mismatch";
            }
            if (!Boolean.TRUE.equals(bBools.get("cleanPrepare"))
                    || !Boolean.TRUE.equals(bBools.get("cleanProcessExit"))) {
                return "receipt B clean flags false";
            }
            Long unresolved = bLongs.get("unresolvedCoreCallsRemaining");
            if (unresolved == null || unresolved != 0L) {
                return "receipt B unresolvedCoreCallsRemaining != 0";
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(mainEvidence, "shutdown-unexpected-*.json")) {
                for (Path p : stream) {
                    return "unexpected shutdown receipts present";
                }
            }
            return null;
        } catch (IOException e) {
            return "restart-check precondition io: " + e.getMessage();
        }
    }

    private static LaunchIntent readIntent(Path file) {
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, String> s = EvidenceReceipts.parseStrings(json);
            return new LaunchIntent(
                    s.get("intentKind"), s.get("phase"), s.get("bootLabel"), s.get("outerRunId"),
                    s.get("stage"), s.get("launchNonce"), s.get("expectedDeploymentId"),
                    s.get("previousBootInstanceId"), s.get("previousReceiptAPath"), s.get("previousReceiptASha256"),
                    s.get("previousReceiptBPath"), s.get("previousReceiptBSha256"), s,
                    EvidenceReceipts.hasKey(json, "phase"));
        } catch (IOException e) {
            return null;
        }
    }

    private static Resolution fail(String reason) {
        return new Resolution(DbOpenMode.FAIL_CLOSED_DO_NOT_OPEN, null, reason,
                "standalone", "general", "general", null, false);
    }
}
