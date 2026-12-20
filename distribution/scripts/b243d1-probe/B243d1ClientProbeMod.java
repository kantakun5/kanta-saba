package dev.fugu.b243d1probe;

import com.mojang.blaze3d.platform.NativeImage;
import com.pulse.legacyfreecam.api.Feature;
import com.pulse.legacyfreecam.api.Policy;
import com.pulse.legacyfreecam.client.ClientRuntime;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.fishing.FishingClientState;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.client.ChatEmojiRenderer;
import dev.fugu.companion.fabric.client.ChatEmojiUi;
import dev.fugu.companion.fabric.client.DiscordEmojiTextureCache;
import dev.nyon.bbm.config.ConfigRepository;
import dev.nyon.bbm.config.GameplayConfigSnapshot;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.xolt.freecam.Freecam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class B243d1ClientProbeMod implements ClientModInitializer {
  private static final Logger LOG = LoggerFactory.getLogger("b243d1-client-probe");
  private static final long HARD_TIMEOUT_MS = 220_000L;

  private enum Phase {
    WAIT_JOIN,
    JOIN_PREP,
    POLICY_CHECK,
    BBM_CHECK,
    CLIENT_READY,
    WAIT_STAGE,
    WORLD_SHOT,
    MENU_OPEN,
    MENU_CHEST_WAIT,
    MENU_SHOT,
    FISH_OPEN,
    FISH_SHOT,
    CHAT_OPEN,
    CHAT_SEND,
    CHAT_WAIT_READY,
    CHAT_WAIT_RENDERED,
    CHAT_SHOT,
    FREECAM_ON,
    FREECAM_SHOT,
    FREECAM_OFF,
    BOAT_REQUEST,
    WAIT_BOAT_MOUNTED,
    BOAT_RIDE,
    BOAT_SHOT,
    WAIT_SMITHING_READY,
    SMITHING_OPEN_1,
    SMITHING_PLACE_RAINBOW,
    SMITHING_RAINBOW_WAIT,
    SMITHING_CYAN_PLACE,
    SMITHING_CYAN_WAIT,
    SMITHING_TAKE_CLOSE,
    INHAND_PREP,
    INHAND_SHOT,
    WAIT_PDC_COLOR,
    SMITHING_OPEN_2,
    SMITHING_PLACE_REMOVE,
    SMITHING_REMOVE_WAIT,
    SMITHING_REMOVE_TAKE,
    REMOVED_WAIT,
    WAIT_ALL_OK,
    FINISH,
    DONE
  }

  private final String outRaw = System.getProperty("b243d1.out", "").trim();
  private final String syncRaw = System.getProperty("b243d1.sync", "").trim();
  private final String probeUser = System.getProperty("b243d1.user", "fugubot1").trim();
  private final long startedAtMs = System.currentTimeMillis();
  private final List<String> screenshots = new CopyOnWriteArrayList<>();
  private final List<String> steps = new ArrayList<>();
  private final Map<String, String> loadedMods = new LinkedHashMap<>();
  private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
  private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();
  private Phase phase = Phase.WAIT_JOIN;
  private int tickWait;
  private int subTicks;
  private int packSettleTicks;
  private boolean finished;
  private boolean packAccepted;
  private boolean lifeModeSent;
  private boolean freecamToggledOn;
  private int freecamMoveTicks = 0;
  private boolean boatKeyHeld;
  private int boatRideTicks;
  private double boatStartY;
  private boolean boatStartYRecorded;
  private boolean freecamPolicyVerified;
  private double freecamMaxDistance;
  private double freecamMaxSpeed;
  private boolean fcTripod;
  private boolean fcPlayerControl;
  private boolean fcDisableOnDamage;
  private boolean fcNoclip;
  private boolean fcInteraction;
  private boolean fcFullBright;
  private boolean fcHideSubmersionFog;
  private boolean fcUnloadedChunks;
  private String freecamSummary = "";
  private boolean bbmVerified;
  private float bbmStepHeight;
  private boolean bbmAllowJumpKeybind;
  private double bbmJumpMultiplier;
  private boolean bbmOnlyGroundOrWater;
  private String bbmSummary = "";
  private boolean smithingRainbowLocked;
  private boolean smithingCyanPreview;
  private boolean smithingRemoveKeepsUnbreaking;
  private volatile ServerSocket emojiStubServer;
  private boolean hubMenuOpened;
  private int hubMenuSettleTicks;
  private DiscordEmojiCatalog.Entry chatEmoji0;
  private DiscordEmojiCatalog.Entry chatEmoji1;
  private DiscordEmojiCatalog.Entry chatEmoji2;
  private final List<DiscordEmojiCatalog.Entry> chatRequestedUsable = new ArrayList<>();
  private static final ConcurrentHashMap<String, Integer> EMOJI_SPRITE_BY_ID =
      new ConcurrentHashMap<>();
  private static final AtomicInteger EMOJI_SPRITE_NEXT = new AtomicInteger(0);

  @Override
  public void onInitializeClient() {
    if (!Boolean.getBoolean("b243d1.active")) {
      return;
    }
    ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
    ClientPlayConnectionEvents.DISCONNECT.register((h, c) -> onDisconnect(c));
    LOG.info("B243D1 client probe registered out={} sync={} user={}", outRaw, syncRaw, probeUser);
  }

  private Path outDir(Minecraft client) {
    if (!outRaw.isBlank()) {
      return Path.of(outRaw);
    }
    if (client != null && client.gameDirectory != null) {
      return client.gameDirectory.toPath().resolve("b243d1-report");
    }
    return Path.of("b243d1-report");
  }

  private Path syncDir(Minecraft client) {
    if (!syncRaw.isBlank()) {
      return Path.of(syncRaw);
    }
    return outDir(client).resolve("sync");
  }

  private void onEndTick(Minecraft client) {
    if (finished) {
      return;
    }
    try {
      if (client != null && client.gui != null && client.gui.toastManager() != null) { client.gui.toastManager().clear(); }
      long now = System.currentTimeMillis();
      if (now - startedAtMs > HARD_TIMEOUT_MS) {
        throw new IllegalStateException("Hard timeout exceeded at phase=" + phase);
      }
      Throwable shotErr = screenshotError.getAndSet(null);
      if (shotErr != null) {
        throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
      }
      if (screenshotInFlight.get()) {
        return;
      }
      if (acceptPackConfirmIfOpen(client)) {
        return;
      }
      if (tickWait > 0) {
        tickWait--;
        return;
      }
      runPhase(client, now);
    } catch (Throwable t) {
      failAndStop(client, t);
    }
  }

  private void onDisconnect(Minecraft client) {
    if (finished) {
      return;
    }
    failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
  }

  private void setPhase(Phase next, int waitTicks) {
    phase = next;
    subTicks = 0;
    tickWait = Math.max(0, waitTicks);
  }

  private void recordStep(String name) {
    if (!steps.contains(name)) {
      steps.add(name);
    }
  }

  private void runPhase(Minecraft client, long now) throws Exception {
    switch (phase) {
      case WAIT_JOIN -> tickWaitJoin(client);
      case JOIN_PREP -> tickJoinPrep(client);
      case POLICY_CHECK -> tickPolicyCheck(client);
      case BBM_CHECK -> tickBbmCheck(client);
      case CLIENT_READY -> tickClientReady(client);
      case WAIT_STAGE -> tickWaitStage(client);
      case WORLD_SHOT -> tickWorldShot(client);
      case MENU_OPEN -> tickMenuOpen(client);
      case MENU_CHEST_WAIT -> tickMenuChestWait(client);
      case MENU_SHOT -> tickMenuShot(client);
      case FISH_OPEN -> tickFishOpen(client);
      case FISH_SHOT -> tickFishShot(client);
      case CHAT_OPEN -> tickChatOpen(client);
      case CHAT_SEND -> tickChatSend(client);
      case CHAT_WAIT_READY -> tickChatWaitReady(client);
      case CHAT_WAIT_RENDERED -> tickChatWaitRendered(client);
      case CHAT_SHOT -> tickChatShot(client);
      case FREECAM_ON -> tickFreecamOn(client);
      case FREECAM_SHOT -> tickFreecamShot(client);
      case FREECAM_OFF -> tickFreecamOff(client);
      case BOAT_REQUEST -> tickBoatRequest(client);
      case WAIT_BOAT_MOUNTED -> tickWaitBoatMounted(client);
      case BOAT_RIDE -> tickBoatRide(client);
      case BOAT_SHOT -> tickBoatShot(client);
      case WAIT_SMITHING_READY -> tickWaitSmithingReady(client);
      case SMITHING_OPEN_1 -> tickSmithingOpen(client, Phase.SMITHING_PLACE_RAINBOW);
      case SMITHING_PLACE_RAINBOW -> tickSmithingPlaceRainbow(client);
      case SMITHING_RAINBOW_WAIT -> tickSmithingRainbowWait(client);
      case SMITHING_CYAN_PLACE -> tickSmithingCyanPlace(client);
      case SMITHING_CYAN_WAIT -> tickSmithingCyanWait(client);
      case SMITHING_TAKE_CLOSE -> tickSmithingTakeClose(client);
      case INHAND_PREP -> tickInhandPrep(client);
      case INHAND_SHOT -> tickInhandShot(client);
      case WAIT_PDC_COLOR -> tickWaitPdcColor(client);
      case SMITHING_OPEN_2 -> tickSmithingOpen(client, Phase.SMITHING_PLACE_REMOVE);
      case SMITHING_PLACE_REMOVE -> tickSmithingPlaceRemove(client);
      case SMITHING_REMOVE_WAIT -> tickSmithingRemoveWait(client);
      case SMITHING_REMOVE_TAKE -> tickSmithingRemoveTake(client);
      case REMOVED_WAIT -> tickRemovedWait(client);
      case WAIT_ALL_OK -> tickWaitAllOk(client);
      case FINISH -> tickFinish(client, now);
      case DONE -> { }
    }
  }

  private void tickWaitJoin(Minecraft client) {
    if (client.level == null || client.player == null) {
      return;
    }
    setPhase(Phase.JOIN_PREP, 0);
  }

  private void tickJoinPrep(Minecraft client) {
    if (client.level == null || client.player == null || client.gui.screen() != null) {
      return;
    }
    if (!isUnifiedPackLoaded(client)) {
      packSettleTicks = 0;
      return;
    }
    if (packSettleTicks < 40) {
      packSettleTicks++;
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
      if (subTicks > 40) {
        throw new IllegalStateException("Failed to ensure LIFE mode on join");
      }
      return;
    }
    CombatClientSettings settings = CombatClientSettings.get();
    if (client.gameDirectory != null) {
      settings.ensureLoaded(client.gameDirectory.toPath());
    }
    settings.resetAllHudLayouts();
    CompanionHudState.get().setPerformanceDisplayEnabled(false);
    client.options.setCameraType(CameraType.FIRST_PERSON);
    checkLoadedMods();
    recordStep("join-life-reset");
    setPhase(Phase.POLICY_CHECK, 0);
  }

  private void checkLoadedMods() {
    String[] requiredIds = {
      "fabricloader",
      "fugu-companion",
      "sodium",
      "yet_another_config_lib_v3",
      "fabric-language-kotlin",
      "swinginglanterns",
      "bbm",
      "legacyfreecam",
      "not_enough_glints"
    };
    FabricLoader loader = FabricLoader.getInstance();
    for (String modId : requiredIds) {
      if (!loader.isModLoaded(modId)) {
        throw new IllegalStateException("Required mod not loaded: " + modId);
      }
      String version = loader.getModContainer(modId)
          .map(c -> c.getMetadata().getVersion().getFriendlyString())
          .orElse("unknown");
      if (version == null || version.isBlank()) {
        version = "unknown";
      }
      loadedMods.put(modId, version);
    }
    if (loader.isModLoaded("freecam")) {
      throw new IllegalStateException("Unrestricted freecam mod must not be loaded");
    }
    LOG.info("B243D1 loaded mods verified: {}", loadedMods);
  }

  private void tickPolicyCheck(Minecraft client) {
    Policy p = ClientRuntime.policy();
    if (p == null) {
      subTicks++;
      if (subTicks > 100) {
        throw new IllegalStateException("Freecam policy was null after 100 ticks");
      }
      return;
    }
    freecamMaxDistance = p.maxDistance();
    freecamMaxSpeed = p.maxSpeed();
    fcTripod = p.allows(Feature.TRIPOD);
    fcPlayerControl = p.allows(Feature.PLAYER_CONTROL);
    fcDisableOnDamage = p.allows(Feature.DISABLE_ON_DAMAGE);
    fcNoclip = p.allows(Feature.NOCLIP);
    fcInteraction = p.allows(Feature.INTERACTION);
    fcFullBright = p.allows(Feature.FULL_BRIGHT);
    fcHideSubmersionFog = p.allows(Feature.HIDE_SUBMERSION_FOG);
    fcUnloadedChunks = p.allows(Feature.UNLOADED_CHUNKS);
    if (Math.abs(p.maxDistance() - 64.0) >= 0.01) {
      subTicks++;
      if (subTicks > 100) {
        throw new IllegalStateException(
            "Freecam server policy did not arrive within 100 ticks: " + freecamSummaryText());
      }
      return;
    }
    boolean ok = p.maxDistance() == 64.0
        && p.maxSpeed() == 2.0
        && p.allows(Feature.TRIPOD)
        && !p.allows(Feature.PLAYER_CONTROL)
        && p.allows(Feature.DISABLE_ON_DAMAGE)
        && !p.allows(Feature.NOCLIP)
        && !p.allows(Feature.INTERACTION)
        && !p.allows(Feature.FULL_BRIGHT)
        && !p.allows(Feature.HIDE_SUBMERSION_FOG)
        && !p.allows(Feature.UNLOADED_CHUNKS);
    if (!ok) {
      throw new IllegalStateException("Freecam policy mismatch: " + freecamSummaryText());
    }
    freecamPolicyVerified = true;
    freecamSummary = freecamSummaryText();
    LOG.info("B243D1 freecam policy verified: {}", freecamSummary);
    recordStep("freecam-policy-verified");
    setPhase(Phase.BBM_CHECK, 0);
  }

  private String freecamSummaryText() {
    return "maxDistance=" + freecamMaxDistance
        + " maxSpeed=" + freecamMaxSpeed
        + " TRIPOD=" + fcTripod
        + " PLAYER_CONTROL=" + fcPlayerControl
        + " DISABLE_ON_DAMAGE=" + fcDisableOnDamage
        + " NOCLIP=" + fcNoclip
        + " INTERACTION=" + fcInteraction
        + " FULL_BRIGHT=" + fcFullBright
        + " HIDE_SUBMERSION_FOG=" + fcHideSubmersionFog
        + " UNLOADED_CHUNKS=" + fcUnloadedChunks;
  }

  private void tickBbmCheck(Minecraft client) {
    GameplayConfigSnapshot snap = ConfigRepository.INSTANCE.getRemoteSnapshot();
    if (snap == null) {
      subTicks++;
      if (subTicks > 100) {
        throw new IllegalStateException("BBM remote snapshot was null after 100 ticks");
      }
      return;
    }
    bbmStepHeight = snap.getStepHeight();
    bbmAllowJumpKeybind = snap.getAllowJumpKeybind();
    bbmJumpMultiplier = snap.getKeybindJumpHeightMultiplier();
    bbmOnlyGroundOrWater = snap.getOnlyKeybindJumpOnGroundOrWater();
    bbmSummary = "stepHeight=" + bbmStepHeight
        + " allowJumpKeybind=" + bbmAllowJumpKeybind
        + " keybindJumpHeightMultiplier=" + bbmJumpMultiplier
        + " onlyKeybindJumpOnGroundOrWater=" + bbmOnlyGroundOrWater;
    boolean ok = Math.abs(snap.getStepHeight() - 0.6f) < 1e-3
        && snap.getAllowJumpKeybind()
        && Math.abs(snap.getKeybindJumpHeightMultiplier() - 1.2) < 1e-3
        && snap.getOnlyKeybindJumpOnGroundOrWater();
    if (!ok) {
      throw new IllegalStateException("BBM remote snapshot mismatch: " + bbmSummary);
    }
    bbmVerified = true;
    LOG.info("B243D1 BBM remote snapshot verified: {}", bbmSummary);
    recordStep("bbm-remote-verified");
    setPhase(Phase.CLIENT_READY, 0);
  }

  private void tickClientReady(Minecraft client) throws Exception {
    Path sync = syncDir(client);
    Files.createDirectories(sync);
    Path readyFile = sync.resolve("client-ready.json");
    if (!Files.exists(readyFile)) {
      StringBuilder sb = new StringBuilder(1024);
      sb.append("{\n");
      sb.append("  \"pass\": true,\n");
      sb.append("  \"status\": \"PASS\",\n");
      sb.append("  \"user\": \"").append(escapeJson(probeUser)).append("\",\n");
      sb.append("  \"loadedMods\": {");
      boolean first = true;
      for (Map.Entry<String, String> e : loadedMods.entrySet()) {
        if (!first) {
          sb.append(", ");
        }
        first = false;
        sb.append("\"").append(escapeJson(e.getKey())).append("\": \"")
            .append(escapeJson(e.getValue())).append("\"");
      }
      sb.append("},\n");
      sb.append("  \"freecamModLoaded\": false,\n");
      sb.append("  \"freecamPolicy\": \"").append(escapeJson(freecamSummary)).append("\",\n");
      sb.append("  \"bbmRemoteConfig\": \"").append(escapeJson(bbmSummary)).append("\",\n");
      sb.append("  \"packAccepted\": ").append(packAccepted).append("\n");
      sb.append("}\n");
      Files.writeString(readyFile, sb.toString(), StandardCharsets.UTF_8);
    }
    recordStep("client-ready");
    setPhase(Phase.WAIT_STAGE, 0);
  }

  private void tickWaitStage(Minecraft client) {
    if (Files.exists(syncDir(client).resolve("stage-ready.flag"))) {
      setPhase(Phase.WORLD_SHOT, 35);
    }
  }

  private void tickWorldShot(Minecraft client) {
    if (client.gui.screen() != null) {
      throw new IllegalStateException(
          "Expected no screen for world shot, actual=" + client.gui.screen().getClass().getSimpleName());
    }
    captureScreenshot(client, "01-world-hud-lanterns.png");
    recordStep("01-world-hud-lanterns");
    setPhase(Phase.MENU_OPEN, 0);
  }

  private void tickMenuOpen(Minecraft client) {
    if (!hubMenuOpened) {
      if (subTicks == 0) {
        sendCommand(client, "menu");
      }
      var screen = client.gui.screen();
      if (screen != null && screen.getClass().getSimpleName().equals("HubMenuScreen")) {
        hubMenuOpened = true;
        hubMenuSettleTicks = 0;
        recordStep("hub-menu-companion-opened");
        return;
      }
      subTicks++;
      if (subTicks > 200) {
        throw new IllegalStateException("HubMenuScreen did not open after /menu");
      }
      return;
    }
    hubMenuSettleTicks++;
    if (hubMenuSettleTicks >= 6) {
      sendCommand(client, "menu chest");
      setPhase(Phase.MENU_CHEST_WAIT, 0);
    }
  }

  private void tickMenuChestWait(Minecraft client) {
    if (client.gui.screen() instanceof AbstractContainerScreen<?> acs
        && acs.getMenu().slots.size() >= 54) {
      for (int i = 0; i < 54; i++) {
        if (!acs.getMenu().getSlot(i).getItem().isEmpty()) {
          setPhase(Phase.MENU_SHOT, 12);
          return;
        }
      }
    }
    subTicks++;
    if (subTicks > 160) {
      throw new IllegalStateException("54-slot /menu chest GUI did not open with items after /menu chest");
    }
  }

  private void tickMenuShot(Minecraft client) {
    if (!(client.gui.screen() instanceof AbstractContainerScreen<?> acs)) {
      throw new IllegalStateException("Menu chest container screen closed before menu shot");
    }
    parkCursorTopLeft(client);
    captureScreenshot(client, "02-hub-menu-stone-ui.png");
    if (client.player != null) {
      client.player.closeContainer();
    } else {
      client.gui.setScreen(null);
    }
    recordStep("02-hub-menu-stone-ui");
    setPhase(Phase.FISH_OPEN, 10);
  }

  private void tickFishOpen(Minecraft client) {
    if (subTicks == 0) {
      sendCommand(client, "fish");
    }
    var screen = client.gui.screen();
    if (screen != null
        && screen.getClass().getSimpleName().equals("FishingTerminalScreen")
        && FishingClientState.get().hasSnapshot()) {
      setPhase(Phase.FISH_SHOT, 15);
      return;
    }
    subTicks++;
    if (subTicks > 200) {
      throw new IllegalStateException("FishingTerminalScreen did not open after /fish");
    }
  }

  private void tickFishShot(Minecraft client) {
    var screen = client.gui.screen();
    if (screen == null || !screen.getClass().getSimpleName().equals("FishingTerminalScreen")) {
      throw new IllegalStateException("FishingTerminalScreen closed before fishing shot");
    }
    parkCursorTopLeft(client);
    captureScreenshot(client, "03-companion-fishing-screen.png");
    client.gui.setScreen(null);
    recordStep("03-companion-fishing-screen");
    setPhase(Phase.CHAT_OPEN, 0);
  }

  private void tickChatOpen(Minecraft client) {
    if (subTicks == 0) {
      startEmojiStubServer();
      String stubUrl = "http://127.0.0.1:" + emojiStubServer.getLocalPort();
      MediaGatewayState.localServer(true);
      MediaGatewayState.localGateway(stubUrl);
      if (MediaGatewayState.serverGrant().isBlank()) {
        MediaGatewayState.accept(stubUrl, "b243d1-ephemeral");
      }
      DiscordEmojiTextureCache.get().onMediaConfigUpdated();
      if (client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
        client.gui.hud.getChat().clearMessages(false);
      }
    }
    List<DiscordEmojiCatalog.Entry> usable = DiscordEmojiClientState.get().searchUsable("", 24);
    if (usable.isEmpty()) {
      subTicks++;
      if (subTicks > 100) {
        throw new IllegalStateException("No usable emoji entries for chat emoji check");
      }
      return;
    }
    int requestLimit = Math.min(24, usable.size());
    chatRequestedUsable.clear();
    for (int i = 0; i < requestLimit; i++) {
      DiscordEmojiCatalog.Entry entry = usable.get(i);
      chatRequestedUsable.add(entry);
      DiscordEmojiTextureCache.get().request(entry.id(), entry.animated());
    }
    chatEmoji0 = usable.get(0);
    chatEmoji1 = usable.size() > 1 ? usable.get(1) : chatEmoji0;
    chatEmoji2 = usable.size() > 2 ? usable.get(2) : chatEmoji0;
    setPhase(Phase.CHAT_SEND, 0);
  }

  private void tickChatSend(Minecraft client) {
    if (chatEmoji0 == null || chatEmoji1 == null || chatEmoji2 == null) {
      throw new IllegalStateException("Chat emoji entries not picked before CHAT_SEND");
    }
    if (client.getConnection() == null) {
      throw new IllegalStateException("No connection to send chat emoji message");
    }
    DiscordEmojiCatalog.Entry e0 = chatEmoji0;
    DiscordEmojiCatalog.Entry e1 = chatEmoji1;
    DiscordEmojiCatalog.Entry e2 = chatEmoji2;
    client.getConnection().sendChat("Sodium + Emoji :" + e0.alias() + ": :" + e1.alias() + ": :" + e2.alias() + ":");
    setPhase(Phase.CHAT_WAIT_READY, 4);
  }

  private void tickChatWaitReady(Minecraft client) {
    int ready = 0;
    for (DiscordEmojiCatalog.Entry entry : chatRequestedUsable) {
      DiscordEmojiTextureCache.get().request(entry.id(), entry.animated());
      if (DiscordEmojiTextureCache.get().isReady(entry.id())) {
        ready++;
      }
    }
    if (ready < chatRequestedUsable.size()) {
      subTicks++;
      if (subTicks > 180) {
        throw new IllegalStateException(
            "Emoji textures not ready: " + ready + "/" + chatRequestedUsable.size());
      }
      return;
    }
    if (!(client.gui.screen() instanceof ChatScreen)) {
      client.gui.setScreen(new ChatScreen("", false));
    }
    ChatEmojiRenderer.requestRefresh();
    setPhase(Phase.CHAT_WAIT_RENDERED, 4);
  }

  private void tickChatWaitRendered(Minecraft client) {
    if (chatEmoji0 == null) {
      throw new IllegalStateException("Chat emoji entry missing at CHAT_WAIT_RENDERED");
    }
    if (!ChatEmojiRenderer.renderedEmojiIdsForTest().contains(chatEmoji0.id())) {
      subTicks++;
      if (subTicks % 6 == 0) {
        ChatEmojiRenderer.requestRefresh();
      }
      if (subTicks > 80) {
        throw new IllegalStateException("Chat emoji did not render inline in chat: " + chatEmoji0.id());
      }
      return;
    }
    if (!(client.gui.screen() instanceof ChatScreen)) {
      client.gui.setScreen(new ChatScreen("", false));
      subTicks++;
      if (subTicks > 80) {
        throw new IllegalStateException("ChatScreen did not open before emoji picker");
      }
      return;
    }
    if (!ChatEmojiUi.isPickerOpenForTest()) {
      ChatEmojiUi.setSearchQueryForTest("");
      ChatEmojiUi.setPickerOpenForTest(true);
    }
    if (!ChatEmojiUi.isPickerOpenForTest()) {
      subTicks++;
      if (subTicks > 80) {
        throw new IllegalStateException("Emoji picker failed to open");
      }
      return;
    }
    setPhase(Phase.CHAT_SHOT, 8);
  }

  private void startEmojiStubServer() {
    if (emojiStubServer != null && !emojiStubServer.isClosed()) {
      return;
    }
    try {
      emojiStubServer = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
    } catch (Throwable t) {
      throw new IllegalStateException("Failed to start ephemeral emoji stub server", t);
    }
    Thread thread = new Thread(this::runEmojiStubLoop, "b243d1-emoji-stub");
    thread.setDaemon(true);
    thread.start();
    LOG.info("B243D1 ephemeral emoji stub listening on 127.0.0.1:{}", emojiStubServer.getLocalPort());
  }

  private void runEmojiStubLoop() {
    ServerSocket server = emojiStubServer;
    while (server != null && !server.isClosed()) {
      try {
        Socket socket = server.accept();
        handleEmojiStubSocket(socket);
      } catch (Throwable t) {
        if (server.isClosed()) {
          return;
        }
        LOG.warn("B243D1 emoji stub accept failed", t);
      }
    }
  }

  private void handleEmojiStubSocket(Socket socket) {
    try (socket) {
      socket.setSoTimeout(2000);
      BufferedReader reader =
          new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
      String requestLine = reader.readLine();
      if (requestLine == null) {
        return;
      }
      String id = extractEmojiId(requestLine);
      byte[] png = buildBadgePng(spriteIndexForId(id));
      String headers = "HTTP/1.1 200 OK\r\n"
          + "Content-Type: image/png\r\n"
          + "ETag: \"b243d1\"\r\n"
          + "Content-Length: " + png.length + "\r\n"
          + "Connection: close\r\n"
          + "\r\n";
      OutputStream out = socket.getOutputStream();
      out.write(headers.getBytes(StandardCharsets.US_ASCII));
      out.write(png);
      out.flush();
    } catch (Throwable t) {
      LOG.warn("B243D1 emoji stub request failed", t);
    }
  }

  private static String extractEmojiId(String requestLine) {
    String marker = "/v1/emoji/";
    int start = requestLine.indexOf(marker);
    if (start < 0) {
      return "b243d1";
    }
    int from = start + marker.length();
    int end = from;
    while (end < requestLine.length()) {
      char c = requestLine.charAt(end);
      if (c == '?' || c == ' ' || c == '/' || c == '\r') {
        break;
      }
      end++;
    }
    String id = requestLine.substring(from, end).trim();
    return id.isEmpty() ? "b243d1" : id;
  }

  private static int spriteIndexForId(String emojiId) {
    String key = emojiId == null || emojiId.isBlank() ? "b243d1" : emojiId;
    return EMOJI_SPRITE_BY_ID.computeIfAbsent(key, k -> EMOJI_SPRITE_NEXT.getAndIncrement());
  }

  private static final String[][] EMOJI_SPRITES = {
    {
      "................",
      "....KKKKKKKK....",
      "..KKYYYYYYYYKK..",
      ".KYYYYYYYYYYYYK.",
      ".KYYKKYYYYKKYYK.",
      ".KYYKKYYYYKKYYK.",
      ".KYYYYYYYYYYYYK.",
      ".KYYPPYYYYPPYYK.",
      ".KYYYYYYYYYYYYK.",
      ".KYYYKYYYYKYYYK.",
      ".KYYYYKYYKYYYYK.",
      ".KYYYYYKKYYYYYK.",
      "..KYYyyyyyyyYK..",
      "....KyyyyyyK....",
      ".....KKKKKK.....",
      "................"
    },
    {
      "................",
      "..KKRRRKKRRRKK..",
      ".KRRRWRRRRWRRRK.",
      "KRRWRRRRRRrrRRRK",
      "KRRRRRRRRRRrrrRK",
      "KRRRRRRRRRRrrrrK",
      ".KRRRRRRRRRRrrK.",
      "..KRRRRRRRRrrK..",
      "..KRRRRRRRRrrK..",
      "...KRRRRRRrrK...",
      "....KRRRRRRK....",
      ".....KRRRRK.....",
      "......KRRK......",
      ".......KK.......",
      "................",
      "................"
    },
    {
      ".......KK.......",
      "......KYYK......",
      "......KYWK......",
      ".....KYYYYK.....",
      "....KYYYYYYK....",
      "..KKYYYYYYYYKK..",
      "KKYYYYYYYYYYYYKK",
      ".KYYYyyyyyyYYYK.",
      "..KYYYYyyyyyyK..",
      "...KYYYYYYYYK...",
      "..KYYYK..KYYYK..",
      "..KYYyK..KYYyK..",
      ".KYYYK....KYYYK.",
      ".KYYyK....KYYyK.",
      ".KYYYK....KYYYK.",
      ".KKKKK....KKKKK."
    },
    {
      "................",
      "................",
      "......bbb..KKKK.",
      ".....KKKKKK.KbbK",
      "..KBBBBBBBBKbbBK",
      ".KBBBBBOBBBBKbBK",
      ".KBBKKBBOBBBKbK.",
      ".KBBKKBBOBBBKbK.",
      ".KBBBBBBOBBBKbBK",
      "..KBBBBOOBBBKbBK",
      "...KBBByyBBK.KK.",
      ".....KKKKK..KK..",
      ".......KbbK.....",
      "................",
      "................",
      "................"
    },
    {
      "................",
      "....KKKKKKKK....",
      "...KWLLEEEeeK...",
      "..KLLEEEEEEeeK..",
      "..KLEEEEEEEEeK..",
      ".KKKKKKKKKKKKKK.",
      ".KLLLEEEEEEeeeK.",
      "..KEEEEEEEEeeK..",
      "..KEEEEEEeeeeK..",
      "...KEEEEEEeeK...",
      "....KEEEEEEK....",
      ".....KEEEEK.....",
      "......KEEK......",
      ".......KK.......",
      "................",
      "................"
    },
    {
      "................",
      ".............KLK",
      "............KLCK",
      "...........KLCK.",
      "..........KLCK..",
      "...GG....KLCK...",
      "....GG..KLCK....",
      ".....GGKLCK.....",
      "......GLCK......",
      "......GG........",
      ".....HH.GG......",
      "....HH...GG.....",
      "...HH.....GG....",
      "..HH............",
      ".KGGK...........",
      "................"
    }
  };

  private static int emojiPixelRgba(char c) {
    switch (c) {
      case 'K':
        return 0xFF191924;
      case 'W':
        return 0xFFFFFFFF;
      case 'Y':
        return 0xFFFFD23F;
      case 'y':
        return 0xFFFF9F1C;
      case 'G':
        return 0xFFFFE066;
      case 'P':
        return 0xFFFF8FAB;
      case 'R':
        return 0xFFE63946;
      case 'r':
        return 0xFFC1121F;
      case 'O':
        return 0xFFFF8500;
      case 'B':
        return 0xFF4CC9F0;
      case 'b':
        return 0xFF219EBC;
      case 'E':
        return 0xFF06D6A0;
      case 'e':
        return 0xFF059669;
      case 'C':
        return 0xFF00E5FF;
      case 'c':
        return 0xFF0096C7;
      case 'H':
        return 0xFFB07D3C;
      case 'h':
        return 0xFF6F4518;
      case 'L':
        return 0xFFCCF5FF;
      default:
        return 0x00000000;
    }
  }

  private static byte[] buildBadgePng(int seed) {
    try {
      int sprite = Math.floorMod(seed, 6);
      String[] rows = EMOJI_SPRITES[sprite];
      ByteArrayOutputStream raw = new ByteArrayOutputStream();
      for (int y = 0; y < 16; y++) {
        raw.write(0);
        String row = rows[y];
        for (int x = 0; x < 16; x++) {
          int rgba = emojiPixelRgba(row.charAt(x));
          raw.write((rgba >> 16) & 0xff);
          raw.write((rgba >> 8) & 0xff);
          raw.write(rgba & 0xff);
          raw.write((rgba >> 24) & 0xff);
        }
      }
      Deflater deflater = new Deflater();
      deflater.setInput(raw.toByteArray());
      deflater.finish();
      ByteArrayOutputStream compressed = new ByteArrayOutputStream();
      byte[] buffer = new byte[256];
      while (!deflater.finished()) {
        int written = deflater.deflate(buffer);
        compressed.write(buffer, 0, written);
      }
      deflater.end();
      ByteArrayOutputStream png = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(png);
      out.write(new byte[] {
        (byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
      });
      ByteArrayOutputStream ihdr = new ByteArrayOutputStream();
      DataOutputStream ihdrOut = new DataOutputStream(ihdr);
      ihdrOut.writeInt(16);
      ihdrOut.writeInt(16);
      ihdrOut.writeByte(8);
      ihdrOut.writeByte(6);
      ihdrOut.writeByte(0);
      ihdrOut.writeByte(0);
      ihdrOut.writeByte(0);
      ihdrOut.flush();
      writePngChunk(out, "IHDR", ihdr.toByteArray());
      writePngChunk(out, "IDAT", compressed.toByteArray());
      writePngChunk(out, "IEND", new byte[0]);
      out.flush();
      return png.toByteArray();
    } catch (Throwable t) {
      throw new IllegalStateException("Failed to build badge PNG", t);
    }
  }

  private static void writePngChunk(DataOutputStream out, String type, byte[] data) throws Throwable {
    byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
    out.writeInt(data.length);
    out.write(typeBytes);
    out.write(data);
    CRC32 crc = new CRC32();
    crc.update(typeBytes);
    crc.update(data);
    out.writeInt((int) crc.getValue());
  }

  private void stopEmojiStub() {
    ServerSocket server = emojiStubServer;
    emojiStubServer = null;
    if (server != null) {
      try {
        server.close();
      } catch (Throwable ignored) {
      }
    }
    try {
      MediaGatewayState.localGateway("");
      MediaGatewayState.localServer(false);
    } catch (Throwable ignored) {
    }
  }

  private void tickChatShot(Minecraft client) {
    if (!(client.gui.screen() instanceof ChatScreen)) {
      throw new IllegalStateException("ChatScreen closed before chat shot");
    }
    parkCursorTopLeft(client);
    captureScreenshot(client, "04-chat-emoji-ui.png");
    ChatEmojiUi.setPickerOpenForTest(false);
    stopEmojiStub();
    client.gui.setScreen(null);
    recordStep("04-chat-emoji-ui");
    setPhase(Phase.FREECAM_ON, 0);
  }

  private void tickFreecamOn(Minecraft client) {
    if (!freecamToggledOn) {
      Freecam.toggle();
      freecamToggledOn = true;
      return;
    }
    if (Freecam.isEnabled()) {
      if (freecamMoveTicks < 10) {
        client.options.keyDown.setDown(true);
        client.options.keyJump.setDown(true);
        freecamMoveTicks++;
        return;
      }
      client.options.keyDown.setDown(false);
      client.options.keyJump.setDown(false);
      if (Freecam.getFreeCamera() != null) {
        Freecam.getFreeCamera().setXRot(18.0f);
      }
      setPhase(Phase.FREECAM_SHOT, 8);
      return;
    }
    subTicks++;
    if (subTicks > 100) {
      throw new IllegalStateException("Freecam did not enable after toggle");
    }
  }

  private void tickFreecamShot(Minecraft client) {
    if (!Freecam.isEnabled()) {
      throw new IllegalStateException("Freecam disabled before freecam shot");
    }
    captureScreenshot(client, "05-freecam-active-64m-policy.png");
    Freecam.toggle();
    recordStep("05-freecam-active-64m-policy");
    setPhase(Phase.FREECAM_OFF, 0);
  }

  private void tickFreecamOff(Minecraft client) {
    if (!Freecam.isEnabled()) {
      recordStep("freecam-toggle-off");
      setPhase(Phase.BOAT_REQUEST, 0);
      return;
    }
    subTicks++;
    if (subTicks > 100) {
      throw new IllegalStateException("Freecam did not disable after toggle");
    }
  }

  private void tickBoatRequest(Minecraft client) throws Exception {
    Path sync = syncDir(client);
    Files.createDirectories(sync);
    Path req = sync.resolve("boat-mount.req");
    if (!Files.exists(req)) {
      Files.writeString(req, "user=" + probeUser + "\n", StandardCharsets.UTF_8);
    }
    recordStep("boat-mount-request");
    setPhase(Phase.WAIT_BOAT_MOUNTED, 0);
  }

  private void tickWaitBoatMounted(Minecraft client) {
    if (Files.exists(syncDir(client).resolve("boat-mounted.flag"))) {
      setPhase(Phase.BOAT_RIDE, 0);
    }
  }

  private void tickBoatRide(Minecraft client) {
    LocalPlayer player = client.player;
    if (player == null) {
      throw new IllegalStateException("Player missing at boat ride phase");
    }
    if (player.getVehicle() == null) {
      subTicks++;
      if (subTicks > 100) {
        throw new IllegalStateException("Player did not mount boat after boat-mounted.flag");
      }
      return;
    }
    player.setYRot(0.0f);
    player.setYHeadRot(0.0f);
    player.setXRot(12.0f);
    if (boatRideTicks == 0) {
      player.getVehicle().setYRot(0.0f);
    }
    if (!boatStartYRecorded) {
      boatStartY = player.getVehicle().getY();
      boatStartYRecorded = true;
    }
    if (player.getVehicle().getZ() < 55002.8) {
      client.options.keyUp.setDown(true);
      boatKeyHeld = true;
    } else {
      client.options.keyUp.setDown(false);
      boatKeyHeld = false;
    }
    boatRideTicks++;
    if (player.getVehicle().getZ() >= 55002.25
        && player.getVehicle().getY() >= 150.48
        && player.getVehicle().getY() <= 150.70
        && Math.abs(player.getVehicle().getDeltaMovement().y) < 0.08) {
      client.options.keyUp.setDown(false);
      boatKeyHeld = false;
      client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
      player.setXRot(20.0f);
      recordStep("boat-step-climb");
      setPhase(Phase.BOAT_SHOT, 8);
      return;
    }
    if (boatRideTicks > 180) {
      client.options.keyUp.setDown(false);
      boatKeyHeld = false;
      throw new IllegalStateException(
          "Boat did not climb slab within 180 ticks (startY=" + boatStartY
              + ", x=" + player.getVehicle().getX()
              + ", z=" + player.getVehicle().getZ()
              + ", y=" + player.getVehicle().getY() + ")");
    }
  }

  private void tickBoatShot(Minecraft client) throws Exception {
    captureScreenshot(client, "06-better-boat-step-climb.png");
    client.options.setCameraType(CameraType.FIRST_PERSON);
    writeSyncFlag(client, "boat-done.flag");
    recordStep("06-better-boat-step-climb");
    setPhase(Phase.WAIT_SMITHING_READY, 0);
  }

  private void tickWaitSmithingReady(Minecraft client) {
    if (Files.exists(syncDir(client).resolve("smithing-ready.flag"))) {
      setPhase(Phase.SMITHING_OPEN_1, 0);
    }
  }

  private void tickSmithingOpen(Minecraft client, Phase nextPhase) {
    if (isSmithingOpen(client)) {
      setPhase(nextPhase, 8);
      return;
    }
    if (subTicks % 25 == 0) {
      openSmithingTable(client);
    }
    subTicks++;
    if (subTicks > 120) {
      throw new IllegalStateException("Smithing screen did not open");
    }
  }

  private static boolean isSmithingOpen(Minecraft client) {
    return client.gui.screen() instanceof AbstractContainerScreen<?> acs
        && acs.getMenu().slots.size() >= 40;
  }

  private AbstractContainerMenu requireMenu(Minecraft client) {
    if (client.gui.screen() instanceof AbstractContainerScreen<?> acs) {
      return acs.getMenu();
    }
    return null;
  }

  private AbstractContainerMenu requireMenuOrThrow(Minecraft client, String where) {
    AbstractContainerMenu menu = requireMenu(client);
    if (menu == null) {
      throw new IllegalStateException("Container menu missing at " + where);
    }
    return menu;
  }

  private void openSmithingTable(Minecraft client) {
    if (client.player == null || client.gameMode == null) {
      return;
    }
    if (isSmithingOpen(client)) {
      return;
    }
    BlockPos smithPos = new BlockPos(55000, 150, 55002);
    aimAt(client.player, Vec3.atCenterOf(smithPos));
    client.gameMode.useItemOn(
        client.player, InteractionHand.MAIN_HAND,
        new BlockHitResult(new Vec3(55000.5, 150.5, 55002.0), Direction.NORTH, smithPos, false));
  }

  private static void aimAt(LocalPlayer player, Vec3 target) {
    if (player == null || target == null) {
      return;
    }
    Vec3 eye = player.getEyePosition(1.0f);
    Vec3 d = target.subtract(eye);
    double horiz = Math.sqrt(d.x * d.x + d.z * d.z);
    float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
    float pitch = (float) Math.toDegrees(Math.atan2(-d.y, horiz));
    player.setYRot(yaw);
    player.setYHeadRot(yaw);
    player.setXRot(pitch);
  }

  private void tickSmithingPlaceRainbow(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing rainbow place");
    int honeySlot = findMenuSlot(menu, stack -> stack.is(Items.HONEYCOMB));
    int swordSlot = findMenuSlot(menu, B243d1ClientProbeMod::isUnbreaking2048Sword);
    int starSlot = findMenuSlot(menu, stack -> stack.is(Items.NETHER_STAR));
    if (honeySlot < 0 || swordSlot < 0 || starSlot < 0) {
      throw new IllegalStateException(
          "Missing smithing ingredients (honeycomb=" + honeySlot
              + " sword2048=" + swordSlot + " netherStar=" + starSlot + ")");
    }
    placeWithPickup(client, menu, honeySlot, 0);
    placeWithPickup(client, menu, swordSlot, 1);
    placeWithPickup(client, menu, starSlot, 2);
    recordStep("smithing-place-rainbow");
    setPhase(Phase.SMITHING_RAINBOW_WAIT, 15);
  }

  private void tickSmithingRainbowWait(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing rainbow wait");
    if (!menu.getSlot(3).getItem().isEmpty()) {
      throw new IllegalStateException(
          "Rainbow smithing result must stay empty, got: " + describeStack(menu.getSlot(3).getItem()));
    }
    if (subTicks < 30) {
      subTicks++;
      return;
    }
    smithingRainbowLocked = true;
    parkCursorTopLeft(client);
    captureScreenshot(client, "07-smithing-rainbow-locked.png");
    recordStep("07-smithing-rainbow-locked");
    setPhase(Phase.SMITHING_CYAN_PLACE, 0);
  }

  private void tickSmithingCyanPlace(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing cyan place");
    int cid = menu.containerId;
    if (menu.getSlot(2).getItem().is(Items.NETHER_STAR)) {
      client.gameMode.handleContainerInput(cid, 2, 0, ContainerInput.QUICK_MOVE, client.player);
    }
    // 26.2 API: Items.CYAN_DYE was folded into Items.DYE.cyan().
    int cyanSlot = findMenuSlot(menu, stack -> stack.is(Items.DYE.cyan()));
    if (cyanSlot < 0) {
      throw new IllegalStateException("Cyan dye not found in smithing menu slots");
    }
    placeWithPickup(client, menu, cyanSlot, 2);
    recordStep("smithing-place-cyan");
    setPhase(Phase.SMITHING_CYAN_WAIT, 15);
  }

  private void tickSmithingCyanWait(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing cyan wait");
    ItemStack result = menu.getSlot(3).getItem();
    if (result.isEmpty()) {
      subTicks++;
      if (subTicks > 80) {
        throw new IllegalStateException("Cyan smithing result stayed empty after wait");
      }
      return;
    }
    String model = String.valueOf(result.get(DataComponents.ITEM_MODEL));
    if (!model.contains("cyan_diamond_sword")) {
      throw new IllegalStateException("Cyan smithing result model mismatch: " + describeStack(result));
    }
    smithingCyanPreview = true;
    parkCursorTopLeft(client);
    captureScreenshot(client, "08-smithing-cyan-glint-preview.png");
    recordStep("08-smithing-cyan-glint-preview");
    setPhase(Phase.SMITHING_TAKE_CLOSE, 0);
  }

  private void tickSmithingTakeClose(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing take and close");
    int cid = menu.containerId;
    int[] takeSlots = {3, 0, 2, 1};
    for (int slot : takeSlots) {
      if (!menu.getSlot(slot).getItem().isEmpty()) {
        client.gameMode.handleContainerInput(cid, slot, 0, ContainerInput.QUICK_MOVE, client.player);
      }
    }
    if (client.player != null) {
      client.player.closeContainer();
    } else {
      client.gui.setScreen(null);
    }
    recordStep("smithing-take-close");
    setPhase(Phase.INHAND_PREP, 10);
  }

  private void tickInhandPrep(Minecraft client) {
    LocalPlayer player = client.player;
    if (player == null || client.gameMode == null) {
      throw new IllegalStateException("Player or gameMode missing at inhand prep");
    }
    int selected = -1;
    for (int i = 0; i <= 8; i++) {
      if (isColored2048Sword(player.getInventory().getItem(i))) {
        selected = i;
        break;
      }
    }
    if (selected < 0) {
      int invIndex = -1;
      for (int i = 9; i <= 35; i++) {
        if (isColored2048Sword(player.getInventory().getItem(i))) {
          invIndex = i;
          break;
        }
      }
      if (invIndex < 0) {
        throw new IllegalStateException("Colored 2048 sword not found in inventory after smithing take");
      }
      client.gameMode.handleContainerInput(
          player.inventoryMenu.containerId, invIndex, 0, ContainerInput.SWAP, player);
      selected = 0;
    }
    player.getInventory().setSelectedSlot(selected);
    setPhase(Phase.INHAND_SHOT, 12);
  }

  private void tickInhandShot(Minecraft client) throws Exception {
    LocalPlayer player = client.player;
    if (player == null) {
      throw new IllegalStateException("Player missing at inhand shot");
    }
    ItemStack mainHand = player.getMainHandItem();
    if (!isColored2048Sword(mainHand)) {
      throw new IllegalStateException(
          "Colored 2048 sword not held in main hand: " + describeStack(mainHand));
    }
    captureScreenshot(client, "09-colored-and-rainbow-glint-inhand.png");
    writeSyncFlag(client, "colored-done.flag");
    recordStep("09-colored-and-rainbow-glint-inhand");
    setPhase(Phase.WAIT_PDC_COLOR, 0);
  }

  private void tickWaitPdcColor(Minecraft client) {
    if (Files.exists(syncDir(client).resolve("pdc-color-fail.flag"))) {
      throw new IllegalStateException("Server-side PDC after-color check failed");
    }
    if (Files.exists(syncDir(client).resolve("pdc-color-ok.flag"))) {
      setPhase(Phase.SMITHING_OPEN_2, 0);
    }
  }

  private void tickSmithingPlaceRemove(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing remove place");
    int honeySlot = findMenuSlot(menu, stack -> stack.is(Items.HONEYCOMB));
    int cyanSwordSlot = findMenuSlot(menu, B243d1ClientProbeMod::isColored2048Sword);
    int glassSlot = findMenuSlot(menu, stack -> stack.is(Items.GLASS_PANE));
    if (honeySlot < 0 || cyanSwordSlot < 0 || glassSlot < 0) {
      throw new IllegalStateException(
          "Missing remove ingredients (honeycomb=" + honeySlot
              + " cyanSword=" + cyanSwordSlot + " glassPane=" + glassSlot + ")");
    }
    placeWithPickup(client, menu, honeySlot, 0);
    placeWithPickup(client, menu, cyanSwordSlot, 1);
    placeWithPickup(client, menu, glassSlot, 2);
    recordStep("smithing-place-remove");
    setPhase(Phase.SMITHING_REMOVE_WAIT, 15);
  }

  private void tickSmithingRemoveWait(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing remove wait");
    ItemStack result = menu.getSlot(3).getItem();
    if (result.isEmpty()) {
      subTicks++;
      if (subTicks > 80) {
        throw new IllegalStateException("Remove smithing result stayed empty after wait");
      }
      return;
    }
    if (!String.valueOf(result.get(DataComponents.CUSTOM_DATA)).contains("enchant_true_unbreaking")) {
      throw new IllegalStateException(
          "Remove smithing result lost enchant_true_unbreaking: " + describeStack(result));
    }
    smithingRemoveKeepsUnbreaking = true;
    recordStep("smithing-remove-result-checked");
    setPhase(Phase.SMITHING_REMOVE_TAKE, 0);
  }

  private void tickSmithingRemoveTake(Minecraft client) {
    AbstractContainerMenu menu = requireMenuOrThrow(client, "smithing remove take");
    int cid = menu.containerId;
    int[] takeSlots = {3, 0, 2, 1};
    for (int slot : takeSlots) {
      if (!menu.getSlot(slot).getItem().isEmpty()) {
        client.gameMode.handleContainerInput(cid, slot, 0, ContainerInput.QUICK_MOVE, client.player);
      }
    }
    if (client.player != null) {
      client.player.closeContainer();
    } else {
      client.gui.setScreen(null);
    }
    recordStep("smithing-remove-take-close");
    setPhase(Phase.REMOVED_WAIT, 10);
  }

  private void tickRemovedWait(Minecraft client) throws Exception {
    writeSyncFlag(client, "removed-done.flag");
    recordStep("smithing-remove-color");
    setPhase(Phase.WAIT_ALL_OK, 0);
  }

  private void tickWaitAllOk(Minecraft client) {
    if (Files.exists(syncDir(client).resolve("all-fail.flag"))) {
      throw new IllegalStateException("Server-side PDC after-remove check failed");
    }
    if (Files.exists(syncDir(client).resolve("all-ok.flag"))) {
      setPhase(Phase.FINISH, 0);
    }
  }

  private void tickFinish(Minecraft client, long now) {
    finished = true;
    stopEmojiStub();
    try {
      writeReport(client, true, null, now);
    } catch (Throwable e) {
      LOG.error("B243D1 probe failed to write final report", e);
    } finally {
      try {
        client.options.keyUp.setDown(false);
        client.options.keyDown.setDown(false);
        client.options.keyJump.setDown(false);
        client.options.setCameraType(CameraType.FIRST_PERSON);
      } catch (Throwable ignored) {
      }
    }
    shutdownClient(client);
    setPhase(Phase.DONE, 0);
  }

  private void failAndStop(Minecraft client, Throwable t) {
    if (finished) {
      return;
    }
    finished = true;
    try {
      ChatEmojiUi.setPickerOpenForTest(false);
    } catch (Throwable ignored) {
    }
    stopEmojiStub();
    long now = System.currentTimeMillis();
    String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
    LOG.error("B243D1 probe failed at phase={}: {}", phase, msg, t);
    try {
      writeReport(client, false, msg, now);
    } catch (Throwable ex) {
      LOG.error("B243D1 probe failed to write fail report", ex);
    } finally {
      try {
        if (client != null && client.options != null) {
          client.options.keyUp.setDown(false);
          client.options.keyDown.setDown(false);
          client.options.keyJump.setDown(false);
          client.options.setCameraType(CameraType.FIRST_PERSON);
        }
      } catch (Throwable ignored) {
      }
    }
    shutdownClient(client);
  }

  private static void shutdownClient(Minecraft client) {
    if (client == null) {
      return;
    }
    try {
      if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
        client.getConnection().getConnection()
            .disconnect(net.minecraft.network.chat.Component.literal("b243d1 probe finished"));
      }
    } catch (Throwable ignored) {
    }
    try {
      client.stop();
    } catch (Throwable ignored) {
    }
  }

  private static void parkCursorTopLeft(Minecraft client) {
    try {
      org.lwjgl.glfw.GLFW.glfwSetCursorPos(client.getWindow().handle(), 4.0, 4.0);
    } catch (Throwable ignored) {
    }
  }

  private void captureScreenshot(Minecraft client, String fileName) {
    Path dir = outDir(client);
    Path outPath = dir.resolve(fileName);
    screenshotInFlight.set(true);
    if (client != null && client.gui != null && client.gui.toastManager() != null) {
      client.gui.toastManager().clear();
    }
    Screenshot.takeScreenshot(
        client.gameRenderer.mainRenderTarget(),
        img -> {
          try (NativeImage ni = img) {
            Files.createDirectories(outPath.getParent());
            ni.writeToFile(outPath);
            screenshots.add(fileName);
          } catch (Throwable t) {
            screenshotError.compareAndSet(null, t);
          } finally {
            screenshotInFlight.set(false);
          }
        });
  }

  private void writeSyncFlag(Minecraft client, String fileName) throws Exception {
    Path sync = syncDir(client);
    Files.createDirectories(sync);
    Path flag = sync.resolve(fileName);
    if (!Files.exists(flag)) {
      Files.writeString(flag, "done\n", StandardCharsets.UTF_8);
    }
  }

  private void writeReport(Minecraft client, boolean pass, String error, long now) throws Exception {
    Path dir = outDir(client);
    Files.createDirectories(dir);
    StringBuilder sb = new StringBuilder(4096);
    sb.append("{\n");
    sb.append("  \"pass\": ").append(pass).append(",\n");
    sb.append("  \"status\": \"").append(pass ? "PASS" : "FAIL").append("\",\n");
    sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
    sb.append("  \"user\": \"").append(escapeJson(probeUser)).append("\",\n");
    sb.append("  \"phase\": \"").append(escapeJson(phase.name())).append("\",\n");
    sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
    sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
    sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
    sb.append("  \"loadedMods\": {");
    boolean firstMod = true;
    for (Map.Entry<String, String> e : loadedMods.entrySet()) {
      if (!firstMod) {
        sb.append(", ");
      }
      firstMod = false;
      sb.append("\"").append(escapeJson(e.getKey())).append("\": \"")
          .append(escapeJson(e.getValue())).append("\"");
    }
    sb.append("},\n");
    sb.append("  \"freecamModLoaded\": false,\n");
    sb.append("  \"freecamPolicy\": {\n");
    sb.append("    \"verified\": ").append(freecamPolicyVerified).append(",\n");
    sb.append("    \"maxDistance\": ").append(freecamMaxDistance).append(",\n");
    sb.append("    \"maxSpeed\": ").append(freecamMaxSpeed).append(",\n");
    sb.append("    \"tripod\": ").append(fcTripod).append(",\n");
    sb.append("    \"playerControl\": ").append(fcPlayerControl).append(",\n");
    sb.append("    \"disableOnDamage\": ").append(fcDisableOnDamage).append(",\n");
    sb.append("    \"noclip\": ").append(fcNoclip).append(",\n");
    sb.append("    \"interaction\": ").append(fcInteraction).append(",\n");
    sb.append("    \"fullBright\": ").append(fcFullBright).append(",\n");
    sb.append("    \"hideSubmersionFog\": ").append(fcHideSubmersionFog).append(",\n");
    sb.append("    \"unloadedChunks\": ").append(fcUnloadedChunks).append(",\n");
    sb.append("    \"summary\": \"").append(escapeJson(freecamSummary)).append("\"\n");
    sb.append("  },\n");
    sb.append("  \"bbmRemoteConfig\": {\n");
    sb.append("    \"verified\": ").append(bbmVerified).append(",\n");
    sb.append("    \"stepHeight\": ").append(bbmStepHeight).append(",\n");
    sb.append("    \"allowJumpKeybind\": ").append(bbmAllowJumpKeybind).append(",\n");
    sb.append("    \"keybindJumpHeightMultiplier\": ").append(bbmJumpMultiplier).append(",\n");
    sb.append("    \"onlyKeybindJumpOnGroundOrWater\": ").append(bbmOnlyGroundOrWater).append(",\n");
    sb.append("    \"summary\": \"").append(escapeJson(bbmSummary)).append("\"\n");
    sb.append("  },\n");
    sb.append("  \"smithingChecks\": {");
    sb.append("\"rainbowLocked\": ").append(smithingRainbowLocked);
    sb.append(", \"cyanPreview\": ").append(smithingCyanPreview);
    sb.append(", \"removeKeepsUnbreaking\": ").append(smithingRemoveKeepsUnbreaking);
    sb.append("},\n");
    sb.append("  \"screenshots\": [");
    for (int i = 0; i < screenshots.size(); i++) {
      if (i > 0) {
        sb.append(", ");
      }
      sb.append("\"").append(escapeJson(screenshots.get(i))).append("\"");
    }
    sb.append("],\n");
    sb.append("  \"steps\": [");
    for (int i = 0; i < steps.size(); i++) {
      if (i > 0) {
        sb.append(", ");
      }
      sb.append("\"").append(escapeJson(steps.get(i))).append("\"");
    }
    sb.append("]\n");
    sb.append("}\n");
    Files.writeString(dir.resolve("report.json"), sb.toString(), StandardCharsets.UTF_8);
    LOG.info("B243D1 probe report written pass={} screenshots={}", pass, screenshots.size());
  }

  private static boolean isUnifiedPackLoaded(Minecraft client) {
    if (client == null || client.getResourceManager() == null || client.gui == null) {
      return false;
    }
    return client.gui.overlay() == null
        && client.getResourceManager()
            .getResource(Identifier.fromNamespaceAndPath("fugu_fishing", "textures/item/fish_funa.png"))
            .isPresent();
  }

  private boolean acceptPackConfirmIfOpen(Minecraft client) {
    var active = client.gui.screen();
    if (active == null || !active.getClass().getName().contains("PackConfirm")) {
      return false;
    }
    for (AbstractWidget widget : Screens.getWidgets(active)) {
      if (widget instanceof Button button) {
        String label = button.getMessage().getString().trim().toLowerCase(Locale.ROOT);
        boolean isDecline = label.contains("\u3044\u3044\u3048")
            || label.contains("\u62d2\u5426")
            || label.contains("\u5207\u65ad")
            || label.equals("no")
            || label.contains("decline")
            || label.contains("cancel")
            || label.contains("disconnect");
        if (isDecline) {
          continue;
        }
        boolean isAccept = label.contains("\u306f\u3044")
            || label.contains("\u627f\u8afe")
            || label.contains("\u540c\u610f")
            || label.contains("yes")
            || label.contains("proceed")
            || label.contains("accept")
            || label.contains("download");
        if (!isAccept) {
          continue;
        }
        double cx = button.getX() + button.getWidth() * 0.5;
        double cy = button.getY() + button.getHeight() * 0.5;
        LOG.info("Accepting PackConfirm resource pack via button: {}", button.getMessage().getString());
        button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
        packAccepted = true;
        tickWait = Math.max(tickWait, 40);
        return true;
      }
    }
    return false;
  }

  private static void sendCommand(Minecraft client, String cmdNoSlash) {
    if (client.getConnection() == null) {
      throw new IllegalStateException("No connection to send /" + cmdNoSlash);
    }
    client.getConnection().sendCommand(cmdNoSlash);
  }

  private static int findMenuSlot(AbstractContainerMenu menu, Predicate<ItemStack> pred) {
    for (int i = 4; i <= 39 && i < menu.slots.size(); i++) {
      ItemStack stack = menu.slots.get(i).getItem();
      if (!stack.isEmpty() && pred.test(stack)) {
        return i;
      }
    }
    return -1;
  }

  private static boolean isUnbreaking2048Sword(ItemStack stack) {
    if (stack == null || stack.isEmpty() || !stack.is(Items.DIAMOND_SWORD)) {
      return false;
    }
    return String.valueOf(stack.get(DataComponents.CUSTOM_DATA)).contains("enchant_true_unbreaking");
  }

  private static boolean hasCyanModel(ItemStack stack) {
    if (stack == null || stack.isEmpty()) {
      return false;
    }
    return String.valueOf(stack.get(DataComponents.ITEM_MODEL)).contains("cyan_diamond_sword");
  }

  private static boolean isColored2048Sword(ItemStack stack) {
    return hasCyanModel(stack) && isUnbreaking2048Sword(stack);
  }

  private static void clickPickup(Minecraft client, LocalPlayer player, int containerId, int slot) {
    client.gameMode.handleContainerInput(containerId, slot, 0, ContainerInput.PICKUP, player);
  }

  private static void placeWithPickup(
      Minecraft client, AbstractContainerMenu menu, int srcSlot, int dstSlot) {
    clickPickup(client, client.player, menu.containerId, srcSlot);
    clickPickup(client, client.player, menu.containerId, dstSlot);
    ItemStack carried = menu.getCarried();
    if (carried != null && !carried.isEmpty()) {
      clickPickup(client, client.player, menu.containerId, srcSlot);
    }
  }

  private static String describeStack(ItemStack stack) {
    if (stack == null || stack.isEmpty()) {
      return "<empty>";
    }
    Identifier model = stack.get(DataComponents.ITEM_MODEL);
    Item item = stack.getItem();
    String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
    return itemId + " count=" + stack.getCount() + " model=" + (model == null ? "<none>" : model.toString());
  }

  private static String escapeJson(String s) {
    if (s == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder(s.length() + 8);
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"' -> sb.append("\\\"");
        case '\\' -> sb.append("\\\\");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case '\t' -> sb.append("\\t");
        default -> {
          if (c < 0x20) {
            sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
        }
      }
    }
    return sb.toString();
  }
}
