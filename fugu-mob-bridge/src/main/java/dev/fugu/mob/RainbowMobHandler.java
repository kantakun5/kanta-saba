package dev.fugu.mob;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/** Applies RGB-glowing rainbow mobs and cycles leather armor colors. */
public final class RainbowMobHandler {
    static final String TAG = "fugu_rainbow_mob";
    private static final String GLOW_TEAM = "fugu_rgb_glow";
    private static final NamedTextColor[] GLOW_COLORS = {
        NamedTextColor.RED,
        NamedTextColor.GOLD,
        NamedTextColor.YELLOW,
        NamedTextColor.GREEN,
        NamedTextColor.AQUA,
        NamedTextColor.BLUE,
        NamedTextColor.LIGHT_PURPLE,
        NamedTextColor.DARK_PURPLE
    };
    /** Display view_range is ×64. 100 / 64 keeps the RGB outline visible at 100 blocks. */
    private static final float GLOW_VIEW_RANGE = 100f / 64f;

    private final MobBridgeConfig config;
    private final NamespacedKey rainbowKey;
    private final JavaPlugin plugin;
    private final BukkitScheduler scheduler;
    private final Map<UUID, BukkitTask> colorTasks = new ConcurrentHashMap<>();
    private final Map<UUID, BlockDisplay> glowDisplays = new ConcurrentHashMap<>();

    public RainbowMobHandler(MobBridgeConfig config, JavaPlugin plugin) {
        this(config, new NamespacedKey(plugin, "rainbow_mob"), plugin, plugin.getServer().getScheduler());
    }

    RainbowMobHandler(
            MobBridgeConfig config,
            NamespacedKey rainbowKey,
            JavaPlugin plugin,
            BukkitScheduler scheduler) {
        this.config = config;
        this.rainbowKey = rainbowKey;
        this.plugin = plugin;
        this.scheduler = scheduler;
    }

    NamespacedKey rainbowKey() {
        return rainbowKey;
    }

    void apply(LivingEntity mob) {
        mob.getPersistentDataContainer().set(rainbowKey, PersistentDataType.BYTE, (byte) 1);
        mob.addScoreboardTag(TAG);
        mob.setGlowing(true);
        joinGlowTeam(mob);
        mob.customName(
                Component.text("R", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("G", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .append(Component.text("B", NamedTextColor.GREEN, TextDecoration.BOLD))
                        .append(Component.text(" ", NamedTextColor.DARK_GRAY))
                        .append(
                                Component.translatable(mob.getType().translationKey())
                                        .color(NamedTextColor.WHITE)
                                        .decorate(TextDecoration.BOLD)));
        mob.setCustomNameVisible(config.nameVisible());

        EntityEquipment eq = mob.getEquipment();
        if (eq != null) {
            eq.setItemInMainHand(namedSword());
            eq.setHelmet(glowHelmet());
            eq.setChestplate(dyedLeather(Material.LEATHER_CHESTPLATE, Color.WHITE));
            eq.setLeggings(dyedLeather(Material.LEATHER_LEGGINGS, Color.WHITE));
            eq.setBoots(dyedLeather(Material.LEATHER_BOOTS, Color.WHITE));

            float drop = config.dropEquipment() ? 0.05f : 0.0f;
            eq.setItemInMainHandDropChance(drop);
            eq.setHelmetDropChance(drop);
            eq.setChestplateDropChance(drop);
            eq.setLeggingsDropChance(drop);
            eq.setBootsDropChance(drop);
            eq.setItemInOffHandDropChance(0.0f);
        }

        startColorCycle(mob);
        spawnLongRangeGlow(mob);
    }

    boolean isRainbowMob(LivingEntity mob) {
        if (mob == null) {
            return false;
        }
        if (mob.getScoreboardTags().contains(TAG)) {
            return true;
        }
        return mob.getPersistentDataContainer().has(rainbowKey, PersistentDataType.BYTE);
    }

    /**
     * Re-attaches RGB visuals, glow team, and color cycling for a persisted rainbow mob after
     * chunk reload or server restart (BUG-083).
     */
    boolean reattach(LivingEntity mob) {
        if (mob == null || !mob.isValid() || mob.isDead() || !isRainbowMob(mob)) {
            return false;
        }
        if (colorTasks.containsKey(mob.getUniqueId())) {
            return false;
        }
        mob.addScoreboardTag(TAG);
        mob.setGlowing(true);
        joinGlowTeam(mob);
        startColorCycle(mob);
        spawnLongRangeGlow(mob);
        return true;
    }

    /** Cleans orphaned rainbow glow displays and re-attaches persisted rainbow mobs (BUG-083). */
    int reattachEntities(Iterable<? extends Entity> entities) {
        if (entities == null) {
            return 0;
        }
        int attached = 0;
        for (Entity entity : entities) {
            if (entity instanceof BlockDisplay display
                    && display.getScoreboardTags().contains(TAG)
                    && !glowDisplays.containsValue(display)) {
                discardDisplay(display);
            } else if (entity instanceof LivingEntity living && reattach(living)) {
                attached++;
            }
        }
        return attached;
    }

    int reattachLoadedWorlds() {
        int attached = 0;
        for (World world : plugin.getServer().getWorlds()) {
            attached += reattachEntities(world.getEntities());
        }
        return attached;
    }

    boolean isTracked(UUID mobId) {
        return colorTasks.containsKey(mobId);
    }

    void onDeath(LivingEntity mob) {
        leaveGlowTeam(mob);
        removeLongRangeGlow(mob.getUniqueId());
        stopColorCycle(mob.getUniqueId());
    }

    void shutdown() {
        colorTasks.values().forEach(BukkitTask::cancel);
        colorTasks.clear();
        glowDisplays.values().forEach(RainbowMobHandler::discardDisplay);
        glowDisplays.clear();
    }

    private void startColorCycle(LivingEntity mob) {
        UUID id = mob.getUniqueId();
        stopColorCycle(id);
        BukkitTask task =
                scheduler.runTaskTimer(
                                plugin,
                                () -> {
                                    if (!mob.isValid() || mob.isDead()) {
                                        leaveGlowTeam(mob);
                                        removeLongRangeGlow(id);
                                        stopColorCycle(id);
                                        return;
                                    }
                                    long now = System.currentTimeMillis();
                                    float hue = (now % 3000L) / 3000f;
                                    Color c = hsbColor(hue);
                                    cycleGlowColor(now);
                                    spawnRgbDust(mob, c);
                                    tickLongRangeGlow(id, mob, c);
                                    EntityEquipment eq = mob.getEquipment();
                                    if (eq == null) {
                                        return;
                                    }
                                    // get* returns a copy — must set back or RGB never shows.
                                    eq.setHelmet(tintLeather(eq.getHelmet(), c));
                                    eq.setChestplate(tintLeather(eq.getChestplate(), c));
                                    eq.setLeggings(tintLeather(eq.getLeggings(), c));
                                    eq.setBoots(tintLeather(eq.getBoots(), c));
                                },
                                0L,
                                4L);
        colorTasks.put(id, task);
    }

    private void stopColorCycle(UUID id) {
        BukkitTask task = colorTasks.remove(id);
        if (task != null) {
            task.cancel();
        }
    }

    private void spawnLongRangeGlow(LivingEntity mob) {
        removeLongRangeGlow(mob.getUniqueId());
        BlockDisplay display =
                mob.getWorld()
                        .spawn(
                                mob.getLocation(),
                                BlockDisplay.class,
                                d -> {
                                    d.setBlock(Material.WHITE_STAINED_GLASS.createBlockData());
                                    d.setGlowing(true);
                                    d.setGlowColorOverride(Color.RED);
                                    d.setViewRange(GLOW_VIEW_RANGE);
                                    d.setPersistent(false);
                                    d.setInvulnerable(true);
                                    d.setGravity(false);
                                    d.setShadowRadius(0f);
                                    d.setShadowStrength(0f);
                                    d.setDisplayWidth(2.5f);
                                    d.setDisplayHeight(3.5f);
                                    d.setBrightness(new Display.Brightness(15, 15));
                                    d.setTeleportDuration(1);
                                    d.setInterpolationDuration(0);
                                    d.setTransformation(
                                            new Transformation(
                                                    new Vector3f(-0.5f, 0f, -0.5f),
                                                    new AxisAngle4f(),
                                                    new Vector3f(1.0f, 2.0f, 1.0f),
                                                    new AxisAngle4f()));
                                    d.addScoreboardTag(TAG);
                                });
        glowDisplays.put(mob.getUniqueId(), display);
    }

    private void tickLongRangeGlow(UUID mobId, LivingEntity mob, Color color) {
        BlockDisplay display = glowDisplays.get(mobId);
        if (display == null || !display.isValid()) {
            spawnLongRangeGlow(mob);
            display = glowDisplays.get(mobId);
            if (display == null) {
                return;
            }
        }
        display.teleport(mob.getLocation());
        display.setGlowColorOverride(color);
        display.setGlowing(true);
    }

    private void removeLongRangeGlow(UUID mobId) {
        BlockDisplay display = glowDisplays.remove(mobId);
        discardDisplay(display);
    }

    private static void discardDisplay(BlockDisplay display) {
        if (display != null && display.isValid()) {
            display.remove();
        }
    }

    private static void joinGlowTeam(LivingEntity mob) {
        Team team = glowTeam();
        if (team != null) {
            team.addEntity(mob);
        }
    }

    private static void leaveGlowTeam(LivingEntity mob) {
        Team team = glowTeam();
        if (team != null) {
            team.removeEntity(mob);
        }
    }

    private static Team glowTeam() {
        if (Bukkit.getServer() == null) {
            return null;
        }
        var manager = Bukkit.getScoreboardManager();
        if (manager == null) {
            return null;
        }
        Scoreboard board = manager.getMainScoreboard();
        Team team = board.getTeam(GLOW_TEAM);
        if (team == null) {
            team = board.registerNewTeam(GLOW_TEAM);
        }
        return team;
    }

    private static void cycleGlowColor(long nowMs) {
        Team team = glowTeam();
        if (team == null) {
            return;
        }
        int idx = (int) ((nowMs / 200L) % GLOW_COLORS.length);
        team.color(GLOW_COLORS[idx]);
    }

    private static void spawnRgbDust(LivingEntity mob, Color color) {
        var loc = mob.getLocation().add(0.0, 1.0, 0.0);
        mob.getWorld()
                .spawnParticle(
                        Particle.DUST,
                        loc,
                        10,
                        0.45,
                        0.7,
                        0.45,
                        0.0,
                        new Particle.DustOptions(color, 1.3f));
    }

    private static Color hsbColor(float hue) {
        int rgb = java.awt.Color.HSBtoRGB(hue, 1.0f, 1.0f) & 0xFFFFFF;
        return Color.fromRGB((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
    }

    private static ItemStack tintLeather(ItemStack stack, Color color) {
        if (stack == null || stack.getType().isAir()) {
            return stack;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof LeatherArmorMeta leather) {
            leather.setColor(color);
            stack.setItemMeta(leather);
        }
        return stack;
    }

    private static ItemStack namedSword() {
        ItemStack sword = new ItemStack(Material.GOLDEN_SWORD);
        enchant(sword, Enchantment.SHARPNESS, 5);
        enchant(sword, Enchantment.UNBREAKING, 3);
        ItemMeta meta = sword.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text("RGB剣", NamedTextColor.YELLOW, TextDecoration.BOLD));
            sword.setItemMeta(meta);
        }
        return sword;
    }

    private static ItemStack glowHelmet() {
        ItemStack helm = new ItemStack(Material.LEATHER_HELMET);
        ItemMeta meta = helm.getItemMeta();
        if (meta instanceof LeatherArmorMeta leather) {
            leather.setColor(Color.WHITE);
            leather.displayName(
                    Component.text("RGB冠", NamedTextColor.AQUA, TextDecoration.BOLD));
            helm.setItemMeta(leather);
        }
        enchant(helm, Enchantment.PROTECTION, 4);
        return helm;
    }

    private static ItemStack dyedLeather(Material material, Color color) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof LeatherArmorMeta leather) {
            leather.setColor(color);
            leather.displayName(
                    Component.text("RGB防具", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD));
            stack.setItemMeta(leather);
        }
        enchant(stack, Enchantment.PROTECTION, 4);
        return stack;
    }

    private static void enchant(ItemStack stack, Enchantment enchantment, int level) {
        if (level <= 0) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.addEnchant(enchantment, level, true);
        stack.setItemMeta(meta);
    }
}
