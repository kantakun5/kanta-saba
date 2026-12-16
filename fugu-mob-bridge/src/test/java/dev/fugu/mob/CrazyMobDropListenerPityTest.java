package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.gacha.CrazyMobAttemptResult;
import dev.fugu.gacha.FuguGachaPlugin;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.junit.jupiter.api.Test;

/**
 * B-248 CRAZY_MOB (design 5.2): one eligible kill = exactly one
 * {@code resolveCrazyMobTicketAttempt(killer, mobUuid, ticketChance)} call, ticketChance owned by
 * this listener's config; duplicate deaths and ineligible kills never reach FuguGacha; every
 * outcome is handled without a local fallback grant.
 */
class CrazyMobDropListenerPityTest {

    // ---------------------------------------------------------------------------------------------
    // One call per eligible entity, with this listener's configured ticketChance
    // ---------------------------------------------------------------------------------------------

    @Test
    void eligibleCrazyKillCallsResolverOnceWithConfiguredTicketChance() {
        Fixture f = fixture(0.33);
        f.resolver().enqueue(CrazyMobAttemptResult.miss(f.mob().id(), 1));

        CrazyMobAttemptResult result = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());

        assertEquals(CrazyMobAttemptResult.Outcome.MISS, result.outcome());
        assertEquals(1, f.resolver().calls().size(), "exactly one attempt per dead entity");
        RecordingResolver.Call call = f.resolver().calls().get(0);
        assertSame(f.killer.player(), call.killer());
        assertEquals(f.mob().id(), call.mobUuid());
        assertEquals(0.33, call.ticketChance(), "ticketChance is owned by CrazyMobDropListener config");
        assertTrue(f.killer().messages().isEmpty(), "MISS is silent");
    }

    @Test
    void duplicateDeathEventsCallResolverOnlyOnce() {
        Fixture f = fixture(0.15);
        f.resolver().enqueue(CrazyMobAttemptResult.naturalHit(f.mob().id(), List.of("RARE"), 0));

        f.listener().onDeath(deathEvent(f.mob().entity()));
        // Same entity UUID fires again (duplicate death notification).
        f.listener().onDeath(deathEvent(f.mob().entity()));

        assertEquals(1, f.resolver().calls().size());
        assertEquals(1, f.killer().messages().size(), "only the first attempt announces");
        assertTrue(f.killer().messages().get(0).contains("RARE"));
    }

    @Test
    void secondAttemptForSameEntityReturnsDuplicateWithoutCallingResolver() {
        Fixture f = fixture(0.15);
        f.resolver().enqueue(CrazyMobAttemptResult.miss(f.mob().id(), 3));

        CrazyMobAttemptResult first = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());
        CrazyMobAttemptResult second = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());

        assertEquals(CrazyMobAttemptResult.Outcome.MISS, first.outcome());
        assertEquals(CrazyMobAttemptResult.Outcome.DUPLICATE_IGNORED, second.outcome());
        assertEquals(1, f.resolver().calls().size(), "duplicate death must not call FuguGacha again");
    }

    @Test
    void forgetTicketAttemptReleasesClaimSoGachaSideDuplicateCanSurface() {
        // Simulates EntityRemoveEvent(DEATH) cleanup (onRemove) followed by a late re-fire:
        // the local claim is gone, so the attempt reaches FuguGacha again, whose durable
        // crazy:<mobUuid> dedup answers DUPLICATE_IGNORED. That outcome is handled silently.
        Fixture f = fixture(0.15);
        f.resolver().enqueue(CrazyMobAttemptResult.miss(f.mob().id(), 1));
        f.resolver().enqueue(CrazyMobAttemptResult.duplicate(f.mob().id()));

        assertEquals(
                CrazyMobAttemptResult.Outcome.MISS,
                f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player()).outcome());
        f.listener().forgetTicketAttempt(f.mob().id());
        CrazyMobAttemptResult second = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());

        assertEquals(CrazyMobAttemptResult.Outcome.DUPLICATE_IGNORED, second.outcome());
        assertEquals(2, f.resolver().calls().size());
        assertTrue(f.killer().messages().isEmpty());
    }

    // ---------------------------------------------------------------------------------------------
    // Gear lottery idempotency across EntityRemoveEvent(DEATH) (P2-8)
    // ---------------------------------------------------------------------------------------------

    @Test
    void gearDropIsNotDuplicatedWhenDeathReFiresAfterRemoveDeath() {
        // gearChance 1.0 makes the first lottery deterministically hit; the granter seam records
        // grants without constructing ItemStacks off-server.
        GearFixture f = gearFixture(1.0);
        f.resolver().enqueue(CrazyMobAttemptResult.miss(f.mob().id(), 1));
        f.resolver().enqueue(CrazyMobAttemptResult.duplicate(f.mob().id()));

        f.listener().onDeath(deathEvent(f.mob().entity()));
        assertEquals(1, f.granter().grants().size(), "first death rolls and grants gear once");
        assertEquals(f.mob().id(), f.granter().grants().get(0));

        // EntityRemoveEvent(DEATH) releases only the local ticket claim...
        f.listener().onRemove(new EntityRemoveEvent(f.mob().entity(), EntityRemoveEvent.Cause.DEATH));
        // ...so a late duplicate death re-fire for the same UUID reaches FuguGacha again
        // (its durable dedup answers DUPLICATE) but must not re-run the gear lottery.
        f.listener().onDeath(deathEvent(f.mob().entity()));

        assertEquals(2, f.resolver().calls().size(), "re-fire really took the ticket path again");
        assertEquals(
                1,
                f.granter().grants().size(),
                "gear lottery is claimed per entity UUID across EntityRemove(DEATH): no double gear");
    }

    @Test
    void gearClaimSurvivesRemoveDeathButIsBoundedFifo() {
        GearFixture f = gearFixture(0.0);
        UUID mobId = f.mob().id();

        assertTrue(f.listener().claimGearAttempt(mobId), "first gear claim succeeds");
        assertFalse(f.listener().claimGearAttempt(mobId), "second claim for same entity is refused");

        // EntityRemoveEvent(DEATH) releases the ticket claim only; the gear claim stays.
        f.listener().onRemove(new EntityRemoveEvent(f.mob().entity(), EntityRemoveEvent.Cause.DEATH));
        assertFalse(
                f.listener().claimGearAttempt(mobId),
                "gear claim must not be released by EntityRemove(DEATH)");

        // Bounded FIFO: filling past the cap evicts the eldest (this entity) first.
        UUID newest = null;
        for (int i = 0; i < CrazyMobDropListener.MAX_TRACKED_GEAR_ATTEMPTS; i++) {
            newest = UUID.randomUUID();
            assertTrue(f.listener().claimGearAttempt(newest));
        }
        assertFalse(
                f.listener().claimGearAttempt(newest), "recently claimed entity is still guarded");
        assertTrue(
                f.listener().claimGearAttempt(mobId),
                "eldest entry was FIFO-evicted past the 8192 bound, so it can be claimed again");
    }

    // ---------------------------------------------------------------------------------------------
    // Ineligible cases never call the resolver
    // ---------------------------------------------------------------------------------------------

    @Test
    void ineligibleAttemptsReturnIneligibleAndNeverCallResolver() {
        // Rainbow mob (even if it also carries the crazy tag).
        assertIneligibleAttempt(
                fakeMob(Set.of(CrazyMobSpawnListener.TAG, RainbowMobHandler.TAG)),
                fakePlayer(GameMode.SURVIVAL));
        // Non-crazy mob.
        assertIneligibleAttempt(fakeMob(Set.of()), fakePlayer(GameMode.SURVIVAL));
        // Creative / spectator killers.
        assertIneligibleAttempt(
                fakeMob(Set.of(CrazyMobSpawnListener.TAG)), fakePlayer(GameMode.CREATIVE));
        assertIneligibleAttempt(
                fakeMob(Set.of(CrazyMobSpawnListener.TAG)), fakePlayer(GameMode.SPECTATOR));
        // Missing killer.
        assertIneligibleAttempt(fakeMob(Set.of(CrazyMobSpawnListener.TAG)), null);

        // Missing mob.
        Fixture f = fixture(0.15);
        CrazyMobAttemptResult result = f.listener().attemptCrazyMobTicket(null, f.killer().player());
        assertEquals(CrazyMobAttemptResult.Outcome.INELIGIBLE, result.outcome());
        assertEquals(0, f.resolver().calls().size());
    }

    @Test
    void onDeathIneligibleCasesNeverCallResolver() {
        assertDeathEventSkipsResolver(
                fakeMob(Set.of(RainbowMobHandler.TAG)), fakePlayer(GameMode.SURVIVAL));
        assertDeathEventSkipsResolver(fakeMob(Set.of()), fakePlayer(GameMode.SURVIVAL));
        assertDeathEventSkipsResolver(
                fakeMob(Set.of(CrazyMobSpawnListener.TAG)), fakePlayer(GameMode.CREATIVE));
        assertDeathEventSkipsResolver(
                fakeMob(Set.of(CrazyMobSpawnListener.TAG)), fakePlayer(GameMode.SPECTATOR));
        assertDeathEventSkipsResolver(fakeMob(Set.of(CrazyMobSpawnListener.TAG)), null);
    }

    private static void assertIneligibleAttempt(FakeMob mob, FakePlayer killer) {
        Fixture f = fixture(0.15);
        CrazyMobAttemptResult result =
                f.listener()
                        .attemptCrazyMobTicket(mob.entity(), killer == null ? null : killer.player());
        assertEquals(CrazyMobAttemptResult.Outcome.INELIGIBLE, result.outcome());
        assertEquals("crazy:" + mob.id(), result.dedupKey());
        assertEquals(0, f.resolver().calls().size(), "ineligible attempts must not call FuguGacha");
        if (killer != null) {
            assertTrue(killer.messages().isEmpty());
        }
    }

    private static void assertDeathEventSkipsResolver(FakeMob mob, FakePlayer killer) {
        Fixture f = fixture(0.15);
        // The mob's vanilla killer is the (possibly ineligible) fake player.
        mob.setKiller(killer == null ? null : killer.player());
        f.listener().onDeath(deathEvent(mob.entity()));
        assertEquals(0, f.resolver().calls().size(), "ineligible death must not call FuguGacha");
    }

    // ---------------------------------------------------------------------------------------------
    // Outcome branches
    // ---------------------------------------------------------------------------------------------

    @Test
    void naturalHitAnnouncesGrantedRarity() {
        Fixture f = fixture(0.15);
        f.resolver().enqueue(
                CrazyMobAttemptResult.naturalHit(f.mob().id(), List.of("RARE", "COMMON"), 0));

        CrazyMobAttemptResult result = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());

        assertEquals(CrazyMobAttemptResult.Outcome.NATURAL_HIT, result.outcome());
        assertEquals(1, f.killer().messages().size());
        assertTrue(f.killer().messages().get(0).contains("RARE"), f.killer().messages().get(0));
        assertTrue(f.killer().messages().get(0).contains("COMMON"), f.killer().messages().get(0));
        assertTrue(f.killer().messages().get(0).contains("×2"), f.killer().messages().get(0));
    }

    @Test
    void pityHitAnnouncesPityTicket() {
        Fixture f = fixture(0.15);
        f.resolver().enqueue(CrazyMobAttemptResult.pityHit(f.mob().id(), "EPIC"));

        CrazyMobAttemptResult result = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());

        assertEquals(CrazyMobAttemptResult.Outcome.PITY_HIT, result.outcome());
        assertEquals(1, f.killer().messages().size());
        assertTrue(f.killer().messages().get(0).contains("EPIC"), f.killer().messages().get(0));
        assertTrue(
                f.killer().messages().get(0).contains("10体目確定"), f.killer().messages().get(0));
    }

    @Test
    void missDuplicateUnavailableAndIneligibleFromGachaGrantNothingLocally() {
        assertSilentOutcome(CrazyMobAttemptResult.Outcome.MISS, (f) -> CrazyMobAttemptResult.miss(f.mob().id(), 5));
        assertSilentOutcome(
                CrazyMobAttemptResult.Outcome.DUPLICATE_IGNORED,
                (f) -> CrazyMobAttemptResult.duplicate(f.mob().id()));
        assertSilentOutcome(
                CrazyMobAttemptResult.Outcome.UNAVAILABLE,
                (f) -> CrazyMobAttemptResult.unavailable(f.mob().id()));
        assertSilentOutcome(
                CrazyMobAttemptResult.Outcome.INELIGIBLE,
                (f) -> CrazyMobAttemptResult.ineligible(f.mob().id()));
        // Null result from the resolver is normalised to UNAVAILABLE (no legacy fallback grant).
        assertSilentOutcome(CrazyMobAttemptResult.Outcome.UNAVAILABLE, (f) -> null);
    }

    @Test
    void linkageErrorFromOldBuildIsUnavailableAndSilent() {
        Fixture f = fixture(0.15);
        f.resolver().throwLinkageError = true;

        CrazyMobAttemptResult result = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());

        assertEquals(CrazyMobAttemptResult.Outcome.UNAVAILABLE, result.outcome());
        assertEquals(1, f.resolver().calls().size(), "the single attempt was made");
        assertTrue(f.killer().messages().isEmpty(), "no fallback ticket/message on UNAVAILABLE");
    }

    private static void assertSilentOutcome(
            CrazyMobAttemptResult.Outcome expected, java.util.function.Function<Fixture, CrazyMobAttemptResult> factory) {
        Fixture f = fixture(0.15);
        f.resolver().enqueue(factory.apply(f));

        CrazyMobAttemptResult result = f.listener().attemptCrazyMobTicket(f.mob().entity(), f.killer().player());

        assertEquals(expected, result.outcome());
        assertEquals(1, f.resolver().calls().size(), "eligible kill still makes its single attempt");
        assertTrue(
                f.killer().messages().isEmpty(),
                expected + " must grant/announce nothing locally: " + f.killer().messages());
    }

    // ---------------------------------------------------------------------------------------------
    // Fixtures / fakes (Bukkit entities are interfaces; dynamic proxies follow existing test style)
    // ---------------------------------------------------------------------------------------------

    private record Fixture(
            CrazyMobDropListener listener,
            RecordingResolver resolver,
            FakePlayer killer,
            FakeMob mob) {}

    private record GearFixture(
            CrazyMobDropListener listener,
            RecordingResolver resolver,
            FakePlayer killer,
            FakeMob mob,
            RecordingGearGranter granter) {}

    private static GearFixture gearFixture(double gearChance) {
        RecordingResolver resolver = new RecordingResolver();
        RecordingGearGranter granter = new RecordingGearGranter();
        FakePlayer killer = fakePlayer(GameMode.SURVIVAL);
        FakeMob mob = fakeMob(Set.of(CrazyMobSpawnListener.TAG));
        mob.setKiller(killer.player());
        CrazyMobDropListener listener =
                new CrazyMobDropListener(
                        null, config(0.15, gearChance), new CrazyPackTracker(), null, null, resolver, granter);
        return new GearFixture(listener, resolver, killer, mob, granter);
    }

    private static final class RecordingGearGranter implements CrazyMobDropListener.SingleGearGranter {
        private final List<UUID> grants = new ArrayList<>();

        List<UUID> grants() {
            return grants;
        }

        @Override
        public void grant(Player killer, UUID mobUuid) {
            grants.add(mobUuid);
        }
    }

    private static Fixture fixture(double ticketChance) {
        RecordingResolver resolver = new RecordingResolver();
        FakePlayer killer = fakePlayer(GameMode.SURVIVAL);
        FakeMob mob = fakeMob(Set.of(CrazyMobSpawnListener.TAG));
        mob.setKiller(killer.player());
        CrazyMobDropListener listener =
                new CrazyMobDropListener(
                        null, config(ticketChance), new CrazyPackTracker(), null, null, resolver);
        return new Fixture(listener, resolver, killer, mob);
    }

    private static MobBridgeConfig config(double ticketChance) {
        // Keep the independent gear roll out of these ticket-path tests (deterministic).
        return config(ticketChance, 0.0);
    }

    private static MobBridgeConfig config(double ticketChance, double gearChance) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("enabled", true);
        yaml.set("crazy-drops.ticket-chance", ticketChance);
        yaml.set("crazy-drops.gear-chance", gearChance);
        return new MobBridgeConfig(yaml);
    }

    private static EntityDeathEvent deathEvent(LivingEntity mob) {
        DamageSource source =
                (DamageSource)
                        Proxy.newProxyInstance(
                                CrazyMobDropListenerPityTest.class.getClassLoader(),
                                new Class<?>[] {DamageSource.class},
                                (proxy, method, args) -> defaultValue(method.getReturnType()));
        return new EntityDeathEvent(mob, source, new ArrayList<>(), 0);
    }

    private static final class RecordingResolver implements FuguGachaPlugin.CrazyMobTicketResolver {
        record Call(Player killer, UUID mobUuid, double ticketChance) {}

        private final List<Call> calls = new ArrayList<>();
        private final Queue<CrazyMobAttemptResult> queued = new ArrayDeque<>();
        private boolean throwLinkageError;
        private boolean returnNullNext;

        void enqueue(CrazyMobAttemptResult result) {
            // ArrayDeque rejects nulls; a queued null means "resolver returns null next".
            if (result == null) {
                returnNullNext = true;
            } else {
                queued.add(result);
            }
        }

        List<Call> calls() {
            return calls;
        }

        @Override
        public CrazyMobAttemptResult resolve(Player killer, UUID mobUuid, double ticketChance) {
            calls.add(new Call(killer, mobUuid, ticketChance));
            if (throwLinkageError) {
                throw new NoClassDefFoundError("FuguGacha (old build without the CRAZY_MOB hook)");
            }
            if (returnNullNext) {
                returnNullNext = false;
                return null;
            }
            CrazyMobAttemptResult result = queued.poll();
            return result != null ? result : CrazyMobAttemptResult.miss(mobUuid, 1);
        }
    }

    private record FakePlayer(Player player, List<String> messages) {}

    private static FakePlayer fakePlayer(GameMode gameMode) {
        UUID id = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        Player player =
                (Player)
                        Proxy.newProxyInstance(
                                CrazyMobDropListenerPityTest.class.getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getUniqueId" -> {
                                            return id;
                                        }
                                        case "getName" -> {
                                            return "Killer";
                                        }
                                        case "getGameMode" -> {
                                            return gameMode;
                                        }
                                        case "isOnline" -> {
                                            return true;
                                        }
                                        case "isDead" -> {
                                            return false;
                                        }
                                        case "sendMessage" -> {
                                            if (args != null
                                                    && args.length == 1
                                                    && args[0] instanceof String text) {
                                                messages.add(text);
                                            }
                                            return null;
                                        }
                                        case "toString" -> {
                                            return "FakePlayer(" + id + ")";
                                        }
                                        case "hashCode" -> {
                                            return id.hashCode();
                                        }
                                        case "equals" -> {
                                            return proxy == args[0];
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
        return new FakePlayer(player, messages);
    }

    private static final class FakeMob {
        private final UUID id = UUID.randomUUID();
        private final Set<String> tags;
        private Player killer;
        private LivingEntity entity;

        private FakeMob(Set<String> tags) {
            this.tags = tags;
        }

        UUID id() {
            return id;
        }

        void setKiller(Player killer) {
            this.killer = killer;
        }

        LivingEntity entity() {
            if (entity == null) {
                entity =
                        (LivingEntity)
                                Proxy.newProxyInstance(
                                        CrazyMobDropListenerPityTest.class.getClassLoader(),
                                        new Class<?>[] {LivingEntity.class},
                                        (proxy, method, args) -> {
                                            switch (method.getName()) {
                                                case "getUniqueId" -> {
                                                    return id;
                                                }
                                                case "getScoreboardTags" -> {
                                                    return tags;
                                                }
                                                case "getKiller" -> {
                                                    return killer;
                                                }
                                                case "isDead" -> {
                                                    return true;
                                                }
                                                case "isValid" -> {
                                                    return false;
                                                }
                                                case "toString" -> {
                                                    return "FakeMob(" + id + ")";
                                                }
                                                case "hashCode" -> {
                                                    return id.hashCode();
                                                }
                                                case "equals" -> {
                                                    return proxy == args[0];
                                                }
                                                default -> {
                                                    return defaultValue(method.getReturnType());
                                                }
                                            }
                                        });
            }
            return entity;
        }
    }

    private static FakeMob fakeMob(Set<String> tags) {
        return new FakeMob(tags);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }
}
