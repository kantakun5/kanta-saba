package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Catalog;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Entry;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.client.ChatEmojiRenderer;
import dev.fugu.companion.fabric.client.ChatEmojiRenderer.EmojiBounds;
import dev.fugu.companion.fabric.client.ChatEmojiUi;
import dev.fugu.companion.fabric.client.DiscordEmojiTextureCache;
import dev.fugu.companion.fabric.client.DiscordEmojiTextureCache.TextureSample;
import dev.fugu.companion.fabric.client.FovClientSettings;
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
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client OpenGL screenshot scenario for B-168 Wave 2 Discord chat emojis & stone picker UI. */
public final class DiscordEmojiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;

    private enum Phase {
        WAIT_JOIN_AND_CATALOG,
        SEND_STATIC_CHAT,
        WAIT_STATIC_READY,
        WAIT_STATIC_RENDERED,
        SHOT_STATIC,
        SEND_ANIM_CHAT,
        WAIT_ANIM_READY,
        WAIT_ANIM_RENDERED,
        SHOT_ANIM_1,
        WAIT_ANIM_ADVANCE,
        SHOT_ANIM_2,
        OPEN_PICKER,
        WAIT_PICKER_TEXTURES,
        SHOT_PICKER,
        OPEN_AUTOCOMPLETE,
        SHOT_AUTOCOMPLETE,
        SEND_FALLBACK_CHAT,
        WAIT_FALLBACK_CHAT,
        PREPARE_HOVER_TOOLTIP,
        SHOT_FALLBACK,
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

    private Phase phase = Phase.WAIT_JOIN_AND_CATALOG;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private Entry staticEmoji;
    private Entry animEmoji;
    private int catalogCount;
    private int usableCount;
    private int pickerExpectedCount;
    private int pickerReadyCount;
    private EmojiBounds animEmojiBounds;
    private int animFrame1;
    private int animFrame2;
    private long animShot1AtMs;
    private long animPixelDelta;
    private int autocompleteMatches;
    private int renderedEmojiCount;
    private int fuguErrors;

    public DiscordEmojiBotScenario(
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
                throw new IllegalStateException(
                        "Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"discord-emoji".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            fuguErrors++;
            ChatEmojiUi.clearHoverOverrideForTest();
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        fuguErrors++;
        ChatEmojiUi.clearHoverOverrideForTest();
        failAndStop(
                client,
                new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN_AND_CATALOG -> tickWaitJoinAndCatalog(client, now);
            case SEND_STATIC_CHAT -> tickSendStaticChat(client);
            case WAIT_STATIC_READY -> tickWaitStaticReady(client);
            case WAIT_STATIC_RENDERED -> tickWaitStaticRendered();
            case SHOT_STATIC -> tickShotStatic(client, now);
            case SEND_ANIM_CHAT -> tickSendAnimChat(client);
            case WAIT_ANIM_READY -> tickWaitAnimReady(client);
            case WAIT_ANIM_RENDERED -> tickWaitAnimRendered();
            case SHOT_ANIM_1 -> tickShotAnim1(client, now);
            case WAIT_ANIM_ADVANCE -> tickWaitAnimAdvance(client, now);
            case SHOT_ANIM_2 -> tickShotAnim2(client, now);
            case OPEN_PICKER -> tickOpenPicker(client);
            case WAIT_PICKER_TEXTURES -> tickWaitPickerTextures();
            case SHOT_PICKER -> tickShotPicker(client, now);
            case OPEN_AUTOCOMPLETE -> tickOpenAutocomplete();
            case SHOT_AUTOCOMPLETE -> tickShotAutocomplete(client, now);
            case SEND_FALLBACK_CHAT -> tickSendFallbackChat(client);
            case WAIT_FALLBACK_CHAT -> tickWaitFallbackChat(client);
            case PREPARE_HOVER_TOOLTIP -> tickPrepareHoverTooltip();
            case SHOT_FALLBACK -> tickShotFallback(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickWaitJoinAndCatalog(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        Catalog catalog = DiscordEmojiClientState.get().catalog();
        boolean hasGateway =
                !MediaGatewayState.serverGateway().isBlank()
                        && !MediaGatewayState.serverGrant().isBlank();
        if (!hasGateway || catalog.usableEmojis().isEmpty()) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Timed out waiting for media_config or discord_emoji_s2c catalog (hasGateway="
                                + hasGateway
                                + ", usable="
                                + catalog.usableEmojis().size()
                                + ")");
            }
            return;
        }
        if (FovClientSettings.reduceMotion()) {
            FovClientSettings.toggleReduceMotion();
        }
        DiscordEmojiClientState.get().setUserAnimated(true);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        clearClientChat(client);
        ChatEmojiUi.clearHoverOverrideForTest();

        List<Entry> usable = catalog.usableEmojis();
        catalogCount = catalog.emojis().size();
        usableCount = usable.size();
        for (Entry e : usable) {
            if (!e.animated() && staticEmoji == null) {
                staticEmoji = e;
            } else if (e.animated() && animEmoji == null) {
                animEmoji = e;
            }
        }
        if (staticEmoji == null) {
            staticEmoji = usable.get(0);
        }
        if (animEmoji == null) {
            animEmoji = usable.size() > 1 ? usable.get(1) : usable.get(0);
        }
        recordPass(
                "catalog_sync",
                "catalog="
                        + catalogCount
                        + " usable="
                        + usableCount
                        + " static="
                        + staticEmoji.alias()
                        + " anim="
                        + animEmoji.alias(),
                now);
        subTicks = 0;
        phase = Phase.SEND_STATIC_CHAT;
    }

    private void tickSendStaticChat(Minecraft client) {
        sendChat(client, "D-068 static emoji :" + staticEmoji.alias() + ":");
        DiscordEmojiTextureCache.get().request(staticEmoji.id(), staticEmoji.animated());
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_STATIC_READY;
    }

    private void tickWaitStaticReady(Minecraft client) {
        if (!DiscordEmojiTextureCache.get().isReady(staticEmoji.id())) {
            subTicks++;
            if (subTicks % 10 == 0) {
                DiscordEmojiTextureCache.get().request(staticEmoji.id(), staticEmoji.animated());
            }
            if (subTicks > 120) {
                throw new IllegalStateException(
                        "Static emoji texture failed to become READY: " + staticEmoji.id());
            }
            return;
        }
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
        }
        ChatEmojiRenderer.requestRefresh();
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_STATIC_RENDERED;
    }

    private void tickWaitStaticRendered() {
        if (!ChatEmojiRenderer.renderedEmojiIdsForTest().contains(staticEmoji.id())) {
            subTicks++;
            if (subTicks % 6 == 0) {
                ChatEmojiRenderer.requestRefresh();
            }
            if (subTicks > 50) {
                throw new IllegalStateException(
                        "Static emoji did not render inline in chat: " + staticEmoji.id());
            }
            return;
        }
        tickWait = 2;
        phase = Phase.SHOT_STATIC;
    }

    private void tickShotStatic(Minecraft client, long now) {
        clearVanillaToasts(client);
        renderedEmojiCount = ChatEmojiRenderer.renderedEmojiCountForTest();
        captureScreenshot(client, "01-chat-inline-static-emoji.png");
        recordPass(
                "chat_inline_static_emoji",
                "alias=:" + staticEmoji.alias() + ": rendered=" + renderedEmojiCount,
                now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SEND_ANIM_CHAT;
    }

    private void tickSendAnimChat(Minecraft client) {
        sendChat(client, "Anim emoji :" + animEmoji.alias() + ":");
        DiscordEmojiTextureCache.get().request(animEmoji.id(), animEmoji.animated());
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_ANIM_READY;
    }

    private void tickWaitAnimReady(Minecraft client) {
        if (!DiscordEmojiTextureCache.get().isReady(animEmoji.id())) {
            subTicks++;
            if (subTicks % 10 == 0) {
                DiscordEmojiTextureCache.get().request(animEmoji.id(), animEmoji.animated());
            }
            if (subTicks > 120) {
                throw new IllegalStateException(
                        "Animated emoji texture failed to become READY: " + animEmoji.id());
            }
            return;
        }
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
        }
        ChatEmojiRenderer.requestRefresh();
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_ANIM_RENDERED;
    }

    private void tickWaitAnimRendered() {
        if (!ChatEmojiRenderer.renderedEmojiIdsForTest().contains(animEmoji.id())) {
            subTicks++;
            if (subTicks % 6 == 0) {
                ChatEmojiRenderer.requestRefresh();
            }
            if (subTicks > 50) {
                throw new IllegalStateException(
                        "Animated emoji did not render inline in chat: " + animEmoji.id());
            }
            return;
        }
        animEmojiBounds = ChatEmojiRenderer.lastRenderedEmojiBoundsForTest(animEmoji.id());
        if (animEmojiBounds == null) {
            throw new IllegalStateException("Missing animEmojiBounds after render");
        }
        tickWait = 1;
        phase = Phase.SHOT_ANIM_1;
    }

    private void tickShotAnim1(Minecraft client, long now) {
        TextureSample sample =
                DiscordEmojiTextureCache.get()
                        .currentTexture(animEmoji.id(), animEmoji.animated(), now);
        if (sample == null) {
            throw new IllegalStateException("Missing animated emoji sample at frame 1");
        }
        animEmojiBounds = ChatEmojiRenderer.lastRenderedEmojiBoundsForTest(animEmoji.id());
        animFrame1 = sample.frameIndex();
        animShot1AtMs = now;
        clearVanillaToasts(client);
        captureScreenshot(client, "02-chat-inline-anim-frame1.png");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.WAIT_ANIM_ADVANCE;
    }

    private void tickWaitAnimAdvance(Minecraft client, long now) {
        if (now - animShot1AtMs < 350L) {
            return;
        }
        TextureSample sample =
                DiscordEmojiTextureCache.get()
                        .currentTexture(animEmoji.id(), animEmoji.animated(), now);
        if (sample == null) {
            throw new IllegalStateException("Missing animated emoji sample at frame 2");
        }
        if (sample.frameCount() > 1 && sample.frameIndex() == animFrame1 && subTicks < 40) {
            subTicks++;
            return;
        }
        animFrame2 = sample.frameIndex();
        tickWait = 2;
        phase = Phase.SHOT_ANIM_2;
    }

    private void tickShotAnim2(Minecraft client, long now) throws IOException {
        clearVanillaToasts(client);
        captureScreenshot(client, "03-chat-inline-anim-frame2.png");
        if (animEmoji.animated() && animFrame1 == animFrame2) {
            TextureSample s = DiscordEmojiTextureCache.get().currentTexture(animEmoji.id(), true, now);
            if (s != null && s.frameCount() > 1) {
                throw new IllegalStateException("Animated emoji frame index did not advance: " + animFrame1);
            }
        }
        recordPass(
                "chat_inline_anim_emoji",
                "alias=:" + animEmoji.alias() + ": frame1=" + animFrame1 + " frame2=" + animFrame2,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.OPEN_PICKER;
    }

    private void tickOpenPicker(Minecraft client) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        ChatEmojiUi.setSearchQueryForTest("");
        ChatEmojiUi.setPickerOpenForTest(true);
        if (!ChatEmojiUi.isPickerOpenForTest()) {
            throw new IllegalStateException("Emoji picker failed to open");
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WAIT_PICKER_TEXTURES;
    }

    private void tickWaitPickerTextures() {
        List<Entry> visible = DiscordEmojiClientState.get().searchUsable("", 24);
        pickerExpectedCount = visible.size();
        int ready = 0;
        for (Entry e : visible) {
            DiscordEmojiTextureCache.get().request(e.id(), e.animated());
            if (DiscordEmojiTextureCache.get().isReady(e.id())) {
                ready++;
            }
        }
        pickerReadyCount = ready;
        if (ready < visible.size()) {
            subTicks++;
            if (subTicks > 180) {
                throw new IllegalStateException(
                        "Picker textures incomplete: ready=" + ready + "/" + visible.size());
            }
            return;
        }
        tickWait = 3;
        phase = Phase.SHOT_PICKER;
    }

    private void tickShotPicker(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "04-emoji-picker-stone-ui.png");
        recordPass(
                "emoji_picker_stone_ui",
                "ready=" + pickerReadyCount + "/" + pickerExpectedCount,
                now);
        ChatEmojiUi.setPickerOpenForTest(false);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.OPEN_AUTOCOMPLETE;
    }

    private void tickOpenAutocomplete() {
        String alias = staticEmoji.alias();
        String prefix = alias.length() >= 2 ? alias.substring(0, 2) : alias;
        ChatEmojiUi.setChatInputForTest(":" + prefix);
        autocompleteMatches = ChatEmojiUi.autocompleteMatchCountForTest();
        if (autocompleteMatches <= 0) {
            throw new IllegalStateException("Autocomplete produced 0 matches for :" + prefix);
        }
        tickWait = 3;
        phase = Phase.SHOT_AUTOCOMPLETE;
    }

    private void tickShotAutocomplete(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "05-shortcode-autocomplete.png");
        recordPass("shortcode_autocomplete", "matches=" + autocompleteMatches, now);
        ChatEmojiUi.setChatInputForTest("");
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SEND_FALLBACK_CHAT;
    }

    private void tickSendFallbackChat(Minecraft client) {
        sendChat(client, "Fallback :missing_emoji_test: and :" + staticEmoji.alias() + ":");
        subTicks = 0;
        tickWait = 5;
        phase = Phase.WAIT_FALLBACK_CHAT;
    }

    private void tickWaitFallbackChat(Minecraft client) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 3;
            return;
        }
        ChatEmojiRenderer.requestRefresh();
        subTicks = 0;
        tickWait = 3;
        phase = Phase.PREPARE_HOVER_TOOLTIP;
    }

    private void tickPrepareHoverTooltip() {
        EmojiBounds bounds = ChatEmojiRenderer.lastRenderedEmojiBoundsForTest(staticEmoji.id());
        if (bounds == null) {
            subTicks++;
            if (subTicks % 6 == 0) {
                ChatEmojiRenderer.requestRefresh();
            }
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Missing rendered static emoji bounds for hover tooltip: "
                                + staticEmoji.id());
            }
            return;
        }
        ChatEmojiUi.setHoverOverrideForTest(
                bounds.x() + Math.max(1, bounds.size() / 2),
                bounds.y() + Math.max(1, bounds.size() / 2));
        tickWait = 3;
        phase = Phase.SHOT_FALLBACK;
    }

    private void tickShotFallback(Minecraft client, long now) {
        clearVanillaToasts(client);
        renderedEmojiCount = ChatEmojiRenderer.renderedEmojiCountForTest();
        captureScreenshot(client, "06-fallback-and-hover.png");
        recordPass(
                "fallback_and_hover",
                "missing=:missing_emoji_test: hoverAlias=:" + staticEmoji.alias() + ": rendered=" + renderedEmojiCount,
                now);
        ChatEmojiUi.clearHoverOverrideForTest();
        closeCurrentScreen(client);
        tickWait = 3;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        animPixelDelta =
                computeEmojiBboxPixelDelta(
                        client,
                        "02-chat-inline-anim-frame1.png",
                        "03-chat-inline-anim-frame2.png",
                        animEmojiBounds);
        if (animEmoji.animated() && animPixelDelta <= 0L) {
            TextureSample s =
                    DiscordEmojiTextureCache.get().currentTexture(animEmoji.id(), true, now);
            if (s != null && s.frameCount() > 1) {
                throw new IllegalStateException(
                        "Animated emoji bounding-box pixel delta was 0 between frames");
            }
        }
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private long computeEmojiBboxPixelDelta(
            Minecraft client, String fileA, String fileB, EmojiBounds bounds) {
        if (bounds == null) {
            return 0L;
        }
        try {
            Path dir = resolveOutDir(client);
            Path pa = dir.resolve(fileA);
            Path pb = dir.resolve(fileB);
            if (!Files.isRegularFile(pa) || !Files.isRegularFile(pb)) {
                return 0L;
            }
            double guiScale =
                    client != null && client.getWindow() != null
                            ? Math.max(1.0, client.getWindow().getGuiScale())
                            : 1.0;
            try (NativeImage a = NativeImage.read(Files.readAllBytes(pa));
                    NativeImage b = NativeImage.read(Files.readAllBytes(pb))) {
                int w = Math.min(a.getWidth(), b.getWidth());
                int h = Math.min(a.getHeight(), b.getHeight());
                int x0 = Math.max(0, (int) Math.floor((bounds.x() - 4) * guiScale));
                int y0 = Math.max(0, (int) Math.floor((bounds.y() - 4) * guiScale));
                int x1 = Math.min(w, (int) Math.ceil((bounds.x() + bounds.size() + 4) * guiScale));
                int y1 = Math.min(h, (int) Math.ceil((bounds.y() + bounds.size() + 4) * guiScale));
                long diff = 0L;
                for (int y = y0; y < y1; y++) {
                    for (int x = x0; x < x1; x++) {
                        if (a.getPixel(x, y) != b.getPixel(x, y)) {
                            diff++;
                        }
                    }
                }
                return diff;
            }
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static void sendChat(Minecraft client, String text) {
        if (client.player == null || client.player.connection == null) {
            throw new IllegalStateException("No connection to send chat");
        }
        client.player.connection.sendChat(text);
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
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
        sb.append("    \"catalogCount\": ").append(catalogCount).append(",\n");
        sb.append("    \"usableCount\": ").append(usableCount).append(",\n");
        sb.append("    \"pickerExpectedCount\": ").append(pickerExpectedCount).append(",\n");
        sb.append("    \"pickerReadyCount\": ").append(pickerReadyCount).append(",\n");
        sb.append("    \"renderedEmojiCount\": ").append(renderedEmojiCount).append(",\n");
        sb.append("    \"animFrame1\": ").append(animFrame1).append(",\n");
        sb.append("    \"animFrame2\": ").append(animFrame2).append(",\n");
        sb.append("    \"animPixelDelta\": ").append(animPixelDelta).append(",\n");
        sb.append("    \"autocompleteMatches\": ").append(autocompleteMatches).append(",\n");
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
