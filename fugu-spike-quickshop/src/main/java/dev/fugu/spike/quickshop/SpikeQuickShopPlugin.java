package dev.fugu.spike.quickshop;

import com.ghostchu.quickshop.api.event.economy.ShopPurchaseEvent;
import com.ghostchu.quickshop.api.event.economy.ShopSuccessPurchaseEvent;
import com.ghostchu.quickshop.api.shop.Shop;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

/**
 * S6-1 smoke helper: records QuickShop purchase events. Optional cancel for G2/G5.
 * Does not post to Fugu Core (that is S6-2 Bridge).
 */
public final class SpikeQuickShopPlugin extends JavaPlugin implements Listener {
    private final Deque<String> recent = new ArrayDeque<>();
    private static final int LIMIT = 32;
    private volatile boolean cancelPurchases;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getLogger()
                .info(
                        "FuguSpikeQuickShop enabled — logging ShopPurchaseEvent"
                                + " (cancel="
                                + cancelPurchases
                                + ")");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onPurchase(ShopPurchaseEvent event) {
        Shop shop = event.getShop();
        String line =
                "ShopPurchase"
                        + " shopId="
                        + shopId(shop)
                        + " owner="
                        + ownerName(shop)
                        + " buyer="
                        + nullableName(event.getPurchaser().getUsername())
                        + " amount="
                        + event.getAmount()
                        + " total="
                        + event.getTotal()
                        + " item="
                        + itemLabel(shop)
                        + " cancellable=true"
                        + " cancelled="
                        + event.isCancelled();
        getLogger().info(line);
        push(line);
        if (cancelPurchases && !event.isCancelled()) {
            event.setCancelled(true, Component.text("FuguSpikeQuickShop G2 cancel"));
            String cancelled = line + " -> CANCELLED_BY_SPIKE";
            getLogger().info(cancelled);
            push(cancelled);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSuccess(ShopSuccessPurchaseEvent event) {
        Shop shop = event.getShop();
        String line =
                "ShopSuccessPurchase"
                        + " shopId="
                        + shopId(shop)
                        + " owner="
                        + ownerName(shop)
                        + " buyer="
                        + nullableName(event.getPurchaser().getUsername())
                        + " amount="
                        + event.getAmount()
                        + " total="
                        + event.getBalance()
                        + " item="
                        + itemLabel(shop);
        getLogger().info(line);
        push(line);
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("fuguqs")) {
            return false;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("cancel")) {
            if (args.length < 2) {
                sender.sendMessage("cancel=" + cancelPurchases + "  使い方: /fuguqs cancel on|off");
                return true;
            }
            String mode = args[1].toLowerCase(Locale.ROOT);
            if (mode.equals("on") || mode.equals("true") || mode.equals("1")) {
                cancelPurchases = true;
                sender.sendMessage("ShopPurchaseEvent を CANCEL する実験: ON（G2/G5）");
                return true;
            }
            if (mode.equals("off") || mode.equals("false") || mode.equals("0")) {
                cancelPurchases = false;
                sender.sendMessage("ShopPurchaseEvent を CANCEL する実験: OFF");
                return true;
            }
            sender.sendMessage("使い方: /fuguqs cancel on|off");
            return true;
        }
        if (recent.isEmpty()) {
            sender.sendMessage("まだ event 無し。店舗で売買してから /fuguqs");
            sender.sendMessage("cancel 実験: /fuguqs cancel on");
            return true;
        }
        sender.sendMessage("直近 QuickShop traces (cancel=" + cancelPurchases + "):");
        for (String line : recent) {
            sender.sendMessage(line);
        }
        return true;
    }

    private void push(String line) {
        recent.addLast(line);
        while (recent.size() > LIMIT) {
            recent.removeFirst();
        }
    }

    private static String shopId(Shop shop) {
        try {
            return String.valueOf(shop.getShopId());
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String ownerName(Shop shop) {
        try {
            String name = shop.getOwner().getUsername();
            if (name != null && !name.isBlank()) {
                return name;
            }
            UUID id = shop.getOwner().getUniqueId();
            return id != null ? id.toString() : "?";
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String nullableName(String name) {
        return name == null || name.isBlank() ? "?" : name;
    }

    private static String itemLabel(Shop shop) {
        try {
            return shop.getItem().getType().name() + "x" + shop.getItem().getAmount();
        } catch (Throwable t) {
            return "?";
        }
    }
}
