package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.market.MarketBoardGeometry.BlockPos;
import dev.fugu.market.MarketBoardGeometry.BoardRecord;
import dev.fugu.market.MarketBoardGeometry.Facing;
import dev.fugu.market.MarketBoardGeometry.TilePlacement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketBoardGeometryTest {
    @Test
    void parsesAllFiveSizesAndDimensions() {
        assertEquals(MarketBoardSize.SIZE_1X1, MarketBoardSize.parse("1x1"));
        assertEquals(MarketBoardSize.SIZE_2X2, MarketBoardSize.parse("2X2"));
        assertEquals(MarketBoardSize.SIZE_4X4, MarketBoardSize.parse("4×4"));
        assertEquals(MarketBoardSize.SIZE_6X2, MarketBoardSize.parse("6x2"));
        assertEquals(MarketBoardSize.SIZE_6X2, MarketBoardSize.parse("2x6w"));
        assertEquals(MarketBoardSize.SIZE_2X6, MarketBoardSize.parse("2x6"));
        assertEquals(MarketBoardSize.SIZE_2X6, MarketBoardSize.parse("2x6h"));
        assertEquals(MarketBoardSize.SIZE_2X6, MarketBoardSize.parse("2x6v"));
        assertNull(MarketBoardSize.parse("3x3"));
        assertNull(MarketBoardSize.parse(""));

        assertEquals(1, MarketBoardSize.SIZE_1X1.tileCount());
        assertEquals(4, MarketBoardSize.SIZE_2X2.tileCount());
        assertEquals(16, MarketBoardSize.SIZE_4X4.tileCount());
        assertEquals(12, MarketBoardSize.SIZE_6X2.tileCount());
        assertEquals(12, MarketBoardSize.SIZE_2X6.tileCount());
        assertEquals(768, MarketBoardSize.SIZE_6X2.pixelWidth());
        assertEquals(256, MarketBoardSize.SIZE_6X2.pixelHeight());
        assertEquals(256, MarketBoardSize.SIZE_2X6.pixelWidth());
        assertEquals(768, MarketBoardSize.SIZE_2X6.pixelHeight());
    }

    @Test
    void computesRightHandedTilesForAllFacingsAndSizes() {
        BlockPos origin = new BlockPos(10, 64, 20);
        for (Facing facing : Facing.values()) {
            for (MarketBoardSize size : MarketBoardSize.values()) {
                List<TilePlacement> tiles = MarketBoardGeometry.computeTiles(origin, facing, size);
                assertEquals(size.tileCount(), tiles.size());
                Set<BlockPos> uniqueAir = new HashSet<>();
                Set<BlockPos> uniqueBack = new HashSet<>();
                for (TilePlacement tp : tiles) {
                    assertTrue(uniqueAir.add(tp.airPos()));
                    assertTrue(uniqueBack.add(tp.backingPos()));
                    assertEquals(tp.backingPos().x() + facing.modX(), tp.airPos().x());
                    assertEquals(tp.backingPos().y(), tp.airPos().y());
                    assertEquals(tp.backingPos().z() + facing.modZ(), tp.airPos().z());
                }
                // Bottom-left tile (col=0, row=height-1) must back onto origin.
                TilePlacement bottomLeft = tiles.get((size.height() - 1) * size.width());
                assertEquals(origin, bottomLeft.backingPos());
                // Top-left tile (col=0, row=0) must be at origin.y + height - 1.
                TilePlacement topLeft = tiles.get(0);
                assertEquals(origin.y() + size.height() - 1, topLeft.backingPos().y());
                // Top-right tile (col=width-1, row=0) must advance along viewer-right.
                TilePlacement topRight = tiles.get(size.width() - 1);
                assertEquals(origin.x() + (size.width() - 1) * facing.rightX(), topRight.backingPos().x());
                assertEquals(origin.z() + (size.width() - 1) * facing.rightZ(), topRight.backingPos().z());
            }
        }
    }

    @Test
    void southAndNorthHaveOppositeViewerRightDirections() {
        // Facing SOUTH (+Z outward): viewer faces North (-Z), so viewer-right is East (+X).
        List<TilePlacement> south = MarketBoardGeometry.computeTiles(new BlockPos(0, 70, 0), Facing.SOUTH, MarketBoardSize.SIZE_6X2);
        assertEquals(new BlockPos(0, 71, 1), south.get(0).airPos());
        assertEquals(new BlockPos(5, 71, 1), south.get(5).airPos());

        // Facing NORTH (-Z outward): viewer faces South (+Z), so viewer-right is West (-X).
        List<TilePlacement> north = MarketBoardGeometry.computeTiles(new BlockPos(0, 70, 0), Facing.NORTH, MarketBoardSize.SIZE_6X2);
        assertEquals(new BlockPos(0, 71, -1), north.get(0).airPos());
        assertEquals(new BlockPos(-5, 71, -1), north.get(5).airPos());

        // Facing EAST (+X outward): viewer faces West (-X), so viewer-right is North (-Z).
        List<TilePlacement> east = MarketBoardGeometry.computeTiles(new BlockPos(0, 70, 0), Facing.EAST, MarketBoardSize.SIZE_2X6);
        assertEquals(new BlockPos(1, 75, 0), east.get(0).airPos());
        assertEquals(new BlockPos(1, 75, -1), east.get(1).airPos());

        // Facing WEST (-X outward): viewer faces East (+X), so viewer-right is South (+Z).
        List<TilePlacement> west = MarketBoardGeometry.computeTiles(new BlockPos(0, 70, 0), Facing.WEST, MarketBoardSize.SIZE_2X6);
        assertEquals(new BlockPos(-1, 75, 0), west.get(0).airPos());
        assertEquals(new BlockPos(-1, 75, 1), west.get(1).airPos());
    }

    @Test
    void detectsOverlapsAndDisallowedWorldsAndMapIdCodec() {
        List<TilePlacement> a = MarketBoardGeometry.computeTiles(new BlockPos(0, 64, 0), Facing.SOUTH, MarketBoardSize.SIZE_2X2);
        List<TilePlacement> b = MarketBoardGeometry.computeTiles(new BlockPos(1, 64, 0), Facing.SOUTH, MarketBoardSize.SIZE_2X2);
        List<TilePlacement> c = MarketBoardGeometry.computeTiles(new BlockPos(2, 64, 0), Facing.SOUTH, MarketBoardSize.SIZE_2X2);
        assertTrue(MarketBoardGeometry.airOverlaps(a, b));
        assertFalse(MarketBoardGeometry.airOverlaps(a, c));

        assertTrue(MarketBoardGeometry.isDisallowedWorld("fugu_raid"));
        assertTrue(MarketBoardGeometry.isDisallowedWorld("fugu_raid_01"));
        assertTrue(MarketBoardGeometry.isDisallowedWorld("fugu_raid1"));
        assertTrue(MarketBoardGeometry.isDisallowedWorld("fugu_raid-2"));
        assertTrue(MarketBoardGeometry.isDisallowedWorld(""));
        assertFalse(MarketBoardGeometry.isDisallowedWorld("world"));
        assertFalse(MarketBoardGeometry.isDisallowedWorld("world_nether"));

        List<Integer> ids = List.of(101, 102, 103, 104);
        String encoded = MarketBoardGeometry.encodeMapIds(ids);
        assertEquals("101,102,103,104", encoded);
        assertEquals(ids, MarketBoardGeometry.decodeMapIds(encoded));

        BoardRecord rec = new BoardRecord(
                "abcd1234-0000-0000-0000-000000000001",
                UUID.randomUUID(),
                "world",
                0, 64, 0,
                Facing.SOUTH,
                MarketBoardSize.SIZE_4X4,
                "fugu",
                "1H",
                "LINE",
                false,
                ids,
                1000L,
                2000L);
        assertEquals("FUGU", rec.instrument());
        assertEquals("1h", rec.timeframe());
        assertEquals("line", rec.chartStyle());
        assertEquals("abcd1234", rec.shortId());
        assertNotNull(rec.tiles());
        assertEquals(16, rec.tiles().size());
        assertTrue(MarketBoardGeometry.distanceSquaredToBoard(rec, 2.0, 66.0, 2.0) < 10.0);
    }
}
