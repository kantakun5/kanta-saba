package dev.fugu.lounge.lifegame.engine;

import static dev.fugu.lounge.lifegame.engine.LifeGameModels.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LifeGameBoardCatalogTest {

    @Test
    void shortCourseHasExactShape() {
        LifeGameBoardGraph g = LifeGameBoardCatalog.shortCourse();
        assertEquals(36, g.size());
        assertEquals(2, countBranch(g));
        assertEquals(3, countKind(g, SpaceKind.PAYDAY));
        assertEquals(2, countKind(g, SpaceKind.JOB_STOP) + countKind(g, SpaceKind.MARRIAGE_STOP));
        assertEquals(1, countKind(g, SpaceKind.GOAL));
        assertEquals(1, countKind(g, SpaceKind.START));
        assertTrue(hasParty(g, PartyMinigameKind.CHINCHIRO_ONE_ROLL));
        assertTrue(hasParty(g, PartyMinigameKind.NABURA_FISHING));
        assertEquals(50_000L, LifeGameBoardCatalog.goalPrizeForRank(1));
        assertEquals(30_000L, LifeGameBoardCatalog.goalPrizeForRank(2));
        assertEquals(15_000L, LifeGameBoardCatalog.goalPrizeForRank(3));
    }

    @Test
    void longCourseHasExactShape() {
        LifeGameBoardGraph g = LifeGameBoardCatalog.longCourse();
        assertEquals(68, g.size());
        assertEquals(4, countBranch(g));
        assertEquals(6, countKind(g, SpaceKind.PAYDAY));
        assertEquals(4, countKind(g, SpaceKind.JOB_STOP) + countKind(g, SpaceKind.MARRIAGE_STOP));
        assertEquals(1, countKind(g, SpaceKind.GOAL));
        for (PartyMinigameKind k : PartyMinigameKind.values()) {
            assertTrue(hasParty(g, k), "missing party kind " + k);
        }
        assertTrue(countKind(g, SpaceKind.PROPERTY_RELIC) >= 4);
        assertTrue(countKind(g, SpaceKind.STOCK_MARKET) >= 3);
        assertTrue(countKind(g, SpaceKind.RAID_EVENT) >= 3);
        assertTrue(countKind(g, SpaceKind.CAREER_PROMOTE) >= 1);
        assertTrue(countKind(g, SpaceKind.FAMILY_PET) >= 3);
    }

    @Test
    void graphsAreDagsWithForwardEdges() {
        for (CourseType c : CourseType.values()) {
            LifeGameBoardGraph g = LifeGameBoardCatalog.forCourse(c);
            for (BoardSpace s : g.spaces()) {
                for (String n : s.nextIds()) {
                    BoardSpace t = g.space(n);
                    assertNotNull(t, c + " dangling edge to " + n);
                    assertTrue(t.index() > s.index(), c + " backward/cyclic edge " + s.id() + "->" + n);
                }
            }
        }
    }

    @Test
    void everyNodeReachableFromStartAndCanReachGoal() {
        for (CourseType c : CourseType.values()) {
            LifeGameBoardGraph g = LifeGameBoardCatalog.forCourse(c);
            Set<String> fromStart = reachable(g, g.startId(), false);
            Set<String> toGoal = reachable(g, g.goalId(), true);
            assertEquals(g.size(), fromStart.size(), c + " unreachable from START");
            assertEquals(g.size(), toGoal.size(), c + " cannot reach GOAL");
        }
    }

    @Test
    void everyPathEndsAtGoalWithExpectedCount() {
        assertEquals(4, countPaths(LifeGameBoardCatalog.shortCourse()));
        assertEquals(16, countPaths(LifeGameBoardCatalog.longCourse()));
    }

    @Test
    void coordinatesInRangeAndAvoidRouletteAndDoNotOverlap() {
        for (CourseType c : CourseType.values()) {
            LifeGameBoardGraph g = LifeGameBoardCatalog.forCourse(c);
            List<BoardSpace> spaces = g.spaces();
            for (BoardSpace s : spaces) {
                assertTrue(s.u() >= 0.04 && s.u() <= 0.96, c + " u out of range " + s.id());
                assertTrue(s.v() >= 0.04 && s.v() <= 0.96, c + " v out of range " + s.id());
                assertTrue(s.lx() >= -1.15 && s.lx() <= 1.15, c + " lx out of range " + s.id());
                assertTrue(s.lz() >= -0.62 && s.lz() <= 0.62, c + " lz out of range " + s.id());
                double dist = Math.hypot(s.lx(), s.lz());
                assertTrue(dist > 0.28, c + " inside roulette disc " + s.id() + " d=" + dist);
                assertFalse(s.label().isBlank());
                assertFalse(s.tooltip().isBlank());
            }
            double minUv = Double.MAX_VALUE;
            double minLocal = Double.MAX_VALUE;
            for (int i = 0; i < spaces.size(); i++) {
                for (int j = i + 1; j < spaces.size(); j++) {
                    BoardSpace a = spaces.get(i);
                    BoardSpace b = spaces.get(j);
                    minUv = Math.min(minUv, Math.hypot(a.u() - b.u(), a.v() - b.v()));
                    minLocal = Math.min(minLocal, Math.hypot(a.lx() - b.lx(), a.lz() - b.lz()));
                }
            }
            assertTrue(minUv >= 0.025, c + " uv overlap min=" + minUv);
            assertTrue(minLocal >= 0.04, c + " local overlap min=" + minLocal);
        }
    }

    private static int countBranch(LifeGameBoardGraph g) {
        int c = 0;
        for (BoardSpace s : g.spaces()) {
            if (s.nextIds().size() > 1) {
                c++;
            }
        }
        return c;
    }

    private static int countKind(LifeGameBoardGraph g, SpaceKind k) {
        int c = 0;
        for (BoardSpace s : g.spaces()) {
            if (s.kind() == k) {
                c++;
            }
        }
        return c;
    }

    private static boolean hasParty(LifeGameBoardGraph g, PartyMinigameKind k) {
        for (BoardSpace s : g.spaces()) {
            if (s.partyKind() == k) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> reachable(LifeGameBoardGraph g, String seed, boolean reverse) {
        Map<String, List<String>> adj = new HashMap<>();
        for (BoardSpace s : g.spaces()) {
            adj.putIfAbsent(s.id(), new ArrayList<>());
            for (String n : s.nextIds()) {
                if (reverse) {
                    adj.computeIfAbsent(n, k -> new ArrayList<>()).add(s.id());
                } else {
                    adj.get(s.id()).add(n);
                }
            }
        }
        Set<String> seen = new HashSet<>();
        ArrayDeque<String> q = new ArrayDeque<>();
        seen.add(seed);
        q.add(seed);
        while (!q.isEmpty()) {
            String cur = q.poll();
            for (String n : adj.getOrDefault(cur, List.of())) {
                if (seen.add(n)) {
                    q.add(n);
                }
            }
        }
        return seen;
    }

    private static int countPaths(LifeGameBoardGraph g) {
        return countPaths(g, g.startId(), new HashSet<>());
    }

    private static int countPaths(LifeGameBoardGraph g, String id, Set<String> path) {
        assertTrue(path.add(id), "cycle detected at " + id);
        BoardSpace s = g.space(id);
        int total;
        if (s.isGoal()) {
            total = 1;
        } else {
            total = 0;
            for (String n : s.nextIds()) {
                total += countPaths(g, n, path);
            }
        }
        path.remove(id);
        return total;
    }
}
