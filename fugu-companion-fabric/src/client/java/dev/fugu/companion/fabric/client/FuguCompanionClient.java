package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatRuneTreeState;
import dev.fugu.companion.client.alchemy.AlchemyClientState;
import dev.fugu.companion.client.auction.AuctionClientState;
import dev.fugu.companion.client.casino.CasinoClientState;
import dev.fugu.companion.client.gacha.GachaClientState;
import dev.fugu.companion.client.koma.KomaClientState;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.cooking.CookingClientState;
import dev.fugu.companion.client.fishing.FishingClientState;
import dev.fugu.companion.client.forge.ForgeClientState;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.craft.WorkbenchPanelState;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.client.raid.RaidUiClientState;
import dev.fugu.companion.client.shop.ShopClientState;
import dev.fugu.companion.client.signshop.SignShopClientState;
import dev.fugu.companion.client.treasury.TreasuryClientState;
import dev.fugu.companion.client.navigation.VanillaStationChipState;
import dev.fugu.companion.fabric.client.craft.WorkbenchNetworking;
import dev.fugu.companion.fabric.client.craft.WorkbenchOverlay;
import dev.fugu.companion.fabric.client.navigation.VanillaStationOverlay;
import dev.fugu.companion.fabric.client.alchemy.AlchemyNetworking;
import dev.fugu.companion.fabric.client.auction.AuctionNetworking;
import dev.fugu.companion.fabric.client.casino.CasinoNetworking;
import dev.fugu.companion.fabric.client.cooking.CookingNetworking;
import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import dev.fugu.companion.fabric.client.cooking.FuguCookingScreen;
import dev.fugu.companion.fabric.client.fishing.FishingNetworking;
import dev.fugu.companion.fabric.client.fishing.FishingTerminalScreen;
import dev.fugu.companion.fabric.client.forge.EnchantForgeScreen;
import dev.fugu.companion.fabric.client.forge.ForgeNetworking;
import dev.fugu.companion.fabric.client.gacha.GachaNetworking;
import dev.fugu.companion.fabric.client.signshop.SignShopNetworking;
import dev.fugu.companion.fabric.client.treasury.TreasuryNetworking;
import dev.fugu.companion.fabric.client.koma.KomaNetworking;
import dev.fugu.companion.fabric.client.life.FuguLifeScreen;
import dev.fugu.companion.fabric.client.life.LifeClientNetworking;
import dev.fugu.companion.fabric.client.life.LifeClientState;
import dev.fugu.companion.fabric.client.life.LifeHudOverlay;
import dev.fugu.companion.fabric.client.life.LifeVfxWorldRenderer;
import dev.fugu.companion.fabric.client.lounge.LoungeNetworking;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.onboarding.FirstActionToastOverlay;
import dev.fugu.companion.fabric.client.onboarding.OnboardingMiniHudOverlay;
import dev.fugu.companion.fabric.client.guide.GuideNetworking;
import dev.fugu.companion.fabric.client.onboarding.OnboardingNetworking;
import dev.fugu.companion.fabric.client.quickaction.QuickActionNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.map.MapClientMod;
import dev.fugu.companion.fabric.client.map.MapTileAtlas;
import dev.fugu.companion.fabric.client.voice.ChatVoiceUi;
import dev.fugu.companion.fabric.client.voice.VoiceInputSettings;
import dev.fugu.companion.fabric.client.voice.VoiceNetworking;
import dev.fugu.companion.fabric.client.voice.VoicePlaybackService;
import dev.fugu.companion.fabric.client.boss.AshvaldAtmosphereClient;
import dev.fugu.companion.fabric.client.boss.AshvaldBossHudOverlay;
import dev.fugu.companion.fabric.client.boss.AshvaldBossRenderer;
import dev.fugu.companion.fabric.client.boss.AshvaldCinderSky;
import dev.fugu.companion.fabric.client.boss.BossRenderNetworking;
import dev.fugu.companion.fabric.client.boss.HuntLobbyNetworking;
import dev.fugu.companion.fabric.client.raid.FuguRaidScreen;
import dev.fugu.companion.fabric.client.raid.RaidHudNetworking;
import dev.fugu.companion.fabric.client.raid.RaidHudOverlay;
import dev.fugu.companion.fabric.client.raid.RaidUiNetworking;
import dev.fugu.companion.fabric.client.tab.TabNetworking;
import dev.fugu.companion.fabric.client.tab.TabOverlayController;
import dev.fugu.companion.fabric.client.tv.TvClientNetworking;
import dev.fugu.companion.fabric.client.tv.TvClientRuntime;
import dev.fugu.companion.fabric.client.tv.TvWorldScreenRenderer;
import dev.fugu.companion.client.media.ClipboardImageReader;
import dev.fugu.companion.client.media.MediaGatewaySetting;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.client.media.MediaSessionParse;
import dev.fugu.companion.client.media.MediaUploadClient;
import dev.fugu.companion.fabric.media.ImageCompress;
import dev.fugu.companion.fabric.media.ImageFileCheck;
import dev.fugu.companion.fabric.media.ImageFolderList;
import dev.fugu.companion.fabric.media.UploadMessages;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * I-005 upload (clipboard image pasted with Ctrl+V in chat, file J) and click-to-load
 * preview, plus life skill slots ({@code /life1}, {@code /life2}; defaults ; / ').
 * Keys are rebindable in Controls.
 */
public final class FuguCompanionClient implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final int DEFAULT_PICK_FILE_KEY = GLFW.GLFW_KEY_J;
    public static final int DEFAULT_JOB_SKILL_1_KEY = GLFW.GLFW_KEY_SEMICOLON;
    public static final int DEFAULT_JOB_SKILL_2_KEY = GLFW.GLFW_KEY_APOSTROPHE;
    private static final AtomicReference<MediaSessionParse.Session> SESSION = new AtomicReference<>();
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    // B-296: connection/world generation counters. Single increment owner is this class
    // (DISCONNECT / LEVEL handlers below); consumers only read via the getters.
    private static final AtomicLong CONNECTION_GENERATION = new AtomicLong(1L);
    private static final AtomicLong WORLD_GENERATION = new AtomicLong(1L);
    private static FuguCompanionClient INSTANCE;

    /** Current connection generation (starts at 1; incremented only by the DISCONNECT handler). */
    public static long connectionGeneration() {
        return CONNECTION_GENERATION.get();
    }

    /** Current world generation (starts at 1; incremented only by the LEVEL handler). */
    public static long worldGeneration() {
        return WORLD_GENERATION.get();
    }

    private KeyMapping pickFileKey;
    private static KeyMapping jobSkill1Key;
    private static KeyMapping jobSkill2Key;
    private KeyMapping fovEffectKey;
    private KeyMapping reduceMotionKey;
    private String fileGatewayUrl = MediaGatewaySetting.DEFAULT_GATEWAY;
    private boolean autoComplete = true;
    private boolean autoDiscord = true;
    private boolean configLoaded;

    @Override
    public void onInitializeClient() {
        INSTANCE = this;
        ClipboardImageReader.ensureAwtClipboardAllowed();
        FuguHudStateTicker.register();

        CompanionNetworking.register();
        CombatNetworking.register();
        CombatTreeNetworking.register();
        CombatMotionNetworking.register();
        ShopNetworking.register();
        SignShopNetworking.register();
        TreasuryNetworking.register();
        MarketNetworking.register();
        PetNetworking.register();
        FishingNetworking.register();
        LifeClientNetworking.register();
        CookingNetworking.register();
        CookingVisualGpuCache.get().registerReloadListener();
        ForgeNetworking.register();
        CasinoNetworking.register();
        AlchemyNetworking.register();
        AuctionNetworking.register();
        GachaNetworking.register();
        KomaNetworking.register();
        LoungeNetworking.register();
        RaidHudNetworking.register();
        BossRenderNetworking.register();
        HuntLobbyNetworking.register();
        RaidUiNetworking.register();
        OnboardingNetworking.register();
        GuideNetworking.register();
        QuickActionNetworking.register();
        WorkbenchNetworking.register();
        TabNetworking.register();
        TabOverlayController.register();
        MediaPreviewNetworking.register();
        TvClientNetworking.register();
        TvClientRuntime.register();
        TvWorldScreenRenderer.register();
        VoiceNetworking.register();
        MediaConfigNetworking.register();
        DiscordEmojiNetworking.register();
        DiscordEmojiTextureCache.register();
        CompanionHudState.get().setChatSoundListener(() -> playChatSound(Minecraft.getInstance()));
        InlineThumbs.register();
        InlineThumbs.reload(Minecraft.getInstance());
        MoneyHudOverlay.register();
        EnchantTooltipHandler.register();
        InventoryEnchantOverlay.register();
        InventoryRuneBuffOverlay.register();
        InventoryCombatTabOverlay.register();
        WorkbenchOverlay.register();
        VanillaStationOverlay.register();
        SlotOddsHudOverlay.register();
        CombatHudOverlay.register();
        LifeHudOverlay.register();
        RaidHudOverlay.register();
        AshvaldBossHudOverlay.register();
        MarketNewsToastOverlay.register();
        OnboardingMiniHudOverlay.register();
        FirstActionToastOverlay.register();
        PetStatusHudOverlay.register();
        PetPettingHudOverlay.register();
        PetBackAccessoryAmbientParticles.register();
        CombatStudioOverlay.register();
        CombatWorldVfxRenderer.register();
        LifeVfxWorldRenderer.register();
        AshvaldBossRenderer.register();
        AshvaldAtmosphereClient.register();
        AshvaldCinderSky.register();
        JukeboxClientMod.init();
        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) ->
                        client.execute(
                                () -> {
                                    ensureConfig(client);
                                    Path joinDir =
                                            client.gameDirectory == null
                                                    ? null
                                                    : client.gameDirectory.toPath();
                                    CombatClientSettings.get().ensureLoaded(joinDir);
                                    MapClientSettings.get().ensureLoaded(joinDir);
                                    DiscordEmojiClientState.get().ensureLoaded(joinDir);
                                    DiscordEmojiTextureCache.get().configureForGameDir(joinDir);
                                    PetClientState.get().ensureLoaded(joinDir);
                                    WorkbenchPanelState.get().ensureLoaded(joinDir);
                                    VanillaStationChipState.get().ensureLoaded(joinDir);
                                    CombatStudioController.get().configureForGameDir(joinDir);
                                    MediaGatewayState.localGateway(fileGatewayUrl);
                                    String address =
                                            client.getCurrentServer() == null
                                                    ? null
                                                    : client.getCurrentServer().ip;
                                    MediaGatewayState.localServer(
                                            MediaGatewaySetting.isLoopbackAddress(address));
                                    LOG.info(
                                            "media routing localServer={} localGateway={}",
                                            MediaGatewayState.localServer(),
                                            MediaGatewayState.localGateway());
                                    CompanionNetworking.onPlayJoin();
                                    CookingNetworking.onPlayJoin();
                                    HubClientMod.onPlayJoin(client);
                                    OnboardingNetworking.resetState();
                                    QuickActionNetworking.resetState();
                                    JukeboxClientMod.onPlayJoin(client);
                                    ClientUpdateProbe.onJoin(client);
                                    InlineThumbs.reload(client);
                                    InlineThumbs.rescan(client);
                                }));
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) ->
                        client.execute(
                                () -> {
                                    MediaGatewayState.clear();
                                    ClientUpdateProbe.onDisconnect();
                                    CompanionHudState.get().reset();
                                    CombatHudState.get().reset();
                                    CombatRuneTreeState.get().clear();
                                    ShopClientState.get().clear();
                                    SignShopClientState.get().clear();
                                    TreasuryClientState.get().clear();
                                    MarketClientState.get().clear();
                                    PetClientState.get().clear();
                                    FishingClientState.get().clear();
                                    LifeClientState.get().reset();
                                    CookingClientState.get().clear();
                                    CookingVisualGpuCache.get().clear(client);
                                    CookingNetworking.clearRequestCooldowns();
                                    CookingNetworking.onDisconnect();
                                    ForgeClientState.get().clear();
                                    if (client.gui != null
                                            && client.gui.screen() instanceof FishingTerminalScreen screen) {
                                        screen.markClosedByServer();
                                        client.gui.setScreen(null);
                                    } else if (client.gui != null
                                            && client.gui.screen() instanceof FuguCookingScreen cookingScreen) {
                                        cookingScreen.markClosedByServer();
                                        client.gui.setScreen(null);
                                    } else if (client.gui != null
                                            && client.gui.screen() instanceof EnchantForgeScreen forgeScreen) {
                                        forgeScreen.markClosedByServer();
                                        client.gui.setScreen(null);
                                    } else if (client.gui != null
                                            && client.gui.screen() instanceof FuguLifeScreen lifeScreen) {
                                        lifeScreen.markClosedByServer();
                                        client.gui.setScreen(null);
                                    } else if (client.gui != null
                                            && client.gui.screen() instanceof FuguRaidScreen raidScreen) {
                                        raidScreen.markServerClosed();
                                        client.gui.setScreen(null);
                                    }
                                    PetBackAccessoryState.get().clear();
                                    PetBackAccessoryTextures.closeIfLoaded();
                                    PetPettingInputController.get().reset();
                                    CasinoClientState.get().reset();
                                    AlchemyClientState.get().reset();
                                    AuctionClientState.get().reset();
                                    GachaClientState.get().reset();
                                    KomaClientState.get().reset();
                                    LoungeClientState.get().clear();
                                    RaidHudState.get().reset();
                                    MapClientState.get().reset();
                                    MapTileAtlas.get().release();
                                    BossRenderNetworking.clearState();
                                    HuntLobbyNetworking.clearState(client);
                                    RaidUiClientState.get().reset();
                                    WorkbenchPanelState.get().resetOnDisconnect();
                                    TraderBbModelLoader.clearCache();
                                    CombatCameraController.reset();
                                    CombatStudioController.get().reset();
                                    CombatMotionRuntime.get().reset();
                                    CombatHudOverlay.resetSessionState();
                                    HitFeedbackRuntime.get().clear();
                                    CombatNetworking.clearBuffer();
                                    FovEffect.clear();
                                    InlineThumbs.clear(client);
                                    CONNECTION_GENERATION.incrementAndGet();
                                    ChatVoiceUi.onDisconnect();
                                    VoicePlaybackService.onDisconnect(client);
                                    DiscordEmojiClientState.get().reset();
                                    DiscordEmojiTextureCache.get().clear(client);
                                    ChatEmojiRenderer.reset();
                                    HubClientMod.onDisconnect(client);
                                    OnboardingNetworking.resetState();
                                    QuickActionNetworking.resetState();
                                    JukeboxClientMod.onDisconnect(client);
                                    TabOverlayController.onDisconnect();
                                }));
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register(
                (client, level) -> {
                    FovEffect.clear();
                    CombatMotionRuntime.get().reset();
                    CombatHudOverlay.resetSessionState();
                    HitFeedbackRuntime.get().clear();
                    AlchemyClientState.get().reset();
                    KomaClientState.get().reset();
                    RaidHudState.get().reset();
                    MapClientState.get().reset();
                    MapTileAtlas.get().release();
                    BossRenderNetworking.clearState();
                    HuntLobbyNetworking.clearState(client);
                    RaidUiClientState.get().reset();
                    PetClientState.get().clear();
                    FishingClientState.get().clear();
                    LifeClientState.get().clearForLevelChange();
                    CookingClientState.get().clear();
                    CookingVisualGpuCache.get().clear(client);
                    CookingNetworking.clearRequestCooldowns();
                    ForgeClientState.get().clear();
                    WORLD_GENERATION.incrementAndGet();
                    ChatVoiceUi.onLevelChange();
                    VoicePlaybackService.onLevelChange(client);
                    if (client.gui != null
                            && client.gui.screen() instanceof FishingTerminalScreen screen) {
                        screen.markClosedByServer();
                        client.gui.setScreen(null);
                    } else if (client.gui != null
                            && client.gui.screen() instanceof FuguCookingScreen cookingScreen) {
                        cookingScreen.markClosedByServer();
                        client.gui.setScreen(null);
                    } else if (client.gui != null
                            && client.gui.screen() instanceof EnchantForgeScreen forgeScreen) {
                        forgeScreen.markClosedByServer();
                        client.gui.setScreen(null);
                    } else if (client.gui != null
                            && client.gui.screen() instanceof FuguLifeScreen lifeScreen) {
                        lifeScreen.markClosedByServer();
                        client.gui.setScreen(null);
                    } else if (client.gui != null
                            && client.gui.screen() instanceof FuguRaidScreen raidScreen) {
                        raidScreen.markServerClosed();
                        client.gui.setScreen(null);
                    }
                    PetBackAccessoryState.get().clear();
                    PetPettingInputController.get().reset();
                    CompanionHudState.get().clearEquipPanel();
                    LoungeClientState.get().clear();
                    HubClientMod.onLevelChange(client);
                    JukeboxClientMod.onLevelChange(client);
                });

        pickFileKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.pick_file",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_PICK_FILE_KEY,
                                KeyMapping.Category.MISC));
        jobSkill1Key =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jobskill1",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_JOB_SKILL_1_KEY,
                                KeyMapping.Category.MISC));
        jobSkill2Key =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jobskill2",
                                InputConstants.Type.KEYSYM,
                                DEFAULT_JOB_SKILL_2_KEY,
                                KeyMapping.Category.MISC));
        fovEffectKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.fov_effect",
                                InputConstants.Type.KEYSYM,
                                InputConstants.UNKNOWN.getValue(),
                                KeyMapping.Category.MISC));
        reduceMotionKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.reduce_motion",
                                InputConstants.Type.KEYSYM,
                                InputConstants.UNKNOWN.getValue(),
                                KeyMapping.Category.MISC));
        CombatKeyBindings.register();
        HubClientMod.init();
        MapClientMod.init();

        ClientTickEvents.END_CLIENT_TICK.register(
                client -> {
                    Path gameDir = client.gameDirectory == null ? null : client.gameDirectory.toPath();
                    FovClientSettings.ensureLoaded(gameDir);
                    VoiceInputSettings.ensureLoaded(gameDir);
                    CombatClientSettings.get().ensureLoaded(gameDir);
                    DiscordEmojiClientState.get().ensureLoaded(gameDir);
                    PetClientState.get().ensureLoaded(gameDir);
                    CombatCameraController.tick(client);
                    CombatStudioController.get().tick(client);
                    CombatMotionRuntime.get().tick(client);
                    PetPettingInputController.get().tick(client);
                    PetEmoteRuntime.tickAmbientParticles(client);
                    ForgeClientState.get().pruneExpired(System.currentTimeMillis());
                    CombatNetworking.flushBufferedInput();
                    InlineThumbs.ensure(client);
                    InlineThumbs.tick(client);
                    ChatVoiceUi.tick(client);
                    VoicePlaybackService.tick(client);
                    DiscordEmojiTextureCache.get().tick(client);
                    ChatEmojiRenderer.tick(client);
                    CompanionNetworking.clientTick();
                    LifeClientState.get().tick();
                    CookingNetworking.tick();
                    JukeboxClientMod.onClientTick(client);
                    TabOverlayController.tick(client);
                    while (pickFileKey.consumeClick()) {
                        try {
                            ensureConfig(client);
                            onPickFile(client);
                        } catch (Throwable t) {
                            Throwable cause = t.getCause();
                            LOG.warn(
                                    "file pick failed: {} cause={}",
                                    t.getClass().getSimpleName(),
                                    cause == null ? "-" : cause.getClass().getSimpleName());
                            tell(client, "ファイル選択に失敗しました");
                        }
                    }
                    while (jobSkill1Key.consumeClick()) {
                        if (!CombatHudState.get().isCombatMode()) {
                            runCommand(client, "life1");
                        }
                    }
                    while (jobSkill2Key.consumeClick()) {
                        if (!CombatHudState.get().isCombatMode()) {
                            runCommand(client, "life2");
                        }
                    }
                    while (fovEffectKey.consumeClick()) {
                        FovClientSettings.toggleFovEffect();
                        tell(client, FovClientSettings.fovEffect() ? "FOV演出: オン" : "FOV演出: オフ");
                    }
                    while (reduceMotionKey.consumeClick()) {
                        FovClientSettings.toggleReduceMotion();
                        ChatEmojiRenderer.requestRefresh();
                        tell(
                                client,
                                FovClientSettings.reduceMotion() ? "動きを減らす: オン" : "動きを減らす: オフ");
                    }
                    handleCombatKeybinds(client);
                    HubClientMod.onClientTick(client);
                });
        LOG.info(
                "Fugu Companion keys: file=J, jobskill1=; (/life1), jobskill2=' (/life2), combat=G/Q/E/R/Z/X/F/V/C/I/K/L; FOV effect on; money HUD enabled");
    }

    private void ensureConfig(Minecraft client) {
        if (configLoaded || client.gameDirectory == null) {
            return;
        }
        configLoaded = true;
        try {
            Path cfgDir = client.gameDirectory.toPath().resolve("config").resolve("fugu-companion");
            Files.createDirectories(cfgDir);
            Path cfg = cfgDir.resolve("media.properties");
            if (!Files.isRegularFile(cfg)) {
                Files.writeString(
                        cfg,
                        """
                        gateway=http://127.0.0.1:8787
                        autoComplete=true
                        autoDiscord=true
                        # imageFolders は ; 区切り。空ならピクチャ、ダウンロード、デスクトップ、スクリーンショット
                        imageFolders=
                        # inlineThumbnails=false でチャットの小さい画像を出さない
                        inlineThumbnails=true
                        # サムネの最大枠（GUI 単位。GUI スケールを掛ける前の px）
                        inlineThumbWidthPx=200
                        inlineThumbHeightPx=72
                        """,
                        StandardCharsets.UTF_8);
            }
            Properties p = new Properties();
            try (var in = Files.newInputStream(cfg)) {
                p.load(in);
            }
            fileGatewayUrl = p.getProperty("gateway", fileGatewayUrl).trim();
            MediaGatewayState.localGateway(fileGatewayUrl);
            autoComplete = Boolean.parseBoolean(p.getProperty("autoComplete", "true"));
            autoDiscord = Boolean.parseBoolean(p.getProperty("autoDiscord", "true"));
            LOG.info(
                    "media config gateway={} autoComplete={} autoDiscord={}",
                    fileGatewayUrl,
                    autoComplete,
                    autoDiscord);
        } catch (Exception ex) {
            LOG.warn("config load failed: {}", ex.toString());
        }
    }

    /**
     * B-288 Ctrl+V entry point from the chat input: when the clipboard holds an image,
     * run the existing one-shot upload (which notifies {@code UPLOADING} when a previous
     * upload is still busy) and return {@code true} so the caller consumes the paste and
     * the draft text stays untouched. Returns {@code false} without notifying when there
     * is no image, letting vanilla paste plain text as usual. Clipboard contents are
     * never logged.
     */
    public static boolean pasteClipboardImageFromChat(Minecraft client) {
        if (client == null || client.player == null) {
            return false;
        }
        FuguCompanionClient self = INSTANCE;
        if (self == null) {
            return false;
        }
        try {
            ClipboardImageReader.Result clip = ClipboardImageReader.readPng();
            if (clip == null || !clip.ok() || clip.pngBytes() == null) {
                return false;
            }
            self.ensureConfig(client);
            self.oneShotUpload(client, clip.pngBytes());
            return true;
        } catch (Throwable t) {
            LOG.warn("clipboard image paste failed: {}", t.getClass().getSimpleName());
            return false;
        }
    }

    private void onPickFile(Minecraft client) {
        if (client.player == null) {
            return;
        }
        if (client.gui.screen() instanceof ImagePickScreen) {
            tell(client, UploadMessages.STILL_PICKING);
            return;
        }
        if (BUSY.get()) {
            tell(client, UploadMessages.UPLOADING);
            return;
        }
        client.mouseHandler.releaseMouse();
        LOG.info("image picker opening");
        tell(client, UploadMessages.CHOOSE);
        Path gameDir = client.gameDirectory == null ? Path.of(".") : client.gameDirectory.toPath();
        // setScreen only. setScreenAndShow calls renderFrame from this tick; if that render
        // throws, the window surface stays acquired and later frames are never presented.
        client.gui.setScreen(
                new ImagePickScreen(
                        gameDir,
                        path -> uploadFile(client, path),
                        () -> tell(client, "ファイル選択をキャンセルしました"),
                        message -> tell(client, message)));
    }

    private void uploadFile(Minecraft client, Path path) {
        if (client.player == null) {
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            tell(client, UploadMessages.UPLOADING);
            return;
        }
        String subject = client.player.getUUID().toString();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                if (path == null || !Files.isRegularFile(path)) {
                                    client.execute(() -> tell(client, "ファイルを読めません"));
                                    return;
                                }
                                long size = Files.size(path);
                                String inputProblem = ImageFolderList.inputSizeProblem(size);
                                if (inputProblem != null) {
                                    client.execute(() -> tell(client, inputProblem));
                                    return;
                                }
                                if (size > ImageFileCheck.MAX_BYTES) {
                                    client.execute(() -> tell(client, UploadMessages.COMPRESSING));
                                }
                                byte[] raw = Files.readAllBytes(path);
                                String name =
                                        path.getFileName() == null ? "" : path.getFileName().toString();
                                ImageCompress.Result compressed = ImageCompress.compress(raw, name);
                                if (!compressed.ok()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    compressed.code())));
                                    return;
                                }
                                ImageFileCheck.Result checked =
                                        ImageFileCheck.checkFormat(compressed.bytes());
                                if (!checked.ok()
                                        || !checked.mime().equals(compressed.mime())
                                        || compressed.outputBytes() > ImageFileCheck.MAX_BYTES) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    checked.ok()
                                                                            ? "STILL_TOO_LARGE"
                                                                            : checked.code())));
                                    return;
                                }
                                if (compressed.changed()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressed(
                                                                    compressed.originalBytes(),
                                                                    compressed.outputBytes(),
                                                                    compressed.note())));
                                }
                                uploadNow(client, compressed.bytes(), compressed.mime(), subject);
                            } catch (Exception ex) {
                                client.execute(() -> tell(client, "ファイルを読めません"));
                            } finally {
                                BUSY.set(false);
                            }
                        },
                        "fugu-media-file");
        thread.setDaemon(true);
        thread.start();
    }

    private void oneShotUpload(Minecraft client, byte[] png) {
        if (client.player == null) {
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            tell(client, UploadMessages.UPLOADING);
            return;
        }
        String subject = client.player.getUUID().toString();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                if (png.length > ImageFileCheck.MAX_BYTES) {
                                    client.execute(() -> tell(client, UploadMessages.COMPRESSING));
                                }
                                ImageCompress.Result compressed =
                                        ImageCompress.compress(png, "clipboard.png");
                                if (!compressed.ok()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    compressed.code())));
                                    return;
                                }
                                ImageFileCheck.Result checked =
                                        ImageFileCheck.checkFormat(compressed.bytes());
                                if (!checked.ok()
                                        || !checked.mime().equals(compressed.mime())
                                        || compressed.outputBytes() > ImageFileCheck.MAX_BYTES) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    checked.ok()
                                                                            ? "STILL_TOO_LARGE"
                                                                            : checked.code())));
                                    return;
                                }
                                if (compressed.changed()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressed(
                                                                    compressed.originalBytes(),
                                                                    compressed.outputBytes(),
                                                                    compressed.note())));
                                }
                                uploadNow(client, compressed.bytes(), compressed.mime(), subject);
                            } finally {
                                BUSY.set(false);
                            }
                        },
                        "fugu-media-oneshot");
        thread.setDaemon(true);
        thread.start();
    }

    private void uploadNow(Minecraft client, byte[] body, String mime, String subject) {
        MediaSessionParse.Session cached = SESSION.get();
        List<String> gateways =
                MediaGatewaySetting.uploadOrder(
                        MediaGatewayState.serverGateway(),
                        cached == null ? null : cached.gatewayUrl(),
                        fileGatewayUrl,
                        MediaGatewayState.localServer());
        LOG.info(
                "media upload gateway={} candidates={} localServer={}",
                gateways.get(0),
                gateways.size(),
                MediaGatewayState.localServer());
        client.execute(() -> tell(client, "一撃 upload… (" + body.length + " bytes)"));
        Exception last = null;
        for (int i = 0; i < gateways.size(); i++) {
            String gateway = gateways.get(i);
            try {
                if (uploadVia(client, gateway, body, mime, subject)) {
                    return;
                }
            } catch (Exception ex) {
                last = ex;
                LOG.warn(
                        "media upload failed gateway={} error={}",
                        gateway,
                        ex.getClass().getSimpleName());
            }
            if (i + 1 < gateways.size()) {
                LOG.info("media upload fallback next={}", gateways.get(i + 1));
                client.execute(() -> tell(client, "送り先を切り替えます…"));
            }
        }
        String message = last == null ? "token 発行失敗（Gateway 起動？）" : UploadMessages.ioFailure(last);
        client.execute(() -> tell(client, message));
    }

    /** Returns false when a token could not be minted, so the caller can try the next gateway. */
    private boolean uploadVia(
            Minecraft client, String gateway, byte[] body, String mime, String subject)
            throws Exception {
        MediaUploadClient api = new MediaUploadClient(gateway, 3000, 20000);
        String grant =
                sameGateway(api.baseUrl(), MediaGatewayState.serverGateway())
                                || (MediaGatewayState.localServer()
                                        && sameGateway(
                                                api.baseUrl(), MediaGatewayState.localGateway()))
                        ? MediaGatewayState.serverGrant()
                        : "";
        Optional<String> minted = api.issueToken(subject, grant);
        String token = minted.orElse(null);
        if (token == null) {
            MediaSessionParse.Session cached = SESSION.get();
            if (cached != null && sameGateway(api.baseUrl(), cached.gatewayUrl())) {
                token = cached.token();
            }
        } else {
            SESSION.set(new MediaSessionParse.Session(api.baseUrl(), token, subject));
        }
        if (token == null || token.isBlank()) {
            LOG.info("media token unavailable gateway={}", gateway);
            return false;
        }
        MediaUploadClient.UploadResult r = api.uploadBytes(token, body, mime);
        client.execute(
                () -> {
                    if (!r.ok()) {
                        tell(client, UploadMessages.rejected(r.code()));
                        return;
                    }
                    String id = r.assetId();
                    tell(client, "UPLOAD_OK assetId=" + id);
                    if (autoComplete) {
                        runCommand(client, "media complete " + id);
                    }
                    if (autoDiscord) {
                        runCommand(client, "media discord " + id);
                    }
                    if (!autoComplete && !autoDiscord) {
                        tell(client, "→ /media complete " + id);
                    }
                });
        return true;
    }

    private static boolean sameGateway(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        return stripTrailingSlash(first).equals(stripTrailingSlash(second));
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    /**
     * Dynamic key label for a life-skill slot ({@code 1} = {@code ;} / {@code 2} = {@code '}
     * by default, following the player's rebind). Falls back to the default glyph before
     * key registration and {@code "?"} for any other slot.
     */
    public static String jobSkillKeyLabel(int slot) {
        KeyMapping mapping = slot == 1 ? jobSkill1Key : slot == 2 ? jobSkill2Key : null;
        if (slot != 1 && slot != 2) {
            return "?";
        }
        if (mapping == null || mapping.isUnbound()) {
            return slot == 2 ? "'" : ";";
        }
        String label = mapping.getTranslatedKeyMessage().getString();
        return label == null || label.isBlank() ? (slot == 2 ? "'" : ";") : label;
    }

    private static void runCommand(Minecraft client, String commandWithoutSlash) {
        if (client.getConnection() == null) {
            return;
        }
        client.getConnection().sendCommand(commandWithoutSlash);
    }

    private static void handleCombatKeybinds(Minecraft client) {
        while (CombatKeyBindings.combatModeKey().consumeClick()) {
            CombatNetworking.sendAction("MODE:TOGGLE");
        }
        while (CombatKeyBindings.combatSkill1Key().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.triggerSkill(0);
            }
        }
        while (CombatKeyBindings.combatSkill2Key().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.triggerSkill(1);
            }
        }
        while (CombatKeyBindings.combatSkill3Key().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.triggerSkill(2);
            }
        }
        while (CombatKeyBindings.combatSkill4Key().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.triggerSkill(3);
            }
        }
        while (CombatKeyBindings.combatSkill5Key().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.triggerSkill(4);
            }
        }
        while (CombatKeyBindings.combatDodgeKey().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.triggerDodge();
            }
        }
        while (CombatKeyBindings.combatUltKey().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.triggerSkill(5);
            }
        }
        while (CombatKeyBindings.combatMacroKey().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatNetworking.sendAction("MACRO");
            }
        }
        while (CombatKeyBindings.combatMenuKey().consumeClick()) {
            if (client.player != null && client.gui.screen() == null) {
                client.gui.setScreen(new CombatMenuScreen(null));
            }
        }
        while (CombatKeyBindings.combatPerspectiveKey().consumeClick()) {
            CombatCameraController.toggleCombatPerspective(client);
        }
        while (CombatKeyBindings.combatShoulderKey().consumeClick()) {
            if (CombatHudState.get().isCombatMode()) {
                CombatCameraController.toggleShoulderSide(client);
            }
        }
    }

    private static void playChatSound(Minecraft client) {
        if (client == null) {
            return;
        }
        Runnable play =
                () -> {
                    if (client.getSoundManager() != null) {
                        client.getSoundManager()
                                .play(
                                        SimpleSoundInstance.forUI(
                                                SoundEvents.NOTE_BLOCK_PLING.value(),
                                                1.35f,
                                                0.6f));
                    }
                };
        if (client.isSameThread()) {
            play.run();
        } else {
            client.execute(play);
        }
    }

    private static void tell(Minecraft client, String msg) {
        if (client.player != null) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + msg));
        }
    }
}
