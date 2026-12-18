package dev.fugu.tv.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.net.TvSubscriptionManager;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Minimal Stage-2 final-wiring checks for {@code FuguTvPlugin}: the Lane
 * B3-Code getters exist with the expected types, the plugin bytecode carries
 * no direct (slashed internal-name) reference to any verify-package class,
 * and the source uses the reflective verify binding plus the playback
 * manager's normal-restart reset instead of ad-hoc IDLE SQL.
 */
class FuguTvPluginWiringTest {

    @Test
    void exposesLaneB3ComponentGetters() throws Exception {
        Class<?> plugin = Class.forName("dev.fugu.tv.FuguTvPlugin", false,
                FuguTvPluginWiringTest.class.getClassLoader());
        assertEquals(TvPlaybackManager.class, plugin.getMethod("playbackManager").getReturnType());
        assertEquals(TvSubscriptionManager.class, plugin.getMethod("subscriptionManager").getReturnType());
        assertEquals(TvCatalogService.class, plugin.getMethod("catalogService").getReturnType());
        assertEquals(TvActorSessionRegistry.class, plugin.getMethod("actorSessionRegistry").getReturnType());
        assertEquals(TvActorSessionRegistry.class, plugin.getMethod("actorRegistry").getReturnType());
        assertNotNull(plugin.getMethod("channelHandler"));
        assertNotNull(plugin.getMethod("tvCommand"));
        assertNotNull(plugin.getMethod("resourcePackBridge"));
    }

    @Test
    void bytecodeHasNoDirectVerifyClassReference() throws Exception {
        try (var in = FuguTvPluginWiringTest.class.getResourceAsStream("/dev/fugu/tv/FuguTvPlugin.class")) {
            assertNotNull(in, "FuguTvPlugin.class missing from test classpath");
            String bytes = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            // A direct type reference would store the slashed internal name in the
            // constant pool; the reflective Class.forName dotted strings must not
            // be accompanied by any such entry in the general-JAR class.
            assertFalse(bytes.contains("dev/fugu/tv/verify/"),
                    "FuguTvPlugin bytecode references a verify-package class directly");
        }
    }

    @Test
    void sourceWiringUsesReflectiveBindingAndPlaybackReset() throws Exception {
        Path source = Path.of("src/main/java/dev/fugu/tv/FuguTvPlugin.java");
        if (!Files.isRegularFile(source)) {
            source = Path.of("fugu-tv/src/main/java/dev/fugu/tv/FuguTvPlugin.java");
        }
        assertTrue(Files.isRegularFile(source), "plugin source not reachable from test working dir");
        String text = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(text.contains("import dev.fugu.tv.verify."),
                "FuguTvPlugin must not import a verify-package type");
        assertTrue(text.contains("resetActiveForNormalRestart"), "normal-restart IDLE reset must go through playbackManager");
        assertFalse(text.contains("SET play_state='IDLE'"), "ad-hoc IDLE SQL must be replaced by resetActiveForNormalRestart");
        assertTrue(text.contains("setInvalidationSink(playbackManager)"));
        assertTrue(text.contains("setLeaseInvalidator"));
        assertTrue(text.contains("registerChannels()"));
        assertTrue(text.contains("unregisterChannels()"));
        assertTrue(text.contains("tickAutoAdvance"));
        assertTrue(text.contains("setVerifyDelegate"));
        assertTrue(text.contains("Class.forName("), "verify components must be reached reflectively");
        assertTrue(text.contains("bindGate"), "verify extension gate must be bound reflectively");
    }
}
