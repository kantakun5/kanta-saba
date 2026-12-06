package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MailboxIconsTest {
    @Test
    void customModelDataDoesNotCollideWithTickets() {
        assertEquals(11001, MailboxIcons.CMD_EMPTY);
        assertEquals(11002, MailboxIcons.CMD_PENDING);
        assertTrue(MailboxIcons.CMD_EMPTY > 10011);
        assertEquals("mailbox", MailboxIcons.MODEL_EMPTY.getKey());
        assertEquals("mailbox_pending", MailboxIcons.MODEL_PENDING.getKey());
        assertEquals("fugu", MailboxIcons.MODEL_EMPTY.getNamespace());
        assertEquals(-1, MailboxIcons.UNKNOWN);
        assertEquals(MailboxIcons.UNKNOWN, MailboxIcons.pendingCount(null));
    }

    @Test
    void resourcePackHasMailboxTexturesAndDispatch() throws Exception {
        Path pack = Path.of("..", "distribution", "resourcepack", "fugu-gacha");
        String paper = Files.readString(pack.resolve("assets/minecraft/items/paper.json"));
        assertTrue(paper.contains("11001"));
        assertTrue(paper.contains("11002"));
        assertTrue(paper.contains("fugu:item/hub_mailbox"));
        assertTrue(paper.contains("fugu:item/hub_mailbox_pending"));
        assertTrue(Files.isRegularFile(pack.resolve("assets/fugu/textures/item/hub/mailbox.png")));
        assertTrue(Files.isRegularFile(pack.resolve("assets/fugu/textures/item/hub/mailbox_pending.png")));
        assertTrue(Files.isRegularFile(pack.resolve("assets/fugu/items/mailbox.json")));
        assertTrue(Files.isRegularFile(pack.resolve("assets/fugu/items/mailbox_pending.json")));
    }
}
