package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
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
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.api.trader.TrainingDummyLedgerService;
import dev.fugu.combat.core.WeaponPowerMath;
import dev.fugu.contracts.ids.PlayerId;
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
import org.bukkit.plugin.RegisteredServiceProvider;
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

    private CombatEquipmentProvider equipmentProvider;
    private final java.util.Map<UUID, DummyShopCache> dummyShopCaches = new java.util.concurrent.ConcurrentHashMap<>();

    private static final class DummyShopCache {
        CombatEquipmentProvider.DummyQuoteInfo quote;
        Boolean traderUnlocked;
        long traderUnlockedFetchedAtMs;
        boolean unlockInFlight;
        TrainingDummyLedgerService.PlacedDummySnapshot placed;
        java.util.Set<String> inventoryOrigins = java.util.Set.of();
        // Ownership-union sources 3/4: null means "not yet successfully fetched" (fail-closed).
        java.util.Set<String> mailOrigins;
        java.util.Set<String> inFlightOrigins;
        boolean mailFetchInFlight;
        boolean inFlightFetchInFlight;
        long mailFetchedAtMs;
        long inFlightFetchedAtMs;
        long placedFetchedAtMs;
        long quoteRequestedAtMs;
        long viewEpoch;
        String lastQuoteError = "";
    }

    private static final long DUMMY_SHOP_CACHE_TTL_MS = 5_000L;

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

    /** Wired by {@code FuguCombatPlugin} (B-238 equipment shop supply). */
    public void setEquipmentProvider(CombatEquipmentProvider equipmentProvider) {
        this.equipmentProvider = equipmentProvider;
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
        dummyShopCaches.clear();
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
        // 非メインスレッド（SQLite ライタスレッドの async callback 等）からの直接実行は
        // buildSnapshot 内の Bukkit API が Paper AsyncCatcher で失敗するため、
        // メインスレッドへホップしてから同じ処理を実行する（B-275 実機検証で顕在化）。
        if (plugin != null && plugin.isEnabled() && !isOnMainThread()) {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> pushImmediate(player, notice));
            } catch (RuntimeException | LinkageError ignored) {
                // プラグイン無効化中・スケジューラ拒否時は例外を外へ出さず無視する
            }
            return;
        }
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

    /**
     * メインスレッド判定。テストダブル等で判定が例外を投げる（Server 未設定等）場合は
     * メインスレッド扱いとして従来どおり直接実行へフォールバックする。
     * （{@code JavaPlugin} 自体にスレッド判定は無いため {@code Server.isPrimaryThread()} を使う。）
     */
    private boolean isOnMainThread() {
        try {
            return plugin.getServer().isPrimaryThread();
        } catch (RuntimeException | LinkageError ignored) {
            return true;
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
        dummyShopCaches.remove(event.getPlayer().getUniqueId());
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
        if (action.startsWith("OPEN:")) {
            // Screen-open/display transition: drop the cached trader-unlock verdict so the next
            // snapshot re-resolves it (TTL alone would serve a stale locked/unlocked verdict).
            resetDummyShopUnlockCache(player.getUniqueId());
        }
        switch (action) {
            case "MODE:TOGGLE" -> {
                if (!store.ensureHealthy()) {
                    String msg = "現在戦闘データの保護モード中のため変更できません";
                    ActionBarOutbox.show("FuguCombat", player, Component.text(msg, NamedTextColor.RED));
                    player.sendMessage("§c" + msg);
                    return msg;
                }
                modeService.toggleMode(player);
            }
            case "MODE:COMBAT" -> {
                if (!store.ensureHealthy()) {
                    String msg = "現在戦闘データの保護モード中のため変更できません";
                    ActionBarOutbox.show("FuguCombat", player, Component.text(msg, NamedTextColor.RED));
                    player.sendMessage("§c" + msg);
                    return msg;
                }
                modeService.setMode(player, CombatMode.COMBAT);
            }
            case "MODE:LIFE" -> {
                if (!store.ensureHealthy()) {
                    String msg = "現在戦闘データの保護モード中のため変更できません";
                    ActionBarOutbox.show("FuguCombat", player, Component.text(msg, NamedTextColor.RED));
                    player.sendMessage("§c" + msg);
                    return msg;
                }
                modeService.setMode(player, CombatMode.LIFE);
            }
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
                if (!store.ensureHealthy()) {
                    String msg = "現在戦闘データの保護モード中のため変更できません";
                    player.sendMessage("§c" + msg);
                    return msg;
                }
                int count = statsService.migratePaperSkills(player);
                passives.apply(player);
                String msg = count > 0 ? "紙スキル " + count + "個を仮想倉庫へ取込" : "取り込める紙スキルがありません";
                player.sendMessage("§a" + msg);
                return msg;
            }
            case "AUTO_EQUIP" -> {
                if (!store.ensureHealthy()) {
                    String msg = "現在戦闘データの保護モード中のため変更できません";
                    player.sendMessage("§c" + msg);
                    return msg;
                }
                int count = statsService.autoEquipBest(player);
                passives.apply(player);
                String msg = "最適スキル " + count + "枠を自動装備";
                player.sendMessage("§a" + msg);
                return msg;
            }
            default -> {
                if (action.startsWith("BUY_DUMMY:")) {
                    // B-238: only the strict v2 form reaches the common purchase service.
                    // Legacy GIVE_DUMMY / malformed v2 actions never reach here (0 charge).
                    var parsed = CombatProtocolCodec.parseBuyDummyAction(action);
                    if (parsed.isEmpty()) {
                        return "CONTRACT_VERSION_MISMATCH";
                    }
                    if (equipmentProvider == null) {
                        return "SERVER_CONTRACT_UNSUPPORTED";
                    }
                    var buy = parsed.get();
                    equipmentProvider.confirmDummyPurchase(
                            player,
                            buy.quoteId(),
                            buy.orderOpId(),
                            "companion",
                            buy.expectedPriceMinor(),
                            buy.catalogGeneration(),
                            buy.viewEpoch(),
                            result -> pushImmediate(player, CombatEquipmentProvider.purchaseResultMessage(result)));
                    return "";
                }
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
        ActionBarOutbox.show("FuguCombat", player, Component.text(msg, NamedTextColor.RED));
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
                peers,
                TraderEquipmentService.EQUIPMENT_CONTRACT_VERSION,
                buildDummyShop(player));
    }

    /**
     * Training-dummy shop row supply (B-238 design §6.1). Unlock/placed/quote data is refreshed
     * asynchronously at most every few seconds; rows without a live durable quote carry an empty
     * {@code quoteId} so the client keeps buying disabled.
     */
    private CombatProtocolCodec.DummyShop buildDummyShop(Player player) {
        long priceMinor = config == null ? 0L : config.dummyPriceMinor();
        boolean enabled = config != null && config.dummyPurchaseEnabled() && equipmentProvider != null;
        if (player == null) {
            return new CombatProtocolCodec.DummyShop(
                    enabled,
                    false,
                    CombatEquipmentProvider.STABLE_KEY,
                    "",
                    priceMinor,
                    "",
                    0L,
                    0L,
                    0L,
                    0,
                    CombatEquipmentProvider.MAX_DUMMIES_PER_PLAYER,
                    0,
                    CombatEquipmentProvider.MAX_DUMMIES_PER_PLAYER,
                    false,
                    "SERVER_CONTRACT_UNSUPPORTED",
                    "");
        }
        UUID playerId = player.getUniqueId();
        DummyShopCache cache = dummyShopCaches.computeIfAbsent(playerId, k -> new DummyShopCache());
        refreshDummyShopAsync(player, cache);
        CombatEquipmentProvider.DummyQuoteInfo quote =
                equipmentProvider == null ? null : equipmentProvider.cachedQuoteForPlayer(playerId);
        if (quote != null && quote.isExpiredAt(System.currentTimeMillis())) {
            quote = null;
        }
        cache.quote = quote;
        boolean unlocked = Boolean.TRUE.equals(cache.traderUnlocked);
        // 案A ownedCount = union of all four sources (ledger + live inventory + Core AVAILABLE
        // mail + non-terminal orders), deduplicated by originKey.
        java.util.Set<String> owned = new java.util.LinkedHashSet<>(cache.inventoryOrigins);
        int placedCount = 0;
        if (cache.placed != null) {
            placedCount = cache.placed.activeOriginKeys().size();
            owned.addAll(cache.placed.activeOriginKeys());
        }
        if (cache.mailOrigins != null) {
            owned.addAll(cache.mailOrigins);
        }
        if (cache.inFlightOrigins != null) {
            owned.addAll(cache.inFlightOrigins);
        }
        boolean backfillComplete = cache.placed != null && cache.placed.backfillComplete();
        boolean pendingTransition = cache.placed == null || cache.placed.hasPendingTransition();
        boolean ownershipSourcesComplete =
                cache.placed != null && cache.mailOrigins != null && cache.inFlightOrigins != null;
        boolean limitReached = owned.size() + 1 > CombatEquipmentProvider.MAX_DUMMIES_PER_PLAYER;
        boolean eligible =
                enabled
                        && unlocked
                        && quote != null
                        && ownershipSourcesComplete
                        && backfillComplete
                        && !pendingTransition
                        && !limitReached;
        String reason;
        if (eligible) {
            reason = "";
        } else if (!enabled) {
            reason = "PURCHASES_DISABLED";
        } else if (!unlocked) {
            reason = "TRADER_LOCKED";
        } else if (limitReached || !backfillComplete || pendingTransition || !ownershipSourcesComplete) {
            reason = "INELIGIBLE_OWNERSHIP_LIMIT";
        } else {
            reason = "QUOTE_REQUIRED_OR_EXPIRED";
        }
        return new CombatProtocolCodec.DummyShop(
                enabled,
                unlocked,
                CombatEquipmentProvider.STABLE_KEY,
                "",
                quote == null ? priceMinor : quote.priceMinor(),
                quote == null ? "" : quote.quoteId(),
                quote == null ? 0L : quote.catalogGeneration(),
                quote == null ? 0L : quote.providerRegEpoch(),
                quote == null ? cache.viewEpoch : quote.viewEpoch(),
                placedCount,
                CombatEquipmentProvider.MAX_DUMMIES_PER_PLAYER,
                owned.size(),
                CombatEquipmentProvider.MAX_DUMMIES_PER_PLAYER,
                eligible,
                reason,
                "");
    }

    /** Drops the cached trader-unlock verdict (screen OPEN / display transition). */
    private void resetDummyShopUnlockCache(UUID playerId) {
        DummyShopCache cache = dummyShopCaches.get(playerId);
        if (cache != null) {
            cache.traderUnlocked = null;
            cache.traderUnlockedFetchedAtMs = 0L;
        }
    }

    /**
     * Refreshes ownership-union sources 3 (Core {@code AVAILABLE} mail) and 4 (non-terminal
     * orders) through the equipment provider, throttled to the same 5s TTL as the ledger source.
     * A failed fetch clears the cached set to {@code null} so eligibility stays fail-closed until
     * a later refresh succeeds.
     */
    private void refreshDummyOwnershipSourcesAsync(Player player, DummyShopCache cache, long now) {
        if (equipmentProvider == null || player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!cache.mailFetchInFlight && now - cache.mailFetchedAtMs > DUMMY_SHOP_CACHE_TTL_MS) {
            cache.mailFetchedAtMs = now;
            cache.mailFetchInFlight = true;
            try {
                equipmentProvider
                        .fetchAvailableMailDummyOriginsAsync(playerId)
                        .whenComplete(
                                (origins, err) -> {
                                    cache.mailFetchInFlight = false;
                                    cache.mailOrigins =
                                            err == null && origins != null
                                                    ? java.util.Set.copyOf(origins)
                                                    : null;
                                });
            } catch (RuntimeException ex) {
                cache.mailFetchInFlight = false;
                cache.mailOrigins = null;
            }
        }
        if (!cache.inFlightFetchInFlight && now - cache.inFlightFetchedAtMs > DUMMY_SHOP_CACHE_TTL_MS) {
            cache.inFlightFetchedAtMs = now;
            cache.inFlightFetchInFlight = true;
            try {
                equipmentProvider
                        .fetchInFlightDummyOriginsAsync(playerId)
                        .whenComplete(
                                (origins, err) -> {
                                    cache.inFlightFetchInFlight = false;
                                    cache.inFlightOrigins =
                                            err == null && origins != null
                                                    ? java.util.Set.copyOf(origins)
                                                    : null;
                                });
            } catch (RuntimeException ex) {
                cache.inFlightFetchInFlight = false;
                cache.inFlightOrigins = null;
            }
        }
    }

    private void refreshDummyShopAsync(Player player, DummyShopCache cache) {
        UUID playerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        boolean unlockStale =
                cache.traderUnlocked == null
                        || (cache.traderUnlockedFetchedAtMs > 0L
                                && now - cache.traderUnlockedFetchedAtMs > DUMMY_SHOP_CACHE_TTL_MS);
        if (unlockStale && !cache.unlockInFlight) {
            TraderStateService stateService = null;
            try {
                RegisteredServiceProvider<TraderStateService> rsp =
                        plugin.getServer().getServicesManager().getRegistration(TraderStateService.class);
                stateService = rsp == null ? null : rsp.getProvider();
            } catch (RuntimeException | LinkageError ignored) {
                stateService = null;
            }
            if (stateService == null) {
                // Service absent: leave the cache null so the next snapshot retries the lookup
                // instead of pinning a permanent locked verdict.
                cache.traderUnlocked = null;
            } else {
                cache.unlockInFlight = true;
                try {
                    var future =
                            stateService.isUnlockedAsync(new PlayerId(playerId.toString()), "weapons");
                    if (future == null) {
                        cache.unlockInFlight = false;
                        cache.traderUnlocked = null;
                    } else {
                        future.whenComplete(
                                (unlocked, err) -> {
                                    cache.unlockInFlight = false;
                                    if (err == null && unlocked != null) {
                                        cache.traderUnlocked = unlocked;
                                        cache.traderUnlockedFetchedAtMs = System.currentTimeMillis();
                                    } else {
                                        // Fetch failure: stay null and retry on the next snapshot.
                                        cache.traderUnlocked = null;
                                        cache.traderUnlockedFetchedAtMs = 0L;
                                    }
                                    if (Boolean.TRUE.equals(cache.traderUnlocked) && player.isOnline()) {
                                        pushImmediate(player, "");
                                    }
                                });
                    }
                } catch (RuntimeException ex) {
                    cache.unlockInFlight = false;
                    cache.traderUnlocked = null;
                }
            }
        }
        refreshDummyOwnershipSourcesAsync(player, cache, now);
        if (now - cache.placedFetchedAtMs > 5_000L) {
            cache.placedFetchedAtMs = now;
            cache.inventoryOrigins = dummyService == null ? java.util.Set.of() : dummyService.scanInventoryDummyOrigins(player);
            TrainingDummyPlacementStore store =
                    dummyService == null ? null : dummyService.placementStore();
            if (store != null) {
                store.inspectPlacedDummyOriginsAsync(playerId)
                        .whenComplete(
                                (snapshot, err) -> {
                                    if (err == null && snapshot != null) {
                                        cache.placed = snapshot;
                                    }
                                });
            }
        }
        boolean quoteLive =
                cache.quote != null && !cache.quote.isExpiredAt(now);
        if (!quoteLive
                && equipmentProvider != null
                && Boolean.TRUE.equals(cache.traderUnlocked)
                && config != null
                && config.dummyPurchaseEnabled()
                && now - cache.quoteRequestedAtMs > 30_000L) {
            cache.quoteRequestedAtMs = now;
            cache.viewEpoch++;
            final long requestViewEpoch = cache.viewEpoch;
            equipmentProvider.requestDummyQuote(
                    player,
                    "companion",
                    requestViewEpoch,
                    info -> pushImmediate(player, ""),
                    error -> cache.lastQuoteError = error);
        }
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
