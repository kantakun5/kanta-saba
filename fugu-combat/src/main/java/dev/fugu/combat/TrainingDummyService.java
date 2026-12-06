package dev.fugu.combat;

import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.core.TrainingDummyMetrics;
import dev.fugu.combat.core.TrainingDummyMetrics.DummyProfile;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Placeable ArmorStand training dummy with live 5s DPS, total, max hit, and NORMAL/ELITE/BOSS profiles. */
public final class TrainingDummyService implements Listener {
    public static final int MAX_PER_PLAYER = 2;
    public static final long GIVE_DUMMY_COOLDOWN_MS = 3_000L;
    public static final String TAG_DUMMY = "fugu_combat_training_dummy";
    public static final String TAG_STUDIO_DUMMY = "fugu_combat_studio_dummy";

    private final JavaPlugin plugin;
    private final NamespacedKey itemKey;
    private final NamespacedKey ownerKey;
    private final NamespacedKey profileKey;
    private final NamespacedKey snapshotKey;
    private final Map<UUID, DummyState> dummies = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastDummyByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> giveCooldownUntilMs = new ConcurrentHashMap<>();
    private CombatCompanionBridge bridge;
    private BukkitTask task;

    public TrainingDummyService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.itemKey = key(plugin, "training_dummy_item");
        this.ownerKey = key(plugin, "training_dummy_owner");
        this.profileKey = key(plugin, "training_dummy_profile");
        this.snapshotKey = key(plugin, "dummy_item_snapshot");
    }

    private static NamespacedKey key(JavaPlugin plugin, String key) {
        if (plugin != null) {
            return new NamespacedKey(plugin, key);
        }
        return NamespacedKey.fromString(EnchantBridgeContract.COMBAT_NAMESPACE + ":" + key);
    }

    public void setBridge(CombatCompanionBridge bridge) {
        this.bridge = bridge;
    }

    public void start() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (entity instanceof ArmorStand stand) {
                    if (isStudioDummy(stand)) {
                        stand.remove();
                    } else if (isDummy(stand)) {
                        ensureTracked(stand);
                    }
                }
            }
        }
        if (task == null) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
        }
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        dummies.clear();
        lastDummyByPlayer.clear();
        giveCooldownUntilMs.clear();
    }

    public ItemStack createDummyItem() {
        ItemStack stack = new ItemStack(Material.ARMOR_STAND);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("訓練かかし", NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(dummyItemLore());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            meta.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    static List<Component> dummyItemLore() {
        return List.of(
                line("地面を右クリックで設置（1人2体まで）", NamedTextColor.GRAY),
                line("シフト＋左クリック: 通常／精英／ボス切替", NamedTextColor.AQUA),
                line("シフト＋右クリック: 回収", NamedTextColor.YELLOW));
    }

    public boolean giveDummyItem(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        long until = giveCooldownUntilMs.getOrDefault(id, 0L);
        if (now < until) {
            long remain = until - now;
            player.sendMessage(
                    String.format(Locale.ROOT, "§e訓練かかし入手はあと %.1f秒お待ちください", remain / 1000.0));
            return false;
        }
        if (countInventoryDummies(player) >= MAX_PER_PLAYER) {
            player.sendMessage("§cインベントリ内に訓練かかしを" + MAX_PER_PLAYER + "個以上所持しています");
            return false;
        }
        giveCooldownUntilMs.put(id, now + GIVE_DUMMY_COOLDOWN_MS);
        ItemStack stack = createDummyItem();
        if (!player.getInventory().addItem(stack).isEmpty()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack);
        }
        player.sendMessage("§a訓練かかしを入手しました（地面右クリックで設置）");
        return true;
    }

    public boolean isDummyItem(ItemStack stack) {
        if (stack == null || stack.getType() != Material.ARMOR_STAND || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null
                && meta.getPersistentDataContainer().has(itemKey, PersistentDataType.BYTE);
    }

    public boolean isDummy(Entity entity) {
        return entity instanceof ArmorStand stand
                && (stand.getScoreboardTags().contains(TAG_DUMMY)
                        || stand.getPersistentDataContainer().has(ownerKey, PersistentDataType.STRING));
    }

    public boolean isStudioDummy(Entity entity) {
        return entity instanceof ArmorStand stand
                && stand.getScoreboardTags().contains(TAG_STUDIO_DUMMY);
    }

    public ArmorStand spawnStudioDummy(Player player, Location spawnLoc) {
        if (player == null || spawnLoc == null || spawnLoc.getWorld() == null) {
            return null;
        }
        ArmorStand stand =
                spawnLoc.getWorld()
                        .spawn(
                                spawnLoc,
                                ArmorStand.class,
                                created -> {
                                    created.setPersistent(false);
                                    created.setBasePlate(true);
                                    created.setArms(true);
                                    created.setGravity(false);
                                    created.setCanPickupItems(false);
                                    created.addScoreboardTag(TAG_DUMMY);
                                    created.addScoreboardTag(TAG_STUDIO_DUMMY);
                                    created.getEquipment().setHelmet(new ItemStack(Material.HAY_BLOCK));
                                    created.getEquipment()
                                            .setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
                                    AttributeInstance maxHp = created.getAttribute(Attribute.MAX_HEALTH);
                                    if (maxHp != null) {
                                        maxHp.setBaseValue(1024.0);
                                    }
                                    created.setHealth(1024.0);
                                    created.setCustomNameVisible(true);
                                    PersistentDataContainer pdc = created.getPersistentDataContainer();
                                    pdc.set(
                                            ownerKey,
                                            PersistentDataType.STRING,
                                            player.getUniqueId().toString());
                                    pdc.set(
                                            profileKey,
                                            PersistentDataType.STRING,
                                            DummyProfile.NORMAL.id());
                                });
        DummyState state =
                new DummyState(player.getUniqueId(), DummyProfile.NORMAL, new TrainingDummyMetrics(), true);
        dummies.put(stand.getUniqueId(), state);
        lastDummyByPlayer.put(player.getUniqueId(), stand.getUniqueId());
        updateHologram(stand, state, System.currentTimeMillis());
        return stand;
    }

    public void removeStudioDummy(UUID dummyId) {
        if (dummyId == null) {
            return;
        }
        dummies.remove(dummyId);
        lastDummyByPlayer.entrySet().removeIf(entry -> dummyId.equals(entry.getValue()));
        Entity entity = plugin.getServer().getEntity(dummyId);
        if (entity != null && entity.isValid()) {
            entity.remove();
        }
    }

    public void removeAllStudioDummies() {
        for (Iterator<Map.Entry<UUID, DummyState>> it = dummies.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, DummyState> entry = it.next();
            if (entry.getValue().studio()) {
                UUID dummyId = entry.getKey();
                it.remove();
                lastDummyByPlayer.entrySet().removeIf(e -> dummyId.equals(e.getValue()));
                Entity entity = plugin.getServer().getEntity(dummyId);
                if (entity != null && entity.isValid()) {
                    entity.remove();
                }
            }
        }
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (isStudioDummy(entity)) {
                    dummies.remove(entity.getUniqueId());
                    entity.remove();
                }
            }
        }
    }

    public void recordReaction(LivingEntity target) {
        if (!(target instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        DummyState state = ensureTracked(stand);
        long now = System.currentTimeMillis();
        state.metrics().recordReaction(now);
        updateHologram(stand, state, now);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND && event.getHand() != EquipmentSlot.OFF_HAND) {
            return;
        }
        ItemStack stack = event.getItem();
        if (!isDummyItem(stack)) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (CombatEnchantGuard.hasBindingOrVanishingCurse(stack)) {
            player.sendMessage("§c呪い付きの訓練かかしは設置できません");
            return;
        }
        int activeCount = countOwnerDummies(player.getUniqueId());
        if (activeCount >= MAX_PER_PLAYER) {
            player.sendMessage("§c訓練かかしは1人" + MAX_PER_PLAYER + "体まで設置できます");
            return;
        }
        boolean needsSnapshot = shouldSnapshotDummyItem(stack);
        byte[] snapshotBytes = needsSnapshot ? serializeSnapshotIfNeeded(stack) : null;
        if (needsSnapshot && (snapshotBytes == null || snapshotBytes.length == 0)) {
            player.sendMessage("§cエンチャント付き訓練かかしの保存に失敗したため設置を中止しました");
            return;
        }
        Location spawnLoc =
                event.getClickedBlock()
                        .getRelative(event.getBlockFace())
                        .getLocation()
                        .add(0.5, 0.0, 0.5);
        spawnLoc.setYaw((player.getLocation().getYaw() + 180.0f) % 360.0f);
        spawnLoc.setPitch(0.0f);

        ArmorStand stand =
                spawnLoc.getWorld()
                        .spawn(
                                spawnLoc,
                                ArmorStand.class,
                                created -> {
                                    created.setBasePlate(true);
                                    created.setArms(true);
                                    created.setGravity(false);
                                    created.setCanPickupItems(false);
                                    created.addScoreboardTag(TAG_DUMMY);
                                    created.getEquipment().setHelmet(new ItemStack(Material.HAY_BLOCK));
                                    created.getEquipment()
                                            .setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
                                    AttributeInstance maxHp = created.getAttribute(Attribute.MAX_HEALTH);
                                    if (maxHp != null) {
                                        maxHp.setBaseValue(1024.0);
                                    }
                                    created.setHealth(1024.0);
                                    created.setCustomNameVisible(true);
                                    PersistentDataContainer pdc = created.getPersistentDataContainer();
                                    pdc.set(
                                            ownerKey,
                                            PersistentDataType.STRING,
                                            player.getUniqueId().toString());
                                    pdc.set(
                                            profileKey,
                                            PersistentDataType.STRING,
                                            DummyProfile.NORMAL.id());
                                    if (snapshotBytes != null && snapshotBytes.length > 0 && snapshotKey != null) {
                                        pdc.set(
                                                snapshotKey,
                                                PersistentDataType.BYTE_ARRAY,
                                                snapshotBytes);
                                    }
                                });
        DummyState state =
                new DummyState(player.getUniqueId(), DummyProfile.NORMAL, new TrainingDummyMetrics(), false);
        dummies.put(stand.getUniqueId(), state);
        lastDummyByPlayer.put(player.getUniqueId(), stand.getUniqueId());
        updateHologram(stand, state, System.currentTimeMillis());
        if (player.getGameMode() != GameMode.CREATIVE) {
            stack.setAmount(stack.getAmount() - 1);
        }
        player.playSound(spawnLoc, Sound.ENTITY_ARMOR_STAND_PLACE, 1.0f, 1.0f);
        player.sendMessage("§a訓練かかしを設置しました（シフト左でモード切替 / シフト右で回収）");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractAt(PlayerInteractAtEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (!(event.getRightClicked() instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (!player.isSneaking()) {
            return;
        }
        if (isStudioDummy(stand)) {
            player.sendMessage("§eスタジオかかしは /combat studio exit で撤去されます");
            return;
        }
        DummyState state = ensureTracked(stand);
        if (!isOwnerOrAdmin(player, state.ownerId())) {
            player.sendMessage("§c持ち主のみ回収できます");
            return;
        }
        if (!stand.isValid() || dummies.remove(stand.getUniqueId()) == null) {
            return;
        }
        byte[] snapshot =
                snapshotKey == null
                        ? null
                        : stand.getPersistentDataContainer()
                                .get(snapshotKey, PersistentDataType.BYTE_ARRAY);
        stand.remove();
        ItemStack back = restoreDummyItem(snapshot);
        if (!player.getInventory().addItem(back).isEmpty()) {
            player.getWorld().dropItemNaturally(player.getLocation(), back);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_ARMOR_STAND_BREAK, 0.9f, 1.1f);
        player.sendMessage("§a訓練かかしを回収しました");
        if (bridge != null) {
            bridge.pushImmediate(player, "訓練かかしを回収");
        }
    }

    /** Sneak-left-click profile toggle runs at LOW so CombatDamageListener (HIGH) never consumes buffs. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSneakToggleProfile(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        if (!(event.getDamager() instanceof Player direct) || !direct.isSneaking()) {
            return;
        }
        event.setCancelled(true);
        DummyState state = ensureTracked(stand);
        if (!isOwnerOrAdmin(direct, state.ownerId())) {
            direct.sendMessage("§c持ち主のみプロファイルを変更できます");
            return;
        }
        DummyProfile next = state.profile().next();
        state.profile(next);
        state.metrics().reset();
        stand.getPersistentDataContainer()
                .set(profileKey, PersistentDataType.STRING, next.id());
        applyProfileTags(stand, next);
        updateHologram(stand, state, System.currentTimeMillis());
        direct.playSound(stand.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.2f);
        direct.sendMessage("§a訓練かかし: " + next.display() + " モードに切替（計測リセット）");
        if (bridge != null) {
            bridge.pushImmediate(direct, "かかし: " + next.display());
        }
    }

    /** Captures final damage after CombatDamageListener (HIGH) and cancels event so ArmorStand never breaks. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDummyDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof ArmorStand stand) || !isDummy(stand)) {
            return;
        }
        DummyState state = ensureTracked(stand);
        if (state.profile() == DummyProfile.BOSS) {
            event.setDamage(event.getDamage() * state.profile().damageMultiplier());
        }
        long now = System.currentTimeMillis();
        Player attacker = null;
        if (event instanceof EntityDamageByEntityEvent byEntity) {
            attacker = resolvePlayer(byEntity.getDamager());
        }
        double dealt = Math.max(0.0, event.getFinalDamage());
        if (dealt > 0.0 && (attacker != null || state.metrics().active(now))) {
            state.metrics().recordHit(dealt, now);
            updateHologram(stand, state, now);
            stand.getWorld()
                    .spawnParticle(
                            Particle.CRIT,
                            stand.getLocation().add(0, 1.2, 0),
                            6,
                            0.25,
                            0.3,
                            0.25,
                            0.04);
            stand.getWorld().playSound(stand.getLocation(), Sound.ENTITY_ARMOR_STAND_HIT, 0.7f, 1.0f);
            if (attacker != null) {
                lastDummyByPlayer.put(attacker.getUniqueId(), stand.getUniqueId());
                if (bridge != null) {
                    bridge.pushImmediate(attacker, "");
                }
            }
        }
        AttributeInstance maxHp = stand.getAttribute(Attribute.MAX_HEALTH);
        double max = maxHp == null ? 1024.0 : maxHp.getValue();
        stand.setHealth(max);
        stand.setFireTicks(0);
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCombust(EntityCombustEvent event) {
        if (isDummy(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof ArmorStand stand) {
                if (isStudioDummy(stand)) {
                    dummies.remove(stand.getUniqueId());
                    stand.remove();
                } else if (isDummy(stand)) {
                    ensureTracked(stand);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return;
        }
        if (event.getEntity() instanceof ArmorStand stand) {
            dummies.remove(stand.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        lastDummyByPlayer.remove(playerId);
        giveCooldownUntilMs.remove(playerId);
    }

    public CombatProtocolCodec.DummySnapshot snapshotFor(Player player) {
        if (player == null) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        UUID dummyId = lastDummyByPlayer.get(player.getUniqueId());
        if (dummyId == null) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        DummyState state = dummies.get(dummyId);
        if (state == null) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        long now = System.currentTimeMillis();
        if (!state.metrics().active(now)) {
            return CombatProtocolCodec.DummySnapshot.inactive();
        }
        return new CombatProtocolCodec.DummySnapshot(
                true,
                state.metrics().dps5s(now),
                state.metrics().total(),
                state.metrics().maxHit(),
                state.metrics().hits(),
                state.profile().name());
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, DummyState> entry : dummies.entrySet()) {
            Entity entity = plugin.getServer().getEntity(entry.getKey());
            if (!(entity instanceof ArmorStand stand) || !stand.isValid() || stand.isDead()) {
                continue;
            }
            DummyState state = entry.getValue();
            boolean reset = state.metrics().refresh(now);
            if (reset || state.metrics().active(now)) {
                updateHologram(stand, state, now);
            }
        }
    }

    private DummyState ensureTracked(ArmorStand stand) {
        return dummies.computeIfAbsent(
                stand.getUniqueId(),
                ignored -> {
                    stand.addScoreboardTag(TAG_DUMMY);
                    String rawOwner =
                            stand.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
                    UUID owner;
                    try {
                        owner = UUID.fromString(rawOwner == null ? "" : rawOwner);
                    } catch (IllegalArgumentException ex) {
                        owner = new UUID(0L, 0L);
                    }
                    String rawProfile =
                            stand.getPersistentDataContainer()
                                    .getOrDefault(
                                            profileKey,
                                            PersistentDataType.STRING,
                                            DummyProfile.NORMAL.id());
                    DummyProfile profile = DummyProfile.fromId(rawProfile);
                    applyProfileTags(stand, profile);
                    boolean studio = stand.getScoreboardTags().contains(TAG_STUDIO_DUMMY);
                    return new DummyState(owner, profile, new TrainingDummyMetrics(), studio);
                });
    }

    private int countOwnerDummies(UUID ownerId) {
        int count = 0;
        for (Iterator<Map.Entry<UUID, DummyState>> it = dummies.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, DummyState> entry = it.next();
            Entity entity = plugin.getServer().getEntity(entry.getKey());
            if (entity != null && (!entity.isValid() || entity.isDead())) {
                it.remove();
                continue;
            }
            // Unloaded dummies (entity == null) still count toward the per-player cap.
            if (!entry.getValue().studio() && entry.getValue().ownerId().equals(ownerId)) {
                count++;
            }
        }
        return count;
    }

    private int countInventoryDummies(Player player) {
        int count = 0;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (isDummyItem(stack)) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    private static boolean isOwnerOrAdmin(Player player, UUID ownerId) {
        return player.getUniqueId().equals(ownerId) || player.hasPermission("fugu.combat.admin");
    }

    private static void applyProfileTags(ArmorStand stand, DummyProfile profile) {
        stand.addScoreboardTag(TAG_DUMMY);
        stand.removeScoreboardTag("fugu_elite");
        stand.removeScoreboardTag("fugu_elite_leader");
        stand.removeScoreboardTag("fugu_hunt_boss");
        if (profile == DummyProfile.ELITE) {
            stand.addScoreboardTag("fugu_elite");
        } else if (profile == DummyProfile.BOSS) {
            stand.addScoreboardTag("fugu_elite");
            stand.addScoreboardTag("fugu_elite_leader");
            stand.addScoreboardTag("fugu_hunt_boss");
        }
    }

    private static void updateHologram(ArmorStand stand, DummyState state, long now) {
        TrainingDummyMetrics m = state.metrics();
        String label = state.studio() ? "スタジオ" : "かかし";
        if (!m.active(now)) {
            stand.customName(
                    Component.text(
                            "[" + label + ": " + state.profile().display() + "] 殴って計測",
                            state.studio() ? NamedTextColor.AQUA : NamedTextColor.YELLOW));
            return;
        }
        String text =
                String.format(
                        Locale.ROOT,
                        "[" + label + ":%s] DPS %.1f | 計 %.0f | 最大 %.1f (%d打)",
                        state.profile().display(),
                        m.dps5s(now),
                        m.total(),
                        m.maxHit(),
                        m.hits());
        if (m.reactions() > 0) {
            text += String.format(Locale.ROOT, " | 反応 %d", m.reactions());
        }
        stand.customName(Component.text(text, NamedTextColor.GOLD));
    }

    private static Player resolvePlayer(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Player shooter) {
            return shooter;
        }
        return null;
    }

    static boolean shouldSnapshotDummyItem(ItemStack stack) {
        if (stack == null || CombatEnchantGuard.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        if (CombatEnchantGuard.hasProtectedExternalState(stack)) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && meta.hasLore()) {
            List<Component> lore = meta.lore();
            if (lore != null) {
                for (Component entry : lore) {
                    if (entry != null
                            && !EnchantBridgeContract.LORE_INSERTION_COMBAT_DUMMY.equals(
                                    entry.insertion())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private byte[] serializeSnapshotIfNeeded(ItemStack stack) {
        if (!shouldSnapshotDummyItem(stack)) {
            return null;
        }
        try {
            ItemStack one = stack.clone();
            one.setAmount(1);
            return one.serializeAsBytes();
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger()
                        .warning("Failed to serialize training dummy snapshot: " + ex.getMessage());
            }
            return null;
        }
    }

    ItemStack restoreDummyItem(byte[] snapshot) {
        if (snapshot != null && snapshot.length > 0) {
            try {
                ItemStack restored = ItemStack.deserializeBytes(snapshot);
                if (restored != null && !CombatEnchantGuard.isAir(restored.getType())) {
                    restored.setAmount(1);
                    return restored;
                }
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger()
                            .warning("Failed to deserialize training dummy snapshot: " + ex.getMessage());
                }
            }
        }
        return createDummyItem();
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color)
                .decoration(TextDecoration.ITALIC, false)
                .insertion(EnchantBridgeContract.LORE_INSERTION_COMBAT_DUMMY);
    }

    private static final class DummyState {
        private final UUID ownerId;
        private DummyProfile profile;
        private final TrainingDummyMetrics metrics;
        private final boolean studio;

        private DummyState(
                UUID ownerId, DummyProfile profile, TrainingDummyMetrics metrics, boolean studio) {
            this.ownerId = ownerId;
            this.profile = profile;
            this.metrics = metrics;
            this.studio = studio;
        }

        boolean studio() {
            return studio;
        }

        UUID ownerId() {
            return ownerId;
        }

        DummyProfile profile() {
            return profile;
        }

        void profile(DummyProfile profile) {
            this.profile = profile;
        }

        TrainingDummyMetrics metrics() {
            return metrics;
        }
    }
}
