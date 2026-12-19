package dev.fugu.gacha;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** 3-reel gacha GUI — result fixed server-side first (D-027); presentation + one paid reroll. */
public final class GachaReelGui {
    public static final Component TITLE =
            Component.text("ガチャ", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int SLOT_ITEM = 11;
    static final int SLOT_ENCHANT = 13;
    static final int SLOT_LEVEL = 15;
    static final int SLOT_CLAIM = 22;
    static final int SLOT_REROLL = 24;
    static final int SLOT_REROLL_FULL = 10;
    static final int SLOT_REROLL_ITEM = 12;
    static final int SLOT_REROLL_ENCHANT = 14;
    static final int SLOT_REROLL_LEVEL = 16;
    static final int SLOT_REROLL_CANCEL = 22;

    private final JavaPlugin plugin;
    private final GachaPullService pullService;

    public GachaReelGui(JavaPlugin plugin, GachaPullService pullService) {
        this.plugin = plugin;
        this.pullService = pullService;
    }

    public void open(Player player, GachaSessionStore.Session session) {
        Holder holder = new Holder(session.playerId());
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        holder.phase = Phase.SPINNING;
        holder.rarity = rarityOf(session);
        holder.timeline = timelineOf(session);
        fillSpinning(inv, holder.rarity);
        player.openInventory(inv);
        startStaggeredReveal(player, holder, session);
    }

    /** After a paid reroll mutates the session — replay spin for the new result. */
    public void replayAfterReroll(Player player, GachaSessionStore.Session session) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder)
                || !holder.playerId.equals(session.playerId())) {
            open(player, session);
            return;
        }
        cancelTasks(player, holder);
        holder.itemStopped = false;
        holder.enchantStopped = false;
        holder.levelStopped = false;
        holder.fakeoutStarted = false;
        holder.fakeoutUpgraded = false;
        holder.phase = Phase.SPINNING;
        holder.rarity = rarityOf(session);
        holder.timeline = timelineOf(session);
        fillSpinning(holder.inventory, holder.rarity);
        startStaggeredReveal(player, holder, session);
    }

    public void showRerollMenu(Player player) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        GachaSessionStore.Session session = pullService.sessions().get(player.getUniqueId());
        if (session == null || session.rerollUsed() || !pullService.rerollEnabled()) {
            return;
        }
        hideBossBar(player, holder);
        holder.phase = Phase.REROLL_PICK;
        Inventory inv = holder.inventory;
        inv.clear();
        GachaTicketItems.Rarity rarity = rarityOf(session);
        GachaRerollCosts costs = pullService.rerollCosts();
        inv.setItem(
                SLOT_REROLL_FULL,
                button(
                        Material.NETHER_STAR,
                        "全部を引き直す",
                        NamedTextColor.LIGHT_PURPLE,
                        "アイテム・エンチャ・レベル全部",
                        "費用 " + costs.formatCoin(costs.cost(rarity, GachaRerollMode.FULL)),
                        "（この開封で1回のみ）"));
        inv.setItem(
                SLOT_REROLL_ITEM,
                button(
                        Material.CHEST,
                        "アイテムだけ",
                        NamedTextColor.WHITE,
                        "アイテムリールのみ引き直し",
                        "費用 " + costs.formatCoin(costs.cost(rarity, GachaRerollMode.ITEM))));
        inv.setItem(
                SLOT_REROLL_ENCHANT,
                button(
                        Material.ENCHANTED_BOOK,
                        "エンチャだけ",
                        NamedTextColor.AQUA,
                        "エンチャントリールのみ引き直し",
                        "費用 " + costs.formatCoin(costs.cost(rarity, GachaRerollMode.ENCHANT))));
        inv.setItem(
                SLOT_REROLL_LEVEL,
                button(
                        Material.EXPERIENCE_BOTTLE,
                        "レベルだけ",
                        NamedTextColor.GOLD,
                        "レベルリールのみ引き直し",
                        "費用 " + costs.formatCoin(costs.cost(rarity, GachaRerollMode.LEVEL))));
        inv.setItem(
                SLOT_REROLL_CANCEL,
                button(Material.BARRIER, "やめる", NamedTextColor.RED, "再抽選せず結果に戻る"));
        fillDecor(inv, rarity);
    }

    public void backToReveal(Player player) {
        GachaSessionStore.Session session = pullService.sessions().get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder)
                || !holder.playerId.equals(session.playerId())) {
            return;
        }
        hideBossBar(player, holder);
        holder.phase = Phase.REVEALED;
        paintReveal(holder.inventory, session, player);
    }

    private void startStaggeredReveal(
            Player player, Holder holder, GachaSessionStore.Session session) {
        GachaReelCeremony.Timeline timeline =
                holder.timeline != null ? holder.timeline : timelineOf(session);
        holder.timeline = timeline;
        if (holder.rarity == null) {
            holder.rarity = rarityOf(session);
        }
        showOpening(player, holder);
        AtomicInteger tick = new AtomicInteger();
        BukkitTask task =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    if (holder.phase != Phase.SPINNING) {
                                        cancelTasks(player, holder);
                                        return;
                                    }
                                    try {
                                        int t = tick.getAndIncrement();
                                        updateBarProgress(player, holder, t, timeline.totalTicks());
                                        if (!holder.itemStopped) {
                                            holder.inventory.setItem(
                                                    SLOT_ITEM, spinItem(Material.CHEST, "アイテム…"));
                                        }
                                        if (!holder.enchantStopped) {
                                            holder.inventory.setItem(
                                                    SLOT_ENCHANT,
                                                    spinItem(Material.ENCHANTED_BOOK, "エンチャント…"));
                                        }
                                        if (!holder.levelStopped) {
                                            holder.inventory.setItem(
                                                    SLOT_LEVEL,
                                                    spinItem(Material.EXPERIENCE_BOTTLE, "レベル…"));
                                        }
                                        if (player.isOnline() && t % 2 == 0) {
                                            GachaFx.tickSpin(player, t, timeline.totalTicks());
                                        }
                                        if (timeline.fakeoutStart() >= 0
                                                && t >= timeline.fakeoutStart()
                                                && !holder.fakeoutStarted) {
                                            holder.fakeoutStarted = true;
                                            applyFakeoutBar(holder, false);
                                            if (player.isOnline()) {
                                                GachaFx.heldFakeout(
                                                        player, false, holder.rarity, plugin);
                                            }
                                        }
                                        if (timeline.fakeoutUpgrade() >= 0
                                                && t >= timeline.fakeoutUpgrade()
                                                && !holder.fakeoutUpgraded) {
                                            holder.fakeoutUpgraded = true;
                                            applyFakeoutBar(holder, true);
                                            if (player.isOnline()) {
                                                GachaFx.heldFakeout(
                                                        player, true, holder.rarity, plugin);
                                            }
                                        }
                                        if (t >= timeline.itemStop() && !holder.itemStopped) {
                                            holder.itemStopped = true;
                                            paintItem(holder.inventory, session);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 0, timeline.dramatic());
                                                ActionBarOutbox.show(
                                                        "FuguGacha",
                                                        player,
                                                        Component.text(
                                                                "① アイテム確定！",
                                                                GachaReelCeremony.titleColor(
                                                                        holder.rarity)));
                                            }
                                        }
                                        if (t >= timeline.enchantStop() && !holder.enchantStopped) {
                                            holder.enchantStopped = true;
                                            paintEnchant(holder.inventory, session);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 1, timeline.dramatic());
                                                ActionBarOutbox.show(
                                                        "FuguGacha",
                                                        player,
                                                        Component.text(
                                                                "② エンチャント確定！",
                                                                GachaReelCeremony.titleColor(
                                                                        holder.rarity)));
                                            }
                                        }
                                        if (t >= timeline.levelStop() && !holder.levelStopped) {
                                            holder.levelStopped = true;
                                            paintLevel(holder.inventory, session);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 2, timeline.dramatic());
                                                ActionBarOutbox.show(
                                                        "FuguGacha",
                                                        player,
                                                        Component.text(
                                                                "③ レベル確定！",
                                                                GachaReelCeremony.titleColor(
                                                                        holder.rarity)));
                                            }
                                            finishReveal(player, holder, session);
                                            cancelTasks(player, holder);
                                        }
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .warning("gacha reel tick failed: " + ex.getMessage());
                                        try {
                                            finishReveal(player, holder, session);
                                        } catch (RuntimeException ignored) {
                                            holder.phase = Phase.REVEALED;
                                        }
                                        cancelTasks(player, holder);
                                    }
                                },
                                0L,
                                1L);
        holder.spinTask = task;
    }

    private void showOpening(Player player, Holder holder) {
        if (player == null || !player.isOnline()) {
            return;
        }
        GachaTicketItems.Rarity rarity =
                holder.rarity != null ? holder.rarity : GachaTicketItems.Rarity.DIRT;
        try {
            player.showTitle(
                    Title.title(
                            Component.text(GachaReelCeremony.OPENING_TITLE, NamedTextColor.GOLD),
                            Component.text(
                                    GachaReelCeremony.openingSubtitle(
                                            GachaReelCeremony.rarityLabelPlain(rarity)),
                                    NamedTextColor.WHITE),
                            Title.Times.times(
                                    Duration.ofMillis(150),
                                    Duration.ofMillis(700),
                                    Duration.ofMillis(200))));
        } catch (RuntimeException ignored) {
            // Title is decorative; the reel itself still runs.
        }
        hideBossBar(player, holder);
        try {
            BossBar bar =
                    BossBar.bossBar(
                            Component.text(
                                    GachaReelCeremony.SPINNING_BAR_TEXT,
                                    GachaReelCeremony.titleColor(rarity)),
                            0f,
                            GachaReelCeremony.bossBarColor(rarity),
                            BossBar.Overlay.PROGRESS);
            holder.bossBar = bar;
            player.showBossBar(bar);
        } catch (RuntimeException ignored) {
            holder.bossBar = null;
        }
    }

    private static void updateBarProgress(Player player, Holder holder, int tick, int totalTicks) {
        if (player == null || holder == null || holder.bossBar == null) {
            return;
        }
        try {
            holder.bossBar.progress(GachaReelCeremony.progress(tick + 1, totalTicks));
        } catch (RuntimeException ignored) {
            // Boss bar is decorative; never break the reel for it.
        }
    }

    private static void applyFakeoutBar(Holder holder, boolean upgraded) {
        if (holder == null || holder.bossBar == null) {
            return;
        }
        try {
            if (upgraded) {
                holder.bossBar.name(
                        Component.text(
                                GachaReelCeremony.FAKEOUT_UPGRADE_TITLE, NamedTextColor.GOLD));
                holder.bossBar.color(BossBar.Color.YELLOW);
            } else {
                holder.bossBar.name(
                        Component.text(
                                GachaReelCeremony.FAKEOUT_START_TITLE,
                                NamedTextColor.LIGHT_PURPLE));
                holder.bossBar.color(BossBar.Color.PURPLE);
            }
        } catch (RuntimeException ignored) {
            // Boss bar is decorative; never break the reel for it.
        }
    }

    static void hideBossBar(Player player, Holder holder) {
        if (holder == null || holder.bossBar == null) {
            return;
        }
        BossBar bar = holder.bossBar;
        holder.bossBar = null;
        if (player == null) {
            return;
        }
        try {
            player.hideBossBar(bar);
        } catch (RuntimeException ignored) {
            // Offline players drop boss bars server-side anyway.
        }
    }

    /**
     * Close cleanup (B-290): stops the spin task, hides the boss bar, and keeps the
     * long-standing interruption message while spinning. Safe for null/offline players.
     */
    public void onInventoryClosed(Player player, Holder holder) {
        if (holder == null) {
            return;
        }
        boolean spinning = holder.phase == Phase.SPINNING;
        cancelTasks(player, holder);
        if (spinning && player != null && player.isOnline()) {
            player.sendMessage("§eガチャ演出を中断しました — /gacha resume で再開できます");
            try {
                player.clearTitle();
            } catch (RuntimeException ignored) {
                // Title cleanup is best-effort; the message above is the durable signal.
            }
        }
    }

    public void abortSpinOnClose(Player player, Holder holder) {
        onInventoryClosed(player, holder);
    }

    private void finishReveal(Player player, Holder holder, GachaSessionStore.Session session) {
        holder.phase = Phase.REVEALED;
        hideBossBar(player, holder);
        pullService.sessions().markRevealed(player.getUniqueId());
        GachaSessionStore.Session latest = pullService.sessions().get(player.getUniqueId());
        if (latest == null) {
            latest = session.withRevealed(true);
        }
        paintReveal(holder.inventory, latest, player);
        // B-279 B-10 (EC89): the "上振れ" fanfare/notification follows the actual upside roll
        // only — a pity-forced result is not an upside. B-290: the held-ticket celebration
        // (title/fanfare/fireworks) replaces the single reveal tone on this path.
        GachaFx.revealHeldTicket(player, latest, plugin);
        if (latest.upside()) {
            player.sendMessage("§6✦ 上振れ！");
        }
    }

    private void paintReveal(Inventory inv, GachaSessionStore.Session session, Player player) {
        inv.clear();
        paintItem(inv, session);
        paintEnchant(inv, session);
        paintLevel(inv, session);
        inv.setItem(SLOT_CLAIM, claimButton());
        if (pullService.rerollEnabled() && !session.rerollUsed()) {
            GachaTicketItems.Rarity rarity =
                    GachaTicketItems.Rarity.parse(session.ticketRarity())
                            .orElse(GachaTicketItems.Rarity.DIRT);
            inv.setItem(
                    SLOT_REROLL,
                    button(
                            Material.ENDER_EYE,
                            "再抽選",
                            NamedTextColor.LIGHT_PURPLE,
                            "全部 or リール1本を引き直し",
                            "土基準×レア倍率・開封1回",
                            "例) 全部 "
                                    + pullService
                                            .rerollCosts()
                                            .formatCoin(
                                                    pullService.rerollCostMinor(
                                                            rarity, GachaRerollMode.FULL))));
        }
        if (session.freeSpin()) {
            inv.setItem(
                    4,
                    button(Material.GOLDEN_APPLE, "無料スピン", NamedTextColor.GOLD, "チケット消費なしの幸運回"));
        }
        fillDecor(inv, rarityOf(session));
    }

    private static void paintItem(Inventory inv, GachaSessionStore.Session session) {
        Material mat;
        try {
            mat = Material.valueOf(session.materialName());
        } catch (IllegalArgumentException ex) {
            mat = Material.PAPER;
        }
        inv.setItem(
                SLOT_ITEM,
                labeled(mat, GachaJaNames.materialFromName(session.materialName()), NamedTextColor.WHITE));
    }

    private static void paintEnchant(Inventory inv, GachaSessionStore.Session session) {
        Component enchName = GachaPullService.enchantComponent(session);
        inv.setItem(
                SLOT_ENCHANT,
                labeled(
                        Material.ENCHANTED_BOOK,
                        enchName.append(Component.text(" " + session.level())),
                        NamedTextColor.AQUA));
    }

    private static void paintLevel(Inventory inv, GachaSessionStore.Session session) {
        inv.setItem(
                SLOT_LEVEL,
                labeled(
                        Material.EXPERIENCE_BOTTLE,
                        Component.text(
                                "Lv "
                                        + session.level()
                                        + (session.upside() ? " 上振れ" : " 主帯")
                                        + (session.pityForced() ? " /天井" : "")),
                        NamedTextColor.GOLD));
    }

    private static void fillSpinning(Inventory inv, GachaTicketItems.Rarity rarity) {
        inv.clear();
        inv.setItem(SLOT_ITEM, spinItem(Material.CHEST, "アイテム…"));
        inv.setItem(SLOT_ENCHANT, spinItem(Material.ENCHANTED_BOOK, "エンチャント…"));
        inv.setItem(SLOT_LEVEL, spinItem(Material.EXPERIENCE_BOTTLE, "レベル…"));
        inv.setItem(SLOT_CLAIM, label(Material.CLOCK, "抽選中…", NamedTextColor.GRAY));
        fillDecor(inv, rarity);
    }

    /** Calm stained-glass panes in the blank slots (grey/brown, rarity-tinted corners). */
    private static void fillDecor(Inventory inv, GachaTicketItems.Rarity rarity) {
        Material corner = rarityGlass(rarity);
        for (int slot = 0; slot < inv.getSize(); slot++) {
            if (inv.getItem(slot) != null) {
                continue;
            }
            Material pane;
            if (slot == 0 || slot == 8 || slot == 18 || slot == 26) {
                pane = corner;
            } else if (slot % 4 == 0) {
                pane = Material.BROWN_STAINED_GLASS_PANE;
            } else {
                pane = Material.GRAY_STAINED_GLASS_PANE;
            }
            inv.setItem(slot, labeled(pane, Component.text(""), NamedTextColor.DARK_GRAY));
        }
    }

    private static Material rarityGlass(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return Material.GRAY_STAINED_GLASS_PANE;
        }
        return switch (rarity) {
            case UNCOMMON, MORIMORI -> Material.GREEN_STAINED_GLASS_PANE;
            case RARE -> Material.BLUE_STAINED_GLASS_PANE;
            case EPIC, ULTIMATE -> Material.PURPLE_STAINED_GLASS_PANE;
            case LEGENDARY -> Material.YELLOW_STAINED_GLASS_PANE;
            case GODLIKE -> Material.CYAN_STAINED_GLASS_PANE;
            case GOKUJO -> Material.RED_STAINED_GLASS_PANE;
            default -> Material.GRAY_STAINED_GLASS_PANE;
        };
    }

    static GachaTicketItems.Rarity rarityOf(GachaSessionStore.Session session) {
        if (session == null) {
            return GachaTicketItems.Rarity.DIRT;
        }
        return GachaTicketItems.Rarity.parse(session.ticketRarity())
                .orElse(GachaTicketItems.Rarity.DIRT);
    }

    private static GachaReelCeremony.Timeline timelineOf(GachaSessionStore.Session session) {
        if (session == null) {
            return GachaReelCeremony.timelineFor(GachaTicketItems.Rarity.DIRT, false, false, false);
        }
        return GachaReelCeremony.timelineFor(
                rarityOf(session), session.upside(), session.pityForced(), session.freeSpin());
    }

    private static void cancelTasks(Player player, Holder holder) {
        if (holder == null) {
            return;
        }
        if (holder.spinTask != null) {
            try {
                holder.spinTask.cancel();
            } catch (RuntimeException ignored) {
                // Task may already be finished; clearing below is what matters.
            }
            holder.spinTask = null;
        }
        hideBossBar(player, holder);
    }

    private static ItemStack claimButton() {
        return button(Material.LIME_CONCRETE, "受け取る", NamedTextColor.GREEN, "クリックで確定付与");
    }

    private static ItemStack button(Material material, String name, NamedTextColor color, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        if (lore.length > 0) {
            java.util.ArrayList<Component> lines = new java.util.ArrayList<>();
            for (String line : lore) {
                lines.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lines);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private static ItemStack spinItem(Material material, String name) {
        List<Material> decoys =
                List.of(
                        Material.COAL,
                        Material.IRON_INGOT,
                        Material.GOLD_INGOT,
                        Material.DIAMOND,
                        Material.EMERALD,
                        Material.NETHERITE_INGOT,
                        Material.AMETHYST_SHARD);
        Material m = decoys.get(ThreadLocalRandom.current().nextInt(decoys.size()));
        return labeled(m, Component.text(name), NamedTextColor.DARK_GRAY);
    }

    private static ItemStack label(Material material, String name, NamedTextColor color) {
        return labeled(material, Component.text(name), color);
    }

    private static ItemStack labeled(Material material, Component name, NamedTextColor color) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(name.colorIfAbsent(color).decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
    }

    enum Phase {
        SPINNING,
        REVEALED,
        REROLL_PICK
    }

    public static final class Holder implements InventoryHolder {
        final UUID playerId;
        Inventory inventory;
        Phase phase = Phase.SPINNING;
        boolean itemStopped;
        boolean enchantStopped;
        boolean levelStopped;
        BukkitTask spinTask;
        GachaTicketItems.Rarity rarity = GachaTicketItems.Rarity.DIRT;
        GachaReelCeremony.Timeline timeline;
        BossBar bossBar;
        boolean fakeoutStarted;
        boolean fakeoutUpgraded;

        Holder(UUID playerId) {
            this.playerId = playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
