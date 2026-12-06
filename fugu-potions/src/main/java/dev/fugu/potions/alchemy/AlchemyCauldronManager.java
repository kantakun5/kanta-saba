package dev.fugu.potions.alchemy;

import dev.fugu.potions.PotionKind;
import dev.fugu.potions.PotionTexts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.FireworkEffectMeta;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Manages physical Forbidden Alchemy Cauldrons: pedestal & placed cauldrons, drop-in / right-click
 * ingredients, floating 3D ItemDisplays + TextDisplay holograms, timing stir minigame,
 * multi-bottle (1..3) completion, concentration bonus, and zero-loss refunds.
 */
public final class AlchemyCauldronManager {
    private static final long DROP_TRACK_TTL_MS = 8_000L;
    private static final long DROP_ABSORB_COOLDOWN_MS = 1_500L;
    private static final double DROP_ABSORB_RADIUS = 1.15d;
    private static final double UI_NEARBY_RADIUS = 6.0d;
    private static final double STIR_MAX_DIST_SQ = 64.0d; // 8m
    public static final double DISPLAY_ITEM_HEIGHT_OFFSET = 1.16d;
    public static final float DISPLAY_ITEM_SCALE = 0.46f;
    public static final double DISPLAY_ITEM_ORBIT_RADIUS = 0.26d;
    public static final float DISPLAY_ITEM_TILT_RAD = (float) Math.toRadians(-15.0d);
    public static final double HOLOGRAM_HEIGHT_OFFSET = 1.42d;
    public static final float HOLOGRAM_SCALE = 0.58f;

    private static final Set<Material> PEDESTAL_BLOCKS =
            Set.of(Material.MAGMA_BLOCK, Material.AMETHYST_BLOCK, Material.CRYING_OBSIDIAN);

    private static final NamespacedKey FX_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:cauldron_fx"));
    private static final NamespacedKey REF_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:cauldron_ref"));
    private static final NamespacedKey WATER_LEVEL_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:cauldron_water"));

    public record BlockPosKey(String world, int x, int y, int z) {}

    private record TrackedDrop(UUID throwerUuid, long createdAtMs) {}

    public record NearbyCauldronInfo(
            boolean hasNearby,
            String summary,
            List<String> ingredients,
            boolean stirring,
            String previewName,
            int previewRgb) {
        public static NearbyCauldronInfo none() {
            return new NearbyCauldronInfo(
                    false,
                    "周囲6m以内に水入り錬金釜がありません",
                    List.of(),
                    false,
                    "",
                    0x3D6BA8);
        }
    }

    public record UiActionResult(boolean success, String notice) {}

    private final AlchemyHost host;
    private final JavaPlugin plugin;
    private final AlchemyProgressStore progressStore;
    private final AlchemyCauldronStore cauldronStore;

    private final Map<BlockPosKey, AlchemyPotState> pots = new HashMap<>();
    private final Map<UUID, TrackedDrop> trackedDrops = new HashMap<>();
    private final Map<UUID, Long> itemCooldowns = new HashMap<>();
    private final Map<UUID, Long> stirClickCooldowns = new HashMap<>();
    private BukkitTask tickTask;
    private long serverTickCounter;

    public AlchemyCauldronManager(
            AlchemyHost host,
            AlchemyProgressStore progressStore,
            AlchemyCauldronStore cauldronStore) {
        this.host = Objects.requireNonNull(host, "host");
        this.plugin = host.plugin();
        this.progressStore = Objects.requireNonNull(progressStore, "progressStore");
        this.cauldronStore = Objects.requireNonNull(cauldronStore, "cauldronStore");
    }

    public void start() {
        cleanupOrphanDisplaysInLoadedWorlds();
        if (tickTask == null) {
            tickTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 2L, 2L);
        }
    }

    public void shutdown() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        for (BlockPosKey key : new ArrayList<>(pots.keySet())) {
            AlchemyPotState state = pots.remove(key);
            if (state != null) {
                refundAndClearPot(key, state, null, true, true);
            }
        }
        pots.clear();
        trackedDrops.clear();
        itemCooldowns.clear();
        stirClickCooldowns.clear();
        cleanupOrphanDisplaysInLoadedWorlds();
    }

    public static boolean isRaidWorld(World world) {
        return world != null && world.getName().toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    public static boolean isPedestalBlock(Material material) {
        return material != null && PEDESTAL_BLOCKS.contains(material);
    }

    public static boolean isCampfire(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        return type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE;
    }

    /**
     * Rejects enchanted gear, custom-named/lored/PDC items, containers, tools/armor (except plain undamaged
     * turtle_helmet), and damaged items so valuable equipment can never be consumed or dropped into a cauldron.
     */
    public static boolean isPlainAlchemyIngredient(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return false;
        }
        String norm = AlchemyRecipeCatalog.normalizeMaterial(stack.getType().name());
        if (norm == null || AlchemyRecipeCatalog.isDisallowedMaterialKey(norm)) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return true;
        }
        boolean hasCustomModel = meta.hasCustomModelData() || meta.hasCustomModelDataComponent();
        boolean damaged = meta instanceof Damageable dmg && dmg.hasDamage();
        boolean blockState = meta instanceof BlockStateMeta;
        boolean special = meta instanceof BundleMeta
                || meta instanceof EnchantmentStorageMeta
                || meta instanceof BookMeta
                || meta instanceof PotionMeta
                || meta instanceof SkullMeta
                || (meta instanceof ArmorMeta am && am.hasTrim())
                || meta instanceof FireworkMeta
                || meta instanceof FireworkEffectMeta;
        AlchemyRecipeCatalog.PlainItemCheck check = new AlchemyRecipeCatalog.PlainItemCheck(
                norm,
                meta.hasEnchants(),
                meta.hasCustomName(),
                meta.hasItemName(),
                meta.hasLocalizedName(),
                meta.hasLore(),
                !meta.getPersistentDataContainer().isEmpty(),
                hasCustomModel,
                meta.hasAttributeModifiers(),
                meta.isUnbreakable(),
                meta.hasItemModel(),
                meta.hasEnchantmentGlintOverride(),
                damaged,
                blockState,
                special);
        return check.isPlainIngredient();
    }

    public boolean isPlainVanillaPotionBottle(ItemStack stack) {
        if (!isVanillaPotionBottle(stack) || host.kindOf(stack) != null) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        if (!(stack.getItemMeta() instanceof PotionMeta meta)) {
            return false;
        }
        return !meta.hasCustomName()
                && !meta.hasItemName()
                && !meta.hasLocalizedName()
                && !meta.hasLore()
                && meta.getPersistentDataContainer().isEmpty()
                && !meta.hasCustomEffects()
                && !meta.hasCustomModelData()
                && !meta.hasCustomModelDataComponent()
                && !meta.hasItemModel()
                && !meta.hasAttributeModifiers();
    }

    public boolean isRegisteredPlacedCauldron(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        return cauldronStore.contains(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    public boolean isAlchemyCauldron(Block block) {
        if (block == null || block.getType() != Material.WATER_CAULDRON) {
            return false;
        }
        if (!(block.getBlockData() instanceof Levelled levelled) || levelled.getLevel() < 1) {
            return false;
        }
        Block below = block.getRelative(BlockFace.DOWN);
        if (isCampfire(below)) {
            return false;
        }
        return isPedestalBlock(below.getType()) || isRegisteredPlacedCauldron(block);
    }

    public boolean isAlchemyStationBlock(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        if (isRegisteredPlacedCauldron(block)) {
            return true;
        }
        if (isAlchemyCauldron(block)) {
            return true;
        }
        Block above = block.getRelative(BlockFace.UP);
        return !isRegisteredPlacedCauldron(above)
                && isPedestalBlock(block.getType())
                && pots.containsKey(keyOf(above));
    }

    public boolean handleRightClick(
            Player player, Block cauldronBlock, ItemStack held, EquipmentSlot hand) {
        if (player == null || cauldronBlock == null) {
            return false;
        }
        if (hand != EquipmentSlot.HAND) {
            return isAlchemyCauldron(cauldronBlock);
        }
        if (!isAlchemyCauldron(cauldronBlock)) {
            return false;
        }
        if (isRaidWorld(cauldronBlock.getWorld())) {
            player.sendMessage(host.chatComponent("レイド内では禁断の錬金釜を使用できません"));
            return true;
        }

        BlockPosKey posKey = keyOf(cauldronBlock);
        AlchemyPotState existingPot = pots.get(posKey);

        if (held != null && held.getType() == Material.WATER_BUCKET) {
            return false;
        }

        if (existingPot != null && existingPot.isStirring()) {
            if (player.getUniqueId().equals(existingPot.ownerUuid()) && !existingPot.isAutoStir()) {
                registerStirClick(player, posKey, existingPot);
            } else {
                player.sendActionBar(Component.text("現在かき混ぜ中です…", NamedTextColor.LIGHT_PURPLE));
            }
            return true;
        }

        boolean isStirTool = held == null
                || held.getType().isAir()
                || held.getType() == Material.STICK
                || held.getType() == Material.BLAZE_ROD;
        if (isStirTool) {
            if (existingPot == null || existingPot.isEmpty()) {
                player.sendActionBar(Component.text(
                        "素材を投げ込む（Q）か手持ちで右クリック投入 → 空き手/棒でかき混ぜ！", NamedTextColor.LIGHT_PURPLE));
                return true;
            }
            if (!isOwnerOrFree(existingPot, player)) {
                player.sendActionBar(Component.text("他のプレイヤーが使用中の錬金釜です", NamedTextColor.RED));
                return true;
            }
            UiActionResult stirRes = startStirring(player, cauldronBlock, posKey, existingPot);
            if (!stirRes.success()) {
                player.sendActionBar(Component.text(stirRes.notice(), NamedTextColor.YELLOW));
            }
            return true;
        }

        if (held.getType() == Material.GLASS_BOTTLE) {
            if (existingPot != null && !existingPot.isEmpty()) {
                player.sendActionBar(Component.text(
                        "空の手か棒で右クリックしてかき混ぜよう（瓶は所持品から自動使用）", NamedTextColor.YELLOW));
                return true;
            }
            return false;
        }

        return tryInsertHeldItem(player, cauldronBlock, posKey, held, hand);
    }

    public boolean handleStirAirOrBlockClick(Player player) {
        if (player == null || player.isDead() || player.getWorld() == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        for (Map.Entry<BlockPosKey, AlchemyPotState> entry : pots.entrySet()) {
            BlockPosKey key = entry.getKey();
            AlchemyPotState state = entry.getValue();
            if (state.isStirring()
                    && uuid.equals(state.ownerUuid())
                    && !state.isAutoStir()
                    && isWithinStirRange(player, key)) {
                registerStirClick(player, key, state);
                return true;
            }
        }
        return false;
    }

    public boolean handleShiftLeftClick(Player player, Block cauldronBlock) {
        if (player == null || cauldronBlock == null || !player.isSneaking()) {
            return false;
        }
        BlockPosKey posKey = keyOf(cauldronBlock);
        AlchemyPotState pot = pots.get(posKey);
        if (pot == null || pot.isStirring() || pot.isEmpty()) {
            return false;
        }
        if (!isOwnerOrFree(pot, player)) {
            player.sendActionBar(Component.text("他のプレイヤーが使用中の錬金釜です", NamedTextColor.RED));
            return true;
        }
        pots.remove(posKey);
        refundAndClearPot(posKey, pot, player, false, false);
        player.sendActionBar(Component.text("錬金釜の素材をすべて取り出しました", NamedTextColor.YELLOW));
        return true;
    }

    public void onDropItem(PlayerDropItemEvent event) {
        if (event == null || event.isCancelled()) {
            return;
        }
        Item item = event.getItemDrop();
        if (isRaidWorld(item.getWorld())) {
            return;
        }
        ItemStack stack = item.getItemStack();
        if (!isTrackableDrop(stack, item.getLocation())) {
            return;
        }
        trackedDrops.put(item.getUniqueId(), new TrackedDrop(event.getPlayer().getUniqueId(), System.currentTimeMillis()));
    }

    public boolean onPlaceGuard(Player player, Block placed, ItemStack handItem) {
        if (!host.isAlchemyCauldronItem(handItem)) {
            return false;
        }
        if (isRaidWorld(placed.getWorld())) {
            player.sendMessage(host.chatComponent("レイド内では禁断の錬金釜を設置できません"));
            return true;
        }
        Block below = placed.getRelative(BlockFace.DOWN);
        if (isCampfire(below)) {
            player.sendMessage(host.chatComponent("焚き火の上には禁断の錬金釜を設置できません（料理鍋と競合します）"));
            return true;
        }
        return false;
    }

    public void onPlaceCommit(Player player, Block placed, ItemStack handItem) {
        if (!host.isAlchemyCauldronItem(handItem)) {
            return;
        }
        int initialLevel = readCauldronWaterLevel(handItem);
        String worldName = placed.getWorld().getName();
        int x = placed.getX();
        int y = placed.getY();
        int z = placed.getZ();
        cauldronStore.put(worldName, x, y, z, player.getUniqueId());
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            World w = plugin.getServer().getWorld(worldName);
            if (w == null) {
                return;
            }
            Block live = w.getBlockAt(x, y, z);
            if (live.getType() != Material.CAULDRON && live.getType() != Material.WATER_CAULDRON) {
                cauldronStore.remove(worldName, x, y, z);
                return;
            }
            if (initialLevel >= 1) {
                BlockData data = Bukkit.createBlockData(Material.WATER_CAULDRON);
                if (data instanceof Levelled levelled) {
                    levelled.setLevel(Math.min(3, initialLevel));
                }
                live.setBlockData(data, true);
            } else {
                live.setType(Material.CAULDRON, true);
            }
            Location fx = live.getLocation().add(0.5, 0.9, 0.5);
            w.spawnParticle(Particle.WITCH, fx, 16, 0.3, 0.25, 0.3, 0.02);
            w.spawnParticle(Particle.HAPPY_VILLAGER, fx, 10, 0.3, 0.2, 0.3, 0.0);
            w.playSound(fx, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 1.25f);
            String hint = initialLevel >= 1
                    ? "禁断の錬金釜を設置しました！素材を投げ込んで錬金しよう"
                    : "禁断の錬金釜を設置しました（水バケツで水を補充してください）";
            player.sendActionBar(Component.text(hint, NamedTextColor.LIGHT_PURPLE));
        });
    }

    /**
     * Handles breaking of a registered cauldron, an active pot, or a pedestal block supporting one.
     * Always refunds pot contents to {@code pot.ownerUuid()} (or drops naturally), never to an outside breaker.
     * Returns true if normal block drops should be suppressed (registered custom cauldron).
     */
    public boolean handleBlockRemoved(Block block, Player actor, boolean dropCustomItem) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        String worldName = block.getWorld().getName();
        Block above = block.getRelative(BlockFace.UP);
        BlockPosKey aboveKey = keyOf(above);
        AlchemyPotState abovePot = pots.get(aboveKey);
        if (abovePot != null && !isRegisteredPlacedCauldron(above) && isPedestalBlock(block.getType())) {
            pots.remove(aboveKey);
            refundAndClearPot(aboveKey, abovePot, null, true, false);
        }

        int waterLevel = currentWaterLevel(block);
        BlockPosKey key = keyOf(block);
        AlchemyPotState pot = pots.remove(key);
        if (pot != null) {
            refundAndClearPot(key, pot, null, true, false);
        }
        if (cauldronStore.remove(worldName, block.getX(), block.getY(), block.getZ())) {
            if (dropCustomItem && (actor == null || actor.getGameMode() != GameMode.CREATIVE)) {
                Location dropLoc = block.getLocation().add(0.5, 0.5, 0.5);
                ItemStack item = host.createCauldronItem(1);
                writeCauldronWaterLevel(item, waterLevel);
                block.getWorld().dropItemNaturally(dropLoc, item);
            }
            return true;
        }
        return false;
    }

    public boolean isPistonProtected(Block block) {
        if (block == null || block.getWorld() == null) {
            return false;
        }
        if (isRegisteredPlacedCauldron(block) || pots.containsKey(keyOf(block))) {
            return true;
        }
        Block above = block.getRelative(BlockFace.UP);
        return isRegisteredPlacedCauldron(above) || pots.containsKey(keyOf(above));
    }

    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        stirClickCooldowns.remove(uuid);
        Iterator<Map.Entry<BlockPosKey, AlchemyPotState>> it = pots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPosKey, AlchemyPotState> entry = it.next();
            AlchemyPotState state = entry.getValue();
            if (uuid.equals(state.ownerUuid())) {
                it.remove();
                refundAndClearPot(entry.getKey(), state, player, true, false);
            }
        }
    }

    public void onChunkUnload(Chunk chunk) {
        if (chunk == null || chunk.getWorld() == null) {
            return;
        }
        String worldName = chunk.getWorld().getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();
        Iterator<Map.Entry<BlockPosKey, AlchemyPotState>> it = pots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPosKey, AlchemyPotState> entry = it.next();
            BlockPosKey key = entry.getKey();
            if (worldName.equals(key.world()) && (key.x() >> 4) == cx && (key.z() >> 4) == cz) {
                it.remove();
                refundAndClearPot(key, entry.getValue(), null, true, false);
            }
        }
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        Chunk chunk = event.getChunk();
        String worldName = chunk.getWorld().getName();
        for (Entity entity : event.getEntities()) {
            if (!isCauldronFxEntity(entity)) {
                continue;
            }
            BlockPosKey key = resolveRefKey(entity, worldName);
            AlchemyPotState pot = pots.get(key);
            if (!isTrackedDisplayForPot(pot, entity.getUniqueId())) {
                entity.remove();
            }
        }
    }

    public NearbyCauldronInfo describeNearby(Player player) {
        if (player == null || player.getWorld() == null) {
            return NearbyCauldronInfo.none();
        }
        Block found = findNearestAlchemyCauldron(player.getLocation(), UI_NEARBY_RADIUS);
        if (found == null) {
            return NearbyCauldronInfo.none();
        }
        BlockPosKey key = keyOf(found);
        AlchemyPotState pot = pots.get(key);
        if (pot == null || pot.isEmpty()) {
            return new NearbyCauldronInfo(
                    true,
                    "付近の錬金釜は空です（素材を投げ込むか右クリックで投入）",
                    List.of(),
                    false,
                    "待機中",
                    0x3D6BA8);
        }
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        String previewName = match.previewNameJa();
        String summary = "素材 " + pot.ingredientCount() + "/" + AlchemyPotState.MAX_INGREDIENTS
                + (pot.baseBottleCount() > 0 ? "・ベース瓶 " + pot.baseBottleCount() + "本" : "")
                + "・" + (previewName.isEmpty() ? "待機中" : "予定: " + previewName);
        List<String> displayIngredients = pot.ingredients();
        if (displayIngredients.isEmpty() && pot.baseBottleCount() > 0) {
            displayIngredients = List.of(
                    AlchemyRecipeCatalog.vanillaPotionNameJa(pot.baseType(), pot.baseForm())
                            + " ×" + pot.baseBottleCount());
        }
        return new NearbyCauldronInfo(
                true,
                summary,
                displayIngredients,
                pot.isStirring(),
                previewName,
                match.previewRgb());
    }

    public UiActionResult stirNearbyFromUi(Player player) {
        if (player == null || player.getWorld() == null || player.isDead()) {
            return new UiActionResult(false, "プレイヤーが無効です");
        }
        if (isRaidWorld(player.getWorld())) {
            return new UiActionResult(false, "レイド内では錬金釜を使用できません");
        }
        Block block = findNearestActivePotBlock(player.getLocation(), UI_NEARBY_RADIUS, player.getUniqueId());
        if (block == null) {
            Block anyBlock = findNearestActivePotBlock(player.getLocation(), UI_NEARBY_RADIUS, null);
            if (anyBlock != null) {
                return new UiActionResult(false, "他のプレイヤーが使用中の錬金釜です");
            }
            return new UiActionResult(false, "周囲6m以内に素材入りの錬金釜がありません");
        }
        BlockPosKey key = keyOf(block);
        AlchemyPotState pot = pots.get(key);
        if (pot == null || pot.isEmpty()) {
            return new UiActionResult(false, "錬金釜に素材が入っていません");
        }
        if (!isOwnerOrFree(pot, player)) {
            return new UiActionResult(false, "他のプレイヤーが使用中の錬金釜です");
        }
        if (pot.isStirring()) {
            return new UiActionResult(false, "現在かき混ぜ中です");
        }
        return startStirring(player, block, key, pot);
    }

    public UiActionResult refundNearbyFromUi(Player player) {
        if (player == null || player.getWorld() == null || player.isDead()) {
            return new UiActionResult(false, "プレイヤーが無効です");
        }
        Block block = findNearestActivePotBlock(player.getLocation(), UI_NEARBY_RADIUS, player.getUniqueId());
        if (block == null) {
            Block anyBlock = findNearestActivePotBlock(player.getLocation(), UI_NEARBY_RADIUS, null);
            if (anyBlock != null) {
                return new UiActionResult(false, "他のプレイヤーが使用中の錬金釜です");
            }
            return new UiActionResult(false, "周囲6m以内に素材入りの錬金釜がありません");
        }
        BlockPosKey key = keyOf(block);
        AlchemyPotState pot = pots.get(key);
        if (pot == null || pot.isEmpty()) {
            return new UiActionResult(false, "錬金釜は空です");
        }
        if (pot.isStirring()) {
            return new UiActionResult(false, "かき混ぜ中は取り出せません");
        }
        if (!isOwnerOrFree(pot, player)) {
            return new UiActionResult(false, "他のプレイヤーが使用中の錬金釜です");
        }
        pots.remove(key);
        refundAndClearPot(key, pot, player, false, false);
        return new UiActionResult(true, "錬金釜の素材をすべて返却しました");
    }

    public void recordBrewDiscovery(Player player, PotionKind kind, boolean concentrated, boolean perfectStir) {
        if (player == null || kind == null) {
            return;
        }
        AlchemyProgressStore.BrewProgressResult prog =
                progressStore.recordFuguBrew(player.getUniqueId(), kind, concentrated, perfectStir);
        notifyProgress(player, kind, concentrated, perfectStir, prog);
        if (!prog.justCompletedAll()) {
            tryRetryCompletionReward(player, true);
        }
    }

    public void tryRetryCompletionReward(Player player, boolean silentIfUnavailable) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!progressStore.needsCompletionReward(playerId) || AlchemyEconomyBridge.isInFlight(playerId)) {
            return;
        }
        String playerName = player.getName();
        host.grantCompletionReward(
                playerId,
                playerName,
                replay -> progressStore.markCompletionRewardClaimed(playerId),
                replay -> {
                    if (replay) {
                        return;
                    }
                    Player online = plugin.getServer().getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        online.sendMessage(host.chatComponent(
                                "図鑑コンプリート初回報酬として "
                                        + AlchemyRank.COMPLETION_REWARD_COINS
                                        + " ふぐコインを受け取りました！"));
                    }
                },
                () -> {
                    if (silentIfUnavailable) {
                        return;
                    }
                    Player online = plugin.getServer().getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        online.sendMessage(host.chatComponent(
                                "現在経済システム停止中のためコンプリート報酬5,000コインは後ほど自動再支給されます"));
                    }
                });
    }

    private void tick() {
        serverTickCounter++;
        long nowMs = System.currentTimeMillis();
        scanTrackedDrops(nowMs);
        if (!itemCooldowns.isEmpty()) {
            itemCooldowns.entrySet().removeIf(e -> nowMs >= e.getValue());
        }

        Iterator<Map.Entry<BlockPosKey, AlchemyPotState>> it = pots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPosKey, AlchemyPotState> entry = it.next();
            BlockPosKey key = entry.getKey();
            AlchemyPotState pot = entry.getValue();
            World world = plugin.getServer().getWorld(key.world());
            if (world == null || !world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) {
                continue;
            }
            Block block = world.getBlockAt(key.x(), key.y(), key.z());
            if (!isAlchemyCauldron(block)) {
                it.remove();
                refundAndClearPot(key, pot, null, true, false);
                continue;
            }

            if (pot.isStirring() || (serverTickCounter & 1L) == 0L) {
                animateDisplays(world, key, pot);
            }
            if (!pot.isStirring()) {
                if (pot.isEmpty()) {
                    removeDisplayEntities(pot);
                    it.remove();
                    continue;
                }
                if ((serverTickCounter % 2L) == 0L) {
                    spawnSimmerParticles(world, key, pot);
                }
                continue;
            }

            tickStirring(world, block, key, pot, nowMs, it);
        }

        if ((serverTickCounter % 6L) == 0L) {
            spawnIdlePlacedCauldronParticles();
        }
    }

    private void spawnSimmerParticles(World world, BlockPosKey key, AlchemyPotState pot) {
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        int rgb = match.previewRgb() & 0xFFFFFF;
        Location surface = new Location(world, key.x() + 0.5, key.y() + 0.96, key.z() + 0.5);
        Location mid = new Location(world, key.x() + 0.5, key.y() + 1.08, key.z() + 0.5);
        Location upper = new Location(world, key.x() + 0.5, key.y() + 1.28, key.z() + 0.5);
        world.spawnParticle(Particle.BUBBLE_POP, surface, 5, 0.22, 0.04, 0.22, 0.01);
        world.spawnParticle(Particle.WITCH, mid, 5, 0.26, 0.14, 0.26, 0.02);
        world.spawnParticle(Particle.ENCHANT, upper, 6, 0.34, 0.16, 0.34, 0.15);
        world.spawnParticle(
                Particle.DUST,
                new Location(world, key.x() + 0.5, key.y() + 1.02, key.z() + 0.5),
                4,
                0.22,
                0.10,
                0.22,
                0.0,
                new Particle.DustOptions(Color.fromRGB(rgb), 1.1f));
    }

    private void spawnIdlePlacedCauldronParticles() {
        for (AlchemyCauldronStore.CauldronEntry entry : cauldronStore.all()) {
            AlchemyCauldronStore.BlockPosKey p = entry.pos();
            BlockPosKey key = new BlockPosKey(p.world(), p.x(), p.y(), p.z());
            if (pots.containsKey(key)) {
                continue;
            }
            World world = plugin.getServer().getWorld(p.world());
            if (world == null || !world.isChunkLoaded(p.x() >> 4, p.z() >> 4)) {
                continue;
            }
            Block block = world.getBlockAt(p.x(), p.y(), p.z());
            if (!isAlchemyCauldron(block)) {
                continue;
            }
            Location fx = new Location(world, p.x() + 0.5, p.y() + 0.98, p.z() + 0.5);
            world.spawnParticle(Particle.BUBBLE_POP, fx, 2, 0.18, 0.03, 0.18, 0.01);
            world.spawnParticle(Particle.WITCH, fx.clone().add(0.0, 0.12, 0.0), 2, 0.22, 0.10, 0.22, 0.01);
        }
    }

    private void tickStirring(
            World world,
            Block block,
            BlockPosKey key,
            AlchemyPotState pot,
            long nowMs,
            Iterator<Map.Entry<BlockPosKey, AlchemyPotState>> it) {
        long tick = pot.incrementStirTick();
        Location fxLoc = new Location(world, key.x() + 0.5, key.y() + 0.92, key.z() + 0.5);
        if (tick % 2 == 0) {
            double angle = tick * 0.45;
            double rx = Math.cos(angle) * 0.25;
            double rz = Math.sin(angle) * 0.25;
            world.spawnParticle(Particle.WITCH, fxLoc.clone().add(rx, 0.05, rz), 2, 0.04, 0.04, 0.04, 0.01);
            world.spawnParticle(Particle.BUBBLE_POP, fxLoc, 2, 0.16, 0.04, 0.16, 0.01);
        }
        if (tick % 8 == 0) {
            world.playSound(fxLoc, Sound.BLOCK_BUBBLE_COLUMN_UPWARDS_AMBIENT, 0.5f, 1.25f);
        }

        Player owner = pot.ownerUuid() == null ? null : plugin.getServer().getPlayer(pot.ownerUuid());
        if (owner == null
                || !owner.isOnline()
                || owner.isDead()
                || !isWithinStirRange(owner, key)) {
            it.remove();
            refundAndClearPot(key, pot, owner, true, false);
            return;
        }

        if (pot.isAutoStir()) {
            it.remove();
            completePot(owner, block, key, pot, false);
            return;
        }

        AlchemyStirMinigame minigame = pot.stirMinigame();
        if (minigame == null) {
            it.remove();
            completePot(owner, block, key, pot, false);
            return;
        }
        minigame.tick(nowMs);
        if (minigame.isFinished()) {
            it.remove();
            completePot(owner, block, key, pot, minigame.isPerfect());
            return;
        }
        owner.sendActionBar(Component.text(minigame.renderActionBar(), NamedTextColor.LIGHT_PURPLE));
    }

    private void registerStirClick(Player player, BlockPosKey key, AlchemyPotState pot) {
        if (player.isDead() || !isWithinStirRange(player, key)) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        Long last = stirClickCooldowns.get(player.getUniqueId());
        if (last != null && nowMs - last < 90L) {
            return;
        }
        stirClickCooldowns.put(player.getUniqueId(), nowMs);
        AlchemyStirMinigame minigame = pot.stirMinigame();
        if (minigame == null) {
            return;
        }
        AlchemyStirMinigame.HitResult res = minigame.registerHit(nowMs);
        Location fxLoc = new Location(
                player.getWorld(), key.x() + 0.5, key.y() + 0.95, key.z() + 0.5);
        switch (res.grade()) {
            case PERFECT -> {
                player.playSound(fxLoc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 1.65f);
                player.getWorld().spawnParticle(Particle.END_ROD, fxLoc, 8, 0.2, 0.1, 0.2, 0.03);
                player.sendActionBar(Component.text(
                        "★ PERFECT! (" + res.hits() + "/" + AlchemyStirMinigame.REQUIRED_HITS + ")",
                        NamedTextColor.AQUA));
            }
            case GOOD -> {
                player.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
                player.sendActionBar(Component.text(
                        "◎ GOOD! (" + res.hits() + "/" + AlchemyStirMinigame.REQUIRED_HITS + ")",
                        NamedTextColor.GREEN));
            }
            case MISS -> {
                player.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_BASS, 0.55f, 0.75f);
                player.sendActionBar(Component.text(
                        "× MISS (" + res.hits() + "/" + AlchemyStirMinigame.REQUIRED_HITS + ")",
                        NamedTextColor.RED));
            }
        }
        if (res.finished()) {
            World world = plugin.getServer().getWorld(key.world());
            pots.remove(key);
            if (world != null) {
                Block block = world.getBlockAt(key.x(), key.y(), key.z());
                completePot(player, block, key, pot, res.perfectClear());
            } else {
                refundAndClearPot(key, pot, player, true, false);
            }
        }
    }

    private UiActionResult startStirring(Player player, Block cauldronBlock, BlockPosKey posKey, AlchemyPotState pot) {
        if (!isOwnerOrFree(pot, player)) {
            return new UiActionResult(false, "他のプレイヤーが使用中の錬金釜です");
        }
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER) {
            return new UiActionResult(false, match.previewNameJa());
        }
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.INCOMPLETE) {
            return new UiActionResult(false, match.previewNameJa());
        }
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.EMPTY) {
            return new UiActionResult(false, "素材を投入してください");
        }
        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU && !host.isKindEnabled(match.fuguKind())) {
            return new UiActionResult(false, "このポーションは現在無効です");
        }

        int outputCount;
        if (pot.baseBottleCount() > 0) {
            outputCount = pot.baseBottleCount();
        } else {
            int heldBottles = countPlainBottles(player);
            outputCount = heldBottles > 0 ? Math.min(AlchemyPotState.MAX_BASE_BOTTLES, heldBottles) : 1;
        }

        AlchemyProgressStore.ProgressSnapshot prog = progressStore.snapshot(player.getUniqueId());
        boolean autoStir = !prog.minigameEnabled();
        long nowMs = System.currentTimeMillis();
        pot.beginStir(player.getUniqueId(), nowMs, autoStir, outputCount);
        updateHologramText(cauldronBlock, posKey, pot);

        Location fx = cauldronBlock.getLocation().add(0.5, 0.9, 0.5);
        cauldronBlock.getWorld().playSound(fx, Sound.ITEM_BUCKET_EMPTY, 0.7f, 1.2f);
        if (autoStir) {
            pots.remove(posKey);
            completePot(player, cauldronBlock, posKey, pot, false);
            return new UiActionResult(true, "自動攪拌で錬金を完了しました！");
        }
        return new UiActionResult(true, "かき混ぜを開始しました！画面を閉じてタイミングよくクリックしよう");
    }

    private void completePot(
            Player player, Block cauldronBlock, BlockPosKey posKey, AlchemyPotState pot, boolean perfectStir) {
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        if (match.outcome() != AlchemyRecipeCatalog.MatchOutcome.FUGU
                && match.outcome() != AlchemyRecipeCatalog.MatchOutcome.VANILLA) {
            refundAndClearPot(posKey, pot, player, true, false);
            player.sendActionBar(Component.text("レシピが成立しませんでした（素材返却）", NamedTextColor.RED));
            return;
        }

        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU && !host.isKindEnabled(match.fuguKind())) {
            refundAndClearPot(posKey, pot, player, true, false);
            player.sendActionBar(Component.text("このポーションは現在無効です（素材返却）", NamedTextColor.RED));
            return;
        }

        int outputCount = pot.plannedOutputCount();
        if (pot.baseBottleCount() == 0 && player.getGameMode() != GameMode.CREATIVE) {
            int consumed = consumePlainBottlesUpTo(player, outputCount);
            outputCount = consumed > 0 ? consumed : 1;
        }

        removeDisplayEntities(pot);
        pot.clearAll();
        consumeWaterLevel(cauldronBlock);

        World world = cauldronBlock.getWorld();
        Location fxLoc = cauldronBlock.getLocation().add(0.5, 0.98, 0.5);
        AlchemyProgressStore.ProgressSnapshot prog = progressStore.snapshot(player.getUniqueId());

        if (match.outcome() == AlchemyRecipeCatalog.MatchOutcome.FUGU) {
            PotionKind kind = match.fuguKind();
            int chancePct = AlchemyRank.concentrateChancePct(prog.rankLevel(), perfectStir);
            boolean concentrated = ThreadLocalRandom.current().nextInt(100) < chancePct;
            for (int i = 0; i < outputCount; i++) {
                giveOrDrop(player, host.createFuguPotion(kind, 1, concentrated), fxLoc);
            }
            Color color = Color.fromRGB(PotionTexts.liquidRgb(kind));
            world.spawnParticle(Particle.ENTITY_EFFECT, fxLoc, 18, 0.28, 0.25, 0.28, 0.0, color);
            world.spawnParticle(Particle.WITCH, fxLoc, 14, 0.25, 0.25, 0.25, 0.02);
            if (concentrated || perfectStir) {
                world.spawnParticle(Particle.END_ROD, fxLoc, 14, 0.3, 0.3, 0.3, 0.04);
            }
            world.playSound(fxLoc, Sound.BLOCK_BREWING_STAND_BREW, 1.0f, concentrated ? 1.35f : 1.05f);
            String title = (concentrated ? "§6★ [濃縮] " : "§d") + PotionTexts.name(kind) + " ×" + outputCount;
            player.sendActionBar(Component.text("錬成完了: " + title));
            recordBrewDiscovery(player, kind, concentrated, perfectStir);
        } else {
            for (int i = 0; i < outputCount; i++) {
                giveOrDrop(player, createVanillaPotion(match.vanillaType(), match.vanillaForm()), fxLoc);
            }
            Color color = Color.fromRGB(AlchemyRecipeCatalog.vanillaColorRgb(match.vanillaType()));
            world.spawnParticle(Particle.ENTITY_EFFECT, fxLoc, 14, 0.25, 0.25, 0.25, 0.0, color);
            if (perfectStir) {
                world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 16, 0.3, 0.3, 0.3, 0.0);
                world.spawnParticle(Particle.END_ROD, fxLoc, 12, 0.28, 0.28, 0.28, 0.04);
                world.playSound(fxLoc, Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
            } else {
                world.playSound(fxLoc, Sound.BLOCK_BREWING_STAND_BREW, 0.95f, 1.0f);
            }
            AlchemyProgressStore.BrewProgressResult res =
                    progressStore.recordVanillaBrew(player.getUniqueId(), perfectStir);
            String perfectTag = perfectStir ? " §6★PERFECT (+ボーナスXP)" : "";
            player.sendActionBar(Component.text(
                    "醸造完了: " + match.previewNameJa() + " ×" + outputCount + perfectTag,
                    perfectStir ? NamedTextColor.GOLD : NamedTextColor.AQUA));
            if (res.newLevel() > res.oldLevel()) {
                player.sendMessage(host.chatComponent(
                        "錬金ランクアップ！ Lv." + res.newLevel() + "「" + AlchemyRank.titleForLevel(res.newLevel()) + "」"));
                world.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
            }
        }
    }

    private void notifyProgress(
            Player player,
            PotionKind kind,
            boolean concentrated,
            boolean perfectStir,
            AlchemyProgressStore.BrewProgressResult prog) {
        StringBuilder msg = new StringBuilder();
        if (prog.newDiscovery()) {
            msg.append("図鑑新発見！「").append(PotionTexts.name(kind)).append("」 (")
                    .append(prog.discoveredCount()).append("/").append(PotionKind.values().length).append(") ");
        }
        if (concentrated) {
            msg.append("★濃縮成功（効果時間+30%） ");
        } else if (perfectStir) {
            msg.append("★PERFECT攪拌 ");
        }
        msg.append("+").append(prog.xpGained()).append(" XP");
        player.sendMessage(host.chatComponent(msg.toString()));
        if (prog.newLevel() > prog.oldLevel()) {
            player.sendMessage(host.chatComponent(
                    "錬金ランクアップ！ Lv." + prog.newLevel() + "「" + AlchemyRank.titleForLevel(prog.newLevel()) + "」"));
            player.getWorld().playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.25f);
        }
        if (prog.justCompletedAll()) {
            player.sendMessage(host.chatComponent(
                    "全 " + PotionKind.values().length + " 種の図鑑コンプリート！称号「"
                            + AlchemyRank.MASTER_TITLE_JA + "」を獲得しました！"));
            Bukkit.broadcast(host.chatComponent(
                    player.getName() + " が禁断の錬金図鑑全 " + PotionKind.values().length
                            + " 種をコンプリートし「" + AlchemyRank.MASTER_TITLE_JA + "」になりました！"));
            tryRetryCompletionReward(player, false);
        }
    }

    private boolean tryInsertHeldItem(
            Player player, Block cauldronBlock, BlockPosKey posKey, ItemStack held, EquipmentSlot hand) {
        if (held == null || held.getType().isAir()) {
            return false;
        }
        if (host.kindOf(held) != null) {
            player.sendActionBar(Component.text("Fuguポーションは釜で再調合できません", NamedTextColor.RED));
            return true;
        }
        AlchemyPotState pot = pots.computeIfAbsent(posKey, ignored -> new AlchemyPotState());
        if (!isOwnerOrFree(pot, player)) {
            player.sendActionBar(Component.text("他のプレイヤーが使用中の錬金釜です", NamedTextColor.RED));
            cleanupPotIfIdle(posKey, pot);
            return true;
        }
        if (isVanillaPotionBottle(held)) {
            if (!isPlainVanillaPotionBottle(held)) {
                player.sendActionBar(Component.text("カスタム・特殊ポーションは投入できません", NamedTextColor.RED));
                cleanupPotIfIdle(posKey, pot);
                return true;
            }
            PotionMeta meta = (PotionMeta) held.getItemMeta();
            PotionType type = meta != null && meta.hasBasePotionType() ? meta.getBasePotionType() : PotionType.WATER;
            AlchemyRecipeCatalog.VanillaForm form = formOf(held.getType());
            if (!pot.canAddBaseBottle(type, form)) {
                player.sendActionBar(Component.text(
                        "ベース瓶は同じ種類で最大" + AlchemyPotState.MAX_BASE_BOTTLES + "本までです", NamedTextColor.RED));
                cleanupPotIfIdle(posKey, pot);
                return true;
            }
            ItemStack snapshot = held.clone();
            snapshot.setAmount(1);
            if (player.getGameMode() != GameMode.CREATIVE) {
                consumeOneFromHand(player, hand);
            }
            if (pot.ownerUuid() == null) {
                pot.setOwnerUuid(player.getUniqueId());
            }
            ItemDisplay display = spawnIngredientDisplay(cauldronBlock, snapshot, posKey, pot.totalVisualCount());
            pot.addBaseBottle(type, form, snapshot, display.getUniqueId());
            onItemInsertedVisual(cauldronBlock, posKey, pot, player);
            return true;
        }

        if (!isPlainAlchemyIngredient(held)) {
            player.sendActionBar(Component.text("エンチャント品・カスタム品・装備・容器は投入できません", NamedTextColor.RED));
            cleanupPotIfIdle(posKey, pot);
            return true;
        }
        String matKey = AlchemyRecipeCatalog.normalizeMaterial(held.getType().name());
        if (matKey == null) {
            cleanupPotIfIdle(posKey, pot);
            return false;
        }
        if (!canInsertIngredient(pot, matKey, player)) {
            cleanupPotIfIdle(posKey, pot);
            return true;
        }
        ItemStack snapshot = held.clone();
        snapshot.setAmount(1);
        if (player.getGameMode() != GameMode.CREATIVE) {
            consumeOneFromHand(player, hand);
        }
        if (pot.ownerUuid() == null) {
            pot.setOwnerUuid(player.getUniqueId());
        }
        ItemDisplay display = spawnIngredientDisplay(cauldronBlock, snapshot, posKey, pot.totalVisualCount());
        pot.addIngredient(matKey, snapshot, display.getUniqueId());
        onItemInsertedVisual(cauldronBlock, posKey, pot, player);
        return true;
    }

    private boolean canInsertIngredient(AlchemyPotState pot, String matKey, Player actor) {
        if (!pot.canAddIngredient()) {
            if (actor != null) {
                actor.sendActionBar(Component.text(
                        "錬金釜がいっぱいです（素材最大" + AlchemyPotState.MAX_INGREDIENTS + "個）", NamedTextColor.RED));
            }
            return false;
        }
        ArrayList<String> candidate = new ArrayList<>(pot.ingredients());
        candidate.add(matKey);
        AlchemyRecipeCatalog.PotMatch after = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), candidate);
        if (after.outcome() == AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER) {
            if (actor != null) {
                actor.sendActionBar(Component.text("Fuguポーションにバニラ強化は混ぜられません", NamedTextColor.RED));
            }
            return false;
        }
        return true;
    }

    private void onItemInsertedVisual(
            Block cauldronBlock, BlockPosKey posKey, AlchemyPotState pot, Player actor) {
        Location fx = cauldronBlock.getLocation().add(0.5, 0.85, 0.5);
        World world = cauldronBlock.getWorld();
        world.playSound(fx, Sound.ENTITY_GENERIC_SPLASH, 0.5f, 1.35f);
        world.spawnParticle(Particle.BUBBLE_POP, fx, 7, 0.18, 0.05, 0.18, 0.02);
        updateHologramText(cauldronBlock, posKey, pot);
        if (actor != null && actor.isOnline()) {
            AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
            String preview = match.previewNameJa().isEmpty() ? "待機中" : match.previewNameJa();
            actor.sendActionBar(Component.text(
                    "投入 (" + pot.ingredientCount() + "/" + AlchemyPotState.MAX_INGREDIENTS + ") 予定: " + preview,
                    NamedTextColor.AQUA));
        }
    }

    private void scanTrackedDrops(long nowMs) {
        if (trackedDrops.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, TrackedDrop>> it = trackedDrops.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, TrackedDrop> entry = it.next();
            if (nowMs - entry.getValue().createdAtMs() > DROP_TRACK_TTL_MS) {
                it.remove();
                continue;
            }
            Entity entity = plugin.getServer().getEntity(entry.getKey());
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                it.remove();
                continue;
            }
            Long cd = itemCooldowns.get(item.getUniqueId());
            if (cd != null && nowMs < cd) {
                continue;
            }
            Block cauldron = findNearbyAlchemyCauldron(item.getLocation());
            if (cauldron != null && tryAbsorbDroppedItem(item, entry.getValue().throwerUuid(), cauldron, nowMs)) {
                if (!item.isValid() || item.isDead()) {
                    it.remove();
                }
            }
        }
    }

    private boolean tryAbsorbDroppedItem(Item itemEntity, UUID throwerUuid, Block cauldron, long nowMs) {
        if (throwerUuid == null) {
            return false;
        }
        ItemStack stack = itemEntity.getItemStack();
        if (stack.getType().isAir() || isRaidWorld(cauldron.getWorld())) {
            return false;
        }
        if (host.kindOf(stack) != null || host.isAlchemyCauldronItem(stack)) {
            return false;
        }
        BlockPosKey posKey = keyOf(cauldron);
        AlchemyPotState pot = pots.computeIfAbsent(posKey, ignored -> new AlchemyPotState());
        if (pot.isStirring()) {
            return false;
        }
        Player thrower = plugin.getServer().getPlayer(throwerUuid);
        if (pot.ownerUuid() != null && !pot.ownerUuid().equals(throwerUuid)) {
            cleanupPotIfIdle(posKey, pot);
            return false;
        }

        if (isVanillaPotionBottle(stack)) {
            if (!isPlainVanillaPotionBottle(stack) || !pot.canAddBaseBottle(
                    stack.getItemMeta() instanceof PotionMeta pm && pm.hasBasePotionType()
                            ? pm.getBasePotionType() : PotionType.WATER,
                    formOf(stack.getType()))) {
                cleanupPotIfIdle(posKey, pot);
                return false;
            }
            PotionMeta meta = (PotionMeta) stack.getItemMeta();
            PotionType type = meta != null && meta.hasBasePotionType() ? meta.getBasePotionType() : PotionType.WATER;
            AlchemyRecipeCatalog.VanillaForm form = formOf(stack.getType());
            ItemStack snapshot = consumeOneFromDrop(itemEntity, stack, nowMs);
            if (pot.ownerUuid() == null) {
                pot.setOwnerUuid(throwerUuid);
            }
            ItemDisplay display = spawnIngredientDisplay(cauldron, snapshot, posKey, pot.totalVisualCount());
            pot.addBaseBottle(type, form, snapshot, display.getUniqueId());
            onItemInsertedVisual(cauldron, posKey, pot, thrower);
            return true;
        }

        if (!isPlainAlchemyIngredient(stack)) {
            cleanupPotIfIdle(posKey, pot);
            return false;
        }
        String matKey = AlchemyRecipeCatalog.normalizeMaterial(stack.getType().name());
        if (matKey == null || !canInsertIngredient(pot, matKey, thrower)) {
            cleanupPotIfIdle(posKey, pot);
            return false;
        }
        ItemStack snapshot = consumeOneFromDrop(itemEntity, stack, nowMs);
        if (pot.ownerUuid() == null) {
            pot.setOwnerUuid(throwerUuid);
        }
        ItemDisplay display = spawnIngredientDisplay(cauldron, snapshot, posKey, pot.totalVisualCount());
        pot.addIngredient(matKey, snapshot, display.getUniqueId());
        onItemInsertedVisual(cauldron, posKey, pot, thrower);
        return true;
    }

    private ItemStack consumeOneFromDrop(Item itemEntity, ItemStack stack, long nowMs) {
        ItemStack snapshot = stack.clone();
        snapshot.setAmount(1);
        if (stack.getAmount() > 1) {
            stack.setAmount(stack.getAmount() - 1);
            itemEntity.setItemStack(stack);
            itemCooldowns.put(itemEntity.getUniqueId(), nowMs + DROP_ABSORB_COOLDOWN_MS);
        } else {
            itemEntity.remove();
        }
        return snapshot;
    }

    private Block findNearbyAlchemyCauldron(Location loc) {
        World world = loc.getWorld();
        if (world == null) {
            return null;
        }
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        Block best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Block candidate = world.getBlockAt(bx + dx, by + dy, bz + dz);
                    if (!isAlchemyCauldron(candidate)) {
                        continue;
                    }
                    double cx = candidate.getX() + 0.5 - loc.getX();
                    double cz = candidate.getZ() + 0.5 - loc.getZ();
                    double relY = loc.getY() - candidate.getY();
                    double horizSq = cx * cx + cz * cz;
                    if (horizSq <= DROP_ABSORB_RADIUS * DROP_ABSORB_RADIUS && relY >= -0.25 && relY <= 1.35) {
                        if (horizSq < bestDistSq) {
                            bestDistSq = horizSq;
                            best = candidate;
                        }
                    }
                }
            }
        }
        return best;
    }

    private Block findNearestAlchemyCauldron(Location center, double radius) {
        World world = center.getWorld();
        if (world == null) {
            return null;
        }
        int r = (int) Math.ceil(radius);
        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();
        Block best = null;
        double bestDistSq = radius * radius;
        for (int x = cx - r; x <= cx + r; x++) {
            for (int y = Math.max(world.getMinHeight(), cy - 4); y <= Math.min(world.getMaxHeight() - 1, cy + 4); y++) {
                for (int z = cz - r; z <= cz + r; z++) {
                    Block b = world.getBlockAt(x, y, z);
                    if (!isAlchemyCauldron(b)) {
                        continue;
                    }
                    double dSq = center.distanceSquared(b.getLocation().add(0.5, 0.5, 0.5));
                    if (dSq <= bestDistSq) {
                        bestDistSq = dSq;
                        best = b;
                    }
                }
            }
        }
        return best;
    }

    private Block findNearestActivePotBlock(Location center, double radius, UUID preferredOwner) {
        World world = center.getWorld();
        if (world == null) {
            return null;
        }
        Block best = null;
        double bestDistSq = radius * radius;
        for (Map.Entry<BlockPosKey, AlchemyPotState> entry : pots.entrySet()) {
            BlockPosKey key = entry.getKey();
            AlchemyPotState state = entry.getValue();
            if (!world.getName().equals(key.world()) || state.isEmpty()) {
                continue;
            }
            if (preferredOwner != null
                    && state.ownerUuid() != null
                    && !preferredOwner.equals(state.ownerUuid())) {
                continue;
            }
            Block block = world.getBlockAt(key.x(), key.y(), key.z());
            double dSq = center.distanceSquared(block.getLocation().add(0.5, 0.5, 0.5));
            if (dSq <= bestDistSq) {
                bestDistSq = dSq;
                best = block;
            }
        }
        return best;
    }

    private boolean isTrackableDrop(ItemStack stack, Location dropLoc) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        if (host.kindOf(stack) != null || host.isAlchemyCauldronItem(stack)) {
            return false;
        }
        if (isVanillaPotionBottle(stack)) {
            return isPlainVanillaPotionBottle(stack);
        }
        if (!isPlainAlchemyIngredient(stack)) {
            return false;
        }
        String key = AlchemyRecipeCatalog.normalizeMaterial(stack.getType().name());
        if (key != null && AlchemyRecipeCatalog.isKnownBrewInput(key)) {
            return true;
        }
        return findNearestAlchemyCauldron(dropLoc, 3.0d) != null;
    }

    private ItemDisplay spawnIngredientDisplay(
            Block cauldron, ItemStack snapshot, BlockPosKey key, int index) {
        double angle = index * 1.1;
        double radius = DISPLAY_ITEM_ORBIT_RADIUS;
        Location loc = new Location(
                cauldron.getWorld(),
                cauldron.getX() + 0.5 + Math.cos(angle) * radius,
                cauldron.getY() + DISPLAY_ITEM_HEIGHT_OFFSET,
                cauldron.getZ() + 0.5 + Math.sin(angle) * radius);
        loc.setYaw((float) Math.toDegrees(angle));
        String ref = refString(key);
        return cauldron.getWorld().spawn(loc, ItemDisplay.class, d -> {
            d.setItemStack(snapshot.clone());
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setPersistent(false);
            d.setInvulnerable(true);
            d.setViewRange(0.75f);
            d.setTeleportDuration(2);
            d.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f(DISPLAY_ITEM_TILT_RAD, 1f, 0f, 0f),
                    new Vector3f(DISPLAY_ITEM_SCALE, DISPLAY_ITEM_SCALE, DISPLAY_ITEM_SCALE),
                    new AxisAngle4f()));
            PersistentDataContainer pdc = d.getPersistentDataContainer();
            pdc.set(FX_KEY, PersistentDataType.BYTE, (byte) 1);
            pdc.set(REF_KEY, PersistentDataType.STRING, ref);
        });
    }

    private void updateHologramText(Block cauldron, BlockPosKey key, AlchemyPotState pot) {
        TextDisplay td = null;
        if (pot.textDisplayUuid() != null) {
            Entity existing = plugin.getServer().getEntity(pot.textDisplayUuid());
            if (existing instanceof TextDisplay found && found.isValid()) {
                td = found;
            }
        }
        if (td == null) {
            Location loc = new Location(
                    cauldron.getWorld(), key.x() + 0.5, key.y() + HOLOGRAM_HEIGHT_OFFSET, key.z() + 0.5);
            String ref = refString(key);
            td = cauldron.getWorld().spawn(loc, TextDisplay.class, d -> {
                d.setBillboard(Display.Billboard.CENTER);
                d.setAlignment(TextDisplay.TextAlignment.CENTER);
                d.setShadowed(true);
                d.setSeeThrough(false);
                d.setLineWidth(240);
                d.setBackgroundColor(Color.fromARGB(165, 20, 14, 28));
                d.setTransformation(new Transformation(
                        new Vector3f(0f, 0f, 0f),
                        new AxisAngle4f(),
                        new Vector3f(HOLOGRAM_SCALE, HOLOGRAM_SCALE, HOLOGRAM_SCALE),
                        new AxisAngle4f()));
                d.setPersistent(false);
                d.setInvulnerable(true);
                d.setViewRange(0.75f);
                PersistentDataContainer pdc = d.getPersistentDataContainer();
                pdc.set(FX_KEY, PersistentDataType.BYTE, (byte) 1);
                pdc.set(REF_KEY, PersistentDataType.STRING, ref);
            });
            pot.setTextDisplayUuid(td.getUniqueId());
        }
        td.text(buildHologramComponent(pot));
    }

    private Component buildHologramComponent(AlchemyPotState pot) {
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(pot.baseSpec(), pot.ingredients());
        List<String> names = AlchemyRecipeCatalog.materialNamesJa(pot.ingredients());
        String joined = names.isEmpty() ? "なし" : String.join(", ", names);
        String line1 = "§d◆ 禁断の錬金釜 §7[" + pot.ingredientCount() + "/" + AlchemyPotState.MAX_INGREDIENTS + "]";
        String line2 = "§f素材: " + joined;
        String line3 = "§e予定: " + (match.previewNameJa().isEmpty() ? "待機中" : match.previewNameJa());
        String line4 = pot.isStirring()
                ? "§bかき混ぜ中！タイミング良くクリック"
                : "§a空き手/棒で右: 攪拌 §7| §eShift+左: 返却";
        return Component.text(line1 + "\n" + line2 + "\n" + line3 + "\n" + line4);
    }

    private void animateDisplays(World world, BlockPosKey key, AlchemyPotState pot) {
        List<UUID> uuids = pot.itemDisplayUuids();
        if (uuids.isEmpty()) {
            return;
        }
        boolean stirring = pot.isStirring();
        double speed = stirring ? 0.24 : 0.06;
        double baseAngle = serverTickCounter * speed;
        int count = uuids.size();
        for (int i = 0; i < count; i++) {
            Entity entity = plugin.getServer().getEntity(uuids.get(i));
            if (!(entity instanceof ItemDisplay display) || !display.isValid()) {
                continue;
            }
            double orbit = baseAngle + (i * (2.0 * Math.PI / Math.max(1, count)));
            double radius = count == 1 ? 0.0 : (stirring ? 0.08 : DISPLAY_ITEM_ORBIT_RADIUS);
            double bob = Math.sin(serverTickCounter * 0.25 + i) * 0.04;
            Location nextLoc = new Location(
                    world,
                    key.x() + 0.5 + Math.cos(orbit) * radius,
                    key.y() + DISPLAY_ITEM_HEIGHT_OFFSET + bob,
                    key.z() + 0.5 + Math.sin(orbit) * radius);
            nextLoc.setYaw((float) Math.toDegrees(orbit));
            display.teleport(nextLoc);
        }
    }

    private void refundAndClearPot(
            BlockPosKey key,
            AlchemyPotState pot,
            Player preferredRecipient,
            boolean allowNaturalDrop,
            boolean forceChunkLoad) {
        removeDisplayEntities(pot);
        List<ItemStack> refunds = pot.refundSnapshots();
        Player target = preferredRecipient;
        if ((target == null || !target.isOnline()) && pot.ownerUuid() != null) {
            target = plugin.getServer().getPlayer(pot.ownerUuid());
        }
        World world = plugin.getServer().getWorld(key.world());
        Location dropLoc = world == null
                ? null
                : new Location(world, key.x() + 0.5, key.y() + 1.0, key.z() + 0.5);
        for (ItemStack item : refunds) {
            if (target != null && target.isOnline()) {
                giveOrDrop(target, item, dropLoc);
            } else if (allowNaturalDrop && dropLoc != null) {
                int cx = key.x() >> 4;
                int cz = key.z() >> 4;
                if (!world.isChunkLoaded(cx, cz) && forceChunkLoad) {
                    world.getChunkAt(cx, cz);
                }
                if (world.isChunkLoaded(cx, cz)) {
                    world.dropItemNaturally(dropLoc, item);
                }
            }
        }
        pot.clearAll();
    }

    private void removeDisplayEntities(AlchemyPotState pot) {
        for (UUID uuid : pot.itemDisplayUuids()) {
            Entity entity = plugin.getServer().getEntity(uuid);
            if (entity != null) {
                entity.remove();
            }
        }
        if (pot.textDisplayUuid() != null) {
            Entity text = plugin.getServer().getEntity(pot.textDisplayUuid());
            if (text != null) {
                text.remove();
            }
        }
    }

    private void cleanupPotIfIdle(BlockPosKey key, AlchemyPotState pot) {
        if (!pot.isStirring() && pot.isEmpty()) {
            removeDisplayEntities(pot);
            pots.remove(key);
        }
    }

    private void cleanupOrphanDisplaysInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class)) {
                if (isCauldronFxEntity(entity)) {
                    entity.remove();
                }
            }
        }
    }

    private boolean isCauldronFxEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        Byte flag = entity.getPersistentDataContainer().get(FX_KEY, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    private static BlockPosKey resolveRefKey(Entity entity, String fallbackWorld) {
        String raw = entity.getPersistentDataContainer().get(REF_KEY, PersistentDataType.STRING);
        if (raw != null && !raw.isEmpty()) {
            int c3 = raw.lastIndexOf(':');
            int c2 = c3 > 0 ? raw.lastIndexOf(':', c3 - 1) : -1;
            int c1 = c2 > 0 ? raw.lastIndexOf(':', c2 - 1) : -1;
            if (c1 > 0) {
                try {
                    String world = raw.substring(0, c1);
                    int x = Integer.parseInt(raw.substring(c1 + 1, c2));
                    int y = Integer.parseInt(raw.substring(c2 + 1, c3));
                    int z = Integer.parseInt(raw.substring(c3 + 1));
                    return new BlockPosKey(world, x, y, z);
                } catch (NumberFormatException ignored) {
                    // Fall back to entity location
                }
            }
        }
        Location loc = entity.getLocation();
        return new BlockPosKey(fallbackWorld, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
    }

    private static boolean isTrackedDisplayForPot(AlchemyPotState pot, UUID uuid) {
        if (pot == null || uuid == null) {
            return false;
        }
        if (uuid.equals(pot.textDisplayUuid())) {
            return true;
        }
        return pot.itemDisplayUuids().contains(uuid);
    }

    private static boolean isOwnerOrFree(AlchemyPotState pot, Player player) {
        return pot.ownerUuid() == null || pot.ownerUuid().equals(player.getUniqueId());
    }

    private static boolean isWithinStirRange(Player player, BlockPosKey key) {
        if (player == null || player.getWorld() == null || !player.getWorld().getName().equals(key.world())) {
            return false;
        }
        Location loc = player.getLocation();
        double dx = loc.getX() - (key.x() + 0.5d);
        double dy = loc.getY() - (key.y() + 0.5d);
        double dz = loc.getZ() - (key.z() + 0.5d);
        return (dx * dx + dy * dy + dz * dz) <= STIR_MAX_DIST_SQ;
    }

    private static int currentWaterLevel(Block block) {
        if (block == null) {
            return 0;
        }
        if (block.getType() == Material.WATER_CAULDRON && block.getBlockData() instanceof Levelled levelled) {
            return Math.max(0, Math.min(3, levelled.getLevel()));
        }
        return 0;
    }

    private static int readCauldronWaterLevel(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return 3;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return 3;
        }
        Byte lvl = meta.getPersistentDataContainer().get(WATER_LEVEL_KEY, PersistentDataType.BYTE);
        if (lvl == null) {
            return 3;
        }
        return Math.max(0, Math.min(3, lvl.intValue()));
    }

    private static void writeCauldronWaterLevel(ItemStack stack, int level) {
        if (stack == null || !stack.hasItemMeta()) {
            return;
        }
        int clamped = Math.max(0, Math.min(3, level));
        if (clamped >= 3) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.getPersistentDataContainer().set(WATER_LEVEL_KEY, PersistentDataType.BYTE, (byte) clamped);
        stack.setItemMeta(meta);
    }

    private static void consumeWaterLevel(Block cauldronBlock) {
        if (cauldronBlock.getType() != Material.WATER_CAULDRON) {
            return;
        }
        if (!(cauldronBlock.getBlockData() instanceof Levelled levelled)) {
            return;
        }
        int next = levelled.getLevel() - 1;
        if (next <= 0) {
            cauldronBlock.setType(Material.CAULDRON, true);
        } else {
            levelled.setLevel(next);
            cauldronBlock.setBlockData(levelled, true);
        }
    }

    private static ItemStack createVanillaPotion(PotionType type, AlchemyRecipeCatalog.VanillaForm form) {
        Material mat = switch (form == null ? AlchemyRecipeCatalog.VanillaForm.NORMAL : form) {
            case NORMAL -> Material.POTION;
            case SPLASH -> Material.SPLASH_POTION;
            case LINGERING -> Material.LINGERING_POTION;
        };
        ItemStack stack = new ItemStack(mat, 1);
        if (stack.getItemMeta() instanceof PotionMeta meta) {
            meta.setBasePotionType(type);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static boolean isVanillaPotionBottle(ItemStack stack) {
        if (stack == null) {
            return false;
        }
        Material t = stack.getType();
        return t == Material.POTION || t == Material.SPLASH_POTION || t == Material.LINGERING_POTION;
    }

    private static AlchemyRecipeCatalog.VanillaForm formOf(Material mat) {
        return switch (mat) {
            case SPLASH_POTION -> AlchemyRecipeCatalog.VanillaForm.SPLASH;
            case LINGERING_POTION -> AlchemyRecipeCatalog.VanillaForm.LINGERING;
            default -> AlchemyRecipeCatalog.VanillaForm.NORMAL;
        };
    }

    private static void consumeOneFromHand(Player player, EquipmentSlot hand) {
        ItemStack current = hand == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
        if (current == null || current.getType().isAir()) {
            return;
        }
        if (current.getAmount() <= 1) {
            if (hand == EquipmentSlot.OFF_HAND) {
                player.getInventory().setItemInOffHand(null);
            } else {
                player.getInventory().setItemInMainHand(null);
            }
        } else {
            current.setAmount(current.getAmount() - 1);
        }
    }

    private static int countPlainBottles(Player player) {
        int total = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (isPlainGlassBottle(item)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    private static int consumePlainBottlesUpTo(Player player, int max) {
        int remaining = max;
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (!isPlainGlassBottle(item)) {
                continue;
            }
            int take = Math.min(remaining, item.getAmount());
            remaining -= take;
            if (item.getAmount() <= take) {
                contents[i] = null;
            } else {
                item.setAmount(item.getAmount() - take);
            }
        }
        player.getInventory().setStorageContents(contents);
        return max - remaining;
    }

    public static boolean isPlainGlassBottle(ItemStack stack) {
        if (stack == null || stack.getType() != Material.GLASS_BOTTLE || stack.getAmount() <= 0) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null
                || (!meta.hasEnchants()
                        && !meta.hasCustomName()
                        && !meta.hasItemName()
                        && !meta.hasLocalizedName()
                        && !meta.hasLore()
                        && meta.getPersistentDataContainer().isEmpty()
                        && !meta.hasCustomModelData()
                        && !meta.hasCustomModelDataComponent()
                        && !meta.hasItemModel()
                        && !meta.hasAttributeModifiers());
    }

    public static void giveOrDrop(Player player, ItemStack stack, Location fallbackDrop) {
        if (stack == null || stack.getType().isAir()) {
            return;
        }
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
        for (ItemStack extra : leftover.values()) {
            Location drop = player.getWorld() != null ? player.getLocation() : fallbackDrop;
            if (drop != null && drop.getWorld() != null) {
                drop.getWorld().dropItemNaturally(drop, extra);
            }
        }
    }

    private static BlockPosKey keyOf(Block block) {
        return new BlockPosKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    private static String refString(BlockPosKey key) {
        return key.world() + ":" + key.x() + ":" + key.y() + ":" + key.z();
    }
}
