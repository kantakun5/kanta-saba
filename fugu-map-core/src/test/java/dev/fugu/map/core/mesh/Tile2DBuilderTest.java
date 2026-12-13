package dev.fugu.map.core.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class Tile2DBuilderTest {

    private final Tile2DBuilder builder = new Tile2DBuilder();

    /** y <= surfaceY(x,z) なら固体、それ以外空気。 */
    private static Tile2DBuilder.BlockProbe heightProbe(java.util.function.BiFunction<Integer, Integer, Integer> surface,
                                                         int rgb) {
        return (x, y, z) -> y <= surface.apply(x, z)
                ? Tile2DBuilder.ProbeCell.solid(rgb)
                : Tile2DBuilder.ProbeCell.air();
    }

    @Test
    void surfaceFlatElevationAndColor() {
        var probe = heightProbe((x, z) -> 10, 0xFF0000);
        var tile = builder.buildSurface(probe, 0, 20);
        assertEquals(256, tile.colorsRgb().length);
        assertEquals(10, tile.surfaceYAt(0, 0));
        assertEquals(10, tile.surfaceYAt(15, 15));
        assertEquals(127, tile.elevationAt(7, 7)); // 10*255/20
        assertEquals(255, tile.shadeAt(7, 7));
        assertEquals(0xFF0000, tile.colorRgbAt(7, 7));
    }

    @Test
    void surfaceSlopeElevationShading() {
        var probe = heightProbe((x, z) -> x, 0xFF0000);
        var tile = builder.buildSurface(probe, 0, 15);
        assertEquals(0, tile.elevationAt(0, 7));
        assertEquals(255, tile.elevationAt(15, 7));
        assertEquals(119, tile.elevationAt(7, 7)); // 7*255/15 = 119
        // 内部: east-west 差 34 -> gradient 17 -> shade 238 -> 赤 238。
        assertEquals(238, tile.shadeAt(7, 7));
        assertEquals(0xEE0000, tile.colorRgbAt(7, 7));
        // 左端: west は clamp で自身 -> 差 17 -> gradient 8 -> shade 247。
        assertEquals(247, tile.shadeAt(0, 7));
    }

    @Test
    void biomeTintMultipliesOnlyWhenTinted() {
        Tile2DBuilder.BlockProbe tinted = (x, y, z) -> y <= 5
                ? Tile2DBuilder.ProbeCell.solid(0x00FF00, 0xFF8000, true)
                : Tile2DBuilder.ProbeCell.air();
        var tile = builder.buildSurface(tinted, 0, 10);
        assertEquals(0x008000, tile.colorRgbAt(3, 3));
        assertEquals(0x008000, Tile2DBuilder.multiplyRgb(0x00FF00, 0xFF8000));

        Tile2DBuilder.BlockProbe plain = (x, y, z) -> y <= 5
                ? Tile2DBuilder.ProbeCell.solid(0x00FF00, 0xFF8000, false)
                : Tile2DBuilder.ProbeCell.air();
        assertEquals(0x00FF00, builder.buildSurface(plain, 0, 10).colorRgbAt(3, 3));
    }

    @Test
    void surfaceIgnoresNonOpaqueAboveOpaque() {
        Tile2DBuilder.BlockProbe probe = (x, y, z) -> {
            if (y == 12) {
                return Tile2DBuilder.ProbeCell.nonOpaque(0x0000FF);
            }
            if (y <= 10) {
                return Tile2DBuilder.ProbeCell.solid(0xFF0000);
            }
            return Tile2DBuilder.ProbeCell.air();
        };
        var tile = builder.buildSurface(probe, 0, 20);
        assertEquals(10, tile.surfaceYAt(0, 0));
        assertEquals(0xFF0000, tile.colorRgbAt(0, 0));
    }

    @Test
    void surfaceFallsBackToNonOpaqueWhenNoOpaque() {
        Tile2DBuilder.BlockProbe probe = (x, y, z) -> y == 4
                ? Tile2DBuilder.ProbeCell.nonOpaque(0x0000FF)
                : Tile2DBuilder.ProbeCell.air();
        var tile = builder.buildSurface(probe, 0, 20);
        assertEquals(4, tile.surfaceYAt(0, 0));
        assertEquals(0x0000FF, tile.colorRgbAt(0, 0));
    }

    @Test
    void caveNetherScansDownThroughRoofAndCavityToFloor() {
        // 屋根固体 100..127 / 空洞 61..99 / 床固体 ..60
        Tile2DBuilder.BlockProbe probe = (x, y, z) -> {
            if (y >= 100) {
                return Tile2DBuilder.ProbeCell.solid(0x808080);
            }
            if (y <= 60) {
                return Tile2DBuilder.ProbeCell.solid(0xFF0000);
            }
            return Tile2DBuilder.ProbeCell.air();
        };
        var tile = builder.buildCaveNether(probe, 0, 127);
        assertEquals(60, tile.surfaceYAt(8, 8));
        assertEquals(0xFF0000, tile.colorRgbAt(8, 8));
        assertEquals(120, tile.elevationAt(8, 8)); // 60*255/127 = 120
    }

    @Test
    void caveSingleAirGapDoesNotCountAsCavity() {
        // 屋根 ..127 固体 / y=99 空気1つ / 床固体 ..98。
        // 空洞として採用されず、全走査後フォールバック y=64 固体が選ばれる。
        Tile2DBuilder.BlockProbe probe = (x, y, z) -> y == 99
                ? Tile2DBuilder.ProbeCell.air()
                : Tile2DBuilder.ProbeCell.solid(0x00FF00);
        var tile = builder.buildCaveNether(probe, 0, 127);
        assertEquals(64, tile.surfaceYAt(0, 0));
        assertEquals(0x00FF00, tile.colorRgbAt(0, 0));
    }

    @Test
    void caveAllSolidFallbackIsY64() {
        Tile2DBuilder.BlockProbe probe = (x, y, z) -> Tile2DBuilder.ProbeCell.solid(0x123456);
        var tile = builder.buildCaveNether(probe, 0, 127);
        assertEquals(64, tile.surfaceYAt(5, 5));
        assertEquals(0x123456, tile.colorRgbAt(5, 5));
    }

    @Test
    void caveFallbackFindsNearestSolidBelowGapAt64() {
        Tile2DBuilder.BlockProbe probe = (x, y, z) -> y == 64
                ? Tile2DBuilder.ProbeCell.air()
                : Tile2DBuilder.ProbeCell.solid(0xABCDEF);
        // y=64 の空気1ブロックは空洞扱いにならず、走査後最近傍フォールバックで 63。
        var tile = builder.buildCaveNether(probe, 0, 127);
        assertEquals(63, tile.surfaceYAt(0, 0));
    }

    @Test
    void caveScanStartIsMin122MaxY() {
        Tile2DBuilder.BlockProbe probe = heightProbe((x, z) -> 50, 0xFF00FF);
        var tile = builder.buildCaveNether(probe, 0, 80);
        // maxY=80 から走査し空気 51..80 を抜けて床 50 を採用。
        assertEquals(50, tile.surfaceYAt(9, 9));
        assertEquals(0xFF00FF, tile.colorRgbAt(9, 9));
    }

    @Test
    void caveAllAirFallbackIsEmpty() {
        var tile = builder.buildCaveNether((x, y, z) -> Tile2DBuilder.ProbeCell.air(), 0, 127);
        assertEquals(-1, tile.surfaceYAt(0, 0));
        assertEquals(0, tile.elevationAt(0, 0));
        assertEquals(0x000000, tile.colorRgbAt(0, 0));
    }

    @Test
    void cavePerColumnIndependence() {
        // x<8 は屋根+空洞+床50、x>=8 は全固体。列ごとに結果が分かれる。
        Tile2DBuilder.BlockProbe probe = (x, y, z) -> {
            if (x >= 8) {
                return Tile2DBuilder.ProbeCell.solid(0x111111);
            }
            if (y >= 100) {
                return Tile2DBuilder.ProbeCell.solid(0x808080);
            }
            if (y <= 50) {
                return Tile2DBuilder.ProbeCell.solid(0xFF0000);
            }
            return Tile2DBuilder.ProbeCell.air();
        };
        var tile = builder.buildCaveNether(probe, 0, 127);
        assertEquals(50, tile.surfaceYAt(0, 0));
        assertEquals(64, tile.surfaceYAt(15, 0));
    }

    @Test
    void probeNeverCalledOutsideRangeAndValidation() {
        Tile2DBuilder.BlockProbe guarded = (x, y, z) -> {
            if (y < -10 || y > 30) {
                throw new AssertionError("probe out of range y=" + y);
            }
            return y <= 0 ? Tile2DBuilder.ProbeCell.solid(1) : Tile2DBuilder.ProbeCell.air();
        };
        builder.buildSurface(guarded, -10, 30);
        builder.buildCaveNether(guarded, -10, 30);
        assertThrows(IllegalArgumentException.class,
                () -> builder.buildSurface(guarded, 10, 0));
        assertThrows(IllegalArgumentException.class,
                () -> builder.build(null, 0, 10, Tile2DBuilder.Mode.SURFACE));
        assertThrows(IllegalArgumentException.class,
                () -> Tile2DBuilder.ProbeCell.solid(0x1000000));
    }

    @Test
    void constants() {
        assertEquals(122, Tile2DBuilder.NETHER_SCAN_TOP_Y);
        assertEquals(2, Tile2DBuilder.CAVE_AIR_RUN_MINIMUM);
        assertEquals(64, Tile2DBuilder.FALLBACK_Y);
    }
}
