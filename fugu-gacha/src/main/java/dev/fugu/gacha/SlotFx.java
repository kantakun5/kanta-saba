package dev.fugu.gacha;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Firework;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * World-space slot dopamine: particles, notes, fireworks, item rain.
 *
 * <p>B-248 (B222-D011): rain effects are pure visuals. {@code rainTickets}/{@code rainGold} never
 * spawn a physical {@code Item} or a real ticket; they emit {@code Particle.ITEM} bursts plus
 * short-lived interpolated {@link ItemDisplay} entities ({@code persistent=false}, PDC marker
 * {@code fugu:slot_fx_display = BYTE 1}) tracked statically here and removed after {@link
 * #DISPLAY_TICKS} ticks, on chunk unload, or on plugin disable.
 */
public final class SlotFx {
    static final long DISPLAY_TICKS = 45L;
    static final NamespacedKey DISPLAY_MARKER_KEY = NamespacedKey.fromString("fugu:slot_fx_display");

    private static final java.util.Map<java.util.UUID, ItemDisplay> DISPLAYS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private SlotFx() {}

    static NamespacedKey displayMarkerKey() {
        return DISPLAY_MARKER_KEY;
    }

    static boolean isMarkedDisplay(org.bukkit.entity.Entity entity) {
        return entity instanceof ItemDisplay
                && DISPLAY_MARKER_KEY != null
                && entity.getPersistentDataContainer().has(DISPLAY_MARKER_KEY, PersistentDataType.BYTE);
    }

    static int trackedDisplayCount() {
        return DISPLAYS.size();
    }

    /** Removes tracked displays located in the given chunk (called on chunk unload). */
    static void cleanupChunk(org.bukkit.World world, int chunkX, int chunkZ) {
        if (world == null) {
            return;
        }
        java.util.UUID worldId = world.getUID();
        for (java.util.Map.Entry<java.util.UUID, ItemDisplay> entry : DISPLAYS.entrySet()) {
            ItemDisplay display = entry.getValue();
            Location loc = display.getLocation();
            if (loc.getWorld() != null
                    && worldId.equals(loc.getWorld().getUID())
                    && loc.getBlockX() >> 4 == chunkX
                    && loc.getBlockZ() >> 4 == chunkZ) {
                DISPLAYS.remove(entry.getKey(), display);
                if (display.isValid()) {
                    display.remove();
                }
            }
        }
    }

    static void cleanupChunk(org.bukkit.Chunk chunk) {
        if (chunk != null) {
            cleanupChunk(chunk.getWorld(), chunk.getX(), chunk.getZ());
        }
    }

    /** Removes every tracked display. Must run before slot machine shutdown on disable. */
    static void cleanupAll() {
        for (java.util.Map.Entry<java.util.UUID, ItemDisplay> entry : DISPLAYS.entrySet()) {
            DISPLAYS.remove(entry.getKey());
            ItemDisplay display = entry.getValue();
            if (display != null && display.isValid()) {
                display.remove();
            }
        }
        DISPLAYS.clear();
    }

    private static void spawnDisplay(
            JavaPlugin plugin, Location at, ItemStack visual, double rise) {
        World world = at.getWorld();
        if (world == null || visual == null) {
            return;
        }
        try {
            ItemDisplay display =
                    world.spawn(
                            at,
                            ItemDisplay.class,
                            d -> {
                                d.setItemStack(visual.clone());
                                d.setPersistent(false);
                                if (DISPLAY_MARKER_KEY != null) {
                                    d.getPersistentDataContainer()
                                            .set(DISPLAY_MARKER_KEY, PersistentDataType.BYTE, (byte) 1);
                                }
                                org.bukkit.util.Transformation transform =
                                        new org.bukkit.util.Transformation(
                                                new org.joml.Vector3f(0, 0, 0),
                                                new org.joml.Quaternionf(),
                                                new org.joml.Vector3f(1.15f, 1.15f, 1.15f),
                                                new org.joml.Quaternionf());
                                d.setTransformation(transform);
                                d.setInterpolationDuration(0);
                                d.setInterpolationDelay(0);
                            });
            DISPLAYS.put(display.getUniqueId(), display);
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (DISPLAYS.remove(display.getUniqueId(), display) && display.isValid()) {
                                    display.remove();
                                }
                            },
                            DISPLAY_TICKS);
        } catch (RuntimeException ignored) {
            // FX must never abort a spin; particle burst still shows the effect.
        }
    }

    static Color color(SlotMath.Symbol symbol) {
        return switch (symbol) {
            case APPLE -> Color.fromRGB(220, 40, 70);
            case EMERALD -> Color.fromRGB(40, 200, 90);
            case BELL -> Color.fromRGB(255, 210, 80);
            case FIREWORK -> Color.fromRGB(255, 120, 40);
            case DIAMOND -> Color.fromRGB(80, 200, 255);
            case GOLD -> Color.fromRGB(255, 200, 40);
            case TOTEM -> Color.fromRGB(255, 230, 80);
        };
    }

    static Color color(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return Color.fromRGB(240, 220, 160);
        }
        return switch (rarity) {
            case DIRT -> Color.fromRGB(120, 90, 60);
            case POTETO -> Color.fromRGB(240, 210, 80);
            case COMMON -> Color.fromRGB(180, 180, 180);
            case UNCOMMON -> Color.fromRGB(80, 200, 90);
            case RARE -> Color.fromRGB(70, 160, 230);
            case EPIC -> Color.fromRGB(190, 80, 220);
            case ULTIMATE -> Color.fromRGB(140, 50, 200);
            case LEGENDARY -> Color.fromRGB(255, 180, 40);
            case GODLIKE -> Color.fromRGB(40, 220, 230);
            case MORIMORI -> Color.fromRGB(40, 220, 90);
            case GOKUJO -> Color.fromRGB(255, 60, 60);
        };
    }

    static Particle particle(SlotMath.Symbol symbol) {
        return switch (symbol) {
            case APPLE -> Particle.CHERRY_LEAVES;
            case EMERALD -> Particle.HAPPY_VILLAGER;
            case BELL -> Particle.CRIT;
            case FIREWORK -> Particle.FIREWORK;
            case DIAMOND -> Particle.END_ROD;
            case GOLD -> Particle.LAVA;
            case TOTEM -> Particle.TOTEM_OF_UNDYING;
        };
    }

    static void idle(Location center, long tick) {
        World world = center.getWorld();
        if (world == null) {
            return;
        }
        burst(center.clone().add(0, 1.6, 0), Particle.END_ROD, 2, 0.55, 0.35, 0.25, 0.002, null);
        burst(center.clone().add(0, 1.2, 0), Particle.ENCHANT, 6, 0.45, 0.35, 0.2, 0.4, null);
        if (tick % 5 == 0) {
            burst(
                    center.clone().add(0, 2.2, 0),
                    Particle.DUST,
                    8,
                    0.7,
                    0.12,
                    0.25,
                    0,
                    new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.15f));
        }
        if (tick % 12 == 0) {
            world.playSound(center, Sound.BLOCK_NOTE_BLOCK_CHIME, SoundCategory.PLAYERS, 0.18f, 1.4f);
        }
    }

    static void sitWelcome(Player player, Location at) {
        World world = at.getWorld();
        if (world != null) {
            world.playSound(at, Sound.BLOCK_NOTE_BLOCK_BELL, SoundCategory.PLAYERS, 0.9f, 1.2f);
            world.playSound(at, Sound.ITEM_ARMOR_EQUIP_GOLD, SoundCategory.PLAYERS, 0.8f, 1.35f);
            burst(at.clone().add(0, 1.1, 0), Particle.TOTEM_OF_UNDYING, 18, 0.4, 0.5, 0.4, 0.15, null);
            burst(at.clone().add(0, 1.4, 0), Particle.FIREWORK, 10, 0.3, 0.4, 0.3, 0.04, null);
        }
        player.showTitle(
                Title.title(
                        Component.text("✦ スロット ✦", NamedTextColor.GOLD, TextDecoration.BOLD),
                        Component.text("右クリックでスピン  左クリックで賭け金", NamedTextColor.YELLOW),
                        Title.Times.times(
                                Duration.ofMillis(150), Duration.ofMillis(1400), Duration.ofMillis(250))));
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.35f, 1.8f);
    }

    static void betChange(Player player, Location at) {
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.7f);
        World world = at.getWorld();
        if (world != null) {
            world.playSound(at, Sound.BLOCK_NOTE_BLOCK_HAT, SoundCategory.PLAYERS, 0.5f, 1.6f);
            burst(at.clone().add(0, 0.8, 0), Particle.WAX_ON, 6, 0.2, 0.15, 0.2, 0, null);
        }
    }

    static void spinStart(Player player, Location at) {
        World world = at.getWorld();
        if (world != null) {
            world.playSound(at, Sound.BLOCK_PISTON_EXTEND, SoundCategory.PLAYERS, 0.7f, 1.6f);
            world.playSound(at, Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 1.0f, 0.7f);
            burst(at.clone().add(0, 1.2, 0), Particle.CLOUD, 16, 0.5, 0.2, 0.3, 0.02, null);
            burst(at.clone().add(0, 1.3, 0), Particle.CRIT, 20, 0.5, 0.3, 0.3, 0.15, null);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.5f, 0.6f);
    }

    static void spinTick(Location[] reels, int tick) {
        spinTick(reels, tick, false);
    }

    static void spinTick(Location[] reels, int tick, boolean slow) {
        float pitch = 0.65f + Math.min(1.0f, tick * (slow ? 0.012f : 0.025f));
        int soundEvery = slow ? 4 : 2;
        for (Location reel : reels) {
            World world = reel.getWorld();
            if (world == null) {
                continue;
            }
            burst(reel, Particle.CRIT, slow ? 2 : 3, 0.08, 0.12, 0.08, 0.02, null);
            burst(reel, Particle.ELECTRIC_SPARK, slow ? 1 : 2, 0.06, 0.1, 0.06, 0.01, null);
            if (tick % soundEvery == 0) {
                world.playSound(
                        reel,
                        Sound.BLOCK_NOTE_BLOCK_HAT,
                        SoundCategory.PLAYERS,
                        slow ? 0.16f : 0.22f,
                        pitch);
            }
        }
    }

    static void reelStop(Location loc, SlotMath.Symbol symbol, int index) {
        reelStop(loc, color(symbol), particle(symbol), index);
    }

    static void reelStop(Location loc, SlotMath.SpinResult result, int index) {
        if (result != null && result.showsTicket(index)) {
            reelStop(loc, color(result.ticketFace(index)), Particle.HAPPY_VILLAGER, index);
            return;
        }
        SlotMath.Symbol symbol = result == null ? SlotMath.Symbol.APPLE : result.reels()[index];
        reelStop(loc, color(symbol), particle(symbol), index);
    }

    private static void reelStop(Location loc, Color flash, Particle spark, int index) {
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        float pitch = 0.85f + 0.18f * index;
        world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_CHIME, SoundCategory.PLAYERS, 1.0f, pitch);
        world.playSound(loc, Sound.BLOCK_AMETHYST_BLOCK_RESONATE, SoundCategory.PLAYERS, 0.7f, pitch);
        burst(loc, Particle.FLASH, 1, 0, 0, 0, 0, flash);
        burst(loc, spark, 14, 0.15, 0.2, 0.15, 0.02, flash);
        burst(loc, Particle.DUST, 18, 0.18, 0.22, 0.18, 0, new Particle.DustOptions(flash, 1.35f));
    }

    static void lose(Player player, Location at) {
        World world = at.getWorld();
        if (world != null) {
            world.playSound(at, Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 0.9f, 0.5f);
            world.playSound(at, Sound.ENTITY_ITEM_BREAK, SoundCategory.PLAYERS, 0.35f, 0.7f);
            burst(at.clone().add(0, 1.2, 0), Particle.SMOKE, 18, 0.4, 0.3, 0.3, 0.02, null);
            burst(at.clone().add(0, 1.1, 0), Particle.ASH, 12, 0.35, 0.25, 0.25, 0.01, null);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.35f, 1.2f);
    }

    /** One-frame cabinet flash. No title. */
    static void pekaFlash(Location at) {
        World world = at.getWorld();
        if (world == null) {
            return;
        }
        burst(at.clone().add(0, 1.25, 0), Particle.FLASH, 1, 0, 0, 0, 0, Color.fromRGB(255, 245, 200));
        burst(
                at.clone().add(0, 1.35, 0),
                Particle.DUST,
                18,
                0.55,
                0.4,
                0.35,
                0,
                new Particle.DustOptions(Color.fromRGB(255, 230, 120), 1.5f));
        world.playSound(at, Sound.BLOCK_AMETHYST_BLOCK_RESONATE, SoundCategory.PLAYERS, 0.55f, 1.7f);
        world.playSound(at, Sound.BLOCK_NOTE_BLOCK_CHIME, SoundCategory.PLAYERS, 0.4f, 1.5f);
    }

    static void pekaTick(Location reel, int tick) {
        World world = reel.getWorld();
        if (world == null) {
            return;
        }
        if (tick % 4 != 0) {
            return;
        }
        float pitch = 0.75f + Math.min(0.7f, tick * 0.008f);
        world.playSound(reel, Sound.BLOCK_NOTE_BLOCK_HAT, SoundCategory.PLAYERS, 0.18f, pitch);
        burst(reel, Particle.ELECTRIC_SPARK, 3, 0.1, 0.14, 0.1, 0.01, null);
        burst(
                reel,
                Particle.DUST,
                4,
                0.12,
                0.16,
                0.12,
                0,
                new Particle.DustOptions(Color.fromRGB(255, 215, 80), 1.05f));
    }

    static void win(JavaPlugin plugin, Player player, Location at, SlotMath.SpinResult result) {
        long mult = result.profitMultiplier();
        int spec = SlotMath.coinSpectacle(result.reels()[0]);
        World world = at.getWorld();
        if (mult < SlotMath.HYPE_MULT) {
            player.showTitle(
                    Title.title(
                            Component.text("当たり！", NamedTextColor.GREEN, TextDecoration.BOLD),
                            Component.text(result.displayLine() + "  ×" + mult, NamedTextColor.YELLOW),
                            Title.Times.times(
                                    Duration.ofMillis(60), Duration.ofMillis(900), Duration.ofMillis(160))));
        }
        if (world == null) {
            return;
        }
        world.playSound(at, Sound.ENTITY_PLAYER_LEVELUP, SoundCategory.PLAYERS, 0.7f + spec * 0.08f, 1.15f);
        world.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_BLAST, SoundCategory.PLAYERS, 0.45f + spec * 0.08f, 1.0f);
        burst(at.clone().add(0, 1.3, 0), Particle.TOTEM_OF_UNDYING, 10 + spec * 6, 0.5, 0.6, 0.4, 0.25, null);
        burst(at.clone().add(0, 1.5, 0), Particle.FIREWORK, 8 + spec * 8, 0.45, 0.5, 0.35, 0.08, null);
        burst(at.clone().add(0, 1.1, 0), Particle.HAPPY_VILLAGER, 8 + spec * 3, 0.5, 0.4, 0.4, 0, null);
        rainGold(plugin, at, Math.min(22, 3 + spec * 3));
        if (spec >= 3) {
            world.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, SoundCategory.PLAYERS, 0.9f, 1.1f);
            burst(at.clone().add(0, 1.6, 0), Particle.END_ROD, 12 + spec * 6, 0.6, 0.7, 0.4, 0.05, null);
        }
        if (spec >= 5) {
            world.strikeLightningEffect(at.clone().add(0, 1, 0));
            burst(at.clone().add(0, 1.0, 0), Particle.LAVA, 6 + spec, 0.3, 0.2, 0.3, 0, null);
        }
        if (spec >= 6) {
            world.playSound(at, Sound.ITEM_TOTEM_USE, SoundCategory.PLAYERS, 0.55f, 1.15f);
            burst(at.clone().add(0, 1.5, 0), Particle.GLOW, 20, 0.6, 0.6, 0.4, 0.02, null);
        }
        if (spec >= 7) {
            world.playSound(at, Sound.ENTITY_ENDER_DRAGON_GROWL, SoundCategory.PLAYERS, 0.45f, 1.55f);
            burst(at.clone().add(0, 1.4, 0), Particle.DRAGON_BREATH, 36, 0.7, 0.8, 0.5, 0.04, null);
            burst(at.clone().add(0, 1.2, 0), Particle.PORTAL, 40, 0.5, 0.6, 0.4, 0.35, null);
        }
        barrageFireworks(plugin, at, fireworkCount(spec), color(result.reels()[0]), spec);
    }

    static void ticketBonus(JavaPlugin plugin, Player player, Location at, SlotMath.SpinResult result) {
        if (!result.hasTicketBonus()) {
            return;
        }
        int spec = SlotMath.bestTicketSpectacle(result.ticketBonuses());
        boolean hype = spec >= SlotMath.ticketSpectacle(GachaTicketItems.Rarity.ULTIMATE);
        if (!hype) {
            StringBuilder line = new StringBuilder("おまけ");
            for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
                line.append(' ')
                        .append(GachaJaNames.ticketRarity(rarity))
                        .append('×')
                        .append(SlotMath.TICKET_PAYOUT);
            }
            ActionBarOutbox.show("FuguGacha", player, Component.text(line.toString(), NamedTextColor.GOLD));
        }
        World world = at.getWorld();
        if (world != null) {
            world.playSound(at, Sound.ENTITY_ITEM_PICKUP, SoundCategory.PLAYERS, 0.9f, 1.3f);
            burst(at.clone().add(0, 1.2, 0), Particle.HAPPY_VILLAGER, 8 + spec * 3, 0.4, 0.3, 0.3, 0, null);
            if (hype) {
                world.playSound(at, Sound.ENTITY_PLAYER_LEVELUP, SoundCategory.PLAYERS, 0.85f, 0.9f);
                world.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, SoundCategory.PLAYERS, 1.0f, 1.05f);
                burst(at.clone().add(0, 1.5, 0), Particle.END_ROD, 18 + spec * 4, 0.55, 0.7, 0.4, 0.04, null);
                burst(at.clone().add(0, 1.3, 0), Particle.WITCH, 16 + spec * 3, 0.5, 0.5, 0.4, 0.02, null);
                if (spec >= 9) {
                    world.playSound(at, Sound.ENTITY_ENDER_DRAGON_GROWL, SoundCategory.PLAYERS, 0.4f, 1.6f);
                    burst(at.clone().add(0, 1.4, 0), Particle.DRAGON_BREATH, 28, 0.6, 0.7, 0.4, 0.03, null);
                }
            }
        }
        GachaTicketItems.Rarity best = result.ticketBonuses().get(0);
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            if (SlotMath.ticketSpectacle(rarity) > SlotMath.ticketSpectacle(best)) {
                best = rarity;
            }
        }
        rainTickets(plugin, at, best, 4 + spec * 2);
        if (hype) {
            barrageFireworks(plugin, at, fireworkCount(spec), Color.fromRGB(180, 80, 255), spec);
        }
    }

    static NamespacedKey safeFireworkKey(JavaPlugin plugin) {
        return new NamespacedKey(plugin, "slot_safe_fw");
    }

    static boolean isSafeFirework(Firework firework, NamespacedKey key) {
        return firework != null
                && key != null
                && firework.getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    private static int fireworkCount(int spec) {
        if (spec <= 1) {
            return 1;
        }
        if (spec == 2) {
            return 3;
        }
        if (spec == 3) {
            return 8;
        }
        if (spec == 4) {
            return 12;
        }
        if (spec == 5) {
            return 18;
        }
        if (spec == 6) {
            return 26;
        }
        return Math.min(48, 20 + spec * 4);
    }

    private static void barrageFireworks(
            JavaPlugin plugin, Location at, int count, Color color, int spec) {
        World world = at.getWorld();
        if (world == null || count < 1) {
            return;
        }
        Color[] palette =
                spec >= 6
                        ? new Color[] {color, Color.YELLOW, Color.AQUA, Color.RED, Color.FUCHSIA}
                        : spec >= 3
                                ? new Color[] {color, Color.YELLOW, Color.WHITE}
                                : new Color[] {color};
        FireworkEffect.Type[] types =
                spec >= 5
                        ? new FireworkEffect.Type[] {
                            FireworkEffect.Type.BALL_LARGE,
                            FireworkEffect.Type.STAR,
                            FireworkEffect.Type.BURST,
                            FireworkEffect.Type.BALL
                        }
                        : new FireworkEffect.Type[] {FireworkEffect.Type.BALL, FireworkEffect.Type.BALL_LARGE};
        NamespacedKey key = safeFireworkKey(plugin);
        for (int i = 0; i < count; i++) {
            final int index = i;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () ->
                                    spawnSafeFirework(
                                            plugin,
                                            at.clone()
                                                    .add(
                                                            jitter() * (0.8 + spec * 0.12),
                                                            0.35 + Math.abs(jitter()) * 0.8,
                                                            jitter() * (0.8 + spec * 0.12)),
                                            palette[index % palette.length],
                                            types[index % types.length],
                                            key),
                            index);
        }
    }

    private static void spawnSafeFirework(
            JavaPlugin plugin, Location spawn, Color color, FireworkEffect.Type type, NamespacedKey key) {
        World world = spawn.getWorld();
        if (world == null) {
            return;
        }
        Firework firework =
                world.spawn(
                        spawn,
                        Firework.class,
                        fw -> {
                            FireworkMeta meta = fw.getFireworkMeta();
                            meta.addEffect(
                                    FireworkEffect.builder()
                                            .withColor(color)
                                            .withFade(Color.WHITE, Color.YELLOW)
                                            .with(type)
                                            .trail(true)
                                            .flicker(true)
                                            .build());
                            meta.setPower(0);
                            fw.setFireworkMeta(meta);
                            fw.setSilent(true);
                            fw.setPersistent(false);
                            fw.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
                        });
        plugin.getServer().getScheduler().runTaskLater(plugin, firework::detonate, 1L);
    }

    private static void rainGold(JavaPlugin plugin, Location at, int count) {
        World world = at.getWorld();
        if (world == null) {
            return;
        }
        ItemStack gold = new ItemStack(Material.GOLD_NUGGET);
        burst(at.clone().add(0, 1.6, 0), Particle.ITEM, count * 2, 0.4, 0.3, 0.4, 0.12, gold);
        for (int i = 0; i < count; i++) {
            Location drop = at.clone().add(jitter() * 0.8, 1.4 + Math.abs(jitter()) * 0.6, jitter() * 0.8);
            spawnDisplay(plugin, drop, gold, 0.25);
        }
    }

    private static void rainTickets(
            JavaPlugin plugin, Location at, GachaTicketItems.Rarity rarity, int count) {
        World world = at.getWorld();
        if (world == null) {
            return;
        }
        // Visual-only placeholder stack: deliberately NOT a real ticket item (no PDC, no create()).
        ItemStack visual = new ItemStack(Material.PAPER);
        burst(at.clone().add(0, 1.6, 0), Particle.ITEM, count * 2, 0.4, 0.3, 0.4, 0.12, visual.clone());
        for (int i = 0; i < count; i++) {
            Location drop = at.clone().add(jitter() * 0.8, 1.4 + Math.abs(jitter()) * 0.6, jitter() * 0.8);
            spawnDisplay(plugin, drop, visual, 0.25);
        }
    }

    /**
     * Paper 26 {@code FLASH} (and some others) require {@link Color}. Never throw — FX must not abort a spin.
     */
    static void burst(
            Location loc,
            Particle particle,
            int count,
            double ox,
            double oy,
            double oz,
            double extra,
            Object data) {
        World world = loc.getWorld();
        if (world == null || particle == null) {
            return;
        }
        try {
            Class<?> need = particle.getDataType();
            if (need == null || need == Void.class) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra);
                return;
            }
            if (Color.class.equals(need)) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, colorOf(data));
                return;
            }
            if (Particle.DustOptions.class.equals(need)) {
                Particle.DustOptions dust =
                        data instanceof Particle.DustOptions options
                                ? options
                                : new Particle.DustOptions(colorOf(data), 1.2f);
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, dust);
                return;
            }
            if (data != null && need.isInstance(data)) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, data);
                return;
            }
            world.spawnParticle(Particle.END_ROD, loc, Math.max(1, count / 2), ox, oy, oz, extra);
        } catch (RuntimeException ignored) {
            try {
                world.spawnParticle(Particle.END_ROD, loc, Math.max(1, count / 2), ox, oy, oz, extra);
            } catch (RuntimeException ignoredToo) {
                // never break gameplay
            }
        }
    }

    private static Color colorOf(Object data) {
        if (data instanceof Color color) {
            return color;
        }
        if (data instanceof Particle.DustOptions dust) {
            return dust.getColor();
        }
        return Color.WHITE;
    }

    private static double jitter() {
        return ThreadLocalRandom.current().nextDouble() - 0.5;
    }
}
