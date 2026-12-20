package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockCookEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.BrewingStandFuelEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * 練習キット（{@code fugu:trial_kit_item}）の第6層保護（B-304 §3.5）。
 *
 * <p>ドロップ・ホッパー・拾得・外部コンテナ/シュルカー/バンドルへの搬入
 * （自インベントリ内でのバンドル収納含む）・額縁/防具立て/飾り壺/模様入り本棚/
 * ジュークボックス/書見台/コンポスターへの投入・アレイへの手渡し
 * （スニーク＋アメジスト欠片の契約のみ許可）・投擲消費品の使用・
 * 作業台/自動作業台/金床/砥石/鍛冶台（全入力枠）/石切台・かまど燃料/精錬/燻製/焚き火・
 * 醸造台を全遮断する。切断時はカーソル上の trial 品を自インベントリへ退避し、
 * 死亡時は {@code getDrops()} とカーソルから trial 品を抽出して
 * {@code getItemsToKeep()} へ移す（地面散乱と有料エスクロー混入を同時防止）。
 */
public final class TrialKitProtectionListener implements Listener {

    static final NamespacedKey TRIAL_KEY =
            NamespacedKey.fromString(AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY);

    private static final int MAX_CONTAINER_DEPTH = 3;
    private static final long NOTIFY_COOLDOWN_MS = 1_500L;

    private static final Set<String> PROCESSING_INVENTORY_TYPES = Set.of(
            "WORKBENCH", "ANVIL", "GRINDSTONE", "SMITHING", "STONECUTTER",
            "FURNACE", "BLAST_FURNACE", "SMOKER", "BREWING", "CRAFTER", "ENCHANTING");
    private static final Set<String> DECORATIVE_BLOCKS = Set.of(
            "DECORATED_POT", "CHISELED_BOOKSHELF", "JUKEBOX", "LECTERN", "COMPOSTER");

    private static final String MSG_BLOCKED = "§c冒険者練習キットはそのように使えません";

    private final Map<UUID, Long> lastNotifyMs = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ pure helpers

    /** PDC キー名集合（{@code "namespace:key"} 形式）から trial タグ有無を判定する。 */
    static boolean hasTrialKitPdcKey(Collection<String> pdcKeys) {
        if (pdcKeys == null) {
            return false;
        }
        String target = AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY.toLowerCase(Locale.ROOT);
        for (String key : pdcKeys) {
            if (key != null && key.toLowerCase(Locale.ROOT).equals(target)) {
                return true;
            }
        }
        return false;
    }

    /** 複数スタック分の PDC キー集合のいずれかに trial タグがあるか（入れ子走査の純判定）。 */
    static boolean containsTrialKitPdcKeys(Collection<? extends Collection<String>> stackKeySets) {
        if (stackKeySets == null) {
            return false;
        }
        for (Collection<String> keys : stackKeySets) {
            if (hasTrialKitPdcKey(keys)) {
                return true;
            }
        }
        return false;
    }

    /** バンドル/シュルカー等の入れ子容器マテリアルか（純判定）。 */
    static boolean isNestedContainerMaterial(String materialName) {
        if (materialName == null) {
            return false;
        }
        String name = materialName.toUpperCase(Locale.ROOT);
        return name.equals("BUNDLE") || name.equals("SHULKER_BOX")
                || name.endsWith("_SHULKER_BOX");
    }

    /** 犠牲スロット（加工台の全入力枠）を持つインベントリ種別か（純判定）。 */
    static boolean isProcessingInventoryType(String inventoryTypeName) {
        return inventoryTypeName != null
                && PROCESSING_INVENTORY_TYPES.contains(inventoryTypeName.toUpperCase(Locale.ROOT));
    }

    /** 飾りブロック（装飾壺・本棚・ジュークボックス・書見台・コンポスター）か（純判定）。 */
    static boolean isDecorativeBlockMaterial(String materialName) {
        return materialName != null
                && DECORATIVE_BLOCKS.contains(materialName.toUpperCase(Locale.ROOT));
    }

    /** 非スニーク時のアレイ右クリック手渡しを遮断すべきか（純判定、互換オーバーロード）。 */
    static boolean blocksAllayHandoff(boolean sneaking, boolean heldTrial, String entityTypeName) {
        return !sneaking && heldTrial && "ALLAY".equals(entityTypeName);
    }

    /**
     * スニーク時も含めアレイ手渡しを遮断すべきか（純判定）。
     * 非スニーク時は常に遮断し、スニーク時でもアメジスト欠片
     * （{@code AMETHYST_SHARD}）以外を持っている場合は遮断する。
     */
    static boolean blocksAllayHandoff(boolean sneaking, boolean heldTrial,
            String heldMaterialName, String entityTypeName) {
        if (!heldTrial || !"ALLAY".equals(entityTypeName)) {
            return false;
        }
        if (!sneaking) {
            return true;
        }
        return !"AMETHYST_SHARD".equals(heldMaterialName);
    }

    /**
     * トップインベントリがプレイヤー自身のものか（純判定）。
     * エンダーチェストは {@code holder instanceof Player} でも
     * 型が {@code ENDER_CHEST} のため {@code false}（外部トップ扱い）になる。
     */
    static boolean isPersonalPlayerTopInventory(String inventoryTypeName, boolean holderIsPlayer) {
        return holderIsPlayer
                && ("CRAFTING".equals(inventoryTypeName) || "PLAYER".equals(inventoryTypeName));
    }

    private static final Set<String> BLOCKED_THROWABLE_MATERIALS = Set.of(
            "SPLASH_POTION", "LINGERING_POTION", "EXPERIENCE_BOTTLE", "ENDER_PEARL",
            "SNOWBALL", "EGG", "TRIDENT", "WIND_CHARGE");

    /** 投擲消費品マテリアルか（純判定）。 */
    static boolean isBlockedThrowableMaterial(String materialName) {
        return materialName != null
                && BLOCKED_THROWABLE_MATERIALS.contains(materialName.toUpperCase(Locale.ROOT));
    }

    /**
     * インベントリクリックを遮断すべきか（純判定）。
     * 関与スタック（カーソル／現在／ホットバー交換先／副手）のいずれにも
     * trial を含まない場合は呼び出し側で早期 return する前提だが、
     * 本メソッド単体でも {@code false} を返す。
     * {@code *Container} は入れ子容器マテリアルかつ trial を含まないスタック、
     * {@code *DirectTrial} は直接タグ品、{@code nested*} は入れ子内 trial を表す。
     */
    static boolean shouldBlockInventoryClick(
            boolean shiftClick, String clickTypeName, boolean clickedInTop,
            boolean topIsPersonalOwn, String topTypeName,
            boolean cursorTrial, boolean currentTrial, boolean hotbarTrial, boolean offhandTrial,
            boolean nestedCursor, boolean nestedCurrent, boolean nestedHotbar, boolean nestedOffhand,
            boolean cursorDirectTrial, boolean currentDirectTrial,
            boolean hotbarDirectTrial, boolean offhandDirectTrial,
            boolean cursorContainer, boolean currentContainer,
            boolean hotbarContainer, boolean offhandContainer) {
        boolean anyTrial = cursorTrial || currentTrial || hotbarTrial || offhandTrial;
        if (!anyTrial) {
            return false;
        }
        if (nestedCursor || nestedCurrent || nestedHotbar || nestedOffhand) {
            return true;
        }
        if (shiftClick) {
            return true;
        }
        if ("DROP".equals(clickTypeName) || "CONTROL_DROP".equals(clickTypeName)
                || "WINDOW_BORDER_LEFT".equals(clickTypeName)
                || "WINDOW_BORDER_RIGHT".equals(clickTypeName)) {
            return true;
        }
        boolean anyDirectTrial = cursorDirectTrial || currentDirectTrial
                || hotbarDirectTrial || offhandDirectTrial;
        boolean anyContainer = cursorContainer || currentContainer
                || hotbarContainer || offhandContainer;
        if (anyDirectTrial && anyContainer) {
            // trial 品と容器アイテムが同一クリックで交差（収納・入替）を遮断する。
            return true;
        }
        return clickedInTop && (!topIsPersonalOwn || isProcessingInventoryType(topTypeName));
    }

    // ------------------------------------------------------------------ protected判定

    /** トップレベルに {@code fugu:trial_kit_item} PDC を持つか（型不問の存在保護）。 */
    public static boolean isTrialKitItem(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || !stack.hasItemMeta()) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            return meta != null && meta.getPersistentDataContainer().has(TRIAL_KEY);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** 直接タグ、または入れ子容器（バンドル/シュルカー等）内包を含むかを再帰判定する。 */
    public static boolean containsTrialKit(ItemStack stack) {
        return containsTrialKit(stack, 0,
                Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean containsTrialKit(ItemStack stack, int depth, Set<ItemStack> visited) {
        if (stack == null || stack.getType() == Material.AIR || !stack.hasItemMeta()) {
            return false;
        }
        if (!visited.add(stack)) {
            return false;
        }
        if (isTrialKitItem(stack)) {
            return true;
        }
        if (depth >= MAX_CONTAINER_DEPTH) {
            return false;
        }
        for (ItemStack child : containerChildren(stack)) {
            if (containsTrialKit(child, depth + 1, visited)) {
                return true;
            }
        }
        return false;
    }

    static boolean anyTrial(Iterable<ItemStack> stacks) {
        if (stacks == null) {
            return false;
        }
        for (ItemStack stack : stacks) {
            if (containsTrialKit(stack)) {
                return true;
            }
        }
        return false;
    }

    private static List<ItemStack> containerChildren(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || !stack.hasItemMeta()) {
            return List.of();
        }
        List<ItemStack> children = new ArrayList<>();
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle) {
                List<ItemStack> items = bundle.getItems();
                if (items != null) {
                    children.addAll(items);
                }
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                BlockState state = blockMeta.getBlockState();
                if (state instanceof Container container && container.getInventory() != null) {
                    Collections.addAll(children, container.getInventory().getContents());
                } else if (state instanceof InventoryHolder holder
                        && holder.getInventory() != null) {
                    Collections.addAll(children, holder.getInventory().getContents());
                }
            }
        } catch (RuntimeException ex) {
            // 部分結果は保持し、DataComponent 側の走査へ進む。
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null && contents.contents() != null) {
                    children.addAll(contents.contents());
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // テストスタック等で DataComponent が使えない場合は無視する。
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null && bundle.contents() != null) {
                    children.addAll(bundle.contents());
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 同上。
        }
        return children;
    }

    // ------------------------------------------------------------------ 移動・拾得

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrop(PlayerDropItemEvent event) {
        ItemStack dropped = event.getItemDrop() == null ? null
                : event.getItemDrop().getItemStack();
        if (containsTrialKit(dropped)) {
            event.setCancelled(true);
            notify(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getItem() != null && containsTrialKit(event.getItem().getItemStack())) {
            // 本人含め全員の拾得を遮断する（支給は setItem のみ・地面経由の受け渡しなし）。
            event.setCancelled(true);
            if (event.getEntity() instanceof Player player) {
                notify(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        if (containsTrialKit(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryPickupItem(InventoryPickupItemEvent event) {
        if (event.getItem() != null && containsTrialKit(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        ItemStack cursor = event.getCursor();
        ItemStack current = event.getCurrentItem();
        boolean cursorTrial = containsTrialKit(cursor);
        boolean currentTrial = containsTrialKit(current);
        ItemStack hotbarItem = event.getHotbarButton() >= 0
                && event.getWhoClicked() instanceof Player p
                        ? p.getInventory().getItem(event.getHotbarButton()) : null;
        ItemStack offhandItem = event.getClick() == ClickType.SWAP_OFFHAND
                && event.getWhoClicked() instanceof Player p
                        ? p.getInventory().getItemInOffHand() : null;
        boolean hotbarTrial = containsTrialKit(hotbarItem);
        boolean offhandTrial = containsTrialKit(offhandItem);
        if (!cursorTrial && !currentTrial && !hotbarTrial && !offhandTrial) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        boolean topIsPersonalOwn = top != null && isPersonalPlayerTopInventory(
                top.getType().name(), top.getHolder() instanceof Player);
        boolean clickedInTop = event.getClickedInventory() != null && top != null
                && event.getClickedInventory().equals(top);
        boolean block = shouldBlockInventoryClick(
                event.isShiftClick(), event.getClick().name(), clickedInTop,
                topIsPersonalOwn, top != null ? top.getType().name() : null,
                cursorTrial, currentTrial, hotbarTrial, offhandTrial,
                cursorTrial && !isTrialKitItem(cursor),
                currentTrial && !isTrialKitItem(current),
                hotbarTrial && !isTrialKitItem(hotbarItem),
                offhandTrial && !isTrialKitItem(offhandItem),
                isTrialKitItem(cursor), isTrialKitItem(current),
                isTrialKitItem(hotbarItem), isTrialKitItem(offhandItem),
                isEmptyContainerStack(cursor), isEmptyContainerStack(current),
                isEmptyContainerStack(hotbarItem), isEmptyContainerStack(offhandItem));
        if (block) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
                notify(player);
            }
        }
    }

    /** trial を含まない入れ子容器アイテムか（クリック交差判定用）。 */
    private static boolean isEmptyContainerStack(ItemStack stack) {
        return stack != null && stack.getType() != Material.AIR
                && !containsTrialKit(stack)
                && isNestedContainerMaterial(stack.getType().name());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        ItemStack cursor = event.getCursor();
        if (!containsTrialKit(cursor)) {
            return;
        }
        boolean nestedCursor = !isTrialKitItem(cursor);
        Inventory top = event.getView().getTopInventory();
        boolean topIsPersonalOwn = top != null && isPersonalPlayerTopInventory(
                top.getType().name(), top.getHolder() instanceof Player);
        boolean touchesTop = top != null
                && event.getRawSlots().stream().anyMatch(raw -> raw < top.getSize());
        boolean touchesForeignTop = touchesTop && !topIsPersonalOwn;
        boolean touchesProcessingTop = touchesTop
                && isProcessingInventoryType(top.getType().name());
        if (nestedCursor || touchesForeignTop || touchesProcessingTop) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
                notify(player);
            }
        }
    }

    // ------------------------------------------------------------------ 加工・醸造・精錬

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (anyTrial(java.util.Arrays.asList(event.getInventory().getMatrix()))
                || containsTrialKit(event.getInventory().getResult())) {
            event.getInventory().setResult(null);
            notifyViewer(event.getView());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCraftItem(CraftItemEvent event) {
        if (anyTrial(java.util.Arrays.asList(event.getInventory().getMatrix()))
                || containsTrialKit(event.getCurrentItem())) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
            if (event.getWhoClicked() instanceof Player player) {
                notify(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (event.getBlock() != null
                && event.getBlock().getState() instanceof org.bukkit.block.Crafter crafter
                && crafter.getInventory() != null
                && anyTrial(java.util.Arrays.asList(crafter.getInventory().getContents()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        var inv = event.getInventory();
        if (anyTrial(java.util.Arrays.asList(inv.getFirstItem(), inv.getSecondItem()))
                || containsTrialKit(event.getResult())) {
            event.setResult(null);
            notifyViewer(event.getView());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        var inv = event.getInventory();
        if (anyTrial(java.util.Arrays.asList(inv.getUpperItem(), inv.getLowerItem()))
                || containsTrialKit(event.getResult())) {
            event.setResult(null);
            notifyViewer(event.getView());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        if (anyTrial(java.util.Arrays.asList(event.getInventory().getContents()))
                || containsTrialKit(event.getResult())) {
            event.setResult(null);
            notifyViewer(event.getView());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareEnchant(PrepareItemEnchantEvent event) {
        if (containsTrialKit(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onFurnaceBurn(FurnaceBurnEvent event) {
        if (containsTrialKit(event.getFuel())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onFurnaceSmelt(FurnaceSmeltEvent event) {
        if (containsTrialKit(event.getSource())) {
            event.setCancelled(true);
        }
    }

    // FurnaceStartSmeltEvent は Cancellable ではないため使わない。
    // かまど精錬の遮断は FurnaceBurn/FurnaceSmelt/BlockCook（および
    // InventoryMoveItem 等のインベントリ搬入遮断）で担保する。
    @EventHandler(priority = EventPriority.HIGH)
    public void onBlockCook(BlockCookEvent event) {
        if (containsTrialKit(event.getSource())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onBrewingStandFuel(BrewingStandFuelEvent event) {
        if (containsTrialKit(event.getFuel())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onBrew(BrewEvent event) {
        var contents = event.getContents();
        boolean involved = (contents != null
                && anyTrial(java.util.Arrays.asList(contents.getContents())))
                || anyTrial(event.getResults());
        if (involved) {
            event.setCancelled(true);
            if (contents != null) {
                for (var viewer : contents.getViewers()) {
                    if (viewer instanceof Player player) {
                        notify(player);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 設置・飾り・手渡し・消費

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (containsTrialKit(event.getItemInHand())) {
            event.setCancelled(true);
            notify(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDecorativeInteract(PlayerInteractEvent event) {
        if (event.getClickedBlock() == null) {
            return;
        }
        if (!isDecorativeBlockMaterial(event.getClickedBlock().getType().name())) {
            return;
        }
        ItemStack held = event.getItem();
        if (containsTrialKit(held)) {
            event.setCancelled(true);
            notify(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityInteract(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        ItemStack offHand = player.getInventory().getItemInOffHand();
        ItemStack handItem = event.getHand() == EquipmentSlot.OFF_HAND ? offHand : mainHand;
        ItemStack held;
        if (containsTrialKit(handItem)) {
            held = handItem;
        } else if (containsTrialKit(mainHand)) {
            held = mainHand;
        } else if (containsTrialKit(offHand)) {
            held = offHand;
        } else {
            return;
        }
        var clicked = event.getRightClicked();
        // 額縁・防具立てへの投入は常時遮断する。
        if (clicked instanceof ItemFrame || clicked instanceof ArmorStand) {
            event.setCancelled(true);
            notify(player);
            return;
        }
        // アレイ手渡し（複製・アイテム消失防止）は遮断し、スニーク＋アメジスト欠片のみ
        // PetInteractListener の契約/おやつ処理へ通す。
        if (blocksAllayHandoff(player.isSneaking(), true, held.getType().name(),
                clicked.getType().name())) {
            event.setCancelled(true);
            notify(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (containsTrialKit(event.getItem())) {
            event.setCancelled(true);
            notify(event.getPlayer());
        }
    }

    /**
     * 素の焚き火への食材投入と投擲消費品の使用を遮断する（HIGHEST・キャンセル済み除外）。
     * フライパン調理台は {@code StationListener} が HIGH でキャンセル済みのため
     * {@code ignoreCancelled = true} でスキップされ、調理処理が妨げられない。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLateCampfireAndThrowGuard(PlayerInteractEvent event) {
        ItemStack held = event.getItem();
        if (!containsTrialKit(held)) {
            Player player = event.getPlayer();
            ItemStack handItem = event.getHand() == EquipmentSlot.OFF_HAND
                    ? player.getInventory().getItemInOffHand()
                    : player.getInventory().getItemInMainHand();
            if (containsTrialKit(handItem)) {
                held = handItem;
            }
        }
        if (!containsTrialKit(held)) {
            return;
        }
        Action action = event.getAction();
        if (action == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null
                && (event.getClickedBlock().getType() == Material.CAMPFIRE
                        || event.getClickedBlock().getType() == Material.SOUL_CAMPFIRE)) {
            event.setCancelled(true);
            notify(event.getPlayer());
            return;
        }
        if ((action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK)
                && isBlockedThrowableMaterial(held.getType().name())) {
            event.setCancelled(true);
            notify(event.getPlayer());
        }
    }

    /** プレイヤーが投げた trial 入りスプラッシュポーション等を発射時点で遮断する。 */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof ThrownPotion thrownPotion)
                || !containsTrialKit(thrownPotion.getItem())) {
            return;
        }
        event.setCancelled(true);
        if (event.getEntity().getShooter() instanceof Player player) {
            notify(player);
        }
    }

    // ------------------------------------------------------------------ 切断・死亡

    /**
     * 切断時（HIGHEST）: カーソル上の trial 品を自インベントリへ退避する。
     * 満杯時は非 trial 品1枠と交換し（破棄はしない）、地面経路への落下を防ぐ。
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        try {
            ItemStack cursor = player.getItemOnCursor();
            if (containsTrialKit(cursor)) {
                // 退避先が無い場合はカーソルのままにする（次ログイン時も残る）。
                stashCursorTrial(player, cursor);
            }
        } catch (RuntimeException ignored) {
            // 切断処理で例外を上げない。
        } finally {
            lastNotifyMs.remove(player.getUniqueId());
        }
    }

    private boolean stashCursorTrial(Player player, ItemStack cursor) {
        Map<Integer, ? extends ItemStack> leftover = player.getInventory().addItem(cursor);
        if (leftover == null || leftover.isEmpty()) {
            player.setItemOnCursor(null);
            return true;
        }
        ItemStack[] storage = player.getInventory().getStorageContents();
        for (int i = storage.length - 1; i >= 0; i--) {
            ItemStack slot = storage[i];
            if (slot != null && !slot.getType().isAir() && !containsTrialKit(slot)) {
                player.getInventory().setItem(i, cursor.clone());
                player.setItemOnCursor(slot);
                return true;
            }
        }
        return false;
    }

    /**
     * 死亡時（HIGH = DeathKeepListener の HIGHEST エスクローより前）:
     * {@code !keepInventory} のときに drops とカーソルから trial 品を全抽出して
     * {@code getItemsToKeep()} へ移す。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (event.getKeepInventory()) {
            return;
        }
        List<ItemStack> extracted = new ArrayList<>();
        var drops = event.getDrops();
        drops.removeIf(stack -> {
            if (containsTrialKit(stack)) {
                extracted.add(stack);
                return true;
            }
            return false;
        });
        try {
            ItemStack cursor = player.getItemOnCursor();
            if (containsTrialKit(cursor)) {
                extracted.add(cursor);
                player.setItemOnCursor(null);
            }
        } catch (RuntimeException ignored) {
            // カーソル取得失敗時も drops 分の抽出は維持する。
        }
        if (!extracted.isEmpty()) {
            event.getItemsToKeep().addAll(extracted);
        }
    }

    // ------------------------------------------------------------------ notify

    private void notify(Player player) {
        if (player == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastNotifyMs.get(player.getUniqueId());
        if (last != null && now - last < NOTIFY_COOLDOWN_MS) {
            return;
        }
        lastNotifyMs.put(player.getUniqueId(), now);
        player.sendMessage(MSG_BLOCKED);
    }

    private void notifyViewer(org.bukkit.inventory.InventoryView view) {
        if (view != null && view.getPlayer() instanceof Player player) {
            notify(player);
        }
    }
}
