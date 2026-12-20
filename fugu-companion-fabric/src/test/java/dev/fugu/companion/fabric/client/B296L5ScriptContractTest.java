package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-296 L5: source-level contract for the {@code ui-overlap-wave1} ClientBot
 * registration and the {@code real-client-test.ps1} wiring (canonical runId via
 * {@code FUGU_BOT_RUN_ID}, pre-launch independent candidate manifest via
 * {@code FUGU_BOT_CANDIDATE_MANIFEST}, PS-owned summary with a report reference
 * only, and the additional overallPass gates). The PowerShell script itself is
 * never executed here; live behavior needs a real client run by L6/the commander.
 */
class B296L5ScriptContractTest {

    private static String readFirstExisting(String what, Path... candidates) {
        for (Path path : candidates) {
            if (Files.exists(path)) {
                try {
                    return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
                } catch (IOException e) {
                    throw new AssertionError("Failed to read " + what + " at " + path, e);
                }
            }
        }
        throw new AssertionError("missing " + what + ": tried " + candidates[0]);
    }

    private static String readBotModSource() {
        String relative = "dev/fugu/companion/bot/FuguClientBotMod.java";
        return readFirstExisting(
                "FuguClientBotMod source",
                Path.of("src/clientBot/java/" + relative),
                Path.of("fugu-companion-fabric/src/clientBot/java/" + relative));
    }

    private static String readRealClientScript() {
        return readFirstExisting(
                "real-client-test.ps1",
                Path.of("distribution/scripts/real-client-test.ps1"),
                Path.of("../distribution/scripts/real-client-test.ps1"),
                Path.of("fugu-companion-fabric/../../distribution/scripts/real-client-test.ps1"));
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    @Test
    void botModRegistersUiOverlapWave1OnlyAsAddedBranch() {
        String mod = readBotModSource();
        assertEquals(1, occurrences(mod, "\"ui-overlap-wave1\".equals(scenario)"));
        assertTrue(mod.contains(
                "new UiOverlapWave1BotScenario(scenario, outDir, host, port, user)"));
        assertTrue(mod.contains("UiOverlapWave1BotScenario runner"));
        assertTrue(mod.contains("ClientTickEvents.END_CLIENT_TICK.register(runner::onEndTick);"));
        assertTrue(mod.contains("(handler, client) -> runner.onDisconnect(client)"));
        // Existing branches and the fallback runner stay intact around the new one.
        assertTrue(mod.contains("\"chat-voice-ui\".equals(scenario)"));
        assertTrue(mod.contains("\"voice-input-settings-ui\".equals(scenario)"));
        assertTrue(mod.contains(
                "CombatP1BotScenario runner = new CombatP1BotScenario(scenario, outDir, host, port, user);"));
        assertTrue(mod.indexOf("\"ui-overlap-wave1\".equals(scenario)")
                < mod.indexOf("CombatP1BotScenario runner = new CombatP1BotScenario"));
    }

    @Test
    void scriptDefaultsTimeoutAndBotUserForNewScenarioOnly() {
        String ps = readRealClientScript();
        assertTrue(ps.contains(
                "if ($Scenario -eq \"ui-overlap-wave1\" -and -not $PSBoundParameters.ContainsKey(\"TimeoutSec\")"
                        + " -and $TimeoutSec -eq 180)"));
        assertTrue(ps.contains("$TimeoutSec = 600"));
        assertTrue(ps.contains("ui-overlap-wave1 requires fugubot1"));
        // Existing scenario timeout defaults stay untouched.
        assertTrue(ps.contains("navigation-wave-d"));
        assertTrue(ps.contains("$TimeoutSec = 180"));
    }

    @Test
    void scriptFixesRunIdAndCandidateManifestBeforeLaunch() {
        String ps = readRealClientScript();
        assertTrue(ps.contains("$script:B296RunId = $runId"));
        assertTrue(ps.contains("$env:FUGU_BOT_RUN_ID = $script:B296RunId"));
        assertTrue(ps.contains("$env:FUGU_BOT_CANDIDATE_MANIFEST = $script:B296CandidateManifestPath"));
        assertTrue(ps.contains("Invoke-BuildClientBotLaunchSpec"));
        assertTrue(ps.contains("New-B296CandidateManifest -Spec $b296LaunchSpec"));
        assertTrue(ps.contains("candidate-modules.json"));
        assertTrue(ps.contains("\"pre_launch_launch_spec\""));
        assertTrue(ps.contains("-Dfugu.bot.runId=$b296RunIdToken"));
        // HEAD is fixed independently before launch and recorded in the manifest + summary.
        assertTrue(ps.contains("Invoke-B296CaptureGitHead"));
        assertTrue(ps.contains("rev-parse HEAD"));
        assertTrue(ps.contains("status --porcelain"));
        assertTrue(ps.contains("head = $script:B296Head"));
        assertTrue(ps.contains("worktreeDirtyBeforeLaunch"));
        assertTrue(ps.contains("Remove-Item Env:\\FUGU_BOT_RUN_ID"));
        assertTrue(ps.contains("Remove-Item Env:\\FUGU_BOT_CANDIDATE_MANIFEST"));
        // The pre-launch snapshot call site precedes the client-launch branches
        // (an earlier same-named prep branch exists, so search from the call site).
        int manifestCall = ps.indexOf("New-B296CandidateManifest -Spec $b296LaunchSpec");
        int peerLaunch = ps.indexOf("if ($HasPeerClient) {", manifestCall);
        int gradleLaunch = ps.indexOf("\":fugu-companion-fabric:runClientBot\"", manifestCall);
        assertTrue(manifestCall >= 0 && peerLaunch > manifestCall);
        assertTrue(gradleLaunch > manifestCall);
    }

    @Test
    void scriptNewScenarioSummaryIsPsOwnedWithReportReferenceOnly() {
        String ps = readRealClientScript();
        assertTrue(ps.contains("if ($Scenario -eq \"ui-overlap-wave1\") {"));
        int summaryStart = ps.indexOf("function Write-SummaryJson");
        int summaryBranch = ps.indexOf("if ($Scenario -eq \"ui-overlap-wave1\") {", summaryStart);
        assertTrue(summaryStart >= 0 && summaryBranch > summaryStart);
        assertTrue(ps.contains("summaryOwner = \"ps\""));
        assertTrue(ps.contains("reportOwner = \"bot\""));
        assertTrue(ps.contains("path = \"report.json\""));
        // Legacy summary shape is preserved verbatim for existing scenarios.
        assertEquals(1, occurrences(ps, "report = $script:ReportObj"));
        assertTrue(ps.contains("peerReport = $script:PeerReportObj"));
        // Absolute-path hygiene helpers exist for the new scenario's fields.
        assertTrue(ps.contains("Protect-B296Text"));
        assertTrue(ps.contains("candidateVersusActualPass"));
        assertTrue(ps.contains("fuguErrorCounts"));
    }

    @Test
    void scriptAddsB296GatesOnlyForNewScenario() {
        String ps = readRealClientScript();
        assertTrue(ps.contains("function Get-B296GateResults"));
        assertTrue(ps.contains("candidateSourceIndependent"));
        assertTrue(ps.contains("hardTimeoutOk"));
        assertTrue(ps.contains("moduleAuditPassed"));
        assertTrue(ps.contains("$b296GateOk = [bool]$b296FinalGates.allOk"));
        // The legacy overallPass terms remain, with the new gate ANDed last.
        assertTrue(ps.contains("-and $noAutoOpGateOk -and $b296GateOk"));
        assertTrue(ps.contains("Get-B296ClientLogScan"));
    }

    @Test
    void scriptGateFlattensNestedModulesActualAndRequiresHead() {
        String ps = readRealClientScript();
        // L5A nested form: descend into modules[].actual[] (never modules[].candidate[]).
        assertTrue(ps.contains("Get-B296Prop $moduleEntry \"actual\""));
        assertTrue(ps.contains("foreach ($modActualEntry in @($moduleActual))"));
        assertTrue(ps.contains("$modulesActualEntryCount"));
        assertTrue(ps.contains("modulesActualEntryCount"));
        assertEquals(0, occurrences(ps, "Get-B296Prop $moduleEntry \"candidate\""));
        // Flat forms under moduleAudit stay supported.
        assertTrue(ps.contains("\"entries\", \"actualEntries\", \"classpathEntries\", \"actual\""));
        // HEAD fixation gate.
        assertTrue(ps.contains("$headOk"));
        assertTrue(ps.contains("headOk = [bool]$headOk"));
        // Label convention aligns with the bot actual label: trailing 3 segments.
        assertTrue(ps.contains("[Math]::Min(3, $parts.Count)"));
    }

    @Test
    void scriptRecordsManifestSha256HeadGateOrderAndHardTimeoutLowerBound() {
        String ps = readRealClientScript();
        // Manifest file's own SHA-256 (candidate.manifestSha256), distinct from entries[] hashes.
        assertTrue(ps.contains("$script:B296CandidateManifestSha256 = Get-Sha256 $manifestPath"));
        assertTrue(ps.contains("manifestSha256 = $manifestSha"));
        assertTrue(ps.contains("sha256 = $manifestSha"));
        // headOk is ANDed into both candidateUsable and the overall gate result.
        assertTrue(ps.contains("$allHashed -and $headOk"));
        assertTrue(ps.contains("-and $hardTimeoutOk -and $headOk -and $candidateVersusActualPass"));
        // modules present but flattened actual total is zero -> explicit failure branch.
        assertTrue(ps.contains("if ($modulesActualEntryCount -eq 0) { $actualSubsetOk = $false }"));
        // hardTimeoutMs must also be positive (0/negative never passes).
        assertTrue(ps.contains("$hardTimeoutMs -gt 0"));
        assertTrue(ps.contains("hardTimeoutPositiveOk"));
        // HEAD capture at runId generation precedes manifest generation and client launch.
        int headCapture = ps.indexOf("if ($Scenario -eq \"ui-overlap-wave1\") { Invoke-B296CaptureGitHead }");
        int manifestCall = ps.indexOf("New-B296CandidateManifest -Spec $b296LaunchSpec");
        int gradleLaunch = ps.indexOf("\":fugu-companion-fabric:runClientBot\"", manifestCall);
        assertTrue(headCapture >= 0 && manifestCall > headCapture);
        assertTrue(gradleLaunch > headCapture);
        // configSummary string values pass through the absolute-path protection (new scenario only).
        assertTrue(ps.contains("Protect-B296Text ([string]$rawOptions[$strKey])"));
    }
}
