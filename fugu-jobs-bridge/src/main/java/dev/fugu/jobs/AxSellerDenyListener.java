package dev.fugu.jobs;

import com.artillexstudios.axminions.api.utils.Keys;
import java.util.Locale;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * S5-4 MVP: AxMinions re-extracts {@code seller.yml} from its jar on boot, so renaming the file is
 * not durable. Block give/place of seller until a dedicated seller Bridge exists.
 */
public final class AxSellerDenyListener implements Listener {
    private static final Pattern GIVE_SELLER =
            Pattern.compile(
                    "(?i)^/(?:axminions|minion|minions)(?:\\s|:).*\\bgive\\b.*\\bseller\\b");

    private final Logger logger;

    public AxSellerDenyListener(Logger logger) {
        this.logger = logger;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        String msg = event.getMessage();
        if (msg == null || !GIVE_SELLER.matcher(msg).find()) {
            return;
        }
        event.setCancelled(true);
        event.getPlayer().sendMessage("Fugu MVP: seller minion is disabled (deferred Bridge).");
        logger.info("blocked seller give by " + event.getPlayer().getName() + " cmd=" + msg);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND && event.getHand() != EquipmentSlot.OFF_HAND) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || !item.hasItemMeta()) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        String type =
                meta.getPersistentDataContainer().get(Keys.MINION_TYPE, PersistentDataType.STRING);
        if (type == null) {
            return;
        }
        if (!"seller".equalsIgnoreCase(type.trim())) {
            return;
        }
        event.setCancelled(true);
        event.getPlayer().sendMessage("Fugu MVP: seller minion is disabled (deferred Bridge).");
        logger.info(
                "blocked seller place by "
                        + event.getPlayer().getName()
                        + " type="
                        + type.toLowerCase(Locale.ROOT));
    }
}
