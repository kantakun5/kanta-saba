package dev.fugu.jukebox.service;

import dev.fugu.jukebox.core.security.SafeEgressProxy;
import dev.fugu.jukebox.core.security.UrlSafety;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.store.LibraryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

class CoverAndPlaceholderTest {
    @Test
    void coverNormalizerCropsAndScalesTo512SquarePngAndRejectsGarbage() throws Exception {
        BufferedImage rect = new BufferedImage(800, 400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rect.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 800, 400);
        g.setColor(Color.BLUE);
        g.fillRect(200, 0, 400, 400); // center 400x400 square is pure blue
        g.dispose();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(rect, "png", baos);

        byte[] normalized = CoverArtService.normalizeToSquarePng(baos.toByteArray(), 512);
        assertNotNull(normalized);
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(normalized));
        assertNotNull(decoded);
        assertEquals(512, decoded.getWidth());
        assertEquals(512, decoded.getHeight());
        // Center pixel must remain blue from the center crop
        Color center = new Color(decoded.getRGB(256, 256));
        assertTrue(center.getBlue() > 200 && center.getRed() < 40);

        // Non-image garbage rejected
        assertNull(CoverArtService.normalizeToSquarePng("not an image".getBytes(), 512));
    }

    @Test
    void coverNormalizerRejectsDecompressionBombDimensionsBeforePixelDecode_JB25() throws Exception {
        // Tiny valid-IHDR PNG declaring 20000x20000 pixels (~1.6 GB if decoded) -> rejected pre-decode!
        byte[] hugeHeaderPng = buildFakeDimensionPng(20_000, 20_000);
        assertTrue(hugeHeaderPng.length < 256);
        assertNull(CoverArtService.normalizeToSquarePng(hugeHeaderPng, 512));

        // 4096x4096 = 16,777,216 pixels > 16,000,000 pixel cap -> rejected pre-decode!
        byte[] pixelCapPng = buildFakeDimensionPng(4096, 4096);
        assertNull(CoverArtService.normalizeToSquarePng(pixelCapPng, 512));

        // 5000x100 exceeds 4096 dimension cap -> rejected pre-decode!
        byte[] widePng = buildFakeDimensionPng(5000, 100);
        assertNull(CoverArtService.normalizeToSquarePng(widePng, 512));
    }

    @Test
    void coverArtServiceFailsClosedWithoutEgressProxyAndAbortsOnExpiredDeadlineOrCancel_JB22_JB25(@TempDir Path tempDir) throws Exception {
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        AtomicInteger dnsCalls = new AtomicInteger(0);
        UrlSafety.DnsResolver trackingDns = host -> {
            dnsCalls.incrementAndGet();
            return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 93, (byte) 184, (byte) 216, 34})};
        };

        // 1. Without SafeEgressProxy, remote fetch MUST fail closed without even resolving DNS or opening a direct socket
        CoverArtService noProxySvc = new CoverArtService(store, trackingDns, null);
        assertFalse(noProxySvc.hasEgressProxy());
        assertNull(noProxySvc.fetchBytesSafe("https://example.com/cover.png", "Test/1.0", 1024 * 1024));
        assertEquals(0, dnsCalls.get());

        // 2. With SafeEgressProxy constructor, proxy is configured; expired deadline or cancelled flag aborts immediately
        try (SafeEgressProxy proxy = new SafeEgressProxy(null, trackingDns, 5_000)) {
            CoverArtService proxiedSvc = new CoverArtService(store, trackingDns, proxy, null);
            assertTrue(proxiedSvc.hasEgressProxy());

            long expiredDeadline = System.currentTimeMillis() - 10L;
            AtomicBoolean notCancelled = new AtomicBoolean(false);
            long t0 = System.currentTimeMillis();
            CoverArtService.CoverStageResult r1 = proxiedSvc.resolveCoverStaged(
                    "Title", "Artist", 180_000L,
                    List.of(new CoverArtService.ThumbnailInfo("https://example.com/sq.png", 500, 500)),
                    "https://example.com/fb.png", false, expiredDeadline, notCancelled
            );
            assertFalse(r1.present());
            assertTrue(System.currentTimeMillis() - t0 < 500L);
            assertEquals(0, dnsCalls.get());

            AtomicBoolean cancelled = new AtomicBoolean(true);
            CoverArtService.CoverStageResult r2 = proxiedSvc.resolveCoverStaged(
                    "Title", "Artist", 180_000L,
                    List.of(new CoverArtService.ThumbnailInfo("https://example.com/sq.png", 500, 500)),
                    "https://example.com/fb.png", false, System.currentTimeMillis() + 30_000L, cancelled
            );
            assertFalse(r2.present());
            assertEquals(0, dnsCalls.get());
        }
    }

    private static byte[] buildFakeDimensionPng(int width, int height) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        // PNG signature
        dos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        // IHDR chunk (13 bytes payload)
        ByteArrayOutputStream ihdr = new ByteArrayOutputStream();
        DataOutputStream idos = new DataOutputStream(ihdr);
        idos.writeInt(width);
        idos.writeInt(height);
        idos.writeByte(8); // bit depth
        idos.writeByte(2); // color type RGB
        idos.writeByte(0); // compression
        idos.writeByte(0); // filter
        idos.writeByte(0); // interlace
        writePngChunk(dos, "IHDR", ihdr.toByteArray());
        writePngChunk(dos, "IEND", new byte[0]);
        dos.flush();
        return baos.toByteArray();
    }

    private static void writePngChunk(DataOutputStream dos, String type, byte[] data) throws Exception {
        dos.writeInt(data.length);
        byte[] typeBytes = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        dos.write(typeBytes);
        dos.write(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        dos.writeInt((int) crc.getValue());
    }

    @Test
    void placeholderExpansionBytecodeIsValidClassWithRequiredMethods() {
        byte[] bytes = TabAndPlaceholderHook.buildExpansionBytecode();
        assertTrue(bytes.length > 100);
        ClassModel model = ClassFile.of().parse(bytes);
        assertEquals("dev/fugu/jukebox/service/FuguJukeboxPapiExpansion", model.thisClass().asInternalName());
        assertTrue(model.superclass().isPresent());
        assertEquals(
                "me/clip/placeholderapi/expansion/PlaceholderExpansion",
                model.superclass().get().asInternalName()
        );
        Set<String> methodNames = model.methods().stream()
                .map(m -> m.methodName().stringValue())
                .collect(Collectors.toSet());
        assertTrue(methodNames.contains("<init>"));
        assertTrue(methodNames.contains("getIdentifier"));
        assertTrue(methodNames.contains("getAuthor"));
        assertTrue(methodNames.contains("getVersion"));
        assertTrue(methodNames.contains("persist"));
        assertTrue(methodNames.contains("onRequest"));
        assertTrue(methodNames.contains("onPlaceholderRequest"));
    }
}
