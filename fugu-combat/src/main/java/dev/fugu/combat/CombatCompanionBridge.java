package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.CombatEvolutions;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.RuneEffectAggregator;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

/**
 * Independent Companion plugin-channel bridge for 60fps HUD state (S2C) and keybind input (C2S).
 */
public final class CombatCompanionBridge implements Listener, PluginMessageListener {
    private final JavaPlugin plugin;
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final SoulService souls;
    private final CooldownService cooldowns;
    private final CombatDamageListener damageListener;
    private final PassiveService passives;
    private final CombatModeService modeService;
    private final SkillService skillService;
    private final TrainingDummyService dummyService;
    private final CombatGui gui;
    private final SkillForgeGui forgeGui;
    private final CombatProtocolCodec.C2sRateLimiter rateLimiter = new CombatProtocolCodec.C2sRateLimiter();
    public static final double PEER_SYNC_RADIUS = 48.0;
    public static final double PEER_SYNC_RADIUS_SQUARED = PEER_SYNC_RADIUS * PEER_SYNC_RADIUS;

    private ComboMacroService macroService;
    private CombatTreeService treeService;
    private RuneTreeBridge runeTreeBridge;
    private CombatTargetTracker targetTracker;
    private BukkitTask ticker;
    private long tickCount;

    public CombatCompanionBridge(
            JavaPlugin plugin,
            CombatConfig config,
            PlayerCombatStore store,
            CombatStatsService statsService,
            SoulService souls,
            CooldownService cooldowns,
            CombatDamageListener damageListener,
            PassiveService passives,
            CombatModeService modeService,
            SkillService skillService,
            TrainingDummyService dummyService,
            CombatGui gui,
            SkillForgeGui forgeGui) {
        this.plugin = plugin;
        this.config = config;
        this.store = store;
        this.statsService = statsService;
        this.souls = souls;
        this.cooldowns = cooldowns;
        this.damageListener = damageListener;
        this.passives = passives;
        this.modeService = modeService;
        this.skillService = skillService;
        this.dummyService = dummyService;
        this.gui = gui;
        this.forgeGui = forgeGui;
    }

    public void setMacroService(ComboMacroService macroService) {
        this.macroService = macroService;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setRuneTreeBridge(RuneTreeBridge runeTreeBridge) {
        this.runeTreeBridge = runeTreeBridge;
    }

    public void setTargetTracker(CombatTargetTracker targetTracker) {
        this.targetTracker = targetTracker;
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, CombatProtocolCodec.CHANNEL_STATE_S2C);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, CombatProtocolCodec.CHANNEL_INPUT_C2S, this);
        if (ticker == null) {
            ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 5L, 5L);
        }
    }

    public void stop() {
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, CombatProtocolCodec.CHANNEL_STATE_S2C);
        plugin.getServer()
                .getMessenger()
                .unregisterIncomingPluginChannel(plugin, CombatProtocolCodec.CHANNEL_INPUT_C2S, this);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        for (long delay : new long[] {1L, 40L, 100L}) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (player.isOnline()) {
                                    pushImmediate(player, "");
                                }
                            },
                            delay);
        }
    }

    public void pushImmediate(Player player, String notice) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!player.getListeningPluginChannels().contains(CombatProtocolCodec.CHANNEL_STATE_S2C)) {
            return;
        }
        try {
            byte[] packet = CombatProtocolCodec.encodeStateS2C(buildSnapshot(player, notice));
            player.sendPluginMessage(plugin, CombatProtocolCodec.CHANNEL_STATE_S2C, packet);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("combat_state_s2c send failed: " + ex.getMessage());
        }
    }

    public void pushNearbyPeersImmediate(Player changedPlayer) {
        if (changedPlayer == null || !changedPlayer.isOnline()) {
            return;
        }
        World world = changedPlayer.getWorld();
        Location origin = changedPlayer.getLocation();
        if (world == null || origin == null) {
            return;
        }
        List<Player> players = world.getPlayers();
        if (players == null || players.isEmpty()) {
            return;
        }
        double ox = origin.getX();
        double oy = origin.getY();
        double oz = origin.getZ();
        if (!Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)) {
            return;
        }
        UUID changedId = changedPlayer.getUniqueId();
        for (Player other : players) {
            if (other == null
                    || !other.isOnline()
                    || changedId.equals(other.getUniqueId())
                    || !other.getListeningPluginChannels()
                            .contains(CombatProtocolCodec.CHANNEL_STATE_S2C)) {
                continue;
            }
            Location otherLoc = other.getLocation();
            if (otherLoc == null) {
                continue;
            }
            double dx = otherLoc.getX() - ox;
            double dy = otherLoc.getY() - oy;
            double dz = otherLoc.getZ() - oz;
            if (Double.isFinite(dx)
                    && Double.isFinite(dy)
                    && Double.isFinite(dz)
                    && dx * dx + dy * dy + dz * dz <= PEER_SYNC_RADIUS_SQUARED) {
                pushImmediate(other, "");
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        rateLimiter.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CombatProtocolCodec.CHANNEL_INPUT_C2S.equals(channel) || player == null) {
            return;
        }
        if (!player.hasPermission("fugu.combat.use")) {
            return;
        }
        if (!rateLimiter.allow(player.getUniqueId(), System.currentTimeMillis())) {
            return;
        }
        String action;
        try {
            action = CombatProtocolCodec.decodeInputC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger()
                    .warning("Invalid combat_input_c2s from " + player.getName() + ": " + ex.getMessage());
            return;
        }
        if (!CombatProtocolCodec.isValidAction(action)) {
            return;
        }
        String notice = handleAction(player, action);
        pushImmediate(player, notice);
    }

    private String handleAction(Player player, String action) {
        switch (action) {
            case "MODE:TOGGLE" -> modeService.toggleMode(player);
            case "MODE:COMBAT" -> modeService.setMode(player, CombatMode.COMBAT);
            case "MODE:LIFE" -> modeService.setMode(player, CombatMode.LIFE);
            case "DODGE" -> {
                if (modeService.mode(player) != CombatMode.COMBAT) {
                    return requireCombatModeNotice(player);
                }
                modeService.dodge(player);
            }
            case "HEAVY" -> {
                if (modeService.mode(player) != CombatMode.COMBAT) {
                    return requireCombatModeNotice(player);
                }
                modeService.heavyAttack(player);
            }
            case "MACRO" -> {
                if (modeService.mode(player) != CombatMode.COMBAT) {
                    return requireCombatModeNotice(player);
                }
                if (macroService != null) {
                    macroService.trigger(player);
                }
            }
            case "OPEN:HUB" -> gui.openHub(player);
            case "OPEN:LOADOUT" -> gui.openLoadout(player);
            case "OPEN:FORGE" -> forgeGui.openList(player);
            case "OPEN:PASSIVES" -> {
                if (runeTreeBridge == null || !runeTreeBridge.openTree(player, "combat")) {
                    gui.openPassives(player);
                }
            }
            case "OPEN:CLASS" -> gui.openClass(player);
            case "OPEN:MACRO" -> gui.openMacro(player);
            case "MIGRATE_PAPER" -> {
                int count = statsService.migratePaperSkills(player);
                passives.apply(player);
                String msg = count > 0 ? "紙スキル " + count + "個を仮想倉庫へ取込" : "取り込める紙スキルがありません";
                player.sendMessage("§a" + msg);
                return msg;
            }
            case "AUTO_EQUIP" -> {
                int count = statsService.autoEquipBest(player);
                passives.apply(player);
                String msg = "最適スキル " + count + "枠を自動装備";
                player.sendMessage("§a" + msg);
                return msg;
            }
            case "GIVE_DUMMY" -> {
                if (dummyService.giveDummyItem(player)) {
                    return "訓練かかしを付与";
                }
                return "";
            }
            default -> {
                if (action.startsWith("SKILL:")) {
                    if (modeService.mode(player) != CombatMode.COMBAT) {
                        return requireCombatModeNotice(player);
                    }
                    try {
                        int slot = Integer.parseInt(action.substring("SKILL:".length()));
                        skillService.castFromSlot(player, slot, false);
                    } catch (NumberFormatException ignored) {
                        // ignore invalid slot
                    }
                }
            }
        }
        return "";
    }

    private static String requireCombatModeNotice(Player player) {
        String msg = "戦闘モード（G）に切り替えてください";
        player.sendActionBar(Component.text(msg, NamedTextColor.RED));
        return msg;
    }

    private void tick() {
        tickCount++;
        boolean sendLifeThisTick = (tickCount % 4L) == 0L;
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!player.getListeningPluginChannels().contains(CombatProtocolCodec.CHANNEL_STATE_S2C)) {
                continue;
            }
            CombatMode mode = modeService.mode(player);
            if (mode == CombatMode.COMBAT || modeService.inCombat(player) || sendLifeThisTick) {
                pushImmediate(player, "");
            }
        }
    }

    private CombatProtocolCodec.StateSnapshot buildSnapshot(Player player, String notice) {
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        CombatStats stats = statsService.stats(player);
        UUID playerId = player.getUniqueId();
        int currentSouls = souls.souls(player);
        int soulCap = souls.cap(player);

        CombatJob job = data.job();
        String jobId = job == null ? "" : job.id();
        String jobDisplay = job == null ? "未選択" : job.display();
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        java.util.Set<String> activeJobRunes =
                job == null ? java.util.Set.of() : data.equippedJobRunes(job);
        int effectiveCdPct =
                Math.min(
                        config.globalCooldownCapPercent(),
                        Math.max(
                                0,
                                stats.cooldownPercent(config.globalCooldownCapPercent())
                                        + (passives.has(player, PassiveService.BARRAGE) ? 10 : 0)
                                        + (mods == null ? 0 : mods.cooldownPct())));

        boolean hasPhantom = skillService != null && skillService.hasPhantomCharge(player);
        List<CombatProtocolCodec.SlotState> slots = new ArrayList<>(6);
        for (int slot = 0; slot < 6; slot++) {
            String skillId = data.loadout().get(slot);
            Optional<SkillItem> resolved = statsService.resolveSlot(player, slot);
            Optional<SkillDefinition> defOpt =
                    skillId == null || skillId.isBlank()
                            ? Optional.empty()
                            : CombatSkills.byId(skillId);
            if (defOpt.isEmpty()) {
                slots.add(
                        new CombatProtocolCodec.SlotState(
                                slot, "", "", false, 0, "", "", 0, 0L, 0L, false, false));
                continue;
            }
            SkillDefinition def = defOpt.get();
            SkillItem item = resolved.orElse(null);
            boolean evolved = item != null && item.evolved();
            String name = def.name();
            if (evolved) {
                String evolvedName = CombatEvolutions.name(def.id());
                if (evolvedName != null) {
                    name = evolvedName;
                }
            }
            int effectiveCost = souls.effectiveCost(player, def.soulCost(), stats);
            if (hasPhantom && effectiveCost > 0) {
                effectiveCost = (int) Math.ceil(effectiveCost * 0.5);
            }
            ElementType element = ElementType.forSkill(def.id(), evolved);
            String elementDisplay = element != null ? element.display() : def.element();
            int extraCdMs = RuneEffectAggregator.extraSkillCdMillis(activeJobRunes, def.id());
            long baseCdMs = Math.max(500L, def.cooldownMillis() + Math.max(0, extraCdMs));
            long cdMs = cooldowns.remainingMillis(playerId, def.id());
            long scaledCdMs =
                    CooldownMath.effectiveMillis(
                            baseCdMs,
                            effectiveCdPct,
                            config.globalCooldownCapPercent());
            long fixedReduction =
                    (item == null
                                    ? 0L
                                    : SkillService.tierCooldownReductionMillis(def.id(), item.uniqueTier()))
                            + (extraCdMs < 0 ? -extraCdMs : 0L);
            long cdMaxMs = Math.max(0L, scaledCdMs - fixedReduction);
            boolean ready =
                    item != null
                            && job != null
                            && job.implemented()
                            && def.jobId().equals(job.id())
                            && cdMs <= 0L
                            && souls.canAffordOrBloodMagic(player, effectiveCost);
            slots.add(
                    new CombatProtocolCodec.SlotState(
                            slot,
                            def.id(),
                            name,
                            evolved,
                            item == null ? 0 : item.level(),
                            item == null ? "" : item.rarity().id(),
                            elementDisplay,
                            effectiveCost,
                            cdMs,
                            cdMaxMs,
                            def.ultimate(),
                            ready));
        }

        boolean hasVanguard = passives.has(player, PassiveService.VANGUARD);
        boolean hasSniper = passives.has(player, PassiveService.SNIPER);
        double critChance =
                config.critBasePercent()
                        + stats.critChancePercent()
                        + (passives.has(player, PassiveService.CRIT) ? 6.0 : 0.0)
                        + (mods == null ? 0.0 : mods.critChancePct());
        double critDamage =
                Math.max(
                        0.0,
                        config.critDamageBasePercent()
                                + stats.critDamagePercent()
                                + (hasSniper ? 25.0 : 0.0)
                                + (mods == null ? 0.0 : mods.critDamagePct()));
        int maxHealthPct =
                stats.maxHealthPercent()
                        + (hasVanguard ? 15 : 0)
                        + (mods == null ? 0 : mods.maxHealthPct());
        boolean inCombatMode = data.mode() == CombatMode.COMBAT;
        int moveSpeedPct =
                stats.moveSpeedPercent()
                        + (passives.has(player, PassiveService.AGILITY) ? 8 : 0)
                        + (mods == null ? 0 : (inCombatMode ? mods.moveSpeedPct() : mods.lifeMoveSpeedPct()));
        int damageReductionPct =
                Math.min(
                        80,
                        stats.damageReductionPercent()
                                + (hasVanguard ? 8 : 0)
                                + (mods == null ? 0 : mods.damageReductionPct()));
        int elementDamagePct =
                stats.elementDamagePercent()
                        + (passives.has(player, PassiveService.BERSERK) ? 18 : 0)
                        + (mods == null ? 0 : mods.elementDamagePct());
        double skillRange =
                Math.max(
                        0.0,
                        stats.effectiveSkillRangeBonus()
                                + (hasSniper ? 3.0 : 0.0)
                                + (mods == null ? 0.0 : mods.skillRangeBonus()));
        int castSpeedPct =
                Math.min(
                        50,
                        Math.max(
                                0,
                                stats.castSpeedPercent()
                                        + (passives.has(player, PassiveService.QUICK) ? 8 : 0)
                                        + (mods == null ? 0 : mods.castSpeedPct())));
        int ccResistPct =
                Math.min(
                        75,
                        stats.effectiveCcResistPercent()
                                + (hasVanguard ? 15 : 0)
                                + (mods == null ? 0 : mods.ccResistPct()));
        int passivePoints =
                treeService != null ? treeService.combatPoolAvailableSp(playerId) : data.passivePoints();
        CombatProtocolCodec.StatsSnapshot statsSnapshot =
                new CombatProtocolCodec.StatsSnapshot(
                        stats.damagePercent() + (mods == null ? 0 : mods.damagePct()),
                        stats.skillDamagePercent() + (mods == null ? 0 : mods.skillDamagePct()),
                        critChance,
                        critDamage,
                        effectiveCdPct,
                        maxHealthPct,
                        moveSpeedPct,
                        damageReductionPct,
                        stats.soulDamagePercent(),
                        elementDamagePct,
                        skillRange,
                        castSpeedPct,
                        stats.healingPercent() + (mods == null ? 0 : mods.healingPct()),
                        ccResistPct);

        String weaponIcon = WeaponPowerMath.weaponIconName(player);
        if ("NONE".equals(weaponIcon) && job != null) {
            weaponIcon = job.defaultWeaponIcon();
        }
        CombatProtocolCodec.TargetSnapshot targetSnapshot =
                targetTracker == null
                        ? CombatProtocolCodec.TargetSnapshot.inactive()
                        : targetTracker.resolveSnapshot(player);
        World world = player.getWorld();
        List<CombatProtocolCodec.PeerActorState> peers =
                collectPeers(
                        player,
                        world == null ? List.of() : world.getPlayers(),
                        p -> store.getOrCreate(p).job(),
                        modeService::mode);
        return new CombatProtocolCodec.StateSnapshot(
                CombatProtocolCodec.PROTOCOL_VERSION,
                jobId,
                jobDisplay,
                weaponIcon,
                data.mode().name(),
                currentSouls,
                soulCap,
                damageListener.comboIndex(playerId),
                damageListener.comboRemainMillis(playerId),
                damageListener.comboWindowMs(player),
                data.proofs(),
                passivePoints,
                modeService.dodgeCdMs(playerId),
                modeService.dodgeMaxMs(playerId, stats),
                modeService.justDodgeRemainMs(playerId),
                slots,
                data.storage().size(),
                statsService.countPaperSkills(player),
                statsSnapshot,
                dummyService.snapshotFor(player),
                notice == null ? "" : notice,
                targetSnapshot,
                peers);
    }

    private record PeerCandidate(double distSq, CombatProtocolCodec.PeerActorState state) {}

    static List<CombatProtocolCodec.PeerActorState> collectPeers(
            Player receiver,
            Collection<? extends Player> worldPlayers,
            Function<Player, CombatJob> jobLookup,
            Function<Player, CombatMode> modeLookup) {
        if (receiver == null
                || worldPlayers == null
                || worldPlayers.isEmpty()
                || jobLookup == null
                || modeLookup == null) {
            return List.of();
        }
        Location receiverLoc = receiver.getLocation();
        World receiverWorld = receiver.getWorld();
        if (receiverLoc == null || receiverWorld == null) {
            return List.of();
        }
        double rx = receiverLoc.getX();
        double ry = receiverLoc.getY();
        double rz = receiverLoc.getZ();
        if (!Double.isFinite(rx) || !Double.isFinite(ry) || !Double.isFinite(rz)) {
            return List.of();
        }
        UUID receiverId = receiver.getUniqueId();
        List<PeerCandidate> candidates = new ArrayList<>();
        for (Player other : worldPlayers) {
            if (other == null || !other.isOnline()) {
                continue;
            }
            UUID otherId = other.getUniqueId();
            if (otherId == null || receiverId.equals(otherId)) {
                continue;
            }
            World otherWorld = other.getWorld();
            Location otherLoc = other.getLocation();
            if (otherWorld == null || otherLoc == null || !receiverWorld.equals(otherWorld)) {
                continue;
            }
            CombatJob peerJob = jobLookup.apply(other);
            if (peerJob == null) {
                continue;
            }
            double ox = otherLoc.getX();
            double oy = otherLoc.getY();
            double oz = otherLoc.getZ();
            if (!Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)) {
                continue;
            }
            double dx = ox - rx;
            double dy = oy - ry;
            double dz = oz - rz;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (!Double.isFinite(distSq) || distSq > PEER_SYNC_RADIUS_SQUARED) {
                continue;
            }
            CombatMode peerMode = modeLookup.apply(other);
            String modeName = peerMode == null ? CombatMode.LIFE.name() : peerMode.name();
            candidates.add(
                    new PeerCandidate(
                            distSq,
                            new CombatProtocolCodec.PeerActorState(
                                    otherId.toString(), peerJob.id(), modeName)));
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        candidates.sort(
                Comparator.comparingDouble(PeerCandidate::distSq)
                        .thenComparing(c -> c.state().uuid()));
        int cap = Math.min(candidates.size(), CombatProtocolCodec.MAX_PEERS);
        List<CombatProtocolCodec.PeerActorState> out = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            out.add(candidates.get(i).state());
        }
        return List.copyOf(out);
    }
}
