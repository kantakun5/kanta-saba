package dev.fugu.paper.menu;

import dev.fugu.paper.reward.DailyChallengeService;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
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
import org.bukkit.plugin.java.JavaPlugin;

public final class DailyChallengeGui {
    public static final Component TITLE =
            Component.text("デイリー", NamedTextColor.AQUA).decoration(TextDecoration.BOLD, true);

    static final String CLAIM_SHARED = "claim:shared";
    static final String CLAIM_P1 = "claim:personal1";
    static final String CLAIM_P2 = "claim:personal2";
    static final String CLAIM_BONUS = "claim:bonus";
    static final String CLAIM_ALL = "claim:all";
    static final String MAILBOX = "mailbox";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final DailyChallengeService service;
    private final int currencyScale;
    private final ToIntFunction<Player> mailboxPending;
    private final NamespacedKey actionKey;

    public DailyChallengeGui(JavaPlugin plugin, DailyChallengeService service) {
        this(plugin, service, 2, null);
    }

    public DailyChallengeGui(
            JavaPlugin plugin,
            DailyChallengeService service,
            int currencyScale,
            ToIntFunction<Player> mailboxPending) {
        this.plugin = plugin;
        this.service = service;
        this.currencyScale = Math.max(0, Math.min(6, currencyScale));
        this.mailboxPending = mailboxPending;
        this.actionKey = new NamespacedKey(plugin, "daily_menu");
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
        MenuItems.fill(inv);
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        DailyChallengeService.Snapshot snap = service.snapshot(playerId);
        inv.setItem(
                4,
                MenuItems.button(
                        actionKey,
                        Material.CLOCK,
                        "noop",
                        "今日のお題",
                        NamedTextColor.YELLOW,
                        List.of("period " + snap.periodId(), "Tokyo 02:00 区切り")));
        inv.setItem(
                10,
                slotItem(
                        "共同",
                        snap.shared(),
                        CLAIM_SHARED,
                        Material.PLAYER_HEAD,
                        service.sharedCoinMinor(),
                        "コモンガチャ券 ×1 (郵便受け)"));
        inv.setItem(
                12,
                slotItem(
                        "個人1",
                        snap.personal0(),
                        CLAIM_P1,
                        Material.IRON_SWORD,
                        service.personalCoinMinor(),
                        null));
        inv.setItem(
                14,
                slotItem(
                        "個人2",
                        snap.personal1(),
                        CLAIM_P2,
                        Material.IRON_PICKAXE,
                        service.personalCoinMinor(),
                        null));
        String bonus =
                snap.claimedBonus() ? "受取済" : snap.allCompleted() ? "クリックで受取" : "3件クリア後";
        inv.setItem(
                16,
                MenuItems.button(
                        actionKey,
                        Material.EXPERIENCE_BOTTLE,
                        CLAIM_BONUS,
                        "ボーナス Uncommon",
                        snap.allCompleted() && !snap.claimedBonus() ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                        List.of(bonus, "報酬: アンコモンガチャ券 ×1 (郵便受け)"),
                        snap.allCompleted() && !snap.claimedBonus()));
        inv.setItem(
                22,
                MenuItems.button(
                        actionKey, Material.CHEST, CLAIM_ALL, "まとめて受け取る", NamedTextColor.GREEN, List.of("/daily claim")));
        int pending = mailboxPending == null ? 0 : mailboxPending.applyAsInt(player);
        boolean hasMail = pending > 0;
        inv.setItem(
                24,
                MailboxIcons.button(
                        actionKey,
                        MAILBOX,
                        "郵便受けを開く",
                        hasMail,
                        List.of(
                                pending < 0
                                        ? "未受取を確認中…"
                                        : hasMail ? "未受取 " + pending + " 件" : "チケット受取箱",
                                "ガチャ券は郵便受けへ届きます")));
        inv.setItem(
                26,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    private ItemStack slotItem(
            String label,
            DailyChallengeService.SlotView slot,
            String action,
            Material material,
            long coinMinor,
            String ticketText) {
        String state =
                slot.claimed()
                        ? "受取済"
                        : slot.completed() ? "クリックで受取" : slot.progress() + "/" + slot.targetN();
        NamedTextColor color =
                slot.claimed()
                        ? NamedTextColor.DARK_GRAY
                        : slot.completed() ? NamedTextColor.GOLD : NamedTextColor.AQUA;
        List<String> lore = new ArrayList<>();
        lore.add(state);
        lore.add("報酬: " + formatCoin(coinMinor) + " ふぐコイン");
        if (ticketText != null && !ticketText.isBlank()) {
            lore.add("+ " + ticketText);
        }
        boolean ready = slot.completed() && !slot.claimed();
        return MenuItems.button(actionKey, material, action, label + " " + slot.displayJa(), color, lore, ready);
    }

    private String formatCoin(long minor) {
        BigDecimal major = VaultAmountConverter.toMajorExact(minor, currencyScale);
        return major.stripTrailingZeros().toPlainString();
    }

    public DailyChallengeService service() {
        return service;
    }

    public String readAction(ItemStack stack) {
        return MenuItems.read(actionKey, stack);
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
