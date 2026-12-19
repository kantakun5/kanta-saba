package dev.fugu.qol.feature.concrete;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * Minimal isolated ports for Q-10/Q-11 (§3.1, §4.1). Every default implementation fails closed
 * ({@code UNKNOWN} / empty), so an unwired commander keeps the features inert instead of guessing.
 * The bag adapter reaches {@code dev.fugu.bags.BagQueryService} purely by reflection
 * ({@code Class.forName} + {@code ServicesManager}) and isolates any {@code LinkageError}.
 */
public final class ConcreteMixerPorts {

    public enum ProtectionVerdict {
        PROVEN_UNOWNED,
        OWNED,
        UNKNOWN
    }

    public enum GuardDecision {
        ALLOWED,
        DENIED,
        UNKNOWN
    }

    @FunctionalInterface
    public interface ProtectionPort {
        ProtectionVerdict queryBlock(UUID worldUuid, int x, int y, int z);

        default ProtectionVerdict queryEntity(UUID worldUuid, UUID entityUuid) {
            return ProtectionVerdict.UNKNOWN;
        }

        /** Fail-closed: query everything as UNKNOWN (feature never acts). */
        static ProtectionPort failClosed() {
            return (world, x, y, z) -> ProtectionVerdict.UNKNOWN;
        }
    }

    @FunctionalInterface
    public interface ActionGuardPort {
        GuardDecision evaluate(UUID playerUuid);

        static ActionGuardPort failClosed() {
            return player -> GuardDecision.UNKNOWN;
        }
    }

    /** Records an entity-interact input claim (E-01 same-tick double-fire prevention). */
    @FunctionalInterface
    public interface InputClaimPort {
        void claimEntityInteract(UUID playerUuid, long tick);

        InputClaimPort NOOP = (player, tick) -> {};
    }

    /**
     * Bag contents snapshot port. {@code snapshot} returns per-bag-instance counts of the given
     * result material, or {@link Optional#empty()} when the bag service is unavailable
     * (fail-closed: the caller must quarantine cancelled pickups).
     */
    @FunctionalInterface
    public interface BagContentsPort {
        Optional<Map<String, Long>> snapshotMaterialCounts(UUID playerUuid, String resultMaterialId);

        static BagContentsPort unavailable() {
            return (player, material) -> Optional.empty();
        }
    }

    /**
     * Reflection-isolated {@link BagContentsPort} over {@code dev.fugu.bags.BagQueryService}
     * ({@code contentsPreview(bag, Integer.MAX_VALUE)}, PDC {@code fugu:bag_instance}).
     * Preview lines expose {@code translationKey()} (or {@code result_material()} on newer builds);
     * both shapes are handled reflectively. A material matches when its translation key ends with
     * the material id (e.g. {@code block.minecraft.white_concrete}) or equals
     * {@code minecraft:<id>}.
     */
    public static final class ReflectiveBagContentsAdapter implements BagContentsPort {

        public static final String BAG_INSTANCE_PDC = "fugu:bag_instance";

        private volatile boolean resolved;
        private volatile Object service;
        private volatile Method contentsPreview;

        @Override
        public Optional<Map<String, Long>> snapshotMaterialCounts(UUID playerUuid, String resultMaterialId) {
            try {
                org.bukkit.entity.Player player = playerUuid == null ? null : Bukkit.getPlayer(playerUuid);
                if (player == null || !player.isOnline()) {
                    return Optional.empty();
                }
                Object svc = service();
                if (svc == null) {
                    return Optional.empty();
                }
                Map<String, Long> out = new LinkedHashMap<>();
                for (ItemStack stack : player.getInventory().getContents()) {
                    if (stack == null || stack.isEmpty()) {
                        continue;
                    }
                    String bagUuid = bagInstanceUuid(stack);
                    if (bagUuid == null) {
                        continue;
                    }
                    Object preview = contentsPreview.invoke(svc, stack, Integer.MAX_VALUE);
                    if (!(preview instanceof Iterable<?> lines)) {
                        return Optional.empty();
                    }
                    long total = 0;
                    for (Object line : lines) {
                        total += previewCount(line, resultMaterialId);
                    }
                    out.put(bagUuid, total);
                }
                // also scan the offhand slot explicitly (getContents does not include it on all builds)
                ItemStack off = player.getInventory().getItemInOffHand();
                if (off != null && !off.isEmpty()) {
                    String bagUuid = bagInstanceUuid(off);
                    if (bagUuid != null && !out.containsKey(bagUuid)) {
                        Object preview = contentsPreview.invoke(svc, off, Integer.MAX_VALUE);
                        if (preview instanceof Iterable<?> lines) {
                            long total = 0;
                            for (Object line : lines) {
                                total += previewCount(line, resultMaterialId);
                            }
                            out.put(bagUuid, total);
                        }
                    }
                }
                return Optional.of(out);
            } catch (Throwable ex) { // LinkageError isolation (softdepend may be absent)
                return Optional.empty();
            }
        }

        private Object service() {
            if (resolved) {
                return service;
            }
            synchronized (this) {
                if (resolved) {
                    return service;
                }
                try {
                    Class<?> type = Class.forName("dev.fugu.bags.BagQueryService");
                    Object svc = Bukkit.getServicesManager().load(type);
                    if (svc != null) {
                        contentsPreview = type.getMethod("contentsPreview", ItemStack.class, int.class);
                        service = svc;
                        resolved = true;
                    }
                    // Unresolved (softdepend not yet registered): do NOT cache the failure;
                    // resolved stays false so the next snapshot retries the lookup.
                } catch (Throwable ex) {
                    service = null;
                    contentsPreview = null;
                    resolved = false;
                }
                return service;
            }
        }

        static String bagInstanceUuid(ItemStack bag) {
            try {
                if (bag == null || !bag.hasItemMeta()) {
                    return null;
                }
                var key = org.bukkit.NamespacedKey.fromString(BAG_INSTANCE_PDC);
                if (key == null) {
                    return null;
                }
                Object v = bag.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
                return v instanceof String s && !s.isBlank() ? s.trim() : null;
            } catch (Throwable ex) {
                return null;
            }
        }

        static long previewCount(Object line, String resultMaterialId) {
            if (line == null || resultMaterialId == null) {
                return 0;
            }
            try {
                String key =
                        invokeString(line, "translationKey")
                                .orElseGet(
                                        () ->
                                                invokeString(line, "result_material")
                                                        .orElseGet(() -> invokeString(line, "material").orElse("")));
                if (key == null || key.isBlank()) {
                    return 0;
                }
                String bare = key.trim();
                int colon = bare.lastIndexOf(':');
                if (colon >= 0) {
                    bare = bare.substring(colon + 1);
                }
                String want = ConcretePowder.bareMaterial(resultMaterialId);
                if (!bare.equalsIgnoreCase(want)) {
                    return 0;
                }
                Object count = invoke(line, "count");
                if (count instanceof Number n) {
                    return n.longValue();
                }
                Object amount = invoke(line, "amount");
                return amount instanceof Number n ? n.longValue() : 0;
            } catch (Throwable ex) {
                return 0;
            }
        }

        private static Optional<String> invokeString(Object target, String method) {
            Object v = invoke(target, method);
            if (v instanceof String s) {
                return Optional.of(s);
            }
            if (v != null) {
                // e.g. a Material-like value: fall back to its translation key / name
                Optional<String> tk = invokeString(v, "translationKey");
                if (tk.isPresent()) {
                    return tk;
                }
                try {
                    return Optional.of(v.toString());
                } catch (Throwable ex) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        }

        private static Object invoke(Object target, String method) {
            try {
                Method m = target.getClass().getMethod(method);
                return m.invoke(target);
            } catch (Throwable ex) {
                return null;
            }
        }
    }

    /** Default fail-closed bundle used until the commander wires real SPI bridges. */
    public record Ports(
            ProtectionPort protection, ActionGuardPort actionGuard, InputClaimPort inputClaim, BagContentsPort bags) {
        public Ports {
            Objects.requireNonNull(protection, "protection");
            Objects.requireNonNull(actionGuard, "actionGuard");
            Objects.requireNonNull(inputClaim, "inputClaim");
            Objects.requireNonNull(bags, "bags");
        }

        public static Ports failClosed() {
            return new Ports(
                    ProtectionPort.failClosed(),
                    ActionGuardPort.failClosed(),
                    InputClaimPort.NOOP,
                    BagContentsPort.unavailable());
        }

        public static Ports withBags(BagContentsPort bags) {
            return new Ports(
                    ProtectionPort.failClosed(),
                    ActionGuardPort.failClosed(),
                    InputClaimPort.NOOP,
                    bags == null ? BagContentsPort.unavailable() : bags);
        }
    }

    /** Snapshot helper: carried bag instances are enumerated from a player's stacks (pure-ish). */
    public static List<String> carriedBagUuids(List<ItemStack> stacks) {
        List<String> out = new ArrayList<>();
        if (stacks != null) {
            for (ItemStack s : stacks) {
                String uuid = ReflectiveBagContentsAdapter.bagInstanceUuid(s);
                if (uuid != null && !out.contains(uuid)) {
                    out.add(uuid);
                }
            }
        }
        return List.copyOf(out);
    }
}
