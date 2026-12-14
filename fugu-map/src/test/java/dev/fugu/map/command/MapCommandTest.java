package dev.fugu.map.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MapCommandTest {

    private static final class FakePins implements MapCommand.PinActions {
        final List<MapCommand.PinView> pins = new ArrayList<>();
        int quickCount;
        String lastNamedName;
        UUID lastDeletedPin;

        @Override
        public MapCommand.OpResult createQuickPersonalPin(UUID owner, String world,
                double x, double y, double z, long nowMs) {
            quickCount++;
            UUID id = UUID.randomUUID();
            pins.add(new MapCommand.PinView(id, "ピン #" + pins.size(), world, x, y, z));
            return MapCommand.OpResult.ok("ok", id);
        }

        @Override
        public MapCommand.OpResult createPersonalPin(UUID owner, String world, double x, double y, double z,
                String name, String icon, String dyeColorId, long nowMs) {
            lastNamedName = name;
            UUID id = UUID.randomUUID();
            pins.add(new MapCommand.PinView(id, name, world, x, y, z));
            return MapCommand.OpResult.ok("ok", id);
        }

        @Override
        public boolean deletePersonalPin(UUID owner, UUID pinId) {
            lastDeletedPin = pinId;
            return pins.removeIf(p -> p.pinId().equals(pinId));
        }

        @Override
        public List<MapCommand.PinView> listPersonalPins(UUID owner) {
            return List.copyOf(pins);
        }
    }

    private static final class FakeNav implements MapCommand.NavActions {
        Optional<MapCommand.DeathView> urgent = Optional.empty();
        final List<String> started = new ArrayList<>();
        final java.util.Set<String> deniedNames = new java.util.HashSet<>();
        int stopCount;

        @Override
        public boolean canNavigateToPlayer(UUID viewer, MapCommand.PlayerRef target) {
            return target != null && !deniedNames.contains(target.name());
        }

        @Override
        public Optional<MapCommand.DeathView> mostUrgentDeath(UUID playerUuid) {
            return urgent;
        }

        @Override
        public boolean startDeathNavigation(UUID viewer, MapCommand.DeathView death) {
            started.add("death:" + death.deathId());
            return true;
        }

        @Override
        public boolean startPlayerNavigation(UUID viewer, MapCommand.PlayerRef target) {
            started.add("player:" + target.name());
            return true;
        }

        @Override
        public boolean startPinNavigation(UUID viewer, MapCommand.PinView pin) {
            started.add("pin:" + pin.name());
            return true;
        }

        @Override
        public void stopNavigation(UUID viewer) {
            stopCount++;
        }
    }

    private static final class FakeEvents implements MapCommand.EventActions {
        final List<MapCommand.EventView> events = new ArrayList<>();
        String lastTitle;
        double lastRadius = -1;
        int removeCalls;

        @Override
        public MapCommand.EventView createAdminEvent(String title, String world, double x, double y, double z,
                double radius, long startsAtMs, long expiresAtMs, String createdBy) {
            lastTitle = title;
            lastRadius = radius;
            MapCommand.EventView view = new MapCommand.EventView("ev-1", title, world, x, y, z, radius);
            events.add(view);
            return view;
        }

        @Override
        public boolean removeAdminEvent(String eventId) {
            removeCalls++;
            return events.removeIf(e -> e.eventId().equals(eventId));
        }

        @Override
        public List<MapCommand.EventView> listEvents(long nowMs) {
            return List.copyOf(events);
        }
    }

    private FakePins pins;
    private FakeNav nav;
    private FakeEvents events;
    private MapCommand command;
    private int reloadCount;
    private UUID aliceUuid;

    @BeforeEach
    void setUp() {
        pins = new FakePins();
        nav = new FakeNav();
        events = new FakeEvents();
        aliceUuid = UUID.randomUUID();
        MapCommand.PlayerRef bob = new MapCommand.PlayerRef(UUID.randomUUID(), "Bob", "world", 10, 64, 20);
        MapCommand.PlayerRef aliceRef = new MapCommand.PlayerRef(aliceUuid, "Alice", "world", 100, 64, 200);
        MapCommand.PlayerRef carol = new MapCommand.PlayerRef(UUID.randomUUID(), "Carol", "world", 30, 64, 40);
        command = new MapCommand(pins, nav,
                name -> {
                    if ("bob".equalsIgnoreCase(name)) return Optional.of(bob);
                    if ("carol".equalsIgnoreCase(name)) return Optional.of(carol);
                    if ("alice".equalsIgnoreCase(name)) return Optional.of(aliceRef);
                    return Optional.empty();
                },
                events, () -> "gateway=8790 established=true online=3",
                () -> List.of(aliceRef, bob, carol),
                () -> reloadCount++);
        pins.pins.add(new MapCommand.PinView(UUID.randomUUID(), "Home", "world", 1, 64, 2));
        pins.pins.add(new MapCommand.PinView(UUID.randomUUID(), "Base", "world", 3, 64, 4));
    }

    private MapCommand.Ctx ctx(boolean isPlayer, boolean isAdmin, List<String> out) {
        return new MapCommand.Ctx(aliceUuid, "Alice", isPlayer, isAdmin, "world", 100, 64, 200,
                component -> out.add(PlainTextComponentSerializer.plainText().serialize(component)));
    }

    @Test
    void pinAddQuickNamedListRemove() {
        List<String> out = new ArrayList<>();
        command.executeCommand(ctx(true, false, out), new String[] {"pin", "add"}, 1_000L);
        assertEquals(1, pins.quickCount);
        command.executeCommand(ctx(true, false, out), new String[] {"pin", "add", "My", "Home", "Base"}, 1_001L);
        assertEquals("My Home Base", pins.lastNamedName);
        assertEquals(4, pins.pins.size());

        out.clear();
        command.executeCommand(ctx(true, false, out), new String[] {"pin", "list"}, 1_002L);
        assertTrue(out.stream().anyMatch(m -> m.startsWith("1. Home")), out.toString());

        UUID homeId = pins.pins.get(0).pinId();
        command.executeCommand(ctx(true, false, out), new String[] {"pin", "remove", "1"}, 1_003L);
        assertEquals(homeId, pins.lastDeletedPin);
        assertEquals(3, pins.pins.size());
    }

    @Test
    void pinAddFromConsoleIsRejected() {
        List<String> out = new ArrayList<>();
        command.executeCommand(ctx(false, true, out), new String[] {"pin", "add"}, 1_000L);
        assertEquals(0, pins.quickCount);
        assertTrue(out.stream().anyMatch(m -> m.contains("プレイヤー")));
    }

    @Test
    void navigationDeathPlayerPinStop() {
        UUID deathId = UUID.randomUUID();
        nav.urgent = Optional.of(new MapCommand.DeathView(deathId, "world", 5, 64, 6, "DROPPED_ON_GROUND"));
        List<String> out = new ArrayList<>();
        command.executeCommand(ctx(true, false, out), new String[] {"nav", "death"}, 1_000L);
        command.executeCommand(ctx(true, false, out), new String[] {"nav", "player", "bob"}, 1_001L);
        command.executeCommand(ctx(true, false, out), new String[] {"nav", "pin", "1"}, 1_002L);
        command.executeCommand(ctx(true, false, out), new String[] {"nav", "stop"}, 1_003L);
        assertEquals(List.of("death:" + deathId, "player:Bob", "pin:Home"), nav.started);
        assertEquals(1, nav.stopCount);

        out.clear();
        command.executeCommand(ctx(true, false, out), new String[] {"nav", "player", "Nobody"}, 1_004L);
        assertEquals(List.of(MapCommand.NAV_PLAYER_UNAVAILABLE), out,
                "offline targets must not echo the probed name");
        out.clear();
        nav.deniedNames.add("Carol");
        command.executeCommand(ctx(true, false, out), new String[] {"nav", "player", "Carol"}, 1_005L);
        assertEquals(List.of(MapCommand.NAV_PLAYER_UNAVAILABLE), out,
                "non-navigable targets must look identical to offline ones");
    }

    @Test
    void eventCommandsRequireAdminPermission() {
        List<String> out = new ArrayList<>();
        command.executeCommand(ctx(true, false, out), new String[] {"event", "list"}, 1_000L);
        assertTrue(out.stream().anyMatch(m -> m.contains(MapCommand.ADMIN_PERMISSION)), out.toString());

        out.clear();
        command.executeCommand(ctx(true, true, out), new String[] {"event", "add", "32", "Festival", "Night"}, 1_100L);
        assertEquals("Festival Night", events.lastTitle);
        assertEquals(32.0d, events.lastRadius);
        assertTrue(out.stream().anyMatch(m -> m.contains("ev-1")), out.toString());

        out.clear();
        command.executeCommand(ctx(true, true, out), new String[] {"event", "list"}, 1_200L);
        assertTrue(out.stream().anyMatch(m -> m.contains("Festival Night")), out.toString());

        command.executeCommand(ctx(true, true, out), new String[] {"event", "remove", "ev-1"}, 1_300L);
        assertTrue(events.events.isEmpty());

        command.executeCommand(ctx(true, true, out), new String[] {"event", "add", "notanumber", "X"}, 1_400L);
        assertTrue(out.stream().anyMatch(m -> m.contains("半径")), out.toString());
    }

    @Test
    void reloadRequiresAdminAndStatusWorks() {
        List<String> out = new ArrayList<>();
        command.executeCommand(ctx(true, false, out), new String[] {"reload"}, 1_000L);
        assertEquals(0, reloadCount);
        command.executeCommand(ctx(true, true, out), new String[] {"reload"}, 1_001L);
        assertEquals(1, reloadCount);
        out.clear();
        command.executeCommand(ctx(false, false, out), new String[] {"status"}, 1_002L);
        assertEquals(1, out.size());
        assertFalse(out.get(0).contains("8790"), "non-admin status must not leak the listen port: " + out.get(0));
        assertTrue(out.get(0).contains("gateway=****"), out.get(0));
        out.clear();
        command.executeCommand(ctx(false, true, out), new String[] {"status"}, 1_003L);
        assertTrue(out.get(0).contains("8790"), "admin status may show the port: " + out.get(0));
    }

    @Test
    void suggestionsRespectAdminAndContext() {
        assertTrue(command.suggestFor(false, new String[] {""}).contains("pin"));
        assertFalse(command.suggestFor(false, new String[] {""}).contains("event"));
        assertTrue(command.suggestFor(true, new String[] {""}).contains("event"));
        assertEquals(List.of("death", "player", "pin", "stop"),
                command.suggestFor(false, new String[] {"nav", ""}));
        assertEquals(List.of("Bob"), command.suggestFor(false, new String[] {"nav", "player", "bo"}));
        nav.deniedNames.add("Carol");
        List<String> navigable = command.suggestFor(aliceUuid, false, new String[] {"nav", "player", ""});
        assertTrue(navigable.contains("Bob"), navigable.toString());
        assertFalse(navigable.contains("Carol"), "non-navigable players must not complete: " + navigable);
        assertEquals(List.of(), command.suggestFor(false, new String[] {"event", ""}));
        assertEquals(List.of("add", "remove", "list"),
                command.suggestFor(true, new String[] {"event", ""}));
    }

    @Test
    void canUseDefensivelyRequiresFugumapUsePermission() {
        assertTrue(command.canUse(fakeSender(true)));
        assertFalse(command.canUse(fakeSender(false)));
        assertFalse(command.canUse(null));
    }

    private static org.bukkit.command.CommandSender fakeSender(boolean permitted) {
        return (org.bukkit.command.CommandSender) java.lang.reflect.Proxy.newProxyInstance(
                MapCommandTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.command.CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> permitted;
                    case "getName" -> "Tester";
                    case "toString" -> "FakeSender";
                    case "hashCode" -> 42;
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    @Test
    void unknownSubcommandShowsHelpWithoutSideEffects() {
        List<String> out = new ArrayList<>();
        command.executeCommand(ctx(true, false, out), new String[] {"bogus"}, 1_000L);
        assertFalse(out.isEmpty());
        assertEquals(0, pins.quickCount);
        assertFalse(out.stream().anyMatch(m -> m.contains("event add")));
    }
}
