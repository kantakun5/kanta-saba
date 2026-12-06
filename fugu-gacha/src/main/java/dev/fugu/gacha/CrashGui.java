package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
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

/** 54-slot vanilla fallback GUI for Crash (Rocket Multiplier). */
public final class CrashGui {
    public static final Component TITLE =
            Component.text("🚀 CRASH チキンレース", NamedTextColor.AQUA).decoration(TextDecoration.BOLD, true);

    static final String LAUNCH = "launch";
    static final String CASHOUT = "cashout";
    static final String BET_PREFIX = "bet:";
    static final String AUTO_PREFIX = "auto:";
    static final String BACK = "back";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final CrashService service;
    private final CasinoCompanionBridge bridge;
    private final NamespacedKey actionKey;

    public CrashGui(JavaPlugin plugin, CrashService service, CasinoCompanionBridge bridge) {
        this.plugin = plugin;
        this.service = service;
        this.bridge = bridge;
        this.actionKey = new NamespacedKey(plugin, "crash_gui");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder) {
            fill(player, player.getOpenInventory().getTopInventory());
        }
    }

    void fill(Player player, Inventory inv) {
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        int scale = service.scale();
        CasinoWireCodec.CrashView view = service.view(player.getUniqueId());
        long selBet = bridge.selectedBetMinor(player.getUniqueId());
        boolean flying = "FLYING".equals(view.phase());

        // History bar top row (slots 1..7)
        List<Integer> hist = view.historyBps();
        for (int i = 0; i < Math.min(7, hist.size()); i++) {
            int h = hist.get(i);
            Material m = h >= 500 ? Material.DIAMOND : (h >= 200 ? Material.EMERALD : Material.REDSTONE);
            NamedTextColor col = h >= 500 ? NamedTextColor.AQUA : (h >= 200 ? NamedTextColor.GREEN : NamedTextColor.RED);
            inv.setItem(
                    1 + i,
                    GachaGuiItems.button(
                            actionKey, m, "noop", CrashMath.formatMult(h), col, List.of("直近クラッシュ倍率")));
        }

        // Center Stage (slot 22)
        if (flying) {
            long estPayout = CrashMath.payoutMinor(view.stakeMinor(), view.currentMultBps());
            inv.setItem(
                    22,
                    GachaGuiItems.button(
                            actionKey,
                            Material.EMERALD_BLOCK,
                            CASHOUT,
                            "💰 今すぐ利確!! " + CrashMath.formatMult(view.currentMultBps()),
                            NamedTextColor.GREEN,
                            List.of(
                                    "現在の獲得予定: " + BlackjackMath.formatMinor(estPayout, scale) + " コイン",
                                    "爆発前にクリックで即キャッシュアウト！")));
        } else {
            List<String> lore = new ArrayList<>();
            lore.add("賭け金: " + BlackjackMath.formatMinor(selBet, scale) + " コイン");
            lore.add("オート利確: " + (view.autoCashoutBps() == 0 ? "OFF" : CrashMath.formatMult(view.autoCashoutBps())));
            if ("CRASHED".equals(view.phase())) {
                lore.add("前回: 💥 " + CrashMath.formatMult(view.revealedCrashBps()) + " で爆発");
            } else if ("CASHED_OUT".equals(view.phase())) {
                lore.add("前回: ✅ " + CrashMath.formatMult(view.currentMultBps()) + " で利確成功！");
            }
            lore.add("▶ クリックでロケット発射！");
            inv.setItem(
                    22,
                    GachaGuiItems.button(
                            actionKey,
                            Material.FIREWORK_ROCKET,
                            LAUNCH,
                            "🚀 ロケット発射！ (" + BlackjackMath.formatMinor(selBet, scale) + ")",
                            NamedTextColor.GOLD,
                            lore));
        }

        // Bet presets row (slots 29..33)
        for (int i = 0; i < CasinoJuice.BET_PRESETS_MINOR.length; i++) {
            long minor = CasinoJuice.BET_PRESETS_MINOR[i];
            boolean active = selBet == minor;
            inv.setItem(
                    29 + i,
                    GachaGuiItems.button(
                            actionKey,
                            active ? Material.GOLD_BLOCK : Material.GOLD_INGOT,
                            BET_PREFIX + minor,
                            (active ? "▶ " : "") + BlackjackMath.formatMinor(minor, scale) + " コイン",
                            active ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                            List.of("クリックで賭け金を変更")));
        }

        // Auto cashout presets (slots 37..42)
        for (int i = 0; i < CrashMath.AUTO_CASHOUT_PRESETS_BPS.length; i++) {
            int bps = CrashMath.AUTO_CASHOUT_PRESETS_BPS[i];
            boolean active = view.autoCashoutBps() == bps;
            String lbl = bps == 0 ? "オート: OFF" : "オート: " + CrashMath.formatMult(bps);
            inv.setItem(
                    37 + i,
                    GachaGuiItems.button(
                            actionKey,
                            active ? Material.LIME_DYE : Material.GRAY_DYE,
                            AUTO_PREFIX + bps,
                            (active ? "▶ " : "") + lbl,
                            active ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                            List.of("指定倍率で自動利確")));
        }

        inv.setItem(
                45,
                GachaGuiItems.button(actionKey, Material.ARROW, BACK, "← カジノロビー", NamedTextColor.YELLOW, List.of()));
        inv.setItem(
                53,
                GachaGuiItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    public String readAction(ItemStack stack) {
        return GachaGuiItems.read(actionKey, stack);
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
