package dev.fugu.companion.fabric.gametest;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.hub.HubLayoutMath;
import dev.fugu.companion.fabric.hub.HubMenuModel;
import dev.fugu.companion.fabric.hub.HubMenuState;
import dev.fugu.companion.fabric.hub.HubProtocolClient;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;

/**
 * Real-client Fabric GameTest for the B-137 2-pane inline {@link HubMenuScreen}.
 * Captures 7 screenshots across live PANEL_VIEW dashboards, mailbox state flip, and narrow 1-pane mode.
 */
@SuppressWarnings("UnstableApiUsage")
public final class FuguCompanionUiGameTest implements FabricClientGameTest {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final long MIN_SCREENSHOT_BYTES = 10_000L;

    private static final List<String> SHOT_NAMES = List.of(
            "01-hub2p-home-mailbox-unread",
            "02-hub2p-mailbox-claimed",
            "03-hub2p-economy-bukka",
            "04-hub2p-economy-baltop",
            "05-hub2p-settings-chatsound",
            "06-hub2p-casino-slot-odds",
            "07-hub2p-small-window-toggle",
            "08-pay-transfer",
            "09-op-admin-tab");

    private record CategoryDef(
            String id,
            String title,
            String shortTitle,
            String material,
            String background,
            String description,
            boolean opOnly) {
        private CategoryDef(
                String id, String title, String shortTitle, String material, String background, String description) {
            this(id, title, shortTitle, material, background, description, false);
        }
    }

    private record EntryDef(
            String id,
            String category,
            String material,
            String iconKind,
            String title,
            String summary,
            String detail,
            String keywords,
            String command,
            boolean keepOpen,
            boolean defaultPinned,
            boolean opOnly) {
        private EntryDef(
                String id,
                String category,
                String material,
                String iconKind,
                String title,
                String summary,
                String detail,
                String keywords,
                String command,
                boolean keepOpen,
                boolean defaultPinned) {
            this(
                    id,
                    category,
                    material,
                    iconKind,
                    title,
                    summary,
                    detail,
                    keywords,
                    command,
                    keepOpen,
                    defaultPinned,
                    false);
        }
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        if ("jukebox".equalsIgnoreCase(System.getProperty("fugu.clientTest.suite", ""))) {
            FuguJukeboxUiGameTest.run(context, resolveShotsDir());
            return;
        }
        Path shotsDir = resolveShotsDir();
        try {
            Files.createDirectories(shotsDir);
        } catch (IOException ex) {
            throw new AssertionError("Failed to create shots directory: " + shotsDir, ex);
        }

        context.getInput().resizeWindow(1280, 720);
        context.runOnClient(client -> {
            client.options.guiScale().set(2);
            client.options.japaneseGlyphVariants().set(true);
        });

        byte[] helloAck = encodeHelloAck();
        byte[] openMenu = encodeOpenMenu();
        byte[] stateClaimed = encodeStateUpdate("125,000", true, 0, 12, 24, 4, "オーバーワールド");
        assertTrue(openMenu.length <= HubProtocolClient.MAX_S2C_BYTES, "OPEN_MENU exceeds MAX_S2C_BYTES");

        try (TestSingleplayerContext singleplayer = context.worldBuilder().setUseConsistentSettings(true).create()) {
            context.waitTicks(20);

            context.runOnClient(client -> {
                HubClientMod.onS2cBytes(client, helloAck);
                HubClientMod.onS2cBytes(client, openMenu);
            });
            context.waitForScreen(HubMenuScreen.class);
            context.waitTicks(2);

            // 01: Home tab, 2-pane layout, fugu_claim promoted first + live unread mailbox PANEL_VIEW
            context.runOnClient(client -> {
                requireHubScreen(client);
                HubMenuState state = HubClientMod.state();
                assertEquals(HubMenuState.HOME_TAB, state.activeTab(), "initial tab should be home");
                assertTrue(state.hasPendingMailbox(), "mailbox should start pending");
                assertEquals(9, state.snapshot().categories().size(), "expected 9 categories");
                assertEquals(52, state.snapshot().entries().size(), "expected 52 entries");
                List<HubMenuModel.Entry> home = state.visibleEntries();
                assertTrue(!home.isEmpty() && "fugu_claim".equals(home.get(0).id()), "fugu_claim should be promoted first");
                assertEquals("fugu_claim", state.selectedEntryId(), "fugu_claim should be selected initially");
                HubClientMod.onS2cBytes(client, encodeMailboxUnreadView());
                assertTrue(state.activePanelView() != null && "fugu_claim".equals(state.activePanelView().entryId()),
                        "unread mailbox PANEL_VIEW should be applied");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(0));

            // 02: After claiming mailbox (PANEL_VIEW claimed notice + STATE_UPDATE mailboxPending=0)
            context.runOnClient(client -> {
                HubClientMod.onS2cBytes(client, encodeMailboxClaimedView());
                HubClientMod.onS2cBytes(client, stateClaimed);
                requireHubScreen(client);
                HubMenuState state = HubClientMod.state();
                assertEquals(0, state.snapshot().dashboard().mailboxPending(), "mailboxPending should update to 0");
                assertEquals("125,000", state.snapshot().dashboard().balanceText(), "balanceText should update");
                assertEquals("fugu_claim", state.selectedEntryId(), "selection must remain on fugu_claim");
                assertTrue(state.activePanelView() != null && "ok".equals(state.activePanelView().noticeTone()),
                        "claimed notice banner should be ok");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(1));

            // 03: Economy tab + bukka PANEL_VIEW
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                screen.selectTabForTest("economy");
                screen.selectEntryForTest("bukka");
                HubClientMod.onS2cBytes(client, encodeBukkaView());
                assertEquals("bukka", HubClientMod.state().selectedEntryId(), "bukka should be selected");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(2));

            // 04: Economy tab + baltop PANEL_VIEW
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                screen.selectEntryForTest("baltop");
                HubClientMod.onS2cBytes(client, encodeBaltopView());
                assertEquals("baltop", HubClientMod.state().selectedEntryId(), "baltop should be selected");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(3));

            // 05: Settings tab + chatsound PANEL_VIEW
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                screen.selectTabForTest("settings");
                screen.selectEntryForTest("chatsound");
                HubClientMod.onS2cBytes(client, encodeChatSoundView());
                assertEquals("chatsound", HubClientMod.state().selectedEntryId(), "chatsound should be selected");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(4));

            // 06: Casino tab (end background) + slot_odds PANEL_VIEW
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                screen.selectTabForTest("casino");
                assertEquals("end", HubClientMod.state().activeBackgroundKey(), "casino background should be end");
                screen.selectEntryForTest("slot_odds");
                HubClientMod.onS2cBytes(client, encodeSlotOddsView());
                assertEquals("slot_odds", HubClientMod.state().selectedEntryId(), "slot_odds should be selected");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(5));

            // Search resilience tests (hiragana, fullwidth whitespace, 0-result query)
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                screen.setSearchQueryForTest("ゆうびん");
                HubMenuState state = HubClientMod.state();
                assertEquals("ゆうびん", screen.searchBoxTextForTest(), "searchBox text should match");
                assertTrue(state.isSearching(), "state should be searching");
                List<String> ids = state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList();
                assertEquals(List.of("fugu_claim", "fugu_mailbox"), ids, "hiragana search should match mailbox entries");
            });
            context.waitTicks(2);

            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                HubMenuState state = HubClientMod.state();
                screen.setSearchQueryForTest("　");
                assertTrue(!state.isSearching(), "full-width whitespace should not be searching");
                assertEquals("　", screen.searchBoxTextForTest(), "searchBox should retain full-width whitespace");
            });
            context.waitTicks(1);

            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                HubMenuState state = HubClientMod.state();
                screen.setSearchQueryForTest("該当なしテストxyz");
                assertTrue(state.isSearching(), "no-match query should be searching");
                assertTrue(state.visibleEntries().isEmpty(), "no-match query should yield 0 entries");
                assertTrue(state.selectedEntry().isEmpty(), "no-match query should clear selectedEntry");
            });
            context.waitTicks(1);

            // 07: Return to economy/bukka + resize to 760x480 (@ guiScale=2 => 380x240 narrow 1-pane inspector mode)
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                screen.selectTabForTest("economy");
                screen.selectEntryForTest("bukka");
                HubClientMod.onS2cBytes(client, encodeBukkaView());
            });
            context.getInput().resizeWindow(760, 480);
            context.waitTicks(2);
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                HubLayoutMath.Layout narrow = screen.currentLayoutForTest();
                assertTrue(!narrow.twoPane(), "760x480 @ guiScale=2 (380x240) must fall back to narrow 1-pane mode");
                screen.setNarrowInspectorOpenForTest(true);
                screen.scrollInspectorForTest(0);
                assertTrue(HubClientMod.state().isNarrowInspectorOpen(), "narrow inspector should be open");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(6));

            context.getInput().resizeWindow(1280, 720);
            context.waitTicks(2);

            // 08: B-138 /pay transfer panel (clickable recipient rows + inline input + 2-row 6-action footer)
            byte[] openMenuB138 = encodeOpenMenuWithPayAndAdmin();
            assertTrue(openMenuB138.length <= HubProtocolClient.MAX_S2C_BYTES, "B-138 OPEN_MENU exceeds MAX_S2C_BYTES");
            context.runOnClient(client -> {
                HubClientMod.onS2cBytes(client, openMenuB138);
                HubMenuScreen screen = requireHubScreen(client);
                screen.selectTabForTest("economy");
                screen.selectEntryForTest("fugu_pay");
                HubClientMod.onS2cBytes(client, encodePayTransferView());
                HubMenuState state = HubClientMod.state();
                assertEquals("fugu_pay", state.selectedEntryId(), "fugu_pay should be selected");
                assertTrue(state.activePanelView() != null && state.activePanelView().input() != null,
                        "fugu_pay PANEL_VIEW should include inline input");
                screen.setPanelInputForTest("500");
                assertEquals("500", screen.panelInputTextForTest(), "panelInputBox should accept test amount");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(7));

            // 09: B-138 OP専用 admin tab (crimson tab + left list OP専用 badge + inspector header OP専用 badge)
            context.runOnClient(client -> {
                HubMenuScreen screen = requireHubScreen(client);
                screen.selectTabForTest("admin");
                HubMenuState state = HubClientMod.state();
                assertTrue(state.activeCategory().isPresent() && state.activeCategory().get().opOnly(),
                        "admin category should be opOnly");
                screen.selectEntryForTest("op_core");
                HubClientMod.onS2cBytes(client, encodeOpAdminView());
                assertEquals("op_core", state.selectedEntryId(), "op_core should be selected");
                assertTrue(state.selectedEntry().isPresent() && state.selectedEntry().get().opOnly(),
                        "op_core entry should be opOnly");
            });
            context.waitTicks(4);
            takeShot(context, shotsDir, SHOT_NAMES.get(8));

            context.runOnClient(client -> client.gui.setScreen(null));
            context.waitTicks(2);
        }

        verifyScreenshots(shotsDir);
    }

    private static void takeShot(ClientGameTestContext context, Path shotsDir, String name) {
        Path saved = context.takeScreenshot(
                TestScreenshotOptions.of(name).disableCounterPrefix().withDestinationDir(shotsDir));
        assertTrue(Files.isRegularFile(saved), "Screenshot not written: " + saved);
    }

    private static void verifyScreenshots(Path shotsDir) {
        final int redBadgeRgb = 0xD93838;
        final int headerPendingBorderRgb = 0xFF7A45;

        for (String name : SHOT_NAMES) {
            Path png = shotsDir.resolve(name + ".png");
            assertTrue(Files.isRegularFile(png), "Missing screenshot file: " + png);
            try {
                long size = Files.size(png);
                assertTrue(size > MIN_SCREENSHOT_BYTES, "Screenshot too small (" + size + " bytes): " + png);
                BufferedImage img = readPng(png);
                int magentaPixels = countMissingTextureMagenta(img);
                assertEquals(0, magentaPixels, "Missing-texture magenta pixels detected in " + name);
            } catch (IOException ex) {
                throw new AssertionError("Failed to inspect screenshot: " + png, ex);
            }
        }

        Path unreadPng = shotsDir.resolve(SHOT_NAMES.get(0) + ".png");
        Path claimedPng = shotsDir.resolve(SHOT_NAMES.get(1) + ".png");
        try {
            byte[] unreadBytes = Files.readAllBytes(unreadPng);
            byte[] claimedBytes = Files.readAllBytes(claimedPng);
            assertTrue(!Arrays.equals(unreadBytes, claimedBytes), "Unread and claimed PNG bytes must differ");

            BufferedImage unreadImg = readPng(unreadPng);
            BufferedImage claimedImg = readPng(claimedPng);
            assertEquals(unreadImg.getWidth(), claimedImg.getWidth(), "Mailbox screenshot width mismatch");
            assertEquals(unreadImg.getHeight(), claimedImg.getHeight(), "Mailbox screenshot height mismatch");

            int scale = Math.max(1, unreadImg.getWidth() / 640);
            HubLayoutMath.Layout layout = HubLayoutMath.compute(
                    unreadImg.getWidth() / scale, unreadImg.getHeight() / scale);
            List<HubLayoutMath.Rect> panelRegions = List.of(
                    scaleRect(layout.header(), scale),
                    scaleRect(layout.listPane(), scale),
                    scaleRect(layout.inspectorPane(), scale));

            int panelDiffPixels = 0;
            int unreadRedBadge = 0;
            int claimedRedBadge = 0;
            int unreadPendingBorder = 0;
            int claimedPendingBorder = 0;
            int unreadPendingDot = 0;
            int claimedPendingDot = 0;

            for (HubLayoutMath.Rect region : panelRegions) {
                int xStart = Math.max(0, region.x());
                int yStart = Math.max(0, region.y());
                int xEnd = Math.min(unreadImg.getWidth(), region.right());
                int yEnd = Math.min(unreadImg.getHeight(), region.bottom());
                for (int y = yStart; y < yEnd; y++) {
                    for (int x = xStart; x < xEnd; x++) {
                        int uRgb = unreadImg.getRGB(x, y) & 0x00FFFFFF;
                        int cRgb = claimedImg.getRGB(x, y) & 0x00FFFFFF;
                        if (uRgb != cRgb) {
                            panelDiffPixels++;
                        }
                        if (uRgb == redBadgeRgb) {
                            unreadRedBadge++;
                        }
                        if (cRgb == redBadgeRgb) {
                            claimedRedBadge++;
                        }
                        if (uRgb == headerPendingBorderRgb) {
                            unreadPendingBorder++;
                        }
                        if (cRgb == headerPendingBorderRgb) {
                            claimedPendingBorder++;
                        }
                        if (isPendingMailboxDotRgb(uRgb)) {
                            unreadPendingDot++;
                        }
                        if (isPendingMailboxDotRgb(cRgb)) {
                            claimedPendingDot++;
                        }
                    }
                }
            }

            assertTrue(panelDiffPixels > 1000, "Interior panel pixel diff must exceed 1000px (actual=" + panelDiffPixels + ")");
            assertTrue(unreadRedBadge > 0, "Expected red badge (#D93838) in unread mailbox screenshot");
            assertEquals(0, claimedRedBadge, "Expected red badge (#D93838) to disappear after claim");
            assertTrue(unreadPendingBorder > 0, "Expected unread header border (#FF7A45) in unread mailbox screenshot");
            assertEquals(0, claimedPendingBorder, "Expected unread header border (#FF7A45) to disappear after claim");
            assertTrue(unreadPendingDot > 0, "Expected mailbox_pending.png notification dot pixels in unread screenshot");
            assertEquals(0, claimedPendingDot, "Expected mailbox_pending.png notification dot pixels to disappear after claim");
        } catch (IOException ex) {
            throw new AssertionError("Failed to compare mailbox screenshots", ex);
        }

        Path payPng = shotsDir.resolve(SHOT_NAMES.get(7) + ".png");
        Path opPng = shotsDir.resolve(SHOT_NAMES.get(8) + ".png");
        try {
            byte[] payBytes = Files.readAllBytes(payPng);
            byte[] opBytes = Files.readAllBytes(opPng);
            assertTrue(!Arrays.equals(payBytes, opBytes), "Pay and OP admin PNG bytes must differ");
            BufferedImage opImg = readPng(opPng);
            int crimsonPixels = 0;
            for (int y = 0; y < opImg.getHeight(); y++) {
                for (int x = 0; x < opImg.getWidth(); x++) {
                    int rgb = opImg.getRGB(x, y) & 0x00FFFFFF;
                    if (rgb == 0xFF555B || rgb == 0xFF666B || rgb == 0x5A1B24) {
                        crimsonPixels++;
                    }
                }
            }
            assertTrue(crimsonPixels > 50, "Expected OP専用 crimson accent pixels in 09-op-admin-tab.png (actual=" + crimsonPixels + ")");
        } catch (IOException ex) {
            throw new AssertionError("Failed to inspect B-138 screenshots", ex);
        }
    }

    private static BufferedImage readPng(Path png) throws IOException {
        BufferedImage img;
        try (InputStream in = Files.newInputStream(png)) {
            img = ImageIO.read(in);
        }
        assertTrue(img != null && img.getWidth() > 0 && img.getHeight() > 0, "Failed to decode PNG: " + png);
        return img;
    }

    private static int countMissingTextureMagenta(BufferedImage img) {
        int count = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int argb = img.getRGB(x, y);
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                if (r >= 240 && g <= 15 && b >= 240) {
                    count++;
                }
            }
        }
        return count;
    }

    private static HubLayoutMath.Rect scaleRect(HubLayoutMath.Rect rect, int scale) {
        return new HubLayoutMath.Rect(rect.x() * scale, rect.y() * scale, rect.w() * scale, rect.h() * scale);
    }

    private static boolean isPendingMailboxDotRgb(int rgb) {
        return rgb == 0xB53030 || rgb == 0xF04C4C || rgb == 0xFF9D9D;
    }

    private static Path resolveShotsDir() {
        String prop = System.getProperty("fugu.clientTest.shotsDir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop.trim());
        }
        return Path.of("build", "client-gametest-shots");
    }

    private static HubMenuScreen requireHubScreen(Minecraft client) {
        if (client.gui == null || !(client.gui.screen() instanceof HubMenuScreen screen)) {
            throw new AssertionError("Expected HubMenuScreen, got " + (client.gui == null ? "null" : client.gui.screen()));
        }
        return screen;
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static byte[] encodeMailboxUnreadView() {
        return encodePanelView(
                "fugu_claim",
                "郵便一括受取",
                "届いているアイテムとコインをまとめて受け取れます",
                "未受取 3件",
                "warn",
                List.of(
                        metric("未受取件数", "3件", "warn"),
                        metric("合計コイン", "+1,544 F", "ok")),
                List.of(
                        section(
                                "未受取の郵便 (3件)",
                                List.of(
                                        row("デイリーログイン報酬", "+500 F", "ログイン連続 7日ボーナス", "ok"),
                                        row("ショップ売上 (鉄インゴット x32)", "+1,044 F", "購入者: fugubot2", "info"),
                                        row("レイド参加報酬ボックス", "アイテム x3", "ダイヤモンド・ルーン欠片", "warn")))),
                List.of(action("claim_all", "すべて受け取る", "primary", true)),
                "下のボタンから未受取の郵便をすべて受け取れます",
                "info");
    }

    private static byte[] encodeMailboxClaimedView() {
        return encodePanelView(
                "fugu_claim",
                "郵便一括受取",
                "届いているアイテムとコインをまとめて受け取れます",
                "受取完了",
                "ok",
                List.of(
                        metric("未受取件数", "0件", "ok"),
                        metric("今回受取", "+1,544 F", "ok")),
                List.of(
                        section(
                                "受取結果",
                                List.of(
                                        row("受け取った郵便", "3件 完了", "アイテムはインベントリへ収納済み", "ok")))),
                List.of(action("claim_all", "すべて受け取る", "secondary", false)),
                "未受取の郵便 3件（+1,544 F・アイテム x3）を受け取りました！",
                "ok");
    }

    private static byte[] encodeBukkaView() {
        return encodePanelView(
                "bukka",
                "物価かご",
                "主要5品目の最新相場と職業別時給目安",
                "安定推移",
                "ok",
                List.of(
                        metric("物価指数", "104.2 pt", "ok"),
                        metric("前日比", "+2.4%", "warn"),
                        metric("先週比", "-1.1%", "info"),
                        metric("更新状態", "リアルタイム", "info")),
                List.of(
                        section(
                                "物価バスケット 5品目",
                                List.of(
                                        row("パン", "12 F", "前日比 +0.0% / 取引量 1,240", "info"),
                                        row("鉄インゴット", "48 F", "前日比 +4.3% / 需要高", "warn"),
                                        row("石炭", "16 F", "前日比 -3.0% / 在庫豊富", "ok"),
                                        row("金インゴット", "115 F", "前日比 +1.8% / 安定", "info"),
                                        row("ダイヤモンド", "620 F", "前日比 +5.1% / 高騰傾向", "warn"))),
                        section(
                                "職業別 時給目安",
                                List.of(
                                        row("採掘職 (Miner)", "約 4,800 F/h", "深層鉱脈ボーナス込み", "ok"),
                                        row("農業職 (Farmer)", "約 4,150 F/h", "小麦・人参バスケット換算", "info"),
                                        row("伐採職 (Woodcutter)", "約 3,900 F/h", "原木相場反映", "info")))),
                List.of(),
                "",
                "info");
    }

    private static byte[] encodeBaltopView() {
        return encodePanelView(
                "baltop",
                "所持金ランキング",
                "サーバー全体の所持コインランキング Top 15",
                "現在 3位",
                "ok",
                List.of(
                        metric("あなたの順位", "#3 / 42名", "ok"),
                        metric("所持コイン", "125,000 F", "info"),
                        metric("1位との差", "45,000 F", "info"),
                        metric("総流通コイン", "1,842,500 F", "info")),
                List.of(
                        section(
                                "Top ランキング",
                                List.of(
                                        row("#1 Alice", "170,000 F", "前日比 +12,000 F", "info"),
                                        row("#2 Bob", "142,300 F", "前日比 +4,500 F", "info"),
                                        row("#3 fugubot1 (あなた)", "125,000 F", "前回比 +1,544 F", "ok"),
                                        row("#4 Carol", "98,400 F", "前日比 -2,100 F", "info"),
                                        row("#5 Dave", "81,250 F", "前日比 +800 F", "info")))),
                List.of(),
                "国庫アカウントおよび非表示設定プレイヤーは除外されています",
                "info");
    }

    private static byte[] encodeChatSoundView() {
        return encodePanelView(
                "chatsound",
                "チャット音設定",
                "チャット着信音の送信先と再生方式を即時切り替え",
                "両方 ON",
                "ok",
                List.of(
                        metric("現在のモード", "両方 (Discord+MC)", "ok"),
                        metric("通知サウンド", "Orb Pickup", "info")),
                List.of(
                        section(
                                "通知モード一覧",
                                List.of(
                                        row("OFF", "無音", "通知音を鳴らしません", "info"),
                                        row("Discord", "Discordのみ", "Discord連携メッセージのみ鳴動", "info"),
                                        row("MCのみ", "Minecraftのみ", "ゲーム内チャットのみ鳴動", "info"),
                                        row("両方", "Discord + MC", "すべてのチャットで通知音を再生", "ok")))),
                List.of(
                        action("mode_off", "OFF", "secondary", true),
                        action("mode_discord", "Discord", "secondary", true),
                        action("mode_minecraft", "MCのみ", "secondary", true),
                        action("mode_both", "両方", "primary", true)),
                "現在のチャット音モードは「両方」です",
                "ok");
    }

    private static byte[] encodeSlotOddsView() {
        return encodePanelView(
                "slot_odds",
                "スロット確率・配当",
                "ベット額ごとの当選確率・配当・RTPを確認",
                "RTP 96.5%",
                "ok",
                List.of(
                        metric("選択ベット", "100 F", "info"),
                        metric("理論還元率 (RTP)", "96.5%", "ok"),
                        metric("1等最高配当", "10,000 F", "warn"),
                        metric("総当選率", "24.8%", "info")),
                List.of(
                        section(
                                "出目・当選確率・配当 (100 F時)",
                                List.of(
                                        row("777 (100倍)", "10,000 F", "確率 0.25% (1 / 400)", "warn"),
                                        row("ダイヤモンド (25倍)", "2,500 F", "確率 0.80% (1 / 125)", "ok"),
                                        row("エメラルド (10倍)", "1,000 F", "確率 2.20%", "info"),
                                        row("金インゴット (5倍)", "500 F", "確率 5.50%", "info"),
                                        row("ベル / チェリー (2倍)", "200 F", "確率 16.05%", "info")))),
                List.of(
                        action("stake_1", "1F", "secondary", true),
                        action("stake_10", "10F", "secondary", true),
                        action("stake_100", "100F", "primary", true),
                        action("stake_1000", "1000F", "secondary", true),
                        action("stake_10000", "10000F", "secondary", true)),
                "",
                "info");
    }

    private static byte[] encodePayTransferView() {
        JsonObject input = new JsonObject();
        input.addProperty("placeholder", "送金額を入力 (例: 500) または検索");
        input.addProperty("value", "");
        input.addProperty("mode", "number");
        input.addProperty("maxLength", 32);
        return encodePanelView(
                "fugu_pay",
                "プレイヤー送金 (/pay)",
                "送金先をクリックして金額を入力し送金します",
                "宛先: fugubot2",
                "ok",
                List.of(
                        metric("所持コイン", "125,000 F", "info"),
                        metric("選択中の相手", "fugubot2", "ok"),
                        metric("予定送金額", "500 F", "warn")),
                List.of(
                        section(
                                "オンラインプレイヤー (クリックで選択)",
                                List.of(
                                        row("fugubot2", "選択中", "直近送金: 1,000 F", "ok", "select_fugubot2"),
                                        row("fugubot3", "オンライン", "クリックして送金先に指定", "info", "select_fugubot3"),
                                        row("Alice", "オフライン (履歴)", "キャッシュ済み相手へ送金可", "info", "select_alice")))),
                List.of(
                        action("preset_100", "+100F", "secondary", true),
                        action("preset_1000", "+1000F", "secondary", true),
                        action("preset_5000", "+5000F", "secondary", true),
                        action("clear_amount", "クリア", "secondary", true),
                        action("confirm_pay", "入力額を送金", "primary", true),
                        action("cancel_pay", "リセット", "danger", true)),
                "相手を選んで金額を入力し [入力額を送金] を押してください",
                "info",
                input);
    }

    private static byte[] encodeOpAdminView() {
        return encodePanelView(
                "op_core",
                "コア・サーバー管理",
                "【OP専用】FuguCore 稼働状態とメンテナンス操作",
                "権限: OP",
                "danger",
                List.of(
                        metric("稼働モード", "検証 26.2", "warn"),
                        metric("Control Epoch", "Epoch 5", "info"),
                        metric("未決済リカバリ", "0 件", "ok")),
                List.of(
                        section(
                                "クイック管理操作",
                                List.of(
                                        row("デプロイ整合性チェック", "PASS", "クリックで再検証を実行", "ok", "verify_bom"),
                                        row("未処理リカバリ回収", "待機中", "クリックで手動回収を実行", "warn", "sweep_recovery")))),
                List.of(
                        action("reload_core", "設定再読込", "secondary", true),
                        action("flush_cache", "キャッシュ同期", "primary", true),
                        action("toggle_maint", "メンテ切替", "danger", true)),
                "【OP専用】管理操作は全プレイヤーに影響します。確認のうえ実行してください。",
                "warn");
    }

    private static byte[] encodePanelView(
            String entryId,
            String title,
            String subtitle,
            String statusBadge,
            String statusTone,
            List<JsonObject> metrics,
            List<JsonObject> sections,
            List<JsonObject> actions,
            String notice,
            String noticeTone) {
        return encodePanelView(
                entryId, title, subtitle, statusBadge, statusTone, metrics, sections, actions, notice, noticeTone, null);
    }

    private static byte[] encodePanelView(
            String entryId,
            String title,
            String subtitle,
            String statusBadge,
            String statusTone,
            List<JsonObject> metrics,
            List<JsonObject> sections,
            List<JsonObject> actions,
            String notice,
            String noticeTone,
            JsonObject input) {
        JsonObject view = new JsonObject();
        view.addProperty("entryId", entryId);
        view.addProperty("title", title);
        view.addProperty("subtitle", subtitle);
        view.addProperty("statusBadge", statusBadge);
        view.addProperty("statusTone", statusTone);

        JsonArray mArr = new JsonArray();
        metrics.forEach(mArr::add);
        view.add("metrics", mArr);

        JsonArray sArr = new JsonArray();
        sections.forEach(sArr::add);
        view.add("sections", sArr);

        JsonArray aArr = new JsonArray();
        actions.forEach(aArr::add);
        view.add("actions", aArr);

        view.addProperty("notice", notice);
        view.addProperty("noticeTone", noticeTone);
        if (input != null) {
            view.add("input", input);
        }

        JsonObject root = new JsonObject();
        root.addProperty("v", 1);
        root.addProperty("type", "PANEL_VIEW");
        root.add("view", view);
        return GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject metric(String label, String value, String tone) {
        JsonObject obj = new JsonObject();
        obj.addProperty("label", label);
        obj.addProperty("value", value);
        obj.addProperty("tone", tone);
        return obj;
    }

    private static JsonObject row(String label, String value, String subtext, String tone) {
        return row(label, value, subtext, tone, "");
    }

    private static JsonObject row(String label, String value, String subtext, String tone, String actionId) {
        JsonObject obj = new JsonObject();
        obj.addProperty("label", label);
        obj.addProperty("value", value);
        obj.addProperty("subtext", subtext);
        obj.addProperty("tone", tone);
        if (actionId != null && !actionId.isEmpty()) {
            obj.addProperty("actionId", actionId);
        }
        return obj;
    }

    private static JsonObject section(String heading, List<JsonObject> rows) {
        JsonObject obj = new JsonObject();
        obj.addProperty("heading", heading);
        JsonArray arr = new JsonArray();
        rows.forEach(arr::add);
        obj.add("rows", arr);
        return obj;
    }

    private static JsonObject action(String id, String label, String style, boolean enabled) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", id);
        obj.addProperty("label", label);
        obj.addProperty("style", style);
        obj.addProperty("enabled", enabled);
        return obj;
    }

    private static byte[] encodeHelloAck() {
        JsonObject obj = new JsonObject();
        obj.addProperty("v", 1);
        obj.addProperty("type", "HELLO_ACK");
        obj.addProperty("serverVersion", "1");
        return GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] encodeStateUpdate(
            String balanceText,
            boolean balanceKnown,
            int mailboxPending,
            int serverDay,
            int difficultyPercent,
            int onlineCount,
            String worldName) {
        JsonObject obj = new JsonObject();
        obj.addProperty("v", 1);
        obj.addProperty("type", "STATE_UPDATE");
        obj.add("dashboard", dashboardJson(balanceText, balanceKnown, mailboxPending, serverDay, difficultyPercent, onlineCount, worldName));
        return GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] encodeOpenMenu() {
        return encodeOpenMenuWith(categories(), entries());
    }

    private static byte[] encodeOpenMenuWithPayAndAdmin() {
        List<CategoryDef> cats = new java.util.ArrayList<>(categories());
        cats.add(new CategoryDef("admin", "OP専用管理", "OP専用", "COMMAND_BLOCK", "nether", "管理者・OP専用の操作メニュー", true));
        List<EntryDef> list = new java.util.ArrayList<>(entries());
        list.add(new EntryDef("fugu_pay", "economy", "GOLD_INGOT", "ITEM", "送金", "他プレイヤーへコイン送金", "オンラインまたは履歴の相手へ送金します", "そうきん pay おかね", "pay", true, false));
        list.add(new EntryDef("op_core", "admin", "COMMAND_BLOCK", "ITEM", "コア管理", "FuguCore 稼働・回収管理", "【OP専用】FuguCore の状態確認と回収", "op core かんり", "fugu", true, false, true));
        list.add(new EntryDef("op_raid_admin", "admin", "LODESTONE", "ITEM", "レイド管理", "レイド強制生成・停止", "【OP専用】シード指定開始や停止", "op raid かんり", "raid", true, false, true));
        list.add(new EntryDef("op_hud_perf", "admin", "SPYGLASS", "ITEM", "サーバー負荷計測", "TPS・メモリ・計測", "【OP専用】サーバーの計測表示", "op perf 負荷", "fugu perf", false, false, true));
        return encodeOpenMenuWith(cats, list);
    }

    private static byte[] encodeOpenMenuWith(List<CategoryDef> cats, List<EntryDef> list) {
        JsonObject obj = new JsonObject();
        obj.addProperty("v", 1);
        obj.addProperty("type", "OPEN_MENU");
        obj.addProperty("initialTab", HubMenuState.HOME_TAB);
        obj.add("dashboard", dashboardJson("123,456", true, 3, 12, 24, 4, "オーバーワールド"));

        JsonArray catArr = new JsonArray();
        for (CategoryDef cat : cats) {
            JsonObject row = new JsonObject();
            row.addProperty("id", cat.id());
            row.addProperty("title", cat.title());
            row.addProperty("shortTitle", cat.shortTitle());
            row.addProperty("icon", "minecraft:" + cat.material().toLowerCase(Locale.ROOT));
            row.addProperty("background", cat.background());
            row.addProperty("description", cat.description());
            if (cat.opOnly()) {
                row.addProperty("opOnly", true);
            }
            catArr.add(row);
        }
        obj.add("categories", catArr);

        JsonArray entryArr = new JsonArray();
        for (EntryDef entry : list) {
            JsonObject row = new JsonObject();
            row.addProperty("id", entry.id());
            row.addProperty("category", entry.category());
            row.addProperty("icon", "minecraft:" + entry.material().toLowerCase(Locale.ROOT));
            row.addProperty("iconKind", entry.iconKind());
            row.addProperty("title", entry.title());
            row.addProperty("summary", entry.summary());
            row.addProperty("detail", entry.detail());
            row.addProperty("keywords", entry.keywords());
            row.addProperty("commandHint", entry.command().isBlank() ? "" : "/" + entry.command());
            row.addProperty("keepOpen", entry.keepOpen());
            row.addProperty("defaultPinned", entry.defaultPinned());
            row.addProperty("inlineView", entry.keepOpen());
            if (entry.opOnly()) {
                row.addProperty("opOnly", true);
            }
            entryArr.add(row);
        }
        obj.add("entries", entryArr);
        return GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject dashboardJson(
            String balanceText,
            boolean balanceKnown,
            int mailboxPending,
            int serverDay,
            int difficultyPercent,
            int onlineCount,
            String worldName) {
        JsonObject row = new JsonObject();
        row.addProperty("balanceText", balanceText);
        row.addProperty("balanceKnown", balanceKnown);
        row.addProperty("mailboxPending", mailboxPending);
        row.addProperty("serverDay", serverDay);
        row.addProperty("difficultyPercent", difficultyPercent);
        row.addProperty("onlineCount", onlineCount);
        row.addProperty("worldName", worldName);
        return row;
    }

    private static List<CategoryDef> categories() {
        return List.of(
                new CategoryDef("rewards", "報酬・郵便", "報酬", "SUNFLOWER", "husbandry", "ログイン報酬・デイリー・実績・郵便受取"),
                new CategoryDef("shop", "お店・取引", "お店", "EMERALD_BLOCK", "husbandry", "ショップ・看板店・村人相場・トレード・オークション"),
                new CategoryDef("economy", "経済・相場", "経済", "GOLD_INGOT", "stone", "残高・株・物価・税・ランキング・ミニオン売却"),
                new CategoryDef("combat", "職業・戦闘", "戦闘", "DIAMOND_SWORD", "nether", "職業・職スキル・戦闘ジョブ・スキル鍛冶・ルーン"),
                new CategoryDef("adventure", "冒険・移動", "冒険", "WITHER_SKELETON_SKULL", "adventure", "協力ハント・レイド・ランダムTP・魔法の鏡・稼働日"),
                new CategoryDef("gear", "持ち物・ペット・保険", "装備", "BUNDLE", "adventure", "バッグ・作業台・デスキープ・死亡座標・ペット"),
                new CategoryDef("casino", "ガチャ・カジノ", "ガチャ", "ENDER_CHEST", "end", "ガチャ・ブラックジャック・コイントス・スロット"),
                new CategoryDef("social", "音楽・ソーシャル", "音楽", "JUKEBOX", "husbandry", "ジュークボックス・サウンドボード・不在まとめ・座標・画像"),
                new CategoryDef("settings", "表示・設定", "設定", "SPYGLASS", "stone", "HUD表示・チャット音・リソースパック"));
    }

    private static List<EntryDef> entries() {
        return List.of(
                // rewards (6)
                new EntryDef("loginreward", "rewards", "SUNFLOWER", "ITEM", "ログイン報酬", "毎日ログインで報酬", "ログインした日数に応じてコインやアイテムを受け取れます", "ろぐいん ほうしゅう loginreward まいにち", "loginreward", false, true),
                new EntryDef("onlinebonus", "rewards", "COOKIE", "ITEM", "接続ボーナス", "遊んだ時間でボーナス", "接続している時間に応じて報酬がもらえます", "せつぞく ぼーなす onlinebonus じかん", "onlinebonus", false, false),
                new EntryDef("daily", "rewards", "WRITABLE_BOOK", "ITEM", "デイリー", "今日のお題を確認", "毎日変わるお題をこなしてコインを稼ぎましょう", "でいりー おだい daily まいにち", "daily", false, false),
                new EntryDef("achievements", "rewards", "GOLDEN_HELMET", "ITEM", "実績報酬", "実績を達成して受取", "達成した実績に応じて報酬を受け取れます", "じっせき しょう とくてん achievements", "achievements", false, false),
                new EntryDef("fugu_claim", "rewards", "PAPER", "MAILBOX_STATE", "郵便を一括受取", "未受取をまとめて受取", "郵便受けのアイテムとコインをまとめて受け取ります", "ゆうびん うけとり claim いちらん", "fugu claim", true, true),
                new EntryDef("fugu_mailbox", "rewards", "PAPER", "MAILBOX_STATE", "郵便一覧", "届いた郵便を確認", "届いている郵便の一覧と受取状況を確認できます", "ゆうびん いちらん mailbox かくにん", "fugu mailbox", true, false),
                // shop (6)
                new EntryDef("shop", "shop", "EMERALD_BLOCK", "ITEM", "サーバーショップ", "公式ショップで売買", "サーバーが用意した商品をコインで売買できます", "しょっぷ ばいばい shop こうしき", "shop", false, true),
                new EntryDef("fugushop_list", "shop", "CHEST", "ITEM", "自分の看板店", "出店中の看板店一覧", "自分が出店している看板店の一覧と売上を確認できます", "かんばんてん じてん fugushop いちらん", "fugushop list", true, false),
                new EntryDef("fugushop_browse", "shop", "OAK_SIGN", "ITEM", "看板店をさがす", "みんなの看板店を検索", "公開されている看板店を一覧・検索して買い物できます", "かんばんてん けんさく browse かいもの", "fugushop browse", true, false),
                new EntryDef("villager_prices", "shop", "EMERALD", "ITEM", "村人相場", "村人の取引価格を見る", "固有トレーダーの商品と今日の価格を確認できます", "むらびと そうば かかく villager とれーだー", "fuguvillager prices", true, false),
                new EntryDef("trade", "shop", "GOLD_BLOCK", "ITEM", "直接取引", "相手と直接トレード", "近くのプレイヤーをクリックしてアイテムを交換します", "ちょくせつ とりひき trade こうかん", "trade", false, false),
                new EntryDef("auction", "shop", "NAME_TAG", "ITEM", "オークション", "出品・入札で売買", "オークションに出品したり、入札して商品を落札できます", "おーくしょん しゅっぴん にゅうさつ auction", "auction", false, false),
                // economy (6)
                new EntryDef("fugu_balance", "economy", "GOLD_INGOT", "ITEM", "残高", "所持コインを確認", "いま持っているふぐコインの残高を確認できます", "ざんだか こいん balance しょじきん", "fugu balance", true, false),
                new EntryDef("kabu", "economy", "AMETHYST_SHARD", "ITEM", "株と為替", "株価と為替を確認", "株式と為替の現在値と値動きを確認できます", "かぶ かわせ そうば kabu とうし", "kabu", false, false),
                new EntryDef("bukka", "economy", "BREAD", "ITEM", "物価かご", "5品の物価と推移", "主要5品の今の値段と昨日・先週との比較を見られます", "ぶっか ねだん そうば bukka かご", "bukka", true, false),
                new EntryDef("tax", "economy", "GOLD_NUGGET", "ITEM", "今日の税", "今日の税と収入", "Jobs の収入と今日かかる税を確認できます", "ぜい しゅうにゅう tax ぜいきん", "tax", true, false),
                new EntryDef("baltop", "economy", "DIAMOND", "ITEM", "所持金ランキング", "コイン持ちランキング", "サーバー全体の所持コインランキングを確認できます", "らんきんぐ ざんだか baltop じゅんい", "baltop", true, false),
                new EntryDef("minionsell", "economy", "HOPPER", "ITEM", "ミニオン売却", "ミニオンの成果を売却", "ミニオンが集めたアイテムをまとめて売却できます", "みにおん ばいきゃく minionsell かいさい", "minionsell", true, false),
                // combat (8)
                new EntryDef("jobs_browse", "combat", "IRON_AXE", "ITEM", "職業一覧", "職業を選んで就職", "選べる職業と今のレベル・収入を確認できます", "しょくぎょう いちらん jobs しゅうしょく", "jobs browse", false, false),
                new EntryDef("jobskill", "combat", "TOTEM_OF_UNDYING", "ITEM", "職スキル", "職業スキルを使う", "職業ごとのスキルを確認して発動できます", "しょくすきる すきる jobskill はつどう", "jobskill", false, false),
                new EntryDef("combat_class", "combat", "IRON_SWORD", "ITEM", "戦闘クラス", "戦闘クラスを変更", "攻撃や支援など戦闘の役割を選び直せます", "せんとう くらす class やくわり", "class", false, false),
                new EntryDef("combat_loadout", "combat", "CROSSBOW", "ITEM", "装備構成", "スキルの構成を変更", "戦闘で使うスキルの組み合わせを変更できます", "そうび こうせい loadout すきる", "loadout", false, false),
                new EntryDef("combat_skillforge", "combat", "ANVIL", "ITEM", "スキル鍛冶", "スキルを鍛えて強化", "スキルを鍛冶して性能を伸ばせます", "すきる かじ きょうか skillforge", "skillforge", false, false),
                new EntryDef("combat_passives", "combat", "ENCHANTED_BOOK", "ITEM", "パッシブ", "常時効果を確認", "戦闘で常に発動するパッシブ効果を確認できます", "ぱっしぶ じょうじ こうか passives", "passives", false, false),
                new EntryDef("runes", "combat", "DIAMOND_SWORD", "ITEM", "攻撃ルーン", "ルーンを装着・確認", "武器に付ける攻撃ルーンの装着状況を確認できます", "るーん ぶき つよさ runes そうちゃく", "runes", false, false),
                new EntryDef("progress", "combat", "EXPERIENCE_BOTTLE", "ITEM", "進捗 XP/SP", "成長度を確認", "レベルや経験値、スキルポイントの進み具合を見られます", "しんちょく けいけん progress すきるぽいんと", "progress", true, false),
                // adventure (7)
                new EntryDef("hunt", "adventure", "WITHER_SKELETON_SKULL", "ITEM", "協力ハント", "みんなで狩りに参加", "協力ハントの参加・開始・投票を行えます", "きょうりょく はんと かり hunt さんか", "hunt", false, false),
                new EntryDef("raid_start", "adventure", "LODESTONE", "ITEM", "レイド開始", "レイドを始める", "仲間を集めてモジュラーレイドを開始します", "れいど かいし raid start たんさく", "raid start", false, false),
                new EntryDef("raid_join", "adventure", "IRON_DOOR", "ITEM", "レイド参加", "進行中のレイドに参加", "いま開催中のレイドに途中から参加できます", "れいど さんか raid join なかま", "raid join", false, false),
                new EntryDef("raid_status", "adventure", "FILLED_MAP", "ITEM", "レイド状況", "レイドの進み具合", "レイドの進行状況とメンバーを確認できます", "れいど じょうきょう raid status しんちょく", "raid status", true, false),
                new EntryDef("rtp", "adventure", "ENDER_PEARL", "ITEM", "ランダムTP", "ランダムな場所へ移動", "安全なランダム地点へテレポートします", "らんだむ てれぽーと rtp いどう", "rtp", false, false),
                new EntryDef("mirror", "adventure", "RECOVERY_COMPASS", "ITEM", "魔法の鏡", "拠点へ戻る", "魔法の鏡で設定した拠点へ戻ります", "かがみ きょてん もどる mirror てれぽーと", "mirror", false, false),
                new EntryDef("difficulty", "adventure", "CLOCK", "ITEM", "稼働日・モブ強化", "稼働日と強化率", "サーバー稼働日・モブの強化率を確認できます", "かどうび きょうか difficulty なんいど", "difficulty", true, false),
                // gear (7)
                new EntryDef("bag", "gear", "BUNDLE", "ITEM", "バッグ", "持ち物バッグを開く", "追加の持ち物バッグを開いて整理できます", "ばっぐ もちもの bag せいり", "bag", false, true),
                new EntryDef("craftlevel", "gear", "SMITHING_TABLE", "ITEM", "作業台レベル", "作業台のレベルを確認", "作業台のレベルと作れるものの進み具合を確認できます", "さぎょうだい れべる craftlevel くらふと", "craftlevel", false, false),
                new EntryDef("deathkeep", "gear", "CHEST_MINECART", "ITEM", "デスキープ", "死亡時のアイテムを守る", "死亡してもアイテムを守るデスキープの設定を確認します", "ですきーぷ しぼう あいてむ deathkeep", "deathkeep", false, false),
                new EntryDef("deathkeep_upgrade", "gear", "NETHERITE_UPGRADE_SMITHING_TEMPLATE", "ITEM", "デスキープ強化", "デスキープを強化", "デスキープの保護範囲をコインで強化します", "ですきーぷ きょうか かいぜん deathkeep", "deathkeep upgrade", false, false),
                new EntryDef("deathcoords", "gear", "MAP", "ITEM", "死亡座標", "最後に死んだ場所を確認", "直近に死亡した座標を確認して向かえます", "しぼう ざひょう deathcoords いち", "deathcoords", false, false),
                new EntryDef("pet", "gear", "BONE", "ITEM", "ペット", "ペットを呼び出す", "連れているペットの状態を確認して呼び出せます", "ぺっと よびだす pet なかま", "pet", false, false),
                new EntryDef("pet_upgrade", "gear", "GOLDEN_CARROT", "ITEM", "ペット強化", "ペットを強化", "ペットの能力をコインで強化できます", "ぺっと きょうか pet upgrade のうりょく", "pet upgrade", false, false),
                // casino (4)
                new EntryDef("gacha", "casino", "ENDER_CHEST", "ITEM", "ガチャ", "チケットでガチャを引く", "ガチャチケットを使って景品を抽選します", "がちゃ ちけっと gacha くじ", "gacha", false, false),
                new EntryDef("blackjack", "casino", "RAW_GOLD", "ITEM", "ブラックジャック", "21を目指して勝負", "ディーラーとブラックジャックで遊べます", "ぶらっくじゃっく かじの blackjack しょうぶ", "blackjack", false, false),
                new EntryDef("coinflip", "casino", "SUNFLOWER", "ITEM", "コイントス", "表裏を当てて勝負", "コインの表裏を予想してコインを賭けられます", "こいんとす うらおもて coinflip かけ", "coinflip", false, false),
                new EntryDef("slot_odds", "casino", "NOTE_BLOCK", "ITEM", "スロット確率", "スロットの出目と確率", "スロットの当選確率と配当を確認できます", "すろっと かくりつ slot odds はいとう", "slot odds", true, false),
                // social (5)
                new EntryDef("jukebox_ui", "social", "JUKEBOX", "ITEM", "ジュークボックス", "音楽ライブラリを開く", "ジュークボックスの曲を選んで再生できます", "じゅーくぼっくす おんがく jukebox きょく", "jukebox ui", false, false),
                new EntryDef("soundboard", "social", "GOAT_HORN", "ITEM", "サウンドボード", "効果音を鳴らす", "登録した効果音を選んで再生できます", "さうんどぼーど こうかおん soundboard さいせい", "soundboard", false, false),
                new EntryDef("matome", "social", "BOOK", "ITEM", "不在まとめ", "離席中の会話を確認", "参加していない間のチャットや出来事をまとめて読めます", "ふざい まとめ ちゃっと matome かいわ", "matome", true, false),
                new EntryDef("coords_gui", "social", "COMPASS", "ITEM", "座標共有", "座標の共有設定", "座標の共有と表示の設定を変更できます", "ざひょう きょうゆう coords ひょうじ", "coords gui", false, false),
                new EntryDef("media_status", "social", "PAINTING", "ITEM", "画像・メディア", "画像送信の状態を確認", "画像アップロードとメディア機能の状態を確認できます", "がぞう めでぃあ media status つうしん", "media status", true, false),
                // settings (3)
                new EntryDef("hud", "settings", "SPYGLASS", "ITEM", "HUD表示", "HUDの表示を設定", "画面上のHUDの表示項目と位置を設定できます", "ひょうじ せってい hud がめん", "hud", false, false),
                new EntryDef("chatsound", "settings", "BELL", "ITEM", "チャット音", "チャット通知音を切替", "チャット着信音のオン・オフと種類を切り替えます", "ちゃっと おん つうち chatsound せってい", "chatsound", true, false),
                new EntryDef("fugu_packs", "settings", "ITEM_FRAME", "ITEM", "リソースパック", "リソースパック状態確認", "�