package dev.fugu.gacha;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.time.Duration;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * High-dopamine audio/title/particle/firework presentation and juice-tier classification shared
 * across all 5 Fugu Casino Reborn games.
 */
public final class CasinoJuice {
    public static final long[] BET_PRESETS_MINOR = {
        10_000L, 50_000L, 100_000L, 500_000L, 1_000_000L
    };

    public enum Tier {
        NONE,
        LOSS,
        CRASH_BUST,
        WIN,
        BIG_WIN,
        MEGA_WIN,
        JACKPOT
    }

    private CasinoJuice() {}

    /**
     * Classifies a win multiplier (bps where 100 = 1.00x) and jackpot bonus into a juice tier.
     */
    public static Tier classifyWin(int multBps, long jackpotBonusMinor) {
        if (jackpotBonusMinor > 0L) {
            return Tier.JACKPOT;
        }
        if (multBps >= 1000) {
            return Tier.MEGA_WIN;
        }
        if (multBps >= 300) {
            return Tier.BIG_WIN;
        }
        if (multBps > 100) {
            return Tier.WIN;
        }
        return Tier.NONE;
    }

    public static void playWinFx(
            JavaPlugin plugin,
            Player player,
            Tier tier,
            String gameName,
            long totalPayoutMinor,
            long jackpotBonusMinor,
            int streak,
            int scale) {
        if (player == null || !player.isOnline()) {
            return;
        }
        String payoutText = BlackjackMath.formatMinor(totalPayoutMinor, scale) + " コイン";
        String streakTag = streak >= CasinoStatsStore.FEVER_STREAK_THRESHOLD ? " 🔥FEVER " + streak + "連勝!" : (streak >= 2 ? " (" + streak + "連勝)" : "");
        Location loc = player.getLocation();
        switch (tier) {
            case JACKPOT -> {
                String jpText = BlackjackMath.formatMinor(jackpotBonusMinor, scale);
                player.showTitle(
                        Title.title(
                                Component.text("★ JACKPOT!! ★", NamedTextColor.GOLD, TextDecoration.BOLD),
                                Component.text("+" + payoutText + " (JP +" + jpText + ")" + streakTag, NamedTextColor.YELLOW),
                                Title.Times.times(Duration.ofMillis(120), Duration.ofMillis(2600), Duration.ofMillis(400))));
                player.playSound(loc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.15f);
                player.playSound(loc, Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.4f);
                player.playSound(loc, Sound.ITEM_TOTEM_USE, 0.55f, 1.2f);
                spawnCelebrationFirework(plugin, player, Color.fromRGB(255, 210, 74), Color.fromRGB(255, 46, 147));
                spawnCelebrationFirework(plugin, player, Color.fromRGB(0, 240, 255), Color.fromRGB(43, 255, 136));
                player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, loc.clone().add(0, 1.2, 0), 55, 0.7, 0.8, 0.7, 0.35);
                Bukkit.broadcast(
                        Component.text("★ [FUGU CASINO JACKPOT] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                                .append(Component.text(player.getName(), NamedTextColor.AQUA, TextDecoration.BOLD))
                                .append(Component.text(" が " + gameName + " で JACKPOT! 総払戻 " + payoutText + " (JP +" + jpText + ")!!", NamedTextColor.YELLOW)));
            }
            case MEGA_WIN -> {
                player.showTitle(
                        Title.title(
                                Component.text("✦ MEGA WIN!! ✦", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD),
                                Component.text("+" + payoutText + streakTag, NamedTextColor.GOLD),
                                Title.Times.times(Duration.ofMillis(120), Duration.ofMillis(2200), Duration.ofMillis(350))));
                player.playSound(loc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.25f);
                player.playSound(loc, Sound.BLOCK_NOTE_BLOCK_CHIME, 1.0f, 1.8f);
                spawnCelebrationFirework(plugin, player, Color.fromRGB(255, 46, 147), Color.fromRGB(255, 210, 74));
                player.getWorld().spawnParticle(Particle.FIREWORK, loc.clone().add(0, 1.2, 0), 32, 0.6, 0.6, 0.6, 0.15);
                Bukkit.broadcast(
                        Component.text("✦ [FUGU CASINO MEGA] ", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                                .append(Component.text(player.getName(), NamedTextColor.AQUA))
                                .append(Component.text(" が " + gameName + " で " + payoutText + " 獲得!", NamedTextColor.GOLD)));
            }
            case BIG_WIN -> {
                player.showTitle(
                        Title.title(
                                Component.text("◆ BIG WIN! ◆", NamedTextColor.GOLD, TextDecoration.BOLD),
                                Component.text("+" + payoutText + streakTag, NamedTextColor.GREEN),
                                Title.Times.times(Duration.ofMillis(100), Duration.ofMillis(1700), Duration.ofMillis(300))));
                player.playSound(loc, Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.5f);
                player.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BELL, 0.9f, 1.6f);
                player.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, loc.clone().add(0, 1.2, 0), 22, 0.5, 0.5, 0.5, 0.1);
            }
            case WIN -> {
                ActionBarOutbox.show("FuguGacha", player, Component.text("✦ WIN! +" + payoutText + streakTag, NamedTextColor.GREEN, TextDecoration.BOLD));
                player.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.4f + Math.min(0.5f, streak * 0.08f));
                player.playSound(loc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.6f, 1.4f);
            }
            case CRASH_BUST -> {
                ActionBarOutbox.show("FuguGacha", player, Component.text("💥 CRASHED! 間に合わず…", NamedTextColor.RED, TextDecoration.BOLD));
                player.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 0.55f, 1.15f);
                player.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.85f, 0.55f);
            }
            case LOSS -> {
                player.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.65f);
            }
            default -> {}
        }
    }

    public static void playTickEscalation(Player player, int multBps) {
        if (player == null || !player.isOnline()) {
            return;
        }
        float pitch = 0.65f + Math.min(1.35f, (multBps - 100) / 700.0f);
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.45f, pitch);
    }

    private static void spawnCelebrationFirework(
            JavaPlugin plugin, Player player, Color primary, Color fade) {
        try {
            Location at = player.getLocation().clone().add(0, 1.5, 0);
            player.getWorld()
                    .spawn(
                            at,
                            Firework.class,
                            fw -> {
                                fw.setPersistent(false);
                                if (plugin != null) {
                                    fw.getPersistentDataContainer()
                                            .set(
                                                    SlotFx.safeFireworkKey(plugin),
                                                    PersistentDataType.BYTE,
                                                    (byte) 1);
                                }
                                FireworkMeta meta = fw.getFireworkMeta();
                                meta.addEffect(
                                        FireworkEffect.builder()
                                                .with(FireworkEffect.Type.STAR)
                                                .withColor(primary)
                                                .withFade(fade)
                                                .trail(true)
                                                .flicker(true)
                                                .build());
                                meta.setPower(0);
                                fw.setFireworkMeta(meta);
                            });
        } catch (RuntimeException ignored) {
            // Safe fallback in headless/mock worlds
        }
    }
}
