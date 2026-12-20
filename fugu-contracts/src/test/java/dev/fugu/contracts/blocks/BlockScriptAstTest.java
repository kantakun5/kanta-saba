package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlockScriptAstTest {

    private static BlockScriptAst.ScriptNode msg(String text) {
        return BlockScriptAst.ScriptNode.message(
                BlockScriptAst.Trigger.ON_PLACE, BlockScriptAst.Condition.ALWAYS, text);
    }

    @Test
    void scriptValidWithinBudgets() {
        BlockScriptAst script = BlockScriptAst.of(List.of(
                msg("Hello!"),
                BlockScriptAst.ScriptNode.sound(BlockScriptAst.Trigger.ON_BREAK,
                        BlockScriptAst.Condition.ALWAYS, "minecraft:block.note_block.pling"),
                BlockScriptAst.ScriptNode.particle(BlockScriptAst.Trigger.ON_INTERACT,
                        BlockScriptAst.Condition.CHANCE_PERCENT,
                        "minecraft:heart").withChancePercent(50),
                BlockScriptAst.ScriptNode.effect(BlockScriptAst.Trigger.ON_STEP,
                        BlockScriptAst.Condition.PLAYER_WITHIN_RADIUS,
                        "minecraft:speed", 2, 15).withPlayerRadius(8),
                BlockScriptAst.ScriptNode.launch(BlockScriptAst.Trigger.ON_INTERACT,
                        BlockScriptAst.Condition.ALWAYS, 1.6),
                BlockScriptAst.ScriptNode.teleport(BlockScriptAst.Trigger.ON_BREAK,
                        BlockScriptAst.Condition.ALWAYS, 8.0),
                BlockScriptAst.ScriptNode.glow(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.ALWAYS, 200),
                BlockScriptAst.ScriptNode.pulseRedstone(BlockScriptAst.Trigger.ON_REDSTONE_POWER,
                        BlockScriptAst.Condition.REDSTONE_ON, 20),
                BlockScriptAst.ScriptNode.breakSelf(BlockScriptAst.Trigger.ON_INVENTORY,
                        BlockScriptAst.Condition.IS_DAY),
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PERIODIC,
                        BlockScriptAst.Condition.IS_NIGHT, "tick").withPeriodicInterval(10)));
        script.validate();
        assertTrue(script.estimatedSteps() <= CustomBlockContract.MAX_SCRIPT_STEPS);
        assertEquals(1, BlockScriptAst.SCRIPT_VERSION);
        assertEquals(9, BlockScriptAst.ActionKind.values().length);
        assertEquals(7, BlockScriptAst.Trigger.values().length);
        assertEquals(6, BlockScriptAst.Condition.values().length);
    }

    @Test
    void scriptBudgetsEnforced() {
        // Node cap.
        List<BlockScriptAst.ScriptNode> many = new ArrayList<>();
        for (int i = 0; i <= CustomBlockContract.MAX_SCRIPT_NODES; i++) {
            many.add(msg("m" + i));
        }
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(many).validate());

        // Step cap: teleport (1+3=4) * (1+depth3=4) = 16 steps each; 17 nodes = 272 > 256.
        List<BlockScriptAst.ScriptNode> heavy = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            heavy.add(BlockScriptAst.ScriptNode.teleport(
                    BlockScriptAst.Trigger.ON_PLACE, BlockScriptAst.Condition.ALWAYS, 8.0, 3));
        }
        assertEquals(272, BlockScriptAst.of(heavy).estimatedSteps());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(heavy).validate());

        // Standalone estimatedSteps() saturates instead of overflowing on extreme depths.
        BlockScriptAst.ScriptNode extreme = BlockScriptAst.ScriptNode.message(
                BlockScriptAst.Trigger.ON_PLACE, BlockScriptAst.Condition.ALWAYS, "x", Integer.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, extreme.estimatedSteps());
        assertEquals(Integer.MAX_VALUE, BlockScriptAst.of(List.of(extreme, extreme)).estimatedSteps());

        // Chain depth cap.
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.ALWAYS, "deep", 4))).validate());
        BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.ALWAYS, "deep", 3))).validate();

        // Periodic interval floor (on a genuinely periodic node).
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PERIODIC,
                        BlockScriptAst.Condition.ALWAYS, "x").withPeriodicInterval(9))).validate());
        // Interval on a non-periodic trigger is stray data (even a harmless-looking 10 ticks).
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                new BlockScriptAst.ScriptNode(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.ALWAYS, BlockScriptAst.ActionKind.MESSAGE,
                        10, null, null, "x", null, null, null, null, null, null, null, null, 0))).validate());
        BlockScriptAst.of(List.of(BlockScriptAst.ScriptNode.message(
                BlockScriptAst.Trigger.ON_PERIODIC, BlockScriptAst.Condition.ALWAYS, "x")
                .withPeriodicInterval(10))).validate();
    }

    @Test
    void scriptArgumentBoundsEnforced() {
        BlockScriptAst.of(List.of(msg("a".repeat(80)))).validate();
        assertThrows(IllegalArgumentException.class,
                () -> BlockScriptAst.of(List.of(msg("a".repeat(81)))).validate());
        assertThrows(IllegalArgumentException.class,
                () -> BlockScriptAst.of(List.of(msg(""))).validate());

        BlockScriptAst.of(List.of(BlockScriptAst.ScriptNode.launch(
                BlockScriptAst.Trigger.ON_INTERACT, BlockScriptAst.Condition.ALWAYS, 1.6))).validate();
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.launch(BlockScriptAst.Trigger.ON_INTERACT,
                        BlockScriptAst.Condition.ALWAYS, 1.7))).validate());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.launch(BlockScriptAst.Trigger.ON_INTERACT,
                        BlockScriptAst.Condition.ALWAYS, 0.0))).validate());

        BlockScriptAst.of(List.of(BlockScriptAst.ScriptNode.teleport(
                BlockScriptAst.Trigger.ON_BREAK, BlockScriptAst.Condition.ALWAYS, 8.0))).validate();
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.teleport(BlockScriptAst.Trigger.ON_BREAK,
                        BlockScriptAst.Condition.ALWAYS, 8.1))).validate());

        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.effect(BlockScriptAst.Trigger.ON_STEP,
                        BlockScriptAst.Condition.ALWAYS, "minecraft:speed", 3, 10))).validate());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.effect(BlockScriptAst.Trigger.ON_STEP,
                        BlockScriptAst.Condition.ALWAYS, "minecraft:speed", 1, 16))).validate());
        BlockScriptAst.of(List.of(BlockScriptAst.ScriptNode.effect(
                BlockScriptAst.Trigger.ON_STEP, BlockScriptAst.Condition.ALWAYS,
                "minecraft:speed", 2, 15))).validate();
    }

    @Test
    void scriptForbiddenOperationsRejected() {
        // Command / URL / file / reflection markers in message text.
        for (String bad : new String[] {
            "/op someone", " /op someone", "  /op someone", "http://evil.example/x",
            "https://evil.example", "C:\\secrets\\key",
            "java.lang.Runtime", "line1\nline2", "file:///etc/passwd"
        }) {
            assertThrows(IllegalArgumentException.class,
                    () -> BlockScriptAst.of(List.of(msg(bad))).validate(), bad);
        }
        // Non-allow-listed sound / particle / effect ids.
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.sound(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.ALWAYS, "minecraft:evil.command"))).validate());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.particle(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.ALWAYS, "minecraft:explosion"))).validate());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.effect(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.ALWAYS, "minecraft:poison", 1, 5))).validate());
        // Unknown wire names fail closed at the parsing boundary.
        assertThrows(IllegalArgumentException.class,
                () -> BlockScriptAst.Trigger.fromWireName("ON_EXPLODE"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockScriptAst.Condition.fromWireName("ON_FIRE"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockScriptAst.ActionKind.fromWireName("RUN_COMMAND"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockScriptAst.ActionKind.fromWireName("GIVE_ITEM"));
        // Stray fields: an EFFECT node also carrying a message.
        BlockScriptAst.ScriptNode stray = new BlockScriptAst.ScriptNode(
                BlockScriptAst.Trigger.ON_STEP, BlockScriptAst.Condition.ALWAYS,
                BlockScriptAst.ActionKind.EFFECT, null, null, null, "hi", null, null,
                "minecraft:speed", 1, 5, null, null, null, 0);
        assertThrows(IllegalArgumentException.class,
                () -> BlockScriptAst.of(List.of(stray)).validate());
    }

    @Test
    void scriptConditionArgumentsEnforced() {
        // Chance without a percent, and out-of-range percents.
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.CHANCE_PERCENT, "x"))).validate());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.CHANCE_PERCENT, "x").withChancePercent(0))).validate());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.CHANCE_PERCENT, "x").withChancePercent(101))).validate());
        // Radius conditions.
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.PLAYER_WITHIN_RADIUS, "x"))).validate());
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                BlockScriptAst.ScriptNode.message(BlockScriptAst.Trigger.ON_PLACE,
                        BlockScriptAst.Condition.PLAYER_WITHIN_RADIUS, "x").withPlayerRadius(33))).validate());
        BlockScriptAst.of(List.of(BlockScriptAst.ScriptNode.message(
                BlockScriptAst.Trigger.ON_PLACE, BlockScriptAst.Condition.PLAYER_WITHIN_RADIUS, "x")
                .withPlayerRadius(32))).validate();
        // ALWAYS with a stray chance argument.
        assertThrows(IllegalArgumentException.class, () -> BlockScriptAst.of(List.of(
                msg("x").withChancePercent(50))).validate());
    }

    @Test
    void validateScriptDtos() {
        BlockGenDtos.ValidateScriptRequest valid = new BlockGenDtos.ValidateScriptRequest(
                "req-2", BlockScriptAst.of(List.of(msg("hi"))));
        assertEquals("req-2", valid.requestId());
        // Invalid scripts must be passable to the validate endpoint (no validation in the DTO):
        // construction succeeds, script.validate() itself still fails closed, and the endpoint
        // can answer ScriptValidationResult.invalid(...).
        BlockScriptAst invalidScript = BlockScriptAst.of(List.of(msg("/op x")));
        BlockGenDtos.ValidateScriptRequest invalidReq =
                new BlockGenDtos.ValidateScriptRequest("req-2", invalidScript);
        assertEquals(invalidScript, invalidReq.script());
        assertThrows(IllegalArgumentException.class, invalidScript::validate);
        BlockGenDtos.ScriptValidationResult invalidResult =
                BlockGenDtos.ScriptValidationResult.invalid("req-2", "SCRIPT_FORBIDDEN_OPERATION");
        assertTrue(!invalidResult.valid());
        assertThrows(NullPointerException.class,
                () -> new BlockGenDtos.ValidateScriptRequest("req-2", null));
        BlockGenDtos.ScriptValidationResult invalid = BlockGenDtos.ScriptValidationResult.invalid("r", "bad");
        assertTrue(!invalid.valid());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.ScriptValidationResult(
                "r", true, List.of("err"), 0, 0));
        // An invalid result must carry at least one error.
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.ScriptValidationResult(
                "r", false, List.of(), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.ScriptValidationResult(
                "r", false, null, 0, 0));
    }
}
