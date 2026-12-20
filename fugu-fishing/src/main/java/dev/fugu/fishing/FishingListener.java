package dev.fugu.fishing;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Core fishing listener.
 *
 * <p>CRITICAL COEXISTENCE: Subscribes at {@link EventPriority#MONITOR} with {@code ignoreCancelled = true},
 * NEVER cancels {@link PlayerFishEvent}, and NEVER mutates {@code event.getCaught()} so
 * {@code GachaFishingListener}, {@code RangedEnchantListener}, and {@code LifeRuneListener}
 * operate normally without duplicating custom fish.
 */
public final class FishingListener implements Listener {
    private static final Set<Material> VANILLA_FISH_MATERIALS =
            EnumSet.of(Material.COD, Material.SALMON, Material.TROPICAL_FISH, Material.PUFFERFISH);

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final AfkFishingGuard afkGuard;
    private final NaburaService naburaService;
    private final LavaFishingService lavaFishingService;
    private final PullMinigameService pullMinigameService;
    private final FishingGameplayService gameplayService;
    private final Map<UUID, UUID> activeCasts = new ConcurrentHashMap<>();

    public FishingListener(
            JavaPlugin plugin,
            FishingConfig config,
            AfkFishingGuard afkGuard,
            NaburaService naburaService,
            LavaFishingService lavaFishingService,
            PullMinigameService pullMinigameService,
            FishingGameplayService gameplayService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.afkGuard = Objects.requireNonNull(afkGuard, "afkGuard");
        this.naburaService = Objects.requireNonNull(naburaService, "naburaService");
        this.lavaFishingService = Objects.requireNonNull(lavaFishingService, "lavaFishingService");
        this.pullMinigameService = Objects.requireNonNull(pullMinigameService, "pullMinigameService");
        this.gameplayService = Objects.requireNonNull(gameplayService, "gameplayService");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerFish(PlayerFishEvent event) {
        Player player = event.getPlayer();
        if (player == null || player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        FishHook hook = event.getHook();
        PlayerFishEvent.State state = event.getState();

        if (state == PlayerFishEvent.State.FISHING) {
            if (hook != null) {
                activeCasts.put(player.getUniqueId(), hook.getUniqueId());
            }
            if (hook != null && hook.getWorld().getEnvironment() == World.Environment.NETHER) {
                lavaFishingService.trackHook(player, hook);
            } else if (hook != null) {
                scheduleWaterNaburaCheck(player, hook);
            }
            return;
        }

        if (state == PlayerFishEvent.State.REEL_IN
                || state == PlayerFishEvent.State.IN_GROUND
                || state == PlayerFishEvent.State.FAILED_ATTEMPT) {
            UUID storedCastId = activeCasts.remove(player.getUniqueId());
            if (lavaFishingService.consumeBitingHook(player.getUniqueId(), hook)) {
                Location loc = hook != null ? hook.getLocation() : player.getLocation();
                UUID castId = hook != null ? hook.getUniqueId() : storedCastId;
                triggerCustomCatch(player, loc, FishHabitat.NETHER_LAVA, castId);
            }
            return;
        }

        if (state == PlayerFishEvent.State.CAUGHT_FISH) {
            UUID storedCastId = activeCasts.remove(player.getUniqueId());
            if (!(event.getCaught() instanceof Item caughtItem)) {
                return;
            }
            Material caughtMat = caughtItem.getItemStack().getType();
            if (!VANILLA_FISH_MATERIALS.contains(caughtMat)) {
                return;
            }
            Location catchLoc = hook != null ? hook.getLocation() : player.getLocation();
            UUID castId = hook != null ? hook.getUniqueId() : storedCastId;
            triggerCustomCatch(player, catchLoc, null, castId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Player p = event.getPlayer();
        Location to = event.getTo();
        if (to == null || to.getWorld() == null) {
            return;
        }
        boolean wasSuspended = afkGuard.isSuspended(p.getUniqueId());
        boolean reset =
                afkGuard.checkMovement(
                        p.getUniqueId(),
                        to.getWorld().getName(),
                        to.getBlockX(),
                        to.getBlockY(),
                        to.getBlockZ(),
                        to.getYaw(),
                        to.getPitch());
        if (reset && wasSuspended) {
            ActionBarOutbox.show("FuguFishing", p, Component.text("§a◆ AFK釣り停止を解除しました"));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        afkGuard.clear(event.getPlayer().getUniqueId());
        activeCasts.remove(event.getPlayer().getUniqueId());
    }

    public void triggerCustomCatch(Player player, Location catchLoc, FishHabitat forcedHabitat) {
        triggerCustomCatch(player, catchLoc, forcedHabitat, null);
    }

    public void triggerCustomCatch(Player player, Location catchLoc, FishHabitat forcedHabitat, UUID castId) {
        if (player == null || !player.hasPermission("fugu.fishing.use")) {
            return;
        }
        if (pullMinigameService.isActive(player.getUniqueId())) {
            ActionBarOutbox.show("FuguFishing", player, Component.text("§e引き上げミニゲーム進行中のため追加魚は見送られました"));
            return;
        }
        AfkFishingGuard.Decision afk = afkGuard.recordCatch(player);
        if (afk.suspended()) {
            if (afk.justSuspended()) {
                player.sendMessage(Component.text("§e[AFK釣り検知] 同一地点・同一視点での連続釣獲のためカスタム魚と大会加算を一時停止しました（移動または視点回転で即解除）"));
            }
            ActionBarOutbox.show("FuguFishing", player, Component.text("§e[AFK停止中] 移動または視点変更でカスタム釣りを再開"));
            return;
        }

        Optional<BaitType> baitOpt = FishingRodHelper.consumeOneBait(player);
        BaitType bait = baitOpt.orElse(null);
        int luckLv = FishingRodHelper.readLuckOfTheSeaLevel(player, config.luckLevelCap());
        FishHabitat habitat = forcedHabitat != null ? forcedHabitat : FishingRodHelper.resolveHabitat(catchLoc);
        World world = catchLoc.getWorld() != null ? catchLoc.getWorld() : player.getWorld();
        long worldTime = world.getTime();
        boolean storm = world.hasStorm();
        boolean thunder = world.isThundering();
        boolean inNabura = naburaService.isInNabura(catchLoc);

        FishCatalog.RolledFish rolled =
                FishCatalog.rollCatch(
                        habitat,
                        worldTime,
                        storm,
                        thunder,
                        luckLv,
                        config.luckLevelCap(),
                        bait,
                        inNabura,
                        ThreadLocalRandom.current());

        boolean minigameEnabled = gameplayService.getPrefs(player.getUniqueId()).minigameEnabled();
        if (rolled.species().rarity().minigameRequired() && minigameEnabled) {
            boolean started =
                    pullMinigameService.begin(
                            player,
                            rolled,
                            (p, r, bonus, success) ->
                                    gameplayService.deliverCaughtFish(p, r, bonus, success, castId));
            if (started) {
                return;
            }
        }
        gameplayService.deliverCaughtFish(player, rolled, 0.0, false, castId);
    }

    private void scheduleWaterNaburaCheck(Player player, FishHook hook) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!player.isOnline() || !hook.isValid() || hook.isDead()) {
                                return;
                            }
                            if (naburaService.isInNabura(hook.getLocation())) {
                                int curWait = hook.getWaitTime();
                                if (curWait > 12) {
                                    hook.setWaitTime(Math.max(10, (int) Math.round(curWait * 0.75)));
                                }
                                ActionBarOutbox.show("FuguFishing", player, Component.text("§b◆ ナブラの中で釣り中！ (Rare以上+10% / 待ち時間-25%)"));
                            }
                        },
                        12L);
    }
}
