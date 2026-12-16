package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.life.activity.RegisteredSourceRegistry.AllowedParentSpec;

class RegisteredSourceRegistryTest {

    @Test
    void sourceIdShapeForbidsColonAndRequiresLowercaseStart() {
        assertTrue(RegisteredSourceRegistry.isValidSourceId("fugu_life"));
        assertTrue(RegisteredSourceRegistry.isValidSourceId("ab"));
        assertFalse(RegisteredSourceRegistry.isValidSourceId("a"));
        assertFalse(RegisteredSourceRegistry.isValidSourceId("fugu:life"));
        assertFalse(RegisteredSourceRegistry.isValidSourceId("Fugu_life"));
        assertFalse(RegisteredSourceRegistry.isValidSourceId("fugu life"));
        assertFalse(RegisteredSourceRegistry.isValidSourceId("a".repeat(25)));
        assertFalse(RegisteredSourceRegistry.isValidSourceId(null));
    }

    @Test
    void registerRejectsInvalidSourceId() {
        RegisteredSourceRegistry registry = new RegisteredSourceRegistry();
        assertThrows(IllegalArgumentException.class, () -> registry.register(
                "bad:source", new AllowedParentSpec("life", "solo", 2)));
    }

    @Test
    void defaultRegistryMatchesSpecExamplesAndCrossSourceParent() {
        RegisteredSourceRegistry registry = RegisteredSourceRegistry.createDefault();
        CanonicalParentId cast = new CanonicalParentId("fishing", "cast", List.of("cast-uuid-1"));
        assertTrue(registry.isRegistered("fugu_life", cast));
        assertTrue(registry.isRegistered("fugu_fishing", cast));
        assertFalse(registry.isRegistered("fugu_cooking", cast));
        CanonicalParentId dish = new CanonicalParentId("cooking", "dish", List.of("dish-1"));
        assertTrue(registry.isRegistered("fugu_cooking", dish));
        assertFalse(registry.isRegistered("fugu_fishing", dish));
        // component count is part of the allow-listed shape
        CanonicalParentId wrongCount = new CanonicalParentId("fishing", "cast", List.of("a", "b"));
        assertFalse(registry.isRegistered("fugu_fishing", wrongCount));
        assertEquals(3, registry.allowedSpecs("fugu_life").size());
        assertTrue(registry.allowedSpecs("fugu_life")
                .contains(new AllowedParentSpec("explorer", "chunk", 2)));
        assertTrue(registry.sourceIds().contains("fugu_fishing"));
    }

    @Test
    void oneSourceMayHoldManyParentShapes() {
        RegisteredSourceRegistry registry = new RegisteredSourceRegistry();
        registry.register("src_one", new AllowedParentSpec("life", "solo", 2));
        registry.register("src_one", new AllowedParentSpec("crop", "harvest", 1));
        assertEquals(2, registry.allowedSpecs("src_one").size());
        assertTrue(registry.isRegistered("src_one",
                new CanonicalParentId("crop", "harvest", List.of("crop-1"))));
    }
}
