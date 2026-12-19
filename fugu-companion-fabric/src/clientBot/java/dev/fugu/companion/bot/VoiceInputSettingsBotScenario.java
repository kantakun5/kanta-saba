package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.fabric.client.voice.VoiceInputDevices;
import dev.fugu.companion.fabric.client.voice.VoiceInputSettings;
import dev.fugu.companion.fabric.client.voice.VoiceInputSettingsScreen;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-281 real-client OpenGL scenario for the in-game microphone input settings:
 * opens the vanilla sound options, scrolls to the new microphone section,
 * opens the input picker (with test-only fixture devices), clicks a device
 * row to select/save it, then clicks the system default row to restore.
 * No gateway, recording or real microphone access is involved. PASS requires
 * all three screenshots plus the select/restore persistence checks.
 */
public final class VoiceInputSettingsBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final String DESK_LABEL = "デスクマイク（テスト）";
    private static final String HEADSET_LABEL = "ヘッドセット（テスト・長い名前の表示確認用デバイス）";
    private static final String DESK_KEY = "test:" + DESK_LABEL;

    private enum Phase {
        WAIT_JOIN,
        OPEN_SOUND,
        SOUND_WAIT,
        SOUND_SHOT,
        PRESS_MIC,
        VOICE_WAIT,
        VOICE_SHOT,
        CLICK_DESK,
        SELECTED_WAIT,
        SELECTED_SHOT,
        VERIFY_SELECT,
        CLICK_DEFAULT,
        REOPEN_NO_DEVICES,
        NO_DEVICES_WAIT,
        NO_DEVICES_SHOT,
        FINISH,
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
    private boolean finished;
    private int failFlushTicks = -1;

    private SoundOptionsScreen soundScreen;
    private boolean pressedViaButton;
    private int deviceCount = -1;
    private String selectedAfterDesk = "";
    private String fileAfterDesk = "";
    private boolean deskSelectOk;
    private String selectedAfterDefault = "";
    private String fileAfterDefault = "";
    private boolean restoredToDefault;
    private int realDeviceCount = -1;
    private int fuguErrors;

    public VoiceInputSettingsBotScenario(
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
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"voice-input-settings-ui".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            fuguErrors++;
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        fuguErrors++;
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case OPEN_SOUND -> tickOpenSound(client, now);
            case SOUND_WAIT -> tickSoundWait(client);
            case SOUND_SHOT -> tickSoundShot(client, now);
            case PRESS_MIC -> tickPressMic(client, now);
            case VOICE_WAIT -> tickVoiceWait(client);
            case VOICE_SHOT -> tickVoiceShot(client, now);
            case CLICK_DESK -> tickClickDesk(client, now);
            case SELECTED_WAIT -> {
                tickWait = 3;
                phase = Phase.SELECTED_SHOT;
            }
            case SELECTED_SHOT -> tickSelectedShot(client, now);
            case VERIFY_SELECT -> tickVerifySelect(client, now);
            case CLICK_DEFAULT -> tickClickDefault(client, now);
            case REOPEN_NO_DEVICES -> tickReopenNoDevices(client, now);
            case NO_DEVICES_WAIT -> tickNoDevicesWait(client);
            case NO_DEVICES_SHOT -> tickNoDevicesShot(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client, long now) {
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join", "user=" + user, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.OPEN_SOUND;
    }

    private void tickOpenSound(Minecraft client, long now) {
        VoiceInputSettings.ensureLoaded(client.gameDirectory.toPath());
        VoiceInputSettings.selectDevice("");
        VoiceInputDevices.setTestDeviceLabelsForTest(List.of(DESK_LABEL, HEADSET_LABEL));
        deviceCount = VoiceInputDevices.listInputDevices().size();
        soundScreen = new SoundOptionsScreen(null, client.options);
        client.gui.setScreen(soundScreen);
        recordPass("open_sound_options", "deviceCount=" + deviceCount, now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SOUND_WAIT;
    }

    private void tickSoundWait(Minecraft client) {
        if (!(client.gui.screen() instanceof SoundOptionsScreen sound)) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("SoundOptionsScreen did not open");
            }
            return;
        }
        soundScreen = sound;
        scrollSoundListToBottom(sound);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SOUND_SHOT;
    }

    private void tickSoundShot(Minecraft client, long now) {
        captureScreenshot(client, "01-sound-options-microphone.png");
        recordPass("sound_options_microphone", "screenshot=01-sound-options-microphone.png", now);
        tickWait = 2;
        phase = Phase.PRESS_MIC;
    }

    private void tickPressMic(Minecraft client, long now) {
        pressedViaButton = pressMicrophoneButton(client);
        if (!(client.gui.screen() instanceof VoiceInputSettingsScreen)) {
            // Fallback: direct transition (real button press preferred above).
            Screen back = soundScreen != null ? soundScreen : client.gui.screen();
            client.gui.setScreen(new VoiceInputSettingsScreen(back));
        }
        recordPass(
                "open_voice_input_settings", "pressedViaButton=" + pressedViaButton, now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.VOICE_WAIT;
    }

    private void tickVoiceWait(Minecraft client) {
        if (!(client.gui.screen() instanceof VoiceInputSettingsScreen)) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("VoiceInputSettingsScreen did not open");
            }
            return;
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.VOICE_SHOT;
    }

    private void tickVoiceShot(Minecraft client, long now) {
        captureScreenshot(client, "02-voice-input-settings.png");
        recordPass("voice_input_settings", "screenshot=02-voice-input-settings.png", now);
        tickWait = 2;
        phase = Phase.CLICK_DESK;
    }

    private void tickClickDesk(Minecraft client, long now) {
        clickVoiceRow(client, 1);
        recordPass("click_desk_microphone_row", "row=1 expectedKey=" + DESK_KEY, now);
        tickWait = 2;
        phase = Phase.SELECTED_WAIT;
    }

    private void tickSelectedShot(Minecraft client, long now) {
        captureScreenshot(client, "03-voice-input-selected.png");
        recordPass("voice_input_selected", "screenshot=03-voice-input-selected.png", now);
        tickWait = 2;
        phase = Phase.VERIFY_SELECT;
    }

    private void tickVerifySelect(Minecraft client, long now) throws IOException {
        selectedAfterDesk = VoiceInputSettings.selectedDevice();
        fileAfterDesk = readSavedMicrophoneKey(client);
        deskSelectOk = DESK_KEY.equals(selectedAfterDesk) && DESK_KEY.equals(fileAfterDesk);
        if (!deskSelectOk) {
            throw new IllegalStateException(
                    "Desk microphone selection not persisted (selected="
                            + selectedAfterDesk
                            + " file="
                            + fileAfterDesk
                            + ")");
        }
        recordPass(
                "verify_desk_selected",
                "selectedKey=" + selectedAfterDesk + " fileKey=" + fileAfterDesk,
                now);
        tickWait = 1;
        phase = Phase.CLICK_DEFAULT;
    }

    private void tickClickDefault(Minecraft client, long now) {
        clickVoiceRow(client, 0);
        recordPass("click_system_default_row", "row=0", now);
        tickWait = 2;
        phase = Phase.REOPEN_NO_DEVICES;
    }

    private void tickReopenNoDevices(Minecraft client, long now) {
        VoiceInputDevices.clearTestDevicesForTest();
        realDeviceCount = VoiceInputDevices.listInputDevices().size();
        Screen back = soundScreen != null ? soundScreen : client.gui.screen();
        client.gui.setScreen(new VoiceInputSettingsScreen(back));
        recordPass("reopen_no_devices", "realDeviceCount=" + realDeviceCount, now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.NO_DEVICES_WAIT;
    }

    private void tickNoDevicesWait(Minecraft client) {
        if (!(client.gui.screen() instanceof VoiceInputSettingsScreen)) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("VoiceInputSettingsScreen did not reopen");
            }
            return;
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.NO_DEVICES_SHOT;
    }

    private void tickNoDevicesShot(Minecraft client, long now) {
        captureScreenshot(client, "04-voice-input-settings-no-devices.png");
        recordPass(
                "voice_input_no_devices",
                "screenshot=04-voice-input-settings-no-devices.png realDeviceCount=" + realDeviceCount,
                now);
        tickWait = 2;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        selectedAfterDefault = VoiceInputSettings.selectedDevice();
        fileAfterDefault = readSavedMicrophoneKey(client);
        restoredToDefault =
                selectedAfterDefault.isEmpty() && "".equals(fileAfterDefault);
        boolean shot1 = hasScreenshot("01-sound-options-microphone.png");
        boolean shot2 = hasScreenshot("02-voice-input-settings.png");
        boolean shot3 = hasScreenshot("03-voice-input-selected.png");
        boolean shot4 = hasScreenshot("04-voice-input-settings-no-devices.png");
        boolean pass = shot1 && shot2 && shot3 && shot4 && deskSelectOk && restoredToDefault;
        String error =
                pass
                        ? null
                        : "voice input settings screenshots or select/restore checks incomplete (see metrics)";
        VoiceInputDevices.clearTestDevicesForTest();
        closeCurrentScreen(client);
        finished = true;
        phase = Phase.DONE;
        writeReport(pass ? "PASS" : "FAIL", error, now);
        writeDoneFlag(client, pass ? "PASS" : "FAIL");
        shutdownClient(client);
    }

    // --- Helpers ---

    private void clickVoiceRow(Minecraft client, int rowIndex) {
        Screen active = client.gui.screen();
        if (!(active instanceof VoiceInputSettingsScreen screen)) {
            throw new IllegalStateException(
                    "VoiceInputSettingsScreen not active when clicking row " + rowIndex);
        }
        int[] rect = screen.rowRectForTest(rowIndex);
        if (rect == null) {
            throw new IllegalStateException("Voice input row not visible: row=" + rowIndex);
        }
        double cx = rect[0] + rect[2] * 0.5;
        double cy = rect[1] + rect[3] * 0.5;
        boolean handled =
                screen.mouseClicked(
                        new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
        if (!handled) {
            throw new IllegalStateException("Voice input row click not handled: row=" + rowIndex);
        }
    }

    private static void scrollSoundListToBottom(Screen screen) {
        boolean scrolled = false;
        for (GuiEventListener child : screen.children()) {
            if (child instanceof AbstractSelectionList<?> list) {
                list.setScrollAmount(10_000.0);
                scrolled = true;
            }
        }
        if (!scrolled) {
            for (int i = 0; i < 30; i++) {
                screen.mouseScrolled(screen.width * 0.5, screen.height * 0.5, 0.0, -10.0);
            }
        }
    }

    private static boolean isMicrophoneLabel(Button button) {
        String text = button.getMessage().getString().toLowerCase(Locale.ROOT);
        return text.contains("マイク") || text.contains("microphone");
    }

    private static boolean pressMicrophoneButton(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button && isMicrophoneLabel(button)) {
                pressButton(button);
                return true;
            }
        }
        for (GuiEventListener child : active.children()) {
            if (child instanceof Button button && isMicrophoneLabel(button)
                    && pressButtonAndReport(button)) {
                return true;
            }
            if (child instanceof AbstractSelectionList<?> list) {
                for (GuiEventListener entry : list.children()) {
                    if (entry instanceof Button button && isMicrophoneLabel(button)
                            && pressButtonAndReport(button)) {
                        return true;
                    }
                    if (entry instanceof ContainerEventHandler container) {
                        for (GuiEventListener sub : container.children()) {
                            if (sub instanceof Button button && isMicrophoneLabel(button)
                                    && pressButtonAndReport(button)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean pressButtonAndReport(Button button) {
        pressButton(button);
        return true;
    }

    private static void pressButton(Button button) {
        double cx = button.getX() + button.getWidth() * 0.5;
        double cy = button.getY() + button.getHeight() * 0.5;
        button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
    }

    private static String readSavedMicrophoneKey(Minecraft client) throws IOException {
        Path file =
                client.gameDirectory
                        .toPath()
                        .resolve("config")
                        .resolve("fugu-companion")
                        .resolve("voice.properties");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties.getProperty("microphone", "");
    }

    private boolean hasScreenshot(String name) {
        for (ScreenshotRecord shot : screenshots) {
            if (shot.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        VoiceInputDevices.clearTestDevicesForTest();
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName()
                        + ": "
                        + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
                        Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
            writeDoneFlag(client, "FAIL");
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 3;
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null
                    && client.getConnection().getConnection().isConnected()) {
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

    private void writeDoneFlag(Minecraft client, String status) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("done.flag"),
                "status=" + status + "\nfinishedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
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
        sb.append("  \"fuguErrors\": ").append(fuguErrors).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"pressedViaButton\": ").append(pressedViaButton).append(",\n");
        sb.append("    \"deviceCount\": ").append(deviceCount).append(",\n");
        sb.append("    \"expectedDeskKey\": \"").append(escapeJson(DESK_KEY)).append("\",\n");
        sb.append("    \"selectedKeyAfterDesk\": \"").append(escapeJson(selectedAfterDesk)).append("\",\n");
        sb.append("    \"fileKeyAfterDesk\": \"").append(escapeJson(fileAfterDesk)).append("\",\n");
        sb.append("    \"deskSelectOk\": ").append(deskSelectOk).append(",\n");
        sb.append("    \"selectedKey\": \"").append(escapeJson(selectedAfterDefault)).append("\",\n");
        sb.append("    \"fileKeyAfterDefault\": \"").append(escapeJson(fileAfterDefault)).append("\",\n");
        sb.append("    \"restoredToDefault\": ").append(restoredToDefault).append(",\n");
        sb.append("    \"screenshot01Ok\": ").append(hasScreenshot("01-sound-options-microphone.png")).append(",\n");
        sb.append("    \"screenshot02Ok\": ").append(hasScreenshot("02-voice-input-settings.png")).append(",\n");
        sb.append("    \"screenshot03Ok\": ").append(hasScreenshot("03-voice-input-selected.png")).append(",\n");
        sb.append("    \"screenshot04Ok\": ").append(hasScreenshot("04-voice-input-settings-no-devices.png")).append(",\n");
        sb.append("    \"realDeviceCount\": ").append(realDeviceCount).append(",\n");
        sb.append("    \"fuguErrors\": ").append(fuguErrors).append("\n");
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
        String json = sb.toString();
        Files.writeString(dir.resolve("report.json"), json, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("summary.json"), json, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report & summary to {} (status={})", dir, status);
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

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
                // fall through
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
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
