package dev.fugu.blocks.order;

/**
 * Script-policy validation port (B-233b design 3.1/4.1: the 7x6x9 pre-charge
 * policy validator is owned by the VM lane).
 *
 * <p>The order/draft lanes must never invent their own script policy, and must
 * not depend on the parallel VM lane's classes directly, so the plugin lane
 * wires the VM validator through this port. The port is mandatory: every
 * service taking this port rejects a null port at construction, and a
 * non-empty script that fails validation is rejected with
 * {@code SCRIPT_INVALID} at draft-save, quote and confirm time. There is no
 * silent-skip construction path.
 */
@FunctionalInterface
public interface ScriptPolicyPort {

    /** True when the canonical script JSON passes the 7x6x9 policy checks. */
    boolean isValid(String canonicalScriptJson);
}
