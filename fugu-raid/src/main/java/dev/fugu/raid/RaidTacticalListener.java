package dev.fugu.raid;

import dev.fugu.raid.RaidGimmickService.BlockPos;
import dev.fugu.raid.actionbar.RaidActionBarCompat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Handles in-raid right-click activation of all 5 tactical utilities ({@code medkit},
 * {@code extract_flare}, {@code smoke_bomb}, {@code sonar_compass}, {@code revive_syringe}).
 */
public final class RaidTacticalListener implements Listener {
    public static final long MEDKIT_COOLDOWN_NANOS = 5_000_000_000L;
    public static final double MEDKIT_HEAL_AMOUNT = 8.0;
    public static final long SMOKE_BOMB_COOLDOWN_NANOS = 15_000_000_000L;
    public static final long SMOKE_STEALTH_DURATION_NANOS = 8_000_000_000L;
    public static final double SMOKE_CLEAR_RADIUS = 12.0;
    public static final long SONAR_COOLDOWN_NANOS = 3_000_000_000L;
    public static final double SYRINGE_REVIVE_RADIUS = 4.0;
    public static final double SYRINGE_REVIVE_RADIUS_SQUARED =
            SYRINGE_REVIVE_RADIUS * SYRINGE_REVIVE_RADIUS;
    private static final long INTERACT_DEBOUNCE_NANOS = 50_000_000L;

    private final RaidWorldService worldService;
    private final RaidRunService runService;
    private final RaidGimmickService gimmickService;
    private final RaidDownedService downedService;
    private final LongSupplier nanoClock;
    private final Map<UUID, Long> medkitCooldownUntilNanos = new ConcurrentHashMap<>();
    private final Map<UUID, Long> smokeCooldownUntilNanos = new ConcurrentHashMap<>();
    private final Map<UUID, Long> smokeStealthUntilNanos = new ConcurrentHashMap<>();
    private final Map<UUID, Long> sonarCooldownUntilNanos = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMainHandFireNanos = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastEntityInteractNanos = new ConcurrentHashMap<>();

    private volatile RaidMobService mobService;
    private volatile RaidBossService bossService;
    private volatile RaidEncounterService encounterService;

    public RaidTacticalListener(
            RaidWorldService worldService,
            RaidRunService runService,
            RaidGimmickService gimmickService,
            RaidDownedService downedService) {
        this(worldService, runService, gimmickService, downedService, System::nanoTime);
    }

    RaidTacticalListener(
            RaidWorldService worldService,
            RaidRunService runService,
            RaidGimmickService gimmickService,
            RaidDownedService downedService,
            LongSupplier nanoClock) {
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
        this.gimmickService = Objects.requireNonNull(gimmickService, "gimmickService");
        this.downedService = downedService;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    public void bindCombatServices(
            RaidMobService mobService,
            RaidBossService bossService,
            RaidEncounterService encounterService) {
        this.mobService = mobService;
        this.bossService = bossService;
        this.encounterService = encounterService;
    }

    public void clearCooldowns() {
        medkitCooldownUntilNanos.clear();
        smokeCooldownUntilNanos.clear();
        smokeStealthUntilNanos.clear();
        sonarCooldownUntilNanos.clear();
        lastMainHandFireNanos.clear();
        lastEntityInteractNanos.clear();
    }

    private boolean isWithinWindow(Map<UUID, Long> map, UUID playerId, long now) {
        Long prev = map.get(playerId);
        return prev != null && now >= prev && (now - prev) < INTERACT_DEBOUNCE_NANOS;
    }

    public void clearPlayerStealth(UUID playerId) {
        if (playerId != null) {
            smokeStealthUntilNanos.remove(playerId);
        }
    }

    public boolean isSmokeStealthed(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Long until = smokeStealthUntilNanos.get(playerId);
        if (until == null) {
            return false;
        }
        if (nanoClock.getAsLong() >= until) {
            smokeStealthUntilNanos.remove(playerId, until);
            return false;
        }
        return true;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        if (RaidEncounterService.isOwnedPeddler(event.getRightClicked())) {
            return;
        }
        Player player = event.getPlayer();
        EquipmentSlot hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            return;
        }
        PlayerInventory inv = player.getInventory();
        if (hand == EquipmentSlot.OFF_HAND
                && inv != null
                && RaidTacticalItems.isTacticalItem(inv.getItemInMainHand())) {
            return;
        }
        ItemStack liveSlot =
                inv != null
                        ? (hand == EquipmentSlot.OFF_HAND
                                ? inv.getItemInOffHand()
                                : inv.getItemInMainHand())
                        : null;
        if (!RaidTacticalItems.KIND_REVIVE_SYRINGE.equals(RaidTacticalItems.tacticalKind(liveSlot))) {
            return;
        }
        event.setCancelled(true);
        if (downedService != null && downedService.isDowned(player.getUniqueId())) {
            return;
        }
        long now = nanoClock.getAsLong();
        if (hand == EquipmentSlot.OFF_HAND && isWithinWindow(lastMainHandFireNanos, player.getUniqueId(), now)) {
            return;
        }
        if (isWithinWindow(lastEntityInteractNanos, player.getUniqueId(), now)) {
            return;
        }
        lastEntityInteractNanos.put(player.getUniqueId(), now);
        if (hand == EquipmentSlot.HAND) {
            lastMainHandFireNanos.put(player.getUniqueId(), now);
        }
        String activeRunId = runService.activeRunId();
        if (!runService.isRunActive()
                || activeRunId == null
                || activeRunId.isBlank()
                || !worldService.isInRaid(player)
                || !RaidLootTag.isCurrentRunLoot(liveSlot, activeRunId)) {
            player.sendMessage("§c戦術アイテムは稼働中のレイド内でのみ使用できます。");
            return;
        }
        Player preferredTarget =
                event.getRightClicked() instanceof Player clickedPlayer ? clickedPlayer : null;
        useReviveSyringe(player, hand, preferredTarget);
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        EquipmentSlot hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            return;
        }
        ItemStack item = event.getItem();
        String kind = RaidTacticalItems.tacticalKind(item);
        if (kind == null) {
            return;
        }
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        event.setCancelled(true);

        Player player = event.getPlayer();
        PlayerInventory inv = player.getInventory();
        if (hand == EquipmentSlot.OFF_HAND
                && inv != null
                && RaidTacticalItems.isTacticalItem(inv.getItemInMainHand())) {
            return;
        }
        if (downedService != null && downedService.isDowned(player.getUniqueId())) {
            return;
        }
        long now = nanoClock.getAsLong();
        if (isWithinWindow(lastEntityInteractNanos, player.getUniqueId(), now)) {
            return;
        }
        if (hand == EquipmentSlot.OFF_HAND && isWithinWindow(lastMainHandFireNanos, player.getUniqueId(), now)) {
            return;
        }
        if (hand == EquipmentSlot.HAND) {
            lastMainHandFireNanos.put(player.getUniqueId(), now);
        }
        ItemStack liveSlot =
                inv != null
                        ? (hand == EquipmentSlot.OFF_HAND
                                ? inv.getItemInOffHand()
                                : inv.getItemInMainHand())
                        : item;
        String liveKind = RaidTacticalItems.tacticalKind(liveSlot);
        if (liveKind == null || liveSlot.getAmount() < 1) {
            return;
        }
        String activeRunId = runService.activeRunId();
        if (!runService.isRunActive()
                || activeRunId == null
                || activeRunId.isBlank()
                || !worldService.isInRaid(player)
                || !RaidLootTag.isCurrentRunLoot(liveSlot, activeRunId)) {
            player.sendMessage("§c戦術アイテムは稼働中のレイド内でのみ使用できます。");
            return;
        }

        switch (liveKind) {
            case RaidTacticalItems.KIND_MEDKIT -> useMedkit(player, hand);
            case RaidTacticalItems.KIND_EXTRACT_FLARE -> useExtractFlare(player, hand);
            case RaidTacticalItems.KIND_SMOKE_BOMB -> useSmokeBomb(player, hand);
            case RaidTacticalItems.KIND_SONAR_COMPASS -> useSonarCompass(player, hand);
            case RaidTacticalItems.KIND_REVIVE_SYRINGE -> useReviveSyringe(player, hand, null);
            default -> {}
        }
    }

    private void useMedkit(Player player, EquipmentSlot hand) {
        long now = nanoClock.getAsLong();
        long cdUntil = medkitCooldownUntilNanos.getOrDefault(player.getUniqueId(), 0L);
        if (now < cdUntil) {
            long remSec = Math.max(1L, ((cdUntil - now) + 999_999_999L) / 1_000_000_000L);
            RaidActionBarCompat.show("FuguRaid", player, Component.text("応急回復キット CD: " + remSec + "秒", NamedTextColor.YELLOW));
            return;
        }
        if (!consumeOneFromHand(player, hand, RaidTacticalItems.KIND_MEDKIT)) {
            return;
        }
        medkitCooldownUntilNanos.put(player.getUniqueId(), now + MEDKIT_COOLDOWN_NANOS);
        AttributeInstance maxHpAttr = player.getAttribute(Attribute.MAX_HEALTH);
        double maxHp =
                (maxHpAttr != null && Double.isFinite(maxHpAttr.getValue()) && maxHpAttr.getValue() >= 1.0)
                        ? maxHpAttr.getValue()
                        : 20.0;
        player.setHealth(Math.min(maxHp, Math.max(0.0, player.getHealth()) + MEDKIT_HEAL_AMOUNT));
        try {
            player.removePotionEffect(PotionEffectType.POISON);
            player.removePotionEffect(PotionEffectType.WITHER);
            player.removePotionEffect(PotionEffectType.SLOWNESS);
        } catch (RuntimeException | LinkageError ex) {
            logTacticalFailure(
                    Level.WARNING,
                    "Failed removing potion effects after medkit use for player " + player.getUniqueId(),
                    ex);
        }
        Location loc = player.getLocation();
        if (loc != null && loc.getWorld() != null && Bukkit.getServer() != null) {
            try {
                loc.getWorld().spawnParticle(Particle.HEART, loc.clone().add(0, 1.2, 0), 8, 0.3, 0.3, 0.3, 0.02);
                loc.getWorld().playSound(loc, Sound.ITEM_HONEY_BOTTLE_DRINK, 0.8f, 1.2f);
            } catch (RuntimeException | LinkageError ex) {
                logTacticalFailure(
                        Level.FINE, "Medkit particle/sound failed for player " + player.getUniqueId(), ex);
            }
        }
        RaidActionBarCompat.show("FuguRaid", player, Component.text("応急処置完了！HP +8.0 / 状態異常解除", NamedTextColor.GREEN));
    }

    private void useExtractFlare(Player player, EquipmentSlot hand) {
        if (!gimmickService.hasLockedSecondaryExtract()) {
            player.sendMessage("§e全ての予備脱出は既に開放されています。");
            return;
        }
        if (!consumeOneFromHand(player, hand, RaidTacticalItems.KIND_EXTRACT_FLARE)) {
            return;
        }
        gimmickService.unlockAllSecondaryExtractsByFlare(player);
    }

    private void useSmokeBomb(Player player, EquipmentSlot hand) {
        long now = nanoClock.getAsLong();
        UUID playerId = player.getUniqueId();
        long cdUntil = smokeCooldownUntilNanos.getOrDefault(playerId, 0L);
        if (now < cdUntil) {
            long remSec = Math.max(1L, ((cdUntil - now) + 999_999_999L) / 1_000_000_000L);
            RaidActionBarCompat.show("FuguRaid", player, Component.text("スモークボム CD: " + remSec + "秒", NamedTextColor.YELLOW));
            return;
        }
        if (!consumeOneFromHand(player, hand, RaidTacticalItems.KIND_SMOKE_BOMB)) {
            return;
        }
        smokeCooldownUntilNanos.put(playerId, now + SMOKE_BOMB_COOLDOWN_NANOS);
        smokeStealthUntilNanos.put(playerId, now + SMOKE_STEALTH_DURATION_NANOS);
        runService.markRaidPositiveBuffed(playerId);
        try {
            player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, 160, 0, true, false));
            player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 160, 1, true, true));
        } catch (RuntimeException | LinkageError ex) {
            logTacticalFailure(
                    Level.WARNING,
                    "Failed applying smoke bomb potion effects for player " + playerId,
                    ex);
        }
        Location loc = player.getLocation();
        if (loc != null) {
            if (mobService != null) {
                mobService.clearTargetIfTargeting(playerId, loc, SMOKE_CLEAR_RADIUS);
            }
            if (bossService != null) {
                bossService.clearTargetIfTargeting(playerId, loc, SMOKE_CLEAR_RADIUS);
            }
            if (encounterService != null) {
                encounterService.clearTargetIfTargeting(playerId, loc, SMOKE_CLEAR_RADIUS);
            }
            if (loc.getWorld() != null && Bukkit.getServer() != null) {
                try {
                    loc.getWorld().spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, loc.clone().add(0, 0.8, 0), 28, 1.4, 0.6, 1.4, 0.03);
                    loc.getWorld().playSound(loc, Sound.ENTITY_GENERIC_EXTINGUISH_FIRE, 0.9f, 0.9f);
                } catch (RuntimeException | LinkageError ex) {
                    logTacticalFailure(
                            Level.FINE, "Smoke bomb particle/sound failed for player " + playerId, ex);
                }
            }
        }
        RaidActionBarCompat.show("FuguRaid", player, Component.text("煙幕展開！8秒間 透明化＋移動速度II＆タゲ解除", NamedTextColor.GRAY));
    }

    private void useSonarCompass(Player player, EquipmentSlot hand) {
        long now = nanoClock.getAsLong();
        UUID playerId = player.getUniqueId();
        long cdUntil = sonarCooldownUntilNanos.getOrDefault(playerId, 0L);
        if (now < cdUntil) {
            long remSec = Math.max(1L, ((cdUntil - now) + 999_999_999L) / 1_000_000_000L);
            RaidActionBarCompat.show("FuguRaid", player, Component.text("探知ソナー CD: " + remSec + "秒", NamedTextColor.YELLOW));
            return;
        }
        PlayerInventory inv = player.getInventory();
        if (inv == null) {
            return;
        }
        ItemStack liveSlot =
                hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand();
        if (!RaidTacticalItems.KIND_SONAR_COMPASS.equals(RaidTacticalItems.tacticalKind(liveSlot))
                || liveSlot.getAmount() < 1) {
            return;
        }
        Location origin = player.getLocation();
        World world = origin != null ? origin.getWorld() : null;
        int floor = origin != null ? worldService.floorAtX(origin.getX()) : 0;
        SonarTarget target = findNearestSonarTarget(world, origin, floor);
        if (target == null) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text("同階層に探知可能な目標が見つかりませんでした", NamedTextColor.YELLOW));
            return;
        }

        int uses = RaidTacticalItems.readUses(liveSlot, RaidTacticalItems.SONAR_DEFAULT_USES);
        int remainingUses = Math.max(0, uses - 1);
        if (remainingUses <= 0) {
            if (!consumeOneFromHand(player, hand, RaidTacticalItems.KIND_SONAR_COMPASS)) {
                return;
            }
        } else {
            if (liveSlot.getAmount() > 1) {
                ItemStack spent = liveSlot.clone();
                spent.setAmount(1);
                RaidTacticalItems.updateSonarUses(spent, remainingUses);
                if (!hasStorageCapacityFor(inv, spent)) {
                    RaidActionBarCompat.show("FuguRaid", player,
                            Component.text("インベントリの空き枠が不足しているため使用できません", NamedTextColor.YELLOW));
                    return;
                }
                liveSlot.setAmount(liveSlot.getAmount() - 1);
                if (hand == EquipmentSlot.OFF_HAND) {
                    inv.setItemInOffHand(liveSlot);
                } else {
                    inv.setItemInMainHand(liveSlot);
                }
                Map<Integer, ItemStack> leftover = inv.addItem(spent);
                if (leftover != null && !leftover.isEmpty() && world != null && origin != null) {
                    for (ItemStack extra : leftover.values()) {
                        if (extra != null && !extra.getType().isAir()) {
                            try {
                                world.dropItemNaturally(origin, extra);
                            } catch (RuntimeException | LinkageError ex) {
                                logTacticalFailure(
                                        Level.WARNING,
                                        "Failed dropping sonar leftover item for player "
                                                + player.getName()
                                                + " (type="
                                                + extra.getType()
                                                + ", amount="
                                                + extra.getAmount()
                                                + ")",
                                        ex);
                            }
                        }
                    }
                }
            } else {
                RaidTacticalItems.updateSonarUses(liveSlot, remainingUses);
                if (hand == EquipmentSlot.OFF_HAND) {
                    inv.setItemInOffHand(liveSlot);
                } else {
                    inv.setItemInMainHand(liveSlot);
                }
            }
        }
        sonarCooldownUntilNanos.put(playerId, now + SONAR_COOLDOWN_NANOS);

        double dx = target.loc().getX() - origin.getX();
        double dz = target.loc().getZ() - origin.getZ();
        String dir = bearingLabel(dx, dz);
        long distMeters = Math.max(1L, Math.round(Math.hypot(dx, dz)));
        spawnSonarTrail(world, origin, target.loc());
        if (world != null && Bukkit.getServer() != null) {
            try {
                world.playSound(origin, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.0f, 1.35f);
            } catch (RuntimeException | LinkageError ex) {
                logTacticalFailure(Level.FINE, "Sonar completion sound failed", ex);
            }
        }
        RaidActionBarCompat.show("FuguRaid", player,
                Component.text(
                        "[探知ソナー] " + target.label() + ": " + dir + " " + distMeters + "m (残り" + remainingUses + "回)",
                        NamedTextColor.AQUA));
    }

    private void useReviveSyringe(Player player, EquipmentSlot hand, Player preferredTarget) {
        if (downedService == null) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text("蘇生対象が見つかりません", NamedTextColor.YELLOW));
            return;
        }
        Location rescuerLoc = player.getLocation();
        if (rescuerLoc == null || rescuerLoc.getWorld() == null) {
            return;
        }
        Player chosenDowned = null;
        if (preferredTarget != null
                && !preferredTarget.getUniqueId().equals(player.getUniqueId())
                && downedService.isDowned(preferredTarget.getUniqueId())
                && preferredTarget.isOnline()
                && !preferredTarget.isDead()
                && runService.isActiveParticipant(preferredTarget.getUniqueId())
                && preferredTarget.getLocation() != null
                && rescuerLoc.getWorld().equals(preferredTarget.getLocation().getWorld())
                && preferredTarget.getLocation().distanceSquared(rescuerLoc) <= SYRINGE_REVIVE_RADIUS_SQUARED) {
            chosenDowned = preferredTarget;
        }
        if (chosenDowned == null) {
            double bestDistSq = SYRINGE_REVIVE_RADIUS_SQUARED;
            for (UUID downedId : downedService.downedPlayerIds()) {
                if (downedId == null || downedId.equals(player.getUniqueId())) {
                    continue;
                }
                Player candidate = Bukkit.getServer() != null ? Bukkit.getPlayer(downedId) : null;
                if (candidate == null
                        || !candidate.isOnline()
                        || candidate.isDead()
                        || !runService.isActiveParticipant(downedId)
                        || candidate.getLocation() == null
                        || !rescuerLoc.getWorld().equals(candidate.getLocation().getWorld())) {
                    continue;
                }
                double distSq = candidate.getLocation().distanceSquared(rescuerLoc);
                if (distSq <= bestDistSq) {
                    bestDistSq = distSq;
                    chosenDowned = candidate;
                }
            }
        }
        if (chosenDowned == null) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text("4m以内にダウン中の味方がいません", NamedTextColor.YELLOW));
            return;
        }
        PlayerInventory inv = player.getInventory();
        ItemStack live =
                inv != null
                        ? (hand == EquipmentSlot.OFF_HAND
                                ? inv.getItemInOffHand()
                                : inv.getItemInMainHand())
                        : null;
        if (!RaidTacticalItems.KIND_REVIVE_SYRINGE.equals(RaidTacticalItems.tacticalKind(live))
                || live == null
                || live.getAmount() < 1) {
            return;
        }
        if (!downedService.instantReviveBySyringe(chosenDowned, player)) {
            return;
        }
        consumeOneFromHand(player, hand, RaidTacticalItems.KIND_REVIVE_SYRINGE);
        runService.markRaidPositiveBuffed(chosenDowned.getUniqueId());
    }

    private static boolean hasStorageCapacityFor(PlayerInventory inv, ItemStack candidate) {
        if (inv == null || candidate == null) {
            return false;
        }
        ItemStack[] storage = inv.getStorageContents();
        if (storage == null) {
            return false;
        }
        int maxStack = Math.max(1, candidate.getMaxStackSize());
        for (ItemStack slot : storage) {
            if (slot == null || slot.getType().isAir()) {
                return true;
            }
            if (maxStack > 1 && slot.isSimilar(candidate) && slot.getAmount() < maxStack) {
                return true;
            }
        }
        return false;
    }

    private record SonarTarget(String label, Location loc) {}

    private SonarTarget findNearestSonarTarget(World world, Location origin, int floor) {
        if (world == null || origin == null) {
            return null;
        }
        SonarTarget best = null;
        double bestDistSq = Double.MAX_VALUE;

        RaidEncounterService enc = this.encounterService;
        if (enc != null) {
            for (Location loc : enc.activeEncounterLocationsOnFloor(world, floor)) {
                double d2 = horizontalDistSq(origin, loc);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = new SonarTarget("遭遇イベント", loc);
                }
            }
        }

        RaidBuildPlan plan = worldService.currentBuildPlan();
        if (plan != null) {
            for (RaidChestSpec spec : plan.chests()) {
                if (spec == null || spec.cell() == null || spec.cell().floor() != floor) {
                    continue;
                }
                BlockPos pos = new BlockPos(spec.x(), spec.y(), spec.z());
                if (runService.isChestOpened(pos)) {
                    continue;
                }
                Location loc = new Location(world, spec.x() + 0.5, spec.y() + 0.5, spec.z() + 0.5);
                double d2 = horizontalDistSq(origin, loc);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = new SonarTarget("未開封宝箱", loc);
                }
            }
        }

        if (gimmickService != null) {
            BlockPos bPos = gimmickService.breakerPos();
            if (bPos != null
                    && gimmickService.breakerCell() != null
                    && gimmickService.breakerCell().floor() == floor
                    && !gimmickService.isBreakerActivated(floor)) {
                Location loc = new Location(world, bPos.x() + 0.5, bPos.y() + 0.5, bPos.z() + 0.5);
                double d2 = horizontalDistSq(origin, loc);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = new SonarTarget("ブレーカー", loc);
                }
            }
            BlockPos aPos = gimmickService.altarPos();
            if (aPos != null
                    && gimmickService.altarCell() != null
                    && gimmickService.altarCell().floor() == floor
                    && !gimmickService.isGreedCurseActive()) {
                Location loc = new Location(world, aPos.x() + 0.5, aPos.y() + 0.5, aPos.z() + 0.5);
                double d2 = horizontalDistSq(origin, loc);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = new SonarTarget("呪いの祭壇", loc);
                }
            }
        }

        List<RaidExtractPoint> points = worldService.extractPoints();
        if (points != null) {
            for (RaidExtractPoint pt : points) {
                if (pt == null || pt.floor() != floor) {
                    continue;
                }
                Location loc = new Location(world, pt.x(), pt.y(), pt.z());
                double d2 = horizontalDistSq(origin, loc);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = new SonarTarget(pt.isSecondary() ? "予備脱出" : "本脱出", loc);
                }
            }
        }
        return best;
    }

    private static double horizontalDistSq(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    /**
     * B-230 G7-M40-10: tactical failures must not be swallowed silently. Major paths (potion
     * effects, leftover item drops) log at WARNING; cosmetic particle/sound paths log at FINE.
     * Logging itself is best-effort so headless test doubles without a logger stay safe.
     */
    private static void logTacticalFailure(Level level, String context, Throwable ex) {
        try {
            java.util.logging.Logger logger = Bukkit.getLogger();
            if (logger != null) {
                logger.log(level, context, ex);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Logging unavailable (headless mock); the caller already handled the failure.
        }
    }

    private static void spawnSonarTrail(World world, Location origin, Location target) {
        if (world == null || origin == null || target == null || Bukkit.getServer() == null) {
            return;
        }
        Vector dir = target.toVector().subtract(origin.toVector()).setY(0);
        double len = dir.length();
        if (!Double.isFinite(len) || len < 0.25) {
            return;
        }
        dir.normalize();
        double maxStepDist = Math.min(9.0, len);
        for (int i = 1; i <= 6; i++) {
            double d = (maxStepDist * i) / 6.0;
            Location pt = origin.clone().add(dir.getX() * d, 1.15, dir.getZ() * d);
            try {
                world.spawnParticle(Particle.END_ROD, pt, 2, 0.05, 0.05, 0.05, 0.0);
            } catch (RuntimeException | LinkageError ex) {
                logTacticalFailure(Level.FINE, "Sonar trail particle failed", ex);
            }
        }
    }

    /** Returns 8-way Japanese compass bearing in Minecraft coordinates (+X=East, +Z=South). */
    static String bearingLabel(double dx, double dz) {
        if (Math.hypot(dx, dz) < 0.5) {
            return "足元";
        }
        // Angle where North (-Z) = 0 deg, East (+X) = 90 deg, South (+Z) = 180 deg, West (-X) = 270 deg.
        double deg = Math.toDegrees(Math.atan2(dx, -dz));
        if (deg < 0.0) {
            deg += 360.0;
        }
        int sector = (int) Math.floor((deg + 22.5) / 45.0) % 8;
        return switch (sector) {
            case 0 -> "北";
            case 1 -> "北東";
            case 2 -> "東";
            case 3 -> "南東";
            case 4 -> "南";
            case 5 -> "南西";
            case 6 -> "西";
            default -> "北西";
        };
    }

    private static boolean consumeOneFromHand(
            Player player, EquipmentSlot hand, String expectedKind) {
        PlayerInventory inv = player.getInventory();
        if (inv == null) {
            return false;
        }
        ItemStack target =
                hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand();
        if (!expectedKind.equals(RaidTacticalItems.tacticalKind(target)) || target.getAmount() < 1) {
            return false;
        }
        int amount = target.getAmount();
        if (amount <= 1) {
            if (hand == EquipmentSlot.OFF_HAND) {
                inv.setItemInOffHand(null);
            } else {
                inv.setItemInMainHand(null);
            }
        } else {
            target.setAmount(amount - 1);
            if (hand == EquipmentSlot.OFF_HAND) {
                inv.setItemInOffHand(target);
            } else {
                inv.setItemInMainHand(target);
            }
        }
        return true;
    }
}
