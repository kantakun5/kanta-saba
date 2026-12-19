package dev.fugu.gacha;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Server-wide + Discord shout for slot payouts. */
public final class SlotAnnounce {
    private SlotAnnounce() {}

    static String coinPlain(String player, String symbols, long mult, String stake, String profit) {
        return "[スロット] "
                + player
                + " が "
                + symbols
                + " で ×"
                + mult
                + " を当てた！ 賭け金 "
                + stake
                + " → "
                + profit;
    }

    static String ticketPlain(String player, String rarityLabel, int count) {
        return "[スロット] " + player + " がおまけで " + rarityLabel + " チケット×" + count + " を当てた！";
    }

    static void afterSettle(
            JavaPlugin plugin,
            String playerName,
            SlotMath.SpinResult result,
            long stakeMinor,
            long profitMinor,
            int scale) {
        afterSettle(
                plugin, playerName, result, stakeMinor, profitMinor, scale,
                DiscordSrvRelay.LEGACY_ANNOUNCE_CONFIG);
    }

    static void afterSettle(
            JavaPlugin plugin,
            String playerName,
            SlotMath.SpinResult result,
            long stakeMinor,
            long profitMinor,
            int scale,
            DiscordSrvRelay.AnnounceConfig discordAnnounceConfig) {
        if (plugin == null || result == null || playerName == null || playerName.isBlank()) {
            return;
        }
        if (result.coinWin()) {
            String stake = BlackjackMath.formatMinor(stakeMinor, scale);
            String profit = BlackjackMath.formatMinor(profitMinor, scale);
            broadcast(
                    plugin,
                    Component.text("[スロット] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                            .append(Component.text(playerName, NamedTextColor.YELLOW))
                            .append(Component.text(" が ", NamedTextColor.WHITE))
                            .append(Component.text(result.displayLine(), NamedTextColor.GOLD))
                            .append(Component.text(" で ×" + result.profitMultiplier() + " を当てた！", NamedTextColor.GREEN))
                            .append(
                                    Component.text(
                                            " 賭け金 " + stake + " → " + profit, NamedTextColor.GRAY)),
                    coinPlain(playerName, result.displayLine(), result.profitMultiplier(), stake, profit),
                    discordAnnounceConfig);
        }
        if (result.ticketBonuses() == null) {
            return;
        }
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            if (!SlotMath.ultimateOrAbove(rarity)) {
                continue;
            }
            String label = stripSection(GachaJaNames.ticketRarity(rarity));
            broadcast(
                    plugin,
                    Component.text("[スロット] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                            .append(Component.text(playerName, NamedTextColor.YELLOW))
                            .append(Component.text(" がおまけで ", NamedTextColor.WHITE))
                            .append(Component.text(label, NamedTextColor.LIGHT_PURPLE))
                            .append(
                                    Component.text(
                                            " チケット×" + SlotMath.TICKET_PAYOUT + " を当てた！",
                                            NamedTextColor.WHITE)),
                    ticketPlain(playerName, label, SlotMath.TICKET_PAYOUT),
                    discordAnnounceConfig);
        }
    }

    static String stripSection(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("§[0-9A-FK-ORa-fk-or]", "");
    }

    private static void broadcast(
            JavaPlugin plugin,
            Component rich,
            String plain,
            DiscordSrvRelay.AnnounceConfig discordAnnounceConfig) {
        Bukkit.getServer().broadcast(rich);
        DiscordSrvRelay.send(plugin, plain, discordAnnounceConfig);
        plugin.getLogger().info(plain);
    }
}
