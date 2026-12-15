package dev.fugu.blocks.vm;

import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.util.List;

/**
 * Detailed verdict of {@link BlockScriptPolicyValidator} (design 4.1/4.2).
 *
 * <p>An empty node list is a <em>valid</em> result with {@code normalizedEmpty=true},
 * {@code hasScript=false} and a {@code null} script payload downstream
 * ({@code script_json=NULL, has_script=0}); it is never an error and never inherits a
 * previous script row. For invalid results {@code errorCode}/{@code detail} carry the
 * frozen studio-error mapping ({@code SCRIPT_INVALID/INVALID_SCRIPT_COMBINATION} or
 * {@code UNSUPPORTED_PHYSICS/INCOMPATIBLE_SCRIPT_PHYSICS}) and {@code reasons} lists
 * every offending node/field.
 */
public record ScriptValidationResult(
        boolean valid,
        boolean normalizedEmpty,
        boolean hasScript,
        CustomBlockErrorCode errorCode,
        String detail,
        List<String> reasons,
        BlockScriptAst normalizedAst) {

    public ScriptValidationResult {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        if (valid && errorCode != null) {
            throw new IllegalArgumentException("valid result must not carry an errorCode");
        }
        if (!valid && errorCode == null) {
            throw new IllegalArgumentException("invalid result must carry an errorCode");
        }
        if (normalizedEmpty && hasScript) {
            throw new IllegalArgumentException("normalizedEmpty and hasScript are mutually exclusive");
        }
    }

    public static ScriptValidationResult okEmpty() {
        return new ScriptValidationResult(true, true, false, null, null, List.of(),
                new BlockScriptAst(BlockScriptAst.SCRIPT_VERSION, List.of()));
    }

    public static ScriptValidationResult ok(BlockScriptAst ast) {
        return new ScriptValidationResult(true, false, true, null, null, List.of(), ast);
    }

    public static ScriptValidationResult invalid(
            CustomBlockErrorCode errorCode, String detail, List<String> reasons, BlockScriptAst ast) {
        return new ScriptValidationResult(false, false, false, errorCode, detail, reasons, ast);
    }

    /** Frozen detail for trigger/action-matrix and REDSTONE_ON rejections (design 4.1). */
    public static final String DETAIL_INVALID_SCRIPT_COMBINATION = "INVALID_SCRIPT_COMBINATION";

    /** Frozen detail for PULSE_REDSTONE physics mismatches (design 4.1). */
    public static final String DETAIL_INCOMPATIBLE_SCRIPT_PHYSICS = "INCOMPATIBLE_SCRIPT_PHYSICS";
}
