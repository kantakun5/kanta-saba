package dev.fugu.rpg.hunt;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceRegistry;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.rpg.jobskill.EncounterGate;
import dev.fugu.rpg.jobskill.JobSkillModes;
import dev.fugu.rpg.jobskill.JobSkillType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.random.RandomGenerator;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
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
    private final HuntResidueService residueService;
    private final HuntColosseumService colosseum;
    private final EncounterGate encounterGate;
    private final JobSkillModes jobSkillModes;
    private final Map<UUID, Stats> stats = new ConcurrentHashMap<>();
    private final Map<UUID, HuntKitKind> selectedKits = new ConcurrentHashMap<>();
    private final Set<UUID> voteYes = ConcurrentHashMap.newKeySet();
    private volatile Active active;
    private volatile HuntKitKind lobbyKit;
    private volatile long voteStartedMs;
    private int tickTask = -1;
    private int guardTask = -1;
    private int cagePulse;
    private BossBar bar;
    private final HuntCage cage = new HuntCage();

    public HuntService(JavaPlugin plugin, EncounterGate encounterGate, JobSkillModes jobSkillModes) {
        this.plugin = plugin;
        this.encounterGate = encounterGate;
        this.jobSkillModes = jobSkillModes;
        this.store = new HuntStateStore(plugin.getDataFolder(), plugin.getLogger());
        this.spawner = new HuntSpawner(plugin);
        this.colosseum = new HuntColosseumService(plugin);
        this.rewards =
                new HuntRewards(
                        plugin,
                        plugin.getLogger(),
                        new CurrencyId(plugin.getConfig().getString("hunt.currency-id", "fugu_coin")),
                        plugin.getConfig().getInt("hunt.currency-scale", 2));
        this.residueService = new HuntResidueService(plugin);
    }

    public HuntResidueService residueService() {
        return residueService;
    }

    public HuntColosseumService colosseum() {
        return colosseum;
    }

    public boolean isProtectedColosseum(Location loc) {
        return colosseum.isProtectedLocation(loc);
    }

    public HuntKitKind selectedKit(UUID playerId) {
        if (playerId != null) {
            HuntKitKind picked = selectedKits.get(playerId);
            if (picked != null) {
                return picked;
            }
        }
        HuntKitKind lobby = lobbyKit;
        return lobby != null ? lobby : defaultKit();
    }

    public void selectKit(Player player, HuntKitKind kind) {
        if (kind == null) {
            return;
        }
        lobbyKit = kind;
        if (player != null) {
            selectedKits.put(player.getUniqueId(), kind);
        }
    }

    public HuntStateStore store() {
        return store;
    }

    public boolean active() {
        return active != null;
    }

    public int minPlayers() {
        return Math.max(1, plugin.getConfig().getInt("hunt.min-players", 1));
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("hunt.enabled", true);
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
        return plugin.getConfig().getDouble("hunt.arena-radius", HuntArena.DEFAULT_RADIUS);
    }

    public double arenaHeight() {
        return plugin.getConfig().getDouble("hunt.arena-height", HuntArena.DEFAULT_HEIGHT);
    }

    public Optional<Location> arena() {
        Optional<Location> custom = store.arena();
        if (custom.isPresent()) {
            return custom;
        }
        return colosseum.ensureArenaLocation();
    }

    static boolean shouldPersistAutoColosseum(boolean hasStoredArena) {
        return !hasStoredArena;
    }

    private Optional<Location> resolveArena() {
        Optional<Location> custom = store.arena();
        if (custom.isPresent()) {
            return custom;
        }
        Optional<Location> built = colosseum.ensureArenaLocation();
        if (shouldPersistAutoColosseum(store.hasStoredArena())) {
            built.ifPresent(store::setArena);
        }
        return built;
    }

    public boolean inArena(Location loc) {
        return inArena(loc, 0.0);
    }

    public boolean inArena(Location loc, double extraRadius) {
        if (loc == null) {
            return false;
        }
        Optional<Location> arena = store.arena();
        if (arena.isPresent()) {
            return HuntArena.inside(arena.get(), loc, arenaRadius() + extraRadius, arenaHeight());
        }
        if (colosseum.isColosseumWorld(loc.getWorld())) {
            Location center =
                    new Location(
                            loc.getWorld(),
                            HuntColosseumService.CENTER_X + 0.5d,
                            HuntColosseumService.FLOOR_Y,
                            HuntColosseumService.CENTER_Z + 0.5d);
            return HuntArena.inside(center, loc, arenaRadius() + extraRadius, arenaHeight());
        }
        return false;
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
            return;
        }
        Location here = player.getLocation();
        if (HuntArena.inside(arena.get(), here, arenaRadius(), arenaHeight())) {
            return;
        }
        applyContain(player, arena.get(), here);
    }

    public void containIfOutside(org.bukkit.event.player.PlayerMoveEvent event) {
        Player player = event.getPlayer();
        Location to = event.getTo();
        if (to == null || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        if (colosseum.isColosseumWorld(to.getWorld())) {
            if (HuntColosseumService.shouldRescueFromVoid(to.getY())) {
                Location safe =
                        new Location(
                                to.getWorld(),
                                HuntColosseumService.CENTER_X + 0.5d,
                                HuntColosseumService.FLOOR_Y + 1.0d,
                                HuntColosseumService.CENTER_Z + 0.5d,
                                to.getYaw(),
                                0f);
                player.setFallDistance(0f);
                player.setVelocity(new Vector(0, 0, 0));
                event.setTo(safe);
                return;
            }
            if (guarded(player) && !player.hasPermission("fugu.hunt.admin") && !colosseum.isInsideRim(to)) {
                event.setTo(colosseum.clampInsideRim(to));
                if (to.getY() >= HuntColosseumService.FLOOR_Y + HuntColosseumService.CONTAINMENT_HEIGHT - 0.05) {
                    Vector v = player.getVelocity();
                    player.setVelocity(new Vector(v.getX() * 0.15, Math.min(0.0, v.getY()), v.getZ() * 0.15));
                }
                return;
            }
        }
        if (!active() || !encounterGate.isInEncounter(player.getUniqueId())) {
            return;
        }
        Optional<Location> arena = store.arena();
        if (arena.isEmpty()) {
            return;
        }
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

    public boolean rescueVoidDamage(Player player) {
        if (player == null || !colosseum.isColosseumWorld(player.getWorld())) {
            return false;
        }
        return colosseum.rescueToCenter(player);
    }

    public record VirtualDamageOutcome(boolean handled, boolean lethal, double appliedDamage) {}

    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        Active enc = active;
        if (enc != null && enc.companionBridge != null) {
            enc.companionBridge.sendClearTo(player);
        }
        UUID id = player.getUniqueId();
        selectedKits.remove(id);
        voteYes.remove(id);
        encounterGate.remove(id);
        colosseum.clearReturnLocation(id);
    }

    public void onPlayerJoin(Player player) {
        if (player != null) {
            // B-251: 残滓の保留（満杯/オフライン時）を次回ログイン時に配布する。
            // 失敗してもログイン後処理（コロシアム帰還等）を止めない。
            runResidueHookSafely(
                    () -> residueService.deliverPending(player),
                    ex ->
                            plugin.getLogger()
                                    .log(
                                            Level.WARNING,
                                            "hunt residue pending delivery failed player="
                                                    + player.getUniqueId(),
                                            ex));
        }
        if (player == null || !colosseum.isColosseumWorld(player.getWorld()) || active != null) {
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!player.isOnline()
                                    || !colosseum.isColosseumWorld(player.getWorld())
                                    || active != null) {
                                return;
                            }
                            if (colosseum.returnPlayer(player)) {
                                player.sendMessage(PREFIX + "§eコロシアムに滞在していたため安全な場所へ帰還しました");
                            }
                        });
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

    private void clearStrays(Location arena) {
        if (arena == null || arena.getWorld() == null) {
            return;
        }
        double r = arenaRadius() + 2.0;
        double h = arenaHeight() + 2.0;
        for (Entity e : arena.getWorld().getNearbyEntities(arena, r, h, r)) {
            if (e instanceof Player || !(e instanceof LivingEntity) || isHuntEntity(e)) {
                continue;
            }
            e.remove();
        }
    }

    public String statusLine() {
        Optional<Location> arena = store.arena();
        String arenaTxt =
                arena.map(this::formatArenaLabel)
                        .orElse("専用コロシアム（自動生成）");
        String enc =
                !enabled()
                        ? "無効"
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
                arena.map(this::formatArenaLabel)
                        .orElse("専用コロシアム（自動生成）");
        return List.of(
                !enabled() ? "状態: 無効" : active == null ? "状態: 待機中" : "状態: 戦闘中",
                "必要 " + minPlayers() + "人（アリーナ参加者）",
                "アリーナ参加者 " + arenaParticipants().size() + "人",
                "オンライン " + Bukkit.getOnlinePlayers().size() + "人",
                "アリーナ " + arenaTxt);
    }

    private String formatArenaLabel(Location l) {
        if (l == null || l.getWorld() == null) {
            return "専用コロシアム";
        }
        if (colosseum.isColosseumWorld(l.getWorld())) {
            return "専用コロシアム (" + l.getWorld().getName() + ")";
        }
        return l.getWorld().getName() + " " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ();
    }

    public String setArenaHere(Player player) {
        store.setArena(player.getLocation());
        if (!colosseum.isColosseumWorld(player.getWorld())) {
            cage.ensure(player.getLocation(), arenaRadius(), arenaHeight());
        }
        return PREFIX + "アリーナを現在地に設定した";
    }

    public String setArenaColosseum() {
        Optional<Location> center = colosseum.ensureArenaLocation();
        if (center.isEmpty()) {
            return PREFIX + "§cコロシアムワールドを作成できなかった";
        }
        store.setArena(center.get());
        return PREFIX + "専用コロシアム（" + colosseum.worldName() + "）をアリーナに設定した";
    }

    public String join(Player player) {
        Optional<Location> arena = resolveArena();
        if (arena.isEmpty()) {
            return PREFIX + "§cアリーナを用意できなかった";
        }
        colosseum.rememberReturnLocation(player);
        boolean isColosseum = colosseum.isColosseumWorld(arena.get().getWorld());
        Location dest =
                isColosseum
                        ? colosseum.playerEntryLocation().orElse(arena.get())
                        : arena.get();
        player.teleport(dest);
        String place = isColosseum ? "コロシアム" : "アリーナ";
        if (active != null && guarded(player) && inArena(player.getLocation())) {
            encounterGate.add(player.getUniqueId());
            touch(player.getUniqueId(), System.currentTimeMillis());
            return PREFIX + place + "へ移動した（戦闘参加中 ・ /hunt leave で帰還）";
        }
        return PREFIX + place + "へ移動した（/hunt leave で元の場所へ戻れます）";
    }

    public String leave(Player player) {
        if (player == null) {
            return PREFIX + "§cプレイヤーのみ";
        }
        boolean inColosseum = colosseum.isColosseumWorld(player.getWorld());
        boolean hasReturn = colosseum.hasReturnLocation(player.getUniqueId());
        if (!inColosseum && !hasReturn) {
            return PREFIX + "アリーナの外にいます";
        }
        if (encounterGate.isInEncounter(player.getUniqueId())) {
            encounterGate.remove(player.getUniqueId());
            if (bar != null) {
                player.hideBossBar(bar);
            }
            HuntHud.clear(player);
            Active enc = active;
            if (enc != null && enc.companionBridge != null) {
                enc.companionBridge.sendClearTo(player);
            }
        }
        if (colosseum.returnPlayer(player)) {
            return PREFIX + "元の場所へ帰還した";
        }
        return PREFIX + "§c帰還先が見つからなかった";
    }

    public HuntKitKind defaultKit() {
        return HuntKitKind.fromConfig(plugin.getConfig());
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
        if (active != null) {
            return PREFIX + "§cすでに進行中";
        }
        Optional<Location> arena = resolveArena();
        if (arena.isEmpty()) {
            return PREFIX + "§cアリーナを用意できなかった";
        }
        List<Player> participants = arenaParticipants();
        if (!HuntRules.enoughPlayers(participants.size(), minPlayers())) {
            return PREFIX
                    + "§c人数不足（アリーナ "
                    + participants.size()
                    + "/"
                    + minPlayers()
                    + " ・ /hunt join で入場）";
        }
        HuntKitKind kitKind = kind == null ? defaultKit() : kind;
        double scaledHp = HuntRules.scaledBossHealth(plugin.getConfig(), participants.size(), kitKind);
        int configuredInitialAdds = plugin.getConfig().getInt("hunt.initial-adds", 4);
        HuntSpawner.Spawned spawned =
                spawner.spawn(
                        arena.get(),
                        scaledHp,
                        kitKind.initialAdds(configuredInitialAdds),
                        kitKind);
        String id = newEncounterId();
        List<UUID> adds = new ArrayList<>(spawned.addIds());
        HuntVirtualHealthPool virtualHealth =
                kitKind.usesVirtualHealthPool() ? new HuntVirtualHealthPool(scaledHp) : null;
        AshvaldCompanionBridge companionBridge =
                kitKind.usesCustomCompanionRenderer() ? new AshvaldCompanionBridge(plugin) : null;
        HuntBossKit kit =
                new HuntBossKit(
                        plugin,
                        spawner,
                        id,
                        spawned.bossId(),
                        adds,
                        this::isEncounter,
                        kitKind,
                        this::arena,
                        arenaRadius(),
                        arenaHeight(),
                        virtualHealth,
                        companionBridge,
                        encounterGate::members);
        kit.applyStanceTuning(stanceTuningFromConfig(plugin.getConfig()));
        active = new Active(id, spawned.bossId(), adds, System.currentTimeMillis(), kit, virtualHealth, companionBridge);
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
        if (!colosseum.isColosseumWorld(arena.get().getWorld())) {
            cage.ensure(arena.get(), arenaRadius(), arenaHeight());
        }
        clearStrays(arena.get());
        if (kitKind == HuntKitKind.ASHVALD) {
            HuntFx.ashvaldOverture(arena.get());
            HuntFx.ashvaldCagePulse(arena.get(), arenaRadius(), arenaHeight());
        } else {
            HuntFx.overture(arena.get());
            HuntFx.cagePulse(arena.get(), arenaRadius(), arenaHeight());
        }
        Bukkit.broadcast(
                Component.text(
                        "[Hunt] " + kitKind.displayName() + " が現れた（" + reason + " / HP " + Math.round(scaledHp) + "）",
                        NamedTextColor.GOLD));
        broadcastBossIntro(kitKind);
        return PREFIX
                + "開始 encounter="
                + id
                + " kit="
                + kitKind.id()
                + " hp="
                + Math.round(scaledHp)
                + " participants="
                + participants.size()
                + (kitKind.usesCustomCompanionRenderer()
                        ? " model=companion_3d"
                        : (HuntBetterModel.available() ? " model=" + kitKind.modelId() : " model=vanilla"));
    }

    private static void broadcastBossIntro(HuntKitKind kitKind) {
        switch (kitKind) {
            case CHOGATH -> {
                Bukkit.broadcast(
                        Component.text("[Hunt] 地割れ・棘。横に歩く。職スキルが正解", NamedTextColor.YELLOW));
                Bukkit.broadcast(
                        Component.text("[Hunt] 70%で雄叫び、40%で捕食。採取はレイド技", NamedTextColor.YELLOW));
            }
            case IGNIS_REX -> {
                Bukkit.broadcast(
                        Component.text("[Hunt] 炎竜ブレス掃射・紅蓮尾撃。側面退避と建築の支えが鍵", NamedTextColor.YELLOW));
                Bukkit.broadcast(
                        Component.text("[Hunt] 70%でメテオストンプ、40%でインフェルノノヴァ（緑の安全リングへ！）", NamedTextColor.YELLOW));
            }
            case GLACIES_MECH -> {
                Bukkit.broadcast(
                        Component.text("[Hunt] 氷槍三連射・氷牢拘束。横歩き・採掘中断・醸造解毒が鍵", NamedTextColor.YELLOW));
                Bukkit.broadcast(
                        Component.text("[Hunt] 70%でブリザードリング（内側安全）、40%でアブソリュートゼロ", NamedTextColor.YELLOW));
            }
            case NIKILLUM -> {
                Bukkit.broadcast(
                        Component.text("[Hunt] のこぎり・回転はさみ。横に歩く。職スキルが正解", NamedTextColor.YELLOW));
                Bukkit.broadcast(
                        Component.text("[Hunt] 70%でビーム、40%でビームからのこ。採取はレイド技", NamedTextColor.YELLOW));
            }
            case ASHVALD -> {
                Bukkit.broadcast(
                        Component.text("[Hunt] 灰燼の覇王・アシュヴァルド降臨！溜めディレイ・偽装硬直・時間差落雷を見極めろ", NamedTextColor.GOLD));
                Bukkit.broadcast(
                        Component.text("[Hunt] HP 55%で溶鉄覚醒（第2形態）。急降下→外周リング衝撃波＆処刑三連に備えよ", NamedTextColor.YELLOW));
            }
        }
    }

    public void ensureTicker() {
        if (tickTask >= 0) {
            return;
        }
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L).getTaskId();
    }

    public void ensureStage() {
        HuntGroundAoE.sweepAllLoadedWorlds();
        HuntFx.sweepAllLoadedWorlds();
        if (store.hasStoredArena()) {
            store.arena()
                    .ifPresent(
                            loc -> {
                                if (!colosseum.isColosseumWorld(loc.getWorld())) {
                                    cage.ensure(loc, arenaRadius(), arenaHeight());
                                }
                            });
            return;
        }
        resolveArena();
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
        Active enc = active;
        if (enc == null) {
            return;
        }
        quenchHuntMobs();
        Optional<Location> arena = store.arena();
        if (arena.isPresent() && (cagePulse++ % 5) == 0) {
            if (enc.kit.kind() == HuntKitKind.ASHVALD) {
                HuntFx.ashvaldCagePulse(arena.get(), arenaRadius(), arenaHeight());
            } else {
                HuntFx.cagePulse(arena.get(), arenaRadius(), arenaHeight());
            }
        }
        containBoss();
        if (!enc.dying) {
            // B-275: 体勢ビューを 2 tick 間隔で公開する（崩し/ロック残り時間の供給元）。
            enc.kit.publishStanceView();
        }
        if (enc.companionBridge != null) {
            Entity entity = Bukkit.getEntity(enc.bossId);
            if (entity instanceof LivingEntity living && living.isValid()) {
                enc.kit.syncCompanionState(living, enc.dying, enc.virtualHealth, encounterGate.members(), false);
            }
        }
        for (UUID id : encounterGate.members()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                contain(p);
                stopFlight(p);
            }
        }
    }

    public String stop(String reason) {
        if (active == null) {
            HuntGroundAoE.clearAll();
            HuntFx.clearAll();
            return PREFIX + "進行中のハントはない";
        }
        if (active.companionBridge != null) {
            active.companionBridge.sendClear(encounterGate.members());
        }
        active.kit.shutdown();
        BossStanceRegistry.remove(active.bossId);
        HuntGroundAoE.clearAll();
        HuntFx.clearAll();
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

    /** OP専用デバッグ（{@code /hunt force-move}）: 進行中の Ashvald に指定技を即座に発動させる。 */
    public String forceAshvaldMove(String moveName) {
        Active enc = active;
        if (enc == null || enc.kit == null || enc.kit.kind() != HuntKitKind.ASHVALD) {
            return PREFIX + "§c進行中のAshvald戦闘がないため技を強制発動できない";
        }
        if (moveName == null || moveName.isBlank()) {
            return PREFIX + "§e/hunt force-move <move_name>（例: MOLTEN_JUDGMENT）";
        }
        String normalized =
                moveName.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        HuntAshvaldMove move;
        try {
            move = HuntAshvaldMove.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            return PREFIX + "§c不明な技: " + moveName + "（大文字・アンダースコア表記の技名を指定）";
        }
        Entity bossEntity = Bukkit.getEntity(enc.bossId);
        if (!(bossEntity instanceof LivingEntity boss) || !boss.isValid() || boss.isDead()) {
            return PREFIX + "§cボスが見つからないため技を強制発動できない";
        }
        if (!enc.kit.forceAshvaldMove(boss, move)) {
            return PREFIX + "§c技を強制発動できなかった: " + move.name();
        }
        return PREFIX + "§a技を強制発動した: " + move.name() + "（" + enc.kit.ashvaldPhaseLabel() + "）";
    }

    public String vote(Player player) {
        if (!enabled()) {
            return PREFIX + "§cHuntは無効";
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
            return start("投票", selectedKit(player.getUniqueId()));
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
            try {
                AdventureGuideSignals.markStep(p, AdventureGuideSteps.CH4_HUNT_HIT);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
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

    public boolean isAshvaldStaggered() {
        Active enc = active;
        return enc != null && enc.kit.isAshvaldStaggered();
    }

    /** B-241 just-dodge parry routed to the Ashvald stance tracker. */
    public void onPlayerParriedBoss(Player player, LivingEntity bossDamager) {
        Active enc = active;
        if (enc == null || player == null) {
            return;
        }
        if (bossDamager != null && !enc.bossId.equals(bossDamager.getUniqueId())) {
            return;
        }
        if (enc.kit.kind() == HuntKitKind.ASHVALD) {
            enc.kit.onPlayerJustDodgedAshvald(player);
        } else {
            // B-275: 非 Ashvald は共通体勢へ +12（既存 dedup により 1 回避 1 回）。
            enc.kit.onPlayerJustDodged(player);
        }
    }

    /** B-275 {@code hunt.stance.*} のチューニング（未設定はコア既定）。 */
    static BossStanceTuning stanceTuningFromConfig(org.bukkit.configuration.file.FileConfiguration config) {
        return HuntStanceMath.tuningFromConfig(config);
    }

    /**
     * 非 Ashvald ボスへのヒット蓄積入口（§3.3-3）。{@code HuntListener.onDamage} から
     * {@code onDamage} の後に 1 回だけ呼ばれる。Ashvald は仮想 HP 経路のみ（二重計上防止）。
     */
    public void onBossStanceHit(Player attacker, LivingEntity boss, BossElement element) {
        Active enc = active;
        if (enc == null || attacker == null || boss == null) {
            return;
        }
        if (!enc.bossId.equals(boss.getUniqueId())) {
            return;
        }
        if (enc.kit.kind() == HuntKitKind.ASHVALD) {
            return;
        }
        enc.kit.onBossStanceHit(attacker, boss, element);
    }

    /** カウンターシグナル入口: ソースがアクティブボスと一致したときのみ共通体勢へ +12。 */
    public void onBossCounter(UUID playerId, UUID sourceEntityId) {
        Active enc = active;
        if (enc == null || sourceEntityId == null || !enc.bossId.equals(sourceEntityId)) {
            return;
        }
        if (enc.kit.kind() == HuntKitKind.ASHVALD) {
            return;
        }
        enc.kit.onStanceCounter();
    }

    /** グラキエス氷牢への他プレイヤー攻撃の肩代わり委譲。適用したら true。 */
    public boolean absorbPrisonShellHit(Player attacker, Player target) {
        Active enc = active;
        if (enc == null || attacker == null || target == null) {
            return false;
        }
        return enc.kit.onPrisonShellHit(target.getUniqueId(), attacker.getUniqueId());
    }

    /** グラキエス氷牢への右クリック委譲。適用したら true。 */
    public boolean interactPrisonShell(Player attacker, Player target) {
        Active enc = active;
        if (enc == null || attacker == null || target == null) {
            return false;
        }
        return enc.kit.onPrisonInteractHit(target.getUniqueId(), attacker.getUniqueId());
    }

    /** Applies hit stance damage for a boss hit that was already scaled by {@link #incomingBossMultiplier()}. */
    public void onBossDamagedForStance(Player attacker, LivingEntity boss, double appliedDamage) {
        Active enc = active;
        if (enc == null || attacker == null || boss == null || appliedDamage <= 0.0d) {
            return;
        }
        if (!enc.bossId.equals(boss.getUniqueId())) {
            return;
        }
        enc.kit.onAshvaldDamaged(attacker, appliedDamage);
    }

    public boolean hasVirtualHealthPool(Entity entity) {
        Active enc = active;
        return enc != null
                && enc.virtualHealth != null
                && entity != null
                && enc.bossId.equals(entity.getUniqueId());
    }

    public VirtualDamageOutcome applyVirtualBossDamage(LivingEntity boss, double rawDamage) {
        Active enc = active;
        if (enc == null
                || enc.virtualHealth == null
                || boss == null
                || !enc.bossId.equals(boss.getUniqueId())) {
            return new VirtualDamageOutcome(false, false, 0.0d);
        }
        double applied = enc.virtualHealth.applyDamage(rawDamage);
        AttributeInstance maxAttr = boss.getAttribute(Attribute.MAX_HEALTH);
        double vanillaMax = maxAttr != null ? maxAttr.getValue() : boss.getMaxHealth();
        if (enc.virtualHealth.isDead()) {
            if (boss.isValid() && !boss.isDead()) {
                boss.setHealth(Math.min(1.0d, Math.max(1.0d, vanillaMax)));
            }
            beginDefeat(boss);
            return new VirtualDamageOutcome(true, true, applied);
        }
        if (boss.isValid() && !boss.isDead()) {
            boss.setHealth(enc.virtualHealth.syncedVanillaHealth(vanillaMax));
        }
        if (enc.kit.kind() == HuntKitKind.ASHVALD
                && enc.virtualHealth.ratio() <= HuntAshvaldMove.PHASE2_THRESHOLD) {
            enc.kit.tick(boss, System.currentTimeMillis());
        }
        updateBar(boss, enc.kit.phase());
        if (enc.companionBridge != null) {
            enc.kit.syncCompanionState(boss, false, enc.virtualHealth, encounterGate.members(), false);
        }
        return new VirtualDamageOutcome(true, false, applied);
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
        HuntGroundAoE.clearAll();
        HuntFx.clearAll();
        boss.setAI(false);
        boss.setInvulnerable(true);
        boss.setNoDamageTicks(200);
        if (boss.isValid() && !boss.isDead() && boss.getHealth() < 1.0) {
            boss.setHealth(1.0);
        }
        String id = enc.id;
        HuntKitKind kind = enc.kit.kind();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Active still = active;
                            if (still == null || !still.dying || !still.id.equals(id) || !boss.isValid()) {
                                return;
                            }
                            pullToArenaFloor(boss);
                            if (kind.usesCustomCompanionRenderer()) {
                                still.kit.enterDefeatState(boss, still.virtualHealth, encounterGate.members());
                                plugin.getLogger().info("hunt companion defeat " + kind.id());
                            } else {
                                HuntBetterModel.stop(boss, "idle");
                                HuntBetterModel.stop(boss, "walk");
                                HuntCues.DEFEAT.play(plugin, boss, kind.defeatTicks());
                                plugin.getLogger().info("hunt death clip " + kind.id());
                            }
                        });
        plugin.getServer()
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

    /** B222-D016 用のボス実体判定。未解決＝報酬なし中断、死亡確認済みのみ撃破精算。 */
    enum BossTickAction {
        CONTINUE,
        SETTLE_DEFEAT,
        ABORT_NO_REWARD
    }

    /**
     * 残滓フック（精算時付与・ログイン時配布）を例外から隔離する（P1-2）。
     * フックが {@link Throwable} を投げても呼び出し側へ伝播させず {@code onError} で記録だけを行い、
     * 精算の後始末・ログイン後処理が必ず継続できるようにする。成功時は {@code true}。
     */
    static boolean runResidueHookSafely(Runnable hook, Consumer<Throwable> onError) {
        try {
            hook.run();
            return true;
        } catch (Throwable ex) {
            if (onError != null) {
                try {
                    onError.accept(ex);
                } catch (Throwable ignored) {
                    // 記録側の失敗で本処理を止めない。
                }
            }
            return false;
        }
    }

    /**
     * shutdown の後始末を {@code try/finally} 相当で実行する（P2-3）。
     * 前段（kit.shutdown 等）が例外を投げても {@code flush} を必ず実行し、例外はそのまま伝播させる。
     */
    static void runShutdownWithFlush(Runnable cleanup, Runnable flush) {
        try {
            cleanup.run();
        } finally {
            flush.run();
        }
    }

    /** encounter ID は衝突耐性のためハイフンなし24hexで生成する（P2-5）。 */
    static String newEncounterId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }

    static BossTickAction bossTickAction(boolean bossResolved, boolean bossDead) {
        if (!bossResolved) {
            return BossTickAction.ABORT_NO_REWARD;
        }
        return bossDead ? BossTickAction.SETTLE_DEFEAT : BossTickAction.CONTINUE;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        expireVote(now);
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
        // B222-D016: ボス実体が解決できない（null＝チャンク未ロード/撤去）は討伐扱いにせず
        // 報酬なしで中断する。実体が存在し isDead の場合のみ正当な撃破として精算する。
        LivingEntity living =
                boss instanceof LivingEntity le && le.isValid() ? le : null;
        BossTickAction action = bossTickAction(living != null, living != null && living.isDead());
        if (action == BossTickAction.ABORT_NO_REWARD) {
            stop("消失");
            return;
        }
        if (action == BossTickAction.SETTLE_DEFEAT) {
            settleAndFinish("撃破");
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
        if (!shouldShowLegacyHuntHud(enc.kit.kind())) {
            return;
        }
        Stats s = stats.get(player.getUniqueId());
        if (s == null) {
            return;
        }
        String hint = enc.kit.hudHint();
        if (enc.virtualHealth != null) {
            long cur = Math.round(enc.virtualHealth.currentHealth());
            long max = Math.round(enc.virtualHealth.maxHealth());
            String hpTag = String.format(Locale.ROOT, "HP %,d/%,d", cur, max);
            hint = (hint == null || hint.isBlank()) ? hpTag : hpTag + "  " + hint;
        }
        HuntHud.status(player, s.supportScore(), s.damage, hint);
    }

    public boolean isEncounter(String encounterId) {
        Active enc = active;
        return enc != null && enc.id.equals(encounterId);
    }

    private void expireVote(long now) {
        if (voteStartedMs <= 0L) {
            return;
        }
        long window = plugin.getConfig().getLong("hunt.vote-timeout-seconds", 90) * 1000L;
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
        if (enc == null) {
            return;
        }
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
        boolean coreActive = rewards.isCoreActive();
        int minCoins = plugin.getConfig().getInt("hunt.coin-min", 300);
        int maxCoins = plugin.getConfig().getInt("hunt.coin-max", 500);
        HuntKomaBridge.KomaSettings komaSettings = HuntKomaBridge.KomaSettings.fromConfig(plugin.getConfig());
        boolean komaLaunched = false;
        if (komaSettings.enabled() && !result.eligible().isEmpty() && HuntKomaBridge.isAvailable()) {
            Map<UUID, String> names = new HashMap<>();
            for (UUID id : result.eligible()) {
                Player online = Bukkit.getPlayer(id);
                if (online != null) {
                    names.put(id, online.getName());
                } else {
                    Stats s = stats.get(id);
                    if (s != null && s.lastKnownName != null && !s.lastKnownName.isBlank()) {
                        names.put(id, s.lastKnownName);
                    }
                }
            }
            RandomGenerator rng = ThreadLocalRandom.current();
            HuntKomaLootPlanner.LootPlan plan =
                    HuntKomaLootPlanner.plan(
                            enc.id,
                            enc.kit.kind().id(),
                            enc.kit.kind().displayName(),
                            result.eligible().size(),
                            rng);
            List<HuntKomaLootPlanner.ParticipantPlan> participantPlans =
                    HuntKomaLootPlanner.planParticipants(
                            result.eligible(),
                            names,
                            result.damageMvp(),
                            result.supportMvp(),
                            komaSettings.mvpWeight(),
                            komaSettings.mvpBonusProofs());
            String battleId =
                    HuntKomaBridge.startHuntBattle(
                            enc.id,
                            enc.kit.kind(),
                            komaSettings,
                            participantPlans,
                            plan,
                            rng,
                            plugin.getLogger());
            if (battleId != null && !battleId.isBlank()) {
                komaLaunched = true;
                for (HuntKomaLootPlanner.ParticipantPlan pp : participantPlans) {
                    UUID id = pp.playerId();
                    HuntTicketTable.Roll roll = HuntTicketTable.roll(minCoins, maxCoins);
                    rewards.grantBaseAsync(
                            id,
                            enc.id,
                            roll.coins(),
                            HuntTicketTable.Ticket.NONE,
                            msg -> {
                                Player p = Bukkit.getPlayer(id);
                                if (p != null && p.isOnline()) {
                                    p.sendMessage(PREFIX + "確定報酬: " + msg);
                                }
                            });
                    if (pp.damageMvpProofs() > 0) {
                        if (HuntKomaBridge.grantMvpProofs(id, pp.damageMvpProofs())) {
                            Player p = Bukkit.getPlayer(id);
                            if (p != null && p.isOnline()) {
                                p.sendMessage(PREFIX + "ダメージMVP追加: 狩人の証 +" + pp.damageMvpProofs());
                            }
                        } else {
                            rewards.grantMvpExtraAsync(
                                    id,
                                    enc.id,
                                    "damage",
                                    roll.ticket().bump(),
                                    extra -> {
                                        Player p = Bukkit.getPlayer(id);
                                        if (p != null && p.isOnline()) {
                                            p.sendMessage(PREFIX + "ダメージMVP追加: " + extra);
                                        }
                                    });
                        }
                    }
                    if (pp.supportMvpProofs() > 0) {
                        if (HuntKomaBridge.grantMvpProofs(id, pp.supportMvpProofs())) {
                            Player p = Bukkit.getPlayer(id);
                            if (p != null && p.isOnline()) {
                                p.sendMessage(PREFIX + "支援MVP追加: 狩人の証 +" + pp.supportMvpProofs());
                            }
                        } else {
                            rewards.grantMvpExtraAsync(
                                    id,
                                    enc.id,
                                    "support",
                                    roll.ticket().bump(),
                                    extra -> {
                                        Player p = Bukkit.getPlayer(id);
                                        if (p != null && p.isOnline()) {
                                            p.sendMessage(PREFIX + "支援MVP追加: " + extra);
                                        }
                                    });
                        }
                    }
                }
            }
        }
        if (!komaLaunched) {
            for (UUID id : result.eligible()) {
                HuntTicketTable.Roll roll = HuntTicketTable.roll(minCoins, maxCoins);
                rewards.grantBaseAsync(
                        id,
                        enc.id,
                        roll.coins(),
                        roll.ticket(),
                        msg -> {
                            Player p = Bukkit.getPlayer(id);
                            if (p != null && p.isOnline()) {
                                p.sendMessage(PREFIX + "報酬: " + msg);
                            }
                        });
                if (result.damageMvp().filter(id::equals).isPresent()) {
                    rewards.grantMvpExtraAsync(
                            id,
                            enc.id,
                            "damage",
                            roll.ticket().bump(),
                            extra -> {
                                Player p = Bukkit.getPlayer(id);
                                if (p != null && p.isOnline()) {
                                    p.sendMessage(PREFIX + "ダメージMVP追加: " + extra);
                                }
                            });
                }
                if (result.supportMvp().filter(id::equals).isPresent()) {
                    rewards.grantMvpExtraAsync(
                            id,
                            enc.id,
                            "support",
                            roll.ticket().bump(),
                            extra -> {
                                Player p = Bukkit.getPlayer(id);
                                if (p != null && p.isOnline()) {
                                    p.sendMessage(PREFIX + "支援MVP追加: " + extra);
                                }
                            });
                }
            }
        }
        for (UUID id : stats.keySet()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && !result.eligible().contains(id)) {
                p.sendMessage(PREFIX + "今回は報酬資格なし（AFKまたは貢献不足）");
            }
        }
        if ("撃破".equals(reason) || enc.dying) {
            Entity bossEntity = Bukkit.getEntity(enc.bossId);
            LivingEntity livingBoss = bossEntity instanceof LivingEntity living ? living : null;
            Bukkit.getPluginManager()
                    .callEvent(
                            new HuntBossDefeatedEvent(
                                    enc.id,
                                    enc.bossId,
                                    livingBoss,
                                    enc.kit.kind(),
                                    enc.dying,
                                    result.eligible()));
            for (UUID eligibleId : result.eligible()) {
                Player eligiblePlayer = Bukkit.getPlayer(eligibleId);
                try {
                    if (eligiblePlayer != null && eligiblePlayer.isOnline()) {
                        AdventureGuideSignals.markStep(
                                eligiblePlayer, AdventureGuideSteps.CH7_HUNT_DEFEAT);
                    } else {
                        AdventureGuideSignals.markStep(
                                eligibleId, AdventureGuideSteps.CH7_HUNT_DEFEAT);
                    }
                } catch (Throwable ignored) {
                    // guide is optional; never affect the primary action
                }
            }
            // B-251 Slice 1: 討伐成功時のみハント残滓を付与する（時間切れ・消失中断・leave では呼ばれない）。
            // P1-2: 付与の例外で後始末（activeクリア/BossBar/HUD/ゲート解除/モブ掃除）が止まらないよう隔離する。
            runResidueHookSafely(
                    () ->
                            residueService.grantOnDefeat(
                                    enc.id,
                                    enc.kit.kind().id(),
                                    result.eligible(),
                                    result.damageMvp(),
                                    result.supportMvp()),
                    ex ->
                            plugin.getLogger()
                                    .log(
                                            Level.WARNING,
                                            "hunt residue grant failed encounter="
                                                    + enc.id
                                                    + " (settle continues)",
                                            ex));
        }
        List<UUID> returnCandidates = new ArrayList<>(encounterGate.members());
        for (UUID id : stats.keySet()) {
            if (!returnCandidates.contains(id)) {
                returnCandidates.add(id);
            }
        }
        if (enc.companionBridge != null) {
            enc.companionBridge.sendClear(encounterGate.members());
        }
        enc.kit.shutdown();
        BossStanceRegistry.remove(enc.bossId);
        HuntGroundAoE.clearAll();
        HuntFx.clearAll();
        cleanupMobs();
        clearBar();
        clearHud();
        active = null;
        stats.clear();
        encounterGate.clear();
        ensureStage();
        String broadcastText;
        if (komaLaunched) {
            broadcastText =
                    HuntKomaBridge.formatHuntKomaBroadcast(
                            enc.kit.kind().displayName(),
                            komaSettings.autoOpenDelayTicks(),
                            coreActive);
        } else {
            broadcastText =
                    coreActive
                            ? "[Hunt] 撃破！報酬は郵便 /fugu claim（" + reason + "）"
                            : "[Hunt] 撃破！（" + reason + " / 経済停止中のため報酬付与不可）";
        }
        Bukkit.broadcast(Component.text(broadcastText, NamedTextColor.GOLD));
        scheduleAutoReturn(returnCandidates, komaLaunched, komaSettings.autoOpenDelayTicks());
    }

    private void scheduleAutoReturn(List<UUID> playerIds, boolean komaLaunched, int autoOpenDelayTicks) {
        if (playerIds == null
                || playerIds.isEmpty()
                || !plugin.getConfig().getBoolean("hunt.colosseum-auto-return", true)) {
            return;
        }
        Set<UUID> pending = ConcurrentHashMap.newKeySet();
        for (UUID id : playerIds) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline() && colosseum.isColosseumWorld(p.getWorld())) {
                pending.add(id);
                p.sendMessage(PREFIX + "§a報酬確認後に元の場所へ自動帰還します（今すぐ戻る: /hunt leave）");
            }
        }
        if (pending.isEmpty()) {
            return;
        }
        long initialDelay = komaLaunched ? Math.max(120L, autoOpenDelayTicks + 80L) : 100L;
        int[] attempts = {0};
        int[] taskId = {-1};
        taskId[0] =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    if (active != null || pending.isEmpty() || attempts[0]++ > 30) {
                                        if (taskId[0] >= 0) {
                                            Bukkit.getScheduler().cancelTask(taskId[0]);
                                        }
                                        return;
                                    }
                                    for (UUID id : new ArrayList<>(pending)) {
                                        Player p = Bukkit.getPlayer(id);
                                        if (p == null || !p.isOnline() || !colosseum.isColosseumWorld(p.getWorld())) {
                                            pending.remove(id);
                                            continue;
                                        }
                                        org.bukkit.event.inventory.InventoryType topType =
                                                p.getOpenInventory().getTopInventory().getType();
                                        boolean menuOpen =
                                                topType != org.bukkit.event.inventory.InventoryType.CRAFTING
                                                        && topType != org.bukkit.event.inventory.InventoryType.PLAYER;
                                        if (menuOpen && attempts[0] < 30) {
                                            continue;
                                        }
                                        pending.remove(id);
                                        if (colosseum.returnPlayer(p)) {
                                            p.sendMessage(PREFIX + "元の場所へ自動帰還しました");
                                        }
                                    }
                                    if (pending.isEmpty() && taskId[0] >= 0) {
                                        Bukkit.getScheduler().cancelTask(taskId[0]);
                                    }
                                },
                                initialDelay,
                                40L)
                        .getTaskId();
    }

    private Stats touch(UUID playerId, long now) {
        Player online = Bukkit.getPlayer(playerId);
        String knownName = online == null ? null : online.getName();
        return stats.compute(
                playerId,
                (id, cur) -> {
                    Stats target = cur == null ? new Stats(now, now) : cur;
                    target.lastActivityMs = now;
                    if (knownName != null && !knownName.isBlank()) {
                        target.lastKnownName = knownName;
                    }
                    return target;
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

    static boolean shouldShowVanillaBossBar(HuntKitKind kind) {
        return kind == null || !kind.usesCustomCompanionRenderer();
    }

    static boolean shouldShowLegacyHuntHud(HuntKitKind kind) {
        return kind == null || !kind.usesCustomCompanionRenderer();
    }

    private void startBar() {
        clearBar();
        if (active != null && !shouldShowLegacyHuntHud(active.kit.kind())) {
            clearHud();
        }
        if (active != null && !shouldShowVanillaBossBar(active.kit.kind())) {
            return;
        }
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
        Active enc = active;
        if (bar == null || (enc != null && !shouldShowVanillaBossBar(enc.kit.kind()))) {
            return;
        }
        String baseName = enc == null ? "ハント" : enc.kit.kind().displayName();
        if (enc != null && enc.virtualHealth != null) {
            bar.progress((float) enc.virtualHealth.ratio());
            long cur = Math.round(enc.virtualHealth.currentHealth());
            long max = Math.round(enc.virtualHealth.maxHealth());
            String phaseLabel = enc.kit.ashvaldPhaseLabel();
            bar.name(
                    Component.text(
                            String.format(Locale.ROOT, "%s %s [%,d / %,d]", baseName, phaseLabel, cur, max),
                            NamedTextColor.DARK_RED));
        } else {
            double max = Math.max(1.0, boss.getMaxHealth());
            bar.progress((float) Math.max(0.0, Math.min(1.0, boss.getHealth() / max)));
            bar.name(Component.text(baseName + " " + phase.displayJa(), NamedTextColor.DARK_RED));
        }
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

    private void cleanupMobs() {
        stopGuardTicker();
        Active enc = active;
        if (enc != null) {
            spawner.despawn(enc.bossId, enc.addIds);
        }
    }

    public void shutdown() {
        // P2-3: 前段の後始末が例外を投げても残滓ストアのflushを必ず実行する（順序は従来どおり）。
        runShutdownWithFlush(
                () -> {
                    if (tickTask >= 0) {
                        Bukkit.getScheduler().cancelTask(tickTask);
                        tickTask = -1;
                    }
                    stopGuardTicker();
                    if (active != null) {
                        if (active.companionBridge != null) {
                            active.companionBridge.sendClear(encounterGate.members());
                        }
                        active.kit.shutdown();
                        BossStanceRegistry.remove(active.bossId);
                        cleanupMobs();
                        clearBar();
                        clearHud();
                        active = null;
                        encounterGate.clear();
                    }
                    HuntGroundAoE.clearAll();
                    HuntFx.clearAll();
                    HuntGroundAoE.sweepAllLoadedWorlds();
                    HuntFx.sweepAllLoadedWorlds();
                },
                () -> residueService.flush());
    }

    private long afkMs() {
        return plugin.getConfig().getLong("hunt.afk-seconds", 60) * 1000L;
    }

    private long timeoutMs() {
        return plugin.getConfig().getLong("hunt.timeout-minutes", 20) * 60_000L;
    }

    private long cooldownMs() {
        return plugin.getConfig().getLong("hunt.vote-cooldown-hours", 6) * 3_600_000L;
    }

    private static final class Active {
        private final String id;
        private final UUID bossId;
        private final List<UUID> addIds;
        private final long startedAtMs;
        private final HuntBossKit kit;
        private final HuntVirtualHealthPool virtualHealth;
        private final AshvaldCompanionBridge companionBridge;
        private boolean dying;

        private Active(
                String id,
                UUID bossId,
                List<UUID> addIds,
                long startedAtMs,
                HuntBossKit kit,
                HuntVirtualHealthPool virtualHealth,
                AshvaldCompanionBridge companionBridge) {
            this.id = id;
            this.bossId = bossId;
            this.addIds = addIds;
            this.startedAtMs = startedAtMs;
            this.kit = kit;
            this.virtualHealth = virtualHealth;
            this.companionBridge = companionBridge;
        }
    }

    private static final class Stats {
        private final long firstSeenMs;
        private long lastActivityMs;
        private String lastKnownName;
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

    public record HuntMapSnapshot(
            String huntId,
            String bossName,
            String worldName,
            double x,
            double y,
            double z,
            double radius,
            int participantCount,
            long startedAtMs,
            long expiresAtMs,
            boolean colosseumMode) {}

    public Optional<HuntMapSnapshot> mapSnapshot() {
        Active enc = active;
        if (enc == null) {
            return Optional.empty();
        }
        Optional<Location> arenaLoc = store.arena();
        String worldName;
        double x;
        double y;
        double z;
        boolean colosseumMode;
        if (arenaLoc.isPresent() && arenaLoc.get().getWorld() != null) {
            Location loc = arenaLoc.get();
            worldName = loc.getWorld().getName();
            colosseumMode = colosseum.isColosseumWorld(loc.getWorld());
            x = Double.isFinite(loc.getX()) ? loc.getX() : 0.0d;
            y = Double.isFinite(loc.getY()) ? loc.getY() : 64.0d;
            z = Double.isFinite(loc.getZ()) ? loc.getZ() : 0.0d;
        } else {
            worldName = colosseum.worldName();
            colosseumMode = true;
            x = HuntColosseumService.CENTER_X + 0.5d;
            y = HuntColosseumService.FLOOR_Y;
            z = HuntColosseumService.CENTER_Z + 0.5d;
        }
        double rawRadius = arenaRadius();
        double radius = Double.isFinite(rawRadius) ? Math.max(0.0d, rawRadius) : 0.0d;
        long startedAtMs = Math.max(0L, enc.startedAtMs);
        long expiresAtMs = Math.max(startedAtMs, startedAtMs + Math.max(0L, timeoutMs()));
        int participantCount = Math.max(0, encounterGate.members().size());
        String bossName =
                enc.kit != null && enc.kit.kind() != null ? enc.kit.kind().displayName() : "";
        return Optional.of(
                new HuntMapSnapshot(
                        enc.id,
                        bossName,
                        worldName,
                        x,
                        y,
                        z,
                        radius,
                        participantCount,
                        startedAtMs,
                        expiresAtMs,
                        colosseumMode));
    }
}
