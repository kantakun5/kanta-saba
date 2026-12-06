package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Regression tests for W4-A fugu-media-bridge fix (BUG-093). */
final class MediaBridgeWave4SafetyTest {
    @Test
    void bug093AssetRegistryNullAssetIdDoesNotThrowNpe() {
        AssetRegistry registry = new AssetRegistry();
        assertTrue(registry.get(null).isEmpty());
        assertTrue(registry.get(ImageIds.canonicalUuid("not-a-uuid")).isEmpty());
        assertFalse(registry.forget(null));
    }
}
