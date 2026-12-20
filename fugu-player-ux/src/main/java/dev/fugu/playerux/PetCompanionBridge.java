package dev.fugu.playerux;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.playerux.PetWireCodec.BackAccessoryEntry;
import dev.fugu.playerux.PetWireCodec.GearSlotEntry;
import dev.fugu.playerux.PetWireCodec.HudPetEntry;
import dev.fugu.playerux.PetWireCodec.PetAction;
import dev.fugu.playerux.PetWireCodec.PetEntry;
import dev.fugu.playerux.PetWireCodec.PetHudSnapshot;
import dev.fugu.playerux.PetWireCodec.PetSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion bridge for {@code FuguPlayerUx} over {@code fugu:pet_s2c} ({@code FPT1}),
 * {@code fugu:pet_c2s} ({@code FPA1}), and {@code fugu:pet_hud_s2c} ({@code FPH1}).
 */
public final class PetCompanionBridge implements Listener, PluginMessageListener {
    public static final String CHANNEL_BACK_S2C = PetWireCodec.BACK_S2C_CHANNEL;
    static final double RATE_BUCKET_CAPACITY = 8.0;
    static final double VIEW_REFILL_MS = 120.0;
    static final double ACTION_REFILL_MS = 150.0;
    private static final double HUD_NEARBY_RADIUS_SQ = 48.0d * 48.0d;

    static final class RateBucket {
        double viewTokens = RATE_BUCKET_CAPACITY;
        long lastViewRefillMs = 0L;
        double actionTokens = RATE_BUCKET_CAPACITY;
        long lastActionRefillMs = 0L;
    }

    static final class SessionState {
        String tab = PetSnapshot.TAB_OVERVIEW;
        String selectedPetId = "";
        String notice = "";
        boolean showArchived = false;
        boolean open = true;
        boolean pushQueued = false;
    }

    private static final class ActiveEmote {
        final UUID playerId;
        final UUID worldId;
        final UUID petEntityId;
        final String species;
        String phase;
        double progress;
        long startedAtMs;
        long expiresAtMs;
        boolean happy;

        ActiveEmote(
                UUID playerId,
                UUID worldId,
                UUID petEntityId,
                String species,
                String phase,
                double progress,
                long startedAtMs,
                long expiresAtMs,
                boolean happy) {
            this.playerId = playerId;
            this.worldId = worldId;
            this.petEntityId = petEntityId;
            this.species = species;
            this.phase = phase;
            this.progress = progress;
            this.startedAtMs = startedAtMs;
            this.expiresAtMs = expiresAtMs;
            this.happy = happy;
        }
    }

    private final JavaPlugin plugin;
    private final PetRpgService rpgService;
    private final PetGearGui petGearGui;
    private final PetHubGui petHubGui;
    private final PetGearTexts texts;
    private final PetGearKeys keys;
    private final PetGearSettings gearSettings;
    private final PetGearStore gearStore;

    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, RateBucket> rateBuckets = new ConcurrentHashMap<>();
    private final Map<UUID, PetHudSnapshot> lastHudSent = new ConcurrentHashMap<>();
    private static final double EMOTE_BROADCAST_RADIUS_SQ = 48.0d * 48.0d;
    private static final long EMOTE_HEARTBEAT_MIN_MS = 200L;
    private static final long EMOTE_PARTICLE_MIN_MS = 200L;
    private static final long EMOTE_ACTION_MIN_MS = 1_000L;
    private static final long WASHI_MIN_HOLD_MS = 700L;
    private static final long CLIMAX_MIN_HOLD_MS = 1_500L;
    private static final double EMOTE_BUCKET_BURST = 6.0d;
    private static final double EMOTE_BUCKET_REFILL_PER_MS = 1.0d / 180.0d;

    private static final class EmoteRateBucket {
        double tokens = EMOTE_BUCKET_BURST;
        long lastRefillMs;

        EmoteRateBucket(long nowMs) {
            this.lastRefillMs = nowMs;
        }
    }

    private final Map<UUID, ActiveEmote> activeEmotes = new ConcurrentHashMap<>();
    private final Map<UUID, EmoteRateBucket> emoteRateBuckets = new ConcurrentHashMap<>();
    private final Map<UUID, Long> emoteHeartbeatLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> emoteParticleLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> emoteActionLastAt = new ConcurrentHashMap<>();
    private final Set<UUID> playersWithActiveEmote = ConcurrentHashMap.newKeySet();
    private final Set<UUID> worldsWithActiveBack = ConcurrentHashMap.newKeySet();
    private final Set<UUID> backDirtyWorlds = ConcurrentHashMap.newKeySet();
    private final AtomicLong generationCounter = new AtomicLong(1L);
    private int hudTaskId = -1;
    private int backSyncCounter = 0;

    public PetCompanionBridge(
            JavaPlugin plugin,
            PetRpgService rpgService,
            PetGearGui petGearGui,
            PetHubGui petHubGui,
            PetGearTexts texts,
            PetGearKeys keys,
            PetGearSettings gearSettings,
            PetGearStore gearStore) {
        this.plugin = plugin;
        this.rpgService = rpgService;
        this.petGearGui = petGearGui;
        this.petHubGui = petHubGui;
        this.texts = texts;
        this.keys = keys;
        this.gearSettings = gearSettings;
        this.gearStore = gearStore;
    }

    public void start() {
        var messenger = plugin.getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, PetWireCodec.S2C_CHANNEL);
        messenger.registerOutgoingPluginChannel(plugin, PetWireCodec.HUD_S2C_CHANNEL);
        messenger.registerOutgoingPluginChannel(plugin, CHANNEL_BACK_S2C);
        messenger.registerOutgoingPluginChannel(plugin, PetEmoteWireCodec.EMOTE_S2C_CHANNEL);
        messenger.registerIncomingPluginChannel(plugin, PetWireCodec.C2S_CHANNEL, this);
        messenger.registerIncomingPluginChannel(plugin, PetEmoteWireCodec.EMOTE_C2S_CHANNEL, this);
        rpgService.visuals().setBackAccessoryListener(this::broadcastBackAccessories);
        rpgService.visuals().setWeaponSuppressPredicate(this::hasActiveEmoteForPet);
        rpgService.setQuickPetEmoteListener(this::triggerQuickPetEmote);
        if (hudTaskId < 0 && plugin.isEnabled()) {
            hudTaskId = Bukkit.getScheduler().runTaskTimer(plugin, this::tickHud, 10L, 10L).getTaskId();
        }
    }

    public void stop() {
        rpgService.visuals().setBackAccessoryListener(null);
        rpgService.visuals().setWeaponSuppressPredicate(null);
        rpgService.setQuickPetEmoteListener(null);
        List<UUID> restoreWeaponPets = new ArrayList<>();
        for (ActiveEmote e : activeEmotes.values()) {
            restoreWeaponPets.add(e.petEntityId);
        }
        if (hudTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(hudTaskId);
            hudTaskId = -1;
        }
        var messenger = plugin.getServer().getMessenger();
        messenger.unregisterOutgoingPluginChannel(plugin, PetWireCodec.S2C_CHANNEL);
        messenger.unregisterOutgoingPluginChannel(plugin, PetWireCodec.HUD_S2C_CHANNEL);
        messenger.unregisterOutgoingPluginChannel(plugin, CHANNEL_BACK_S2C);
        messenger.unregisterOutgoingPluginChannel(plugin, PetEmoteWireCodec.EMOTE_S2C_CHANNEL);
        messenger.unregisterIncomingPluginChannel(plugin, PetWireCodec.C2S_CHANNEL, this);
        messenger.unregisterIncomingPluginChannel(plugin, PetEmoteWireCodec.EMOTE_C2S_CHANNEL, this);
        sessions.clear();
        rateBuckets.clear();
        lastHudSent.clear();
        activeEmotes.clear();
        for (UUID petId : restoreWeaponPets) {
            syncPetWeaponVisual(petId);
        }
        emoteRateBuckets.clear();
        emoteHeartbeatLastAt.clear();
        emoteParticleLastAt.clear();
        emoteActionLastAt.clear();
        playersWithActiveEmote.clear();
        worldsWithActiveBack.clear();
        backDirtyWorlds.clear();
    }

    public boolean isCompanionCapable(Player player) {
        return isCompanionCapable(
                player != null && player.isOnline(),
                player != null && player.getListeningPluginChannels().contains(PetWireCodec.S2C_CHANNEL),
                player != null && rpgService.registry().isClassicPreferred(player.getUniqueId()));
    }

    static boolean isCompanionCapable(boolean online, boolean listeningPetS2c, boolean classicPreferred) {
        return online && listeningPetS2c && !classicPreferred;
    }

    public void openTerminal(Player player, String tab, UUID selectPetId) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        if (tab != null && !tab.isBlank()) {
            st.tab = PetSnapshot.normalizeTab(tab);
        }
        if (selectPetId != null) {
            st.selectedPetId = selectPetId.toString();
        }
        st.notice = "";
        pushSnapshot(player, st);
    }

    public void closeTerminal(Player player) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.remove(player.getUniqueId());
        if (st != null) {
            st.open = false;
        }
        sendClosedSnapshot(player, st == null ? new SessionState() : st);
    }

    public void notifyOwnerUpdated(UUID ownerId) {
        if (ownerId == null || !plugin.isEnabled()) {
            return;
        }
        SessionState st = sessions.get(ownerId);
        if (st != null && st.open) {
            schedulePush(ownerId, st);
        }
    }

    public void pushHudNow(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!player.getListeningPluginChannels().contains(PetWireCodec.HUD_S2C_CHANNEL)) {
            return;
        }
        PetHudSnapshot hud = buildHudSnapshot(player);
        sendHud(player, hud);
    }

    private void tickHud() {
        if (!plugin.isEnabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.getListeningPluginChannels().contains(PetWireCodec.HUD_S2C_CHANNEL)) {
                lastHudSent.remove(player.getUniqueId());
                continue;
            }
            PetHudSnapshot hud = buildHudSnapshot(player);
            PetHudSnapshot prev = lastHudSent.get(player.getUniqueId());
            if (!hud.equals(prev)) {
                sendHud(player, hud);
            }
        }
        syncEmotesPeriodic();
        backSyncCounter++;
        if ((backSyncCounter % 4) == 0) {
            syncBackAccessoriesPeriodic();
        }
    }

    public void broadcastBackAccessories(World world) {
        if (world == null || !plugin.isEnabled()) {
            return;
        }
        broadcastBackAccessories(world, rpgService.visuals().buildBackAccessoryEntries(world));
    }

    private void broadcastBackAccessories(World world, List<BackAccessoryEntry> entries) {
        if (world == null || !plugin.isEnabled()) {
            return;
        }
        if (entries.isEmpty()) {
            worldsWithActiveBack.remove(world.getUID());
        } else {
            worldsWithActiveBack.add(world.getUID());
        }
        backDirtyWorlds.remove(world.getUID());
        byte[] bytes;
        try {
            bytes = PetWireCodec.encodeBackAccessoryS2C(entries);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "pet_back_s2c encode failed", ex);
            return;
        }
        for (Player player : world.getPlayers()) {
            if (player.isOnline() && player.getListeningPluginChannels().contains(CHANNEL_BACK_S2C)) {
                try {
                    player.sendPluginMessage(plugin, CHANNEL_BACK_S2C, bytes);
                } catch (Exception ex) {
                    plugin.getLogger().log(Level.FINE, "pet_back_s2c send failed", ex);
                }
            }
        }
    }

    private void syncBackAccessoriesPeriodic() {
        for (World world : Bukkit.getWorlds()) {
            UUID worldId = world.getUID();
            List<BackAccessoryEntry> entries = rpgService.visuals().buildBackAccessoryEntries(world);
            if (!entries.isEmpty() || worldsWithActiveBack.contains(worldId) || backDirtyWorlds.remove(worldId)) {
                broadcastBackAccessories(world, entries);
            }
        }
    }

    private void sendBackAccessoriesTo(Player player) {
        if (player == null || !player.isOnline() || !plugin.isEnabled()) {
            return;
        }
        if (!player.getListeningPluginChannels().contains(CHANNEL_BACK_S2C)) {
            return;
        }
        World world = player.getWorld();
        List<BackAccessoryEntry> entries = rpgService.visuals().buildBackAccessoryEntries(world);
        try {
            byte[] bytes = PetWireCodec.encodeBackAccessoryS2C(entries);
            player.sendPluginMessage(plugin, CHANNEL_BACK_S2C, bytes);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "pet_back_s2c sync to player failed", ex);
        }
    }

    private void scheduleBackAccessorySyncForPlayer(Player player) {
        if (player == null || !plugin.isEnabled()) {
            return;
        }
        sendBackAccessoriesTo(player);
        UUID playerId = player.getUniqueId();
        PluginTasks.runLater(plugin, () -> {
            Player online = Bukkit.getPlayer(playerId);
            if (online != null && online.isOnline()) {
                sendBackAccessoriesTo(online);
            }
        }, 10L);
    }

    private void sendHud(Player player, PetHudSnapshot hud) {
        try {
            byte[] bytes = PetWireCodec.encodeHudS2C(hud);
            player.sendPluginMessage(plugin, PetWireCodec.HUD_S2C_CHANNEL, bytes);
            lastHudSent.put(player.getUniqueId(), hud);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "pet_hud_s2c send failed", ex);
        }
    }

    PetHudSnapshot buildHudSnapshot(Player player) {
        UUID ownerId = player.getUniqueId();
        if (!rpgService.registry().isHudEnabled(ownerId)) {
            return PetHudSnapshot.EMPTY;
        }
        record RankedHud(int priority, long createdAt, HudPetEntry entry) {}
        List<RankedHud> candidates = new ArrayList<>();
        Location playerLoc = player.getLocation();
        for (PetRecord record : rpgService.registry().petsOf(ownerId)) {
            if (record.inSoul() || record.archived()) {
                continue;
            }
            Entity entity = Bukkit.getEntity(record.petId());
            if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                continue;
            }
            boolean inBackpack = rpgService.visuals().isInBackpack(living);
            boolean carried = player.getPassengers().contains(living);
            boolean sitting = living instanceof Sittable s && s.isSitting();
            if (!inBackpack && !carried) {
                if (!living.getWorld().equals(player.getWorld())
                        || living.getLocation().distanceSquared(playerLoc) > HUD_NEARBY_RADIUS_SQ) {
                    continue;
                }
            }
            String status = resolveLiveStatus(carried, inBackpack, sitting);
            int prio = (inBackpack || carried) ? 0 : (sitting ? 2 : 1);
            double maxHp = maxHealthOf(living, record.lastMaxHp());
            candidates.add(new RankedHud(
                    prio,
                    record.createdAtMs(),
                    new HudPetEntry(
                            record.petId().toString(),
                            record.name(),
                            record.species().name(),
                            PetSpecies.speciesIconMaterial(record.species()).name(),
                            record.bondLevel(),
                            living.getHealth(),
                            maxHp,
                            status,
                            record.behavior().name())));
        }
        if (candidates.isEmpty()) {
            return PetHudSnapshot.EMPTY;
        }
        candidates.sort(Comparator.comparingInt(RankedHud::priority).thenComparingLong(RankedHud::createdAt));
        List<HudPetEntry> entries = candidates.stream()
                .limit(PetHudSnapshot.MAX_ENTRIES)
                .map(RankedHud::entry)
                .toList();
        return new PetHudSnapshot(true, entries);
    }

    private void schedulePush(UUID playerId, SessionState st) {
        if (playerId == null
                || st == null
                || !st.open
                || st.pushQueued
                || plugin == null
                || !plugin.isEnabled()) {
            return;
        }
        st.pushQueued = true;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            st.pushQueued = false;
            if (!plugin.isEnabled() || !st.open || rpgService.registry().isClassicPreferred(playerId)) {
                return;
            }
            Player p = Bukkit.getPlayer(playerId);
            if (p != null && p.isOnline()) {
                pushSnapshot(p, st);
            }
        });
    }

    static boolean allowAction(RateBucket bucket, String type, long nowMs) {
        if (PetAction.TYPE_CLOSE.equals(type)) {
            return true;
        }
        boolean viewOnly =
                PetAction.TYPE_SELECT_PET.equals(type)
                        || PetAction.TYPE_SET_TAB.equals(type)
                        || PetAction.TYPE_TOGGLE_HUD.equals(type)
                        || PetAction.TYPE_TOGGLE_ARCHIVED_VIEW.equals(type)
                        || PetAction.TYPE_SWITCH_CLASSIC.equals(type);
        if (viewOnly) {
            if (bucket.lastViewRefillMs <= 0L) {
                bucket.lastViewRefillMs = nowMs;
                bucket.viewTokens = RATE_BUCKET_CAPACITY;
            } else if (nowMs > bucket.lastViewRefillMs) {
                bucket.viewTokens = Math.min(
                        RATE_BUCKET_CAPACITY,
                        bucket.viewTokens + (nowMs - bucket.lastViewRefillMs) / VIEW_REFILL_MS);
                bucket.lastViewRefillMs = nowMs;
            }
            if (bucket.viewTokens < 1.0) {
                return false;
            }
            bucket.viewTokens -= 1.0;
            return true;
        }
        if (bucket.lastActionRefillMs <= 0L) {
            bucket.lastActionRefillMs = nowMs;
            bucket.actionTokens = RATE_BUCKET_CAPACITY;
        } else if (nowMs > bucket.lastActionRefillMs) {
            bucket.actionTokens = Math.min(
                    RATE_BUCKET_CAPACITY,
                    bucket.actionTokens + (nowMs - bucket.lastActionRefillMs) / ACTION_REFILL_MS);
            bucket.lastActionRefillMs = nowMs;
        }
        if (bucket.actionTokens < 1.0) {
            return false;
        }
        bucket.actionTokens -= 1.0;
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessions.remove(id);
        rateBuckets.remove(id);
        lastHudSent.remove(id);
        emoteRateBuckets.remove(id);
        emoteHeartbeatLastAt.remove(id);
        emoteParticleLastAt.remove(id);
        emoteActionLastAt.remove(id);
        playersWithActiveEmote.remove(id);
        ActiveEmote removed = activeEmotes.remove(id);
        if (removed != null) {
            syncPetWeaponVisual(removed.petEntityId);
            World w = Bukkit.getWorld(removed.worldId);
            if (w != null) {
                broadcastEmotes(w);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        scheduleBackAccessorySyncForPlayer(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRegisterChannel(PlayerRegisterChannelEvent event) {
        if (CHANNEL_BACK_S2C.equals(event.getChannel())) {
            sendBackAccessoriesTo(event.getPlayer());
        } else if (PetEmoteWireCodec.EMOTE_S2C_CHANNEL.equals(event.getChannel())) {
            sendEmotesTo(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        UUID pid = player.getUniqueId();
        lastHudSent.remove(pid);
        ActiveEmote removedEmote = activeEmotes.remove(pid);
        if (removedEmote != null) {
            syncPetWeaponVisual(removedEmote.petEntityId);
            World prevWorld = Bukkit.getWorld(removedEmote.worldId);
            if (prevWorld != null) {
                broadcastEmotes(prevWorld);
            }
        }
        if (playersWithActiveEmote.remove(pid)
                && player.isOnline()
                && player.getListeningPluginChannels().contains(PetEmoteWireCodec.EMOTE_S2C_CHANNEL)) {
            try {
                player.sendPluginMessage(
                        plugin,
                        PetEmoteWireCodec.EMOTE_S2C_CHANNEL,
                        PetEmoteWireCodec.encodeSnapshotS2C(List.of()));
            } catch (Exception ignored) {
            }
        }
        if (event.getFrom() != null) {
            backDirtyWorlds.add(event.getFrom().getUID());
        }
        scheduleBackAccessorySyncForPlayer(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        lastHudSent.remove(event.getPlayer().getUniqueId());
        scheduleBackAccessorySyncForPlayer(event.getPlayer());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.pet.use")) {
            return;
        }
        if (PetEmoteWireCodec.EMOTE_C2S_CHANNEL.equals(channel)) {
            handleEmotePacket(player, message);
            return;
        }
        if (!PetWireCodec.C2S_CHANNEL.equals(channel)) {
            return;
        }
        PetAction action;
        try {
            action = PetWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Invalid pet_c2s packet from " + player.getName(), ex);
            return;
        }
        if (rpgService.registry().isClassicPreferred(player.getUniqueId())
                && !PetAction.TYPE_CLOSE.equals(action.type())) {
            return;
        }
        handleAction(player, action);
    }

    private void handleEmotePacket(Player player, byte[] message) {
        PetEmoteWireCodec.PetEmoteAction emoteAction;
        try {
            emoteAction = PetEmoteWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Invalid pet_emote_c2s packet from " + player.getName(), ex);
            return;
        }
        UUID playerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        if (!consumeEmoteToken(playerId, now)) {
            return;
        }
        if (PetEmoteWireCodec.ACTION_STOP.equals(emoteAction.action())) {
            rpgService.clearPettingSitSuppress(playerId);
            ActiveEmote prev = activeEmotes.remove(playerId);
            if (prev != null) {
                // If stopped mid-SOFT or mid-WASHI after >= 0.45s, grant petting reward cleanly
                long heldMs = Math.max(0L, now - prev.startedAtMs);
                if (heldMs >= 450L && !PetEmoteWireCodec.PHASE_CLIMAX.equals(prev.phase)) {
                    boolean washi = PetEmoteWireCodec.PHASE_WASHIWASHI.equals(prev.phase) && heldMs >= WASHI_MIN_HOLD_MS;
                    Entity prevEnt = Bukkit.getEntity(prev.petEntityId);
                    PetRpgService.ActionResult res;
                    if (prevEnt instanceof LivingEntity prevLiving && !rpgService.isOwnedContractPet(prevLiving, playerId)) {
                        res = rpgService.performWildOrMountPetting(player, prevLiving, washi, false);
                    } else {
                        res = rpgService.performPetting(player, prev.petEntityId, washi, false);
                    }
                    if (res.success()) {
                        ActionBarOutbox.show("FuguPlayerUx", player, PetGearTexts.plain(res.message(), net.kyori.adventure.text.format.NamedTextColor.LIGHT_PURPLE));
                    }
                }
                syncPetWeaponVisual(prev.petEntityId);
                World w = Bukkit.getWorld(prev.worldId);
                if (w != null) {
                    broadcastEmotes(w);
                }
            }
            return;
        }
        if (player.isInsideVehicle()) {
            return;
        }
        UUID petId = parseUuid(emoteAction.petEntityUuid());
        if (petId == null) {
            return;
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
            return;
        }
        boolean ownedPet = rpgService.isOwnedContractPet(living, playerId);
        if (!ownedPet && !rpgService.canPetWildOrMount(living, playerId)) {
            return;
        }
        double maxDistSq = PettableAnimals.maxPetDistanceSquared(living.getWidth(), living.getHeight());
        if (!living.getWorld().equals(player.getWorld())
                || living.getLocation().distanceSquared(player.getLocation()) > maxDistSq) {
            return;
        }
        PetRecord rec = null;
        if (ownedPet) {
            rec = rpgService.ensureRegistered(living, playerId);
            if (rec == null || rec.inSoul()) {
                return;
            }
        }
        boolean isFinishOrQuick =
                PetEmoteWireCodec.ACTION_FINISH_CLIMAX.equals(emoteAction.action())
                        || PetEmoteWireCodec.ACTION_QUICK_PET.equals(emoteAction.action());
        if (isFinishOrQuick) {
            // Allow immediate mount/sit short-click right after petting finishes
            rpgService.clearPettingSitSuppress(playerId);
        } else {
            rpgService.markPettingSitSuppress(playerId, 950L);
        }
        if (PetEmoteWireCodec.ACTION_QUICK_PET.equals(emoteAction.action())) {
            long lastAct = emoteActionLastAt.getOrDefault(playerId, 0L);
            if (now - lastAct < EMOTE_ACTION_MIN_MS) {
                return;
            }
            emoteActionLastAt.put(playerId, now);
            var res = ownedPet
                    ? rpgService.performPetting(player, petId, false, true)
                    : rpgService.performWildOrMountPetting(player, living, false, true);
            if (res.success()) {
                ActionBarOutbox.show("FuguPlayerUx", player, PetGearTexts.plain(res.message(), net.kyori.adventure.text.format.NamedTextColor.LIGHT_PURPLE));
            }
            return;
        }
        if (PetEmoteWireCodec.ACTION_FINISH_CLIMAX.equals(emoteAction.action())) {
            long lastAct = emoteActionLastAt.getOrDefault(playerId, 0L);
            if (now - lastAct < EMOTE_ACTION_MIN_MS) {
                return;
            }
            ActiveEmote prior = activeEmotes.get(playerId);
            if (prior == null
                    || !petId.equals(prior.petEntityId)
                    || PetEmoteWireCodec.PHASE_CLIMAX.equals(prior.phase)
                    || (now - prior.startedAtMs) < CLIMAX_MIN_HOLD_MS) {
                return;
            }
            emoteActionLastAt.put(playerId, now);
            var res = ownedPet
                    ? rpgService.performPetting(player, petId, true, false)
                    : rpgService.performWildOrMountPetting(player, living, true, false);
            if (res.success()) {
                ActionBarOutbox.show("FuguPlayerUx", player, PetGearTexts.plain(res.message(), net.kyori.adventure.text.format.NamedTextColor.GOLD));
            }
            ActiveEmote climax =
                    new ActiveEmote(
                            playerId,
                            living.getWorld().getUID(),
                            petId,
                            living.getType().name(),
                            PetEmoteWireCodec.PHASE_CLIMAX,
                            1.0d,
                            now,
                            now + 1_600L,
                            true);
            activeEmotes.put(playerId, climax);
            syncPetWeaponVisual(petId);
            broadcastEmotes(living.getWorld());
            return;
        }
        ActiveEmote existing = activeEmotes.get(playerId);
        boolean sameHold =
                existing != null
                        && petId.equals(existing.petEntityId)
                        && !PetEmoteWireCodec.PHASE_CLIMAX.equals(existing.phase);
        boolean wantsWashi = PetEmoteWireCodec.ACTION_ESCALATE_WASHI.equals(emoteAction.action());
        String phase =
                (wantsWashi && sameHold && (now - existing.startedAtMs) >= WASHI_MIN_HOLD_MS)
                        ? PetEmoteWireCodec.PHASE_WASHIWASHI
                        : PetEmoteWireCodec.PHASE_SOFT;
        boolean samePhaseRepeat = sameHold && phase.equals(existing.phase);
        if (samePhaseRepeat && (now - emoteHeartbeatLastAt.getOrDefault(playerId, 0L)) < EMOTE_HEARTBEAT_MIN_MS) {
            return;
        }
        emoteHeartbeatLastAt.put(playerId, now);
        long startMs = sameHold ? existing.startedAtMs : now;
        ActiveEmote updated =
                new ActiveEmote(
                        playerId,
                        living.getWorld().getUID(),
                        petId,
                        living.getType().name(),
                        phase,
                        emoteAction.progress(),
                        startMs,
                        now + 1_800L,
                        rec != null && rec.isHappy(now));
        ActiveEmote prevEmote = activeEmotes.put(playerId, updated);
        if (prevEmote != null && !petId.equals(prevEmote.petEntityId)) {
            syncPetWeaponVisual(prevEmote.petEntityId);
        }
        syncPetWeaponVisual(petId);
        if (now - emoteParticleLastAt.getOrDefault(playerId, 0L) >= EMOTE_PARTICLE_MIN_MS) {
            emoteParticleLastAt.put(playerId, now);
            double pHeight = Math.max(0.55d, Math.min(2.40d, living.getHeight() * 0.85d));
            if (PetEmoteWireCodec.PHASE_WASHIWASHI.equals(phase)) {
                living.getWorld().spawnParticle(
                        org.bukkit.Particle.HEART,
                        living.getLocation().add(0, pHeight, 0),
                        3,
                        0.28,
                        0.22,
                        0.28,
                        0.02);
            } else {
                living.getWorld().spawnParticle(
                        org.bukkit.Particle.HEART,
                        living.getLocation().add(0, pHeight, 0),
                        1,
                        0.2,
                        0.18,
                        0.2,
                        0.01);
            }
        }
        broadcastEmotes(living.getWorld());
    }

    private boolean consumeEmoteToken(UUID playerId, long nowMs) {
        EmoteRateBucket bucket = emoteRateBuckets.computeIfAbsent(playerId, k -> new EmoteRateBucket(nowMs));
        synchronized (bucket) {
            long elapsed = Math.max(0L, nowMs - bucket.lastRefillMs);
            if (elapsed > 0L) {
                bucket.tokens = Math.min(EMOTE_BUCKET_BURST, bucket.tokens + elapsed * EMOTE_BUCKET_REFILL_PER_MS);
                bucket.lastRefillMs = nowMs;
            }
            if (bucket.tokens < 1.0d) {
                return false;
            }
            bucket.tokens -= 1.0d;
            return true;
        }
    }

    void triggerQuickPetEmote(Player owner, LivingEntity pet, boolean washiwashi, boolean happy) {
        if (owner == null || pet == null || !pet.isValid() || pet.isDead()) {
            return;
        }
        long now = System.currentTimeMillis();
        String phase = washiwashi ? PetEmoteWireCodec.PHASE_CLIMAX : PetEmoteWireCodec.PHASE_SOFT;
        ActiveEmote emote =
                new ActiveEmote(
                        owner.getUniqueId(),
                        pet.getWorld().getUID(),
                        pet.getUniqueId(),
                        pet.getType().name(),
                        phase,
                        washiwashi ? 1.0d : 0.65d,
                        now,
                        now + (washiwashi ? 1_600L : 1_400L),
                        happy);
        ActiveEmote prevEmote = activeEmotes.put(owner.getUniqueId(), emote);
        if (prevEmote != null && !pet.getUniqueId().equals(prevEmote.petEntityId)) {
            syncPetWeaponVisual(prevEmote.petEntityId);
        }
        syncPetWeaponVisual(pet.getUniqueId());
        broadcastEmotes(pet.getWorld());
    }

    void triggerAdminEmote(Player owner, LivingEntity pet, String phase, double progress, int durationMs) {
        if (owner == null || pet == null || !pet.isValid() || pet.isDead()) {
            return;
        }
        long now = System.currentTimeMillis();
        int dur = Math.max(500, Math.min(12_000, durationMs));
        ActiveEmote emote =
                new ActiveEmote(
                        owner.getUniqueId(),
                        pet.getWorld().getUID(),
                        pet.getUniqueId(),
                        pet.getType().name(),
                        phase,
                        progress,
                        now,
                        now + dur,
                        true);
        ActiveEmote prevEmote = activeEmotes.put(owner.getUniqueId(), emote);
        if (prevEmote != null && !pet.getUniqueId().equals(prevEmote.petEntityId)) {
            syncPetWeaponVisual(prevEmote.petEntityId);
        }
        syncPetWeaponVisual(pet.getUniqueId());
        org.bukkit.Location base = pet.getLocation().add(0, Math.min(1.35, pet.getHeight() + 0.45), 0);
        double awayX = pet.getLocation().getX() - owner.getLocation().getX();
        double awayZ = pet.getLocation().getZ() - owner.getLocation().getZ();
        double awayLen = Math.hypot(awayX, awayZ);
        if (awayLen > 0.05d) {
            base.add((awayX / awayLen) * 0.55d, 0.0d, (awayZ / awayLen) * 0.55d);
        }
        pet.getWorld().spawnParticle(
                org.bukkit.Particle.HEART,
                base,
                1,
                0.45,
                0.20,
                0.45,
                0.01);
        broadcastEmotes(pet.getWorld());
    }

    boolean hasActiveEmoteForPet(UUID petId) {
        if (petId == null || activeEmotes.isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        for (ActiveEmote e : activeEmotes.values()) {
            if (now < e.expiresAtMs && petId.equals(e.petEntityId)) {
                return true;
            }
        }
        return false;
    }

    private void syncPetWeaponVisual(UUID petId) {
        if (petId == null) {
            return;
        }
        Entity entity = Bukkit.getEntity(petId);
        if (entity instanceof org.bukkit.entity.Wolf wolf) {
            rpgService.visuals().syncWolfFromStore(wolf);
        } else {
            rpgService.visuals().removeWolfDisplay(petId);
        }
    }

    private void syncEmotesPeriodic() {
        long now = System.currentTimeMillis();
        Set<UUID> touchedWorlds = new java.util.HashSet<>();
        List<UUID> expiredPets = new ArrayList<>();
        var it = activeEmotes.entrySet().iterator();
        while (it.hasNext()) {
            ActiveEmote e = it.next().getValue();
            Player p = Bukkit.getPlayer(e.playerId);
            Entity pet = Bukkit.getEntity(e.petEntityId);
            if (now >= e.expiresAtMs
                    || p == null
                    || !p.isOnline()
                    || pet == null
                    || !pet.isValid()
                    || pet.isDead()
                    || !p.getWorld().getUID().equals(e.worldId)) {
                touchedWorlds.add(e.worldId);
                expiredPets.add(e.petEntityId);
                it.remove();
            } else {
                touchedWorlds.add(e.worldId);
            }
        }
        for (UUID petId : expiredPets) {
            syncPetWeaponVisual(petId);
        }
        for (UUID worldId : touchedWorlds) {
            World w = Bukkit.getWorld(worldId);
            if (w != null) {
                broadcastEmotes(w);
            }
        }
    }

    private List<PetEmoteWireCodec.PetEmoteEntry> buildEmoteEntriesFor(Player viewer) {
        if (viewer == null || !viewer.isOnline() || activeEmotes.isEmpty()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        World viewerWorld = viewer.getWorld();
        UUID worldId = viewerWorld.getUID();
        org.bukkit.Location viewerLoc = viewer.getLocation();
        List<PetEmoteWireCodec.PetEmoteEntry> out = new ArrayList<>();
        for (ActiveEmote e : activeEmotes.values()) {
            if (!worldId.equals(e.worldId) || now >= e.expiresAtMs) {
                continue;
            }
            boolean isActor = viewer.getUniqueId().equals(e.playerId);
            if (!isActor) {
                Entity anchor = Bukkit.getEntity(e.petEntityId);
                if (anchor == null) {
                    anchor = Bukkit.getPlayer(e.playerId);
                }
                if (anchor == null
                        || !viewerWorld.equals(anchor.getWorld())
                        || anchor.getLocation().distanceSquared(viewerLoc) > EMOTE_BROADCAST_RADIUS_SQ) {
                    continue;
                }
            }
            int elapsed = (int) Math.max(0L, Math.min(30_000L, now - e.startedAtMs));
            int rem = (int) Math.max(250L, Math.min(15_000L, e.expiresAtMs - now));
            out.add(
                    new PetEmoteWireCodec.PetEmoteEntry(
                            e.playerId.toString(),
                            e.petEntityId.toString(),
                            e.species,
                            e.phase,
                            e.progress,
                            elapsed,
                            rem,
                            e.happy));
            if (out.size() >= PetEmoteWireCodec.MAX_ENTRIES) {
                break;
            }
        }
        return out;
    }

    private void broadcastEmotes(World world) {
        if (world == null || !plugin.isEnabled()) {
            return;
        }
        for (Player player : world.getPlayers()) {
            if (!player.isOnline() || !player.getListeningPluginChannels().contains(PetEmoteWireCodec.EMOTE_S2C_CHANNEL)) {
                continue;
            }
            List<PetEmoteWireCodec.PetEmoteEntry> entries = buildEmoteEntriesFor(player);
            if (entries.isEmpty()) {
                if (!playersWithActiveEmote.remove(player.getUniqueId())) {
                    continue;
                }
            } else {
                playersWithActiveEmote.add(player.getUniqueId());
            }
            try {
                player.sendPluginMessage(
                        plugin,
                        PetEmoteWireCodec.EMOTE_S2C_CHANNEL,
                        PetEmoteWireCodec.encodeSnapshotS2C(entries));
            } catch (Exception ex) {
                plugin.getLogger().log(Level.FINE, "pet_emote_s2c send failed", ex);
            }
        }
    }

    private void sendEmotesTo(Player player) {
        if (player == null || !player.isOnline() || !plugin.isEnabled()) {
            return;
        }
        if (!player.getListeningPluginChannels().contains(PetEmoteWireCodec.EMOTE_S2C_CHANNEL)) {
            return;
        }
        List<PetEmoteWireCodec.PetEmoteEntry> entries = buildEmoteEntriesFor(player);
        if (entries.isEmpty()) {
            return;
        }
        playersWithActiveEmote.add(player.getUniqueId());
        try {
            player.sendPluginMessage(plugin, PetEmoteWireCodec.EMOTE_S2C_CHANNEL, PetEmoteWireCodec.encodeSnapshotS2C(entries));
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "pet_emote_s2c sync failed", ex);
        }
    }

    private boolean isLedgerBlocked() {
        return rpgService != null && !rpgService.isLedgerWritable();
    }

    private void handleAction(Player player, PetAction action) {
        UUID playerId = player.getUniqueId();
        RateBucket bucket = rateBuckets.computeIfAbsent(playerId, k -> new RateBucket());
        if (!allowAction(bucket, action.type(), System.currentTimeMillis())) {
            return;
        }
        if (PetAction.TYPE_CLOSE.equals(action.type())) {
            SessionState existing = sessions.remove(playerId);
            if (existing != null) {
                existing.open = false;
            }
            return;
        }
        SessionState st = sessions.get(playerId);
        Object topHolder = player.getOpenInventory().getTopInventory().getHolder();
        boolean chestGuiOpen = topHolder instanceof PetGearGui.Holder || topHolder instanceof PetHubGui.Holder;
        if (!canDispatchAction(st, chestGuiOpen)) {
            return;
        }
        switch (action.type()) {
            case PetAction.TYPE_SELECT_PET -> {
                UUID petId = parseUuid(action.petId());
                if (petId != null) {
                    PetRecord rec = rpgService.registry().getPet(petId);
                    if (rec != null && playerId.equals(rec.ownerId())) {
                        st.selectedPetId = petId.toString();
                        st.notice = "";
                    }
                }
                st.open = true;
                schedulePush(playerId, st);
            }
            case PetAction.TYPE_SET_TAB -> {
                st.tab = PetSnapshot.normalizeTab(action.arg());
                st.notice = "";
                st.open = true;
                schedulePush(playerId, st);
            }
            case PetAction.TYPE_SET_BEHAVIOR -> {
                UUID petId = parseUuid(action.petId());
                PetBehaviorMode mode = PetBehaviorMode.fromName(action.arg());
                var res = rpgService.setBehavior(player, petId, mode);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_TOGGLE_SIT -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.toggleSit(player, petId);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_CALL_PET -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.callPet(player, petId);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_CARRY -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.carryPet(player, petId);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_BACKPACK -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.backpackPet(player, petId);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_DISMOUNT -> {
                var res = rpgService.dismountAll(player);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_FEED_TREAT -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.feedTreat(player, petId);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_OPEN_GEAR -> handleOpenGear(player, st, parseUuid(action.petId()));
            case PetAction.TYPE_REVIVE_PET -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.revivePet(player, petId);
                st.notice = res.message();
                if (res.success()) {
                    UUID revivedId = rpgService.lastRevivedPetId(playerId);
                    if (revivedId != null) {
                        st.selectedPetId = revivedId.toString();
                    }
                }
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_RECLAIM_SOUL_GEAR -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.reclaimSoulGear(player, petId);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
            }
            case PetAction.TYPE_RELEASE_PET -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.releasePet(player, petId);
                st.notice = res.message();
                if (res.success() && petId != null && petId.toString().equalsIgnoreCase(st.selectedPetId)) {
                    st.selectedPetId = "";
                }
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_TOGGLE_HUD -> {
                if (isLedgerBlocked()) {
                    st.notice = PetRpgService.LEDGER_BLOCKED_MESSAGE;
                    st.open = true;
                    schedulePush(playerId, st);
                } else {
                    boolean current = rpgService.registry().isHudEnabled(playerId);
                    boolean target = resolveHudToggleTarget(current, action.arg());
                    // §8.5: explicit applied-and-saved result (never the current value as success).
                    boolean applied = rpgService.registry().setHudEnabledWithResult(playerId, target);
                    st.notice = !applied
                            ? PetRpgService.LEDGER_BLOCKED_MESSAGE
                            : (target ? "同行ペットミニHUDを ON にしました" : "同行ペットミニHUDを OFF にしました");
                    st.open = true;
                    if (applied) {
                        pushHudNow(player);
                    }
                    schedulePush(playerId, st);
                }
            }
            case PetAction.TYPE_AWAKEN_PET -> {
                UUID petId = parseUuid(action.petId());
                rpgService.awakenPetAsync(player, petId, res -> {
                    SessionState cur = sessions.get(playerId);
                    if (cur != null && cur.open) {
                        cur.notice = res.message();
                        schedulePush(playerId, cur);
                    }
                    Player online = Bukkit.getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        pushHudNow(online);
                    }
                });
            }
            case PetAction.TYPE_SET_BUILD_PATH -> {
                UUID petId = parseUuid(action.petId());
                PetBuildCatalog.BuildPath target = PetBuildCatalog.BuildPath.fromName(action.arg());
                rpgService.setBuildPathAsync(player, petId, target, res -> {
                    SessionState cur = sessions.get(playerId);
                    if (cur != null && cur.open) {
                        cur.notice = res.message();
                        schedulePush(playerId, cur);
                    }
                });
            }
            case PetAction.TYPE_SELECT_BUILD_NODE -> {
                UUID petId = parseUuid(action.petId());
                PetBuildCatalog.BuildNode node = PetBuildCatalog.BuildNode.fromNameOrNull(action.arg());
                var res = rpgService.selectBuildNode(player, petId, node);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
            }
            case PetAction.TYPE_BUY_ACCESSORY -> {
                UUID petId = parseUuid(action.petId());
                PetBuildCatalog.Accessory acc = PetBuildCatalog.Accessory.fromNameOrNull(action.arg());
                rpgService.buyAccessoryAsync(player, petId, acc, res -> {
                    SessionState cur = sessions.get(playerId);
                    if (cur != null && cur.open) {
                        cur.notice = res.message();
                        schedulePush(playerId, cur);
                    }
                });
            }
            case PetAction.TYPE_EQUIP_ACCESSORY -> {
                UUID petId = parseUuid(action.petId());
                PetBuildCatalog.Accessory acc = PetBuildCatalog.Accessory.fromNameOrNull(action.arg());
                var res = rpgService.equipAccessory(player, petId, acc);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
            }
            case PetAction.TYPE_UNEQUIP_ACCESSORY -> {
                UUID petId = parseUuid(action.petId());
                PetBuildCatalog.Accessory acc = PetBuildCatalog.Accessory.fromNameOrNull(action.arg());
                var res = rpgService.unequipAccessory(player, petId, acc);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
            }
            case PetAction.TYPE_PET_PETTING -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.performPetting(player, petId, false, true);
                st.notice = res.message();
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_ARCHIVE_PET -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.archivePet(player, petId);
                st.notice = res.message();
                if (res.success() && petId != null && petId.toString().equalsIgnoreCase(st.selectedPetId)) {
                    st.selectedPetId = "";
                }
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_UNARCHIVE_PET -> {
                UUID petId = parseUuid(action.petId());
                var res = rpgService.unarchivePet(player, petId);
                st.notice = res.message();
                if (res.success() && petId != null && petId.toString().equalsIgnoreCase(st.selectedPetId)) {
                    st.selectedPetId = "";
                }
                st.open = true;
                schedulePush(playerId, st);
                pushHudNow(player);
            }
            case PetAction.TYPE_TOGGLE_ARCHIVED_VIEW -> {
                boolean next = resolveHudToggleTarget(st.showArchived, action.arg());
                st.showArchived = next;
                st.selectedPetId = "";
                st.notice = next ? "非表示リストを表示中（ワンクリックで一覧に戻せます）" : "活動中ペット一覧を表示中";
                st.open = true;
                schedulePush(playerId, st);
            }
            case PetAction.TYPE_SWITCH_CLASSIC -> {
                if (isLedgerBlocked()) {
                    st.notice = PetRpgService.LEDGER_BLOCKED_MESSAGE;
                    st.open = true;
                    schedulePush(playerId, st);
                } else if (!rpgService.registry().setClassicPreferredWithResult(playerId, true)) {
                    st.notice = PetRpgService.LEDGER_BLOCKED_MESSAGE;
                    st.open = true;
                    schedulePush(playerId, st);
                } else {
                    String prevTab = st.tab;
                    st.open = false;
                    sessions.remove(playerId);
                    sendClosedSnapshot(player, st);
                    if (petHubGui != null) {
                        petHubGui.open(
                                player,
                                PetSnapshot.TAB_SOUL.equals(prevTab) ? PetHubGui.Tab.SOUL : PetHubGui.Tab.ACTIVE);
                    }
                }
            }
            default -> {}
        }
    }

    private void handleOpenGear(Player player, SessionState st, UUID petId) {
        UUID playerId = player.getUniqueId();
        PetRecord rec = petId == null ? null : rpgService.registry().getPet(petId);
        if (rec == null || !playerId.equals(rec.ownerId())) {
            st.notice = "対象のペットが見つかりません";
            st.open = true;
            schedulePush(playerId, st);
            return;
        }
        if (rec.inSoul()) {
            st.notice = "魂の控え中のペットは装備画面を開けません（蘇生後に開けます）";
            st.open = true;
            schedulePush(playerId, st);
            return;
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!isNear(player, entity)) {
            var callRes = rpgService.callPet(player, petId);
            if (!callRes.success()) {
                st.notice = callRes.message();
                st.open = true;
                schedulePush(playerId, st);
                return;
            }
            entity = Bukkit.getEntity(petId);
        }
        if (!isNear(player, entity)) {
            st.notice = "ペットが近くにいないため装備画面を開けませんでした";
            st.open = true;
            schedulePush(playerId, st);
            return;
        }
        petGearGui.open(player, entity);
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof PetGearGui.Holder)) {
            st.notice = "装備画面を開けませんでした（すでに開いているかデータ不正）";
            st.open = true;
            schedulePush(playerId, st);
            return;
        }
        st.open = false;
        sessions.remove(playerId);
        sendClosedSnapshot(player, st);
    }

    static boolean canDispatchAction(SessionState st, boolean chestGuiOpen) {
        return st != null && st.open && !chestGuiOpen;
    }

    static boolean resolveHudToggleTarget(boolean current, String arg) {
        if (arg != null) {
            String trimmed = arg.trim();
            if ("ON".equalsIgnoreCase(trimmed)) {
                return true;
            }
            if ("OFF".equalsIgnoreCase(trimmed)) {
                return false;
            }
        }
        return !current;
    }

    private void sendClosedSnapshot(Player player, SessionState st) {
        if (!player.isOnline()
                || !player.getListeningPluginChannels().contains(PetWireCodec.S2C_CHANNEL)) {
            return;
        }
        PetSnapshot closed = new PetSnapshot(
                false,
                generationCounter.getAndIncrement(),
                st.tab,
                st.selectedPetId,
                rpgService.settings().maxPetsPerPlayer(),
                PetReviveShard.countInInventory(player.getInventory(), keys.reviveShard),
                rpgService.registry().isHudEnabled(player.getUniqueId()),
                0,
                0,
                "",
                List.of());
        try {
            player.sendPluginMessage(plugin, PetWireCodec.S2C_CHANNEL, PetWireCodec.encodeSnapshotS2C(closed));
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "pet_s2c close send failed", ex);
        }
    }

    private void pushSnapshot(Player player, SessionState st) {
        if (player == null
                || !player.isOnline()
                || !player.getListeningPluginChannels().contains(PetWireCodec.S2C_CHANNEL)) {
            return;
        }
        try {
            PetSnapshot snap = buildSnapshot(player, st);
            byte[] bytes = PetWireCodec.encodeSnapshotS2C(snap);
            player.sendPluginMessage(plugin, PetWireCodec.S2C_CHANNEL, bytes);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "pet_s2c snapshot send failed", ex);
        }
    }

    PetSnapshot buildSnapshot(Player player, SessionState st) {
        UUID ownerId = player.getUniqueId();
        List<PetRecord> allRecords = rpgService.registry().petsOf(ownerId);
        int archivedCount = 0;
        for (PetRecord r : allRecords) {
            if (r.archived() && !r.inSoul()) {
                archivedCount++;
            }
        }
        if (st.showArchived && archivedCount == 0) {
            st.showArchived = false;
        }
        List<PetEntry> entries = new ArrayList<>(allRecords.size());
        String selectedId = st.selectedPetId == null ? "" : st.selectedPetId;
        boolean selectedPresent = false;
        for (PetRecord record : allRecords) {
            boolean effectivelyArchived = record.archived() && !record.inSoul();
            if (effectivelyArchived != st.showArchived) {
                continue;
            }
            PetEntry entry = buildPetEntry(player, record);
            entries.add(entry);
            if (!selectedId.isEmpty() && selectedId.equalsIgnoreCase(entry.id())) {
                selectedPresent = true;
            }
        }
        if (!selectedPresent) {
            selectedId = entries.isEmpty() ? "" : entries.get(0).id();
            st.selectedPetId = selectedId;
        }
        return new PetSnapshot(
                st.open,
                generationCounter.getAndIncrement(),
                st.tab,
                selectedId,
                rpgService.settings().maxPetsPerPlayer(),
                PetReviveShard.countInInventory(player.getInventory(), keys.reviveShard),
                rpgService.registry().isHudEnabled(ownerId),
                rpgService.remainingCallCooldownSec(ownerId),
                rpgService.remainingReviveCooldownSec(ownerId),
                st.notice,
                entries,
                rpgService.balanceCoins(ownerId),
                st.showArchived,
                archivedCount);
    }

    private PetEntry buildPetEntry(Player player, PetRecord record) {
        Entity entity = record.inSoul() ? null : Bukkit.getEntity(record.petId());
        LivingEntity living = (entity instanceof LivingEntity l && l.isValid() && !l.isDead()) ? l : null;
        String status;
        String statusLabel;
        if (record.inSoul()) {
            status = PetSnapshot.STATUS_SOUL;
            statusLabel = "魂の控え";
        } else if (living == null) {
            status = PetSnapshot.STATUS_REMOTE;
            statusLabel = "遠隔";
        } else if (rpgService.visuals().isInBackpack(living)) {
            status = PetSnapshot.STATUS_BACKPACK;
            statusLabel = "リュック中";
        } else if (player.getPassengers().contains(living)) {
            status = PetSnapshot.STATUS_CARRIED;
            statusLabel = "抱っこ中";
        } else if ((living instanceof Sittable s && s.isSitting()) || record.sitting()) {
            status = PetSnapshot.STATUS_SITTING;
            statusLabel = "おすわり";
        } else {
            status = PetSnapshot.STATUS_FOLLOWING;
            statusLabel = "同行中";
        }

        double hp = living != null ? living.getHealth() : (record.inSoul() ? 0.0d : record.lastHp());
        double maxHp = living != null ? maxHealthOf(living, record.lastMaxHp()) : record.lastMaxHp();
        String worldName = living != null ? living.getWorld().getName() : record.lastWorld();
        int x = (int) Math.floor(living != null ? living.getLocation().getX() : record.lastX());
        int y = (int) Math.floor(living != null ? living.getLocation().getY() : record.lastY());
        int z = (int) Math.floor(living != null ? living.getLocation().getZ() : record.lastZ());

        ItemStack[] gear;
        if (record.inSoul()) {
            gear = record.decodeSoulGearItems();
        } else if (living != null) {
            gear = safeReadGear(living);
        } else {
            gear = new ItemStack[PetGearSlot.values().length];
        }

        ItemStack head = slotItem(gear, PetGearSlot.HEAD);
        ItemStack chest = slotItem(gear, PetGearSlot.CHEST);
        ItemStack legs = slotItem(gear, PetGearSlot.LEGS);
        ItemStack weapon = slotItem(gear, PetGearSlot.WEAPON);

        PetGearItems.ArmorBreakdown ab = PetGearItems.armorBreakdown(head, chest, legs);
        boolean canHoldWeapon = PetSpecies.canHoldWeapon(record.species());
        PetGearItems.WeaponBreakdown wb = canHoldWeapon
                ? PetGearItems.weaponBreakdown(weapon, null, gearSettings.weaponDamageFraction())
                : PetGearItems.WeaponBreakdown.ZERO;

        PetRpgSettings rpg = rpgService.settings();
        int rank = PetRpgMath.passiveRank(record.bondLevel());
        List<GearSlotEntry> gearEntries = new ArrayList<>(PetGearSlot.values().length);
        for (PetGearSlot slot : PetGearSlot.values()) {
            ItemStack piece = slotItem(gear, slot);
            if (piece == null) {
                gearEntries.add(new GearSlotEntry(slot.name(), false, "", "", "", ""));
            } else {
                String summary;
                if (slot == PetGearSlot.WEAPON) {
                    summary = canHoldWeapon
                            ? PetGearTexts.weaponPieceLine(
                                    PetGearItems.weaponBonus(piece, null, gearSettings.weaponDamageFraction()),
                                    PetGearItems.situationalWeapon(piece))
                            : "このペットは武器を使えない";
                } else {
                    PetArmorMath.Stats stats = PetGearItems.armorStats(piece);
                    summary = PetGearTexts.armorPieceLine(stats.points(), stats.toughness());
                }
                gearEntries.add(new GearSlotEntry(
                        slot.name(),
                        true,
                        piece.getType().name(),
                        PetGearTexts.itemDisplayName(piece),
                        summary,
                        PetGearTexts.affixSummaryLine(piece)));
            }
        }

        long now = System.currentTimeMillis();
        int effectiveMaxLv = record.effectiveMaxLevel(rpg.bondMaxLevel());
        int baseBondLv = Math.min(rpg.bondMaxLevel(), record.bondLevel());
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        return new PetEntry(
                record.petId().toString(),
                record.name(),
                record.species().name(),
                PetSpecies.speciesDisplayName(record.species()),
                PetSpecies.speciesIconMaterial(record.species()).name(),
                status,
                statusLabel,
                record.behavior().name(),
                record.behavior().japaneseLabel(),
                record.bondLevel(),
                record.bondXp(),
                PetBuildCatalog.xpToNextAwakenedLevel(record.bondLevel(), effectiveMaxLv),
                hp,
                maxHp,
                worldName,
                x,
                y,
                z,
                canHoldWeapon,
                PetSpecies.isBackpackEligible(record.species()),
                rpgService.remainingTreatCooldownSec(record),
                PetSpecies.treatHint(record.species()),
                ab.armorPoints(),
                ab.armorToughness(),
                ab.epfTotal(),
                ab.affixDefensePct(),
                ab.affixHealthPct(),
                ab.affixKnockbackPct(),
                wb.totalBonus(),
                wb.affixCritPct(),
                PetRpgMath.bondHpPercent(baseBondLv, rpg.bondMaxLevel(), rpg.bondMaxHpBonus()) + bonuses.hpPct(),
                PetRpgMath.bondAtkPercent(baseBondLv, rpg.bondMaxLevel(), rpg.bondMaxAtkBonus()) + bonuses.atkPct(),
                PetRpgMath.bondSpeedPercent(baseBondLv, rpg.bondMaxLevel(), rpg.bondMaxSpeedBonus()) + bonuses.speedPct(),
                PetRpgMath.passiveName(record.species()),
                rank,
                PetRpgMath.passiveDesc(record.species(), rank),
                PetRpgMath.passiveNextUnlock(record.species(), record.bondLevel()),
                gearEntries,
                record.awakeningStars(),
                effectiveMaxLv,
                record.personality().name(),
                record.personality().japaneseLabel(),
                record.personality().summary(),
                record.buildPath().name(),
                record.buildPath().japaneseLabel(),
                record.selectedNodes(),
                List.copyOf(record.ownedAccessories()),
                record.equippedAccessories(),
                record.happyRemainingSec(now),
                rpgService.remainingPetCooldownSec(record, now),
                record.archived());
    }

    private ItemStack[] safeReadGear(Entity entity) {
        try {
            return gearStore.read(entity);
        } catch (RuntimeException ex) {
            return new ItemStack[PetGearSlot.values().length];
        }
    }

    private static ItemStack slotItem(ItemStack[] gear, PetGearSlot slot) {
        if (gear == null || slot.ordinal() >= gear.length) {
            return null;
        }
        ItemStack item = gear[slot.ordinal()];
        return (item == null || item.isEmpty()) ? null : item;
    }

    private static String resolveLiveStatus(boolean carried, boolean inBackpack, boolean sitting) {
        if (inBackpack) {
            return PetSnapshot.STATUS_BACKPACK;
        }
        if (carried) {
            return PetSnapshot.STATUS_CARRIED;
        }
        if (sitting) {
            return PetSnapshot.STATUS_SITTING;
        }
        return PetSnapshot.STATUS_FOLLOWING;
    }

    private static double maxHealthOf(LivingEntity living, double fallback) {
        var inst = living.getAttribute(Attribute.MAX_HEALTH);
        return inst == null ? Math.max(1.0d, fallback) : Math.max(1.0d, inst.getValue());
    }

    private static boolean isNear(Player player, Entity pet) {
        return pet != null
                && pet.isValid()
                && !pet.isDead()
                && player.getWorld().equals(pet.getWorld())
                && player.getLocation().distanceSquared(pet.getLocation()) <= 24.0d * 24.0d;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
