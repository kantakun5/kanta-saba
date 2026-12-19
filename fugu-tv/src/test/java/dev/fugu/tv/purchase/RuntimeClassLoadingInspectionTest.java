package dev.fugu.tv.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

/**
 * Inspection B: real runtime class resolution with platform parent and
 * [targetJar, ...verifyIsolationRuntimeDeps] URLs (test classpath NOT inherited).
 * All 10 general / 13 verify classes are asserted unconditionally (no skip branch).
 * Wave 2B adds TvEquipmentProvider, TvTraderPurchaseBridge, TvPublicHistoryStore
 * and TvHubPanelProvider, whose declared signatures stay within fugu-core-api,
 * fugu-contracts and the Paper API.
 */
class RuntimeClassLoadingInspectionTest {

    private static Path generalJar() {
        String p = System.getProperty("fugu.tv.generalJarPath");
        return Path.of(p != null && !p.isBlank() ? p : "build/libs/FuguTv-0.1.0-TV.jar").toAbsolutePath();
    }

    private static Path verifyJar() {
        String p = System.getProperty("fugu.tv.verifyJarPath");
        return Path.of(p != null && !p.isBlank() ? p : "build/libs/FuguTv-0.1.0-TV-verify.jar").toAbsolutePath();
    }

    private static List<URL> depUrls() throws Exception {
        List<URL> urls = new ArrayList<>();
        String deps = System.getProperty("fugu.tv.approvedRuntimeDepJars", "");
        for (String part : deps.split(File.pathSeparator)) {
            if (!part.isBlank()) {
                urls.add(Path.of(part).toUri().toURL());
            }
        }
        return urls;
    }

    private static boolean jarContains(Path jar, String className) throws Exception {
        String entry = className.replace('.', '/') + ".class";
        try (JarFile jf = new JarFile(jar.toFile())) {
            return jf.getEntry(entry) != null;
        }
    }

    private static File codeSourceFile(Class<?> clazz) throws Exception {
        var cs = clazz.getProtectionDomain().getCodeSource();
        if (cs == null || cs.getLocation() == null) {
            fail(clazz.getName() + " has no CodeSource");
        }
        return new File(cs.getLocation().toURI());
    }

    private void assertLoadsWithDeps(Path jar, List<String> classNames) throws Exception {
        List<URL> urls = new ArrayList<>();
        urls.add(jar.toAbsolutePath().toUri().toURL());
        urls.addAll(depUrls());
        assertTrue(urls.size() >= 5, "expected target jar + 4 isolation runtime deps, got " + urls.size());
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]),
                ClassLoader.getPlatformClassLoader())) {
            for (String name : classNames) {
                assertTrue(jarContains(jar, name), "required class missing from jar: " + name);
                Class<?> c;
                try {
                    c = Class.forName(name, true, loader);
                } catch (Throwable t) {
                    fail("class failed to load/resolve in inspection B: " + name + " -> " + t);
                    return;
                }
                // Force declared signature resolution (fields + method types).
                c.getDeclaredMethods();
                c.getDeclaredFields();
                assertEquals(jar.toAbsolutePath().toFile().getCanonicalFile(),
                        codeSourceFile(c).getCanonicalFile(), name);
            }
        }
    }

    private static URLClassLoader loaderWithDeps(Path jar) throws Exception {
        List<URL> urls = new ArrayList<>();
        urls.add(jar.toAbsolutePath().toUri().toURL());
        urls.addAll(depUrls());
        return new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader());
    }

    @Test
    void inspectionBGeneralJar() throws Exception {
        assertLoadsWithDeps(generalJar(), List.of(
                "dev.fugu.tv.FuguTvPlugin",
                "dev.fugu.tv.db.TvDatabase",
                "dev.fugu.tv.furniture.TvFurnitureManager",
                "dev.fugu.tv.purchase.TvPurchaseService",
                "dev.fugu.tv.playback.TvPlaybackManager",
                "dev.fugu.tv.cmd.TvCommand",
                "dev.fugu.tv.purchase.TvEquipmentProvider",
                "dev.fugu.tv.purchase.TvTraderPurchaseBridge",
                "dev.fugu.tv.catalog.TvPublicHistoryStore",
                "dev.fugu.tv.hub.TvHubPanelProvider"));
        // Verify classes must be absent and ServiceLoader must yield strictly 0 in the general JAR.
        try (URLClassLoader loader = loaderWithDeps(generalJar())) {
            for (String verifyClass : List.of(
                    "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate",
                    "dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl",
                    "dev.fugu.tv.verify.cmd.TvVerifyCommandHandler")) {
                try {
                    Class.forName(verifyClass, true, loader);
                    fail("verify class leaked into general JAR loader: " + verifyClass);
                } catch (ClassNotFoundException expected) {
                    // required absence
                }
            }
            Class<?> spi = Class.forName("dev.fugu.tv.purchase.TvVerifyExtension", true, loader);
            @SuppressWarnings("unchecked")
            var providers = ServiceLoader.load((Class<TvVerifyExtension>) spi, loader).stream().toList();
            assertEquals(0, providers.size());
        }
    }

    @Test
    void inspectionBVerifyJar() throws Exception {
        assertLoadsWithDeps(verifyJar(), List.of(
                "dev.fugu.tv.FuguTvPlugin",
                "dev.fugu.tv.db.TvDatabase",
                "dev.fugu.tv.furniture.TvFurnitureManager",
                "dev.fugu.tv.purchase.TvPurchaseService",
                "dev.fugu.tv.playback.TvPlaybackManager",
                "dev.fugu.tv.cmd.TvCommand",
                "dev.fugu.tv.purchase.TvEquipmentProvider",
                "dev.fugu.tv.purchase.TvTraderPurchaseBridge",
                "dev.fugu.tv.catalog.TvPublicHistoryStore",
                "dev.fugu.tv.hub.TvHubPanelProvider",
                "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate",
                "dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl",
                "dev.fugu.tv.verify.cmd.TvVerifyCommandHandler"));
        // Strict SPI count in the verify JAR: exactly 1 provider (the impl class).
        try (URLClassLoader loader = loaderWithDeps(verifyJar())) {
            Class<?> spi = Class.forName("dev.fugu.tv.purchase.TvVerifyExtension", true, loader);
            @SuppressWarnings("unchecked")
            var providers = ServiceLoader.load((Class<TvVerifyExtension>) spi, loader).stream().toList();
            assertEquals(1, providers.size());
            assertTrue(providers.get(0).type().getName().endsWith("TvVerifyExtensionImpl"));
        }
    }
}
