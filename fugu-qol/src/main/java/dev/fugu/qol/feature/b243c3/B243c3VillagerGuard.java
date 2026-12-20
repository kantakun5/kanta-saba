package dev.fugu.qol.feature.b243c3;

import dev.fugu.qol.feature.light.DirectEntityProtection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/**
 * VillagerInABukkit guard: 100% fail-closed protection of Fugu 3D traders / custom NPCs
 * (OP included), protected-area pickup/place blocking, and the sneak-required rule
 * (non-sneaking pickup is cancelled silently so the vanilla villager trade GUI still opens).
 */
public final class B243c3VillagerGuard {

    public static final String MSG_CUSTOM_PROTECTED = "§cこの村人・商人はバケツで捕獲できません。";
    public static final String MSG_PROTECTED_AREA = "§c保護領域内では村人を捕獲できません。";
    public static final String MSG_PROTECTED_PLACE = "§c保護領域内では村人を放出できません。";

    private static final Set<String> PROTECTED_PDC_NAMESPACES =
            Set.of("mythicmobs", "bettermodel", "citizens", "fancynpcs", "znpcs");
    private static final Set<String> PROTECTED_PDC_KEYS = Set.of("trader_id", "npc_id", "shop_id");

    private final B243c3ProtectionLookup lookup;

    public B243c3VillagerGuard(B243c3ProtectionLookup lookup) {
        this.lookup = lookup == null ? new B243c3ProtectionLookup() : lookup;
    }

    /** Pure snapshot of one entity's custom-NPC signals (built live by {@link #signalsOf}). */
    public record Signals(
            boolean entityNull,
            boolean directlyProtected,
            boolean hasAi,
            boolean aiReadFailed,
            Set<String> pdcNamespaces,
            Set<String> pdcKeys,
            Set<String> scoreboardTags,
            boolean unknown) {
        public Signals {
            pdcNamespaces = pdcNamespaces == null ? Set.of() : Set.copyOf(pdcNamespaces);
            pdcKeys = pdcKeys == null ? Set.of() : Set.copyOf(pdcKeys);
            scoreboardTags = scoreboardTags == null ? Set.of() : Set.copyOf(scoreboardTags);
        }

        /** A plain vanilla villager/zombie-villager with no custom markers. */
        public static Signals plain() {
            return new Signals(false, false, true, false, Set.of(), Set.of(), Set.of(), false);
        }
    }

    /** Pickup verdict: cancel flag plus the (nullable) message shown to the player. */
    public record PickupDecision(boolean cancel, String message) {}

    // ---- pure predicates (unit-test seams) ----

    /** Namespace rule: {@code fugu*} prefixes and the known custom-NPC plugin namespaces. */
    public static boolean isProtectedPdcNamespace(String namespace) {
        if (namespace == null) {
            return false;
        }
        String normalized = namespace.strip().toLowerCase(Locale.ROOT);
        return normalized.startsWith("fugu") || PROTECTED_PDC_NAMESPACES.contains(normalized);
    }

    /** Key rule: {@code trader_id} / {@code npc_id} / {@code shop_id} in any namespace. */
    public static boolean isProtectedPdcKey(String key) {
        if (key == null) {
            return false;
        }
        return PROTECTED_PDC_KEYS.contains(key.strip().toLowerCase(Locale.ROOT));
    }

    /** Tag rule: {@code fugu*} prefix, or exactly {@code trader} / {@code npc} (any case). */
    public static boolean isProtectedScoreboardTag(String tag) {
        if (tag == null) {
            return false;
        }
        String normalized = tag.strip().toLowerCase(Locale.ROOT);
        return normalized.startsWith("fugu") || normalized.equals("trader") || normalized.equals("npc");
    }

    /**
     * Custom-NPC predicate. Any unreadable signal ({@code unknown} / {@code aiReadFailed}) is
     * fail-closed protected. Note {@code levelledmobs:*}, {@code jobs:*} and
     * {@code villagerinabucket:*} PDCs are deliberately NOT protected namespaces: natural
     * zombie villagers can carry them.
     */
    public static boolean isCustomProtected(Signals signals) {
        if (signals == null || signals.entityNull() || signals.unknown() || signals.aiReadFailed()) {
            return true;
        }
        if (signals.directlyProtected() || !signals.hasAi()) {
            return true;
        }
        for (String namespace : signals.pdcNamespaces()) {
            if (isProtectedPdcNamespace(namespace)) {
                return true;
            }
        }
        for (String key : signals.pdcKeys()) {
            if (isProtectedPdcKey(key)) {
                return true;
            }
        }
        for (String tag : signals.scoreboardTags()) {
            if (isProtectedScoreboardTag(tag)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Pickup rule order: (1) custom NPC (message only while sneaking), (2) protected area
     * (message only while sneaking), (3) sneak required (silent cancel otherwise, preserving
     * the vanilla trade GUI for non-sneaking right-clicks).
     */
    public static PickupDecision decidePickup(Signals signals, boolean sneaking, boolean protectedAreaBlocked) {
        if (isCustomProtected(signals)) {
            return new PickupDecision(true, sneaking ? MSG_CUSTOM_PROTECTED : null);
        }
        if (protectedAreaBlocked) {
            return new PickupDecision(true, sneaking ? MSG_PROTECTED_AREA : null);
        }
        if (!sneaking) {
            return new PickupDecision(true, null);
        }
        return new PickupDecision(false, null);
    }

    // ---- live signal reading (every failure fails closed) ----

    static Signals signalsOf(Entity entity) {
        if (entity == null) {
            return new Signals(true, false, true, false, Set.of(), Set.of(), Set.of(), false);
        }
        boolean unknown = false;
        boolean directlyProtected = false;
        try {
            directlyProtected = DirectEntityProtection.isDirectlyProtected(entity);
        } catch (RuntimeException | LinkageError ex) {
            unknown = true;
            directlyProtected = true;
        }
        boolean hasAi = true;
        boolean aiReadFailed = false;
        if (entity instanceof LivingEntity living) {
            try {
                hasAi = living.hasAI();
            } catch (RuntimeException ex) {
                aiReadFailed = true;
            }
        }
        Set<String> namespaces = new LinkedHashSet<>();
        Set<String> keys = new LinkedHashSet<>();
        try {
            for (NamespacedKey key : entity.getPersistentDataContainer().getKeys()) {
                if (key == null) {
                    continue;
                }
                namespaces.add(key.getNamespace().toLowerCase(Locale.ROOT));
                keys.add(key.getKey().toLowerCase(Locale.ROOT));
            }
        } catch (RuntimeException | LinkageError ex) {
            unknown = true;
        }
        Set<String> tags = new LinkedHashSet<>();
        try {
            for (String tag : entity.getScoreboardTags()) {
                if (tag != null) {
                    tags.add(tag.toLowerCase(Locale.ROOT));
                }
            }
        } catch (RuntimeException ex) {
            unknown = true;
        }
        return new Signals(false, directlyProtected, hasAi, aiReadFailed, namespaces, keys, tags, unknown);
    }

    private boolean isVillagerAreaBlocked(Location entityLocation, Location playerLocation, Player player) {
        if (entityLocation != null && lookup.isAreaBlocked(entityLocation, player, false)) {
            return true;
        }
        return playerLocation != null && lookup.isAreaBlocked(playerLocation, player, false);
    }

    private static void sendSafely(Player player, String message) {
        if (player == null || message == null) {
            return;
        }
        try {
            player.sendMessage(message);
        } catch (RuntimeException ignored) {
            // Messaging must never break the guard decision.
        }
    }

    private static boolean isSneakingSafely(Player player) {
        try {
            return player != null && player.isSneaking();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ---- dynamic event handlers (invoked reflectively via B243c3DynamicEventAdapter) ----

    /** {@code PreVillagerPickupEvent}: custom NPC / protected area / sneak-required rules. */
    public void handlePickup(Object event) {
        Entity entity = B243c3DynamicEventAdapter.invokeEntityGetter(event, "getEntity");
        Player player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "getPlayer");
        Location location = B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
        if (location == null && entity != null) {
            try {
                location = entity.getLocation();
            } catch (RuntimeException ignored) {
                location = null;
            }
        }
        Signals signals = signalsOf(entity);
        boolean sneaking = isSneakingSafely(player);
        boolean protectedBlocked = false;
        if (!isCustomProtected(signals)) {
            Location playerLocation = player == null ? null : B243c3ProtectionLookup.safeLocation(player);
            protectedBlocked = isVillagerAreaBlocked(location, playerLocation, player);
        }
        PickupDecision decision = decidePickup(signals, sneaking, protectedBlocked);
        if (decision.cancel()) {
            B243c3DynamicEventAdapter.tryCancel(event);
            sendSafely(player, decision.message());
        }
    }

    /** {@code PreVillagerDispenserPickupEvent}: dispensers never auto-capture (defense in depth). */
    public void handleDispenserPickup(Object event) {
        B243c3DynamicEventAdapter.tryCancel(event);
    }

    /** {@code PreVillagerPlaceEvent}: protected-area release blocking (OP included). */
    public void handlePlace(Object event) {
        Player player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "getPlayer");
        Location location = B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
        if (lookup.isAreaBlocked(location, player, false)) {
            B243c3DynamicEventAdapter.tryCancel(event);
            sendSafely(player, MSG_PROTECTED_PLACE);
        }
    }

    /** {@code PreVillagerDispenserPlaceEvent}: protected-area release blocking (no player). */
    public void handleDispenserPlace(Object event) {
        Location location = B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
        if (lookup.isAreaBlocked(location, null, false)) {
            B243c3DynamicEventAdapter.tryCancel(event);
        }
    }
}
