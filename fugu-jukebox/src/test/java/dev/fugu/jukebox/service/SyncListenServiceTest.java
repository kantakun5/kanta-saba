package dev.fugu.jukebox.service;

import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.TrackMeta;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SyncListenServiceTest {

    private static PlaybackSession dummySession(UUID ownerUuid, String ownerName) {
        TrackMeta track = new TrackMeta(
                "trk_1", "a".repeat(64), "b".repeat(64), "Test Song", "Artist",
                180_000L, "yt:1", "opus", "", 1000L
        );
        return new PlaybackSession(
                "ses_" + ownerName, UUID.randomUUID(), ownerUuid, ownerName,
                PlaybackSession.Mode.PLACED, UUID.randomUUID(), "minecraft:overworld",
                0.5, 64.5, 0.5, 48.0, track, "", List.of(track), 0,
                "", "", 1L, 1000L, 0L, false, DefaultEqProfiles.FLAT, 1L
        );
    }

    @Test
    void rejectsSelfOfflineDeniedAndIdleHostsWithClearJapaneseMessages() {
        SyncListenService svc = new SyncListenService();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID carol = UUID.randomUUID();
        Set<UUID> online = new HashSet<>(Set.of(alice, bob));
        Map<UUID, Boolean> allow = new HashMap<>(Map.of(alice, true, bob, false));
        Map<UUID, PlaybackSession> own = new HashMap<>();

        var self = svc.startSync(alice, alice, online::contains, u -> allow.getOrDefault(u, true), own::get, u -> null);
        assertFalse(self.accepted());
        assertTrue(self.errorMessage().contains("自分自身"));

        var offline = svc.startSync(alice, carol, online::contains, u -> allow.getOrDefault(u, true), own::get, u -> null);
        assertFalse(offline.accepted());
        assertTrue(offline.errorMessage().contains("オフライン"));

        var denied = svc.startSync(alice, bob, online::contains, u -> allow.getOrDefault(u, true), own::get, u -> null);
        assertFalse(denied.accepted());
        assertTrue(denied.errorMessage().contains("許可していません"));

        allow.put(bob, true);
        var idle = svc.startSync(alice, bob, online::contains, u -> allow.getOrDefault(u, true), own::get, u -> null);
        assertFalse(idle.accepted());
        assertTrue(idle.errorMessage().contains("再生していません"));
    }

    @Test
    void resolvesMultiHopChainsUpTo4HopsBlocks5HopsBlocksCyclesAndChecksIntermediateAllow() {
        SyncListenService svc = new SyncListenService();
        UUID p0 = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID p4 = UUID.randomUUID();
        UUID p5 = UUID.randomUUID();
        UUID listener = UUID.randomUUID();

        Set<UUID> online = new HashSet<>(List.of(p0, p1, p2, p3, p4, p5, listener));
        Map<UUID, Boolean> allow = new HashMap<>();
        for (UUID u : online) allow.put(u, true);
        Map<UUID, PlaybackSession> own = new HashMap<>();
        PlaybackSession p0Session = dummySession(p0, "Host0");
        own.put(p0, p0Session);

        // Build 4-hop chain: p4 -> p3 -> p2 -> p1 -> p0
        assertTrue(svc.startSync(p1, p0, online::contains, allow::get, own::get, u -> null).accepted());
        assertTrue(svc.startSync(p2, p1, online::contains, allow::get, own::get, u -> null).accepted());
        assertTrue(svc.startSync(p3, p2, online::contains, allow::get, own::get, u -> null).accepted());
        assertTrue(svc.startSync(p4, p3, online::contains, allow::get, own::get, u -> null).accepted());

        // Clear and test explicit unflattened chain via audibleSessionFn (nearby listeners)
        svc.clear();
        Map<UUID, PlaybackSession> audible = new HashMap<>();
        PlaybackSession s1 = dummySession(p1, "P1");
        PlaybackSession s2 = dummySession(p2, "P2");
        PlaybackSession s3 = dummySession(p3, "P3");
        PlaybackSession s4 = dummySession(p4, "P4");
        // Chain: p5 -> p4 -> p3 -> p2 -> p1 -> p0 (p0 has own session)
        audible.put(p1, p0Session);
        audible.put(p2, s1);
        audible.put(p3, s2);
        audible.put(p4, s3);
        audible.put(p5, s4);

        // 4 hops: listener -> p4 -> p3 -> p2 -> p1 -> p0 => ACCEPTED
        var res4 = svc.startSync(listener, p4, online::contains, allow::get, own::get, audible::get);
        assertTrue(res4.accepted(), res4.errorMessage());
        assertEquals(p0, res4.effectiveHostUuid());
        assertEquals(p0Session, res4.session());
        svc.stopSync(listener);

        // Intermediate allow=false on p2 rejects even though p0 and p4 allow
        allow.put(p2, false);
        var deniedHop = svc.startSync(listener, p4, online::contains, allow::get, own::get, audible::get);
        assertFalse(deniedHop.accepted());
        assertTrue(deniedHop.errorMessage().contains("許可していません"));
        allow.put(p2, true);

        // 5 hops: listener -> p5 -> p4 -> p3 -> p2 -> p1 -> p0 => REJECTED
        var res5 = svc.startSync(listener, p5, online::contains, allow::get, own::get, audible::get);
        assertFalse(res5.accepted());
        assertTrue(res5.errorMessage().contains("上限"));

        // Cycle: a -> b -> a (or listener -> p4 -> p3 -> listener) => REJECTED
        Map<UUID, PlaybackSession> cyclicAudible = new HashMap<>();
        cyclicAudible.put(p4, dummySession(p3, "P3"));
        cyclicAudible.put(p3, dummySession(listener, "Listener"));
        var cycleRes = svc.startSync(listener, p4, online::contains, allow::get, u -> null, cyclicAudible::get);
        assertFalse(cycleRes.accepted());
        assertTrue(cycleRes.errorMessage().contains("循環"));
    }

    @Test
    void clearListenersForHostRemovesOnlyThatHostsListeners() {
        SyncListenService svc = new SyncListenService();
        UUID hostA = UUID.randomUUID();
        UUID hostB = UUID.randomUUID();
        UUID l1 = UUID.randomUUID();
        UUID l2 = UUID.randomUUID();
        UUID l3 = UUID.randomUUID();
        Set<UUID> online = Set.of(hostA, hostB, l1, l2, l3);
        Map<UUID, PlaybackSession> own = Map.of(hostA, dummySession(hostA, "A"), hostB, dummySession(hostB, "B"));

        assertTrue(svc.startSync(l1, hostA, online::contains, u -> true, own::get, u -> null).accepted());
        assertTrue(svc.startSync(l2, hostA, online::contains, u -> true, own::get, u -> null).accepted());
        assertTrue(svc.startSync(l3, hostB, online::contains, u -> true, own::get, u -> null).accepted());

        List<UUID> removedA = svc.clearListenersForHost(hostA);
        assertEquals(Set.of(l1, l2), Set.copyOf(removedA));
        assertFalse(svc.isSyncing(l1));
        assertFalse(svc.isSyncing(l2));
        assertTrue(svc.isSyncing(l3));
        assertEquals(hostB, svc.getHost(l3).orElseThrow());
    }
}
