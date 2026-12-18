package dev.fugu.blocks.compat;

/**
 * Raw probe facts for one optional plugin, fed to {@link OptionalPluginClassifier}.
 * The {@code Boolean} fields are nullable: {@code null} means "could not be determined",
 * which is itself an invalid/detect-impossible signal when the JAR is present.
 *
 * @param pluginName Bukkit plugin name (e.g. {@code FuguSignShop}, {@code Vault})
 * @param jarPresent the plugin JAR file is physically present in the plugins directory
 * @param managerPresent whether the plugin manager knows the plugin (null = undetectable)
 * @param enabled whether the plugin is currently enabled (null = undetectable)
 * @param classCompatible whether expected adapter types resolve against the installed
 *        plugin classes (null = undetectable)
 */
public record OptionalPluginProbeFacts(
        String pluginName,
        boolean jarPresent,
        Boolean managerPresent,
        Boolean enabled,
        Boolean classCompatible) {

    public OptionalPluginProbeFacts {
        if (pluginName == null || pluginName.isBlank()) {
            throw new IllegalArgumentException("pluginName must be non-blank");
        }
    }

    /** Both absence signals agree: JAR missing and manager missing. */
    public static OptionalPluginProbeFacts absent(String pluginName) {
        return new OptionalPluginProbeFacts(pluginName, false, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE);
    }

    /** Installed and normally enabled with compatible adapter types. */
    public static OptionalPluginProbeFacts installedEnabled(String pluginName) {
        return new OptionalPluginProbeFacts(pluginName, true, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
    }
}
