package dev.fugu.playerux;

import io.papermc.paper.enchantments.EnchantmentRarity;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.BlockType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.enchantments.EnchantmentTarget;
import org.bukkit.entity.EntityCategory;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.MenuType;

/** Minimal headless Paper 26.2 RegistryAccess for unit tests (test classpath only). */
public final class TestRegistryAccess implements RegistryAccess {
    private final Map<Class<?>, Registry<?>> registries = new ConcurrentHashMap<>();
    private Registry<Enchantment> enchantmentRegistry;

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        if (type == Enchantment.class) {
            return (Registry) enchantmentRegistry();
        }
        return (Registry) registries.computeIfAbsent(
                type, t -> new DynamicRegistry<>(key -> proxyElement(t, key)));
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
        if (registryKey == RegistryKey.BLOCK) return (Registry) getRegistry(BlockType.class);
        if (registryKey == RegistryKey.ITEM) return (Registry) getRegistry(ItemType.class);
        if (registryKey == RegistryKey.MENU) return (Registry) getRegistry(MenuType.class);
        if (registryKey == RegistryKey.ATTRIBUTE) return (Registry) getRegistry(Attribute.class);
        if (registryKey == RegistryKey.ENCHANTMENT) return (Registry) enchantmentRegistry();
        if (registryKey == RegistryKey.SOUND_EVENT) return (Registry) getRegistry(Sound.class);
        return (Registry) getRegistry(Keyed.class);
    }

    private synchronized Registry<Enchantment> enchantmentRegistry() {
        if (enchantmentRegistry == null) {
            enchantmentRegistry = new DynamicRegistry<>(TestEnchantment::new);
        }
        return enchantmentRegistry;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> T proxyElement(Class<?> elemType, NamespacedKey key) {
        Class<?> iface = elemType.isInterface() ? elemType : Keyed.class;
        return (T) Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[] {iface},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "getTranslationKey", "translationKey" ->
                            elemType.getSimpleName().toLowerCase(Locale.ROOT) + "." + key.getKey();
                    case "name" -> key.getKey().toUpperCase(Locale.ROOT);
                    case "isAir" -> "air".equals(key.getKey()) || key.getKey().endsWith("_air");
                    case "toString" -> key.toString();
                    case "hashCode" -> key.hashCode();
                    case "equals" ->
                            args != null
                                    && args.length == 1
                                    && (proxy == args[0] || (args[0] instanceof Keyed k && key.equals(k.getKey())));
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0d;
        if (type == float.class) return 0.0f;
        return null;
    }

    private static final class DynamicRegistry<T extends Keyed> implements Registry<T> {
        private final Map<NamespacedKey, T> cache = new ConcurrentHashMap<>();
        private final Function<NamespacedKey, T> factory;

        private DynamicRegistry(Function<NamespacedKey, T> factory) {
            this.factory = factory;
        }

        @Override
        public T get(NamespacedKey key) {
            if (key == null) {
                return null;
            }
            T existing = cache.get(key);
            if (existing != null) {
                return existing;
            }
            T created = factory.apply(key);
            if (created != null) {
                T raced = cache.putIfAbsent(key, created);
                return raced != null ? raced : created;
            }
            return null;
        }

        @Override
        public NamespacedKey getKey(T value) {
            return value == null ? null : value.getKey();
        }

        @Override
        public boolean hasTag(TagKey<T> key) {
            return false;
        }

        @Override
        public Tag<T> getTag(TagKey<T> key) {
            return null;
        }

        @Override
        public Collection<Tag<T>> getTags() {
            return List.of();
        }

        @Override
        public Stream<T> stream() {
            return cache.values().stream();
        }

        @Override
        public Stream<NamespacedKey> keyStream() {
            return cache.keySet().stream();
        }

        @Override
        public int size() {
            return cache.size();
        }

        @Override
        public Iterator<T> iterator() {
            return cache.values().iterator();
        }
    }

    private static final class TestEnchantment extends Enchantment {
        private final NamespacedKey key;

        private TestEnchantment(NamespacedKey key) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        @Deprecated
        public String getName() {
            return key.getKey().toUpperCase(Locale.ROOT);
        }

        @Override
        public int getMaxLevel() {
            return 5;
        }

        @Override
        public int getStartLevel() {
            return 1;
        }

        @Override
        @Deprecated
        public EnchantmentTarget getItemTarget() {
            return EnchantmentTarget.ALL;
        }

        @Override
        public boolean isTreasure() {
            return false;
        }

        @Override
        public boolean isCursed() {
            return false;
        }

        @Override
        public boolean conflictsWith(Enchantment other) {
            return false;
        }

        @Override
        public boolean canEnchantItem(ItemStack item) {
            return true;
        }

        @Override
        public Component displayName(int level) {
            return Component.text(key.getKey() + " " + level);
        }

        @Override
        public boolean isTradeable() {
            return true;
        }

        @Override
        public boolean isDiscoverable() {
            return true;
        }

        @Override
        public int getMinModifiedCost(int level) {
            return level;
        }

        @Override
        public int getMaxModifiedCost(int level) {
            return level + 10;
        }

        @Override
        public int getAnvilCost() {
            return 1;
        }

        @Override
        public EnchantmentRarity getRarity() {
            return EnchantmentRarity.COMMON;
        }

        @Override
        public float getDamageIncrease(int level, EntityCategory entityCategory) {
            return 0f;
        }

        @Override
        public float getDamageIncrease(int level, EntityType entityType) {
            return 0f;
        }

        @Override
        public Set<EquipmentSlotGroup> getActiveSlotGroups() {
            return Set.of(EquipmentSlotGroup.ANY);
        }

        @Override
        public Component description() {
            return Component.text(key.getKey());
        }

        @Override
        public RegistryKeySet<ItemType> getSupportedItems() {
            return null;
        }

        @Override
        public RegistryKeySet<ItemType> getPrimaryItems() {
            return null;
        }

        @Override
        public int getWeight() {
            return 1;
        }

        @Override
        public RegistryKeySet<Enchantment> getExclusiveWith() {
            return null;
        }

        @Override
        @Deprecated
        public String getTranslationKey() {
            return "enchantment.minecraft." + key.getKey();
        }

        @Override
        public String translationKey() {
            return getTranslationKey();
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof TestEnchantment other && key.equals(other.key);
        }

        @Override
        public int hashCode() {
            return key.hashCode();
        }
    }
}
