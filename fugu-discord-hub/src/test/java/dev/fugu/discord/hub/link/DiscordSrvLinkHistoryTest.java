package dev.fugu.discord.hub.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscordSrvLinkHistoryTest {

    private static final UUID TARGET = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID OTHER = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa");
    private static final String TARGET_DISCORD = "100000000000000001";
    private static final String OTHER_DISCORD = "100000000000000002";
    private static final String BACKEND = "AppendOnlyFileAccountLinkManager";
    private static final String VERSION = "1.30.5";

    private static String linkLine(String discordId, UUID uuid) {
        return discordId + " " + uuid;
    }

    private static String unlinkLine(String discordId, UUID uuid) {
        return "-" + discordId + " " + uuid;
    }

    private static DiscordSrvLinkHistory.CompletenessContext provenContext(Path baselineFile) {
        return new DiscordSrvLinkHistory.CompletenessContext(
                BACKEND, VERSION, DiscordSrvLinkHistory.loadBaseline(baselineFile));
    }

    @Test
    void parseLinesCountsTargetAndExactPairRows() {
        DiscordSrvLinkHistory.Parsed parsed =
                DiscordSrvLinkHistory.parseLines(
                        List.of(
                                linkLine(OTHER_DISCORD, TARGET),
                                linkLine(TARGET_DISCORD, TARGET),
                                unlinkLine(TARGET_DISCORD, TARGET),
                                "-" + TARGET),
                        TARGET,
                        TARGET_DISCORD);
        assertFalse(parsed.malformed());
        assertEquals(2, parsed.linkRows());
        assertEquals(1, parsed.pairLinkRows());
        assertEquals(2, parsed.unlinkRows());
        assertEquals(1, parsed.pairUnlinkRows());
    }

    @Test
    void zeroRowsWithoutCompletenessProofIsUnknownNotFirstLink() {
        // Lines alone can never prove completeness (empty file / other users' history only).
        DiscordSrvLinkHistory.Result empty =
                DiscordSrvLinkHistory.evaluateLines(List.of(), TARGET, TARGET_DISCORD);
        assertEquals(DiscordSrvLinkHistory.Verdict.UNKNOWN, empty.verdict());
        assertFalse(empty.isFirstLinkCandidate());
        assertFalse(empty.completenessProven());

        DiscordSrvLinkHistory.Result othersOnly =
                DiscordSrvLinkHistory.evaluateLines(
                        List.of(linkLine(OTHER_DISCORD, OTHER), unlinkLine(OTHER_DISCORD, OTHER)),
                        TARGET,
                        TARGET_DISCORD);
        assertEquals(DiscordSrvLinkHistory.Verdict.UNKNOWN, othersOnly.verdict());
        assertEquals(0, othersOnly.linkRows());
    }

    @Test
    void existingRowsAreAlreadyLinkedHistoryEvenWithoutCompleteness() {
        DiscordSrvLinkHistory.Result link =
                DiscordSrvLinkHistory.evaluateLines(
                        List.of(linkLine(TARGET_DISCORD, TARGET)), TARGET, TARGET_DISCORD);
        assertEquals(DiscordSrvLinkHistory.Verdict.ALREADY_LINKED_HISTORY, link.verdict());
        assertEquals(1, link.linkRows());
        assertEquals(1, link.pairLinkRows());

        DiscordSrvLinkHistory.Result unlinkOnly =
                DiscordSrvLinkHistory.evaluateLines(
                        List.of("-" + TARGET), TARGET, TARGET_DISCORD);
        assertEquals(DiscordSrvLinkHistory.Verdict.ALREADY_LINKED_HISTORY, unlinkOnly.verdict());
        assertEquals(1, unlinkOnly.unlinkRows());
        assertEquals(0, unlinkOnly.pairUnlinkRows());
    }

    @Test
    void malformedOrBlankLinesFailClosedAsUnknown() {
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluateLines(List.of("garbage line"), TARGET, TARGET_DISCORD)
                        .verdict());
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluateLines(
                                List.of(linkLine(OTHER_DISCORD, OTHER), ""), TARGET, TARGET_DISCORD)
                        .verdict());
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluateLines(null, TARGET, TARGET_DISCORD).verdict());
        assertTrue(
                DiscordSrvLinkHistory.parseLines(List.of("garbage"), TARGET, TARGET_DISCORD).malformed());
    }

    @Test
    void provenCompletenessMakesZeroRowsFirstCandidateAndAppendedPairAlreadyLinked(
            @TempDir Path tempDir) throws Exception {
        Path aof = tempDir.resolve("accounts.aof");
        Path baselineFile = tempDir.resolve("baseline.yml");
        Files.writeString(aof, linkLine(OTHER_DISCORD, OTHER) + "\n");

        assertTrue(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));
        // Establishing again never re-bases.
        assertTrue(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));

        DiscordSrvLinkHistory.Result atEvent =
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile));
        assertEquals(DiscordSrvLinkHistory.Verdict.FIRST_LINK_CANDIDATE, atEvent.verdict());
        assertTrue(atEvent.isFirstLinkCandidate());
        assertTrue(atEvent.completenessProven());

        // DiscordSRV appends the link row after the event fires.
        Files.writeString(
                aof, linkLine(TARGET_DISCORD, TARGET) + "\n", java.nio.file.StandardOpenOption.APPEND);
        DiscordSrvLinkHistory.Result persisted =
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile));
        assertEquals(DiscordSrvLinkHistory.Verdict.ALREADY_LINKED_HISTORY, persisted.verdict());
        assertEquals(1, persisted.linkRows());
        assertEquals(1, persisted.pairLinkRows());
    }

    @Test
    void unestablishedBaselineWrongBackendOrVersionAreUnknown(@TempDir Path tempDir) throws Exception {
        Path aof = tempDir.resolve("accounts.aof");
        Path baselineFile = tempDir.resolve("baseline.yml");
        Files.writeString(aof, "");

        // No baseline established yet.
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile))
                        .verdict());
        // Null context.
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, null).verdict());

        assertTrue(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));
        Optional<DiscordSrvLinkHistory.Baseline> baseline =
                DiscordSrvLinkHistory.loadBaseline(baselineFile);
        assertTrue(baseline.isPresent());

        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(
                                aof,
                                TARGET,
                                TARGET_DISCORD,
                                new DiscordSrvLinkHistory.CompletenessContext(
                                        "JsonFileAccountLinkManager", VERSION, baseline))
                        .verdict());
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(
                                aof,
                                TARGET,
                                TARGET_DISCORD,
                                new DiscordSrvLinkHistory.CompletenessContext(
                                        BACKEND, "9.9.9", baseline))
                        .verdict());
        // Missing file is UNKNOWN even with a baseline.
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(
                                tempDir.resolve("missing.aof"),
                                TARGET,
                                TARGET_DISCORD,
                                provenContext(baselineFile))
                        .verdict());
    }

    @Test
    void replacedOrTruncatedAofBreaksBaselinePrefix(@TempDir Path tempDir) throws Exception {
        Path aof = tempDir.resolve("accounts.aof");
        Path baselineFile = tempDir.resolve("baseline.yml");
        Files.writeString(aof, linkLine(OTHER_DISCORD, OTHER) + "\n");
        assertTrue(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));

        // Replacement with different content of at least the same size is detected by SHA prefix.
        Files.writeString(aof, linkLine(OTHER_DISCORD, UUID.randomUUID()) + "\n");
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile))
                        .verdict());

        // Truncation below the baseline size is detected too.
        Files.writeString(aof, "");
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile))
                        .verdict());
    }

    @Test
    void discordIdOnlyUnlinkRowCountsAsPairHistory() {
        DiscordSrvLinkHistory.Parsed parsed =
                DiscordSrvLinkHistory.parseLines(
                        List.of("-" + TARGET_DISCORD), TARGET, TARGET_DISCORD);
        assertFalse(parsed.malformed());
        assertEquals(1, parsed.unlinkRows());
        assertEquals(1, parsed.pairUnlinkRows());

        DiscordSrvLinkHistory.Parsed otherDiscord =
                DiscordSrvLinkHistory.parseLines(
                        List.of("-" + OTHER_DISCORD), TARGET, TARGET_DISCORD);
        assertEquals(0, otherDiscord.unlinkRows());
        assertEquals(0, otherDiscord.pairUnlinkRows());
    }

    @Test
    void deletedOrReplacedBaselineIsNeverReEstablished(@TempDir Path tempDir) throws Exception {
        Path aof = tempDir.resolve("accounts.aof");
        Path baselineFile = tempDir.resolve("baseline.yml");
        Files.writeString(aof, linkLine(OTHER_DISCORD, OTHER) + "\n");
        assertTrue(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));
        assertTrue(DiscordSrvLinkHistory.loadBaseline(baselineFile).isPresent());

        // Deleting only the baseline (mark remains) breaks the pair: unproven, never re-based.
        Files.delete(baselineFile);
        assertTrue(DiscordSrvLinkHistory.loadBaseline(baselineFile).isEmpty());
        assertFalse(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile))
                        .verdict());

        // Deleting only the mark likewise breaks the pair.
        Path aof2 = tempDir.resolve("accounts2.aof");
        Path baseline2 = tempDir.resolve("baseline2.yml");
        Files.writeString(aof2, "");
        assertTrue(DiscordSrvLinkHistory.establishBaseline(baseline2, aof2, BACKEND, VERSION));
        Files.delete(baseline2.resolveSibling(baseline2.getFileName() + ".established"));
        assertTrue(DiscordSrvLinkHistory.loadBaseline(baseline2).isEmpty());
        assertFalse(DiscordSrvLinkHistory.establishBaseline(baseline2, aof2, BACKEND, VERSION));
    }

    @Test
    void replacedBaselineContentFailsFingerprintPairCheck(@TempDir Path tempDir) throws Exception {
        Path aof = tempDir.resolve("accounts.aof");
        Path baselineFile = tempDir.resolve("baseline.yml");
        Files.writeString(aof, linkLine(OTHER_DISCORD, OTHER) + "\n");
        assertTrue(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));

        // Rewrite the baseline with different (still well-formed) contents: the establishment
        // mark fingerprint no longer matches, so the pair is unproven and never re-established.
        String replaced =
                "backend: " + BACKEND + "\n"
                        + "version: " + VERSION + "\n"
                        + "size-bytes: 1\n"
                        + "line-count: 1\n"
                        + "sha256: 0000000000000000000000000000000000000000000000000000000000000000\n";
        Files.writeString(baselineFile, replaced);
        assertTrue(DiscordSrvLinkHistory.loadBaseline(baselineFile).isEmpty());
        assertFalse(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile))
                        .verdict());
    }

    @Test
    void oversizedAofIsUnknownAndCannotBeBaselined(@TempDir Path tempDir) throws Exception {
        Path aof = tempDir.resolve("accounts.aof");
        Path baselineFile = tempDir.resolve("baseline.yml");
        byte[] oversized = new byte[(int) DiscordSrvLinkHistory.MAX_AOF_BYTES + 1];
        Files.write(aof, oversized);
        assertFalse(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));

        Files.writeString(aof, "");
        assertTrue(DiscordSrvLinkHistory.establishBaseline(baselineFile, aof, BACKEND, VERSION));
        Files.write(aof, oversized);
        assertEquals(
                DiscordSrvLinkHistory.Verdict.UNKNOWN,
                DiscordSrvLinkHistory.evaluate(aof, TARGET, TARGET_DISCORD, provenContext(baselineFile))
                        .verdict());
    }

    @Test
    void corruptBaselineFileIsUnproven(@TempDir Path tempDir) throws Exception {
        Path baselineFile = tempDir.resolve("baseline.yml");
        Files.writeString(baselineFile, "backend: [not-a-string]\nsize-bytes: nope\n");
        assertTrue(DiscordSrvLinkHistory.loadBaseline(baselineFile).isEmpty());
        Files.writeString(baselineFile, "backend: " + BACKEND + "\n");
        assertTrue(DiscordSrvLinkHistory.loadBaseline(baselineFile).isEmpty());
    }
}
