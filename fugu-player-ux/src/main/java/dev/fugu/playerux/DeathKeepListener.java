package dev.fugu.playerux;

import dev.fugu.api.item.BossResidueCatalog;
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
import java.util.function.BiConsumer;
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
import org.bukkit.event.player.PlayerJoinEvent;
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
    /** Ground-fallback pickup owner (B-251 C2→C1 contract: {@code fugu_bosslife:death_owner}). */
    static final String DEATH_OWNER_PDC_KEY = "death_owner";
    static final NamespacedKey DEATH_OWNER_KEY =
            NamespacedKey.fromString(BossResidueCatalog.PDC_NAMESPACE + ":" + DEATH_OWNER_PDC_KEY);

    private final JavaPlugin plugin;
    private final DeathLocationStore deaths;
    private final DeathEscrowStore escrowStore;
    private final DeathKeepGui gui;
    private final boolean enabled;
    // Boss-residue stacks removed from death drops, returned on respawn/join (B-251).
    // Persisted in death-kept-residues.yml so a restart between death and respawn loses nothing.
    private final DeathKeptResidueStore<ItemStack> keptResidueStore;

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui) {
        this(plugin, deaths, escrowStore, gui, DeathKeptResidueStore.paper(plugin));
    }

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui,
            DeathKeptResidueStore<ItemStack> keptResidueStore) {
        this.plugin = plugin;
        this.deaths = deaths;
        this.escrowStore = escrowStore;
        this.gui = gui;
        this.enabled = plugin.getConfig().getBoolean("deathkeep-enabled", true);
        this.keptResidueStore = keptResidueStore;
    }

    /** Flushes pending boss residue to disk (plugin disable). */
    public void flushKeptResidue() {
        if (keptResidueStore != null) {
            keptResidueStore.saveSync();
        }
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

        if (event.getKeepInventory()) {
            return;
        }
        List<ItemStack> captured = new ArrayList<>();
        List<ItemStack> keptResidue = new ArrayList<>();
        if (enabled) {
            BagCurseSpi spi = loadBagCurseSpi();
            filterDeathDrops(
                    event.getDrops(),
                    captured,
                    keptResidue,
                    DeathKeepPricing::isEmpty,
                    stack -> shouldExcludeFromDeathEscrow(stack, spi),
                    DeathKeepListener::containsBossResidue,
                    ItemStack::clone);
        } else {
            // Death-keep off: only boss residue is pulled from the vanilla drops (never vanishes).
            extractBossResidue(
                    event.getDrops(),
                    keptResidue,
                    DeathKeepPricing::isEmpty,
                    DeathKeepListener::containsBossResidue,
                    ItemStack::clone);
        }
        // Encode/save-failure fallback (P11): residue that could not be persisted goes back into
        // the vanilla drops instead of vanishing with the already-removed filter copies. Each such
        // stack gets fugu_bosslife:death_owner = the dead player's UUID so the pickup guard
        // (C1) lets only that player re-acquire it from the ground.
        List<ItemStack> unstashable = stashPendingBossResidue(player.getUniqueId(), keptResidue);
        if (!unstashable.isEmpty()) {
            event.getDrops().addAll(withDeathOwnerAll(unstashable, player.getUniqueId()));
        }
        if (!enabled || captured.isEmpty()) {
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
        deliverPendingBossResidue(player);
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

    /** Safety net: a player who disconnected on the death screen still gets residue on rejoin. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        deliverPendingBossResidue(event.getPlayer());
    }

    /**
     * @return stacks that failed to encode or persist and were NOT stored (caller keeps them in
     *     drops)
     */
    private List<ItemStack> stashPendingBossResidue(UUID playerId, List<ItemStack> keptResidue) {
        if (playerId == null || keptResidue == null || keptResidue.isEmpty()) {
            return List.of();
        }
        // Stored only when the store's synchronous save succeeds; on save failure the store
        // rolls back this call's entries and returns the stacks here for the ground fallback,
        // so a restart before respawn cannot lose them either way.
        return keptResidueStore.stash(playerId, keptResidue);
    }

    /** Outcome of {@link #distribute}: stacks fully accepted + flattened leftovers. */
    record Distribution<T>(List<T> accepted, List<T> leftover) {}

    /**
     * Offers each stack to {@code addFn} (production: {@code Inventory#addItem}). Stacks whose
     * leftover map is empty count as accepted; every leftover value is collected for re-stash.
     */
    static <T> Distribution<T> distribute(
            List<T> stacks,
            Predicate<? super T> isEmpty,
            Function<? super T, ? extends Map<?, T>> addFn) {
        List<T> accepted = new ArrayList<>();
        List<T> leftover = new ArrayList<>();
        if (stacks != null) {
            for (T stack : stacks) {
                if (stack == null || isEmpty.test(stack)) {
                    continue;
                }
                Map<?, T> rest = addFn.apply(stack);
                if (rest == null || rest.isEmpty()) {
                    accepted.add(stack);
                } else {
                    for (T r : rest.values()) {
                        if (r != null && !isEmpty.test(r)) {
                            leftover.add(r);
                        }
                    }
                }
            }
        }
        return new Distribution<>(List.copyOf(accepted), List.copyOf(leftover));
    }

    /**
     * Returns stashed boss residue to the player's inventory exactly once. The store persists
     * the removal before returning the stacks (save-then-distribute), so a crash mid-delivery
     * can never cause a double hand-out after restart. Anything that does not fit (full
     * inventory) is re-stashed ({@link DeathKeptResidueStore#restash}) for the next
     * join/respawn instead of being dropped on the ground (P11: ground drops would be
     * unrecoverable behind the soulbind pickup guard). {@code restash} keeps such leftovers
     * in memory even if its save fails (the removal is already persisted, so rolling back
     * would lose them); the next flush (onDisable included) or delivery attempt retries.
     */
    private void deliverPendingBossResidue(Player player) {
        if (player == null) {
            return;
        }
        List<ItemStack> kept = keptResidueStore.takeForDelivery(player.getUniqueId());
        if (kept.isEmpty()) {
            return;
        }
        Distribution<ItemStack> result =
                distribute(
                        kept,
                        DeathKeepPricing::isEmpty,
                        stack -> player.getInventory().addItem(stack.clone()));
        if (!result.leftover().isEmpty()) {
            // restash (not stash): leftovers were already removed from the store exactly once
            // by takeForDelivery, so a save failure here must retain them in memory for the
            // next flush/delivery retry instead of rolling back and losing them. Only stacks
            // that cannot be encoded at all come back as failures (they cannot be retained).
            List<ItemStack> failures =
                    keptResidueStore.restash(player.getUniqueId(), result.leftover());
            if (!failures.isEmpty()) {
                plugin.getLogger().warning(
                        "death-kept residue re-stash encode failed; stacks not retained player="
                                + player.getUniqueId()
                                + " count="
                                + failures.size());
            }
        }
        if (!result.accepted().isEmpty()) {
            player.sendMessage(
                    Component.text("ボス残滓は死亡しても保持されました", NamedTextColor.AQUA));
        }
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

    /**
     * Convenience overload without a {@code kept} list: residue is still excluded from escrow and
     * drops, but not retained — production {@code onDeath} uses the three-list overload.
     */
    static void filterDeathDrops(List<ItemStack> drops, List<ItemStack> captured) {
        filterDeathDrops(
                drops,
                captured,
                null,
                DeathKeepPricing::isEmpty,
                DeathKeepListener::hasVanishing,
                DeathKeepListener::containsBossResidue,
                ItemStack::clone);
    }

    static <T> void filterDeathDrops(
            List<T> drops,
            List<T> captured,
            Predicate<T> isEmpty,
            Predicate<T> hasVanishing,
            UnaryOperator<T> cloneFn) {
        filterDeathDrops(drops, captured, null, isEmpty, hasVanishing, item -> false, cloneFn);
    }

    /**
     * Three-way death-drop partition: boss residue (B-251) is pulled from the drops into {@code
     * kept} (returned on respawn — never escrowed, never ground-dropped, never vanished),
     * vanishing items are removed and discarded, everything else is cloned into {@code captured}
     * for escrow. Null/empty slots stay untouched in {@code drops}. Residue is checked first so
     * the "no vanish on death" guarantee holds even if a residue stack somehow carries a curse.
     * The residue predicate ({@link #containsBossResidue}) also matches a container holding
     * residue in its direct contents (depth 1 only, see there): such a container is kept whole
     * instead of escrowed.
     */
    static <T> void filterDeathDrops(
            List<T> drops,
            List<T> captured,
            List<T> kept,
            Predicate<T> isEmpty,
            Predicate<T> hasVanishing,
            Predicate<T> isBossResidue,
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
            if (isBossResidue != null && isBossResidue.test(stack)) {
                if (kept != null) {
                    kept.add(cloneFn.apply(stack));
                }
                it.remove();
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

    /** Pulls only boss-residue stacks out of {@code drops} into {@code kept}; the rest stay. */
    static <T> void extractBossResidue(
            List<T> drops,
            List<T> kept,
            Predicate<T> isEmpty,
            Predicate<T> isBossResidue,
            UnaryOperator<T> cloneFn) {
        if (drops == null || drops.isEmpty() || kept == null) {
            return;
        }
        Iterator<T> it = drops.iterator();
        while (it.hasNext()) {
            T stack = it.next();
            if (stack == null || isEmpty.test(stack)) {
                continue;
            }
            if (isBossResidue != null && isBossResidue.test(stack)) {
                kept.add(cloneFn.apply(stack));
                it.remove();
            }
        }
    }

    /**
     * True when the stack itself is boss residue, or is a container whose <b>direct</b> contents
     * (one level deep: shulker/block-container inventory, bundle contents, Paper container/bundle
     * data components, or FuguBags stored prototypes) include boss residue (B-251 P11). Such a
     * container is kept whole on death instead of escrowed.
     *
     * <p>Depth limit: grandchildren are NOT inspected — residue inside a container nested inside
     * this container does not trigger keeping (the outer container follows the normal
     * escrow/vanishing rules). The scan runs only during death handling, iterates the direct
     * children once without recursion, so it cannot loop.
     */
    static boolean containsBossResidue(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return false;
        }
        if (isBossResidue(stack)) {
            return true;
        }
        try {
            if (BagSoftDep.isBag(stack) && BagSoftDep.bagContainsBossResidue(stack)) {
                return true;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Bag soft-dependency unavailable: fall through to vanilla container contents.
        }
        return containsBossResidueInDirectChildren(
                stack,
                DeathKeepPricing::isEmpty,
                DeathKeepListener::isBossResidue,
                DeathKeepListener::containerChildren);
    }

    /**
     * Generic depth-1 container scan behind {@link #containsBossResidue}: direct children are
     * judged by {@code isDirectResidue} only (never recursed into), which bounds the cost to one
     * pass over the immediate contents — death-time only, no infinite recursion.
     */
    static <T> boolean containsBossResidueInDirectChildren(
            T item,
            Predicate<T> isEmpty,
            Predicate<T> isDirectResidue,
            Function<T, Iterable<T>> childrenOf) {
        if (item == null || isEmpty.test(item)) {
            return false;
        }
        Iterable<T> children = childrenOf.apply(item);
        if (children == null) {
            return false;
        }
        for (T child : children) {
            if (child != null && !isEmpty.test(child) && isDirectResidue.test(child)) {
                return true;
            }
        }
        return false;
    }

    /** Applies {@code death_owner} to every stack (encode-failure ground fallback, caller-owned copies). */
    static List<ItemStack> withDeathOwnerAll(List<ItemStack> stacks, UUID ownerId) {
        if (stacks == null || stacks.isEmpty() || ownerId == null) {
            return stacks;
        }
        List<ItemStack> out = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            out.add(withDeathOwnerCopy(
                    stack, ownerId, ItemStack::clone, ItemStack::hasItemMeta,
                    DeathKeepListener::applyDeathOwner));
        }
        return out;
    }

    private static void applyDeathOwner(ItemStack stack, UUID ownerId) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || DEATH_OWNER_KEY == null) {
            throw new IllegalStateException("no meta for death_owner");
        }
        meta.getPersistentDataContainer()
                .set(DEATH_OWNER_KEY, PersistentDataType.STRING, ownerId.toString());
        stack.setItemMeta(meta);
    }

    /**
     * Generic core behind the ground-fallback owner tagging (production wiring in {@link
     * #withDeathOwnerAll}): clones the stack and lets {@code setter} add the owner entry on the
     * copy — existing PDC entries ride along in the clone untouched. When tagging is impossible
     * (no meta, null owner, any failure) the original stack is returned unchanged; the C1 pickup
     * guard treats a missing key as nobody-picks-up (fail-closed), so never half-apply.
     */
    static <T> T withDeathOwnerCopy(
            T stack,
            UUID ownerId,
            UnaryOperator<T> cloner,
            Predicate<T> hasMeta,
            BiConsumer<T, UUID> setter) {
        if (stack == null || ownerId == null) {
            return stack;
        }
        try {
            if (!hasMeta.test(stack)) {
                return stack;
            }
            T copy = cloner.apply(stack);
            if (copy == null) {
                return stack;
            }
            setter.accept(copy, ownerId);
            return copy;
        } catch (RuntimeException | LinkageError ignored) {
            return stack;
        }
    }

    /** True when the stack itself carries any PDC key in the {@code fugu_bosslife} namespace. */
    static boolean isBossResidue(ItemStack stack) {
        if (DeathKeepPricing.isEmpty(stack) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        return hasBossResidueNamespace(meta.getPersistentDataContainer());
    }

    /** Namespace-wide residue check over {@code getKeys()} (no per-key enumeration, B-251). */
    static boolean hasBossResidueNamespace(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        try {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key != null && BossResidueCatalog.PDC_NAMESPACE.equals(key.getNamespace())) {
                    return true;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
        return false;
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
