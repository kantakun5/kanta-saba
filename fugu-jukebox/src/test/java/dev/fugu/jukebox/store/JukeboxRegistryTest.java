package dev.fugu.jukebox.store;

import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import dev.fugu.jukebox.store.JukeboxRegistry.State;
import dev.fugu.jukebox.store.JukeboxRegistry.TransitionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JukeboxRegistryTest {
    @Test
    void placedToCarriedToRecoveryToPlacedMaintainsExactlyOnceAndReloadsAtomically(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("registry.ndjson");
        JukeboxRegistry reg = new JukeboxRegistry(file);
        reg.load();

        UUID owner = UUID.randomUUID();
        UUID world = UUID.randomUUID();
        BlockKey pos1 = new BlockKey(world, 10, 64, -20);

        JukeboxInstance placed = reg.registerPlaced(owner, pos1);
        assertEquals(State.PLACED, placed.state());
        assertEquals(1L, placed.version());
        assertEquals(1, reg.countLiveInstances(placed.instanceId()));

        // Update playback state before pickup
        reg.updatePlaybackSnapshot(placed.instanceId(), "trk_abc", "alb_1", 2, 42_500L, false);

        // PLACED -> CARRIED
        TransitionResult carriedRes = reg.transitionPlacedToCarried(placed.instanceId(), owner, false);
        assertTrue(carriedRes.ok());
        JukeboxInstance carried = carriedRes.instance();
        assertEquals(State.CARRIED, carried.state());
        assertEquals(2L, carried.version());
        assertTrue(reg.findByBlock(pos1).isEmpty());
        assertEquals("trk_abc", carried.activeTrackId());
        assertEquals(42_500L, carried.positionMs());
        assertTrue(reg.isAuthoritativeCarriedCopy(carried.instanceId(), carried.version(), carried.nonce(), owner));

        // Death (both keepInventory=true and keepInventory=false call transitionToRecovery idempotently)
        TransitionResult rec1 = reg.transitionToRecovery(carried.instanceId());
        assertTrue(rec1.ok());
        assertFalse(rec1.alreadyInState());
        assertEquals(State.RECOVERY, rec1.instance().state());
        assertEquals(3L, rec1.instance().version());

        // Second death/inventory pass is strictly idempotent (never duplicates)
        TransitionResult rec2 = reg.transitionToRecovery(carried.instanceId());
        assertTrue(rec2.ok());
        assertTrue(rec2.alreadyInState());
        assertEquals(3L, rec2.instance().version());
        assertEquals(1, reg.findRecoveryByOwner(owner).size());
        assertEquals(1, reg.countLiveInstances(carried.instanceId()));

        // Old carried PDC tag is now rejected as stale/clone
        assertFalse(reg.isAuthoritativeCarriedCopy(carried.instanceId(), carried.version(), carried.nonce(), owner));

        // Simulate crash & reload from crash-atomic NDJSON file
        JukeboxRegistry reloaded = new JukeboxRegistry(file);
        reloaded.load();
        List<JukeboxInstance> inbox = reloaded.findRecoveryByOwner(owner);
        assertEquals(1, inbox.size());
        assertEquals(placed.instanceId(), inbox.get(0).instanceId());
        assertEquals("trk_abc", inbox.get(0).activeTrackId());
        assertEquals(42_500L, inbox.get(0).positionMs());

        // Claim recovery -> CARRIED (new version 4 & fresh nonce)
        TransitionResult claimed = reloaded.claimRecoveryToCarried(placed.instanceId(), owner, false);
        assertTrue(claimed.ok());
        assertEquals(State.CARRIED, claimed.instance().state());
        assertEquals(4L, claimed.instance().version());
        assertNotEquals(carried.nonce(), claimed.instance().nonce());
        assertTrue(reloaded.isAuthoritativeCarriedCopy(
                claimed.instance().instanceId(), claimed.instance().version(), claimed.instance().nonce(), owner));

        // CARRIED -> PLACED at new coordinates
        BlockKey pos2 = new BlockKey(world, 50, 70, 80);
        TransitionResult placedAgain = reloaded.transitionCarriedToPlaced(placed.instanceId(), owner, false, pos2);
        assertTrue(placedAgain.ok());
        assertEquals(State.PLACED, placedAgain.instance().state());
        assertEquals(5L, placedAgain.instance().version());
        assertTrue(reloaded.findByBlock(pos2).isPresent());
        assertEquals(1, reloaded.countLiveInstances(placed.instanceId()));
    }

    @Test
    void rejectsNonOwnerAndDetectsCreativeClones(@TempDir Path tempDir) throws Exception {
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("reg.ndjson"));
        UUID owner = UUID.randomUUID();
        UUID intruder = UUID.randomUUID();
        UUID world = UUID.randomUUID();
        BlockKey pos = new BlockKey(world, 3, 65, 9);

        JukeboxInstance placed = reg.registerPlaced(owner, pos);
        assertFalse(reg.canModify(placed, intruder, false));
        assertTrue(reg.canModify(placed, intruder, true)); // admin allowed

        TransitionResult deniedPickup = reg.transitionPlacedToCarried(placed.instanceId(), intruder, false);
        assertFalse(deniedPickup.ok());
        assertEquals("not_owner", deniedPickup.error());
        assertEquals(State.PLACED, reg.findById(placed.instanceId()).orElseThrow().state());

        TransitionResult deniedConsume = reg.consumeInstance(placed.instanceId(), intruder, false);
        assertFalse(deniedConsume.ok());
        assertEquals("not_owner", deniedConsume.error());

        // Owner picks up -> verify creative clone checks (wrong holder, wrong version, wrong nonce)
        JukeboxInstance carried = reg.transitionPlacedToCarried(placed.instanceId(), owner, false).instance();
        assertFalse(reg.isAuthoritativeCarriedCopy(carried.instanceId(), carried.version(), carried.nonce(), intruder));
        assertFalse(reg.isAuthoritativeCarriedCopy(carried.instanceId(), carried.version() - 1L, carried.nonce(), owner));
        assertFalse(reg.isAuthoritativeCarriedCopy(carried.instanceId(), carried.version(), "forged_nonce", owner));
    }

    @Test
    void chunkQueryAndConsumePersistCorrectly(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("chunks.ndjson");
        JukeboxRegistry reg = new JukeboxRegistry(file);
        UUID owner = UUID.randomUUID();
        UUID world = UUID.randomUUID();

        JukeboxInstance a = reg.registerPlaced(owner, new BlockKey(world, 33, 64, 17)); // chunk (2, 1)
        JukeboxInstance b = reg.registerPlaced(owner, new BlockKey(world, 47, 64, 31)); // chunk (2, 1)
        reg.registerPlaced(owner, new BlockKey(world, 64, 64, 17));                     // chunk (4, 1)

        assertEquals(2, reg.findPlacedInChunk(world, 2, 1).size());
        assertEquals(1, reg.findPlacedInChunk(world, 4, 1).size());

        TransitionResult consumed = reg.consumeInstance(a.instanceId(), owner, false);
        assertTrue(consumed.ok());
        assertEquals(State.CONSUMED, consumed.instance().state());
        assertEquals(0, reg.countLiveInstances(a.instanceId()));
        assertEquals(1, reg.findPlacedInChunk(world, 2, 1).size());
        assertEquals(b.instanceId(), reg.findPlacedInChunk(world, 2, 1).get(0).instanceId());
    }
}
