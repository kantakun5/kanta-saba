package dev.fugu.paper.menu;

import dev.fugu.paper.reward.DailyChallengeService;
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
import org.bukkit.plugin.java.JavaPlugin;

public final class DailyChallengeGui {
    public static final Component TITLE =
            Component.text("デイリー", NamedTextColor.AQUA).decoration(TextDecoration.BOLD, true);

    static final String CLAIM_SHARED = "claim:shared";
    static final String CLAIM_P1 = "claim:personal1";
    static final String CLAIM_P2 = "claim:personal2";
    static final String CLAIM_BONUS = "claim:bonus";
    static final String CLAIM_ALL = "claim:all";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final DailyChallengeService service;
    private final NamespacedKey actionKey;

    public DailyChallengeGui(JavaPlugin plugin, DailyChallengeService service) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "daily_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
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
        MenuItems.fill(inv);
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        DailyChallengeService.Snapshot snap = service.snapshot(playerId);
        inv.setItem(
                4,
                MenuItems.button(
                        actionKey,
                        Material.CLOCK,
                        "noop",
                        "今日のお題",
                        NamedTextColor.YELLOW,
                        List.of("period " + snap.periodId(), "Tokyo 02:00 区切り")));
        inv.setItem(10, slotItem("共同", snap.shared(), CLAIM_SHARED, Material.PLAYER_HEAD));
        inv.setItem(12, slotItem("個人1", snap.personal0(), CLAIM_P1, Material.IRON_SWORD));
        inv.setItem(14, slotItem("個人2", snap.personal1(), CLAIM_P2, Material.IRON_PICKAXE));
        String bonus =
                snap.claimedBonus() ? "受取済" : snap.allCompleted() ? "クリックで受取" : "3件クリア後";
        inv.setItem(
                16,
                MenuItems.button(
                        actionKey,
                        Material.EXPERIENCE_BOTTLE,
                        CLAIM_BONUS,
                        "ボーナス Uncommon",
                        snap.allCompleted() && !snap.claimedBonus() ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                        List.of(bonus)));
        inv.setItem(
                22,
                MenuItems.button(
                        actionKey, Material.CHEST, CLAIM_ALL, "まとめて受け取る", NamedTextColor.GREEN, List.of("/daily claim")));
        inv.setItem(
                26,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    private ItemStack slotItem(
            String label, DailyChallengeService.SlotView slot, String action, Material material) {
        String state =
                slot.claimed()
                        ? "受取済"
                        : slot.completed() ? "クリックで受取" : slot.progress() + "/" + slot.targetN();
        NamedTextColor color =
                slot.claimed()
                        ? NamedTextColor.DARK_GRAY
                        : slot.completed() ? NamedTextColor.GOLD : NamedTextColor.AQUA;
        return MenuItems.button(
                actionKey, material, action, label + " " + slot.displayJa(), color, List.of(state));
    }

    public DailyChallengeService service() {
        return service;
    }

    public String readAction(ItemStack stack) {
        return MenuItems.read(actionKey, stack);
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
