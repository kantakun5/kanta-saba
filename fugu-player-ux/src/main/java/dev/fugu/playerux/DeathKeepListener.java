package dev.fugu.playerux;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

public final class DeathKeepListener implements Listener {
    static final int MAX_VANISHING_DEPTH = 4;

    private final JavaPlugin plugin;
    private final DeathLocationStore deaths;
    private final DeathEscrowStore escrowStore;
    private final DeathKeepGui gui;
    private final boolean enabled;

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui) {
        this.plugin = plugin;
        this.deaths = deaths;
        this.escrowStore = escrowStore;
        this.gui = gui;
        this.enabled = plugin.getConfig().getBoolean("deathkeep-enabled", true);
    }

    /**
     * Runs at HIGHEST (after BindingCurseListener at NORMAL and VanishingCurseListener at HIGH)
     * and explicitly excludes Curse of Vanishing items from death escrow.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        var loc = player.getLocation();
        String display = DeathCoordMessages.worldDisplayName(loc.getWorld());
        String worldKey = loc.getWorld() == null ? "world" : loc.getWorld().getName();
        deaths.record(player.getUniqueId(), worldKey, display, loc.getX(), loc.getY(), loc.getZ());

        if (!enabled || event.getKeepInventory()) {
            return;
        }
        List<ItemStack> captured = new ArrayList<>();
        filterDeathDrops(event.getDrops(), captured);
        if (captured.isEmpty()) {
            return;
        }
        DeathEscrow escrow = escrowStore.create(player, loc, captured);
        BagSoftDep.lockEscrow(captured);
        player.sendMessage(Component.text(
                "アイテム "
                        + countItems(escrow.items())
                        + " 個を escrow しました — /deathkeep で選択・買い戻し",
                NamedTextColor.GOLD));
        if (BagSoftDep.containsBag(captured)) {
            player.sendMessage(Component.text(
                    "バッグは中身ごと袋単位です。デスキープでは袋をクリックして買い戻してください",
                    NamedTextColor.AQUA));
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        deaths.last(player.getUniqueId())
                .ifPresent(
                        e -> player.sendMessage(
                                DeathCoordMessages.deathNotice(
                                        e.displayName(), e.x(), e.y(), e.z())));
        if (!enabled) {
            return;
        }
        escrowStore.openFor(player.getUniqueId()).ifPresent(escrow -> {
            PluginTasks.runLater(
                    plugin,
                    () -> {
                        if (!player.isOnline()) {
                            return;
                        }
                        gui.open(player, escrow);
                    },
                    20L);
        });
    }

    static void filterDeathDrops(List<ItemStack> drops, List<ItemStack> captured) {
        filterDeathDrops(
                drops,
                captured,
                DeathKeepPricing::isEmpty,
                DeathKeepListener::hasVanishing,
                ItemStack::clone);
    }

    static <T> void filterDeathDrops(
            List<T> drops,
            List<T> captured,
            Predicate<T> isEmpty,
            Predicate<T> hasVanishing,
            UnaryOperator<T> cloneFn) {
        if (drops == null || drops.isEmpty()) {
            return;
        }
        Iterator<T> it = drops.iterator();
        while (it.hasNext()) {
            T stack = it.next();
            if (stack == null || isEmpty.test(stack)) {
                continue;
            }
            if (hasVanishing.test(stack)) {
                it.remove();
                continue;
            }
            if (captured != null) {
                captured.add(cloneFn.apply(stack));
            }
            it.remove();
        }
    }

    static boolean hasVanishing(ItemStack stack) {
        return hasVanishingRecursive(
                stack,
                0,
                DeathKeepPricing::isEmpty,
                DeathKeepListener::hasDirectVanishing,
                DeathKeepListener::containerChildren);
    }

    static boolean hasVanishing(int vanillaVanishingLevel, PersistentDataContainerView pdc) {
        return hasVanishing(vanillaVanishingLevel, 0, pdc);
    }

    static boolean hasVanishing(
            int vanillaVanishingLevel,
            int storedVanishingLevel,
            PersistentDataContainerView pdc) {
        if (vanillaVanishingLevel > 0 || storedVanishingLevel > 0) {
            return true;
        }
        return DeathKeepPricing.hasTrueEnchant(pdc, "vanishing_curse");
    }

    static <T> boolean hasVanishingRecursive(
            T item,
            int depth,
            Predicate<T> isEmpty,
            Predicate<T> isDirectVanishing,
            Function<T, Iterable<T>> childrenOf) {
        if (item == null || isEmpty.test(item)) {
            return false;
        }
        if (isDirectVanishing.test(item)) {
            return true;
        }
        if (depth >= MAX_VANISHING_DEPTH) {
            return false;
        }
        Iterable<T> children = childrenOf.apply(item);
        if (children == null) {
            return false;
        }
        for (T child : children) {
            if (hasVanishingRecursive(child, depth + 1, isEmpty, isDirectVanishing, childrenOf)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDirectVanishing(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return false;
        }
        if (stack.getEnchantmentLevel(Enchantment.VANISHING_CURSE) > 0) {
            return true;
        }
        if (!stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (meta.hasEnchant(Enchantment.VANISHING_CURSE)
                || meta.getEnchantLevel(Enchantment.VANISHING_CURSE) > 0) {
            return true;
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            Map<Enchantment, Integer> stored = storage.getStoredEnchants();
            if (storage.getStoredEnchantLevel(Enchantment.VANISHING_CURSE) > 0
                    || (stored != null && stored.getOrDefault(Enchantment.VANISHING_CURSE, 0) > 0)) {
                return true;
            }
        }
        return DeathKeepPricing.hasTrueEnchant(meta.getPersistentDataContainer(), "vanishing_curse");
    }

    private static List<ItemStack> containerChildren(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return List.of();
        }
        List<ItemStack> children = new ArrayList<>();
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                children.addAll(bundle.getItems());
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                BlockState state = blockMeta.getBlockState();
                if (state instanceof Container container) {
                    Collections.addAll(children, container.getInventory().getContents());
                } else if (state instanceof InventoryHolder holder) {
                    Collections.addAll(children, holder.getInventory().getContents());
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    children.addAll(contents.contents());
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    children.addAll(bundle.contents());
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return children;
    }

    private static int countItems(List<ItemStack> items) {
        int n = 0;
        for (ItemStack stack : items) {
            if (!DeathKeepPricing.isEmpty(stack)) {
                n++;
            }
        }
        return n;
    }
}
