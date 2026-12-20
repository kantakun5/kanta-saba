package dev.fugu.hub;

import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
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
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vanilla 54-slot chest fallback for {@code /menu}.
 *
 * <p>Row 0 = nine category tabs, row 1 = separator panes, rows 2-4 = padded content, row 5 = fixed
 * status bar. The active tab and the mailbox retry flag live on the inventory holder so tab
 * switches redraw the same chest instead of reopening it.
 */
public final class HubGui {
    public static final Component TITLE =
            Component.text("ふぐメニュー", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    private static final int[] TAB_SLOTS = {0, 1, 2, 3, 4, 5, 6, 7, 8};
    private static final int[] CONTENT_SLOTS = {20, 21, 22, 23, 24, 29, 30, 31, 32, 33, 38, 39, 40, 41, 42};
    private static final int[] HOME_SLOTS = {20, 21, 23, 24, 29, 30, 32, 33};
    private static final int HOME_MAIL_SLOT = 22;

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;
    private final HubDashboardService dashboard;

    public HubGui(JavaPlugin plugin, HubDashboardService dashboard) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "hub_action");
        this.dashboard = dashboard;
    }

    public void open(Player player) {
        open(player, HubCatalog.HOME);
    }

    public void open(Player player, String tab) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
            player.sendMessage(Component.text(HubSecurity.RAID_DENIED, NamedTextColor.RED));
            return;
        }
        String active = normalizeTab(tab);
        if (HubCatalog.isOpCategory(active) && !hasVisibleOpEntries(player)) {
            active = HubCatalog.HOME;
        }
        Holder holder = new Holder(active);
        Inventory inventory = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inventory;
        fill(player, inventory);
        player.openInventory(inventory);
    }

    public void refresh(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getHolder() instanceof Holder) {
            fill(player, top);
        }
    }

    public static String normalizeTab(String tab) {
        if (tab == null || tab.isBlank() || HubCatalog.HOME.equalsIgnoreCase(tab)) {
            return HubCatalog.HOME;
        }
        return HubCatalog.category(tab).map(HubCategory::id).orElse(HubCatalog.HOME);
    }

    private void fill(Player player, Inventory inventory) {
        Holder holder = inventory.getHolder() instanceof Holder h ? h : null;
        String active = holder == null ? HubCatalog.HOME : holder.activeTab();
        if (HubCatalog.isOpCategory(active) && !hasVisibleOpEntries(player)) {
            active = HubCatalog.HOME;
            if (holder != null) {
                holder.activeTab(active);
            }
        }

        ItemStack filler = GuiUtil.filler();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }

        int pending = dashboard == null
                ? MailboxIcons.pendingCount(player)
                : dashboard.cachedMailboxPending(player.getUniqueId());
        HubDashboard snapshot = dashboard == null
                ? HubDashboard.unknown("オーバーワールド", Bukkit.getOnlinePlayers().size())
                : dashboard.snapshot(player, () -> refresh(player));

        drawTabs(inventory, active);
        drawSeparators(inventory, active);
        int page = 0;
        int totalPages = 1;
        if (HubCatalog.HOME.equals(active)) {
            drawHome(inventory, player, pending);
        } else {
            int requestedPage = holder == null ? 0 : holder.page();
            int[] pageInfo = drawCategory(inventory, player, active, requestedPage, pending);
            page = pageInfo[0];
            totalPages = pageInfo[1];
            if (holder != null) {
                holder.page(page);
            }
        }
        drawStatusBar(inventory, player, active, page, totalPages, pending, snapshot);

        if ((pending == MailboxIcons.UNKNOWN || !snapshot.balanceKnown())
                && holder != null
                && !holder.retryScheduled) {
            holder.retryScheduled = true;
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                holder.retryScheduled = false;
                                if (player.isOnline()
                                        && player.getOpenInventory().getTopInventory().getHolder()
                                                == holder) {
                                    refresh(player);
                                }
                            },
                            20L);
        }
    }

    private void drawTabs(Inventory inventory, String active) {
        List<HubCategory> categories = HubCatalog.playerCategories();
        for (int index = 0; index < TAB_SLOTS.length && index < categories.size(); index++) {
            HubCategory category = categories.get(index);
            boolean selected = category.id().equals(active);
            inventory.setItem(TAB_SLOTS[index], tabItem(category, selected));
        }
    }

    private ItemStack tabItem(HubCategory category, boolean selected) {
        ItemStack stack =
                GuiUtil.button(
                        actionKey,
                        material(category.material()),
                        "tab:" + category.id(),
                        category.shortTitle(),
                        selected ? NamedTextColor.GOLD : NamedTextColor.AQUA,
                        List.of(category.title(), selected ? "選択中" : category.description()));
        if (selected) {
            setGlint(stack, true);
        }
        return stack;
    }

    private void drawSeparators(Inventory inventory, String active) {
        boolean home = HubCatalog.HOME.equals(active);
        Material base = home
                ? Material.LIGHT_BLUE_STAINED_GLASS_PANE
                : Material.GRAY_STAINED_GLASS_PANE;
        for (int index = 0; index < 9; index++) {
            inventory.setItem(9 + index, pane(base));
        }
        if (home) {
            return;
        }
        List<HubCategory> categories = HubCatalog.playerCategories();
        for (int index = 0; index < categories.size(); index++) {
            if (categories.get(index).id().equals(active)) {
                inventory.setItem(9 + index, pane(Material.LIME_STAINED_GLASS_PANE));
                break;
            }
        }
    }

    private int[] drawCategory(
            Inventory inventory, Player player, String categoryId, int requestedPage, int pending) {
        List<HubCatalog.Entry> visibleEntries = new ArrayList<>();
        for (HubCatalog.Entry entry : HubCatalog.entriesIn(categoryId)) {
            if (visible(player, entry)) {
                visibleEntries.add(entry);
            }
        }
        int pageSize = CONTENT_SLOTS.length;
        int totalPages = Math.max(1, (visibleEntries.size() + pageSize - 1) / pageSize);
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));
        int start = page * pageSize;
        for (int i = 0; i < pageSize && start + i < visibleEntries.size(); i++) {
            place(inventory, CONTENT_SLOTS[i], visibleEntries.get(start + i), pending);
        }
        return new int[] {page, totalPages};
    }

    private void drawHome(Inventory inventory, Player player, int pending) {
        int index = 0;
        for (String id : HubCatalog.HOME_RECOMMENDED) {
            Optional<HubCatalog.Entry> found = HubCatalog.byId(id);
            if (found.isEmpty()) {
                continue;
            }
            HubCatalog.Entry entry = found.get();
            if (!visible(player, entry)) {
                continue;
            }
            if (index >= HOME_SLOTS.length) {
                break;
            }
            place(inventory, HOME_SLOTS[index], entry, pending);
            index++;
        }
        if (pending > 0) {
            inventory.setItem(
                    HOME_MAIL_SLOT,
                    MailboxIcons.claimButton(actionKey, pending, "cmd:fugu_claim"));
        }
    }

    private void drawStatusBar(
            Inventory inventory,
            Player player,
            String active,
            int page,
            int totalPages,
            int pending,
            HubDashboard snapshot) {
        ItemStack home =
                GuiUtil.button(
                        actionKey,
                        Material.NETHER_STAR,
                        "tab:home",
                        "ホーム",
                        NamedTextColor.GOLD,
                        List.of("9つのカテゴリの入口"));
        if (HubCatalog.HOME.equals(active)) {
            setGlint(home, true);
        }
        inventory.setItem(45, home);

        boolean known = snapshot != null && snapshot.balanceKnown();
        String balanceText = snapshot == null ? "確認中..." : snapshot.balanceText();
        inventory.setItem(
                46,
                GuiUtil.button(
                        actionKey,
                        Material.GOLD_INGOT,
                        "cmd:fugu_balance",
                        "所持コイン",
                        known ? NamedTextColor.GOLD : NamedTextColor.YELLOW,
                        List.of("残高: " + balanceText, "クリックで残高を表示")));

        inventory.setItem(
                47, MailboxIcons.claimButton(actionKey, pending, "cmd:fugu_claim"));

        String dayText = snapshot == null
                ? "Day 1 (+0%)"
                : "Day " + snapshot.serverDay() + " (+" + snapshot.difficultyPercent() + "%)";
        inventory.setItem(
                48,
                GuiUtil.button(
                        actionKey,
                        Material.CLOCK,
                        "cmd:difficulty",
                        "稼働日・モブ強化",
                        NamedTextColor.AQUA,
                        List.of(dayText, "クリックで難易度を表示")));

        if (totalPages > 1 && page > 0) {
            inventory.setItem(
                    49,
                    GuiUtil.button(
                            actionKey,
                            Material.ARROW,
                            "page:prev",
                            "前のページ",
                            NamedTextColor.AQUA,
                            List.of((page + 1) + " / " + totalPages + " ページ", "クリックで前のページへ")));
        }
        if (totalPages > 1 && page + 1 < totalPages) {
            inventory.setItem(
                    50,
                    GuiUtil.button(
                            actionKey,
                            Material.ARROW,
                            "page:next",
                            "次のページ",
                            NamedTextColor.AQUA,
                            List.of((page + 1) + " / " + totalPages + " ページ", "クリックで次のページへ")));
        }
        if (hasVisibleOpEntries(player)) {
            ItemStack opTab =
                    GuiUtil.button(
                            actionKey,
                            Material.COMMAND_BLOCK,
                            "tab:admin",
                            "OP専用・管理",
                            NamedTextColor.RED,
                            List.of("OP権限者専用メニュー", "クリックで管理項目を表示"));
            ItemMeta meta = opTab.getItemMeta();
            meta.displayName(
                    Component.text("OP専用・管理", NamedTextColor.RED)
                            .decoration(TextDecoration.ITALIC, false)
                            .decoration(TextDecoration.BOLD, true));
            opTab.setItemMeta(meta);
            if ("admin".equals(active)) {
                setGlint(opTab, true);
            }
            inventory.setItem(51, opTab);
        }

        inventory.setItem(
                53,
                GuiUtil.button(
                        actionKey,
                        Material.BARRIER,
                        "close",
                        "閉じる",
                        NamedTextColor.RED,
                        List.of("メニューを閉じる")));
    }

    private void place(Inventory inventory, int slot, HubCatalog.Entry entry, int pending) {
        String action = "cmd:" + entry.id();
        if ("MAILBOX_STATE".equals(entry.iconKind())) {
            if ("fugu_mailbox".equals(entry.id())) {
                inventory.setItem(slot, MailboxIcons.listButton(actionKey, pending, action));
            } else {
                inventory.setItem(slot, MailboxIcons.claimButton(actionKey, pending, action));
            }
            return;
        }
        List<String> lore = new ArrayList<>();
        if (entry.opOnly()) {
            lore.add("※ OP専用コマンド");
        }
        lore.add(entry.summary());
        lore.add(entry.detail());
        lore.add(entry.commandHint() + (entry.keepOpen() ? "（開いたまま）" : ""));
        String displayTitle = entry.opOnly() ? "[OP専用] " + entry.title() : entry.title();
        NamedTextColor titleColor = entry.opOnly() ? NamedTextColor.RED : NamedTextColor.AQUA;
        inventory.setItem(
                slot,
                GuiUtil.button(
                        actionKey,
                        material(entry.material()),
                        action,
                        displayTitle,
                        titleColor,
                        lore));
    }

    public static boolean hasVisibleOpEntries(Player player) {
        if (player == null) {
            return false;
        }
        for (HubCatalog.Entry entry : HubCatalog.entries()) {
            if (entry.opOnly() && visible(player, entry)) {
                return true;
            }
        }
        return false;
    }

    /**
     * B-304: {@code adventure_hub} のみ実効可用性で絞る純粋ゲート（SPI 未登録・例外時は Fail-Closed）。
     * 広場エントリ以外は常に許可し、通常のプラグイン／権限判定に委ねる。
     */
    static boolean plazaGateAllows(String entryId, PlazaAvailabilitySpi spi, UUID playerId) {
        if (!"adventure_hub".equals(entryId)) {
            return true;
        }
        try {
            return spi != null
                    && playerId != null
                    && spi.isPlazaAvailable()
                    && spi.isPlazaAvailableFor(playerId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static PlazaAvailabilitySpi loadPlazaSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(PlazaAvailabilitySpi.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean visible(Player player, HubCatalog.Entry entry) {
        if (player == null || entry == null) {
            return false;
        }
        if ("adventure_hub".equals(entry.id())
                && !plazaGateAllows(entry.id(), loadPlazaSpi(), player.getUniqueId())) {
            return false;
        }
        boolean pluginBacked = entry.plugin() != null && !entry.plugin().isBlank();
        if (pluginBacked
                && !matchesAnyPlugin(
                        name -> {
                            Plugin other = Bukkit.getPluginManager().getPlugin(name);
                            return other != null && other.isEnabled();
                        },
                        entry.plugin())) {
            return false;
        }
        if (!matchesPermission(
                entry.opOnly(), player.isOp(), player::hasPermission, entry.permission())) {
            return false;
        }
        if (entry.command() == null
                || entry.command().isBlank()
                || "close".equals(entry.command())
                || "noop".equals(entry.command())) {
            return true;
        }
        if (pluginBacked) {
            // Paper Brigadier commands (for example FuguCombat's /class) are not visible through
            // Bukkit.getPluginCommand. The enabled-plugin check above is the source of truth.
            return true;
        }
        String root = entry.command().split(" ")[0].toLowerCase(Locale.ROOT);
        return Bukkit.getPluginCommand(root) != null
                || Bukkit.getCommandMap().getCommand(root) != null;
    }

    static boolean matchesAnyPlugin(Predicate<String> enabledCheck, String pluginSpec) {
        if (pluginSpec == null || pluginSpec.isBlank()) {
            return true;
        }
        if (pluginSpec.indexOf('|') < 0) {
            return enabledCheck.test(pluginSpec);
        }
        for (String token : pluginSpec.split("\\|")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty() && enabledCheck.test(trimmed)) {
                return true;
            }
        }
        return false;
    }

    static boolean matchesPermission(
            boolean opOnly,
            boolean isOp,
            Predicate<String> hasPermission,
            String permissionSpec) {
        if (opOnly) {
            if (permissionSpec == null
                    || permissionSpec.isBlank()
                    || "OP_ONLY".equals(permissionSpec)) {
                return isOp;
            }
            if (permissionSpec.indexOf('|') < 0) {
                return hasPermission.test(permissionSpec);
            }
            for (String token : permissionSpec.split("\\|")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty() && hasPermission.test(trimmed)) {
                    return true;
                }
            }
            return false;
        }
        return permissionSpec == null
                || permissionSpec.isBlank()
                || hasPermission.test(permissionSpec);
    }

    private static Material material(String name) {
        try {
            return Material.valueOf(name);
        } catch (RuntimeException ex) {
            return Material.PAPER;
        }
    }

    private static ItemStack pane(Material material) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
    }

    private static void setGlint(ItemStack stack, boolean glint) {
        ItemMeta meta = stack.getItemMeta();
        meta.setEnchantmentGlintOverride(glint);
        stack.setItemMeta(meta);
    }

    public String readAction(ItemStack stack) {
        return GuiUtil.readAction(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public HubDashboardService dashboard() {
        return dashboard;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        private String activeTab;
        private int page;
        private boolean retryScheduled;

        public Holder(String activeTab) {
            this.activeTab = HubGui.normalizeTab(activeTab);
            this.page = 0;
        }

        public String activeTab() {
            return activeTab;
        }

        public void activeTab(String activeTab) {
            String normalized = HubGui.normalizeTab(activeTab);
            if (!normalized.equals(this.activeTab)) {
                this.page = 0;
            }
            this.activeTab = normalized;
        }

        public int page() {
            return page;
        }

        public void page(int page) {
            this.page = Math.max(0, page);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
