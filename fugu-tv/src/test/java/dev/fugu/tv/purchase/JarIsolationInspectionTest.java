package dev.fugu.tv.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

/** Inspection A: pure-Java / JarFile entry / SPI inspection with platform parent. */
class JarIsolationInspectionTest {

    static Path generalJar() {
        String p = System.getProperty("fugu.tv.generalJarPath");
        if (p != null && !p.isBlank()) {
            return Path.of(p);
        }
        return Path.of("build/libs/FuguTv-0.1.0-TV.jar").toAbsolutePath();
    }

    static Path verifyJar() {
        String p = System.getProperty("fugu.tv.verifyJarPath");
        if (p != null && !p.isBlank()) {
            return Path.of(p);
        }
        return Path.of("build/libs/FuguTv-0.1.0-TV-verify.jar").toAbsolutePath();
    }

    private static List<String> entries(Path jar) throws Exception {
        List<String> out = new ArrayList<>();
        try (JarFile jf = new JarFile(jar.toFile())) {
            jf.stream().forEach(e -> out.add(e.getName()));
        }
        return out;
    }

    private static String entryText(Path jar, String name) throws Exception {
        try (JarFile jf = new JarFile(jar.toFile())) {
            var e = jf.getEntry(name);
            if (e == null) {
                return null;
            }
            return new String(jf.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static URLClassLoader loaderFor(Path jar) throws Exception {
        return new URLClassLoader(new URL[] {jar.toUri().toURL()},
                ClassLoader.getPlatformClassLoader());
    }

    private static File codeSourceFile(Class<?> clazz) throws Exception {
        var cs = clazz.getProtectionDomain().getCodeSource();
        assertTrue(cs != null && cs.getLocation() != null, clazz.getName() + " has no CodeSource");
        return new File(cs.getLocation().toURI());
    }

    /** Minimal strict JSON parser (objects/arrays/strings/numbers/literals) for manifest validation. */
    private static final class MiniJson {
        private final String s;
        private int i;

        MiniJson(String s) { this.s = s; }

        Object parse() {
            Object v = value();
            ws();
            if (i != s.length()) {
                throw new AssertionError("trailing JSON content at " + i);
            }
            return v;
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private Object value() {
            ws();
            if (i >= s.length()) {
                throw new AssertionError("unexpected JSON EOF");
            }
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> { expect("true"); yield Boolean.TRUE; }
                case 'f' -> { expect("false"); yield Boolean.FALSE; }
                case 'n' -> { expect("null"); yield null; }
                default -> number();
            };
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, i)) {
                throw new AssertionError("invalid JSON literal at " + i);
            }
            i += literal.length();
        }

        private Map<String, Object> object() {
            Map<String, Object> map = new java.util.LinkedHashMap<>();
            i++;
            ws();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return map;
            }
            while (true) {
                ws();
                String key = string();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') {
                    throw new AssertionError("expected ':' at " + i);
                }
                i++;
                map.put(key, value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    return map;
                }
                throw new AssertionError("expected ',' or '}' at " + i);
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            i++;
            ws();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return list;
            }
            while (true) {
                list.add(value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    return list;
                }
                throw new AssertionError("expected ',' or ']' at " + i);
            }
        }

        private String string() {
            if (s.charAt(i) != '"') {
                throw new AssertionError("expected string at " + i);
            }
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (i >= s.length()) {
                        break;
                    }
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> throw new AssertionError("invalid JSON escape: \\" + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new AssertionError("unterminated JSON string");
        }

        private Object number() {
            int start = i;
            while (i < s.length() && "-+0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            if (start == i) {
                throw new AssertionError("invalid JSON value at " + start);
            }
            return Double.parseDouble(s.substring(start, i));
        }
    }

    @Test
    void candidateManifestIsValidJsonWithFourJarsAndInspections() throws Exception {
        String path = System.getProperty("fugu.tv.candidateManifestPath");
        Path manifest = path == null || path.isBlank()
                ? Path.of("build/fugu-tv-artifacts-g1-candidate.json").toAbsolutePath()
                : Path.of(path);
        assertTrue(Files.isRegularFile(manifest), "candidate manifest missing: " + manifest);
        Object parsed = new MiniJson(Files.readString(manifest, StandardCharsets.UTF_8)).parse();
        assertTrue(parsed instanceof java.util.Map<?, ?>, "manifest root must be a JSON object");
        @SuppressWarnings("unchecked")
        var root = (java.util.Map<String, Object>) parsed;
        assertEquals("gate1-candidate", root.get("gate"));
        assertTrue(root.get("artifacts") instanceof java.util.Map<?, ?>);
        @SuppressWarnings("unchecked")
        var artifacts = (java.util.Map<String, Object>) root.get("artifacts");
        assertEquals(4, artifacts.size(), "manifest must record exactly the 4 collected JARs");
        for (Object value : artifacts.values()) {
            @SuppressWarnings("unchecked")
            var artifact = (java.util.Map<String, Object>) value;
            assertTrue(String.valueOf(artifact.get("path")).length() > 1);
            assertTrue(String.valueOf(artifact.get("sha256")).matches("[0-9a-f]{64}"));
            assertTrue(artifact.get("bytes") instanceof Number && ((Number) artifact.get("bytes")).doubleValue() > 0);
        }
        assertTrue(root.get("verifyIsolationRuntimeDeps") instanceof List<?>);
        for (String inspectionKey : List.of("inspectionA", "inspectionB")) {
            @SuppressWarnings("unchecked")
            var inspection = (java.util.Map<String, Object>) root.get(inspectionKey);
            assertEquals(Boolean.TRUE, inspection.get("passed"), inspectionKey + " must pass");
            for (String jarKey : List.of("generalJar", "verifyJar")) {
                @SuppressWarnings("unchecked")
                var jar = (java.util.Map<String, Object>) inspection.get(jarKey);
                assertTrue(String.valueOf(jar.get("sha256")).matches("[0-9a-f]{64}"), inspectionKey + "." + jarKey);
            }
        }
    }

    @Test
    void generalJarHasNoVerifyEntriesOrServiceRegistration() throws Exception {
        Path general = generalJar();
        assertTrue(Files.isRegularFile(general), "general jar missing: " + general);
        List<String> names = entries(general);
        assertTrue(names.stream().noneMatch(n -> n.startsWith("dev/fugu/tv/verify/")),
                "general jar leaks verify entries");
        assertFalse(names.contains("META-INF/services/dev.fugu.tv.purchase.TvVerifyExtension"));
        assertTrue(names.contains("dev/fugu/tv/core/protocol/TvProtocolConstants.class"));
        assertTrue(names.contains("dev/fugu/tv/purchase/TvVerifyExtension.class"));
        assertEquals(1, names.stream().filter("META-INF/fugu-tv-build.properties"::equals).count());
        String props = entryText(general, "META-INF/fugu-tv-build.properties");
        assertTrue(props.contains("verify-harness-compiled=false"));
        assertTrue(props.contains("release-channel=wave2a-general"));
    }

    @Test
    void verifyJarHasGateAndVerifyBuildProperties() throws Exception {
        Path verify = verifyJar();
        assertTrue(Files.isRegularFile(verify), "verify jar missing: " + verify);
        List<String> names = entries(verify);
        assertTrue(names.contains("dev/fugu/tv/core/protocol/TvProtocolConstants.class"));
        assertTrue(names.contains("dev/fugu/tv/purchase/TvVerifyExtension.class"));
        assertTrue(names.contains("dev/fugu/tv/verify/gate/VerifyEphemeralPurchaseGate.class"));
        assertEquals(1, names.stream().filter("META-INF/fugu-tv-build.properties"::equals).count());
        String props = entryText(verify, "META-INF/fugu-tv-build.properties");
        assertTrue(props.contains("verify-harness-compiled=true"));
        assertTrue(props.contains("release-channel=wave2a-verify-only"));
    }

    @Test
    void inspectionAClassLoadingGeneral() throws Exception {
        Path general = generalJar().toAbsolutePath();
        try (URLClassLoader loader = loaderFor(general)) {
            for (String name : List.of(
                    "dev.fugu.tv.core.protocol.TvProtocolConstants",
                    "dev.fugu.tv.config.TvBuildMetadata",
                    "dev.fugu.tv.purchase.TvVerifyExtension")) {
                Class<?> c = Class.forName(name, true, loader);
                assertEquals(general.toFile().getCanonicalFile(), codeSourceFile(c).getCanonicalFile(), name);
            }
            assertThrows(ClassNotFoundException.class, () ->
                    Class.forName("dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate", true, loader));
            assertThrows(ClassNotFoundException.class, () ->
                    Class.forName("dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl", true, loader));
            assertThrows(ClassNotFoundException.class, () ->
                    Class.forName("dev.fugu.tv.verify.cmd.TvVerifyCommandHandler", true, loader));
            Class<?> spi = Class.forName("dev.fugu.tv.purchase.TvVerifyExtension", true, loader);
            assertEquals(0, ServiceLoader.load((Class<TvVerifyExtension>) spi, loader).stream().count());
            Class<?> meta = Class.forName("dev.fugu.tv.config.TvBuildMetadata", true, loader);
            Object instance = meta.getMethod("load").invoke(null);
            var compiled = (Boolean) meta.getMethod("verifyHarnessCompiled").invoke(instance);
            assertFalse(compiled);
        }
    }

    @Test
    void inspectionAClassLoadingVerify() throws Exception {
        Path verify = verifyJar().toAbsolutePath();
        assertTrue(entries(verify).contains("META-INF/services/dev.fugu.tv.purchase.TvVerifyExtension"),
                "verify jar must carry the SPI registration unconditionally");
        try (URLClassLoader loader = loaderFor(verify)) {
            for (String name : List.of(
                    "dev.fugu.tv.core.protocol.TvProtocolConstants",
                    "dev.fugu.tv.config.TvBuildMetadata",
                    "dev.fugu.tv.purchase.TvVerifyExtension",
                    "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate")) {
                Class<?> c = Class.forName(name, true, loader);
                assertEquals(verify.toFile().getCanonicalFile(), codeSourceFile(c).getCanonicalFile(), name);
            }
            // Strict SPI count: exactly one provider, the verify impl class (no conditional branch).
            Class<?> spi = Class.forName("dev.fugu.tv.purchase.TvVerifyExtension", true, loader);
            var providers = ServiceLoader.load((Class<TvVerifyExtension>) spi, loader).stream().toList();
            assertEquals(1, providers.size());
            assertTrue(providers.get(0).type().getName().endsWith("TvVerifyExtensionImpl"));
        }
    }
}
