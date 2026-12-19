package dev.fugu.companion.fabric.client.cooking;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.cooking.CookingLayoutMath;
import dev.fugu.companion.client.cooking.CookingLayoutMath.Layout;
import dev.fugu.companion.client.cooking.CookingLayoutMath.Rect;
import dev.fugu.companion.client.cooking.CookingProtocolCodec;
import dev.fugu.companion.client.cooking.CookingSnapshot;
import dev.fugu.companion.client.ui.McUiPalette;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class CookingUiFabricContractTest {
    private static final List<String> NEW_MIXINS =
            List.of(
                    "CookingGuiItemMixin",
                    "CookingItemDisplayMixin",
                    "CookingItemEntityMixin",
                    "CookingItemFrameMixin",
                    "CookingItemInHandMixin",
                    "CookingItemInHandLayerMixin");

    private static final List<String> EXISTING_MIXINS_SAMPLE =
            List.of(
                    "AbstractContainerScreenAccessor",
                    "AvatarRendererMixin",
                    "ChatScreenMixin",
                    "ItemInHandLayerMixin",
                    "ItemInHandRendererMixin",
                    "MinecraftCombatInputMixin",
                    "PetEmoteWolfModelMixin",
                    "PlayerModelMixin",
                    "SoundEngineMixin",
                    "SoundOptionsScreenMixin");

    @Test
    void channelConstantsMatchCodecExactly() {
        assertEquals("fugu:cooking_s2c", CookingProtocolCodec.S2C_CHANNEL);
        assertEquals("fugu:cooking_c2s", CookingProtocolCodec.C2S_CHANNEL);
        assertEquals(CookingProtocolCodec.S2C_CHANNEL, CookingNetworking.COOKING_S2C_CHANNEL.toString());
        assertEquals(CookingProtocolCodec.C2S_CHANNEL, CookingNetworking.COOKING_C2S_CHANNEL.toString());
        assertEquals(
                CookingProtocolCodec.S2C_CHANNEL,
                CookingNetworking.CookingSnapshotPayload.TYPE.id().toString());
        assertEquals(
                CookingProtocolCodec.C2S_CHANNEL,
                CookingNetworking.CookingActionPayload.TYPE.id().toString());
    }

    @Test
    void mixinsJsonRegistersSixCookingMixinsAndKeepsExisting() throws Exception {
        Path mixinsPath = findMixinsJson();
        String json = Files.readString(mixinsPath, StandardCharsets.UTF_8);
        List<String> clientEntries = extractClientArray(json);

        for (String mixin : NEW_MIXINS) {
            assertTrue(clientEntries.contains(mixin), "missing cooking mixin registration: " + mixin);
            Path source =
                    Path.of("src/client/java/dev/fugu/companion/fabric/client/mixin/" + mixin + ".java");
            if (!Files.exists(source)) {
                source =
                        Path.of(
                                "fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/"
                                        + mixin
                                        + ".java");
            }
            assertTrue(Files.exists(source), "mixin source missing: " + source);
        }
        for (String mixin : EXISTING_MIXINS_SAMPLE) {
            assertTrue(clientEntries.contains(mixin), "existing mixin lost: " + mixin);
        }
        assertTrue(clientEntries.size() >= 36, "expected at least 30 existing + 6 cooking mixins, got " + clientEntries.size());
    }

    @Test
    void splitChunksBoundarySizes() {
        assertEquals(1, CookingNetworking.splitChunks(new byte[1]).size());
        assertEquals(1, CookingNetworking.splitChunks(new byte[1]).get(0).length);

        List<byte[]> exact16k = CookingNetworking.splitChunks(new byte[16_384]);
        assertEquals(1, exact16k.size());
        assertEquals(16_384, exact16k.get(0).length);

        List<byte[]> overByOne = CookingNetworking.splitChunks(new byte[16_385]);
        assertEquals(2, overByOne.size());
        assertEquals(16_384, overByOne.get(0).length);
        assertEquals(1, overByOne.get(1).length);

        List<byte[]> exact64k = CookingNetworking.splitChunks(new byte[65_536]);
        assertEquals(4, exact64k.size());
        for (byte[] chunk : exact64k) {
            assertEquals(16_384, chunk.length);
        }

        assertThrows(IllegalArgumentException.class, () -> CookingNetworking.splitChunks(new byte[65_537]));
        assertThrows(IllegalArgumentException.class, () -> CookingNetworking.splitChunks(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> CookingNetworking.splitChunks(null));
    }

    @Test
    void splitChunksPreservesBytesInOrder() {
        byte[] data = new byte[40_000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        List<byte[]> chunks = CookingNetworking.splitChunks(data);
        assertEquals(3, chunks.size());
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            assertTrue(chunk.length <= 16_384, "chunk exceeds 16384B");
            joined.writeBytes(chunk);
        }
        assertEquals(data.length, joined.toByteArray().length);
        for (int i = 0; i < data.length; i++) {
            assertEquals(data[i], joined.toByteArray()[i], "byte mismatch at " + i);
        }
    }

    @Test
    void pngProblemRejectsOversizedAndNonPng() {
        assertEquals("画像データが空です", FuguCookingScreen.pngProblem(null));
        assertEquals("画像データが空です", FuguCookingScreen.pngProblem(new byte[0]));
        assertEquals("画像が大きすぎます（64KiBまで）", FuguCookingScreen.pngProblem(new byte[65_537]));
        assertEquals("PNG画像ではありません", FuguCookingScreen.pngProblem(new byte[64]));
    }

    @Test
    void layoutGuaranteesContainmentAndZeroOverlapAcrossResolutions() {
        int[][] resolutions = {
            {240, 180},
            {320, 200},
            {360, 220},
            {427, 240},
            {640, 360},
            {854, 480},
            {1920, 1080}
        };
        for (int[] res : resolutions) {
            int w = res[0];
            int h = res[1];
            String tag = w + "x" + h;
            Rect screen = new Rect(0, 0, w, h);
            Layout l = CookingLayoutMath.compute(w, h);

            assertTrue(screen.containsRect(l.panel()), "panel out of screen at " + tag);
            assertTrue(screen.containsRect(l.leftPane()), "leftPane out at " + tag);
            assertTrue(screen.containsRect(l.rightPane()), "rightPane out at " + tag);
            assertTrue(screen.containsRect(l.tabBar()), "tabBar out at " + tag);
            assertFalse(l.leftPane().intersects(l.rightPane()), "panes overlap at " + tag);

            if (w >= 854 && h >= 480) {
                assertEquals(442, l.panel().width(), "target panel width 442 at " + tag);
                assertEquals(256, l.panel().height(), "target panel height 256 at " + tag);
                assertEquals(148, l.leftPane().width(), "target left dock 148 at " + tag);
                assertEquals(290, l.rightPane().width(), "target right tray 290 at " + tag);
            }

            // 6 creative tabs inside tabBar, pairwise disjoint
            for (int i = 0; i < CookingLayoutMath.TAB_COUNT; i++) {
                Rect t = l.tabRect(i);
                assertTrue(l.tabBar().containsRect(t), "tab " + i + " escaped tabBar at " + tag);
                for (int j = i + 1; j < CookingLayoutMath.TAB_COUNT; j++) {
                    assertFalse(t.intersects(l.tabRect(j)), "tabs overlap at " + tag);
                }
            }

            // Left dock: back button / header / stage / inspector contained & disjoint
            List<Rect> leftParts =
                    List.of(l.menuBackBtn(), l.leftHeader(), l.stageRect(), l.inspectorRect());
            for (int i = 0; i < leftParts.size(); i++) {
                assertTrue(l.leftPane().containsRect(leftParts.get(i)), "left part " + i + " escaped at " + tag);
                for (int j = i + 1; j < leftParts.size(); j++) {
                    assertFalse(leftParts.get(i).intersects(leftParts.get(j)), "left parts overlap at " + tag);
                }
            }

            // Right tray stacked regions contained & disjoint
            List<Rect> rightParts =
                    List.of(l.rightHeader(), l.rightContentWell(), l.rightFooter(), l.noticeBar());
            for (int i = 0; i < rightParts.size(); i++) {
                assertTrue(l.rightPane().containsRect(rightParts.get(i)), "right part " + i + " escaped at " + tag);
                for (int j = i + 1; j < rightParts.size(); j++) {
                    assertFalse(rightParts.get(i).intersects(rightParts.get(j)), "right parts overlap at " + tag);
                }
            }

            // 6 category pills inside the pill row
            List<Rect> pills = l.categoryPills();
            assertEquals(CookingLayoutMath.CATEGORY_PILL_COUNT, pills.size());
            for (int i = 0; i < pills.size(); i++) {
                assertTrue(l.filterPillRow().containsRect(pills.get(i)), "pill " + i + " escaped at " + tag);
                for (int j = i + 1; j < pills.size(); j++) {
                    assertFalse(pills.get(i).intersects(pills.get(j)), "pills overlap at " + tag);
                }
            }

            // 5x4 slot grid inside the content well
            List<Rect> grid = l.slotGrid();
            assertEquals(CookingLayoutMath.SLOTS_PER_PAGE, grid.size());
            for (int i = 0; i < grid.size(); i++) {
                assertTrue(l.rightContentWell().containsRect(grid.get(i)), "slot " + i + " escaped well at " + tag);
                for (int j = i + 1; j < grid.size(); j++) {
                    assertFalse(grid.get(i).intersects(grid.get(j)), "slots overlap at " + tag);
                }
            }
        }
    }

    @Test
    void noticeColorsMeetWcagAaOnStonePanel() {
        for (String tone : List.of("info", "ok", "warn", "danger")) {
            int ink = CookingLayoutMath.noticeColorOnLight(tone);
            assertTrue(
                    McUiPalette.contrastRatio(ink, McUiPalette.PANEL_BG) >= 4.5,
                    "notice tone " + tone + " must be WCAG AA on PANEL_BG");
        }
        assertEquals(
                CookingLayoutMath.normalizeTab("studio"), CookingLayoutMath.normalizeTab("STUDIO"));
        assertEquals("classic", CookingLayoutMath.normalizeTab("bogus"));
    }

    @Test
    void narrowResolutionsKeepPanelInsideScreen() {
        int[][] resolutions = {
            {240, 180},
            {360, 220}
        };
        for (int[] res : resolutions) {
            int w = res[0];
            int h = res[1];
            Layout l = CookingLayoutMath.compute(w, h);
            Rect screen = new Rect(0, 0, w, h);
            assertTrue(screen.containsRect(l.panel()), "panel out of screen at " + w + "x" + h);
            assertTrue(
                    screen.containsRect(l.rightContentWell()),
                    "content well out of screen at " + w + "x" + h);
            assertFalse(l.leftPane().intersects(l.rightPane()), "panes overlap at " + w + "x" + h);
        }
    }

    @Test
    void stageChipAndDarkSurfaceTextMeetWcagAa() {
        // Stage chips: white text on the dark chip surfaces (normal + dark hover).
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.DARK_TEXT_PRIMARY, McUiPalette.STAGE_CHIP_BG) >= 4.5,
                "stage chip normal text must be WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(
                                McUiPalette.DARK_TEXT_PRIMARY, McUiPalette.STAGE_CHIP_HOVER_BG)
                        >= 4.5,
                "stage chip hover text must be WCAG AA");
        // Well/tile surfaces with primary ink text.
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.INK_PRIMARY, McUiPalette.WELL_BG) >= 4.5,
                "INK_PRIMARY on WELL_BG must be WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.INK_PRIMARY, McUiPalette.SLOT_TILE_BG) >= 4.5,
                "INK_PRIMARY on SLOT_TILE_BG must be WCAG AA");
        // Disabled-card text.
        assertTrue(
                McUiPalette.contrastRatio(
                                McUiPalette.TEXT_ON_DISABLED, McUiPalette.CARD_BG_DISABLED)
                        >= 4.5,
                "TEXT_ON_DISABLED on CARD_BG_DISABLED must be WCAG AA");
        // Dark-gold accents on the dark stage/chip surface.
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.DARK_GOLD, McUiPalette.MICRO_TAG_BG) >= 4.5,
                "DARK_GOLD on MICRO_TAG_BG must be WCAG AA");
    }

    @Test
    void wellBgTextNeverUsesLowContrastDarkSurfaceTokens() throws Exception {
        // WELL_BG (#8B8B8B) is a mid-tone grey: dark-surface tokens on it fail WCAG AA
        // (DARK_GOLD 1.78:1, DARK_TEXT_PRIMARY 3.04:1), while INK_PRIMARY passes (4.89:1).
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.DARK_GOLD, McUiPalette.WELL_BG) < 4.5,
                "precondition: DARK_GOLD on WELL_BG must stay below AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.DARK_TEXT_PRIMARY, McUiPalette.WELL_BG) < 4.5,
                "precondition: DARK_TEXT_PRIMARY on WELL_BG must stay below AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.INK_PRIMARY, McUiPalette.WELL_BG) >= 4.5,
                "INK_PRIMARY on WELL_BG must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.DARK_GOLD, McUiPalette.MICRO_TAG_BG) >= 4.5,
                "DARK_GOLD remains valid on the dark micro-tag surface");

        Path src =
                Path.of("src/client/java/dev/fugu/companion/fabric/client/cooking/FuguCookingScreen.java");
        if (!Files.exists(src)) {
            src =
                    Path.of(
                            "fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/cooking/FuguCookingScreen.java");
        }
        assertTrue(Files.exists(src), "screen source missing: " + src);
        String code = Files.readString(src, StandardCharsets.UTF_8);
        // drawWrappedLightText-mediated WELL_BG text is only as safe as its definitions:
        // the 7-arg overload must delegate with shadow=false, and the 8-arg overload must
        // forward the caller's color/shadow to g.text without substituting a dark-surface
        // token. Each WELL_BG call site below must then pass McUiPalette.INK_PRIMARY itself.
        int wrappedDef7 = code.indexOf("void drawWrappedLightText(");
        int wrappedDef8 =
                wrappedDef7 < 0 ? -1 : code.indexOf("void drawWrappedLightText(", wrappedDef7 + 1);
        assertTrue(
                wrappedDef7 >= 0 && wrappedDef8 > wrappedDef7,
                "drawWrappedLightText overloads missing from screen source");
        int wrappedBody7Open = code.indexOf('{', wrappedDef7);
        int wrappedBody7Close = matchingClosing(code, wrappedBody7Open, '{', '}');
        int wrappedBody8Open = code.indexOf('{', wrappedDef8);
        int wrappedBody8Close = matchingClosing(code, wrappedBody8Open, '{', '}');
        assertTrue(
                wrappedBody7Close > wrappedBody7Open && wrappedBody8Close > wrappedBody8Open,
                "drawWrappedLightText bodies unbalanced");
        String wrappedBody7 =
                normalizeWhitespace(code.substring(wrappedDef7, wrappedBody7Close + 1));
        String wrappedBody8 =
                normalizeWhitespace(code.substring(wrappedDef8, wrappedBody8Close + 1));
        assertTrue(
                wrappedBody7.contains("drawWrappedLightText(g, text, x, y, w, h, color, false)"),
                "7-arg drawWrappedLightText must delegate with shadow=false");
        assertTrue(
                wrappedBody8.contains("g.text(font, lines.get(i), x, y + i * 10, color, shadow)"),
                "8-arg drawWrappedLightText must forward caller color/shadow to g.text");
        assertFalse(wrappedBody7.contains("DARK_TEXT_PRIMARY"), "low contrast helper: DARK_TEXT_PRIMARY");
        assertFalse(wrappedBody7.contains("DARK_GOLD"), "low contrast helper: DARK_GOLD");
        assertFalse(wrappedBody8.contains("DARK_TEXT_PRIMARY"), "low contrast helper: DARK_TEXT_PRIMARY");
        assertFalse(wrappedBody8.contains("DARK_GOLD"), "low contrast helper: DARK_GOLD");
        // Every WELL_BG-surface text drawn directly in the content well (empty states,
        // proposals, hints, quota and overflow lines) must use INK_PRIMARY, never the
        // dark-surface tokens above.
        List<String> wellBgTextMarkers =
                List.of(
                        "シェフ手帳: 料理を進めるとマイルストーンが解放されます",
                        "まだAI創作料理がありません",
                        "\"提案: \"",
                        "食材を持っていません。釣りや採集で集めてから相談しよう。",
                        "g.text(font, quota, quotaX",
                        "trim(hint, w)",
                        "器具データを読み込み中…",
                        "調味料データを読み込み中…",
                        "大皿はまだ設置されていません",
                        "settings.feasts().size() - shownFeasts",
                        "設置中の調理器具はありません",
                        "settings.stations().size() - shownStations");
        for (String marker : wellBgTextMarkers) {
            int idx = code.indexOf(marker);
            assertTrue(idx >= 0, "WELL_BG text marker missing from screen source: " + marker);
            // Resolve the actual drawing call for this text: the enclosing g.text(...) /
            // drawWrappedLightText(...) when the marker sits inside its argument list, else
            // the next drawing call (text assigned to a variable first, drawn below).
            // Verifying the call segment itself (instead of a fixed character window after
            // the literal) covers drawWrappedLightText call sites passing INK_PRIMARY
            // explicitly and multi-line assignments whose color sits far from the literal.
            int callStart = drawingCallStart(code, idx);
            assertTrue(callStart >= 0, "no drawing call found for WELL_BG text: " + marker);
            int openParen = code.indexOf('(', callStart);
            int closeParen = matchingClosing(code, openParen, '(', ')');
            assertTrue(
                    closeParen > openParen, "unbalanced drawing call for WELL_BG text: " + marker);
            String call = normalizeWhitespace(code.substring(callStart, closeParen + 1));
            assertTrue(
                    call.contains("McUiPalette.INK_PRIMARY"),
                    "must use INK_PRIMARY on WELL_BG: " + marker + " -> " + call);
            assertFalse(
                    call.contains("DARK_TEXT_PRIMARY"), "low contrast on WELL_BG: " + marker);
            assertFalse(call.contains("DARK_GOLD"), "low contrast on WELL_BG: " + marker);
            assertTrue(
                    call.endsWith(", false)"),
                    "WELL_BG text must use shadow=false: " + marker + " -> " + call);
        }
    }

    @Test
    void uploadNameTruncationKeepsSurrogatePairsIntact() {
        String emoji = "\uD83D\uDE00";
        // A surrogate pair straddling the 128-char cut must drop the lone high surrogate.
        String straddling = "a".repeat(127) + emoji;
        assertEquals(129, straddling.length());
        assertEquals("a".repeat(127), CookingNetworking.truncateUploadName(straddling));
        // A pair ending exactly at 128 chars is kept whole.
        String exactFit = "a".repeat(126) + emoji;
        assertEquals(128, exactFit.length());
        assertEquals(exactFit, CookingNetworking.truncateUploadName(exactFit));
        // Plain long names still truncate to exactly 128 chars.
        assertEquals(128, CookingNetworking.truncateUploadName("b".repeat(200)).length());
    }

    @Test
    void iconIdsNeverCollideForSanitizeEqualKeys() {
        String colon = CookingVisualGpuCache.iconIdFor("ai:foo").toString();
        String underscore = CookingVisualGpuCache.iconIdFor("ai_foo").toString();
        assertNotEquals(colon, underscore, "ai:foo and ai_foo must not share a texture id");
        assertNotEquals(
                CookingVisualGpuCache.iconIdFor("AI:FOO"),
                CookingVisualGpuCache.iconIdFor("ai:foo"),
                "case variants must not share a texture id");
        assertNotEquals(
                CookingVisualGpuCache.iconIdFor("ai:foo-bar"),
                CookingVisualGpuCache.iconIdFor("ai:foo_bar"),
                "separator variants must not share a texture id");
        // Deterministic and always carrying the SHA-256 hex suffix.
        assertEquals(colon, CookingVisualGpuCache.iconIdFor("ai:foo").toString());
        assertTrue(
                colon.matches("fugu:cooking/icon/[a-z0-9_/-]+_[0-9a-f]{16}"),
                "icon id must end with _<sha256_16>: " + colon);
    }

    @Test
    void categoryPillShortLabelsAreContracted() {
        assertArrayEquals(
                new String[] {"すべて", "和食", "肉・麺", "探索飯", "甘味", "大皿"},
                CookingLayoutMath.PILL_LABELS);
    }

    @Test
    void visualGpuCacheContract() {
        assertEquals(256, CookingVisualGpuCache.MAX_ENTRIES);
        assertEquals(128, CookingVisualGpuCache.PREVIEW_SIZE);

        String iconA = CookingVisualGpuCache.iconIdFor("ai:AB/CD ef").toString();
        String iconB = CookingVisualGpuCache.iconIdFor("ai:AB/CD ef").toString();
        assertEquals(iconA, iconB, "icon ids must be deterministic");
        assertTrue(iconA.startsWith("fugu:cooking/icon/"), iconA);
        assertFalse(
                iconA.substring(iconA.indexOf(':') + 1).contains(":"),
                "sanitized icon id path must not contain ':'");
        // Single shared preview-stage / white-pixel textures (released via clear/reload).
        assertEquals(
                "fugu:cooking/preview_stage", CookingVisualGpuCache.PREVIEW_TEXTURE_ID.toString());
        assertEquals("fugu:cooking/white_pixel", CookingVisualGpuCache.WHITE_TEXTURE_ID.toString());

        CookingVisualGpuCache cache = CookingVisualGpuCache.get();
        assertTrue(cache.resolve3dMesh("___missing___") == null);
        assertTrue(cache.resolve2dTexture("___missing___") == null);
        assertTrue(cache.iconSize("___missing___") == null);
        assertFalse(cache.hasVisual("___missing___"));
        assertTrue(cache.getPreviewTexture("___missing___", 0f, 0f) == null);
    }

    @Test
    void formatMoneyUsesCurrencyScale() {
        assertEquals("¥1,234.56", FuguCookingScreen.formatMoney(123_456L, 2));
        assertEquals("¥1", FuguCookingScreen.formatMoney(100L, 2));
        assertEquals("¥0", FuguCookingScreen.formatMoney(0L, 2));
        assertEquals("¥15", FuguCookingScreen.formatMoney(150L, 1));
        assertEquals("¥15.5", FuguCookingScreen.formatMoney(155L, 1));
        assertEquals("¥42", FuguCookingScreen.formatMoney(42L, 0));
    }

    @Test
    void studioFreeRerollBypassesExhaustedDailyQuotaButNotCooldown() {
        // (a) Daily quota exhausted, but the first free reroll of an existing visual is unused:
        // generation stays available (server rule), with no block reason and the free-reroll label.
        CookingSnapshot.Studio freeReroll = studioForFreeRerollContract("ai_test", 0, 0, true);
        assertTrue(FuguCookingScreen.studioUsesFreeReroll(freeReroll), "(a) must use free reroll");
        assertTrue(FuguCookingScreen.studioCanGenerateAi(freeReroll), "(a) must be generatable");
        assertEquals("", FuguCookingScreen.studioGenerateAiBlockReason(freeReroll), "(a) block reason");
        assertEquals("無料リロール", FuguCookingScreen.studioGenerateAiLabel(freeReroll), "(a) label");

        // (b) Daily quota exhausted and the free reroll already consumed: blocked at the quota.
        CookingSnapshot.Studio consumed = studioForFreeRerollContract("ai_test", 0, 0, false);
        assertFalse(FuguCookingScreen.studioUsesFreeReroll(consumed), "(b) must not use free reroll");
        assertFalse(FuguCookingScreen.studioCanGenerateAi(consumed), "(b) must be blocked");
        assertTrue(
                FuguCookingScreen.studioGenerateAiBlockReason(consumed)
                        .contains("本日の生成回数の上限に達しました"),
                "(b) block reason must cite the daily quota");
        assertEquals("AI再生成", FuguCookingScreen.studioGenerateAiLabel(consumed), "(b) label");

        // (c) Daily quota exhausted and no visual yet: a first generation is never a free reroll.
        CookingSnapshot.Studio firstGeneration = studioForFreeRerollContract("", 0, 0, true);
        assertFalse(
                FuguCookingScreen.studioUsesFreeReroll(firstGeneration),
                "(c) first generation must not count as free reroll");
        assertFalse(FuguCookingScreen.studioCanGenerateAi(firstGeneration), "(c) must be blocked");
        assertTrue(
                FuguCookingScreen.studioGenerateAiBlockReason(firstGeneration)
                        .contains("本日の生成回数の上限に達しました"),
                "(c) block reason must cite the daily quota");
        assertEquals("AI生成", FuguCookingScreen.studioGenerateAiLabel(firstGeneration), "(c) label");

        // (d) Free reroll unused but cooldown still running: blocked by the cooldown.
        CookingSnapshot.Studio coolingDown = studioForFreeRerollContract("ai_test", 0, 12, true);
        assertTrue(FuguCookingScreen.studioUsesFreeReroll(coolingDown), "(d) must use free reroll");
        assertFalse(FuguCookingScreen.studioCanGenerateAi(coolingDown), "(d) must be blocked");
        assertTrue(
                FuguCookingScreen.studioGenerateAiBlockReason(coolingDown).contains("12秒"),
                "(d) block reason must cite the remaining cooldown seconds");
    }

    private static CookingSnapshot.Studio studioForFreeRerollContract(
            String targetVisualKey,
            int visualRemainingToday,
            int visualCooldownSec,
            boolean freeRerollAvailable) {
        return new CookingSnapshot.Studio(
                targetVisualKey,
                "combo_hash_test",
                "テスト料理",
                "ai",
                true,
                "plate",
                "",
                "",
                "",
                true,
                visualRemainingToday,
                10,
                visualCooldownSec,
                freeRerollAvailable,
                false,
                List.of(),
                30);
    }

    @Test
    void screenSourceUsesPlanCNonNeonContractAndPublicTestApis() throws Exception {
        Path src =
                Path.of("src/client/java/dev/fugu/companion/fabric/client/cooking/FuguCookingScreen.java");
        if (!Files.exists(src)) {
            src =
                    Path.of(
                            "fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/cooking/FuguCookingScreen.java");
        }
        assertTrue(Files.exists(src), "screen source missing: " + src);
        String code = Files.readString(src, StandardCharsets.UTF_8);
        assertFalse(code.contains("0xFF0B101B"), "Must not use dark-navy neon bg");
        assertFalse(code.contains("0xFF0F172A"), "Must not use slate neon bg");
        assertFalse(code.contains("B-240"), "Internal batch ID must not leak to player UI");
        assertFalse(code.contains("B-184"), "Internal batch ID must not leak to player UI");
        assertTrue(code.contains("FovClientSettings.reduceMotion()"), "Must obey reduceMotion for auto-rotate");
        assertTrue(code.contains("public void onVisualCacheChanged()"));
        assertTrue(code.contains("public void setPreviewAnglesForTest(float yawDeg, float pitchDeg)"));
        assertTrue(code.contains("public String activeTab()"));
        assertTrue(code.contains("public void selectTabForTest(String tab)"));
        assertTrue(code.contains("DishVoxelSpec.ofVessel("), "Stage must fall back to vessel 3D preview");
        assertTrue(code.contains("CookingNetworking.uploadPngBytes("), "Studio PNG upload must go through networking");
        assertTrue(code.contains("CookingLayoutMath.compute(width, height)"));
        assertFalse(
                code.contains("classicPage * CookingLayoutMath.SLOTS_PER_PAGE"),
                "classic dex must not re-slice the server page");
        assertFalse(
                code.contains("aiPage * CookingLayoutMath.SLOTS_PER_PAGE"),
                "ai dex must not re-slice the server page");
        assertFalse(code.contains("0xFF333338"), "hardcoded unknown-tile color must use a palette token");
        assertFalse(code.contains("🐟"), "fish emoji must not reach the MC font");
        assertTrue(code.contains("deleteConfirmKey"), "delete confirm must be keyed to the target art");
        assertTrue(
                code.contains("CookingLayoutMath.PILL_LABELS"), "category pills must use short labels");
        assertTrue(
                code.contains("CookingLayoutMath.categoryFullLabel("),
                "tooltips must use full category names");
        assertTrue(code.contains("transitioningOutAtMs"), "transition timeout must be tracked");
    }

    @Test
    void lineStartKinsokuNeverStrandsPunctuationAtLineHead() {
        for (char forbidden : new char[] {'。', '、', '）', '」', '』', '！', '？', '・'}) {
            assertTrue(
                    FuguCookingScreen.isLineStartForbidden(forbidden),
                    "must forbid line-start: " + forbidden);
        }
        assertFalse(FuguCookingScreen.isLineStartForbidden('あ'));
        assertFalse(FuguCookingScreen.isLineStartForbidden('か'));

        // The previous line's last character moves down in front of the punctuation.
        assertEquals(
                List.of("あいうえ", "お。かきくけこ"),
                FuguCookingScreen.applyLineStartKinsoku(List.of("あいうえお", "。かきくけこ")));
        for (char forbidden : new char[] {'。', '、', '）', '」', '』', '！', '？', '・'}) {
            List<String> fixed =
                    FuguCookingScreen.applyLineStartKinsoku(List.of("あいう", forbidden + "かき"));
            assertEquals(List.of("あい", "う" + forbidden + "かき"), fixed, "kinsoku for " + forbidden);
            assertFalse(
                    FuguCookingScreen.isLineStartForbidden(fixed.get(1).codePointAt(0)),
                    "second line must not start with forbidden char: " + forbidden);
        }

        // A one-character previous line merges instead of becoming empty.
        assertEquals(
                List.of("あ。かき"),
                FuguCookingScreen.applyLineStartKinsoku(List.of("あ", "。かき")));
        // Ordinary lines are untouched.
        assertEquals(
                List.of("あいうえお", "かきくけこ"),
                FuguCookingScreen.applyLineStartKinsoku(List.of("あいうえお", "かきくけこ")));

        // The long-vowel mark and small kana must never begin a line either, so a
        // wrapped word such as レンガ石窯オーブン never strands "ーブン" at a line head.
        assertTrue(FuguCookingScreen.isLineStartForbidden('ー'));
        for (char forbidden :
                new char[] {
                    'ー',
                    'ァ',
                    'ィ',
                    'ゥ',
                    'ェ',
                    'ォ',
                    'ッ',
                    'ャ',
                    'ュ',
                    'ョ',
                    'ぁ',
                    'ぃ',
                    'ぅ',
                    'ぇ',
                    'ぉ',
                    'っ',
                    'ゃ',
                    'ゅ',
                    'ょ'
                }) {
            assertTrue(
                    FuguCookingScreen.isLineStartForbidden(forbidden),
                    "must forbid line-start: " + forbidden);
            List<String> fixed =
                    FuguCookingScreen.applyLineStartKinsoku(List.of("あいう", forbidden + "かき"));
            assertEquals(List.of("あい", "う" + forbidden + "かき"), fixed, "kinsoku for " + forbidden);
        }
        assertEquals(
                List.of("レンガ石窯", "オーブン"),
                FuguCookingScreen.applyLineStartKinsoku(List.of("レンガ石窯オ", "ーブン")));

        // A star run split across lines is reunited on the next line, never torn in two.
        assertEquals(
                List.of("品質 ", "★★★ 確定"),
                FuguCookingScreen.applyLineStartKinsoku(List.of("品質 ★★", "★ 確定")));
        // An all-star previous line merges instead of becoming empty.
        assertEquals(
                List.of("★★ 確定"),
                FuguCookingScreen.applyLineStartKinsoku(List.of("★", "★ 確定")));
    }

    @Test
    void firstPersonHandTransformContract() throws Exception {
        String code =
                Files.readString(
                        cookingClientSource("DishWorldMeshRenderer.java"), StandardCharsets.UTF_8);
        // Vanilla already applied translate(+/-0.56, -0.52, -0.72): the dish sits deeper
        // and at natural hand scale in the lower corner (the previous larger, closer
        // transform covered the HUD and nearby world objects), tilted toward the
        // camera and twisted inward.
        assertTrue(code.contains("ItemDisplayContext.FIRST_PERSON_LEFT_HAND"));
        assertTrue(code.contains("poseStack.translate(-0.08f * sign, 0.06f, -0.16f)"));
        assertTrue(code.contains("Axis.XP.rotationDegrees(24f)"));
        assertTrue(code.contains("Axis.YP.rotationDegrees(-22f * sign)"));
        assertTrue(code.contains("poseStack.scale(0.30f, 0.30f, 0.30f)"));
        assertFalse(
                code.contains("poseStack.translate(-0.12f * sign, 0.22f, -0.06f)"),
                "old oversized hand offset must be gone");
        assertFalse(code.contains("Axis.XP.rotationDegrees(26f)"), "old hand tilt must be gone");
        assertFalse(
                code.contains("Axis.YP.rotationDegrees(-24f * sign)"), "old hand twist must be gone");
        assertFalse(code.contains("poseStack.scale(0.58f, 0.58f, 0.58f)"), "old hand scale must be gone");
        assertFalse(code.contains("poseStack.translate(0f, -0.30f, 0f)"), "old sinking offset must be gone");
        assertFalse(code.contains("rotationDegrees(-18f)"), "old away-tilt must be gone");
    }

    @Test
    void stageChipsKeepShortLabelsAndFitStageWidth() {
        assertEquals("自動:ON", FuguCookingScreen.stageAutoRotateLabel(true));
        assertEquals("自動:OFF", FuguCookingScreen.stageAutoRotateLabel(false));
        assertEquals("戻す", FuguCookingScreen.stageResetLabel());
        for (int stageW : new int[] {56, 84, 125, 136, 200}) {
            int[] widths = FuguCookingScreen.stageChipWidths(stageW);
            assertEquals(2, widths.length);
            assertEquals(stageW - 9, widths[0] + widths[1], "chips must fill stage width " + stageW);
            assertTrue(widths[0] >= 28, "auto chip too narrow at stage " + stageW);
            assertTrue(widths[1] >= 16, "reset chip too narrow at stage " + stageW);
            assertTrue(widths[0] > widths[1], "auto chip keeps the larger share at stage " + stageW);
        }
    }

    @Test
    void vesselPillsUseFourByTwoGrid() {
        Rect area = new Rect(0, 0, 260, 30);
        List<Rect> pills = FuguCookingScreen.vesselPillRects(area);
        assertEquals(8, pills.size());
        for (Rect pill : pills) {
            assertTrue(area.containsRect(pill), "vessel pill escaped its area: " + pill);
        }
        for (int i = 0; i < pills.size(); i++) {
            for (int j = i + 1; j < pills.size(); j++) {
                assertFalse(pills.get(i).intersects(pills.get(j)), "vessel pills overlap");
            }
        }
        // Two rows of 14px (2 rows x 14 + 2px gap = 30).
        assertEquals(14, pills.get(0).height());
        assertEquals(14, pills.get(4).height());
        assertTrue(pills.get(4).y() > pills.get(0).y(), "second vessel row must be below the first");
        assertEquals(pills.get(0).y(), pills.get(1).y());
        assertTrue(pills.get(1).x() > pills.get(0).x());
    }

    @Test
    void shopUtensilCardsUseThreePlusTwoLayout() {
        Rect area = new Rect(0, 0, 253, 76);
        List<Rect> cards = FuguCookingScreen.shopUtensilCardRects(area, 5);
        assertEquals(5, cards.size());
        for (Rect card : cards) {
            assertTrue(area.containsRect(card), "utensil card escaped its area: " + card);
        }
        for (int i = 0; i < cards.size(); i++) {
            for (int j = i + 1; j < cards.size(); j++) {
                assertFalse(cards.get(i).intersects(cards.get(j)), "utensil cards overlap");
            }
        }
        // First row: three cards on one baseline; second row: two wider cards below.
        assertEquals(cards.get(0).y(), cards.get(1).y());
        assertEquals(cards.get(0).y(), cards.get(2).y());
        assertTrue(cards.get(3).y() > cards.get(0).y(), "second utensil row must be below the first");
        assertTrue(
                cards.get(3).width() > cards.get(0).width(),
                "second-row cards must be wider than first-row cards");
        assertEquals(3, FuguCookingScreen.shopUtensilCardRects(area, 3).size());
        assertTrue(FuguCookingScreen.shopUtensilCardRects(area, 0).isEmpty());
    }

    @Test
    void b262ShopSubViewsGuidePagingAndSeedGeometry() {
        // Existing 6 bottom tabs stay; shop sub-views are local labels only.
        assertEquals(6, CookingLayoutMath.TAB_COUNT);
        assertEquals(3, FuguCookingScreen.SHOP_SUBVIEW_LABELS.length);
        assertEquals(3, FuguCookingScreen.SHOP_SUBVIEW_IDS.length);
        assertEquals("調味料・器具", FuguCookingScreen.SHOP_SUBVIEW_LABELS[0]);
        assertEquals("種・デイリー", FuguCookingScreen.SHOP_SUBVIEW_LABELS[1]);
        assertEquals("食材ガイド", FuguCookingScreen.SHOP_SUBVIEW_LABELS[2]);
        assertEquals("seasoning_utensils", FuguCookingScreen.SHOP_SUBVIEW_IDS[0]);
        assertEquals("seed_daily", FuguCookingScreen.SHOP_SUBVIEW_IDS[1]);
        assertEquals("guide", FuguCookingScreen.SHOP_SUBVIEW_IDS[2]);

        assertEquals(4, FuguCookingScreen.GUIDE_PAGE_SIZE);
        assertEquals(1, FuguCookingScreen.guideTotalPages(0));
        assertEquals(1, FuguCookingScreen.guideTotalPages(4));
        assertEquals(2, FuguCookingScreen.guideTotalPages(5));
        assertEquals(12, FuguCookingScreen.guideTotalPages(48));
        // Dynamic sizing by well geometry: 442x256 -> 4/page, 360x226 -> 3/page, 240x180 -> 2/page.
        assertEquals(4, FuguCookingScreen.guidePageSize(129, 244));
        assertEquals(3, FuguCookingScreen.guidePageSize(108, 190));
        assertEquals(2, FuguCookingScreen.guidePageSize(62, 91));
        assertEquals(16, FuguCookingScreen.guideTotalPages(48, 3));
        assertEquals(24, FuguCookingScreen.guideTotalPages(48, 2));
        List<CookingSnapshot.GuideEntry> entries = new ArrayList<>();
        for (int i = 0; i < 48; i++) {
            entries.add(
                    new CookingSnapshot.GuideEntry(
                            i < 12 ? "crop" : "ingredient",
                            "id" + i,
                            "食材" + i,
                            "入手先" + i,
                            "model" + i,
                            i < 12 ? "WHEAT_SEEDS" : "PAPER"));
        }
        assertEquals(4, FuguCookingScreen.guidePageEntries(entries, 0).size());
        assertEquals("id0", FuguCookingScreen.guidePageEntries(entries, 0).get(0).id());
        assertEquals("id3", FuguCookingScreen.guidePageEntries(entries, 0).get(3).id());
        assertEquals("id44", FuguCookingScreen.guidePageEntries(entries, 11).get(0).id());
        assertEquals(4, FuguCookingScreen.guidePageEntries(entries, 11).size());
        assertEquals("id44", FuguCookingScreen.guidePageEntries(entries, 99).get(0).id());
        assertEquals("id0", FuguCookingScreen.guidePageEntries(entries, -3).get(0).id());
        assertEquals("id45", FuguCookingScreen.guidePageEntries(entries, 15, 3).get(0).id());
        assertEquals(3, FuguCookingScreen.guidePageEntries(entries, 15, 3).size());
        assertTrue(FuguCookingScreen.guidePageEntries(List.of(), 0).isEmpty());
        assertTrue(FuguCookingScreen.guidePageEntries(null, 0).isEmpty());
        assertEquals(11, FuguCookingScreen.clampGuidePage(99, 48));
        assertEquals(15, FuguCookingScreen.clampGuidePage(99, 48, 3));
        assertEquals(0, FuguCookingScreen.clampGuidePage(-1, 48));

        // 12 seed cards in a 3-column grid stay inside their area without overlap.
        Rect seedArea = new Rect(0, 0, 260, 120);
        List<Rect> cards = FuguCookingScreen.shopSeedCardRects(seedArea, 12, 3);
        assertEquals(12, cards.size());
        for (Rect card : cards) {
            assertTrue(seedArea.containsRect(card), "seed card escaped its area: " + card);
        }
        for (int i = 0; i < cards.size(); i++) {
            for (int j = i + 1; j < cards.size(); j++) {
                assertFalse(cards.get(i).intersects(cards.get(j)), "seed cards overlap");
            }
        }
        assertTrue(cards.get(3).y() > cards.get(0).y(), "second seed row must be below the first");
        assertTrue(FuguCookingScreen.shopSeedCardRects(seedArea, 0, 3).isEmpty());
    }

    /** JP 9px / ASCII 6px estimate (same convention as CookingLayoutMath tab weights). */
    private static int estimatedTextWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            w += cp < 0x80 ? 6 : 9;
            i += Character.charCount(cp);
        }
        return w;
    }

    @Test
    void b262GuideUtensilAndInspectorFitRealWellSizes() {
        CookingSnapshot.GuideEntry longestSeed =
                new CookingSnapshot.GuideEntry(
                        "crop",
                        "sweet_potato",
                        "さつまいもの種",
                        "入手: 雑草 (8%) / 成熟バニラ作物 (15%)、マロンの種ショップ 100C（解放後）",
                        "seed_sweet_potato",
                        "WHEAT_SEEDS");
        String display = FuguCookingScreen.guideDisplayText(longestSeed);
        assertEquals(
                "さつまいもの種 — 雑草 (8%) / 成熟バニラ作物 (15%)、マロンの種ショップ 100C（解放後）",
                display);
        assertTrue(display.contains("解放後）"), "guide display must keep the source tail");
        assertFalse(display.contains("入手: "), "guide display must strip the source prefix");
        int displayWidth = estimatedTextWidth(display);
        assertEquals(414, displayWidth);

        // Inspector fixtures: two ingredients with server-style prefixed sources.
        CookingSnapshot.ClassicItem classic =
                new CookingSnapshot.ClassicItem(
                        "d1", "料理", "", "", "", "", "", true, 0, 0,
                        List.of("ご飯", "焼きタラ"), "", "",
                        List.of("入手: 釣りで入手", "入手: 海で採取"));
        List<String> sourceLines = FuguCookingScreen.ingredientSourceLines(classic);
        assertEquals(List.of("入手先: ご飯=釣りで入手", "焼きタラ=海で採取"), sourceLines);

        for (int[] res : new int[][] {{442, 256}, {360, 226}, {240, 180}}) {
            int sw = res[0];
            int sh = res[1];
            String tag = sw + "x" + sh;
            Layout layout = CookingLayoutMath.compute(sw, sh);
            Rect cw = layout.rightContentWell();
            int contentTop = cw.y() + 4 + FuguCookingScreen.SHOP_SUBTAB_HEIGHT + FuguCookingScreen.SHOP_SUBTAB_GAP;

            // --- Guide: rows + pager stay inside the well; at least two text lines per row.
            int rowsArea = FuguCookingScreen.guideRowsAreaHeight(cw, contentTop);
            int textAvailW = Math.max(12, (cw.width() - 10) - 19);
            int pageSize = FuguCookingScreen.guidePageSize(rowsArea, textAvailW);
            int rowH =
                    Math.min(
                            38,
                            Math.max(
                                    10,
                                    (rowsArea - FuguCookingScreen.GUIDE_ROW_GAP * (pageSize - 1))
                                            / pageSize));
            int rowsBottom = contentTop + rowsArea;
            int lastRowBottom =
                    contentTop + pageSize * rowH + FuguCookingScreen.GUIDE_ROW_GAP * (pageSize - 1);
            assertTrue(lastRowBottom <= rowsBottom, "guide rows overflow at " + tag);
            int pagerY = rowsBottom + FuguCookingScreen.GUIDE_ROW_GAP;
            assertTrue(
                    pagerY + FuguCookingScreen.GUIDE_PAGER_HEIGHT <= cw.bottom() - 4,
                    "guide pager overflows the well at " + tag);
            assertTrue(
                    FuguCookingScreen.guideTextMaxLines(rowH) >= 2,
                    "guide row must fit two text lines at " + tag + " rowH=" + rowH);
            if (sw == 442) {
                assertEquals(129, rowsArea, tag);
                assertEquals(4, pageSize, tag);
                assertEquals(30, rowH, tag);
                assertTrue(
                        displayWidth <= 2 * textAvailW,
                        "longest seed text must fit two lines at 442 (est "
                                + displayWidth
                                + "px vs "
                                + (2 * textAvailW)
                                + "px)");
            } else if (sw == 360) {
                assertEquals(108, rowsArea, tag);
                assertEquals(3, pageSize, tag);
                assertEquals(34, rowH, tag);
                assertTrue(
                        displayWidth
                                <= FuguCookingScreen.guideTextMaxLines(rowH) * textAvailW,
                        "longest seed text must fit the shown lines at 360 (est "
                                + displayWidth
                                + "px vs "
                                + (FuguCookingScreen.guideTextMaxLines(rowH) * textAvailW)
                                + "px)");
            } else {
                assertEquals(2, pageSize, tag);
                assertTrue(
                        FuguCookingScreen.guideTextMaxLines(rowH) >= 2,
                        "guide rows keep two lines even at 240x180");
            }

            // --- Utensils: two >=30px rows at 442/360 (locked hint capped to 1 line on short wells).
            for (boolean locked : new boolean[] {false, true}) {
                int hintLines = locked ? (cw.height() < 160 ? 1 : 2) : 0;
                int yAfterHint = contentTop + hintLines * 12;
                int budget = Math.max(20, cw.bottom() - 4 - yAfterHint - 27);
                int[] heights = FuguCookingScreen.shopSectionHeights(budget);
                int utensilH = heights[0];
                int seasoningH = heights[1];
                int sectionTop = yAfterHint + 11;
                assertTrue(sectionTop + utensilH + 5 <= cw.bottom() - 4, "utensils overflow at " + tag);
                assertTrue(
                        sectionTop + utensilH + 5 + 11 + seasoningH <= cw.bottom() - 4,
                        "shop sections overflow the well at " + tag);
                List<Rect> cards =
                        FuguCookingScreen.shopUtensilCardRects(
                                new Rect(cw.x() + 5, sectionTop, cw.width() - 10, utensilH), 5);
                assertEquals(5, cards.size(), tag);
                for (Rect card : cards) {
                    assertTrue(cw.containsRect(card), "utensil card escaped the well at " + tag);
                }
                for (int i = 0; i < cards.size(); i++) {
                    for (int j = i + 1; j < cards.size(); j++) {
                        assertFalse(cards.get(i).intersects(cards.get(j)), "utensil cards overlap at " + tag);
                    }
                }
                if (sw >= 360) {
                    assertTrue(utensilH >= 64, "utensil section needs 64px at " + tag + " locked=" + locked);
                    for (Rect card : cards) {
                        assertTrue(card.height() >= 30, "utensil card too short at " + tag + ": " + card);
                    }
                }
                // At 240x180 the budget cannot afford two 30px utensil rows plus seasonings;
                // containment above is the contract there (names remain in tooltips).
            }

            // --- Inspector: source lines land within the visible 10px rows at 442 and 360.
            Rect ir = layout.inspectorRect();
            int inspectorW = Math.max(24, ir.width() - 10);
            int visibleRows = 0;
            for (int i = 0; ; i++) {
                int rowY = ir.y() + 4 + i * 10;
                if (rowY + 8 > ir.bottom() - 3) {
                    break;
                }
                visibleRows++;
            }
            // Rows: name, sub, station, ingredients, source A, source B, buff[, balance].
            if (sw == 442) {
                assertEquals(8, visibleRows, tag);
                assertEquals(86, ir.height(), tag);
                assertTrue(estimatedTextWidth(sourceLines.get(0)) <= inspectorW, tag);
                assertTrue(estimatedTextWidth(sourceLines.get(1)) <= inspectorW, tag);
            } else if (sw == 360) {
                assertEquals(7, visibleRows, tag);
                assertEquals(82, ir.height(), tag);
                // First source line wraps at this width, but its head (ingredient + source
                // start) reads within one line; the second source line fits whole.
                assertTrue(
                        estimatedTextWidth("入手先: ご飯=釣り") <= inspectorW,
                        "first source line head must read at " + tag);
                assertTrue(estimatedTextWidth(sourceLines.get(1)) <= inspectorW, tag);
            }
            if (sw >= 360) {
                // name, sub, station, ingredients, source A, source B all visible.
                assertTrue(visibleRows >= 6, "source lines must be visible at " + tag);
            } else {
                // 240x180: name, sub, station, ingredients, source A visible (B in tooltip).
                assertEquals(5, visibleRows, tag);
            }
        }
        assertEquals(
                "入手先: ご飯=釣りで入手 他1件", FuguCookingScreen.ingredientSourcesSummary(classic));
        assertEquals("釣りで入手", FuguCookingScreen.stripSourcePrefix("  入手: 釣りで入手  "));
        assertEquals("釣りで入手", FuguCookingScreen.stripSourcePrefix("入手: 釣りで入手"));
        assertEquals("釣りで入手", FuguCookingScreen.stripSourcePrefix("入手：釣りで入手"));
        assertEquals("そのまま", FuguCookingScreen.stripSourcePrefix("そのまま"));
    }

    @Test
    void b262LockedSeedRawJsonDecodesAsLockedNonEquipment() {
        // Server contract for a trader-locked seed row (require-food-trader-unlock enabled).
        String json =
                "{\"kind\":\"SNAPSHOT\",\"open\":true,\"generation\":5,\"tab\":\"shop\","
                        + "\"shop\":{\"foodTraderUnlocked\":false,\"foodTraderHint\":\"マロンと話してください\","
                        + "\"items\":[{\"sku\":\"seed:rice\",\"kind\":\"seed\",\"name\":\"稲の種\","
                        + "\"description\":\"雑草 (8%) / 成熟バニラ作物 (15%)\","
                        + "\"priceCoins\":100,\"priceMinor\":10000,\"materialId\":\"WHEAT_SEEDS\","
                        + "\"modelId\":\"seed_rice\",\"lockedByTrader\":true,\"ownedPlacedCount\":0,"
                        + "\"maxPlacedCount\":0,\"equipment\":false,\"itemKey\":\"\",\"unlocked\":false,"
                        + "\"quoteId\":\"\",\"expectedPriceMinor\":10000,\"catalogGeneration\":0,"
                        + "\"providerRegEpoch\":0,\"viewEpoch\":0,"
                        + "\"traderLocationHint\":\"初期スポーンのマロンに話しかけると解放\",\"lockedReason\":\"\"}]}}";
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(CookingProtocolCodec.HEADER_BYTES + utf8.length);
        buf.putInt(CookingProtocolCodec.MAGIC_S2C);
        buf.putInt(CookingProtocolCodec.VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        CookingSnapshot decoded = CookingProtocolCodec.decodeSnapshotS2C(buf.array());
        assertEquals(1, decoded.shop().seedItems().size());
        CookingSnapshot.ShopItem seed = decoded.shop().seedItems().get(0);
        assertEquals("seed:rice", seed.sku());
        assertEquals("seed", seed.kind());
        assertTrue(seed.lockedByTrader());
        assertFalse(seed.unlocked());
        assertFalse(seed.equipment());
        assertEquals(100L, seed.priceCoins());
        assertTrue(FuguCookingScreen.seedItemLocked(seed), "locked seed must render as locked");
        // And the gate-open counterpart stays purchasable-looking.
        CookingSnapshot.ShopItem open =
                new CookingSnapshot.ShopItem(
                        seed.sku(), seed.kind(), seed.name(), seed.description(), seed.priceCoins(),
                        seed.priceMinor(), seed.materialId(), seed.modelId(), false, 0, 0, false, "",
                        true, "", seed.priceMinor(), 0L, 0L, 0L, "", "");
        assertFalse(FuguCookingScreen.seedItemLocked(open));
    }

    @Test
    void b262DailyFeedbackRewardAndSeedLockHelpers() {
        CookingSnapshot.DailyRequest deliverable =
                new CookingSnapshot.DailyRequest(
                        "2026-12-19", "truffle", "トリュフ", 3, 3, false, 250L, 1,
                        "森の奥で採取", "ing_truffle", "");
        assertEquals(null, FuguCookingScreen.dailyRequestFeedback(deliverable));
        assertEquals("報酬 ¥250＋おまかせ種1個", FuguCookingScreen.dailyRewardText(deliverable));

        CookingSnapshot.DailyRequest shortByTwo =
                new CookingSnapshot.DailyRequest(
                        "2026-12-19", "truffle", "トリュフ", 3, 1, false, 250L, 1, "", "ing_truffle", "");
        assertTrue(
                FuguCookingScreen.dailyRequestFeedback(shortByTwo).contains("あと2個必要です"),
                FuguCookingScreen.dailyRequestFeedback(shortByTwo));

        CookingSnapshot.DailyRequest completed =
                new CookingSnapshot.DailyRequest(
                        "2026-12-19", "truffle", "トリュフ", 3, 3, true, 250L, 1, "", "ing_truffle", "完了");
        assertEquals("完了", FuguCookingScreen.dailyRequestFeedback(completed));
        CookingSnapshot.DailyRequest completedNoStatus =
                new CookingSnapshot.DailyRequest(
                        "2026-12-19", "truffle", "トリュフ", 3, 3, true, 250L, 1, "", "ing_truffle", "");
        assertEquals("本日の依頼は完了済みです", FuguCookingScreen.dailyRequestFeedback(completedNoStatus));
        assertEquals(
                "本日の依頼はまだありません",
                FuguCookingScreen.dailyRequestFeedback(CookingSnapshot.DailyRequest.EMPTY));
        assertEquals("", FuguCookingScreen.dailyRewardText(CookingSnapshot.DailyRequest.EMPTY));

        CookingSnapshot.ShopItem lockedSeed =
                new CookingSnapshot.ShopItem(
                        "seed:rice", "seed", "稲の種", "", 100L, 10_000L, "WHEAT_SEEDS", "seed_rice",
                        true, 0, 0, false, "", false, "", 10_000L, 0L, 0L, 0L, "マロンで解放", "");
        CookingSnapshot.ShopItem openSeed =
                new CookingSnapshot.ShopItem(
                        "seed:rice", "seed", "稲の種", "", 100L, 10_000L, "WHEAT_SEEDS", "seed_rice",
                        false, 0, 0, false, "", true, "", 10_000L, 0L, 0L, 0L, "", "");
        assertTrue(FuguCookingScreen.seedItemLocked(lockedSeed));
        assertFalse(FuguCookingScreen.seedItemLocked(openSeed));
        assertFalse(FuguCookingScreen.seedItemLocked(null));

        CookingSnapshot.Shop shop =
                new CookingSnapshot.Shop(
                        true,
                        "",
                        List.of(
                                new CookingSnapshot.ShopItem(
                                        "seasoning:x", "seasoning", "調味料", "", 10L, 100L, "PAPER", "",
                                        false, 0, 0),
                                openSeed,
                                new CookingSnapshot.ShopItem(
                                        "utensil:y", "utensil", "器具", "", 10L, 100L, "PAPER", "", false, 0, 1)),
                deliverable);
        assertEquals(1, shop.seedItems().size());
        assertEquals("seed:rice", shop.seedItems().get(0).sku());
        assertEquals(deliverable, shop.dailyRequest());
        assertEquals(
                CookingSnapshot.DailyRequest.EMPTY,
                new CookingSnapshot.Shop(true, "", List.of()).dailyRequest());
    }

    @Test
    void b262ClassicIngredientSourcesSummaryAndScreenWiring() throws Exception {
        CookingSnapshot.ClassicItem withSources =
                new CookingSnapshot.ClassicItem(
                        "d1", "料理", "", "", "", "", "", true, 0, 0,
                        List.of("COOKED_SALMON", "SEAWEED"), "", "",
                        List.of("入手: 釣りで入手", "入手: 海で採取"));
        // Shortened summary: first pair only, no doubled "入手先: …=入手: …" prefix.
        assertEquals(
                "入手先: COOKED_SALMON=釣りで入手 他1件",
                FuguCookingScreen.ingredientSourcesSummary(withSources));
        assertEquals(
                List.of("入手先: COOKED_SALMON=釣りで入手", "SEAWEED=海で採取"),
                FuguCookingScreen.ingredientSourceLines(withSources));

        CookingSnapshot.ClassicItem blankSource =
                new CookingSnapshot.ClassicItem(
                        "d1", "料理", "", "", "", "", "", true, 0, 0,
                        List.of("COOKED_SALMON", "SEAWEED"), "", "",
                        List.of("", "入手: 海で採取"));
        assertEquals("入手先: SEAWEED=海で採取", FuguCookingScreen.ingredientSourcesSummary(blankSource));
        assertEquals(
                List.of("入手先: SEAWEED=海で採取"),
                FuguCookingScreen.ingredientSourceLines(blankSource));

        CookingSnapshot.ClassicItem legacy =
                new CookingSnapshot.ClassicItem(
                        "d1", "料理", "", "", "", "", "", true, 0, 0,
                        List.of("COOKED_SALMON"), "", "");
        assertEquals("", FuguCookingScreen.ingredientSourcesSummary(legacy));
        assertEquals("", FuguCookingScreen.ingredientSourcesSummary(null));
        assertTrue(FuguCookingScreen.ingredientSourceLines(legacy).isEmpty());
        assertTrue(FuguCookingScreen.ingredientSourceLines(null).isEmpty());

        String code =
                Files.readString(
                        cookingClientSource("FuguCookingScreen.java"), StandardCharsets.UTF_8);
        // Inspector + tooltip show sources while keeping the existing ingredient lines.
        assertTrue(code.contains("ingredientSourceLines(item)"), "inspector must show sources");
        assertTrue(code.contains("ingredientSourceAt(i)"), "tooltip must show sources");
        assertTrue(code.contains("stripSourcePrefix(source)"), "tooltip must strip the source prefix");
        assertTrue(code.contains("guideDisplayText(entry)"), "guide rows must use the display text");
        assertTrue(code.contains("guidePageSize(rowsAreaH, textAvailW)"), "guide must size pages dynamically");
        assertTrue(code.contains("\"食材: \" + joinTrim(item.ingredients())"));
        // Shop sub-views: seeds via the existing buy path, daily via the daily_request sku.
        assertTrue(code.contains("snapshot.shop().seedItems()"), "seed view must use seedItems()");
        assertTrue(code.contains("onBuyShopItem(item, locked, afford)"), "seed buy must reuse onBuyShopItem");
        assertTrue(code.contains("CookingNetworking.shopBuy(\"daily_request\", generation())"));
        assertTrue(
                code.contains("guidePageEntries(entries, guidePage, pageSize)"),
                "guide view must page entries");
        assertTrue(
                code.contains("resolveItemStack(entry.materialId(), Items.PAPER)"),
                "guide rows must resolve entry icons");
        assertTrue(code.contains("\"調味料・器具\""));
        assertTrue(code.contains("\"種・デイリー\""));
        assertTrue(code.contains("\"食材ガイド\""));
        // The classic-ingredient tooltip is in buildClassicTooltip, after the ingredients line.
        int tooltipStart = code.indexOf("buildClassicTooltip");
        int fishHint = code.indexOf("preferredFishHint", tooltipStart);
        int sourceAt = code.indexOf("ingredientSourceAt(i)", tooltipStart);
        assertTrue(tooltipStart >= 0 && sourceAt > tooltipStart && sourceAt < fishHint,
                "classic tooltip sources must appear before the fish hint");
    }

    @Test
    void journalClaimLabelsStayIdentifiable() {
        assertEquals("受取:10種", FuguCookingScreen.journalClaimLabel("10種の料理を作る"));
        assertEquals("受取:丁寧な", FuguCookingScreen.journalClaimLabel("丁寧な仕事人"));
        assertEquals("受取:熟練", FuguCookingScreen.journalClaimLabel("熟練"));
        assertEquals("受取", FuguCookingScreen.journalClaimLabel("  "));
        assertEquals("受取", FuguCookingScreen.journalClaimLabel(null));

        CookingSnapshot.JournalMilestone claimable =
                new CookingSnapshot.JournalMilestone(
                        "m1", "cook", "10種の料理を作る", "", 10, 10, true, false, "", "", false);
        assertEquals("受取:10種", FuguCookingScreen.journalChipLabel(claimable));
        CookingSnapshot.JournalMilestone claimed =
                new CookingSnapshot.JournalMilestone(
                        "m2", "cook", "丁寧な仕事人", "", 5, 5, true, true, "", "", false);
        assertEquals("丁寧な仕事人", FuguCookingScreen.journalChipLabel(claimed));
        CookingSnapshot.JournalMilestone progress =
                new CookingSnapshot.JournalMilestone(
                        "m3", "cook", "熟練の腕前", "", 3, 10, false, false, "", "", false);
        assertEquals("3/10", FuguCookingScreen.journalChipLabel(progress));
        // Distinct claimable titles must not collapse to one identical label.
        assertNotEquals(
                FuguCookingScreen.journalClaimLabel("丁寧な仕事人"),
                FuguCookingScreen.journalClaimLabel("熟練の腕前"));
    }

    @Test
    void consultHeldSummaryAndBuffShortening() {
        assertEquals(
                "お米×4、トマト×2",
                FuguCookingScreen.heldIngredientsSummary(
                        List.of(
                                new CookingSnapshot.ConsultIngredient("rice", "お米", 4, false),
                                new CookingSnapshot.ConsultIngredient("tomato", "トマト", 2, false))));
        assertEquals("なし", FuguCookingScreen.heldIngredientsSummary(List.of()));
        assertEquals("なし", FuguCookingScreen.heldIngredientsSummary(null));

        assertEquals(
                "幸運 II (04:00) 他",
                FuguCookingScreen.shortenBuffSummary("幸運 II (04:00) / 再生能力 II (04:00)"));
        assertEquals("幸運 II", FuguCookingScreen.shortenBuffSummary("幸運 II"));
        assertEquals("", FuguCookingScreen.shortenBuffSummary(null));
    }

    @Test
    void screenSourceVisualAuditContracts() throws Exception {
        String code =
                Files.readString(
                        cookingClientSource("FuguCookingScreen.java"), StandardCharsets.UTF_8);
        // Tabs come straight from the layout rects + shared labels (Wave 5B compatible).
        assertTrue(code.contains("layout.tabRect(i)"));
        assertTrue(code.contains("CookingLayoutMath.tabLabel(i)"));
        // Stage chips: short labels, no old ellipsized pair.
        assertTrue(code.contains("\"自動:ON\""));
        assertTrue(code.contains("\"自動:OFF\""));
        assertTrue(code.contains("\"戻す\""));
        // Studio: 4x2 vessels, short PNG buttons, concise footer hint.
        assertTrue(code.contains("vesselPillRects"));
        assertTrue(code.contains("\"PNG貼付\""));
        assertTrue(code.contains("\"PNG読込\""));
        assertTrue(code.contains("AI生成・PNG読込・左ドラッグで3D回転"));
        assertFalse(code.contains("AI生成 / PNG / クリップボードで見た目を作成"));
        // AI empty state: dedicated box + inspector state, no grid-text overlap.
        assertTrue(code.contains("drawAiEmptyState"));
        assertTrue(code.contains("AI創作料理はまだありません"));
        assertFalse(code.contains("まだAI創作料理がありません。\\n手持ち"));
        // Consult: single footer entry, held ingredients mirrored on the left card.
        assertTrue(code.contains("heldIngredientsSummary(consult.inventoryIngredients())"));
        assertTrue(code.contains("\"手持ち: \""));
        assertFalse(code.contains("残り\" + consult.aiRemainingToday() + \"回）"));
        assertTrue(code.contains("シェフに相談（残\" + snapshot.chefConsult().aiRemainingToday()"));
        // Shop: 3+2 utensils, seasoning pill no longer right-shifted.
        assertTrue(code.contains("shopUtensilCardRects"));
        assertFalse(code.contains("Math.min(58, c.width() - 6)"));
        assertFalse(code.contains("c.width() - pillW - 3"));
        // AI empty inspector: a short sub that fits one parchment line, with the
        // duplicated "手持ち食材で…" wording replaced instead of ellipsizing.
        assertTrue(code.contains("\"自由な食材で創作料理\""));
        assertFalse(code.contains("\"手持ち食材で新しい組み合わせを試そう\""));
        assertFalse(code.contains("\"食材で調理するとここに記録されます\""));
        assertTrue(code.contains("\"調理するとここに記録されます\""));
        // Utensil card: wider name area plus a split bottom bar (owned count left,
        // price pill right-aligned) drawn exactly once, so the owned/placed count
        // shows on all five cards even when the name wraps to two lines.
        int utensilStart = code.indexOf("void renderShopUtensilCard(");
        int utensilEnd =
                utensilStart < 0 ? -1 : code.indexOf("void renderShopSeasoningCard(", utensilStart);
        assertTrue(
                utensilStart >= 0 && utensilEnd > utensilStart, "shop utensil card method missing");
        String utensilCard = normalizeWhitespace(code.substring(utensilStart, utensilEnd));
        assertTrue(utensilCard.contains("int iconX = c.x() + 2;"));
        assertTrue(utensilCard.contains("int nameX = iconX + 19;"));
        assertTrue(utensilCard.contains("int nameAvailW = c.right() - 2 - nameX;"));
        assertTrue(
                utensilCard.contains("String priceText = \"¥\" + formatComma(item.priceCoins());"));
        assertTrue(
                utensilCard.contains(
                        "String ownedFull = \"設置 \" + item.ownedPlacedCount() + \"/\" + Math.max(1, item.maxPlacedCount());"));
        assertTrue(
                utensilCard.contains(
                        "String ownedCompact = item.ownedPlacedCount() + \"/\" + Math.max(1, item.maxPlacedCount());"));
        assertTrue(
                utensilCard.contains("int pricePillW = Math.max(30, font.width(priceText) + 8);"));
        assertTrue(
                utensilCard.contains("c.width() - 6 >= font.width(ownedFull) + 2 + pricePillW"));
        assertTrue(
                utensilCard.contains("c.width() - 6 >= font.width(ownedCompact) + 2 + pricePillW"));
        assertTrue(utensilCard.contains("ownedFull, c.x() + 3, priceY + 2,"));
        assertTrue(utensilCard.contains("ownedCompact, c.x() + 3, priceY + 2,"));
        assertTrue(utensilCard.contains("pricePillX = c.right() - 2 - pricePillW;"));
        assertEquals(
                1,
                utensilCard.split("drawMicroPriceTag", -1).length - 1,
                "utensil price pill must be drawn exactly once");
        // Seasoning card: the standard branch widens the name area the same way.
        int seasoningEnd = code.indexOf("void onBuyShopItem(", utensilEnd);
        assertTrue(seasoningEnd > utensilEnd, "shop seasoning card method missing");
        String seasoningCard = normalizeWhitespace(code.substring(utensilEnd, seasoningEnd));
        assertTrue(seasoningCard.contains("int iconX = c.x() + 2;"));
        assertTrue(seasoningCard.contains("int tx = iconX + 19;"));
        assertTrue(seasoningCard.contains("int nameAvailW = c.right() - 2 - tx;"));
        // Settings feast empty text wraps into the free space.
        assertTrue(code.contains("feastEmptyH"));
    }

    @Test
    void botScenarioAcceptsPackAndStagesWorldExposure() throws Exception {
        Path botSrc =
                Path.of("src/clientBot/java/dev/fugu/companion/bot/CookingUiBotScenario.java");
        if (!Files.exists(botSrc)) {
            botSrc =
                    Path.of(
                            "fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CookingUiBotScenario.java");
        }
        assertTrue(Files.exists(botSrc), "bot scenario source missing: " + botSrc);
        String code = Files.readString(botSrc, StandardCharsets.UTF_8);
        assertFalse(code.contains("dismissPackConfirmIfOpen"), "pack must be accepted, not declined");
        assertTrue(code.contains("acceptPackConfirmIfOpen"));
        assertTrue(code.contains("packAccepted = true"));
        assertTrue(code.contains("\"fugu_cooking\", \"items/cafe_counter.json\""));
        assertTrue(code.contains("isCookingResourcePackLoaded"));
        assertTrue(code.contains("packAccepted"));
        assertTrue(code.contains("packLoaded"));
        // World exposure: all three forms copied from the held SelectedItem.
        assertTrue(code.contains("summon minecraft:glow_item_frame 10299 150 10302"));
        assertTrue(code.contains("summon minecraft:item_display 10300.5 151.0 10302.5"));
        assertTrue(code.contains("summon minecraft:item 10301.5 150.6 10302.5"));
        assertTrue(code.contains("tp @s 10300.5 150 10299.5 0 12"));
        assertEquals(
                3,
                code.split("set from entity @s SelectedItem", -1).length - 1,
                "all three exposure forms must copy SelectedItem");
        assertTrue(code.contains("kill @e[tag=fugu_b240_world_test]"));
        assertTrue(code.contains("worldFrameCount"));
        assertTrue(code.contains("worldDisplayCount"));
        assertTrue(code.contains("worldDropCount"));
        // World shot display name: cycle the hotbar away for one tick and back so the
        // vanilla name highlight is fresh when the clean wait captures the shot.
        int worldPoseStart = code.indexOf("void tickWorldPose(");
        int worldPoseEnd =
                worldPoseStart < 0 ? -1 : code.indexOf("void buildWorldExposureStage(", worldPoseStart);
        assertTrue(
                worldPoseStart >= 0 && worldPoseEnd > worldPoseStart, "tickWorldPose method missing");
        String worldPose = code.substring(worldPoseStart, worldPoseEnd);
        assertTrue(worldPose.contains("(slot + 1) % 9"));
        assertTrue(worldPose.contains("tickWait = 1;"));
        assertTrue(worldPose.contains("tickWait = 0;"));
        assertTrue(worldPose.contains("startCleanWait(client, Phase.WORLD_SHOT)"));
        assertTrue(
                code.contains(
                        "seededItemDisplayName = player.getInventory().getItem(slot).getHoverName().getString();"));
        assertTrue(code.contains("escapeJson(seededItemDisplayName)"));
        int worldShotStart = code.indexOf("void tickWorldShot(");
        int worldShotEnd =
                worldShotStart < 0 ? -1 : code.indexOf("void startCleanWait(", worldShotStart);
        assertTrue(
                worldShotStart >= 0 && worldShotEnd > worldShotStart, "tickWorldShot method missing");
        String worldShot = code.substring(worldShotStart, worldShotEnd);
        assertTrue(worldShot.contains("seededItemDisplayName"));
        assertTrue(worldShot.contains("\"紙\""));
        assertTrue(worldShot.contains("\"Paper\""));
        assertTrue(worldShot.contains("Botテスト料理"));
        assertTrue(worldShot.contains("IllegalStateException"));
    }

    /**
     * Start index of the drawing call that renders the text at {@code markerIdx}: the
     * enclosing {@code g.text(...)} / {@code drawWrappedLightText(...)} when the marker sits
     * inside its argument list (no {@code ;} between call start and marker), otherwise the
     * next drawing call after the marker (text assigned to a variable first, drawn below).
     */
    private static int drawingCallStart(String code, int markerIdx) {
        int enclosing = -1;
        for (String call : List.of("g.text(", "drawWrappedLightText(")) {
            int start = code.lastIndexOf(call, markerIdx);
            if (start >= 0 && !code.substring(start, markerIdx).contains(";")) {
                enclosing = Math.max(enclosing, start);
            }
        }
        if (enclosing >= 0) {
            return enclosing;
        }
        int next = -1;
        for (String call : List.of("g.text(", "drawWrappedLightText(")) {
            int start = code.indexOf(call, markerIdx);
            if (start >= 0 && (next < 0 || start < next)) {
                next = start;
            }
        }
        return next;
    }

    /** Index of the delimiter matching the opener at {@code openIdx}, skipping string literals. */
    private static int matchingClosing(String code, int openIdx, char open, char close) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = openIdx; i < code.length(); i++) {
            char c = code.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String normalizeWhitespace(String s) {
        return s.replaceAll("\\s+", " ").trim();
    }

    private static Path cookingClientSource(String simpleName) {
        Path direct =
                Path.of(
                        "src/client/java/dev/fugu/companion/fabric/client/cooking/" + simpleName);
        if (Files.exists(direct)) {
            return direct;
        }
        return Path.of(
                "fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/cooking/"
                        + simpleName);
    }

    private static Path findMixinsJson() {
        Path moduleRelative = Path.of("src/client/resources/fugu-companion.client.mixins.json");
        if (Files.exists(moduleRelative)) {
            return moduleRelative;
        }
        return Path.of("fugu-companion-fabric/src/client/resources/fugu-companion.client.mixins.json");
    }

    private static List<String> extractClientArray(String json) {
        Matcher arrayMatcher = Pattern.compile("\"client\"\\s*:\\s*\\[(.*?)]", Pattern.DOTALL).matcher(json);
        assertTrue(arrayMatcher.find(), "client array not found in mixins.json");
        String body = arrayMatcher.group(1);
        List<String> entries = new ArrayList<>();
        Matcher stringMatcher = Pattern.compile("\"([^\"]+)\"").matcher(body);
        while (stringMatcher.find()) {
            entries.add(stringMatcher.group(1));
        }
        assertFalse(entries.isEmpty(), "no mixin entries parsed");
        return entries;
    }
}
