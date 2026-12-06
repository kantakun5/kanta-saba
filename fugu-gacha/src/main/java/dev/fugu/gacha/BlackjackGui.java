package dev.fugu.gacha;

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
import org.bukkit.plugin.java.JavaPlugin;

public final class BlackjackGui {
    public static final Component TITLE =
            Component.text("ブラックジャック", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final String STAKE_100 = "stake:100.00";
    static final String STAKE_500 = "stake:500.00";
    static final String STAKE_1000 = "stake:1000.00";
    static final String STAKE_5000 = "stake:5000.00";
    static final String STAKE_10000 = "stake:10000.00";
    static final String REBET = "rebet";
    static final String HIT = "hit";
    static final String STAND = "stand";
    static final String DOUBLE = "double";
    static final String SURRENDER = "surrender";
    static final String INS = "insurance";
    static final String NO = "no";
    static final String BACK = "back";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final BlackjackService service;
    private final NamespacedKey actionKey;

    public BlackjackGui(JavaPlugin plugin, BlackjackService service) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "bj_menu");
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
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        if (!service.enabled()) {
            inv.setItem(
                    13,
                    GachaGuiItems.button(
                            actionKey,
                            Material.BARRIER,
                            CLOSE,
                            "未開放",
                            NamedTextColor.RED,
                            List.of("config blackjack-enabled")));
            return;
        }
        Optional<BlackjackService.TableView> table = service.table(player.getUniqueId());
        if (table.isEmpty()) {
            inv.setItem(
                    4,
                    GachaGuiItems.button(
                            actionKey,
                            Material.BOOK,
                            "noop",
                            "賭け金を選ぶ",
                            NamedTextColor.YELLOW,
                            List.of("ヒット / スタンド / ダブル", "ディーラーAなら保険")));
            inv.setItem(
                    11,
                    GachaGuiItems.button(
                            actionKey, Material.IRON_NUGGET, STAKE_100, "100 で開始", NamedTextColor.GREEN, List.of()));
            inv.setItem(
                    12,
                    GachaGuiItems.button(
                            actionKey, Material.GOLD_NUGGET, STAKE_500, "500 で開始", NamedTextColor.GREEN, List.of()));
            inv.setItem(
                    13,
                    GachaGuiItems.button(
                            actionKey, Material.GOLD_INGOT, STAKE_1000, "1,000 で開始", NamedTextColor.GOLD, List.of()));
            inv.setItem(
                    14,
                    GachaGuiItems.button(
                            actionKey, Material.DIAMOND, STAKE_5000, "5,000 で開始", NamedTextColor.AQUA, List.of()));
            inv.setItem(
                    15,
                    GachaGuiItems.button(
                            actionKey, Material.NETHERITE_INGOT, STAKE_10000, "10,000 で開始", NamedTextColor.LIGHT_PURPLE, List.of()));
            long last = service.lastStakeMinor(player.getUniqueId());
            if (last > 0L) {
                inv.setItem(
                        22,
                        GachaGuiItems.button(
                                actionKey,
                                Material.EMERALD,
                                REBET,
                                "⚡ リベット (" + BlackjackMath.formatMinor(last, service.scale()) + ")",
                                NamedTextColor.GREEN,
                                List.of("前回と同額で即ディール")));
            }
        } else {
            BlackjackService.TableView view = table.get();
            inv.setItem(
                    4,
                    GachaGuiItems.button(
                            actionKey,
                            Material.MAP,
                            "noop",
                            view.phase(),
                            NamedTextColor.AQUA,
                            List.of(
                                    "あなた: " + view.playerHand(),
                                    "ディーラー: " + view.dealerHand(),
                                    "賭け金 " + view.stakeLabel())));
            if (view.awaitingInsurance()) {
                inv.setItem(
                        11,
                        GachaGuiItems.button(
                                actionKey, Material.LIME_DYE, INS, "保険に入る", NamedTextColor.GREEN, List.of("半額・当たり 2:1")));
                inv.setItem(
                        15,
                        GachaGuiItems.button(
                                actionKey, Material.GRAY_DYE, NO, "保険なし", NamedTextColor.GRAY, List.of()));
            } else {
                inv.setItem(
                        10,
                        GachaGuiItems.button(
                                actionKey, Material.IRON_SWORD, HIT, "ヒット", NamedTextColor.WHITE, List.of()));
                inv.setItem(
                        12,
                        GachaGuiItems.button(
                                actionKey, Material.SHIELD, STAND, "スタンド", NamedTextColor.YELLOW, List.of()));
                inv.setItem(
                        14,
                        GachaGuiItems.button(
                                actionKey, Material.DIAMOND, DOUBLE, "ダブル", NamedTextColor.AQUA, List.of("最初の2枚のみ")));
                inv.setItem(
                        16,
                        GachaGuiItems.button(
                                actionKey, Material.WHITE_BANNER, SURRENDER, "サレンダー", NamedTextColor.RED, List.of("最初の2枚のみ・半額返還")));
            }
        }
        inv.setItem(
                18,
                GachaGuiItems.button(actionKey, Material.ARROW, BACK, "← カジノロビー", NamedTextColor.YELLOW, List.of()));
        inv.setItem(
                26,
                GachaGuiItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    public String readAction(ItemStack stack) {
        return GachaGuiItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public BlackjackService service() {
        return service;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
