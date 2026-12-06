package dev.fugu.companion.fabric.hub;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class HubMailboxTextureSyncTest {

    @Test
    void companionMailboxTexturesMatchResourcePackSha256ByteForByte() throws Exception {
        Path repoRoot = findRepoRoot();
        for (String name : new String[] {"mailbox.png", "mailbox_pending.png"}) {
            Path src =
                    repoRoot.resolve("distribution")
                            .resolve("resourcepack")
                            .resolve("fugu-gacha")
                            .resolve("assets")
                            .resolve("fugu")
                            .resolve("textures")
                            .resolve("item")
                            .resolve("hub")
                            .resolve(name);
            Path dst =
                    repoRoot.resolve("fugu-companion-fabric")
                            .resolve("src")
                            .resolve("client")
                            .resolve("resources")
                            .resolve("assets")
                            .resolve("fugu-companion")
                            .resolve("textures")
                            .resolve("gui")
                            .resolve("hub")
                            .resolve(name);

            assertTrue(Files.isRegularFile(src), "Missing resource pack texture: " + src);
            assertTrue(Files.isRegularFile(dst), "Missing companion texture: " + dst);

            byte[] srcBytes = Files.readAllBytes(src);
            byte[] dstBytes = Files.readAllBytes(dst);
            assertTrue(srcBytes.length > 0, "Empty texture: " + src);
            assertArrayEquals(srcBytes, dstBytes, "Byte mismatch for " + name);
            assertEquals(sha256(srcBytes), sha256(dstBytes), "SHA-256 mismatch for " + name);
        }
    }

    private static Path findRepoRoot() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 6 && cur != null; i++) {
            if (Files.isDirectory(cur.resolve("distribution")) && Files.isDirectory(cur.resolve("fugu-companion-fabric"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return Path.of("").toAbsolutePath().normalize();
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        return HexFormat.of().formatHex(digest);
    }
}
