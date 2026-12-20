package dev.fugu.qol.feature.b243c3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import dev.fugu.qol.feature.b243c3.B243c3VillagerGuard.PickupDecision;
import dev.fugu.qol.feature.b243c3.B243c3VillagerGuard.Signals;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/** VillagerInABukkit guard: trader/custom 100% protection, sneak rule, dispenser, area rules. */
class B243c3VillagerGuardTest {

    // ---------- dummy dynamic events ----------

    abstract static class DummyEvent extends Event implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private boolean cancelled;

        @Override
        public void setCancelled(boolean cancel) {
            this.cancelled = cancel;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    static final class DummyPickupEvent extends DummyEvent {
        private final Entity entity;
        private final Player player;
        private final Location location;

        DummyPickupEvent(Entity entity, Player player, Location location) {
            this.entity = entity;
            this.player = player;
            this.location = location;
        }

        public Entity getEntity() {
            return entity;
        }

        public Player getPlayer() {
            return player;
        }

        public Location getLocation() {
            return location;
        }
    }

    static final class DummyDispenserPickupEvent extends DummyEvent {
        private final Entity entity;
        private final Object dispenser;
        private final Location location;

        DummyDispenserPickupEvent(Entity entity, Object dispenser, Location location) {
            this.entity = entity;
            this.dispenser = dispenser;
            this.location = location;
        }

        public Entity getEntity() {
            return entity;
        }

        public Object getDispenser() {
            return dispenser;
        }

        public Location getLocation() {
            return location;
        }
    }

    static final class DummyPlaceEvent extends DummyEvent {
        private final Entity entity;
        private final Player player;
        private final Location location;

        DummyPlaceEvent(Entity entity, Player player, Location location) {
            this.entity = entity;
            this.player = player;
            this.location = location;
        }

        public Entity getEntity() {
            return entity;
        }

        public Player getPlayer() {
            return player;
        }

        public Location getLocation() {
            return location;
        }
    }

    // ---------- fakes ----------

    static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == float.class) {
            return 0f;
        }
        return null;
    }

    static World fakeWorld(String name) {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                B243c3VillagerGuardTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> id;
                    case "getBlockAt" -> null;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Location fakeLocation(String worldName) {
        return new Location(fakeWorld(worldName), 1, 64, 2);
    }

    static final class FakePlayer {
        final UUID id = UUID.randomUUID();
        boolean op;
        boolean sneaking;
        final Location location;
        final List<String> messages = new ArrayList<>();

        FakePlayer(Location location) {
            this.location = location;
        }

        Player asPlayer() {
            return (Player) Proxy.newProxyInstance(
                    B243c3VillagerGuardTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "isOp" -> op;
                        case "isSneaking" -> sneaking;
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "hasPermission" -> false;
                        case "sendMessage" -> {
                            if (args != null && args.length > 0 && args[0] instanceof String text) {
                                messages.add(text);
                            }
                            yield null;
                        }
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    static Entity fakeEntity(Set<NamespacedKey> pdcKeys, Set<String> tags, boolean invulnerable, Location loc) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                B243c3VillagerGuardTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKeys" -> pdcKeys;
                    case "get" -> null;
                    case "has" -> false;
                    default -> defaultValue(method.getReturnType());
                });
        UUID id = UUID.randomUUID();
        return (Entity) Proxy.newProxyInstance(
                B243c3VillagerGuardTest.class.getClassLoader(),
                new Class<?>[] {Entity.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isInvulnerable" -> invulnerable;
                    case "getPersistentDataContainer" -> pdc;
                    case "getScoreboardTags" -> tags;
                    case "getLocation" -> loc;
                    case "getWorld" -> loc == null ? null : loc.getWorld();
                    case "isValid" -> true;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static B243c3ProtectionLookup lookupReturning(Verdict verdict) {
        return new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, org.bukkit.block.Block block, UUID actorId,
                            boolean signShopAdmin) {
                        return verdict;
                    }
                },
                () -> null);
    }

    static Signals signalsWith(Set<String> namespaces, Set<String> keys, Set<String> tags) {
        return new Signals(false, false, true, false, namespaces, keys, tags, false);
    }

    // ---------- pure predicates ----------

    @Test
    void pdcNamespaceRuleCoversFuguAndCustomNpcPluginsButNotNaturalMarkers() {
        // Fugu namespaces (all protected).
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("fuguvillagerbridge"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("fugurpg"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("fuguraid"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("fugulounge"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("fuguplayerux"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("fugucore"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("FuguQol"));
        // Known custom-NPC plugin namespaces.
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("mythicmobs"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("BetterModel"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("citizens"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("fancynpcs"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcNamespace("znpcs"));
        // Natural-spawn markers must NOT protect (zombie villagers can carry them).
        assertFalse(B243c3VillagerGuard.isProtectedPdcNamespace("levelledmobs"));
        assertFalse(B243c3VillagerGuard.isProtectedPdcNamespace("jobs"));
        assertFalse(B243c3VillagerGuard.isProtectedPdcNamespace("villagerinabucket"));
        assertFalse(B243c3VillagerGuard.isProtectedPdcNamespace("minecraft"));
        assertFalse(B243c3VillagerGuard.isProtectedPdcNamespace(null));
    }

    @Test
    void pdcKeyAndTagRules() {
        assertTrue(B243c3VillagerGuard.isProtectedPdcKey("trader_id"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcKey("NPC_ID"));
        assertTrue(B243c3VillagerGuard.isProtectedPdcKey(" shop_id "));
        assertFalse(B243c3VillagerGuard.isProtectedPdcKey("pet_owner"));
        assertFalse(B243c3VillagerGuard.isProtectedPdcKey("coupler"));
        assertFalse(B243c3VillagerGuard.isProtectedPdcKey(null));

        assertTrue(B243c3VillagerGuard.isProtectedScoreboardTag("fugu_trader"));
        assertTrue(B243c3VillagerGuard.isProtectedScoreboardTag("FuguPet"));
        assertTrue(B243c3VillagerGuard.isProtectedScoreboardTag("trader"));
        assertTrue(B243c3VillagerGuard.isProtectedScoreboardTag("NPC"));
        assertFalse(B243c3VillagerGuard.isProtectedScoreboardTag("villager"));
        assertFalse(B243c3VillagerGuard.isProtectedScoreboardTag("fuguarded".substring(0, 3)));
        assertFalse(B243c3VillagerGuard.isProtectedScoreboardTag(null));
    }

    @Test
    void customProtectionCoversEverySignalArm() {
        assertFalse(B243c3VillagerGuard.isCustomProtected(Signals.plain()));
        // trader_id / pet PDC via DirectEntityProtection flag (incl. invulnerable traders).
        assertTrue(B243c3VillagerGuard.isCustomProtected(
                new Signals(false, true, true, false, Set.of(), Set.of(), Set.of(), false)));
        // AI-disabled custom NPC.
        assertTrue(B243c3VillagerGuard.isCustomProtected(
                new Signals(false, false, false, false, Set.of(), Set.of(), Set.of(), false)));
        // Unreadable signals fail closed.
        assertTrue(B243c3VillagerGuard.isCustomProtected(
                new Signals(false, false, true, true, Set.of(), Set.of(), Set.of(), false)));
        assertTrue(B243c3VillagerGuard.isCustomProtected(
                new Signals(false, false, true, false, Set.of(), Set.of(), Set.of(), true)));
        assertTrue(B243c3VillagerGuard.isCustomProtected(null));
        assertTrue(B243c3VillagerGuard.isCustomProtected(
                new Signals(true, false, true, false, Set.of(), Set.of(), Set.of(), false)));
        // PDC namespaces / keys / tags.
        assertTrue(B243c3VillagerGuard.isCustomProtected(signalsWith(Set.of("fugurpg"), Set.of(), Set.of())));
        assertTrue(B243c3VillagerGuard.isCustomProtected(signalsWith(Set.of(), Set.of("trader_id"), Set.of())));
        assertTrue(B243c3VillagerGuard.isCustomProtected(signalsWith(Set.of(), Set.of("shop_id"), Set.of())));
        assertTrue(B243c3VillagerGuard.isCustomProtected(signalsWith(Set.of(), Set.of(), Set.of("trader"))));
        // Natural zombie villager markers stay pickable.
        assertFalse(B243c3VillagerGuard.isCustomProtected(
                signalsWith(Set.of("levelledmobs", "jobs"), Set.of("level"), Set.of("levelledmobs"))));
    }

    @Test
    void pickupDecisionOrderAndMessages() {
        Signals plain = Signals.plain();
        Signals custom = new Signals(false, true, true, false, Set.of(), Set.of(), Set.of(), false);

        PickupDecision customSneak = B243c3VillagerGuard.decidePickup(custom, true, false);
        assertTrue(customSneak.cancel());
        assertEquals(B243c3VillagerGuard.MSG_CUSTOM_PROTECTED, customSneak.message());

        PickupDecision customNoSneak = B243c3VillagerGuard.decidePickup(custom, false, true);
        assertTrue(customNoSneak.cancel());
        assertEquals(null, customNoSneak.message(), "custom cancel is silent without sneaking");

        PickupDecision areaSneak = B243c3VillagerGuard.decidePickup(plain, true, true);
        assertTrue(areaSneak.cancel());
        assertEquals(B243c3VillagerGuard.MSG_PROTECTED_AREA, areaSneak.message());

        PickupDecision areaNoSneak = B243c3VillagerGuard.decidePickup(plain, false, true);
        assertTrue(areaNoSneak.cancel());
        assertEquals(null, areaNoSneak.message());

        PickupDecision noSneak = B243c3VillagerGuard.decidePickup(plain, false, false);
        assertTrue(noSneak.cancel(), "non-sneaking pickup is silently cancelled (trade GUI preserved)");
        assertEquals(null, noSneak.message());

        PickupDecision allowed = B243c3VillagerGuard.decidePickup(plain, true, false);
        assertFalse(allowed.cancel());
        assertEquals(null, allowed.message());
    }

    // ---------- live dynamic handlers ----------

    @Test
    void traderWithTraderIdPdcIsRefusedEvenForOp() {
        Location loc = fakeLocation("world");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));
        Entity trader = fakeEntity(
                Set.of(NamespacedKey.fromString("fuguvillagerbridge:trader_id")),
                Set.of(), false, loc);
        FakePlayer fake = new FakePlayer(loc);
        fake.op = true;
        fake.sneaking = true;
        Player op = fake.asPlayer();
        DummyPickupEvent event = new DummyPickupEvent(trader, op, loc);
        guard.handlePickup(event);
        assertTrue(event.isCancelled(), "3D trader must never be bucketed, OP included");
        assertEquals(List.of(B243c3VillagerGuard.MSG_CUSTOM_PROTECTED), fake.messages);
    }

    @Test
    void invulnerableAndTagMarkedEntitiesAreRefused() {
        Location loc = fakeLocation("world");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));
        FakePlayer fake = new FakePlayer(loc);
        fake.sneaking = true;
        Player player = fake.asPlayer();

        DummyPickupEvent invulnerable = new DummyPickupEvent(fakeEntity(Set.of(), Set.of(), true, loc), player, loc);
        guard.handlePickup(invulnerable);
        assertTrue(invulnerable.isCancelled());

        DummyPickupEvent tagged = new DummyPickupEvent(
                fakeEntity(Set.of(), Set.of("fugu_npc"), false, loc), player, loc);
        guard.handlePickup(tagged);
        assertTrue(tagged.isCancelled());
    }

    @Test
    void plainVillagerNeedsSneakAndSneakingPickupIsAllowedInUnownedArea() {
        Location loc = fakeLocation("world");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));
        Entity plain = fakeEntity(Set.of(), Set.of(), false, loc);

        FakePlayer walking = new FakePlayer(loc);
        walking.sneaking = false;
        DummyPickupEvent denied = new DummyPickupEvent(plain, walking.asPlayer(), loc);
        guard.handlePickup(denied);
        assertTrue(denied.isCancelled(), "non-sneaking right-click cancels silently");
        assertTrue(walking.messages.isEmpty(), "no message: vanilla trade GUI must open instead");

        FakePlayer sneaking = new FakePlayer(loc);
        sneaking.sneaking = true;
        DummyPickupEvent allowed = new DummyPickupEvent(plain, sneaking.asPlayer(), loc);
        guard.handlePickup(allowed);
        assertFalse(allowed.isCancelled());
        assertTrue(sneaking.messages.isEmpty());
    }

    @Test
    void levelledmobsZombieVillagerIsAllowedWhileSneaking() {
        Location loc = fakeLocation("world");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));
        Entity zombie = fakeEntity(
                Set.of(
                        NamespacedKey.fromString("levelledmobs:level"),
                        NamespacedKey.fromString("jobs:job")),
                Set.of("levelledmobs"), false, loc);
        FakePlayer sneaking = new FakePlayer(loc);
        sneaking.sneaking = true;
        DummyPickupEvent event = new DummyPickupEvent(zombie, sneaking.asPlayer(), loc);
        guard.handlePickup(event);
        assertFalse(event.isCancelled(), "natural markers must not block zombie-villager pickup");
    }

    @Test
    void protectedAreaPickupIsRefusedWithMessageWhileSneaking() {
        Location loc = fakeLocation("world");
        FakePlayer sneaking = new FakePlayer(loc);
        sneaking.sneaking = true;
        Entity plain = fakeEntity(Set.of(), Set.of(), false, loc);

        B243c3VillagerGuard unknownArea = new B243c3VillagerGuard(lookupReturning(Verdict.UNKNOWN));
        DummyPickupEvent event = new DummyPickupEvent(plain, sneaking.asPlayer(), loc);
        unknownArea.handlePickup(event);
        assertTrue(event.isCancelled());
        assertEquals(List.of(B243c3VillagerGuard.MSG_PROTECTED_AREA), sneaking.messages);

        // Arena worlds block regardless of the backend verdict (here: UNOWNED).
        Location arenaLoc = fakeLocation("fugu_raid");
        FakePlayer arenaPlayer = new FakePlayer(arenaLoc);
        arenaPlayer.sneaking = true;
        arenaPlayer.op = true;
        DummyPickupEvent arenaEvent = new DummyPickupEvent(
                fakeEntity(Set.of(), Set.of(), false, arenaLoc), arenaPlayer.asPlayer(), arenaLoc);
        new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED)).handlePickup(arenaEvent);
        assertTrue(arenaEvent.isCancelled(), "arena pickup is refused even for OP");
    }

    @Test
    void nullEntityPickupIsCancelledFailClosed() {
        Location loc = fakeLocation("world");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));
        DummyPickupEvent event = new DummyPickupEvent(null, null, loc);
        guard.handlePickup(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void dispenserPickupIsAlwaysCancelled() {
        Location loc = fakeLocation("world");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));
        DummyDispenserPickupEvent event = new DummyDispenserPickupEvent(
                fakeEntity(Set.of(), Set.of(), false, loc), new Object(), loc);
        guard.handleDispenserPickup(event);
        assertTrue(event.isCancelled());
    }

    @Test
    void placeAndDispenserPlaceAreBlockedInProtectedAreas() {
        Location normal = fakeLocation("world");
        Location raid = fakeLocation("fugu_hunt_arena");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));

        FakePlayer fake = new FakePlayer(normal);
        DummyPlaceEvent okPlace = new DummyPlaceEvent(fakeEntity(Set.of(), Set.of(), false, normal), fake.asPlayer(), normal);
        guard.handlePlace(okPlace);
        assertFalse(okPlace.isCancelled());

        DummyPlaceEvent arenaPlace = new DummyPlaceEvent(
                fakeEntity(Set.of(), Set.of(), false, raid), fake.asPlayer(), raid);
        guard.handlePlace(arenaPlace);
        assertTrue(arenaPlace.isCancelled());

        B243c3VillagerGuard systemGuard = new B243c3VillagerGuard(lookupReturning(Verdict.OWNED_BY_SYSTEM));
        DummyPlaceEvent systemPlace = new DummyPlaceEvent(
                fakeEntity(Set.of(), Set.of(), false, normal), fake.asPlayer(), normal);
        systemGuard.handlePlace(systemPlace);
        assertTrue(systemPlace.isCancelled(), "system-owned block area blocks release");

        // Dispenser place (no player): arena location still blocks.
        DummyPlaceEvent dispenserPlace = new DummyPlaceEvent(null, null, raid);
        guard.handleDispenserPlace(dispenserPlace);
        assertTrue(dispenserPlace.isCancelled());
        DummyPlaceEvent dispenserOk = new DummyPlaceEvent(null, null, normal);
        new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED)).handleDispenserPlace(dispenserOk);
        assertFalse(dispenserOk.isCancelled());
    }

    @Test
    void protectedPlaceIsCancelledWithMessage() {
        Location normal = fakeLocation("world");
        Location raid = fakeLocation("fugu_hunt_arena");
        B243c3VillagerGuard guard = new B243c3VillagerGuard(lookupReturning(Verdict.UNOWNED));

        FakePlayer okPlayer = new FakePlayer(normal);
        DummyPlaceEvent okPlace = new DummyPlaceEvent(null, okPlayer.asPlayer(), normal);
        guard.handlePlace(okPlace);
        assertFalse(okPlace.isCancelled(), "unprotected place is allowed");
        assertTrue(okPlayer.messages.isEmpty(), "no message when the place is allowed");

        FakePlayer blockedPlayer = new FakePlayer(raid);
        DummyPlaceEvent arenaPlace = new DummyPlaceEvent(null, blockedPlayer.asPlayer(), raid);
        guard.handlePlace(arenaPlace);
        assertTrue(arenaPlace.isCancelled(), "protected-area place is cancelled");
        assertEquals(List.of(B243c3VillagerGuard.MSG_PROTECTED_PLACE), blockedPlayer.messages);
    }

    @Test
    void signalsOfReadsTraderPdcAndTagsLive() {
        Location loc = fakeLocation("world");
        Entity trader = fakeEntity(
                Set.of(NamespacedKey.fromString("fugutrader:trader_id")),
                Set.of("FUGU_NPC"), true, loc);
        Signals signals = B243c3VillagerGuard.signalsOf(trader);
        assertTrue(B243c3VillagerGuard.isCustomProtected(signals));
        assertTrue(signals.directlyProtected(), "DirectEntityProtection must see trader_id/invulnerable");
        assertTrue(signals.pdcNamespaces().contains("fugutrader"));
        assertTrue(signals.scoreboardTags().stream().anyMatch(tag -> tag.toLowerCase(Locale.ROOT).startsWith("fugu")));
    }
}
