package dev.fugu.blocks.vm;

import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockScriptAst.ActionKind;
import dev.fugu.contracts.blocks.BlockScriptAst.Condition;
import dev.fugu.contracts.blocks.BlockScriptAst.ScriptNode;
import dev.fugu.contracts.blocks.BlockScriptAst.Trigger;
import dev.fugu.contracts.blocks.CanonicalDecimal;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Paper-authoritative {@code BlockScriptPolicyValidator} (design 4.1/4.2), enforced at
 * draft save, quote creation, order confirmation and VM load/execution start alike.
 *
 * <p>Rules, all fail-closed and all checked <em>before</em> any charge or persistence:
 * <ol>
 *   <li>Empty {@code nodes: []} (or a {@code null} AST) normalizes to "no script"
 *       ({@code script_json=NULL, has_script=0}) -- a valid result, never an error.</li>
 *   <li>Non-empty scripts must pass {@link BlockScriptAst#validate()} (form, node/step/
 *       chain/periodic budgets, allow-lists) <em>and</em> the canonical-decimal re-check
 *       for {@code launchSpeed}/{@code teleportDistance}.</li>
 *   <li>The frozen 7-trigger x 9-action matrix (41 allowed cells) and the
 *       {@code REDSTONE_ON} ban for {@code ON_INVENTORY}/{@code ON_BREAK} reject with
 *       {@code SCRIPT_INVALID / INVALID_SCRIPT_COMBINATION}.</li>
 *   <li>Any {@code PULSE_REDSTONE} node requires {@code redstoneConductive==true &&
 *       renderLayer==SOLID}; mismatch rejects with
 *       {@code UNSUPPORTED_PHYSICS / INCOMPATIBLE_SCRIPT_PHYSICS}. {@code pistonPolicy}
 *       (e.g. {@code MOVABLE}) is <em>not</em> an extra rejection ground: the frozen
 *       design 4.1 physics rule is exactly conductive+SOLID, and pulse start/stop are
 *       governed by the pulse boundary, not by piston policy.</li>
 * </ol>
 */
public final class BlockScriptPolicyValidator {

    /** Exact design 4.2 allowed-action set per trigger (41 cells total). */
    private static Set<ActionKind> allowedActions(Trigger trigger) {
        return switch (trigger) {
            case ON_PLACE -> EnumSet.of(ActionKind.MESSAGE, ActionKind.SOUND, ActionKind.PARTICLE,
                    ActionKind.EFFECT, ActionKind.LAUNCH, ActionKind.GLOW, ActionKind.PULSE_REDSTONE);
            case ON_INTERACT, ON_STEP -> EnumSet.allOf(ActionKind.class);
            case ON_BREAK -> EnumSet.of(ActionKind.MESSAGE, ActionKind.SOUND,
                    ActionKind.PARTICLE, ActionKind.EFFECT);
            case ON_PERIODIC, ON_REDSTONE_POWER -> EnumSet.of(ActionKind.SOUND,
                    ActionKind.PARTICLE, ActionKind.GLOW, ActionKind.PULSE_REDSTONE);
            case ON_INVENTORY -> EnumSet.of(ActionKind.MESSAGE, ActionKind.SOUND,
                    ActionKind.PARTICLE, ActionKind.EFFECT);
        };
    }

    /** Runtime/save-time matrix predicate shared with the VM. */
    public static boolean isAllowed(Trigger trigger, ActionKind action) {
        return allowedActions(trigger).contains(action);
    }

    /**
     * Canonical-decimal wire check for the only two non-integer script quantities.
     * A {@code null} string means "absent" and is accepted; a present string must be a
     * canonical positive decimal (design 5.2 grammar) within its bound
     * ({@code launchSpeed <= 1.6}, {@code teleportDistance <= 8}).
     *
     * @return violation reasons; empty when both strings are valid
     */
    public static List<String> validateCanonicalDecimalStrings(
            String launchSpeedCanonical, String teleportDistanceCanonical) {
        List<String> reasons = new ArrayList<>();
        if (launchSpeedCanonical != null) {
            try {
                CanonicalDecimal.requireLaunchSpeed(launchSpeedCanonical);
            } catch (IllegalArgumentException ex) {
                reasons.add("launchSpeed=" + launchSpeedCanonical + ": " + ex.getMessage());
            }
        }
        if (teleportDistanceCanonical != null) {
            try {
                CanonicalDecimal.requireTeleportDistance(teleportDistanceCanonical);
            } catch (IllegalArgumentException ex) {
                reasons.add("teleportDistance=" + teleportDistanceCanonical + ": " + ex.getMessage());
            }
        }
        return List.copyOf(reasons);
    }

    /** Validates without physics (any PULSE_REDSTONE node then fails the physics rule). */
    public ScriptValidationResult validate(BlockScriptAst ast) {
        return validate(ast, null);
    }

    /**
     * Full pre-charge validation. {@code physics} may be {@code null} only for scripts
     * without {@code PULSE_REDSTONE}; a pulse node with unknown physics fails closed.
     */
    public ScriptValidationResult validate(BlockScriptAst ast, BlockPhysicsSpec physics) {
        if (ast == null || ast.nodes().isEmpty()) {
            return ScriptValidationResult.okEmpty();
        }
        try {
            ast.validate();
        } catch (IllegalArgumentException ex) {
            return ScriptValidationResult.invalid(CustomBlockErrorCode.SCRIPT_INVALID,
                    "SCRIPT_AST_INVALID", List.of(String.valueOf(ex.getMessage())), ast);
        }

        List<String> combinationReasons = new ArrayList<>();
        List<String> decimalReasons = new ArrayList<>();
        boolean hasPulse = false;
        List<ScriptNode> nodes = ast.nodes();
        for (int i = 0; i < nodes.size(); i++) {
            ScriptNode node = nodes.get(i);
            if (!isAllowed(node.trigger(), node.action())) {
                combinationReasons.add("node[" + i + "] INVALID_SCRIPT_COMBINATION trigger="
                        + node.trigger() + " action=" + node.action());
            }
            if (node.condition() == Condition.REDSTONE_ON
                    && (node.trigger() == Trigger.ON_INVENTORY || node.trigger() == Trigger.ON_BREAK)) {
                combinationReasons.add("node[" + i + "] INVALID_SCRIPT_COMBINATION trigger="
                        + node.trigger() + " condition=REDSTONE_ON (needs a placed cell)");
            }
            if (node.action() == ActionKind.PULSE_REDSTONE) {
                hasPulse = true;
            }
            // Canonical-decimal re-check through the exact string grammar + bounds.
            if (node.action() == ActionKind.LAUNCH && node.launchSpeed() != null) {
                try {
                    CanonicalDecimal.requireLaunchSpeed(CanonicalDecimal.format(node.launchSpeed()));
                } catch (IllegalArgumentException ex) {
                    decimalReasons.add("node[" + i + "] launchSpeed=" + node.launchSpeed()
                            + ": " + ex.getMessage());
                }
            }
            if (node.action() == ActionKind.TELEPORT && node.teleportDistance() != null) {
                try {
                    CanonicalDecimal.requireTeleportDistance(CanonicalDecimal.format(node.teleportDistance()));
                } catch (IllegalArgumentException ex) {
                    decimalReasons.add("node[" + i + "] teleportDistance=" + node.teleportDistance()
                            + ": " + ex.getMessage());
                }
            }
        }
        if (!decimalReasons.isEmpty()) {
            return ScriptValidationResult.invalid(CustomBlockErrorCode.SCRIPT_INVALID,
                    "NONCANONICAL_DECIMAL", decimalReasons, ast);
        }
        if (!combinationReasons.isEmpty()) {
            return ScriptValidationResult.invalid(CustomBlockErrorCode.SCRIPT_INVALID,
                    ScriptValidationResult.DETAIL_INVALID_SCRIPT_COMBINATION, combinationReasons, ast);
        }
        if (hasPulse && !isPulsePhysicsCompatible(physics)) {
            return ScriptValidationResult.invalid(CustomBlockErrorCode.UNSUPPORTED_PHYSICS,
                    ScriptValidationResult.DETAIL_INCOMPATIBLE_SCRIPT_PHYSICS,
                    List.of("PULSE_REDSTONE requires redstoneConductive==true && renderLayer==SOLID, physics="
                            + physics), ast);
        }
        return ScriptValidationResult.ok(ast);
    }

    /** Frozen pulse physics rule (design 4.1/4.3): conductive + SOLID, nothing more. */
    public static boolean isPulsePhysicsCompatible(BlockPhysicsSpec physics) {
        return physics != null && physics.redstoneConductive()
                && physics.renderLayer() == BlockRenderLayer.SOLID;
    }
}
