package dev.fugu.playerux;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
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
    static final int LATER_SLOT = 51;
    static final int CLOSE_SLOT = 53;
    static final int MAX_ITEMS = 45;

    private final DeathKeepPricing pricing;
    private final EconomyClient economy;
    private final NamespacedKey slotKey;
    private final NamespacedKey actionKey;

    public DeathKeepGui(JavaPlugin plugin, DeathKeepPricing pricing, EconomyClient economy) {
        this.pricing = pricing;
        this.economy = economy;
        this.slotKey = new NamespacedKey(plugin, "deathkeep_slot");
        this.actionKey = new NamespacedKey(plugin, "deathkeep_action");
    }

    public void open(Player player, DeathEscrow escrow) {
        open(player, escrow, false);
    }

    /**
     * Opens the escrow view. When {@code writeBlocked} is set (incomplete ledger load, B-271
     * UX04) the view is read-only: items are displayed but every operation is refused by the
     * click listener/service/store, and the pay button says so explicitly.
     */
    public void open(Player player, DeathEscrow escrow, boolean writeBlocked) {
        open(player, escrow, writeBlocked, DeathKeepService.BLOCKED_MESSAGE);
    }

    /**
     * Read-only variant with an explicit refusal reason (incomplete load vs held vs ops-degraded,
     * B-271 §8.5): the pay button shows why operations are unavailable while the view itself
     * stays display-only.
     */
    public void open(Player player, DeathEscrow escrow, boolean writeBlocked, String blockedMessage) {
        Holder holder = new Holder(escrow);
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, escrow, inv, writeBlocked, blockedMessage);
        player.openInventory(inv);
    }

    public void refresh(Player player, DeathEscrow escrow, Inventory inv) {
        refresh(player, escrow, inv, false);
    }

    public void refresh(Player player, DeathEscrow escrow, Inventory inv, boolean writeBlocked) {
        fill(player, escrow, inv, writeBlocked, DeathKeepService.BLOCKED_MESSAGE);
    }

    private void fill(
            Player player, DeathEscrow escrow, Inventory inv, boolean writeBlocked, String blockedMessage) {
        inv.clear();
        List<ItemStack> items = escrow.items();
        for (int i = 0; i < Math.min(MAX_ITEMS, items.size()); i++) {
            ItemStack stack = items.get(i);
            if (DeathKeepPricing.isEmpty(stack)) {
                continue;
            }
            ItemStack display = stack.clone();
            ItemMeta meta = display.getItemMeta();
            if (meta == null) {
                continue;
            }
            DeathKeepPricing.ItemQuote quote = pricing.quoteItem(display);
            long keepFee = pricing.keepFee(quote.totalMinor());
            String keepPercent = pricing.keepRatePercentLabel();
            boolean selected = escrow.isSelected(i);
            List<Component> existingLore =
                    meta.hasLore() && meta.lore() != null ? meta.lore() : List.of();
            List<Component> lore =
                    buildDisplayLore(
                            existingLore,
                            resolveEffectiveEnchants(meta),
                            selected,
                            pricing.formatMinor(quote.totalMinor()),
                            pricing.formatMinor(keepFee),
                            keepPercent,
                            writeBlocked);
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

        DeathKeepPricing.SelectionQuote total = pricing.quoteSelection(escrow.selectedItems());
        long balance = economy.balanceMinor(player.getUniqueId()).orElse(-1L);
        boolean canAfford = balance < 0L || balance >= total.totalMinor();
        int remainingHours = remainingHours(escrow);

        inv.setItem(HELP_SLOT, helpItem(remainingHours));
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
        inv.setItem(PAY_SLOT, payItem(total, balance, canAfford, writeBlocked, blockedMessage));
        inv.setItem(50, filler());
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
                                Component.text("この操作は取り消せません", NamedTextColor.DARK_RED)
                                        .decoration(TextDecoration.ITALIC, false))));
    }

    private ItemStack helpItem(int remainingHours) {
        return actionItem(
                Material.BOOK,
                "info",
                "使い方",
                NamedTextColor.YELLOW,
                List.of(
                        Component.text("① 取り戻したいアイテムをクリック", NamedTextColor.WHITE)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text("② 緑のボタンで支払う", NamedTextColor.WHITE)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text("③ 選ばなかったものは死亡地点へ", NamedTextColor.WHITE)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.empty(),
                        Component.text("料金 = 価値の " + pricing.keepRatePercentLabel() + "%", NamedTextColor.GOLD)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text("保管期限 残り約 " + remainingHours + " 時間", NamedTextColor.AQUA)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text("期限切れ・次の死亡で地面へ出ます", NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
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

    private ItemStack payItem(
            DeathKeepPricing.SelectionQuote total,
            long balance,
            boolean canAfford,
            boolean writeBlocked,
            String blockedMessage) {
        if (writeBlocked) {
            return actionItem(
                    Material.BARRIER,
                    "pay",
                    "操作できません（読込不完全）",
                    NamedTextColor.RED,
                    List.of(
                            Component.text(
                                            blockedMessage != null
                                                    ? blockedMessage
                                                    : DeathKeepService.BLOCKED_MESSAGE,
                                            NamedTextColor.RED)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("支払い・受け取り・ドロップはできません", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("この画面は表示のみ可能です", NamedTextColor.DARK_GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
        }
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
        if (balance >= 0L) {
            lore.add(Component.text("所持金  " + pricing.formatMinor(balance) + " coin", NamedTextColor.AQUA)
                    .decoration(TextDecoration.ITALIC, false));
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

    static Map<String, Integer> resolveEffectiveEnchants(ItemMeta meta) {
        if (meta == null) {
            return Map.of();
        }
        Map<String, Integer> base = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> entry : meta.getEnchants().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey().getKey().getKey());
                if (key != null) {
                    base.merge(key, entry.getValue(), Math::max);
                }
            }
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> entry : storage.getStoredEnchants().entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey().getKey().getKey());
                    if (key != null) {
                        base.merge(key, entry.getValue(), Math::max);
                    }
                }
            }
        }
        return resolveEffectiveEnchants(base, meta.getPersistentDataContainer());
    }

    static Map<String, Integer> resolveEffectiveEnchants(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> perEnchant = DeathKeepPricing.extractPerEnchantTrueLevels(pdc);
        String legacyKey = DeathKeepPricing.extractLegacyTrueKey(pdc);
        Integer legacyLevel = DeathKeepPricing.extractLegacyTrueLevel(pdc);
        Map<String, Integer> resolved =
                new LinkedHashMap<>(
                        EnchantBridgeContract.resolveEffectiveEnchants(
                                baseEnchants, perEnchant, legacyKey, legacyLevel));
        if (legacyLevel != null
                && legacyLevel > 0
                && EnchantBridgeContract.normalizeEnchantKey(legacyKey) == null
                && resolved.size() == 1) {
            String onlyKey = resolved.keySet().iterator().next();
            resolved.merge(onlyKey, legacyLevel, Math::max);
        }
        return resolved;
    }

    static List<Component> buildDisplayLore(
            List<Component> existingLore,
            Map<String, Integer> effectiveEnchants,
            boolean selected,
            String valueFormatted,
            String feeFormatted,
            String keepPercentLabel) {
        return buildDisplayLore(
                existingLore,
                effectiveEnchants,
                selected,
                valueFormatted,
                feeFormatted,
                keepPercentLabel,
                false);
    }

    static List<Component> buildDisplayLore(
            List<Component> existingLore,
            Map<String, Integer> effectiveEnchants,
            boolean selected,
            String valueFormatted,
            String feeFormatted,
            String keepPercentLabel,
            boolean writeBlocked) {
        List<Component> lore = new ArrayList<>();
        boolean hasBridgeLore = false;
        if (existingLore != null && !existingLore.isEmpty()) {
            for (Component line : existingLore) {
                if (line == null) {
                    continue;
                }
                lore.add(line);
                if (EnchantBridgeContract.isBridgeLoreInsertion(line.insertion())) {
                    hasBridgeLore = true;
                } else {
                    String plain = PlainTextComponentSerializer.plainText().serialize(line);
                    if (EnchantBridgeContract.isLegacyBridgeHeader(plain)) {
                        hasBridgeLore = true;
                    }
                }
            }
            lore.add(Component.text("──────────", NamedTextColor.DARK_GRAY)
                    .decoration(TextDecoration.ITALIC, false));
        } else {
            lore.add(Component.empty());
        }
        Map<String, Integer> normalized =
                EnchantBridgeContract.resolveEffectiveEnchants(effectiveEnchants, null, null, null);
        if (!hasBridgeLore && !normalized.isEmpty()) {
            for (Map.Entry<String, Integer> entry : normalized.entrySet()) {
                String key = entry.getKey();
                Integer lv = entry.getValue();
                if (key == null || lv == null || lv <= 0) {
                    continue;
                }
                if (EnchantBridgeContract.BINDING_CURSE_KEY.equals(key)
                        || EnchantBridgeContract.VANISHING_CURSE_KEY.equals(key)) {
                    continue;
                }
                NamedTextColor color = lv > 255 ? NamedTextColor.GOLD : NamedTextColor.AQUA;
                lore.add(Component.text(
                                EnchantBridgeContract.formatDisplayNameJa(key) + " Lv" + lv, color)
                        .decoration(TextDecoration.ITALIC, false));
            }
        }
        if (EnchantBridgeContract.hasCurse(normalized, EnchantBridgeContract.BINDING_CURSE_KEY)) {
            int lv = normalized.getOrDefault(EnchantBridgeContract.BINDING_CURSE_KEY, 1);
            lore.add(Component.text(
                            "⚠ 呪い: "
                                    + EnchantBridgeContract.formatDisplayNameJa(
                                            EnchantBridgeContract.BINDING_CURSE_KEY)
                                    + " Lv"
                                    + lv,
                            NamedTextColor.RED,
                            TextDecoration.BOLD)
                    .decoration(TextDecoration.ITALIC, false));
        }
        if (EnchantBridgeContract.hasCurse(normalized, EnchantBridgeContract.VANISHING_CURSE_KEY)) {
            int lv = normalized.getOrDefault(EnchantBridgeContract.VANISHING_CURSE_KEY, 1);
            lore.add(Component.text(
                            "⚠ 呪い: "
                                    + EnchantBridgeContract.formatDisplayNameJa(
                                            EnchantBridgeContract.VANISHING_CURSE_KEY)
                                    + " Lv"
                                    + lv,
                            NamedTextColor.RED,
                            TextDecoration.BOLD)
                    .decoration(TextDecoration.ITALIC, false));
        }
        if (writeBlocked) {
            lore.add(Component.text("読込不完全のため操作できません（表示のみ）", NamedTextColor.RED, TextDecoration.BOLD)
                    .decoration(TextDecoration.ITALIC, false));
        } else if (selected) {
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
        lore.add(Component.text("価値  " + valueFormatted + " coin", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text(
                        "料金  " + feeFormatted + " coin（" + keepPercentLabel + "%）", NamedTextColor.GOLD)
                .decoration(TextDecoration.ITALIC, false));
        return lore;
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

        Holder(DeathEscrow escrow) {
            this.escrow = escrow;
        }

        DeathEscrow escrow() {
            return escrow;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
