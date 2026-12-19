package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

/** Server-wide + Discord shout for slot payouts. */
public final class SlotAnnounce {
    static final String MIN_MULT_CONFIG_KEY = "slot-announce-min-mult";
    static final long DEFAULT_MIN_MULT = 12L;

    private SlotAnnounce() {}

    /** One public shout: the rich chat component plus the plain text used for Discord/log. */
    record OutboundAnnouncement(Component rich, String plain) {}

    /**
     * Output seam for {@link #deliver}. Production routes {@code broadcast} through the existing
     * {@code broadcast(plugin, ...)} (MC shout → DiscordSRV relay → local log) and {@code logLocal}
     * straight to the plugin logger; tests substitute a recording fake so no real MC/Discord
     * traffic occurs.
     */
    interface AnnounceOutput {
        void broadcast(Component rich, String plain);

        void logLocal(String plain);
    }

    /**
     * B-289: only integral config values ({@code Byte}/{@code Short}/{@code Integer}/{@code Long})
     * of 1 or more are accepted; anything else (missing, String, floating point, Boolean,
     * collection, or &lt; 1) falls back to {@link #DEFAULT_MIN_MULT} so a bad value can never turn
     * into announce-everything. There is no upper bound.
     */
    static long normalizeMinMult(Object raw) {
        if (raw instanceof Byte
                || raw instanceof Short
                || raw instanceof Integer
                || raw instanceof Long) {
            long value = ((Number) raw).longValue();
            return value >= 1L ? value : DEFAULT_MIN_MULT;
        }
        return DEFAULT_MIN_MULT;
    }

    static long normalizeMinMult(long raw) {
        return raw >= 1L ? raw : DEFAULT_MIN_MULT;
    }

    static long readMinMult(ConfigurationSection config) {
        if (config == null) {
            return DEFAULT_MIN_MULT;
        }
        return normalizeMinMult(config.get(MIN_MULT_CONFIG_KEY));
    }

    static boolean shouldAnnounceCoin(long profitMultiplier, long minMult) {
        long effective = normalizeMinMult(minMult);
        return profitMultiplier > 0L && profitMultiplier >= effective;
    }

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

    /**
     * Pure public-shout builder (B-289): coin shouts only when the profit multiplier reaches
     * {@code minMult}; Ultimate-or-above ticket shouts are independent of the coin result and of
     * {@code minMult}. Order is coin → tickets. The returned list is immutable.
     */
    static List<OutboundAnnouncement> announcementsFor(
            String playerName,
            SlotMath.SpinResult result,
            long stakeMinor,
            long profitMinor,
            int scale,
            long minMult) {
        if (result == null || playerName == null || playerName.isBlank()) {
            return List.of();
        }
        List<OutboundAnnouncement> out = new ArrayList<>();
        if (result.coinWin() && shouldAnnounceCoin(result.profitMultiplier(), minMult)) {
            out.add(coinAnnouncement(playerName, result, stakeMinor, profitMinor, scale));
        }
        if (result.ticketBonuses() != null) {
            for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
                if (SlotMath.ultimateOrAbove(rarity)) {
                    out.add(ticketAnnouncement(playerName, rarity));
                }
            }
        }
        return List.copyOf(out);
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
        afterSettle(
                plugin, playerName, result, stakeMinor, profitMinor, scale,
                discordAnnounceConfig, DEFAULT_MIN_MULT);
    }

    static void afterSettle(
            JavaPlugin plugin,
            String playerName,
            SlotMath.SpinResult result,
            long stakeMinor,
            long profitMinor,
            int scale,
            DiscordSrvRelay.AnnounceConfig discordAnnounceConfig,
            long minMult) {
        if (plugin == null || result == null || playerName == null || playerName.isBlank()) {
            return;
        }
        long effectiveMinMult = normalizeMinMult(minMult);
        deliver(
                playerName,
                result,
                stakeMinor,
                profitMinor,
                scale,
                discordAnnounceConfig,
                effectiveMinMult,
                productionOutput(plugin, discordAnnounceConfig));
    }

    /**
     * Core delivery (B-289 seam): a coin win at/above the threshold goes to the public
     * {@code broadcast} path exactly once; a suppressed coin win never reaches MC/Discord but
     * keeps its single local log line with the same text. Ticket shouts (Ultimate+) are
     * independent of the coin filter and always take the public path.
     */
    static void deliver(
            String playerName,
            SlotMath.SpinResult result,
            long stakeMinor,
            long profitMinor,
            int scale,
            DiscordSrvRelay.AnnounceConfig discordAnnounceConfig,
            long minMult,
            AnnounceOutput output) {
        if (result == null || playerName == null || playerName.isBlank() || output == null) {
            return;
        }
        long effectiveMinMult = normalizeMinMult(minMult);
        if (result.coinWin()) {
            OutboundAnnouncement coin =
                    coinAnnouncement(playerName, result, stakeMinor, profitMinor, scale);
            if (shouldAnnounceCoin(result.profitMultiplier(), effectiveMinMult)) {
                output.broadcast(coin.rich(), coin.plain());
            } else {
                output.logLocal(coin.plain());
            }
        }
        if (result.ticketBonuses() == null) {
            return;
        }
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            if (!SlotMath.ultimateOrAbove(rarity)) {
                continue;
            }
            OutboundAnnouncement ticket = ticketAnnouncement(playerName, rarity);
            output.broadcast(ticket.rich(), ticket.plain());
        }
    }

    static AnnounceOutput productionOutput(
            JavaPlugin plugin, DiscordSrvRelay.AnnounceConfig discordAnnounceConfig) {
        return new AnnounceOutput() {
            @Override
            public void broadcast(Component rich, String plain) {
                SlotAnnounce.broadcast(plugin, rich, plain, discordAnnounceConfig);
            }

            @Override
            public void logLocal(String plain) {
                plugin.getLogger().info(plain);
            }
        };
    }

    private static OutboundAnnouncement coinAnnouncement(
            String playerName,
            SlotMath.SpinResult result,
            long stakeMinor,
            long profitMinor,
            int scale) {
        String stake = BlackjackMath.formatMinor(stakeMinor, scale);
        String profit = BlackjackMath.formatMinor(profitMinor, scale);
        Component rich =
                Component.text("[スロット] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text(playerName, NamedTextColor.YELLOW))
                        .append(Component.text(" が ", NamedTextColor.WHITE))
                        .append(Component.text(result.displayLine(), NamedTextColor.GOLD))
                        .append(
                                Component.text(
                                        " で ×" + result.profitMultiplier() + " を当てた！",
                                        NamedTextColor.GREEN))
                        .append(
                                Component.text(
                                        " 賭け金 " + stake + " → " + profit, NamedTextColor.GRAY));
        return new OutboundAnnouncement(
                rich,
                coinPlain(playerName, result.displayLine(), result.profitMultiplier(), stake, profit));
    }

    private static OutboundAnnouncement ticketAnnouncement(
            String playerName, GachaTicketItems.Rarity rarity) {
        String label = stripSection(GachaJaNames.ticketRarity(rarity));
        Component rich =
                Component.text("[スロット] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text(playerName, NamedTextColor.YELLOW))
                        .append(Component.text(" がおまけで ", NamedTextColor.WHITE))
                        .append(Component.text(label, NamedTextColor.LIGHT_PURPLE))
                        .append(
                                Component.text(
                                        " チケット×" + SlotMath.TICKET_PAYOUT + " を当てた！",
                                        NamedTextColor.WHITE));
        return new OutboundAnnouncement(rich, ticketPlain(playerName, label, SlotMath.TICKET_PAYOUT));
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
