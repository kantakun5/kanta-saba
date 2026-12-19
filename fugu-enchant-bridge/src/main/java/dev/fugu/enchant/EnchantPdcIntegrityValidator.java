package dev.fugu.enchant;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Strict validation of the real 5-family physical PDC keys (B-243a section 2.3) plus the
 * normalized item record used for BetterMending fingerprints.
 *
 * <p>The normalized record mirrors the Mojang 26.2 item-component vocabulary one-to-one ({@code
 * id}/{@code count}/{@code components."minecraft:damage"}/ {@code minecraft:max_damage}/
 * {@code minecraft:enchantments}/{@code minecraft:stored_enchantments}/{@code
 * minecraft:custom_name}/{@code minecraft:lore}/{@code custom_data.PublicBukkitValues}). {@code
 * Damage == 0} is normalized away (the component is omitted), so a live item and the same item
 * restored from a player {@code .dat} produce the identical fingerprint.
 */
public final class EnchantPdcIntegrityValidator {
    private static final Set<String> BRIDGE_MANAGED_PDC_KEYS =
        Set.of(
                "unbreaking_base_max",
                "binding_deaths_left",
                "infinity_uses_used",
                "stat_lore_sig");
    private static final Set<String> BAG_KEYS =
        Set.of("bag_instance", "bag_rarity", "bag_generation", "bridge_drop_snapshot");

    private EnchantPdcIntegrityValidator() {}

    /** Validation outcome; {@code ok} is true only when there are no violations. */
    public record ValidationResult(boolean ok, List<String> violations) {}

    /** Context for the 4-axis diff check between an original item and its repaired simulation. */
    public record DiffContext(
            boolean needsNormalization,
            int projectedDamage,
            long repair,
            boolean refreshAllowed,
            int projectedMaxDamage,
            boolean unbreakingBridgeAllowed) {}

    /**
     * Canonical item record. {@code pdc} values are encoded as {@code TYPE:value}; lore lines are
     * {@code plainText + \u0001 + insertion}.
     */
    public record NormalizedItemRecord(
            String id,
            int count,
            int damage,
            Integer maxDamageCustom,
            Map<String, Integer> enchants,
            Map<String, Integer> storedEnchants,
            String customName,
            List<String> loreLines,
            List<String> flags,
            Map<String, String> pdc,
            boolean unbreakable) {

        public NormalizedItemRecord {
            id = id == null ? "" : id;
            count = Math.max(0, count);
            damage = Math.max(0, damage);
            enchants = sortedIntMap(enchants);
            storedEnchants = sortedIntMap(storedEnchants);
            customName = customName == null ? "" : customName;
            loreLines = loreLines == null ? List.of() : List.copyOf(loreLines);
            flags =
                    flags == null
                            ? List.of()
                            : flags.stream().filter(Objects::nonNull).sorted().toList();
            pdc = sortedStringMap(pdc);
        }

        /** Core canonical form (excludes item flags, which the .dat component model may omit). */
        public String canonicalCore() {
            StringBuilder sb = new StringBuilder();
            sb.append("id=").append(id);
            sb.append("|count=").append(count);
            if (damage != 0) {
                sb.append("|damage=").append(damage);
            }
            if (maxDamageCustom != null) {
                sb.append("|max_damage=").append(maxDamageCustom);
            }
            sb.append("|enchants=").append(intMapString(enchants));
            sb.append("|stored=").append(intMapString(storedEnchants));
            sb.append("|name=").append(escape(customName));
            sb.append("|lore=").append(escape(String.join("\n", loreLines)));
            sb.append("|pdc=").append(stringMapString(pdc));
            sb.append("|unbreakable=").append(unbreakable);
            return sb.toString();
        }

        /** Full canonical form (core plus item flags); used for live-vs-live comparisons. */
        public String canonicalFull() {
            return canonicalCore() + "|flags=" + String.join(",", flags);
        }

        public String fingerprintCore() {
            return sha256Hex(canonicalCore());
        }

        public String fingerprintFull() {
            return sha256Hex(canonicalFull());
        }

        /** Copy without damage and without bridge-managed display PDC (individual identity). */
        public NormalizedItemRecord individualIdentity() {
            Map<String, String> filtered = new TreeMap<>();
            for (Map.Entry<String, String> e : pdc.entrySet()) {
                String key = e.getKey();
                int colon = key.indexOf(':');
                String bare = colon >= 0 ? key.substring(colon + 1) : key;
                if (BRIDGE_MANAGED_PDC_KEYS.contains(bare)) {
                    continue;
                }
                filtered.put(key, e.getValue());
            }
            List<String> lore = new ArrayList<>();
            for (String line : loreLines) {
                if (isBridgeLoreLine(line)) {
                    continue;
                }
                lore.add(line);
            }
            return new NormalizedItemRecord(
                    id, count, 0, maxDamageCustom, enchants, storedEnchants, customName, lore,
                    flags, filtered, unbreakable);
        }
    }

    // ------------------------------------------------------------------ validation

    /**
     * Validates the real 5-family PDC keys on {@code stack}. Orphan bridge PDC (present while the
     * matching soft level is {@code <= 0}) is a violation.
     */
    public static ValidationResult validate(
            ItemStack stack, JavaPlugin plugin, int unbreakingSoft, int bindingSoft, int infinitySoft) {
        List<String> violations = new ArrayList<>();
        if (stack == null || stack.getType().isAir()) {
            violations.add("empty item");
            return new ValidationResult(false, List.copyOf(violations));
        }
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        if (meta == null) {
            return new ValidationResult(true, List.of());
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String bridgeNs = bridgeNamespace(plugin);
        boolean legacyLevelPresent = false;
        boolean legacyKeyPresent = false;
        for (NamespacedKey key : pdc.getKeys()) {
            String ns = key.getNamespace();
            String k = key.getKey();
            if ("fugu".equals(ns)) {
                if ("enchant_true_level".equals(k)) {
                    legacyLevelPresent = true;
                    if (!isIntegerAtLeast(pdc, key, 1)) {
                        violations.add("fugu:enchant_true_level must be INTEGER >= 1");
                    }
                } else if ("enchant_true_key".equals(k)) {
                    legacyKeyPresent = true;
                    if (!isNonEmptyString(pdc, key)) {
                        violations.add("fugu:enchant_true_key must be non-empty STRING");
                    }
                } else if (k.startsWith("enchant_true_")) {
                    if (!isIntegerAtLeast(pdc, key, 1)) {
                        violations.add("fugu:" + k + " must be INTEGER >= 1");
                    }
                } else if ("gacha_prize".equals(k)) {
                    Byte v = pdc.get(key, PersistentDataType.BYTE);
                    if (v == null || v != (byte) 1) {
                        violations.add("fugu:gacha_prize must be BYTE 1");
                    }
                }
            } else if (bridgeNs.equals(ns)) {
                switch (k) {
                    case "unbreaking_base_max" -> {
                        if (!isIntegerAtLeast(pdc, key, 1)) {
                            violations.add("unbreaking_base_max must be INTEGER >= 1");
                        }
                        if (unbreakingSoft <= 0) {
                            violations.add("orphan unbreaking_base_max without Unbreaking");
                        }
                    }
                    case "binding_deaths_left" -> {
                        if (!isIntegerAtLeast(pdc, key, 1)) {
                            violations.add("binding_deaths_left must be INTEGER >= 1");
                        }
                        if (bindingSoft <= 0) {
                            violations.add("orphan binding_deaths_left without Binding");
                        }
                    }
                    case "infinity_uses_used" -> {
                        if (!hasInteger(pdc, key)) {
                            violations.add("infinity_uses_used must be INTEGER");
                        } else {
                            Integer v = pdc.get(key, PersistentDataType.INTEGER);
                            if (v == null || v < 0) {
                                violations.add("infinity_uses_used must be INTEGER >= 0");
                            }
                        }
                        if (infinitySoft <= 0) {
                            violations.add("orphan infinity_uses_used without Infinity");
                        }
                    }
                    case "stat_lore_sig" -> {
                        if (!isNonEmptyString(pdc, key)) {
                            violations.add("stat_lore_sig must be non-empty STRING");
                        }
                    }
                    default -> {
                        // Other bridge keys (e.g. placed_falling_item) are not E-01 concerns.
                    }
                }
            }
        }
        if (legacyLevelPresent ^ legacyKeyPresent) {
            violations.add("orphan legacy enchant_true pair");
        }
        return new ValidationResult(violations.isEmpty(), List.copyOf(violations));
    }

    /** True for repair-excluded items (bags/combat/trade/drop-snapshot PDC families). */
    public static boolean isExcludedRepairOnlyItem(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        for (NamespacedKey key : meta.getPersistentDataContainer().getKeys()) {
            String ns = key.getNamespace();
            if ("fugubags".equals(ns) || "fugucombat".equals(ns) || "fugutrade".equals(ns)) {
                return true;
            }
            if ("fugu".equals(ns) && BAG_KEYS.contains(key.getKey())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 4-axis diff check between the original item record and the repaired simulation record.
     * Returns violations; empty means every change stays inside the permitted axes.
     */
    public static List<String> diffViolations(
            NormalizedItemRecord before, NormalizedItemRecord after, DiffContext ctx) {
        List<String> violations = new ArrayList<>();
        if (before == null || after == null || ctx == null) {
            violations.add("null record");
            return violations;
        }
        if (!before.id().equals(after.id())) {
            violations.add("item id changed");
        }
        if (before.count() != after.count()) {
            violations.add("count changed");
        }
        if (!before.enchants().equals(after.enchants())) {
            violations.add("enchants changed");
        }
        if (!before.storedEnchants().equals(after.storedEnchants())) {
            violations.add("stored enchants changed");
        }
        if (!before.customName().equals(after.customName())) {
            violations.add("custom name changed");
        }
        if (before.unbreakable() != after.unbreakable()) {
            violations.add("unbreakable changed");
        }
        // Axis 1: damage.
        int expectedAfterDamage;
        if (ctx.needsNormalization()) {
            expectedAfterDamage = ctx.projectedDamage() - (int) ctx.repair();
        } else {
            expectedAfterDamage = before.damage() - (int) ctx.repair();
        }
        if (after.damage() != expectedAfterDamage) {
            violations.add("damage axis mismatch");
        }
        // Axis 2: expanded max durability (only on first normalization).
        if (ctx.needsNormalization() && ctx.unbreakingBridgeAllowed()) {
            Integer expectedMax =
                    ctx.projectedMaxDamage() > 0 ? ctx.projectedMaxDamage() : null;
            if (!Objects.equals(expectedMax, after.maxDamageCustom())) {
                violations.add("max_damage axis mismatch");
            }
        } else if (!Objects.equals(before.maxDamageCustom(), after.maxDamageCustom())) {
            violations.add("max_damage changed without normalization");
        }
        // Axis 3a: PDC (unbreaking_base_max on normalization, stat_lore_sig on display refresh).
        Set<String> allPdcKeys = new java.util.TreeSet<>();
        allPdcKeys.addAll(before.pdc().keySet());
        allPdcKeys.addAll(after.pdc().keySet());
        for (String pdcKey : allPdcKeys) {
            String b = before.pdc().get(pdcKey);
            String a = after.pdc().get(pdcKey);
            if (Objects.equals(b, a)) {
                continue;
            }
            int colon = pdcKey.indexOf(':');
            String bare = colon >= 0 ? pdcKey.substring(colon + 1) : pdcKey;
            if ("unbreaking_base_max".equals(bare)
                    && ctx.needsNormalization()
                    && ctx.unbreakingBridgeAllowed()) {
                continue;
            }
            if ("stat_lore_sig".equals(bare) && ctx.refreshAllowed()) {
                continue;
            }
            violations.add("protected PDC changed: " + pdcKey);
        }
        // Axis 3b: lore (foreign lines immutable; bridge lines only on display refresh).
        List<String> foreignBefore = foreignLoreLines(before.loreLines());
        List<String> foreignAfter = foreignLoreLines(after.loreLines());
        if (!foreignBefore.equals(foreignAfter)) {
            violations.add("foreign lore changed");
        }
        if (!ctx.refreshAllowed() && !before.loreLines().equals(after.loreLines())) {
            violations.add("lore changed without display refresh");
        }
        // Axis 3c: flags (only HIDE_ENCHANTS additions on display refresh).
        if (!before.flags().equals(after.flags())) {
            if (!ctx.refreshAllowed()) {
                violations.add("item flags changed without display refresh");
            } else {
                Set<String> added = new java.util.TreeSet<>(after.flags());
                added.removeAll(before.flags());
                Set<String> removed = new java.util.TreeSet<>(before.flags());
                removed.removeAll(after.flags());
                for (String f : added) {
                    if (!"HIDE_ENCHANTS".equals(f) && !"HIDE_STORED_ENCHANTS".equals(f)) {
                        violations.add("unexpected item flag added: " + f);
                    }
                }
                if (!removed.isEmpty()) {
                    violations.add("item flags removed: " + removed);
                }
            }
        }
        return violations;
    }

    // ------------------------------------------------------------------ record extraction

    /**
     * Locale-independent plain text for fingerprints: mirrors the .dat NBT text rules
     * (PlayerDatReader collectText/collectTextFromNbt) instead of resolving translations.
     * TextComponent contributes its content(), TranslatableComponent its key() verbatim (never
     * translated, so the result does not depend on GlobalTranslator registration or server
     * locale), other component types contribute nothing themselves; children() are then
     * recursed in order (the .dat "extra" array).
     */
    public static String plainTextForFingerprint(Component component) {
        if (component == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendPlainTextForFingerprint(component, sb);
        return sb.toString();
    }

    private static void appendPlainTextForFingerprint(Component component, StringBuilder sb) {
        if (component instanceof TextComponent text) {
            String content = text.content();
            if (content != null) {
                sb.append(content);
            }
        } else if (component instanceof TranslatableComponent translatable) {
            String key = translatable.key();
            if (key != null) {
                sb.append(key);
            }
        }
        for (Component child : component.children()) {
            if (child != null) {
                appendPlainTextForFingerprint(child, sb);
            }
        }
    }

    /** Builds the normalized record of a live item (pure read; never mutates the stack). */
    public static NormalizedItemRecord recordOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return new NormalizedItemRecord("", 0, 0, null, Map.of(), Map.of(), "", List.of(),
                    List.of(), Map.of(), false);
        }
        Material type = stack.getType();
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        int damage = 0;
        Integer maxCustom = null;
        boolean unbreakable = false;
        Map<String, Integer> enchants = new TreeMap<>();
        Map<String, Integer> stored = new TreeMap<>();
        String customName = "";
        List<String> lore = new ArrayList<>();
        List<String> flags = new ArrayList<>();
        Map<String, String> pdc = new TreeMap<>();
        if (meta != null) {
            if (meta instanceof Damageable damageable) {
                damage = damageable.hasDamage() ? Math.max(0, damageable.getDamage()) : 0;
                maxCustom = damageable.hasMaxDamage() ? damageable.getMaxDamage() : null;
            }
            unbreakable = meta.isUnbreakable();
            for (var e : meta.getEnchants().entrySet()) {
                if (e.getKey() != null && e.getKey().getKey() != null && e.getValue() != null) {
                    // Full namespaced key (minecraft:mending) to match the .dat component model.
                    // Paper 26.2 Enchantment.toString() is a CraftEnchantment repr, so the key
                    // must come from getKey() (the NamespacedKey), never from the Enchantment.
                    enchants.put(e.getKey().getKey().toString(), e.getValue());
                }
            }
            if (meta instanceof EnchantmentStorageMeta storage) {
                for (var e : storage.getStoredEnchants().entrySet()) {
                    if (e.getKey() != null && e.getKey().getKey() != null && e.getValue() != null) {
                        stored.put(e.getKey().getKey().toString(), e.getValue());
                    }
                }
            }
            if (meta.hasDisplayName() && meta.displayName() != null) {
                customName = plainTextForFingerprint(meta.displayName());
            } else if (meta.hasCustomModelData()) {
                // Custom model data is not part of the E-01 fingerprint axes; keep name empty.
                customName = "";
            }
            List<Component> loreComponents = meta.lore();
            if (loreComponents != null) {
                for (Component line : loreComponents) {
                    if (line != null) {
                        lore.add(encodeLoreLine(plainTextForFingerprint(line), line.insertion()));
                    }
                }
            }
            for (org.bukkit.inventory.ItemFlag flag : meta.getItemFlags()) {
                flags.add(flag.name());
            }
            readPdcInto(meta.getPersistentDataContainer(), "", pdc);
        }
        String id = type.getKey() == null ? type.name().toLowerCase(Locale.ROOT) : type.getKey().toString();
        return new NormalizedItemRecord(
                id, stack.getAmount(), damage, maxCustom, enchants, stored, customName, lore,
                flags, pdc, unbreakable);
    }

    /** Builds a record from .dat component data (called by the BetterMending NBT verifier). */
    public static NormalizedItemRecord recordFromDatComponents(
            String id,
            int count,
            int damage,
            Integer maxDamageCustom,
            Map<String, Integer> enchants,
            Map<String, Integer> storedEnchants,
            String customName,
            List<String> loreLines,
            Map<String, String> pdc,
            boolean unbreakable) {
        return new NormalizedItemRecord(
                id, count, damage, maxDamageCustom, enchants, storedEnchants, customName,
                loreLines, List.of(), pdc, unbreakable);
    }

    /** Core fingerprint of a live item, or "" for null/AIR. */
    public static String fingerprintCore(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return "";
        }
        return recordOf(stack).fingerprintCore();
    }

    /** Individual-identity fingerprint (damage/display-PDC excluded) for slot matching. */
    public static String individualFingerprint(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return "";
        }
        return recordOf(stack).individualIdentity().fingerprintCore();
    }

    /** Encodes one lore line as {@code plain \u0001 insertion}. */
    public static String encodeLoreLine(String plain, String insertion) {
        return (plain == null ? "" : plain) + "\u0001" + (insertion == null ? "" : insertion);
    }

    /** True when an encoded lore line is a Bridge-managed line. */
    public static boolean isBridgeLoreLine(String encodedLine) {
        if (encodedLine == null) {
            return false;
        }
        int sep = encodedLine.indexOf('\u0001');
        String plain = sep >= 0 ? encodedLine.substring(0, sep) : encodedLine;
        String insertion = sep >= 0 ? encodedLine.substring(sep + 1) : "";
        if (EnchantBridgeContract.isBridgeLoreInsertion(insertion)) {
            return true;
        }
        return EnchantBridgeContract.isLegacyBridgeHeader(plain)
                || EnchantBridgeContract.isLegacyBridgeFooter(plain);
    }

    private static List<String> foreignLoreLines(List<String> loreLines) {
        List<String> out = new ArrayList<>();
        for (String line : loreLines) {
            if (!isBridgeLoreLine(line)) {
                out.add(line);
            }
        }
        return out;
    }

    private static boolean isIntegerAtLeast(PersistentDataContainer pdc, NamespacedKey key, int min) {
        Integer v = pdc.get(key, PersistentDataType.INTEGER);
        return v != null && v >= min;
    }

    private static boolean hasInteger(PersistentDataContainer pdc, NamespacedKey key) {
        return pdc.get(key, PersistentDataType.INTEGER) != null;
    }

    private static boolean isNonEmptyString(PersistentDataContainer pdc, NamespacedKey key) {
        String v = pdc.get(key, PersistentDataType.STRING);
        return v != null && !v.isEmpty();
    }

    static String bridgeNamespace(JavaPlugin plugin) {
        if (plugin == null || plugin.getName() == null) {
            return "fuguenchantbridge";
        }
        String ns = plugin.getName().toLowerCase(Locale.ROOT);
        return ns.isEmpty() ? "fuguenchantbridge" : ns;
    }

    private static void readPdcInto(
            PersistentDataContainer pdc, String prefix, Map<String, String> out) {
        if (pdc == null) {
            return;
        }
        List<NamespacedKey> keys = new ArrayList<>(pdc.getKeys());
        keys.sort((a, b) -> a.toString().compareTo(b.toString()));
        for (NamespacedKey key : keys) {
            String flat = prefix + key.toString();
            String encoded = readPdcValue(pdc, key);
            if (encoded != null) {
                out.put(flat, encoded);
            }
        }
    }

    private static String readPdcValue(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            if (pdc.has(key, PersistentDataType.BYTE)) {
                return "BYTE:" + pdc.get(key, PersistentDataType.BYTE);
            }
            if (pdc.has(key, PersistentDataType.SHORT)) {
                return "SHORT:" + pdc.get(key, PersistentDataType.SHORT);
            }
            if (pdc.has(key, PersistentDataType.INTEGER)) {
                return "INTEGER:" + pdc.get(key, PersistentDataType.INTEGER);
            }
            if (pdc.has(key, PersistentDataType.LONG)) {
                return "LONG:" + pdc.get(key, PersistentDataType.LONG);
            }
            if (pdc.has(key, PersistentDataType.FLOAT)) {
                return "FLOAT:" + pdc.get(key, PersistentDataType.FLOAT);
            }
            if (pdc.has(key, PersistentDataType.DOUBLE)) {
                return "DOUBLE:" + pdc.get(key, PersistentDataType.DOUBLE);
            }
            if (pdc.has(key, PersistentDataType.STRING)) {
                return "STRING:" + pdc.get(key, PersistentDataType.STRING);
            }
            if (pdc.has(key, PersistentDataType.BYTE_ARRAY)) {
                byte[] v = pdc.get(key, PersistentDataType.BYTE_ARRAY);
                return "BYTE_ARRAY:" + (v == null ? "" : Base64.getEncoder().encodeToString(v));
            }
            if (pdc.has(key, PersistentDataType.INTEGER_ARRAY)) {
                int[] v = pdc.get(key, PersistentDataType.INTEGER_ARRAY);
                return "INTEGER_ARRAY:" + (v == null ? "" : Arrays.toString(v));
            }
            if (pdc.has(key, PersistentDataType.LONG_ARRAY)) {
                long[] v = pdc.get(key, PersistentDataType.LONG_ARRAY);
                return "LONG_ARRAY:" + (v == null ? "" : Arrays.toString(v));
            }
            if (pdc.has(key, PersistentDataType.TAG_CONTAINER)) {
                PersistentDataContainer nested = pdc.get(key, PersistentDataType.TAG_CONTAINER);
                Map<String, String> sub = new TreeMap<>();
                readPdcInto(nested, key + "/", sub);
                return "TAG_CONTAINER:" + stringMapString(sub);
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private static Map<String, Integer> sortedIntMap(Map<String, Integer> in) {
        if (in == null || in.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> out = new TreeMap<>();
        in.forEach((k, v) -> {
            if (k != null && v != null) {
                out.put(k, v);
            }
        });
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, String> sortedStringMap(Map<String, String> in) {
        if (in == null || in.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new TreeMap<>();
        in.forEach((k, v) -> {
            if (k != null) {
                out.put(k, v == null ? "" : v);
            }
        });
        return Collections.unmodifiableMap(out);
    }

    private static String intMapString(Map<String, Integer> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.append('}').toString();
    }

    private static String stringMapString(Map<String, String> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(e.getKey()).append('=').append(escape(e.getValue()));
        }
        return sb.append('}').toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "\\n");
    }

    static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
