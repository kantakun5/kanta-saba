package dev.fugu.blocks.compat;

/**
 * Protection adapter seam for an optional plugin (concrete adapters that reference
 * plugin classes — e.g. SignShop's {@code ShopStore.byBlock} — live in the plugin lane
 * and are only loaded when that plugin is {@link OptionalPluginPresence#INSTALLED_ENABLED}).
 * Implementations must return {@link ProtectionDecision#UNKNOWN} instead of throwing or
 * guessing when the underlying plugin state cannot be determined.
 */
@FunctionalInterface
public interface ProtectionProbe {
    ProtectionDecision evaluate(ProtectionQuery query);
}
