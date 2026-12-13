package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.economy.LoungeClaimService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Wave 2B shared-file wiring contracts ([G8-M43-02/06/09/12], [G2-M11-04] server side):
 * plugin.yml alias cleanup, distance-required action classification, billiard direct-specification
 * gate, and the idempotent delivery classification used by the installation deliverer.
 */
class Wave2BWiringTest {

    @Test
    void pluginYmlDropsConflictingAliasesAndAddsBj3d() throws Exception {
        String yml;
        try (InputStream in = getClass().getResourceAsStream("/plugin.yml")) {
            assertNotNull(in, "plugin.yml must be on the test classpath");
            yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        List<String> aliasLines = yml.lines()
                .map(String::trim)
                .filter(line -> line.startsWith("- "))
                .toList();
        assertTrue(aliasLines.contains("- bj3d"), "lounge aliases must offer bj3d: " + aliasLines);
        assertFalse(aliasLines.contains("- blackjack"),
                "lounge must not shadow the FuguGacha blackjack command: " + aliasLines);
        assertFalse(aliasLines.contains("- coinflip"),
                "cointoss must not shadow the FuguGacha coinflip command: " + aliasLines);
        assertTrue(aliasLines.contains("- ct") && aliasLines.contains("- toss"));

        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeCommand.aliasTypeFilter("bj3d"));
        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeCommand.aliasTypeFilter("BJ3D"));
        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeCommand.aliasTypeFilter("blackjack"));
        assertEquals(LoungeType.ROULETTE_TABLE, LoungeCommand.aliasTypeFilter("roulette"));
    }

    @Test
    void rouletteAndBlackjackDistanceRequiredClassification() {
        for (String act : List.of("bet", "remove", "undo", "clear", "rebet", "double", "2x", "spin", "mode", "reset", "join", "BET")) {
            assertTrue(LoungeCommand.isRouletteDistanceRequired(act), "roulette act: " + act);
        }
        for (String act : List.of("leave", "status", "", "unknown")) {
            assertFalse(LoungeCommand.isRouletteDistanceRequired(act), "roulette act: " + act);
        }
        assertFalse(LoungeCommand.isRouletteDistanceRequired(null));

        for (String act : List.of("bet", "deal", "ready", "hit", "stand", "double", "dd", "split",
                "surrender", "insurance", "ins", "mode", "HIT")) {
            assertTrue(LoungeCommand.isBlackjackDistanceRequired(act), "blackjack act: " + act);
        }
        for (String act : List.of("leave", "status", "chip", "refill", "", "unknown")) {
            assertFalse(LoungeCommand.isBlackjackDistanceRequired(act), "blackjack act: " + act);
        }
        assertFalse(LoungeCommand.isBlackjackDistanceRequired(null));
    }

    @Test
    void billiardDirectSpecificationRequiresAdminFreeSolo() {
        // General player: direct power/yaw always rejected (gauge cannot be bypassed).
        assertFalse(BilliardManager.canUseDirectSpecification(false, 0L, true));
        assertFalse(BilliardManager.canUseDirectSpecification(false, 0L, false));
        // Stake matches and versus matches reject even for admins.
        assertFalse(BilliardManager.canUseDirectSpecification(true, 100L, true));
        assertFalse(BilliardManager.canUseDirectSpecification(true, 0L, false));
        assertFalse(BilliardManager.canUseDirectSpecification(false, 100L, false));
        // Only admin + free-entry + solo practice may specify directly.
        assertTrue(BilliardManager.canUseDirectSpecification(true, 0L, true));
    }

    @Test
    void deliveryClassificationIsIdempotentAndFullSafe() {
        LoungeClaimService.ItemDeliverer.DeliveryOutcome given = LoungeClaimService.ItemDeliverer.DeliveryOutcome.GIVEN;
        LoungeClaimService.ItemDeliverer.DeliveryOutcome already = LoungeClaimService.ItemDeliverer.DeliveryOutcome.ALREADY_GIVEN;
        LoungeClaimService.ItemDeliverer.DeliveryOutcome noSpace = LoungeClaimService.ItemDeliverer.DeliveryOutcome.NO_SPACE;

        assertEquals(noSpace, LoungeInstallationManager.classifyDelivery(false, true, true),
                "offline players keep the entitlement");
        assertEquals(noSpace, LoungeInstallationManager.classifyDelivery(false, false, true));
        assertEquals(already, LoungeInstallationManager.classifyDelivery(true, true, true),
                "crash re-delivery must not double-grant");
        assertEquals(already, LoungeInstallationManager.classifyDelivery(true, true, false),
                "already-tagged wins even when the inventory is now full");
        assertEquals(noSpace, LoungeInstallationManager.classifyDelivery(true, false, false),
                "full inventory keeps ENTITLED, never drops at feet");
        assertEquals(given, LoungeInstallationManager.classifyDelivery(true, false, true));
    }
}
