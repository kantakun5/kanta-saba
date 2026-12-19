package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatRuneTreeState;
import dev.fugu.companion.client.combat.CombatRuneTreeState.CanvasViewport;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeNodeView;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeSnapshot;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatNetworking;
import dev.fugu.companion.fabric.client.CombatRuneTreeScreen;
import dev.fugu.companion.fabric.client.CombatTreeNetworking;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated B-136 combat-p6 radial rune tree & live mechanics verifier in real MC 26.2 client. */
public final class CombatP6BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 140_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final BlockPos DUMMY_BASE_POS = new BlockPos(10000, 149, 10003);

    private enum Phase {
        JOIN_AND_GRANT_XP,
        OPEN_COMBAT_TREE_WAIT,
        UNLOCK_SOUL_TYRANT_PATH,
        SOUL_TYRANT_TOOLTIP_SHOT,
        SOUL_TYRANT_TOGGLE_OFF,
        SOUL_TYRANT_TOGGLE_ON,
        SWITCH_LIFE_VIEW_WAIT,
        UNLOCK_LIFE_ARCHITECT_PATH,
        SWITCH_NECRO_JOB_WAIT,
        SWITCH_NECRO_VIEW_WAIT,
        UNLOCK_NECRO_LEGION_PATH,
        OPEN_INVENTORY_OVERLAY_SHOT,
        DUMMY_SETUP_WAIT,
        NECRO_COMBAT_SETUP,
        SOUL_REGEN_SET_WAIT,
        SOUL_REGEN_OBSERVE_WAIT,
        LEGION_SUMMON_FIRST,
        LEGION_SUMMON_SECOND,
        LEGION_VERIFY_SHOT,
        CLEANUP_LIFE_DESPAWN,
        CLEANUP_RESPEC_AND_HUNTER,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private record ArmorGrantStep(String material, String enchant, int level, String armorSlot) {}

    private static final List<ArmorGrantStep> ARMOR_GRANT_STEPS =
            List.of(
                    new ArmorGrantStep("diamond_helmet", "protection", 300, "armor.head"),
                    new ArmorGrantStep("diamond_chestplate", "fire_protection", 300, "armor.chest"),
                    new ArmorGrantStep("diamond_leggings", "blast_protection", 300, "armor.legs"),
                    new ArmorGrantStep("diamond_boots", "feather_falling", 300, "armor.feet"));

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_AND_GRANT_XP;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;

    private List<String> pendingUnlockPath = List.of();
    private int pendingUnlockIndex;
    private boolean unlockSentForStep;
    private boolean toggleSent;
    private boolean viewSwitchSent;
    private boolean commandSent;
    private boolean sentModeToggle;
    private boolean sentDummyCmd;
    private boolean sentSkillGrantCmd;
    private boolean respecSent;
    private boolean hunterSwitchSent;
    private int inventoryOverlayStage;
    private int armorGrantIndex;
    private boolean initialEquipSynced;
    private int initialEquipSyncTicks;
    private boolean initialXpSent;
    private int initialRespecStage;
    private boolean necroXpSent;
    private boolean necroRespecSent;
    private boolean necroSecondKeystonePrepared;
    private int cleanupRespecStage;
    private long lastCastAtMs;
    private long lastCombatActionMs;
    private int dummyItemsBefore;
    private ArmorStand targetDummy;
    private int soulBaseline = -1;
    private boolean soulRegenObserved;
    private int maxMinionsObserved;

    public CombatP6BotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
        if (finished) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException(
                        "Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"combat-p6".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        failAndStop(
                client,
                new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws Exception {
        switch (phase) {
            case JOIN_AND_GRANT_XP -> tickJoinAndGrantXp(client, now);
            case OPEN_COMBAT_TREE_WAIT -> tickOpenCombatTreeWait(client, now);
            case UNLOCK_SOUL_TYRANT_PATH -> tickUnlockPath(client, "ks_soul_tyrant", Phase.SOUL_TYRANT_TOOLTIP_SHOT);
            case SOUL_TYRANT_TOOLTIP_SHOT -> tickSoulTyrantTooltipShot(client, now);
            case SOUL_TYRANT_TOGGLE_OFF -> tickSoulTyrantToggleOff();
            case SOUL_TYRANT_TOGGLE_ON -> tickSoulTyrantToggleOn(now);
            case SWITCH_LIFE_VIEW_WAIT -> tickSwitchLifeViewWait();
            case UNLOCK_LIFE_ARCHITECT_PATH -> tickUnlockLifeArchitect(client, now);
            case SWITCH_NECRO_JOB_WAIT -> tickSwitchNecroJobWait(client);
            case SWITCH_NECRO_VIEW_WAIT -> tickSwitchNecroViewWait();
            case UNLOCK_NECRO_LEGION_PATH -> tickUnlockNecroLegion(client, now);
            case OPEN_INVENTORY_OVERLAY_SHOT -> tickOpenInventoryOverlayShot(client, now);
            case DUMMY_SETUP_WAIT -> tickDummySetupWait(client);
            case NECRO_COMBAT_SETUP -> tickNecroCombatSetup(client);
            case SOUL_REGEN_SET_WAIT -> tickSoulRegenSetWait(client);
            case SOUL_REGEN_OBSERVE_WAIT -> tickSoulRegenObserveWait(client, now);
            case LEGION_SUMMON_FIRST -> tickLegionSummonFirst(client);
            case LEGION_SUMMON_SECOND -> tickLegionSummonSecond(client);
            case LEGION_VERIFY_SHOT -> tickLegionVerifyShot(client, now);
            case CLEANUP_LIFE_DESPAWN -> tickCleanupLifeDespawn(client);
            case CLEANUP_RESPEC_AND_HUNTER -> tickCleanupRespecAndHunter(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndGrantXp(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.gui.screen() != null
                || CombatHudState.get().snapshot().isEmpty()
                || !CombatTreeNetworking.canSend()) {
            return;
        }
        boolean inArena =
                Math.abs(player.getX() - ARENA_X) < 15.0
                        && Math.abs(player.getZ() - ARENA_Z) < 15.0;
        if (!inArena && subTicks < 40) {
            subTicks++;
            return;
        }
        if (!initialEquipSynced) {
            List<String> initialEquipLines = CompanionHudState.get().equipPanelLines();
            if (initialEquipLines.isEmpty()) {
                initialEquipSyncTicks++;
                if (initialEquipSyncTicks > 40) {
                    throw new IllegalStateException(
                            "Initial equip_enchants snapshot remained empty on join");
                }
                return;
            }
            initialEquipSynced = true;
            recordPass(
                    "initial_equip_panel_sync",
                    "lines=" + initialEquipLines.size(),
                    now);
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        CombatStateSnapshot hud = CombatHudState.get().snapshot().orElseThrow();
        if (!"hunter".equalsIgnoreCase(hud.job())) {
            if (!hunterSwitchSent) {
                sendCommand(client, "combat class hunter");
                hunterSwitchSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Failed to select hunter job on join (job=" + hud.job() + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        if (CombatHudState.get().isCombatMode()) {
            sendCommand(client, "combat mode life");
        }
        if (!initialXpSent) {
            sendCommand(client, "combat runexp combat 120000");
            sendCommand(client, "combat runexp life 120000");
            sendCommand(client, "combat runexp job 120000");
            sendCommand(client, "runes");
            initialXpSent = true;
        }
        initialRespecStage = 0;
        respecSent = false;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.OPEN_COMBAT_TREE_WAIT;
    }

    private void tickOpenCombatTreeWait(Minecraft client, long now) {
        Screen active = client.gui.screen();
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        if (!(active instanceof CombatRuneTreeScreen treeScreen)
                || !"combat".equalsIgnoreCase(snap.view())
                || snap.nodes().size() < 80
                || snap.combatSpTotal() < 30
                || snap.lifeSpTotal() < 25
                || snap.jobSpTotal() < 15) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "runes");
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "CombatRuneTreeScreen did not open 85-node Combat tree with sufficient SP (screen="
                                + (active == null ? "null" : active.getClass().getSimpleName())
                                + ", view="
                                + snap.view()
                                + ", nodes="
                                + snap.nodes().size()
                                + ", sp="
                                + snap.combatSpTotal()
                                + "/"
                                + snap.lifeSpTotal()
                                + "/"
                                + snap.jobSpTotal()
                                + ")");
            }
            return;
        }
        if (treeScreen.findNodeForTest("combat_core") == null) {
            throw new IllegalStateException("Expected combat_core in combat view");
        }
        if (initialRespecStage == 0) {
            if (!waitAndRespecInitialPool(
                    snap, "combat", "combatSp", snap.combatSp(), snap.combatSpTotal())) {
                return;
            }
            initialRespecStage = 1;
            respecSent = false;
            subTicks = 0;
        }
        if (initialRespecStage == 1) {
            if (!waitAndRespecInitialPool(
                    snap, "life", "lifeSp", snap.lifeSp(), snap.lifeSpTotal())) {
                return;
            }
            initialRespecStage = 2;
            respecSent = false;
            subTicks = 0;
        }
        float fitZoom =
                CanvasViewport.fitZoomForBounds(
                        snap.nodes(), treeScreen.width, Math.max(80, treeScreen.height - 70));
        treeScreen.setCameraForTest(0.0, 0.0, fitZoom);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-rune-tree-combat-360.png");
        recordPass(
                "rune_tree_combat_360",
                "nodes=" + snap.nodes().size() + " combatSp=" + snap.combatSp() + "/" + snap.combatSpTotal(),
                now);
        prepareUnlockPath(snap, "ks_soul_tyrant");
        phase = Phase.UNLOCK_SOUL_TYRANT_PATH;
    }

    private boolean waitAndRespecInitialPool(
            TreeSnapshot snap, String pool, String spLabel, int currentSp, int totalSp) {
        if (currentSp >= totalSp) {
            return true;
        }
        if (!respecSent) {
            if (snap.inCombat()) {
                subTicks++;
                if (subTicks > 220) {
                    throw new IllegalStateException(
                            "Timed out waiting for !inCombat before initial RESPEC:"
                                    + pool
                                    + " ("
                                    + spLabel
                                    + "="
                                    + currentSp
                                    + ", total="
                                    + totalSp
                                    + ", inCombat="
                                    + snap.inCombat()
                                    + ", notice="
                                    + snap.notice()
                                    + ")");
                }
                return false;
            }
            CombatTreeNetworking.respecPool(pool);
            respecSent = true;
            subTicks = 0;
            tickWait = 3;
            return false;
        }
        subTicks++;
        if (subTicks == 25 && !snap.inCombat()) {
            CombatTreeNetworking.respecPool(pool);
        }
        if (subTicks > 65) {
            throw new IllegalStateException(
                    "Initial RESPEC:"
                            + pool
                            + " did not refund "
                            + pool
                            + " SP ("
                            + spLabel
                            + "="
                            + currentSp
                            + ", total="
                            + totalSp
                            + ", inCombat="
                            + snap.inCombat()
                            + ", notice="
                            + snap.notice()
                            + ")");
        }
        return false;
    }

    private void tickUnlockPath(Minecraft client, String targetId, Phase nextPhase) {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        if (pendingUnlockIndex >= pendingUnlockPath.size()) {
            TreeNodeView target = findNode(snap, targetId);
            if (target == null || !target.unlocked() || !target.equipped()) {
                throw new IllegalStateException("Target node not unlocked+equipped: " + targetId);
            }
            subTicks = 0;
            tickWait = 2;
            phase = nextPhase;
            return;
        }
        String nodeId = pendingUnlockPath.get(pendingUnlockIndex);
        TreeNodeView node = findNode(snap, nodeId);
        if (node != null && node.unlocked()) {
            pendingUnlockIndex++;
            unlockSentForStep = false;
            subTicks = 0;
            return;
        }
        if (!unlockSentForStep) {
            if (!CombatTreeNetworking.unlockNode(nodeId)) {
                throw new IllegalStateException("Failed to send UNLOCK:" + nodeId);
            }
            unlockSentForStep = true;
            subTicks = 0;
            return;
        }
        subTicks++;
        if (subTicks == 20) {
            CombatTreeNetworking.unlockNode(nodeId);
        }
        if (subTicks > 45) {
            throw new IllegalStateException(
                    "Timed out unlocking " + nodeId + " on path to " + targetId + " (notice=" + snap.notice() + ")");
        }
    }

    private void tickSoulTyrantTooltipShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof CombatRuneTreeScreen treeScreen)) {
            throw new IllegalStateException("CombatRuneTreeScreen closed unexpectedly before tooltip shot");
        }
        TreeNodeView target = treeScreen.findNodeForTest("ks_soul_tyrant");
        if (target == null) {
            throw new IllegalStateException("ks_soul_tyrant missing from combat tree snapshot");
        }
        treeScreen.setCameraForTest(-target.x(), -target.y(), 0.90f);
        treeScreen.setTestCursorForTest(treeScreen.width * 0.5, treeScreen.canvasCenterY());
        if (!"ks_soul_tyrant".equals(treeScreen.hoveredNodeId())) {
            subTicks++;
            if (subTicks > 12) {
                throw new IllegalStateException(
                        "Tooltip did not hover ks_soul_tyrant (hovered=" + treeScreen.hoveredNodeId() + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "02-rune-tree-soul-keystone-toggle.png");
        treeScreen.setTestCursorForTest(null, null);
        toggleSent = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SOUL_TYRANT_TOGGLE_OFF;
    }

    private void tickSoulTyrantToggleOff() {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        TreeNodeView node = findNode(snap, "ks_soul_tyrant");
        if (node == null || !node.unlocked()) {
            throw new IllegalStateException("ks_soul_tyrant must remain unlocked during toggle test");
        }
        if (!node.equipped()) {
            toggleSent = false;
            subTicks = 0;
            tickWait = 2;
            phase = Phase.SOUL_TYRANT_TOGGLE_ON;
            return;
        }
        if (!toggleSent) {
            if (Minecraft.getInstance().gui.screen() instanceof CombatRuneTreeScreen treeScreen) {
                treeScreen.clickNodeByIdForTest("ks_soul_tyrant");
            } else {
                CombatTreeNetworking.toggleNode("ks_soul_tyrant");
            }
            toggleSent = true;
            subTicks = 0;
            return;
        }
        subTicks++;
        if (subTicks == 20) {
            CombatTreeNetworking.toggleNode("ks_soul_tyrant");
        }
        if (subTicks > 45) {
            throw new IllegalStateException("ks_soul_tyrant did not toggle OFF (notice=" + snap.notice() + ")");
        }
    }

    private void tickSoulTyrantToggleOn(long now) {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        TreeNodeView node = findNode(snap, "ks_soul_tyrant");
        if (node != null && node.unlocked() && node.equipped()) {
            recordPass(
                    "soul_keystone_tooltip_and_toggle",
                    "ks_soul_tyrant unlocked=true equipped OFF->ON verified",
                    now);
            viewSwitchSent = false;
            subTicks = 0;
            tickWait = 2;
            phase = Phase.SWITCH_LIFE_VIEW_WAIT;
            return;
        }
        if (!toggleSent) {
            if (Minecraft.getInstance().gui.screen() instanceof CombatRuneTreeScreen treeScreen) {
                treeScreen.clickNodeByIdForTest("ks_soul_tyrant");
            } else {
                CombatTreeNetworking.toggleNode("ks_soul_tyrant");
            }
            toggleSent = true;
            subTicks = 0;
            return;
        }
        subTicks++;
        if (subTicks == 20) {
            CombatTreeNetworking.toggleNode("ks_soul_tyrant");
        }
        if (subTicks > 45) {
            throw new IllegalStateException("ks_soul_tyrant did not toggle back ON (notice=" + snap.notice() + ")");
        }
    }

    private void tickSwitchLifeViewWait() {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        if ("life".equalsIgnoreCase(snap.view()) && snap.nodes().size() >= 70) {
            prepareUnlockPath(snap, "ks_sky_architect");
            phase = Phase.UNLOCK_LIFE_ARCHITECT_PATH;
            return;
        }
        if (!viewSwitchSent) {
            CombatTreeNetworking.switchView("life");
            viewSwitchSent = true;
            subTicks = 0;
            return;
        }
        subTicks++;
        if (subTicks == 20) {
            CombatTreeNetworking.switchView("life");
        }
        if (subTicks > 45) {
            throw new IllegalStateException("Failed to switch to 73-node life view (view=" + snap.view() + ")");
        }
    }

    private void tickUnlockLifeArchitect(Minecraft client, long now) {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        if (pendingUnlockIndex < pendingUnlockPath.size()) {
            tickUnlockPath(client, "ks_sky_architect", Phase.UNLOCK_LIFE_ARCHITECT_PATH);
            return;
        }
        TreeNodeView target = findNode(snap, "ks_sky_architect");
        if (target == null || !target.unlocked() || !target.equipped()) {
            throw new IllegalStateException("ks_sky_architect not unlocked+equipped");
        }
        if (client.gui.screen() instanceof CombatRuneTreeScreen treeScreen) {
            float fit = CanvasViewport.fitZoomForBounds(snap.nodes(), treeScreen.width, Math.max(80, treeScreen.height - 70));
            treeScreen.setCameraForTest(0.0, 0.0, fit);
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "03-rune-tree-life-360.png");
        recordPass(
                "rune_tree_life_360",
                "nodes=" + snap.nodes().size() + " ks_sky_architect unlocked",
                now);
        commandSent = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SWITCH_NECRO_JOB_WAIT;
    }

    private void tickSwitchNecroJobWait(Minecraft client) {
        CombatStateSnapshot hud = CombatHudState.get().snapshot().orElseThrow();
        if ("necromancer".equalsIgnoreCase(hud.job())) {
            if (!necroXpSent) {
                sendCommand(client, "combat runexp job 120000");
                necroXpSent = true;
            }
            viewSwitchSent = false;
            necroRespecSent = false;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.SWITCH_NECRO_VIEW_WAIT;
            return;
        }
        if (!commandSent) {
            sendCommand(client, "combat class necromancer");
            necroXpSent = false;
            commandSent = true;
            subTicks = 0;
            return;
        }
        subTicks++;
        if (subTicks == 20) {
            sendCommand(client, "combat class necromancer");
        }
        if (subTicks > 45) {
            throw new IllegalStateException("Failed to switch job to necromancer (job=" + hud.job() + ")");
        }
    }

    private void tickSwitchNecroViewWait() {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        if (!"necromancer".equalsIgnoreCase(snap.view())
                || snap.nodes().size() < 50
                || snap.jobSpTotal() < 15) {
            if (!viewSwitchSent) {
                CombatTreeNetworking.switchView("necromancer");
                viewSwitchSent = true;
                subTicks = 0;
                return;
            }
            subTicks++;
            if (subTicks == 20) {
                CombatTreeNetworking.switchView("necromancer");
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "Failed to switch to necromancer view with >=15 job SP (view="
                                + snap.view()
                                + ", jobSpTotal="
                                + snap.jobSpTotal()
                                + ")");
            }
            return;
        }
        if (snap.jobSp() < snap.jobSpTotal()) {
            if (!necroRespecSent) {
                CombatTreeNetworking.respecPool("job:necromancer");
                necroRespecSent = true;
                subTicks = 0;
                tickWait = 3;
                return;
            }
            subTicks++;
            if (subTicks == 25) {
                CombatTreeNetworking.respecPool("job:necromancer");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Failed to respec job:necromancer before unlock");
            }
            return;
        }
        necroSecondKeystonePrepared = false;
        prepareUnlockPath(snap, "necromancer_ks_legion_lord");
        phase = Phase.UNLOCK_NECRO_LEGION_PATH;
    }

    private void tickUnlockNecroLegion(Minecraft client, long now) {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        if (pendingUnlockIndex < pendingUnlockPath.size()) {
            String activeTarget = necroSecondKeystonePrepared ? "necromancer_ks_bone_sovereign" : "necromancer_ks_legion_lord";
            tickUnlockPath(client, activeTarget, Phase.UNLOCK_NECRO_LEGION_PATH);
            return;
        }
        TreeNodeView target = findNode(snap, "necromancer_ks_legion_lord");
        if (target == null || !target.unlocked() || !target.equipped()) {
            throw new IllegalStateException("necromancer_ks_legion_lord not unlocked+equipped");
        }
        if (!necroSecondKeystonePrepared) {
            necroSecondKeystonePrepared = true;
            TreeNodeView boneSov = findNode(snap, "necromancer_ks_bone_sovereign");
            if (boneSov != null && !(boneSov.unlocked() && boneSov.equipped())) {
                prepareUnlockPath(snap, "necromancer_ks_bone_sovereign");
                return;
            }
        }
        TreeNodeView boneSov = findNode(snap, "necromancer_ks_bone_sovereign");
        if (boneSov == null || !boneSov.unlocked() || !boneSov.equipped()) {
            throw new IllegalStateException("necromancer_ks_bone_sovereign not unlocked+equipped");
        }
        if (client.gui.screen() instanceof CombatRuneTreeScreen treeScreen) {
            treeScreen.setCameraForTest(-target.x() * 0.5, -target.y() * 0.5, 0.55f);
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "04-rune-tree-job-necromancer.png");
        recordPass(
                "rune_tree_job_necromancer",
                "nodes=" + snap.nodes().size() + " necromancer_ks_legion_lord unlocked",
                now);
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        inventoryOverlayStage = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.OPEN_INVENTORY_OVERLAY_SHOT;
    }

    private void tickOpenInventoryOverlayShot(Minecraft client, long now) {
        if (!CombatRuneTreeState.get().hasSummaryLines()) {
            throw new IllegalStateException("CombatRuneTreeState summaryLines empty before inventory overlay shot");
        }
        LocalPlayer player = client.player;
        if (player == null) {
            throw new IllegalStateException("LocalPlayer null before inventory overlay shot");
        }
        switch (inventoryOverlayStage) {
            case 0 -> {
                if (client.gui.screen() != null) {
                    client.gui.setScreen(null);
                }
                CombatClientSettings.get().setShowInventoryStatsOverlay(true);
                player.getInventory().setSelectedSlot(0);
                sendCommand(client, "effect clear " + user);
                sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
                sendCommand(client, "item replace entity " + user + " hotbar.1 with minecraft:air");
                armorGrantIndex = 0;
                inventoryOverlayStage = 1;
                subTicks = 0;
                tickWait = 2;
            }
            case 1 -> {
                ArmorGrantStep step = ARMOR_GRANT_STEPS.get(armorGrantIndex);
                sendCommand(client, "item replace entity " + user + " hotbar.1 with minecraft:air");
                sendCommand(
                        client,
                        "fuguenchant give "
                                + step.material()
                                + " "
                                + step.enchant()
                                + " "
                                + step.level()
                                + " "
                                + user);
                inventoryOverlayStage = 2;
                tickWait = 2;
            }
            case 2 -> {
                ArmorGrantStep step = ARMOR_GRANT_STEPS.get(armorGrantIndex);
                sendCommand(
                        client,
                        "item replace entity "
                                + user
                                + " "
                                + step.armorSlot()
                                + " from entity "
                                + user
                                + " hotbar.1");
                sendCommand(client, "item replace entity " + user + " hotbar.1 with minecraft:air");
                armorGrantIndex++;
                inventoryOverlayStage = armorGrantIndex < ARMOR_GRANT_STEPS.size() ? 1 : 3;
                tickWait = 2;
            }
            case 3 -> {
                player.getInventory().setSelectedSlot(0);
                sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:fishing_rod");
                inventoryOverlayStage = 4;
                tickWait = 2;
            }
            case 4 -> {
                player.getInventory().setSelectedSlot(0);
                sendCommand(client, "enchant " + user + " luck_of_the_sea 3");
                sendCommand(client, "enchant " + user + " lure 3");
                inventoryOverlayStage = 5;
                tickWait = 2;
            }
            case 5 -> {
                player.getInventory().setSelectedSlot(0);
                sendCommand(
                        client,
                        "item replace entity " + user + " weapon.offhand from entity " + user + " hotbar.0");
                inventoryOverlayStage = 6;
                tickWait = 2;
            }
            case 6 -> {
                player.getInventory().setSelectedSlot(0);
                sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
                inventoryOverlayStage = 7;
                tickWait = 2;
            }
            case 7 -> {
                player.getInventory().setSelectedSlot(0);
                sendCommand(client, "enchant " + user + " sharpness 5");
                sendCommand(client, "enchant " + user + " fire_aspect 2");
                sendCommand(client, "enchant " + user + " knockback 2");
                sendCommand(client, "enchant " + user + " sweeping_edge 3");
                sendCommand(client, "enchant " + user + " looting 3");
                sendCommand(client, "effect clear " + user);
                inventoryOverlayStage = 8;
                subTicks = 0;
                tickWait = 4;
            }
            case 8 -> {
                int equipLineCount = CompanionHudState.get().equipPanelLines().size();
                if (!hasFullEquipEnchantOverlay() || !player.getActiveEffects().isEmpty()) {
                    subTicks++;
                    if (subTicks > 60) {
                        throw new IllegalStateException(
                                "Inventory overlay prerequisites not ready (hasFullEquip="
                                        + hasFullEquipEnchantOverlay()
                                        + ", activeEffects="
                                        + player.getActiveEffects().size()
                                        + ", equipLines="
                                        + equipLineCount
                                        + ")");
                    }
                    return;
                }
                client.gui.setScreen(new InventoryScreen(player));
                inventoryOverlayStage = 9;
                subTicks = 0;
                tickWait = 4;
            }
            case 9 -> {
                if (!(client.gui.screen() instanceof InventoryScreen)) {
                    client.gui.setScreen(new InventoryScreen(player));
                    tickWait = 4;
                    return;
                }
                if (!hasFullEquipEnchantOverlay()) {
                    throw new IllegalStateException(
                            "Full equip enchant overlay not ready before 05 shot (lines="
                                    + CompanionHudState.get().equipPanelLines().size()
                                    + ")");
                }
                clearVanillaToasts(client);
                clearClientChat(client);
                captureScreenshot(client, "05-inventory-rune-buff-debuff.png");
                recordPass(
                        "inventory_rune_buff_debuff",
                        "summaryLines="
                                + CombatRuneTreeState.get().summaryLines().size()
                                + " effects="
                                + player.getActiveEffects().size()
                                + " equipLines="
                                + CompanionHudState.get().equipPanelLines().size(),
                        now);
                client.gui.setScreen(null);
                sendCommand(client, "effect give " + user + " resistance 600 4 true");
                sendCommand(client, "effect give " + user + " regeneration 600 2 true");
                sendCommand(client, "effect give " + user + " speed 120 0 false");
                sendCommand(client, "effect give " + user + " strength 120 0 false");
                inventoryOverlayStage = 10;
                subTicks = 0;
                tickWait = 4;
            }
            case 10 -> {
                if (player.getActiveEffects().size() < 4) {
                    subTicks++;
                    if (subTicks > 60) {
                        throw new IllegalStateException(
                                "Expected >=4 active effects for 05b shot (actual="
                                        + player.getActiveEffects().size()
                                        + ")");
                    }
                    return;
                }
                client.gui.setScreen(new InventoryScreen(player));
                inventoryOverlayStage = 11;
                subTicks = 0;
                tickWait = 4;
            }
            case 11 -> {
                if (!(client.gui.screen() instanceof InventoryScreen invScreen)) {
                    client.gui.setScreen(new InventoryScreen(player));
                    tickWait = 4;
                    return;
                }
                if (!hasFullEquipEnchantOverlay()) {
                    throw new IllegalStateException(
                            "Full equip enchant overlay not ready before 05b shot (lines="
                                    + CompanionHudState.get().equipPanelLines().size()
                                    + ")");
                }
                clearVanillaToasts(client);
                clearClientChat(client);
                captureScreenshot(client, "05b-inventory-enchant-rune-potions4.png");
                recordPass(
                        "inventory_enchant_rune_potions4",
                        "summaryLines="
                                + CombatRuneTreeState.get().summaryLines().size()
                                + " effects="
                                + player.getActiveEffects().size()
                                + " equipLines="
                                + CompanionHudState.get().equipPanelLines().size(),
                        now);
                Button toggleBtn = findButtonByExactLabel(invScreen, "数値: ON");
                if (toggleBtn == null) {
                    throw new IllegalStateException(
                            "Expected '数値: ON' toggle button on InventoryScreen");
                }
                Button combatBtn = findButtonByExactLabel(invScreen, "⚔ 戦闘画面");
                if (combatBtn == null) {
                    throw new IllegalStateException(
                            "Expected '⚔ 戦闘画面' button on InventoryScreen");
                }
                pressButton(toggleBtn);
                if (CombatClientSettings.get().showInventoryStatsOverlay()) {
                    throw new IllegalStateException(
                            "Expected showInventoryStatsOverlay=false after pressing '数値: ON'");
                }
                if (!"数値: OFF".equals(toggleBtn.getMessage().getString())) {
                    throw new IllegalStateException(
                            "Expected toggle button label '数値: OFF', got: "
                                    + toggleBtn.getMessage().getString());
                }
                inventoryOverlayStage = 12;
                tickWait = 4;
            }
            case 12 -> {
                if (!(client.gui.screen() instanceof InventoryScreen invScreen)) {
                    throw new IllegalStateException(
                            "InventoryScreen closed unexpectedly before 05c OFF shot");
                }
                if (CombatClientSettings.get().showInventoryStatsOverlay()) {
                    throw new IllegalStateException(
                            "Expected showInventoryStatsOverlay=false before 05c shot");
                }
                Button toggleBtn = findButtonByExactLabel(invScreen, "数値: OFF");
                if (toggleBtn == null) {
                    throw new IllegalStateException(
                            "Expected '数値: OFF' toggle button before 05c shot");
                }
                clearVanillaToasts(client);
                clearClientChat(client);
                captureScreenshot(client, "05c-inventory-stats-toggle-off.png");
                pressButton(toggleBtn);
                if (!CombatClientSettings.get().showInventoryStatsOverlay()) {
                    throw new IllegalStateException(
                            "Expected showInventoryStatsOverlay=true after pressing '数値: OFF'");
                }
                if (!"数値: ON".equals(toggleBtn.getMessage().getString())) {
                    throw new IllegalStateException(
                            "Expected toggle button label '数値: ON' after toggling back, got: "
                                    + toggleBtn.getMessage().getString());
                }
                recordPass(
                        "inventory_stats_toggle_off_on",
                        "ON->OFF->ON verified, 05c captured",
                        now);
                client.gui.setScreen(null);
                sendCommand(client, "effect clear " + user + " speed");
                sendCommand(client, "effect clear " + user + " strength");
                sendCommand(client, "item replace entity " + user + " armor.head with minecraft:air");
                sendCommand(client, "item replace entity " + user + " armor.chest with minecraft:air");
                sendCommand(client, "item replace entity " + user + " armor.legs with minecraft:air");
                sendCommand(client, "item replace entity " + user + " armor.feet with minecraft:air");
                sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:air");
                sendCommand(client, "item replace entity " + user + " hotbar.1 with minecraft:air");
                sentModeToggle = false;
                sentDummyCmd = false;
                subTicks = 0;
                tickWait = 2;
                phase = Phase.DUMMY_SETUP_WAIT;
            }
            default -> throw new IllegalStateException("Unexpected inventoryOverlayStage=" + inventoryOverlayStage);
        }
    }

    private static boolean hasPopulatedEnchantOverlay() {
        List<String> lines = CompanionHudState.get().equipPanelLines();
        if (lines.isEmpty()) {
            return false;
        }
        for (String line : lines) {
            if (line != null && line.contains("エンチャ付き装備なし")) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasFullEquipEnchantOverlay() {
        if (!hasPopulatedEnchantOverlay()) {
            return false;
        }
        List<String> lines = CompanionHudState.get().equipPanelLines();
        if (lines.size() < 12) {
            return false;
        }
        boolean hasArmorEnchant = false;
        boolean hasSwordEnchant = false;
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            if (line.contains("防護") || lower.contains("protection")) {
                hasArmorEnchant = true;
            }
            if (line.contains("ダメージ増加") || lower.contains("sharpness")) {
                hasSwordEnchant = true;
            }
        }
        return hasArmorEnchant && hasSwordEnchant;
    }

    private void tickDummySetupWait(Minecraft client) {
        LocalPlayer player = client.player;
        ArmorStand existing = findNearestDummyEntity(client, player);
        if (existing != null) {
            targetDummy = existing;
            sentModeToggle = false;
            sentSkillGrantCmd = false;
            subTicks = 0;
            phase = Phase.NECRO_COMBAT_SETUP;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                sendCommand(client, "combat mode life");
                sentModeToggle = true;
            }
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Failed to enter LIFE mode to place dummy");
            }
            return;
        }
        int slot = findDummyItemSlot(player);
        if (slot >= 0) {
            int hotbar = slot <= 8 ? slot : 8;
            if (slot > 8) {
                int menuSlot = findMenuSlotForInventoryIndex(player, slot);
                client.gameMode.handleContainerInput(
                        player.inventoryMenu.containerId, menuSlot, hotbar, ContainerInput.SWAP, player);
            }
            player.getInventory().setSelectedSlot(hotbar);
            BlockPos under = player.blockPosition().relative(player.getDirection(), 2).below();
            Vec3 hitPos = Vec3.atCenterOf(under).add(0.0, 0.5, 0.0);
            BlockPos targetBlock =
                    Math.abs(player.getX() - ARENA_X) < 15.0 ? DUMMY_BASE_POS : under;
            Vec3 targetVec =
                    Math.abs(player.getX() - ARENA_X) < 15.0
                            ? new Vec3(10000.5, 150.0, 10003.5)
                            : hitPos;
            aimAt(player, targetVec);
            client.gameMode.useItemOn(
                    player,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(targetVec, Direction.UP, targetBlock, false));
            tickWait = 4;
            subTicks++;
            if (subTicks > 10) {
                throw new IllegalStateException("Training dummy did not appear after placement");
            }
            return;
        }
        if (!sentDummyCmd) {
            dummyItemsBefore = countDummyItems(player);
            // B-238: /combat dummy is a paid 2-step purchase; bots use the admin grant path.
            sendCommand(client, "combat admin dummy " + user);
            sentDummyCmd = true;
            subTicks = 0;
            return;
        }
        subTicks++;
        if (subTicks > 40 && countDummyItems(player) <= dummyItemsBefore) {
            throw new IllegalStateException("Training dummy item not granted by /combat admin dummy");
        }
    }

    private void tickNecroCombatSetup(Minecraft client) {
        LocalPlayer player = client.player;
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        player.getInventory().setSelectedSlot(0);
        if (!player.getInventory().getItem(0).is(Items.NETHERITE_HOE)) {
            sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:netherite_hoe");
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to equip netherite_hoe");
            }
            tickWait = 2;
            return;
        }
        if (findSkillSlot(snap, "necromancer_summon") < 0) {
            if (!sentSkillGrantCmd) {
                int targetSlot = findFreeLoadoutSlot(snap);
                sendCommand(client, "elite give necromancer_summon 1 common");
                sendCommand(client, "combat migrate");
                sendCommand(client, "loadout set " + targetSlot + " necromancer_summon");
                sentSkillGrantCmd = true;
                tickWait = 5;
                subTicks = 0;
                return;
            }
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("necromancer_summon missing in loadout");
            }
            return;
        }
        if (!CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                sendCommand(client, "combat mode combat");
                sentModeToggle = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks == 25) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Failed to enter COMBAT mode");
            }
            return;
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        positionFacingDummy(client);
        sendCommand(client, "elite souls 20");
        soulBaseline = -1;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SOUL_REGEN_SET_WAIT;
    }

    private void tickSoulRegenSetWait(Minecraft client) {
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (snap.souls() <= 25) {
            soulBaseline = snap.souls();
            subTicks = 0;
            phase = Phase.SOUL_REGEN_OBSERVE_WAIT;
            return;
        }
        subTicks++;
        if (subTicks == 15) {
            sendCommand(client, "elite souls 20");
        }
        if (subTicks > 40) {
            throw new IllegalStateException("Souls did not settle near 20 (souls=" + snap.souls() + ")");
        }
    }

    private void tickSoulRegenObserveWait(Minecraft client, long now) {
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (snap.souls() > soulBaseline) {
            soulRegenObserved = true;
            recordPass(
                    "soul_natural_regen",
                    "souls " + soulBaseline + "->" + snap.souls(),
                    now);
            sendCommand(client, "elite souls 100");
            subTicks = 0;
            tickWait = 3;
            phase = Phase.LEGION_SUMMON_FIRST;
            return;
        }
        subTicks++;
        if (subTicks > 120) {
            throw new IllegalStateException(
                    "Soul natural regen did not tick upward from " + soulBaseline + " (now=" + snap.souls() + ")");
        }
    }

    private void tickLegionSummonFirst(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        int slot = requireSkillSlot(snap, "necromancer_summon");
        List<LivingEntity> minions = findNearbyMinions(client, client.player);
        if (minions.isEmpty()) {
            if (subTicks == 0 || subTicks == 20) {
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(slot);
                lastCastAtMs = System.currentTimeMillis();
                lastCombatActionMs = lastCastAtMs;
            }
            subTicks++;
            if (subTicks > 55) {
                throw new IllegalStateException("First necromancer_summon did not spawn minions");
            }
            return;
        }
        maxMinionsObserved = Math.max(maxMinionsObserved, minions.size());
        subTicks = 0;
        tickWait = 2;
        phase = Phase.LEGION_SUMMON_SECOND;
    }

    private void tickLegionSummonSecond(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        int slot = requireSkillSlot(snap, "necromancer_summon");
        List<LivingEntity> minions = findNearbyMinions(client, client.player);
        maxMinionsObserved = Math.max(maxMinionsObserved, minions.size());
        if (maxMinionsObserved > 4) {
            subTicks = 0;
            tickWait = 2;
            phase = Phase.LEGION_VERIFY_SHOT;
            return;
        }
        long nowMs = System.currentTimeMillis();
        long remCd = CombatHudState.get().remainingCdMs(slot, nowMs);
        if (remCd <= 0L && nowMs - lastCastAtMs >= 500L) {
            if (snap.souls() < 30) {
                sendCommand(client, "elite souls 100");
            }
            CombatNetworking.triggerSkill(slot);
            lastCastAtMs = nowMs;
            lastCombatActionMs = nowMs;
        }
        subTicks++;
        if (subTicks > 400) {
            throw new IllegalStateException(
                    "Repeated necromancer_summon did not exceed 4 minions (observed=" + maxMinionsObserved + ")");
        }
    }

    private void tickLegionVerifyShot(Minecraft client, long now) {
        aimAtDummy(client.player);
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "06-live-soul-regen-and-legion.png");
        recordPass(
                "live_soul_regen_and_legion",
                "soulRegen=" + soulRegenObserved + " minions=" + maxMinionsObserved,
                now);
        sentModeToggle = false;
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLEANUP_LIFE_DESPAWN;
    }

    private void tickCleanupLifeDespawn(Minecraft client) {
        if (CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                sendCommand(client, "combat mode life");
                sentModeToggle = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Failed to return to LIFE mode during cleanup");
            }
            return;
        }
        List<LivingEntity> remaining = findNearbyMinions(client, client.player);
        if (!remaining.isEmpty()) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Minions did not despawn in LIFE mode (remaining=" + remaining.size() + ")");
            }
            return;
        }
        long nowMs = System.currentTimeMillis();
        TreeSnapshot treeSnap = CombatRuneTreeState.get().snapshot();
        if (nowMs - lastCombatActionMs < 9_500L || treeSnap.inCombat()) {
            subTicks++;
            if (subTicks > 260) {
                throw new IllegalStateException("Timed out waiting for inCombat window to clear before respec");
            }
            return;
        }
        cleanupRespecStage = 0;
        respecSent = false;
        commandSent = false;
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLEANUP_RESPEC_AND_HUNTER;
    }

    private void tickCleanupRespecAndHunter(Minecraft client, long now) throws IOException {
        TreeSnapshot snap = CombatRuneTreeState.get().snapshot();
        if (cleanupRespecStage == 0) {
            if (snap.combatSp() < snap.combatSpTotal()) {
                if (!respecSent) {
                    CombatTreeNetworking.respecPool("combat");
                    respecSent = true;
                    subTicks = 0;
                    tickWait = 3;
                    return;
                }
                subTicks++;
                if (subTicks == 25) {
                    CombatTreeNetworking.respecPool("combat");
                }
                if (subTicks > 55) {
                    throw new IllegalStateException(
                            "RESPEC:combat failed during cleanup (sp="
                                    + snap.combatSp()
                                    + "/"
                                    + snap.combatSpTotal()
                                    + ", notice="
                                    + snap.notice()
                                    + ")");
                }
                return;
            }
            cleanupRespecStage = 1;
            respecSent = false;
            subTicks = 0;
            tickWait = 3;
            return;
        }
        if (cleanupRespecStage == 1) {
            if (snap.lifeSp() < snap.lifeSpTotal()) {
                if (!respecSent) {
                    CombatTreeNetworking.respecPool("life");
                    respecSent = true;
                    subTicks = 0;
                    tickWait = 3;
                    return;
                }
                subTicks++;
                if (subTicks == 25) {
                    CombatTreeNetworking.respecPool("life");
                }
                if (subTicks > 55) {
                    throw new IllegalStateException(
                            "RESPEC:life failed during cleanup (sp="
                                    + snap.lifeSp()
                                    + "/"
                                    + snap.lifeSpTotal()
                                    + ", notice="
                                    + snap.notice()
                                    + ")");
                }
                return;
            }
            cleanupRespecStage = 2;
            respecSent = false;
            subTicks = 0;
            tickWait = 3;
            return;
        }
        if (cleanupRespecStage == 2) {
            if (snap.jobSp() < snap.jobSpTotal()) {
                if (!respecSent) {
                    CombatTreeNetworking.respecPool("job:necromancer");
                    respecSent = true;
                    subTicks = 0;
                    tickWait = 3;
                    return;
                }
                subTicks++;
                if (subTicks == 25) {
                    CombatTreeNetworking.respecPool("job:necromancer");
                }
                if (subTicks > 55) {
                    throw new IllegalStateException(
                            "RESPEC:job:necromancer failed during cleanup (sp="
                                    + snap.jobSp()
                                    + "/"
                                    + snap.jobSpTotal()
                                    + ", notice="
                                    + snap.notice()
                                    + ")");
                }
                return;
            }
            cleanupRespecStage = 3;
            subTicks = 0;
        }
        CombatStateSnapshot hud = CombatHudState.get().snapshot().orElseThrow();
        if (!"hunter".equalsIgnoreCase(hud.job())) {
            if (!commandSent) {
                sendCommand(client, "combat class hunter");
                sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
                client.player.getInventory().setSelectedSlot(0);
                commandSent = true;
            }
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Failed to restore hunter during cleanup");
            }
            return;
        }
        if (snap.combatSp() != snap.combatSpTotal()
                || snap.lifeSp() != snap.lifeSpTotal()
                || snap.jobSp() != snap.jobSpTotal()) {
            throw new IllegalStateException(
                    "Cleanup pool refund check failed: combat="
                            + snap.combatSp()
                            + "/"
                            + snap.combatSpTotal()
                            + " life="
                            + snap.lifeSp()
                            + "/"
                            + snap.lifeSpTotal()
                            + " job="
                            + snap.jobSp()
                            + "/"
                            + snap.jobSpTotal());
        }
        recordPass(
                "cleanup_respec_and_hunter",
                "respec all 3 pools verified ("
                        + snap.combatSp()
                        + "/"
                        + snap.lifeSp()
                        + "/"
                        + snap.jobSp()
                        + ") + restored hunter",
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private void prepareUnlockPath(TreeSnapshot snap, String targetId) {
        pendingUnlockPath = computeShortestUnlockPath(snap, targetId);
        pendingUnlockIndex = 0;
        unlockSentForStep = false;
        subTicks = 0;
    }

    private static List<String> computeShortestUnlockPath(TreeSnapshot snap, String targetId) {
        Map<String, TreeNodeView> byId = new LinkedHashMap<>();
        Map<String, List<String>> children = new HashMap<>();
        for (TreeNodeView node : snap.nodes()) {
            byId.put(node.id(), node);
        }
        TreeNodeView target = byId.get(targetId);
        if (target == null) {
            throw new IllegalStateException("Target node missing from view " + snap.view() + ": " + targetId);
        }
        if (target.unlocked()) {
            return List.of();
        }
        for (TreeNodeView node : snap.nodes()) {
            for (String reqId : node.req()) {
                children.computeIfAbsent(reqId, ignored -> new ArrayList<>()).add(node.id());
            }
        }
        ArrayDeque<String> queue = new ArrayDeque<>();
        Map<String, String> parent = new HashMap<>();
        Set<String> visited = new HashSet<>();
        for (TreeNodeView node : snap.nodes()) {
            if (node.unlocked()) {
                queue.add(node.id());
                visited.add(node.id());
            }
        }
        boolean found = false;
        while (!queue.isEmpty() && !found) {
            String cur = queue.poll();
            for (String next : children.getOrDefault(cur, List.of())) {
                if (visited.add(next)) {
                    parent.put(next, cur);
                    if (next.equals(targetId)) {
                        found = true;
                        break;
                    }
                    queue.add(next);
                }
            }
        }
        if (!found) {
            throw new IllegalStateException("No prerequisite path from unlocked nodes to " + targetId);
        }
        List<String> path = new ArrayList<>();
        String cur = targetId;
        while (cur != null) {
            TreeNodeView node = byId.get(cur);
            if (node != null && !node.unlocked()) {
                path.add(cur);
            }
            cur = parent.get(cur);
        }
        Collections.reverse(path);
        return List.copyOf(path);
    }

    private static TreeNodeView findNode(TreeSnapshot snap, String id) {
        for (TreeNodeView node : snap.nodes()) {
            if (id.equals(node.id())) {
                return node;
            }
        }
        return null;
    }

    private void positionFacingDummy(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null) {
            return;
        }
        double dist = player.position().distanceTo(targetDummy.position());
        if ((dist > 4.2 || dist < 2.0) && Math.abs(player.getX() - ARENA_X) < 15.0) {
            sendCommand(client, "tp " + user + " 10000.5 150 10000.3 0 0");
        }
        aimAtDummy(player);
    }

    private void aimAtDummy(LocalPlayer player) {
        if (player == null || targetDummy == null) {
            return;
        }
        aimAt(player, new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ()));
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) -(Math.atan2(dy, horiz) * (180.0 / Math.PI));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private static int findSkillSlot(CombatStateSnapshot snap, String skillId) {
        for (SkillSlotState s : snap.slots()) {
            if (skillId.equalsIgnoreCase(s.id())) {
                return s.slot();
            }
        }
        return -1;
    }

    private static int requireSkillSlot(CombatStateSnapshot snap, String skillId) {
        int slot = findSkillSlot(snap, skillId);
        if (slot < 0) {
            throw new IllegalStateException("Skill not equipped in loadout: " + skillId);
        }
        return slot;
    }

    private static int findFreeLoadoutSlot(CombatStateSnapshot snap) {
        for (int slot = 0; slot < 6; slot++) {
            boolean occupied = snap.slot(slot).map(s -> !s.id().isEmpty()).orElse(false);
            if (!occupied) {
                return slot + 1;
            }
        }
        return 1;
    }

    private static List<LivingEntity> findNearbyMinions(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return List.of();
        }
        return client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(20.0),
                e -> {
                    if (e.isRemoved() || e == player || e instanceof ArmorStand) {
                        return false;
                    }
                    Component name = e.getCustomName();
                    if (name == null) {
                        return false;
                    }
                    String text = name.getString();
                    return text.contains("死霊従者") || text.contains("冥府の守護者");
                });
    }

    private static int countDummyItems(LocalPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (isDummyItemStack(stack)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static int findDummyItemSlot(LocalPlayer player) {
        for (int i = 0; i < 36; i++) {
            if (isDummyItemStack(player.getInventory().getItem(i))) {
                return i;
            }
        }
        return -1;
    }

    private static int findMenuSlotForInventoryIndex(LocalPlayer player, int invSlot) {
        for (Slot slot : player.inventoryMenu.slots) {
            if (slot.container == player.getInventory() && slot.getContainerSlot() == invSlot) {
                return slot.index;
            }
        }
        return invSlot;
    }

    private static boolean isDummyItemStack(ItemStack stack) {
        return stack != null
                && !stack.isEmpty()
                && stack.is(Items.ARMOR_STAND)
                && stack.getHoverName().getString().contains("訓練かかし");
    }

    private static ArmorStand findNearestDummyEntity(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return null;
        }
        List<ArmorStand> list =
                client.level.getEntitiesOfClass(
                        ArmorStand.class,
                        player.getBoundingBox().inflate(12.0),
                        stand ->
                                !stand.isRemoved()
                                        && stand.hasCustomName()
                                        && stand.getCustomName() != null
                                        && stand.getCustomName().getString().contains("かかし"));
        return list.stream()
                .min(Comparator.comparingDouble(player::distanceToSqr))
                .orElse(null);
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        try {
            CombatClientSettings.get().setShowInventoryStatsOverlay(true);
        } catch (RuntimeException ignored) {
            // Best-effort restore so failed runs do not leave stats hidden in combat.properties
        }
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
                        Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        shutdownClient(client);
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        Path dir = resolveOutDir(client);
        Path outPath = dir.resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(
                                new ScreenshotRecord(
                                        fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) {
            return Path.of(outDirRaw);
        }
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"soulRegenObserved\": ").append(soulRegenObserved).append(",\n");
        sb.append("    \"maxMinionsObserved\": ").append(maxMinionsObserved).append(",\n");
        sb.append("    \"receivedSnapshotAtMs\": ").append(CombatRuneTreeState.get().receivedAtMs()).append("\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(step.name()))
                    .append("\", \"status\": \"")
                    .append(escapeJson(step.status()))
                    .append("\", \"detail\": \"")
                    .append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ")
                    .append(step.durationMs())
                    .append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(shot.name()))
                    .append("\", \"path\": \"")
                    .append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ")
                    .append(shot.bytes())
                    .append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ")
                        || label.contains("拒否")
                        || label.contains("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) {
            client.gui.setScreen(null);
        }
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static Button findButtonByExactLabel(Screen screen, String expectedLabel) {
        if (screen == null || expectedLabel == null) {
            return null;
        }
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button
                    && expectedLabel.equals(button.getMessage().getString())) {
                return button;
            }
        }
        return null;
    }

    private static void pressButton(Button button) {
        double cx = button.getX() + button.getWidth() * 0.5;
        double cy = button.getY() + button.getHeight() * 0.5;
        button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
    }

    private static void clickKey(KeyMapping mapping) {
        KeyMapping.click(mapping.getDefaultKey());
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
