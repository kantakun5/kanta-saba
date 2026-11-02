package dev.fugu.rpg.hunt;

import dev.fugu.rpg.RpgGuiItems;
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
import org.bukkit.plugin.java.JavaPlugin;

public final class HuntGui {
    public static final Component TITLE =
            Component.text("協力ハント", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    public static final String JOIN = "join";
    public static final String START = "start";
    public static final String VOTE = "vote";
    public static final String STOP = "stop";
    public static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final HuntService hunt;
    private final NamespacedKey actionKey;

    public HuntGui(JavaPlugin plugin, HuntService hunt) {
        this.plugin = plugin;
        this.hunt = hunt;
        this.actionKey = new NamespacedKey(plugin, "hunt_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        fill(player, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder) {
            fill(player, player.getOpenInventory().getTopInventory());
            player.updateInventory();
        }
    }

    private void fill(Player player, Inventory inv) {
        ItemStack filler = RpgGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        List<String> status = new ArrayList<>(hunt.menuLore());
        status.add(hunt.currentKit().hint());
        status.add("遠いと瞬移。着地の円から出て");
        status.add("中央下: 支援 / ダメ");
        status.add("第1: のこぎり／回転はさみ");
        status.add("70%: ビーム");
        status.add("40%: ビームからのこ");
        status.add("報酬は郵便へ（/menu の封筒）");
        inv.setItem(
                4,
                RpgGuiItems.button(
                        actionKey,
                        hunt.active() ? Material.REDSTONE_BLOCK : Material.BEACON,
                        "noop",
                        "ハント状況",
                        hunt.active() ? NamedTextColor.RED : NamedTextColor.AQUA,
                        status));
        inv.setItem(
                11,
                RpgGuiItems.button(
                        actionKey,
                        Material.NETHERITE_BOOTS,
                        JOIN,
                        "アリーナへ行く",
                        NamedTextColor.GREEN,
                        List.of("クリックでテレポート")));
        inv.setItem(
                13,
                RpgGuiItems.button(
                        actionKey,
                        Material.IRON_SWORD,
                        START,
                        "ハント開始",
                        NamedTextColor.GOLD,
                        List.of("人数が足りればボス出現")));
        inv.setItem(
                15,
                RpgGuiItems.button(
                        actionKey,
                        Material.PAPER,
                        VOTE,
                        "開始に投票",
                        NamedTextColor.YELLOW,
                        List.of("過半数で開始")));
        if (player.hasPermission("fugu.hunt.admin")) {
            inv.setItem(
                    17,
                    RpgGuiItems.button(
                            actionKey,
                            Material.BARRIER,
                            STOP,
                            "強制停止（OP）",
                            NamedTextColor.DARK_RED,
                            List.of("/hunt stop")));
        }
        inv.setItem(
                22,
                RpgGuiItems.button(actionKey, Material.ARROW, CLOSE, "戻る", NamedTextColor.RED, List.of("ふぐメニューへ")));
    }

    public String readAction(ItemStack stack) {
        return RpgGuiItems.read(actionKey, stack);
    }

    public HuntService hunt() {
        return hunt;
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
