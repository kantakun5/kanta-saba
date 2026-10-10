package dev.fugu.gacha;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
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
        fillSpinning(inv);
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
        cancelTasks(holder);
        holder.phase = Phase.SPINNING;
        fillSpinning(holder.inventory);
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
        holder.phase = Phase.REROLL_PICK;
        Inventory inv = holder.inventory;
        inv.clear();
        GachaTicketItems.Rarity rarity =
                GachaTicketItems.Rarity.parse(session.ticketRarity()).orElse(GachaTicketItems.Rarity.DIRT);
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
        holder.phase = Phase.REVEALED;
        paintReveal(holder.inventory, session, player);
    }

    private void startStaggeredReveal(
            Player player, Holder holder, GachaSessionStore.Session session) {
        AtomicInteger tick = new AtomicInteger();
        BukkitTask task =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    if (holder.phase != Phase.SPINNING) {
                                        cancelTasks(holder);
                                        return;
                                    }
                                    try {
                                        int t = tick.getAndIncrement();
                                        if (t % 2 == 0) {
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
                                            if (player.isOnline()) {
                                                GachaFx.tickSpin(player);
                                            }
                                        }
                                        if (t == 16 && !holder.itemStopped) {
                                            holder.itemStopped = true;
                                            paintItem(holder.inventory, session);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 0);
                                            }
                                        }
                                        if (t == 26 && !holder.enchantStopped) {
                                            holder.enchantStopped = true;
                                            paintEnchant(holder.inventory, session);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 1);
                                            }
                                        }
                                        if (t == 36 || t > 80) {
                                            holder.levelStopped = true;
                                            paintLevel(holder.inventory, session);
                                            if (player.isOnline()) {
                                                GachaFx.stopReel(player, 2);
                                            }
                                            finishReveal(player, holder, session);
                                            cancelTasks(holder);
                                        }
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .warning("gacha reel tick failed: " + ex.getMessage());
                                        try {
                                            finishReveal(player, holder, session);
                                        } catch (RuntimeException ignored) {
                                            holder.phase = Phase.REVEALED;
                                        }
                                        cancelTasks(holder);
                                    }
                                },
                                0L,
                                1L);
        holder.spinTask = task;
    }

    public void finishIfSpinning(Player player, Holder holder) {
        if (holder.phase != Phase.SPINNING) {
            return;
        }
        GachaSessionStore.Session session = pullService.sessions().get(player.getUniqueId());
        if (session == null) {
            holder.phase = Phase.REVEALED;
            cancelTasks(holder);
            return;
        }
        finishReveal(player, holder, session);
        cancelTasks(holder);
    }

    private void finishReveal(Player player, Holder holder, GachaSessionStore.Session session) {
        holder.phase = Phase.REVEALED;
        pullService.sessions().markRevealed(player.getUniqueId());
        GachaSessionStore.Session latest = pullService.sessions().get(player.getUniqueId());
        if (latest == null) {
            latest = session.withRevealed(true);
        }
        paintReveal(holder.inventory, latest, player);
        GachaFx.reveal(player, latest.upside() || latest.pityForced());
        if (latest.upside() || latest.pityForced()) {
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
        Component enchName = Component.text("?");
        ItemStack prize = session.prize();
        if (prize != null && prize.hasItemMeta() && !prize.getItemMeta().getEnchants().isEmpty()) {
            enchName = GachaJaNames.enchant(prize.getItemMeta().getEnchants().keySet().iterator().next());
        }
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

    private static void fillSpinning(Inventory inv) {
        inv.clear();
        inv.setItem(SLOT_ITEM, spinItem(Material.CHEST, "アイテム…"));
        inv.setItem(SLOT_ENCHANT, spinItem(Material.ENCHANTED_BOOK, "エンチャント…"));
        inv.setItem(SLOT_LEVEL, spinItem(Material.EXPERIENCE_BOTTLE, "レベル…"));
        inv.setItem(SLOT_CLAIM, label(Material.CLOCK, "抽選中…", NamedTextColor.GRAY));
    }

    private static void cancelTasks(Holder holder) {
        if (holder.spinTask != null) {
            holder.spinTask.cancel();
            holder.spinTask = null;
        }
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

        Holder(UUID playerId) {
            this.playerId = playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
