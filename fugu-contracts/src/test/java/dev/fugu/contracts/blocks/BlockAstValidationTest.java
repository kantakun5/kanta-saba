package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlockAstValidationTest {

    // ----- BlockTextureAst -----

    private static List<BlockTextureAst.FaceOps> facesWith(BlockFace6 target, BlockTextureAst.TextureOp op) {
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            faces.add(new BlockTextureAst.FaceOps(face, face == target ? List.of(op) : List.of()));
        }
        return faces;
    }

    private static BlockTextureAst ast(BlockResolution resolution, List<BlockTextureAst.FaceOps> faces) {
        return BlockTextureAst.of(resolution, faces);
    }

    @Test
    void textureAstValidAndStripOrderFixed() {
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            faces.add(new BlockTextureAst.FaceOps(face, List.of(
                    BlockTextureAst.TextureOp.fill(0x112233),
                    BlockTextureAst.TextureOp.rect(0, 0, 15, 15, 0x445566),
                    BlockTextureAst.TextureOp.noise(2, 2, 9, 9, 42L, 0x778899),
                    BlockTextureAst.TextureOp.checker(0, 0, 7, 7, 2, 0x000000, 0xFFFFFF),
                    BlockTextureAst.TextureOp.gradient(0, 0, 15, 0, 0x000000, 0xFFFFFF),
                    BlockTextureAst.TextureOp.border(0, 0, 15, 15, 1, 0xABCDEF),
                    BlockTextureAst.TextureOp.line(0, 0, 15, 15, 0x123456),
                    BlockTextureAst.TextureOp.pixel(3, 4, 0x654321))));
        }
        BlockTextureAst texture = ast(BlockResolution.R16, faces);
        texture.validate();
        assertTrue(texture.isValid());
        assertEquals(1, BlockTextureAst.AST_VERSION);
        assertEquals(BlockFace6.UP, texture.faces().get(0).face());
        assertEquals(BlockFace6.WEST, texture.faces().get(5).face());
    }

    @Test
    void textureAstRejectsShapeViolations() {
        // Wrong order.
        List<BlockTextureAst.FaceOps> swapped = new ArrayList<>(facesWith(BlockFace6.UP,
                BlockTextureAst.TextureOp.fill(0)));
        swapped.set(0, new BlockTextureAst.FaceOps(BlockFace6.DOWN, List.of()));
        swapped.set(1, new BlockTextureAst.FaceOps(BlockFace6.UP, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> ast(BlockResolution.R16, swapped).validate());

        // Only 5 faces.
        assertThrows(IllegalArgumentException.class,
                () -> ast(BlockResolution.R16, facesWith(BlockFace6.UP,
                        BlockTextureAst.TextureOp.fill(0)).subList(0, 5)).validate());

        // >64 ops on one face.
        List<BlockTextureAst.TextureOp> many = new ArrayList<>();
        for (int i = 0; i <= CustomBlockContract.MAX_TEXTURE_OPS_PER_FACE; i++) {
            many.add(BlockTextureAst.TextureOp.fill(i));
        }
        List<BlockTextureAst.FaceOps> overCap = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            overCap.add(new BlockTextureAst.FaceOps(face, face == BlockFace6.UP ? many : List.of()));
        }
        assertThrows(IllegalArgumentException.class,
                () -> ast(BlockResolution.R16, overCap).validate());

        // Wrong version / resolution.
        assertThrows(IllegalArgumentException.class,
                () -> new BlockTextureAst(99, BlockResolution.R16,
                        facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.fill(0))).validate());
        assertThrows(IllegalArgumentException.class,
                () -> new BlockTextureAst(1, null,
                        facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.fill(0))).validate());
    }

    @Test
    void textureAstRejectsOutOfBoundsAndBadColours() {
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.rect(0, 0, 16, 0, 0))).validate());
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.rect(-1, 0, 3, 3, 0))).validate());
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R32,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.fill(0x1000000))).validate());
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.pixel(16, 0, 0))).validate());
        // A 32-wide rect is fine at R32 but not at R16.
        ast(BlockResolution.R32, facesWith(BlockFace6.UP,
                BlockTextureAst.TextureOp.rect(0, 0, 31, 31, 0))).validate();
    }

    @Test
    void textureAstRejectsMissingNoiseSeedAndMalformedOps() {
        BlockTextureAst.TextureOp seedlessNoise = new BlockTextureAst.TextureOp(
                BlockTextureAst.TextureOpKind.NOISE, 0, 0, 3, 3, 0, null, null, null, null, null,
                false, false, false);
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, seedlessNoise)).validate());

        BlockTextureAst.TextureOp checkerMissingSecond = new BlockTextureAst.TextureOp(
                BlockTextureAst.TextureOpKind.CHECKER, 0, 0, 3, 3, 0, null, null, 2, null, null,
                false, false, false);
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, checkerMissingSecond)).validate());

        BlockTextureAst.TextureOp borderNoThickness = new BlockTextureAst.TextureOp(
                BlockTextureAst.TextureOpKind.BORDER, 0, 0, 3, 3, 0, null, null, null, null, null,
                false, false, false);
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, borderNoThickness)).validate());

        BlockTextureAst.TextureOp widePixel = new BlockTextureAst.TextureOp(
                BlockTextureAst.TextureOpKind.PIXEL, 0, 0, 2, 0, 0, null, null, null, null, null,
                false, false, false);
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, widePixel)).validate());

        assertThrows(IllegalArgumentException.class,
                () -> BlockTextureAst.TextureOpKind.fromWireName("EXPLODE"));
        assertEquals(BlockTextureAst.TextureOpKind.NOISE,
                BlockTextureAst.TextureOpKind.fromWireName("NOISE"));
    }

    @Test
    void textureAstRejectsStrayFieldsForEveryKind() {
        // TextureOp canonical order: kind,x0,y0,x1,y1,color,color2,seed,cellSize,thickness,
        // sourceFace,flipX,flipY,rotate90. Each op below carries exactly one stray field.
        List<BlockTextureAst.TextureOp> strays = List.of(
                // FILL: seed / flip boolean are stray.
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.FILL,
                        null, null, null, null, 0, null, 7L, null, null, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.FILL,
                        null, null, null, null, 0, null, null, null, null, null, true, false, false),
                // RECT: color2 / thickness / flipY are stray.
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.RECT,
                        0, 0, 3, 3, 0, 123, null, null, null, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.RECT,
                        0, 0, 3, 3, 0, null, null, null, 2, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.RECT,
                        0, 0, 3, 3, 0, null, null, null, null, null, false, true, false),
                // LINE: cellSize / seed are stray (thickness is allowed).
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.LINE,
                        0, 0, 3, 3, 0, null, null, 2, 1, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.LINE,
                        0, 0, 3, 3, 0, null, 9L, null, 1, null, false, false, false),
                // CHECKER: thickness / sourceFace are stray.
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.CHECKER,
                        0, 0, 3, 3, 0, 1, null, 2, 1, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.CHECKER,
                        0, 0, 3, 3, 0, 1, null, 2, null, BlockFace6.DOWN, false, false, false),
                // NOISE: color2 / cellSize are stray.
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.NOISE,
                        0, 0, 3, 3, 0, 1, 7L, null, null, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.NOISE,
                        0, 0, 3, 3, 0, null, 7L, 2, null, null, false, false, false),
                // BORDER: seed is stray.
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.BORDER,
                        0, 0, 3, 3, 0, null, 7L, null, 1, null, false, false, false),
                // GRADIENT: cellSize / thickness are stray.
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.GRADIENT,
                        0, 0, 3, 3, 0, 1, null, 2, null, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.GRADIENT,
                        0, 0, 3, 3, 0, 1, null, null, 1, null, false, false, false),
                // PIXEL: thickness / seed are stray.
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.PIXEL,
                        1, 1, 1, 1, 0, null, null, null, 1, null, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.PIXEL,
                        1, 1, 1, 1, 0, null, 7L, null, null, null, false, false, false),
                // COPY_FACE: colorRgb / cellSize / thickness are stray (flips allowed here).
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.COPY_FACE,
                        null, null, null, null, 0x112233, null, null, null, null, BlockFace6.DOWN, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.COPY_FACE,
                        null, null, null, null, null, null, null, 2, null, BlockFace6.DOWN, false, false, false),
                new BlockTextureAst.TextureOp(BlockTextureAst.TextureOpKind.COPY_FACE,
                        null, null, null, null, null, null, null, null, 1, BlockFace6.DOWN, true, false, false));
        for (BlockTextureAst.TextureOp stray : strays) {
            assertThrows(IllegalArgumentException.class,
                    () -> ast(BlockResolution.R16, facesWith(BlockFace6.UP, stray)).validate(),
                    stray.kind() + " stray field must be rejected");
        }
    }

    @Test
    void textureAstLineAllowsNegativeSlopesInBounds() {
        // Negative-slope diagonals and reversed endpoints are valid lines.
        ast(BlockResolution.R16, facesWith(BlockFace6.UP,
                BlockTextureAst.TextureOp.line(0, 15, 15, 0, 0))).validate();
        ast(BlockResolution.R16, facesWith(BlockFace6.UP,
                BlockTextureAst.TextureOp.line(15, 0, 0, 15, 0))).validate();
        ast(BlockResolution.R16, facesWith(BlockFace6.UP,
                BlockTextureAst.TextureOp.line(15, 15, 0, 0, 0))).validate();
        // Each endpoint is independently bounds-checked.
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.line(0, 0, 16, 0, 0))).validate());
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.line(-1, 0, 5, 5, 0))).validate());
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.line(0, 16, 0, 0, 0))).validate());
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.line(0, 0, 0, -1, 0))).validate());
    }

    @Test
    void textureAstCopyFaceSelfAndCycleRejected() {
        // Self reference.
        assertThrows(IllegalArgumentException.class, () -> ast(BlockResolution.R16,
                facesWith(BlockFace6.UP, BlockTextureAst.TextureOp.copyFace(
                        BlockFace6.UP, false, false, false))).validate());

        // 2-cycle UP <-> NORTH.
        List<BlockTextureAst.FaceOps> cycle = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = switch (face) {
                case UP -> List.of(BlockTextureAst.TextureOp.copyFace(BlockFace6.NORTH, false, false, false));
                case NORTH -> List.of(BlockTextureAst.TextureOp.copyFace(BlockFace6.UP, true, false, false));
                default -> List.of();
            };
            cycle.add(new BlockTextureAst.FaceOps(face, ops));
        }
        assertThrows(IllegalArgumentException.class,
                () -> ast(BlockResolution.R16, cycle).validate());

        // 3-cycle UP -> NORTH -> SOUTH -> UP.
        List<BlockTextureAst.FaceOps> cycle3 = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = switch (face) {
                case UP -> List.of(BlockTextureAst.TextureOp.copyFace(BlockFace6.NORTH, false, false, false));
                case NORTH -> List.of(BlockTextureAst.TextureOp.copyFace(BlockFace6.SOUTH, false, false, false));
                case SOUTH -> List.of(BlockTextureAst.TextureOp.copyFace(BlockFace6.UP, false, false, false));
                default -> List.of();
            };
            cycle3.add(new BlockTextureAst.FaceOps(face, ops));
        }
        assertThrows(IllegalArgumentException.class,
                () -> ast(BlockResolution.R16, cycle3).validate());

        // Acyclic chain UP -> DOWN -> NORTH is accepted.
        List<BlockTextureAst.FaceOps> chain = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = switch (face) {
                case UP -> List.of(BlockTextureAst.TextureOp.copyFace(
                        BlockFace6.DOWN, true, false, true));
                case DOWN -> List.of(BlockTextureAst.TextureOp.copyFace(
                        BlockFace6.NORTH, false, true, false));
                default -> List.of(BlockTextureAst.TextureOp.fill(0x101010));
            };
            chain.add(new BlockTextureAst.FaceOps(face, ops));
        }
        ast(BlockResolution.R16, chain).validate();
    }

    // ----- BlockScriptAst -----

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
    void workerDtosValidated() {
        BlockPhysicsSpec physics = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
        String playerKey = "slot-player-001";
        BlockGenDtos.GenerateRequest gen = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", playerKey, 0L, "a stone brick", BlockResolution.R16, physics, 1_700_000_000_000L);
        assertEquals("req-1", gen.requestId());
        assertEquals(playerKey, gen.playerKey());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", null, playerKey, 0L, " ", BlockResolution.R16, physics, 1L));
        // playerKey: [a-z0-9_-]{8,64} only (never a player name / personal identifier).
        assertTrue(BlockGenDtos.isValidPlayerKey("abcdefgh"));
        assertTrue(BlockGenDtos.isValidPlayerKey("a".repeat(64)));
        assertTrue(!BlockGenDtos.isValidPlayerKey("short7"));
        assertTrue(!BlockGenDtos.isValidPlayerKey("a".repeat(65)));
        assertTrue(!BlockGenDtos.isValidPlayerKey("PlayerKey1"));
        assertTrue(!BlockGenDtos.isValidPlayerKey("player.key"));
        assertTrue(!BlockGenDtos.isValidPlayerKey("player/key1"));
        assertTrue(!BlockGenDtos.isValidPlayerKey(null));
        for (String badKey : new String[] {"short7", "PlayerKey1", "player.key", "", "a".repeat(65)}) {
            assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                    "req-1", "draft-1", badKey, 0L, "prompt", BlockResolution.R16, physics, 1L), badKey);
            assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRegionRequest(
                    "req-1", "draft-1", badKey, 0L, "a".repeat(64), "AAAA", BlockFace6.UP, 0, 0, 3, 3,
                    BlockResolution.R16, "paint", 1L), badKey);
        }
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", null, 0L, "prompt", BlockResolution.R16, physics, 1L));
        // draftId (when present) goes through the same requireId rules as other ids.
        assertEquals(null, new BlockGenDtos.GenerateRequest(
                "req-1", null, playerKey, 0L, "prompt", BlockResolution.R16, physics, 1L).draftId());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "bad draft id", playerKey, 0L, "prompt", BlockResolution.R16, physics, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "", playerKey, 0L, "prompt", BlockResolution.R16, physics, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "d".repeat(65), playerKey, 0L, "prompt", BlockResolution.R16, physics, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRegionRequest(
                "req-1", "draft-1", playerKey, 0L, "not-a-sha", "AAAA", BlockFace6.UP, 0, 0, 3, 3,
                BlockResolution.R16, "paint", 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRegionRequest(
                "req-1", "draft-1", playerKey, 0L, "a".repeat(64), "AAAA", BlockFace6.UP, 0, 0, 16, 3,
                BlockResolution.R16, "paint", 1L));
        BlockGenDtos.EditRegionRequest edit = new BlockGenDtos.EditRegionRequest(
                "req-1", "draft-1", playerKey, 0L, "a".repeat(64), "AAAA", BlockFace6.UP, 0, 0, 15, 3,
                BlockResolution.R16, "paint", 1L);
        assertEquals(playerKey, edit.playerKey());
        assertEquals(16, edit.rect().width());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.CancelRequest("", null));
        assertEquals("req-1", new BlockGenDtos.CancelRequest("req-1", "user").requestId());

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

        BlockGenDtos.BlockGenResult ok = BlockGenDtos.BlockGenResult.succeeded(
                "req-3", "a".repeat(64), BlockResolution.R16, null, "AAAA");
        assertTrue(ok.isSuccess());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.SUCCEEDED, "bad", BlockResolution.R16,
                null, null, null, null));
        // SUCCEEDED also requires a resolution.
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.SUCCEEDED, "a".repeat(64), null,
                null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> BlockGenDtos.BlockGenResult.succeeded(
                "req-3", "a".repeat(64), null, null, "AAAA"));
        BlockGenDtos.BlockGenResult failed = BlockGenDtos.BlockGenResult.failed(
                "req-4", CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, "too large");
        assertEquals(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, failed.errorCode());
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
