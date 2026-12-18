package dev.fugu.blocks.harness.p3probe;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.api.blocks.CustomBlockService;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.blocks.harness.p3probe.P3Support.Checks;
import dev.fugu.blocks.harness.p3probe.P3Support.Live;
import dev.fugu.blocks.model.GateState;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.ExplosionResult;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * P3-INIT / P3-OBSERVE / P3-GIVE-MATERIALS / P3-PLACE / P3-PHYSICAL against
 * the live server. Bukkit work always runs inside a single main-thread task
 * per event (so the production writer lane cannot interleave its
 * world-save proof with the probe's vanilla-equivalent world move);
 * completion polling always runs on this poller thread.
 */
final class P3Cases {

    private P3Cases() {}

    private static final NamespacedKey BLOCK_DEF_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_blocks:block_def_id"));

    // --------------------------------------------------------------- P3-INIT

    static Map<String, Object> p3Init(Live ctx, Checks checks, String label,
            Map<String, String> props) {
        // Core plugin + control plane.
        try {
            boolean[] core = P3Support.callMain(ctx.probe, () -> {
                var plugin = Bukkit.getPluginManager().getPlugin("FuguCore");
                return new boolean[] {plugin != null, plugin != null && plugin.isEnabled()};
            });
            checks.add("core_plugin_enabled", core[0] && core[1],
                    P3Support.obs("pluginFound", Boolean.valueOf(core[0]),
                            "enabled", Boolean.valueOf(core[1])));
        } catch (Throwable ex) {
            checks.failWithException("core_plugin_enabled", "core plugin lookup", ex);
        }
        try {
            var control = P3Support.loadService(ctx.probe, ControlPlaneService.class);
            var status = control == null ? null : control.status();
            boolean active = status != null && status.errorCode() != null
                    && "OK".equals(status.errorCode().name())
                    && status.localState() != null
                    && "ACTIVE".equals(status.localState().name())
                    && status.adoptedContext().isPresent();
            ControlContext adopted = active ? status.adoptedContext().get() : null;
            boolean identityMatches = adopted != null
                    && ctx.config.deploymentId().equals(adopted.deploymentId().value())
                    && adopted.controlEpoch() == ctx.config.controlEpoch();
            checks.add("core_control_active", active && identityMatches,
                    P3Support.obs("errorCode", status == null ? null : status.errorCode(),
                            "localState", status == null ? null : status.localState(),
                            "adoptedDeploymentId", adopted == null ? null
                                    : adopted.deploymentId().value(),
                            "adoptedControlEpoch", adopted == null ? null
                                    : Long.valueOf(adopted.controlEpoch()),
                            "configDeploymentId", ctx.config.deploymentId(),
                            "configControlEpoch", Long.valueOf(ctx.config.controlEpoch())));
            if (adopted != null) {
                ctx.controlContext = adopted;
            }
        } catch (Throwable ex) {
            checks.failWithException("core_control_active", "control status", ex);
        }

        // Blocks runtime + classification.
        var classification = ctx.runtime.lastClassification();
        boolean normalStart = classification != null && classification.isNormalStart();
        checks.add("blocks_runtime_running", ctx.runtime.isRunning(),
                P3Support.obs("runtimeState", String.valueOf(ctx.runtime.state()),
                        "isRunning", Boolean.valueOf(ctx.runtime.isRunning())));
        checks.add("gate_open", ctx.runtime.gateState() == GateState.OPEN,
                P3Support.obs("gateState", String.valueOf(ctx.runtime.gateState())));
        checks.add("classification_normal_start", normalStart, P3Support.obs(
                "primaryHaltCode", classification == null ? null
                        : classification.primaryHaltCode().haltCode(),
                "isNormalStart", Boolean.valueOf(normalStart),
                "action", classification == null ? null : classification.action(),
                "haltReason", ctx.runtime.haltReason()));
        checks.add("no_halt_reason", ctx.runtime.haltReason() == null,
                P3Support.obs("haltReason", ctx.runtime.haltReason()));

        // DB pragmas (live writer connection, synchronized like production).
        try {
            Map<String, Object> pragmas = new LinkedHashMap<>();
            synchronized (ctx.database) {
                try (var ps = ctx.database.connection().prepareStatement("PRAGMA journal_mode");
                        var rs = ps.executeQuery()) {
                    pragmas.put("journalMode", rs.next() ? rs.getString(1) : null);
                }
                pragmas.put("synchronous", P3Support.qLongObj(ctx, "PRAGMA synchronous"));
                pragmas.put("foreignKeys", P3Support.qLongObj(ctx, "PRAGMA foreign_keys"));
                pragmas.put("busyTimeout", P3Support.qLongObj(ctx, "PRAGMA busy_timeout"));
            }
            checks.add("pragma_journal_mode_wal", "wal".equalsIgnoreCase(
                    String.valueOf(pragmas.get("journalMode"))), pragmas);
            checks.add("pragma_synchronous_full",
                    Objects.equals(pragmas.get("synchronous"), Long.valueOf(2L)), pragmas);
            checks.add("pragma_foreign_keys_on",
                    Objects.equals(pragmas.get("foreignKeys"), Long.valueOf(1L)), pragmas);
            checks.add("pragma_busy_timeout_5000",
                    Objects.equals(pragmas.get("busyTimeout"), Long.valueOf(5000L)), pragmas);
        } catch (Throwable ex) {
            checks.failWithException("pragma_journal_mode_wal", "pragma read-back", ex);
        }

        // Bukkit service registrations.
        try {
            Object[] facts = P3Support.callMain(ctx.probe, () -> {
                var services = Bukkit.getServicesManager();
                var serviceReg = services.getRegistration(CustomBlockService.class);
                var spiReg = services.getRegistration(CustomBlockMapQuerySpi.class);
                var spiRegs = services.getRegistrations(CustomBlockMapQuerySpi.class);
                String providerName = serviceReg == null || serviceReg.getPlugin() == null
                        ? null : serviceReg.getPlugin().getName();
                boolean sameInstance = serviceReg != null
                        && serviceReg.getProvider() == ctx.runtime.customBlockService();
                return new Object[] {Boolean.valueOf(serviceReg != null), providerName,
                        Boolean.valueOf(sameInstance), Boolean.valueOf(spiReg != null),
                        Long.valueOf(spiRegs == null ? 0L : spiRegs.size())};
            });
            boolean registered = (Boolean) facts[0];
            String providerName = (String) facts[1];
            boolean sameInstance = (Boolean) facts[2];
            boolean spiRegistered = (Boolean) facts[3];
            long spiCount = (Long) facts[4];
            checks.add("custom_block_service_registered",
                    registered && "FuguBlocks".equals(providerName) && sameInstance,
                    P3Support.obs("registered", Boolean.valueOf(registered),
                            "providerPlugin", providerName, "sameInstanceAsRuntime",
                            Boolean.valueOf(sameInstance)));
            checks.add("map_query_spi_unregistered",
                    !spiRegistered && spiCount == 0L && !ctx.runtime.isMapQuerySpiRegistered(),
                    P3Support.obs("spiServiceRegistered", Boolean.valueOf(spiRegistered),
                            "spiRegistrationCount", Long.valueOf(spiCount),
                            "runtimeMapQuerySpiRegistered",
                            Boolean.valueOf(ctx.runtime.isMapQuerySpiRegistered())));
        } catch (Throwable ex) {
            checks.failWithException("custom_block_service_registered", "service registrations", ex);
        }
        checks.add("custom_block_service_initialized", ctx.customBlockService.isInitialized(),
                P3Support.obs("initialized", Boolean.valueOf(ctx.customBlockService.isInitialized()),
                        "anchorSeq", Long.valueOf(ctx.customBlockService.currentSnapshot().anchorSeq())));

        // Core live config: unified resource pack must be disabled.
        Map<String, Object> coreConfig = P3Support.readCoreConfig();
        Object urpEnabled = coreConfig.get("unifiedResourcePackEnabled");
        String urpSource = urpEnabled == null ? null : "workdir-file";
        if (urpEnabled == null) {
            try {
                Boolean fromPlugin = P3Support.callMain(ctx.probe, () -> {
                    var plugin = Bukkit.getPluginManager().getPlugin("FuguCore");
                    if (plugin instanceof org.bukkit.plugin.java.JavaPlugin javaPlugin) {
                        return Boolean.valueOf(javaPlugin.getConfig()
                                .getBoolean("unified-resource-pack.enabled", true));
                    }
                    return null;
                });
                if (fromPlugin != null) {
                    urpEnabled = fromPlugin;
                    urpSource = "fugucore-plugin-config";
                }
            } catch (Exception ignored) {
                // The file-parse result (null) is recorded below as the failure.
            }
        }
        checks.add("core_unified_resource_pack_disabled",
                Boolean.FALSE.equals(urpEnabled),
                P3Support.obs("coreConfigPath", coreConfig.get("coreConfigPath"),
                        "unifiedResourcePackEnabled", urpEnabled, "urpSource", urpSource,
                        "currencyId", coreConfig.get("currencyId"),
                        "coreConfigError", coreConfig.get("coreConfigError")));

        // Run-init manifest identity.
        try {
            Map<String, Object> manifestInfo = P3Support.readRunInitManifest(ctx);
            @SuppressWarnings("unchecked")
            Map<String, Object> manifest = (Map<String, Object>) manifestInfo.get("manifest");
            String sealedConfig = ctx.config.sealedRestoreSetId().orElse(null);
            boolean matches = manifest != null
                    && Objects.equals(P3Support.asString(manifest.get("configProfileId")),
                            ctx.config.configProfileId())
                    && Objects.equals(P3Support.asString(manifest.get("runExecutionId")),
                            ctx.config.runExecutionId())
                    && (sealedConfig == null || Objects.equals(
                            P3Support.asString(manifest.get("sealedRestoreSetId")), sealedConfig));
            checks.add("run_init_manifest_match", matches, P3Support.obs(
                    "manifestPath", manifestInfo.get("manifestPath"),
                    "manifestError", manifestInfo.get("manifestError"),
                    "manifestConfigProfileId", manifest == null ? null
                            : manifest.get("configProfileId"),
                    "configConfigProfileId", ctx.config.configProfileId(),
                    "manifestRunExecutionId", manifest == null ? null
                            : manifest.get("runExecutionId"),
                    "configRunExecutionId", ctx.config.runExecutionId(),
                    "manifestSealedRestoreSetId", manifest == null ? null
                            : manifest.get("sealedRestoreSetId"),
                    "configSealedRestoreSetId", sealedConfig,
                    "manifestProfile", manifest == null ? null : manifest.get("profile"),
                    "manifestInitMode", manifest == null ? null : manifest.get("initMode")));
        } catch (Throwable ex) {
            checks.failWithException("run_init_manifest_match", "run-init manifest", ex);
        }

        // Shared state readiness (create {} when absent).
        try {
            Path dir = P3Support.probeDir();
            if (dir != null) {
                P3Support.mergeSharedState(dir, Map.of());
            }
            boolean exists = dir != null
                    && java.nio.file.Files.isRegularFile(dir.resolve("p3-state.json"));
            checks.add("probe_state_ready", exists,
                    P3Support.obs("probeDir", dir == null ? null : dir.toString(),
                            "stateFileExists", Boolean.valueOf(exists)));
        } catch (Throwable ex) {
            checks.failWithException("probe_state_ready", "shared state init", ex);
        }

        // SOURCE seed grant (poller thread; the sync Core call must not block main).
        String runId = P3Support.trimToNull(System.getProperty(P3Support.PROP_RUN_ID));
        if (runId == null && props != null) {
            runId = P3Support.trimToNull(props.get("runId"));
        }
        if (runId == null) {
            runId = "unknown";
        }
        String idempotencyKey = "fugu-blocks:p3-seed:" + runId.replaceAll("[^A-Za-z0-9._-]", "-");
        try {
            Long before = balanceOf(ctx);
            var result = P3Support.postSeedReward(ctx, idempotencyKey, 5_000_000L);
            Long after = balanceOf(ctx);
            boolean ok = result != null && result.errorCode() != null
                    && "OK".equals(result.errorCode().name())
                    && result.status().isPresent()
                    && "COMMITTED".equals(result.status().get().name())
                    && !result.replay();
            checks.add("source_reward_granted", ok, P3Support.obs(
                    "errorCode", result == null ? null : result.errorCode(),
                    "status", result == null || result.status().isEmpty()
                            ? null : result.status().get(),
                    "replay", Boolean.valueOf(result != null && result.replay()),
                    "operationId", result == null || result.operationId().isEmpty()
                            ? null : result.operationId().get().value(),
                    "amountMinor", Long.valueOf(5_000_000L),
                    "currencyId", P3Support.currencyId(ctx),
                    "idempotencyKey", idempotencyKey,
                    "balanceBeforeMinor", before));
            checks.add("balance_after_seed",
                    Objects.equals(after, Long.valueOf(5_000_000L)),
                    P3Support.obs("balanceAfterMinor", after,
                            "expectedMinor", Long.valueOf(5_000_000L),
                            "balanceBeforeMinor", before));
            checks.add("core_copy_refresher_installed",
                    P3CoreCopyRefresher.isInstalled(),
                    P3Support.obs("installed", Boolean.valueOf(P3CoreCopyRefresher.isInstalled()),
                            "refreshCount", Integer.valueOf(P3CoreCopyRefresher.refreshSuccessCount()),
                            "failureCount", Integer.valueOf(P3CoreCopyRefresher.refreshFailureCount()),
                            "lastError", P3CoreCopyRefresher.lastRefreshError()));
            checks.add("core_copy_refreshed_after_seed",
                    P3CoreCopyRefresher.isInstalled()
                            && P3CoreCopyRefresher.refreshSuccessCount() >= 1
                            && P3CoreCopyRefresher.refreshFailureCount() == 0,
                    P3Support.obs("refreshCount", Integer.valueOf(P3CoreCopyRefresher.refreshSuccessCount()),
                            "failureCount", Integer.valueOf(P3CoreCopyRefresher.refreshFailureCount()),
                            "lastCopySha256", P3CoreCopyRefresher.lastRefreshCopySha256(),
                            "lastError", P3CoreCopyRefresher.lastRefreshError()));
        } catch (Throwable ex) {
            checks.failWithException("source_reward_granted", "postSourceReward seed", ex);
        }

        return P3Support.afterImage(ctx, label, Map.of());
    }

    private static Long balanceOf(Live ctx) {
        try {
            CurrencyService currency = P3Support.currencyService(ctx);
            ControlContext context = P3Support.controlContext(ctx);
            if (currency == null || context == null) {
                return null;
            }
            var result = currency.getBalance(new CurrencyService.BalanceRequest(
                    new PlayerId(P3Support.fugubotUuid()),
                    new CurrencyId(P3Support.currencyId(ctx)), context));
            return result != null && result.balance().isPresent()
                    ? Long.valueOf(result.balance().get().amountMinor()) : null;
        } catch (Exception ex) {
            return null;
        }
    }

    // ------------------------------------------------------------ P3-OBSERVE

    static Map<String, Object> p3Observe(Live ctx, Checks checks, String label) {
        String effectiveLabel = label == null || label.isBlank() ? "observe" : label;
        P3Support.DefFacts facts = null;
        Map<String, Object> stateAfter = Map.of();
        try {
            facts = P3Support.mergeDbDefsIntoState(ctx);
            stateAfter = P3Support.loadSharedState(P3Support.probeDir());
            boolean mergedOk = facts.def1Id() != null && facts.sha1() != null
                    && Objects.equals(facts.def1Id(), P3Support.stateString(stateAfter, "def1Id"))
                    && Objects.equals(facts.sha1(), P3Support.stateString(stateAfter, "sha1"))
                    && Objects.equals(facts.def1Revision(),
                            P3Support.stateLong(stateAfter, "def1Revision"));
            checks.add("shared_state_merged", mergedOk, P3Support.obs(
                    "label", effectiveLabel,
                    "def1Id", facts.def1Id(), "def2Id", facts.def2Id(),
                    "sha1", facts.sha1(), "sha2", facts.sha2(),
                    "def1Revision", facts.def1Revision(),
                    "def2Revision", facts.def2Revision(),
                    "stateDef1Id", P3Support.stateString(stateAfter, "def1Id"),
                    "stateSha1", P3Support.stateString(stateAfter, "sha1")));
        } catch (Throwable ex) {
            checks.failWithException("shared_state_merged", "merge DB defs into shared state", ex);
        }
        Map<String, Object> image = P3Support.afterImage(ctx, effectiveLabel, Map.of());
        boolean captured = image.get("checkpointMaxSeq") != null
                && image.get("walLastSeq") instanceof Number walSeq && walSeq.longValue() >= 1L;
        checks.add("observe_snapshot_captured", captured, P3Support.obs(
                "label", effectiveLabel,
                "checkpointMaxSeq", image.get("checkpointMaxSeq"),
                "walLastSeq", image.get("walLastSeq"),
                "walLines", image.get("walLines"),
                "sharedChunk00ContentVersion", image.get("sharedChunk00ContentVersion"),
                "blockDefCount", image.get("blockDefCount"),
                "placedBlockCount", image.get("placedBlockCount"),
                "coreBalanceMinor", image.get("coreBalanceMinor"),
                "coreOperationsCount", image.get("coreOperationsCount"),
                "def1Id", facts == null ? null : facts.def1Id(),
                "def2Id", facts == null ? null : facts.def2Id()));
        return image;
    }

    // ------------------------------------------------------ P3-GIVE-MATERIALS

    private static final class GiveResult {
        String error;
        boolean playerOnline;
        String materialKey;
        String materialName;
        int before;
        int leftoverItems;
        int after;
        boolean saveDataCalled;
    }

    private static int countMaterial(PlayerInventory inventory, Material material) {
        int total = 0;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot != null && slot.getType() == material) {
                total += slot.getAmount();
            }
        }
        return total;
    }

    static Map<String, Object> p3GiveMaterials(Live ctx, Checks checks, String label) {
        P3Support.DefFacts facts;
        Map<String, Object> defRow;
        try {
            facts = P3Support.mergeDbDefsIntoState(ctx);
            defRow = P3Support.defRow(ctx, facts.def1Id());
        } catch (Throwable ex) {
            checks.failWithException("give_player_online", "resolve def1", ex);
            return P3Support.afterImage(ctx, label, Map.of());
        }
        String materialKey = defRow == null ? null
                : P3Support.asString(defRow.get("base_craft_material_key"));
        Map<String, Object> scalarsBefore = P3Support.dbScalars(ctx);
        GiveResult result = new GiveResult();
        result.materialKey = materialKey;
        try {
            result = P3Support.callMain(ctx.probe, () -> {
                GiveResult out = new GiveResult();
                out.materialKey = materialKey;
                Material material = materialKey == null ? null : Material.matchMaterial(materialKey);
                if (material == null) {
                    out.error = "material_unresolvable:" + materialKey;
                    return out;
                }
                out.materialName = material.name();
                Player player = P3Support.findBotPlayerMain(ctx);
                out.playerOnline = player != null && player.isOnline();
                if (!out.playerOnline) {
                    out.error = "player_offline";
                    return out;
                }
                var inventory = player.getInventory();
                out.before = countMaterial(inventory, material);
                var leftover = inventory.addItem(new ItemStack(material, 64));
                int leftoverCount = 0;
                for (ItemStack stack : leftover.values()) {
                    leftoverCount += stack.getAmount();
                }
                out.leftoverItems = leftoverCount;
                player.saveData();
                out.saveDataCalled = true;
                out.after = countMaterial(inventory, material);
                return out;
            });
        } catch (Throwable ex) {
            result.error = P3Support.err(ex);
        }
        P3Support.sleepQuietly(200L);
        Map<String, Object> scalarsAfter = P3Support.dbScalars(ctx);
        boolean dbUnchanged = P3Support.dbScalarsValid(scalarsBefore)
                && P3Support.dbScalarsValid(scalarsAfter)
                && Objects.equals(scalarsBefore.get("placedBlocks"),
                        scalarsAfter.get("placedBlocks"))
                && Objects.equals(scalarsBefore.get("checkpointMaxSeq"),
                        scalarsAfter.get("checkpointMaxSeq"))
                && Objects.equals(scalarsBefore.get("walLines"), scalarsAfter.get("walLines"))
                && Objects.equals(scalarsBefore.get("walSha256"), scalarsAfter.get("walSha256"));
        checks.add("give_player_online", result.playerOnline, P3Support.obs(
                "def1Id", facts.def1Id(), "materialKey", result.materialKey,
                "material", result.materialName, "error", result.error));
        checks.add("give_materials_added",
                result.error == null && result.leftoverItems == 0
                        && result.after - result.before == 64,
                P3Support.obs("before", Long.valueOf(result.before),
                        "after", Long.valueOf(result.after),
                        "added", Long.valueOf(result.after - result.before),
                        "leftoverItems", Long.valueOf(result.leftoverItems)));
        checks.add("give_inventory_saved", result.saveDataCalled,
                P3Support.obs("saveDataCalled", Boolean.valueOf(result.saveDataCalled)));
        checks.add("give_db_unchanged", dbUnchanged, P3Support.obs(
                "scalarsBeforeValid", Boolean.valueOf(P3Support.dbScalarsValid(scalarsBefore)),
                "scalarsAfterValid", Boolean.valueOf(P3Support.dbScalarsValid(scalarsAfter)),
                "placedBefore", scalarsBefore.get("placedBlocks"),
                "placedAfter", scalarsAfter.get("placedBlocks"),
                "checkpointMaxBefore", scalarsBefore.get("checkpointMaxSeq"),
                "checkpointMaxAfter", scalarsAfter.get("checkpointMaxSeq"),
                "walLinesBefore", scalarsBefore.get("walLines"),
                "walLinesAfter", scalarsAfter.get("walLines")));
        return P3Support.afterImage(ctx, label, Map.of());
    }

    // --------------------------------------------------------------- P3-PLACE

    private record PlaceSpec(String name, int x, int z) {}

    private static final class MainPlaceResult {
        String error;
        boolean cancelled;
        int y = -1;
        int terrainHighest = -1;
        String defId;
        String hostMaterialKey;
        String supportBefore;
        String targetTypeAfter;
        int itemsBefore;
        int itemsAfter;
    }

    private static int countDefItems(PlayerInventory inventory, String defId) {
        int total = 0;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || slot.getItemMeta() == null) {
                continue;
            }
            String held = slot.getItemMeta().getPersistentDataContainer()
                    .get(BLOCK_DEF_ID_KEY, PersistentDataType.STRING);
            if (defId.equals(held)) {
                total += slot.getAmount();
            }
        }
        return total;
    }

    /** One main-thread place: flatten, hand item, host block, real BlockPlaceEvent, consume 1. */
    private static MainPlaceResult runPlaceMain(Live ctx, String defId, String hostKey,
            int x, int z) {
        return P3Support.callMain(ctx.probe, () -> {
            MainPlaceResult out = new MainPlaceResult();
            out.defId = defId;
            out.hostMaterialKey = hostKey;
            try {
                Player player = P3Support.findBotPlayerMain(ctx);
                if (player == null || !player.isOnline()) {
                    out.error = "player_offline";
                    return out;
                }
                if (Bukkit.getWorlds().isEmpty()) {
                    out.error = "no_world";
                    return out;
                }
                World world = Bukkit.getWorlds().get(0);
                world.getChunkAt(0, 0);
                Material hostMaterial = hostKey == null ? null : Material.matchMaterial(hostKey);
                if (hostMaterial == null || hostMaterial.isAir()) {
                    out.error = "host_material_unresolvable:" + hostKey;
                    return out;
                }
                int highest = world.getHighestBlockAt(x, z).getY();
                int y = highest + 1;
                int maxY = world.getMaxHeight() - 2;
                if (y > maxY) {
                    y = maxY;
                }
                out.terrainHighest = highest;
                out.y = y;
                Block support = world.getBlockAt(x, y - 1, z);
                out.supportBefore = support.getType().name();
                support.setType(Material.STONE, false);
                Block target = world.getBlockAt(x, y, z);
                target.setType(Material.AIR, false);
                world.getBlockAt(x + 1, y, z).setType(Material.AIR, false);
                world.getBlockAt(x - 1, y, z).setType(Material.AIR, false);
                world.getBlockAt(x, y, z + 1).setType(Material.AIR, false);
                world.getBlockAt(x, y, z - 1).setType(Material.AIR, false);
                world.getBlockAt(x, y + 1, z).setType(Material.AIR, false);

                PlayerInventory inventory = player.getInventory();
                out.itemsBefore = countDefItems(inventory, defId);
                int foundSlot = -1;
                ItemStack found = null;
                ItemStack[] contents = inventory.getStorageContents();
                for (int i = 0; i < contents.length; i++) {
                    ItemStack slot = contents[i];
                    if (slot == null || slot.getItemMeta() == null) {
                        continue;
                    }
                    String heldDef = slot.getItemMeta().getPersistentDataContainer()
                            .get(BLOCK_DEF_ID_KEY, PersistentDataType.STRING);
                    if (defId.equals(heldDef)) {
                        foundSlot = i;
                        found = slot;
                        break;
                    }
                }
                if (found == null) {
                    out.error = "custom_item_not_in_inventory";
                    out.itemsAfter = out.itemsBefore;
                    return out;
                }
                int heldBefore = inventory.getHeldItemSlot();
                ItemStack prevHeld = inventory.getItemInMainHand();
                ItemStack handItem = found.clone();
                handItem.setAmount(1);
                inventory.setItemInMainHand(handItem);
                BlockState replaced = target.getState();
                target.setType(hostMaterial, false);
                BlockPlaceEvent event = new BlockPlaceEvent(target, replaced, support,
                        handItem, player, true, EquipmentSlot.HAND);
                Bukkit.getPluginManager().callEvent(event);
                out.cancelled = event.isCancelled();
                if (!out.cancelled) {
                    if (foundSlot == heldBefore) {
                        if (found.getAmount() <= 1) {
                            inventory.setItem(foundSlot, null);
                        } else {
                            found.setAmount(found.getAmount() - 1);
                            inventory.setItem(foundSlot, found);
                        }
                    } else {
                        if (found.getAmount() <= 1) {
                            inventory.setItem(foundSlot, null);
                        } else {
                            found.setAmount(found.getAmount() - 1);
                        }
                        inventory.setItemInMainHand(prevHeld);
                    }
                } else {
                    inventory.setItemInMainHand(prevHeld);
                    target.setType(Material.AIR, false);
                }
                out.itemsAfter = countDefItems(inventory, defId);
                out.targetTypeAfter = target.getType().name();
                return out;
            } catch (Throwable ex) {
                out.error = P3Support.err(ex);
                return out;
            }
        });
    }

    private static void placeOne(Live ctx, Checks checks, String name, String defId, int x, int z) {
        String prefix = "place_" + name.toLowerCase(Locale.ROOT) + "_";
        Map<String, Object> defRow;
        try {
            defRow = P3Support.defRow(ctx, defId);
        } catch (Throwable ex) {
            checks.failWithException(prefix + "writer_committed", "def row for " + name, ex);
            return;
        }
        String hostKey = defRow == null ? null
                : P3Support.asString(defRow.get("host_material_key"));
        Map<String, Object> walBefore = P3Support.walFacts(ctx);
        long versionBefore = P3Support.sharedChunkVersion(ctx);
        MainPlaceResult main = null;
        try {
            main = runPlaceMain(ctx, defId, hostKey, x, z);
        } catch (Throwable ex) {
            checks.add(prefix + "event_not_cancelled", false,
                    P3Support.obs("defId", defId, "exception", P3Support.err(ex)));
            return;
        }
        checks.add(prefix + "event_not_cancelled",
                main.error == null && !main.cancelled, P3Support.obs(
                        "defId", defId, "x", Long.valueOf(x), "y", Long.valueOf(main.y),
                        "z", Long.valueOf(z), "error", main.error,
                        "cancelled", Boolean.valueOf(main.cancelled),
                        "terrainHighestY", Long.valueOf(main.terrainHighest),
                        "supportBefore", main.supportBefore,
                        "targetTypeAfter", main.targetTypeAfter));
        checks.add(prefix + "inventory_consumed",
                main.error == null && main.itemsAfter == main.itemsBefore - 1,
                P3Support.obs("itemsBefore", Long.valueOf(main.itemsBefore),
                        "itemsAfter", Long.valueOf(main.itemsAfter)));
        if (main.error != null || main.cancelled || main.y < 0) {
            return;
        }
        int y = main.y;
        String worldUuid = ctx.world().uuid();
        Map<String, Object> placed = null;
        Map<String, Object> intent = null;
        String fenceId = null;
        String fenceState = null;
        Map<String, Object> checkpoint = null;
        boolean snapshotOk = false;
        boolean sharedOk = false;
        long versionSeen = -1L;
        long deadline = System.currentTimeMillis() + 20_000L;
        while (System.currentTimeMillis() < deadline) {
            try {
                snapshotOk = false;
                sharedOk = false;
                placed = P3Support.placedRowAt(ctx, worldUuid, x, y, z);
                intent = P3Support.intentForCell(ctx, worldUuid, x, y, z, "PLACE");
                if (intent != null) {
                    fenceId = "fence-" + intent.get("intent_id");
                    fenceState = P3Support.fenceState(ctx, fenceId);
                    checkpoint = P3Support.checkpointPair(ctx,
                            P3Support.asString(intent.get("boundary_id")));
                }
                var snapshot = ctx.customBlockService.currentSnapshot();
                var entry = snapshot.placedByCell().get(
                        new dev.fugu.blocks.world.ImmutableCustomBlockService.PlacedKey(
                                worldUuid, x, y, z));
                snapshotOk = entry != null && placed != null
                        && Objects.equals(entry.placementId(), placed.get("placement_id"));
                var shared = ctx.chunkSyncManager.sharedChunk(P3Support.sharedChunk00Key(ctx));
                sharedOk = shared.isPresent() && shared.get().blocks().stream()
                        .anyMatch(b -> b.x() == x && b.y() == y && b.z() == z
                                && defId.equals(b.blockDefId()));
                versionSeen = P3Support.sharedChunkVersion(ctx);
            } catch (Exception ignored) {
                // Keep polling until the deadline; the final observed state decides.
            }
            boolean checkpointSeenOk = checkpoint != null
                    && Boolean.TRUE.equals(checkpoint.get("pre"))
                    && "COMMITTED".equals(checkpoint.get("committedOutcome"));
            // snapshot visibility alone is NOT enough: production syncs the
            // shared chunk/version (syncSharedChunksAfterCommit) after the
            // snapshot commit, so require sharedOk + a version advance
            // (and the committed checkpoint pair) before leaving the poll.
            boolean done = placed != null && "ACTIVE".equals(placed.get("cell_state"))
                    && defId.equals(placed.get("block_def_id"))
                    && intent != null && "COMMITTED".equals(intent.get("intent_state"))
                    && "RELEASED".equals(fenceState) && snapshotOk && sharedOk
                    && versionSeen > versionBefore && checkpointSeenOk;
            if (done) {
                break;
            }
            P3Support.sleepQuietly(200L);
        }
        // Fresh final reads so the verdicts below never reuse a stale
        // checkpoint/snapshot/shared-chunk observation from an earlier poll.
        try {
            Map<String, Object> freshPlaced = P3Support.placedRowAt(ctx, worldUuid, x, y, z);
            Map<String, Object> freshIntent = P3Support.intentForCell(
                    ctx, worldUuid, x, y, z, "PLACE");
            String freshFenceId = fenceId;
            String freshFenceState = fenceState;
            Map<String, Object> freshCheckpoint = checkpoint;
            if (freshIntent != null) {
                freshFenceId = "fence-" + freshIntent.get("intent_id");
                freshFenceState = P3Support.fenceState(ctx, freshFenceId);
                freshCheckpoint = P3Support.checkpointPair(ctx,
                        P3Support.asString(freshIntent.get("boundary_id")));
            }
            var freshSnapshot = ctx.customBlockService.currentSnapshot();
            var freshEntry = freshSnapshot.placedByCell().get(
                    new dev.fugu.blocks.world.ImmutableCustomBlockService.PlacedKey(
                            worldUuid, x, y, z));
            boolean freshSnapshotOk = freshEntry != null && freshPlaced != null
                    && Objects.equals(freshEntry.placementId(), freshPlaced.get("placement_id"));
            var freshShared = ctx.chunkSyncManager.sharedChunk(P3Support.sharedChunk00Key(ctx));
            boolean freshSharedOk = freshShared.isPresent() && freshShared.get().blocks().stream()
                    .anyMatch(b -> b.x() == x && b.y() == y && b.z() == z
                            && defId.equals(b.blockDefId()));
            placed = freshPlaced;
            intent = freshIntent;
            fenceId = freshFenceId;
            fenceState = freshFenceState;
            checkpoint = freshCheckpoint;
            snapshotOk = freshSnapshotOk;
            sharedOk = freshSharedOk;
        } catch (Exception ignored) {
            // Keep the last poll-observed state; the checks below decide.
        }
        Map<String, Object> walAfter = P3Support.walFacts(ctx);
        long versionAfter = P3Support.sharedChunkVersion(ctx);
        boolean committed = placed != null && "ACTIVE".equals(placed.get("cell_state"))
                && defId.equals(placed.get("block_def_id"))
                && intent != null && "COMMITTED".equals(intent.get("intent_state"));
        checks.add(prefix + "writer_committed", committed, P3Support.obs(
                "defId", defId, "worldUuid", worldUuid,
                "x", Long.valueOf(x), "y", Long.valueOf(y), "z", Long.valueOf(z),
                "placementId", placed == null ? null : placed.get("placement_id"),
                "placedDefId", placed == null ? null : placed.get("block_def_id"),
                "placedCellState", placed == null ? null : placed.get("cell_state"),
                "intentId", intent == null ? null : intent.get("intent_id"),
                "intentState", intent == null ? null : intent.get("intent_state"),
                "boundaryId", intent == null ? null : intent.get("boundary_id"),
                "mainError", main.error));
        checks.add(prefix + "fence_released", "RELEASED".equals(fenceState), P3Support.obs(
                "fenceId", fenceId, "fenceState", fenceState));
        boolean checkpointOk = checkpoint != null
                && Boolean.TRUE.equals(checkpoint.get("pre"))
                && "COMMITTED".equals(checkpoint.get("committedOutcome"));
        checks.add(prefix + "checkpoint_pair", checkpointOk,
                checkpoint == null ? P3Support.obs("boundaryId", null) : checkpoint);
        boolean walOk = P3Support.walFactsValid(walBefore) && P3Support.walFactsValid(walAfter)
                && P3Support.num(walAfter, "walLastSeq", -1L)
                        > P3Support.num(walBefore, "walLastSeq", -1L)
                && P3Support.num(walAfter, "walLines", -1L)
                        > P3Support.num(walBefore, "walLines", -1L);
        checks.add(prefix + "wal_advanced", walOk, P3Support.obs(
                "walLastSeqBefore", walBefore.get("walLastSeq"),
                "walLastSeqAfter", walAfter.get("walLastSeq"),
                "walLinesBefore", walBefore.get("walLines"),
                "walLinesAfter", walAfter.get("walLines")));
        checks.add(prefix + "snapshot_and_chunk_reflected", snapshotOk && sharedOk
                        && versionAfter > versionBefore, P3Support.obs(
                "snapshotContainsCell", Boolean.valueOf(snapshotOk),
                "sharedChunkContainsCell", Boolean.valueOf(sharedOk),
                "contentVersionBefore", Long.valueOf(versionBefore),
                "contentVersionAfter", Long.valueOf(versionAfter)));
        try {
            Map<String, Object> placement = new LinkedHashMap<>();
            placement.put("defId", defId);
            placement.put("worldUuid", worldUuid);
            placement.put("x", Long.valueOf(x));
            placement.put("y", Long.valueOf(y));
            placement.put("z", Long.valueOf(z));
            placement.put("placementId", placed == null ? null : placed.get("placement_id"));
            placement.put("intentId", intent == null ? null : intent.get("intent_id"));
            placement.put("boundaryId", intent == null ? null : intent.get("boundary_id"));
            P3Support.mergePlacementState(P3Support.probeDir(), name, placement);
        } catch (Throwable ex) {
            checks.add(prefix + "writer_committed", false,
                    P3Support.obs("stage", "state merge", "exception", P3Support.err(ex)));
        }
    }

    static Map<String, Object> p3Place(Live ctx, Checks checks, String sublabel, String label) {
        String effective = sublabel == null ? "place-first" : sublabel;
        List<PlaceSpec> specs;
        String def1;
        String def2;
        try {
            var facts = P3Support.mergeDbDefsIntoState(ctx);
            def1 = facts.def1Id();
            def2 = facts.def2Id();
        } catch (Throwable ex) {
            checks.failWithException("place_writer_committed", "resolve defs", ex);
            return P3Support.afterImage(ctx, label, Map.of());
        }
        if ("place-more".equals(effective)) {
            specs = List.of(new PlaceSpec("A2", 6, 4), new PlaceSpec("B1", 9, 4),
                    new PlaceSpec("B2", 11, 4));
        } else {
            specs = List.of(new PlaceSpec("A1", 4, 4));
        }
        Map<String, int[]> cells = new LinkedHashMap<>();
        for (PlaceSpec spec : specs) {
            String defId = ("B1".equals(spec.name()) || "B2".equals(spec.name())) ? def2 : def1;
            if (defId == null) {
                checks.add("place_" + spec.name().toLowerCase(Locale.ROOT) + "_writer_committed",
                        false, P3Support.obs("defId", null, "sublabel", effective));
                continue;
            }
            placeOne(ctx, checks, spec.name(), defId, spec.x(), spec.z());
        }
        return P3Support.afterImage(ctx, label, cells);
    }

    // ------------------------------------------------------------ P3-PHYSICAL

    private static int[] placementCoords(Live ctx, String name) {
        Map<String, Object> placements =
                P3Support.placementsFromState(P3Support.loadSharedState(P3Support.probeDir()));
        Object value = placements.get(name);
        if (value instanceof Map<?, ?> placement) {
            Object px = placement.get("x");
            Object py = placement.get("y");
            Object pz = placement.get("z");
            if (px instanceof Number && py instanceof Number && pz instanceof Number) {
                return new int[] {((Number) px).intValue(), ((Number) py).intValue(),
                        ((Number) pz).intValue()};
            }
        }
        return null;
    }

    private static String placementIdFromState(Live ctx, String name) {
        Map<String, Object> placements =
                P3Support.placementsFromState(P3Support.loadSharedState(P3Support.probeDir()));
        Object value = placements.get(name);
        if (value instanceof Map<?, ?> placement) {
            Object id = placement.get("placementId");
            return id == null ? null : String.valueOf(id);
        }
        return null;
    }

    private static final class PistonResult {
        String error;
        boolean cancelled;
        String sourceTypeBefore;
        String destTypeAfter;
        String sourceTypeAfter;
        String pistonType;
    }

    private static final class BooleanResult {
        String error;
        boolean cancelled;
        String b1Before;
        String b1After;
        String pistonType;
    }

    private static final class ExplosionOutcome {
        String error;
        boolean blockProtectedRemoved;
        boolean blockFillerRetained;
        boolean entitySpawned;
        boolean entityRemovedFlag;
        boolean entityProtectedRemoved;
        boolean entityFillerRetained;
        String b1Type;
        String b2Type;
    }

    static Map<String, Object> p3Physical(Live ctx, Checks checks, String label) {
        int[] a2 = placementCoords(ctx, "A2");
        int[] b1 = placementCoords(ctx, "B1");
        int[] b2 = placementCoords(ctx, "B2");
        if (a2 == null || b1 == null || b2 == null) {
            checks.add("piston_intent_committed", false, P3Support.obs(
                    "stage", "placement coords missing from state",
                    "a2", a2 == null ? null : a2[0] + "," + a2[1] + "," + a2[2],
                    "b1", b1 == null ? null : b1[0] + "," + b1[1] + "," + b1[2],
                    "b2", b2 == null ? null : b2[0] + "," + b2[1] + "," + b2[2]));
            return P3Support.afterImage(ctx, label, Map.of());
        }
        String worldUuid = ctx.world().uuid();
        String a2PlacementId = placementIdFromState(ctx, "A2");

        // ---- (a) MOVABLE piston A2 -> A3 (east).
        Set<String> pistonIntentIdsBefore = new LinkedHashSet<>();
        try {
            for (Map<String, Object> row : P3Support.qRows(ctx,
                    "SELECT intent_id FROM placed_block_intents WHERE op_kind = 'PISTON_MOVE'")) {
                pistonIntentIdsBefore.add(String.valueOf(row.get("intent_id")));
            }
        } catch (Exception ignored) {
            // The poll below also accepts an intent touching the destination cell.
        }
        Map<String, Object> walBeforePiston = P3Support.walFacts(ctx);
        long versionBeforePiston = P3Support.sharedChunkVersion(ctx);
        PistonResult piston = new PistonResult();
        try {
            piston = P3Support.callMain(ctx.probe, () -> {
                PistonResult out = new PistonResult();
                try {
                    World world = Bukkit.getWorlds().get(0);
                    Block source = world.getBlockAt(a2[0], a2[1], a2[2]);
                    Block dest = world.getBlockAt(a2[0] + 1, a2[1], a2[2]);
                    Block pistonBlock = world.getBlockAt(a2[0] - 1, a2[1], a2[2]);
                    out.sourceTypeBefore = source.getType().name();
                    pistonBlock.setType(Material.PISTON, false);
                    dest.setType(Material.AIR, false);
                    String sourceData = source.getBlockData().getAsString();
                    BlockPistonExtendEvent event = new BlockPistonExtendEvent(pistonBlock,
                            new ArrayList<>(List.of(source)), BlockFace.EAST);
                    Bukkit.getPluginManager().callEvent(event);
                    out.cancelled = event.isCancelled();
                    out.pistonType = pistonBlock.getType().name();
                    if (!out.cancelled) {
                        dest.setBlockData(Bukkit.createBlockData(sourceData), false);
                        source.setType(Material.AIR, false);
                        // The production piston writer lane stamps the chunk
                        // mirror and performs its own flushed save before the
                        // .mca proof; a probe-side world.save() here would race
                        // the PRE/COMMITTED checkpoint evidence captures.
                    }
                    out.destTypeAfter = dest.getType().name();
                    out.sourceTypeAfter = source.getType().name();
                    return out;
                } catch (Throwable ex) {
                    out.error = P3Support.err(ex);
                    return out;
                }
            });
        } catch (Throwable ex) {
            piston.error = P3Support.err(ex);
        }
        checks.add("piston_event_not_cancelled", piston.error == null && !piston.cancelled,
                P3Support.obs("from", a2[0] + "," + a2[1] + "," + a2[2],
                        "to", (a2[0] + 1) + "," + a2[1] + "," + a2[2],
                        "error", piston.error, "cancelled", Boolean.valueOf(piston.cancelled),
                        "sourceTypeBefore", piston.sourceTypeBefore,
                        "pistonType", piston.pistonType));
        checks.add("piston_world_moved", piston.error == null && !piston.cancelled
                        && Objects.equals(piston.destTypeAfter, piston.sourceTypeBefore)
                        && "AIR".equals(piston.sourceTypeAfter),
                P3Support.obs("sourceTypeBefore", piston.sourceTypeBefore,
                        "destTypeAfter", piston.destTypeAfter,
                        "sourceTypeAfter", piston.sourceTypeAfter));

        Map<String, Object> pistonIntent = null;
        Map<String, Object> rowA3 = null;
        Map<String, Object> rowA2 = null;
        String pistonFenceState = null;
        String pistonFenceId = null;
        Map<String, Object> pistonCheckpoint = null;
        long pistonReservations = -1L;
        boolean pistonChunkSynced = false;
        long pistonDeadline = System.currentTimeMillis() + 20_000L;
        while (System.currentTimeMillis() < pistonDeadline) {
            try {
                rowA3 = P3Support.placedRowAt(ctx, worldUuid, a2[0] + 1, a2[1], a2[2]);
                rowA2 = P3Support.placedRowAt(ctx, worldUuid, a2[0], a2[1], a2[2]);
                Map<String, Object> candidate = P3Support.qRow(ctx,
                        "SELECT intent_id, boundary_id, op_kind, intent_state, piston_exec_gen"
                                + " FROM placed_block_intents WHERE op_kind = 'PISTON_MOVE'"
                                + " ORDER BY rowid DESC LIMIT 1");
                if (candidate != null
                        && !pistonIntentIdsBefore.contains(String.valueOf(candidate.get("intent_id")))) {
                    pistonIntent = candidate;
                } else {
                    pistonIntent = P3Support.intentForCell(ctx, worldUuid,
                            a2[0] + 1, a2[1], a2[2], "PISTON_MOVE");
                }
                if (pistonIntent != null) {
                    pistonFenceId = "fence-" + pistonIntent.get("intent_id");
                    pistonFenceState = P3Support.fenceState(ctx, pistonFenceId);
                    pistonCheckpoint = P3Support.checkpointPair(ctx,
                            P3Support.asString(pistonIntent.get("boundary_id")));
                    pistonReservations = P3Support.qLong(ctx,
                            "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?",
                            pistonIntent.get("intent_id"));
                }
                pistonChunkSynced = P3Support.sharedChunkVersion(ctx) > versionBeforePiston;
            } catch (Exception ignored) {
                // Keep polling until the deadline.
            }
            boolean moved = rowA3 != null && rowA2 == null
                    && Objects.equals(rowA3.get("placement_id"), a2PlacementId);
            boolean done = pistonIntent != null
                    && "COMMITTED".equals(pistonIntent.get("intent_state")) && moved
                    && "RELEASED".equals(pistonFenceState) && pistonChunkSynced;
            if (done) {
                break;
            }
            P3Support.sleepQuietly(200L);
        }
        Map<String, Object> walAfterPiston = P3Support.walFacts(ctx);
        long versionAfterPiston = P3Support.sharedChunkVersion(ctx);
        checks.add("piston_intent_committed", pistonIntent != null
                        && "COMMITTED".equals(pistonIntent.get("intent_state")),
                P3Support.obs("intentId", pistonIntent == null ? null
                                : pistonIntent.get("intent_id"),
                        "intentState", pistonIntent == null ? null
                                : pistonIntent.get("intent_state"),
                        "boundaryId", pistonIntent == null ? null
                                : pistonIntent.get("boundary_id")));
        Long execGen = pistonIntent == null ? null
                : P3Support.asLong(pistonIntent.get("piston_exec_gen"));
        checks.add("piston_exec_gen_at_least_1", execGen != null && execGen.longValue() >= 1L,
                P3Support.obs("pistonExecGen", execGen));
        checks.add("piston_cell_reservations_zero", pistonReservations == 0L,
                P3Support.obs("intentReservations", Long.valueOf(pistonReservations)));
        checks.add("piston_fence_released", "RELEASED".equals(pistonFenceState),
                P3Support.obs("fenceId", pistonFenceId, "fenceState", pistonFenceState));
        checks.add("piston_placed_row_moved", rowA3 != null && rowA2 == null
                        && Objects.equals(rowA3.get("placement_id"), a2PlacementId),
                P3Support.obs("a2PlacementId", a2PlacementId,
                        "a3PlacementId", rowA3 == null ? null : rowA3.get("placement_id"),
                        "a3CellState", rowA3 == null ? null : rowA3.get("cell_state"),
                        "a2RowPresent", Boolean.valueOf(rowA2 != null)));
        boolean pistonCheckpointOk = pistonCheckpoint != null
                && Boolean.TRUE.equals(pistonCheckpoint.get("pre"))
                && "COMMITTED".equals(pistonCheckpoint.get("committedOutcome"));
        checks.add("piston_checkpoint_pair", pistonCheckpointOk,
                pistonCheckpoint == null ? P3Support.obs("boundaryId", null) : pistonCheckpoint);
        checks.add("piston_wal_advanced",
                P3Support.walFactsValid(walBeforePiston)
                        && P3Support.walFactsValid(walAfterPiston)
                        && P3Support.num(walAfterPiston, "walLastSeq", -1L)
                                > P3Support.num(walBeforePiston, "walLastSeq", -1L),
                P3Support.obs("walLastSeqBefore", walBeforePiston.get("walLastSeq"),
                        "walLastSeqAfter", walAfterPiston.get("walLastSeq")));

        // ---- (b) BREAK_ON_PUSH protection at B1.
        Map<String, Object> scalarsBeforeBop = P3Support.dbScalars(ctx);
        Map<String, Object> b1RowBefore = null;
        try {
            b1RowBefore = P3Support.placedRowAt(ctx, worldUuid, b1[0], b1[1], b1[2]);
        } catch (Exception ignored) {
            // Recorded below through the unchanged comparison.
        }
        BooleanResult bop = new BooleanResult();
        try {
            bop = P3Support.callMain(ctx.probe, () -> {
                BooleanResult out = new BooleanResult();
                try {
                    World world = Bukkit.getWorlds().get(0);
                    Block source = world.getBlockAt(b1[0], b1[1], b1[2]);
                    Block pistonBlock = world.getBlockAt(b1[0] - 1, b1[1], b1[2]);
                    out.b1Before = source.getType().name();
                    pistonBlock.setType(Material.PISTON, false);
                    out.pistonType = pistonBlock.getType().name();
                    BlockPistonExtendEvent event = new BlockPistonExtendEvent(pistonBlock,
                            new ArrayList<>(List.of(source)), BlockFace.EAST);
                    Bukkit.getPluginManager().callEvent(event);
                    out.cancelled = event.isCancelled();
                    out.b1After = source.getType().name();
                    return out;
                } catch (Throwable ex) {
                    out.error = P3Support.err(ex);
                    return out;
                }
            });
        } catch (Throwable ex) {
            bop.error = P3Support.err(ex);
        }
        P3Support.sleepQuietly(500L);
        Map<String, Object> scalarsAfterBop = P3Support.dbScalars(ctx);
        Map<String, Object> b1RowAfter = null;
        try {
            b1RowAfter = P3Support.placedRowAt(ctx, worldUuid, b1[0], b1[1], b1[2]);
        } catch (Exception ignored) {
            //compared below
        }
        boolean bopUnchanged = P3Support.dbScalarsValid(scalarsBeforeBop)
                && P3Support.dbScalarsValid(scalarsAfterBop)
                && b1RowBefore != null && b1RowAfter != null
                && Objects.equals(scalarsBeforeBop.get("pistonIntents"),
                        scalarsAfterBop.get("pistonIntents"))
                && Objects.equals(scalarsBeforeBop.get("checkpointMaxSeq"),
                        scalarsAfterBop.get("checkpointMaxSeq"))
                && Objects.equals(scalarsBeforeBop.get("walLines"), scalarsAfterBop.get("walLines"))
                && Objects.equals(scalarsBeforeBop.get("walSha256"), scalarsAfterBop.get("walSha256"))
                && Objects.equals(b1RowBefore, b1RowAfter)
                && Objects.equals(bop.b1Before, bop.b1After);
        checks.add("break_on_push_event_cancelled", bop.error == null && bop.cancelled,
                P3Support.obs("error", bop.error, "cancelled", Boolean.valueOf(bop.cancelled),
                        "b1TypeBefore", bop.b1Before, "b1TypeAfter", bop.b1After,
                        "pistonType", bop.pistonType));
        checks.add("break_on_push_unchanged", bopUnchanged && bop.cancelled, P3Support.obs(
                "scalarsBeforeValid", Boolean.valueOf(P3Support.dbScalarsValid(scalarsBeforeBop)),
                "scalarsAfterValid", Boolean.valueOf(P3Support.dbScalarsValid(scalarsAfterBop)),
                "pistonIntentsBefore", scalarsBeforeBop.get("pistonIntents"),
                "pistonIntentsAfter", scalarsAfterBop.get("pistonIntents"),
                "checkpointMaxBefore", scalarsBeforeBop.get("checkpointMaxSeq"),
                "checkpointMaxAfter", scalarsAfterBop.get("checkpointMaxSeq"),
                "walLinesBefore", scalarsBeforeBop.get("walLines"),
                "walLinesAfter", scalarsAfterBop.get("walLines"),
                "b1RowBefore", b1RowBefore, "b1RowAfter", b1RowAfter));

        // ---- (c) Explosion protection for B1/B2.
        Map<String, Object> scalarsBeforeExplosion = P3Support.dbScalars(ctx);
        ExplosionOutcome explosion = new ExplosionOutcome();
        try {
            explosion = P3Support.callMain(ctx.probe, () -> {
                ExplosionOutcome out = new ExplosionOutcome();
                try {
                    World world = Bukkit.getWorlds().get(0);
                    Block first = world.getBlockAt(b1[0], b1[1], b1[2]);
                    Block second = world.getBlockAt(b2[0], b2[1], b2[2]);
                    Block filler = world.getBlockAt(b1[0], b1[1] - 1, b1[2]);
                    out.b1Type = first.getType().name();
                    out.b2Type = second.getType().name();
                    List<Block> blockList = new ArrayList<>(List.of(first, second, filler));
                    BlockExplodeEvent blockEvent = new BlockExplodeEvent(first, first.getState(),
                            blockList, 4.0f, ExplosionResult.DESTROY);
                    Bukkit.getPluginManager().callEvent(blockEvent);
                    out.blockProtectedRemoved = !containsCell(blockEvent.blockList(), b1)
                            && !containsCell(blockEvent.blockList(), b2);
                    out.blockFillerRetained = blockEvent.blockList().stream()
                            .anyMatch(b -> b.getX() == filler.getX() && b.getY() == filler.getY()
                                    && b.getZ() == filler.getZ());
                    Entity tnt = world.spawnEntity(first.getLocation().add(0.5, 1.0, 0.5),
                            EntityType.TNT);
                    out.entitySpawned = tnt != null;
                    try {
                        List<Block> entityList = new ArrayList<>(List.of(first, second, filler));
                        EntityExplodeEvent entityEvent = new EntityExplodeEvent(tnt,
                                tnt.getLocation(), entityList, 4.0f, ExplosionResult.DESTROY);
                        Bukkit.getPluginManager().callEvent(entityEvent);
                        out.entityProtectedRemoved = !containsCell(entityEvent.blockList(), b1)
                                && !containsCell(entityEvent.blockList(), b2);
                        out.entityFillerRetained = entityEvent.blockList().stream()
                                .anyMatch(b -> b.getX() == filler.getX()
                                        && b.getY() == filler.getY() && b.getZ() == filler.getZ());
                    } finally {
                        if (tnt != null) {
                            tnt.remove();
                            out.entityRemovedFlag = true;
                        }
                    }
                    out.b1Type = first.getType().name();
                    out.b2Type = second.getType().name();
                    return out;
                } catch (Throwable ex) {
                    out.error = P3Support.err(ex);
                    return out;
                }
            });
        } catch (Throwable ex) {
            explosion.error = P3Support.err(ex);
        }
        P3Support.sleepQuietly(300L);
        Map<String, Object> scalarsAfterExplosion = P3Support.dbScalars(ctx);
        checks.add("explosion_block_list_protected",
                explosion.error == null && explosion.blockProtectedRemoved
                        && explosion.blockFillerRetained,
                P3Support.obs("error", explosion.error,
                        "protectedRemoved", Boolean.valueOf(explosion.blockProtectedRemoved),
                        "fillerRetained", Boolean.valueOf(explosion.blockFillerRetained),
                        "b1Type", explosion.b1Type, "b2Type", explosion.b2Type));
        checks.add("explosion_entity_list_protected",
                explosion.entitySpawned && explosion.entityProtectedRemoved
                        && explosion.entityFillerRetained && explosion.entityRemovedFlag,
                P3Support.obs("entitySpawned", Boolean.valueOf(explosion.entitySpawned),
                        "entityRemoved", Boolean.valueOf(explosion.entityRemovedFlag),
                        "protectedRemoved", Boolean.valueOf(explosion.entityProtectedRemoved),
                        "fillerRetained", Boolean.valueOf(explosion.entityFillerRetained)));
        boolean explosionUnchanged = P3Support.dbScalarsValid(scalarsBeforeExplosion)
                && P3Support.dbScalarsValid(scalarsAfterExplosion)
                && Objects.equals(
                        scalarsBeforeExplosion.get("checkpointMaxSeq"),
                        scalarsAfterExplosion.get("checkpointMaxSeq"))
                && Objects.equals(scalarsBeforeExplosion.get("walLines"),
                        scalarsAfterExplosion.get("walLines"))
                && Objects.equals(scalarsBeforeExplosion.get("walSha256"),
                        scalarsAfterExplosion.get("walSha256"))
                && Objects.equals(scalarsBeforeExplosion.get("placedBlocks"),
                        scalarsAfterExplosion.get("placedBlocks"));
        checks.add("explosion_unchanged", explosionUnchanged, P3Support.obs(
                "scalarsBeforeValid",
                Boolean.valueOf(P3Support.dbScalarsValid(scalarsBeforeExplosion)),
                "scalarsAfterValid",
                Boolean.valueOf(P3Support.dbScalarsValid(scalarsAfterExplosion)),
                "checkpointMaxBefore", scalarsBeforeExplosion.get("checkpointMaxSeq"),
                "checkpointMaxAfter", scalarsAfterExplosion.get("checkpointMaxSeq"),
                "walLinesBefore", scalarsBeforeExplosion.get("walLines"),
                "walLinesAfter", scalarsAfterExplosion.get("walLines"),
                "b1Type", explosion.b1Type, "b2Type", explosion.b2Type));

        checks.add("physical_content_versions_recorded",
                versionAfterPiston > versionBeforePiston, P3Support.obs(
                        "pistonContentVersionBefore", Long.valueOf(versionBeforePiston),
                        "pistonContentVersionAfter", Long.valueOf(versionAfterPiston),
                        "breakOnPushCheckpointBefore", scalarsBeforeBop.get("checkpointMaxSeq"),
                        "breakOnPushCheckpointAfter", scalarsAfterBop.get("checkpointMaxSeq"),
                        "explosionCheckpointBefore", scalarsBeforeExplosion.get("checkpointMaxSeq"),
                        "explosionCheckpointAfter", scalarsAfterExplosion.get("checkpointMaxSeq")));

        Map<String, int[]> cells = new LinkedHashMap<>();
        cells.put("A2", a2);
        cells.put("A3", new int[] {a2[0] + 1, a2[1], a2[2]});
        cells.put("B1", b1);
        cells.put("B2", b2);
        return P3Support.afterImage(ctx, label, cells);
    }

    private static boolean containsCell(List<Block> blocks, int[] coords) {
        return blocks.stream().anyMatch(b -> b.getX() == coords[0] && b.getY() == coords[1]
                && b.getZ() == coords[2]);
    }
}
