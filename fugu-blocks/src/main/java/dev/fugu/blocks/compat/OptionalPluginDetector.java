package dev.fugu.blocks.compat;

/**
 * Detection seam for optional plugins. Production implementations (plugin lane) probe
 * the real PluginManager/JAR directory; tests supply fakes. Implementations must return
 * a presence state and must never throw for a merely-absent plugin — absence is a
 * legitimate {@link OptionalPluginPresence#NOT_INSTALLED} answer, while any detection
 * failure on an installed plugin must surface as INSTALLED_INVALID via
 * {@link OptionalPluginClassifier}.
 */
@FunctionalInterface
public interface OptionalPluginDetector {
    OptionalPluginPresence detect(String pluginName);
}
