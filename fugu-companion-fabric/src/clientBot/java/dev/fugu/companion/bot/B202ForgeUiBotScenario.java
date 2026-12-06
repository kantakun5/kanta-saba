package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.forge.ForgeAction;
import dev.fugu.companion.client.forge.ForgeClientState;
import dev.fugu.companion.client.forge.ForgeSnapshot;
import dev.fugu.companion.client.forge.ForgeSnapshot.SlotEntry;
import dev.fugu.companion.fabric.client.forge.EnchantForgeScreen;
import dev.fugu.companion.fabric.client.forge.ForgeNetworking;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL screenshot scenario for B-202 Enchant Forge:
 * 1) Stone UI prep (empty)
 * 2) Stone UI prep (selected base + cursed multi-enchant material + odds/cost preview)
 * 3) Live AION 2-style 1-bar tug-of-war forging mid-strike
 * 4) Forge outcome result banner
 * 5) 3rd-person in-world 3D blacksmith hammer + floating anvil items + overhead bar
 * 6) Non-mod /forge classic 54-slot chest GUI
 */
public final class B202ForgeUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;

    private enum Phase {
        WAIT_JOIN,
        BUILD_STAGE,
        OPEN_FORGE_1,
        SHOT_01_EMPTY,
        SELECT_BASE_AND_MAT,
        SHOT_02_SELECTED,
        START_FORGE_1,
        SHOT_03_TUG_MID,
        WAIT_RESULT_1,
        SHOT_04_RESULT,
        START_FORGE_2_FOR_3D,
        WAIT_3D_MOTION,
        SHOT_05_3D_HAMMER,
        WAIT_FORGE_2_FINISH,
        OPEN_CLASSIC,
        SHOT_06_CLASSIC,
        CLEANUP,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}
    private record ScreenshotRecord(String name, String path, long bytes) {}

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();
    private final List<StepResult> steps = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean shotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> shotError = new AtomicReference<>();

    private Phase phase = Phase.WAIT_JOIN;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int baseSlot = -1;
    private int cursedMatSlot = -1;
    private int highLvMatSlot = -1;
    private int motionSeenTicks;
    private int failFlushTicks = -1;

    public B202ForgeUiBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
        if (failFlushTicks >= 0) {
            if (failFlushTicks == 0) {
                failFlushTicks = -1;
                shutdownClient(client);
            } else {
                failFlushTicks--;
            }
            return;
        }
        if (finished) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                throw new IllegalStateException("Timeout at phase=" + phase);
            }
            Throwable err = shotError.getAndSet(null);
            if (err != null) {
                throw new IllegalStateException("Screenshot error: " + err.getMessage(), err);
            }
            if (shotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            tick(client, now);
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (!finished) {
            failAndStop(client, new IllegalStateException("Unexpected disconnect at " + phase));
        }
    }

    private void tick(Minecraft client, long now) throws IOException {
        LocalPlayer player = client.player;
        switch (phase) {
            case WAIT_JOIN -> {
                if (client.level == null || player == null || client.gui.screen() != null) {
                    return;
                }
                subTicks++;
                if (subTicks < 35) {
                    return;
                }
                CompanionHudState.get().setPerformanceDisplayEnabled(false);
                CompanionHudState.get().setClientUpdateNotice("");
                client.options.setCameraType(CameraType.FIRST_PERSON);
                subTicks = 0;
                phase = Phase.BUILD_STAGE;
            }
            case BUILD_STAGE -> {
                sendCmd(client, "time set 4500");
                sendCmd(client, "weather clear");
                sendCmd(client, "clear @s");
                sendCmd(client, "fill 9995 149 9995 10005 149 10005 minecraft:polished_deepslate");
                sendCmd(client, "fill 9995 150 9995 10005 155 10005 minecraft:air");
                sendCmd(client, "fill 9994 150 10004 10005 155 10004 minecraft:spruce_planks");
                sendCmd(client, "fill 9994 150 9996 9994 155 10004 minecraft:spruce_planks");
                sendCmd(client, "setblock 10000 150 10002 minecraft:anvil[facing=north]");
                sendCmd(client, "setblock 9999 150 10003 minecraft:lantern");
                sendCmd(client, "setblock 10002 150 10003 minecraft:lantern");
                sendCmd(client, "setblock 9996 151 10004 minecraft:blast_furnace[facing=north,lit=true]");
                sendCmd(client, "tp @s 9998.5 150 10002.2 -148 -14");
                sendCmd(client, "xp set @s 80 levels");
                sendCmd(client, "fugu asyncreward 150000");
                sendCmd(client, "fuguenchant give netherite_sword sharpness 100 " + user);
                sendCmd(client, "give @s minecraft:enchanted_book[minecraft:stored_enchantments={\"minecraft:sharpness\":5,\"minecraft:efficiency\":5,\"minecraft:binding_curse\":1}]");
                sendCmd(client, "fuguenchant give dirt sharpness 80 " + user);
                tickWait = 25;
                subTicks = 0;
                phase = Phase.OPEN_FORGE_1;
            }
            case OPEN_FORGE_1 -> {
                if (subTicks == 0) {
                    sendCmd(client, "forge open");
                }
                subTicks++;
                if (client.gui.screen() instanceof EnchantForgeScreen screen) {
                    ForgeSnapshot snap = screen.snapshotForTest();
                    if (snap != null && !snap.inventorySlots().isEmpty()) {
                        clearChat(client);
                        recordPass("open_forge", "slots=" + snap.inventorySlots().size(), now);
                        tickWait = 12;
                        subTicks = 0;
                        phase = Phase.SHOT_01_EMPTY;
                        return;
                    }
                }
                if (subTicks > 80) {
                    throw new IllegalStateException("EnchantForgeScreen did not open");
                }
            }
            case SHOT_01_EMPTY -> {
                clearChat(client);
                if (subTicks < 4) {
                    subTicks++;
                    return;
                }
                capture(client, "01-forge-prep-empty.png");
                recordPass("shot_01_empty", "captured empty prep", now);
                tickWait = 4;
                subTicks = 0;
                phase = Phase.SELECT_BASE_AND_MAT;
            }
            case SELECT_BASE_AND_MAT -> {
                EnchantForgeScreen screen = requireForgeScreen(client);
                ForgeSnapshot snap = screen.snapshotForTest();
                if (subTicks == 0) {
                    baseSlot = -1;
                    cursedMatSlot = -1;
                    highLvMatSlot = -1;
                    for (SlotEntry e : snap.inventorySlots()) {
                        if (e.baseEligible() && baseSlot < 0) {
                            baseSlot = e.slot();
                        } else if (e.materialEligible() && e.cursed() && cursedMatSlot < 0) {
                            cursedMatSlot = e.slot();
                        } else if (e.materialEligible() && !e.cursed() && e.slot() != baseSlot && highLvMatSlot < 0) {
                            highLvMatSlot = e.slot();
                        }
                    }
                    if (baseSlot < 0 || cursedMatSlot < 0) {
                        throw new IllegalStateException("Missing base/material slots: base=" + baseSlot + " mat=" + cursedMatSlot);
                    }
                    ForgeNetworking.sendAction(ForgeAction.selectBase(baseSlot));
                } else if (subTicks == 6) {
                    ForgeNetworking.sendAction(ForgeAction.selectMaterial(cursedMatSlot));
                } else if (subTicks == 12) {
                    ForgeNetworking.sendAction(ForgeAction.selectAll());
                } else if (subTicks >= 20) {
                    if (snap.selectedBaseSlot() == baseSlot
                            && snap.selectedMaterialSlot() == cursedMatSlot
                            && snap.preview().selectedCount() >= 2
                            && snap.preview().materialHasCurse()) {
                        recordPass("select_prep", "selected=" + snap.preview().selectedCount() + " cursed=true", now);
                        tickWait = 5;
                        subTicks = 0;
                        phase = Phase.SHOT_02_SELECTED;
                        return;
                    }
                    if (subTicks > 60) {
                        throw new IllegalStateException("Selection preview did not settle");
                    }
                }
                subTicks++;
            }
            case SHOT_02_SELECTED -> {
                clearChat(client);
                capture(client, "02-forge-prep-selected.png");
                recordPass("shot_02_selected", "captured selected prep", now);
                tickWait = 3;
                subTicks = 0;
                phase = Phase.START_FORGE_1;
            }
            case START_FORGE_1 -> {
                EnchantForgeScreen screen = requireForgeScreen(client);
                ForgeSnapshot snap = screen.snapshotForTest();
                if (subTicks == 0) {
                    ForgeNetworking.sendAction(ForgeAction.startForge(snap.termsFingerprint()));
                }
                subTicks++;
                if (ForgeSnapshot.PHASE_FORGING.equals(snap.phase()) && snap.sequence() != null) {
                    // Freeze at strike 4 charge (2550ms) for a crisp, guaranteed mid-tug-of-war shot!
                    screen.setTestElapsedOverrideMs(2550L);
                    recordPass("start_forge_1", "outcome=" + snap.sequence().outcome() + " drama=" + snap.sequence().dramaPattern(), now);
                    tickWait = 4;
                    subTicks = 0;
                    phase = Phase.SHOT_03_TUG_MID;
                    return;
                }
                if (subTicks > 80) {
                    throw new IllegalStateException("Forge 1 did not enter FORGING phase: notice=" + snap.notice());
                }
            }
            case SHOT_03_TUG_MID -> {
                clearChat(client);
                capture(client, "03-forge-tug-midstrike.png");
                EnchantForgeScreen screen = requireForgeScreen(client);
                screen.setTestElapsedOverrideMs(null);
                recordPass("shot_03_tug_mid", "captured tug-of-war mid-strike", now);
                tickWait = 4;
                subTicks = 0;
                phase = Phase.WAIT_RESULT_1;
            }
            case WAIT_RESULT_1 -> {
                EnchantForgeScreen screen = requireForgeScreen(client);
                ForgeSnapshot snap = screen.snapshotForTest();
                subTicks++;
                if (ForgeSnapshot.PHASE_RESULT.equals(snap.phase()) && snap.sequence() != null) {
                    recordPass("result_1", snap.sequence().outcome(), now);
                    tickWait = 5;
                    subTicks = 0;
                    phase = Phase.SHOT_04_RESULT;
                    return;
                }
                if (subTicks > 120) {
                    throw new IllegalStateException("Forge 1 did not finish into RESULT");
                }
            }
            case SHOT_04_RESULT -> {
                clearChat(client);
                capture(client, "04-forge-result.png");
                recordPass("shot_04_result", "captured result screen", now);
                tickWait = 4;
                subTicks = 0;
                phase = Phase.START_FORGE_2_FOR_3D;
            }
            case START_FORGE_2_FOR_3D -> {
                EnchantForgeScreen screen = requireForgeScreen(client);
                ForgeSnapshot snap = screen.snapshotForTest();
                if (subTicks == 0) {
                    ForgeNetworking.sendAction(ForgeAction.resetPrep());
                } else if (subTicks == 8) {
                    ForgeNetworking.sendAction(ForgeAction.selectBase(baseSlot));
                } else if (subTicks == 15) {
                    int matPick = highLvMatSlot >= 0 ? highLvMatSlot : cursedMatSlot;
                    ForgeNetworking.sendAction(ForgeAction.selectMaterial(matPick));
                } else if (subTicks == 22) {
                    ForgeNetworking.sendAction(ForgeAction.selectAll());
                } else if (subTicks >= 29) {
                    if (snap.preview().canStart()) {
                        ForgeNetworking.sendAction(ForgeAction.startForge(snap.termsFingerprint()));
                        subTicks = 0;
                        motionSeenTicks = 0;
                        tickWait = 4;
                        phase = Phase.WAIT_3D_MOTION;
                        return;
                    }
                    if (subTicks > 85) {
                        throw new IllegalStateException("Forge 2 cannot start: " + snap.preview().blockReason());
                    }
                }
                subTicks++;
            }
            case WAIT_3D_MOTION -> {
                subTicks++;
                boolean motionActive =
                        player != null
                                && ForgeClientState.get()
                                        .motionForActor(player.getUUID(), System.currentTimeMillis())
                                        .isPresent();
                if (motionActive) {
                    motionSeenTicks++;
                }
                if (motionSeenTicks >= 12) {
                    // Close UI and switch to 3rd-person 3/4 over-the-shoulder view facing the anvil + spruce wall
                    // so player, 3D blacksmith hammer, anvil, floating items, and overhead tug bar all sit in-frame cleanly!
                    if (client.gui.screen() instanceof EnchantForgeScreen fs) {
                        fs.markClosedByServer();
                        client.gui.setScreen(null);
                    }
                    client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
                    player.setYRot(-148f);
                    player.setXRot(-14f);
                    clearChat(client);
                    tickWait = 4;
                    subTicks = 0;
                    phase = Phase.SHOT_05_3D_HAMMER;
                    return;
                }
                if (subTicks > 100) {
                    throw new IllegalStateException("3D forge world motion packet not received");
                }
            }
            case SHOT_05_3D_HAMMER -> {
                clearChat(client);
                capture(client, "05-forge-3d-anvil-hammer.png");
                recordPass("shot_05_3d_hammer", "captured 3D blacksmith hammer + anvil displays", now);
                client.options.setCameraType(CameraType.FIRST_PERSON);
                tickWait = 10;
                subTicks = 0;
                phase = Phase.WAIT_FORGE_2_FINISH;
            }
            case WAIT_FORGE_2_FINISH -> {
                subTicks++;
                boolean stillActive =
                        player != null
                                && ForgeClientState.get()
                                        .motionForActor(player.getUUID(), System.currentTimeMillis())
                                        .isPresent();
                ForgeSnapshot latest = ForgeClientState.get().latest();
                boolean stillForging = latest != null && ForgeSnapshot.PHASE_FORGING.equals(latest.phase());
                if ((!stillActive && !stillForging && subTicks >= 10) || subTicks > 130) {
                    if (client.gui.screen() != null) {
                        if (client.gui.screen() instanceof EnchantForgeScreen fs) {
                            fs.markClosedByServer();
                        }
                        client.gui.setScreen(null);
                    }
                    subTicks = 0;
                    tickWait = 6;
                    phase = Phase.OPEN_CLASSIC;
                }
            }
            case OPEN_CLASSIC -> {
                if (subTicks == 0) {
                    sendCmd(client, "forge open classic");
                }
                subTicks++;
                if (client.gui.screen() instanceof AbstractContainerScreen<?>) {
                    recordPass("open_classic", "54-slot classic forge GUI opened", now);
                    tickWait = 6;
                    subTicks = 0;
                    phase = Phase.SHOT_06_CLASSIC;
                    return;
                }
                if (subTicks > 70) {
                    throw new IllegalStateException("Classic 54-slot Forge GUI did not open");
                }
            }
            case SHOT_06_CLASSIC -> {
                clearChat(client);
                capture(client, "06-forge-classic-chest.png");
                recordPass("shot_06_classic", "captured classic chest GUI", now);
                tickWait = 4;
                phase = Phase.CLEANUP;
            }
            case CLEANUP -> {
                if (subTicks == 0) {
                    bestEffortCleanupStage(client);
                    subTicks = 1;
                    tickWait = 10;
                    return;
                }
                finished = true;
                phase = Phase.DONE;
                writeReport("PASS", null, now);
                shutdownClient(client);
            }
            case DONE -> {}
        }
    }

    private EnchantForgeScreen requireForgeScreen(Minecraft client) {
        Screen s = client.gui.screen();
        if (s instanceof EnchantForgeScreen fs) {
            return fs;
        }
        throw new IllegalStateException("Expected EnchantForgeScreen at " + phase + ", got " + s);
    }

    private static void sendCmd(Minecraft client, String cmd) {
        if (client.getConnection() != null) {
            client.getConnection().sendCommand(cmd);
        }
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
        return true;
    }

    private static void clearChat(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private void capture(Minecraft client, String fileName) {
        Path outPath = resolveOutDir(client).resolve(fileName);
        shotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        screenshots.add(new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), Files.size(outPath)));
                    } catch (Throwable t) {
                        shotError.compareAndSet(null, t);
                    } finally {
                        shotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) {
            return Path.of(outDirRaw);
        }
        return Path.of("bot-report");
    }

    private void recordPass(String name, String detail, long now) {
        steps.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private static void bestEffortCleanupStage(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.options != null) {
                client.options.setCameraType(CameraType.FIRST_PERSON);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (client.gui != null && client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        } catch (Throwable ignored) {
        }
        try {
            sendCmd(client, "fill 9994 150 9995 10005 155 10005 minecraft:air");
            sendCmd(client, "fill 9995 149 9995 10005 149 10005 minecraft:stone");
            sendCmd(client, "clear @s");
        } catch (Throwable ignored) {
        }
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot b202-forge-ui failed at {}: {}", phase, msg, t);
        bestEffortCleanupStage(client);
        steps.add(new StepResult(phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ignored) {
        }
        failFlushTicks = 3;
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
        }
        client.stop();
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(esc(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append("PASS".equals(status)).append(",\n");
        sb.append("  \"status\": \"").append(esc(status)).append("\",\n");
        sb.append("  \"user\": \"").append(esc(user)).append("\",\n");
        sb.append("  \"target\": \"").append(esc(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + esc(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < steps.size(); i++) {
            StepResult s = steps.get(i);
            sb.append("    { \"name\": \"").append(esc(s.name())).append("\", \"status\": \"").append(esc(s.status()))
                    .append("\", \"detail\": \"").append(esc(s.detail())).append("\", \"durationMs\": ").append(s.durationMs()).append(" }");
            if (i + 1 < steps.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("  ],\n  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord r = screenshots.get(i);
            sb.append("    { \"name\": \"").append(esc(r.name())).append("\", \"path\": \"").append(esc(r.path())).append("\", \"bytes\": ").append(r.bytes()).append(" }");
            if (i + 1 < screenshots.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("  ]\n}\n");
        Files.writeString(dir.resolve("report.json"), sb.toString(), StandardCharsets.UTF_8);
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
}
