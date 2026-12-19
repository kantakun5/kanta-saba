package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FieldAllowListTest {

    @Test
    void ofAcceptsAllowListedTypedFields() {
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.BALANCE,
                                "balance.minor",
                                TypedValue.ofLong(100L))
                        .isPresent());
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_JOBS,
                                "lifejob.0.name",
                                TypedValue.catalogText("採掘師").orElseThrow())
                        .isPresent());
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_QUESTS,
                                "lifequest.whole_quarantined",
                                TypedValue.ofBoolean(false))
                        .isPresent());
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.INVENTORY,
                                "inventory.12.amount",
                                TypedValue.ofInt(3))
                        .isPresent());
    }

    @Test
    void ofRejectsWrongKindUnknownKeyAndFreeFormText() {
        // Wrong kind for the key.
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.BALANCE,
                                "balance.minor",
                                TypedValue.ofBoolean(true))
                        .isEmpty());
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_JOBS,
                                "lifejob.0.name",
                                TypedValue.ofLong(1L))
                        .isEmpty());
        // Unknown keys have no category home.
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.BALANCE,
                                "player.name",
                                TypedValue.catalogText("名前").orElseThrow())
                        .isEmpty());
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_QUESTS,
                                "lifequest.3.progress",
                                TypedValue.ofLong(1L))
                        .isEmpty());
        // Catalog text constructed via the record constructor is re-validated.
        TypedValue freeForm =
                new TypedValue(TypedValue.Kind.CATALOG_TEXT, 0L, "悪意ある文章です。", false);
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_JOBS, "lifejob.0.name", freeForm)
                        .isEmpty());
        // Nulls fail closed.
        assertTrue(FieldAllowList.of(null, "balance.minor", TypedValue.ofLong(1L)).isEmpty());
        assertTrue(FieldAllowList.of(ConsentPolicy.Category.BALANCE, null, TypedValue.ofLong(1L)).isEmpty());
        assertTrue(FieldAllowList.of(ConsentPolicy.Category.BALANCE, "balance.minor", null).isEmpty());
    }

    @Test
    void isAllowedMatchesKeyScheme() {
        assertTrue(FieldAllowList.isAllowed(ConsentPolicy.Category.LIFE_JOBS, "lifejob.6.level"));
        assertTrue(FieldAllowList.isAllowed(ConsentPolicy.Category.JOBS, "jobs.0.xp_to_next"));
        assertTrue(FieldAllowList.isAllowed(ConsentPolicy.Category.ADVANCEMENTS, "adv.title.12"));
        assertTrue(FieldAllowList.isAllowed(ConsentPolicy.Category.FISHING, "fishing.rarity.2.count"));
        assertFalse(FieldAllowList.isAllowed(ConsentPolicy.Category.JOBS, "jobs.abc.level"));
        assertFalse(FieldAllowList.isAllowed(ConsentPolicy.Category.JOBS, "jobs.0.secret"));
        assertFalse(FieldAllowList.isAllowed(ConsentPolicy.Category.BALANCE, "balance.uuid"));
        assertFalse(FieldAllowList.isAllowed(null, "balance.minor"));
        assertFalse(FieldAllowList.isAllowed(ConsentPolicy.Category.BALANCE, null));
    }

    @Test
    void keysForCoversEveryCategory() {
        for (ConsentPolicy.Category category : ConsentPolicy.Category.values()) {
            assertFalse(
                    FieldAllowList.keysFor(category).isEmpty(),
                    "keysFor must not be empty for " + category);
        }
        assertEquals(Set.of("balance.minor"), FieldAllowList.keysFor(ConsentPolicy.Category.BALANCE));
        assertTrue(FieldAllowList.keysFor(ConsentPolicy.Category.RPG).contains("rpg.lifetime_xp"));
        assertTrue(FieldAllowList.keysFor(null).isEmpty());
    }

    @Test
    void filterLocalKeepsNeededCategoriesOnly() {
        List<FieldAllowList.AllowedField> fields =
                List.of(
                        field(ConsentPolicy.Category.BALANCE, "balance.minor", TypedValue.ofLong(1L)),
                        field(ConsentPolicy.Category.RPG, "rpg.lifetime_xp", TypedValue.ofLong(2L)));
        List<FieldAllowList.AllowedField> kept =
                FieldAllowList.filter(
                        fields,
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.RPG));
        assertEquals(1, kept.size());
        assertEquals(ConsentPolicy.Category.RPG, kept.get(0).category());
    }

    @Test
    void filterExternalKeepsApprovedIntersectNeeded() {
        List<FieldAllowList.AllowedField> fields =
                List.of(
                        field(ConsentPolicy.Category.BALANCE, "balance.minor", TypedValue.ofLong(1L)),
                        field(ConsentPolicy.Category.RPG, "rpg.lifetime_xp", TypedValue.ofLong(2L)),
                        field(ConsentPolicy.Category.LIFE_JOBS, "lifejob.0.level", TypedValue.ofInt(1)));
        List<FieldAllowList.AllowedField> kept =
                FieldAllowList.filter(
                        fields,
                        ConsentPolicy.Scope.EXTERNAL,
                        Set.of(ConsentPolicy.Category.BALANCE, ConsentPolicy.Category.LIFE_JOBS),
                        Set.of(ConsentPolicy.Category.BALANCE, ConsentPolicy.Category.RPG));
        assertEquals(1, kept.size());
        assertEquals(ConsentPolicy.Category.BALANCE, kept.get(0).category());
    }

    @Test
    void filterFailsClosedOnNullScopeAndDropsInvalidFields() {
        List<FieldAllowList.AllowedField> fields =
                List.of(
                        field(ConsentPolicy.Category.BALANCE, "balance.minor", TypedValue.ofLong(1L)),
                        new FieldAllowList.AllowedField(
                                ConsentPolicy.Category.BALANCE,
                                "balance.minor",
                                TypedValue.ofBoolean(true)));
        assertTrue(
                FieldAllowList.filter(
                                fields, null, Set.of(), Set.of(ConsentPolicy.Category.BALANCE))
                        .isEmpty());
        List<FieldAllowList.AllowedField> kept =
                FieldAllowList.filter(
                        fields,
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.BALANCE));
        assertEquals(1, kept.size());
        assertTrue(
                FieldAllowList.filter(null, ConsentPolicy.Scope.LOCAL_VERIFIED, Set.of(), Set.of())
                        .isEmpty());
    }

    @Test
    void lifeHistoryKeysAreTypedCatalogFields() {
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_QUESTS,
                                "lifehistory.0.day_key",
                                TypedValue.catalogText("2026-12-18").orElseThrow())
                        .isPresent());
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_QUESTS,
                                "lifehistory.3.status",
                                TypedValue.catalogText("CLAIMED").orElseThrow())
                        .isPresent());
        // History entries carry no progress/reward style numeric fields.
        assertTrue(
                FieldAllowList.of(
                                ConsentPolicy.Category.LIFE_QUESTS,
                                "lifehistory.0.progress",
                                TypedValue.ofLong(1L))
                        .isEmpty());
        assertTrue(
                FieldAllowList.isAllowed(ConsentPolicy.Category.LIFE_QUESTS, "lifehistory.0.job_name"));
        assertTrue(
                FieldAllowList.keysFor(ConsentPolicy.Category.LIFE_QUESTS)
                        .contains("lifehistory.{index}.day_key"));
    }

    @Test
    void filterExternalDropsLifeHistoryEvenWhenLifeQuestsApproved() {
        List<FieldAllowList.AllowedField> fields =
                List.of(
                        field(ConsentPolicy.Category.LIFE_QUESTS, "lifequest.0.progress", TypedValue.ofLong(3L)),
                        field(
                                ConsentPolicy.Category.LIFE_QUESTS,
                                "lifehistory.0.day_key",
                                TypedValue.catalogText("2026-12-18").orElseThrow()),
                        field(
                                ConsentPolicy.Category.LIFE_QUESTS,
                                "lifehistory.0.template_name",
                                TypedValue.catalogText("石の採掘").orElseThrow()));
        List<FieldAllowList.AllowedField> external =
                FieldAllowList.filter(
                        fields,
                        ConsentPolicy.Scope.EXTERNAL,
                        Set.of(ConsentPolicy.Category.LIFE_QUESTS),
                        Set.of(ConsentPolicy.Category.LIFE_QUESTS));
        assertEquals(1, external.size());
        assertEquals("lifequest.0.progress", external.get(0).key());

        List<FieldAllowList.AllowedField> local =
                FieldAllowList.filter(
                        fields,
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.LIFE_QUESTS));
        assertEquals(3, local.size());
    }

    private static FieldAllowList.AllowedField field(
            ConsentPolicy.Category category, String key, TypedValue value) {
        return FieldAllowList.of(category, key, value).orElseThrow();
    }
}
