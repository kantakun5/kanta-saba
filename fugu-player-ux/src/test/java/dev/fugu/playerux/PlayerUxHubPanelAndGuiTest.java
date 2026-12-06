package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class PlayerUxHubPanelAndGuiTest {
    private static final class FakeRuntime implements PlayerUxHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean throwOnSchedule = false;
        PlayerUxHubPanelProvider.Access access = PlayerUxHubPanelProvider.Access.ALLOWED;
        String worldName = "world";
        Location playerLoc;
        List<DeathLocationStore.Entry> deaths = new ArrayList<>();
        final List<Integer> sentCopyIndices = new ArrayList<>();
        final AtomicInteger openedDeathKeep = new AtomicInteger();
        List<PetScanner.PetInfo> pets = new ArrayList<>();
        final List<UUID> calledPets = new ArrayList<>();
        final List<UUID> gearPets = new ArrayList<>();
        final List<UUID> upgradePets = new ArrayList<>();
        PlayerUxHubPanelProvider.RtpSnapshot rtpSnap =
                new PlayerUxHubPanelProvider.RtpSnapshot(250_000L, 500_000L, 0L, true, "Overworld", false, false, 500, 3000);
        final AtomicInteger rtpExecs = new AtomicInteger();
        PlayerUxHubPanelProvider.MirrorSnapshot mirrorSnap =
                new PlayerUxHubPanelProvider.MirrorSnapshot(150_000L, 500_000L, 0L, 3000L, true, "Overworld", 10, 64, -20, false, false);
        final AtomicInteger mirrorExecs = new AtomicInteger();

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void scheduleSync(Runnable task) {
            if (throwOnSchedule) {
                throw new IllegalStateException("scheduler stopped");
            }
            task.run();
        }

        @Override
        public PlayerUxHubPanelProvider.Access checkAccess(UUID playerId, String permission) {
            return access;
        }

        @Override
        public String playerWorldName(UUID playerId) {
            return worldName;
        }

        @Override
        public Location playerLocation(UUID playerId) {
            return playerLoc;
        }

        @Override
        public List<DeathLocationStore.Entry> recentDeaths(UUID playerId) {
            return deaths;
        }

        @Override
        public void sendDeathCopyLine(UUID playerId, int index, DeathLocationStore.Entry entry, long nowMs) {
            sentCopyIndices.add(index);
        }

        @Override
        public boolean openDeathKeep(UUID playerId) {
            openedDeathKeep.incrementAndGet();
            return true;
        }

        @Override
        public List<PetScanner.PetInfo> scanPets(UUID playerId) {
            return pets;
        }

        @Override
        public PetScanner.CallResult callPet(UUID playerId, UUID petId) {
            calledPets.add(petId);
            return new PetScanner.CallResult(true, "呼び寄せました");
        }

        @Override
        public boolean openPetGear(UUID playerId, UUID petId) {
            gearPets.add(petId);
            return pets.stream().anyMatch(p -> p.entityId().equals(petId) && p.canGear());
        }

        @Override
        public boolean openPetUpgrade(UUID playerId, UUID petId) {
            upgradePets.add(petId);
            return pets.stream().anyMatch(p -> p.entityId().equals(petId) && p.canGear());
        }

        @Override
        public PlayerUxHubPanelProvider.RtpSnapshot captureRtp(UUID playerId) {
            return rtpSnap;
        }

        @Override
        public void executeRtp(UUID playerId) {
            rtpExecs.incrementAndGet();
        }

        @Override
        public PlayerUxHubPanelProvider.MirrorSnapshot captureMirror(UUID playerId) {
            return mirrorSnap;
        }

        @Override
        public void executeMirror(UUID playerId) {
            mirrorExecs.incrementAndGet();
        }

        @Override
        public String formatCoin(long minor) {
            return CoinText.format(minor, 2);
        }
    }

    private static void assertValidTokens(HubPanelView view) {
        for (var section : view.sections()) {
            for (var row : section.rows()) {
                if (row.hasAction()) {
                    assertTrue(row.actionId().matches("[a-z0-9_]{1,32}"), "bad row.actionId: " + row.actionId());
                }
            }
        }
        for (var action : view.actions()) {
            assertTrue(action.id().matches("[a-z0-9_]{1,32}"), "bad action.id: " + action.id());
        }
    }

    @Test
    void providerSupportsAllFourEntriesAndEnforcesPermissionsAndSchedulerSafety() {
        FakeRuntime rt = new FakeRuntime();
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(rt);
        assertEquals(Set.of("deathcoords", "pet", "rtp", "mirror"), provider.supportedEntryIds());

        UUID p = UUID.randomUUID();
        for (String entry : provider.supportedEntryIds()) {
            rt.access = PlayerUxHubPanelProvider.Access.DENIED;
            HubPanelView denied = provider.inspect(HubPanelRequest.inspect(p, "Taro", entry)).join();
            assertEquals("権限なし", denied.statusBadge());
            assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());

            rt.access = PlayerUxHubPanelProvider.Access.OFFLINE;
            HubPanelView offline = provider.inspect(HubPanelRequest.inspect(p, "Taro", entry)).join();
            assertEquals("オフライン", offline.statusBadge());
        }

        rt.access = PlayerUxHubPanelProvider.Access.ALLOWED;
        rt.primaryThread = false;
        rt.throwOnSchedule = true;
        HubPanelView stopped = provider.inspect(HubPanelRequest.inspect(p, "Taro", "rtp")).join();
        assertEquals("停止中", stopped.statusBadge());
    }

    @Test
    void deathCoordsCopyAndOpenDeathKeepActionsWork() {
        FakeRuntime rt = new FakeRuntime();
        rt.deaths = List.of(
                new DeathLocationStore.Entry("world", "Overworld", 100.5, 64.0, -40.2, System.currentTimeMillis() - 60_000L),
                new DeathLocationStore.Entry("world_nether", "Nether", 12.0, 40.0, 8.0, System.currentTimeMillis() - 120_000L));
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        HubPanelView view = provider.inspect(HubPanelRequest.inspect(p, "Taro", "deathcoords")).join();
        assertValidTokens(view);
        assertEquals(2, view.sections().get(0).rows().size());
        assertEquals("copy_0", view.sections().get(0).rows().get(0).actionId());
        assertEquals("copy_1", view.sections().get(0).rows().get(1).actionId());

        HubPanelView afterCopy = provider.act(HubPanelRequest.action(p, "Taro", "deathcoords", "copy_1")).join();
        assertEquals(List.of(1), rt.sentCopyIndices);
        assertEquals(HubPanelView.TONE_OK, afterCopy.noticeTone());

        provider.act(HubPanelRequest.action(p, "Taro", "deathcoords", "open_deathkeep")).join();
        assertEquals(1, rt.openedDeathKeep.get());
    }

    @Test
    void petSelectionCallGearAndUpgradeRespectHorseExclusion() {
        FakeRuntime rt = new FakeRuntime();
        UUID wolfId = UUID.randomUUID();
        UUID horseId = UUID.randomUUID();
        rt.pets = List.of(
                new PetScanner.PetInfo(wolfId, "ポチ", "オオカミ", 18.0, 20.0, 5.2, true, false, true, Material.BONE),
                new PetScanner.PetInfo(horseId, "ウマ1", "ウマ", 22.0, 24.0, 12.0, false, true, false, Material.SADDLE));
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        HubPanelView init = provider.inspect(HubPanelRequest.inspect(p, "Taro", "pet")).join();
        assertValidTokens(init);
        assertEquals("select_pet_0", init.sections().get(0).rows().get(0).actionId());
        assertTrue(init.actions().stream().anyMatch(a -> "open_gear".equals(a.id()) && a.enabled()));

        // Select horse (index 1) -> gear/upgrade buttons disabled, call_pet still enabled
        HubPanelView horseSelected = provider.act(HubPanelRequest.action(p, "Taro", "pet", "select_pet_1")).join();
        assertFalse(horseSelected.actions().stream().filter(a -> "open_gear".equals(a.id())).findFirst().orElseThrow().enabled());
        assertFalse(horseSelected.actions().stream().filter(a -> "open_upgrade".equals(a.id())).findFirst().orElseThrow().enabled());
        assertTrue(horseSelected.actions().stream().filter(a -> "call_pet".equals(a.id())).findFirst().orElseThrow().enabled());

        provider.act(HubPanelRequest.action(p, "Taro", "pet", "call_pet")).join();
        assertEquals(List.of(horseId), rt.calledPets);

        // Switch back to wolf -> open_gear and open_upgrade succeed
        provider.act(HubPanelRequest.action(p, "Taro", "pet", "select_pet_0")).join();
        provider.act(HubPanelRequest.action(p, "Taro", "pet", "open_gear")).join();
        provider.act(HubPanelRequest.action(p, "Taro", "pet", "open_upgrade")).join();
        assertEquals(List.of(wolfId), rt.gearPets);
        assertEquals(List.of(wolfId), rt.upgradePets);
    }

    @Test
    void rtpAndMirrorOnlyExecuteOnExplicitConfirmAction() {
        FakeRuntime rt = new FakeRuntime();
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        HubPanelView rtpInspect = provider.inspect(HubPanelRequest.inspect(p, "Taro", "rtp")).join();
        assertValidTokens(rtpInspect);
        assertEquals(0, rt.rtpExecs.get());
        assertTrue(rtpInspect.actions().stream().anyMatch(a -> "exec_rtp".equals(a.id()) && a.enabled()));
        provider.act(HubPanelRequest.action(p, "Taro", "rtp", "exec_rtp")).join();
        assertEquals(1, rt.rtpExecs.get());

        // Raid blocked -> disabled & does not execute
        rt.rtpSnap = new PlayerUxHubPanelProvider.RtpSnapshot(250_000L, 500_000L, 0L, true, "Overworld", false, true, 500, 3000);
        HubPanelView rtpBlocked = provider.act(HubPanelRequest.action(p, "Taro", "rtp", "exec_rtp")).join();
        assertEquals(1, rt.rtpExecs.get());
        assertEquals(HubPanelView.TONE_DANGER, rtpBlocked.noticeTone());

        HubPanelView mirrorInspect = provider.inspect(HubPanelRequest.inspect(p, "Taro", "mirror")).join();
        assertValidTokens(mirrorInspect);
        assertEquals(0, rt.mirrorExecs.get());
        assertTrue(mirrorInspect.sections().get(0).rows().get(0).value().contains("ベッド"));
        provider.act(HubPanelRequest.action(p, "Taro", "mirror", "exec_mirror")).join();
        assertEquals(1, rt.mirrorExecs.get());
    }

    @Test
    void deathKeepHolderTracksConfirmAbandonAndEmptyHolderStoresPlayerId() {
        UUID playerId = UUID.randomUUID();
        DeathEscrow escrow = new DeathEscrow(
                UUID.randomUUID(), playerId, "world", 0, 64, 0, 1L, System.currentTimeMillis() + 60_000L, List.of(), DeathEscrow.Status.OPEN);
        DeathKeepGui.Holder holder = new DeathKeepGui.Holder(escrow);
        assertFalse(holder.confirmAbandon());
        holder.setConfirmAbandon(true);
        assertTrue(holder.confirmAbandon());
        holder.setConfirmAbandon(false);
        assertFalse(holder.confirmAbandon());

        DeathKeepGui.EmptyHolder emptyHolder = new DeathKeepGui.EmptyHolder(playerId);
        assertEquals(playerId, emptyHolder.playerId());
    }

    private static void setBukkitServer(Server server) throws Exception {
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);
    }
}
