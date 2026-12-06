package dev.fugu.trade;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

final class TradeGui {
    static final String ACT_CONFIRM = "confirm";
    static final String ACT_CANCEL = "cancel";
    static final String ACT_PLUS_1 = "plus1";
    static final String ACT_PLUS_10 = "plus10";
    static final String ACT_PLUS_100 = "plus100";
    static final String ACT_MINUS = "minus";
    static final String ACT_CLEAR = "clear";
    static final String ACT_CHAT = "chat";

    private final JavaPlugin plugin;
    private final TradeService service;
    private final NamespacedKey actionKey;

    TradeGui(JavaPlugin plugin, TradeService service) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "trade_act");
    }

    NamespacedKey actionKey() {
        return actionKey;
    }

    void open(Player player, TradeSession session) {
        Holder holder = new Holder(session.id(), player.getUniqueId());
        Inventory inv =
                Bukkit.createInventory(
                        holder,
                        TradeSlots.SIZE,
                        Component.text("取引: " + session.partnerName(player.getUniqueId()), NamedTextColor.GOLD)
                                .decoration(TextDecoration.BOLD, true));
        holder.inventory = inv;
        paint(player, session, inv);
        player.openInventory(inv);
    }

    void refresh(Player player, TradeSession session) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        if (!holder.sessionId.equals(session.id())) {
            return;
        }
        paint(player, session, holder.inventory);
        player.updateInventory();
    }

    void paint(Player player, TradeSession session, Inventory inv) {
        UUID viewer = player.getUniqueId();
        int scale = service.economy().scale();
        int taxPercent = service.taxPercent();
        long windowMs = service.finalWindowMs();
        long now = System.currentTimeMillis();
        for (int i = 0; i < TradeSlots.SIZE; i++) {
            inv.setItem(i, filler());
        }
        for (int i = 0; i < TradeSlots.OFFER_COUNT; i++) {
            ItemStack own = session.item(viewer, i);
            inv.setItem(TradeSlots.ownChestSlot(i), own);
            ItemStack partner = session.item(session.partnerId(viewer), i);
            inv.setItem(TradeSlots.partnerChestSlot(i), partnerView(partner));
        }
        boolean left = session.isLeft(viewer);
        TradeLogic.ConfirmState st = session.confirm();
        boolean meConfirmed = left ? st.leftConfirmed() : st.rightConfirmed();
        boolean theyConfirmed = left ? st.rightConfirmed() : st.leftConfirmed();
        boolean meFinal = left ? st.leftFinal() : st.rightFinal();
        boolean theyFinal = left ? st.rightFinal() : st.leftFinal();
        long remaining = TradeLogic.remainingWindowMs(st.bothConfirmedAtMs(), now, windowMs);
        boolean finalReady = TradeLogic.finalUnlocked(st.bothConfirmedAtMs(), now, windowMs);

        long myCoins = session.coins(viewer);
        long theirCoins = session.coins(session.partnerId(viewer));
        long myTax = TradeLogic.taxMinor(myCoins, taxPercent);

        inv.setItem(
                TradeSlots.COIN_MINUS,
                button(
                        Material.RED_DYE,
                        ACT_MINUS,
                        "コイン減額 (-1/-10/-100)",
                        NamedTextColor.RED,
                        List.of("左クリック: -1", "右クリック: -10", "Shiftクリック: -100")));
        inv.setItem(
                TradeSlots.COIN_PLUS_1,
                button(
                        Material.GOLD_NUGGET,
                        ACT_PLUS_1,
                        "コイン +1 (+10)",
                        NamedTextColor.YELLOW,
                        List.of("左クリック: +1", "Shiftクリック: +10")));
        inv.setItem(
                TradeSlots.COIN_PLUS_10,
                button(
                        Material.GOLD_INGOT,
                        ACT_PLUS_10,
                        "コイン +10 (+100)",
                        NamedTextColor.GOLD,
                        List.of("左クリック: +10", "Shiftクリック: +100")));
        inv.setItem(
                TradeSlots.COIN_PLUS_100,
                button(
                        Material.GOLD_BLOCK,
                        ACT_PLUS_100,
                        "コイン +100 (+1,000)",
                        NamedTextColor.GOLD,
                        List.of("左クリック: +100", "Shiftクリック: +1,000")));
        inv.setItem(
                TradeSlots.COIN_CHAT,
                button(
                        Material.OAK_SIGN,
                        ACT_CHAT,
                        "チャットで金額",
                        NamedTextColor.AQUA,
                        List.of("GUIを閉じて数字を打つ", "例: 12.50 / cancel")));
        inv.setItem(
                TradeSlots.COIN_CLEAR,
                button(Material.BARRIER, ACT_CLEAR, "コインを0に", NamedTextColor.GRAY, List.of("提示コインを消す")));
        inv.setItem(
                TradeSlots.COIN_SELF,
                button(
                        Material.SUNFLOWER,
                        "noop",
                        "出すコイン " + TradeLogic.formatMinor(myCoins, scale),
                        NamedTextColor.YELLOW,
                        List.of(
                                "税 " + taxPercent + "% FLOOR = " + TradeLogic.formatMinor(myTax, scale),
                                "ネット相手へ " + TradeLogic.formatMinor(TradeLogic.netMinor(myCoins, taxPercent), scale))));
        inv.setItem(
                TradeSlots.COIN_PARTNER,
                button(
                        Material.YELLOW_DYE,
                        "noop",
                        "相手のコイン " + TradeLogic.formatMinor(theirCoins, scale),
                        NamedTextColor.AQUA,
                        List.of("閲覧のみ")));
        inv.setItem(
                TradeSlots.TAX_INFO,
                button(
                        Material.PAPER,
                        "noop",
                        "取引税 " + taxPercent + "%（切り下げ）",
                        NamedTextColor.GRAY,
                        List.of("出したコインにだけ付く", "アイテムのみは税 0", "税の半分は国庫へ、半分は消える")));

        Material confirmMat = Material.LIME_WOOL;
        String confirmTitle = "確認する";
        NamedTextColor confirmColor = NamedTextColor.GREEN;
        List<String> confirmLore = new ArrayList<>();
        confirmLore.add("双方の確認後、3秒待って最終確認");
        if (session.phase() == TradeSession.Phase.SETTLING) {
            confirmMat = Material.CLOCK;
            confirmTitle = "精算中…";
            confirmColor = NamedTextColor.YELLOW;
            confirmLore = List.of("触らないでください");
        } else if (meFinal) {
            confirmMat = Material.GREEN_CONCRETE;
            confirmTitle = "最終確認済み（相手待ち）";
            confirmColor = NamedTextColor.GREEN;
        } else if (finalReady) {
            confirmMat = Material.GOLD_BLOCK;
            confirmTitle = "最終確認";
            confirmColor = NamedTextColor.GOLD;
            confirmLore = List.of("もう一度クリックで成立", theyFinal ? "相手は最終確認済み" : "相手の最終確認待ち");
        } else if (st.bothConfirmed()) {
            confirmMat = Material.CLOCK;
            confirmTitle = "最終確認まで " + formatSeconds(remaining);
            confirmColor = NamedTextColor.YELLOW;
            confirmLore = List.of("内容を変えると確認は解除");
        } else if (meConfirmed) {
            confirmMat = Material.YELLOW_WOOL;
            confirmTitle = "確認済み（相手待ち）";
            confirmColor = NamedTextColor.YELLOW;
        }
        inv.setItem(TradeSlots.CONFIRM, button(confirmMat, ACT_CONFIRM, confirmTitle, confirmColor, confirmLore));
        inv.setItem(
                TradeSlots.STATUS,
                button(
                        Material.BOOK,
                        "noop",
                        session.phase() == TradeSession.Phase.OFFERING ? "提示中" : session.phase().name(),
                        NamedTextColor.WHITE,
                        List.of(
                                "自分の確認: " + yn(meConfirmed),
                                "相手の確認: " + yn(theyConfirmed),
                                "距離・戦闘制限なし")));
        inv.setItem(
                TradeSlots.PARTNER_STATUS,
                button(
                        Material.PLAYER_HEAD,
                        "noop",
                        session.partnerName(viewer),
                        NamedTextColor.AQUA,
                        List.of(theyConfirmed ? "確認済み" : "未確認", theyFinal ? "最終確認済み" : "")));
        if (session.phase() == TradeSession.Phase.SETTLING) {
            inv.setItem(
                    TradeSlots.CANCEL,
                    button(
                            Material.CLOCK,
                            "noop",
                            "精算中…",
                            NamedTextColor.YELLOW,
                            List.of("キャンセルできません")));
        } else {
            inv.setItem(
                    TradeSlots.CANCEL,
                    button(
                            Material.RED_CONCRETE,
                            ACT_CANCEL,
                            "キャンセル",
                            NamedTextColor.RED,
                            List.of("双方にアイテムを返す")));
        }
    }

    static long coinDeltaMajor(String action, ClickType click) {
        if (action == null) {
            return 0L;
        }
        boolean shift = click != null && click.isShiftClick();
        boolean right = click == ClickType.RIGHT;
        return switch (action) {
            case ACT_MINUS -> shift ? -100L : (right ? -10L : -1L);
            case ACT_PLUS_1 -> shift ? 10L : 1L;
            case ACT_PLUS_10 -> shift ? 100L : 10L;
            case ACT_PLUS_100 -> shift ? 1_000L : 100L;
            default -> 0L;
        };
    }

    String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    private ItemStack partnerView(ItemStack stack) {
        if (TradeSession.isEmpty(stack)) {
            return null;
        }
        ItemStack view = stack.clone();
        ItemMeta meta = view.getItemMeta();
        List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
        lore.add(Component.text("相手の提示（閲覧のみ）", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        view.setItemMeta(meta);
        return view;
    }

    private ItemStack button(Material material, String action, String title, NamedTextColor color, List<String> loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String line : loreLines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lore);
        if (action != null && !action.isBlank()) {
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private static ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
    }

    private static String yn(boolean value) {
        return value ? "はい" : "まだ";
    }

    private static String formatSeconds(long remainingMs) {
        long tenths = Math.max(0L, (remainingMs + 99L) / 100L);
        return (tenths / 10) + "." + (tenths % 10) + "秒";
    }

    JavaPlugin plugin() {
        return plugin;
    }

    static final class Holder implements InventoryHolder {
        final UUID sessionId;
        final UUID viewerId;
        Inventory inventory;

        Holder(UUID sessionId, UUID viewerId) {
            this.sessionId = sessionId;
            this.viewerId = viewerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
