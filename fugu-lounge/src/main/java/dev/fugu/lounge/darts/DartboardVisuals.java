package dev.fugu.lounge.darts;

import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.DartRules.Mode;
import dev.fugu.lounge.core.DartRules.ThrowOutcome;
import dev.fugu.lounge.core.DartboardScoring.CheckoutGuide;
import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.Ring;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Display &amp; Interaction entity controller plus pure-Java geometry/formatting helpers for a dartboard.
 */
public final class DartboardVisuals {
    public static final String NAMESPACE = "fugu_lounge";
    public static final NamespacedKey KEY_ENTITY_MARKER = new NamespacedKey(NAMESPACE, "entity_marker");
    public static final NamespacedKey KEY_INSTALL_ID = new NamespacedKey(NAMESPACE, "install_id");
    public static final NamespacedKey KEY_PART = new NamespacedKey(NAMESPACE, "part");

    public static final String MODEL_CABINET = "dart_cabinet_board";
    public static final String MODEL_RETICLE = "dart_reticle";
    public static final String[] MODEL_ARROWS = {
        "dart_arrow_red", "dart_arrow_blue", "dart_arrow_gold", "dart_arrow_emerald"
    };

    public static final double AIM_CLAMP = 1.35;
    public static final double MAX_AIM_DISTANCE = 6.5;
    public static final double OCHE_DISTANCE = 2.4;
    public static final double SWAY_AMP_STANDING = 0.11;
    public static final double SWAY_AMP_SNEAKING = 0.04;
    public static final int TIMING_PERIOD_TICKS = 32;
    public static final double TIMING_SWEET_MIN = 0.42;
    public static final double TIMING_SWEET_MAX = 0.58;
    public static final double TIMING_SCATTER_MIN = 0.015;
    public static final double TIMING_SCATTER_MAX = 0.18;

    private static final float DART_SCALE = 0.48f;
    private static final float RETICLE_SCALE = 0.24f;
    public static final float CHALK_SCALE = 0.19f;
    private static final int CHALK_LINE_WIDTH = 108;
    private static final Color CHALK_BG = Color.fromARGB(145, 22, 26, 24);
    private static final double[] WOBBLE_DEGREES = {6.0, -3.0, 1.0, 0.0};

    private InstallationRecord record;
    private ItemDisplay cabinetDisplay;
    private TextDisplay leftChalkboard;
    private TextDisplay rightChalkboard;
    private Interaction hitbox;
    private ItemDisplay reticleDisplay;
    private final ItemDisplay[] dartDisplays = new ItemDisplay[DartRules.DARTS_PER_TURN];

    public DartboardVisuals(InstallationRecord record) {
        this.record = Objects.requireNonNull(record, "record");
    }

    public InstallationRecord record() {
        return record;
    }

    // ---- Pure-Java Helpers (Testable Without Bukkit Server) ----

    public static String dartModelIdForPlayer(int playerIndex) {
        int idx = Math.floorMod(playerIndex, MODEL_ARROWS.length);
        return MODEL_ARROWS[idx];
    }

    public static Vec3 cabinetWorldPosition(BlockPos origin, Facing facing) {
        Vec3 boardCenter = LoungeGeometry.dartBoardFaceCenter(origin, facing);
        return new Vec3(
                boardCenter.x() - 0.145 * facing.modX(),
                boardCenter.y(),
                boardCenter.z() - 0.145 * facing.modZ());
    }

    public static Vec3 chalkboardWorldPosition(BlockPos origin, Facing facing, boolean rightSide) {
        Vec3 wallFront = LoungeGeometry.dartWallFaceCenter(origin, facing);
        double rightOffset = rightSide ? 0.910 : -0.910;
        double upOffset = rightSide ? -0.06 : -0.18;
        double outwardOffset = 0.281;
        return new Vec3(
                wallFront.x() + rightOffset * facing.rightX() + outwardOffset * facing.modX(),
                wallFront.y() + upOffset,
                wallFront.z() + rightOffset * facing.rightZ() + outwardOffset * facing.modZ());
    }

    public static List<Vec3> celebrationRingPositions(
            BlockPos origin, Facing facing, int count, double radiusMeters) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        if (count <= 0) {
            return List.of();
        }
        Vec3 boardCenter = LoungeGeometry.dartBoardFaceCenter(origin, facing);
        double baseX = boardCenter.x() + 0.06 * facing.modX();
        double baseY = boardCenter.y();
        double baseZ = boardCenter.z() + 0.06 * facing.modZ();
        List<Vec3> points = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double angle = (2.0 * Math.PI * i) / count;
            double right = radiusMeters * Math.cos(angle);
            double up = radiusMeters * Math.sin(angle);
            points.add(new Vec3(
                    baseX + right * facing.rightX(),
                    baseY + up,
                    baseZ + right * facing.rightZ()));
        }
        return List.copyOf(points);
    }

    /** ItemDisplayRenderer applies Y-180°, so entity yaw must be facing.opposite().yawDegrees(). */
    public static float itemDisplayBoardYaw(Facing facing) {
        return facing.opposite().yawDegrees();
    }

    public static float chalkboardYaw(Facing facing, boolean rightSide) {
        return rightSide ? facing.yawDegrees() + 22.5f : facing.yawDegrees() - 22.5f;
    }

    public static Vec3 reticleWorldPosition(BlockPos origin, Facing facing, double uNorm, double vNorm) {
        Vec3 face = LoungeGeometry.dartLocalToWorld(origin, facing, uNorm, vNorm);
        return new Vec3(
                face.x() + 0.015 * facing.modX(),
                face.y(),
                face.z() + 0.015 * facing.modZ());
    }

    public static Vec3 interactionWorldPosition(BlockPos origin, Facing facing) {
        Vec3 wallFront = LoungeGeometry.dartWallFaceCenter(origin, facing);
        return new Vec3(
                wallFront.x() + 0.22 * facing.modX(),
                wallFront.y() - 0.625,
                wallFront.z() + 0.22 * facing.modZ());
    }

    public static Vec2 clampAim(double u, double v) {
        double cu = Math.max(-AIM_CLAMP, Math.min(AIM_CLAMP, u));
        double cv = Math.max(-AIM_CLAMP, Math.min(AIM_CLAMP, v));
        return new Vec2(cu, cv);
    }

    /**
     * Intersects an eye ray with the dartboard plane and returns normalized (u, v) coordinates,
     * or empty if the ray originates behind the board, points away, or exceeds maxDistance.
     */
    public static Optional<Vec2> raycastBoardPlane(
            BlockPos origin, Facing facing, Vec3 rayOrigin, Vec3 rayDir, double maxDistance) {
        if (origin == null || facing == null || rayOrigin == null || rayDir == null) {
            return Optional.empty();
        }
        double dirLen = Math.sqrt(rayDir.x() * rayDir.x() + rayDir.y() * rayDir.y() + rayDir.z() * rayDir.z());
        if (dirLen < 1e-8) {
            return Optional.empty();
        }
        double dx = rayDir.x() / dirLen;
        double dy = rayDir.y() / dirLen;
        double dz = rayDir.z() / dirLen;

        Vec3 boardCenter = LoungeGeometry.dartBoardFaceCenter(origin, facing);
        double nx = facing.modX();
        double nz = facing.modZ();
        double sideDist = (rayOrigin.x() - boardCenter.x()) * nx + (rayOrigin.z() - boardCenter.z()) * nz;
        if (sideDist <= 0.05) {
            return Optional.empty();
        }
        double denom = dx * nx + dz * nz;
        if (denom >= -1e-6) {
            return Optional.empty();
        }
        double t = -sideDist / denom;
        if (t <= 0.05 || t > maxDistance) {
            return Optional.empty();
        }
        Vec3 hitWorld = new Vec3(
                rayOrigin.x() + dx * t,
                rayOrigin.y() + dy * t,
                rayOrigin.z() + dz * t);
        return Optional.of(LoungeGeometry.dartWorldToLocal(origin, facing, hitWorld));
    }

    public static double breathingAmplitude(boolean sneaking) {
        return sneaking ? SWAY_AMP_SNEAKING : SWAY_AMP_STANDING;
    }

    public static Vec2 applyBreathingSway(double u, double v, long tick, boolean sneaking) {
        double amp = breathingAmplitude(sneaking);
        double phase = tick * 0.14;
        double su = u + amp * Math.sin(phase);
        double sv = v + amp * 0.85 * Math.sin(phase * 1.5 + 0.7);
        return clampAim(su, sv);
    }

    public static double timingCursorAtTick(int timingTicks) {
        int half = TIMING_PERIOD_TICKS / 2;
        int cycle = Math.floorMod(timingTicks, TIMING_PERIOD_TICKS);
        return cycle <= half ? (double) cycle / half : (double) (TIMING_PERIOD_TICKS - cycle) / half;
    }

    public static double timingScatterRadius(double cursor) {
        double c = Math.max(0.0, Math.min(1.0, cursor));
        if (c >= TIMING_SWEET_MIN && c <= TIMING_SWEET_MAX) {
            return TIMING_SCATTER_MIN;
        }
        double dist = c < TIMING_SWEET_MIN
                ? (TIMING_SWEET_MIN - c) / TIMING_SWEET_MIN
                : (c - TIMING_SWEET_MAX) / (1.0 - TIMING_SWEET_MAX);
        return TIMING_SCATTER_MIN + Math.max(0.0, Math.min(1.0, dist)) * (TIMING_SCATTER_MAX - TIMING_SCATTER_MIN);
    }

    public static Vec2 applyTimingScatter(
            double lockedU, double lockedV, double cursor, double angleRad, double radiusFrac) {
        double maxR = timingScatterRadius(cursor);
        double r = maxR * Math.max(0.0, Math.min(1.0, radiusFrac));
        return clampAim(lockedU + r * Math.cos(angleRad), lockedV + r * Math.sin(angleRad));
    }

    public static double wobbleDegreesAtTick(int wobbleTick) {
        if (wobbleTick < 0 || wobbleTick >= WOBBLE_DEGREES.length) {
            return 0.0;
        }
        return WOBBLE_DEGREES[wobbleTick];
    }

    public static String renderTimingBarPlain(double cursor) {
        int slots = 21;
        int pos = Math.max(0, Math.min(slots - 1, (int) Math.round(cursor * (slots - 1))));
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < slots; i++) {
            double norm = (double) i / (slots - 1);
            if (i == pos) {
                sb.append('|');
            } else if (norm >= TIMING_SWEET_MIN && norm <= TIMING_SWEET_MAX) {
                sb.append('=');
            } else {
                sb.append('-');
            }
        }
        sb.append(']');
        return sb.toString();
    }

    public static Component renderTimingBarComponent(double cursor, int dartNumber, int currentScore) {
        int slots = 21;
        int pos = Math.max(0, Math.min(slots - 1, (int) Math.round(cursor * (slots - 1))));
        boolean sweet = cursor >= TIMING_SWEET_MIN && cursor <= TIMING_SWEET_MAX;
        Component bar = Component.text("🎯 ", NamedTextColor.GOLD)
                .append(Component.text(dartNumber + "投目 ", NamedTextColor.WHITE))
                .append(Component.text("[", NamedTextColor.GRAY));
        for (int i = 0; i < slots; i++) {
            double norm = (double) i / (slots - 1);
            if (i == pos) {
                bar = bar.append(Component.text("┃", sweet ? NamedTextColor.GREEN : NamedTextColor.YELLOW, TextDecoration.BOLD));
            } else if (norm >= TIMING_SWEET_MIN && norm <= TIMING_SWEET_MAX) {
                bar = bar.append(Component.text("━", NamedTextColor.DARK_GREEN));
            } else {
                bar = bar.append(Component.text("─", NamedTextColor.DARK_GRAY));
            }
        }
        return bar.append(Component.text("] ", NamedTextColor.GRAY))
                .append(Component.text(sweet ? "GREAT!" : "TIMING", sweet ? NamedTextColor.GREEN : NamedTextColor.AQUA))
                .append(Component.text(" | 残/点: " + currentScore, NamedTextColor.GRAY));
    }

    public static String formatIdleLeftText() {
        return "ダーツボード\n右クリックで開始\n\n501 DO / 301\nCOUNT-UP / CRICKET";
    }

    public static String formatIdleRightText() {
        return "1〜4人プレイ\n1v1 賭け対戦対応\n\n[右クリック]\nモード選択を開く";
    }

    public static String formatModeTitle(Mode mode, boolean doubleOut) {
        return switch (mode) {
            case X01_501 -> doubleOut ? "501 DO" : "501";
            case X01_301 -> doubleOut ? "301 DO" : "301";
            case COUNT_UP -> "COUNT-UP";
            case CRICKET -> "CRICKET";
        };
    }

    public static String formatCricketMarkSymbol(int marks) {
        if (marks <= 0) {
            return "·";
        }
        if (marks == 1) {
            return "✕";
        }
        if (marks == 2) {
            return "⊗";
        }
        return "◉";
    }

    public static String formatCallout(String rawCallout, HitResult lastHit) {
        if (rawCallout != null && !rawCallout.isBlank()) {
            return switch (rawCallout.trim()) {
                case "TON 80!" -> "🔥 TON 80!!";
                case "HAT TRICK!" -> "🎯 HAT TRICK!";
                case "HIGH TON!" -> "🔥 HIGH TON!";
                case "LOW TON!" -> "✨ LOW TON!";
                case "BUST!" -> "💥 BUST!";
                case "CHECKOUT!" -> "🏆 CHECKOUT!!";
                case "FINISH!" -> "🏆 FINISH!!";
                case "DRAW!" -> "🤝 DRAW!";
                default -> rawCallout.trim();
            };
        }
        if (lastHit != null) {
            if (lastHit.ring() == Ring.INNER_BULL) {
                return "🎯 BULLSEYE!";
            }
            if (lastHit.ring() == Ring.OUTER_BULL) {
                return "🎯 OUTER BULL!";
            }
        }
        return "";
    }

    public static String formatLeftChalkboard(
            Mode mode,
            boolean doubleOut,
            long stakeMinor,
            List<String> playerNames,
            int[] scores,
            int activeIndex,
            boolean isLobby,
            int maxPlayers,
            boolean finished,
            boolean draw,
            Integer winnerIndex,
            Set<Integer> disconnectedIndices) {
        StringBuilder sb = new StringBuilder();
        sb.append(formatModeTitle(mode, doubleOut));
        if (isLobby) {
            sb.append(" [ロビー ").append(playerNames.size()).append('/').append(maxPlayers).append(']');
        } else if (finished) {
            sb.append(draw ? " [引分]" : " [終了]");
        }
        if (stakeMinor > 0L) {
            sb.append("\n賭け: ").append(LoungeConfig.formatCoins(stakeMinor)).append("C");
        }
        sb.append("\n----------------");
        for (int i = 0; i < playerNames.size(); i++) {
            sb.append('\n');
            boolean isWin = finished && !draw && winnerIndex != null && winnerIndex == i;
            boolean isActive = !isLobby && !finished && i == activeIndex;
            if (isWin) {
                sb.append("👑 ");
            } else if (isActive) {
                sb.append("▶ ");
            } else {
                sb.append("  ");
            }
            String name = clipName(playerNames.get(i), 10);
            sb.append(name);
            if (!isLobby && scores != null && i < scores.length) {
                sb.append(": ").append(scores[i]);
            }
            if (disconnectedIndices != null && disconnectedIndices.contains(i)) {
                sb.append(" [切断]");
            }
        }
        if (isLobby) {
            sb.append("\n\n右クリックで参加");
        }
        return sb.toString();
    }

    public static String formatRightChalkboard(DartRules rules, HitResult lastHit, String calloutOverride) {
        Objects.requireNonNull(rules, "rules");
        StringBuilder sb = new StringBuilder();
        if (rules.mode() == Mode.COUNT_UP) {
            sb.append("R").append(rules.currentRound()).append(" / ").append(DartRules.COUNT_UP_ROUNDS);
        } else {
            sb.append("ROUND ").append(rules.currentRound());
        }
        sb.append('\n');

        List<HitResult> turnHits = rules.currentTurnHits();
        for (int i = 0; i < DartRules.DARTS_PER_TURN; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            if (i < turnHits.size()) {
                sb.append('[').append(turnHits.get(i).shortLabel()).append(']');
            } else {
                sb.append("[  ]");
            }
        }

        if (rules.mode() == Mode.X01_501 || rules.mode() == Mode.X01_301) {
            int rem = rules.score(rules.activePlayerIndex());
            if (rem >= 2 && rem <= 170) {
                String guide = CheckoutGuide.format(rem);
                sb.append("\nOUT: ").append(guide != null ? guide : "調整(残" + rem + ")");
            }
        } else if (rules.mode() == Mode.CRICKET) {
            sb.append('\n');
            int count = rules.players().size();
            for (int t = 0; t < DartRules.CRICKET_TARGETS.length; t++) {
                int target = DartRules.CRICKET_TARGETS[t];
                String label = target == 25 ? "B " : String.format("%2d", target);
                sb.append(label).append(':');
                for (int p = 0; p < count; p++) {
                    if (p > 0) {
                        sb.append(' ');
                    }
                    sb.append(formatCricketMarkSymbol(rules.cricketMarks(p, t)));
                }
                if (t < DartRules.CRICKET_TARGETS.length - 1) {
                    sb.append(t % 2 == 0 ? " | " : "\n");
                }
            }
        }

        String rawCallout = (calloutOverride != null && !calloutOverride.isBlank())
                ? calloutOverride
                : rules.lastCallout();
        String callout = formatCallout(rawCallout, lastHit);
        if (!callout.isEmpty()) {
            sb.append("\n").append(callout);
        }
        return sb.toString();
    }

    private static String clipName(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "Player";
        }
        return raw.length() <= maxLen ? raw : raw.substring(0, maxLen);
    }

    // ---- Live Bukkit Entity Management ----

    public boolean isSpawned() {
        return cabinetDisplay != null && cabinetDisplay.isValid()
                && leftChalkboard != null && leftChalkboard.isValid()
                && rightChalkboard != null && rightChalkboard.isValid()
                && hitbox != null && hitbox.isValid();
    }

    public void spawn(InstallationRecord rec) {
        this.record = Objects.requireNonNull(rec, "rec");
        World world = Bukkit.getWorld(rec.world());
        if (world == null || !world.isChunkLoaded(rec.x() >> 4, rec.z() >> 4)) {
            return;
        }
        despawn();

        BlockPos origin = rec.origin();
        Facing facing = rec.facing();
        Location centerLoc = toLocation(world, LoungeGeometry.dartBoardFaceCenter(origin, facing), 0f, 0f);
        purgeOrphanEntities(world, rec.id(), centerLoc);

        Location cabLoc = toLocation(world, cabinetWorldPosition(origin, facing), itemDisplayBoardYaw(facing), 0f);
        cabinetDisplay = world.spawn(cabLoc, ItemDisplay.class, display -> {
            tagEntity(display, rec.id(), "cabinet");
            display.setItemStack(createModelItem(MODEL_CABINET, Material.TARGET));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            display.setTransformation(scaleTransform(1f, 1f, 1f));
            display.setViewRange(1.0f);
            display.setShadowRadius(0f);
            display.setShadowStrength(0f);
        });

        Location leftLoc = toLocation(world, chalkboardWorldPosition(origin, facing, false), chalkboardYaw(facing, false), 0f);
        leftChalkboard = spawnChalkboard(world, leftLoc, rec.id(), "chalk_left", formatIdleLeftText());

        Location rightLoc = toLocation(world, chalkboardWorldPosition(origin, facing, true), chalkboardYaw(facing, true), 0f);
        rightChalkboard = spawnChalkboard(world, rightLoc, rec.id(), "chalk_right", formatIdleRightText());

        Location hitLoc = toLocation(world, interactionWorldPosition(origin, facing), 0f, 0f);
        hitbox = world.spawn(hitLoc, Interaction.class, inter -> {
            tagEntity(inter, rec.id(), "hit_board");
            inter.setInteractionWidth(1.4f);
            inter.setInteractionHeight(1.25f);
            inter.setResponsive(true);
        });
    }

    private TextDisplay spawnChalkboard(World world, Location loc, String installId, String part, String text) {
        return world.spawn(loc, TextDisplay.class, display -> {
            tagEntity(display, installId, part);
            display.setBillboard(Display.Billboard.FIXED);
            display.setAlignment(TextDisplay.TextAlignment.CENTER);
            display.setDefaultBackground(false);
            display.setBackgroundColor(CHALK_BG);
            display.setShadowed(false);
            display.setSeeThrough(false);
            display.setLineWidth(CHALK_LINE_WIDTH);
            display.setViewRange(1.0f);
            display.setTransformation(scaleTransform(CHALK_SCALE, CHALK_SCALE, CHALK_SCALE));
            display.text(Component.text(text, NamedTextColor.WHITE));
        });
    }

    public void despawn() {
        clearDarts();
        removeEntity(reticleDisplay);
        reticleDisplay = null;
        removeEntity(cabinetDisplay);
        cabinetDisplay = null;
        removeEntity(leftChalkboard);
        leftChalkboard = null;
        removeEntity(rightChalkboard);
        rightChalkboard = null;
        removeEntity(hitbox);
        hitbox = null;

        World world = Bukkit.getWorld(record.world());
        if (world != null && world.isChunkLoaded(record.x() >> 4, record.z() >> 4)) {
            Location centerLoc = toLocation(world, LoungeGeometry.dartBoardFaceCenter(record.origin(), record.facing()), 0f, 0f);
            purgeOrphanEntities(world, record.id(), centerLoc);
        }
    }

    public void setIdleChalkboards() {
        updateChalkboards(
                Component.text(formatIdleLeftText(), NamedTextColor.WHITE),
                Component.text(formatIdleRightText(), NamedTextColor.GRAY));
    }

    public void updateChalkboards(Component left, Component right) {
        if (leftChalkboard != null && leftChalkboard.isValid() && left != null) {
            leftChalkboard.text(left);
        }
        if (rightChalkboard != null && rightChalkboard.isValid() && right != null) {
            rightChalkboard.text(right);
        }
    }

    public void updateReticle(double uNorm, double vNorm, boolean visible) {
        if (!visible) {
            if (reticleDisplay != null) {
                removeEntity(reticleDisplay);
                reticleDisplay = null;
            }
            return;
        }
        World world = Bukkit.getWorld(record.world());
        if (world == null || !world.isChunkLoaded(record.x() >> 4, record.z() >> 4)) {
            return;
        }
        Location loc = toLocation(
                world,
                reticleWorldPosition(record.origin(), record.facing(), uNorm, vNorm),
                itemDisplayBoardYaw(record.facing()),
                0f);
        if (reticleDisplay == null || !reticleDisplay.isValid()) {
            reticleDisplay = world.spawn(loc, ItemDisplay.class, display -> {
                tagEntity(display, record.id(), "reticle");
                display.setItemStack(createModelItem(MODEL_RETICLE, Material.GOLD_NUGGET));
                display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                display.setTransformation(scaleTransform(RETICLE_SCALE, RETICLE_SCALE, RETICLE_SCALE));
                display.setBrightness(new Display.Brightness(15, 15));
                display.setInterpolationDuration(1);
                display.setInterpolationDelay(0);
                display.setViewRange(1.0f);
                display.setShadowRadius(0f);
                display.setShadowStrength(0f);
            });
        } else {
            reticleDisplay.setInterpolationDelay(0);
            reticleDisplay.setInterpolationDuration(1);
            reticleDisplay.teleport(loc);
        }
    }

    public void spawnFlightDart(int dartSlot, int playerIndex, Vec3 startPos, float yawDegrees, float pitchDegrees) {
        if (dartSlot < 0 || dartSlot >= dartDisplays.length) {
            return;
        }
        World world = Bukkit.getWorld(record.world());
        if (world == null || !world.isChunkLoaded(record.x() >> 4, record.z() >> 4)) {
            return;
        }
        removeEntity(dartDisplays[dartSlot]);
        Location loc = toLocation(world, startPos, yawDegrees, 0f);
        String modelId = dartModelIdForPlayer(playerIndex);
        dartDisplays[dartSlot] = world.spawn(loc, ItemDisplay.class, display -> {
            tagEntity(display, record.id(), "dart_" + dartSlot);
            display.setItemStack(createModelItem(modelId, Material.ARROW));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            display.setTransformation(rotatedDartTransform(pitchDegrees));
            display.setInterpolationDuration(1);
            display.setInterpolationDelay(0);
            display.setViewRange(1.0f);
            display.setShadowRadius(0f);
            display.setShadowStrength(0f);
        });
    }

    public void updateFlightDart(int dartSlot, Vec3 pos, float yawDegrees, float pitchDegrees) {
        if (dartSlot < 0 || dartSlot >= dartDisplays.length) {
            return;
        }
        ItemDisplay display = dartDisplays[dartSlot];
        if (display == null || !display.isValid()) {
            return;
        }
        Location loc = display.getLocation();
        loc.set(pos.x(), pos.y(), pos.z());
        loc.setYaw(yawDegrees);
        loc.setPitch(0f);
        display.teleport(loc);
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(1);
        display.setTransformation(rotatedDartTransform(pitchDegrees));
    }

    public void pinImpactDart(int dartSlot, double uNorm, double vNorm) {
        if (dartSlot < 0 || dartSlot >= dartDisplays.length) {
            return;
        }
        ItemDisplay display = dartDisplays[dartSlot];
        if (display == null || !display.isValid()) {
            return;
        }
        World world = display.getWorld();
        Vec3 impact = LoungeGeometry.dartLocalToWorld(record.origin(), record.facing(), uNorm, vNorm);
        Location loc = toLocation(world, impact, itemDisplayBoardYaw(record.facing()), 0f);
        display.teleport(loc);
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(1);
        display.setTransformation(rotatedDartTransform((float) wobbleDegreesAtTick(0)));
    }

    public void updateWobbleDart(int dartSlot, double wobbleDeg) {
        if (dartSlot < 0 || dartSlot >= dartDisplays.length) {
            return;
        }
        ItemDisplay display = dartDisplays[dartSlot];
        if (display == null || !display.isValid()) {
            return;
        }
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(1);
        display.setTransformation(rotatedDartTransform((float) wobbleDeg));
    }

    public void clearDarts() {
        for (int i = 0; i < dartDisplays.length; i++) {
            removeEntity(dartDisplays[i]);
            dartDisplays[i] = null;
        }
    }

    public void spawnOcheParticles() {
        World world = Bukkit.getWorld(record.world());
        if (world == null || !world.isChunkLoaded(record.x() >> 4, record.z() >> 4)) {
            return;
        }
        Vec3 wallFront = LoungeGeometry.dartWallFaceCenter(record.origin(), record.facing());
        Facing f = record.facing();
        double ox = wallFront.x() + OCHE_DISTANCE * f.modX();
        double oz = wallFront.z() + OCHE_DISTANCE * f.modZ();
        double floorY = findFloorY(world, (int) Math.floor(ox), (int) Math.floor(wallFront.y()), (int) Math.floor(oz));
        Particle.DustOptions dust = new Particle.DustOptions(Color.fromRGB(245, 196, 66), 0.75f);
        for (int i = -2; i <= 2; i++) {
            double step = i * 0.25;
            Location pLoc = new Location(world, ox + step * f.rightX(), floorY + 0.04, oz + step * f.rightZ());
            world.spawnParticle(Particle.DUST, pLoc, 1, 0.01, 0.0, 0.01, 0.0, dust);
        }
    }

    public void playImpactFx(double uNorm, double vNorm, HitResult hit, ThrowOutcome outcome) {
        World world = Bukkit.getWorld(record.world());
        if (world == null || !world.isChunkLoaded(record.x() >> 4, record.z() >> 4)) {
            return;
        }
        Vec3 impact = LoungeGeometry.dartLocalToWorld(record.origin(), record.facing(), uNorm, vNorm);
        Location loc = toLocation(world, impact, 0f, 0f);

        String callout = outcome != null ? outcome.callout() : "";
        if ("TON 80!".equals(callout) || "HAT TRICK!".equals(callout) || "CHECKOUT!".equals(callout)) {
            world.playSound(loc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.2f);
            for (Vec3 ringPoint : celebrationRingPositions(record.origin(), record.facing(), 12, 0.64)) {
                Location ringLoc = toLocation(world, ringPoint, 0f, 0f);
                world.spawnParticle(Particle.END_ROD, ringLoc, 1, 0.0, 0.0, 0.0, 0.015);
            }
            Vec3 boardCenter = LoungeGeometry.dartBoardFaceCenter(record.origin(), record.facing());
            Location crownLoc = new Location(
                    world,
                    boardCenter.x() + 0.10 * record.facing().modX(),
                    boardCenter.y() + 0.68,
                    boardCenter.z() + 0.10 * record.facing().modZ());
            world.spawnParticle(Particle.FIREWORK, crownLoc, 10, 0.18, 0.08, 0.18, 0.04);
        }
        if (outcome != null && outcome.busted()) {
            world.playSound(loc, Sound.BLOCK_ANVIL_LAND, 0.35f, 0.85f);
            world.spawnParticle(Particle.SMOKE, loc, 8, 0.12, 0.12, 0.12, 0.01);
            return;
        }
        if (hit == null) {
            return;
        }
        switch (hit.ring()) {
            case INNER_BULL -> {
                world.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.35f);
                world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.85f, 1.5f);
                world.spawnParticle(Particle.CRIT, loc, 14, 0.08, 0.08, 0.08, 0.12);
            }
            case OUTER_BULL -> {
                world.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.15f);
                world.spawnParticle(Particle.CRIT, loc, 8, 0.06, 0.06, 0.06, 0.08);
            }
            case TRIPLE -> {
                world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BELL, 0.85f, 1.45f);
                world.spawnParticle(Particle.ELECTRIC_SPARK, loc, 5, 0.03, 0.03, 0.03, 0.03);
                Vec3 boardCenter = LoungeGeometry.dartBoardFaceCenter(record.origin(), record.facing());
                double dx = impact.x() - boardCenter.x();
                double dy = impact.y() - boardCenter.y();
                double dz = impact.z() - boardCenter.z();
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                double ox = len > 1e-6 ? (dx / len) * 0.08 : 0.0;
                double oy = len > 1e-6 ? (dy / len) * 0.08 : 0.08;
                double oz = len > 1e-6 ? (dz / len) * 0.08 : 0.0;
                Location dustLoc = new Location(world, impact.x() + ox, impact.y() + oy, impact.z() + oz);
                Particle.DustOptions tripleGold = new Particle.DustOptions(Color.fromRGB(250, 204, 21), 0.35f);
                world.spawnParticle(Particle.DUST, dustLoc, 4, 0.02, 0.02, 0.02, 0.0, tripleGold);
            }
            case DOUBLE -> {
                world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.35f);
                world.spawnParticle(Particle.ELECTRIC_SPARK, loc, 6, 0.05, 0.05, 0.05, 0.03);
            }
            default -> world.playSound(loc, Sound.BLOCK_WOOD_PLACE, 0.7f, 1.25f);
        }
    }

    public static void purgeOrphanEntities(World world, String installId, Location near) {
        if (world == null || installId == null || near == null) {
            return;
        }
        if (!world.isChunkLoaded(near.getBlockX() >> 4, near.getBlockZ() >> 4)) {
            return;
        }
        for (Entity entity : world.getNearbyEntities(near, 4.0, 4.0, 4.0)) {
            if (installId.equals(installIdOf(entity).orElse(null))) {
                entity.remove();
            }
        }
    }

    public static boolean isDartboardEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        Byte marker = pdc.get(KEY_ENTITY_MARKER, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    public static Optional<String> installIdOf(Entity entity) {
        if (!isDartboardEntity(entity)) {
            return Optional.empty();
        }
        String id = entity.getPersistentDataContainer().get(KEY_INSTALL_ID, PersistentDataType.STRING);
        return id == null || id.isBlank() ? Optional.empty() : Optional.of(id);
    }

    private static void tagEntity(Entity entity, String installId, String part) {
        entity.setPersistent(false);
        entity.setInvulnerable(true);
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        pdc.set(KEY_ENTITY_MARKER, PersistentDataType.BYTE, (byte) 1);
        pdc.set(KEY_INSTALL_ID, PersistentDataType.STRING, installId);
        pdc.set(KEY_PART, PersistentDataType.STRING, part);
    }

    private static ItemStack createModelItem(String modelId, Material fallback) {
        ItemStack item = new ItemStack(fallback);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setItemModel(new NamespacedKey(NAMESPACE, modelId));
            item.setItemMeta(meta);
        }
        return item;
    }

    private static Transformation scaleTransform(float sx, float sy, float sz) {
        return new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(sx, sy, sz), new Quaternionf());
    }

    private static Transformation rotatedDartTransform(float pitchDegrees) {
        Quaternionf rot = new Quaternionf().rotateX((float) Math.toRadians(pitchDegrees));
        return new Transformation(new Vector3f(), rot, new Vector3f(DART_SCALE, DART_SCALE, DART_SCALE), new Quaternionf());
    }

    private static Location toLocation(World world, Vec3 pos, float yaw, float pitch) {
        return new Location(world, pos.x(), pos.y(), pos.z(), yaw, pitch);
    }

    private static void removeEntity(Entity entity) {
        if (entity != null && entity.isValid()) {
            entity.remove();
        }
    }

    private static double findFloorY(World world, int bx, int startY, int bz) {
        for (int dy = 0; dy <= 3; dy++) {
            Block b = world.getBlockAt(bx, startY - dy, bz);
            if (b.getType().isSolid()) {
                return (startY - dy) + 1.0;
            }
        }
        return startY - 1.0;
    }
}
