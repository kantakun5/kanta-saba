package dev.fugu.paper.protect;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.item.BossResidueCatalog;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.Container;
import org.bukkit.block.Crafter;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.BrewingStandFuelEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * B-251 ボス残滓（{@code fugu_bosslife} 名前空間）の中央ソウルバインドガード。
 *
 * <p>バニラ経路（ホッパー搬入・投げ捨て・作業台/金床/鍛冶/砥石・醸造・食べる/設置・拾得）を
 * 一括で遮断する。取引・売却・オークション等は各モジュール側で別途遮断する。</p>
 *
 * <p>保護判定は {@code fugu_bosslife} 名前空間のキーが 1 つでもあれば保護対象
 * （個別キー列挙にしない。バンドル/シュルカー等の入れ子容器も再帰走査する）。
 * 食べる遮断は生残滓（{@code residue_id}/{@code refined_id}）に限定する
 * （{@code boss_only} は道具など加工品にも付くため条件にしない）。
 * 右クリック（設置/投入）は未精錬の生残滓のみ遮断し、精錬残滓は料理/錬金ステーションへの
 * 投入を許可する（F4 P1。両キーを持つ不正アイテムも遮断）。精錬残滓もドロップ/ホッパー/加工/拾得の遮断は維持する。
 * 拾得は原則全員不可だが、死亡時フォールバックで地面に戻った残滓に付いた
 * {@code death_owner}（所有者 UUID）と拾得者が一致する場合のみ本人に許可する。</p>
 */
public final class BossSoulbindGuardListener implements Listener {
    static final String NAMESPACE = BossResidueCatalog.PDC_NAMESPACE;
    // P1-1: boss_only は加工品（道具）にも付くため生残滓判定には含めない。
    private static final Set<String> RAW_RESIDUE_KEYS =
            Set.of(BossResidueCatalog.PDC_RESIDUE_ID, BossResidueCatalog.PDC_REFINED_ID);
    private static final int MAX_CONTAINER_DEPTH = 3;
    private static final long NOTIFY_COOLDOWN_MS = 1_500L;

    /** PDC キー名: 死亡時フォールバック残滓の所有者（String = プレイヤー UUID）。付与は死亡保持側。 */
    static final String DEATH_OWNER_KEY_NAME = "death_owner";
    static final NamespacedKey DEATH_OWNER_KEY =
            Objects.requireNonNull(
                    NamespacedKey.fromString(NAMESPACE + ":" + DEATH_OWNER_KEY_NAME));

    private static final String MSG_DROP = "ボス残滓は捨てられません。";
    private static final String MSG_CRAFT = "ボス残滓は加工台では使用できません。";
    private static final String MSG_BREW = "ボス残滓は醸造に使用できません。";
    private static final String MSG_USE = "ボス残滓は使用できません。";
    private static final String MSG_PICKUP = "ボス残滓は拾えません。";

    private final Plugin plugin;
    private final Map<UUID, Long> lastNotifyMs = new ConcurrentHashMap<>();

    public BossSoulbindGuardListener(Plugin plugin) {
        this.plugin = plugin;
    }

    // ---------- 保護判定（共通ヘルパー） ----------

    /**
     * PDC に {@code fugu_bosslife} 名前空間のキーがあれば保護対象。null/air は対象外。
     * バンドル/シュルカー等の入れ子容器の中身も再帰走査する（深さ上限・循環防止つき）。
     */
    static boolean isProtected(ItemStack stack) {
        return isProtected(stack, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean isProtected(ItemStack stack, int depth, Set<ItemStack> visited) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        if (!visited.add(stack)) {
            return false;
        }
        if (hasDirectBossLifePdc(stack)) {
            return true;
        }
        if (depth >= MAX_CONTAINER_DEPTH) {
            return false;
        }
        for (ItemStack child : containerChildren(stack)) {
            if (isProtected(child, depth + 1, visited)) {
                return true;
            }
        }
        return false;
    }

    /** トップレベルの PDC のみに {@code fugu_bosslife} 名前空間のキーがあるか。 */
    static boolean hasDirectBossLifePdc(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null || meta.getPersistentDataContainer() == null) {
                return false;
            }
            var keys = meta.getPersistentDataContainer().getKeys();
            if (keys == null) {
                return false;
            }
            for (var key : keys) {
                if (key != null && NAMESPACE.equalsIgnoreCase(key.getNamespace())) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * バンドル/ブロック状態容器と Paper DataComponent 容器（{@code CONTAINER} /
     * {@code BUNDLE_CONTENTS}）の中身を返す。再帰走査は呼び出し側で深さ・循環を制御する。
     */
    private static List<ItemStack> containerChildren(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return List.of();
        }
        List<ItemStack> children = new ArrayList<>();
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                if (meta instanceof BundleMeta bundle) {
                    List<ItemStack> items = bundle.getItems();
                    if (items != null) {
                        children.addAll(items);
                    }
                }
                if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                    BlockState state = blockMeta.getBlockState();
                    if (state instanceof Container container
                            && container.getInventory() != null) {
                        Collections.addAll(children, container.getInventory().getContents());
                    } else if (state instanceof InventoryHolder holder
                            && holder.getInventory() != null) {
                        Collections.addAll(children, holder.getInventory().getContents());
                    }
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
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null && bundle.contents() != null) {
                    children.addAll(bundle.contents());
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        return children;
    }

    /**
     * 食べる遮断専用の生残滓判定。
     * {@code fugu_bosslife} かつ {@code residue_id}/{@code refined_id} の
     * いずれかを持つ場合のみ。{@code boss_only} のみの加工品（道具等）はここでは対象外。
     * 右クリック遮断は {@link #shouldBlockInteract(ItemStack)} を使い、精錬残滓を許可する。
     */
    static boolean isRawResidue(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null || meta.getPersistentDataContainer() == null) {
                return false;
            }
            var keys = meta.getPersistentDataContainer().getKeys();
            if (keys == null) {
                return false;
            }
            for (var key : keys) {
                if (key != null && isRawResidueKey(key.getNamespace(), key.getKey())) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * 右クリック（設置/ステーション投入）を遮断すべきか（F4 P1）。
     * 通常の未精錬生残滓は {@code residue_id} のみを持ち、精錬残滓は {@code refined_id} のみを
     * 持つため、{@code residue_id} の有無で判定する。精錬残滓（{@code refined_id} のみ）は
     * 料理器具・錬金炉への右クリック投入を許可し、両方を持つ不正アイテムは {@code residue_id} が
     * あるため生残滓扱いで遮断する。
     */
    static boolean shouldBlockInteract(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null || meta.getPersistentDataContainer() == null) {
                return false;
            }
            var keys = meta.getPersistentDataContainer().getKeys();
            if (keys == null) {
                return false;
            }
            List<String> fullKeys = new ArrayList<>(keys.size());
            for (var key : keys) {
                if (key != null) {
                    fullKeys.add(key.toString());
                }
            }
            return shouldBlockInteract(fullKeys);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * 純 Java 判定: {@code "namespace:key"} 形式のキー集合から未精錬生残滓か判定する。
     * 精錬残滓（{@code refined_id} のみ）は {@code residue_id} を持たないため許可され、
     * 両方を持つ不正アイテムは {@code residue_id} があるため遮断される。
     */
    static boolean shouldBlockInteract(Iterable<String> pdcKeys) {
        if (pdcKeys == null) {
            return false;
        }
        for (String fullKey : pdcKeys) {
            if (fullKey == null) {
                continue;
            }
            int sep = fullKey.indexOf(':');
            if (sep < 0 || !NAMESPACE.equalsIgnoreCase(fullKey.substring(0, sep))) {
                continue;
            }
            if (BossResidueCatalog.PDC_RESIDUE_ID.equals(fullKey.substring(sep + 1))) {
                return true;
            }
        }
        return false;
    }

    /**
     * トップレベル PDC の {@code fugu_bosslife:death_owner}（UUID 文字列）を返す。
     * キーなし・空白・型不一致・不正 UUID の場合は空（安全側に倒して全員不可にする）。
     */
    static Optional<UUID> deathOwner(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null || meta.getPersistentDataContainer() == null) {
                return Optional.empty();
            }
            String raw =
                    meta.getPersistentDataContainer()
                            .get(DEATH_OWNER_KEY, PersistentDataType.STRING);
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            try {
                return Optional.of(UUID.fromString(raw.trim()));
            } catch (IllegalArgumentException ex) {
                return Optional.empty();
            }
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * 拾得してよいか。保護対象でなければ通常どおり拾得可。
     * 保護対象は {@code death_owner} と拾得者 UUID が一致する場合のみ本人に許可する。
     */
    static boolean isPickupAllowed(ItemStack stack, UUID pickerId) {
        if (!isProtected(stack)) {
            return true;
        }
        if (pickerId == null) {
            return false;
        }
        return deathOwner(stack).filter(owner -> owner.equals(pickerId)).isPresent();
    }

    // isAir() は RegistryAccess を要求するため列挙比較で判定する（単体テストでも動く）。
    private static boolean isAir(Material type) {
        return type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR;
    }

    /** 純 Java 判定: 名前空間が保護対象か。 */
    static boolean containsProtectedNamespace(Iterable<String> namespaces) {
        if (namespaces == null) {
            return false;
        }
        for (String namespace : namespaces) {
            if (namespace != null && NAMESPACE.equalsIgnoreCase(namespace)) {
                return true;
            }
        }
        return false;
    }

    /** 純 Java 判定: 生残滓キーか。 */
    static boolean isRawResidueKey(String namespace, String key) {
        return namespace != null
                && key != null
                && NAMESPACE.equalsIgnoreCase(namespace)
                && RAW_RESIDUE_KEYS.contains(key);
    }

    static boolean anyProtected(ItemStack... stacks) {
        if (stacks == null) {
            return false;
        }
        return anyProtected(Arrays.asList(stacks));
    }

    static boolean anyProtected(Iterable<ItemStack> stacks) {
        if (stacks == null) {
            return false;
        }
        for (ItemStack stack : stacks) {
            if (isProtected(stack)) {
                return true;
            }
        }
        return false;
    }

    /** 結果アイテム自体が {@code fugu_bosslife} 加工品（例: {@code tool_id} 付き道具）か。 */
    static boolean isBossLifeResult(ItemStack result) {
        return hasDirectBossLifePdc(result);
    }

    /**
     * 作業台/金床/鍛冶/砥石の遮断判定（P1-2）。
     * 結果が bosslife 加工品なら正規レシピとして許可し、それ以外で素材側に
     * 保護アイテムがあれば（または結果自体が容器経由で保護対象なら）遮断する。
     */
    static boolean shouldBlockProcessing(ItemStack result, ItemStack... inputs) {
        return shouldBlockProcessing(result, inputs == null ? null : Arrays.asList(inputs));
    }

    static boolean shouldBlockProcessing(ItemStack result, Iterable<ItemStack> inputs) {
        if (isBossLifeResult(result)) {
            return false;
        }
        return anyProtected(inputs) || isProtected(result);
    }

    /**
     * 自動工作台（Crafter）の遮断判定。
     * 手動クラフトと同じく、結果が {@code fugu_bosslife} 加工品の正規レシピ
     * （砥石・補強。厳密検証は {@code fugu-crafting} 側の {@code HIGHEST} ハンドラが担当）は
     * 許可し、それ以外で格子（含む結果）へ保護アイテムがある場合は遮断する。
     */
    static boolean shouldBlockCrafter(ItemStack result, Iterable<ItemStack> contents) {
        return shouldBlockProcessing(result, contents);
    }

    // ---------- 遮断イベント ----------

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        if (isProtected(event.getItem())) {
            event.setCancelled(true);
        }
    }

    /** ホッパーが地面の残滓を吸い込む経路も塞ぐ（移動イベントの補完）。 */
    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryPickupItem(InventoryPickupItemEvent event) {
        if (event.getItem() != null && isProtected(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        ItemStack dropped =
                event.getItemDrop() == null ? null : event.getItemDrop().getItemStack();
        if (isProtected(dropped)) {
            event.setCancelled(true);
            notify(event.getPlayer(), MSG_DROP);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (shouldBlockProcessing(
                event.getInventory().getResult(), event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
            notifyViewer(event.getView(), MSG_CRAFT);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCraftItem(CraftItemEvent event) {
        // 道具側リスナーが結果スロットに差し替えた加工品も正規レシピとして許可する。
        if (isBossLifeResult(event.getCurrentItem())) {
            return;
        }
        if (shouldBlockProcessing(
                event.getInventory().getResult(), event.getInventory().getMatrix())) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
            if (event.getWhoClicked() instanceof Player player) {
                notify(player, MSG_CRAFT);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (event.getBlock() != null
                && event.getBlock().getState() instanceof Crafter crafter
                && crafter.getInventory() != null
                && shouldBlockCrafter(
                        event.getResult(), Arrays.asList(crafter.getInventory().getContents()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        var inv = event.getInventory();
        if (shouldBlockProcessing(
                event.getResult(), Arrays.asList(inv.getFirstItem(), inv.getSecondItem()))) {
            event.setResult(null);
            notifyViewer(event.getView(), MSG_CRAFT);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        if (shouldBlockProcessing(
                event.getResult(), event.getInventory().getContents())) {
            event.setResult(null);
            notifyViewer(event.getView(), MSG_CRAFT);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        var inv = event.getInventory();
        if (shouldBlockProcessing(
                event.getResult(), Arrays.asList(inv.getUpperItem(), inv.getLowerItem()))) {
            event.setResult(null);
            notifyViewer(event.getView(), MSG_CRAFT);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onFurnaceBurn(FurnaceBurnEvent event) {
        if (isProtected(event.getFuel())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onFurnaceSmelt(FurnaceSmeltEvent event) {
        if (isProtected(event.getSource())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onBrewingStandFuel(BrewingStandFuelEvent event) {
        if (isProtected(event.getFuel())) {
            event.setCancelled(true);
            if (event.getBlock() != null
                    && event.getBlock().getState() instanceof BrewingStand stand) {
                notifyViewers(stand.getInventory().getViewers(), MSG_BREW);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onBrew(BrewEvent event) {
        var contents = event.getContents();
        boolean protectedInvolved =
                (contents != null && anyProtected(contents.getContents()))
                        || anyProtected(event.getResults());
        if (protectedInvolved) {
            event.setCancelled(true);
            if (contents != null) {
                notifyViewers(contents.getViewers(), MSG_BREW);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onItemConsume(PlayerItemConsumeEvent event) {
        if (isRawResidue(event.getItem())) {
            event.setCancelled(true);
            notify(event.getPlayer(), MSG_USE);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        // F4 P1: 未精錬生残滓のみ遮断。精錬残滓の右クリック投入（料理/錬金）は許可する。
        if (shouldBlockInteract(event.getItem())) {
            event.setCancelled(true);
            notify(event.getPlayer(), MSG_USE);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityPickupItem(EntityPickupItemEvent event) {
        if (event.getItem() == null) {
            return;
        }
        ItemStack picked = event.getItem().getItemStack();
        if (!isProtected(picked)) {
            return;
        }
        // death_owner が拾得者本人なら許可（死亡時フォールバックで地面に戻った残滓の回収用）。
        // プレイヤー以外（ホッパー等）は所有者例外の対象にしない。
        UUID pickerId =
                event.getEntity() instanceof Player player ? player.getUniqueId() : null;
        if (!isPickupAllowed(picked, pickerId)) {
            event.setCancelled(true);
            if (event.getEntity() instanceof Player player) {
                notify(player, MSG_PICKUP);
            }
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        lastNotifyMs.remove(event.getPlayer().getUniqueId());
    }

    // ---------- 通知（ActionBar・節流つき） ----------

    private void notify(Player player, String message) {
        if (player == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastNotifyMs.get(player.getUniqueId());
        if (last != null && now - last < NOTIFY_COOLDOWN_MS) {
            return;
        }
        lastNotifyMs.put(player.getUniqueId(), now);
        try {
            ActionBarOutbox.show("FuguCore", player, Component.text(message, NamedTextColor.RED));
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.FINE, "soulbind guard notify failed", ex);
            }
        }
    }

    private void notifyViewer(InventoryView view, String message) {
        if (view == null) {
            return;
        }
        HumanEntity viewer = view.getPlayer();
        if (viewer instanceof Player player) {
            notify(player, message);
        }
    }

    private void notifyViewers(List<HumanEntity> viewers, String message) {
        if (viewers == null) {
            return;
        }
        for (HumanEntity viewer : viewers) {
            if (viewer instanceof Player player) {
                notify(player, message);
            }
        }
    }
}
