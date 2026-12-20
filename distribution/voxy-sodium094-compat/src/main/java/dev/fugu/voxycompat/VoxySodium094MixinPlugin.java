package dev.fugu.voxycompat;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.Config;

public class VoxySodium094MixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("fugu-voxy-sodium094-compat");

    private boolean active = false;

    @Override
    public void onLoad(String mixinPackage) {
        if (!isVoxyAndSodium094Environment()) {
            return;
        }
        boolean removed;
        try {
            removed = removeVoxySodiumChunkRendererMixin();
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Failed to replace Voxy Sodium chunk renderer mixin for Sodium 0.9.4 compatibility", ex);
        }
        if (!removed) {
            throw new IllegalStateException(
                    "Voxy Sodium chunk renderer mixin was not found in client.voxy.mixins.json for Sodium 0.9.4 compatibility");
        }
        this.active = true;
        LOGGER.info("Replaced client.voxy.mixins.json:sodium.MixinDefaultChunkRenderer for Sodium 0.9.4 compatibility");
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName != null && mixinClassName.endsWith("MixinSodium094DefaultChunkRenderer")) {
            return active;
        }
        return false;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    private static boolean isVoxyAndSodium094Environment() {
        FabricLoader loader = FabricLoader.getInstance();
        if (loader == null) {
            return false;
        }
        if (!loader.isModLoaded("voxy") || !loader.isModLoaded("sodium")) {
            return false;
        }
        String version = "";
        Optional<ModContainer> container = loader.getModContainer("sodium");
        if (container.isPresent()) {
            version = container.get().getMetadata().getVersion().getFriendlyString();
        }
        if (version == null || version.isEmpty()) {
            return false;
        }
        return version.startsWith("0.9.4")
                || (!version.startsWith("0.9.0") && !version.startsWith("0.9.1") && !version.startsWith("0.9.2"));
    }

    private static boolean removeVoxySodiumChunkRendererMixin() throws Exception {
        Config config = findVoxyMixinConfig();
        if (config == null) {
            return false;
        }
        Object mixinConfig = config.getConfig();
        if (mixinConfig == null) {
            return false;
        }
        boolean removed = removeFromListField(mixinConfig, "mixinClassesClient");
        removed = removeFromListField(mixinConfig, "mixinClasses") || removed;
        return removed;
    }

    private static Config findVoxyMixinConfig() throws Exception {
        Field allConfigsField = Config.class.getDeclaredField("allConfigs");
        allConfigsField.setAccessible(true);
        Object value = allConfigsField.get(null);
        if (value instanceof Map) {
            Map<?, ?> allConfigs = (Map<?, ?>) value;
            Object voxyConfig = allConfigs.get("client.voxy.mixins.json");
            if (voxyConfig instanceof Config) {
                return (Config) voxyConfig;
            }
        }
        for (Config config : Mixins.getConfigs()) {
            if ("client.voxy.mixins.json".equals(config.getName())) {
                return config;
            }
        }
        return null;
    }

    private static boolean removeFromListField(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        Object value = field.get(target);
        if (!(value instanceof List)) {
            return false;
        }
        List<?> list = (List<?>) value;
        return list.remove("sodium.MixinDefaultChunkRenderer");
    }
}
