package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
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

/** 27-slot GUI for permanent DeathKeep upgrades (/deathkeep upgrade). */
public final class DeathKeepUpgradeGui {
    public static final Component TITLE =
            Component.text("デスキープ強化", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int SIZE = 27;
    static final int SUMMARY_SLOT = 4;
    static final int DISCOUNT_SLOT = 11;
    static final int TTL_SLOT = 13;
    static final int FREE_SLOTS_SLOT = 15;
    static final int BACK_SLOT = 22;

    private final DeathKeepUpgradeStore upgradeStore;
    private final DeathKeepPricing pricing;
    private final EconomyClient economy;
    private final long baseTtlMs;
    private final NamespacedKey actionKey;
    private final NamespacedKey typeKey;

    public DeathKeepUpgradeGui(
            JavaPlugin plugin,
            DeathKeepUpgradeStore upgradeStore,
            DeathKeepPricing pricing,
            EconomyClient economy) {
        this.upgradeStore = upgradeStore;
        this.pricing = pricing;
        this.economy = economy;
        this.baseTtlMs = Math.max(60_000L, plugin.getConfig().getLong("deathkeep-ttl-ms", 172_800_000L));
        this.actionKey = new NamespacedKey(plugin, "dk_upgrade_action");
        this.typeKey = new NamespacedKey(plugin, "dk_upgrade_type");
    }

    public void open(Player player, boolean fromDeathKeepGui) {
        Holder holder = new Holder(player.getUniqueId(), fromDeathKeepGui);
        Inventory inv = Bukkit.createInventory(holder, SIZE, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player, Holder holder, Inventory inv) {
        fill(player, holder, inv);
    }

    private void fill(Player player, Holder holder, Inventory inv) {
        inv.clear();
        ItemStack filler = filler();
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, filler);
        }
        DeathKeepUpgradeProfile profile = upgradeStore.get(player.getUniqueId());
        DeathKeepUpgradeConfig config = upgradeStore.config();
        long balance = economy.balanceMinor(player.getUniqueId()).orElse(-1L);

        inv.setItem(SUMMARY_SLOT, summaryItem(profile, config, balance));
        inv.setItem(DISCOUNT_SLOT, upgradeItem(DeathKeepUpgradeType.DISCOUNT, profile, config, balance));
        inv.setItem(TTL_SLOT, upgradeItem(DeathKeepUpgradeType.TTL, profile, config, balance));
        inv.setItem(FREE_SLOTS_SLOT, upgradeItem(DeathKeepUpgradeType.FREE_SLOTS, profile, config, balance));
        inv.setItem(BACK_SLOT, backItem(holder.fromDeathKeepGui()));
    }

    private ItemStack summaryItem(
            DeathKeepUpgradeProfile profile, DeathKeepUpgradeConfig config, long balance) {
        List<Component> lore = new ArrayList<>();
        lore.add(line("現在の買い戻し料率: " + pricing.effectiveKeepRatePercentLabel(profile) + "%", NamedTextColor.GOLD));
        long baseHours = Math.max(1L, Math.round(config.effectiveTtlMs(baseTtlMs, profile.ttlLevel()) / 3_600_000.0d));
        lore.add(line("現在の保管期限ボーナス: +" + config.extraTtlHours(profile.ttlLevel()) + "時間 (標準 " + baseHours + "時間)", NamedTextColor.AQUA));
        lore.add(line("高額アイテム無料枠: 上位 " + config.freeSlotCount(profile.freeSlotsLevel()) + " 枠", NamedTextColor.GREEN));
        if (balance >= 0L) {
            lore.add(Component.empty());
            lore.add(line("所持金: " + pricing.formatMinor(balance) + " coin", NamedTextColor.WHITE));
        }
        return button(Material.BOOK, "info", null, "現在のデスキープ強化状況", NamedTextColor.YELLOW, lore, false);
    }

    private ItemStack upgradeItem(
            DeathKeepUpgradeType type,
            DeathKeepUpgradeProfile profile,
            DeathKeepUpgradeConfig config,
            long balance) {
        int lv = config.clampLevel(type, profile.level(type));
        int maxLv = config.maxLevel(type);
        boolean maxed = lv >= maxLv;
        long cost = maxed ? 0L : config.costForNextLevel(type, lv);
        boolean affordable = balance < 0L || balance >= cost;

        List<Component> lore = new ArrayList<>();
        lore.add(line(descriptionFor(type), NamedTextColor.GRAY));
        lore.add(Component.empty());
        lore.add(line("現在: " + formatEffect(type, lv, config), NamedTextColor.WHITE));
        if (maxed) {
            lore.add(line("最大レベル到達！", NamedTextColor.GREEN));
        } else {
            lore.add(line("次Lv: " + formatEffect(type, lv + 1, config), NamedTextColor.YELLOW));
            lore.add(Component.empty());
            lore.add(line("費用: " + pricing.formatMinor(cost) + " coin", NamedTextColor.GOLD));
            if (balance >= 0L) {
                lore.add(line("所持金: " + pricing.formatMinor(balance) + " coin", NamedTextColor.AQUA));
            }
            lore.add(affordable
                    ? line("クリックで強化する", NamedTextColor.GREEN)
                    : line("コインが足りません", NamedTextColor.RED));
        }
        Material mat = maxed ? Material.EMERALD_BLOCK : type.icon();
        NamedTextColor color = maxed ? NamedTextColor.GREEN : NamedTextColor.GOLD;
        String title = type.displayName() + " Lv." + lv + " / " + maxLv;
        return button(mat, "upgrade", type.name(), title, color, lore, maxed);
    }

    private String descriptionFor(DeathKeepUpgradeType type) {
        return switch (type) {
            case DISCOUNT -> "死亡時の買い戻し料率を永久に引き下げます";
            case TTL -> "死亡品 escrow の保管期限を永久に延長します";
            case FREE_SLOTS -> "選択した中で最も価値が高い上位N枠を無料回収にします";
        };
    }

    private String formatEffect(DeathKeepUpgradeType type, int lv, DeathKeepUpgradeConfig config) {
        return switch (type) {
            case DISCOUNT -> {
                double rate = config.effectiveKeepRate(pricing.keepRate(), lv);
                String pct = java.math.BigDecimal.valueOf(rate * 100.0d).stripTrailingZeros().toPlainString();
                yield "料率 " + pct + "%";
            }
            case TTL -> "+" + config.extraTtlHours(lv) + " 時間";
            case FREE_SLOTS -> "上位 " + config.freeSlotCount(lv) + " 枠無料";
        };
    }

    private ItemStack backItem(boolean fromDeathKeepGui) {
        String label = fromDeathKeepGui ? "買い戻し画面へ戻る" : "閉じる";
        return button(
                Material.ARROW,
                "back",
                null,
                label,
                NamedTextColor.AQUA,
                List.of(line(fromDeathKeepGui ? "クリックで買い戻し GUI へ戻ります" : "クリックで閉じます", NamedTextColor.GRAY)),
                false);
    }

    private ItemStack filler() {
        return button(Material.BLACK_STAINED_GLASS_PANE, "noop", null, " ", NamedTextColor.DARK_GRAY, List.of(), false);
    }

    private ItemStack button(
            Material material,
            String action,
            String typeName,
            String title,
            NamedTextColor color,
            List<Component> lore,
            boolean glint) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        if (lore != null && !lore.isEmpty()) {
            meta.lore(lore);
        }
        if (glint) {
            meta.setEnchantmentGlintOverride(true);
        }
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        if (typeName != null) {
            meta.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, typeName);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    public DeathKeepUpgradeType readType(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return DeathKeepUpgradeType.fromString(
                stack.getItemMeta().getPersistentDataContainer().get(typeKey, PersistentDataType.STRING));
    }

    static final class Holder implements InventoryHolder {
        private final java.util.UUID playerId;
        private final boolean fromDeathKeepGui;
        private Inventory inventory;

        Holder(java.util.UUID playerId, boolean fromDeathKeepGui) {
            this.playerId = playerId;
            this.fromDeathKeepGui = fromDeathKeepGui;
        }

        java.util.UUID playerId() {
            return playerId;
        }

        boolean fromDeathKeepGui() {
            return fromDeathKeepGui;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
