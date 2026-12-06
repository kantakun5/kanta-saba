package dev.fugu.potions.alchemy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.potions.PotionResourcePackService;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Vec3;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AlchemyFurnaceGeometryTest {

    @Test
    void allFourFacingsMaintainRightHandedBasisAndRoundtripTransforms() {
        BlockPos origin = new BlockPos(10, 64, -20);
        for (Facing f : Facing.values()) {
            // Right-handed: right x up = normal -> (-rightZ, 0, rightX) == (modX, 0, modZ)
            assertEquals(f.modX(), -f.rightZ(), "right x up != normal X for " + f);
            assertEquals(f.modZ(), f.rightX(), "right x up != normal Z for " + f);

            Vec3 local = new Vec3(-0.3125d, 1.48d, 0.03125d);
            Vec3 world = AlchemyFurnaceGeometry.localToWorld(origin, f, local.x(), local.y(), local.z());
            Vec3 roundtrip = AlchemyFurnaceGeometry.worldToLocal(origin, f, world);
            assertEquals(local.x(), roundtrip.x(), 1e-9);
            assertEquals(local.y(), roundtrip.y(), 1e-9);
            assertEquals(local.z(), roundtrip.z(), 1e-9);
        }
    }

    @Test
    void footprintSupportFloorAndRequiredAirAreExactAndDisjoint() {
        BlockPos origin = new BlockPos(0, 64, 0);
        for (Facing f : Facing.values()) {
            List<BlockPos> footprint = AlchemyFurnaceGeometry.footprint(origin, f);
            List<BlockPos> support = AlchemyFurnaceGeometry.supportFloor(origin, f);
            List<BlockPos> requiredAir = AlchemyFurnaceGeometry.requiredAir(origin, f);

            assertEquals(4, Set.copyOf(footprint).size());
            assertEquals(4, Set.copyOf(support).size());
            assertEquals(8, Set.copyOf(requiredAir).size());
            for (BlockPos bp : footprint) {
                assertEquals(origin.y(), bp.y());
                assertTrue(requiredAir.contains(bp));
                assertTrue(requiredAir.contains(bp.offset(0, 1, 0)));
                assertTrue(support.contains(bp.offset(0, -1, 0)));
            }
            Set<BlockPos> airSet = new HashSet<>(requiredAir);
            for (BlockPos s : support) {
                assertFalse(airSet.contains(s));
            }
        }
    }

    @Test
    void lookDirectionOppositeYawAndAnchorPositionsMatchDesignSpec() {
        assertEquals(Facing.NORTH, Facing.fromLookDirection(0.0d, 1.0d));
        assertEquals(Facing.SOUTH, Facing.fromLookDirection(0.0d, -1.0d));
        assertEquals(Facing.WEST, Facing.fromLookDirection(1.0d, 0.0d));
        assertEquals(Facing.EAST, Facing.fromLookDirection(-1.0d, 0.0d));

        assertEquals(0.0f, Facing.NORTH.opposite().yawDegrees());
        assertEquals(180.0f, Facing.SOUTH.opposite().yawDegrees());
        assertEquals(90.0f, Facing.EAST.opposite().yawDegrees());
        assertEquals(-90.0f, Facing.WEST.opposite().yawDegrees());

        assertEquals(Facing.NORTH, Facing.parse("north"));
        assertNull(Facing.parse("invalid"));

        BlockPos origin = new BlockPos(100, 70, -50);
        Facing f = Facing.SOUTH;
        Vec3 centerBase = AlchemyFurnaceGeometry.centerBase(origin, f);
        assertEquals(101.0d, centerBase.x(), 1e-9);
        assertEquals(70.0d, centerBase.y(), 1e-9);
        assertEquals(-49.0d, centerBase.z(), 1e-9);

        Vec3 body = AlchemyFurnaceGeometry.displayBodyPos(origin, f);
        assertEquals(70.50d, body.y(), 1e-9);

        Vec3 mouth = AlchemyFurnaceGeometry.cauldronMouthWorld(origin, f);
        assertEquals(101.0d - 0.3125d, mouth.x(), 1e-9);
        assertEquals(71.15625d, mouth.y(), 1e-9);
        assertEquals(-49.0d + 0.03125d, mouth.z(), 1e-9);

        assertEquals(71.48d, AlchemyFurnaceGeometry.floatingItemPos(origin, f).y(), 1e-9);
        assertEquals(70.98d, AlchemyFurnaceGeometry.ladlePos(origin, f).y(), 1e-9);
        assertEquals(72.38d, AlchemyFurnaceGeometry.hologramPos(origin, f).y(), 1e-9);
        assertEquals(70.0d, AlchemyFurnaceGeometry.hitboxPos(origin, f).y(), 1e-9);
        assertEquals(centerBase, AlchemyFurnaceGeometry.hitboxPos(origin, f));

        // G2-R4 invariant: ladle bowl bottom < liquid surface < ladle handle top < stir floating items < hologram
        double ladleBowlBottomY = AlchemyFurnaceGeometry.LADLE_LOCAL_Y
                - ((8.0d - 2.60d) / 16.0d) * AlchemyFurnaceVisuals.LADLE_SCALE;
        double ladleHandleTopY = AlchemyFurnaceGeometry.LADLE_LOCAL_Y
                + ((20.50d - 8.0d) / 16.0d) * AlchemyFurnaceVisuals.LADLE_SCALE;
        double stirItemMinY = AlchemyFurnaceGeometry.FLOATING_ITEM_LOCAL_Y + 0.40d - 0.04d;
        double stirItemMaxY = AlchemyFurnaceGeometry.FLOATING_ITEM_LOCAL_Y + 0.40d + 0.04d;
        assertTrue(ladleBowlBottomY < AlchemyFurnaceGeometry.CAULDRON_LIQUID_LOCAL_Y,
                "ladle bowl bottom must dip below liquid surface");
        assertTrue(AlchemyFurnaceGeometry.CAULDRON_LIQUID_LOCAL_Y < ladleHandleTopY,
                "ladle handle must extend above liquid surface");
        assertTrue(ladleHandleTopY + 0.35d < stirItemMinY,
                "stirring floating items must stay clearly above ladle handle top");
        assertTrue(stirItemMaxY + 0.30d < AlchemyFurnaceGeometry.HOLOGRAM_LOCAL_Y,
                "hologram must clear stirring floating items by >= 0.30m");

        BlockPos clickedFloor = new BlockPos(10, 63, 20);
        List<BlockPos> candidates = AlchemyFurnaceGeometry.candidateOrigins(clickedFloor, f);
        assertEquals(4, Set.copyOf(candidates).size());
        for (BlockPos candidate : candidates) {
            assertTrue(AlchemyFurnaceGeometry.footprint(candidate, f).contains(clickedFloor.offset(0, 1, 0)));
        }
    }

    @Test
    void resourcePackServiceResolvesPortsAndHostsZipOverHttp(@TempDir Path tempDir) throws IOException {
        assertEquals(8169, PotionResourcePackService.resolvePort(0, 1123));
        assertEquals(8269, PotionResourcePackService.resolvePort(0, 1124));
        assertEquals(8369, PotionResourcePackService.resolvePort(0, 1125));
        assertEquals(8169, PotionResourcePackService.resolvePort(0, 25565));
        assertEquals(9001, PotionResourcePackService.resolvePort(9001, 1123));
        assertEquals(
                UUID.nameUUIDFromBytes("fugu-potions-pack-v1".getBytes(StandardCharsets.UTF_8)),
                PotionResourcePackService.PACK_ID);
        assertEquals(
                "https://play.example.com/packs/FuguPotions3D.zip",
                PotionResourcePackService.joinUrl("https://play.example.com/packs/", "FuguPotions3D.zip"));

        Path zipPath = tempDir.resolve("FuguPotions3D.zip");
        byte[] payload = "PK\u0003\u0004dummy-potions-3d".getBytes(StandardCharsets.UTF_8);
        Files.write(zipPath, payload);

        PotionResourcePackService svc = new PotionResourcePackService(null, Logger.getLogger("test"));
        try (ServerSocket occupied = new ServerSocket(0)) {
            int busyPort = occupied.getLocalPort();
            svc.startWith(
                    zipPath,
                    busyPort,
                    1124,
                    "http://127.0.0.1:" + busyPort,
                    "/FuguPotions3D.zip",
                    "Test",
                    false);
            assertTrue(svc.enabled());
            assertTrue(svc.boundPort() > 0 && svc.boundPort() != busyPort);
            assertEquals(PotionResourcePackService.toHex(PotionResourcePackService.sha1(payload)), svc.sha1Hex());

            URI uri = URI.create("http://127.0.0.1:" + svc.boundPort() + "/FuguPotions3D.zip");
            HttpURLConnection getConn = (HttpURLConnection) uri.toURL().openConnection();
            getConn.setRequestMethod("GET");
            assertEquals(200, getConn.getResponseCode());
            assertEquals("application/zip", getConn.getHeaderField("Content-Type"));
            assertArrayEquals(payload, getConn.getInputStream().readAllBytes());
            getConn.disconnect();

            HttpURLConnection postConn = (HttpURLConnection) uri.toURL().openConnection();
            postConn.setRequestMethod("POST");
            assertEquals(405, postConn.getResponseCode());
            postConn.disconnect();
        } finally {
            svc.stop();
        }
        assertFalse(svc.enabled());
    }
}
