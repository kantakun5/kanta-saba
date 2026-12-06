package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

public final class CoinflipGui {
    public static final Component TITLE =
            Component.text("コイントス", NamedTextColor.YELLOW).decoration(TextDecoration.BOLD, true);

    static final String STAKE_PREFIX = "stake:";
    static final String SOLO_HEADS = "solo:heads";
    static final String SOLO_TAILS = "solo:tails";
    static final String ACCEPT = "accept";
    static final String DENY = "deny";
    static final String BACK = "back";
    static final String CLOSE = "close";
    static final String PLAYER_PREFIX = "player:";

    private final JavaPlugin plugin;
    private final CoinflipService service;
    private final NamespacedKey actionKey;

    public CoinflipGui(JavaPlugin plugin, CoinflipService service) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "cf_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        holder.stake = "100.00";
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player, Holder holder) {
        fill(player, holder, holder.inventory);
        player.updateInventory();
    }

    void fill(Player player, Holder holder, Inventory inv) {
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        Optional<CoinflipService.Incoming> incoming = service.incoming(player.getUniqueId());
        if (incoming.isPresent()) {
            CoinflipService.Incoming in = incoming.get();
            inv.setItem(
                    4,
                    GachaGuiItems.button(
                            actionKey,
                            Material.SUNFLOWER,
                            "noop",
                            "挑戦が来ている",
                            NamedTextColor.GOLD,
                            List.of(in.challengerName() + " から " + in.amountLabel())));
            inv.setItem(
                    11,
                    GachaGuiItems.button(
                            actionKey, Material.LIME_DYE, ACCEPT, "承認", NamedTextColor.GREEN, List.of("/coinflip accept")));
            inv.setItem(
                    15,
                    GachaGuiItems.button(
                            actionKey, Material.RED_DYE, DENY, "拒否", NamedTextColor.RED, List.of("/coinflip deny")));
        } else {
            inv.setItem(
                    4,
                    GachaGuiItems.button(
                            actionKey,
                            Material.SUNFLOWER,
                            "noop",
                            "🪙 コイントス（賭け金 " + holder.stake + "）",
                            NamedTextColor.GOLD,
                            List.of("ソロ表裏勝負 1.96x / 下の頭クリックでPvP対戦")));
            inv.setItem(
                    11,
                    GachaGuiItems.button(
                            actionKey,
                            Material.GOLD_BLOCK,
                            SOLO_HEADS,
                            "🪙 ソロ勝負: 表 (GOLD / 1.96x)",
                            NamedTextColor.GOLD,
                            List.of("賭け金 " + holder.stake + " でハウスと1発勝負！")));
            inv.setItem(
                    15,
                    GachaGuiItems.button(
                            actionKey,
                            Material.DIAMOND_BLOCK,
                            SOLO_TAILS,
                            "💎 ソロ勝負: 裏 (CYAN / 1.96x)",
                            NamedTextColor.AQUA,
                            List.of("賭け金 " + holder.stake + " でハウスと1発勝負！")));
        }
        String[] presets = {"100.00", "500.00", "1000.00", "5000.00", "10000.00"};
        Material[] mats = {
            Material.IRON_NUGGET,
            Material.GOLD_NUGGET,
            Material.GOLD_INGOT,
            Material.DIAMOND,
            Material.NETHERITE_INGOT
        };
        for (int i = 0; i < presets.length; i++) {
            String p = presets[i];
            boolean sel = p.equals(holder.stake);
            inv.setItem(
                    46 + i,
                    GachaGuiItems.button(
                            actionKey,
                            mats[i],
                            STAKE_PREFIX + p,
                            (sel ? "▶ " : "") + p,
                            sel ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                            List.of()));
        }
        inv.setItem(
                45,
                GachaGuiItems.button(actionKey, Material.ARROW, BACK, "← カジノロビー", NamedTextColor.YELLOW, List.of()));
        inv.setItem(
                53,
                GachaGuiItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));

        List<Player> others = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.getUniqueId().equals(player.getUniqueId())) {
                others.add(online);
            }
        }
        int slot = 18;
        for (Player other : others) {
            if (slot >= 45) {
                break;
            }
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(other);
            meta.displayName(
                    Component.text(other.getName(), NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text("クリックで " + holder.stake + " を挑戦", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer()
                    .set(actionKey, org.bukkit.persistence.PersistentDataType.STRING, PLAYER_PREFIX + other.getName());
            head.setItemMeta(meta);
            inv.setItem(slot, head);
            slot++;
            if (slot % 9 == 8) {
                slot += 2;
            }
        }
    }

    public String readAction(ItemStack stack) {
        return GachaGuiItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public CoinflipService service() {
        return service;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        String stake = "1.00";

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
