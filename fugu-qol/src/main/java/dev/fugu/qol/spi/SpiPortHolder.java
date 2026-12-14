package dev.fugu.qol.spi;

import dev.fugu.qol.feature.concrete.ConcreteMixerPorts;
import dev.fugu.qol.feature.creeper.CreeperPorts;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.light.LightQolPorts;
import dev.fugu.qol.feature.loader.LoaderProtectionPort;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/**
 * Dynamic, Profile-S-safe holder for the SPI port bundles (B-243a section 1.6).
 *
 * <p>This class deliberately references <b>no</b> {@code dev.fugu.api.qol.*} /
 * {@code dev.fugu.core.*} / {@code dev.fugu.bags.*} type: it is constructed by
 * {@code FuguQolPlugin} in every profile (including Profile S, where {@code FuguCore} and the
 * QoL SPI classes are absent) and only ever holds {@code fugu-qol} port bundles produced by the
 * lazy {@link CoreSpiBridge} inside {@link QolSpiInstaller}. Every port handed to a feature is
 * a delegating view over the currently installed bundle, so a Stage B install (or uninstall)
 * takes effect without re-registering any listener.
 *
 * <p>Without an installed bundle the holder is fail-closed ({@code UNKNOWN} / excluded /
 * {@code UNPAID_CORE_INACTIVE}), except in the proven standalone mode
 * ({@link #setStandaloneVanilla(boolean)} driven by {@code QolStandaloneGuard}): there the
 * vacuous-truth vanilla retreat applies (guard {@code ALLOWED}, protection
 * {@code PROVEN_UNOWNED}, respawn {@code ALLOWED}, retaliation {@code NO}, combat exclusion
 * {@code false}, and vanilla {@code Damageable} / thorns inspection for Q-01/Q-05), while the
 * dragon port stays fail-closed.
 */
public final class SpiPortHolder {

    /** Installed SPI bundle (all {@code fugu-qol} port types; nulls collapse to fail-closed). */
    public record Bundle(
            LightQolPorts.Ports light,
            ConcreteMixerPorts.Ports concrete,
            CreeperPorts.Ports creeper,
            LoaderProtectionPort loaderProtection,
            DragonCorePort dragonCore,
            Supplier<List<String>> spiMatrix,
            Supplier<String> mendingFragment,
            LongSupplier spiGeneration,
            Consumer<UUID> clearPlayerClaims) {
        public Bundle {
            light = light == null ? LightQolPorts.Ports.FAIL_CLOSED : light;
            concrete = concrete == null ? ConcreteMixerPorts.Ports.failClosed() : concrete;
            creeper = creeper == null ? CreeperPorts.Ports.failClosed() : creeper;
            loaderProtection = loaderProtection == null ? LoaderProtectionPort.failClosed() : loaderProtection;
            dragonCore = dragonCore == null ? DragonCorePort.failClosed() : dragonCore;
            spiMatrix = spiMatrix == null ? List::of : spiMatrix;
            mendingFragment = mendingFragment == null ? () -> "" : mendingFragment;
            spiGeneration = spiGeneration == null ? () -> -1L : spiGeneration;
            clearPlayerClaims = clearPlayerClaims == null ? ignored -> {} : clearPlayerClaims;
        }
    }

    private final ConcreteMixerPorts.BagContentsPort bags;
    private final DragonCorePort dragonDelegate;
    private final LoaderProtectionPort loaderProtectionDelegate;

    private volatile Bundle installed;
    private volatile Object bridgeRef;
    private volatile Runnable ownUnregisterAction;
    private volatile boolean standaloneVanilla;
    /** Stage B loader-index priming completed in this JVM (survives reinstall; propagated to new bridges). */
    private volatile boolean ownSpiPrimed;

    public SpiPortHolder(ConcreteMixerPorts.BagContentsPort bags) {
        this.bags = bags == null ? ConcreteMixerPorts.BagContentsPort.unavailable() : bags;
        this.dragonDelegate = new DragonCorePort() {
            @Override
            public ControlStatus status() {
                Bundle current = installed;
                if (current == null) {
                    return ControlStatus.inactive("CORE_UNAVAILABLE");
                }
                try {
                    ControlStatus status = current.dragonCore().status();
                    return status == null ? ControlStatus.inactive("CORE_UNAVAILABLE") : status;
                } catch (Throwable ex) {
                    return ControlStatus.inactive("CORE_UNAVAILABLE");
                }
            }

            @Override
            public CompletableFuture<PostingResponse> postSourceRewardAsync(PostingRequest request) {
                Bundle current = installed;
                if (current == null) {
                    return CompletableFuture.failedFuture(
                            new IllegalStateException("FuguCore DragonCorePort is not installed (fail-closed)"));
                }
                try {
                    CompletableFuture<PostingResponse> future = current.dragonCore().postSourceRewardAsync(request);
                    if (future == null) {
                        return CompletableFuture.failedFuture(new IllegalStateException("core returned null future"));
                    }
                    return future;
                } catch (Throwable ex) {
                    return CompletableFuture.failedFuture(ex);
                }
            }
        };
        this.loaderProtectionDelegate = new LoaderProtectionPort() {
            @Override
            public Verdict queryBlock(UUID worldUuid, int blockX, int blockY, int blockZ) {
                Bundle current = installed;
                if (current != null) {
                    try {
                        Verdict verdict = current.loaderProtection().queryBlock(worldUuid, blockX, blockY, blockZ);
                        return verdict == null ? Verdict.DENIED_OR_UNKNOWN : verdict;
                    } catch (Throwable ex) {
                        return Verdict.DENIED_OR_UNKNOWN;
                    }
                }
                return standaloneVanilla && worldUuid != null
                        ? Verdict.PROVEN_UNOWNED
                        : Verdict.DENIED_OR_UNKNOWN;
            }
        };
    }

    // ---- install / uninstall (called only from the lazy installer) ----

    public void install(Bundle bundle, Object bridgeRef) {
        install(bundle, bridgeRef, null);
    }

    /**
     * Installs a bundle after unregistering the previously installed own SPI (if any), so a
     * re-install can never leave a stale own registration behind. {@code ownUnregisterAction}
     * (installed by the lazy installer, never an SPI type here) is also run by
     * {@link #clearInstalled()} before the bundle is dropped.
     */
    public void install(Bundle bundle, Object bridgeRef, Runnable ownUnregisterAction) {
        runOwnUnregisterQuietly();
        this.installed = bundle;
        this.bridgeRef = bridgeRef;
        this.ownUnregisterAction = ownUnregisterAction;
        this.standaloneVanilla = false;
    }

    /** Unregisters the installed own SPI first (if an action is held), then drops the bundle. */
    public void clearInstalled() {
        runOwnUnregisterQuietly();
        this.installed = null;
        this.bridgeRef = null;
        this.ownUnregisterAction = null;
        // ownSpiPrimed intentionally survives: the loader index stays primed for this JVM.
    }

    private void runOwnUnregisterQuietly() {
        Runnable action = ownUnregisterAction;
        if (action == null) {
            return;
        }
        try {
            action.run();
        } catch (Throwable ignored) {
            // Unregister is best-effort; clearing continues fail-closed.
        }
    }

    /** Records that Stage B loader-index priming completed (propagated to later bridges). */
    public void markOwnSpiPrimed() {
        this.ownSpiPrimed = true;
    }

    public boolean isOwnSpiPrimed() {
        return ownSpiPrimed;
    }

    public boolean isInstalled() {
        return installed != null;
    }

    /** Opaque lazy-adapter reference (the installer casts it back; never an SPI type). */
    public Object bridgeRef() {
        return bridgeRef;
    }

    public void setStandaloneVanilla(boolean standaloneVanilla) {
        this.standaloneVanilla = standaloneVanilla;
    }

    public boolean standaloneVanilla() {
        return standaloneVanilla;
    }

    /** {@code InteractInputClaimService.shared().clearPlayer} delegation (PlayerQuit); no-op in Profile S. */
    public void clearPlayerClaims(UUID playerId) {
        if (playerId == null) {
            return;
        }
        Bundle current = installed;
        if (current == null) {
            return;
        }
        try {
            current.clearPlayerClaims().accept(playerId);
        } catch (Throwable ignored) {
            // Claim cleanup is best-effort; stale claims expire by tick retention anyway.
        }
    }

    /** Current {@code spi_matrix} entries (empty when no bridge is installed: Profile S = 0 records). */
    public List<String> spiMatrixEntries() {
        Bundle current = installed;
        if (current == null) {
            return List.of();
        }
        try {
            List<String> entries = current.spiMatrix().get();
            if (entries == null || entries.isEmpty()) {
                return List.of();
            }
            return entries.stream().filter(Objects::nonNull).toList();
        } catch (Throwable ex) {
            return List.of();
        }
    }

    /** {@code ,\"mending_...\":...} JSON fragment for {@code /qol diag metrics} (empty in Profile S). */
    public String mendingFragment() {
        Bundle current = installed;
        if (current == null) {
            return "";
        }
        try {
            String fragment = current.mendingFragment().get();
            return fragment == null ? "" : fragment;
        } catch (Throwable ex) {
            return "";
        }
    }

    /** SPI directory generation: installed bridge version, else 0 (standalone/fail-closed default). */
    public long spiGeneration() {
        Bundle current = installed;
        if (current == null) {
            return 0L;
        }
        try {
            return current.spiGeneration().getAsLong();
        } catch (Throwable ex) {
            return LightQolPorts.Ports.SPI_GENERATION_UNKNOWN;
        }
    }

    // ---- dynamic delegating ports handed to the features at wiring time ----

    public LightQolPorts.Ports lightPorts() {
        return new LightQolPorts.Ports(
                playerId -> {
                    Bundle current = installed;
                    if (current != null) {
                        return current.light().guard().inspect(playerId);
                    }
                    return standaloneVanilla
                            ? LightQolPorts.GuardVerdict.ALLOWED
                            : LightQolPorts.GuardVerdict.UNKNOWN;
                },
                new LightQolPorts.ProtectedBlockPort() {
                    @Override
                    public LightQolPorts.ProtectionVerdict queryBlock(UUID worldId, int x, int y, int z) {
                        Bundle current = installed;
                        if (current != null) {
                            return current.light().protection().queryBlock(worldId, x, y, z);
                        }
                        return standaloneVanilla && worldId != null
                                ? LightQolPorts.ProtectionVerdict.PROVEN_UNOWNED
                                : LightQolPorts.ProtectionVerdict.UNKNOWN;
                    }

                    @Override
                    public LightQolPorts.ProtectionVerdict queryEntity(UUID entityId, String entityTypeName) {
                        Bundle current = installed;
                        if (current != null) {
                            return current.light().protection().queryEntity(entityId, entityTypeName);
                        }
                        return standaloneVanilla && entityId != null
                                ? LightQolPorts.ProtectionVerdict.PROVEN_UNOWNED
                                : LightQolPorts.ProtectionVerdict.UNKNOWN;
                    }
                },
                new LightQolPorts.DurabilityPort() {
                    @Override
                    public Inspection inspectPlayerSlot(UUID playerId, int invSlot) {
                        Bundle current = installed;
                        if (current != null) {
                            return current.light().durability().inspectPlayerSlot(playerId, invSlot);
                        }
                        return standaloneVanilla
                                ? vanillaInspectPlayerSlot(playerId, invSlot)
                                : Inspection.unknown();
                    }

                    @Override
                    public Reach inspectMeleeDerivedReach(UUID playerId) {
                        Bundle current = installed;
                        if (current != null) {
                            return current.light().durability().inspectMeleeDerivedReach(playerId);
                        }
                        if (!standaloneVanilla) {
                            return Reach.unknown();
                        }
                        // Profile S: vanilla sweep / mace-smash only (the feature adds both
                        // boxes itself); Bridge-derived radii are zero by definition.
                        return onlinePlayer(playerId) == null ? Reach.unknown() : Reach.ok(0.0, 0.0);
                    }

                    @Override
                    public LightQolPorts.TriState hasThornsReflection(UUID playerId) {
                        Bundle current = installed;
                        if (current != null) {
                            return current.light().durability().hasThornsReflection(playerId);
                        }
                        return standaloneVanilla
                                ? vanillaHasThorns(playerId)
                                : LightQolPorts.TriState.UNKNOWN;
                    }
                },
                playerId -> {
                    Bundle current = installed;
                    if (current != null) {
                        return current.light().combatExclusion().isPrimaryAttackExcluded(playerId);
                    }
                    return !standaloneVanilla; // fail-closed excluded unless proven standalone
                },
                playerId -> {
                    Bundle current = installed;
                    if (current != null) {
                        return current.light().respawn().inspectRespawnAllowed(playerId);
                    }
                    return standaloneVanilla
                            ? LightQolPorts.GuardVerdict.ALLOWED
                            : LightQolPorts.GuardVerdict.UNKNOWN;
                },
                entityId -> {
                    Bundle current = installed;
                    if (current != null) {
                        return current.light().retaliation().inspectDamageRetaliation(entityId);
                    }
                    return standaloneVanilla ? LightQolPorts.TriState.NO : LightQolPorts.TriState.UNKNOWN;
                },
                this::spiGeneration);
    }

    public ConcreteMixerPorts.Ports concretePorts() {
        return new ConcreteMixerPorts.Ports(
                new ConcreteMixerPorts.ProtectionPort() {
                    @Override
                    public ConcreteMixerPorts.ProtectionVerdict queryBlock(UUID worldUuid, int x, int y, int z) {
                        Bundle current = installed;
                        if (current != null) {
                            try {
                                ConcreteMixerPorts.ProtectionVerdict verdict =
                                        current.concrete().protection().queryBlock(worldUuid, x, y, z);
                                return verdict == null
                                        ? ConcreteMixerPorts.ProtectionVerdict.UNKNOWN
                                        : verdict;
                            } catch (Throwable ex) {
                                return ConcreteMixerPorts.ProtectionVerdict.UNKNOWN;
                            }
                        }
                        return standaloneVanilla && worldUuid != null
                                ? ConcreteMixerPorts.ProtectionVerdict.PROVEN_UNOWNED
                                : ConcreteMixerPorts.ProtectionVerdict.UNKNOWN;
                    }

                    @Override
                    public ConcreteMixerPorts.ProtectionVerdict queryEntity(UUID worldUuid, UUID entityUuid) {
                        Bundle current = installed;
                        if (current != null) {
                            try {
                                ConcreteMixerPorts.ProtectionVerdict verdict =
                                        current.concrete().protection().queryEntity(worldUuid, entityUuid);
                                return verdict == null
                                        ? ConcreteMixerPorts.ProtectionVerdict.UNKNOWN
                                        : verdict;
                            } catch (Throwable ex) {
                                return ConcreteMixerPorts.ProtectionVerdict.UNKNOWN;
                            }
                        }
                        return standaloneVanilla && worldUuid != null && entityUuid != null
                                ? ConcreteMixerPorts.ProtectionVerdict.PROVEN_UNOWNED
                                : ConcreteMixerPorts.ProtectionVerdict.UNKNOWN;
                    }
                },
                playerUuid -> {
                    Bundle current = installed;
                    if (current != null) {
                        try {
                            ConcreteMixerPorts.GuardDecision decision =
                                    current.concrete().actionGuard().evaluate(playerUuid);
                            return decision == null ? ConcreteMixerPorts.GuardDecision.UNKNOWN : decision;
                        } catch (Throwable ex) {
                            return ConcreteMixerPorts.GuardDecision.UNKNOWN;
                        }
                    }
                    return standaloneVanilla
                            ? ConcreteMixerPorts.GuardDecision.ALLOWED
                            : ConcreteMixerPorts.GuardDecision.UNKNOWN;
                },
                (playerUuid, tick) -> {
                    Bundle current = installed;
                    if (current != null) {
                        current.concrete().inputClaim().claimEntityInteract(playerUuid, tick);
                    }
                },
                bags);
    }

    public CreeperPorts.Ports creeperPorts() {
        return new CreeperPorts.Ports(
                new CreeperPorts.ProtectionPort() {
                    @Override
                    public CreeperPorts.ProtectionVerdict queryBlock(UUID worldUuid, int x, int y, int z) {
                        Bundle current = installed;
                        if (current != null) {
                            try {
                                CreeperPorts.ProtectionVerdict verdict =
                                        current.creeper().protection().queryBlock(worldUuid, x, y, z);
                                return verdict == null ? CreeperPorts.ProtectionVerdict.UNKNOWN : verdict;
                            } catch (Throwable ex) {
                                return CreeperPorts.ProtectionVerdict.UNKNOWN;
                            }
                        }
                        return standaloneVanilla && worldUuid != null
                                ? CreeperPorts.ProtectionVerdict.PROVEN_UNOWNED
                                : CreeperPorts.ProtectionVerdict.UNKNOWN;
                    }

                    @Override
                    public CreeperPorts.ProtectionVerdict queryEntity(UUID worldUuid, UUID entityUuid) {
                        Bundle current = installed;
                        if (current != null) {
                            try {
                                CreeperPorts.ProtectionVerdict verdict =
                                        current.creeper().protection().queryEntity(worldUuid, entityUuid);
                                return verdict == null ? CreeperPorts.ProtectionVerdict.UNKNOWN : verdict;
                            } catch (Throwable ex) {
                                return CreeperPorts.ProtectionVerdict.UNKNOWN;
                            }
                        }
                        return standaloneVanilla && worldUuid != null && entityUuid != null
                                ? CreeperPorts.ProtectionVerdict.PROVEN_UNOWNED
                                : CreeperPorts.ProtectionVerdict.UNKNOWN;
                    }
                },
                VanillaWorldChecker.port(),
                VanillaWorldChecker.conflictPort());
    }

    public LoaderProtectionPort loaderProtectionPort() {
        return loaderProtectionDelegate;
    }

    public DragonCorePort dragonCorePort() {
        return dragonDelegate;
    }

    // ---- Profile S vanilla retreat (Q-01 / Q-05) ----

    private static Player onlinePlayer(UUID playerId) {
        try {
            if (playerId == null) {
                return null;
            }
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() ? player : null;
        } catch (Throwable ex) {
            return null;
        }
    }

    static LightQolPorts.DurabilityPort.Inspection vanillaInspectPlayerSlot(UUID playerId, int invSlot) {
        try {
            Player player = onlinePlayer(playerId);
            if (player == null) {
                return LightQolPorts.DurabilityPort.Inspection.unknown();
            }
            ItemStack stack = player.getInventory().getItem(invSlot);
            if (stack == null || stack.getType() == Material.AIR || stack.getItemMeta() == null) {
                return LightQolPorts.DurabilityPort.Inspection.unknown();
            }
            if (!(stack.getItemMeta() instanceof Damageable damageable)) {
                return LightQolPorts.DurabilityPort.Inspection.unknown();
            }
            int max = damageable.hasMaxDamage() ? damageable.getMaxDamage() : stack.getType().getMaxDurability();
            int damage = damageable.getDamage();
            if (max <= 0 || damage < 0 || damage > max) {
                return LightQolPorts.DurabilityPort.Inspection.unknown();
            }
            return LightQolPorts.DurabilityPort.Inspection.ok(1.0 - (double) damage / (double) max);
        } catch (Throwable ex) {
            return LightQolPorts.DurabilityPort.Inspection.unknown();
        }
    }

    static LightQolPorts.TriState vanillaHasThorns(UUID playerId) {
        try {
            Player player = onlinePlayer(playerId);
            if (player == null) {
                return LightQolPorts.TriState.UNKNOWN;
            }
            var equipment = player.getEquipment();
            if (equipment == null) {
                return LightQolPorts.TriState.UNKNOWN;
            }
            if (hasThornsLevel(equipment.getArmorContents())) {
                return LightQolPorts.TriState.YES;
            }
            ItemStack offhand = equipment.getItemInOffHand();
            return offhand != null && hasThornsLevel(new ItemStack[] {offhand})
                    ? LightQolPorts.TriState.YES
                    : LightQolPorts.TriState.NO;
        } catch (Throwable ex) {
            return LightQolPorts.TriState.UNKNOWN;
        }
    }

    private static boolean hasThornsLevel(ItemStack[] stacks) {
        for (ItemStack stack : stacks) {
            try {
                if (stack != null
                        && stack.getType() != Material.AIR
                        && stack.getItemMeta() != null
                        && stack.getItemMeta().getEnchants().getOrDefault(Enchantment.THORNS, 0) > 0) {
                    return true;
                }
            } catch (Throwable ignored) {
                // Unreadable piece: skip it; a fully unreadable load-out collapses in the caller.
            }
        }
        return false;
    }
}
