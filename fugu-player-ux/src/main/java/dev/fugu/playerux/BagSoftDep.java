package dev.fugu.playerux;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Softdepend on FuguBags. Only loaded when that plugin is enabled.
 *
 * <p>B-271 §8.5: escrow lock/unlock are confirmed boolean contracts. The bag ledger must report
 * itself writable ({@code BagQueryService.isLedgerWritable()}) before any bag stack is locked or
 * unlocked; an unavailable service, a degraded/blocked ledger or an unconfirmed result is always
 * {@code false} (fail-closed). When the service is present but no stack in the list is a bag, the
 * operation is vacuously successful — bags are not involved, so the bag ledger state does not
 * gate the death-escrow ledger.
 *
 * <p>Death-keep paths additionally use the result-typed entry added by Lane A (§8.2/§8.5):
 * {@code BagQueryService.deathKeepLinkVersion()} plus {@code tryLockEscrowForDeathKeep} /
 * {@code tryUnlockEscrowForDeathKeep} returning {@code BagQueryService.EscrowLinkResult}. The
 * public void-era {@code lockEscrow}/{@code unlockEscrow} contract is unchanged and is never
 * treated as success by the result-typed helpers here — an old service (link version 0) reports
 * {@link EscrowLinkResult#UNSUPPORTED}. Both ledger generations and the shared operation id are
 * passed through so stale-generation calls are distinguished from applied/not-applied outcomes.
 */
final class BagSoftDep {
    private BagSoftDep() {}

    /**
     * Package-local test seam: the escrow-relevant slice of the bag service, expressed without
     * exposing {@code dev.fugu.bags} types (fugu-player-ux has fugu-bags on compileOnly only, so
     * tests cannot reference {@code BagQueryService}). Production delegates to {@link #service()};
     * tests install a fake via {@link #setEscrowBridgeForTest(EscrowBridge)}.
     */
    /**
     * Local mirror of {@code dev.fugu.bags.BagQueryService.EscrowLinkResult} (B-271 §8.2). Test
     * fakes implement the bridge directly with this local type; the production adapter maps the
     * bag-side enum to these values.
     */
    enum EscrowLinkResult {
        /** The bag ledger applied the lock/unlock and durably confirmed it. */
        CONFIRMED,
        /** The bag ledger certainly did not apply the requested change. */
        NOT_APPLIED,
        /** The effect may or may not have happened; the parent operation must be held. */
        UNKNOWN,
        /** No result-typed death-keep entry (unconnected service or link version 0). */
        UNSUPPORTED,
        /** A ledger generation expected by the caller no longer matches. */
        STALE
    }

    /**
     * Aggregate result of a multi-bag link operation: the overall outcome plus the per-bag-stage
     * evidence (aligned with the bag stacks in call order) so a mid-sequence failure preserves
     * exactly which stages confirmed (§8.5). No stage is ever auto-retried or auto-unlocked.
     */
    record BagLinkOutcome(EscrowLinkResult result, List<EscrowLinkResult> perBagResults) {
        boolean confirmed() {
            return result == EscrowLinkResult.CONFIRMED;
        }
    }

    interface EscrowBridge {
        boolean isBag(ItemStack stack);

        UUID instanceId(ItemStack stack);

        void closeOpenView(UUID id);

        boolean lockEscrow(ItemStack stack);

        boolean unlockEscrow(ItemStack stack);

        /** Fail-closed default mirroring {@code BagQueryService.isLedgerWritable()} (default false). */
        default boolean isLedgerWritable() {
            return false;
        }

        /** Death-keep link capability version; 0 (default) means the old service without the entry. */
        default int deathKeepLinkVersion() {
            return 0;
        }

        /** Current bag load generation, or -1 when the connected service cannot report it. */
        default long bagLoadGeneration() {
            return -1L;
        }

        /** Result-typed death-keep lock; unsupported by default (old bridges stay fail-closed). */
        default EscrowLinkResult tryLockEscrowForDeathKeep(
                ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
            return EscrowLinkResult.UNSUPPORTED;
        }

        /** Result-typed death-keep unlock counterpart of {@link #tryLockEscrowForDeathKeep}. */
        default EscrowLinkResult tryUnlockEscrowForDeathKeep(
                ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
            return EscrowLinkResult.UNSUPPORTED;
        }
    }

    /** Test seam: when non-null, returned by {@link #escrowBridge()} instead of the production adapter. */
    private static volatile EscrowBridge escrowBridgeOverrideForTest;

    static void setEscrowBridgeForTest(EscrowBridge bridge) {
        escrowBridgeOverrideForTest = bridge;
    }

    /** Production adapter delegating to the live {@code BagQueryService} on every call. */
    private static final EscrowBridge PRODUCTION_BRIDGE =
            new EscrowBridge() {
                @Override
                public boolean isBag(ItemStack stack) {
                    var svc = service();
                    return svc != null && svc.isBag(stack);
                }

                @Override
                public UUID instanceId(ItemStack stack) {
                    var svc = service();
                    return svc == null ? null : svc.instanceId(stack);
                }

                @Override
                public void closeOpenView(UUID id) {
                    var svc = service();
                    if (svc != null) {
                        svc.closeOpenView(id);
                    }
                }

                @Override
                public boolean lockEscrow(ItemStack stack) {
                    var svc = service();
                    if (svc == null) {
                        return false;
                    }
                    // Lane A final signature: legacy BagQueryService.lockEscrow is void and is
                    // never confirmation. The boolean bridge therefore derives confirmation only
                    // from the typed entry, using the service's current bagLoadGeneration() as
                    // expectedBagLoadGeneration; UNSUPPORTED/UNKNOWN/STALE all fail closed.
                    return productionLinkCall(
                                    svc,
                                    "tryLockEscrowForDeathKeep",
                                    stack,
                                    null,
                                    productionBagLoadGeneration(svc),
                                    0L)
                            == EscrowLinkResult.CONFIRMED;
                }

                @Override
                public boolean unlockEscrow(ItemStack stack) {
                    var svc = service();
                    if (svc == null) {
                        return false;
                    }
                    // Typed-entry confirmation only; see lockEscrow above.
                    return productionLinkCall(
                                    svc,
                                    "tryUnlockEscrowForDeathKeep",
                                    stack,
                                    null,
                                    productionBagLoadGeneration(svc),
                                    0L)
                            == EscrowLinkResult.CONFIRMED;
                }

                @Override
                public boolean isLedgerWritable() {
                    var svc = service();
                    return svc != null && svc.isLedgerWritable();
                }

                @Override
                public int deathKeepLinkVersion() {
                    var svc = service();
                    return svc == null ? 0 : productionDeathKeepLinkVersion(svc);
                }

                @Override
                public long bagLoadGeneration() {
                    var svc = service();
                    return svc == null ? -1L : productionBagLoadGeneration(svc);
                }

                @Override
                public EscrowLinkResult tryLockEscrowForDeathKeep(
                        ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
                    var svc = service();
                    if (svc == null) {
                        return EscrowLinkResult.UNSUPPORTED;
                    }
                    return productionLinkCall(
                            svc,
                            "tryLockEscrowForDeathKeep",
                            stack,
                            sharedOpId,
                            expectedBagLoadGeneration,
                            peerGeneration);
                }

                @Override
                public EscrowLinkResult tryUnlockEscrowForDeathKeep(
                        ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
                    var svc = service();
                    if (svc == null) {
                        return EscrowLinkResult.UNSUPPORTED;
                    }
                    return productionLinkCall(
                            svc,
                            "tryUnlockEscrowForDeathKeep",
                            stack,
                            sharedOpId,
                            expectedBagLoadGeneration,
                            peerGeneration);
                }
            };

    // The result-typed death-keep entry is added to BagQueryService by Lane A (B-271 §8.2) while
    // this module compiles against fugu-bags as compileOnly and may run against an older service
    // jar. Reflective dispatch keeps both worlds correct: a missing/old entry reports
    // UNSUPPORTED (never success), a present entry's dev.fugu.bags.EscrowLinkResult is mapped by
    // name onto the local mirror type, and an invocation failure reports UNKNOWN because the
    // effect may already have been applied.
    private static int productionDeathKeepLinkVersion(dev.fugu.bags.BagQueryService svc) {
        try {
            Method method = dev.fugu.bags.BagQueryService.class.getMethod("deathKeepLinkVersion");
            Object value = method.invoke(svc);
            return value instanceof Number number ? number.intValue() : 0;
        } catch (NoSuchMethodException | LinkageError ignored) {
            return 0;
        } catch (InvocationTargetException | IllegalAccessException | RuntimeException ignored) {
            return 0;
        }
    }

    private static long productionBagLoadGeneration(dev.fugu.bags.BagQueryService svc) {
        try {
            Method method = dev.fugu.bags.BagQueryService.class.getMethod("bagLoadGeneration");
            Object value = method.invoke(svc);
            return value instanceof Number number ? number.longValue() : -1L;
        } catch (NoSuchMethodException | LinkageError ignored) {
            return -1L;
        } catch (InvocationTargetException | IllegalAccessException | RuntimeException ignored) {
            return -1L;
        }
    }

    private static EscrowLinkResult productionLinkCall(
            dev.fugu.bags.BagQueryService svc,
            String methodName,
            ItemStack stack,
            String sharedOpId,
            long expectedBagLoadGeneration,
            long peerGeneration) {
        if (productionDeathKeepLinkVersion(svc) < 1) {
            return EscrowLinkResult.UNSUPPORTED;
        }
        try {
            Method method =
                    dev.fugu.bags.BagQueryService.class.getMethod(
                            methodName, ItemStack.class, String.class, long.class, long.class);
            Object value =
                    method.invoke(svc, stack, sharedOpId, expectedBagLoadGeneration, peerGeneration);
            if (value == null) {
                return EscrowLinkResult.UNKNOWN;
            }
            return EscrowLinkResult.valueOf(value.toString());
        } catch (NoSuchMethodException | LinkageError ignored) {
            return EscrowLinkResult.UNSUPPORTED;
        } catch (InvocationTargetException | IllegalAccessException | RuntimeException ignored) {
            return EscrowLinkResult.UNKNOWN;
        }
    }

    private static EscrowBridge escrowBridge() {
        var override = escrowBridgeOverrideForTest;
        if (override != null) {
            return override;
        }
        return service() == null ? null : PRODUCTION_BRIDGE;
    }

    static boolean available() {
        if (escrowBridgeOverrideForTest != null) {
            return true;
        }
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguBags");
        return plugin != null && plugin.isEnabled();
    }

    /** True only when the bag service is connected and its ledger accepts confirmed writes. */
    static boolean isLedgerWritable() {
        var bridge = escrowBridge();
        if (bridge == null) {
            return false;
        }
        try {
            return bridge.isLedgerWritable();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * Whether the bag ledger can participate in an escrow operation touching {@code items}:
     * false when the service is not connected, or when any item is a bag and the ledger is not
     * writable; true (vacuous) when the service is present and no item is a bag.
     */
    static boolean ledgerWritableFor(List<ItemStack> items) {
        var bridge = escrowBridge();
        if (bridge == null) {
            return false;
        }
        try {
            if (!containsBag(bridge, items)) {
                return true;
            }
            return bridge.isLedgerWritable();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    static boolean isBag(ItemStack stack) {
        var bridge = escrowBridge();
        return bridge != null && bridge.isBag(stack);
    }

    static boolean containsBag(List<ItemStack> items) {
        return containsBag(escrowBridge(), items);
    }

    private static boolean containsBag(EscrowBridge bridge, List<ItemStack> items) {
        if (bridge == null || items == null) {
            return false;
        }
        for (ItemStack stack : items) {
            if (bridge.isBag(stack)) {
                return true;
            }
        }
        return false;
    }

    static void appendKeepPreview(ItemStack bag, List<Component> lore) {
        var svc = service();
        if (svc == null || bag == null || !svc.isBag(bag)) {
            return;
        }
        int used = svc.usedSlots(bag);
        int slots = svc.slotCount(bag);
        lore.add(Component.text(
                        "バッグ " + used + "/" + slots + " 種類 — 中身ごと袋単位",
                        NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        for (var line : svc.contentsPreview(bag, 6)) {
            if (line.translationKey() == null || line.translationKey().isBlank()) {
                lore.add(Component.text("…ほか " + line.count() + " 種類", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false));
                continue;
            }
            lore.add(Component.text("  ", NamedTextColor.DARK_GRAY)
                    .decoration(TextDecoration.ITALIC, false)
                    .append(Component.translatable(line.translationKey())
                            .color(NamedTextColor.WHITE)
                            .decoration(TextDecoration.ITALIC, false))
                    .append(Component.text(
                            " × " + formatCount(line.count()), NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false)));
        }
    }

    private static String formatCount(long count) {
        return String.format(java.util.Locale.US, "%,d", count);
    }

    /**
     * True when any stored bag prototype carries the {@code fugu_bosslife} namespace (B-251 P11).
     * Bag contents live outside the bag ItemStack, so the only contents enumeration exposed by
     * {@code BagQueryService} is {@code contentsValueMinor}, which invokes the callback once per
     * non-empty slot prototype; the callback records detection and prices everything at 0.
     */
    static boolean bagContainsBossResidue(ItemStack bag) {
        var svc = service();
        if (svc == null || bag == null || !svc.isBag(bag)) {
            return false;
        }
        java.util.concurrent.atomic.AtomicBoolean found =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        try {
            svc.contentsValueMinor(
                    bag,
                    prototype -> {
                        if (!found.get() && DeathKeepListener.isBossResidue(prototype)) {
                            found.set(true);
                        }
                        return 0L;
                    });
        } catch (RuntimeException | LinkageError ignored) {
            return found.get();
        }
        return found.get();
    }

    static long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit) {
        var svc = service();
        return svc == null ? 0L : svc.contentsValueMinor(bag, quoteUnit);
    }

    /**
     * Locks every bag stack in {@code items} for escrow. Returns true only when the service is
     * connected, the bag ledger is writable (when a bag is involved) and every bag lock was
     * confirmed by the bag ledger. Partial success returns false so the caller can hold the
     * operation as UNKNOWN instead of retrying automatically.
     */
    static boolean lockEscrow(List<ItemStack> items) {
        var bridge = escrowBridge();
        if (bridge == null || items == null) {
            return false;
        }
        try {
            boolean anyBag = containsBag(bridge, items);
            if (anyBag && !bridge.isLedgerWritable()) {
                return false;
            }
            boolean allConfirmed = true;
            for (ItemStack stack : items) {
                if (bridge.isBag(stack)) {
                    UUID id = bridge.instanceId(stack);
                    if (id != null) {
                        bridge.closeOpenView(id);
                    }
                    if (!bridge.lockEscrow(stack)) {
                        allConfirmed = false;
                    }
                }
            }
            return allConfirmed;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** Unlock counterpart of {@link #lockEscrow(List)}; same confirmed-boolean contract. */
    static boolean unlockEscrow(List<ItemStack> items) {
        var bridge = escrowBridge();
        if (bridge == null || items == null) {
            return false;
        }
        try {
            boolean anyBag = containsBag(bridge, items);
            if (anyBag && !bridge.isLedgerWritable()) {
                return false;
            }
            boolean allConfirmed = true;
            for (ItemStack stack : items) {
                if (bridge.isBag(stack) && !bridge.unlockEscrow(stack)) {
                    allConfirmed = false;
                }
            }
            return allConfirmed;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** Death-keep link version of the connected bridge; 0 when unconnected or unsupported. */
    static int deathKeepLinkVersion() {
        var bridge = escrowBridge();
        if (bridge == null) {
            return 0;
        }
        try {
            return bridge.deathKeepLinkVersion();
        } catch (RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    /**
     * Whether {@code items} may enter a death-keep operation that will need bag link results:
     * vacuously true when no stack is a bag; otherwise the service must be connected, expose the
     * result-typed entry (link version ≥ 1) and report its ledger writable.
     */
    static boolean deathKeepLinkReadyFor(List<ItemStack> items) {
        var bridge = escrowBridge();
        if (bridge == null || items == null) {
            return false;
        }
        try {
            if (!containsBag(bridge, items)) {
                return true;
            }
            return bridge.deathKeepLinkVersion() >= 1 && bridge.isLedgerWritable();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** Result-typed lock for every bag in {@code items} under the caller's shared operation. */
    static BagLinkOutcome lockEscrowForDeathKeep(
            List<ItemStack> items, String sharedOpId, long peerGeneration) {
        return linkEscrowForDeathKeep(items, sharedOpId, peerGeneration, true);
    }

    /** Result-typed unlock counterpart of {@link #lockEscrowForDeathKeep}. */
    static BagLinkOutcome unlockEscrowForDeathKeep(
            List<ItemStack> items, String sharedOpId, long peerGeneration) {
        return linkEscrowForDeathKeep(items, sharedOpId, peerGeneration, false);
    }

    private static BagLinkOutcome linkEscrowForDeathKeep(
            List<ItemStack> items, String sharedOpId, long peerGeneration, boolean lock) {
        var bridge = escrowBridge();
        if (bridge == null) {
            // Unconnected: the capability is absent, reported as UNSUPPORTED, never success.
            return new BagLinkOutcome(EscrowLinkResult.UNSUPPORTED, List.of());
        }
        if (items == null) {
            return new BagLinkOutcome(EscrowLinkResult.NOT_APPLIED, List.of());
        }
        List<EscrowLinkResult> perBag = new ArrayList<>();
        try {
            List<ItemStack> bags = new ArrayList<>();
            for (ItemStack stack : items) {
                if (bridge.isBag(stack)) {
                    bags.add(stack);
                }
            }
            if (bags.isEmpty()) {
                return new BagLinkOutcome(EscrowLinkResult.CONFIRMED, List.of());
            }
            if (bridge.deathKeepLinkVersion() < 1) {
                for (int i = 0; i < bags.size(); i++) {
                    perBag.add(EscrowLinkResult.UNSUPPORTED);
                }
                return new BagLinkOutcome(EscrowLinkResult.UNSUPPORTED, List.copyOf(perBag));
            }
            long expectedBagGeneration = bridge.bagLoadGeneration();
            for (ItemStack stack : bags) {
                EscrowLinkResult stage;
                try {
                    if (lock) {
                        UUID id = bridge.instanceId(stack);
                        if (id != null) {
                            bridge.closeOpenView(id);
                        }
                        stage =
                                bridge.tryLockEscrowForDeathKeep(
                                        stack, sharedOpId, expectedBagGeneration, peerGeneration);
                    } else {
                        stage =
                                bridge.tryUnlockEscrowForDeathKeep(
                                        stack, sharedOpId, expectedBagGeneration, peerGeneration);
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // The call may have been applied before failing: preserve as UNKNOWN.
                    stage = EscrowLinkResult.UNKNOWN;
                }
                perBag.add(stage == null ? EscrowLinkResult.UNKNOWN : stage);
            }
            return new BagLinkOutcome(aggregate(perBag), List.copyOf(perBag));
        } catch (RuntimeException | LinkageError ignored) {
            return new BagLinkOutcome(EscrowLinkResult.UNKNOWN, List.copyOf(perBag));
        }
    }

    /** UNKNOWN (may have applied) outranks STALE, then UNSUPPORTED, then NOT_APPLIED. */
    private static EscrowLinkResult aggregate(List<EscrowLinkResult> perBag) {
        if (perBag.contains(EscrowLinkResult.UNKNOWN)) {
            return EscrowLinkResult.UNKNOWN;
        }
        if (perBag.contains(EscrowLinkResult.STALE)) {
            return EscrowLinkResult.STALE;
        }
        if (perBag.contains(EscrowLinkResult.UNSUPPORTED)) {
            return EscrowLinkResult.UNSUPPORTED;
        }
        if (perBag.contains(EscrowLinkResult.NOT_APPLIED)) {
            return EscrowLinkResult.NOT_APPLIED;
        }
        return EscrowLinkResult.CONFIRMED;
    }

    private static dev.fugu.bags.BagQueryService service() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguBags");
            if (plugin == null || !plugin.isEnabled()) {
                return null;
            }
            return Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
