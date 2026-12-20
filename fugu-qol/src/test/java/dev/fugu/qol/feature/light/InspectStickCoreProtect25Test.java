package dev.fugu.qol.feature.light;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.bukkit.block.Block;
import org.junit.jupiter.api.Test;

/**
 * B-243c-1 Q1-3 (案C): CoreProtect 25.0 API compatibility plus the OP-only inspect-stick
 * permission. All reflective shapes are exercised against local fake API classes (always run);
 * when the real {@code CoreProtect-CE-25.0.jar} is present under
 * {@code distribution/artifacts/b243c/} its class signatures are additionally verified through
 * a {@link URLClassLoader} (that check is additive, never a replacement for the fakes).
 */
class InspectStickCoreProtect25Test {

    // ---- plugin.yml: fugu.qol.inspectstick is default: op (OP only) ----

    @Test
    void inspectStickPermissionDefaultsToOpOnly() throws Exception {
        String pluginYml;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(in, "plugin.yml must be on the test classpath");
            pluginYml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Pattern opOnly = Pattern.compile(
                "(?m)^\\s*fugu\\.qol\\.inspectstick:\\s*\\n"
                        + "\\s+description:.*\\(OP only\\).*\\n"
                        + "\\s+default:\\s*op\\s*$");
        assertTrue(opOnly.matcher(pluginYml).find(), "inspectstick must be OP-only:\n" + pluginYml);
        Pattern everyone = Pattern.compile(
                "(?m)^\\s*fugu\\.qol\\.inspectstick:\\s*\\n"
                        + "\\s+description:.*\\n\\s+default:\\s*true\\s*$");
        assertFalse(everyone.matcher(pluginYml).find(), "inspectstick must not default to true");
    }

    // ---- probeApiObject: isEnabled() preferred, void testAPI() never invoked ----

    public static class ApiModern25 {
        boolean testApiCalled;

        public boolean isEnabled() {
            return true;
        }

        public void testAPI() {
            testApiCalled = true;
        }
    }

    public static class ApiModern25Disabled {
        boolean testApiCalled;

        public boolean isEnabled() {
            return false;
        }

        public boolean testAPI() {
            testApiCalled = true;
            return true;
        }
    }

    public static class ApiVoidTestOnly {
        boolean testApiCalled;

        public void testAPI() {
            testApiCalled = true;
        }
    }

    public static class ApiLegacyBooleanTest {
        boolean testApiCalled;

        public boolean testAPI() {
            testApiCalled = true;
            return true;
        }
    }

    public static class ApiNoProbe {
        public int something() {
            return 1;
        }
    }

    @Test
    void modernIsEnabledProbesTrueWithoutCallingVoidTestApi() {
        ApiModern25 api = new ApiModern25();
        assertTrue(InspectStickBridgeFeature.probeApiObject(api));
        assertFalse(api.testApiCalled, "CoreProtect 25.0 void testAPI() must never be invoked");
    }

    @Test
    void isEnabledFalseFailsClosedWithoutFallingBackToTestApi() {
        ApiModern25Disabled api = new ApiModern25Disabled();
        assertFalse(InspectStickBridgeFeature.probeApiObject(api));
        assertFalse(api.testApiCalled);
    }

    @Test
    void voidTestApiOnlyFailsClosedAndIsNotInvoked() {
        ApiVoidTestOnly api = new ApiVoidTestOnly();
        assertFalse(InspectStickBridgeFeature.probeApiObject(api), "void-only API must fail closed");
        assertFalse(api.testApiCalled, "void testAPI() must never be invoked");
    }

    @Test
    void legacyBooleanTestApiIsUsedWhenIsEnabledAbsent() {
        ApiLegacyBooleanTest api = new ApiLegacyBooleanTest();
        assertTrue(InspectStickBridgeFeature.probeApiObject(api));
        assertTrue(api.testApiCalled);
    }

    @Test
    void probeFailsClosedForNullAndUnrelatedObjects() {
        assertFalse(InspectStickBridgeFeature.probeApiObject(null));
        assertFalse(InspectStickBridgeFeature.probeApiObject(new ApiNoProbe()));
        assertFalse(InspectStickBridgeFeature.probeApiObject(new Object()));
    }

    // ---- findBlockLookupMethod: (Block, int) beats (Block, LookupOptions) ----

    public static class FakeLookupOptions {}

    public static class ApiWithBothBlockLookups {
        public List<String[]> blockLookup(Block block, FakeLookupOptions options) {
            return List.of();
        }

        public List<String[]> blockLookup(Block block, int seconds) {
            return List.of();
        }

        public List<String[]> blockLookup(FakeLookupOptions options) {
            return List.of();
        }
    }

    public static class ApiBlockTwoArgAndLocation {
        public List<String[]> blockLookup(org.bukkit.Location location, int seconds) {
            return List.of();
        }

        public List<String[]> blockLookup(Block block, long ignored) {
            return List.of();
        }
    }

    public static class ApiUnsupportedBlockLookup {
        public List<String[]> blockLookup(Block block, FakeLookupOptions options) {
            return List.of();
        }
    }

    @Test
    void blockLookupPrefersBlockIntOverBlockLookupOptions() throws Exception {
        Method method =
                InspectStickBridgeFeature.findBlockLookupMethod(ApiWithBothBlockLookups.class);
        assertNotNull(method);
        // Explicit (Block, int) overload must win regardless of getMethods() order.
        assertEquals(Block.class, method.getParameterTypes()[0]);
        assertEquals(int.class, method.getParameterTypes()[1]);
        Object[] args = InspectStickBridgeFeature.buildLookupArgs(method.getParameterTypes(), null);
        assertNotNull(args);
        assertEquals(2, args.length);
        assertEquals(Integer.valueOf(0), args[1]);
    }

    @Test
    void blockLookupFallsBackToBlockTwoArgThenLocation() throws Exception {
        Method blockMethod =
                InspectStickBridgeFeature.findBlockLookupMethod(ApiBlockTwoArgAndLocation.class);
        assertNotNull(blockMethod);
        assertEquals(Block.class, blockMethod.getParameterTypes()[0]);
        assertEquals(2, blockMethod.getParameterCount());
    }

    @Test
    void blockLookupUnsupportedOverloadIsRefused() {
        assertNull(InspectStickBridgeFeature.findBlockLookupMethod(ApiUnsupportedBlockLookup.class));
        assertNull(InspectStickBridgeFeature.findBlockLookupMethod(null));
    }

    // ---- summarizeLookupResult(api, ...): parseResult human-readable rows ----

    public static class FakeParsedRow {
        private final String[] row;

        FakeParsedRow(String[] row) {
            this.row = row;
        }

        public long getTimestamp() {
            // Epoch-millis like CoreProtect ParseResult#getTimestamp() (2026-01-01T00:00:00Z).
            return 1767225600000L;
        }

        public String getPlayer() {
            return row[0];
        }

        public String getActionString() {
            return row[1];
        }

        public String getType() {
            return row[2];
        }

        public boolean isRolledBack() {
            return row.length > 3 && "1".equals(row[3]);
        }
    }

    public static class FakeCoreProtectApi {
        public FakeParsedRow parseResult(String[] row) {
            return new FakeParsedRow(row);
        }
    }

    public static class FakeApiWithoutParseResult {
        public boolean isEnabled() {
            return true;
        }
    }

    @Test
    void parseResultRowsAreFormattedHumanReadableWithRollbackSuffix() {
        FakeCoreProtectApi api = new FakeCoreProtectApi();
        List<String[]> rows = List.of(
                new String[] {"Steve", "placed", "STONE", "0"},
                new String[] {"Alex", "broke", "DIRT", "1"});
        List<String> lines = InspectStickBridgeFeature.summarizeLookupResult(api, rows, 20);
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(
                lines.get(0).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} \\| Steve \\| placed \\| STONE"),
                lines.get(0));
        assertTrue(lines.get(1).endsWith(" [RB]"), lines.get(1));
        assertTrue(lines.get(1).contains("Alex"), lines.get(1));
        assertTrue(lines.get(1).contains("broke"), lines.get(1));
        assertTrue(lines.get(1).contains("DIRT"), lines.get(1));
    }

    @Test
    void parseResultFormattingIsCappedAtMaxLines() {
        FakeCoreProtectApi api = new FakeCoreProtectApi();
        List<String[]> rows = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            rows.add(new String[] {"p" + i, "placed", "STONE", "0"});
        }
        assertEquals(20, InspectStickBridgeFeature.summarizeLookupResult(api, rows, 20).size());
        assertEquals(20, InspectStickBridgeFeature.summarizeLookupResult(api, rows,
                InspectStickBridgeFeature.MAX_LOOKUP_LINES).size());
    }

    @Test
    void parseResultFallsBackToLegacyFlatteningWithoutParseApi() {
        List<String[]> rows = List.of(new String[] {"a", "b"}, new String[] {"c"});
        assertEquals(
                List.of("a | b", "c"),
                InspectStickBridgeFeature.summarizeLookupResult(null, rows, 20));
        assertEquals(
                List.of("a | b", "c"),
                InspectStickBridgeFeature.summarizeLookupResult(new FakeApiWithoutParseResult(), rows, 20));
        // Non-String[] elements keep legacy scalar behaviour even when parseResult exists.
        assertEquals(
                List.of("only"),
                InspectStickBridgeFeature.summarizeLookupResult(
                        new FakeCoreProtectApi(), List.of("only", "dropped"), 1));
        // The pre-existing 2-arg renderer is unchanged.
        assertEquals(
                List.of("a | b", "c"),
                InspectStickBridgeFeature.summarizeLookupResult(rows, 20));
    }

    // ---- optional: real CoreProtect 25.0 JAR signatures (additive, local only) ----

    @Test
    void realCoreProtectJarSignaturesWhenPresent() throws Exception {
        Path jar = findArtifact("CoreProtect-CE-25.0.jar");
        if (jar == null) {
            // Additive check only: the fake-class tests above always run regardless.
            return;
        }
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {jar.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> api = Class.forName("net.coreprotect.CoreProtectAPI", false, loader);
            Method isEnabled = api.getMethod("isEnabled");
            assertEquals(boolean.class, isEnabled.getReturnType(), "25.0 isEnabled() must return boolean");
            Method testApi = api.getMethod("testAPI");
            assertEquals(void.class, testApi.getReturnType(), "25.0 testAPI() must be void (never invoked)");
            assertNotNull(api.getMethod("parseResult", String[].class));
            assertNotNull(api.getMethod("blockLookup", Block.class, int.class));
            Class<?> options = Class.forName("net.coreprotect.api.LookupOptions", false, loader);
            assertNotNull(
                    api.getMethod("blockLookup", Block.class, options),
                    "25.0 also has the LookupOptions overload that must not be picked");
            Class<?> parseResultType =
                    Class.forName("net.coreprotect.CoreProtectAPI$ParseResult", false, loader);
            assertNotNull(parseResultType.getMethod("getTimestamp"));
            assertNotNull(parseResultType.getMethod("getPlayer"));
            assertNotNull(parseResultType.getMethod("getActionString"));
            assertNotNull(parseResultType.getMethod("getType"));
            assertNotNull(parseResultType.getMethod("isRolledBack"));
        }
    }

    static Path findArtifact(String fileName) {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++) {
            Path candidate = dir.resolve("distribution").resolve("artifacts").resolve("b243c").resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        return null;
    }

}
