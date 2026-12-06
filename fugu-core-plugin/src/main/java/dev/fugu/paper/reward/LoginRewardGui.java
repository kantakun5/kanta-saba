package dev.fugu.paper.reward;

import dev.fugu.paper.menu.MailboxIcons;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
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
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Announcement-style login reward GUI (D-032 / DEF-002 thin). */
public final class LoginRewardGui {
    public static final Component TITLE =
            Component.text("ログイン報酬", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    public static final String ACTION_CLAIM = "claim";
    public static final String ACTION_CLAIM_ALL = "claim_all";
    public static final String ACTION_MAILBOX = "mailbox";
    public static final String ACTION_CLOSE = "close";
    static final int FIRST_DAY_SLOT = 18;
    static final int LAST_DAY_SLOT = 25;
    static final int MAX_DAY_SLOTS = LAST_DAY_SLOT - FIRST_DAY_SLOT + 1;
    static final int CLOSE_SLOT = 26;
    static final int MAILBOX_SLOT = 8;

    public record DaySlot(int slot, String title, String lore, boolean overflow) {}

    private final JavaPlugin plugin;
    private final LoginRewardService service;
    private final NamespacedKey actionKey;
    private final ToIntFunction<Player> mailboxPending;
    private final Consumer<Player> openMailbox;

    public LoginRewardGui(JavaPlugin plugin, LoginRewardService service) {
        this(plugin, service, null, null);
    }

    public LoginRewardGui(
            JavaPlugin plugin,
            LoginRewardService service,
            ToIntFunction<Player> mailboxPending,
            Consumer<Player> openMailbox) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "loginreward_action");
        this.mailboxPending = mailboxPending;
        this.openMailbox = openMailbox;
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

    public void triggerMailbox(Player player) {
        if (openMailbox != null) {
            openMailbox.accept(player);
        } else {
            dev.fugu.paper.menu.MenuItems.run(plugin, player, "fugu");
        }
    }

    private void fill(Player player, Inventory inv) {
        inv.clear();
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        var status = service.status(playerId);
        List<LocalDate> unclaimed = status.unclaimed();

        inv.setItem(4, infoItem(status));
        int pendingMail = mailboxPending == null ? 0 : mailboxPending.applyAsInt(player);
        if (pendingMail > 0) {
            inv.setItem(
                    MAILBOX_SLOT,
                    MailboxIcons.button(
                            actionKey,
                            ACTION_MAILBOX,
                            "郵便受けを開く",
                            true,
                            List.of("未受取郵便 " + pendingMail + " 件", "クリックで受け取り画面へ")));
        }

        if (unclaimed.isEmpty()) {
            inv.setItem(13, doneItem());
        } else {
            inv.setItem(
                    11,
                    actionItem(Material.PAPER, ACTION_CLAIM, "きょうの報酬を受け取る", NamedTextColor.GREEN, unclaimed));
            inv.setItem(
                    15,
                    actionItem(
                            Material.CHEST,
                            ACTION_CLAIM_ALL,
                            "まとめて受け取る（" + unclaimed.size() + "日）",
                            NamedTextColor.AQUA,
                            unclaimed));
        }

        for (DaySlot daySlot : layoutDaySlots(unclaimed)) {
            inv.setItem(daySlot.slot(), dayItem(daySlot));
        }
        // Keep CLOSE_SLOT (26) last and never overwrite it with unclaimed day slots.
        inv.setItem(
                CLOSE_SLOT, actionItem(Material.BARRIER, ACTION_CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    static List<DaySlot> layoutDaySlots(List<LocalDate> unclaimed) {
        if (unclaimed == null || unclaimed.isEmpty()) {
            return List.of();
        }
        List<DaySlot> out = new ArrayList<>();
        if (unclaimed.size() <= MAX_DAY_SLOTS) {
            for (int i = 0; i < unclaimed.size(); i++) {
                out.add(new DaySlot(FIRST_DAY_SLOT + i, unclaimed.get(i).toString(), "未受取", false));
            }
            return List.copyOf(out);
        }
        int visibleDays = MAX_DAY_SLOTS - 1;
        for (int i = 0; i < visibleDays; i++) {
            out.add(new DaySlot(FIRST_DAY_SLOT + i, unclaimed.get(i).toString(), "未受取", false));
        }
        int extra = unclaimed.size() - visibleDays;
        out.add(
                new DaySlot(
                        LAST_DAY_SLOT,
                        "+" + extra + "日",
                        "未受取合計 " + unclaimed.size() + "日",
                        true));
        return List.copyOf(out);
    }

    private ItemStack infoItem(LoginRewardService.Status status) {
        ItemStack stack = new ItemStack(Material.BOOK);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text("お知らせ", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("period " + status.currentPeriod(), NamedTextColor.GRAY));
        lore.add(
                Component.text(
                        "連続 "
                                + status.consecutiveStreak()
                                + "日（猶予あり） / 累計 "
                                + status.cumulativeDays()
                                + "日",
                        NamedTextColor.WHITE));
        lore.add(
                Component.text(
                        "Rare7 "
                                + (status.rareMilestoneDone() ? "済" : status.cumulativeDays() + "/7")
                                + " · Epic30 "
                                + (status.epicMilestoneDone() ? "済" : status.cumulativeDays() + "/30"),
                        NamedTextColor.AQUA));
        lore.add(Component.text("未受取 " + status.unclaimed().size() + "日", NamedTextColor.GOLD));
        lore.add(Component.empty());
        lore.add(Component.text("コモン×1 + " + service.uncommonChancePercent() + "% アンコモン", NamedTextColor.DARK_GRAY));
        lore.add(Component.text("累計7→Rare / 30→Epic", NamedTextColor.DARK_GRAY));
        lore.add(Component.text("Tokyo 02:00 区切り", NamedTextColor.DARK_GRAY));
        meta.lore(lore);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack doneItem() {
        ItemStack stack = new ItemStack(Material.LIME_DYE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("受け取り待ちなし", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(Component.text("また明日ね", NamedTextColor.GRAY)));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack dayItem(DaySlot daySlot) {
        ItemStack stack = new ItemStack(daySlot.overflow() ? Material.CLOCK : Material.SUNFLOWER);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text(
                                daySlot.title(),
                                daySlot.overflow() ? NamedTextColor.AQUA : NamedTextColor.YELLOW)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(Component.text(daySlot.lore(), NamedTextColor.GOLD)));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack actionItem(
            Material material, String action, String name, NamedTextColor color, List<LocalDate> unclaimed) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        if (!unclaimed.isEmpty()) {
            lore.add(Component.text("古い日から受け取り", NamedTextColor.GRAY));
            int show = Math.min(3, unclaimed.size());
            for (int i = 0; i < show; i++) {
                lore.add(Component.text("· " + unclaimed.get(i), NamedTextColor.DARK_GRAY));
            }
            if (unclaimed.size() > show) {
                lore.add(Component.text("…他 " + (unclaimed.size() - show) + "日", NamedTextColor.DARK_GRAY));
            }
            lore.add(Component.empty());
            lore.add(Component.text("クリックで受け取る → /fugu claim", NamedTextColor.AQUA));
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    public String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    public LoginRewardService service() {
        return service;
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
