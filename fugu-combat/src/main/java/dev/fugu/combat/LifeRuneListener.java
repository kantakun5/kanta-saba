package dev.fugu.combat;

import dev.fugu.api.protect.RegionProbeContext;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

/** Runtime engine for all Life Rune buffs, trade-offs, and natural lifeXp gain. */
public final class LifeRuneListener implements Listener {
    private static final long PLACE_XP_DEBOUNCE_MS = 1_000L;
    static final int MAX_PLACED_PER_CHUNK = 2048;
    private static final long TERRAIN_XP_WINDOW_MS = 5_000L;
    private static final long MAX_TERRAIN_XP_PER_WINDOW = 20L;

    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final CombatTreeService treeService;
    private final CombatModeService modeService;
    private final NamespacedKey placedBlocksKey;
    private final Map<UUID, Long> lastPlaceXpMs = new ConcurrentHashMap<>();
    private final Map<UUID, TerrainXpWindow> terrainXpWindows = new ConcurrentHashMap<>();
    private BukkitTask potionTask;

    public LifeRuneListener(
            JavaPlugin plugin,
            PlayerCombatStore store,
            CombatTreeService treeService,
            CombatModeService modeService) {
        this.plugin = plugin;
        this.store = store;
        this.treeService = treeService;
        this.modeService = modeService;
        this.placedBlocksKey = new NamespacedKey(plugin, "life_placed_blocks");
    }

    public void start() {
        if (potionTask == null) {
            potionTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickLifeEffects, 40L, 40L);
        }
    }

    public void stop() {
        if (potionTask != null) {
            potionTask.cancel();
            potionTask = null;
        }
        lastPlaceXpMs.clear();
        terrainXpWindows.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        lastPlaceXpMs.remove(id);
        terrainXpWindows.remove(id);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        Block block = event.getBlock();
        Material type = block.getType();
        ItemStack hand = player.getInventory().getItemInMainHand();
        boolean silkTouch = hasSilkTouch(hand, player.getInventory().getItemInOffHand());
        RuneModifiers mods = treeService.activeModifiers(player);

        if (isOre(type)) {
            boolean selfPlaced = consumePlacedMark(block);
            if (!selfPlaced) {
                treeService.grantLifeXp(player, 15L);
                if (!silkTouch && event.isDropItems() && mods.lifeOreBonusDropPct() > 0) {
                    int extra = rollPercentCount(mods.lifeOreBonusDropPct());
                    if (extra > 0) {
                        dropExtraFromBlock(block, hand, player, extra);
                    }
                }
            }
            return;
        }

        if (isLog(type)) {
            boolean selfPlaced = consumePlacedMark(block);
            if (!selfPlaced) {
                treeService.grantLifeXp(player, 6L);
                if (event.isDropItems() && mods.lifeWoodBonusPct() > 0) {
                    int extra = rollPercentCount(mods.lifeWoodBonusPct());
                    if (extra > 0) {
                        block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), new ItemStack(type, extra));
                    }
                }
            }
            return;
        }

        if (isReplantableCrop(type) && block.getBlockData() instanceof Ageable ageable
                && ageable.getAge() >= ageable.getMaximumAge()) {
            treeService.grantLifeXp(player, 10L);
            if (event.isDropItems() && mods.lifeCropBonusPct() > 0) {
                int extra = rollPercentCount(mods.lifeCropBonusPct());
                if (extra > 0) {
                    Material harvest = cropHarvestItem(type);
                    if (harvest != null) {
                        block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.4, 0.5), new ItemStack(harvest, extra));
                    }
                }
            }
            if (mods.lifeHarvestHeal() > 0.0 && !player.isDead() && player.getHealth() > 0.0) {
                AttributeInstance maxAttr = player.getAttribute(Attribute.MAX_HEALTH);
                double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
                player.setHealth(Math.min(maxHp, player.getHealth() + mods.lifeHarvestHeal()));
            }
            if (mods.lifeAutoReplant()) {
                Location loc = block.getLocation().clone();
                Material cropMat = type;
                Material seedMat = cropSeedItem(cropMat);
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    Block target = loc.getBlock();
                    if (!target.getType().isAir()) {
                        return;
                    }
                    Block soil = target.getRelative(BlockFace.DOWN);
                    if (cropMat == Material.NETHER_WART) {
                        if (soil.getType() != Material.SOUL_SAND) {
                            return;
                        }
                    } else if (soil.getType() != Material.FARMLAND) {
                        return;
                    }
                    if (!consumeOneSeed(loc, player, seedMat)) {
                        return;
                    }
                    target.setType(cropMat, false);
                    if (target.getBlockData() instanceof Ageable replanted) {
                        replanted.setAge(0);
                        target.setBlockData(replanted, false);
                    }
                });
            }
            return;
        }

        if (isCommonTerrain(type)) {
            boolean selfPlaced = consumePlacedMark(block);
            if (!selfPlaced && allowTerrainXp(player.getUniqueId(), 2L)) {
                treeService.grantLifeXp(player, 2L);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        // B-268: synthetic protection probes are not real placements; do not grant rune XP.
        if (RegionProbeContext.isProbing()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        Block block = event.getBlockPlaced();
        Material type = block.getType();
        if (isOre(type) || isLog(type) || isCommonTerrain(type)) {
            markPlaced(block);
        }
        long now = System.currentTimeMillis();
        UUID id = player.getUniqueId();
        Long prev = lastPlaceXpMs.get(id);
        if (prev == null || now - prev >= PLACE_XP_DEBOUNCE_MS) {
            lastPlaceXpMs.put(id, now);
            treeService.grantLifeXp(player, 2L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH) {
            return;
        }
        Player player = event.getPlayer();
        treeService.grantLifeXp(player, 25L);
        RuneModifiers mods = treeService.activeModifiers(player);
        if (mods.lifeFishBonusPct() <= 0) {
            return;
        }
        int baseExp = event.getExpToDrop();
        if (baseExp > 0) {
            event.setExpToDrop((int) Math.round(baseExp * (1.0 + mods.lifeFishBonusPct() / 100.0)));
        }
        int bonusItems = rollPercentCount(mods.lifeFishBonusPct());
        if (bonusItems > 0 && event.getCaught() instanceof Item caughtItem) {
            ItemStack template = caughtItem.getItemStack();
            int maxStack = Math.max(1, template.getMaxStackSize());
            for (int amount : splitStackAmounts(bonusItems, maxStack)) {
                ItemStack clone = template.clone();
                clone.setAmount(amount);
                caughtItem.getWorld().dropItemNaturally(caughtItem.getLocation(), clone);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        ItemStack item = event.getItem();
        if (item == null || !isLifeTool(item.getType()) || event.getDamage() <= 0) {
            return;
        }
        Player player = event.getPlayer();
        RuneModifiers mods = treeService.activeModifiers(player);
        int damage = event.getDamage();
        if (mods.lifeToolExtraWearPct() > 0) {
            damage += rollPercentCount(mods.lifeToolExtraWearPct());
        }
        if (mods.lifeToolSavePct() > 0) {
            damage -= rollPercentCount(mods.lifeToolSavePct());
        }
        if (damage <= 0) {
            event.setCancelled(true);
        } else if (damage != event.getDamage()) {
            event.setDamage(damage);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFoodChange(FoodLevelChangeEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        int delta = player.getFoodLevel() - event.getFoodLevel();
        if (delta <= 0) {
            return;
        }
        RuneModifiers mods = treeService.activeModifiers(player);
        if (mods.lifeHungerSavePct() > 0) {
            double saveChance = Math.min(0.80, mods.lifeHungerSavePct() / 100.0);
            if (ThreadLocalRandom.current().nextDouble() < saveChance) {
                event.setCancelled(true);
                return;
            }
        }
        boolean inLife = modeService == null || modeService.mode(player) == CombatMode.LIFE;
        if (inLife && mods.lifeHungerPenaltyPct() > 0 && player.isSprinting()) {
            double extraChance = Math.min(0.90, mods.lifeHungerPenaltyPct() / 100.0);
            if (ThreadLocalRandom.current().nextDouble() < extraChance) {
                event.setFoodLevel(Math.max(0, event.getFoodLevel() - 1));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        RuneModifiers mods = treeService.activeModifiers(player);
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL && mods.lifeFallReductionPct() > 0) {
            double scale = Math.max(0.10, 1.0 - Math.min(90, mods.lifeFallReductionPct()) / 100.0);
            event.setDamage(event.getDamage() * scale);
        }
        boolean inLife = modeService == null || modeService.mode(player) == CombatMode.LIFE;
        if (inLife && mods.lifeDamageTakenPenaltyPct() > 0) {
            event.setDamage(event.getDamage() * (1.0 + mods.lifeDamageTakenPenaltyPct() / 100.0));
        }
    }

    private void tickLifeEffects() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!player.isOnline() || player.isDead()) {
                continue;
            }
            RuneModifiers mods = treeService.activeModifiers(player);
            boolean inLife = modeService == null || modeService.mode(player) == CombatMode.LIFE;
            if (mods.lifeNightVision() && isDarkOrNight(player)) {
                player.addPotionEffect(
                        new PotionEffect(PotionEffectType.NIGHT_VISION, 260, 0, true, false, false));
            }
            if (mods.lifeWaterBreathing()
                    && (player.isInWater() || player.getRemainingAir() < player.getMaximumAir())) {
                player.addPotionEffect(
                        new PotionEffect(PotionEffectType.WATER_BREATHING, 80, 0, true, false, false));
            }
            if (inLife
                    && (mods.lifeMiningSpeedPct() >= 20
                            || store.getOrCreate(player).isGlobalRuneEquipped("ks_deep_vein"))) {
                int amp = mods.lifeMiningSpeedPct() >= 45 ? 1 : 0;
                player.addPotionEffect(
                        new PotionEffect(PotionEffectType.HASTE, 80, amp, true, false, false));
            }
            if (inLife && mods.lifeJumpBoost()) {
                player.addPotionEffect(
                        new PotionEffect(PotionEffectType.JUMP_BOOST, 80, 0, true, false, false));
            }
        }
    }

    private static boolean isDarkOrNight(Player player) {
        World world = player.getWorld();
        long time = world.getTime() % 24_000L;
        boolean night = time >= 12_500L && time < 23_500L;
        if (night) {
            return true;
        }
        return player.getLocation().getBlock().getLightLevel() <= 7;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        handlePistonMove(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        handlePistonMove(event.getBlocks(), event.getDirection());
    }

    private void handlePistonMove(List<Block> blocks, BlockFace direction) {
        if (blocks == null || blocks.isEmpty() || direction == null) {
            return;
        }
        List<Block> movedPlaced = new ArrayList<>();
        for (Block block : blocks) {
            if (consumePlacedMark(block)) {
                movedPlaced.add(block);
            }
        }
        for (Block block : movedPlaced) {
            markPlaced(block.getRelative(direction));
        }
    }

    private void markPlaced(Block block) {
        if (block == null) {
            return;
        }
        Chunk chunk = block.getChunk();
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long[] existing = pdc.get(placedBlocksKey, PersistentDataType.LONG_ARRAY);
        long packed = packLocalPos(block.getX(), block.getY(), block.getZ());
        if (containsPlacedKey(existing, packed)) {
            return;
        }
        long[] updated = appendPlacedKey(existing, packed, MAX_PLACED_PER_CHUNK);
        pdc.set(placedBlocksKey, PersistentDataType.LONG_ARRAY, updated);
    }

    private boolean consumePlacedMark(Block block) {
        if (block == null) {
            return false;
        }
        Chunk chunk = block.getChunk();
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long[] existing = pdc.get(placedBlocksKey, PersistentDataType.LONG_ARRAY);
        if (existing == null || existing.length == 0) {
            return false;
        }
        long packed = packLocalPos(block.getX(), block.getY(), block.getZ());
        if (!containsPlacedKey(existing, packed)) {
            return false;
        }
        long[] updated = removePlacedKey(existing, packed);
        if (updated.length == 0) {
            pdc.remove(placedBlocksKey);
        } else {
            pdc.set(placedBlocksKey, PersistentDataType.LONG_ARRAY, updated);
        }
        return true;
    }

    private boolean allowTerrainXp(UUID playerId, long xpAmount) {
        if (playerId == null || xpAmount <= 0L) {
            return false;
        }
        long now = System.currentTimeMillis();
        boolean[] allowed = {false};
        terrainXpWindows.compute(
                playerId,
                (ignored, prev) -> {
                    if (prev == null || now - prev.windowStartMs() >= TERRAIN_XP_WINDOW_MS) {
                        allowed[0] = xpAmount <= MAX_TERRAIN_XP_PER_WINDOW;
                        return new TerrainXpWindow(now, allowed[0] ? xpAmount : 0L);
                    }
                    if (prev.xpInWindow() + xpAmount <= MAX_TERRAIN_XP_PER_WINDOW) {
                        allowed[0] = true;
                        return new TerrainXpWindow(prev.windowStartMs(), prev.xpInWindow() + xpAmount);
                    }
                    allowed[0] = false;
                    return prev;
                });
        return allowed[0];
    }

    static long packLocalPos(int x, int y, int z) {
        return ((long) (x & 15)) | (((long) (z & 15)) << 4) | (((long) y + 64L) << 8);
    }

    static int unpackLocalX(long packed) {
        return (int) (packed & 0xFL);
    }

    static int unpackLocalZ(long packed) {
        return (int) ((packed >>> 4) & 0xFL);
    }

    static int unpackY(long packed) {
        return (int) (packed >> 8) - 64;
    }

    static boolean containsPlacedKey(long[] existing, long packed) {
        if (existing == null) {
            return false;
        }
        for (long entry : existing) {
            if (entry == packed) {
                return true;
            }
        }
        return false;
    }

    static long[] appendPlacedKey(long[] existing, long packed, int cap) {
        if (existing == null || existing.length == 0) {
            return new long[] {packed};
        }
        if (containsPlacedKey(existing, packed)) {
            return existing;
        }
        int effectiveCap = Math.max(1, cap);
        if (existing.length >= effectiveCap) {
            long[] next = new long[effectiveCap];
            int keep = effectiveCap - 1;
            System.arraycopy(existing, existing.length - keep, next, 0, keep);
            next[keep] = packed;
            return next;
        }
        long[] next = new long[existing.length + 1];
        System.arraycopy(existing, 0, next, 0, existing.length);
        next[existing.length] = packed;
        return next;
    }

    static long[] removePlacedKey(long[] existing, long packed) {
        if (existing == null || existing.length == 0) {
            return new long[0];
        }
        int idx = -1;
        for (int i = 0; i < existing.length; i++) {
            if (existing[i] == packed) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            return existing;
        }
        if (existing.length == 1) {
            return new long[0];
        }
        long[] next = new long[existing.length - 1];
        if (idx > 0) {
            System.arraycopy(existing, 0, next, 0, idx);
        }
        if (idx < existing.length - 1) {
            System.arraycopy(existing, idx + 1, next, idx, existing.length - 1 - idx);
        }
        return next;
    }

    static boolean hasSilkTouch(ItemStack mainHand, ItemStack offHand) {
        return CombatEnchantGuard.resolveAppliedEffectiveEnchants(mainHand)
                        .getOrDefault("silk_touch", 0)
                > 0
                || CombatEnchantGuard.resolveAppliedEffectiveEnchants(offHand)
                        .getOrDefault("silk_touch", 0)
                > 0;
    }

    static List<Integer> splitStackAmounts(int totalAmount, int maxStackSize) {
        if (totalAmount <= 0) {
            return List.of();
        }
        int cap = Math.max(1, maxStackSize);
        List<Integer> chunks = new ArrayList<>((totalAmount + cap - 1) / cap);
        int remaining = totalAmount;
        while (remaining > 0) {
            int chunk = Math.min(remaining, cap);
            chunks.add(chunk);
            remaining -= chunk;
        }
        return chunks;
    }

    private static int rollPercentCount(int pct) {
        if (pct <= 0) {
            return 0;
        }
        int whole = pct / 100;
        int rem = pct % 100;
        if (rem > 0 && ThreadLocalRandom.current().nextInt(100) < rem) {
            whole++;
        }
        return whole;
    }

    private static void dropExtraFromBlock(Block block, ItemStack tool, Player player, int count) {
        Collection<ItemStack> drops = tool == null ? block.getDrops() : block.getDrops(tool, player);
        for (ItemStack drop : drops) {
            if (drop != null && !drop.getType().isAir() && !isOre(drop.getType())) {
                ItemStack bonus = drop.clone();
                bonus.setAmount(count);
                block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), bonus);
                return;
            }
        }
    }

    private static boolean consumeOneSeed(Location loc, Player player, Material seedMat) {
        if (seedMat == null) {
            return false;
        }
        World world = loc.getWorld();
        if (world != null) {
            for (Entity entity : world.getNearbyEntities(loc.clone().add(0.5, 0.5, 0.5), 1.5, 1.5, 1.5)) {
                if (entity instanceof Item item && item.isValid() && item.getItemStack().getType() == seedMat) {
                    ItemStack stack = item.getItemStack();
                    if (stack.getAmount() > 1) {
                        stack.setAmount(stack.getAmount() - 1);
                        item.setItemStack(stack);
                    } else {
                        item.remove();
                    }
                    return true;
                }
            }
        }
        if (player != null && player.isOnline() && player.getInventory().contains(seedMat)) {
            Map<Integer, ItemStack> leftover = player.getInventory().removeItem(new ItemStack(seedMat, 1));
            return leftover.isEmpty();
        }
        return false;
    }

    private static boolean isOre(Material type) {
        return type == Material.ANCIENT_DEBRIS || type.name().endsWith("_ORE");
    }

    private static boolean isLog(Material type) {
        String name = type.name();
        return Tag.LOGS.isTagged(type) || name.endsWith("_LOG") || name.endsWith("_STEM");
    }

    private static boolean isReplantableCrop(Material type) {
        return type == Material.WHEAT
                || type == Material.CARROTS
                || type == Material.POTATOES
                || type == Material.BEETROOTS
                || type == Material.NETHER_WART;
    }

    private static Material cropHarvestItem(Material type) {
        return switch (type) {
            case WHEAT -> Material.WHEAT;
            case CARROTS -> Material.CARROT;
            case POTATOES -> Material.POTATO;
            case BEETROOTS -> Material.BEETROOT;
            case NETHER_WART -> Material.NETHER_WART;
            default -> null;
        };
    }

    private static Material cropSeedItem(Material type) {
        return switch (type) {
            case WHEAT -> Material.WHEAT_SEEDS;
            case CARROTS -> Material.CARROT;
            case POTATOES -> Material.POTATO;
            case BEETROOTS -> Material.BEETROOT_SEEDS;
            case NETHER_WART -> Material.NETHER_WART;
            default -> null;
        };
    }

    private static boolean isCommonTerrain(Material type) {
        return switch (type) {
            case STONE,
                    COBBLESTONE,
                    DEEPSLATE,
                    COBBLED_DEEPSLATE,
                    GRANITE,
                    DIORITE,
                    ANDESITE,
                    TUFF,
                    CALCITE,
                    DIRT,
                    GRASS_BLOCK,
                    COARSE_DIRT,
                    ROOTED_DIRT,
                    SAND,
                    RED_SAND,
                    GRAVEL,
                    CLAY,
                    NETHERRACK,
                    BLACKSTONE,
                    BASALT,
                    END_STONE -> true;
            default -> false;
        };
    }

    private static boolean isLifeTool(Material type) {
        String name = type.name();
        return name.endsWith("_PICKAXE")
                || name.endsWith("_AXE")
                || name.endsWith("_SHOVEL")
                || name.endsWith("_HOE")
                || type == Material.FISHING_ROD
                || type == Material.SHEARS;
    }

    private record TerrainXpWindow(long windowStartMs, long xpInWindow) {}
}
