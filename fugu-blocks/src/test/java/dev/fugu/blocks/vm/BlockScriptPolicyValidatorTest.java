package dev.fugu.blocks.vm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockScriptAst.ActionKind;
import dev.fugu.contracts.blocks.BlockScriptAst.Condition;
import dev.fugu.contracts.blocks.BlockScriptAst.ScriptNode;
import dev.fugu.contracts.blocks.BlockScriptAst.Trigger;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 7x6x9 pre-charge policy (design 4.1/4.2): exhaustive allowed-cell matrix,
 * REDSTONE_ON ban, empty normalization, pulse physics and canonical decimals.
 */
class BlockScriptPolicyValidatorTest {
    private final BlockScriptPolicyValidator validator = new BlockScriptPolicyValidator();

    private static BlockPhysicsSpec physics(boolean conductive, BlockRenderLayer layer) {
        return new BlockPhysicsSpec(layer, 0, conductive, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
    }

    private static BlockPhysicsSpec movableConductiveSolid() {
        return new BlockPhysicsSpec(BlockRenderLayer.SOLID, 0, true, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    }

    private static ScriptNode nodeFor(Trigger trigger, ActionKind action) {
        ScriptNode node = switch (action) {
            case MESSAGE -> ScriptNode.message(trigger, Condition.ALWAYS, "hello");
            case SOUND -> ScriptNode.sound(trigger, Condition.ALWAYS,
                    BlockScriptAst.ALLOWED_SOUNDS.iterator().next());
            case PARTICLE -> ScriptNode.particle(trigger, Condition.ALWAYS,
                    BlockScriptAst.ALLOWED_PARTICLES.iterator().next());
            case EFFECT -> ScriptNode.effect(trigger, Condition.ALWAYS,
                    BlockScriptAst.ALLOWED_EFFECTS.iterator().next(), 0, 5);
            case LAUNCH -> ScriptNode.launch(trigger, Condition.ALWAYS, 1.0);
            case TELEPORT -> ScriptNode.teleport(trigger, Condition.ALWAYS, 4.0);
            case GLOW -> ScriptNode.glow(trigger, Condition.ALWAYS, 20);
            case PULSE_REDSTONE -> ScriptNode.pulseRedstone(trigger, Condition.ALWAYS, 20);
            case BREAK_SELF -> ScriptNode.breakSelf(trigger, Condition.ALWAYS);
        };
        return trigger == Trigger.ON_PERIODIC ? node.withPeriodicInterval(10) : node;
    }

    /** Independently transcribed design 4.2 table (41 allowed cells). */
    private static Set<String> expectedAllowedCells() {
        return Set.of(
                // ON_PLACE: TELEPORT/BREAK_SELF denied
                "ON_PLACE:MESSAGE", "ON_PLACE:SOUND", "ON_PLACE:PARTICLE", "ON_PLACE:EFFECT",
                "ON_PLACE:LAUNCH", "ON_PLACE:GLOW", "ON_PLACE:PULSE_REDSTONE",
                // ON_INTERACT / ON_STEP: all nine
                "ON_INTERACT:MESSAGE", "ON_INTERACT:SOUND", "ON_INTERACT:PARTICLE", "ON_INTERACT:EFFECT",
                "ON_INTERACT:LAUNCH", "ON_INTERACT:TELEPORT", "ON_INTERACT:GLOW",
                "ON_INTERACT:PULSE_REDSTONE", "ON_INTERACT:BREAK_SELF",
                "ON_STEP:MESSAGE", "ON_STEP:SOUND", "ON_STEP:PARTICLE", "ON_STEP:EFFECT",
                "ON_STEP:LAUNCH", "ON_STEP:TELEPORT", "ON_STEP:GLOW",
                "ON_STEP:PULSE_REDSTONE", "ON_STEP:BREAK_SELF",
                // ON_BREAK: effect/message/sound/particle only
                "ON_BREAK:MESSAGE", "ON_BREAK:SOUND", "ON_BREAK:PARTICLE", "ON_BREAK:EFFECT",
                // ON_PERIODIC / ON_REDSTONE_POWER: unmanned four
                "ON_PERIODIC:SOUND", "ON_PERIODIC:PARTICLE", "ON_PERIODIC:GLOW", "ON_PERIODIC:PULSE_REDSTONE",
                "ON_REDSTONE_POWER:SOUND", "ON_REDSTONE_POWER:PARTICLE", "ON_REDSTONE_POWER:GLOW",
                "ON_REDSTONE_POWER:PULSE_REDSTONE",
                // ON_INVENTORY: holder four
                "ON_INVENTORY:MESSAGE", "ON_INVENTORY:SOUND", "ON_INVENTORY:PARTICLE", "ON_INVENTORY:EFFECT");
    }

    @Test
    void exhaustiveSevenByNineMatrix() {
        Set<String> expected = expectedAllowedCells();
        assertEquals(41, expected.size());
        int allowedCount = 0;
        for (Trigger trigger : Trigger.values()) {
            for (ActionKind action : ActionKind.values()) {
                boolean expectAllowed = expected.contains(trigger.name() + ":" + action.name());
                BlockScriptAst ast = BlockScriptAst.of(List.of(nodeFor(trigger, action)));
                ScriptValidationResult result = validator.validate(ast, physics(true, BlockRenderLayer.SOLID));
                String cell = trigger + "/" + action;
                if (expectAllowed) {
                    allowedCount++;
                    assertTrue(result.valid(), cell + " must be allowed: " + result.reasons());
                    assertTrue(BlockScriptPolicyValidator.isAllowed(trigger, action), cell);
                } else {
                    assertFalse(result.valid(), cell + " must be rejected");
                    assertEquals(CustomBlockErrorCode.SCRIPT_INVALID, result.errorCode(), cell);
                    assertEquals(ScriptValidationResult.DETAIL_INVALID_SCRIPT_COMBINATION,
                            result.detail(), cell);
                    assertFalse(BlockScriptPolicyValidator.isAllowed(trigger, action), cell);
                }
            }
        }
        assertEquals(41, allowedCount);
        // EnumSet sanity: every action is allowed somewhere and denied somewhere.
        for (ActionKind action : ActionKind.values()) {
            assertTrue(expected.stream().anyMatch(c -> c.endsWith(":" + action.name())), String.valueOf(action));
        }
        assertEquals(EnumSet.allOf(ActionKind.class).size(), ActionKind.values().length);
    }

    @Test
    void redstoneOnBannedForInventoryAndBreakOnly() {
        ScriptValidationResult inventory = validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.message(Trigger.ON_INVENTORY, Condition.REDSTONE_ON, "hi"))),
                physics(true, BlockRenderLayer.SOLID));
        assertFalse(inventory.valid());
        assertEquals(CustomBlockErrorCode.SCRIPT_INVALID, inventory.errorCode());
        assertEquals(ScriptValidationResult.DETAIL_INVALID_SCRIPT_COMBINATION, inventory.detail());

        ScriptValidationResult breakRedstone = validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.sound(Trigger.ON_BREAK, Condition.REDSTONE_ON,
                        BlockScriptAst.ALLOWED_SOUNDS.iterator().next()))),
                physics(true, BlockRenderLayer.SOLID));
        assertFalse(breakRedstone.valid());
        assertEquals(ScriptValidationResult.DETAIL_INVALID_SCRIPT_COMBINATION, breakRedstone.detail());

        // Cell-bound triggers may use REDSTONE_ON.
        assertTrue(validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.message(Trigger.ON_INTERACT, Condition.REDSTONE_ON, "hi"))),
                physics(true, BlockRenderLayer.SOLID)).valid());
        assertTrue(validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.sound(Trigger.ON_PLACE, Condition.REDSTONE_ON,
                        BlockScriptAst.ALLOWED_SOUNDS.iterator().next()))),
                physics(true, BlockRenderLayer.SOLID)).valid());
    }

    @Test
    void emptyNodesNormalizeToNoScript() {
        ScriptValidationResult result = validator.validate(
                BlockScriptAst.of(List.of()), physics(false, BlockRenderLayer.CUTOUT));
        assertTrue(result.valid());
        assertTrue(result.normalizedEmpty());
        assertFalse(result.hasScript());
        assertNull(result.errorCode());
        assertNull(result.detail());
        assertTrue(result.normalizedAst().nodes().isEmpty());

        ScriptValidationResult nullAst = validator.validate(null, physics(true, BlockRenderLayer.SOLID));
        assertTrue(nullAst.valid());
        assertTrue(nullAst.normalizedEmpty());
    }

    @Test
    void pulsePhysicsMustBeConductiveAndSolid() {
        BlockScriptAst pulse = BlockScriptAst.of(List.of(
                ScriptNode.pulseRedstone(Trigger.ON_INTERACT, Condition.ALWAYS, 20)));

        ScriptValidationResult nonConductive = validator.validate(pulse, physics(false, BlockRenderLayer.SOLID));
        assertFalse(nonConductive.valid());
        assertEquals(CustomBlockErrorCode.UNSUPPORTED_PHYSICS, nonConductive.errorCode());
        assertEquals(ScriptValidationResult.DETAIL_INCOMPATIBLE_SCRIPT_PHYSICS, nonConductive.detail());

        ScriptValidationResult cutout = validator.validate(pulse, physics(true, BlockRenderLayer.CUTOUT));
        assertFalse(cutout.valid());
        assertEquals(CustomBlockErrorCode.UNSUPPORTED_PHYSICS, cutout.errorCode());

        ScriptValidationResult unknownPhysics = validator.validate(pulse, null);
        assertFalse(unknownPhysics.valid());
        assertEquals(CustomBlockErrorCode.UNSUPPORTED_PHYSICS, unknownPhysics.errorCode());

        assertTrue(validator.validate(pulse, physics(true, BlockRenderLayer.SOLID)).valid());
        // MOVABLE piston policy is not an extra rejection ground (design 4.1 rule is
        // exactly conductive + SOLID); the pulse boundary governs start/stop.
        assertTrue(validator.validate(pulse, movableConductiveSolid()).valid());

        // Non-pulse scripts are unaffected by physics.
        assertTrue(validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.message(Trigger.ON_INTERACT, Condition.ALWAYS, "hi"))),
                physics(false, BlockRenderLayer.TRANSLUCENT)).valid());
    }

    @Test
    void canonicalDecimalBoundaries() {
        // Valid canonical forms and bounds (inclusive caps).
        assertTrue(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("1.6", "8").isEmpty());
        assertTrue(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("0.1", "0.5").isEmpty());
        assertTrue(BlockScriptPolicyValidator.validateCanonicalDecimalStrings(null, null).isEmpty());
        assertTrue(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("1", null).isEmpty());

        // Over-bound, zero, leading zeros, trailing fraction zeros, exponent, sign.
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("1.7", null).isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings(null, "8.1").isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("0", null).isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("01.0", null).isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("1.60", null).isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings(null, "8.0").isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("1e0", null).isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings("-1", null).isEmpty());
        assertFalse(BlockScriptPolicyValidator.validateCanonicalDecimalStrings(".5", null).isEmpty());

        // AST-level bounds go through the same canonical grammar.
        assertTrue(validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.launch(Trigger.ON_INTERACT, Condition.ALWAYS, 1.6))),
                physics(true, BlockRenderLayer.SOLID)).valid());
        ScriptValidationResult tooFast = validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.launch(Trigger.ON_INTERACT, Condition.ALWAYS, 1.7))),
                physics(true, BlockRenderLayer.SOLID));
        assertFalse(tooFast.valid());
        assertEquals(CustomBlockErrorCode.SCRIPT_INVALID, tooFast.errorCode());

        assertTrue(validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.teleport(Trigger.ON_INTERACT, Condition.ALWAYS, 8.0))),
                physics(true, BlockRenderLayer.SOLID)).valid());
        assertFalse(validator.validate(BlockScriptAst.of(List.of(
                ScriptNode.teleport(Trigger.ON_INTERACT, Condition.ALWAYS, 8.5))),
                physics(true, BlockRenderLayer.SOLID)).valid());
    }

    @Test
    void unmannedTriggersRejectSubjectRequiredActions() {
        // MESSAGE/EFFECT/LAUNCH/TELEPORT/BREAK_SELF on ON_PERIODIC/ON_REDSTONE_POWER.
        for (Trigger trigger : List.of(Trigger.ON_PERIODIC, Trigger.ON_REDSTONE_POWER)) {
            for (ActionKind subjectRequired : List.of(ActionKind.MESSAGE, ActionKind.EFFECT,
                    ActionKind.LAUNCH, ActionKind.TELEPORT, ActionKind.BREAK_SELF)) {
                assertFalse(BlockScriptPolicyValidator.isAllowed(trigger, subjectRequired),
                        trigger + "/" + subjectRequired);
            }
            for (ActionKind unmannedOk : List.of(ActionKind.SOUND, ActionKind.PARTICLE,
                    ActionKind.GLOW, ActionKind.PULSE_REDSTONE)) {
                assertTrue(BlockScriptPolicyValidator.isAllowed(trigger, unmannedOk),
                        trigger + "/" + unmannedOk);
            }
        }
    }
}
