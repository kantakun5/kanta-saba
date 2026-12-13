package dev.fugu.contracts.blocks;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * BlockScriptAst v1: allow-list-only trigger/condition/action script with a static cost model.
 * Anything outside the allow-lists (commands, URLs, files, reflection, currency, items, loops,
 * recursion, unknown kinds) is rejected fail-closed by {@link #validate()}. Static validity is
 * not a runtime safety proof: the Wave 2 VM still enforces per-tick budgets and cancellation.
 */
public record BlockScriptAst(int scriptVersion, List<ScriptNode> nodes) {
    public static final int SCRIPT_VERSION = 1;

    /** Allowed triggers (7). */
    public enum Trigger {
        ON_PLACE,
        ON_BREAK,
        ON_INTERACT,
        ON_STEP,
        ON_PERIODIC,
        ON_REDSTONE_POWER,
        ON_INVENTORY;

        public static Trigger fromWireName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("Trigger name must not be null");
            }
            for (Trigger t : values()) {
                if (t.name().equals(name)) {
                    return t;
                }
            }
            throw new IllegalArgumentException("unknown BlockScript trigger: " + name);
        }
    }

    /** Allowed conditions (6). */
    public enum Condition {
        ALWAYS,
        CHANCE_PERCENT,
        IS_DAY,
        IS_NIGHT,
        REDSTONE_ON,
        PLAYER_WITHIN_RADIUS;

        public static Condition fromWireName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("Condition name must not be null");
            }
            for (Condition c : values()) {
                if (c.name().equals(name)) {
                    return c;
                }
            }
            throw new IllegalArgumentException("unknown BlockScript condition: " + name);
        }
    }

    /** Allowed actions (9). */
    public enum ActionKind {
        MESSAGE,
        SOUND,
        PARTICLE,
        EFFECT,
        LAUNCH,
        TELEPORT,
        GLOW,
        PULSE_REDSTONE,
        BREAK_SELF;

        public static ActionKind fromWireName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("ActionKind name must not be null");
            }
            for (ActionKind a : values()) {
                if (a.name().equals(name)) {
                    return a;
                }
            }
            throw new IllegalArgumentException("unknown BlockScript action: " + name);
        }
    }

    public static final Set<String> ALLOWED_SOUNDS = Set.of(
            "minecraft:block.note_block.pling",
            "minecraft:block.note_block.bass",
            "minecraft:entity.player.levelup",
            "minecraft:entity.experience_orb.pickup",
            "minecraft:block.chest.open",
            "minecraft:block.chest.close",
            "minecraft:item.trident.return",
            "minecraft:entity.vex.ambient");

    public static final Set<String> ALLOWED_PARTICLES = Set.of(
            "minecraft:flame",
            "minecraft:crit",
            "minecraft:happy_villager",
            "minecraft:heart",
            "minecraft:glow",
            "minecraft:dust",
            "minecraft:smoke",
            "minecraft:note",
            "minecraft:end_rod");

    public static final Set<String> ALLOWED_EFFECTS = Set.of(
            "minecraft:speed",
            "minecraft:strength",
            "minecraft:regeneration",
            "minecraft:absorption",
            "minecraft:night_vision",
            "minecraft:jump_boost",
            "minecraft:resistance",
            "minecraft:haste");

    // Argument bounds (approval-locked).
    public static final int MAX_MESSAGE_CHARS = 80;
    public static final double MAX_LAUNCH_SPEED = 1.6;
    public static final double MAX_TELEPORT_DISTANCE = 8.0;
    public static final int MAX_EFFECT_AMPLIFIER = 2;
    public static final int MAX_EFFECT_DURATION_SECONDS = 15;
    public static final int MAX_PLAYER_RADIUS = 32;

    /**
     * One script node. Boxed/nullable fields are used only by the kinds that need them;
     * {@link BlockScriptAst#validate()} rejects stray fields fail-closed.
     * {@code chainDepth} is the statically declared depth at which this node's actions may
     * re-trigger other nodes (0 = directly triggered). Depths above the cap are rejected.
     */
    public record ScriptNode(
            Trigger trigger,
            Condition condition,
            ActionKind action,
            Integer periodicIntervalTicks,
            Integer chancePercent,
            Integer playerRadius,
            String message,
            String soundId,
            String particleId,
            String effectId,
            Integer effectAmplifier,
            Integer effectDurationSeconds,
            Double launchSpeed,
            Double teleportDistance,
            Integer durationTicks,
            int chainDepth) {

        public ScriptNode {
            Objects.requireNonNull(trigger, "trigger");
            Objects.requireNonNull(condition, "condition");
            Objects.requireNonNull(action, "action");
        }

        private static ScriptNode base(Trigger trigger, Condition condition, ActionKind action, int chainDepth) {
            return new ScriptNode(trigger, condition, action, null, null, null, null, null, null, null,
                    null, null, null, null, null, chainDepth);
        }

        public static ScriptNode message(Trigger trigger, Condition condition, String text) {
            return message(trigger, condition, text, 0);
        }

        public static ScriptNode message(Trigger trigger, Condition condition, String text, int chainDepth) {
            ScriptNode n = base(trigger, condition, ActionKind.MESSAGE, chainDepth);
            return new ScriptNode(n.trigger(), n.condition(), n.action(), null, null, null, text, null, null,
                    null, null, null, null, null, null, chainDepth);
        }

        public static ScriptNode sound(Trigger trigger, Condition condition, String soundId) {
            return sound(trigger, condition, soundId, 0);
        }

        public static ScriptNode sound(Trigger trigger, Condition condition, String soundId, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.SOUND, null, null, null, null, soundId, null,
                    null, null, null, null, null, null, chainDepth);
        }

        public static ScriptNode particle(Trigger trigger, Condition condition, String particleId) {
            return particle(trigger, condition, particleId, 0);
        }

        public static ScriptNode particle(Trigger trigger, Condition condition, String particleId, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.PARTICLE, null, null, null, null, null, particleId,
                    null, null, null, null, null, null, chainDepth);
        }

        public static ScriptNode effect(
                Trigger trigger, Condition condition, String effectId, int amplifier, int durationSeconds) {
            return effect(trigger, condition, effectId, amplifier, durationSeconds, 0);
        }

        public static ScriptNode effect(
                Trigger trigger, Condition condition, String effectId, int amplifier, int durationSeconds, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.EFFECT, null, null, null, null, null, null,
                    effectId, amplifier, durationSeconds, null, null, null, chainDepth);
        }

        public static ScriptNode launch(Trigger trigger, Condition condition, double speed) {
            return launch(trigger, condition, speed, 0);
        }

        public static ScriptNode launch(Trigger trigger, Condition condition, double speed, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.LAUNCH, null, null, null, null, null, null,
                    null, null, null, speed, null, null, chainDepth);
        }

        public static ScriptNode teleport(Trigger trigger, Condition condition, double distance) {
            return teleport(trigger, condition, distance, 0);
        }

        public static ScriptNode teleport(Trigger trigger, Condition condition, double distance, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.TELEPORT, null, null, null, null, null, null,
                    null, null, null, null, distance, null, chainDepth);
        }

        public static ScriptNode glow(Trigger trigger, Condition condition, int durationTicks) {
            return glow(trigger, condition, durationTicks, 0);
        }

        public static ScriptNode glow(Trigger trigger, Condition condition, int durationTicks, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.GLOW, null, null, null, null, null, null,
                    null, null, null, null, null, durationTicks, chainDepth);
        }

        public static ScriptNode pulseRedstone(Trigger trigger, Condition condition, int durationTicks) {
            return pulseRedstone(trigger, condition, durationTicks, 0);
        }

        public static ScriptNode pulseRedstone(Trigger trigger, Condition condition, int durationTicks, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.PULSE_REDSTONE, null, null, null, null, null, null,
                    null, null, null, null, null, durationTicks, chainDepth);
        }

        public static ScriptNode breakSelf(Trigger trigger, Condition condition) {
            return breakSelf(trigger, condition, 0);
        }

        public static ScriptNode breakSelf(Trigger trigger, Condition condition, int chainDepth) {
            return new ScriptNode(trigger, condition, ActionKind.BREAK_SELF, null, null, null, null, null, null,
                    null, null, null, null, null, null, chainDepth);
        }

        /** Periodic variant helper: copy with a periodic interval (validated by the AST). */
        public ScriptNode withPeriodicInterval(int ticks) {
            return new ScriptNode(trigger, condition, action, ticks, chancePercent, playerRadius, message,
                    soundId, particleId, effectId, effectAmplifier, effectDurationSeconds, launchSpeed,
                    teleportDistance, durationTicks, chainDepth);
        }

        public ScriptNode withChancePercent(int percent) {
            return new ScriptNode(trigger, condition, action, periodicIntervalTicks, percent, playerRadius, message,
                    soundId, particleId, effectId, effectAmplifier, effectDurationSeconds, launchSpeed,
                    teleportDistance, durationTicks, chainDepth);
        }

        public ScriptNode withPlayerRadius(int radius) {
            return new ScriptNode(trigger, condition, action, periodicIntervalTicks, chancePercent, radius, message,
                    soundId, particleId, effectId, effectAmplifier, effectDurationSeconds, launchSpeed,
                    teleportDistance, durationTicks, chainDepth);
        }

        /**
         * Static step weight of this node (condition evaluation + action). Saturates at
         * {@link Integer#MAX_VALUE} instead of overflowing when called standalone on an
         * unvalidated node with an extreme chain depth.
         */
        public int estimatedSteps() {
            int conditionCost = switch (condition) {
                case ALWAYS -> 1;
                case CHANCE_PERCENT, IS_DAY, IS_NIGHT, REDSTONE_ON -> 1;
                case PLAYER_WITHIN_RADIUS -> 2;
            };
            int actionCost = switch (action) {
                case MESSAGE, SOUND, GLOW -> 1;
                case PARTICLE, EFFECT, LAUNCH, PULSE_REDSTONE, BREAK_SELF -> 2;
                case TELEPORT -> 3;
            };
            // Chained nodes re-enter the VM; charge the depth multiplier statically.
            long steps = (long) (conditionCost + actionCost) * (1L + Math.max(0, chainDepth));
            return steps > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) steps;
        }
    }

    public BlockScriptAst {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
    }

    public static BlockScriptAst of(List<ScriptNode> nodes) {
        return new BlockScriptAst(SCRIPT_VERSION, nodes);
    }

    public boolean isValid() {
        try {
            validate();
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /** Saturating sum of node step weights (never wraps negative on unvalidated input). */
    public int estimatedSteps() {
        long total = 0L;
        for (ScriptNode node : nodes) {
            if (node != null) {
                total += node.estimatedSteps();
                if (total > Integer.MAX_VALUE) {
                    return Integer.MAX_VALUE;
                }
            }
        }
        return (int) total;
    }

    public int maxChainDepth() {
        int max = 0;
        for (ScriptNode node : nodes) {
            if (node != null) {
                max = Math.max(max, node.chainDepth());
            }
        }
        return max;
    }

    /**
     * Fail-closed static validation: version, node/step/chain/periodic budgets, per-condition
     * and per-action argument bounds, allow-list membership, and forbidden-operation screening
     * (command/URL/file/reflection markers in any text field).
     */
    public void validate() {
        if (scriptVersion != SCRIPT_VERSION) {
            throw new IllegalArgumentException("scriptVersion must be " + SCRIPT_VERSION + ": " + scriptVersion);
        }
        if (nodes.size() > CustomBlockContract.MAX_SCRIPT_NODES) {
            throw new IllegalArgumentException(
                    "script nodes exceed " + CustomBlockContract.MAX_SCRIPT_NODES + ": " + nodes.size());
        }
        if (maxChainDepth() > CustomBlockContract.MAX_SCRIPT_CHAIN_DEPTH) {
            throw new IllegalArgumentException(
                    "script chain depth exceeds " + CustomBlockContract.MAX_SCRIPT_CHAIN_DEPTH + ": " + maxChainDepth());
        }
        if (estimatedSteps() > CustomBlockContract.MAX_SCRIPT_STEPS) {
            throw new IllegalArgumentException(
                    "script estimated steps exceed " + CustomBlockContract.MAX_SCRIPT_STEPS + ": " + estimatedSteps());
        }
        for (ScriptNode node : nodes) {
            validateNode(node);
        }
    }

    private static void validateNode(ScriptNode node) {
        if (node == null) {
            throw new IllegalArgumentException("script node must not be null");
        }
        if (node.chainDepth() < 0) {
            throw new IllegalArgumentException("chainDepth must be >= 0");
        }
        // Periodic interval: required (and bounded below) only for ON_PERIODIC.
        if (node.trigger() == Trigger.ON_PERIODIC) {
            if (node.periodicIntervalTicks() == null
                    || node.periodicIntervalTicks() < CustomBlockContract.MIN_PERIODIC_INTERVAL_TICKS) {
                throw new IllegalArgumentException(
                        "ON_PERIODIC requires interval >= " + CustomBlockContract.MIN_PERIODIC_INTERVAL_TICKS + " ticks");
            }
        } else if (node.periodicIntervalTicks() != null) {
            throw new IllegalArgumentException("periodicIntervalTicks is only allowed for ON_PERIODIC");
        }
        // Condition arguments.
        switch (node.condition()) {
            case ALWAYS, IS_DAY, IS_NIGHT, REDSTONE_ON -> {
                if (node.chancePercent() != null || node.playerRadius() != null) {
                    throw new IllegalArgumentException(node.condition() + " takes no chance/radius argument");
                }
            }
            case CHANCE_PERCENT -> {
                if (node.chancePercent() == null || node.chancePercent() < 1 || node.chancePercent() > 100) {
                    throw new IllegalArgumentException("CHANCE_PERCENT requires chancePercent in 1..100");
                }
                if (node.playerRadius() != null) {
                    throw new IllegalArgumentException("CHANCE_PERCENT takes no radius argument");
                }
            }
            case PLAYER_WITHIN_RADIUS -> {
                if (node.playerRadius() == null || node.playerRadius() < 1 || node.playerRadius() > MAX_PLAYER_RADIUS) {
                    throw new IllegalArgumentException("PLAYER_WITHIN_RADIUS requires radius in 1.." + MAX_PLAYER_RADIUS);
                }
                if (node.chancePercent() != null) {
                    throw new IllegalArgumentException("PLAYER_WITHIN_RADIUS takes no chance argument");
                }
            }
        }
        // Forbidden-operation screening on every text field.
        for (String text : new String[] {node.message(), node.soundId(), node.particleId(), node.effectId()}) {
            rejectDangerousText(text);
        }
        // Per-action required arguments and bounds; stray arguments fail closed.
        switch (node.action()) {
            case MESSAGE -> {
                if (node.message() == null || node.message().isBlank()) {
                    throw new IllegalArgumentException("MESSAGE requires non-blank text");
                }
                if (codePointCount(node.message()) > MAX_MESSAGE_CHARS) {
                    throw new IllegalArgumentException("MESSAGE text exceeds " + MAX_MESSAGE_CHARS + " chars");
                }
                requireNoActionExtras(node, "message");
            }
            case SOUND -> {
                if (node.soundId() == null || !ALLOWED_SOUNDS.contains(node.soundId())) {
                    throw new IllegalArgumentException("SOUND id is not allow-listed: " + node.soundId());
                }
                requireNoActionExtras(node, "sound");
            }
            case PARTICLE -> {
                if (node.particleId() == null || !ALLOWED_PARTICLES.contains(node.particleId())) {
                    throw new IllegalArgumentException("PARTICLE id is not allow-listed: " + node.particleId());
                }
                requireNoActionExtras(node, "particle");
            }
            case EFFECT -> {
                if (node.effectId() == null || !ALLOWED_EFFECTS.contains(node.effectId())) {
                    throw new IllegalArgumentException("EFFECT id is not allow-listed: " + node.effectId());
                }
                if (node.effectAmplifier() == null || node.effectAmplifier() < 0 || node.effectAmplifier() > MAX_EFFECT_AMPLIFIER) {
                    throw new IllegalArgumentException("EFFECT amplifier must be in 0.." + MAX_EFFECT_AMPLIFIER);
                }
                if (node.effectDurationSeconds() == null || node.effectDurationSeconds() < 1
                        || node.effectDurationSeconds() > MAX_EFFECT_DURATION_SECONDS) {
                    throw new IllegalArgumentException("EFFECT duration must be in 1.." + MAX_EFFECT_DURATION_SECONDS + "s");
                }
                requireNoActionExtras(node, "effect");
            }
            case LAUNCH -> {
                if (node.launchSpeed() == null || node.launchSpeed().isNaN() || node.launchSpeed().isInfinite()
                        || node.launchSpeed() <= 0.0 || node.launchSpeed() > MAX_LAUNCH_SPEED) {
                    throw new IllegalArgumentException("LAUNCH speed must be in (0," + MAX_LAUNCH_SPEED + "]");
                }
                requireNoActionExtras(node, "launch");
            }
            case TELEPORT -> {
                if (node.teleportDistance() == null || node.teleportDistance().isNaN()
                        || node.teleportDistance().isInfinite()
                        || node.teleportDistance() <= 0.0 || node.teleportDistance() > MAX_TELEPORT_DISTANCE) {
                    throw new IllegalArgumentException("TELEPORT distance must be in (0," + MAX_TELEPORT_DISTANCE + "]");
                }
                requireNoActionExtras(node, "teleport");
            }
            case GLOW, PULSE_REDSTONE -> {
                if (node.durationTicks() == null || node.durationTicks() < 1 || node.durationTicks() > 200) {
                    throw new IllegalArgumentException(node.action() + " durationTicks must be in 1..200");
                }
                requireNoActionExtras(node, "duration");
            }
            case BREAK_SELF -> requireNoActionExtras(node, "break");
        }
    }

    private static void requireNoActionExtras(ScriptNode node, String allowedFamily) {
        boolean stray = switch (allowedFamily) {
            case "message" -> node.soundId() != null || node.particleId() != null || node.effectId() != null
                    || node.effectAmplifier() != null || node.effectDurationSeconds() != null
                    || node.launchSpeed() != null || node.teleportDistance() != null || node.durationTicks() != null;
            case "sound" -> node.message() != null || node.particleId() != null || node.effectId() != null
                    || node.effectAmplifier() != null || node.effectDurationSeconds() != null
                    || node.launchSpeed() != null || node.teleportDistance() != null || node.durationTicks() != null;
            case "particle" -> node.message() != null || node.soundId() != null || node.effectId() != null
                    || node.effectAmplifier() != null || node.effectDurationSeconds() != null
                    || node.launchSpeed() != null || node.teleportDistance() != null || node.durationTicks() != null;
            case "effect" -> node.message() != null || node.soundId() != null || node.particleId() != null
                    || node.launchSpeed() != null || node.teleportDistance() != null || node.durationTicks() != null;
            case "launch" -> node.message() != null || node.soundId() != null || node.particleId() != null
                    || node.effectId() != null || node.effectAmplifier() != null || node.effectDurationSeconds() != null
                    || node.teleportDistance() != null || node.durationTicks() != null;
            case "teleport" -> node.message() != null || node.soundId() != null || node.particleId() != null
                    || node.effectId() != null || node.effectAmplifier() != null || node.effectDurationSeconds() != null
                    || node.launchSpeed() != null || node.durationTicks() != null;
            case "duration" -> node.message() != null || node.soundId() != null || node.particleId() != null
                    || node.effectId() != null || node.effectAmplifier() != null || node.effectDurationSeconds() != null
                    || node.launchSpeed() != null || node.teleportDistance() != null;
            default -> node.message() != null || node.soundId() != null || node.particleId() != null
                    || node.effectId() != null || node.effectAmplifier() != null || node.effectDurationSeconds() != null
                    || node.launchSpeed() != null || node.teleportDistance() != null || node.durationTicks() != null;
        };
        if (stray) {
            throw new IllegalArgumentException("stray action arguments for " + node.action() + " (fail-closed)");
        }
    }

    /** Reject command/URL/file/reflection markers in any script text. */
    public static void rejectDangerousText(String text) {
        if (text == null) {
            return;
        }
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("://")
                || lower.stripLeading().startsWith("/")
                || lower.contains("\\")
                || lower.contains("\n")
                || lower.contains("\r")
                || lower.contains("java.")
                || lower.contains("reflect")
                || lower.contains("file:")
                || lower.contains("<script")) {
            throw new IllegalArgumentException("forbidden operation marker in script text");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("control character in script text");
            }
        }
    }

    private static int codePointCount(String s) {
        return s.codePointCount(0, s.length());
    }
}
