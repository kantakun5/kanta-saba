package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UxHardeningTest {
    @Test
    void rtpScrollAndMirrorRequirePdcByDefaultBlockingAnvilRename() {
        assertFalse(
                RtpItemListener.isRtpScroll(
                        Material.PAPER, pdcView(Map.of()), "ランダムTP", true));
        assertFalse(
                MirrorItemListener.isMirror(
                        Material.ENDER_EYE, pdcView(Map.of()), "魔法の鏡", true));

        // Wrong material with valid PDC must still fail
        assertFalse(
                RtpItemListener.isRtpScroll(
                        Material.ENDER_EYE,
                        pdcView(Map.of(RtpItemListener.RTP_SCROLL_KEY, (byte) 1)),
                        null,
                        true));
        assertFalse(
                MirrorItemListener.isMirror(
                        Material.PAPER,
                        pdcView(Map.of(MirrorItemListener.MAGIC_MIRROR_KEY, (byte) 1)),
                        null,
                        true));

        // Matching material + PDC passes
        assertTrue(
                RtpItemListener.isRtpScroll(
                        Material.PAPER,
                        pdcView(Map.of(RtpItemListener.RTP_SCROLL_KEY, (byte) 1)),
                        null,
                        true));
        assertTrue(
                MirrorItemListener.isMirror(
                        Material.ENDER_EYE,
                        pdcView(Map.of(MirrorItemListener.MAGIC_MIRROR_KEY, (byte) 1)),
                        null,
                        true));

        // Legacy opt-in fallback when requirePdc=false
        assertTrue(
                RtpItemListener.isRtpScroll(
                        Material.PAPER, pdcView(Map.of()), "ランダムTPの巻物", false));
        assertTrue(
                MirrorItemListener.isMirror(
                        Material.ENDER_EYE, pdcView(Map.of()), "魔法の鏡", false));
    }

    @Test
    void deathKeepListenerDetectsVanishingFromPdcTrueLevel() {
        Map<NamespacedKey, Object> perKey = new LinkedHashMap<>();
        perKey.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 5);
        assertTrue(DeathKeepListener.hasVanishing(0, pdcView(perKey)));

        Map<NamespacedKey, Object> legacyKey = new LinkedHashMap<>();
        legacyKey.put(DeathKeepPricing.TRUE_LEVEL, 1);
        legacyKey.put(DeathKeepPricing.TRUE_KEY, "minecraft:vanishing_curse");
        assertTrue(DeathKeepListener.hasVanishing(0, pdcView(legacyKey)));

        Map<NamespacedKey, Object> sharpnessOnly = new LinkedHashMap<>();
        sharpnessOnly.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        assertFalse(DeathKeepListener.hasVanishing(0, pdcView(sharpnessOnly)));
        assertTrue(DeathKeepListener.hasVanishing(1, pdcView(sharpnessOnly)));
        assertTrue(DeathKeepListener.hasVanishing(0, 2048, pdcView(sharpnessOnly)));
    }

    @Test
    void deathKeepVanishingRecursesIntoNestedContainersUpToDepthFour() {
        record FakeContainer(boolean vanishing, List<FakeContainer> children) {}

        FakeContainer vanishingBook = new FakeContainer(true, List.of());
        FakeContainer plainItem = new FakeContainer(false, List.of());

        // Depth 4: root(0) -> shulker(1) -> bundle(2) -> shulker(3) -> vanishingBook(4)
        FakeContainer depth4 =
                new FakeContainer(
                        false,
                        List.of(
                                new FakeContainer(
                                        false,
                                        List.of(
                                                new FakeContainer(
                                                        false,
                                                        List.of(
                                                                new FakeContainer(
                                                                        false,
                                                                        List.of(vanishingBook))))))));
        assertTrue(
                DeathKeepListener.hasVanishingRecursive(
                        depth4,
                        0,
                        c -> false,
                        FakeContainer::vanishing,
                        FakeContainer::children));

        // Depth 5 exceeds MAX_VANISHING_DEPTH (4) and stops safely
        FakeContainer depth5 = new FakeContainer(false, List.of(depth4));
        assertFalse(
                DeathKeepListener.hasVanishingRecursive(
                        depth5,
                        0,
                        c -> false,
                        FakeContainer::vanishing,
                        FakeContainer::children));

        // Clean nested containers do not trigger false positives
        FakeContainer cleanContainer =
                new FakeContainer(false, List.of(new FakeContainer(false, List.of(plainItem))));
        assertFalse(
                DeathKeepListener.hasVanishingRecursive(
                        cleanContainer,
                        0,
                        c -> false,
                        FakeContainer::vanishing,
                        FakeContainer::children));
    }

    @Test
    void filterDeathDropsRemovesVanishingItemsFromBothCapturedAndDrops() {
        record FakeDrop(String id, boolean empty, boolean vanishing) {}

        FakeDrop emptySlot = new FakeDrop("air", true, false);
        FakeDrop normalSword = new FakeDrop("diamond_sword", false, false);
        FakeDrop vanishingBook = new FakeDrop("enchanted_book_vanishing", false, true);
        FakeDrop shulkerWithVanishing = new FakeDrop("shulker_with_vanishing", false, true);
        FakeDrop plainDiamond = new FakeDrop("diamond", false, false);

        java.util.ArrayList<FakeDrop> drops = new java.util.ArrayList<>();
        drops.add(null);
        drops.add(emptySlot);
        drops.add(normalSword);
        drops.add(vanishingBook);
        drops.add(shulkerWithVanishing);
        drops.add(plainDiamond);

        java.util.ArrayList<FakeDrop> captured = new java.util.ArrayList<>();
        DeathKeepListener.filterDeathDrops(
                drops,
                captured,
                FakeDrop::empty,
                FakeDrop::vanishing,
                item -> new FakeDrop(item.id(), item.empty(), item.vanishing()));

        assertEquals(List.of(normalSword, plainDiamond), captured);
        assertFalse(captured.contains(vanishingBook));
        assertFalse(captured.contains(shulkerWithVanishing));
        assertFalse(drops.contains(vanishingBook));
        assertFalse(drops.contains(shulkerWithVanishing));
        assertFalse(drops.contains(normalSword));
        assertFalse(drops.contains(plainDiamond));
        assertEquals(2, drops.size()); // null + emptySlot remain untouched
    }

    @Test
    void petGearListenerIgnoresCancelledEventsAndRejectsBindingCurse() throws Exception {
        EventHandler onClick =
                PetGearListener.class
                        .getDeclaredMethod("onClick", InventoryClickEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, onClick.priority());
        assertTrue(onClick.ignoreCancelled());

        EventHandler onDrag =
                PetGearListener.class
                        .getDeclaredMethod("onDrag", InventoryDragEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, onDrag.priority());
        assertTrue(onDrag.ignoreCancelled());

        EventHandler onGearDeath =
                PetGearListener.class
                        .getDeclaredMethod("onDeath", org.bukkit.event.entity.EntityDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, onGearDeath.priority());
        assertTrue(onGearDeath.ignoreCancelled());

        EventHandler onRpgDeath =
                PetRpgService.class
                        .getDeclaredMethod("onEntityDeath", org.bukkit.event.entity.EntityDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, onRpgDeath.priority());
        assertTrue(onRpgDeath.ignoreCancelled());

        Map<NamespacedKey, Object> perKey = new LinkedHashMap<>();
        perKey.put(NamespacedKey.fromString("fugu:enchant_true_binding_curse"), 2048);
        assertTrue(PetGearListener.hasBindingCurse(0, 0, pdcView(perKey)));

        Map<NamespacedKey, Object> legacyKey = new LinkedHashMap<>();
        legacyKey.put(DeathKeepPricing.TRUE_LEVEL, 1);
        legacyKey.put(DeathKeepPricing.TRUE_KEY, "minecraft:binding_curse");
        assertTrue(PetGearListener.hasBindingCurse(0, 0, pdcView(legacyKey)));

        Map<NamespacedKey, Object> sharpnessOnly = new LinkedHashMap<>();
        sharpnessOnly.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        assertFalse(PetGearListener.hasBindingCurse(0, 0, pdcView(sharpnessOnly)));
        assertTrue(PetGearListener.hasBindingCurse(1, 0, pdcView(sharpnessOnly)));
        assertTrue(PetGearListener.hasBindingCurse(0, 1, pdcView(sharpnessOnly)));
    }

    @Test
    void escrowSweepPurgesExpiredAndClosedEntriesFromById() {
        Map<UUID, DeathEscrow> byId = new ConcurrentHashMap<>();
        Map<UUID, DeathEscrow> openByPlayer = new ConcurrentHashMap<>();
        long now = 1_000_000L;

        DeathEscrow expired =
                new DeathEscrow(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "world",
                        0,
                        64,
                        0,
                        now - 10_000L,
                        now - 1L,
                        List.of(),
                        DeathEscrow.Status.OPEN);
        DeathEscrow alreadyClosed =
                new DeathEscrow(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "world",
                        0,
                        64,
                        0,
                        now - 10_000L,
                        now + 10_000L,
                        List.of(),
                        DeathEscrow.Status.CLOSED);
        DeathEscrow active =
                new DeathEscrow(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "world",
                        0,
                        64,
                        0,
                        now,
                        now + 60_000L,
                        List.of(),
                        DeathEscrow.Status.OPEN);

        byId.put(expired.escrowId(), expired);
        openByPlayer.put(expired.playerId(), expired);
        byId.put(alreadyClosed.escrowId(), alreadyClosed);
        openByPlayer.put(alreadyClosed.playerId(), alreadyClosed);
        byId.put(active.escrowId(), active);
        openByPlayer.put(active.playerId(), active);

        int swept =
                DeathEscrowStore.sweepEntries(
                        byId,
                        openByPlayer,
                        now,
                        e -> {
                            e.trySettle();
                            e.markClosed();
                        });
        assertEquals(1, swept);
        assertEquals(1, byId.size());
        assertEquals(1, openByPlayer.size());
        assertTrue(byId.containsKey(active.escrowId()));
        assertFalse(byId.containsKey(expired.escrowId()));
        assertFalse(byId.containsKey(alreadyClosed.escrowId()));
    }

    @Test
    void deathKeepOnDeathRunsAtHighestAfterVanishing() throws Exception {
        EventHandler onDeath =
                DeathKeepListener.class
                        .getDeclaredMethod("onDeath", PlayerDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, onDeath.priority());
        assertTrue(onDeath.priority().compareTo(EventPriority.HIGH) > 0);
    }

    @Test
    void escrowStoreWriteTextIfNewerRejectsOutOfOrderStaleSnapshots(@TempDir Path tempDir)
            throws Exception {
        Path target = tempDir.resolve("death-escrow.yml");
        long[] lastWrittenSeq = {0L};
        Object writeLock = new Object();

        assertTrue(
                DeathEscrowStore.writeTextIfNewer(
                        target, 2L, lastWrittenSeq, writeLock, "seq-2"));
        assertFalse(
                DeathEscrowStore.writeTextIfNewer(
                        target, 1L, lastWrittenSeq, writeLock, "seq-1-stale"));
        assertEquals("seq-2", Files.readString(target));

        assertTrue(
                DeathEscrowStore.writeTextIfNewer(
                        target, 3L, lastWrittenSeq, writeLock, "seq-3"));
        assertEquals("seq-3", Files.readString(target));
    }

    @Test
    void uxItemsHandleRightClickAirEvenWhenInteractedBlockDenied() {
        assertTrue(
                RtpItemListener.shouldHandleInteract(
                        Action.RIGHT_CLICK_AIR,
                        EquipmentSlot.HAND,
                        Event.Result.DENY,
                        Event.Result.DEFAULT));
        assertTrue(
                MirrorItemListener.shouldHandleInteract(
                        Action.RIGHT_CLICK_AIR,
                        EquipmentSlot.HAND,
                        Event.Result.DENY,
                        Event.Result.DEFAULT));

        assertFalse(
                RtpItemListener.shouldHandleInteract(
                        Action.RIGHT_CLICK_AIR,
                        EquipmentSlot.HAND,
                        Event.Result.DENY,
                        Event.Result.DENY));
        assertFalse(
                MirrorItemListener.shouldHandleInteract(
                        Action.RIGHT_CLICK_BLOCK,
                        EquipmentSlot.HAND,
                        Event.Result.DENY,
                        Event.Result.DENY));
        assertTrue(
                MirrorItemListener.shouldHandleInteract(
                        Action.RIGHT_CLICK_BLOCK,
                        EquipmentSlot.HAND,
                        Event.Result.DENY,
                        Event.Result.DEFAULT));
        assertFalse(
                RtpItemListener.shouldHandleInteract(
                        Action.RIGHT_CLICK_AIR,
                        EquipmentSlot.OFF_HAND,
                        Event.Result.DENY,
                        Event.Result.DEFAULT));
    }

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
