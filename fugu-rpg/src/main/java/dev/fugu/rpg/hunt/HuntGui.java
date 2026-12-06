package dev.fugu.rpg.hunt;

import dev.fugu.rpg.RpgGuiItems;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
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
    public static final String CYCLE_KIT = "cycle_kit";
    public static final String MAILBOX = "mailbox";
    public static final String STOP = "stop";
    public static final String CLOSE = "close";

    public enum KitChoice {
        RANDOM("ランダム"),
        CHOGATH("チョ＝ガス"),
        NIKILLUM("ニキルム");

        private final String label;

        KitChoice(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public KitChoice next() {
            KitChoice[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }

        public HuntKitKind resolve() {
            return switch (this) {
                case CHOGATH -> HuntKitKind.CHOGATH;
                case NIKILLUM -> HuntKitKind.NIKILLUM;
                case RANDOM -> ThreadLocalRandom.current().nextBoolean()
                        ? HuntKitKind.CHOGATH
                        : HuntKitKind.NIKILLUM;
            };
        }
    }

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
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder) {
            fill(player, holder, player.getOpenInventory().getTopInventory());
            player.updateInventory();
        }
    }

    private void fill(Player player, Holder holder, Inventory inv) {
        ItemStack filler = RpgGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        HuntKitKind previewKind =
                holder.kitChoice == KitChoice.CHOGATH
                        ? HuntKitKind.CHOGATH
                        : (holder.kitChoice == KitChoice.NIKILLUM
                                ? HuntKitKind.NIKILLUM
                                : hunt.currentKit());
        List<String> status = new ArrayList<>(hunt.menuLore());
        status.add("選択キット: " + holder.kitChoice.label());
        status.add(previewKind.hint());
        status.add("遠いと瞬移。着地の円から出て");
        status.add("中央下: 支援 / ダメ");
        status.addAll(phaseLines(previewKind));
        status.add("報酬は郵便へ（右下の郵便ボタンでも確認可）");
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
                10,
                RpgGuiItems.button(
                        actionKey,
                        Material.NETHER_STAR,
                        CYCLE_KIT,
                        "ボスキット: " + holder.kitChoice.label(),
                        NamedTextColor.LIGHT_PURPLE,
                        List.of(
                                "クリックで切替 (ランダム / チョ＝ガス / ニキルム)",
                                "『ハント開始』ボタンのボスに反映されます")));
        inv.setItem(
                12,
                RpgGuiItems.button(
                        actionKey,
                        Material.NETHERITE_BOOTS,
                        JOIN,
                        "アリーナへ行く",
                        NamedTextColor.GREEN,
                        List.of("クリックでテレポート")));
        inv.setItem(
                14,
                RpgGuiItems.button(
                        actionKey,
                        Material.IRON_SWORD,
                        START,
                        "ハント開始 (" + holder.kitChoice.label() + ")",
                        NamedTextColor.GOLD,
                        List.of("人数が足りれば選択キットでボス出現")));
        inv.setItem(
                16,
                RpgGuiItems.button(
                        actionKey,
                        Material.PAPER,
                        VOTE,
                        "開始に投票",
                        NamedTextColor.YELLOW,
                        List.of("過半数で開始")));
        if (player.hasPermission("fugu.hunt.admin")) {
            inv.setItem(
                    18,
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
        inv.setItem(
                26,
                RpgGuiItems.button(
                        actionKey,
                        Material.CHEST,
                        MAILBOX,
                        "郵便受けを開く",
                        NamedTextColor.GOLD,
                        List.of("ハント報酬の受取画面 (/fugu mailbox)")));
    }

    public String readAction(ItemStack stack) {
        return RpgGuiItems.read(actionKey, stack);
    }

    static List<String> phaseLines(HuntKitKind kind) {
        if (kind == HuntKitKind.CHOGATH) {
            return List.of(
                    "第1: 地割れ／棘",
                    "70%: 雄叫び（鈍足・弱体）",
                    "40%: 捕食（近距離で大ダメージ）");
        }
        return List.of(
                "第1: のこぎり／回転はさみ",
                "70%: ビーム",
                "40%: ビームからのこ");
    }

    public HuntService hunt() {
        return hunt;
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        public KitChoice kitChoice = KitChoice.RANDOM;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
