package dev.fugu.gacha;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.time.Duration;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Light dopamine cues for reel / reroll / free-spin / high-rarity ticket drops. */
public final class GachaFx {
    private GachaFx() {}

    public static boolean isEpicOrAbove(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return false;
        }
        return switch (rarity) {
            case EPIC, ULTIMATE, LEGENDARY, GODLIKE, MORIMORI, GOKUJO -> true;
            default -> false;
        };
    }

    /** Fanfare when obtaining Epic+ ticket (fishing / chest / craft-up / give). */
    public static void ticketAcquired(Player player, GachaTicketItems.Rarity rarity, JavaPlugin plugin) {
        if (player == null || plugin == null || !isEpicOrAbove(rarity)) {
            return;
        }
        NamedTextColor titleColor =
                switch (rarity) {
                    case EPIC -> NamedTextColor.LIGHT_PURPLE;
                    case ULTIMATE -> NamedTextColor.DARK_PURPLE;
                    case LEGENDARY -> NamedTextColor.GOLD;
                    case GODLIKE -> NamedTextColor.DARK_AQUA;
                    case MORIMORI -> NamedTextColor.GREEN;
                    case GOKUJO -> NamedTextColor.RED;
                    default -> NamedTextColor.YELLOW;
                };
        String headline =
                rarity == GachaTicketItems.Rarity.GOKUJO ? "✦ 極上チケット！" : "✦ 高レアチケット！";
        player.showTitle(
                Title.title(
                        Component.text(headline, titleColor),
                        Component.text(GachaJaNames.ticketRarity(rarity), NamedTextColor.WHITE),
                        Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1800), Duration.ofMillis(600))));
        player.sendMessage("§d✦ §r" + GachaJaNames.ticketRarity(rarity) + "§d チケットを手に入れた！");
        playSound(player, "minecraft:entity.player.levelup", 0.9f, 1.1f);
        burstParticles(player, rarity, 24);
        int beats = fanfareBeats(rarity);
        for (int i = 1; i <= beats; i++) {
            int step = i;
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                fanfareBeat(player, rarity, step, beats);
                            },
                            step * 6L);
        }
    }

    /** Miss on real-world gokujo pull (ticket already consumed). */
    public static void gokujoMiss(Player player, String winChanceLabel) {
        player.showTitle(
                Title.title(
                        Component.text("ハズレ…", NamedTextColor.DARK_GRAY),
                        Component.text("極上の壁は越えられなかった", NamedTextColor.GRAY),
                        Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2200), Duration.ofMillis(500))));
        playSound(player, "minecraft:block.anvil.land", 0.45f, 0.55f);
        playSound(player, "minecraft:entity.villager.no", 0.7f, 0.8f);
        player.sendMessage("§8極上ガチャ§7: §cハズレ§7（" + winChanceLabel + "%の壁）");
    }

    /** Win on real-world gokujo pull — max dopamine. */
    public static void gokujoWin(Player player, String prizeLabel, JavaPlugin plugin) {
        player.showTitle(
                Title.title(
                        Component.text("✦ 極上当選 ✦", NamedTextColor.GOLD),
                        Component.text(prizeLabel, NamedTextColor.YELLOW),
                        Title.Times.times(Duration.ofMillis(300), Duration.ofMillis(4000), Duration.ofMillis(800))));
        playSound(player, "minecraft:ui.toast.challenge_complete", 1.0f, 1.0f);
        playSound(player, "minecraft:entity.player.levelup", 1.0f, 0.8f);
        Location at = player.getLocation().add(0, 1.0, 0);
        player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, at, 80, 0.8, 1.0, 0.8, 0.15);
        player.getWorld().spawnParticle(Particle.FIREWORK, at, 40, 0.6, 0.8, 0.6, 0.08);
        for (int i = 1; i <= 10; i++) {
            int step = i;
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                playSound(player, "minecraft:block.note_block.chime", 0.9f, 0.9f + step * 0.08f);
                                if (step == 5) {
                                    playSound(player, "minecraft:entity.firework_rocket.twinkle", 1.0f, 1.0f);
                                }
                                if (step == 10) {
                                    playSound(player, "minecraft:entity.ender_dragon.death", 0.25f, 1.8f);
                                    player.getWorld()
                                            .spawnParticle(
                                                    Particle.END_ROD,
                                                    player.getLocation().add(0, 1, 0),
                                                    60,
                                                    0.7,
                                                    1.0,
                                                    0.7,
                                                    0.05);
                                }
                            },
                            step * 4L);
        }
    }

    private static int fanfareBeats(GachaTicketItems.Rarity rarity) {
        return GachaReelCeremony.fanfareBeats(rarity);
    }

    private static boolean isLegendaryOrAbove(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return false;
        }
        return switch (rarity) {
            case LEGENDARY, GODLIKE, MORIMORI, GOKUJO -> true;
            default -> false;
        };
    }

    private static void fanfareBeat(
            Player player, GachaTicketItems.Rarity rarity, int step, int beats) {
        float pitch = 0.95f + 0.08f * step;
        playSound(player, "minecraft:block.note_block.chime", 0.75f, pitch);
        if (step == beats / 2) {
            playSound(player, "minecraft:ui.toast.challenge_complete", 0.85f, 1.0f + step * 0.04f);
        }
        if (step == beats) {
            playSound(player, "minecraft:entity.firework_rocket.twinkle", 0.9f, 1.2f);
            if (rarity == GachaTicketItems.Rarity.LEGENDARY
                    || rarity == GachaTicketItems.Rarity.GODLIKE
                    || rarity == GachaTicketItems.Rarity.MORIMORI
                    || rarity == GachaTicketItems.Rarity.GOKUJO) {
                playSound(player, "minecraft:entity.ender_dragon.growl", 0.35f, 1.6f);
            }
            burstParticles(player, rarity, 16 + beats * 4);
        }
    }

    private static void burstParticles(Player player, GachaTicketItems.Rarity rarity, int count) {
        Location at = player.getLocation().add(0, 1.0, 0);
        Particle primary =
                switch (rarity) {
                    case EPIC -> Particle.WITCH;
                    case ULTIMATE -> Particle.ENCHANT;
                    case LEGENDARY -> Particle.TOTEM_OF_UNDYING;
                    case GODLIKE -> Particle.END_ROD;
                    case MORIMORI -> Particle.HAPPY_VILLAGER;
                    case GOKUJO -> Particle.FIREWORK;
                    default -> Particle.HAPPY_VILLAGER;
                };
        player.getWorld().spawnParticle(primary, at, count, 0.55, 0.65, 0.55, 0.02);
        if (rarity == GachaTicketItems.Rarity.LEGENDARY
                || rarity == GachaTicketItems.Rarity.GODLIKE
                || rarity == GachaTicketItems.Rarity.MORIMORI
                || rarity == GachaTicketItems.Rarity.GOKUJO) {
            player.getWorld().spawnParticle(Particle.FIREWORK, at, Math.max(8, count / 3), 0.4, 0.5, 0.4, 0.04);
        }
    }

    private static void playSound(Player player, String key, float volume, float pitch) {
        player.playSound(Sound.sound(Key.key(key), Sound.Source.MASTER, volume, pitch));
    }

    public static void tickSpin(Player player) {
        player.playSound(
                Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.35f, 1.6f));
    }

    /** Spin tick with a pitch that rises toward the end of the ceremony (B-290). */
    public static void tickSpin(Player player, int tick, int totalTicks) {
        if (player == null || !player.isOnline()) {
            return;
        }
        float progress = GachaReelCeremony.progress(Math.max(0, tick), Math.max(1, totalTicks));
        playSound(player, "minecraft:ui.button.click", 0.35f, 1.35f + progress * 0.65f);
    }

    public static void stopReel(Player player, int reelIndex) {
        float pitch = 0.9f + 0.15f * reelIndex;
        player.playSound(
                Sound.sound(Key.key("minecraft:block.note_block.chime"), Sound.Source.MASTER, 0.7f, pitch));
    }

    /** Reel stop with a small particle puff; dramatic (final/最高峰) stops chime a little harder. */
    public static void stopReel(Player player, int reelIndex, boolean dramatic) {
        if (player == null || !player.isOnline()) {
            return;
        }
        stopReel(player, reelIndex);
        Location at = player.getLocation().add(0, 1.0, 0);
        player.getWorld()
                .spawnParticle(
                        Particle.CRIT, at, dramatic ? 10 : 6, 0.4, 0.45, 0.4, 0.04);
        if (dramatic) {
            player.getWorld()
                    .spawnParticle(
                            Particle.ENCHANT, at, 8, 0.5, 0.55, 0.5, 0.06);
            playSound(player, "minecraft:block.amethyst_block.chime", 0.6f, 1.3f);
        }
    }

    public static void reveal(Player player, boolean upside) {
        if (upside) {
            player.playSound(
                    Sound.sound(
                            Key.key("minecraft:ui.toast.challenge_complete"),
                            Sound.Source.MASTER,
                            0.8f,
                            1.0f));
        } else {
            player.playSound(
                    Sound.sound(Key.key("minecraft:entity.experience_orb.pickup"), Sound.Source.MASTER, 0.6f, 1.2f));
        }
    }

    /**
     * Held-ticket reveal celebration (B-290): rarity title/subtitle, rising fanfare,
     * particles, real fireworks on Epic+, and an action-bar summary. No-op when the
     * player/session/plugin is missing or the player is offline.
     */
    public static void revealHeldTicket(
            Player player, GachaSessionStore.Session session, JavaPlugin plugin) {
        if (player == null || session == null || plugin == null || !player.isOnline()) {
            return;
        }
        GachaTicketItems.Rarity rarity =
                GachaTicketItems.Rarity.parse(session.ticketRarity())
                        .orElse(GachaTicketItems.Rarity.DIRT);
        boolean upside = session.upside();
        boolean pityForced = session.pityForced();
        boolean epic = isEpicOrAbove(rarity);
        PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();
        String itemName = plain.serialize(GachaJaNames.materialFromName(session.materialName()));
        String enchantName = plain.serialize(GachaPullService.enchantComponent(session));
        String subtitle =
                GachaReelCeremony.resultSubtitle(
                        itemName, enchantName, session.level(), session.freeSpin());
        NamedTextColor color =
                GachaReelCeremony.resultTitleColor(rarity, upside, pityForced);
        player.showTitle(
                Title.title(
                        Component.text(
                                GachaReelCeremony.resultTitle(rarity, upside, pityForced), color),
                        Component.text(subtitle, NamedTextColor.WHITE),
                        Title.Times.times(
                                Duration.ofMillis(250), Duration.ofMillis(1900), Duration.ofMillis(500))));

        if (epic) {
            playSound(player, "minecraft:entity.player.levelup", 0.9f, 1.1f);
            playSound(player, "minecraft:ui.toast.challenge_complete", 0.9f, 1.0f);
            playSound(player, "minecraft:entity.firework_rocket.launch", 0.7f, 1.0f);
        } else if (upside || pityForced) {
            playSound(player, "minecraft:entity.player.levelup", 0.8f, 1.15f);
            playSound(player, "minecraft:ui.toast.challenge_complete", 0.8f, 1.1f);
        } else {
            playSound(player, "minecraft:entity.experience_orb.pickup", 0.7f, 1.2f);
        }
        if (isLegendaryOrAbove(rarity)) {
            playSound(player, "minecraft:entity.ender_dragon.growl", 0.3f, 1.4f);
        }

        int burst = GachaReelCeremony.particleBurst(rarity, upside, pityForced);
        burstParticles(player, rarity, burst);
        Location at = player.getLocation().add(0, 1.0, 0);
        if (epic) {
            player.getWorld().spawnParticle(Particle.END_ROD, at, 16, 0.55, 0.65, 0.55, 0.03);
            player.getWorld()
                    .spawnParticle(Particle.FIREWORK, at, Math.max(8, burst / 3), 0.45, 0.55, 0.45, 0.05);
        }
        if (isLegendaryOrAbove(rarity)) {
            player.getWorld()
                    .spawnParticle(Particle.TOTEM_OF_UNDYING, at, 24, 0.6, 0.7, 0.6, 0.08);
        }
        // B-290 patrol: restrained screen flash on notable reveals (never on plain low tiers).
        // FLASH requires Color data on Paper 26.2; isolate failures so later FX still run.
        boolean supreme = isLegendaryOrAbove(rarity) || (epic && upside);
        try {
            if (supreme || epic || upside || pityForced) {
                player.getWorld()
                        .spawnParticle(
                                Particle.FLASH,
                                player.getEyeLocation(),
                                1,
                                0,
                                0,
                                0,
                                0,
                                Color.fromRGB(0xFFF8E0));
            }
        } catch (RuntimeException ignored) {
            // Flash is decorative; never abort fireworks, fanfare, or the action bar.
        }

        int fireworks = GachaReelCeremony.fireworkCount(rarity);
        for (int i = 0; i < fireworks; i++) {
            int index = i;
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                spawnHeldFirework(player, rarity, index);
                            },
                            index * 8L);
        }

        int beats = GachaReelCeremony.fanfareBeats(rarity, upside);
        for (int i = 1; i <= beats; i++) {
            int step = i;
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                fanfareBeat(player, rarity, step, beats);
                            },
                            step * 4L);
        }

        String summary =
                "✦ "
                        + GachaReelCeremony.rarityLabelPlain(rarity)
                        + " "
                        + itemName
                        + " "
                        + enchantName
                        + " Lv."
                        + session.level();
        if (summary.length() > 48) {
            summary = summary.substring(0, 47) + "…";
        }
        ActionBarOutbox.show("FuguGacha", player, Component.text(summary, color));
    }

    private static void spawnHeldFirework(
            Player player, GachaTicketItems.Rarity rarity, int index) {
        try {
            double[] ox = {0.0, 0.9, -0.9};
            double[] oz = {0.0, 0.5, -0.5};
            int slot = Math.floorMod(index, 3);
            Location at =
                    player.getLocation().clone().add(ox[slot], 1.8 + slot * 0.25, oz[slot]);
            Color primary = Color.fromRGB(GachaReelCeremony.fireworkRgb(rarity));
            player.getWorld()
                    .spawn(
                            at,
                            Firework.class,
                            fw -> {
                                fw.setPersistent(false);
                                var meta = fw.getFireworkMeta();
                                meta.addEffect(
                                        FireworkEffect.builder()
                                                .with(FireworkEffect.Type.BALL_LARGE)
                                                .withColor(primary)
                                                .withFade(Color.WHITE)
                                                .trail(true)
                                                .flicker(true)
                                                .build());
                                meta.setPower(0);
                                fw.setFireworkMeta(meta);
                            });
        } catch (RuntimeException ignored) {
            // Safe fallback in headless/mock worlds.
        }
    }

    /** Fakeout beat during the held-ticket spin (B-290 §4.2): glow tease, or the upgrade hit. */
    public static void heldFakeout(
            Player player, boolean upgraded, GachaTicketItems.Rarity rarity, JavaPlugin plugin) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Location at = player.getLocation().add(0, 1.0, 0);
        if (upgraded) {
            player.showTitle(
                    Title.title(
                            Component.text(
                                    GachaReelCeremony.FAKEOUT_UPGRADE_TITLE, NamedTextColor.GOLD),
                            Component.text(
                                    GachaReelCeremony.FAKEOUT_UPGRADE_SUBTITLE, NamedTextColor.YELLOW),
                            Title.Times.times(
                                    Duration.ofMillis(300), Duration.ofMillis(900), Duration.ofMillis(300))));
            playSound(player, "minecraft:entity.lightning_bolt.thunder", 0.25f, 0.8f);
            playSound(player, "minecraft:ui.toast.challenge_complete", 0.9f, 1.1f);
            playSound(player, "minecraft:entity.ender_dragon.growl", 0.25f, 1.6f);
            try {
                player.getWorld()
                        .spawnParticle(
                                Particle.FLASH,
                                player.getEyeLocation(),
                                1,
                                0,
                                0,
                                0,
                                0,
                                Color.fromRGB(0xFFF8E0));
            } catch (RuntimeException ignored) {
                // Flash is decorative; never abort the remaining fakeout particles.
            }
            player.getWorld().spawnParticle(Particle.END_ROD, at, 24, 0.6, 0.7, 0.6, 0.04);
            player.getWorld().spawnParticle(Particle.FIREWORK, at, 12, 0.5, 0.6, 0.5, 0.06);
        } else {
            player.showTitle(
                    Title.title(
                            Component.text(
                                    GachaReelCeremony.FAKEOUT_START_TITLE, NamedTextColor.DARK_PURPLE),
                            Component.text(
                                    GachaReelCeremony.FAKEOUT_START_SUBTITLE, NamedTextColor.GRAY),
                            Title.Times.times(
                                    Duration.ofMillis(300), Duration.ofMillis(700), Duration.ofMillis(200))));
            playSound(player, "minecraft:block.note_block.bass", 0.8f, 0.6f);
            playSound(player, "minecraft:block.amethyst_block.chime", 0.8f, 1.2f);
            player.getWorld().spawnParticle(Particle.END_ROD, at, 12, 0.45, 0.55, 0.45, 0.03);
        }
    }

    public static void rerollStart(Player player) {
        player.playSound(
                Sound.sound(Key.key("minecraft:block.amethyst_block.chime"), Sound.Source.MASTER, 0.9f, 1.3f));
    }

    public static void freeSpin(Player player) {
        player.playSound(
                Sound.sound(Key.key("minecraft:ui.toast.challenge_complete"), Sound.Source.MASTER, 1.0f, 1.2f));
        player.playSound(
                Sound.sound(Key.key("minecraft:entity.player.levelup"), Sound.Source.MASTER, 0.7f, 1.4f));
    }

    public static void claim(Player player) {
        player.playSound(
                Sound.sound(Key.key("minecraft:entity.player.levelup"), Sound.Source.MASTER, 0.5f, 1.0f));
    }
}
