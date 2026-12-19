package dev.fugu.chatai.data;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The typed projection gate (additional-design section 2): a field may reach the model only
 * when its category is allowed for the route scope, approved by the player (external personal
 * data), needed by the question, and carrying a {@link TypedValue} of the permitted kind.
 * Names, UUIDs, coordinates, custom item names, Lore, book text and NBT have no category and
 * can never pass.
 *
 * <p>Key scheme (internal only; keys are never rendered into model text as-is):
 * per-entity keys use a decimal list index, for example {@code lifejob.0.level},
 * {@code jobs.2.xp_to_next}, {@code inventory.5.amount}. {@link #keysFor} returns the same
 * scheme with {@code {index}} placeholders. A key is usable only with its expected
 * {@link TypedValue.Kind}; catalog-text values are re-validated through
 * {@link TypedValue#catalogText(String)} even when constructed via the record constructor.
 */
public final class FieldAllowList {

    public static final int MAX_SNAPSHOT_CHARS = 8000;

    public record AllowedField(ConsentPolicy.Category category, String key, TypedValue value) {}

    public FieldAllowList() {}

    /** Validates one candidate field; empty when the key/kind is not allow-listed. */
    public static Optional<AllowedField> of(ConsentPolicy.Category category, String key, TypedValue value) {
        if (category == null || key == null || value == null) {
            return Optional.empty();
        }
        TypedValue.Kind expected = expectedKind(category, key);
        if (expected == null || value.kind() != expected) {
            return Optional.empty();
        }
        if (expected == TypedValue.Kind.CATALOG_TEXT) {
            Optional<TypedValue> checked = TypedValue.catalogText(value.textValue());
            if (checked.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new AllowedField(category, key, checked.get()));
        }
        return Optional.of(new AllowedField(category, key, value));
    }

    public static boolean isAllowed(ConsentPolicy.Category category, String key) {
        return category != null && key != null && expectedKind(category, key) != null;
    }

    /**
     * Allow-listed key templates for a category ({@code {index}} marks a decimal list index).
     */
    public static Set<String> keysFor(ConsentPolicy.Category category) {
        if (category == null) {
            return Set.of();
        }
        return switch (category) {
            case BALANCE -> Set.of("balance.minor");
            case LIFE_JOBS -> Set.of(
                    "lifejob.{index}.name",
                    "lifejob.{index}.level",
                    "lifejob.{index}.xp_in_level",
                    "lifejob.{index}.xp_to_next");
            case LIFE_QUESTS -> Set.of(
                    "lifequest.day_key",
                    "lifequest.whole_quarantined",
                    "lifequest.{slot}.job_name",
                    "lifequest.{slot}.tier_name",
                    "lifequest.{slot}.template_name",
                    "lifequest.{slot}.status",
                    "lifequest.{slot}.progress",
                    "lifequest.{slot}.goal",
                    "lifequest.{slot}.reward_minor",
                    "lifequest.{slot}.reward_xp",
                    "lifehistory.{index}.day_key",
                    "lifehistory.{index}.job_name",
                    "lifehistory.{index}.template_name",
                    "lifehistory.{index}.status");
            case COMBAT -> Set.of(
                    "combat.job_name",
                    "combat.combat_xp",
                    "combat.life_xp",
                    "combat.job_sp",
                    "combat.combat_sp",
                    "combat.lifetime_sp",
                    "combat.unlocked_skills",
                    "combatjob.{index}.name",
                    "combatjob.{index}.xp",
                    "combathunter.name",
                    "combathunter.xp",
                    "combathunter.sp");
            case JOBS -> Set.of(
                    "jobs.{index}.name",
                    "jobs.{index}.level",
                    "jobs.{index}.xp",
                    "jobs.{index}.max_xp",
                    "jobs.{index}.xp_to_next");
            case RPG -> Set.of("rpg.lifetime_xp", "rpg.skill_points", "rpg.unlocked_nodes");
            case ADVANCEMENTS -> Set.of("adv.done_count", "adv.title.{index}");
            case FISHING -> Set.of(
                    "fishing.dex_owned",
                    "fishing.dex_total",
                    "fishing.tournament_wins",
                    "fishing.best_size_x10",
                    "fishing.best_weight_x10",
                    "fishing.rarity.{index}.name",
                    "fishing.rarity.{index}.count");
            case COOKING -> Set.of(
                    "cooking.dex_owned",
                    "cooking.dex_total",
                    "cooking.profile_xp",
                    "cooking.chef_rank",
                    "cooking.three_star",
                    "cooking.feast_guests");
            case RAID -> Set.of(
                    "raid.runs_started",
                    "raid.extractions",
                    "raid.deaths",
                    "raid.boss_kills",
                    "raid.total_loot_coins",
                    "raid.best_run_coins",
                    "raid.fastest_clear_ms");
            case HUNT -> Set.of("hunt.residue_collected", "hunt.detail");
            case INVENTORY -> Set.of("inventory.{index}.material", "inventory.{index}.amount");
        };
    }

    /**
     * Projects fields for one send: local-verified keeps the full allow-list; external keeps
     * only {@code approvedExternalCategories} intersected with {@code neededCategories}.
     * Every kept field is re-validated; an unknown/null scope fails closed (empty result).
     * Recent Life history fields ({@code lifehistory.*}) are local-only and are dropped for
     * every non-local scope regardless of approved categories.
     */
    public static List<AllowedField> filter(
            List<AllowedField> fields,
            ConsentPolicy.Scope scope,
            Set<ConsentPolicy.Category> approvedExternalCategories,
            Set<ConsentPolicy.Category> neededCategories) {
        if (fields == null || fields.isEmpty() || scope == null) {
            return List.of();
        }
        Set<ConsentPolicy.Category> needed =
                neededCategories == null ? Set.of() : neededCategories;
        Set<ConsentPolicy.Category> active;
        if (scope == ConsentPolicy.Scope.LOCAL_VERIFIED) {
            active = needed;
        } else {
            Set<ConsentPolicy.Category> approved =
                    approvedExternalCategories == null ? Set.of() : approvedExternalCategories;
            java.util.EnumSet<ConsentPolicy.Category> intersection =
                    java.util.EnumSet.noneOf(ConsentPolicy.Category.class);
            for (ConsentPolicy.Category category : needed) {
                if (category != null && approved.contains(category)) {
                    intersection.add(category);
                }
            }
            active = intersection;
        }
        if (active.isEmpty()) {
            return List.of();
        }
        List<AllowedField> out = new ArrayList<>();
        for (AllowedField field : fields) {
            if (field == null || field.category() == null || !active.contains(field.category())) {
                continue;
            }
            if (scope != ConsentPolicy.Scope.LOCAL_VERIFIED
                    && field.key() != null
                    && field.key().startsWith("lifehistory.")) {
                // Recent Life history is local-only (additional-design section 2.1):
                // never projected externally, whatever categories were approved.
                continue;
            }
            of(field.category(), field.key(), field.value()).ifPresent(out::add);
        }
        return List.copyOf(out);
    }

    /** Expected value kind for a (category, key) pair, or {@code null} when not allow-listed. */
    static TypedValue.Kind expectedKind(ConsentPolicy.Category category, String key) {
        return switch (category) {
            case BALANCE -> key.equals("balance.minor") ? TypedValue.Kind.INTEGER : null;
            case LIFE_JOBS -> indexedKind(key, "lifejob.", new String[][]{
                {"name", "CATALOG_TEXT"},
                {"level", "INTEGER"},
                {"xp_in_level", "INTEGER"},
                {"xp_to_next", "INTEGER"}
            });
            case LIFE_QUESTS -> lifeQuestKind(key);
            case COMBAT -> combatKind(key);
            case JOBS -> indexedKind(key, "jobs.", new String[][]{
                {"name", "CATALOG_TEXT"},
                {"level", "INTEGER"},
                {"xp", "INTEGER"},
                {"max_xp", "INTEGER"},
                {"xp_to_next", "INTEGER"}
            });
            case RPG -> switch (key) {
                case "rpg.lifetime_xp", "rpg.skill_points", "rpg.unlocked_nodes" ->
                    TypedValue.Kind.INTEGER;
                default -> null;
            };
            case ADVANCEMENTS -> {
                if (key.equals("adv.done_count")) {
                    yield TypedValue.Kind.INTEGER;
                }
                yield indexedSuffixKind(key, "adv.title.", "name") == null
                        ? null
                        : TypedValue.Kind.CATALOG_TEXT;
            }
            case FISHING -> fishingKind(key);
            case COOKING -> switch (key) {
                case "cooking.dex_owned", "cooking.dex_total", "cooking.profile_xp",
                        "cooking.chef_rank", "cooking.three_star", "cooking.feast_guests" ->
                    TypedValue.Kind.INTEGER;
                default -> null;
            };
            case RAID -> switch (key) {
                case "raid.runs_started", "raid.extractions", "raid.deaths", "raid.boss_kills",
                        "raid.total_loot_coins", "raid.best_run_coins", "raid.fastest_clear_ms" ->
                    TypedValue.Kind.INTEGER;
                default -> null;
            };
            case HUNT -> switch (key) {
                case "hunt.residue_collected" -> TypedValue.Kind.INTEGER;
                case "hunt.detail" -> TypedValue.Kind.CATALOG_TEXT;
                default -> null;
            };
            case INVENTORY -> indexedKind(key, "inventory.", new String[][]{
                {"material", "CATALOG_TEXT"},
                {"amount", "INTEGER"}
            });
        };
    }

    private static TypedValue.Kind lifeQuestKind(String key) {
        if (key.startsWith("lifehistory.")) {
            // Recent-history keys: date / job / template / status catalog text only.
            // Projection to external sends is refused in filter(), not merely by category.
            return indexedKind(key, "lifehistory.", new String[][]{
                {"day_key", "CATALOG_TEXT"},
                {"job_name", "CATALOG_TEXT"},
                {"template_name", "CATALOG_TEXT"},
                {"status", "CATALOG_TEXT"}
            });
        }
        if (key.equals("lifequest.day_key")) {
            return TypedValue.Kind.CATALOG_TEXT;
        }
        if (key.equals("lifequest.whole_quarantined")) {
            return TypedValue.Kind.BOOLEAN;
        }
        return indexedKind(key, "lifequest.", new String[][]{
            {"job_name", "CATALOG_TEXT"},
            {"tier_name", "CATALOG_TEXT"},
            {"template_name", "CATALOG_TEXT"},
            {"status", "CATALOG_TEXT"},
            {"progress", "INTEGER"},
            {"goal", "INTEGER"},
            {"reward_minor", "INTEGER"},
            {"reward_xp", "INTEGER"}
        }, 2);
    }

    private static TypedValue.Kind combatKind(String key) {
        if (key.equals("combat.job_name") || key.equals("combathunter.name")) {
            return TypedValue.Kind.CATALOG_TEXT;
        }
        if (key.equals("combat.combat_xp") || key.equals("combat.life_xp")
                || key.equals("combat.job_sp") || key.equals("combat.combat_sp")
                || key.equals("combat.lifetime_sp") || key.equals("combat.unlocked_skills")
                || key.equals("combathunter.xp") || key.equals("combathunter.sp")) {
            return TypedValue.Kind.INTEGER;
        }
        return indexedKind(key, "combatjob.", new String[][]{
            {"name", "CATALOG_TEXT"},
            {"xp", "INTEGER"}
        });
    }

    private static TypedValue.Kind fishingKind(String key) {
        if (key.equals("fishing.dex_owned") || key.equals("fishing.dex_total")
                || key.equals("fishing.tournament_wins") || key.equals("fishing.best_size_x10")
                || key.equals("fishing.best_weight_x10")) {
            return TypedValue.Kind.INTEGER;
        }
        String prefix = "fishing.rarity.";
        if (!key.startsWith(prefix)) {
            return null;
        }
        String rest = key.substring(prefix.length());
        int dot = rest.indexOf('.');
        if (dot < 0 || !isIndexText(rest.substring(0, dot))) {
            return null;
        }
        String suffix = rest.substring(dot + 1);
        if (suffix.equals("name")) {
            return TypedValue.Kind.CATALOG_TEXT;
        }
        if (suffix.equals("count")) {
            return TypedValue.Kind.INTEGER;
        }
        return null;
    }

    private static TypedValue.Kind indexedKind(String key, String prefix, String[][] suffixKinds) {
        return indexedKind(key, prefix, suffixKinds, Integer.MAX_VALUE);
    }

    private static TypedValue.Kind indexedKind(
            String key, String prefix, String[][] suffixKinds, int maxIndex) {
        if (!key.startsWith(prefix)) {
            return null;
        }
        String rest = key.substring(prefix.length());
        int dot = rest.indexOf('.');
        if (dot < 0) {
            return null;
        }
        String indexText = rest.substring(0, dot);
        if (!isIndexText(indexText)) {
            return null;
        }
        int index;
        try {
            index = Integer.parseInt(indexText);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (index < 0 || index > maxIndex) {
            return null;
        }
        String suffix = rest.substring(dot + 1);
        for (String[] pair : suffixKinds) {
            if (pair[0].equals(suffix)) {
                return TypedValue.Kind.valueOf(pair[1]);
            }
        }
        return null;
    }

    private static String indexedSuffixKind(String key, String prefix, String suffix) {
        if (!key.startsWith(prefix)) {
            return null;
        }
        String rest = key.substring(prefix.length());
        return isIndexText(rest) && !rest.isEmpty() ? suffix : null;
    }

    private static boolean isIndexText(String text) {
        if (text == null || text.isEmpty() || text.length() > 9) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
