package dev.fugu.map.mesh;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.bukkit.Color;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.BlockType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.MenuType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;

/**
 * Paper 26.2 ヘッドレス単体テスト用ブートストラップ（fugu-raid {@code PaperRuntime} と同方式）。
 *
 * <p>{@code new ItemStack(Material, int)}・{@code Material#isAir/isOccluding}・
 * {@link PotionEffectType} の各初期化は {@code RegistryAccess} を要求するため、
 * サーバなし JUnit では {@code RegistryAccessHolder.INSTANCE} へ決定的なテスト用
 * 実装を Unsafe 経由で一度だけ注入する。</p>
 */
public final class HeadlessPaperTestSupport {

    private static final Set<String> AIR_BLOCKS = Set.of("AIR", "CAVE_AIR", "VOID_AIR");
    private static final Set<String> BLOCK_NAMES = collectStaticFieldNames(BlockType.class);
    private static final Set<String> ITEM_NAMES = collectStaticFieldNames(ItemType.class);

    private static final Map<NamespacedKey, BlockType> BLOCK_TYPES = new ConcurrentHashMap<>();
    private static final Map<NamespacedKey, ItemType> ITEM_TYPES = new ConcurrentHashMap<>();
    private static final Map<NamespacedKey, PotionEffectType> MOB_EFFECTS = new ConcurrentHashMap<>();
    private static final Map<NamespacedKey, Enchantment> ENCHANTMENTS = new ConcurrentHashMap<>();
    private static final Map<NamespacedKey, Attribute> ATTRIBUTES = new ConcurrentHashMap<>();
    private static final Map<NamespacedKey, MenuType> MENU_TYPES = new ConcurrentHashMap<>();
    private static final Map<NamespacedKey, Sound> SOUNDS = new ConcurrentHashMap<>();

    private static volatile boolean initialized;

    private HeadlessPaperTestSupport() {
    }

    public static synchronized void ensureInitialized() {
        if (initialized) {
            return;
        }
        try {
            Class<?> holderClass = Class.forName("io.papermc.paper.registry.RegistryAccessHolder");
            Field instanceField = holderClass.getDeclaredField("INSTANCE");
            instanceField.setAccessible(true);
            Optional<?> existing = (Optional<?>) instanceField.get(null);
            if (existing == null || existing.isEmpty()) {
                setStaticFinalField(instanceField, Optional.of(createRegistryAccess()));
            }
            initialized = true;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to bootstrap headless RegistryAccess", ex);
        }
    }

    private static void setStaticFinalField(Field field, Object value) throws ReflectiveOperationException {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        Method staticFieldBase = unsafeClass.getMethod("staticFieldBase", Field.class);
        Method staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", Field.class);
        Method putObject = unsafeClass.getMethod("putObject", Object.class, long.class, Object.class);
        Object base = staticFieldBase.invoke(unsafe, field);
        long offset = (Long) staticFieldOffset.invoke(unsafe, field);
        putObject.invoke(unsafe, base, offset, value);
    }

    private static Set<String> collectStaticFieldNames(Class<?> type) {
        Set<String> names = new HashSet<>();
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                names.add(field.getName());
            }
        }
        return Set.copyOf(names);
    }

    // ---------------------------------------------------------------- RegistryAccess

    private static RegistryAccess createRegistryAccess() {
        return new RegistryAccess() {
            private Registry<BlockType> blockRegistry;
            private Registry<ItemType> itemRegistry;
            private Registry<PotionEffectType> mobEffectRegistry;
            private Registry<Enchantment> enchantmentRegistry;
            private Registry<Attribute> attributeRegistry;
            private Registry<MenuType> menuRegistry;
            private Registry<Sound> soundRegistry;
            private Registry<Keyed> emptyRegistry;

            private synchronized Registry<BlockType> blockRegistry() {
                if (blockRegistry == null) {
                    blockRegistry = dynamicRegistry(BLOCK_TYPES, HeadlessPaperTestSupport::resolveBlockType);
                }
                return blockRegistry;
            }

            private synchronized Registry<ItemType> itemRegistry() {
                if (itemRegistry == null) {
                    itemRegistry = dynamicRegistry(ITEM_TYPES, HeadlessPaperTestSupport::resolveItemType);
                }
                return itemRegistry;
            }

            private synchronized Registry<PotionEffectType> mobEffectRegistry() {
                if (mobEffectRegistry == null) {
                    mobEffectRegistry = dynamicRegistry(MOB_EFFECTS, TestPotionEffectType::new);
                }
                return mobEffectRegistry;
            }

            private synchronized Registry<Enchantment> enchantmentRegistry() {
                if (enchantmentRegistry == null) {
                    enchantmentRegistry = dynamicRegistry(ENCHANTMENTS, HeadlessPaperTestSupport::createEnchantment);
                }
                return enchantmentRegistry;
            }

            private synchronized Registry<Attribute> attributeRegistry() {
                if (attributeRegistry == null) {
                    attributeRegistry = dynamicRegistry(ATTRIBUTES, HeadlessPaperTestSupport::createAttribute);
                }
                return attributeRegistry;
            }

            private synchronized Registry<MenuType> menuRegistry() {
                if (menuRegistry == null) {
                    menuRegistry = dynamicRegistry(MENU_TYPES, HeadlessPaperTestSupport::createMenuType);
                }
                return menuRegistry;
            }

            private synchronized Registry<Sound> soundRegistry() {
                if (soundRegistry == null) {
                    soundRegistry = dynamicRegistry(SOUNDS, HeadlessPaperTestSupport::createSound);
                }
                return soundRegistry;
            }

            private synchronized Registry<Keyed> emptyRegistry() {
                if (emptyRegistry == null) {
                    emptyRegistry = dynamicRegistry(new ConcurrentHashMap<>(), key -> null);
                }
                return emptyRegistry;
            }

            @Override
            @SuppressWarnings({"unchecked", "rawtypes", "removal"})
            public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
                if (type == BlockType.class) {
                    return (Registry) blockRegistry();
                }
                if (type == ItemType.class) {
                    return (Registry) itemRegistry();
                }
                if (type == PotionEffectType.class) {
                    return (Registry) mobEffectRegistry();
                }
                if (type == Enchantment.class) {
                    return (Registry) enchantmentRegistry();
                }
                if (type == Attribute.class) {
                    return (Registry) attributeRegistry();
                }
                if (type == MenuType.class) {
                    return (Registry) menuRegistry();
                }
                if (type == Sound.class) {
                    return (Registry) soundRegistry();
                }
                return (Registry) emptyRegistry();
            }

            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
                if (registryKey == RegistryKey.BLOCK) {
                    return (Registry) blockRegistry();
                }
                if (registryKey == RegistryKey.ITEM) {
                    return (Registry) itemRegistry();
                }
                if (registryKey == RegistryKey.MOB_EFFECT) {
                    return (Registry) mobEffectRegistry();
                }
                if (registryKey == RegistryKey.ENCHANTMENT) {
                    return (Registry) enchantmentRegistry();
                }
                if (registryKey == RegistryKey.ATTRIBUTE) {
                    return (Registry) attributeRegistry();
                }
                if (registryKey == RegistryKey.MENU) {
                    return (Registry) menuRegistry();
                }
                if (registryKey == RegistryKey.SOUND_EVENT) {
                    return (Registry) soundRegistry();
                }
                return (Registry) emptyRegistry();
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> Registry<T> dynamicRegistry(
            Map<NamespacedKey, T> cache, Function<NamespacedKey, T> factory) {
        return (Registry<T>) Proxy.newProxyInstance(HeadlessPaperTestSupport.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "get", "getOrThrow" -> {
                            NamespacedKey key = null;
                            if (args != null && args.length == 1 && args[0] instanceof NamespacedKey nk) {
                                key = nk;
                            } else if (args != null && args.length == 1 && args[0] instanceof String str) {
                                key = NamespacedKey.fromString(str.contains(":") ? str : "minecraft:" + str);
                            } else if (args != null && args.length == 1
                                    && args[0] instanceof net.kyori.adventure.key.Key adventureKey) {
                                key = NamespacedKey.fromString(adventureKey.asString());
                            }
                            if (key != null) {
                                T value = cache.computeIfAbsent(key, factory);
                                if (value == null && "getOrThrow".equals(method.getName())) {
                                    throw new IllegalArgumentException("unknown key: " + key);
                                }
                                return value;
                            }
                            return null;
                        }
                        case "stream" -> {
                            return new ArrayList<>(cache.values()).stream();
                        }
                        case "iterator" -> {
                            return new ArrayList<>(cache.values()).iterator();
                        }
                        case "size" -> {
                            return cache.size();
                        }
                        case "toString" -> {
                            return "TestRegistry[size=" + cache.size() + "]";
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        default -> {
                            return defaultReturn(method.getReturnType());
                        }
                    }
                });
    }

    // ---------------------------------------------------------------- factories

    private static BlockType resolveBlockType(NamespacedKey key) {
        String upper = key.getKey().toUpperCase(Locale.ROOT);
        if (!BLOCK_NAMES.contains(upper)) {
            return null;
        }
        boolean air = AIR_BLOCKS.contains(upper);
        boolean occluding = isOccludingName(upper);
        Material material = safeMaterial(upper);
        return (BlockType) Proxy.newProxyInstance(HeadlessPaperTestSupport.class.getClassLoader(),
                new Class<?>[] {BlockType.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "isAir" -> air;
                    case "isOccluding" -> occluding;
                    case "isSolid" -> !air;
                    case "isTransparent" -> !occluding;
                    case "asMaterial" -> material;
                    case "toString" -> "TestBlockType[" + key + "]";
                    case "hashCode" -> key.hashCode();
                    case "equals" -> args[0] == proxy
                            || (args[0] instanceof BlockType bt && key.equals(bt.getKey()));
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static boolean isOccludingName(String upper) {
        if (AIR_BLOCKS.contains(upper)) {
            return false;
        }
        if (upper.contains("GLASS") || upper.equals("WATER") || upper.equals("ICE")) {
            return false;
        }
        if (upper.endsWith("_SLAB") || upper.endsWith("_STAIRS") || upper.endsWith("_FENCE")
                || upper.endsWith("_WALL") || upper.endsWith("_CARPET") || upper.endsWith("_PANE")) {
            return false;
        }
        return !upper.equals("SHORT_GRASS") && !upper.equals("TALL_GRASS") && !upper.equals("TORCH")
                && !upper.equals("WALL_TORCH");
    }

    private static ItemType resolveItemType(NamespacedKey key) {
        String upper = key.getKey().toUpperCase(Locale.ROOT);
        if (!ITEM_NAMES.contains(upper)) {
            return null;
        }
        Material material = safeMaterial(upper);
        if (material == null) {
            return null;
        }
        return (ItemType) Proxy.newProxyInstance(HeadlessPaperTestSupport.class.getClassLoader(),
                new Class<?>[] {ItemType.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "asMaterial" -> material;
                    case "getMaxStackSize" -> 64;
                    case "getMaxDurability" -> 0;
                    case "createItemStack" -> {
                        int amount = args != null && args.length == 1 && args[0] instanceof Number n
                                ? n.intValue() : 1;
                        yield new FakeItemStack(material, amount);
                    }
                    case "toString" -> "TestItemType[" + key + "]";
                    case "hashCode" -> key.hashCode();
                    case "equals" -> args[0] == proxy
                            || (args[0] instanceof ItemType it && key.equals(it.getKey()));
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static Enchantment createEnchantment(NamespacedKey key) {
        return (Enchantment) Proxy.newProxyInstance(HeadlessPaperTestSupport.class.getClassLoader(),
                new Class<?>[] {Enchantment.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "getName", "name" -> key.getKey().toUpperCase(Locale.ROOT);
                    case "translationKey", "getTranslationKey" -> "enchantment." + key.getKey();
                    case "toString" -> "TestEnchantment[" + key + "]";
                    case "hashCode" -> key.hashCode();
                    case "equals" -> args[0] == proxy
                            || (args[0] instanceof Enchantment e && key.equals(e.getKey()));
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static Attribute createAttribute(NamespacedKey key) {
        return (Attribute) Proxy.newProxyInstance(HeadlessPaperTestSupport.class.getClassLoader(),
                new Class<?>[] {Attribute.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "translationKey", "getTranslationKey" -> "attribute.name." + key.getKey();
                    case "name" -> key.getKey().toUpperCase(Locale.ROOT);
                    case "toString" -> "TestAttribute[" + key + "]";
                    case "hashCode" -> key.hashCode();
                    case "equals" -> args[0] == proxy
                            || (args[0] instanceof Attribute a && key.equals(a.getKey()));
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static MenuType createMenuType(NamespacedKey key) {
        return (MenuType) Proxy.newProxyInstance(HeadlessPaperTestSupport.class.getClassLoader(),
                new Class<?>[] {MenuType.Typed.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "typed" -> proxy;
                    case "toString" -> "TestMenuType[" + key + "]";
                    case "hashCode" -> key.hashCode();
                    case "equals" -> args[0] == proxy
                            || (args[0] instanceof MenuType m && key.equals(m.getKey()));
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static Sound createSound(NamespacedKey key) {
        return (Sound) Proxy.newProxyInstance(HeadlessPaperTestSupport.class.getClassLoader(),
                new Class<?>[] {Sound.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKey", "key" -> key;
                    case "toString" -> "TestSound[" + key + "]";
                    case "hashCode" -> key.hashCode();
                    case "equals" -> args[0] == proxy
                            || (args[0] instanceof Sound s && key.equals(s.getKey()));
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static Material safeMaterial(String upper) {
        try {
            return Material.valueOf(upper);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Object defaultReturn(Class<?> rt) {
        if (rt == boolean.class) {
            return false;
        }
        if (rt == int.class) {
            return 0;
        }
        if (rt == long.class) {
            return 0L;
        }
        if (rt == short.class) {
            return (short) 0;
        }
        if (rt == byte.class) {
            return (byte) 0;
        }
        if (rt == double.class) {
            return 0.0;
        }
        if (rt == float.class) {
            return 0.0f;
        }
        if (rt == char.class) {
            return '\0';
        }
        if (rt == Iterator.class) {
            return Collections.emptyIterator();
        }
        if (rt == Stream.class) {
            return Stream.empty();
        }
        if (rt == Optional.class) {
            return Optional.empty();
        }
        return null;
    }

    // ---------------------------------------------------------------- test doubles

    static final class TestPotionEffectType extends PotionEffectType {
        private final NamespacedKey key;

        TestPotionEffectType(NamespacedKey key) {
            this.key = key;
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }

        @Override
        public String getTranslationKey() {
            return "effect.minecraft." + key.getKey();
        }

        @Override
        public String translationKey() {
            return getTranslationKey();
        }

        @Override
        public PotionEffect createEffect(int duration, int amplifier) {
            return new PotionEffect(this, duration, amplifier);
        }

        @Override
        public boolean isInstant() {
            return false;
        }

        @Override
        public PotionEffectTypeCategory getCategory() {
            return PotionEffectTypeCategory.NEUTRAL;
        }

        @Override
        public PotionEffectType.Category getEffectCategory() {
            return PotionEffectType.Category.NEUTRAL;
        }

        @Override
        public Color getColor() {
            return Color.WHITE;
        }

        @Override
        public double getDurationModifier() {
            return 1.0;
        }

        @Override
        public int getId() {
            return Math.abs(key.hashCode()) + 1;
        }

        @Override
        public String getName() {
            return key.getKey().toUpperCase(Locale.ROOT);
        }

        @Override
        public Map<Attribute, AttributeModifier> getEffectAttributes() {
            return Map.of();
        }

        @Override
        public double getAttributeModifierAmount(Attribute attribute, int amplifier) {
            return 0.0;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof PotionEffectType other && key.equals(other.getKey());
        }

        @Override
        public int hashCode() {
            return key.hashCode();
        }

        @Override
        public String toString() {
            return "TestPotionEffectType[" + key + "]";
        }
    }

    /** {@code ItemType.createItemStack} 用の最小 ItemStack（Registry を踏まない no-arg super）。 */
    static final class FakeItemStack extends ItemStack {
        private Material type;
        private int amount;

        FakeItemStack(Material type, int amount) {
            super();
            this.type = Objects.requireNonNull(type, "type");
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public void setType(Material type) {
            this.type = Objects.requireNonNull(type, "type");
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public boolean isEmpty() {
            return "AIR".equals(type.name()) || amount <= 0;
        }

        @Override
        public boolean hasItemMeta() {
            return false;
        }

        @Override
        public org.bukkit.inventory.meta.ItemMeta getItemMeta() {
            return null;
        }

        @Override
        public boolean setItemMeta(org.bukkit.inventory.meta.ItemMeta itemMeta) {
            return false;
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount);
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            return stack != null && type == stack.getType() && amount == stack.getAmount();
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof ItemStack other && type == other.getType() && amount == other.getAmount();
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, amount);
        }
    }
}
