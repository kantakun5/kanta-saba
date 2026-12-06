package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 27-slot GUI for per-pet PDC permanent upgrades. */
public final class PetUpgradeGui {
    static final int SIZE = 27;
    static final int SUMMARY_SLOT = 4;
    static final int ATTACK_SLOT = 10;
    static final int HEALTH_SLOT = 11;
    static final int DEFENSE_SLOT = 12;
    static final int SPEED_SLOT = 14;
    static final int REGEN_SLOT = 15;
    static final int PICKUP_SLOT = 16;
    static final int BACK_SLOT = 22;

    private final JavaPlugin plugin;
    private final PetUpgradeStore upgradeStore;
    private final EconomyClient economy;
    private final PetGearGui gearGui;
    private final NamespacedKey actionKey;
    private final NamespacedKey typeKey;

    public PetUpgradeGui(
            JavaPlugin plugin,
            PetUpgradeStore upgradeStore,
            EconomyClient economy,
            PetGearGui gearGui) {
        this.plugin = plugin;
        this.upgradeStore = upgradeStore;
        this.economy = economy;
        this.gearGui = gearGui;
        this.actionKey = new NamespacedKey(plugin, "pet_upg_action");
        this.typeKey = new NamespacedKey(plugin, "pet_upg_type");
    }

    public void open(Player player, Entity pet, boolean openedFromGearGui) {
        if (pet instanceof LivingEntity living) {
            upgradeStore.applyAttributes(living);
        }
        Holder holder = new Holder(pet.getUniqueId(), player.getUniqueId(), openedFromGearGui);
        Inventory inv = Bukkit.createInventory(holder, SIZE, title(pet));
        holder.inventory = inv;
        fill(player, pet, holder, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player, Entity pet, Inventory inv) {
        if (inv.getHolder() instanceof Holder holder) {
            fill(player, pet, holder, inv);
        }
    }

    private Component title(Entity pet) {
        Component name = pet.customName();
        if (name == null) {
            name = Component.translatable(pet.getType().translationKey());
        }
        return Component.text("ペット強化 — ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(name.color(NamedTextColor.GOLD)
                        .decoration(TextDecoration.BOLD, true)
                        .decoration(TextDecoration.ITALIC, false));
    }

    private void fill(Player player, Entity pet, Holder holder, Inventory inv) {
        inv.clear();
        ItemStack filler = filler();
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, filler);
        }
        long balance = economy.balanceMinor(player.getUniqueId()).orElse(-1L);
        inv.setItem(SUMMARY_SLOT, summaryItem(pet, balance));
        inv.setItem(ATTACK_SLOT, upgradeButton(pet, PetUpgradeType.ATTACK, balance));
        inv.setItem(HEALTH_SLOT, upgradeButton(pet, PetUpgradeType.HEALTH, balance));
        inv.setItem(DEFENSE_SLOT, upgradeButton(pet, PetUpgradeType.DEFENSE, balance));
        inv.setItem(SPEED_SLOT, upgradeButton(pet, PetUpgradeType.SPEED, balance));
        inv.setItem(REGEN_SLOT, upgradeButton(pet, PetUpgradeType.REGEN, balance));
        inv.setItem(PICKUP_SLOT, upgradeButton(pet, PetUpgradeType.PICKUP, balance));
        inv.setItem(BACK_SLOT, backItem(holder.openedFromGearGui()));
    }

    private ItemStack summaryItem(Entity pet, long balance) {
        List<Component> lore = new ArrayList<>();
        for (String line : upgradeStore.summaryLines(pet)) {
            lore.add(line(line, NamedTextColor.WHITE));
        }
        if (balance >= 0L) {
            lore.add(Component.empty());
            lore.add(line("所持金: " + CoinText.format(plugin, balance) + " coin", NamedTextColor.AQUA));
        }
        return button(Material.PAPER, "info", null, "ペットの現在ステータス", NamedTextColor.YELLOW, lore, false);
    }

    private ItemStack upgradeButton(Entity pet, PetUpgradeType type, long balance) {
        PetUpgradeConfig config = upgradeStore.config();
        int lv = upgradeStore.level(pet, type);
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
            lore.add(line("費用: " + CoinText.format(plugin, cost) + " coin", NamedTextColor.GOLD));
            if (balance >= 0L) {
                lore.add(line("所持金: " + CoinText.format(plugin, balance) + " coin", NamedTextColor.AQUA));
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

    private static String descriptionFor(PetUpgradeType type) {
        return switch (type) {
            case ATTACK -> "ペットの近接攻撃ダメージを上げます";
            case HEALTH -> "最大体力を上げ、強化時に全回復します";
            case DEFENSE -> "ペットが受けるダメージを割合軽減します";
            case SPEED -> "ペットの移動速度を上げます";
            case REGEN -> "2 秒ごとにペットの体力を自動回復します";
            case PICKUP -> "周囲のドロップアイテムを自動でオーナーへ届けます";
        };
    }

    private static String formatEffect(PetUpgradeType type, int lv, PetUpgradeConfig config) {
        return switch (type) {
            case ATTACK -> "攻撃力 +" + PetNumbers.format(config.attackBonus(lv));
            case HEALTH -> "最大HP +" + PetNumbers.format(config.healthBonus(lv));
            case DEFENSE -> "被ダメ -" + PetNumbers.format(config.defenseReductionPercent(lv)) + "%";
            case SPEED -> "移動速度 +" + PetNumbers.format(config.speedScalar(lv) * 100.0d) + "%";
            case REGEN -> "回復 +" + PetNumbers.format(config.regenPerCycle(lv)) + " HP / 2秒";
            case PICKUP -> lv <= 0 ? "未解放" : "半径 " + PetNumbers.format(config.pickupRadius(lv)) + "m";
        };
    }

    private ItemStack backItem(boolean openedFromGearGui) {
        String title = gearGui != null ? "装備画面へ戻る" : "閉じる";
        String hint = openedFromGearGui || gearGui != null ? "クリックでペット装備画面へ移動します" : "クリックで閉じます";
        return button(Material.ARROW, "back", null, title, NamedTextColor.AQUA, List.of(line(hint, NamedTextColor.GRAY)), false);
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

    public PetUpgradeType readType(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return PetUpgradeType.fromString(
                stack.getItemMeta().getPersistentDataContainer().get(typeKey, PersistentDataType.STRING));
    }

    static final class Holder implements InventoryHolder {
        private final UUID petId;
        private final UUID playerId;
        private final boolean openedFromGearGui;
        private Inventory inventory;

        Holder(UUID petId, UUID playerId, boolean openedFromGearGui) {
            this.petId = petId;
            this.playerId = playerId;
            this.openedFromGearGui = openedFromGearGui;
        }

        UUID petId() {
            return petId;
        }

        UUID playerId() {
            return playerId;
        }

        boolean openedFromGearGui() {
            return openedFromGearGui;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
