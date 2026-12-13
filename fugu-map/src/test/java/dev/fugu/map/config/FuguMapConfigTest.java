package dev.fugu.map.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class FuguMapConfigTest {
    @Test
    void defaultsExposeDocumentedValues() {
        FuguMapConfig config = FuguMapConfig.defaults();
        assertEquals(Set.of("world", "world_nether", "world_the_end"), config.mappedWorlds());
        assertEquals("127.0.0.1", config.gatewayHost());
        assertEquals(8790, config.gatewayInternalPort());
        assertEquals("dev", config.deploymentId());
        assertEquals("map-gateway.secret", config.gatewaySecretFile());
        assertFalse(config.production());
        assertEquals(2, config.mesherMaxChunksPerTick());
        assertEquals(256, config.mesherQueueCapacity());
        assertEquals(1000L, config.mesherDebounceMs());
        assertEquals(19.5, config.mesherMinTps());
        assertEquals(16, config.mesherInitialScanMaxConcurrent());
        assertEquals(10, config.mesherInitialScanChunksPerSec());
        assertEquals(180_000L, config.sharedCoordPinTtlMs());
    }

    @Test
    void mappedWorldAllowlistIsFailClosed() {
        FuguMapConfig config = FuguMapConfig.defaults();
        assertTrue(config.isMappedWorld("world"));
        assertTrue(config.isMappedWorld("world_nether"));
        assertTrue(config.isMappedWorld("world_the_end"));
        assertFalse(config.isMappedWorld("fugu_raid"));
        assertFalse(config.isMappedWorld("fugu_hunt_arena"));
        assertFalse(config.isMappedWorld(""));
        assertFalse(config.isMappedWorld(null));
        assertFalse(config.isMappedWorld("World"));
    }

    @Test
    void nullConfigFallsBackToDefaults() {
        assertEquals(FuguMapConfig.defaults(), FuguMapConfig.fromConfig(null));
    }

    @Test
    void emptyMappedWorldsFallsBackToDefaultWhitelist() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("mapped-worlds", java.util.List.of());
        FuguMapConfig config = FuguMapConfig.fromConfig(yaml);
        assertEquals(Set.of("world", "world_nether", "world_the_end"), config.mappedWorlds());
    }

    @Test
    void constructorWithEmptyWorldsFallsBackToDefaultWhitelist() {
        FuguMapConfig config = new FuguMapConfig(
                Set.of(), "127.0.0.1", 8790, "dev", "map-gateway.secret", false,
                2, 256, 1000L, 19.5, 16, 10, 180_000L);
        assertTrue(config.isMappedWorld("world"));
        assertFalse(config.isMappedWorld("fugu_raid"));
    }

    @Test
    void mappedWorldsAreImmutable() {
        FuguMapConfig config = FuguMapConfig.defaults();
        assertThrows(UnsupportedOperationException.class, () -> config.mappedWorlds().add("evil"));
    }

    @Test
    void fromConfigReadsAllSections() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("mapped-worlds", java.util.List.of("world", "custom_map_world"));
        yaml.set("gateway.host", "127.0.0.2");
        yaml.set("gateway.internal-port", 8890);
        yaml.set("gateway.deployment-id", "slot-2");
        yaml.set("gateway.secret-file", "slot2-gateway.secret");
        yaml.set("gateway.production", true);
        yaml.set("mesher.max-chunks-per-tick", 4);
        yaml.set("mesher.queue-capacity", 512);
        yaml.set("mesher.debounce-ms", 250L);
        yaml.set("mesher.min-tps", 18.0);
        yaml.set("mesher.initial-scan-max-concurrent", 8);
        yaml.set("mesher.initial-scan-chunks-per-sec", 20);
        yaml.set("shared-coord-pin-ttl-ms", 60_000L);

        FuguMapConfig config = FuguMapConfig.fromConfig(yaml);
        assertEquals(Set.of("world", "custom_map_world"), config.mappedWorlds());
        assertTrue(config.isMappedWorld("custom_map_world"));
        assertFalse(config.isMappedWorld("world_nether"));
        assertEquals("127.0.0.2", config.gatewayHost());
        assertEquals(8890, config.gatewayInternalPort());
        assertEquals("slot-2", config.deploymentId());
        assertEquals("slot2-gateway.secret", config.gatewaySecretFile());
        assertTrue(config.production());
        assertEquals(4, config.mesherMaxChunksPerTick());
        assertEquals(512, config.mesherQueueCapacity());
        assertEquals(250L, config.mesherDebounceMs());
        assertEquals(18.0, config.mesherMinTps());
        assertEquals(8, config.mesherInitialScanMaxConcurrent());
        assertEquals(20, config.mesherInitialScanChunksPerSec());
        assertEquals(60_000L, config.sharedCoordPinTtlMs());
    }

    @Test
    void invalidGatewayPortFallsBackToDefault() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("gateway.internal-port", 70000);
        assertEquals(8790, FuguMapConfig.fromConfig(yaml).gatewayInternalPort());
        yaml.set("gateway.internal-port", 0);
        assertEquals(8790, FuguMapConfig.fromConfig(yaml).gatewayInternalPort());
    }

    @Test
    void blankStringsFallBackToDefaults() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("gateway.host", "  ");
        yaml.set("gateway.deployment-id", "");
        yaml.set("gateway.secret-file", null);
        FuguMapConfig config = FuguMapConfig.fromConfig(yaml);
        assertEquals("127.0.0.1", config.gatewayHost());
        assertEquals("dev", config.deploymentId());
        assertEquals("map-gateway.secret", config.gatewaySecretFile());
    }
}
