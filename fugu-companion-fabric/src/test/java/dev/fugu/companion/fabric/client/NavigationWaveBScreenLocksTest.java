package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.fugu.companion.client.casino.CasinoSnapshot;
import dev.fugu.companion.client.casino.CasinoSnapshot.BlackjackView;
import dev.fugu.companion.client.casino.CasinoSnapshot.CoinflipView;
import dev.fugu.companion.client.casino.CasinoSnapshot.CrashView;
import dev.fugu.companion.client.casino.CasinoSnapshot.JuiceEvent;
import dev.fugu.companion.client.casino.CasinoSnapshot.RouletteView;
import dev.fugu.companion.client.casino.CasinoSnapshot.SlotView;
import dev.fugu.companion.client.koma.KomaSnapshot;
import dev.fugu.companion.client.lounge.LifeGameSnapshot;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.LoungeSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeSnapshot.TableView;
import dev.fugu.companion.client.lounge.RouletteSnapshot;
import dev.fugu.companion.client.raid.RaidUiSnapshot;
import dev.fugu.companion.fabric.client.casino.FuguCasinoScreen;
import dev.fugu.companion.fabric.client.raid.FuguRaidScreen;
import dev.fugu.companion.fabric.client.koma.FuguKomaBattleScreen;
import dev.fugu.companion.fabric.client.lounge.FuguCardTableScreen;
import dev.fugu.companion.fabric.client.lounge.FuguLifeGameScreen;
import dev.fugu.companion.fabric.client.lounge.FuguRouletteScreen;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * B-237 Wave B: pure-Java lock rules for the late-wave screens plus a full
 * classification sweep over every concrete {@code Screen} under
 * {@code src/client/java} (target set vs. explicit exclusion map; no fixed
 * screen count is used as the acceptance basis).
 */
final class NavigationWaveBScreenLocksTest {

    // ------------------------------------------------------------------ Raid

    private static RaidUiSnapshot raid(boolean inRaidWorld, String activeRunId) {
        return new RaidUiSnapshot(
                true,
                1L,
                0,
                false,
                0L,
                100L,
                "",
                inRaidWorld,
                "IDLE",
                !activeRunId.isEmpty(),
                activeRunId,
                "",
                "",
                0L,
                0,
                false,
                false,
                "",
                List.of(),
                false,
                false,
                false,
                4,
                List.of(),
                List.of(),
                List.of(),
                0,
                0L,
                false,
                RaidUiSnapshot.PersonalStats.EMPTY,
                List.of(),
                List.of(),
                List.of(),
                "",
                "",
                List.of(),
                "",
                "info");
    }

    @Test
    void raidLocksOnlyWhenViewerIsInsideRaidWorld() {
        // Via LockPolicy: FuguRaidScreen's own <clinit> touches Minecraft ItemStacks.
        assertTrue(FuguRaidScreen.LockPolicy.isBackToMenuAllowed(null));
        assertTrue(FuguRaidScreen.LockPolicy.isBackToMenuAllowed(RaidUiSnapshot.closed()));
        assertFalse(
                FuguRaidScreen.LockPolicy.isBackToMenuAllowed(raid(true, "run-1")),
                "viewer inside the raid world must lock");
        assertTrue(
                FuguRaidScreen.LockPolicy.isBackToMenuAllowed(raid(false, "")),
                "lobby viewer with no active run must allow");
        assertTrue(
                FuguRaidScreen.LockPolicy.isBackToMenuAllowed(raid(false, "run-others")),
                "lobby viewer while another player's run is active (途中参加) must allow");
    }

    // ------------------------------------------------------------------ Koma

    private static KomaSnapshot koma(String phase) {
        return new KomaSnapshot(
                false,
                "enc-1",
                "コマ決戦",
                "DEMO",
                phase,
                false,
                0,
                0,
                0,
                0,
                KomaSnapshot.ZERO_UUID,
                "",
                false,
                List.of(),
                List.of(),
                null,
                null);
    }

    @Test
    void komaLocksOnlyWhileAnimatingBattle() {
        assertTrue(FuguKomaBattleScreen.isBackToMenuAllowed(null));
        assertTrue(FuguKomaBattleScreen.isBackToMenuAllowed(KomaSnapshot.EMPTY));
        assertTrue(FuguKomaBattleScreen.isBackToMenuAllowed(koma("SELECTING")));
        assertTrue(FuguKomaBattleScreen.isBackToMenuAllowed(koma("RESULT")));
        assertFalse(FuguKomaBattleScreen.isBackToMenuAllowed(koma("ANIMATING_BATTLE")));
        assertFalse(FuguKomaBattleScreen.isBackToMenuAllowed(koma("animating_battle")));
    }

    // ------------------------------------------------------------------ Casino

    private static CasinoSnapshot casino(
            CrashView crash,
            RouletteView roulette,
            BlackjackView blackjack,
            SlotView slot,
            CoinflipView coinflip) {
        return new CasinoSnapshot(
                false,
                "LOBBY",
                0L,
                0L,
                0L,
                0L,
                10_000L,
                2,
                0L,
                0,
                0,
                false,
                0L,
                0L,
                0L,
                0L,
                JuiceEvent.NONE,
                crash,
                roulette,
                blackjack,
                slot,
                coinflip,
                "");
    }

    private static CasinoSnapshot casinoIdle() {
        return casino(
                CrashView.IDLE,
                RouletteView.IDLE,
                BlackjackView.IDLE,
                SlotView.IDLE,
                CoinflipView.IDLE);
    }

    @Test
    void casinoLocksForEveryInProgressGameAndAllowsIdle() {
        assertTrue(FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(null));
        assertTrue(FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(CasinoSnapshot.EMPTY));
        assertTrue(FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(casinoIdle()));

        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                new CrashView("FLYING", 100, 0, 200, 0L, 0L, List.of()),
                                RouletteView.IDLE,
                                BlackjackView.IDLE,
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Crash FLYING must lock");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                new CrashView("WAITING", 100, 0, 200, 10_000L, 0L, List.of()),
                                RouletteView.IDLE,
                                BlackjackView.IDLE,
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Crash WAITING with a placed stake must lock");
        assertTrue(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                new CrashView("WAITING", 100, 0, 200, 0L, 0L, List.of()),
                                RouletteView.IDLE,
                                BlackjackView.IDLE,
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Crash WAITING with no stake must allow");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                new RouletteView("SPINNING", "RED", 0, 0L, -1, 0L, List.of()),
                                BlackjackView.IDLE,
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Casino Roulette SPINNING must lock");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                RouletteView.IDLE,
                                BlackjackView.IDLE,
                                new SlotView("SPINNING", 0L, 0, 0, 0, false, 0, ""),
                                CoinflipView.IDLE)),
                "Slot SPINNING must lock");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                RouletteView.IDLE,
                                BlackjackView.IDLE,
                                SlotView.IDLE,
                                new CoinflipView("FLIPPING", 0, -1, 0L, "", 0L))),
                "Coinflip FLIPPING must lock");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                RouletteView.IDLE,
                                new BlackjackView(
                                        "PLAYING", 0L, false, false, false,
                                        List.of(), List.of(), 0, false, 0, ""),
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Blackjack PLAYING must lock");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                RouletteView.IDLE,
                                new BlackjackView(
                                        "INSURANCE", 0L, false, false, false,
                                        List.of(), List.of(), 0, false, 0, ""),
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Blackjack INSURANCE must lock");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                RouletteView.IDLE,
                                new BlackjackView(
                                        "PLAYER_TURN", 0L, false, false, false,
                                        List.of(), List.of(), 0, false, 0, ""),
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Blackjack PLAYER_TURN must lock");
        assertFalse(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                RouletteView.IDLE,
                                new BlackjackView(
                                        "DEALER_TURN", 0L, false, false, false,
                                        List.of(), List.of(), 0, false, 0, ""),
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Blackjack DEALER_TURN must lock");
        assertTrue(
                FuguCasinoScreen.LockPolicy.isBackToMenuAllowed(
                        casino(
                                CrashView.IDLE,
                                RouletteView.IDLE,
                                new BlackjackView(
                                        "FINISHED", 0L, false, false, false,
                                        List.of(), List.of(), 0, false, 0, ""),
                                SlotView.IDLE,
                                CoinflipView.IDLE)),
                "Blackjack FINISHED must allow");
    }

    // ------------------------------------------------------------------ Card table

    private static SeatView seat(int index, boolean viewer) {
        return new SeatView(
                index,
                viewer ? "you" : "opp",
                false,
                viewer,
                0,
                0L,
                0L,
                false,
                false,
                false,
                0,
                "",
                0,
                false,
                false,
                "",
                List.of());
    }

    private static LoungeSnapshot lounge(String phase, int viewerSeatIndex, List<SeatView> seats) {
        TableView table =
                new TableView(
                        "UNO",
                        phase,
                        1,
                        1,
                        0,
                        viewerSeatIndex,
                        0,
                        "",
                        0,
                        false,
                        false,
                        "",
                        0,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        false,
                        false,
                        false,
                        -1,
                        false,
                        -1,
                        0,
                        0L,
                        0L,
                        0L,
                        0L,
                        -1,
                        "",
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        seats,
                        List.of(),
                        "");
        return new LoungeSnapshot(
                false, "", "", "", "", "GREEN", true, false, 0L, 0L, "PLAY", "", 0, "", null, table);
    }

    @Test
    void cardTableLocksOnlyWhenSeatedViewerIsInAnActiveMatch() {
        assertTrue(FuguCardTableScreen.isBackToMenuAllowed(null));
        assertTrue(FuguCardTableScreen.isBackToMenuAllowed(LoungeSnapshot.EMPTY));

        assertTrue(
                FuguCardTableScreen.isBackToMenuAllowed(
                        lounge("PLAYING", -1, List.of(seat(0, false), seat(1, false)))),
                "spectator must allow even during PLAYING");
        assertTrue(
                FuguCardTableScreen.isBackToMenuAllowed(
                        lounge("LOBBY", 0, List.of(seat(0, true), seat(1, false)))),
                "seated but not started must allow");
        assertTrue(
                FuguCardTableScreen.isBackToMenuAllowed(
                        lounge("HAND_OVER", 0, List.of(seat(0, true), seat(1, false)))),
                "seated at HAND_OVER (cash-out window) must allow");
        assertTrue(
                FuguCardTableScreen.isBackToMenuAllowed(
                        lounge("FINISHED", 0, List.of(seat(0, true), seat(1, false)))),
                "seated after FINISHED must allow");

        assertFalse(
                FuguCardTableScreen.isBackToMenuAllowed(
                        lounge("PLAYING", 0, List.of(seat(0, true), seat(1, false)))),
                "seated during PLAYING must lock");
        assertFalse(
                FuguCardTableScreen.isBackToMenuAllowed(
                        lounge("PREFLOP", 1, List.of(seat(0, false), seat(1, true)))),
                "seated during a poker hand must lock");
    }

    // ------------------------------------------------------------------ Roulette

    private static RouletteSnapshot roulette(String phase, long viewerBet) {
        return new RouletteSnapshot(
                false,
                "",
                "",
                "GREEN",
                false,
                false,
                phase,
                0,
                0,
                0,
                0,
                0L,
                -1,
                0L,
                0L,
                0L,
                0L,
                0L,
                viewerBet,
                0L,
                0L,
                false,
                false,
                false,
                false,
                "",
                0,
                "",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }

    @Test
    void rouletteLocksWhenBetPlacedOrSpinning() {
        assertTrue(FuguRouletteScreen.isBackToMenuAllowed(null));
        assertTrue(FuguRouletteScreen.isBackToMenuAllowed(RouletteSnapshot.EMPTY));
        assertTrue(FuguRouletteScreen.isBackToMenuAllowed(roulette("BETTING", 0L)));
        assertTrue(FuguRouletteScreen.isBackToMenuAllowed(roulette("RESULT", 0L)));
        assertFalse(FuguRouletteScreen.isBackToMenuAllowed(roulette("BETTING", 500L)));
        assertFalse(FuguRouletteScreen.isBackToMenuAllowed(roulette("SPINNING", 0L)));
        assertFalse(FuguRouletteScreen.isBackToMenuAllowed(roulette("SPINNING", 500L)));
    }

    // ------------------------------------------------------------------ Life game

    private static LifeGameSnapshot lifeGame(boolean viewerInConfirmedMatch) {
        return new LifeGameSnapshot(
                true,
                "life-test-01",
                "3D フグ人生ゲーム",
                "green",
                true,
                "SHORT_36",
                1,
                100_000L,
                false,
                "LOBBY",
                3L,
                12L,
                4L,
                0,
                0,
                viewerInConfirmedMatch,
                6,
                0,
                40,
                42L,
                20,
                false,
                true,
                false,
                false,
                5L,
                500_000L,
                "テスト",
                10,
                "OPEN",
                "",
                0L,
                1,
                false,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }

    @Test
    void lifeGameLocksOnlyInConfirmedMatch() {
        assertTrue(FuguLifeGameScreen.isBackToMenuAllowed(null));
        assertTrue(FuguLifeGameScreen.isBackToMenuAllowed(LifeGameSnapshot.EMPTY));
        assertTrue(FuguLifeGameScreen.isBackToMenuAllowed(lifeGame(false)));
        assertFalse(FuguLifeGameScreen.isBackToMenuAllowed(lifeGame(true)));
    }

    // ------------------------------------------------------------------ ESC guards

    private static String keyPressedSection(String code) {
        int start = code.indexOf("public boolean keyPressed");
        assertTrue(start >= 0, "keyPressed override missing");
        int end = Math.min(code.length(), start + 900);
        return code.substring(start, end);
    }

    private static String readClientSource(String relative) throws IOException {
        Path path = clientJavaRoot().resolve(relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Test
    void lockedScreensBlockEscapeBeforeClosing() throws IOException {
        String base = "dev/fugu/companion/fabric/client/";
        Map<String, String> guardByFile =
                Map.of(
                        base + "gacha/FuguGachaScreen.java", "if (!fuguCanReturnToMenu())",
                        base + "lounge/FuguCardTableScreen.java", "if (!fuguCanReturnToMenu())",
                        base + "lounge/FuguRouletteScreen.java", "if (!fuguCanReturnToMenu())",
                        base + "lounge/FuguLifeGameScreen.java", "if (!fuguCanReturnToMenu())",
                        base + "koma/FuguKomaBattleScreen.java",
                                "if (!isBackToMenuAllowed(currentSnapshot()))",
                        base + "casino/FuguCasinoScreen.java", "if (!isBackToMenuAllowed(snapshot))");
        for (Map.Entry<String, String> entry : guardByFile.entrySet()) {
            String section = keyPressedSection(readClientSource(entry.getKey()));
            int esc = section.indexOf("GLFW_KEY_ESCAPE");
            int guard = section.indexOf(entry.getValue());
            int close = section.indexOf("onClose()", Math.max(0, esc));
            assertTrue(esc >= 0, entry.getKey() + " must handle ESC in keyPressed");
            assertTrue(
                    guard > esc && (close < 0 || guard < close),
                    entry.getKey() + " must guard ESC with " + entry.getValue() + " before onClose()");
        }

        String forgeSection =
                keyPressedSection(readClientSource(base + "forge/EnchantForgeScreen.java"));
        assertTrue(
                forgeSection.contains("GLFW_KEY_ESCAPE")
                        && forgeSection.contains("PHASE_FORGING"),
                "EnchantForgeScreen must block ESC while PHASE_FORGING");
    }

    // ------------------------------------------------------------------ Full screen sweep

    private static final Set<String> TARGET_SCREENS =
            Set.of(
                    "TraderShopScreen",
                    "SignShopScreen",
                    "FuguAuctionScreen",
                    "MarketTerminalScreen",
                    "TreasuryTaxScreen",
                    "CombatMenuScreen",
                    "CombatRuneTreeScreen",
                    "HuntLobbyScreen",
                    "FuguRaidScreen",
                    "FuguKomaBattleScreen",
                    "FishingTerminalScreen",
                    "EnchantForgeScreen",
                    "FuguAlchemyScreen",
                    "PetTerminalScreen",
                    "FuguCookingScreen",
                    "FuguLifeScreen",
                    "FuguMapScreen",
                    "FuguGachaScreen",
                    "FuguCasinoScreen",
                    "FuguLoungeScreen",
                    "FuguCardTableScreen",
                    "FuguRouletteScreen",
                    "FuguLifeGameScreen",
                    "JukeboxSettingsScreen",
                    "TvControlScreen",
                    "CombatHudLayoutScreen",
                    "ImagePickScreen");

    private static final Map<String, String> EXCLUDED_SCREENS = excludedScreens();

    private static Map<String, String> excludedScreens() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("HubMenuScreen", "/menu 帰還先そのもののため対象外");
        map.put(
                "ImagePreviewScreen",
                "チャット画像クリック拡大の一時ビューア。既存の閉じ方と GPU テクスチャ解放ライフサイクルを維持");
        map.put(
                "TabOverlayScreen",
                "左Alt長押し中のみ表示されるホールド連動オーバーレイ（キー解放で即閉じる）のため対象外");
        map.put(
                "PlayerQuickActionScreen",
                "Shift+右クリックで開く対面クイックアクション一時ポップアップのため対象外");
        map.put(
                "WelcomeGuideScreen",
                "初回参加時のオンボーディングモーダル（はじめる単一導線）のため対象外");
        map.put(
                "VoiceInputSettingsScreen",
                "バニラ SoundOptionsScreen から開くマイク入力サブ画面（親へ戻る）のため対象外");
        map.put(
                "VoiceMessageScreen",
                "バニラ ChatScreen から開く音声メッセージ録音サブモーダルのため対象外");
        map.put(
                "AdventureGuideScreen",
                "並行稼働中の B-304 が編集中のためファイル競合防止で本バッチ非接触");
        return Map.copyOf(map);
    }

    private static Path clientJavaRoot() {
        List<Path> candidates =
                List.of(
                        Path.of("src/client/java"),
                        Path.of("fugu-companion-fabric/src/client/java"));
        for (Path candidate : candidates) {
            if (Files.exists(
                    candidate.resolve("dev/fugu/companion/fabric/client/hub/HubMenuScreen.java"))) {
                return candidate;
            }
        }
        return fail("client java root not found from " + Path.of("").toAbsolutePath());
    }

    @Test
    void everyConcreteScreenIsClassifiedWithNoLeaks() throws IOException {
        Path root = clientJavaRoot();
        Map<String, String> discovered = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(p -> p.getFileName().toString().endsWith("Screen.java")).toList()) {
                String simple = file.getFileName().toString().replaceFirst("\\.java$", "");
                String code = Files.readString(file, StandardCharsets.UTF_8);
                boolean concrete =
                        (code.contains("extends Screen")
                                        || code.contains("extends AbstractContainerScreen"))
                                && !code.contains("abstract class " + simple);
                if (concrete) {
                    discovered.put(simple, code);
                }
            }
        }
        assertFalse(discovered.isEmpty(), "no concrete screens discovered under " + root);

        Set<String> unclassified = new TreeSet<>(discovered.keySet());
        unclassified.removeAll(TARGET_SCREENS);
        unclassified.removeAll(EXCLUDED_SCREENS.keySet());
        assertTrue(unclassified.isEmpty(), "unclassified concrete screens leaked: " + unclassified);

        Set<String> missingTargets = new TreeSet<>(TARGET_SCREENS);
        missingTargets.removeAll(discovered.keySet());
        assertTrue(missingTargets.isEmpty(), "target screens missing on disk: " + missingTargets);

        Set<String> missingExcluded = new TreeSet<>(EXCLUDED_SCREENS.keySet());
        missingExcluded.removeAll(discovered.keySet());
        assertTrue(missingExcluded.isEmpty(), "excluded screens missing on disk: " + missingExcluded);

        for (String target : TARGET_SCREENS) {
            String code = discovered.get(target);
            assertTrue(
                    code.contains("HubBackButtons")
                            || code.contains("requestConfirmedMenuReturn")
                            || code.contains("requestOpenMenuEntry"),
                    target + " must wire the confirmed back-to-menu contract");
        }
        for (Map.Entry<String, String> excluded : EXCLUDED_SCREENS.entrySet()) {
            assertFalse(
                    excluded.getValue() == null || excluded.getValue().isBlank(),
                    excluded.getKey() + " must carry a non-empty exclusion reason");
        }
    }
}
