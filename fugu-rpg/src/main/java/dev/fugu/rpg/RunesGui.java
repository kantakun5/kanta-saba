package dev.fugu.rpg;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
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
import org.bukkit.plugin.java.JavaPlugin;

public final class RunesGui {
    public static final Component TITLE =
            Component.text("攻撃ルーン", NamedTextColor.RED).decoration(TextDecoration.BOLD, true);

    static final String CLOSE = "close";
    static final String UNLOCK_PREFIX = "unlock:";

    private final JavaPlugin plugin;
    private final LifetimeXpStore xpStore;
    private final SkillPointService skillPoints;
    private final AttackTreeService attackTree;
    private final AttackReachService attackReach;
    private final AttackDirectionalReach directionalReach;
    private final BooleanSupplier delegatedSupplier;
    private final NamespacedKey actionKey;

    public RunesGui(
            JavaPlugin plugin,
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            AttackReachService attackReach,
            AttackDirectionalReach directionalReach) {
        this(
                plugin,
                xpStore,
                skillPoints,
                attackTree,
                attackReach,
                directionalReach,
                () -> false);
    }

    public RunesGui(
            JavaPlugin plugin,
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            AttackReachService attackReach,
            AttackDirectionalReach directionalReach,
            BooleanSupplier delegatedSupplier) {
        this.plugin = plugin;
        this.xpStore = xpStore;
        this.skillPoints = skillPoints;
        this.attackTree = attackTree;
        this.attackReach = attackReach;
        this.directionalReach = directionalReach;
        this.delegatedSupplier = delegatedSupplier == null ? () -> false : delegatedSupplier;
        this.actionKey =
                plugin != null
                        ? new NamespacedKey(plugin, "runes_menu")
                        : new NamespacedKey("fugurpg", "runes_menu");
    }

    public boolean isDelegated() {
        return delegatedSupplier.getAsBoolean();
    }

    boolean redirectIfDelegated(Player player) {
        if (!delegatedSupplier.getAsBoolean()) {
            return false;
        }
        if (player != null) {
            player.closeInventory();
            player.performCommand("passives");
        }
        return true;
    }

    public void open(Player player) {
        if (redirectIfDelegated(player)) {
            return;
        }
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder)) {
            return;
        }
        fill(player, player.getOpenInventory().getTopInventory());
    }

    void fill(Player player, Inventory inv) {
        ItemStack filler = RpgGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        Set<String> have = attackTree.unlocked(player.getUniqueId());
        int spent = attackTree.spentSp(player.getUniqueId());
        int earned = skillPoints.totalSpEarned(player.getUniqueId());
        int avail = Math.max(0, earned - spent);
        double bonus = attackReach.currentBonus(player);
        double forward = directionalReach.forwardExtra(have);
        inv.setItem(
                AttackTreeGuiLayout.INFO,
                RpgGuiItems.button(
                        actionKey,
                        Material.EXPERIENCE_BOTTLE,
                        "noop",
                        "進捗",
                        NamedTextColor.YELLOW,
                        List.of(
                                "生涯XP " + xpStore.get(player.getUniqueId()),
                                "SP 残 " + avail + " / 獲得 " + earned + " / 使用 " + spent,
                                String.format(java.util.Locale.ROOT, "リーチ +%.2f blk", bonus)
                                        + (forward > 0
                                                ? String.format(
                                                        java.util.Locale.ROOT, " / 突き +%.2f", forward)
                                                : ""),
                                "クリックでノード解放")));
        for (AttackTreeService.Node node : AttackTreeService.NODES) {
            boolean unlocked = have.contains(node.id());
            boolean prereq = node.requires() == null || have.contains(node.requires());
            NamedTextColor color =
                    unlocked ? NamedTextColor.GREEN : prereq ? NamedTextColor.AQUA : NamedTextColor.DARK_GRAY;
            List<String> lore = new ArrayList<>();
            lore.add(node.effect());
            lore.add(node.costSp() + " SP");
            if (node.requires() != null) {
                lore.add("前提 " + node.requires());
            }
            lore.add(unlocked ? "解放済み" : prereq ? "クリックで解放" : "未解放");
            inv.setItem(
                    AttackTreeGuiLayout.slot(node.id()),
                    RpgGuiItems.button(
                            actionKey,
                            icon(node.id()),
                            UNLOCK_PREFIX + node.id(),
                            node.id() + " " + node.name(),
                            color,
                            lore));
        }
        inv.setItem(
                AttackTreeGuiLayout.CLOSE,
                RpgGuiItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    static Material icon(String nodeId) {
        return switch (nodeId) {
            case "ATK01" -> Material.IRON_SWORD;
            case "ATK02" -> Material.GOLDEN_SWORD;
            case "ATK03" -> Material.STICK;
            case "ATK04" -> Material.BLAZE_ROD;
            case "ATK05" -> Material.DIAMOND_SWORD;
            case "ATK06" -> Material.TRIDENT;
            case "ATK07" -> Material.IRON_AXE;
            case "ATK08" -> Material.ANVIL;
            case "ATK09" -> Material.SPYGLASS;
            case "ATK10" -> Material.BLACK_WOOL;
            case "ATK11" -> Material.BONE;
            default -> Material.PAPER;
        };
    }

    public String tryUnlock(Player player, String nodeId) {
        if (redirectIfDelegated(player)) {
            return "攻撃ルーンは /passives（統合戦闘ツリー）へ統合されました";
        }
        String result = attackTree.tryUnlock(player.getUniqueId(), nodeId, skillPoints);
        if (result.startsWith("OK:")) {
            attackReach.apply(player);
        }
        return result;
    }

    public String readAction(ItemStack stack) {
        return RpgGuiItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
