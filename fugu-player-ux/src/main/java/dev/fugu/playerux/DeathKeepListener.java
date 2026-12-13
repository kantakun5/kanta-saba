package dev.fugu.playerux;

import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.BagCurseSpi;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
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
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class DeathKeepListener implements Listener {
    static final int MAX_VANISHING_DEPTH = 4;
    private static final NamespacedKey BAG_INSTANCE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.BAG_INSTANCE_KEY);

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
        BagCurseSpi spi = loadBagCurseSpi();
        filterDeathDrops(
                event.getDrops(),
                captured,
                DeathKeepPricing::isEmpty,
                stack -> shouldExcludeFromDeathEscrow(stack, spi),
                ItemStack::clone);
        if (captured.isEmpty()) {
            return;
        }
        DeathEscrow escrow = escrowStore.create(player, loc, captured);
        notifyEscrowCreated(event, player, escrow, captured);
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
        DeathLifecycleSpi spi = loadDeathLifecycleSpi();
        deaths.last(player.getUniqueId())
                .ifPresent(
                        e -> player.sendMessage(
                                spi != null
                                        ? DeathCoordMessages.mapNavDeathLine(
                                                e.displayName(), e.x(), e.y(), e.z())
                                        : DeathCoordMessages.deathNotice(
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

    private void notifyEscrowCreated(
            PlayerDeathEvent event, Player player, DeathEscrow escrow, List<ItemStack> captured) {
        notifyEscrowCreated(
                loadDeathLifecycleSpi(), deathCause(event), player.getUniqueId(), escrow, captured);
    }

    /** Core creation notification used by {@link #onDeath} (and unit tests with a fake SPI). */
    static void notifyEscrowCreated(
            DeathLifecycleSpi spi,
            String cause,
            UUID playerUuid,
            DeathEscrow escrow,
            List<ItemStack> captured) {
        notifyEscrowCreatedWith(
                spi,
                cause,
                playerUuid,
                escrow,
                captured,
                DeathKeepPricing::isEmpty,
                ItemStack::getAmount,
                DeathItemSummaryBuilder::inputOf);
    }

    /**
     * Generic core behind {@link #notifyEscrowCreated(DeathLifecycleSpi, String, UUID,
     * DeathEscrow, List)}. Item inspection/extraction is injected so headless unit tests can drive
     * the exact production counting/notification logic with pure fake stacks while production
     * passes the real Bukkit functions.
     */
    static <T> void notifyEscrowCreatedWith(
            DeathLifecycleSpi spi,
            String cause,
            UUID playerUuid,
            DeathEscrow escrow,
            List<T> captured,
            Predicate<? super T> emptyFn,
            ToIntFunction<? super T> amountFn,
            Function<? super T, DeathItemSummaryBuilder.ItemInput> inputFn) {
        if (spi == null) {
            return;
        }
        List<DeathItemSummaryBuilder.ItemInput> inputs = new ArrayList<>();
        int totalStacks = 0;
        int totalItems = 0;
        if (captured != null) {
            for (T stack : captured) {
                if (stack == null || emptyFn.test(stack)) {
                    continue;
                }
                totalStacks++;
                totalItems += amountFn.applyAsInt(stack);
                DeathItemSummaryBuilder.ItemInput input = inputFn.apply(stack);
                if (input != null) {
                    inputs.add(input);
                }
            }
        }
        DeathLifecycleSpi.DeathEscrowCreatedEvent created =
                DeathItemSummaryBuilder.createdEvent(
                        escrow.escrowId(),
                        playerUuid,
                        escrow.worldName(),
                        escrow.x(),
                        escrow.y(),
                        escrow.z(),
                        cause,
                        escrow.createdAtMs(),
                        escrow.expiresAtMs(),
                        totalStacks,
                        totalItems,
                        DeathItemSummaryBuilder.buildKeyItems(inputs));
        DeathItemSummaryBuilder.notifyCreated(spi, created);
    }

    private static String deathCause(PlayerDeathEvent event) {
        try {
            var cause = event.getEntity().getLastDamageCause();
            if (cause != null && cause.getCause() != null) {
                return cause.getCause().name().toLowerCase(Locale.ROOT);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // fall through to the generic cause
        }
        return "death";
    }

    /** Soft-dependency load: {@code null} (no-op) when FuguMap is not registered. */
    static DeathLifecycleSpi loadDeathLifecycleSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(DeathLifecycleSpi.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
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
        return hasVanishing(stack, 0);
    }

    static boolean hasVanishing(ItemStack stack, int depth) {
        return hasVanishingRecursive(
                stack,
                depth,
                DeathKeepPricing::isEmpty,
                s -> hasDirectVanishing(s, true),
                DeathKeepListener::containerChildren);
    }

    private static boolean hasShellVanishing(ItemStack stack) {
        return hasVanishingRecursive(
                stack,
                0,
                DeathKeepPricing::isEmpty,
                s -> hasDirectVanishing(s, false),
                DeathKeepListener::containerChildren);
    }

    static boolean shouldExcludeFromDeathEscrow(ItemStack stack, BagCurseSpi spi) {
        UUID bagId = extractBagInstanceId(stack);
        if (bagId == null) {
            return hasVanishing(stack);
        }
        return resolveDeathBagVanishing(bagId, hasShellVanishing(stack), spi);
    }

    static boolean resolveDeathBagVanishing(
            UUID bagId, boolean shellHasVanishing, BagCurseSpi spi) {
        if (shellHasVanishing) {
            if (spi != null && bagId != null) {
                try {
                    spi.deleteBagInstance(bagId);
                } catch (RuntimeException | LinkageError ignored) {
                    // Fail-safe: still exclude vanishing bag shell from escrow.
                }
            }
            return true;
        }
        if (spi == null || bagId == null) {
            return false;
        }
        try {
            if (spi.bagHasVanishingContents(bagId)) {
                spi.stripVanishingItemsInBag(bagId);
            }
            return spi.bagHasVanishingContents(bagId);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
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

    private static boolean hasDirectVanishing(ItemStack stack, boolean checkBagSpi) {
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
        PersistentDataContainerView pdc = meta.getPersistentDataContainer();
        if (DeathKeepPricing.hasTrueEnchant(pdc, EnchantBridgeContract.VANISHING_CURSE_KEY)) {
            return true;
        }
        return checkBagSpi && hasBagVanishingContents(pdc);
    }

    private static UUID extractBagInstanceId(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack) || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        return extractBagInstanceId(meta.getPersistentDataContainer());
    }

    private static UUID extractBagInstanceId(PersistentDataContainerView pdc) {
        if (pdc == null || BAG_INSTANCE_KEY == null) {
            return null;
        }
        try {
            if (!pdc.has(BAG_INSTANCE_KEY, PersistentDataType.STRING)) {
                return null;
            }
            String raw = pdc.get(BAG_INSTANCE_KEY, PersistentDataType.STRING);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return UUID.fromString(raw.trim());
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    static boolean hasBagVanishingContents(PersistentDataContainerView pdc) {
        return hasBagVanishingContents(pdc, DeathKeepListener::loadBagCurseSpi);
    }

    static boolean hasBagVanishingContents(
            PersistentDataContainerView pdc, Supplier<BagCurseSpi> spiSupplier) {
        UUID bagId = extractBagInstanceId(pdc);
        if (bagId == null) {
            return false;
        }
        try {
            BagCurseSpi spi = spiSupplier == null ? null : spiSupplier.get();
            return spi != null && spi.bagHasVanishingContents(bagId);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static BagCurseSpi loadBagCurseSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(BagCurseSpi.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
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
