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

public final class RtpItemListener implements Listener {
    public static final NamespacedKey RTP_SCROLL_KEY = NamespacedKey.fromString("fugu:rtp_scroll");

    private final FuguPlayerUxPlugin plugin;

    public RtpItemListener(FuguPlayerUxPlugin plugin) {
        this.plugin = plugin;
    }

    public static ItemStack createRtpScroll() {
        return createRtpScroll(1);
    }

    public static ItemStack createRtpScroll(int count) {
        ItemStack stack = new ItemStack(Material.PAPER, Math.max(1, count));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("ランダムTPの巻物", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text("右クリックでオーバーワールドの安全な場所へランダムTP", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            if (RTP_SCROLL_KEY != null) {
                meta.getPersistentDataContainer()
                        .set(RTP_SCROLL_KEY, PersistentDataType.BYTE, (byte) 1);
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
        if (!isRtpScroll(item, requirePdc)) {
            return;
        }
        event.setCancelled(true);
        if (!player.hasPermission("fugu.rtp.use")) {
            player.sendMessage(Component.text("権限がありません (fugu.rtp.use)", NamedTextColor.RED));
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(player)) {
            player.sendMessage(Component.text(BoundaryWorldGuard.RTP_DENIED, NamedTextColor.RED));
            return;
        }
        RtpService.run(plugin, player);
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

    static boolean isRtpScroll(ItemStack item) {
        return isRtpScroll(item, true);
    }

    static boolean isRtpScroll(ItemStack item, boolean requirePdc) {
        if (item == null || item.getType() != Material.PAPER || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }
        @SuppressWarnings("deprecation")
        String legacyName = meta.hasDisplayName() ? meta.getDisplayName() : null;
        return isRtpScroll(item.getType(), meta.getPersistentDataContainer(), legacyName, requirePdc);
    }

    static boolean isRtpScroll(
            Material type,
            PersistentDataContainerView pdc,
            String legacyDisplayName,
            boolean requirePdc) {
        if (type != Material.PAPER) {
            return false;
        }
        if (pdc != null && RTP_SCROLL_KEY != null && pdc.has(RTP_SCROLL_KEY)) {
            return true;
        }
        if (requirePdc) {
            return false;
        }
        return legacyDisplayName != null && legacyDisplayName.contains("ランダムTP");
    }
}
