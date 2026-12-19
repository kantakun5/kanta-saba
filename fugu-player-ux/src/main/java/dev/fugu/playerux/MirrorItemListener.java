package dev.fugu.playerux;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

public final class MirrorItemListener implements Listener {
    public static final NamespacedKey MAGIC_MIRROR_KEY =
            NamespacedKey.fromString("fugu:magic_mirror");

    private final FuguPlayerUxPlugin plugin;

    public MirrorItemListener(FuguPlayerUxPlugin plugin) {
        this.plugin = plugin;
    }

    public static ItemStack createMagicMirror() {
        return createMagicMirror(1);
    }

    public static ItemStack createMagicMirror(int count) {
        ItemStack stack = new ItemStack(Material.ENDER_EYE, Math.max(1, count));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("魔法の鏡", NamedTextColor.LIGHT_PURPLE)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text("右クリックの詠唱後に拠点（スポーン）へ戻る", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            if (MAGIC_MIRROR_KEY != null) {
                meta.getPersistentDataContainer()
                        .set(MAGIC_MIRROR_KEY, PersistentDataType.BYTE, (byte) 1);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onUse(PlayerInteractEvent event) {
        if (!shouldHandleInteract(
                event.getAction(),
                event.getHand(),
                event.useInteractedBlock(),
                event.useItemInHand())) {
            return;
        }
        boolean requirePdc = plugin.getConfig().getBoolean("ux-items-require-pdc", true);
        Player player = event.getPlayer();
        ItemStack item = event.getItem();
        if (item == null || item.getType().isAir()) {
            item = player.getInventory().getItemInMainHand();
        }
        if (!isMirror(item, requirePdc)) {
            return;
        }
        event.setCancelled(true);
        if (!player.hasPermission("fugu.mirror.use")) {
            player.sendMessage(Component.text("権限がありません (fugu.mirror.use)", NamedTextColor.RED));
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(player)) {
            player.sendMessage(Component.text(BoundaryWorldGuard.MIRROR_DENIED, NamedTextColor.RED));
            return;
        }
        MirrorService.run(plugin, player);
    }

    static boolean shouldHandleInteract(
            Action action,
            EquipmentSlot hand,
            Event.Result useInteractedBlock,
            Event.Result useItemInHand) {
        if (hand != EquipmentSlot.HAND) {
            return false;
        }
        if (action == Action.RIGHT_CLICK_AIR) {
            return useItemInHand != Event.Result.DENY;
        }
        if (action == Action.RIGHT_CLICK_BLOCK) {
            return !(useInteractedBlock == Event.Result.DENY
                    && useItemInHand == Event.Result.DENY);
        }
        return false;
    }

    static boolean isMirror(ItemStack item) {
        return isMirror(item, true);
    }

    static boolean isMirror(ItemStack item, boolean requirePdc) {
        if (item == null || item.getType() != Material.ENDER_EYE || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }
        @SuppressWarnings("deprecation")
        String legacyName = meta.hasDisplayName() ? meta.getDisplayName() : null;
        return isMirror(item.getType(), meta.getPersistentDataContainer(), legacyName, requirePdc);
    }

    static boolean isMirror(
            Material type,
            PersistentDataContainerView pdc,
            String legacyDisplayName,
            boolean requirePdc) {
        if (type != Material.ENDER_EYE) {
            return false;
        }
        if (pdc != null && MAGIC_MIRROR_KEY != null && pdc.has(MAGIC_MIRROR_KEY)) {
            return true;
        }
        if (requirePdc) {
            return false;
        }
        return legacyDisplayName != null && legacyDisplayName.contains("魔法の鏡");
    }
}
