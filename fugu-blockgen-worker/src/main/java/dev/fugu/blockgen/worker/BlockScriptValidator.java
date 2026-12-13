package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockScriptAst;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Static {@code BlockScript v1} validator for the Worker HTTP boundary.
 * Strict-parses JSON (unknown/duplicate keys, type mismatches rejected fail-closed),
 * then delegates all semantic/budget rules to {@link BlockScriptAst#validate()}.
 */
public final class BlockScriptValidator {
    private static final Set<String> WRAPPER_KEYS = Set.of("requestId", "script");
    private static final Set<String> SCRIPT_KEYS = Set.of("scriptVersion", "nodes");
    private static final Set<String> NODE_KEYS = Set.of(
            "trigger", "condition", "action", "periodicIntervalTicks", "chancePercent", "playerRadius",
            "message", "soundId", "particleId", "effectId", "effectAmplifier", "effectDurationSeconds",
            "launchSpeed", "teleportDistance", "durationTicks", "chainDepth");

    private BlockScriptValidator() {}

    public static BlockGenDtos.ScriptValidationResult validate(BlockScriptAst script, String requestId) {
        if (script == null) {
            return BlockGenDtos.ScriptValidationResult.invalid(safeRequestId(requestId), "script invalid");
        }
        try {
            script.validate();
            return BlockGenDtos.ScriptValidationResult.ok(safeRequestId(requestId), script);
        } catch (IllegalArgumentException ex) {
            String msg = sanitize(ex.getMessage());
            return new BlockGenDtos.ScriptValidationResult(
                    safeRequestId(requestId), false, List.of(msg),
                    safeSteps(script), script.maxChainDepth());
        }
    }

    /**
     * Parses {@code {"requestId":..,"script":{...}}} (or a bare script object with a
     * {@code requestId} sibling) and validates it. Parse failures return invalid results.
     */
    public static BlockGenDtos.ScriptValidationResult validateJson(String json) {
        String requestId = "validate-request";
        try {
            Map<String, Object> top = StrictJson.parseObject(json);
            Object scriptObj;
            if (top.containsKey("script")) {
                StrictJson.rejectUnknownKeys(top, WRAPPER_KEYS);
                Object rid = top.get("requestId");
                if (rid != null) requestId = StrictJson.asString(rid, "requestId");
                scriptObj = top.get("script");
            } else if (top.containsKey("scriptVersion") || top.containsKey("nodes")) {
                Object rid = top.get("requestId");
                if (rid != null) requestId = StrictJson.asString(rid, "requestId");
                // Bare form: rebuild without requestId for strict script-key checking.
                Map<String, Object> bare = new java.util.LinkedHashMap<>(top);
                bare.remove("requestId");
                scriptObj = bare;
            } else {
                throw new IllegalArgumentException("unknown shape");
            }
            Map<String, Object> scriptMap = StrictJson.asObject(scriptObj, "script");
            BlockScriptAst ast = parseScript(scriptMap);
            return validate(ast, requestId);
        } catch (IllegalArgumentException ex) {
            return invalidQuietly(requestId, ex);
        }
    }

    static BlockScriptAst parseScript(Map<String, Object> m) {
        StrictJson.rejectUnknownKeys(m, SCRIPT_KEYS);
        int version = StrictJson.asInt(StrictJson.required(m, "scriptVersion"), "scriptVersion");
        List<Object> nodeObjs = StrictJson.asArray(StrictJson.required(m, "nodes"), "nodes");
        // Early fail-closed node-count guard before allocating nodes.
        if (nodeObjs.size() > dev.fugu.contracts.blocks.CustomBlockContract.MAX_SCRIPT_NODES) {
            // Still construct via validate path: surface as a parse-level IAE mapped by caller,
            // but keep estimated steps semantics simple here.
            throw new IllegalArgumentException("script nodes exceed limit");
        }
        java.util.List<BlockScriptAst.ScriptNode> nodes = new java.util.ArrayList<>();
        for (Object o : nodeObjs) {
            nodes.add(parseNode(StrictJson.asObject(o, "node")));
        }
        return new BlockScriptAst(version, nodes);
    }

    private static BlockScriptAst.ScriptNode parseNode(Map<String, Object> m) {
        StrictJson.rejectUnknownKeys(m, NODE_KEYS);
        var trigger = BlockScriptAst.Trigger.fromWireName(StrictJson.asString(StrictJson.required(m, "trigger"), "trigger"));
        var condition = BlockScriptAst.Condition.fromWireName(StrictJson.asString(StrictJson.required(m, "condition"), "condition"));
        var action = BlockScriptAst.ActionKind.fromWireName(StrictJson.asString(StrictJson.required(m, "action"), "action"));

        Integer periodic = optInt(m, "periodicIntervalTicks");
        Integer chance = optInt(m, "chancePercent");
        Integer radius = optInt(m, "playerRadius");
        String message = optString(m, "message");
        String soundId = optString(m, "soundId");
        String particleId = optString(m, "particleId");
        String effectId = optString(m, "effectId");
        Integer amp = optInt(m, "effectAmplifier");
        Integer durSec = optInt(m, "effectDurationSeconds");
        Double launch = optDouble(m, "launchSpeed");
        Double teleport = optDouble(m, "teleportDistance");
        Integer durationTicks = optInt(m, "durationTicks");
        int chainDepth = m.containsKey("chainDepth") && m.get("chainDepth") != null
                ? StrictJson.asInt(m.get("chainDepth"), "chainDepth") : 0;

        // Forbidden-operation markers in any text are rejected here as well as in the AST.
        for (String t : new String[] {message, soundId, particleId, effectId}) {
            if (t != null) BlockScriptAst.rejectDangerousText(t);
        }
        return new BlockScriptAst.ScriptNode(
                trigger, condition, action, periodic, chance, radius, message, soundId, particleId,
                effectId, amp, durSec, launch, teleport, durationTicks, chainDepth);
    }

    private static Integer optInt(Map<String, Object> m, String f) {
        Object v = m.get(f);
        return v == null ? null : StrictJson.asInt(v, f);
    }

    private static Double optDouble(Map<String, Object> m, String f) {
        Object v = m.get(f);
        return v == null ? null : StrictJson.asDouble(v, f);
    }

    private static String optString(Map<String, Object> m, String f) {
        Object v = m.get(f);
        return v == null ? null : StrictJson.asString(v, f);
    }

    private static int safeSteps(BlockScriptAst script) {
        try {
            return script.estimatedSteps();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static BlockGenDtos.ScriptValidationResult invalidQuietly(String requestId, IllegalArgumentException ex) {
        return new BlockGenDtos.ScriptValidationResult(
                safeRequestId(requestId), false, List.of(sanitize(ex.getMessage())), 0, 0);
    }

    private static String sanitize(String msg) {
        if (msg == null || msg.isBlank()) return "script invalid";
        // Never echo raw user text: map structural AST messages to fixed strings only.
        String s = msg.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("nodes exceed")) return "script nodes exceed limit";
        if (s.contains("estimated steps")) return "script estimated steps exceed limit";
        if (s.contains("chain depth")) return "script chain depth exceeds limit";
        if (s.contains("periodic")) return "script periodic interval invalid";
        if (s.contains("forbidden")) return "script forbidden operation";
        if (s.contains("unknown") || s.contains("duplicate")) return "script invalid";
        return "script invalid";
    }

    private static String safeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) return "validate-request";
        for (int i = 0; i < requestId.length(); i++) {
            char c = requestId.charAt(i);
            if (c < 0x21 || c == 0x7F) return "validate-request";
        }
        return requestId;
    }
}
