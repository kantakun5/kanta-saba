package dev.fugu.rpg.hunt;

import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.rpg.jobskill.EncounterGate;
import dev.fugu.rpg.jobskill.JobSkillModes;
import dev.fugu.rpg.jobskill.JobSkillType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.bukkit.plugin.java.JavaPlugin;

/** Hunt encounter controller. Participants are the players inside the arena. */
public final class HuntService {
    public static final String PREFIX = "§6[Hunt] §r";

    private final JavaPlugin plugin;
    private final HuntStateStore store;
    private final HuntSpawner spawner;
    private final HuntRewards rewards;
    private final EncounterGate encounterGate;
    private final JobSkillModes jobSkillModes;
    private final org.bukkit.configuration.file.FileConfiguration config;
    private final java.util.logging.Logger logger;
    private final Map<UUID, Stats> stats = new ConcurrentHashMap<>();
    private final Set<UUID> voteYes = ConcurrentHashMap.newKeySet();
    private volatile Active active;
    /** BUG-036 / P-017: encounter held open until every reward is durable on disk. */
    private volatile PendingSettlement settlementPending;
    private final HuntSettlementStore settlementStore;
    private volatile long voteStartedMs;
    private int tickTask = -1;
    private int guardTask = -1;
    private int cagePulse;
    private int outboxFlushTick;
    private BossBar bar;
    private final HuntCage cage = new HuntCage();

    public HuntService(JavaPlugin plugin, EncounterGate encounterGate, JobSkillModes jobSkillModes) {
        this(
                plugin,
                encounterGate,
                jobSkillModes,
                plugin.getDataFolder(),
                plugin.getConfig(),
                plugin.getLogger());
    }

    /**
     * Headless constructor: no {@link JavaPlugin} instance exists outside a Paper server, so the
     * data folder/config/logger are injected instead. Used by the settlement regression tests (and
     * embedding tools); production builds use the plugin constructor above.
     */
    public HuntService(
            EncounterGate encounterGate,
            JobSkillModes jobSkillModes,
            java.io.File dataFolder,
            org.bukkit.configuration.file.FileConfiguration config,
            java.util.logging.Logger logger) {
        this(null, encounterGate, jobSkillModes, dataFolder, config, logger);
    }

    private HuntService(
            JavaPlugin plugin,
            EncounterGate encounterGate,
            JobSkillModes jobSkillModes,
            java.io.File dataFolder,
            org.bukkit.configuration.file.FileConfiguration config,
            java.util.logging.Logger logger) {
        this.plugin = plugin;
        this.encounterGate = encounterGate;
        this.jobSkillModes = jobSkillModes;
        this.config = config;
        this.logger = logger;
        this.store = new HuntStateStore(dataFolder, logger);
        this.spawner = new HuntSpawner(plugin);
        this.rewards =
                new HuntRewards(
                        logger,
                        new CurrencyId(config.getString("hunt.currency-id", "fugu_coin")),
                        config.getInt("hunt.currency-scale", 2),
                        dataFolder);
        this.settlementStore = new HuntSettlementStore(dataFolder, logger);
        // P-017: a crash during settlement must resume from the durable record, not from memory.
        this.settlementPending = restoreSettlement();
        if (settlementPending != null) {
            logger.warning(
                    "hunt pending settlement restored encounter="
                            + settlementPending.encounterId
                            + " rewards="
                            + settlementPending.intents.size());
        }
    }

    public HuntStateStore store() {
        return store;
    }

    public boolean active() {
        return active != null;
    }

    public int minPlayers() {
        return Math.max(1, config.getInt("hunt.min-players", 1));
    }

    public boolean enabled() {
        return config.getBoolean("hunt.enabled", true);
    }

    public boolean isParticipant(UUID playerId) {
        return active != null && encounterGate.isInEncounter(playerId);
    }

    /** Players who are currently inside the arena and eligible to take part. */
    private List<Player> arenaParticipants() {
        List<Player> out = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (guarded(player) && inArena(player.getLocation())) {
                out.add(player);
            }
        }
        return out;
    }

    public double arenaRadius() {
        return config.getDouble("hunt.arena-radius", HuntArena.DEFAULT_RADIUS);
    }

    public double arenaHeight() {
        return config.getDouble("hunt.arena-height", HuntArena.DEFAULT_HEIGHT);
    }

    public Optional<Location> arena() {
        return store.arena();
    }

    public boolean inArena(Location loc) {
        return inArena(loc, 0.0);
    }

    public boolean inArena(Location loc, double extraRadius) {
        Optional<Location> arena = store.arena();
        if (arena.isEmpty() || loc == null) {
            return false;
        }
        return HuntArena.inside(arena.get(), loc, arenaRadius() + extraRadius, arenaHeight());
    }

    /**
     * B-133 P2-03: true only for a guarded encounter participant standing inside the live arena.
     *
     * <p>Used as the ally filter for the enchanter cover ward, so nearby spectators or outsiders
     * never receive it.
     */
    public boolean isActiveParticipantInArena(Player player) {
        if (player == null || !active()) {
            return false;
        }
        return guarded(player)
                && encounterGate.isInEncounter(player.getUniqueId())
                && inArena(player.getLocation());
    }

    public static boolean guarded(Player player) {
        if (player == null) {
            return false;
        }
        GameMode mode = player.getGameMode();
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    public void contain(Player player) {
        if (!active() || player == null || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        if (!encounterGate.isInEncounter(player.getUniqueId())) {
            return;
        }
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()) {
            return;
        }
        if (player.getWorld() == null
                || arena.get().getWorld() == null
                || !player.getWorld().getUID().equals(arena.get().getWorld().getUID())) {
            // BUG-087: Leaving the arena world removes encounter membership so hunt skills cannot be used outside.
            leaveEncounter(player.getUniqueId());
            return;
        }
        Location here = player.getLocation();
        if (HuntArena.inside(arena.get(), here, arenaRadius(), arenaHeight())) {
            return;
        }
        applyContain(player, arena.get(), here);
    }

    /** Removes a player from the active encounter gate and clears bar/HUD (BUG-087). */
    public void leaveEncounter(UUID playerId) {
        if (playerId == null) {
            return;
        }
        encounterGate.remove(playerId);
        Player p = Bukkit.getPlayer(playerId);
        if (p != null && p.isOnline()) {
            if (bar != null) {
                p.hideBossBar(bar);
            }
            HuntHud.clear(p);
        }
    }

    public void containIfOutside(org.bukkit.event.player.PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (!active() || player.getGameMode() == GameMode.SPECTATOR || event.getTo() == null) {
            return;
        }
        if (!encounterGate.isInEncounter(player.getUniqueId())) {
            return;
        }
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()) {
            return;
        }
        Location to = event.getTo();
        if (to.getWorld() == null
                || arena.get().getWorld() == null
                || !to.getWorld().getUID().equals(arena.get().getWorld().getUID())) {
            return;
        }
        if (HuntArena.inside(arena.get(), to, arenaRadius(), arenaHeight())) {
            return;
        }
        Location clamped = HuntArena.clamp(arena.get(), to, arenaRadius(), arenaHeight());
        event.setTo(clamped);
        if (to.getY() >= arena.get().getY() + arenaHeight() - 0.05) {
            Vector v = player.getVelocity();
            player.setVelocity(new Vector(v.getX() * 0.15, Math.min(0.0, v.getY()), v.getZ() * 0.15));
        }
    }

    private void applyContain(Player player, Location arena, Location here) {
        Location clamped = HuntArena.clamp(arena, here, arenaRadius(), arenaHeight());
        player.teleport(clamped);
        Vector v = player.getVelocity();
        if (here.getY() >= arena.getY() + arenaHeight() - 0.05) {
            player.setVelocity(new Vector(v.getX() * 0.15, Math.min(0.0, v.getY()), v.getZ() * 0.15));
        }
    }

    public void stopFlight(Player player) {
        if (!active() || !guarded(player) || !encounterGate.isInEncounter(player.getUniqueId())) {
            return;
        }
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()
                || player.getWorld() == null
                || arena.get().getWorld() == null
                || !player.getWorld().getUID().equals(arena.get().getWorld().getUID())) {
            return;
        }
        if (player.isGliding()) {
            player.setGliding(false);
        }
        if (player.isFlying() || player.getAllowFlight()) {
            player.setFlying(false);
            player.setAllowFlight(false);
        }
    }

    public void quenchHuntMobs() {
        Active enc = active;
        if (enc == null) {
            return;
        }
        quench(Bukkit.getEntity(enc.bossId));
        for (UUID id : enc.addIds) {
            quench(Bukkit.getEntity(id));
        }
    }

    private static void quench(Entity entity) {
        if (entity instanceof LivingEntity living) {
            living.setFireTicks(0);
            living.setVisualFire(false);
        }
    }

    private boolean isActiveHuntEntity(Entity e) {
        Active enc = active;
        if (enc == null || e == null) {
            return false;
        }
        UUID id = e.getUniqueId();
        return enc.bossId.equals(id) || enc.addIds.contains(id);
    }

    /** Pure orphan classification for hunt-tagged entities (BUG-038). */
    public static boolean isOrphanHuntEntity(
            Entity entity, UUID activeBossId, Collection<UUID> activeAddIds) {
        if (entity == null) {
            return false;
        }
        Set<String> tags = entity.getScoreboardTags();
        boolean huntTagged =
                tags.contains(HuntSpawner.BOSS_TAG)
                        || tags.contains(HuntSpawner.ADD_TAG)
                        || tags.contains(HuntSpawner.ENCOUNTER_TAG);
        if (!huntTagged) {
            return false;
        }
        UUID id = entity.getUniqueId();
        if (activeBossId != null && activeBossId.equals(id)) {
            return false;
        }
        return activeAddIds == null || !activeAddIds.contains(id);
    }

    /** Removes persistent hunt bosses/adds not owned by the active encounter (BUG-038). */
    public int purgeOrphanedHuntEntities(Iterable<? extends Entity> entities) {
        if (entities == null) {
            return 0;
        }
        Active enc = active;
        UUID bossId = enc == null ? null : enc.bossId;
        List<UUID> addIds = enc == null ? List.of() : enc.addIds;
        int removed = 0;
        for (Entity entity : entities) {
            if (!isOrphanHuntEntity(entity, bossId, addIds)) {
                continue;
            }
            if (entity.getScoreboardTags().contains(HuntSpawner.BOSS_TAG)) {
                HuntBetterModel.detach(entity.getUniqueId());
            }
            entity.remove();
            removed++;
        }
        return removed;
    }

    public int purgeOrphanedHuntEntitiesInWorlds() {
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            removed += purgeOrphanedHuntEntities(world.getEntities());
        }
        if (removed > 0) {
            logger.info("hunt purged " + removed + " orphaned hunt entities");
        }
        return removed;
    }

    private void clearStrays(Location arena) {
        if (arena == null || arena.getWorld() == null) {
            return;
        }
        double r = arenaRadius() + 2.0;
        double h = arenaHeight() + 2.0;
        for (Entity e : arena.getWorld().getNearbyEntities(arena, r, h, r)) {
            if (e instanceof Player || !(e instanceof LivingEntity) || isActiveHuntEntity(e)) {
                continue;
            }
            if (isHuntEntity(e) && e.getScoreboardTags().contains(HuntSpawner.BOSS_TAG)) {
                HuntBetterModel.detach(e.getUniqueId());
            }
            e.remove();
        }
    }

    public String statusLine() {
        Optional<Location> arena = store.arena();
        String arenaTxt =
                arena.map(l -> l.getWorld().getName() + " " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ())
                        .orElse("未設定（OP が /hunt arena here）");
        String enc =
                !enabled()
                        ? "無効"
                        : settlementPending != null
                                ? "報酬精算中 encounter=" + settlementPending.encounterId
                                : active == null ? "待機中" : "戦闘中 encounter=" + active.id;
        return PREFIX
                + enc
                + "  必要人数="
                + minPlayers()
                + "（アリーナ参加者）  アリーナ="
                + arenaParticipants().size()
                + "人  オンライン="
                + Bukkit.getOnlinePlayers().size()
                + "人  アリーナ="
                + arenaTxt;
    }

    public List<String> menuLore() {
        Optional<Location> arena = store.arena();
        String arenaTxt =
                arena.map(l -> l.getWorld().getName() + " " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ())
                        .orElse("未設定");
        return List.of(
                !enabled()
                        ? "状態: 無効"
                        : settlementPending != null
                                ? "状態: 報酬精算中"
                                : active == null ? "状態: 待機中" : "状態: 戦闘中",
                "必要 " + minPlayers() + "人（アリーナ参加者）",
                "アリーナ参加者 " + arenaParticipants().size() + "人",
                "オンライン " + Bukkit.getOnlinePlayers().size() + "人",
                "アリーナ " + arenaTxt);
    }

    public String setArenaHere(Player player) {
        store.setArena(player.getLocation());
        cage.ensure(player.getLocation(), arenaRadius(), arenaHeight());
        return PREFIX + "アリーナを現在地に設定した";
    }

    public String join(Player player) {
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()) {
            return PREFIX + "§cアリーナ未設定";
        }
        player.teleport(arena.get());
        if (active != null && guarded(player) && inArena(player.getLocation())) {
            encounterGate.add(player.getUniqueId());
            touch(player.getUniqueId(), System.currentTimeMillis());
            return PREFIX + "アリーナへ移動した（参加者）";
        }
        return PREFIX + "アリーナへ移動した";
    }

    public HuntKitKind defaultKit() {
        return HuntKitKind.fromConfig(config);
    }

    /** The kit in the current encounter, or the configured default when idle. */
    public HuntKitKind currentKit() {
        Active current = active;
        return current == null ? defaultKit() : current.kit.kind();
    }

    public String start(String reason) {
        return start(reason, defaultKit());
    }

    public String start(String reason, HuntKitKind kind) {
        if (!enabled()) {
            return PREFIX + "§cHuntは無効";
        }
        if (settlementPending != null) {
            // BUG-036 / P-017: never start a new fight over an unfinished settlement.
            return PREFIX + "§c前回の報酬精算中です（保存回復後に自動終了します）";
        }
        if (active != null) {
            return PREFIX + "§cすでに進行中";
        }
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()) {
            return PREFIX + "§c先に OP が /hunt arena here";
        }
        List<Player> participants = arenaParticipants();
        if (!HuntRules.enoughPlayers(participants.size(), minPlayers())) {
            return PREFIX
                    + "§c人数不足（アリーナ "
                    + participants.size()
                    + "/"
                    + minPlayers()
                    + "）";
        }
        purgeOrphanedHuntEntitiesInWorlds();
        List<ChunkTicket> chunkTickets = acquireArenaChunks(arena.get());
        HuntKitKind kitKind = kind == null ? defaultKit() : kind;
        HuntSpawner.Spawned spawned =
                spawner.spawn(
                        arena.get(),
                        config.getDouble("hunt.boss-health", 400.0),
                        config.getInt("hunt.initial-adds", 4),
                        kitKind);
        String id = UUID.randomUUID().toString().substring(0, 8);
        List<UUID> adds = new ArrayList<>(spawned.addIds());
        HuntBossKit kit =
                new HuntBossKit(
                        plugin,
                        spawner,
                        id,
                        spawned.bossId(),
                        adds,
                        this::isEncounter,
                        kitKind,
                        this::isActiveParticipantInArena);
        active = new Active(id, spawned.bossId(), adds, System.currentTimeMillis(), kit, chunkTickets);
        stats.clear();
        long now = System.currentTimeMillis();
        List<UUID> participantIds = new ArrayList<>();
        for (Player p : participants) {
            participantIds.add(p.getUniqueId());
            touch(p.getUniqueId(), now);
        }
        encounterGate.startMembers(participantIds);
        jobSkillModes.clearHuntSwaps();
        startBar();
        ensureTicker();
        startGuardTicker();
        cagePulse = 0;
        cage.ensure(arena.get(), arenaRadius(), arenaHeight());
        clearStrays(arena.get());
        HuntFx.overture(arena.get());
        HuntFx.cagePulse(arena.get(), arenaRadius(), arenaHeight());
        Bukkit.broadcast(
                Component.text("[Hunt] " + kitKind.displayName() + " が現れた（" + reason + "）", NamedTextColor.GOLD));
        if (kitKind == HuntKitKind.CHOGATH) {
            Bukkit.broadcast(
                    Component.text("[Hunt] 地割れ・棘。横に歩く。職スキルが正解", NamedTextColor.YELLOW));
            Bukkit.broadcast(
                    Component.text("[Hunt] 70%で雄叫び、40%で捕食。採取はレイド技", NamedTextColor.YELLOW));
        } else {
            Bukkit.broadcast(
                    Component.text("[Hunt] のこぎり・回転はさみ。横に歩く。職スキルが正解", NamedTextColor.YELLOW));
            Bukkit.broadcast(
                    Component.text("[Hunt] 70%でビーム、40%でビームからのこ。採取はレイド技", NamedTextColor.YELLOW));
        }
        return PREFIX
                + "開始 encounter="
                + id
                + " kit="
                + kitKind.id()
                + " participants="
                + participants.size()
                + (HuntBetterModel.available() ? " model" : " vanilla");
    }

    public void ensureTicker() {
        if (tickTask >= 0) {
            return;
        }
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L).getTaskId();
    }

    public void ensureStage() {
        store.arena().ifPresent(loc -> cage.ensure(loc, arenaRadius(), arenaHeight()));
    }

    private void startGuardTicker() {
        if (guardTask >= 0) {
            return;
        }
        guardTask = Bukkit.getScheduler().runTaskTimer(plugin, this::guardTick, 1L, 2L).getTaskId();
    }

    private void stopGuardTicker() {
        if (guardTask >= 0) {
            Bukkit.getScheduler().cancelTask(guardTask);
            guardTask = -1;
        }
    }

    private void guardTick() {
        if (active == null) {
            return;
        }
        quenchHuntMobs();
        Optional<Location> arena = store.arena();
        if (arena.isPresent() && (cagePulse++ % 5) == 0) {
            HuntFx.cagePulse(arena.get(), arenaRadius(), arenaHeight());
        }
        containBoss();
        for (UUID id : encounterGate.members()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                contain(p);
                stopFlight(p);
            }
        }
    }

    public String stop(String reason) {
        if (settlementPending != null) {
            // BUG-036 / P-017: an abort must not discard rewards that are still being persisted.
            return PREFIX + "§c報酬の精算中です（保存回復後に自動で終了します）";
        }
        if (active == null) {
            return PREFIX + "進行中のハントはない";
        }
        active.kit.shutdown();
        cleanupMobs();
        clearBar();
        clearHud();
        active = null;
        stats.clear();
        encounterGate.clear();
        ensureStage();
        Bukkit.broadcast(Component.text("[Hunt] 終了（" + reason + "）", NamedTextColor.YELLOW));
        return PREFIX + "停止した";
    }

    public String vote(Player player) {
        if (!enabled()) {
            return PREFIX + "§cHuntは無効";
        }
        if (settlementPending != null) {
            return PREFIX + "§c報酬の精算中です（保存回復後に自動で終了します）";
        }
        if (!guarded(player) || !inArena(player.getLocation())) {
            return PREFIX + "§cアリーナ内で投票してください";
        }
        long now = System.currentTimeMillis();
        long cdUntil = store.voteCooldownUntilMs();
        if (now < cdUntil) {
            long min = Math.max(1L, (cdUntil - now + 59_999L) / 60_000L);
            return PREFIX + "§c投票CD中 あと約" + min + "分";
        }
        if (active != null) {
            return PREFIX + "§c戦闘中は投票できない";
        }
        List<Player> eligible = arenaParticipants();
        Set<UUID> eligibleIds = new HashSet<>();
        for (Player p : eligible) {
            eligibleIds.add(p.getUniqueId());
        }
        voteYes.retainAll(eligibleIds);
        if (eligible.isEmpty()) {
            return PREFIX + "§cアリーナに誰もいない";
        }
        if (voteStartedMs <= 0L) {
            voteStartedMs = now;
            voteYes.clear();
        }
        voteYes.add(player.getUniqueId());
        int online = eligible.size();
        if (HuntRules.majority(voteYes.size(), online)) {
            voteStartedMs = 0L;
            voteYes.clear();
            store.setVoteCooldownUntilMs(now + cooldownMs());
            return start("投票");
        }
        return PREFIX + "投票 " + voteYes.size() + "/" + online + "（過半数で開始）";
    }

    public void onDamage(UUID playerId, UUID victimId, double amount) {
        Active enc = active;
        if (enc == null || amount <= 0) {
            return;
        }
        if (!enc.bossId.equals(victimId) && !enc.addIds.contains(victimId)) {
            return;
        }
        Player p = Bukkit.getPlayer(playerId);
        if (p == null || !guarded(p) || !encounterGate.isInEncounter(playerId) || !inArena(p.getLocation())) {
            return;
        }
        Stats s = touch(playerId, System.currentTimeMillis());
        if (enc.bossId.equals(victimId)) {
            s.damage += amount;
        }
        refreshHud(p);
    }

    public void onMove(Player player) {
        if (active == null || player == null) {
            return;
        }
        if (!guarded(player) || !inArena(player.getLocation())) {
            return;
        }
        encounterGate.add(player.getUniqueId());
        touch(player.getUniqueId(), System.currentTimeMillis());
        refreshHud(player);
    }

    public void onSkill(Player player, JobSkillType skill) {
        if (active == null || !enabled() || player == null) {
            return;
        }
        if (!guarded(player) || !encounterGate.isInEncounter(player.getUniqueId())) {
            return;
        }
        if (!inArena(player.getLocation())) {
            return;
        }
        Stats s = touch(player.getUniqueId(), System.currentTimeMillis());
        s.supportUse += HuntSupportScore.forSkill(skill);
        if (active.kit.answer(player, skill)) {
            s.supportEffective += HuntSupportScore.interruptBonus();
        }
        refreshHud(player);
    }

    public double incomingBossMultiplier() {
        Active enc = active;
        return enc == null ? 1.0d : enc.kit.incomingMultiplier();
    }

    public void onBossDeath(UUID victimId) {
        Active enc = active;
        if (enc == null || !enc.bossId.equals(victimId) || enc.dying) {
            return;
        }
        settleAndFinish("撃破");
    }

    public boolean isDyingBoss(Entity entity) {
        Active enc = active;
        return enc != null && enc.dying && entity != null && enc.bossId.equals(entity.getUniqueId());
    }

    /** Hold a living host in the open and play `death`. False = let vanilla death proceed. */
    public boolean beginDefeat(LivingEntity boss) {
        Active enc = active;
        if (enc == null || boss == null || !enc.bossId.equals(boss.getUniqueId())) {
            return false;
        }
        if (enc.dying) {
            return true;
        }
        if (!enc.kit.kind().hasDefeatClip()) {
            return false;
        }
        enc.dying = true;
        enc.kit.shutdown();
        boss.setAI(false);
        boss.setInvulnerable(true);
        boss.setNoDamageTicks(200);
        if (boss.isValid() && !boss.isDead() && boss.getHealth() < 1.0) {
            boss.setHealth(1.0);
        }
        String id = enc.id;
        HuntKitKind kind = enc.kit.kind();
        Bukkit.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Active still = active;
                            if (still == null || !still.dying || !still.id.equals(id) || !boss.isValid()) {
                                return;
                            }
                            pullToArenaFloor(boss);
                            HuntBetterModel.stop(boss, "idle");
                            HuntBetterModel.stop(boss, "walk");
                            HuntCues.DEFEAT.play(plugin, boss, kind.defeatTicks());
                            logger.info("hunt death clip " + kind.id());
                        });
        Bukkit.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            Active still = active;
                            if (still != null && still.dying && still.id.equals(id)) {
                                settleAndFinish("撃破");
                            }
                        },
                        kind.defeatTicks());
        return true;
    }

    private void pullToArenaFloor(LivingEntity boss) {
        if (boss == null || !boss.isValid()) {
            return;
        }
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()) {
            return;
        }
        Location dest = arena.get().clone();
        dest.setYaw(boss.getLocation().getYaw());
        dest.setPitch(0f);
        dest.setY(arena.get().getY() + 0.1);
        HuntBetterModel.snap(boss);
        boss.teleport(dest);
        HuntBetterModel.resync(boss);
    }

    private void containBoss() {
        Active enc = active;
        if (enc == null || enc.dying) {
            return;
        }
        Entity entity = Bukkit.getEntity(enc.bossId);
        if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
            return;
        }
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()) {
            return;
        }
        Location here = living.getLocation();
        Location clamped = HuntArena.clampBoss(arena.get(), here, arenaRadius(), arenaHeight());
        double dx = here.getX() - clamped.getX();
        double dz = here.getZ() - clamped.getZ();
        if (dx * dx + dz * dz < 0.04 && Math.abs(here.getY() - clamped.getY()) < 0.2) {
            return;
        }
        HuntBetterModel.snap(living);
        living.teleport(clamped);
        HuntBetterModel.resync(living);
    }

    public boolean isHuntEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        return entity.getScoreboardTags().contains(HuntSpawner.BOSS_TAG)
                || entity.getScoreboardTags().contains(HuntSpawner.ADD_TAG)
                || entity.getScoreboardTags().contains(HuntSpawner.ENCOUNTER_TAG);
    }

    public boolean isHuntBoss(Entity entity) {
        return entity != null && entity.getScoreboardTags().contains(HuntSpawner.BOSS_TAG);
    }

    void debug(String message) {
        HuntDebug.line(plugin, message);
    }

    /** Pure boss death predicate: unloaded/null entity is NEVER treated as defeated (BUG-037). */
    public static boolean isBossConfirmedDead(Entity boss) {
        return boss instanceof LivingEntity living && living.isDead();
    }

    public int flushPendingRewards() {
        return rewards.flushPending();
    }

    private void tick() {
        long now = System.currentTimeMillis();
        if ((outboxFlushTick++ % 10) == 0) {
            rewards.flushPending();
        }
        expireVote(now);
        if (settlementPending != null) {
            // BUG-036 / P-017: keep the encounter open until every reward is durable.
            retryPendingSettlement();
            return;
        }
        Active enc = active;
        if (enc == null) {
            return;
        }
        if (enc.dying) {
            Entity dyingBoss = Bukkit.getEntity(enc.bossId);
            if (dyingBoss instanceof LivingEntity living) {
                updateBar(living, enc.kit.phase());
            }
            refreshHudAll();
            return;
        }
        if (now - enc.startedAtMs > timeoutMs()) {
            stop("時間切れ");
            return;
        }
        Entity boss = Bukkit.getEntity(enc.bossId);
        if (boss == null) {
            // BUG-037: Null boss (e.g. chunk unload / external purge) must NEVER pay defeat rewards.
            stop("ボス消失のため中断（無報酬）");
            return;
        }
        if (isBossConfirmedDead(boss)) {
            settleAndFinish("撃破");
            return;
        }
        if (!(boss instanceof LivingEntity living)) {
            stop("ボス異常終了（無報酬）");
            return;
        }
        enc.kit.tick(living, now);
        updateBar(living, enc.kit.phase());
        refreshHudAll();
    }

    private void refreshHudAll() {
        for (UUID id : encounterGate.members()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                refreshHud(p);
            }
        }
    }

    private void refreshHud(Player player) {
        Active enc = active;
        if (enc == null || player == null || !encounterGate.isInEncounter(player.getUniqueId())) {
            return;
        }
        Stats s = stats.get(player.getUniqueId());
        if (s == null) {
            return;
        }
        HuntHud.status(player, s.supportScore(), s.damage, enc.kit.hudHint());
    }

    public boolean isEncounter(String encounterId) {
        Active enc = active;
        return enc != null && enc.id.equals(encounterId);
    }

    private void expireVote(long now) {
        if (voteStartedMs <= 0L) {
            return;
        }
        long window = config.getLong("hunt.vote-timeout-seconds", 90) * 1000L;
        if (now - voteStartedMs < window) {
            return;
        }
        store.setVoteCooldownUntilMs(now + cooldownMs());
        voteStartedMs = 0L;
        voteYes.clear();
        Bukkit.broadcast(Component.text("[Hunt] 投票は過半数に届かず終了（CD消費）", NamedTextColor.YELLOW));
    }

    private void settleAndFinish(String reason) {
        Active enc = active;
        if (settlementPending == null && enc == null) {
            return;
        }
        if (settlementPending == null) {
            settlementPending = buildPendingSettlement(enc);
            logger
                    .info(
                            "hunt settlement pending encounter="
                                    + settlementPending.encounterId
                                    + " rewards="
                                    + settlementPending.intents.size());
        }
        PendingSettlement pending = settlementPending;
        if (!ensureSettlementDurable(pending)) {
            // P-017: never move money before the decided legs are on disk.
            debug(
                    "hunt settlement record not saved encounter="
                            + pending.encounterId
                            + " outbox="
                            + rewards.outboxSize());
            return;
        }
        if (!attemptSettlement(pending)) {
            // BUG-036 / P-017: never clear the encounter while a reward is only in memory.
            debug(
                    "hunt settlement not durable encounter="
                            + pending.encounterId
                            + " outbox="
                            + rewards.outboxSize());
            return;
        }
        completeEncounter(pending, reason);
    }

    /**
     * Ticker entry point: re-attempts the pending settlement and finishes the encounter once every
     * reward is settled (Core OK) or durable in the outbox (BUG-036 / P-017). Also usable from
     * operational commands; returns true when nothing is pending or it just completed.
     */
    public boolean retryPendingSettlement() {
        PendingSettlement pending = settlementPending;
        if (pending == null) {
            return true;
        }
        if (!ensureSettlementDurable(pending)) {
            return false;
        }
        // Kick the outbox write first so a recovered disk is persisted even before re-granting.
        rewards.retryOutbox();
        if (!attemptSettlement(pending)) {
            return false;
        }
        completeEncounter(pending, "精算完了");
        return true;
    }

    /** True while an encounter (or its restart record) waits for reward persistence (BUG-036). */
    public boolean settlementPending() {
        return settlementPending != null;
    }

    /** Persists the decided settlement before any irreversible grant (P-017). */
    private boolean ensureSettlementDurable(PendingSettlement pending) {
        if (pending.durable) {
            return true;
        }
        if (!settlementStore.save(snapshotOf(pending))) {
            logger.warning(
                    "hunt settlement record not saved encounter="
                            + pending.encounterId
                            + " (holding rewards until the disk recovers)");
            return false;
        }
        pending.durable = true;
        return true;
    }

    private HuntSettlementStore.Snapshot snapshotOf(PendingSettlement pending) {
        List<HuntSettlementStore.Intent> intents = new ArrayList<>(pending.intents.size());
        for (RewardIntent intent : pending.intents) {
            intents.add(
                    new HuntSettlementStore.Intent(
                            intent.playerId(),
                            intent.playerName(),
                            intent.coins(),
                            intent.ticket().name(),
                            intent.damageMvp(),
                            intent.supportMvp()));
        }
        List<HuntSettlementStore.NonParticipant> nonParticipants =
                new ArrayList<>(pending.nonParticipants.size());
        for (NonParticipant np : pending.nonParticipants) {
            nonParticipants.add(
                    new HuntSettlementStore.NonParticipant(np.playerId(), np.playerName()));
        }
        return new HuntSettlementStore.Snapshot(
                pending.encounterId,
                List.copyOf(intents),
                List.copyOf(nonParticipants),
                Set.copyOf(pending.settledLegs),
                Set.copyOf(pending.notified));
    }

    /** Rebuilds an unfinished settlement from disk after a crash/restart (P-017). */
    private PendingSettlement restoreSettlement() {
        HuntSettlementStore.Snapshot snapshot;
        try {
            snapshot = settlementStore.load();
        } catch (RuntimeException ex) {
            logger.warning("hunt settlement restore failed: " + ex.getMessage());
            return null;
        }
        if (snapshot == null) {
            return null;
        }
        List<RewardIntent> intents = new ArrayList<>(snapshot.intents().size());
        for (HuntSettlementStore.Intent intent : snapshot.intents()) {
            intents.add(
                    new RewardIntent(
                            intent.playerId(),
                            intent.playerName(),
                            intent.coins(),
                            ticketOf(intent.ticket()),
                            intent.damageMvp(),
                            intent.supportMvp()));
        }
        List<NonParticipant> nonParticipants = new ArrayList<>(snapshot.nonParticipants().size());
        for (HuntSettlementStore.NonParticipant np : snapshot.nonParticipants()) {
            nonParticipants.add(new NonParticipant(np.playerId(), np.playerName()));
        }
        PendingSettlement restored =
                new PendingSettlement(snapshot.encounterId(), intents, nonParticipants);
        restored.settledLegs.addAll(snapshot.settledLegs());
        restored.notified.addAll(snapshot.notified());
        // The record already exists on disk, so the first retry may grant immediately.
        restored.durable = true;
        return restored;
    }

    private static HuntTicketTable.Ticket ticketOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return HuntTicketTable.Ticket.NONE;
        }
        try {
            return HuntTicketTable.Ticket.valueOf(raw.trim());
        } catch (IllegalArgumentException ex) {
            return HuntTicketTable.Ticket.NONE;
        }
    }

    private PendingSettlement buildPendingSettlement(Active enc) {
        long now = System.currentTimeMillis();
        List<HuntSettlement.Participant> parts = new ArrayList<>();
        for (Map.Entry<UUID, Stats> e : stats.entrySet()) {
            Stats s = e.getValue();
            parts.add(
                    new HuntSettlement.Participant(
                            e.getKey(),
                            s.damage,
                            s.supportUse,
                            s.supportEffective,
                            s.lastActivityMs,
                            Math.max(0L, now - s.firstSeenMs)));
        }
        HuntSettlement.Result result = HuntSettlement.settle(parts, now, afkMs());
        int minCoins = config.getInt("hunt.coin-min", 80);
        int maxCoins = config.getInt("hunt.coin-max", 150);
        List<RewardIntent> intents = new ArrayList<>();
        for (UUID id : result.eligible()) {
            // The roll is decided once and kept for every retry, so a retry can never re-roll.
            HuntTicketTable.Roll roll = HuntTicketTable.roll(minCoins, maxCoins);
            boolean damageMvp = result.damageMvp().filter(id::equals).isPresent();
            boolean supportMvp = result.supportMvp().filter(id::equals).isPresent();
            intents.add(
                    new RewardIntent(
                            id, playerName(id), roll.coins(), roll.ticket(), damageMvp, supportMvp));
        }
        List<NonParticipant> nonParticipants = new ArrayList<>();
        for (UUID id : stats.keySet()) {
            if (!result.eligible().contains(id)) {
                nonParticipants.add(new NonParticipant(id, playerName(id)));
            }
        }
        return new PendingSettlement(enc.id, intents, nonParticipants);
    }

    private static String playerName(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        String name = player == null ? null : player.getName();
        return name == null ? "" : name;
    }

    /**
     * Leg-level idempotent settlement: every leg key that is already final is skipped, so a retry
     * re-evaluates only the missing legs and never re-pays a settled one (P-017).
     */
    private boolean attemptSettlement(PendingSettlement pending) {
        boolean allSettled = true;
        for (RewardIntent intent : pending.intents) {
            boolean ok;
            try {
                ok = settleIntent(pending, intent);
            } catch (RuntimeException ex) {
                logger
                        .warning(
                                "hunt reward grant threw encounter="
                                        + pending.encounterId
                                        + " player="
                                        + intent.playerId()
                                        + ": "
                                        + ex.getMessage());
                ok = false;
            }
            if (!ok) {
                allSettled = false;
            }
        }
        return allSettled;
    }

    private boolean settleIntent(PendingSettlement pending, RewardIntent intent) {
        String baseKey = HuntRewards.baseIdempotencyKey(pending.encounterId, intent.playerId());
        if (!pending.settledLegs.contains(baseKey)) {
            HuntRewards.Grant base =
                    rewards.grantBase(
                            intent.playerId(),
                            pending.encounterId,
                            intent.coins(),
                            intent.ticket());
            notifyOnce(pending, intent.playerId(), "base", "報酬: " + base.message());
            if (!base.settled()) {
                return false;
            }
            markLegSettled(pending, baseKey);
        }
        if (intent.damageMvp()) {
            String key = HuntRewards.mvpIdempotencyKey(pending.encounterId, intent.playerId(), "damage");
            if (!pending.settledLegs.contains(key)) {
                HuntRewards.Grant extra =
                        rewards.grantMvpExtra(
                                intent.playerId(),
                                pending.encounterId,
                                "damage",
                                intent.ticket().bump());
                notifyOnce(
                        pending,
                        intent.playerId(),
                        "mvp-damage",
                        "ダメージMVP追加: " + extra.message());
                if (!extra.settled()) {
                    return false;
                }
                markLegSettled(pending, key);
            }
        }
        if (intent.supportMvp()) {
            String key =
                    HuntRewards.mvpIdempotencyKey(pending.encounterId, intent.playerId(), "support");
            if (!pending.settledLegs.contains(key)) {
                HuntRewards.Grant extra =
                        rewards.grantMvpExtra(
                                intent.playerId(),
                                pending.encounterId,
                                "support",
                                intent.ticket().bump());
                notifyOnce(
                        pending,
                        intent.playerId(),
                        "mvp-support",
                        "支援MVP追加: " + extra.message());
                if (!extra.settled()) {
                    return false;
                }
                markLegSettled(pending, key);
            }
        }
        return true;
    }

    /** Records one final leg and persists it (a failed write is safe: the key replays). */
    private void markLegSettled(PendingSettlement pending, String legKey) {
        pending.settledLegs.add(legKey);
        if (!settlementStore.save(snapshotOf(pending))) {
            logger.warning(
                    "hunt settlement progress not persisted encounter="
                            + pending.encounterId
                            + " leg="
                            + legKey
                            + " (idempotent replay is safe)");
        }
    }

    private void notifyOnce(PendingSettlement pending, UUID playerId, String slot, String text) {
        if (!pending.notified.add(playerId + ":" + slot)) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            player.sendMessage(PREFIX + text);
        }
    }

    private void completeEncounter(PendingSettlement pending, String reason) {
        for (NonParticipant np : pending.nonParticipants) {
            notifyOnce(pending, np.playerId(), "ineligible", "今回は報酬資格なし（AFKまたは貢献不足）");
        }
        // P-017: the durable record may only be deleted after every reward is final or queued.
        if (!settlementStore.clear()) {
            logger.warning(
                    "hunt settlement record not cleared encounter="
                            + pending.encounterId
                            + " (retrying before closing the encounter)");
            return;
        }
        Active enc = active;
        if (enc != null) {
            enc.kit.shutdown();
            cleanupMobs();
            clearBar();
            clearHud();
        }
        active = null;
        stats.clear();
        encounterGate.clear();
        settlementPending = null;
        ensureStage();
        logger
                .info(
                        "hunt encounter closed encounter="
                                + pending.encounterId
                                + " settled="
                                + pending.settledLegs.size()
                                + " legs="
                                + pending.intents.size()
                                + " players");
        Bukkit.broadcast(
                Component.text("[Hunt] 撃破！報酬は郵便 /fugu claim（" + reason + "）", NamedTextColor.GOLD));
    }

    private Stats touch(UUID playerId, long now) {
        return stats.compute(
                playerId,
                (id, cur) -> {
                    if (cur == null) {
                        return new Stats(now, now);
                    }
                    cur.lastActivityMs = now;
                    return cur;
                });
    }

    private void clearHud() {
        HuntHud.clearAll();
        for (UUID id : encounterGate.members()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                HuntHud.clear(p);
            }
        }
    }

    private void startBar() {
        clearBar();
        String name = active == null ? "ハント" : active.kit.kind().displayName();
        bar =
                BossBar.bossBar(
                        Component.text(name + " 第1形態", NamedTextColor.DARK_RED),
                        1f,
                        BossBar.Color.RED,
                        BossBar.Overlay.NOTCHED_10);
        for (UUID id : encounterGate.members()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                p.showBossBar(bar);
            }
        }
    }

    private void updateBar(LivingEntity boss, HuntPhase phase) {
        if (bar == null) {
            return;
        }
        double max = Math.max(1.0, boss.getMaxHealth());
        bar.progress((float) Math.max(0.0, Math.min(1.0, boss.getHealth() / max)));
        bar.name(Component.text((active == null ? "ハント" : active.kit.kind().displayName()) + " " + phase.displayJa(), NamedTextColor.DARK_RED));
        for (UUID id : encounterGate.members()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                p.showBossBar(bar);
            }
        }
    }

    private void clearBar() {
        if (bar == null) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.hideBossBar(bar);
        }
        bar = null;
    }

    private List<ChunkTicket> acquireArenaChunks(Location arena) {
        if (arena == null || arena.getWorld() == null) {
            return List.of();
        }
        World world = arena.getWorld();
        double r = arenaRadius() + 16.0;
        int minCx = (int) Math.floor((arena.getX() - r) / 16.0);
        int maxCx = (int) Math.floor((arena.getX() + r) / 16.0);
        int minCz = (int) Math.floor((arena.getZ() - r) / 16.0);
        int maxCz = (int) Math.floor((arena.getZ() + r) / 16.0);
        List<ChunkTicket> out = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (world.addPluginChunkTicket(cx, cz, plugin)) {
                    out.add(new ChunkTicket(world.getUID(), cx, cz));
                }
            }
        }
        return out;
    }

    private void releaseArenaChunks(Active enc) {
        if (enc == null || enc.chunkTickets.isEmpty()) {
            return;
        }
        for (ChunkTicket t : enc.chunkTickets) {
            World w = Bukkit.getWorld(t.worldUid());
            if (w != null) {
                w.removePluginChunkTicket(t.cx(), t.cz(), plugin);
            }
        }
    }

    private void cleanupMobs() {
        stopGuardTicker();
        Active enc = active;
        if (enc != null) {
            spawner.despawn(enc.bossId, enc.addIds);
            releaseArenaChunks(enc);
        }
    }

    public void shutdown() {
        if (tickTask >= 0) {
            Bukkit.getScheduler().cancelTask(tickTask);
            tickTask = -1;
        }
        stopGuardTicker();
        PendingSettlement pending = settlementPending;
        if (pending != null) {
            // Last chance before the process drops the in-memory queue. The durable settlement
            // record is NEVER deleted here: if anything is still unsaved the next boot resumes it.
            boolean settled = ensureSettlementDurable(pending) && attemptSettlement(pending);
            if (settled && settlementStore.clear()) {
                logger.info("hunt shutdown settled encounter=" + pending.encounterId);
            } else {
                // Make sure the latest progress (settled legs / notified) is on disk.
                if (!ensureSettlementDurable(pending) || !settlementStore.save(snapshotOf(pending))) {
                    logger.warning(
                            "hunt shutdown could not persist settlement record encounter="
                                    + pending.encounterId);
                }
                logger.warning(
                        "hunt shutdown with unfinished settlement encounter="
                                + pending.encounterId
                                + " outbox="
                                + rewards.outboxSize()
                                + " (will resume on next start)");
            }
        }
        settlementPending = null;
        if (active != null) {
            active.kit.shutdown();
            cleanupMobs();
            clearBar();
            clearHud();
            active = null;
            stats.clear();
            encounterGate.clear();
        }
    }

    private long afkMs() {
        return config.getLong("hunt.afk-seconds", 60) * 1000L;
    }

    private long timeoutMs() {
        return config.getLong("hunt.timeout-minutes", 20) * 60_000L;
    }

    private long cooldownMs() {
        return config.getLong("hunt.vote-cooldown-hours", 6) * 3_600_000L;
    }

    private record ChunkTicket(UUID worldUid, int cx, int cz) {}

    /** One decided reward; the random roll is captured once so retries cannot re-roll (P-017). */
    private record RewardIntent(
            UUID playerId,
            String playerName,
            int coins,
            HuntTicketTable.Ticket ticket,
            boolean damageMvp,
            boolean supportMvp) {}

    /** A participant with no reward; persisted only for the one-time notice (P-017). */
    private record NonParticipant(UUID playerId, String playerName) {}

    /** Encounter held open until every reward is settled or durably queued (BUG-036 / P-017). */
    private static final class PendingSettlement {
        private final String encounterId;
        private final List<RewardIntent> intents;
        private final List<NonParticipant> nonParticipants;
        /** Idempotency keys of legs already final (Core OK or durable outbox). */
        private final Set<String> settledLegs = ConcurrentHashMap.newKeySet();
        private final Set<String> notified = ConcurrentHashMap.newKeySet();
        /** True once the settlement record is on disk (restored records are already durable). */
        private boolean durable;

        private PendingSettlement(
                String encounterId,
                List<RewardIntent> intents,
                List<NonParticipant> nonParticipants) {
            this.encounterId = encounterId;
            this.intents = List.copyOf(intents);
            this.nonParticipants = List.copyOf(nonParticipants);
        }
    }

    private static final class Active {
        private final String id;
        private final UUID bossId;
        private final List<UUID> addIds;
        private final long startedAtMs;
        private final HuntBossKit kit;
        private final List<ChunkTicket> chunkTickets;
        private boolean dying;

        private Active(
                String id,
                UUID bossId,
                List<UUID> addIds,
                long startedAtMs,
                HuntBossKit kit,
                List<ChunkTicket> chunkTickets) {
            this.id = id;
            this.bossId = bossId;
            this.addIds = addIds;
            this.startedAtMs = startedAtMs;
            this.kit = kit;
            this.chunkTickets = chunkTickets;
        }
    }

    private static final class Stats {
        private final long firstSeenMs;
        private long lastActivityMs;
        private double damage;
        private int supportUse;
        private int supportEffective;

        private Stats(long firstSeenMs, long lastActivityMs) {
            this.firstSeenMs = firstSeenMs;
            this.lastActivityMs = lastActivityMs;
        }

        private int supportScore() {
            return supportUse + supportEffective * 2;
        }
    }
}
