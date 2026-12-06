package dev.fugu.paper.pay;

import dev.fugu.paper.menu.MenuItems;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

/** Vanilla 2-screen chest GUI for player-to-player coin transfers ({@code /pay}). */
public final class PayGui {
    public static final Component TITLE_SELECT =
            Component.text("送金 - 相手を選択", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, true);
    public static final Component TITLE_AMOUNT =
            Component.text("送金 - 金額と確認", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int PAGE_SIZE = 45;
    static final String ACTION_CLOSE = "close";
    static final String ACTION_PREV_PAGE = "prev_page";
    static final String ACTION_NEXT_PAGE = "next_page";
    static final String ACTION_BACK_TARGETS = "back_targets";
    static final String ACTION_RESET = "reset";
    static final String ACTION_REQ_CONFIRM = "req_confirm";
    static final String ACTION_CANCEL_CONFIRM = "cancel_confirm";
    static final String ACTION_CONFIRM_SEND = "confirm_send";
    static final String PREFIX_PICK = "pick:";
    static final String PREFIX_ADJ = "adj:";

    enum Screen {
        SELECT_TARGET,
        AMOUNT_CONFIRM
    }

    static final class Session {
        Screen screen = Screen.SELECT_TARGET;
        int page = 0;
        UUID targetId;
        String targetName = "";
        long amountMinor = 0L;
        boolean confirmPending = false;
        long cachedBalanceMinor = -1L;
        List<PayService.TargetInfo> displayedTargets = List.of();
    }

    private final JavaPlugin plugin;
    private final PayService payService;
    private final NamespacedKey actionKey;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public PayGui(JavaPlugin plugin, PayService payService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.payService = Objects.requireNonNull(payService, "payService");
        this.actionKey = new NamespacedKey(plugin, "pay_menu");
    }

    public void open(Player player) {
        Session session = new Session();
        sessions.put(player.getUniqueId(), session);
        renderAndOpen(player, session);
        refreshBalanceAsync(player.getUniqueId());
    }

    public void clearSession(UUID playerId) {
        if (playerId != null) {
            sessions.remove(playerId);
        }
    }

    Session session(UUID playerId) {
        return sessions.computeIfAbsent(playerId, ignored -> new Session());
    }

    void renderAndOpen(Player player, Session session) {
        if (session.screen == Screen.SELECT_TARGET) {
            Holder holder = new Holder(Screen.SELECT_TARGET);
            Inventory inv = Bukkit.createInventory(holder, 54, TITLE_SELECT);
            holder.inventory = inv;
            fillSelect(player, session, inv);
            player.openInventory(inv);
        } else {
            Holder holder = new Holder(Screen.AMOUNT_CONFIRM);
            Inventory inv = Bukkit.createInventory(holder, 36, TITLE_AMOUNT);
            holder.inventory = inv;
            fillAmount(player, session, inv);
            player.openInventory(inv);
        }
    }

    void refreshOpen(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        if (!(top.getHolder() instanceof Holder holder)) {
            return;
        }
        if (holder.screen != session.screen) {
            renderAndOpen(player, session);
            return;
        }
        if (session.screen == Screen.SELECT_TARGET) {
            fillSelect(player, session, top);
        } else {
            fillAmount(player, session, top);
        }
    }

    private void refreshBalanceAsync(UUID playerId) {
        payService
                .getBalanceMinorAsync(playerId)
                .whenComplete(
                        (balOpt, err) -> {
                            if (err != null || balOpt == null || balOpt.isEmpty() || !plugin.isEnabled()) {
                                return;
                            }
                            Session session = sessions.get(playerId);
                            if (session == null) {
                                return;
                            }
                            session.cachedBalanceMinor = balOpt.getAsLong();
                            try {
                                plugin.getServer()
                                        .getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    Player online = Bukkit.getPlayer(playerId);
                                                    if (online != null && online.isOnline()) {
                                                        refreshOpen(online);
                                                    }
                                                });
                            } catch (RuntimeException ignored) {
                                // Plugin disabling.
                            }
                        });
    }

    private void fillSelect(Player player, Session session, Inventory inv) {
        MenuItems.fill(inv);
        List<PayService.TargetInfo> allOnline = payService.listOnlineTargets(player.getUniqueId());
        int totalPages = Math.max(1, (allOnline.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        session.page = Math.max(0, Math.min(session.page, totalPages - 1));
        int from = session.page * PAGE_SIZE;
        int to = Math.min(allOnline.size(), from + PAGE_SIZE);
        List<PayService.TargetInfo> pageTargets =
                from < to ? List.copyOf(allOnline.subList(from, to)) : List.of();
        session.displayedTargets = pageTargets;

        if (pageTargets.isEmpty()) {
            inv.setItem(
                    22,
                    MenuItems.button(
                            actionKey,
                            Material.PAPER,
                            "noop",
                            "他のオンラインプレイヤーがいません",
                            NamedTextColor.YELLOW,
                            List.of("オフライン相手へ送る場合は /pay <名前> <金額>")));
        } else {
            for (int i = 0; i < pageTargets.size(); i++) {
                PayService.TargetInfo target = pageTargets.get(i);
                inv.setItem(i, playerHeadButton(target, i));
            }
        }

        if (session.page > 0) {
            inv.setItem(
                    45,
                    MenuItems.button(
                            actionKey,
                            Material.ARROW,
                            ACTION_PREV_PAGE,
                            "前のページ",
                            NamedTextColor.AQUA,
                            List.of((session.page) + " / " + totalPages)));
        }
        String balText =
                session.cachedBalanceMinor < 0L
                        ? "取得中..."
                        : payService.formatCoins(session.cachedBalanceMinor) + " コイン";
        inv.setItem(
                49,
                MenuItems.button(
                        actionKey,
                        Material.GOLD_INGOT,
                        "noop",
                        "送金相手を選択",
                        NamedTextColor.GOLD,
                        List.of(
                                "所持金: " + balText,
                                "ページ: " + (session.page + 1) + " / " + totalPages,
                                "最大送金額: " + payService.formatCoins(payService.maxMinor()) + " コイン")));
        if (session.page + 1 < totalPages) {
            inv.setItem(
                    51,
                    MenuItems.button(
                            actionKey,
                            Material.ARROW,
                            ACTION_NEXT_PAGE,
                            "次のページ",
                            NamedTextColor.AQUA,
                            List.of((session.page + 2) + " / " + totalPages)));
        }
        inv.setItem(
                53,
                MenuItems.button(
                        actionKey, Material.BARRIER, ACTION_CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    private void fillAmount(Player player, Session session, Inventory inv) {
        MenuItems.fill(inv);
        String targetLabel = session.targetName.isBlank() ? "未選択" : session.targetName;
        String amountText = payService.formatCoins(session.amountMinor) + " コイン";
        String balText =
                session.cachedBalanceMinor < 0L
                        ? "取得中..."
                        : payService.formatCoins(session.cachedBalanceMinor) + " コイン";
        List<String> infoLore = new ArrayList<>();
        infoLore.add("送り先: " + targetLabel);
        infoLore.add("送金額: " + amountText);
        infoLore.add("現在残高: " + balText);
        if (session.cachedBalanceMinor >= 0L && session.amountMinor > 0L) {
            long after = session.cachedBalanceMinor - session.amountMinor;
            infoLore.add(
                    after >= 0L
                            ? "送金後残高目安: " + payService.formatCoins(after) + " コイン"
                            : "残高が不足しています");
        }
        inv.setItem(
                4,
                MenuItems.button(
                        actionKey,
                        Material.EMERALD,
                        "noop",
                        "送金内容: " + targetLabel + " へ " + amountText,
                        NamedTextColor.GOLD,
                        infoLore));

        inv.setItem(
                10,
                MenuItems.button(
                        actionKey,
                        Material.RED_STAINED_GLASS_PANE,
                        PREFIX_ADJ + "-100",
                        "-100 コイン",
                        NamedTextColor.RED,
                        List.of("現在: " + amountText)));
        inv.setItem(
                11,
                MenuItems.button(
                        actionKey,
                        Material.ORANGE_STAINED_GLASS_PANE,
                        PREFIX_ADJ + "-10",
                        "-10 コイン",
                        NamedTextColor.GOLD,
                        List.of("現在: " + amountText)));
        inv.setItem(
                12,
                MenuItems.button(
                        actionKey,
                        Material.WHITE_CONCRETE,
                        ACTION_RESET,
                        "0 にリセット",
                        NamedTextColor.WHITE,
                        List.of("送金額を 0 に戻す")));
        inv.setItem(
                13,
                MenuItems.button(
                        actionKey,
                        Material.LIME_STAINED_GLASS_PANE,
                        PREFIX_ADJ + "10",
                        "+10 コイン",
                        NamedTextColor.GREEN,
                        List.of("現在: " + amountText)));
        inv.setItem(
                14,
                MenuItems.button(
                        actionKey,
                        Material.LIME_STAINED_GLASS_PANE,
                        PREFIX_ADJ + "100",
                        "+100 コイン",
                        NamedTextColor.GREEN,
                        List.of("現在: " + amountText)));
        inv.setItem(
                15,
                MenuItems.button(
                        actionKey,
                        Material.GREEN_STAINED_GLASS_PANE,
                        PREFIX_ADJ + "1000",
                        "+1,000 コイン",
                        NamedTextColor.DARK_GREEN,
                        List.of("現在: " + amountText)));
        inv.setItem(
                16,
                MenuItems.button(
                        actionKey,
                        Material.EMERALD_BLOCK,
                        PREFIX_ADJ + "10000",
                        "+10,000 コイン",
                        NamedTextColor.AQUA,
                        List.of("現在: " + amountText)));

        boolean amountValid =
                session.targetId != null
                        && session.amountMinor >= payService.minMinor()
                        && session.amountMinor <= payService.maxMinor()
                        && (session.cachedBalanceMinor < 0L
                                || session.cachedBalanceMinor >= session.amountMinor);

        if (!session.confirmPending) {
            List<String> lore = new ArrayList<>();
            if (session.amountMinor <= 0L) {
                lore.add("送金額を増やしてください");
            } else if (session.cachedBalanceMinor >= 0L
                    && session.cachedBalanceMinor < session.amountMinor) {
                lore.add("残高が不足しています");
            } else {
                lore.add("クリックすると最終確認へ進みます");
            }
            inv.setItem(
                    22,
                    MenuItems.button(
                            actionKey,
                            amountValid ? Material.LIME_CONCRETE : Material.GRAY_DYE,
                            ACTION_REQ_CONFIRM,
                            "確認へ進む",
                            amountValid ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                            lore));
        } else {
            inv.setItem(
                    21,
                    MenuItems.button(
                            actionKey,
                            Material.YELLOW_CONCRETE,
                            ACTION_CANCEL_CONFIRM,
                            "修正に戻る",
                            NamedTextColor.YELLOW,
                            List.of("金額を調整し直す")));
            ItemStack confirmBtn =
                    MenuItems.button(
                            actionKey,
                            Material.EMERALD_BLOCK,
                            ACTION_CONFIRM_SEND,
                            "本当に送金する（確定）",
                            NamedTextColor.GREEN,
                            List.of(
                                    "送り先: " + targetLabel,
                                    "送金額: " + amountText,
                                    "クリックで即時に送金します"));
            var meta = confirmBtn.getItemMeta();
            meta.setEnchantmentGlintOverride(true);
            confirmBtn.setItemMeta(meta);
            inv.setItem(23, confirmBtn);
        }

        inv.setItem(
                27,
                MenuItems.button(
                        actionKey,
                        Material.ARROW,
                        ACTION_BACK_TARGETS,
                        "相手選択へ戻る",
                        NamedTextColor.AQUA,
                        List.of()));
        inv.setItem(
                35,
                MenuItems.button(
                        actionKey, Material.BARRIER, ACTION_CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    private ItemStack playerHeadButton(PayService.TargetInfo target, int index) {
        ItemStack stack =
                MenuItems.button(
                        actionKey,
                        Material.PLAYER_HEAD,
                        PREFIX_PICK + index,
                        target.name(),
                        NamedTextColor.GREEN,
                        List.of("オンライン", "クリックして金額設定へ"));
        if (stack.getItemMeta() instanceof SkullMeta skullMeta) {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(target.playerId());
            skullMeta.setOwningPlayer(offline);
            stack.setItemMeta(skullMeta);
        }
        return stack;
    }

    public String readAction(ItemStack stack) {
        return MenuItems.read(actionKey, stack);
    }

    public PayService payService() {
        return payService;
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        final Screen screen;
        private Inventory inventory;

        Holder(Screen screen) {
            this.screen = screen;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
