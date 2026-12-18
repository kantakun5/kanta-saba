package dev.fugu.api.operation;

/**
 * Opaque marker proving that the presenter is a Bukkit plugin instance verified by FuguCore.
 *
 * <p>B-238 design §3.1: the only implementation is a private class inside {@code
 * CoreOperationControlRegistry} ({@code fugu-core-paper}). It is issued by {@link
 * OperationAuthorizationService#registerPrincipal(Object)} after the plugin instance, its {@code
 * PluginManager} registration, {@code isEnabled()} state, class loader, and the {@code StackWalker}
 * direct-caller class loader have all been verified. Authorization checks compare handles by
 * reference identity ({@code ==} via {@code IdentityHashMap}), never by string self-declaration, so
 * this type intentionally exposes no methods and no public constructors.
 */
public interface PrincipalHandle {}
