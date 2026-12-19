package dev.fugu.gacha;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.GameMode;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * D-026: main-hand right-click gacha ticket → one pull (no coin).
 *
 * <p>Uses main-hand inventory (not {@code event.getItem()}) so RIGHT_CLICK_AIR works on Paper when
 * getItem() is null; ignores prior cancels so air clicks still reach us.
 */
public final class GachaTicketListener implements Listener {
    private static final long COOLDOWN_MS = 250L;

    /**
     * B-279 A-1 (EC105): probe supplied by the plugin wiring (S2) reporting whether the player is
     * currently seated at / spinning a slot machine. Defaults to never-busy so the listener stays
     * usable (and testable) before wiring.
     */
    public interface SlotBusyProbe {
        boolean isSlotBusy(UUID playerId);
    }

    private final GachaPullService pullService;
    private final Map<UUID, Long> lastPullMs = new ConcurrentHashMap<>();
    private volatile SlotBusyProbe slotBusyProbe = playerId -> false;

    public GachaTicketListener(GachaPullService pullService) {
        this.pullService = pullService;
    }

    /** B-279 A-1 wiring (called by FuguGachaPlugin via S2): {@code slotListener::isSlotBusy}. */
    public void setSlotBusyProbe(SlotBusyProbe probe) {
        this.slotBusyProbe = probe == null ? playerId -> false : probe;
    }

    /** B-279 Fix-1 (A-05 testability): currently installed probe, visible to unit tests. */
    SlotBusyProbe slotBusyProbe() {
        return slotBusyProbe;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_AIR
                && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        var player = event.getPlayer();
        ItemStack item = player.getInventory().getItemInMainHand();
        Optional<String> rarity = GachaTicketPdc.readRarityName(item);
        if (rarity.isEmpty()) {
            return;
        }
        event.setCancelled(true);
        if (player.getGameMode() == GameMode.CREATIVE) {
            player.sendMessage("クリエイティブではガチャチケットを使えません");
            return;
        }
        // B-279 A-1 (EC105): seated/spinning at a slot machine — the slot operation wins and the
        // ticket click stays cancelled (ticket is not consumed).
        if (slotBusyProbe.isSlotBusy(player.getUniqueId())) {
            player.sendMessage("§cスロット台の利用中はガチャチケットを使えません");
            return;
        }
        long now = System.currentTimeMillis();
        Long prev = lastPullMs.put(player.getUniqueId(), now);
        if (prev != null && now - prev < COOLDOWN_MS) {
            return;
        }
        pullService.pullWithTicket(player, EquipmentSlot.HAND, rarity.get());
    }
}
