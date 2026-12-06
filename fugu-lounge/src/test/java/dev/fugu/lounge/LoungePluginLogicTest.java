package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.LoungeCommand.MatchFormat;
import dev.fugu.lounge.LoungeCommand.ParsedPlayArgs;
import dev.fugu.lounge.LoungeCommand.PlayTargetType;
import dev.fugu.lounge.LoungeInstallationManager.BlockPosKey;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.core.BilliardRules;
import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.junit.jupiter.api.Test;

class LoungePluginLogicTest {

    @Test
    void loungeTextsFormatsCoinsWithCommasAndNonNeonTitleColor() {
        assertEquals("0 コイン", LoungeTexts.formatCoins(0L));
        assertEquals("15,000 コイン", LoungeTexts.formatCoins(1_500_000L));
        assertEquals("5,000 コイン", LoungeTexts.formatCoins(500_000L));
        assertEquals("1,234.50 コイン", LoungeTexts.formatCoins(123_450L));
        assertEquals("-100 コイン", LoungeTexts.formatCoins(-10_000L));
        assertEquals("-0.50 コイン", LoungeTexts.formatCoins(-50L));

        assertEquals(TextColor.color(0x3F3F3F), LoungeTexts.GUI_TITLE_COLOR);
        Component title = LoungeTexts.guiTitle("ビリヤード台 メニュー");
        assertEquals(TextColor.color(0x3F3F3F), title.color());
    }

    @Test
    void loungeItemsHelpersMapTokensModelsAndConfigPrices() {
        assertEquals("billiards", LoungeItems.itemToken(LoungeType.BILLIARDS));
        assertEquals("darts", LoungeItems.itemToken(LoungeType.DARTS));
        assertEquals("card_table", LoungeItems.itemToken(LoungeType.CARD_TABLE));
        assertEquals("poker_table", LoungeItems.itemToken(LoungeType.POKER_TABLE));
        assertEquals("billiard_item", LoungeItems.itemModelId(LoungeType.BILLIARDS));
        assertEquals("dart_item", LoungeItems.itemModelId(LoungeType.DARTS));
        assertEquals("card_table_item", LoungeItems.itemModelId(LoungeType.CARD_TABLE));
        assertEquals("poker_table_item", LoungeItems.itemModelId(LoungeType.POKER_TABLE));

        assertEquals(Optional.of(LoungeType.BILLIARDS), LoungeItems.parsePlaceToken("billiards"));
        assertEquals(Optional.of(LoungeType.BILLIARDS), LoungeItems.parsePlaceToken("BILLIARDS"));
        assertEquals(Optional.of(LoungeType.DARTS), LoungeItems.parsePlaceToken("darts"));
        assertEquals(Optional.of(LoungeType.CARD_TABLE), LoungeItems.parsePlaceToken("card_table"));
        assertEquals(Optional.of(LoungeType.POKER_TABLE), LoungeItems.parsePlaceToken("poker_table"));
        assertTrue(LoungeItems.parsePlaceToken("other").isEmpty());
        assertTrue(LoungeItems.parsePlaceToken(null).isEmpty());
        assertTrue(LoungeItems.parsePlaceableType(null).isEmpty());

        LoungeConfig cfg = LoungeConfig.defaults();
        assertEquals(8_000L * LoungeConfig.MINOR_PER_COIN, cfg.priceMinor(LoungeType.CARD_TABLE));
        assertEquals(20_000L * LoungeConfig.MINOR_PER_COIN, cfg.priceMinor(LoungeType.POKER_TABLE));
        assertEquals(3, cfg.placementLimit(LoungeType.CARD_TABLE));
        assertEquals(2, cfg.placementLimit(LoungeType.POKER_TABLE));
    }

    @Test
    void menuGuiCyclesStakesAndEnforcesDesignSystemTitleColor() {
        List<Long> stakes = List.of(0L, 100L, 500L, 1000L, 5000L);
        int idx = 0;
        assertEquals(0L, LoungeMenuGui.stakeAt(stakes, idx));
        idx = LoungeMenuGui.nextStakeIndex(stakes, idx);
        assertEquals(100L, LoungeMenuGui.stakeAt(stakes, idx));
        idx = LoungeMenuGui.nextStakeIndex(stakes, idx);
        assertEquals(500L, LoungeMenuGui.stakeAt(stakes, idx));
        idx = LoungeMenuGui.nextStakeIndex(stakes, idx);
        assertEquals(1000L, LoungeMenuGui.stakeAt(stakes, idx));
        idx = LoungeMenuGui.nextStakeIndex(stakes, idx);
        assertEquals(5000L, LoungeMenuGui.stakeAt(stakes, idx));
        idx = LoungeMenuGui.nextStakeIndex(stakes, idx);
        assertEquals(0L, LoungeMenuGui.stakeAt(stakes, idx));

        assertEquals("0 / 100 / 500 / 1,000 / 5,000", LoungeMenuGui.formatStakeCandidates(stakes));
        assertEquals("0 / 2,500", LoungeMenuGui.formatStakeCandidates(List.of(0L, 2500L)));
        assertEquals(TextColor.color(0x3F3F3F), LoungeMenuGui.billiardMenuTitle().color());
        assertEquals(TextColor.color(0x3F3F3F), LoungeMenuGui.dartMenuTitle().color());
        assertEquals(TextColor.color(0x3F3F3F), LoungeMenuGui.cardMenuTitle().color());
        assertEquals(TextColor.color(0x3F3F3F), LoungeMenuGui.pokerMenuTitle().color());
        assertEquals(TextColor.color(0x3F3F3F), LoungeMenuGui.statsMenuTitle().color());
    }

    @Test
    void commandParsesPlayArgsAndStrictFeltThemes() {
        ParsedPlayArgs bSolo = LoungeCommand.parsePlayArgs(new String[] {"play", "8ball"}).orElseThrow();
        assertEquals(PlayTargetType.BILLIARDS, bSolo.targetType());
        assertEquals(BilliardRules.Mode.EIGHT_BALL, bSolo.billiardMode());
        assertEquals(MatchFormat.SOLO, bSolo.format());
        assertEquals(0L, bSolo.stakeCoins());

        ParsedPlayArgs bVs = LoungeCommand.parsePlayArgs(new String[] {"play", "9ball", "versus", "500"}).orElseThrow();
        assertEquals(PlayTargetType.BILLIARDS, bVs.targetType());
        assertEquals(BilliardRules.Mode.NINE_BALL, bVs.billiardMode());
        assertEquals(MatchFormat.VERSUS, bVs.format());
        assertEquals(500L, bVs.stakeCoins());

        ParsedPlayArgs d4p = LoungeCommand.parsePlayArgs(
                new String[] {"play", "501", "4p", "straight"}).orElseThrow();
        assertEquals(PlayTargetType.DARTS, d4p.targetType());
        assertEquals(DartRules.Mode.X01_501, d4p.dartMode());
        assertEquals(MatchFormat.FOUR_PLAYER, d4p.format());
        assertEquals(0L, d4p.stakeCoins());
        assertFalse(d4p.doubleOut());

        ParsedPlayArgs dVs = LoungeCommand.parsePlayArgs(
                new String[] {"play", "cricket", "versus", "1000", "do"}).orElseThrow();
        assertEquals(DartRules.Mode.CRICKET, dVs.dartMode());
        assertEquals(MatchFormat.VERSUS, dVs.format());
        assertEquals(1000L, dVs.stakeCoins());
        assertTrue(dVs.doubleOut());

        ParsedPlayArgs unoSolo = LoungeCommand.parsePlayArgs(new String[] {"play", "uno"}).orElseThrow();
        assertEquals(PlayTargetType.CARD_TABLE, unoSolo.targetType());
        assertEquals(CardGameType.UNO, unoSolo.cardGameType());
        assertTrue(unoSolo.bots());
        assertEquals(4, unoSolo.maxPlayers());
        assertEquals(0L, unoSolo.stakeCoins());

        ParsedPlayArgs df4p = LoungeCommand.parsePlayArgs(new String[] {"play", "daifugo", "4p", "500"}).orElseThrow();
        assertEquals(PlayTargetType.CARD_TABLE, df4p.targetType());
        assertEquals(CardGameType.DAIFUGO, df4p.cardGameType());
        assertFalse(df4p.bots());
        assertEquals(4, df4p.maxPlayers());
        assertEquals(500L, df4p.stakeCoins());

        ParsedPlayArgs speed2p = LoungeCommand.parsePlayArgs(new String[] {"play", "speed", "2p"}).orElseThrow();
        assertEquals(CardGameType.SPEED, speed2p.cardGameType());
        assertEquals(2, speed2p.maxPlayers());
        assertFalse(speed2p.bots());

        ParsedPlayArgs poker6p = LoungeCommand.parsePlayArgs(new String[] {"play", "poker", "6p", "1000"}).orElseThrow();
        assertEquals(PlayTargetType.POKER_TABLE, poker6p.targetType());
        assertEquals(CardGameType.TEXAS_HOLDEM, poker6p.cardGameType());
        assertEquals(6, poker6p.maxPlayers());
        assertEquals(1000L, poker6p.stakeCoins());
        assertFalse(poker6p.bots());

        assertTrue(LoungeCommand.parsePlayArgs(new String[] {"play", "8ball", "4p"}).isEmpty());
        assertTrue(LoungeCommand.parsePlayArgs(new String[] {"play", "practice", "versus"}).isEmpty());
        assertTrue(LoungeCommand.parsePlayArgs(new String[] {"play", "501", "4p", "100"}).isEmpty());
        assertTrue(LoungeCommand.parsePlayArgs(new String[] {"play", "speed", "4p"}).isEmpty());
        assertTrue(LoungeCommand.parsePlayArgs(new String[] {"play", "uno", "bots", "100"}).isEmpty());
        assertTrue(LoungeCommand.parsePlayArgs(new String[] {"play", "unknown"}).isEmpty());

        assertEquals(Optional.of(FeltTheme.GREEN), LoungeCommand.parseStrictFeltTheme("green"));
        assertEquals(Optional.of(FeltTheme.NAVY), LoungeCommand.parseStrictFeltTheme("navy"));
        assertEquals(Optional.of(FeltTheme.WINE), LoungeCommand.parseStrictFeltTheme("wine"));
        assertTrue(LoungeCommand.parseStrictFeltTheme("purple").isEmpty());
    }

    @Test
    void spatialIndexCoversExactBlocksAndDetectsOverlapAcrossFacings() {
        BlockPos origin = new BlockPos(10, 64, 20);
        for (Facing f : Facing.values()) {
            List<BlockPos> billiardBlocks = LoungeInstallationManager.indexedBlockPositions(
                    LoungeType.BILLIARDS, origin, f);
            assertEquals(18, billiardBlocks.size());
            assertEquals(18, new HashSet<>(billiardBlocks).size());

            List<BlockPos> pokerBlocks = LoungeInstallationManager.indexedBlockPositions(
                    LoungeType.POKER_TABLE, origin, f);
            assertEquals(18, pokerBlocks.size());
            assertEquals(18, new HashSet<>(pokerBlocks).size());

            List<BlockPos> cardBlocks = LoungeInstallationManager.indexedBlockPositions(
                    LoungeType.CARD_TABLE, origin, f);
            assertEquals(12, cardBlocks.size());
            assertEquals(12, new HashSet<>(cardBlocks).size());

            List<BlockPos> dartBlocks = LoungeInstallationManager.indexedBlockPositions(
                    LoungeType.DARTS, origin, f);
            assertEquals(5, dartBlocks.size());
            assertEquals(5, new HashSet<>(dartBlocks).size());
            assertTrue(dartBlocks.contains(origin));
            BlockPos front = LoungeGeometry.dartFrontAirBlock(origin, f);
            assertTrue(dartBlocks.contains(front));
            assertTrue(dartBlocks.contains(front.offset(-f.rightX(), 0, -f.rightZ())));
            assertTrue(dartBlocks.contains(front.offset(f.rightX(), 0, f.rightZ())));
            assertTrue(dartBlocks.contains(front.offset(0, 1, 0)));
        }

        Map<BlockPosKey, String> index = new HashMap<>();
        for (BlockPos bp : LoungeInstallationManager.indexedBlockPositions(LoungeType.BILLIARDS, origin, Facing.SOUTH)) {
            index.put(BlockPosKey.of("world", bp), "tbl-1");
        }
        assertTrue(LoungeInstallationManager.hasSpatialOverlap(
                index, "world", LoungeType.BILLIARDS, origin.offset(1, 0, 0), Facing.SOUTH));
        assertFalse(LoungeInstallationManager.hasSpatialOverlap(
                index, "world", LoungeType.BILLIARDS, origin.offset(4, 0, 0), Facing.SOUTH));
        assertFalse(LoungeInstallationManager.hasSpatialOverlap(
                index, "world_nether", LoungeType.BILLIARDS, origin, Facing.SOUTH));

        List<BlockPos> candidates = LoungeInstallationManager.computeBilliardCandidateOrigins(
                new BlockPos(5, 63, 5), Facing.SOUTH);
        assertEquals(new BlockPos(4, 64, 5), candidates.get(0));
        assertEquals(new BlockPos(5, 64, 5), candidates.get(1));
    }
}
