package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Escrow item picker GUI (I-023).
 *
 * <pre>
 * [ items 0-44 ]
 * help | location | selectAll | clear | PAY | spacer | later | spacer | abandon
 *  45      46          47        48     49     50       51      52       53
 * </pre>
 */
public final class DeathKeepGui {
    public static final Component TITLE =
            Component.text("死亡品の買い戻し", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int HELP_SLOT = 45;
    static final int LOCATION_SLOT = 46;
    static final int SELECT_ALL_SLOT = 47;
    static final int CLEAR_SLOT = 48;
    static final int PAY_SLOT = 49;
    static final int UPGRADE_SLOT = 50;
    static final int LATER_SLOT = 51;
    static final int CLOSE_SLOT = 53;
    static final int MAX_ITEMS = 45;

    static final int EMPTY_SIZE = 27;
    static final int EMPTY_INFO_SLOT = 11;
    static final int EMPTY_UPGRADE_SLOT = 15;
    static final int EMPTY_CLOSE_SLOT = 22;

    private final DeathKeepPricing pricing;
    private final EconomyClient economy;
    private final DeathKeepUpgradeStore upgradeStore;
    private final NamespacedKey slotKey;
    private final NamespacedKey actionKey;

    public DeathKeepGui(JavaPlugin plugin, DeathKeepPricing pricing, EconomyClient economy) {
        this(plugin, pricing, economy, null);
    }

    public DeathKeepGui(
            JavaPlugin plugin,
            DeathKeepPricing pricing,
            EconomyClient economy,
            DeathKeepUpgradeStore upgradeStore) {
        this.pricing = pricing;
        this.economy = economy;
        this.upgradeStore = upgradeStore;
        this.slotKey = new NamespacedKey(plugin, "deathkeep_slot");
        this.actionKey = new NamespacedKey(plugin, "deathkeep_action");
    }

    public void open(Player player, DeathEscrow escrow) {
        Holder holder = new Holder(escrow);
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, escrow, inv, false);
        player.openInventory(inv);
    }

    public void openEmpty(Player player) {
        EmptyHolder holder = new EmptyHolder(player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, EMPTY_SIZE, TITLE);
        holder.inventory = inv;
        fillEmpty(player, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player, DeathEscrow escrow, Inventory inv) {
        boolean confirmAbandon = inv.getHolder() instanceof Holder h && h.confirmAbandon();
        fill(player, escrow, inv, confirmAbandon);
    }

    private void fillEmpty(Player player, Inventory inv) {
        inv.clear();
        ItemStack filler = filler();
        for (int i = 0; i < EMPTY_SIZE; i++) {
            inv.setItem(i, filler);
        }
        DeathKeepUpgradeProfile profile =
                upgradeStore == null ? DeathKeepUpgradeProfile.EMPTY : upgradeStore.get(player.getUniqueId());
        DeathKeepUpgradeConfig config =
                upgradeStore == null ? DeathKeepUpgradeConfig.defaults() : upgradeStore.config();
        int freeSlots = config.freeSlotCount(profile.freeSlotsLevel());
        long balance = economy.balanceMinor(player.getUniqueId()).orElse(-1L);
        List<Component> infoLore = new ArrayList<>();
        infoLore.add(Component.text("死亡時に買い戻し対象のアイテムがある場合、ここに表示されます", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        infoLore.add(Component.empty());
        infoLore.add(Component.text("現在のデスキープ強化状況:", NamedTextColor.YELLOW)
                .decoration(TextDecoration.ITALIC, false));
        infoLore.add(Component.text(
                        "  買い戻し割引: Lv." + profile.discountLevel() + " (" + pricing.effectiveKeepRatePercentLabel(profile) + "%)",
                        NamedTextColor.GOLD)
                .decoration(TextDecoration.ITALIC, false));
        infoLore.add(Component.text(
                        "  保管期限延長: Lv." + profile.ttlLevel() + " (+" + config.extraTtlHours(profile.ttlLevel()) + "時間)",
                        NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        infoLore.add(Component.text(
                        "  高額無料枠: Lv." + profile.freeSlotsLevel() + " (上位 " + freeSlots + " 枠無料)",
                        NamedTextColor.GREEN)
                .decoration(TextDecoration.ITALIC, false));
        if (balance >= 0L) {
            infoLore.add(Component.empty());
            infoLore.add(Component.text("所持金: " + pricing.formatMinor(balance) + " coin", NamedTextColor.WHITE)
                    .decoration(TextDecoration.ITALIC, false));
        }
        inv.setItem(
                EMPTY_INFO_SLOT,
                actionItem(
                        Material.PAPER,
                        "info",
                        "未処理の死亡アイテムはありません",
                        NamedTextColor.WHITE,
                        infoLore));
        inv.setItem(EMPTY_UPGRADE_SLOT, upgradeButton(profile));
        inv.setItem(
                EMPTY_CLOSE_SLOT,
                actionItem(
                        Material.BARRIER,
                        "close_empty",
                        "閉じる",
                        NamedTextColor.RED,
                        List.of(Component.text("クリックで閉じます", NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false))));
    }

    private void fill(Player player, DeathEscrow escrow, Inventory inv, boolean confirmAbandon) {
        inv.clear();
        List<ItemStack> items = escrow.items();
        DeathKeepUpgradeProfile profile =
                upgradeStore == null ? DeathKeepUpgradeProfile.EMPTY : upgradeStore.get(player.getUniqueId());
        Set<Integer> selectedIndices = escrow.selectedIndicesSnapshot();
        Set<Integer> freeCovered = pricing.freeCoveredIndices(items, selectedIndices, profile);
        String keepPercent = pricing.effectiveKeepRatePercentLabel(profile);
        for (int i = 0; i < Math.min(MAX_ITEMS, items.size()); i++) {
            ItemStack stack = items.get(i);
            if (DeathKeepPricing.isEmpty(stack)) {
                continue;
            }
            ItemStack display = stack.clone();
            ItemMeta meta = display.getItemMeta();
            DeathKeepPricing.ItemQuote quote = pricing.quoteItem(display);
            long keepFee = pricing.keepFee(quote.totalMinor(), profile);
            boolean selected = escrow.isSelected(i);
            boolean isFree = selected && freeCovered.contains(i);
            List<Component> lore = new ArrayList<>();
            lore.add(Component.empty());
            if (selected) {
                lore.add(Component.text("✔ 買い戻す（選択中）", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .decoration(TextDecoration.ITALIC, false));
                lore.add(Component.text("クリックで解除", NamedTextColor.DARK_GREEN)
                        .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(Component.text("✗ 未選択 → 死亡地点へドロップ", NamedTextColor.RED)
                        .decoration(TextDecoration.ITALIC, false));
                lore.add(Component.text("クリックで買い戻しに入れる", NamedTextColor.YELLOW)
                        .decoration(TextDecoration.ITALIC, false));
            }
            lore.add(Component.empty());
            lore.add(Component.text("価値  " + pricing.formatMinor(quote.totalMinor()) + " coin", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            if (isFree) {
                lore.add(Component.text("料金  0 coin（無料キープ枠適用！）", NamedTextColor.GREEN)
                        .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(Component.text("料金  " + pricing.formatMinor(keepFee) + " coin（" + keepPercent + "%）", NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false));
            }
            BagSoftDep.appendKeepPreview(display, lore);
            meta.lore(lore);
            if (selected) {
                meta.setEnchantmentGlintOverride(true);
                Component name = meta.displayName();
                if (name == null) {
                    name = Component.translatable(display.getType().translationKey());
                }
                meta.displayName(
                        Component.text("✔ ", NamedTextColor.GREEN)
                                .decoration(TextDecoration.ITALIC, false)
                                .append(name.colorIfAbsent(NamedTextColor.WHITE)
                                        .decoration(TextDecoration.ITALIC, false)));
            }
            meta.getPersistentDataContainer().set(slotKey, PersistentDataType.INTEGER, i);
            display.setItemMeta(meta);
            inv.setItem(i, display);
        }

        DeathKeepPricing.SelectionQuote total = pricing.quoteSelection(escrow.selectedItems(), profile);
        long balance = economy.balanceMinor(player.getUniqueId()).orElse(-1L);
        boolean canAfford = total.allCoveredByFreeSlots() || balance < 0L || balance >= total.totalMinor();
        int remainingHours = remainingHours(escrow);

        inv.setItem(HELP_SLOT, helpItem(remainingHours, profile));
        inv.setItem(LOCATION_SLOT, locationItem(escrow));
        inv.setItem(
                SELECT_ALL_SLOT,
                actionItem(
                        Material.LIME_DYE,
                        "select_all",
                        "全部選ぶ",
                        NamedTextColor.GREEN,
                        List.of(
                                Component.text("全アイテムを買い戻し対象にします", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false))));
        inv.setItem(
                CLEAR_SLOT,
                actionItem(
                        Material.GRAY_DYE,
                        "clear",
                        "選び直し",
                        NamedTextColor.GRAY,
                        List.of(
                                Component.text("選択をすべて解除します", NamedTextColor.DARK_GRAY)
                                        .decoration(TextDecoration.ITALIC, false))));
        inv.setItem(PAY_SLOT, payItem(total, balance, canAfford));
        inv.setItem(UPGRADE_SLOT, upgradeButton(profile));
        inv.setItem(
                LATER_SLOT,
                actionItem(
                        Material.CLOCK,
                        "later",
                        "あとで（閉じる）",
                        NamedTextColor.AQUA,
                        List.of(
                                Component.text("アイテムは保管したまま閉じます", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text("/deathkeep でまた開けます", NamedTextColor.DARK_AQUA)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text("残り約 " + remainingHours + " 時間", NamedTextColor.YELLOW)
                                        .decoration(TextDecoration.ITALIC, false))));
        inv.setItem(52, filler());
        if (confirmAbandon) {
            inv.setItem(
                    CLOSE_SLOT,
                    actionItem(
                            Material.RED_WOOL,
                            "close_confirm",
                            "本当に全部ドロップする？（もう一度クリック）",
                            NamedTextColor.RED,
                            List.of(
                                    Component.text("もう一度クリックすると全アイテムを", NamedTextColor.RED)
                                            .decoration(TextDecoration.ITALIC, false),
                                    Component.text("死亡地点へドロップして終了します（取消不可）", NamedTextColor.DARK_RED)
                                            .decoration(TextDecoration.ITALIC, false),
                                    Component.text("別のボタンをクリックするとキャンセル", NamedTextColor.GRAY)
                                            .decoration(TextDecoration.ITALIC, false))));
        } else {
            inv.setItem(
                    CLOSE_SLOT,
                    actionItem(
                            Material.BARRIER,
                            "close",
                            "あきらめる（全部ドロップ）",
                            NamedTextColor.RED,
                            List.of(
                                    Component.text("選択していない分も含め、", NamedTextColor.GRAY)
                                            .decoration(TextDecoration.ITALIC, false),
                                    Component.text("全アイテムを死亡地点へドロップします", NamedTextColor.RED)
                                            .decoration(TextDecoration.ITALIC, false),
                                    Component.text("この操作は取り消せません（2段階確認）", NamedTextColor.DARK_RED)
                                            .decoration(TextDecoration.ITALIC, false))));
        }
    }

    private ItemStack helpItem(int remainingHours, DeathKeepUpgradeProfile profile) {
        int freeSlots = upgradeStore == null ? 0 : upgradeStore.config().freeSlotCount(profile.freeSlotsLevel());
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("① 取り戻したいアイテムをクリック", NamedTextColor.WHITE)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("② 緑のボタンで支払う", NamedTextColor.WHITE)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("③ 選ばなかったものは死亡地点へ", NamedTextColor.WHITE)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.empty());
        lore.add(Component.text("料金 = 価値の " + pricing.effectiveKeepRatePercentLabel(profile) + "%", NamedTextColor.GOLD)
                .decoration(TextDecoration.ITALIC, false));
        if (freeSlots > 0) {
            lore.add(Component.text("高額無料キープ枠: 上位 " + freeSlots + " 枠", NamedTextColor.GREEN)
                    .decoration(TextDecoration.ITALIC, false));
        }
        lore.add(Component.text("保管期限 残り約 " + remainingHours + " 時間", NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("期限切れ・次の死亡で地面へ出ます", NamedTextColor.DARK_GRAY)
                .decoration(TextDecoration.ITALIC, false));
        return actionItem(Material.BOOK, "info", "使い方", NamedTextColor.YELLOW, lore);
    }

    private ItemStack upgradeButton(DeathKeepUpgradeProfile profile) {
        int freeSlots = upgradeStore == null ? 0 : upgradeStore.config().freeSlotCount(profile.freeSlotsLevel());
        List<Component> lore = List.of(
                Component.text("買い戻し割引: Lv." + profile.discountLevel() + " (" + pricing.effectiveKeepRatePercentLabel(profile) + "%)", NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("保管期限延長: Lv." + profile.ttlLevel(), NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("高額無料枠: Lv." + profile.freeSlotsLevel() + " (" + freeSlots + "枠)", NamedTextColor.GREEN)
                        .decoration(TextDecoration.ITALIC, false),
                Component.empty(),
                Component.text("クリックでデスキープ強化を開く", NamedTextColor.LIGHT_PURPLE)
                        .decoration(TextDecoration.ITALIC, false));
        return actionItem(Material.ANVIL, "upgrade", "デスキープ強化", NamedTextColor.LIGHT_PURPLE, lore);
    }

    private ItemStack locationItem(DeathEscrow escrow) {
        String display = escrow.worldName();
        org.bukkit.World world = Bukkit.getWorld(escrow.worldName());
        if (world != null) {
            display = DeathCoordMessages.worldDisplayName(world);
        }
        String line = DeathCoordMessages.formatLine(display, escrow.x(), escrow.y(), escrow.z());
        return actionItem(
                Material.COMPASS,
                "info",
                "死亡地点",
                NamedTextColor.AQUA,
                List.of(
                        Component.text(line, NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false),
                        Component.text("/deathcoords で直近5件を表示", NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
    }

    private ItemStack payItem(DeathKeepPricing.SelectionQuote total, long balance, boolean canAfford) {
        if (total.itemCount() <= 0) {
            return actionItem(
                    Material.GRAY_CONCRETE,
                    "pay",
                    "まだ何も選んでいません",
                    NamedTextColor.DARK_GRAY,
                    List.of(
                            Component.text("取り戻したいアイテムをクリックしてから", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("もう一度ここを押してください", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
        }
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text(
                        "選択 " + total.itemCount() + " 個  →  "
                                + pricing.formatMinor(total.totalMinor())
                                + " coin",
                        NamedTextColor.WHITE)
                .decoration(TextDecoration.ITALIC, false));
        if (total.freeCoveredCount() > 0) {
            lore.add(Component.text("無料キープ枠  " + total.freeCoveredCount() + " 個適用", NamedTextColor.GREEN)
                    .decoration(TextDecoration.ITALIC, false));
        }
        if (balance >= 0L) {
            lore.add(Component.text("所持金  " + pricing.formatMinor(balance) + " coin", NamedTextColor.AQUA)
                    .decoration(TextDecoration.ITALIC, false));
        }
        if (total.allCoveredByFreeSlots() && total.totalMinor() == 0L) {
            lore.add(Component.empty());
            lore.add(Component.text("クリックで無料回収してインベントリへ戻す", NamedTextColor.GREEN)
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("選ばなかったものは死亡地点へドロップ", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            return actionItem(Material.EMERALD_BLOCK, "pay", "無料で取り戻す（0 coin）", NamedTextColor.GREEN, lore);
        }
        if (!canAfford) {
            lore.add(Component.empty());
            lore.add(Component.text("所持金が足りません", NamedTextColor.RED, TextDecoration.BOLD)
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("選択を減らすか、コインを稼いでください", NamedTextColor.DARK_RED)
                    .decoration(TextDecoration.ITALIC, false));
            return actionItem(Material.RED_CONCRETE, "pay", "支払えない（残高不足）", NamedTextColor.RED, lore);
        }
        lore.add(Component.empty());
        lore.add(Component.text("クリックで支払ってインベントリへ戻す", NamedTextColor.GREEN)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("選ばなかったものは死亡地点へドロップ", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        return actionItem(Material.EMERALD_BLOCK, "pay", "支払って取り戻す", NamedTextColor.GREEN, lore);
    }

    private static int remainingHours(DeathEscrow escrow) {
        long left = Math.max(0L, escrow.expiresAtMs() - System.currentTimeMillis());
        return (int) Math.max(1L, TimeUnit.MILLISECONDS.toHours(left + 3_599_999L));
    }

    private ItemStack filler() {
        ItemStack stack = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "noop");
        stack.setItemMeta(meta);
        return stack;
    }

    public Integer readSlot(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(slotKey, PersistentDataType.INTEGER);
    }

    public String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    private ItemStack actionItem(
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    static final class Holder implements InventoryHolder {
        private final DeathEscrow escrow;
        private Inventory inventory;
        private boolean confirmAbandon;

        Holder(DeathEscrow escrow) {
            this.escrow = escrow;
        }

        DeathEscrow escrow() {
            return escrow;
        }

        boolean confirmAbandon() {
            return confirmAbandon;
        }

        void setConfirmAbandon(boolean confirmAbandon) {
            this.confirmAbandon = confirmAbandon;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    static final class EmptyHolder implements InventoryHolder {
        private final java.util.UUID playerId;
        private Inventory inventory;

        EmptyHolder(java.util.UUID playerId) {
            this.playerId = playerId;
        }

        java.util.UUID playerId() {
            return playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
