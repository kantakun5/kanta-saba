package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client screenshot scenario for the unified /shop villager economy. */
public final class EconomyShopBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 140_000L;
    private static final Vec3 ARENA_WORLD_AIM = new Vec3(10000.5, 151.1, 10004.5);
    private static final AABB ARENA_VILLAGER_BOX = new AABB(9985.0, 145.0, 9985.0, 10018.0, 160.0, 10018.0);
    private static final int MAX_PURGE_ATTEMPTS = 40;
    private static final List<String> EXTREME_POTION_KEYWORDS =
            List.of(
                    "効果2倍",
                    "低重力",
                    "高重力",
                    "小さくなる",
                    "大きくなる",
                    "与ダメ増",
                    "被ダメ増",
                    "満腹2倍",
                    "満腹半分",
                    "うんこ",
                    "広視野",
                    "狭視野",
                    "極");

    private enum Phase {
        JOIN_AND_PREPARE,
        HUB_WAIT,
        HUB_HOVER_WAIT,
        SEARCH_WAIT,
        SEARCH_HOVER_WAIT,
        POKKE_WAIT,
        POKKE_HOVER_WAIT,
        HUB_FOR_LILA_WAIT,
        LILA_WAIT,
        LILA_HOVER_WAIT,
        BLACKMARKET_PREPARE_WAIT,
        BLACKMARKET_OPEN_WAIT,
        BLACKMARKET_HOVER_WAIT,
        BLACKMARKET_SELL_SWORD_WAIT,
        CHAT_CMDS_STEP1,
        CHAT_CMDS_STEP2,
        CHAT_OPEN_WAIT,
        CHAT_SHOT,
        WORLD_PURGE_EXISTING,
        WORLD_SPAWN_TRADERS,
        WORLD_FACE_PLAYERS,
        WORLD_AIM_AND_CLEAR,
        WORLD_SHOT,
        CLEANUP,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private record TraderSpawn(String id, double x, double z) {}

    private static final List<TraderSpawn> WORLD_TRADERS =
            List.of(
                    new TraderSpawn("weapons", 9993.3, 10003.2),
                    new TraderSpawn("armor", 9995.1, 10003.8),
                    new TraderSpawn("food", 9996.9, 10004.2),
                    new TraderSpawn("potion", 9998.7, 10004.5),
                    new TraderSpawn("ores", 10000.5, 10004.6),
                    new TraderSpawn("magic", 10002.3, 10004.5),
                    new TraderSpawn("blocks", 10004.1, 10004.2),
                    new TraderSpawn("blackmarket", 10005.9, 10003.8),
                    new TraderSpawn("general", 10007.7, 10003.2));

    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;
    private static boolean mouseReflectionInit;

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

    private Phase phase = Phase.JOIN_AND_PREPARE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;

    private boolean unlockCommandsSent;
    private boolean lifeModeSent;
    private boolean blackmarketRetrySent;
    private int hoveredSlotIndex = -1;
    private int searchPokkeSlotIndex = -1;
    private int hubTradersFound;
    private int searchResultCount;
    private String extremePotionName = "";
    private boolean saleChatObserved;
    private int villagersVisible;
    private int purgeStep;
    private int purgeAttempts;

    public EconomyShopBotScenario(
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
            if (!"economy-shop".equals(scenario)) {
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

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case HUB_WAIT -> tickHubWait(client);
            case HUB_HOVER_WAIT -> tickHubHoverWait(client, now);
            case SEARCH_WAIT -> tickSearchWait(client);
            case SEARCH_HOVER_WAIT -> tickSearchHoverWait(client, now);
            case POKKE_WAIT -> tickPokkeWait(client);
            case POKKE_HOVER_WAIT -> tickPokkeHoverWait(client, now);
            case HUB_FOR_LILA_WAIT -> tickHubForLilaWait(client);
            case LILA_WAIT -> tickLilaWait(client);
            case LILA_HOVER_WAIT -> tickLilaHoverWait(client, now);
            case BLACKMARKET_PREPARE_WAIT -> tickBlackmarketPrepareWait(client);
            case BLACKMARKET_OPEN_WAIT -> tickBlackmarketOpenWait(client);
            case BLACKMARKET_HOVER_WAIT -> tickBlackmarketHoverWait(client, now);
            case BLACKMARKET_SELL_SWORD_WAIT -> tickBlackmarketSellSwordWait(client);
            case CHAT_CMDS_STEP1 -> tickChatCmdsStep1(client);
            case CHAT_CMDS_STEP2 -> tickChatCmdsStep2(client);
            case CHAT_OPEN_WAIT -> tickChatOpenWait(client);
            case CHAT_SHOT -> tickChatShot(client, now);
            case WORLD_PURGE_EXISTING -> tickWorldPurgeExisting(client);
            case WORLD_SPAWN_TRADERS -> tickWorldSpawnTraders(client);
            case WORLD_FACE_PLAYERS -> tickWorldFacePlayers(client);
            case WORLD_AIM_AND_CLEAR -> tickWorldAimAndClear(client);
            case WORLD_SHOT -> tickWorldShot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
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
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (!unlockCommandsSent) {
            sendCommand(client, "fuguvillager unlock " + user + " --all");
            sendCommand(client, "fuguvillager restock");
            unlockCommandsSent = true;
            subTicks = 0;
            tickWait = 8;
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "shop");
        hoveredSlotIndex = -1;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.HUB_WAIT;
    }

    private void tickHubWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "トレーダーショップ一覧");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "shop");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Shop hub GUI did not open after /shop");
            }
            return;
        }
        LocalPlayer player = client.player;
        int topSlots = topSlotCount(chest, player);
        hubTradersFound = countNonEmptySlots(chest, 0, Math.min(18, topSlots));
        if (hubTradersFound < 9) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException(
                        "Expected 9 trader cards in shop hub, found=" + hubTradersFound);
            }
            return;
        }
        Slot pokkeSlot = findTopSlotByHover(chest, player, topSlots, "ポッケ", 8);
        if (pokkeSlot == null || !pokkeSlot.hasItem()) {
            throw new IllegalStateException("Pokke trader card not found in shop hub");
        }
        hoveredSlotIndex = pokkeSlot.index;
        hoverSlot(client, chest, pokkeSlot);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.HUB_HOVER_WAIT;
    }

    private void tickHubHoverWait(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "トレーダーショップ一覧");
        if (chest == null) {
            throw new IllegalStateException("Shop hub GUI closed unexpectedly before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlotIndex);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("Hovered hub slot became empty: " + hoveredSlotIndex);
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-shop-hub-9traders.png");
        recordPass(
                "shop_hub_9traders",
                "traders=" + hubTradersFound + " hoveredSlot=" + slot.index,
                now);
        sendCommand(client, "shop search バックパック");
        hoveredSlotIndex = -1;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SEARCH_WAIT;
    }

    private void tickSearchWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "検索:");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "shop search バックパック");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Search GUI did not open after /shop search バックパック");
            }
            return;
        }
        LocalPlayer player = client.player;
        int topItemLimit = Math.max(0, topSlotCount(chest, player) - 9);
        searchResultCount = countNonEmptySlots(chest, 0, topItemLimit);
        Slot resultSlot = lastNonEmptySlot(chest, 0, Math.min(9, topItemLimit));
        if (resultSlot == null) {
            resultSlot = firstNonEmptySlot(chest, 0, topItemLimit);
        }
        if (resultSlot == null) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("Search GUI had no result items for バックパック");
            }
            return;
        }
        hoveredSlotIndex = resultSlot.index;
        searchPokkeSlotIndex = resultSlot.index;
        hoverSlot(client, chest, resultSlot);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SEARCH_HOVER_WAIT;
    }

    private void tickSearchHoverWait(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "検索:");
        if (chest == null) {
            throw new IllegalStateException("Search GUI closed unexpectedly before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlotIndex);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("Hovered search slot became empty: " + hoveredSlotIndex);
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-shop-search-backpack.png");
        recordPass(
                "shop_search_backpack",
                "results=" + searchResultCount + " hoveredSlot=" + slot.index,
                now);
        clickSlot(client, chest, searchPokkeSlotIndex);
        hoveredSlotIndex = -1;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.POKKE_WAIT;
    }

    private void tickPokkeWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ポッケ");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                AbstractContainerScreen<?> search = requireOpenContainerWithTitle(client, "検索:");
                if (search != null && searchPokkeSlotIndex >= 0) {
                    clickSlot(client, search, searchPokkeSlotIndex);
                } else {
                    sendCommand(client, "shop");
                }
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Pokke trader GUI did not open from search click");
            }
            return;
        }
        LocalPlayer player = client.player;
        int topItemLimit = Math.max(0, topSlotCount(chest, player) - 9);
        Slot bagSlot = findTopSlotByHover(chest, player, topItemLimit, "バックパック", 0);
        if (bagSlot == null || !bagSlot.hasItem()) {
            throw new IllegalStateException("No item slot found in Pokke trader GUI");
        }
        hoveredSlotIndex = bagSlot.index;
        hoverSlot(client, chest, bagSlot);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.POKKE_HOVER_WAIT;
    }

    private void tickPokkeHoverWait(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ポッケ");
        if (chest == null) {
            throw new IllegalStateException("Pokke GUI closed unexpectedly before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlotIndex);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("Hovered Pokke slot became empty: " + hoveredSlotIndex);
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-trader-pokke-general-buy.png");
        recordPass(
                "trader_pokke_general_buy",
                "slot=" + slot.index + " item=" + slot.getItem().getHoverName().getString(),
                now);
        int topSlots = topSlotCount(chest, client.player);
        int barStart = Math.max(0, topSlots - 9);
        Slot hubButton = findControlBarButton(chest, barStart, topSlots, "ハブ", "一覧");
        if (hubButton != null) {
            clickSlot(client, chest, hubButton.index);
        } else {
            sendCommand(client, "shop");
        }
        hoveredSlotIndex = -1;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.HUB_FOR_LILA_WAIT;
    }

    private void tickHubForLilaWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "トレーダーショップ一覧");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "shop");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Shop hub GUI did not reopen before Lila step");
            }
            return;
        }
        int topSlots = topSlotCount(chest, client.player);
        Slot lilaSlot = findTopSlotByHover(chest, client.player, topSlots, "リラ", 3);
        if (lilaSlot == null || !lilaSlot.hasItem()) {
            throw new IllegalStateException("Lila trader card not found in shop hub");
        }
        clickSlot(client, chest, lilaSlot.index);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.LILA_WAIT;
    }

    private void tickLilaWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "リラ");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                AbstractContainerScreen<?> hub = requireOpenContainerWithTitle(client, "トレーダーショップ一覧");
                if (hub != null) {
                    int topSlots = topSlotCount(hub, client.player);
                    Slot lilaSlot = findTopSlotByHover(hub, client.player, topSlots, "リラ", 3);
                    if (lilaSlot != null) {
                        clickSlot(client, hub, lilaSlot.index);
                    }
                } else {
                    sendCommand(client, "shop");
                }
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Lila trader GUI did not open");
            }
            return;
        }
        int topItemLimit = Math.max(0, topSlotCount(chest, client.player) - 9);
        Slot potionSlot = findExtremePotionSlot(chest, client.player, topItemLimit);
        if (potionSlot == null) {
            subTicks++;
            if (subTicks > 15) {
                throw new IllegalStateException(
                        "No Fugu extreme potion slot found in Lila GUI (topItemLimit=" + topItemLimit + ")");
            }
            return;
        }
        extremePotionName = potionSlot.getItem().getHoverName().getString();
        hoveredSlotIndex = potionSlot.index;
        hoverSlot(client, chest, potionSlot);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.LILA_HOVER_WAIT;
    }

    private void tickLilaHoverWait(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "リラ");
        if (chest == null) {
            throw new IllegalStateException("Lila GUI closed unexpectedly before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlotIndex);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("Hovered Lila slot became empty: " + hoveredSlotIndex);
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-trader-lila-potion-extreme13.png");
        recordPass(
                "trader_lila_potion_extreme13",
                "slot=" + slot.index + " potion=" + extremePotionName,
                now);
        closeCurrentScreen(client);
        sendCommand(client, "clear " + user);
        sendCommand(client, "give " + user + " minecraft:diamond 4");
        sendCommand(client, "give " + user + " minecraft:iron_ingot 8");
        sendCommand(client, "give " + user + " minecraft:gold_ingot 4");
        sendCommand(client, "give " + user + " minecraft:coal 16");
        sendCommand(client, "give " + user + " minecraft:emerald 4");
        sendCommand(client, "fuguenchant give diamond_sword sharpness 500 " + user);
        blackmarketRetrySent = false;
        hoveredSlotIndex = -1;
        subTicks = 0;
        tickWait = 8;
        phase = Phase.BLACKMARKET_PREPARE_WAIT;
    }

    private void tickBlackmarketPrepareWait(Minecraft client) {
        LocalPlayer player = client.player;
        int diamonds = countInventoryItem(player, Items.DIAMOND);
        int irons = countInventoryItem(player, Items.IRON_INGOT);
        int golds = countInventoryItem(player, Items.GOLD_INGOT);
        int coals = countInventoryItem(player, Items.COAL);
        int emeralds = countInventoryItem(player, Items.EMERALD);
        int swords = countInventoryItem(player, Items.DIAMOND_SWORD);
        if (diamonds < 1 || irons < 1 || golds < 1 || coals < 1 || emeralds < 1 || swords < 1) {
            subTicks++;
            if (subTicks == 20 && !blackmarketRetrySent) {
                blackmarketRetrySent = true;
                if (diamonds < 1) {
                    sendCommand(client, "give " + user + " minecraft:diamond 4");
                }
                if (irons < 1) {
                    sendCommand(client, "give " + user + " minecraft:iron_ingot 8");
                }
                if (golds < 1) {
                    sendCommand(client, "give " + user + " minecraft:gold_ingot 4");
                }
                if (coals < 1) {
                    sendCommand(client, "give " + user + " minecraft:coal 16");
                }
                if (emeralds < 1) {
                    sendCommand(client, "give " + user + " minecraft:emerald 4");
                }
                if (swords < 1) {
                    sendCommand(client, "fuguenchant give diamond_sword sharpness 500 " + user);
                }
            }
            if (subTicks > 50) {
                throw new IllegalStateException(
                        "Blackmarket prep items missing (diamonds="
                                + diamonds
                                + ", irons="
                                + irons
                                + ", golds="
                                + golds
                                + ", coals="
                                + coals
                                + ", emeralds="
                                + emeralds
                                + ", swords="
                                + swords
                                + ")");
            }
            return;
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        sendCommand(client, "shop sell");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BLACKMARKET_OPEN_WAIT;
    }

    private void tickBlackmarketOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ザン");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "shop sell");
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Blackmarket sell GUI did not open after /shop sell");
            }
            return;
        }
        int topSlots = topSlotCount(chest, client.player);
        int infoSlotIndex = Math.max(0, topSlots - 8);
        Slot infoSlot = slotAtIndex(chest, infoSlotIndex);
        if (infoSlot == null || !infoSlot.hasItem() || !infoSlot.getItem().is(Items.BOOK)) {
            Slot foundBook = findControlBarItem(chest, Math.max(0, topSlots - 9), topSlots, Items.BOOK);
            if (foundBook != null) {
                infoSlot = foundBook;
            }
        }
        if (infoSlot == null || !infoSlot.hasItem()) {
            throw new IllegalStateException("Blackmarket info book slot missing (topSlots=" + topSlots + ")");
        }
        hoveredSlotIndex = infoSlot.index;
        hoverSlot(client, chest, infoSlot);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.BLACKMARKET_HOVER_WAIT;
    }

    private void tickBlackmarketHoverWait(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ザン");
        if (chest == null) {
            throw new IllegalStateException("Blackmarket sell GUI closed unexpectedly before screenshot");
        }
        Slot slot = slotAtIndex(chest, hoveredSlotIndex);
        if (slot == null || !slot.hasItem()) {
            throw new IllegalStateException("Hovered info book slot became empty: " + hoveredSlotIndex);
        }
        hoverSlot(client, chest, slot);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-trader-blackmarket-sell-appraisal.png");
        recordPass(
                "trader_blackmarket_sell_appraisal",
                "infoBookSlot=" + slot.index,
                now);
        clearClientChat(client);
        Slot swordSlot = findPlayerInventorySlot(chest, client.player, Items.DIAMOND_SWORD);
        if (swordSlot == null || !swordSlot.hasItem()) {
            throw new IllegalStateException("Enchanted diamond_sword slot missing in player lower inventory");
        }
        clickSlot(client, chest, swordSlot.index);
        saleChatObserved = false;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.BLACKMARKET_SELL_SWORD_WAIT;
    }

    private void tickBlackmarketSellSwordWait(Minecraft client) {
        saleChatObserved = hasChatLineContaining(client, "売却:");
        if (!saleChatObserved && subTicks < 20) {
            subTicks++;
            return;
        }
        client.gui.setScreen(null);
        clearVanillaToasts(client);
        sendCommand(client, "fuguvillager quote DIAMOND");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CHAT_CMDS_STEP1;
    }

    private void tickChatCmdsStep1(Minecraft client) {
        sendCommand(client, "bukka");
        tickWait = 6;
        phase = Phase.CHAT_CMDS_STEP2;
    }

    private void tickChatCmdsStep2(Minecraft client) {
        sendCommand(client, "slot 50");
        tickWait = 25;
        phase = Phase.CHAT_OPEN_WAIT;
    }

    private void tickChatOpenWait(Minecraft client) {
        clearVanillaToasts(client);
        client.gui.setScreen(new ChatScreen("", false));
        tickWait = 2;
        phase = Phase.CHAT_SHOT;
    }

    private void tickChatShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            throw new IllegalStateException("ChatScreen did not open before chat screenshot");
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "06-fuguprice-and-bukka-chat.png");
        recordPass(
                "fuguprice_and_bukka_chat",
                "saleChatObserved=" + saleChatObserved + " captured ChatScreen after /fuguvillager quote, /bukka, /slot 50",
                now);
        closeCurrentScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        sendCommand(client, "gamemode survival " + user);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        purgeStep = 0;
        purgeAttempts = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD_PURGE_EXISTING;
    }

    private void tickWorldPurgeExisting(Minecraft client) {
        if (!tickPurgeArenaVillagers(client, "world_purge_existing")) {
            return;
        }
        List<Villager> remaining = findArenaVillagers(client);
        if (!remaining.isEmpty()) {
            throw new IllegalStateException(
                    "Arena villagers still present before spawn: " + remaining.size());
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD_SPAWN_TRADERS;
    }

    private void tickWorldSpawnTraders(Minecraft client) {
        for (TraderSpawn trader : WORLD_TRADERS) {
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "fuguvillager spawn %s world %.2f 150 %.2f",
                            trader.id(),
                            trader.x(),
                            trader.z()));
        }
        sendCommand(client, "tp " + user + " 10000.5 150 9995.5 facing 10000.5 151.1 10004.5");
        client.options.setCameraType(CameraType.FIRST_PERSON);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD_FACE_PLAYERS;
    }

    private void tickWorldFacePlayers(Minecraft client) {
        sendCommand(
                client,
                "execute in minecraft:overworld positioned 10000.5 151 9995.5 as @e[type=minecraft:villager,distance=..30] at @s run tp @s ~ ~ ~ facing 10000.5 151.5 9995.5");
        subTicks = 0;
        tickWait = 50;
        phase = Phase.WORLD_AIM_AND_CLEAR;
    }

    private void tickWorldAimAndClear(Minecraft client) {
        villagersVisible = findArenaVillagers(client).size();
        if (villagersVisible > WORLD_TRADERS.size()) {
            throw new IllegalStateException(
                    "Duplicate traders in arena world: expected="
                            + WORLD_TRADERS.size()
                            + ", found="
                            + villagersVisible);
        }
        if (villagersVisible < WORLD_TRADERS.size()) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException(
                        "Expected "
                                + WORLD_TRADERS.size()
                                + " traders in arena world, found="
                                + villagersVisible);
            }
            return;
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        aimAt(client.player, ARENA_WORLD_AIM);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WORLD_SHOT;
    }

    private void tickWorldShot(Minecraft client, long now) {
        aimAt(client.player, ARENA_WORLD_AIM);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "07-all-9-traders-world.png");
        recordPass("all_9_traders_world", "villagers=" + villagersVisible, now);
        purgeStep = 0;
        purgeAttempts = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        if (!tickPurgeArenaVillagers(client, "cleanup")) {
            return;
        }
        List<Villager> remaining = findArenaVillagers(client);
        if (!remaining.isEmpty()) {
            throw new IllegalStateException(
                    "Arena villagers remained after cleanup: " + remaining.size());
        }
        sendCommand(client, "clear " + user);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        tickWait = 5;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "arena villagers cleared and hotbar.0 restored", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private static AbstractContainerScreen<?> requireOpenContainerWithTitle(
            Minecraft client, String titleFragment) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)) {
            return null;
        }
        String title = chest.getTitle().getString();
        return title.contains(titleFragment) ? chest : null;
    }

    private static int topSlotCount(AbstractContainerScreen<?> chest, LocalPlayer player) {
        if (chest == null || player == null) {
            return 0;
        }
        int count = 0;
        for (Slot slot : chest.getMenu().slots) {
            if (slot.container != player.getInventory()) {
                count++;
            }
        }
        return count;
    }

    private static int countNonEmptySlots(AbstractContainerScreen<?> chest, int from, int toExclusive) {
        int count = 0;
        for (Slot slot : chest.getMenu().slots) {
            if (slot.index >= from && slot.index < toExclusive && slot.hasItem()) {
                count++;
            }
        }
        return count;
    }

    private static Slot firstNonEmptySlot(AbstractContainerScreen<?> chest, int from, int toExclusive) {
        for (Slot slot : chest.getMenu().slots) {
            if (slot.index >= from && slot.index < toExclusive && slot.hasItem()) {
                return slot;
            }
        }
        return null;
    }

    private static Slot lastNonEmptySlot(AbstractContainerScreen<?> chest, int from, int toExclusive) {
        Slot last = null;
        for (Slot slot : chest.getMenu().slots) {
            if (slot.index >= from && slot.index < toExclusive && slot.hasItem()) {
                last = slot;
            }
        }
        return last;
    }

    private static Slot findControlBarItem(
            AbstractContainerScreen<?> chest, int from, int toExclusive, Item item) {
        for (Slot slot : chest.getMenu().slots) {
            if (slot.index >= from && slot.index < toExclusive && slot.hasItem() && slot.getItem().is(item)) {
                return slot;
            }
        }
        return null;
    }

    private static Slot slotAtIndex(AbstractContainerScreen<?> chest, int index) {
        if (chest == null || index < 0 || index >= chest.getMenu().slots.size()) {
            return null;
        }
        return chest.getMenu().slots.get(index);
    }

    private static Slot findTopSlotByHover(
            AbstractContainerScreen<?> chest,
            LocalPlayer player,
            int maxSlotExclusive,
            String keyword,
            int fallbackIndex) {
        Slot fallback = null;
        for (Slot slot : chest.getMenu().slots) {
            if (slot.container == player.getInventory() || slot.index >= maxSlotExclusive) {
                continue;
            }
            if (slot.index == fallbackIndex && slot.hasItem()) {
                fallback = slot;
            }
            if (slot.hasItem() && slot.getItem().getHoverName().getString().contains(keyword)) {
                return slot;
            }
        }
        return fallback != null ? fallback : firstNonEmptySlot(chest, 0, maxSlotExclusive);
    }

    private static Slot findControlBarButton(
            AbstractContainerScreen<?> chest, int from, int toExclusive, String... keywords) {
        for (Slot slot : chest.getMenu().slots) {
            if (slot.index < from || slot.index >= toExclusive || !slot.hasItem()) {
                continue;
            }
            String name = slot.getItem().getHoverName().getString();
            for (String keyword : keywords) {
                if (name.contains(keyword)) {
                    return slot;
                }
            }
        }
        return null;
    }

    private static Slot findExtremePotionSlot(
            AbstractContainerScreen<?> chest, LocalPlayer player, int maxSlotExclusive) {
        for (String keyword : EXTREME_POTION_KEYWORDS) {
            for (Slot slot : chest.getMenu().slots) {
                if (slot.container == player.getInventory() || slot.index >= maxSlotExclusive) {
                    continue;
                }
                if (slot.hasItem() && slot.getItem().getHoverName().getString().contains(keyword)) {
                    return slot;
                }
            }
        }
        return null;
    }

    private static Slot findPlayerInventorySlot(
            AbstractContainerScreen<?> chest, LocalPlayer player, Item item) {
        for (Slot slot : chest.getMenu().slots) {
            if (slot.container == player.getInventory() && slot.hasItem() && slot.getItem().is(item)) {
                return slot;
            }
        }
        return null;
    }

    private static int countInventoryItem(LocalPlayer player, Item item) {
        if (player == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static void clickSlot(Minecraft client, AbstractContainerScreen<?> chest, int slotIndex) {
        if (client.gameMode == null || client.player == null) {
            throw new IllegalStateException("Cannot click container slot without gameMode/player");
        }
        client.gameMode.handleContainerInput(
                chest.getMenu().containerId, slotIndex, 0, ContainerInput.PICKUP, client.player);
    }

    private static void hoverSlot(
            Minecraft client, AbstractContainerScreen<?> screen, Slot slot) {
        if (!(screen instanceof AbstractContainerScreenAccessor accessor) || slot == null) {
            return;
        }
        int guiX = accessor.fugu$leftPos() + slot.x + 8;
        int guiY = accessor.fugu$topPos() + slot.y + 8;
        double targetGuiX = guiX + 0.25;
        double targetGuiY = guiY + 0.25;
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = targetGuiX * window.getScreenWidth() / scaledW;
            double rawY = targetGuiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
                // Best-effort native cursor placement; MouseHandler reflection below covers unfocused windows.
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(targetGuiX, targetGuiY);
        } catch (Throwable ignored) {
            // Best-effort screen notification.
        }
    }

    private static void updateMouseHandlerPos(
            MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        initMouseReflection();
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {
                // Fall back to direct field assignment below.
            }
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
                // Best-effort fallback.
            }
        }
    }

    private static void initMouseReflection() {
        if (mouseReflectionInit) {
            return;
        }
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

    private static boolean hasChatLineContaining(Minecraft client, String needle) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return false;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (!(chat instanceof ChatMessagesAccessor accessor)) {
            return false;
        }
        for (GuiMessage msg : accessor.fugu$allMessages()) {
            if (msg != null && msg.content() != null && msg.content().getString().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private boolean tickPurgeArenaVillagers(Minecraft client, String stageLabel) {
        List<Villager> villagers = findArenaVillagers(client);
        if (villagers.isEmpty()) {
            return true;
        }
        if (purgeAttempts >= MAX_PURGE_ATTEMPTS) {
            throw new IllegalStateException(
                    "Failed to remove all arena villagers during "
                            + stageLabel
                            + " after "
                            + purgeAttempts
                            + " attempts (remaining="
                            + villagers.size()
                            + ")");
        }
        if (purgeStep == 0) {
            Villager target = villagers.get(purgeAttempts % villagers.size());
            double px = target.getX();
            double py = target.getY();
            double pz = target.getZ() - 1.5;
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "tp %s %.2f %.2f %.2f 0 20",
                            user,
                            px,
                            py,
                            pz));
            purgeStep = 1;
            tickWait = 5;
            return false;
        }
        sendCommand(client, "fuguvillager remove");
        purgeAttempts++;
        purgeStep = 0;
        tickWait = 4;
        return false;
    }

    private static List<Villager> findArenaVillagers(Minecraft client) {
        if (client.level == null) {
            return List.of();
        }
        return client.level.getEntitiesOfClass(
                Villager.class, ARENA_VILLAGER_BOX, v -> !v.isRemoved());
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        if (player == null) {
            return;
        }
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
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        bestEffortCleanup(client);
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

    private void bestEffortCleanup(Minecraft client) {
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            client.getConnection()
                    .sendCommand(
                            "execute in minecraft:overworld positioned 10000 150 10002 run kill @e[type=minecraft:villager,distance=..35]");
            client.getConnection().sendCommand("clear " + user);
            client.getConnection()
                    .sendCommand("item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        } catch (Throwable ignored) {
            // best-effort cleanup
        }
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
        sb.append("    \"hubTradersFound\": ").append(hubTradersFound).append(",\n");
        sb.append("    \"searchResultCount\": ").append(searchResultCount).append(",\n");
        sb.append("    \"extremePotionName\": \"").append(escapeJson(extremePotionName)).append("\",\n");
        sb.append("    \"saleChatObserved\": ").append(saleChatObserved).append(",\n");
        sb.append("    \"villagersVisible\": ").append(villagersVisible).append("\n");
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
