package dev.fugu.enchant.forge;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * {@code /forge [status|classic|open|open-current]} helper command:
 * - {@code /forge} / {@code /forge status}: shows usage (Shift+Right-click Anvil) and Smithing skill bonuses
 * - {@code /forge classic}: toggles 54-slot classic chest GUI preference
 * - {@code /forge open}: opens Enchant Forge at a nearby looked-at/adjacent Anvil (within 6.5m)
 * - {@code /forge open-current}: opens Enchant Forge at the currently open Anvil container (B-237 Wave B)
 */
public final class ForgeCommand implements CommandExecutor, TabCompleter {
    private final ForgeSessionService service;
    private final ForgeCompanionBridge companionBridge;

    public ForgeCommand(ForgeSessionService service, ForgeCompanionBridge companionBridge) {
        this.service = Objects.requireNonNull(service, "service");
        this.companionBridge = Objects.requireNonNull(companionBridge, "companionBridge");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("プレイヤーから実行してください", NamedTextColor.RED));
            return true;
        }
        String sub = args.length == 0 ? "status" : args[0].trim().toLowerCase(Locale.ROOT);
        switch (sub) {
            case "classic" -> {
                boolean nowClassic = service.toggleClassicPreference(player.getUniqueId());
                player.sendMessage(
                        Component.text(
                                nowClassic
                                        ? "[鍛造] クラシック 54 枠 GUI モードに切り替えました（金床 Shift+右クリックで開けます）"
                                        : "[鍛造] Companion 専用石造り鍛造 UI モードに戻しました",
                                NamedTextColor.GOLD));
                Block near = findNearbyAnvil(player);
                if (near != null) {
                    service.openAtAnvil(player, near, nowClassic || !companionBridge.supportsCompanion(player));
                }
                return true;
            }
            case "open" -> {
                Block near = findNearbyAnvil(player);
                if (near == null) {
                    player.sendMessage(
                            Component.text("[鍛造] 近くに金床がありません。金床の前で Shift+右クリックしてください", NamedTextColor.RED));
                    return true;
                }
                boolean useClassic =
                        (args.length >= 2 && "classic".equalsIgnoreCase(args[1]))
                                || service.prefersClassic(player.getUniqueId())
                                || !companionBridge.supportsCompanion(player);
                service.openAtAnvil(player, near, useClassic);
                return true;
            }
            case "open-current" -> {
                service.tryOpenFromCurrentAnvilContainer(player, companionBridge.supportsCompanion(player));
                return true;
            }
            default -> {
                UUID pid = player.getUniqueId();
                ForgeSmithingBridge.SkillSnapshot skill = ForgeSmithingBridge.query(pid);
                int lv = skill.level();
                double suc = skill.successBonusPct();
                double great = skill.greatSuccessBonusPct();
                double critRed = skill.critFailReductionPct();
                double curseRes = skill.curseResistFactor() * 100.0;
                player.sendMessage(Component.text("=== エンチャント鍛造 (Enchant Forge) ===", NamedTextColor.GOLD));
                player.sendMessage(
                        Component.text("開き方: 設置した金床を Shift + 右クリック", NamedTextColor.YELLOW));
                player.sendMessage(
                        Component.text(
                                String.format(
                                        Locale.US,
                                        "鍛冶スキル Lv.%d | 成功率 +%.1f%% / 大成功 +%.1f%% / 大失敗軽減 -%.1f%% / 呪い耐性 %.0f%%",
                                        lv,
                                        suc,
                                        great,
                                        critRed,
                                        curseRes),
                                NamedTextColor.AQUA));
                player.sendMessage(
                        Component.text(
                                "※通常失敗: 耐久-25% / 大失敗(15%): 耐久-25%＋Lv-10% / 保険なしガチンコ勝負",
                                NamedTextColor.GRAY));
                player.sendMessage(
                        Component.text("切替: /forge classic で 54 枠チェスト GUI と切替可", NamedTextColor.GRAY));
                return true;
            }
        }
    }

    private static Block findNearbyAnvil(Player player) {
        Block target = player.getTargetBlockExact(6);
        if (target != null
                && ForgeEligibility.isAnvilBlock(target.getType())
                && target.getLocation().add(0.5, 0.5, 0.5).distanceSquared(player.getLocation())
                        <= ForgeSessionService.MAX_ANVIL_REACH * ForgeSessionService.MAX_ANVIL_REACH) {
            return target;
        }
        Block center = player.getLocation().getBlock();
        Block best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    Block b = center.getRelative(dx, dy, dz);
                    if (ForgeEligibility.isAnvilBlock(b.getType())) {
                        double dSq = b.getLocation().add(0.5, 0.5, 0.5).distanceSquared(player.getLocation());
                        if (dSq <= ForgeSessionService.MAX_ANVIL_REACH * ForgeSessionService.MAX_ANVIL_REACH
                                && dSq < bestDistSq) {
                            bestDistSq = dSq;
                            best = b;
                        }
                    }
                }
            }
        }
        return best;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            return List.of("status", "classic", "open", "open-current").stream().filter(s -> s.startsWith(p)).toList();
        }
        return List.of();
    }
}
