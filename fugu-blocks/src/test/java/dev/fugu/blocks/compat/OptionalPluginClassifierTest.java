package dev.fugu.blocks.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class OptionalPluginClassifierTest {

    @Test
    void absentRequiresBothSignalsToAgree() {
        assertEquals(OptionalPluginPresence.NOT_INSTALLED,
                OptionalPluginClassifier.classify(OptionalPluginProbeFacts.absent("FuguSignShop")));
        assertEquals(OptionalPluginPresence.NOT_INSTALLED,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguSignShop", false, false, null, null)));
    }

    @Test
    void jarAbsentButManagerClaimsPresenceIsInvalidNotAbsent() {
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguSignShop", false, true, true, true)));
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguSignShop", false, null, null, null)));
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguSignShop", false, false, true, false)));
    }

    @Test
    void jarPresentButUndetectableIsInvalid() {
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("Vault", true, null, null, null)));
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("Vault", true, false, false, false)));
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("Vault", true, true, null, true)));
    }

    @Test
    void installedButNotEnabledIsDistinctFromAbsentAndInvalid() {
        assertEquals(OptionalPluginPresence.INSTALLED_NOT_ENABLED,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguCombat", true, true, false, true)));
        assertEquals(OptionalPluginPresence.INSTALLED_NOT_ENABLED,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguCombat", true, true, false, false)));
    }

    @Test
    void enabledRequiresCompatibleClasses() {
        assertEquals(OptionalPluginPresence.INSTALLED_ENABLED,
                OptionalPluginClassifier.classify(OptionalPluginProbeFacts.installedEnabled("FuguCombat")));
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguCombat", true, true, true, false)));
        assertEquals(OptionalPluginPresence.INSTALLED_INVALID,
                OptionalPluginClassifier.classify(
                        new OptionalPluginProbeFacts("FuguCombat", true, true, true, null)));
    }

    @Test
    void presenceHelpersSeparateAbsentFromInvalid() {
        assertEquals(true, OptionalPluginPresence.NOT_INSTALLED.isAbsent());
        assertEquals(false, OptionalPluginPresence.INSTALLED_INVALID.isAbsent());
        assertEquals(true, OptionalPluginPresence.INSTALLED_INVALID.isFailClosedInvalid());
        assertEquals(true, OptionalPluginPresence.INSTALLED_NOT_ENABLED.isFailClosedInvalid());
        assertEquals(false, OptionalPluginPresence.INSTALLED_ENABLED.isFailClosedInvalid());
        assertThrows(IllegalArgumentException.class,
                () -> new OptionalPluginProbeFacts(" ", true, true, true, true));
    }
}
