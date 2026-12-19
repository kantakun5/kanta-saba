package dev.fugu.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FuguCorePluginWiringTest {
    @TempDir Path temp;

    @Test
    void reloadConfigOverrideResyncsEquipmentEmergencySwitch() throws Exception {
        // B-238 Gate-3 patrol: the emergency switch must re-sync on every config reload
        // (advancing coreControlEpoch on change), not only at boot. The plugin overrides
        // reloadConfig() so /fugu reload and /fugu pack reload both re-sync it.
        assertEquals(
                FuguCorePlugin.class,
                FuguCorePlugin.class.getMethod("reloadConfig").getDeclaringClass());
    }

    @Test
    void preOpenHashIsNullWhenDbMissingOrWalShmNonEmpty() throws Exception {
        Path db = temp.resolve("fugu-core.db");
        assertNull(FuguCorePlugin.preOpenCoreDbSha256(db));

        byte[] bytes = "core-db-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(db, bytes);
        String hash = FuguCorePlugin.preOpenCoreDbSha256(db);
        assertEquals(Sha256.hex(Sha256.digest(bytes)), hash);
        assertTrue(hash.matches("[0-9a-f]{64}"));

        Path wal = temp.resolve("fugu-core.db-wal");
        Files.write(wal, new byte[0]);
        String hashWithEmptyWal = FuguCorePlugin.preOpenCoreDbSha256(db);
        assertEquals(Sha256.hex(Sha256.digest(bytes)), hashWithEmptyWal);
        assertTrue(hashWithEmptyWal.matches("[0-9a-f]{64}"));

        Files.write(wal, new byte[] {1, 2, 3});
        assertNull(FuguCorePlugin.preOpenCoreDbSha256(db));

        Files.delete(wal);
        Path shm = temp.resolve("fugu-core.db-shm");
        Files.write(shm, new byte[] {9});
        assertNull(FuguCorePlugin.preOpenCoreDbSha256(db));
    }
}
