package dev.fugu.api.plaza;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * B-304 Lane A1: pins the `dev.fugu.api.plaza` shared contract — constant values, the
 * 6 cooking-station kinds, the 7 lounge-table kinds, and every Spec record's invariants
 * (null `worldUid` / blank `worldName` and friends are rejected fail-fast).
 */
class AdventurePlazaApiTest {

    private static final UUID WORLD_UID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    @Test
    void constantsHoldExactContractValues() {
        assertEquals("fugu_hub", AdventurePlazaConstants.DEFAULT_WORLD_NAME);
        assertEquals(1, AdventurePlazaConstants.BLUEPRINT_GENERATION);
        assertEquals(1, AdventurePlazaConstants.CONFIG_GENERATION);
        assertEquals(
                UUID.fromString("00000000-0000-0000-0000-000000000304"),
                AdventurePlazaConstants.PLAZA_SYSTEM_OWNER);
        assertEquals("fugu", AdventurePlazaConstants.TRIAL_KIT_PDC_NAMESPACE);
        assertEquals("trial_kit_item", AdventurePlazaConstants.TRIAL_KIT_PDC_KEY);
        assertEquals("fugu:trial_kit_item", AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY);
        assertEquals(
                AdventurePlazaConstants.TRIAL_KIT_PDC_NAMESPACE
                        + ":"
                        + AdventurePlazaConstants.TRIAL_KIT_PDC_KEY,
                AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY);
        assertEquals("§7[冒険者練習キット・売却/取引不可]", AdventurePlazaConstants.TRIAL_KIT_LORE_LINE);
        assertEquals("fugu:plaza_owned_entity", AdventurePlazaConstants.PLAZA_OWNED_ENTITY_KEY);
        assertEquals("fugu:plaza_ranch_slot", AdventurePlazaConstants.PLAZA_RANCH_SLOT_KEY);
        assertEquals("fugu.plaza.use", AdventurePlazaConstants.PERM_USE);
        assertEquals("fugu.plaza.admin", AdventurePlazaConstants.PERM_ADMIN);
        assertEquals(3, AdventurePlazaConstants.MAX_REGEN_PRACTICE_ATTEMPTS);
    }

    @Test
    void constantsClassIsFinalUtilityWithPrivateConstructor() throws Exception {
        assertTrue(Modifier.isFinal(AdventurePlazaConstants.class.getModifiers()));
        Constructor<AdventurePlazaConstants> ctor =
                AdventurePlazaConstants.class.getDeclaredConstructor();
        assertTrue(Modifier.isPrivate(ctor.getModifiers()));
    }

    @Test
    void stationKindsAreExactlyTheSixPublicStations() {
        assertEquals(6, PlazaCookingSeeder.StationKind.values().length);
        assertEquals(
                Set.of("CUTTING_BOARD", "STONE_OVEN", "CAFE_COUNTER", "SMOKER_HEARTH",
                        "IRON_SKILLET", "CAULDRON"),
                Arrays.stream(PlazaCookingSeeder.StationKind.values())
                        .map(Enum::name)
                        .collect(Collectors.toSet()));
    }

    @Test
    void tableKindsAreExactlyTheSevenPublicTables() {
        assertEquals(7, PlazaLoungeSeeder.TableKind.values().length);
        assertEquals(
                Set.of("ROULETTE_TABLE", "BLACKJACK_TABLE", "CARD_TABLE", "POKER_TABLE",
                        "BILLIARDS", "DARTS", "LIFE_GAME_TABLE"),
                Arrays.stream(PlazaLoungeSeeder.TableKind.values())
                        .map(Enum::name)
                        .collect(Collectors.toSet()));
    }

    @Test
    void stallSpecAcceptsValidAndRejectsInvalid() {
        PlazaTraderSeeder.StallSpec spec = new PlazaTraderSeeder.StallSpec(
                "fugu-trader-1", "fugu_hub", WORLD_UID, 1, 1.5, 64.0, -2.5, 90.0f);
        assertEquals("fugu-trader-1", spec.traderId());
        assertEquals("fugu_hub", spec.worldName());
        assertEquals(WORLD_UID, spec.worldUid());
        assertEquals(1, spec.blueprintGeneration());
        assertEquals(1.5, spec.x());
        assertEquals(90.0f, spec.yaw());

        assertThrows(NullPointerException.class, () -> new PlazaTraderSeeder.StallSpec(
                null, "fugu_hub", WORLD_UID, 1, 0, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaTraderSeeder.StallSpec(
                " ", "fugu_hub", WORLD_UID, 1, 0, 0, 0, 0f));
        assertThrows(NullPointerException.class, () -> new PlazaTraderSeeder.StallSpec(
                "t", null, WORLD_UID, 1, 0, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaTraderSeeder.StallSpec(
                "t", "", WORLD_UID, 1, 0, 0, 0, 0f));
        assertThrows(NullPointerException.class, () -> new PlazaTraderSeeder.StallSpec(
                "t", "fugu_hub", null, 1, 0, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaTraderSeeder.StallSpec(
                "t", "fugu_hub", WORLD_UID, 0, 0, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaTraderSeeder.StallSpec(
                "t", "fugu_hub", WORLD_UID, 1, Double.NaN, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaTraderSeeder.StallSpec(
                "t", "fugu_hub", WORLD_UID, 1, 0, 0, 0, Float.POSITIVE_INFINITY));
    }

    @Test
    void seedReportRejectsNegativeCounts() {
        PlazaTraderSeeder.SeedReport report = new PlazaTraderSeeder.SeedReport(1, 2, 3, 4, 5);
        assertEquals(1, report.spawnedOrBound());
        assertEquals(2, report.reusedInPlaza());
        assertEquals(3, report.skippedForeignAuthority());
        assertEquals(4, report.pendingNotReady());
        assertEquals(5, report.haltedAmbiguous());
        new PlazaTraderSeeder.SeedReport(0, 0, 0, 0, 0);
        assertThrows(IllegalArgumentException.class,
                () -> new PlazaTraderSeeder.SeedReport(-1, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new PlazaTraderSeeder.SeedReport(0, 0, 0, 0, -1));
    }

    @Test
    void stationSpecValidatesKindWorldAndGeneration() {
        PlazaCookingSeeder.StationSpec spec = new PlazaCookingSeeder.StationSpec(
                PlazaCookingSeeder.StationKind.CAULDRON, "fugu_hub", WORLD_UID, 1, 3, 64, -5, 180.0f);
        assertEquals(PlazaCookingSeeder.StationKind.CAULDRON, spec.kind());
        assertEquals(-5, spec.supportZ());
        assertEquals(WORLD_UID, spec.worldUid());

        assertThrows(NullPointerException.class, () -> new PlazaCookingSeeder.StationSpec(
                null, "fugu_hub", WORLD_UID, 1, 0, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaCookingSeeder.StationSpec(
                PlazaCookingSeeder.StationKind.STONE_OVEN, "  ", WORLD_UID, 1, 0, 0, 0, 0f));
        assertThrows(NullPointerException.class, () -> new PlazaCookingSeeder.StationSpec(
                PlazaCookingSeeder.StationKind.STONE_OVEN, "fugu_hub", null, 1, 0, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaCookingSeeder.StationSpec(
                PlazaCookingSeeder.StationKind.STONE_OVEN, "fugu_hub", WORLD_UID, 0, 0, 0, 0, 0f));
        assertThrows(IllegalArgumentException.class, () -> new PlazaCookingSeeder.StationSpec(
                PlazaCookingSeeder.StationKind.STONE_OVEN, "fugu_hub", WORLD_UID, 1, 0, 0, 0, Float.NaN));
    }

    @Test
    void tableSpecValidatesKindWorldGenerationAndFacing() {
        PlazaLoungeSeeder.TableSpec spec = new PlazaLoungeSeeder.TableSpec(
                PlazaLoungeSeeder.TableKind.BILLIARDS, "fugu_hub", WORLD_UID, 1, 10, 64, 20, "north");
        assertEquals(PlazaLoungeSeeder.TableKind.BILLIARDS, spec.kind());
        assertEquals("north", spec.facing());

        assertThrows(NullPointerException.class, () -> new PlazaLoungeSeeder.TableSpec(
                null, "fugu_hub", WORLD_UID, 1, 0, 0, 0, "north"));
        assertThrows(IllegalArgumentException.class, () -> new PlazaLoungeSeeder.TableSpec(
                PlazaLoungeSeeder.TableKind.DARTS, "", WORLD_UID, 1, 0, 0, 0, "north"));
        assertThrows(NullPointerException.class, () -> new PlazaLoungeSeeder.TableSpec(
                PlazaLoungeSeeder.TableKind.DARTS, "fugu_hub", null, 1, 0, 0, 0, "north"));
        assertThrows(IllegalArgumentException.class, () -> new PlazaLoungeSeeder.TableSpec(
                PlazaLoungeSeeder.TableKind.DARTS, "fugu_hub", WORLD_UID, -1, 0, 0, 0, "north"));
        assertThrows(NullPointerException.class, () -> new PlazaLoungeSeeder.TableSpec(
                PlazaLoungeSeeder.TableKind.DARTS, "fugu_hub", WORLD_UID, 1, 0, 0, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new PlazaLoungeSeeder.TableSpec(
                PlazaLoungeSeeder.TableKind.DARTS, "fugu_hub", WORLD_UID, 1, 0, 0, 0, " "));
    }

    @Test
    void furnaceSpecValidatesWorldGenerationAndFacing() {
        PlazaPotionSeeder.FurnaceSpec spec = new PlazaPotionSeeder.FurnaceSpec(
                "fugu_hub", WORLD_UID, 1, 7, 64, -9, "south");
        assertEquals("south", spec.facing());
        assertEquals(WORLD_UID, spec.worldUid());

        assertThrows(IllegalArgumentException.class, () -> new PlazaPotionSeeder.FurnaceSpec(
                " ", WORLD_UID, 1, 0, 0, 0, "south"));
        assertThrows(NullPointerException.class, () -> new PlazaPotionSeeder.FurnaceSpec(
                "fugu_hub", null, 1, 0, 0, 0, "south"));
        assertThrows(IllegalArgumentException.class, () -> new PlazaPotionSeeder.FurnaceSpec(
                "fugu_hub", WORLD_UID, 0, 0, 0, 0, "south"));
        assertThrows(NullPointerException.class, () -> new PlazaPotionSeeder.FurnaceSpec(
                "fugu_hub", WORLD_UID, 1, 0, 0, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new PlazaPotionSeeder.FurnaceSpec(
                "fugu_hub", WORLD_UID, 1, 0, 0, 0, ""));
    }

    @Test
    void spiSignaturesAreUsableThroughMinimalStubs() {
        PlazaAvailabilitySpi availability = new PlazaAvailabilitySpi() {
            @Override
            public boolean isPlazaAvailable() {
                return true;
            }

            @Override
            public boolean isPlazaAvailableFor(UUID playerId) {
                return playerId != null;
            }
        };
        assertTrue(availability.isPlazaAvailable());
        assertTrue(availability.isPlazaAvailableFor(WORLD_UID));
        assertFalse(availability.isPlazaAvailableFor(null));

        PlazaTraderSeeder traders = stalls -> {
            assertNotNull(stalls);
            return new PlazaTraderSeeder.SeedReport(stalls.size(), 0, 0, 0, 0);
        };
        assertEquals(1, traders.ensureTraders(List.of(new PlazaTraderSeeder.StallSpec(
                "t", "fugu_hub", WORLD_UID, 1, 0, 0, 0, 0f))).spawnedOrBound());

        PlazaCookingSeeder cooking = new PlazaCookingSeeder() {
            @Override
            public int ensurePublicStations(List<PlazaCookingSeeder.StationSpec> specs) {
                return specs.size();
            }

            @Override
            public org.bukkit.inventory.ItemStack createTrialTorafugu() {
                return null; // signature pin only; Bukkit item creation is Lane B2's job
            }

            @Override
            public org.bukkit.inventory.ItemStack createTrialDashiKombu() {
                return null;
            }
        };
        assertEquals(2, cooking.ensurePublicStations(List.of(
                new PlazaCookingSeeder.StationSpec(
                        PlazaCookingSeeder.StationKind.CUTTING_BOARD, "fugu_hub", WORLD_UID, 1, 0, 0, 0, 0f),
                new PlazaCookingSeeder.StationSpec(
                        PlazaCookingSeeder.StationKind.CAULDRON, "fugu_hub", WORLD_UID, 1, 4, 0, 0, 0f))));

        PlazaLoungeSeeder lounge = specs -> specs.size();
        assertEquals(1, lounge.ensurePublicTables(List.of(new PlazaLoungeSeeder.TableSpec(
                PlazaLoungeSeeder.TableKind.POKER_TABLE, "fugu_hub", WORLD_UID, 1, 0, 0, 0, "east"))));

        PlazaPotionSeeder potions = spec -> spec != null;
        assertTrue(potions.ensurePublicAlchemyFurnace(
                new PlazaPotionSeeder.FurnaceSpec("fugu_hub", WORLD_UID, 1, 0, 0, 0, "west")));
    }
}
