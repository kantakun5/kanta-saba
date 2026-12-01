package dev.fugu.jukebox.service;

import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import dev.fugu.jukebox.store.JukeboxRegistry.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BackpackHotbarTest {
    @Test
    void fullHotbarRefusesWithExactJapaneseMessageAndLeavesRegistryUntouched(@TempDir Path tempDir) throws Exception {
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("reg.ndjson"));
        UUID owner = UUID.randomUUID();
        UUID world = UUID.randomUUID();
        BlockKey pos = new BlockKey(world, 1, 64, 2);
        JukeboxInstance placed = reg.registerPlaced(owner, pos);

        boolean[] allFull = new boolean[9];
        Arrays.fill(allFull, true);

        BackpackHotbarPolicy.PickupDecision decision = BackpackHotbarPolicy.attemptPickupFromPlaced(
                reg, placed.instanceId(), owner, false, allFull
        );

        assertFalse(decision.ok());
        assertEquals(BackpackHotbarPolicy.Status.HOTBAR_FULL, decision.status());
        assertEquals("\u300C\u30DB\u30C3\u30C8\u30D0\u30FC\u3092\u958B\u3051\u3066\u304F\u3060\u3055\u3044\u300D", decision.message());
        assertEquals("「ホットバーを開けてください」", BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE);
        assertEquals(-1, decision.hotbarSlot());

        // Verify block and registry state are completely untouched
        JukeboxInstance after = reg.findById(placed.instanceId()).orElseThrow();
        assertEquals(State.PLACED, after.state());
        assertEquals(1L, after.version());
        assertTrue(reg.findByBlock(pos).isPresent());
        assertTrue(reg.findCarriedByOwner(owner).isEmpty());
    }

    @Test
    void freeHotbarSlotZeroThroughEightSucceedsAndCommitsCarried(@TempDir Path tempDir) throws Exception {
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("reg.ndjson"));
        UUID owner = UUID.randomUUID();
        UUID world = UUID.randomUUID();
        BlockKey pos = new BlockKey(world, 5, 70, 5);
        JukeboxInstance placed = reg.registerPlaced(owner, pos);

        boolean[] slot7Free = new boolean[9];
        Arrays.fill(slot7Free, true);
        slot7Free[7] = false;

        BackpackHotbarPolicy.PickupDecision decision = BackpackHotbarPolicy.attemptPickupFromPlaced(
                reg, placed.instanceId(), owner, false, slot7Free
        );

        assertTrue(decision.ok());
        assertEquals(BackpackHotbarPolicy.Status.OK, decision.status());
        assertEquals(7, decision.hotbarSlot());
        assertEquals(State.CARRIED, decision.instance().state());
        assertTrue(reg.findByBlock(pos).isEmpty());
        assertTrue(reg.findCarriedByOwner(owner).isPresent());
    }

    @Test
    void newBackpackCommandAlsoRefusesWhenHotbarFull(@TempDir Path tempDir) throws Exception {
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("reg.ndjson"));
        UUID owner = UUID.randomUUID();
        boolean[] full = {true, true, true, true, true, true, true, true, true};

        BackpackHotbarPolicy.PickupDecision denied = BackpackHotbarPolicy.attemptCreateNewBackpack(reg, owner, full);
        assertFalse(denied.ok());
        assertEquals("「ホットバーを開けてください」", denied.message());
        assertTrue(reg.findCarriedByOwner(owner).isEmpty());

        boolean[] slot0Free = {false, true, true, true, true, true, true, true, true};
        BackpackHotbarPolicy.PickupDecision ok = BackpackHotbarPolicy.attemptCreateNewBackpack(reg, owner, slot0Free);
        assertTrue(ok.ok());
        assertEquals(0, ok.hotbarSlot());
        assertEquals(State.CARRIED, ok.instance().state());
    }
}
