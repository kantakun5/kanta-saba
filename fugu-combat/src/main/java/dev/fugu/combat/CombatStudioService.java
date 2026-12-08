package dev.fugu.combat;

import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatMotionCodec;
import dev.fugu.combat.core.CombatMotionCodec.MotionCommand;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Server-side controller for the in-game {@code /combat studio} motion review environment.
 * Sends {@code fugu:combat_motion_s2c} ({@code FCM1} v1) commands when Companion is connected and
 * manages per-admin studio training dummies cleanly even in server-only environments.
 */
public final class CombatStudioService implements Listener {
    public static final List<String> CANONICAL_CLIPS =
            List.of(
                    "hunter_basic_1",
                    "hunter_basic_2",
                    "hunter_basic_3",
                    "hunter_heavy",
                    "hunter_heavy_combo",
                    "hunter_dodge",
                    "hunter_just_dodge",
                    "hunter_dash_attack",
                    "hunter_plunge",
                    "hunter_rapid",
                    "hunter_trap",
                    "hunter_mark",
                    "hunter_backstep",
                    "hunter_rain",
                    "hunter_net",
                    "hunter_blast",
                    "hunter_ult",
                    "hunter_ult_evolved",
                    "warrior_basic_1",
                    "warrior_basic_2",
                    "warrior_basic_3",
                    "warrior_heavy",
                    "warrior_heavy_combo",
                    "warrior_dodge",
                    "warrior_just_dodge",
                    "warrior_dash_attack",
                    "warrior_plunge",
                    "warrior_cleave",
                    "warrior_charge",
                    "warrior_guard",
                    "warrior_slam",
                    "warrior_whirlwind",
                    "warrior_warcry",
                    "warrior_counter",
                    "warrior_ult",
                    "warrior_ult_evolved",
                    "mage_basic_1",
                    "mage_basic_2",
                    "mage_basic_3",
                    "mage_heavy",
                    "mage_heavy_combo",
                    "mage_dodge",
                    "mage_just_dodge",
                    "mage_dash_attack",
                    "mage_plunge",
                    "mage_fireball",
                    "mage_frost_nova",
                    "mage_sanctuary",
                    "mage_chain_lightning",
                    "mage_blink",
                    "mage_arcane_orb",
                    "mage_gravity",
                    "mage_ult",
                    "mage_ult_evolved",
                    "assassin_basic_1",
                    "assassin_basic_2",
                    "assassin_basic_3",
                    "assassin_heavy",
                    "assassin_heavy_combo",
                    "assassin_dodge",
                    "assassin_just_dodge",
                    "assassin_dash_attack",
                    "assassin_plunge",
                    "assassin_shadow_step",
                    "assassin_venom",
                    "assassin_flurry",
                    "assassin_smoke",
                    "assassin_shuriken",
                    "assassin_detonate",
                    "assassin_cull",
                    "assassin_ult",
                    "assassin_ult_evolved",
                    "priest_basic_1",
                    "priest_basic_2",
                    "priest_basic_3",
                    "priest_heavy",
                    "priest_heavy_combo",
                    "priest_dodge",
                    "priest_just_dodge",
                    "priest_dash_attack",
                    "priest_plunge",
                    "priest_heal",
                    "priest_smite",
                    "priest_aegis",
                    "priest_bloom",
                    "priest_purify",
                    "priest_blessing",
                    "priest_lance",
                    "priest_ult",
                    "priest_ult_evolved",
                    "necromancer_basic_1",
                    "necromancer_basic_2",
                    "necromancer_basic_3",
                    "necromancer_heavy",
                    "necromancer_heavy_combo",
                    "necromancer_dodge",
                    "necromancer_just_dodge",
                    "necromancer_dash_attack",
                    "necromancer_plunge",
                    "necromancer_summon",
                    "necromancer_curse",
                    "necromancer_drain",
                    "necromancer_frost_scythe",
                    "necromancer_bone_prison",
                    "necromancer_corpse_burst",
                    "necromancer_wraith_armor",
                    "necromancer_ult",
                    "necromancer_ult_evolved");
    public static final float MIN_STUDIO_SPEED = 0.05f;
    public static final float MAX_STUDIO_SPEED = 2.0f;
    public static final int MIN_FRAME = 0;
    public static final int MAX_FRAME = CombatMotionCodec.MAX_FRAME;
    public static final int MAX_TAG_CHARS = 32;
    public static final double STUDIO_DUMMY_DISTANCE = 3.5;
    private static final double[] STUDIO_DUMMY_DISTANCES = {STUDIO_DUMMY_DISTANCE, 2.5, 1.5};
    private static final Pattern TAG_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]+$");
    private static final Set<Material> HAZARDOUS_GROUND_MATERIALS =
            Set.of(
                    Material.LAVA,
                    Material.MAGMA_BLOCK,
                    Material.FIRE,
                    Material.SOUL_FIRE,
                    Material.CAMPFIRE,
                    Material.SOUL_CAMPFIRE,
                    Material.CACTUS,
                    Material.SWEET_BERRY_BUSH);
    private static final Set<Material> HAZARDOUS_SPACE_MATERIALS =
            Set.of(
                    Material.FIRE,
                    Material.SOUL_FIRE,
                    Material.CAMPFIRE,
                    Material.SOUL_CAMPFIRE,
                    Material.LAVA,
                    Material.NETHER_PORTAL,
                    Material.END_PORTAL,
                    Material.END_GATEWAY);

    private final JavaPlugin plugin;
    private final CombatModeService modeService;
    private final SoulService souls;
    private final TrainingDummyService dummyService;
    private final Set<UUID> activeStudios = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> studioDummyByPlayer = new ConcurrentHashMap<>();

    public CombatStudioService(
            JavaPlugin plugin,
            CombatModeService modeService,
            SoulService souls,
            TrainingDummyService dummyService) {
        this.plugin = plugin;
        this.modeService = modeService;
        this.souls = souls;
        this.dummyService = dummyService;
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, CombatMotionCodec.CHANNEL_MOTION_S2C);
    }

    public void stop() {
        for (UUID dummyId : studioDummyByPlayer.values()) {
            dummyService.removeStudioDummy(dummyId);
        }
        studioDummyByPlayer.clear();
        activeStudios.clear();
        dummyService.removeAllStudioDummies();
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, CombatMotionCodec.CHANNEL_MOTION_S2C);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        boolean wasInStudio = activeStudios.remove(playerId);
        UUID removedDummy = studioDummyByPlayer.remove(playerId);
        if (removedDummy != null) {
            dummyService.removeStudioDummy(removedDummy);
        }
        if (wasInStudio) {
            sendMotionCommand(player, MotionCommand.studioOff());
        }
    }

    public static List<String> canonicalClips() {
        return CANONICAL_CLIPS;
    }

    public static boolean isValidMotionId(String motionId) {
        return CombatMotionCodec.isValidMotionId(motionId);
    }

    public static float clampStudioSpeed(float speed) {
        if (!Float.isFinite(speed)) {
            return 1.0f;
        }
        return Math.max(MIN_STUDIO_SPEED, Math.min(MAX_STUDIO_SPEED, speed));
    }

    public static int clampFrame(int frame) {
        return Math.max(MIN_FRAME, Math.min(MAX_FRAME, frame));
    }

    public static String formatSpeed(float speed) {
        String raw = String.format(Locale.ROOT, "%.2f", clampStudioSpeed(speed));
        if (raw.endsWith("0") && !raw.endsWith(".0")) {
            return raw.substring(0, raw.length() - 1);
        }
        return raw;
    }

    public boolean isInStudio(UUID playerId) {
        return playerId != null && activeStudios.contains(playerId);
    }

    public int activeStudioCount() {
        return activeStudios.size();
    }

    public String enter(Player player) {
        if (player == null) {
            return "";
        }
        UUID playerId = player.getUniqueId();
        modeService.setMode(player, CombatMode.COMBAT);
        souls.set(player, Math.max(100, souls.cap(player)));
        removeOwnedStudioDummy(playerId);

        Location dummyLoc = computeStudioDummyLocation(player);
        ArmorStand stand = dummyService.spawnStudioDummy(player, dummyLoc);
        if (stand != null) {
            studioDummyByPlayer.put(playerId, stand.getUniqueId());
        }
        activeStudios.add(playerId);
        boolean sent = sendMotionCommand(player, MotionCommand.studioOn());
        String msg =
                "[Studio] モーションスタジオを開始しました（対象かかし設置・戦闘モード）"
                        + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String exit(Player player) {
        if (player == null) {
            return "";
        }
        UUID playerId = player.getUniqueId();
        removeOwnedStudioDummy(playerId);
        activeStudios.remove(playerId);
        boolean sent = sendMotionCommand(player, MotionCommand.studioOff());
        String msg = "[Studio] モーションスタジオを終了しました" + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String play(Player player, String motionId, float speed) {
        if (player == null) {
            return "";
        }
        if (!isValidMotionId(motionId)) {
            String err = "無効なモーションIDです: " + motionId + " (^[a-z0-9_-]{1,48}$)";
            player.sendMessage("§c[Studio] " + err);
            return err;
        }
        float clampedSpeed = clampStudioSpeed(speed);
        boolean sent = sendMotionCommand(player, MotionCommand.play(motionId, clampedSpeed));
        String msg =
                "[Studio] 再生: "
                        + motionId
                        + " (速度 "
                        + formatSpeed(clampedSpeed)
                        + "x)"
                        + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String pause(Player player) {
        if (player == null) {
            return "";
        }
        boolean sent = sendMotionCommand(player, MotionCommand.pause());
        String msg = "[Studio] 一時停止" + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String stopPlayback(Player player) {
        if (player == null) {
            return "";
        }
        boolean sent = sendMotionCommand(player, MotionCommand.stop());
        String msg = "[Studio] 停止" + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String frame(Player player, int frame) {
        if (player == null) {
            return "";
        }
        int clampedFrame = clampFrame(frame);
        boolean sent = sendMotionCommand(player, MotionCommand.frame(clampedFrame));
        String msg = "[Studio] フレーム移動: " + clampedFrame + "F" + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String speed(Player player, float speed) {
        if (player == null) {
            return "";
        }
        float clampedSpeed = clampStudioSpeed(speed);
        boolean sent = sendMotionCommand(player, MotionCommand.speed(clampedSpeed));
        String msg =
                "[Studio] 再生速度: " + formatSpeed(clampedSpeed) + "x" + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String reload(Player player) {
        if (player == null) {
            return "";
        }
        boolean sent = sendMotionCommand(player, MotionCommand.reload());
        String msg = "[Studio] モーションJSONホットリロード要求を送信しました" + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public String capture(Player player, String motionId, String tag) {
        if (player == null) {
            return "";
        }
        if (!isValidMotionId(motionId)) {
            String err = "無効なモーションIDです: " + motionId + " (^[a-z0-9_-]{1,48}$)";
            player.sendMessage("§c[Studio] " + err);
            return err;
        }
        String cleanTag = sanitizeTag(tag);
        boolean sent = sendMotionCommand(player, MotionCommand.capture(motionId, cleanTag));
        String msg =
                "[Studio] 自動キーフレーム撮影開始: "
                        + motionId
                        + (cleanTag.isEmpty() ? "" : " [" + cleanTag + "]")
                        + companionSuffix(sent);
        player.sendMessage("§a" + msg);
        return msg;
    }

    public boolean isCompanionListening(Player player) {
        return player != null
                && player.isOnline()
                && player.getListeningPluginChannels().contains(CombatMotionCodec.CHANNEL_MOTION_S2C);
    }

    private void removeOwnedStudioDummy(UUID playerId) {
        UUID existing = studioDummyByPlayer.remove(playerId);
        if (existing != null) {
            dummyService.removeStudioDummy(existing);
        }
    }

    private boolean sendMotionCommand(Player player, MotionCommand command) {
        if (!isCompanionListening(player)) {
            return false;
        }
        try {
            byte[] payload = CombatMotionCodec.encode(command);
            player.sendPluginMessage(plugin, CombatMotionCodec.CHANNEL_MOTION_S2C, payload);
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("combat_motion_s2c send failed: " + ex.getMessage());
            return false;
        }
    }

    private static String companionSuffix(boolean sent) {
        return sent ? "" : " §7(Companion未接続)";
    }

    public static String sanitizeTag(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || !TAG_PATTERN.matcher(trimmed).matches()) {
            return "";
        }
        if (trimmed.length() > MAX_TAG_CHARS) {
            return trimmed.substring(0, MAX_TAG_CHARS);
        }
        return trimmed;
    }

    static boolean isHazardousGround(Material type) {
        return type == null || HAZARDOUS_GROUND_MATERIALS.contains(type);
    }

    static boolean isHazardousSpace(Material type) {
        return type == null || HAZARDOUS_SPACE_MATERIALS.contains(type);
    }

    record BlockSample(Material type, boolean solid, boolean passable, boolean liquid) {}

    @FunctionalInterface
    interface BlockSampler {
        BlockSample sample(int x, int y, int z);
    }

    static boolean isSafeDummyGround(BlockSample block) {
        return block != null
                && block.type() != null
                && block.solid()
                && !block.liquid()
                && !isHazardousGround(block.type());
    }

    static boolean isSafeDummySpace(BlockSample block) {
        return block != null
                && block.type() != null
                && block.passable()
                && !block.liquid()
                && !isHazardousSpace(block.type());
    }

    static Location computeStudioDummyLocation(Player player) {
        Location base = player.getLocation();
        World world = base.getWorld();
        if (world == null) {
            Location fallback = base.clone();
            fallback.setYaw((base.getYaw() + 180.0f) % 360.0f);
            fallback.setPitch(0.0f);
            return fallback;
        }
        return computeStudioDummyLocation(
                base,
                world.getMinHeight(),
                world.getMaxHeight(),
                (x, y, z) -> {
                    Block block = world.getBlockAt(x, y, z);
                    return new BlockSample(
                            block.getType(),
                            block.getType().isSolid(),
                            block.isPassable(),
                            block.isLiquid());
                });
    }

    static Location computeStudioDummyLocation(
            Location base, int minHeight, int maxHeight, BlockSampler sampler) {
        Vector dir = base.getDirection().clone().setY(0);
        if (dir.lengthSquared() < 1.0e-6) {
            double yawRad = Math.toRadians(base.getYaw());
            dir = new Vector(-Math.sin(yawRad), 0.0, Math.cos(yawRad));
        }
        dir.normalize();
        float facingPlayerYaw = (base.getYaw() + 180.0f) % 360.0f;
        if (sampler != null) {
            int playerY = base.getBlockY();
            int[] offsets = {0, -1, 1, -2, 2};
            for (double distance : STUDIO_DUMMY_DISTANCES) {
                Location candidate = base.clone().add(dir.clone().multiply(distance));
                int bx = candidate.getBlockX();
                int bz = candidate.getBlockZ();
                for (int dy : offsets) {
                    int y = playerY + dy;
                    if (y <= minHeight + 1 || y >= maxHeight - 2) {
                        continue;
                    }
                    if (isSafeDummyGround(sampler.sample(bx, y - 1, bz))
                            && isSafeDummySpace(sampler.sample(bx, y, bz))
                            && isSafeDummySpace(sampler.sample(bx, y + 1, bz))) {
                        candidate.setY(y);
                        candidate.setYaw(facingPlayerYaw);
                        candidate.setPitch(0.0f);
                        return candidate;
                    }
                }
            }
        }
        Location fallback = base.clone();
        fallback.setYaw(facingPlayerYaw);
        fallback.setPitch(0.0f);
        return fallback;
    }
}
