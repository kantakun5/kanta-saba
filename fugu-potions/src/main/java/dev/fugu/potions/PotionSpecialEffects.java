package dev.fugu.potions;

import dev.fugu.api.qol.BlockPosKey;
import dev.fugu.api.qol.HandKind;
import dev.fugu.api.qol.InteractActionKind;
import dev.fugu.api.qol.InteractInputClaimService;
import dev.fugu.potions.actionbar.PotionsActionBarCompat;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Runtime handlers and pure safety helpers for the B-187 romance potions.
 */
public final class PotionSpecialEffects {
    public static final NamespacedKey DECOY_OWNER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:decoy_owner"));

    public static final double MAGNET_RADIUS = 8.0d;
    public static final double MAGNET_MAX_SPEED = 0.45d;
    public static final int ORE_SONAR_RADIUS = 12;
    public static final long ORE_SONAR_INTERVAL_MILLIS = 4_000L;
    public static final double DASH_HORIZONTAL_SPEED = 1.15d;
    public static final double DASH_VERTICAL_SPEED = 0.15d;
    public static final long DASH_COOLDOWN_MILLIS = 4_000L;
    public static final double DASH_WALL_CHECK_DISTANCE = 1.5d;
    public static final int DECOY_INVIS_TICKS = 100;
    public static final long DECOY_DURATION_MILLIS = 5_000L;
    public static final double DECOY_TAUNT_RADIUS = 10.0d;
    public static final long FEATHER_ICE_DURATION_MILLIS = 2_000L;

    private static final String[] CARDINAL_JA = {"北", "北東", "東", "南東", "南", "南西", "西", "北西"};

    public static final int[] RAINBOW_PALETTE_RGB = {
            0xFF3B30, // 赤
            0xFF8C00, // 橙
            0xFFE020, // 黄
            0x34C759, // 緑
            0x00D4FF, // 水色
            0x2F6BFF, // 青
            0xB54BFF  // 紫
    };

    public static final float RAINBOW_DUST_SIZE = 1.25f;

    private static final Set<Material> RARE_ORES = EnumSet.of(
            Material.DIAMOND_ORE,
            Material.DEEPSLATE_DIAMOND_ORE,
            Material.EMERALD_ORE,
            Material.DEEPSLATE_EMERALD_ORE,
            Material.ANCIENT_DEBRIS,
            Material.GOLD_ORE,
            Material.DEEPSLATE_GOLD_ORE,
            Material.NETHER_GOLD_ORE);

    private static final Set<Material> USABLE_RIGHT_CLICK_ITEMS = EnumSet.of(
            Material.POTION,
            Material.SPLASH_POTION,
            Material.LINGERING_POTION,
            Material.MILK_BUCKET,
            Material.HONEY_BOTTLE,
            Material.BOW,
            Material.CROSSBOW,
            Material.TRIDENT,
            Material.SHIELD,
            Material.FISHING_ROD,
            Material.SPYGLASS,
            Material.GOAT_HORN,
            Material.ENDER_PEARL,
            Material.ENDER_EYE,
            Material.SNOWBALL,
            Material.EGG,
            Material.WIND_CHARGE,
            Material.FIREWORK_ROCKET,
            Material.BUCKET,
            Material.WATER_BUCKET,
            Material.LAVA_BUCKET,
            Material.POWDER_SNOW_BUCKET,
            Material.AXOLOTL_BUCKET,
            Material.COD_BUCKET,
            Material.SALMON_BUCKET,
            Material.PUFFERFISH_BUCKET,
            Material.TROPICAL_FISH_BUCKET,
            Material.TADPOLE_BUCKET,
            Material.FLINT_AND_STEEL,
            Material.BONE_MEAL,
            Material.SHEARS,
            Material.BRUSH,
            Material.BUNDLE,
            Material.EXPERIENCE_BOTTLE,
            Material.GLASS_BOTTLE,
            Material.WRITABLE_BOOK,
            Material.WRITTEN_BOOK,
            Material.MAP,
            Material.FILLED_MAP,
            Material.MINECART,
            Material.CHEST_MINECART,
            Material.HOPPER_MINECART,
            Material.TNT_MINECART,
            Material.FURNACE_MINECART,
            Material.LEAD,
            Material.NAME_TAG,
            Material.SADDLE,
            Material.ARMOR_STAND,
            Material.ITEM_FRAME,
            Material.GLOW_ITEM_FRAME,
            Material.PAINTING,
            Material.OMINOUS_BOTTLE);

    private final Map<UUID, DecoyEntry> decoys = new LinkedHashMap<>();
    private final Map<UUID, Long> dashCooldownEnds = new LinkedHashMap<>();
    private final Map<UUID, Long> nextSonarMillis = new LinkedHashMap<>();
    private final TempIceTracker tempIce = new TempIceTracker();
    private int fastTickCount;

    private record DecoyEntry(UUID standId, long expiresAtMillis) {}

    public record BlockPos(UUID worldId, int x, int y, int z) {}

    /** Tracks temporary frosted-ice positions and restores them by timer, chunk unload, or shutdown. */
    public static final class TempIceTracker {
        private final Map<BlockPos, Long> entries = new LinkedHashMap<>();

        public void mark(BlockPos pos, long expiresAtMillis) {
            if (pos != null) {
                entries.put(pos, expiresAtMillis);
            }
        }

        public boolean contains(BlockPos pos) {
            return pos != null && entries.containsKey(pos);
        }

        public boolean remove(BlockPos pos) {
            return pos != null && entries.remove(pos) != null;
        }

        public List<BlockPos> pollExpired(long nowMillis) {
            if (entries.isEmpty()) {
                return List.of();
            }
            List<BlockPos> expired = new ArrayList<>();
            Iterator<Map.Entry<BlockPos, Long>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<BlockPos, Long> entry = it.next();
                if (entry.getValue() <= nowMillis) {
                    expired.add(entry.getKey());
                    it.remove();
                }
            }
            return expired;
        }

        public List<BlockPos> consumeChunk(UUID worldId, int chunkX, int chunkZ) {
            if (worldId == null || entries.isEmpty()) {
                return List.of();
            }
            List<BlockPos> out = new ArrayList<>();
            Iterator<BlockPos> it = entries.keySet().iterator();
            while (it.hasNext()) {
                BlockPos pos = it.next();
                if (worldId.equals(pos.worldId()) && (pos.x() >> 4) == chunkX && (pos.z() >> 4) == chunkZ) {
                    out.add(pos);
                    it.remove();
                }
            }
            return out;
        }

        public List<BlockPos> drainAll() {
            if (entries.isEmpty()) {
                return List.of();
            }
            List<BlockPos> out = List.copyOf(entries.keySet());
            entries.clear();
            return out;
        }

        public int size() {
            return entries.size();
        }
    }

    public static boolean isRaidWorld(World world) {
        return world != null && isRaidWorldName(world.getName());
    }

    public static boolean isRaidWorldName(String worldName) {
        return worldName != null && worldName.toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    public static boolean isRareOre(Material material) {
        return material != null && RARE_ORES.contains(material);
    }

    public static String oreNameJa(Material material) {
        if (material == null) {
            return "希少鉱石";
        }
        return switch (material) {
            case DIAMOND_ORE -> "ダイヤ鉱石";
            case DEEPSLATE_DIAMOND_ORE -> "深層ダイヤ鉱石";
            case EMERALD_ORE -> "エメラルド鉱石";
            case DEEPSLATE_EMERALD_ORE -> "深層エメラルド鉱石";
            case ANCIENT_DEBRIS -> "古代の残骸";
            case GOLD_ORE -> "金鉱石";
            case DEEPSLATE_GOLD_ORE -> "深層金鉱石";
            case NETHER_GOLD_ORE -> "ネザー金鉱石";
            default -> "希少鉱石";
        };
    }

    /**
     * Computes the 8-way Japanese compass direction in Minecraft coordinates (+X east, +Z south).
     */
    public static String cardinalDirectionJa(double dx, double dz) {
        if (Math.hypot(dx, dz) < 0.5d) {
            return "足元";
        }
        double angle = Math.toDegrees(Math.atan2(dx, -dz));
        if (angle < 0.0d) {
            angle += 360.0d;
        }
        int index = (int) Math.floor((angle + 22.5d) / 45.0d) & 7;
        return CARDINAL_JA[index];
    }

    public static boolean isPureWaterSource(Block block) {
        return block != null && isPureWaterSourceData(block.getType(), block.getBlockData());
    }

    public static boolean isPureWaterSourceData(Material type, BlockData data) {
        return type == Material.WATER && data instanceof Levelled lvl && lvl.getLevel() == 0;
    }

    public static Vector clampMagnetVelocity(Vector delta) {
        if (delta == null) {
            return new Vector();
        }
        double dist = delta.length();
        if (dist <= 1.0e-6d) {
            return new Vector();
        }
        double speed = Math.min(MAGNET_MAX_SPEED, dist * 0.35d);
        return delta.clone().normalize().multiply(speed);
    }

    public static boolean isDashBlocked(
            double x, double y, double z, double dirX, double dirZ, PotionLogic.BlockGrid collidableGrid) {
        if (collidableGrid == null) {
            return true;
        }
        double horiz = Math.hypot(dirX, dirZ);
        if (horiz <= 1.0e-6d) {
            return false;
        }
        double nx = dirX / horiz;
        double nz = dirZ / horiz;
        for (double step : new double[] {0.5d, 1.0d, DASH_WALL_CHECK_DISTANCE}) {
            int bx = (int) Math.floor(x + nx * step);
            int bz = (int) Math.floor(z + nz * step);
            int feetY = (int) Math.floor(y + 0.2d);
            int headY = (int) Math.floor(y + 1.2d);
            if (collidableGrid.blocked(bx, feetY, bz) || collidableGrid.blocked(bx, headY, bz)) {
                return true;
            }
        }
        return false;
    }

    public static Color rainbowColor(int step) {
        int rgb = RAINBOW_PALETTE_RGB[Math.floorMod(step, RAINBOW_PALETTE_RGB.length)];
        return Color.fromRGB(rgb);
    }

    public void onDrink(Player player, PotionKind kind) {
        if (player == null || kind == null) {
            return;
        }
        if (kind == PotionKind.DECOY_CLONE) {
            spawnDecoy(player);
        } else if (kind == PotionKind.ORE_SONAR) {
            nextSonarMillis.put(player.getUniqueId(), System.currentTimeMillis() + 200L);
        }
    }

    public void fastTick(
            long nowMillis, Function<PotionKind, List<UUID>> playersWithKind, Predicate<UUID> decoyActiveCheck) {
        fastTickCount++;
        expireDecoys(nowMillis, decoyActiveCheck);
        expireTempIce(nowMillis);

        for (UUID id : playersWithKind.apply(PotionKind.FEATHER_STEP)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                applyFeatherStep(player, nowMillis);
            }
        }

        if ((fastTickCount % 5) == 0) {
            for (UUID id : playersWithKind.apply(PotionKind.MAGNET)) {
                Player player = Bukkit.getPlayer(id);
                if (player != null) {
                    applyMagnet(player);
                }
            }
        }

        if ((fastTickCount % 4) == 0) {
            int step = (fastTickCount / 4) * 2;
            for (UUID id : playersWithKind.apply(PotionKind.RAINBOW_AURA)) {
                Player player = Bukkit.getPlayer(id);
                if (player != null) {
                    applyRainbowAura(player, step);
                }
            }
        }

        for (UUID id : playersWithKind.apply(PotionKind.ORE_SONAR)) {
            long due = nextSonarMillis.getOrDefault(id, 0L);
            if (nowMillis < due) {
                continue;
            }
            nextSonarMillis.put(id, nowMillis + ORE_SONAR_INTERVAL_MILLIS);
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                applyOreSonar(player);
            }
        }
    }

    public void slowTick(long nowMillis, Predicate<UUID> decoyActiveCheck) {
        tickDecoys(nowMillis, decoyActiveCheck);
        expireTempIce(nowMillis);
    }

    public void onInteract(PlayerInteractEvent event, boolean dashWindActive) {
        if (!dashWindActive || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action == Action.RIGHT_CLICK_BLOCK && isInteractiveBlock(event.getClickedBlock())) {
            return;
        }
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();
        if (!player.isSneaking() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (isUseOrPlaceItem(hand)) {
            return;
        }
        long now = System.currentTimeMillis();
        long cdEnd = dashCooldownEnds.getOrDefault(player.getUniqueId(), 0L);
        if (now < cdEnd) {
            double remain = Math.ceil((cdEnd - now) / 100.0d) / 10.0d;
            PotionsActionBarCompat.show("FuguPotions", player, PotionFeedback.actionBar(
                    PotionKind.DASH_WIND, "疾風ダッシュ：クールダウン残り " + remain + "秒"));
            claimDashInput(event);
            return;
        }
        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            // All dash gates already passed; the recognized dash input is consumed here too.
            claimDashInput(event);
            return;
        }
        Vector look = loc.getDirection().setY(0.0d);
        if (look.lengthSquared() <= 1.0e-6d) {
            claimDashInput(event);
            return;
        }
        look.normalize();
        boolean blocked = isDashBlocked(
                loc.getX(),
                loc.getY(),
                loc.getZ(),
                look.getX(),
                look.getZ(),
                (bx, by, bz) -> {
                    if (by < world.getMinHeight() || by >= world.getMaxHeight()) {
                        return false;
                    }
                    return world.getBlockAt(bx, by, bz).isCollidable();
                });
        if (blocked) {
            PotionsActionBarCompat.show("FuguPotions", player, PotionFeedback.actionBar(PotionKind.DASH_WIND, "前方に壁があるため疾風ダッシュ中止"));
            claimDashInput(event);
            return;
        }
        Vector dash = look.multiply(DASH_HORIZONTAL_SPEED).setY(Math.max(player.getVelocity().getY(), DASH_VERTICAL_SPEED));
        player.setVelocity(dash);
        claimDashInput(event);
        dashCooldownEnds.put(player.getUniqueId(), now + DASH_COOLDOWN_MILLIS);
        world.spawnParticle(Particle.CLOUD, loc.clone().add(0.0d, 0.5d, 0.0d), 10, 0.25d, 0.25d, 0.25d, 0.04d);
        world.playSound(loc, Sound.ENTITY_BREEZE_WIND_BURST, SoundCategory.PLAYERS, 0.45f, 1.3f);
    }

    public boolean onTempIceBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        BlockPos pos = posOf(block);
        if (!tempIce.remove(pos)) {
            return false;
        }
        event.setDropItems(false);
        event.setExpToDrop(0);
        event.setCancelled(true);
        restoreWater(block, true);
        return true;
    }

    public boolean onTempIceFade(BlockFadeEvent event) {
        Block block = event.getBlock();
        BlockPos pos = posOf(block);
        if (!tempIce.remove(pos)) {
            return false;
        }
        event.setCancelled(true);
        restoreWater(block, true);
        return true;
    }

    public boolean onTempIcePistonExtend(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) {
            if (tempIce.contains(posOf(block))) {
                event.setCancelled(true);
                return true;
            }
        }
        return false;
    }

    public boolean onTempIcePistonRetract(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) {
            if (tempIce.contains(posOf(block))) {
                event.setCancelled(true);
                return true;
            }
        }
        return false;
    }

    public void onTempIceExplode(List<Block> blockList) {
        if (blockList == null || blockList.isEmpty() || tempIce.size() == 0) {
            return;
        }
        Iterator<Block> it = blockList.iterator();
        while (it.hasNext()) {
            Block block = it.next();
            if (tempIce.remove(posOf(block))) {
                it.remove();
                restoreWater(block, false);
            }
        }
    }

    public void onChunkUnload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        World world = event.getWorld();
        List<BlockPos> positions = tempIce.consumeChunk(world.getUID(), chunk.getX(), chunk.getZ());
        for (BlockPos pos : positions) {
            Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            restoreWater(block, false);
        }
    }

    public void onEntitiesLoad(EntitiesLoadEvent event, Predicate<UUID> decoyActiveCheck) {
        long now = System.currentTimeMillis();
        for (Entity entity : event.getEntities()) {
            if (!(entity instanceof ArmorStand stand)) {
                continue;
            }
            String ownerRaw = stand.getPersistentDataContainer().get(DECOY_OWNER_KEY, PersistentDataType.STRING);
            if (ownerRaw == null) {
                continue;
            }
            UUID ownerId = parseUuid(ownerRaw);
            DecoyEntry active = ownerId == null ? null : decoys.get(ownerId);
            boolean keep = active != null
                    && active.standId().equals(stand.getUniqueId())
                    && now < active.expiresAtMillis()
                    && decoyActiveCheck.test(ownerId);
            if (!keep) {
                stand.remove();
            }
        }
    }

    public boolean isOwnedDecoy(Entity entity) {
        return entity instanceof ArmorStand stand
                && stand.getPersistentDataContainer().has(DECOY_OWNER_KEY, PersistentDataType.STRING);
    }

    /** Pure read: whether the coordinate is tracked temporary frosted ice. */
    public boolean isTempIceBlock(UUID worldId, int x, int y, int z) {
        return worldId != null && tempIce.contains(new BlockPos(worldId, x, y, z));
    }

    /**
     * Records this dash input as consumed for other right-click consumers (B-243a).
     * Caller-side {@link LinkageError} isolation keeps {@code dev.fugu.api.qol.*} non-exposed
     * when FuguCore / fugu-core-api is absent ({@code softdepend}).
     */
    private void claimDashInput(PlayerInteractEvent event) {
        try {
            Player player = event.getPlayer();
            if (player == null) {
                return;
            }
            InteractInputClaimService claims = InteractInputClaimService.shared();
            long tick = Bukkit.getCurrentTick();
            Block clicked = event.getClickedBlock();
            if (event.getAction() == Action.RIGHT_CLICK_BLOCK && clicked != null && clicked.getWorld() != null) {
                claims.claimBlockInteract(
                        player.getUniqueId(),
                        tick,
                        HandKind.MAIN_HAND,
                        InteractActionKind.RIGHT_CLICK_BLOCK,
                        new BlockPosKey(clicked.getWorld().getUID(), clicked.getX(), clicked.getY(), clicked.getZ()),
                        "FuguPotions");
            } else {
                InteractActionKind kind = event.getAction() == Action.RIGHT_CLICK_BLOCK
                        ? InteractActionKind.RIGHT_CLICK_BLOCK
                        : InteractActionKind.RIGHT_CLICK_AIR;
                claims.claimAirInteract(
                        player.getUniqueId(), tick, HandKind.MAIN_HAND, kind, "FuguPotions");
            }
        } catch (LinkageError | RuntimeException ignored) {
            // QoL claim service unavailable; dash behaviour is unchanged.
        }
    }

    public void clearKind(UUID playerId, PotionKind kind) {
        if (playerId == null || kind == null) {
            return;
        }
        switch (kind) {
            case DECOY_CLONE -> removeDecoy(playerId);
            case DASH_WIND -> dashCooldownEnds.remove(playerId);
            case ORE_SONAR -> nextSonarMillis.remove(playerId);
            default -> {}
        }
    }

    public void clearPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        removeDecoy(playerId);
        dashCooldownEnds.remove(playerId);
        nextSonarMillis.remove(playerId);
    }

    public void shutdown() {
        for (UUID ownerId : List.copyOf(decoys.keySet())) {
            removeDecoy(ownerId);
        }
        dashCooldownEnds.clear();
        nextSonarMillis.clear();
        for (BlockPos pos : tempIce.drainAll()) {
            restoreWaterAt(pos);
        }
    }

    public void spawnDecoy(Player player) {
        if (player == null || !player.isOnline() || player.getWorld() == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        removeDecoy(playerId);
        player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, DECOY_INVIS_TICKS, 0, false, false, true));
        Location loc = player.getLocation().clone();
        ArmorStand stand = player.getWorld().spawn(loc, ArmorStand.class, created -> {
            created.setPersistent(false);
            created.setInvulnerable(true);
            created.setGlowing(true);
            created.setGravity(false);
            created.setBasePlate(false);
            created.setArms(true);
            created.setCanPickupItems(false);
            created.customName(Component.text(player.getName(), NamedTextColor.AQUA));
            created.setCustomNameVisible(true);
            created.addDisabledSlots(
                    EquipmentSlot.HEAD,
                    EquipmentSlot.CHEST,
                    EquipmentSlot.LEGS,
                    EquipmentSlot.FEET,
                    EquipmentSlot.HAND,
                    EquipmentSlot.OFF_HAND);
            created.getPersistentDataContainer()
                    .set(DECOY_OWNER_KEY, PersistentDataType.STRING, playerId.toString());
            copyEquipment(player, created);
        });
        decoys.put(playerId, new DecoyEntry(stand.getUniqueId(), System.currentTimeMillis() + DECOY_DURATION_MILLIS));
        attractMobsToDecoy(stand);
    }

    private void applyMagnet(Player player) {
        if (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        Location target = player.getLocation().add(0.0d, 0.25d, 0.0d);
        UUID playerId = player.getUniqueId();
        for (Entity entity : player.getNearbyEntities(MAGNET_RADIUS, MAGNET_RADIUS, MAGNET_RADIUS)) {
            if (!(entity instanceof Item item)) {
                continue;
            }
            if (!item.isValid() || item.isDead() || item.getPickupDelay() > 0) {
                continue;
            }
            UUID owner = item.getOwner();
            if (owner != null && !owner.equals(playerId)) {
                continue;
            }
            Vector delta = target.toVector().subtract(item.getLocation().toVector());
            double distSq = delta.lengthSquared();
            if (distSq < 0.09d || distSq > MAGNET_RADIUS * MAGNET_RADIUS) {
                continue;
            }
            item.setVelocity(clampMagnetVelocity(delta));
        }
    }

    private void applyOreSonar(Player player) {
        if (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        Location origin = player.getEyeLocation();
        Block center = player.getLocation().getBlock();
        int cx = center.getX();
        int cy = center.getY();
        int cz = center.getZ();
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight() - 1;
        int radiusSq = ORE_SONAR_RADIUS * ORE_SONAR_RADIUS;
        Block nearest = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -ORE_SONAR_RADIUS; dx <= ORE_SONAR_RADIUS; dx++) {
            for (int dz = -ORE_SONAR_RADIUS; dz <= ORE_SONAR_RADIUS; dz++) {
                int horizSq = dx * dx + dz * dz;
                if (horizSq > radiusSq || !world.isChunkLoaded((cx + dx) >> 4, (cz + dz) >> 4)) {
                    continue;
                }
                for (int dy = -ORE_SONAR_RADIUS; dy <= ORE_SONAR_RADIUS; dy++) {
                    int distSq = horizSq + dy * dy;
                    if (distSq > radiusSq || distSq >= bestDistSq) {
                        continue;
                    }
                    int by = cy + dy;
                    if (by < minY || by > maxY) {
                        continue;
                    }
                    Block candidate = world.getBlockAt(cx + dx, by, cz + dz);
                    if (!isRareOre(candidate.getType())) {
                        continue;
                    }
                    double exactDistSq = origin.distanceSquared(candidate.getLocation().add(0.5d, 0.5d, 0.5d));
                    if (exactDistSq < bestDistSq) {
                        bestDistSq = exactDistSq;
                        nearest = candidate;
                    }
                }
            }
        }
        if (nearest == null) {
            PotionsActionBarCompat.show("FuguPotions", player, PotionFeedback.actionBar(PotionKind.ORE_SONAR, "鉱脈ソナー：周囲12mに希少鉱石なし"));
            return;
        }
        Location oreCenter = nearest.getLocation().add(0.5d, 0.5d, 0.5d);
        double dx = oreCenter.getX() - origin.getX();
        double dy = oreCenter.getY() - origin.getY();
        double dz = oreCenter.getZ() - origin.getZ();
        String dir = cardinalDirectionJa(dx, dz);
        String vertical = dy > 1.5d ? "・上" : (dy < -1.5d ? "・下" : "");
        long meters = Math.max(1L, Math.round(Math.sqrt(bestDistSq)));
        String msg = "鉱脈ソナー：" + oreNameJa(nearest.getType()) + " " + dir + vertical + " 約" + meters + "m";
        PotionsActionBarCompat.show("FuguPotions", player, PotionFeedback.actionBar(PotionKind.ORE_SONAR, msg));
        Vector step = oreCenter.toVector().subtract(origin.toVector());
        double length = step.length();
        if (length > 0.25d) {
            int points = Math.min(12, Math.max(4, (int) Math.round(length * 1.5d)));
            Vector dirVec = step.normalize();
            double spacing = Math.min(length, 6.0d) / points;
            Particle.DustOptions dust = new Particle.DustOptions(PotionFeedback.liquid(PotionKind.ORE_SONAR), 0.85f);
            for (int i = 1; i <= points; i++) {
                Location pLoc = origin.clone().add(dirVec.clone().multiply(spacing * i));
                player.spawnParticle(Particle.DUST, pLoc, 1, 0.03d, 0.03d, 0.03d, 0.0d, dust);
            }
        }
        player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, SoundCategory.PLAYERS, 0.25f, 1.6f);
    }

    private void applyRainbowAura(Player player, int step) {
        if (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        Location loc = player.getLocation();
        Vector backDir = loc.getDirection().setY(0.0d);
        if (backDir.lengthSquared() > 1.0e-6d) {
            backDir.normalize().multiply(-1.0d);
        } else {
            backDir = new Vector(0.0d, 0.0d, -1.0d);
        }
        Vector sideDir = new Vector(-backDir.getZ(), 0.0d, backDir.getX());
        for (int i = 0; i < 4; i++) {
            double backDist = 0.30d + i * 0.16d;
            double height = 0.20d + i * 0.30d;
            double lateral = Math.sin((step + i) * 0.7d) * 0.22d;
            Location at = loc.clone()
                    .add(backDir.getX() * backDist + sideDir.getX() * lateral,
                            height,
                            backDir.getZ() * backDist + sideDir.getZ() * lateral);
            Particle.DustOptions dust = new Particle.DustOptions(rainbowColor(step + i), RAINBOW_DUST_SIZE);
            world.spawnParticle(Particle.DUST, at, 3, 0.12d, 0.08d, 0.12d, 0.0d, dust);
        }
    }

    private void applyFeatherStep(Player player, long nowMillis) {
        if (!player.isOnline()
                || player.isDead()
                || player.isFlying()
                || player.isGliding()
                || player.isInWater()
                || player.isSwimming()
                || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        World world = player.getWorld();
        if (world == null || isRaidWorld(world)) {
            return;
        }
        Block center = player.getLocation().getBlock().getRelative(0, -1, 0);
        int cx = center.getX();
        int cz = center.getZ();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!world.isChunkLoaded((cx + dx) >> 4, (cz + dz) >> 4)) {
                    continue;
                }
                Block block = center.getRelative(dx, 0, dz);
                BlockPos pos = posOf(block);
                if (tempIce.contains(pos) && block.getType() == Material.FROSTED_ICE) {
                    tempIce.mark(pos, nowMillis + FEATHER_ICE_DURATION_MILLIS);
                    continue;
                }
                if (!isPureWaterSource(block)) {
                    continue;
                }
                if (!block.getRelative(0, 1, 0).getType().isAir()) {
                    continue;
                }
                BlockData ice = Material.FROSTED_ICE.createBlockData();
                if (ice instanceof Ageable ageable) {
                    ageable.setAge(0);
                }
                block.setBlockData(ice, false);
                tempIce.mark(pos, nowMillis + FEATHER_ICE_DURATION_MILLIS);
            }
        }
    }

    private void expireDecoys(long nowMillis, Predicate<UUID> decoyActiveCheck) {
        if (decoys.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, DecoyEntry> entry : List.copyOf(decoys.entrySet())) {
            UUID ownerId = entry.getKey();
            DecoyEntry decoy = entry.getValue();
            Entity entity = Bukkit.getEntity(decoy.standId());
            if (nowMillis >= decoy.expiresAtMillis()
                    || !decoyActiveCheck.test(ownerId)
                    || !(entity instanceof ArmorStand stand)
                    || !stand.isValid()
                    || stand.isDead()) {
                if (entity != null && entity.isValid()) {
                    entity.remove();
                }
                decoys.remove(ownerId);
            }
        }
    }

    private void tickDecoys(long nowMillis, Predicate<UUID> decoyActiveCheck) {
        expireDecoys(nowMillis, decoyActiveCheck);
        if (decoys.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, DecoyEntry> entry : List.copyOf(decoys.entrySet())) {
            Entity entity = Bukkit.getEntity(entry.getValue().standId());
            if (entity instanceof ArmorStand stand && stand.isValid() && !stand.isDead()) {
                attractMobsToDecoy(stand);
            }
        }
    }

    public static boolean isDecoyTauntTarget(Entity entity) {
        if (!(entity instanceof Mob mob) || entity instanceof Player) {
            return false;
        }
        if (BossSignals.isAnyBoss(mob)) {
            return false;
        }
        if (mob instanceof Tameable tameable && tameable.isTamed()) {
            return false;
        }
        if (mob instanceof AbstractVillager) {
            return false;
        }
        EntityType type = mob.getType();
        if (type == EntityType.ALLAY
                || type == EntityType.AXOLOTL
                || type == EntityType.TROPICAL_FISH
                || type == EntityType.FOX
                || type == EntityType.WOLF
                || type == EntityType.CAT
                || type == EntityType.PARROT
                || type == EntityType.VILLAGER
                || type == EntityType.WANDERING_TRADER) {
            return false;
        }
        PersistentDataContainer pdc = mob.getPersistentDataContainer();
        if (pdc != null) {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key == null) {
                    continue;
                }
                String ns = key.getNamespace();
                String name = key.getKey();
                if (ns.contains("fuguplayerux")
                        || ns.contains("fugu_player_ux")
                        || name.contains("pet_owner")
                        || name.contains("pet_id")
                        || name.equals("pet")
                        || name.startsWith("pet_")
                        || name.contains("necro_minion")
                        || name.contains("minion_owner")) {
                    return false;
                }
            }
        }
        return mob instanceof Enemy;
    }

    private void attractMobsToDecoy(ArmorStand stand) {
        if (stand == null || !stand.isValid() || stand.isDead()) {
            return;
        }
        Location decoyLoc = stand.getLocation();
        for (Entity nearby : stand.getNearbyEntities(DECOY_TAUNT_RADIUS, DECOY_TAUNT_RADIUS, DECOY_TAUNT_RADIUS)) {
            if (!isDecoyTauntTarget(nearby)) {
                continue;
            }
            Mob mob = (Mob) nearby;
            mob.setTarget(null);
            mob.getPathfinder().moveTo(decoyLoc);
        }
    }

    private void removeDecoy(UUID playerId) {
        DecoyEntry removed = decoys.remove(playerId);
        if (removed == null) {
            return;
        }
        Entity entity = Bukkit.getEntity(removed.standId());
        if (entity != null && entity.isValid()) {
            entity.remove();
        }
    }

    private void expireTempIce(long nowMillis) {
        for (BlockPos pos : tempIce.pollExpired(nowMillis)) {
            restoreWaterAt(pos);
        }
    }

    private static void restoreWaterAt(BlockPos pos) {
        World world = Bukkit.getWorld(pos.worldId());
        if (world == null || !world.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) {
            return;
        }
        restoreWater(world.getBlockAt(pos.x(), pos.y(), pos.z()), true);
    }

    private static void restoreWater(Block block, boolean applyPhysics) {
        if (block != null && block.getType() == Material.FROSTED_ICE) {
            block.setType(Material.WATER, applyPhysics);
        }
    }

    private static BlockPos posOf(Block block) {
        return new BlockPos(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    public static boolean needsDecoyHeadFallback(ItemStack helmet) {
        return helmet == null || helmet.getType().isAir();
    }

    private static void copyEquipment(Player player, ArmorStand stand) {
        PlayerInventory inv = player.getInventory();
        EntityEquipment equip = stand.getEquipment();
        if (equip == null) {
            return;
        }
        ItemStack helmet = cloneOrNull(inv.getHelmet());
        if (needsDecoyHeadFallback(helmet)) {
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            if (head.getItemMeta() instanceof SkullMeta skullMeta) {
                skullMeta.setOwningPlayer(player);
                head.setItemMeta(skullMeta);
            }
            helmet = head;
        }
        equip.setHelmet(helmet);
        equip.setChestplate(cloneOrNull(inv.getChestplate()));
        equip.setLeggings(cloneOrNull(inv.getLeggings()));
        equip.setBoots(cloneOrNull(inv.getBoots()));
        equip.setItemInMainHand(cloneOrNull(inv.getItemInMainHand()));
        equip.setItemInOffHand(cloneOrNull(inv.getItemInOffHand()));
    }

    private static ItemStack cloneOrNull(ItemStack stack) {
        return stack == null || stack.getType().isAir() ? null : stack.clone();
    }

    private static boolean isInteractiveBlock(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        return type == Material.CAULDRON
                || type == Material.WATER_CAULDRON
                || type == Material.LAVA_CAULDRON
                || type == Material.POWDER_SNOW_CAULDRON
                || type.isInteractable();
    }

    private static boolean isUseOrPlaceItem(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        Material mat = item.getType();
        return mat.isBlock()
                || mat.isEdible()
                || item.hasData(DataComponentTypes.FOOD)
                || USABLE_RIGHT_CLICK_ITEMS.contains(mat);
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
