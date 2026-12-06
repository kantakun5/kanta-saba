package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.FuguRpgPlugin;
import dev.fugu.rpg.jobskill.JobSkillType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.junit.jupiter.api.Test;

/** B-133 regression tests: hunt support answers, kit-aware GUI text, spawn gate, soft links. */
final class HuntKitB133Test {
    private static final class PlayerStub {
        final UUID id = UUID.randomUUID();
        final List<PotionEffect> effects = new ArrayList<>();
        final List<String> actionBars = new ArrayList<>();
        final Set<String> tags = new LinkedHashSet<>();
        final Location at = new Location(null, 0, 64, 0);
        Player player;

        PlayerStub() {
            player =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (p, m, a) ->
                                            switch (m.getName()) {
                                                case "getUniqueId" -> id;
                                                case "isOnline" -> true;
                                                case "isDead" -> false;
                                                case "getLocation" -> at;
                                                case "getWorld" -> null;
                                                case "getScoreboardTags" -> tags;
                                                case "hasScoreboardTag" -> tags.contains((String) a[0]);
                                                case "addPotionEffect" -> {
                                                    effects.add((PotionEffect) a[0]);
                                                    yield true;
                                                }
                                                case "sendActionBar" -> {
                                                    actionBars.add(String.valueOf(a[0]));
                                                    yield null;
                                                }
                                                default -> defaultValue(m.getReturnType());
                                            });
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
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
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static HuntBossKit kit() {
        // Null plugin is fine: nothing scheduled runs unless a telegraph is injected.
        return new HuntBossKit(
                null,
                new HuntSpawner(null),
                "enc-b133",
                UUID.randomUUID(),
                List.of(),
                id -> true,
                HuntKitKind.NIKILLUM);
    }

    private static void injectTelegraph(HuntBossKit kit, HuntTelegraph.Kind kind) throws Exception {
        Field telegraphField = HuntBossKit.class.getDeclaredField("telegraph");
        telegraphField.setAccessible(true);
        HuntTelegraph telegraph = (HuntTelegraph) telegraphField.get(kit);
        Field ringsField = HuntTelegraph.class.getDeclaredField("rings");
        ringsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Object> rings = (List<Object>) ringsField.get(telegraph);
        Constructor<?> ctor =
                HuntTelegraph.Ring.class.getDeclaredConstructor(
                        Location.class,
                        double.class,
                        HuntTelegraph.Kind.class,
                        Particle.class,
                        boolean.class);
        ctor.setAccessible(true);
        rings.add(
                ctor.newInstance(
                        new Location(null, 0, 64, 0), 1.0d, kind, Particle.CRIT, true));
    }

    private static boolean invokeAnswer(String method, HuntBossKit kit, Player player)
            throws Exception {
        Method answer = HuntBossKit.class.getDeclaredMethod(method, Player.class);
        answer.setAccessible(true);
        return (boolean) answer.invoke(kit, player);
    }

    private static World worldStub(List<Player> players) {
        UUID worldId = UUID.randomUUID();
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getPlayers" -> players;
                                    case "getName" -> "hunt_arena_world";
                                    case "getUID" -> worldId;
                                    case "hashCode" -> 1;
                                    case "equals" -> false;
                                    case "toString" -> "world-stub";
                                    default -> defaultValue(m.getReturnType());
                                });
    }

    private static Player arenaPlayer(UUID id, World world, double x) {
        Location at = new Location(world, x, 64, 0);
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> true;
                                    case "isDead" -> false;
                                    case "getLocation" -> at.clone();
                                    case "getWorld" -> world;
                                    case "getScoreboardTags" -> Set.<String>of();
                                    case "hasScoreboardTag" -> false;
                                    case "sendActionBar" -> null;
                                    case "addPotionEffect" -> true;
                                    case "hashCode" -> id.hashCode();
                                    case "equals" -> false;
                                    case "toString" -> "arena-player";
                                    default -> defaultValue(m.getReturnType());
                                });
    }

    @Test
    void personalSurviveOnlyCountsWhenAWarningIsLive() throws Exception {
        PlayerStub stub = new PlayerStub();
        HuntBossKit kit = kit();
        assertFalse(
                invokeAnswer("personalSurvive", kit, stub.player),
                "spamming without a SLAM/THRUST warning must not count as effective support");

        injectTelegraph(kit, HuntTelegraph.Kind.SLAM);
        assertTrue(
                invokeAnswer("personalSurvive", kit, stub.player),
                "a live SLAM warning is a real survive window");
    }

    @Test
    void enchanterCoverStaysInertWithoutAWarning() throws Exception {
        PlayerStub stub = new PlayerStub();
        HuntBossKit kit = kit();
        assertFalse(
                invokeAnswer("enchanterCover", kit, stub.player),
                "no warning means no free effective support");
        assertTrue(stub.effects.isEmpty(), "no ward without a warning");
        // The real ward spec (Resistance II = amplifier 1, 4s = 80 ticks).
        assertEquals(80, HuntBossKit.COVER_DURATION_TICKS);
        assertEquals(1, HuntBossKit.COVER_AMPLIFIER);
    }

    @Test
    void enchanterCoverWardsOnlyParticipantsInsideTheArena() throws Exception {
        List<Player> nearbyPlayers = new ArrayList<>();
        World world = worldStub(nearbyPlayers);
        UUID casterId = UUID.randomUUID();
        UUID allyId = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();
        UUID farAllyId = UUID.randomUUID();
        Player caster = arenaPlayer(casterId, world, 0.0);
        Player ally = arenaPlayer(allyId, world, 2.0);
        Player outsider = arenaPlayer(outsiderId, world, 3.0);
        Player farAlly = arenaPlayer(farAllyId, world, 10.0);
        nearbyPlayers.addAll(List.of(caster, ally, outsider, farAlly));

        Set<UUID> participants = Set.of(casterId, allyId, farAllyId);
        List<UUID> warded = new ArrayList<>();
        HuntBossKit kit =
                new HuntBossKit(
                        null,
                        new HuntSpawner(null),
                        "enc-p203",
                        UUID.randomUUID(),
                        List.of(),
                        id -> true,
                        HuntKitKind.NIKILLUM,
                        p -> participants.contains(p.getUniqueId()),
                        p -> warded.add(p.getUniqueId()));
        injectTelegraph(kit, HuntTelegraph.Kind.SLAM);

        // Pure ally extraction: caster + the 2m participant, never the outsider.
        List<Player> targets = kit.coverTargets(caster);
        assertEquals(2, targets.size(), "caster + one in-range participant");
        assertTrue(targets.stream().anyMatch(p -> p.getUniqueId().equals(casterId)));
        assertTrue(targets.stream().anyMatch(p -> p.getUniqueId().equals(allyId)));
        assertFalse(targets.stream().anyMatch(p -> p.getUniqueId().equals(outsiderId)));

        assertTrue(invokeAnswer("enchanterCover", kit, caster));
        assertEquals(2, warded.size(), warded.toString());
        assertTrue(warded.contains(casterId));
        assertTrue(warded.contains(allyId));
        assertFalse(warded.contains(outsiderId), "non-participant must not receive the ward");
        assertFalse(
                warded.contains(farAllyId), "participant outside the 8m radius must not be warded");
    }

    @Test
    void guiPhaseTextFollowsTheActiveKit() {
        List<String> nikillum = HuntGui.phaseLines(HuntKitKind.NIKILLUM);
        assertTrue(nikillum.get(0).contains("のこぎり"), nikillum.toString());
        assertTrue(nikillum.get(0).contains("回転はさみ"), nikillum.toString());
        assertTrue(nikillum.get(1).contains("ビーム"), nikillum.toString());
        assertTrue(nikillum.get(2).contains("ビーム"), nikillum.toString());

        List<String> chogath = HuntGui.phaseLines(HuntKitKind.CHOGATH);
        assertEquals(3, chogath.size());
        assertTrue(chogath.get(0).contains("地割れ"), chogath.toString());
        assertTrue(chogath.get(0).contains("棘"), chogath.toString());
        assertTrue(chogath.get(1).contains("雄叫び"), chogath.toString());
        assertTrue(chogath.get(2).contains("捕食"), chogath.toString());
        assertTrue(
                chogath.stream().noneMatch(line -> line.contains("のこぎり")),
                "Chogath must not show Nikillum moves");
    }

    @Test
    void builderHuntSummaryHasTheFixedTypo() {
        String summary = JobSkillType.BUILDER.summaryJa(true);
        assertTrue(summary.contains("打ち上げを防ぐ"), summary);
        assertFalse(summary.contains(" ind"), summary);
    }

    @Test
    void crazyCustomSpawnsAreBlockedInsideTheLiveArena() {
        // Crazy pack mobs bypass the CUSTOM/COMMAND exemption.
        assertTrue(HuntGuardListener.shouldCancelSpawn(true, true, false, true, "CUSTOM"));
        assertTrue(HuntGuardListener.shouldCancelSpawn(true, true, false, true, "COMMAND"));
        // Recruited/plugin bosses stay allowed.
        assertFalse(HuntGuardListener.shouldCancelSpawn(true, true, false, false, "CUSTOM"));
        assertFalse(HuntGuardListener.shouldCancelSpawn(true, true, false, false, "COMMAND"));
        // Hunt entities are never cancelled.
        assertFalse(HuntGuardListener.shouldCancelSpawn(true, true, true, true, "CUSTOM"));
        // Natural spawns keep the old behaviour.
        assertTrue(HuntGuardListener.shouldCancelSpawn(true, true, false, false, "NATURAL"));
        // Outside the arena or without a hunt nothing is blocked.
        assertFalse(HuntGuardListener.shouldCancelSpawn(false, true, false, true, "CUSTOM"));
        assertFalse(HuntGuardListener.shouldCancelSpawn(true, false, false, true, "CUSTOM"));
    }

    @Test
    void fuguRpgExposesSoftLinkMethodsForCombatAndMobBridge() throws Exception {
        assertNotNull(
                FuguRpgPlugin.class.getMethod("isActiveHuntParticipant", UUID.class),
                "fugu-combat and fugu-mob-bridge reflect this method");
        assertNotNull(
                FuguRpgPlugin.class.getMethod("isInActiveHuntArena", Location.class),
                "fugu-mob-bridge reflects this method");
        assertTrue(
                java.lang.reflect.Modifier.isPublic(
                        FuguRpgPlugin.class
                                .getMethod("isActiveHuntParticipant", UUID.class)
                                .getModifiers()));
    }
}
