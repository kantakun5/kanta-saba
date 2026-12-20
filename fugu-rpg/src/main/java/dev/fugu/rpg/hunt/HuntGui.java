package dev.fugu.rpg.hunt;

import dev.fugu.rpg.RpgGuiItems;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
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

/** 54-slot /menu-faithful Hunt lobby GUI with 5 selectable bosses and Colosseum actions. */
public final class HuntGui {
    public static final int SIZE = 54;
    public static final Component TITLE =
            Component.text("協力ハント ロビー", TextColor.color(0x3F3F3F))
                    .decoration(TextDecoration.ITALIC, false);

    public static final String JOIN = "join";
    public static final String START = "start";
    public static final String VOTE = "vote";
    public static final String LEAVE = "leave";
    public static final String STOP = "stop";
    public static final String CLOSE = "close";
    public static final String SELECT_PREFIX = "select:";

    public static final int STATUS_SLOT = 4;
    public static final int[] BOSS_SLOTS = {20, 21, 22, 23, 24};
    public static final int SLOT_BACK = 45;
    public static final int SLOT_JOIN = 47;
    public static final int SLOT_START = 48;
    public static final int SLOT_VOTE = 49;
    public static final int SLOT_LEAVE = 50;
    public static final int SLOT_STOP = 53;

    private final JavaPlugin plugin;
    private final HuntService hunt;
    private final NamespacedKey actionKey;
    private HuntLobbyCompanionBridge companionBridge;

    public HuntGui(JavaPlugin plugin, HuntService hunt) {
        this.plugin = plugin;
        this.hunt = hunt;
        this.actionKey = new NamespacedKey(plugin, "hunt_menu");
    }

    public void setCompanionBridge(HuntLobbyCompanionBridge companionBridge) {
        this.companionBridge = companionBridge;
    }

    public HuntLobbyCompanionBridge companionBridge() {
        return companionBridge;
    }

    public void open(Player player) {
        if (companionBridge != null && companionBridge.canOpenFor(player)) {
            companionBridge.sendOpen(player);
            return;
        }
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, SIZE, TITLE);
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

    static boolean isFrameSlot(int slot) {
        return slot < 9 || slot >= 45 || (slot % 9 == 0) || (slot % 9 == 8);
    }

    private void fill(Player player, Inventory inv) {
        ItemStack gray = RpgGuiItems.filler();
        ItemStack black = framePane();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, isFrameSlot(i) ? black : gray);
        }

        HuntKitKind selected = hunt.selectedKit(player.getUniqueId());
        int partyPreview = Math.max(1, hunt.minPlayers());
        long previewHp = Math.round(HuntRules.scaledBossHealth(plugin.getConfig(), partyPreview, selected));

        List<String> status = new ArrayList<>(hunt.menuLore());
        status.add("");
        status.add("選択中のボス: " + selected.displayName());
        status.add(
                "目安HP(" + partyPreview + "人): " + String.format(Locale.US, "%,d", previewHp) + "（人数補正 +45%/人）");
        status.add("遠いと瞬移。着地の円から出て回避");
        status.add("12職スキルで中断・防御・解毒が有効");
        status.add(selected.weaknessLoreLine());
        status.add("討伐後: 確定BOSSスキル枠＋60fpsお宝コマバトル");
        inv.setItem(
                STATUS_SLOT,
                RpgGuiItems.button(
                        actionKey,
                        hunt.active() ? Material.REDSTONE_BLOCK : Material.BEACON,
                        "noop",
                        "ハント状況",
                        hunt.active() ? NamedTextColor.RED : NamedTextColor.AQUA,
                        status));

        HuntKitKind[] bosses = HuntKitKind.values();
        for (int i = 0; i < Math.min(bosses.length, BOSS_SLOTS.length); i++) {
            HuntKitKind kind = bosses[i];
            boolean isSelected = kind == selected;
            inv.setItem(BOSS_SLOTS[i], bossCard(kind, isSelected));
        }

        inv.setItem(
                SLOT_BACK,
                RpgGuiItems.button(
                        actionKey,
                        Material.ARROW,
                        CLOSE,
                        "戻る",
                        NamedTextColor.RED,
                        List.of("ふぐメニュー（/menu）へ戻る")));
        inv.setItem(
                SLOT_JOIN,
                RpgGuiItems.button(
                        actionKey,
                        Material.NETHERITE_BOOTS,
                        JOIN,
                        "コロシアムへ参加",
                        NamedTextColor.GREEN,
                        List.of("専用コロシアムへテレポート", "帰還位置を自動記録（/hunt leave で帰還）")));
        inv.setItem(
                SLOT_START,
                RpgGuiItems.button(
                        actionKey,
                        Material.DIAMOND_SWORD,
                        START,
                        "選択ボスで開始",
                        NamedTextColor.AQUA,
                        List.of(
                                "対象: " + selected.displayName(),
                                "難易度: " + selected.difficulty(),
                                "クリックでハント開始")));
        inv.setItem(
                SLOT_VOTE,
                RpgGuiItems.button(
                        actionKey,
                        Material.PAPER,
                        VOTE,
                        "開始に投票",
                        NamedTextColor.YELLOW,
                        List.of("対象: " + selected.displayName(), "アリーナ参加者の過半数で開始")));
        inv.setItem(
                SLOT_LEAVE,
                RpgGuiItems.button(
                        actionKey,
                        Material.OAK_DOOR,
                        LEAVE,
                        "アリーナから帰還",
                        NamedTextColor.WHITE,
                        List.of("元の場所へ安全に戻る（/hunt leave）")));
        if (player.hasPermission("fugu.hunt.admin")) {
            inv.setItem(
                    SLOT_STOP,
                    RpgGuiItems.button(
                            actionKey,
                            Material.BARRIER,
                            STOP,
                            "強制停止（OP）",
                            NamedTextColor.DARK_RED,
                            List.of("/hunt stop")));
        }
    }

    private ItemStack bossCard(HuntKitKind kind, boolean selected) {
        ItemStack stack = new ItemStack(kind.icon());
        ItemMeta meta = stack.getItemMeta();
        String title = kind.displayName() + (selected ? " 【選択中】" : "");
        NamedTextColor color = selected ? NamedTextColor.GREEN : NamedTextColor.WHITE;
        meta.displayName(
                Component.text(title, color)
                        .decoration(TextDecoration.ITALIC, false)
                        .decoration(TextDecoration.BOLD, selected));
        long soloHp = Math.round(HuntRules.scaledBossHealth(plugin.getConfig(), 1, kind));
        long partyHp = Math.round(HuntRules.scaledBossHealth(plugin.getConfig(), 4, kind));
        List<Component> lore = new ArrayList<>();
        lore.add(
                Component.text("難易度: ", NamedTextColor.GRAY)
                        .append(Component.text(kind.difficulty(), kind.difficultyColor()))
                        .decoration(TextDecoration.ITALIC, false));
        lore.add(loreLine("推奨人数: " + kind.recommendedPlayers(), NamedTextColor.GRAY));
        String hpLine =
                kind.usesVirtualHealthPool()
                        ? String.format(Locale.ROOT, "仮想HP: ソロ %,d / 4人 %,d", soloHp, partyHp)
                        : String.format(
                                Locale.ROOT,
                                "HP倍率: x%.2f（ソロ %d / 4人 %d）",
                                kind.hpMultiplier(),
                                soloHp,
                                partyHp);
        lore.add(loreLine(hpLine, NamedTextColor.GRAY));
        lore.add(loreLine(kind.weaknessLoreLine(), NamedTextColor.YELLOW));
        lore.add(Component.empty());
        lore.add(loreLine("【技ガイド】", NamedTextColor.WHITE));
        for (String line : kind.moveLoreLines()) {
            lore.add(loreLine(line, NamedTextColor.GRAY));
        }
        lore.add(Component.empty());
        lore.add(loreLine("【報酬プレビュー】", NamedTextColor.WHITE));
        lore.add(loreLine("・確定: BOSSスキル枠 ＋ コイン", NamedTextColor.GREEN));
        lore.add(loreLine("・60fps お宝コマバトル（限定装備・ガチャチケ・狩人の証）", NamedTextColor.AQUA));
        lore.add(Component.empty());
        lore.add(
                loreLine(
                        selected ? "▶ 現在このボスを選択中" : "クリックでこのボスを選択",
                        selected ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
        meta.lore(lore);
        if (selected) {
            meta.setEnchantmentGlintOverride(true);
        }
        meta.getPersistentDataContainer()
                .set(actionKey, PersistentDataType.STRING, SELECT_PREFIX + kind.id());
        stack.setItemMeta(meta);
        return stack;
    }

    private static Component loreLine(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack framePane() {
        ItemStack stack = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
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
