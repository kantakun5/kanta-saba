package dev.fugu.playerux;

import org.bukkit.entity.Animals;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;

/** Shift+RMB opens stub GUI message; Shift+Q drops carried passenger pets. */
public final class PetInteractListener implements Listener {
    private final FuguPlayerUxPlugin plugin;

    public PetInteractListener(FuguPlayerUxPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (!player.isSneaking()) {
            return;
        }
        if (!(event.getRightClicked() instanceof Tameable tameable)) {
            return;
        }
        if (!tameable.isTamed() || tameable.getOwner() == null
                || !tameable.getOwner().getUniqueId().equals(player.getUniqueId())) {
            return;
        }
        if (isHorseFamily(event.getRightClicked().getType())) {
            player.sendMessage("馬系はペット装備・運搬の対象外です");
            return;
        }
        event.setCancelled(true);
        if (player.getInventory().getItemInMainHand().getType().isAir()
                && player.getPassengers().isEmpty()) {
            player.addPassenger(event.getRightClicked());
            player.sendMessage("ペットを抱っこしました（Shift+Q で下ろす）");
            return;
        }
        player.sendMessage("ペット装備GUI（縦スライス）: 頭/胴/足/武器 — 実装継続中");
        if (event.getRightClicked() instanceof Animals) {
            player.sendMessage("口くわえは狼/狐のみ次ビルド");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (!player.isSneaking()) {
            return;
        }
        if (player.getPassengers().isEmpty()) {
            return;
        }
        event.setCancelled(true);
        var passengers = java.util.List.copyOf(player.getPassengers());
        for (var passenger : passengers) {
            player.removePassenger(passenger);
        }
        player.sendMessage("ペットを下ろしました");
    }

    static boolean isHorseFamily(EntityType type) {
        return type == EntityType.HORSE
                || type == EntityType.DONKEY
                || type == EntityType.MULE
                || type == EntityType.LLAMA
                || type == EntityType.TRADER_LLAMA
                || type == EntityType.CAMEL;
    }
}
