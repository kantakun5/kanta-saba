package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * B-230 G7-M40-10 guard (Savant patrol P2-1): no empty {@code catch (Throwable|Exception)}
 * block may remain in {@code fugu-raid} main sources. A catch whose body contains only
 * whitespace/comments counts as empty — failures must be logged or handled, never silently
 * swallowed (major paths) or narrowed to {@code RuntimeException | LinkageError} plus logging.
 *
 * <p>Existing empty catches in files owned by other lanes are frozen by the minimal
 * per-file allowlist below (counts only, so line shifts in those files do not churn this
 * test; fixing one there lowers the count and still passes). Raising a count requires a
 * new justified entry. {@code RaidTacticalListener.java} is not allowlisted at all (0).
 */
final class RaidEmptyCatchGuardTest {

    // Minimal allowlist: file simple name -> max empty catch (Throwable|Exception) blocks.
    // Reasons (all pre-existing, other-lane files; see patrol report for the full list):
    // - RaidArtifactExchangeService.java (1): best-effort snapshot fingerprint fallback.
    // - RaidBossFx.java (3): particle/sound cosmetic calls, mock/test-double safety.
    // - RaidGroundAoE.java (3): headless Material/block probes during ground resolution.
    // - RaidHudBridge.java (3): plugin-messenger register/unregister/send mock safety.
    // - RaidItemModels.java (1): legacy/mock ItemMeta setItemModel fallback.
    // - RaidTacticalItems.java (1): older/mock ItemMeta setMaxStackSize fallback.
    // - RaidTomeListener.java (1): particle/sound cosmetic test safety.
    private static final Map<String, Integer> ALLOWED_EMPTY_CATCH_COUNTS =
            Map.of(
                    "RaidArtifactExchangeService.java", 1,
                    "RaidBossFx.java", 3,
                    "RaidGroundAoE.java", 3,
                    "RaidHudBridge.java", 3,
                    "RaidItemModels.java", 1,
                    "RaidTacticalItems.java", 1,
                    "RaidTomeListener.java", 1);

    private static final Pattern CATCH_HEADER =
            Pattern.compile("catch\\s*\\(\\s*(Throwable|Exception)\\s+(\\w+)\\s*\\)\\s*\\{");

    @Test
    void noEmptyThrowableOrExceptionCatchRemainsOutsideAllowlist() throws IOException {
        Path sourceRoot = resolveMainSourceRoot();
        assertNotNull(sourceRoot, "Could not locate fugu-raid/src/main/java from the test working directory");

        List<Path> files;
        try (Stream<Path> walk = Files.walk(sourceRoot)) {
            files = walk.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList();
        }
        assertTrue(files.size() > 50, "guard must scan the whole module, found only " + files.size() + " files");

        List<String> violations = new ArrayList<>();
        int tacticalEmptyCatches = -1;
        for (Path file : files) {
            String simpleName = file.getFileName().toString();
            String sanitized = sanitizeCode(Files.readString(file, StandardCharsets.UTF_8));
            List<Integer> emptyCatchLines = findEmptyCatchLines(sanitized);
            if ("RaidTacticalListener.java".equals(simpleName)) {
                tacticalEmptyCatches = emptyCatchLines.size();
            }
            int allowed = ALLOWED_EMPTY_CATCH_COUNTS.getOrDefault(simpleName, 0);
            if (emptyCatchLines.size() > allowed) {
                for (int i = allowed; i < emptyCatchLines.size(); i++) {
                    violations.add(
                            simpleName + ":" + emptyCatchLines.get(i)
                                    + " (empty catch exceeds allowlist max " + allowed + ")");
                }
            }
        }

        assertEquals(
                0,
                tacticalEmptyCatches,
                "RaidTacticalListener must have no empty catch (Throwable|Exception) blocks (G7-M40-10)");
        assertTrue(
                violations.isEmpty(),
                () -> "Empty catch block(s) found — log/narrow the catch or add a justified allowlist entry: " + violations);
    }

    private static Path resolveMainSourceRoot() {
        Path cur = Path.of(".").toAbsolutePath().normalize();
        for (int i = 0; i < 6 && cur != null; i++) {
            Path[] candidates = {
                cur.resolve("fugu-raid").resolve("src/main/java"),
                cur.resolve("src/main/java")
            };
            for (Path candidate : candidates) {
                if (Files.isDirectory(candidate.resolve("dev/fugu/raid"))
                        && Files.isRegularFile(candidate.resolve("dev/fugu/raid/RaidTacticalListener.java"))) {
                    return candidate;
                }
            }
            cur = cur.getParent();
        }
        return null;
    }

    /** Returns 1-based line numbers of catch blocks whose body is only whitespace/comments. */
    private static List<Integer> findEmptyCatchLines(String sanitizedCode) {
        List<Integer> lines = new ArrayList<>();
        Matcher matcher = CATCH_HEADER.matcher(sanitizedCode);
        while (matcher.find()) {
            int openBrace = matcher.end() - 1;
            int closeBrace = matchingCloseBrace(sanitizedCode, openBrace);
            if (closeBrace < 0) {
                continue;
            }
            String body = sanitizedCode.substring(openBrace + 1, closeBrace);
            if (body.isBlank()) {
                lines.add((int) sanitizedCode.substring(0, matcher.start()).chars().filter(c -> c == '\n').count() + 1);
            }
        }
        return lines;
    }

    private static int matchingCloseBrace(String code, int openBrace) {
        int depth = 0;
        for (int i = openBrace; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * Blanks out comments and string/char/text-block literal contents (preserving newlines
     * and overall length) so brace counting and emptiness checks cannot be fooled by braces
     * or comment text inside literals.
     */
    private static String sanitizeCode(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                while (i < n && source.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < n && !(source.charAt(i) == '*' && i + 1 < n && source.charAt(i + 1) == '/')) {
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    out.append("  ");
                    i += 2;
                }
            } else if (c == '"' && i + 2 < n && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                out.append("\"\"\"");
                i += 3;
                while (i < n && !(source.charAt(i) == '"' && i + 2 < n && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"')) {
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    out.append("\"\"\"");
                    i += 3;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(c);
                i++;
                while (i < n && source.charAt(i) != quote) {
                    if (source.charAt(i) == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                    } else {
                        out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
                if (i < n) {
                    out.append(quote);
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
