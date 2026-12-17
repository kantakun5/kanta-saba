package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.life.LifeUiLayoutMath;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Layout;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import dev.fugu.companion.fabric.client.life.FuguLifeScreen;
import dev.fugu.companion.fabric.client.life.LifeClientState;
import dev.fugu.life.core.LifeConsentClientState;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-245c P1-11 second real client bot ({@code fugubot2}, scenario {@code b245c-life-peer}):
 * joins in LIFE mode, writes {@code host-ready.flag}, waits for the actionable consent prompt
 * in {@link FuguLifeScreen}, clicks APPROVE on the beneficiary consent bar, confirms the
 * beneficiary-side {@code FLF1 ACTION_RESULT} ({@code CONFIRMED} / {@code CONSENT_APPROVED};
 * {@code CONSENT_STATUS} is caster-addressed only, so the beneficiary entry stays
 * {@code PENDING(1)}), then writes {@code life-peer-consent-done.flag} + {@code peer-report.json}
 * and waits for the host stop flag.
 */
public final class LifePeerBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 420_000L;

    private enum Phase {
        WAIT_JOIN,
        WRITE_READY_WAIT_CONSENT,
        CONSENT_SETTLE,
        CONSENT_CLICK,
        CONSENT_WAIT_APPROVED,
        CONSENT_SHOT2,
        WRITE_FLAG_AND_REPORT,
        WAIT_HOST_STOP,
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

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.WAIT_JOIN;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean lifeModeSent;
    private boolean readyFlagWritten;
    private boolean shot1Taken;
    private int clickAttempts;
    private LifeConsentClientState.BindingKey pendingKey;
    private String pendingConsentId = "";
    private boolean approvedConfirmed;
    private int consentStateAfter = -1;
    /** {@code lastActionResult} signature captured at approve-click time; only a newer result counts. */
    private String consentApproveBaseline = "";
    private boolean doneFlagWritten;
    private boolean reportWritten;
    private boolean finished;
    private String errorMessage = null;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LifePeerBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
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
                errorMessage = "Hard timeout exceeded at phase=" + phase;
                LOG.warn("b245c-life-peer hard timeout at phase={}", phase);
                finishAndStop(client);
                return;
            }
            if (!"b245c-life-peer".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (doneFlagWritten && isStopFlagPresent(client)) {
                LOG.info("b245c-life-peer detected stop flag after consent at phase={}", phase);
                finishAndStop(client);
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            errorMessage = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
            LOG.error("b245c-life-peer failed at phase={}: {}", phase, errorMessage, t);
            finishAndStop(client);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (!finished) {
            if (errorMessage == null && !approvedConfirmed) {
                errorMessage = "Unexpected disconnect at phase=" + phase;
            }
            writePeerReportSafe();
            finished = true;
        }
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case WRITE_READY_WAIT_CONSENT -> tickWaitConsent(client, now);
            case CONSENT_SETTLE -> tickConsentSettle(client, now);
            case CONSENT_CLICK -> tickConsentClick(client);
            case CONSENT_WAIT_APPROVED -> tickConsentWaitApproved(client, now);
            case CONSENT_SHOT2 -> tickConsentShot2(client, now);
            case WRITE_FLAG_AND_REPORT -> tickWriteFlagAndReport(client, now);
            case WAIT_HOST_STOP -> tickWaitHostStop(client);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null) {
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 40) {
            subTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Peer failed to switch to LIFE mode");
            }
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        recordPass("peer_join_life_mode", "mode=life user=" + user, now);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.WRITE_READY_WAIT_CONSENT;
    }

    private void tickWaitConsent(Minecraft client, long now) throws IOException {
        Path dir = resolveOutDir(client);
        if (!readyFlagWritten) {
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("host-ready.flag"),
                    "user=" + user + "\nreadyAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            readyFlagWritten = true;
            recordPass("peer_ready_flag", "flag=host-ready.flag", now);
            LOG.info("b245c-life-peer wrote host-ready.flag at {}", dir);
        }
        Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> pending =
                findPendingForLocal(client);
        if (pending != null) {
            pendingKey = pending.getKey();
            pendingConsentId = pending.getValue().consentId();
            recordPass(
                    "consent_prompt_received",
                    "state=" + pending.getValue().consentState() + " job=" + pendingKey.jobId()
                            + " slot=" + pendingKey.slot() + " consentId=" + pendingConsentId,
                    now);
            subTicks = 0;
            tickWait = 2;
            phase = Phase.CONSENT_SETTLE;
        }
    }

    private void tickConsentSettle(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof FuguLifeScreen screen)) {
            subTicks++;
            if (subTicks == 40) {
                sendCommand(client, "life");
            }
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Actionable consent received but FuguLifeScreen did not open within 200 ticks (screen="
                                + (client.gui.screen() == null
                                        ? "null"
                                        : client.gui.screen().getClass().getSimpleName())
                                + ")");
            }
            return;
        }
        subTicks++;
        if (subTicks >= 10) {
            prepareCleanFrame(client);
            captureScreenshot(client, "peer-01-consent-prompt.png");
            shot1Taken = true;
            recordPass(
                    "consent_prompt_screen",
                    "screen=FuguLifeScreen consentId=" + pendingConsentId + " job=" + pendingKey.jobId()
                            + " slot=" + pendingKey.slot() + " approveBar=beneficiary",
                    now);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CONSENT_CLICK;
            return;
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
    }

    private void tickConsentClick(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguLifeScreen screen)) {
            throw new IllegalStateException("FuguLifeScreen closed before consent APPROVE click");
        }
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        Rect content = layout.contentRect();
        int barH = 26;
        int barY = content.bottom() - barH;
        int btnW = 56;
        int approveX = content.right() - (btnW + 3) * 2 - 4;
        int approveY = barY + 5;
        double cx = approveX + btnW * 0.5;
        double cy = approveY + 8.0;
        moveMouseToGuiPos(client, screen, cx, cy);
        boolean hit = screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
        clickAttempts++;
        LOG.info("b245c-life-peer approve click hit={} attempt={} at ({},{})", hit, clickAttempts, cx, cy);
        if (hit) {
            // Capture the pre-click ACTION_RESULT so a stale result cannot pass as this approval.
            consentApproveBaseline = actionResultSignature();
            subTicks = 0;
            tickWait = 6;
            phase = Phase.CONSENT_WAIT_APPROVED;
            return;
        }
        if (clickAttempts >= 3) {
            throw new IllegalStateException(
                    "Consent APPROVE click did not hit the consent bar after 3 attempts (content=" + content
                            + ", activeTab=" + screen.activeTabIndex() + ")");
        }
        tickWait = 10;
    }

    private void tickConsentWaitApproved(Minecraft client, long now) {
        LifeConsentClientState.TrackedConsentEntry entry =
                pendingKey == null ? null : LifeClientState.get().consentState().activeEntry(pendingKey);
        int state = entry == null ? -1 : entry.consentState();
        // Beneficiary-side confirmation is the FLF1 ACTION_RESULT for the approve click
        // (outcome 1 = CONFIRMED, reasonCode CONSENT_APPROVED). CONSENT_STATUS is addressed
        // to the caster only, so this entry is expected to remain PENDING(1) here; the
        // measured state is recorded as-is instead of demanding state 2/8.
        var lastOpt = LifeClientState.get().lastActionResult();
        if (lastOpt.isPresent()) {
            var result = lastOpt.get();
            String signature = result.requestId() + "|" + result.outcome() + "|" + result.reasonCode();
            if (!signature.equals(consentApproveBaseline)) {
                if (result.outcome() == 1 && "CONSENT_APPROVED".equals(result.reasonCode())) {
                    approvedConfirmed = true;
                    consentStateAfter = state;
                    recordPass(
                            "consent_approved_response",
                            "actionResult=CONFIRMED(1) reasonCode=CONSENT_APPROVED requestId=" + result.requestId()
                                    + " consentStateAfter=" + state + " consentId=" + pendingConsentId
                                    + " lastAction='" + LifeClientState.get().lastActionMessage() + "'"
                                    + " note=beneficiary-entry-remains-PENDING-consentStatusIsCasterOnly",
                            now);
                    subTicks = 0;
                    tickWait = 10;
                    phase = Phase.CONSENT_SHOT2;
                    return;
                }
                if (result.outcome() == 3 || isConsentRejectReason(result.reasonCode())) {
                    throw new IllegalStateException(
                            "Consent APPROVE rejected by server: outcome=" + result.outcome()
                                    + " reasonCode=" + result.reasonCode() + " requestId=" + result.requestId()
                                    + " state=" + state + " consentId=" + pendingConsentId);
                }
                // CONFIRMED with an unrelated reason code: not this approval; keep waiting.
            }
        }
        if (state == 3 || state == 4 || state == 5 || state == 6 || state == 7 || state == 9) {
            throw new IllegalStateException(
                    "Consent terminated before approval: state=" + state + " consentId=" + pendingConsentId
                            + " lastAction='" + LifeClientState.get().lastActionMessage() + "'");
        }
        subTicks++;
        if (subTicks > 300) {
            String outcome = lastOpt.isPresent() ? String.valueOf(lastOpt.get().outcome()) : "none";
            String reason = lastOpt.isPresent() ? lastOpt.get().reasonCode() : "none";
            throw new IllegalStateException(
                    "Beneficiary ACTION_RESULT(CONSENT_APPROVED) not received within 300 ticks after approve click"
                            + " (state=" + state + " consentId=" + pendingConsentId
                            + " outcome=" + outcome + " reasonCode=" + reason
                            + " lastAction='" + LifeClientState.get().lastActionMessage() + "')");
        }
    }

    private static String actionResultSignature() {
        var opt = LifeClientState.get().lastActionResult();
        if (opt.isEmpty()) {
            return "";
        }
        var result = opt.get();
        return result.requestId() + "|" + result.outcome() + "|" + result.reasonCode();
    }

    private static boolean isConsentRejectReason(String reasonCode) {
        if (reasonCode == null) {
            return false;
        }
        return switch (reasonCode) {
            case "CONSENT_EXPIRED", "CONSENT_NOT_PENDING", "STALE_CONSENT_OR_EPOCH",
                    "CONSENT_UNAUTHORIZED_SENDER", "REQUEST_ID_CONFLICT", "CONSENT_NOT_FOUND",
                    "CONSENT_DENIED", "CONSENT_REVOKED", "CONSENT_REVOKED_STOPPED",
                    "CLOCK_REGRESSION_BLOCKED" -> true;
            default -> false;
        };
    }

    private void tickConsentShot2(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof FuguLifeScreen)) {
            throw new IllegalStateException(
                    "FuguLifeScreen closed before approved screenshot (screen="
                            + (client.gui.screen() == null
                                    ? "null"
                                    : client.gui.screen().getClass().getSimpleName())
                            + ")");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "peer-02-consent-approved.png");
        recordPass(
                "consent_approved_screen",
                "screen=FuguLifeScreen actionResult=CONFIRMED(1)/CONSENT_APPROVED consentStateAfter="
                        + consentStateAfter + " consentId=" + pendingConsentId
                        + " lastAction='" + LifeClientState.get().lastActionMessage() + "'"
                        + " locallyResolvedBarHidden="
                        + LifeClientState.get().isConsentLocallyResolved(pendingConsentId),
                now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WRITE_FLAG_AND_REPORT;
    }

    private void tickWriteFlagAndReport(Minecraft client, long now) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("life-peer-consent-done.flag"),
                "user=" + user + "\nconsentId=" + pendingConsentId + "\nconsentStateAfter=" + consentStateAfter
                        + "\nlastAction=" + LifeClientState.get().lastActionMessage()
                        + "\natMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
        doneFlagWritten = true;
        recordPass("peer_consent_done_flag", "flag=life-peer-consent-done.flag consentId=" + pendingConsentId, now);
        writePeerReportSafe();
        LOG.info("b245c-life-peer wrote life-peer-consent-done.flag at {}", dir);
        subTicks = 0;
        phase = Phase.WAIT_HOST_STOP;
    }

    private void tickWaitHostStop(Minecraft client) {
        if (isStopFlagPresent(client)) {
            finishAndStop(client);
            return;
        }
        subTicks++;
        if (subTicks > 240) {
            LOG.info("b245c-life-peer finished waiting for host stop after consent approval");
            finishAndStop(client);
        }
    }

    private Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry>
            findPendingForLocal(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return null;
        }
        UUID localId = player.getUUID();
        long nowMs = System.currentTimeMillis();
        for (Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> e :
                LifeClientState.get().consentState().activeByBindingKey().entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            if (!localId.equals(e.getKey().beneficiaryUuid())) {
                continue;
            }
            if (e.getValue().consentState() != 1) {
                continue;
            }
            long expires = e.getValue().expiresAtMs();
            if (expires > 0L && nowMs > expires) {
                continue;
            }
            return e;
        }
        return null;
    }

    private boolean isStopFlagPresent(Minecraft client) {
        Path dir = resolveOutDir(client);
        return Files.isRegularFile(dir.resolve("host-stop.flag")) || Files.isRegularFile(dir.resolve("done.flag"));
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

    private void writePeerReportSafe() {
        if (reportWritten) {
            return;
        }
        boolean pass = errorMessage == null && approvedConfirmed && doneFlagWritten;
        Path dir = resolveOutDir(Minecraft.getInstance());
        try {
            Files.createDirectories(dir);
            Path reportPath = dir.resolve("peer-report.json");
            StringBuilder sb = new StringBuilder(1536);
            sb.append("{\n");
            sb.append("  \"scenario\": \"b245c-life-peer\",\n");
            sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.LifePeerBotScenario\",\n");
            sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
            sb.append("  \"pass\": ").append(pass).append(",\n");
            sb.append("  \"approved\": ").append(approvedConfirmed).append(",\n");
            sb.append("  \"consentStateAfter\": ").append(consentStateAfter).append(",\n");
            sb.append("  \"consentId\": \"").append(escapeJson(pendingConsentId)).append("\",\n");
            sb.append("  \"doneFlagWritten\": ").append(doneFlagWritten).append(",\n");
            sb.append("  \"error\": ").append(errorMessage == null ? "null" : "\"" + escapeJson(errorMessage) + "\"").append(",\n");
            sb.append("  \"elapsedMs\": ").append(Math.max(0L, System.currentTimeMillis() - startedAtMs)).append(",\n");
            sb.append("  \"steps\": [\n");
            for (int i = 0; i < stepResults.size(); i++) {
                StepResult step = stepResults.get(i);
                sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                        .append("\", \"status\": \"").append(escapeJson(step.status()))
                        .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                        .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
                if (i + 1 < stepResults.size()) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            sb.append("  ],\n");
            sb.append("  \"screenshots\": [\n");
            for (int i = 0; i < screenshots.size(); i++) {
                ScreenshotRecord shot = screenshots.get(i);
                sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                        .append("\", \"path\": \"").append(escapeJson(shot.path()))
                        .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
                if (i + 1 < screenshots.size()) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            sb.append("  ]\n}\n");
            Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
            reportWritten = true;
            LOG.info("Wrote peer-report.json to {} (pass={}, approved={}, state={})",
                    reportPath, pass, approvedConfirmed, consentStateAfter);
        } catch (IOException ex) {
            LOG.error("Failed to write peer-report.json", ex);
        }
    }

    private void finishAndStop(Minecraft client) {
        if (finished) {
            return;
        }
        writePeerReportSafe();
        finished = true;
        phase = Phase.DONE;
        if (client != null) {
            closeCurrentScreen(client);
            try {
                if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                    client.getConnection().sendCommand("clear " + user);
                    client.getConnection().getConnection().disconnect(Component.literal("b245c-life-peer finished"));
                }
            } catch (Throwable ignored) {
            }
            client.stop();
        }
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
                        if (size <= 0L) {
                            screenshotError.compareAndSet(
                                    null, new IllegalStateException("Screenshot size 0: " + fileName));
                        }
                        screenshots.add(new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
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
                        || label.equals("no")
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

    private static void prepareCleanFrame(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
        if (client != null && client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void moveMouseToGuiPos(Minecraft client, Screen screen, double guiX, double guiY) {
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = guiX * window.getScreenWidth() / scaledW;
            double rawY = guiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(guiX, guiY);
        } catch (Throwable ignored) {
        }
    }

    private static void updateMouseHandlerPos(
            MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        if (!mouseReflectionInit) {
            mouseReflectionInit = true;
            try {
                Method m = MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
                m.setAccessible(true);
                mouseOnMoveMethod = m;
            } catch (Throwable ignored) {
                mouseOnMoveMethod = null;
            }
            try {
                Field xf = MouseHandler.class.getDeclaredField("xpos");
                xf.setAccessible(true);
                Field yf = MouseHandler.class.getDeclaredField("ypos");
                yf.setAccessible(true);
                mouseXposField = xf;
                mouseYposField = yf;
            } catch (Throwable ignored) {
                mouseXposField = null;
                mouseYposField = null;
            }
        }
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {
            }
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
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
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
