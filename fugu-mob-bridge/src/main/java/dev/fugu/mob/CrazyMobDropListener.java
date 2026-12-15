package dev.fugu.mob;

import dev.fugu.enchant.FuguEnchantBridgePlugin;
import dev.fugu.enchant.LastPlayerDamager;
import dev.fugu.gacha.CrazyMobAttemptResult;
import dev.fugu.gacha.FuguGachaPlugin;
import dev.fugu.mob.koma.KomaBattleRequest;
import dev.fugu.mob.koma.KomaBattleRules;
import dev.fugu.mob.koma.KomaBattleService;
import dev.fugu.mob.koma.KomaEntry;
import dev.fugu.mob.koma.KomaParticipant;
import dev.fugu.mob.koma.KomaRewardDeliverer;
import dev.fugu.mob.koma.KomaSoftDeps;
import dev.fugu.mob.koma.KomaSourceKind;
import dev.fugu.mob.koma.KomaTier;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Handles single crazy mob drops (ticket 15%, crazy gear 2%) and pack-wipeout mini Koma Battles. */
public final class CrazyMobDropListener implements Listener {
    /** Upper bound for the local one-attempt-per-entity guard (FIFO eviction beyond this). */
    static final int MAX_TRACKED_TICKET_ATTEMPTS = 8192;

    /** Upper bound for the local one-gear-lottery-per-entity guard (FIFO eviction beyond this). */
    static final int MAX_TRACKED_GEAR_ATTEMPTS = 8192;

    /**
     * Test seam replacing the whole single-mob gear grant (roll + delivery + announcement);
     * {@code null} in production, where {@link CrazyGearCatalog} + {@link KomaRewardDeliverer}
     * are used. Mirrors the {@link #ticketResolver} seam: the concrete deliverer is final and
     * gear construction needs a live server, so tests cannot substitute it directly.
     */
    @FunctionalInterface
    interface SingleGearGranter {
        void grant(Player killer, UUID mobUuid);
    }

    private final JavaPlugin plugin;
    private final MobBridgeConfig config;
    private final CrazyPackTracker packTracker;
    private final KomaBattleService komaService;
    private final KomaRewardDeliverer deliverer;
    /** Test seam; {@code null} in production, where the live FuguGacha plugin is looked up per kill. */
    private final FuguGachaPlugin.CrazyMobTicketResolver ticketResolver;
    /**
     * Mob UUIDs whose ticket attempt was already claimed by this listener instance. Bukkit death
     * events are delivered on the main thread, so no synchronisation is required. Entries are
     * dropped on {@code EntityRemoveEvent(DEATH)} and FIFO-evicted past
     * {@link #MAX_TRACKED_TICKET_ATTEMPTS}; the durable {@code crazy:<mobUuid>} dedup in
     * FuguGacha remains the cross-restart authority.
     */
    private final Set<UUID> ticketAttemptedMobIds = new LinkedHashSet<>();

    /** Test seam for the single-mob gear grant; {@code null} in production (see {@link SingleGearGranter}). */
    private final SingleGearGranter singleGearGranter;

    /**
     * Mob UUIDs whose single-gear lottery was already claimed by this listener instance. Unlike
     * the ticket claim, entries are intentionally <em>not</em> dropped on
     * {@code EntityRemoveEvent(DEATH)}: a late duplicate death re-fire for the same entity after
     * removal must not re-run the gear lottery (the ticket claim is released there so the
     * FuguGacha-side durable dedup can surface, but the gear grant has no such durable guard).
     * Bounded by FIFO eviction past {@link #MAX_TRACKED_GEAR_ATTEMPTS}.
     */
    private final Set<UUID> gearAttemptedMobIds = new LinkedHashSet<>();

    public CrazyMobDropListener(
            JavaPlugin plugin,
            MobBridgeConfig config,
            CrazyPackTracker packTracker,
            KomaBattleService komaService,
            KomaRewardDeliverer deliverer) {
        this(plugin, config, packTracker, komaService, deliverer, null);
    }

    CrazyMobDropListener(
            JavaPlugin plugin,
            MobBridgeConfig config,
            CrazyPackTracker packTracker,
            KomaBattleService komaService,
            KomaRewardDeliverer deliverer,
            FuguGachaPlugin.CrazyMobTicketResolver ticketResolver) {
        this(plugin, config, packTracker, komaService, deliverer, ticketResolver, null);
    }

    CrazyMobDropListener(
            JavaPlugin plugin,
            MobBridgeConfig config,
            CrazyPackTracker packTracker,
            KomaBattleService komaService,
            KomaRewardDeliverer deliverer,
            FuguGachaPlugin.CrazyMobTicketResolver ticketResolver,
            SingleGearGranter singleGearGranter) {
        this.plugin = plugin;
        this.config = config;
        this.packTracker = packTracker;
        this.komaService = komaService;
        this.deliverer = deliverer;
        this.ticketResolver = ticketResolver;
        this.singleGearGranter = singleGearGranter;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!config.enabled() || !(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        Player attacker = resolveAttacker(event);
        if (attacker == null || !isEligibleGameMode(attacker.getGameMode())) {
            return;
        }
        packTracker.recordDamage(
                victim.getUniqueId(),
                attacker.getUniqueId(),
                attacker.getName(),
                event.getFinalDamage());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        LivingEntity mob = event.getEntity();
        if (mob.getScoreboardTags().contains(RainbowMobHandler.TAG)) {
            return;
        }
        boolean isCrazy = mob.getScoreboardTags().contains(CrazyMobSpawnListener.TAG);
        Player killer = resolveKiller(mob);
        boolean eligibleKiller = killer != null && isEligibleGameMode(killer.getGameMode());

        if (isCrazy && eligibleKiller) {
            handleSingleCrazyDrops(mob, killer);
        }

        CrazyPackTracker.PackClearResult cleared =
                packTracker.onMobDeath(
                        mob.getUniqueId(),
                        eligibleKiller ? killer.getUniqueId() : null,
                        eligibleKiller ? killer.getName() : null);
        if (cleared != null && !cleared.contributors().isEmpty()) {
            launchPackKomaBattle(cleared);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (event.getCause() == EntityRemoveEvent.Cause.DEATH) {
            // The entity is gone for good; release its local ticket-attempt claim. Any late
            // duplicate death re-fire is still deduped durably by FuguGacha (crazy:<mobUuid>).
            // The gear-attempt claim is intentionally retained (see gearAttemptedMobIds): the
            // gear lottery has no durable dedup, so it must stay claimed per entity UUID.
            if (event.getEntity() instanceof LivingEntity dead) {
                forgetTicketAttempt(dead.getUniqueId());
            }
            return;
        }
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity mob)) {
            return;
        }
        CrazyPackTracker.PackClearResult cleared = packTracker.onMobRemoved(mob.getUniqueId());
        if (cleared != null && !cleared.contributors().isEmpty()) {
            launchPackKomaBattle(cleared);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTransform(EntityTransformEvent event) {
        if (!(event.getEntity() instanceof LivingEntity oldMob)
                || !(event.getTransformedEntity() instanceof LivingEntity newMob)) {
            return;
        }
        if (oldMob.getScoreboardTags().contains(CrazyMobSpawnListener.TAG)) {
            newMob.addScoreboardTag(CrazyMobSpawnListener.TAG);
        }
        packTracker.onMobTransformed(oldMob.getUniqueId(), newMob);
    }

    private void handleSingleCrazyDrops(LivingEntity mob, Player killer) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        MobBridgeConfig.CrazyDropsConfig drops = config.crazyDrops();
        String encounterTag = "crazy:" + mob.getUniqueId();

        // B-248 CRAZY_MOB (design 5.2): exactly one integrated attempt per eligible kill.
        // ticketChance is owned here (config) and passed in regardless of the roll outcome;
        // FuguGacha completes the natural roll, miss increment, pity firing and delivery.
        // The legacy separate lottery + KomaSoftDeps fallback delivery is removed: on
        // UNAVAILABLE/INELIGIBLE/DUPLICATE this path grants nothing locally.
        boolean duplicateDeathReFire = ticketAttemptedMobIds.contains(mob.getUniqueId());
        CrazyMobAttemptResult ticketResult = attemptCrazyMobTicket(mob, killer);
        if (duplicateDeathReFire
                && ticketResult != null
                && ticketResult.outcome() == CrazyMobAttemptResult.Outcome.DUPLICATE_IGNORED) {
            // Local duplicate death re-fire for this entity: no second ticket attempt, no
            // gear re-roll. (A FuguGacha-side DUPLICATE without a local claim still rolls gear
            // the first time, which is this listener's independent drop — but only once per
            // entity UUID, see claimGearAttempt below.)
            return;
        }

        // Exactly one gear lottery per entity UUID, claimed before the roll so a miss also
        // consumes it. The claim survives EntityRemoveEvent(DEATH) (which releases only the
        // ticket claim), so a late duplicate death re-fire after removal — where the ticket
        // path reaches FuguGacha's DUPLICATE and would otherwise fall through to here —
        // cannot re-roll or double-grant gear.
        if (!claimGearAttempt(mob.getUniqueId())) {
            return;
        }
        if (rng.nextDouble() < drops.gearChance()) {
            if (singleGearGranter != null) {
                singleGearGranter.grant(killer, mob.getUniqueId());
            } else {
                ItemStack gear = CrazyGearCatalog.rollGear(CrazyGearCatalog.Tier.SINGLE, rng);
                boolean pending =
                        deliverer.deliverItemOrPending(
                                killer, killer.getUniqueId(), encounterTag + ":g", "イカれ装備", gear);
                killer.sendMessage(
                        "§d§l✦ レアドロップ！ §r専用イカれ装備を入手！"
                                + (pending ? " §e(保留: /loot claim)" : ""));
                killer.playSound(killer.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.3f);
            }
        }
    }

    /**
     * Runs the single integrated CRAZY_MOB ticket attempt for one dead entity (design 5.2).
     *
     * <p>Eligibility is re-checked here (defence in depth on top of the {@code onDeath} gates):
     * rainbow mobs, non-crazy mobs, creative/spectator killers and missing killer/mob never reach
     * FuguGacha. A second death event for the same entity UUID is claimed locally and returns
     * {@code DUPLICATE_IGNORED} without calling FuguGacha again. The configured
     * {@code ticketChance} is passed through unchanged on the (single) first attempt.
     */
    CrazyMobAttemptResult attemptCrazyMobTicket(LivingEntity mob, Player killer) {
        UUID mobUuid = mob == null ? null : mob.getUniqueId();
        if (mob == null
                || killer == null
                || config == null
                || !config.enabled()
                || mobUuid == null) {
            return CrazyMobAttemptResult.ineligible(mobUuid);
        }
        Set<String> tags = mob.getScoreboardTags();
        if (tags != null && tags.contains(RainbowMobHandler.TAG)) {
            return CrazyMobAttemptResult.ineligible(mobUuid);
        }
        if (tags == null || !tags.contains(CrazyMobSpawnListener.TAG)) {
            return CrazyMobAttemptResult.ineligible(mobUuid);
        }
        if (!isEligibleGameMode(killer.getGameMode())) {
            return CrazyMobAttemptResult.ineligible(mobUuid);
        }
        if (!claimTicketAttempt(mobUuid)) {
            return CrazyMobAttemptResult.duplicate(mobUuid);
        }
        double ticketChance = config.crazyDrops().ticketChance();
        CrazyMobAttemptResult result;
        try {
            result =
                    ticketResolver != null
                            ? ticketResolver.resolve(killer, mobUuid, ticketChance)
                            : resolveViaGachaPlugin(killer, mobUuid, ticketChance);
        } catch (LinkageError | RuntimeException ex) {
            // Old FuguGacha build without the hook (or a broken resolver): UNAVAILABLE, no fallback.
            result = CrazyMobAttemptResult.unavailable(mobUuid);
        }
        if (result == null) {
            result = CrazyMobAttemptResult.unavailable(mobUuid);
        }
        handleCrazyMobTicketResult(killer, result);
        return result;
    }

    /**
     * Per-outcome handling of a completed attempt. Ticket delivery itself is owned by FuguGacha
     * (durable entitlement / {@code PENDING_DELIVERY}); this listener only announces hits.
     * MISS / DUPLICATE_IGNORED / UNAVAILABLE / INELIGIBLE are intentionally silent and grant
     * nothing here — in particular there is no legacy local fallback grant on UNAVAILABLE.
     */
    void handleCrazyMobTicketResult(Player killer, CrazyMobAttemptResult result) {
        if (killer == null || result == null) {
            return;
        }
        String rarityLabel =
                result.naturalTicketRarities().isEmpty()
                        ? ""
                        : " §7[" + String.join(", ", result.naturalTicketRarities()) + "§7]";
        switch (result.outcome()) {
            case NATURAL_HIT -> killer.sendMessage(
                    "§e✦ イカれモブ討伐！ §fガチャチケット"
                            + rarityLabel
                            + " §7×"
                            + result.grantedCount());
            case PITY_HIT -> killer.sendMessage(
                    "§e✦ イカれモブ討伐！ §fガチャチケット"
                            + rarityLabel
                            + " §7×"
                            + result.grantedCount()
                            + " §6(10体目確定)");
            default -> {
                // MISS, DUPLICATE_IGNORED, UNAVAILABLE, INELIGIBLE: no message, no local grant.
            }
        }
    }

    private CrazyMobAttemptResult resolveViaGachaPlugin(
            Player killer, UUID mobUuid, double ticketChance) {
        if (plugin == null) {
            return CrazyMobAttemptResult.unavailable(mobUuid);
        }
        try {
            var server = plugin.getServer();
            if (server == null || server.getPluginManager() == null) {
                return CrazyMobAttemptResult.unavailable(mobUuid);
            }
            Plugin gachaPlugin = server.getPluginManager().getPlugin("FuguGacha");
            if (!(gachaPlugin instanceof FuguGachaPlugin gacha) || !gachaPlugin.isEnabled()) {
                return CrazyMobAttemptResult.unavailable(mobUuid);
            }
            CrazyMobAttemptResult result =
                    gacha.resolveCrazyMobTicketAttempt(killer, mobUuid, ticketChance);
            return result == null ? CrazyMobAttemptResult.unavailable(mobUuid) : result;
        } catch (LinkageError | RuntimeException ex) {
            return CrazyMobAttemptResult.unavailable(mobUuid);
        }
    }

    private boolean claimTicketAttempt(UUID mobUuid) {
        return claimInBoundedFifo(ticketAttemptedMobIds, mobUuid, MAX_TRACKED_TICKET_ATTEMPTS);
    }

    boolean claimGearAttempt(UUID mobUuid) {
        return claimInBoundedFifo(gearAttemptedMobIds, mobUuid, MAX_TRACKED_GEAR_ATTEMPTS);
    }

    /** Claims {@code mobUuid} in a bounded FIFO set; {@code false} when already claimed. */
    private static boolean claimInBoundedFifo(Set<UUID> claimed, UUID mobUuid, int maxTracked) {
        if (mobUuid == null || claimed.contains(mobUuid)) {
            return false;
        }
        claimed.add(mobUuid);
        while (claimed.size() > maxTracked) {
            Iterator<UUID> eldest = claimed.iterator();
            if (!eldest.hasNext()) {
                break;
            }
            eldest.next();
            eldest.remove();
        }
        return true;
    }

    void forgetTicketAttempt(UUID mobUuid) {
        if (mobUuid != null) {
            ticketAttemptedMobIds.remove(mobUuid);
        }
    }

    private void launchPackKomaBattle(CrazyPackTracker.PackClearResult cleared) {
        List<KomaParticipant> participants = new ArrayList<>();
        List<CrazyPackTracker.Contributor> contribs = cleared.contributors();
        for (int i = 0; i < contribs.size(); i++) {
            CrazyPackTracker.Contributor c = contribs.get(i);
            boolean mvp = i == 0 && contribs.size() >= 2;
            participants.add(
                    new KomaParticipant(
                            c.playerId(),
                            c.playerName(),
                            mvp ? 1.15 : 1.0,
                            mvp ? "最多ダメ" : null));
        }
        boolean soloDraft = participants.size() == 1;
        List<KomaEntry> entries =
                buildPackEntries(participants.size(), soloDraft, ThreadLocalRandom.current());
        MobBridgeConfig.KomaBattleConfig kb = config.komaBattle();
        komaService.startBattle(
                new KomaBattleRequest(
                        "pack:" + cleared.packId(),
                        "§6§lイカれパック全滅報酬",
                        KomaSourceKind.CRAZY_PACK,
                        participants,
                        entries,
                        0,
                        kb.selectSeconds(),
                        kb.reselectSeconds(),
                        kb.consolationCoins(),
                        kb.consolationProofs(),
                        soloDraft));
    }

    static List<KomaEntry> buildPackEntries(
            int participantCount, boolean soloDraft, RandomGenerator rng) {
        int count = KomaBattleRules.totalEntryCount(participantCount, soloDraft);
        int bonusPct = KomaBattleRules.multiBonusPercent(participantCount);
        int maxGrand = KomaBattleRules.maxGrandSlots(participantCount, soloDraft);
        int grandPlaced = 0;
        List<KomaEntry> entries = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            KomaTier tier;
            if (soloDraft) {
                tier = i == 0 ? KomaTier.GRAND : i == 1 ? KomaTier.MEDIUM : KomaTier.SMALL;
            } else {
                double grandChance = Math.min(0.65, 0.25 + bonusPct / 100.0);
                if (grandPlaced < maxGrand && (i == 0 || rng.nextDouble() < grandChance)) {
                    tier = KomaTier.GRAND;
                } else if (rng.nextDouble() < 0.55) {
                    tier = KomaTier.MEDIUM;
                } else {
                    tier = KomaTier.SMALL;
                }
            }
            if (tier == KomaTier.GRAND) {
                grandPlaced++;
            }
            entries.add(createPackEntry("pack_" + i, tier, rng));
        }
        return List.copyOf(entries);
    }

    private static KomaEntry createPackEntry(String id, KomaTier tier, RandomGenerator rng) {
        return switch (tier) {
            case GRAND -> {
                if (rng.nextDouble() < 0.65) {
                    ItemStack gear = CrazyGearCatalog.rollGear(CrazyGearCatalog.Tier.PACK_BOSS, rng);
                    yield new KomaEntry(
                            id,
                            KomaTier.GRAND,
                            "§5§l頭目イカれ装備",
                            gear,
                            gear,
                            120 + rng.nextInt(81),
                            1,
                            null,
                            0,
                            0,
                            false,
                            List.of("§7Lv.150〜500（上振れ〜900）の頭目装備！"));
                }
                String rarity = rng.nextBoolean() ? "EPIC" : "RARE";
                ItemStack icon = KomaSoftDeps.createGachaTicket(rarity, 1);
                yield new KomaEntry(
                        id,
                        KomaTier.GRAND,
                        "§d§l" + rarity + " ガチャチケット",
                        icon,
                        null,
                        150,
                        1,
                        rarity,
                        1,
                        0,
                        false,
                        List.of("§7パック全滅の大当たりチケット！"));
            }
            case MEDIUM -> {
                int roll = rng.nextInt(3);
                if (roll == 0) {
                    ItemStack potion = KomaSoftDeps.createRandomExtremePotion(rng, 2);
                    if (potion != null) {
                        yield new KomaEntry(
                                id,
                                KomaTier.MEDIUM,
                                "§d極端ポーション ×2",
                                potion,
                                potion,
                                80,
                                0,
                                null,
                                0,
                                0,
                                false,
                                List.of("§7強力な特殊ポーション 2 本セット"));
                    }
                }
                String rarity = roll == 1 ? "RARE" : "UNCOMMON";
                int cnt = "UNCOMMON".equals(rarity) ? 2 : 1;
                ItemStack icon = KomaSoftDeps.createGachaTicket(rarity, cnt);
                yield new KomaEntry(
                        id,
                        KomaTier.MEDIUM,
                        "§a" + rarity + " チケット ×" + cnt,
                        icon,
                        null,
                        80,
                        0,
                        rarity,
                        cnt,
                        0,
                        false,
                        List.of("§7中当たりチケット報酬"));
            }
            case SMALL -> {
                int roll = rng.nextInt(3);
                if (roll == 0) {
                    ItemStack potion = KomaSoftDeps.createRandomExtremePotion(rng, 1);
                    if (potion != null) {
                        yield new KomaEntry(
                                id,
                                KomaTier.SMALL,
                                "§b極端ポーション ×1",
                                potion,
                                potion,
                                40,
                                0,
                                null,
                                0,
                                0,
                                false,
                                List.of("§7特殊ポーション 1 本"));
                    }
                }
                if (roll == 1) {
                    ItemStack icon = KomaSoftDeps.createGachaTicket("COMMON", 2);
                    yield new KomaEntry(
                            id,
                            KomaTier.SMALL,
                            "§7COMMON チケット ×2",
                            icon,
                            null,
                            40,
                            0,
                            "COMMON",
                            2,
                            0,
                            false,
                            List.of("§7小当たりチケット ×2"));
                }
                Material mat =
                        rng.nextBoolean()
                                ? Material.DIAMOND
                                : rng.nextBoolean() ? Material.EMERALD : Material.GOLDEN_APPLE;
                int amt = mat == Material.DIAMOND ? 3 : mat == Material.EMERALD ? 5 : 2;
                ItemStack matStack = new ItemStack(mat, amt);
                yield new KomaEntry(
                        id,
                        KomaTier.SMALL,
                        "§bレア素材束 (" + mat.name() + " ×" + amt + ")",
                        matStack,
                        matStack,
                        40,
                        0,
                        null,
                        0,
                        0,
                        false,
                        List.of("§7探索に役立つ素材セット"));
            }
        };
    }

    /**
     * Weighted single-mob ticket roll: DIRT 45 / POTETO 30 / COMMON 15 / UNCOMMON 8 / RARE 2.
     * Retained as the documented ratio reference (and exercised by existing tests); the CRAZY_MOB
     * ticket rarity itself is now rolled inside FuguGacha via {@code resolveCrazyMobTicketAttempt}.
     */
    static String rollSingleTicketRarity(RandomGenerator rng) {
        int roll = rng.nextInt(100);
        if (roll < 45) {
            return "DIRT";
        }
        if (roll < 75) {
            return "POTETO";
        }
        if (roll < 90) {
            return "COMMON";
        }
        if (roll < 98) {
            return "UNCOMMON";
        }
        return "RARE";
    }

    static boolean isEligibleGameMode(GameMode mode) {
        return mode != null && mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR;
    }

    private Player resolveKiller(LivingEntity mob) {
        if (plugin != null) {
            try {
                var server = plugin.getServer();
                var manager = server == null ? null : server.getPluginManager();
                var enchant = manager == null ? null : manager.getPlugin("FuguEnchantBridge");
                if (enchant instanceof FuguEnchantBridgePlugin && enchant.isEnabled()) {
                    return LastPlayerDamager.resolve(mob);
                }
            } catch (LinkageError | RuntimeException ignored) {
                // Fall through to the vanilla killer below.
            }
        }
        Player killer = mob.getKiller();
        return killer != null && killer.isOnline() ? killer : null;
    }

    private static Player resolveAttacker(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player p) {
            return p;
        }
        if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) {
            return p;
        }
        return null;
    }
}
