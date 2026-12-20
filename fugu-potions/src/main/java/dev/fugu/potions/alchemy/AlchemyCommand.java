package dev.fugu.potions.alchemy;

import dev.fugu.potions.PotionKind;
import dev.fugu.potions.PotionTexts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Player-facing {@code /alchemy} (alias {@code /renkin}) command.
 * Opens the Companion Alchemy Screen when available, or prints a concise chat guide without chest GUIs.
 */
public final class AlchemyCommand implements CommandExecutor, TabCompleter {
    private static final String USE_PERM = "fugu.potions.use";
    private static final String ADMIN_PERM = "fugu.potions.admin";
    private static final List<String> SUBS =
            List.of("dex", "vanilla", "active", "cauldron", "clear", "toggle", "help");

    private final AlchemyHost host;
    private final AlchemyProgressStore progressStore;
    private final AlchemyCauldronManager cauldronManager;
    private final AlchemyCompanionBridge companionBridge;

    public AlchemyCommand(
            AlchemyHost host,
            AlchemyProgressStore progressStore,
            AlchemyCauldronManager cauldronManager,
            AlchemyCompanionBridge companionBridge) {
        this.host = Objects.requireNonNull(host, "host");
        this.progressStore = Objects.requireNonNull(progressStore, "progressStore");
        this.cauldronManager = Objects.requireNonNull(cauldronManager, "cauldronManager");
        this.companionBridge = Objects.requireNonNull(companionBridge, "companionBridge");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(USE_PERM)) {
            sender.sendMessage(host.chatComponent(PotionTexts.noPermission()));
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("givecauldron")) {
            handleGiveCauldron(sender, args);
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(host.chatComponent("プレイヤーのみ実行できます（管理用: /alchemy givecauldron <player> [count]）"));
            return true;
        }
        if (progressStore.isLoadedSuccessfully()) {
            cauldronManager.tryRetryCompletionReward(player, true);
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "" -> {
                if (!companionBridge.openScreen(player, "DEX", "")) {
                    sendChatOverview(player);
                }
            }
            case "dex" -> {
                if (!companionBridge.openScreen(player, "DEX", "")) {
                    sendDexSummary(player);
                }
            }
            case "vanilla" -> {
                if (!companionBridge.openScreen(player, "VANILLA", "")) {
                    sendVanillaSummary(player);
                }
            }
            case "active" -> {
                if (!companionBridge.openScreen(player, "ACTIVE", "")) {
                    sendActiveSummary(player);
                }
            }
            case "cauldron" -> {
                if (!companionBridge.openScreen(player, "CAULDRON", "")) {
                    sendCauldronGuide(player);
                }
            }
            case "clear" -> {
                List<PotionKind> cleared = host.discardAll(player);
                if (cleared.isEmpty()) {
                    player.sendMessage(host.chatComponent("解除するFuguポーション効果はありません"));
                } else {
                    player.sendMessage(host.chatComponent("Fuguポーション効果を解除しました: " + PotionTexts.labels(cleared)));
                }
                companionBridge.pushIfOpen(player, "効果をすべて解除しました");
            }
            case "toggle" -> {
                if (args.length >= 2 && !args[1].equalsIgnoreCase("minigame")) {
                    player.sendMessage(host.chatComponent("使い方: /alchemy toggle [minigame]"));
                    return true;
                }
                Boolean next = progressStore.tryToggleMinigame(player.getUniqueId());
                if (next == null) {
                    String text = "錬金進捗データの保護中のため設定を変更できません";
                    player.sendMessage(host.chatComponent(text));
                    companionBridge.pushIfOpen(player, text);
                } else {
                    String text = next
                            ? "かき混ぜミニゲームを ON にしました"
                            : "かき混ぜミニゲームを OFF（自動攪拌）にしました";
                    player.sendMessage(host.chatComponent(text));
                    companionBridge.pushIfOpen(player, text);
                }
            }
            case "help" -> sendHelp(player);
            default -> sendHelp(player);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(USE_PERM)) {
            return List.of();
        }
        if (args.length == 1) {
            ArrayList<String> options = new ArrayList<>(SUBS);
            if (sender.hasPermission(ADMIN_PERM)) {
                options.add("givecauldron");
            }
            return starting(options, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("toggle")) {
            return starting(List.of("minigame"), args[1]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("givecauldron") && sender.hasPermission(ADMIN_PERM)) {
            ArrayList<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                names.add(p.getName());
            }
            return starting(names, args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("givecauldron") && sender.hasPermission(ADMIN_PERM)) {
            return starting(List.of("1", "4", "16"), args[2]);
        }
        return List.of();
    }

    private void handleGiveCauldron(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ADMIN_PERM)) {
            sender.sendMessage(host.chatComponent(PotionTexts.noPermission()));
            return;
        }
        Player target;
        int count = 1;
        if (args.length == 1 && sender instanceof Player self) {
            target = self;
        } else if (args.length >= 2 && args.length <= 3) {
            target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage(host.chatComponent(PotionTexts.playerMissing()));
                return;
            }
            if (args.length == 3) {
                Integer parsed = parseCount(args[2]);
                if (parsed == null) {
                    sender.sendMessage(host.chatComponent(PotionTexts.badCount()));
                    return;
                }
                count = parsed;
            }
        } else {
            sender.sendMessage(host.chatComponent("使い方: /alchemy givecauldron <player> [count]"));
            return;
        }
        int remaining = count;
        while (remaining > 0) {
            int size = Math.min(64, remaining);
            ItemStack stack = host.createCauldronItem(size);
            HashMap<Integer, ItemStack> leftover = target.getInventory().addItem(stack);
            for (ItemStack extra : leftover.values()) {
                target.getWorld().dropItemNaturally(target.getLocation(), extra);
            }
            remaining -= size;
        }
        sender.sendMessage(host.chatComponent(target.getName() + " に禁断の錬金炉 ×" + count + " を渡しました"));
        if (target != sender) {
            target.sendMessage(host.chatComponent("禁断の錬金炉 ×" + count + " を受け取りました"));
        }
    }

    private void sendChatOverview(Player player) {
        AlchemyProgressStore.ProgressSnapshot snap = progressStore.snapshot(player.getUniqueId());
        String titleBadge = snap.masterTitleUnlocked() ? " 【" + AlchemyRank.MASTER_TITLE_JA + "】" : "";
        player.sendMessage(host.chatComponent(
                "=== 禁断の錬金術 === Lv." + snap.rankLevel() + " " + snap.rankTitleJa() + titleBadge));
        player.sendMessage(host.chatComponent(
                "XP: " + snap.xp() + " / 次ランク: " + snap.nextRankXp()
                        + " | 基礎濃縮率: " + snap.concentrateChancePct() + "%"
                        + " | 図鑑: " + snap.discoveredCount() + "/" + PotionKind.legacyCount()));
        player.sendMessage(host.chatComponent(
                "かき混ぜミニゲーム: " + (snap.minigameEnabled() ? "ON" : "OFF")
                        + " | 詳細: /alchemy dex | /alchemy cauldron | /alchemy active | /alchemy toggle"));
        AlchemyCauldronManager.NearbyCauldronInfo nearby = cauldronManager.describeNearby(player);
        if (nearby.hasNearby()) {
            player.sendMessage(host.chatComponent("近くの錬金炉: " + nearby.summary()));
        }
        if (!progressStore.isLoadedSuccessfully()) {
            player.sendMessage(host.chatComponent(
                    "※現在、錬金進捗データの読み込み異常により保護モード中です（調合・記録は一時停止中）"));
        }
    }

    private void sendDexSummary(Player player) {
        AlchemyProgressStore.ProgressSnapshot snap = progressStore.snapshot(player.getUniqueId());
        player.sendMessage(host.chatComponent(
                "=== Fugu錬金図鑑 (" + snap.discoveredCount() + "/" + PotionKind.legacyCount() + ") ==="));
        StringBuilder found = new StringBuilder();
        StringBuilder unknown = new StringBuilder();
        for (PotionKind kind : PotionKind.values()) {
            if (kind.isBossPrep()) {
                continue;
            }
            int cnt = snap.discoveredCounts().getOrDefault(kind.id(), 0);
            if (cnt > 0) {
                if (!found.isEmpty()) {
                    found.append("、");
                }
                found.append(PotionTexts.shortName(kind)).append("(").append(cnt).append(")");
            } else {
                if (!unknown.isEmpty()) {
                    unknown.append("、");
                }
                unknown.append(PotionTexts.shortName(kind));
            }
        }
        player.sendMessage(host.chatComponent("発見済: " + (found.isEmpty() ? "なし" : found.toString())));
        if (!unknown.isEmpty()) {
            player.sendMessage(host.chatComponent("未発見: " + unknown));
        }
        // B-251/B-268: config 解禁かつ錬金術師レベル解禁時のみ「王殺しの霊薬」区分を一覧へ出す
        // （図鑑完了条件には含めない。未解禁種は一般向け一覧にも出さない）。
        int alchemistLevel = AlchemyCauldronManager.resolveAlchemistLevel(player.getUniqueId());
        StringBuilder bossFound = new StringBuilder();
        StringBuilder bossUnknown = new StringBuilder();
        for (PotionKind kind : PotionKind.values()) {
            if (!kind.isBossPrep()
                    || !host.isKindEnabled(kind)
                    || !BossPotionUnlock.isUnlocked(kind, alchemistLevel)) {
                continue;
            }
            int cnt = snap.discoveredCounts().getOrDefault(kind.id(), 0);
            StringBuilder target = cnt > 0 ? bossFound : bossUnknown;
            if (!target.isEmpty()) {
                target.append("、");
            }
            target.append(PotionTexts.shortName(kind));
            if (cnt > 0) {
                target.append("(").append(cnt).append(")");
            }
        }
        if (!bossFound.isEmpty() || !bossUnknown.isEmpty()) {
            player.sendMessage(host.chatComponent(
                    "王殺しの霊薬 発見済: " + (bossFound.isEmpty() ? "なし" : bossFound.toString())
                            + (bossUnknown.isEmpty() ? "" : " | 未発見: " + bossUnknown)));
        }
        if (!progressStore.isLoadedSuccessfully()) {
            player.sendMessage(host.chatComponent(
                    "※現在、錬金進捗データの読み込み異常により保護モード中です（調合・記録は一時停止中）"));
        }
    }

    private void sendVanillaSummary(Player player) {
        player.sendMessage(host.chatComponent("=== 錬金炉の通常バニラ醸造 ==="));
        player.sendMessage(host.chatComponent("禁断の錬金炉へ『ネザーウォート』+バニラ主素材で全19種を醸造可能（1〜3本同時完成）。"));
        player.sendMessage(host.chatComponent("追加強化: 赤石(延長) / 光石(II) / 火薬(スプラッシュ) / 竜息(残留) / 発酵クモ目(反転)"));
    }

    private void sendActiveSummary(Player player) {
        Map<PotionKind, Long> active = host.activeRemainingMillis(player);
        if (active.isEmpty()) {
            player.sendMessage(host.chatComponent("現在発動中のFuguポーションはありません"));
            return;
        }
        StringBuilder sb = new StringBuilder("発動中: ");
        boolean first = true;
        for (Map.Entry<PotionKind, Long> entry : active.entrySet()) {
            if (!first) {
                sb.append(" / ");
            }
            first = false;
            int sec = Math.max(1, (int) Math.ceil(entry.getValue() / 1000.0d));
            sb.append(PotionTexts.shortName(entry.getKey())).append("(").append(sec).append("s)");
        }
        player.sendMessage(host.chatComponent(sb.toString()));
    }

    private void sendCauldronGuide(Player player) {
        player.sendMessage(host.chatComponent("=== 禁断の錬金炉の使い方 ==="));
        player.sendMessage(host.chatComponent(
                "1. 薬屋リラ（5,000C）やクラフトで『禁断の錬金炉』を入手し、2×2の平らな床へ右クリック設置（上限" + cauldronManager.maxFurnacesPerPlayer() + "基）。"));
        player.sendMessage(host.chatComponent("2. 釜口へQで投げ込むか右クリックで素材投入（最大6個・ベース瓶最大3本）。"));
        player.sendMessage(host.chatComponent("3. 棒/ブレイズロッド/素手で右クリック攪拌（Shift+空き手右でUI / Shift+左で返却・空炉2回で撤去）。"));
        AlchemyCauldronManager.NearbyCauldronInfo nearby = cauldronManager.describeNearby(player);
        player.sendMessage(host.chatComponent("状態: " + nearby.summary()));
        if (!cauldronManager.isLoadedSuccessfully()) {
            player.sendMessage(host.chatComponent(
                    "※現在、錬金炉データの読み込み異常により保護モード中です（新規設置・撤去は一時停止中）"));
        }
    }

    private void sendHelp(Player player) {
        player.sendMessage(host.chatComponent("/alchemy [dex|vanilla|active|cauldron|clear|toggle|help]（別名: /renkin）"));
    }

    private static Integer parseCount(String raw) {
        if (raw == null || raw.length() > 9 || !raw.matches("[0-9]+")) {
            return null;
        }
        try {
            int v = Integer.parseInt(raw);
            return (v >= 1 && v <= 2304) ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static List<String> starting(List<String> options, String prefix) {
        String needle = prefix.toLowerCase(Locale.ROOT);
        ArrayList<String> out = new ArrayList<>();
        for (String opt : options) {
            if (opt.toLowerCase(Locale.ROOT).startsWith(needle)) {
                out.add(opt);
            }
        }
        return out;
    }
}
