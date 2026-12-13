package dev.fugu.map.gateway.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.map.core.mesh.BlockRenderCategory;
import dev.fugu.map.core.mesh.ChunkSectionInput;
import dev.fugu.map.core.mesh.CustomBlockOverlayInput;
import dev.fugu.map.core.mesh.CustomBlockRenderLayer;
import dev.fugu.map.core.mesh.GreedySectionMesher;
import dev.fugu.map.core.mesh.MapMesh3DCodec;
import dev.fugu.map.core.mesh.MeshBlockFacing;
import dev.fugu.map.core.mesh.PrimitiveShape;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.protocol.MapActorDeltaCodec.ActorDelta;
import dev.fugu.map.core.protocol.MapActorDeltaCodec.Frame;
import dev.fugu.map.gateway.proxy.VanillaTextureArrayPacker;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WebBundleIntegrityTest {

    private static final String EXPECTED_THREE_SHA256 =
            "8ACD07F8038B419C68744D1A94D24B26E3A203479B59640B08E557864CE928D6";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final List<String> REQUIRED_RESOURCES = List.of(
            "/web/vendor/three.module.min.js",
            "/web/vendor/THREE-LICENSE.txt",
            "/web/vendor/OrbitControls.js",
            "/web/login.html",
            "/web/assets/login.css",
            "/web/assets/login.js",
            "/web/index.html",
            "/web/assets/map.css",
            "/web/assets/codecs.js",
            "/web/assets/renderer3d.js",
            "/web/assets/renderer2d.js",
            "/web/assets/jukebox.js",
            "/web/assets/app.js"
    );

    private static final List<String> FIRST_PARTY_WEB_RESOURCES = List.of(
            "/web/login.html",
            "/web/assets/login.css",
            "/web/assets/login.js",
            "/web/index.html",
            "/web/assets/map.css",
            "/web/assets/codecs.js",
            "/web/assets/renderer3d.js",
            "/web/assets/renderer2d.js",
            "/web/assets/jukebox.js",
            "/web/assets/app.js",
            "/web/vendor/OrbitControls.js"
    );

    private static final List<String> FIRST_PARTY_JS_MODULES = List.of(
            "/web/assets/app.js",
            "/web/assets/codecs.js",
            "/web/assets/renderer3d.js",
            "/web/assets/renderer2d.js",
            "/web/assets/jukebox.js",
            "/web/assets/login.js"
    );

    private static final List<Pattern> FORBIDDEN_CDN_PATTERNS = List.of(
            Pattern.compile("https?://cdn\\.", Pattern.CASE_INSENSITIVE),
            Pattern.compile("unpkg\\.com", Pattern.CASE_INSENSITIVE),
            Pattern.compile("jsdelivr", Pattern.CASE_INSENSITIVE),
            Pattern.compile("cdnjs", Pattern.CASE_INSENSITIVE),
            Pattern.compile("fonts\\.googleapis\\.com", Pattern.CASE_INSENSITIVE),
            Pattern.compile("fonts\\.gstatic\\.com", Pattern.CASE_INSENSITIVE)
    );

    private static final List<Pattern> FORBIDDEN_XSS_CSP_PATTERNS = List.of(
            Pattern.compile("\\binnerHTML\\b"),
            Pattern.compile("\\bouterHTML\\b"),
            Pattern.compile("\\binsertAdjacentHTML\\b"),
            Pattern.compile("document\\.write"),
            Pattern.compile("\\beval\\s*\\("),
            Pattern.compile("\\bnew\\s+Function\\b"),
            Pattern.compile("<script(?![^>]*\\bsrc\\s*=)[^>]*>", Pattern.CASE_INSENSITIVE),
            Pattern.compile("<style\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bon[a-z]+\\s*=\\s*[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bstyle\\s*=\\s*[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("javascript\\s*:", Pattern.CASE_INSENSITIVE),
            Pattern.compile("https?://", Pattern.CASE_INSENSITIVE)
    );

    @Test
    void vendorThreeSha256MatchesPinnedBundleAndResourcesExist() throws IOException, NoSuchAlgorithmException {
        for (String path : REQUIRED_RESOURCES) {
            try (InputStream in = WebBundleIntegrityTest.class.getResourceAsStream(path)) {
                assertNotNull(in, "missing web resource: " + path);
                byte[] bytes = in.readAllBytes();
                assertTrue(bytes.length > 0, "empty web resource: " + path);
            }
        }

        byte[] threeBytes = readResourceBytes("/web/vendor/three.module.min.js");
        String sha256 = HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(threeBytes));
        assertEquals(EXPECTED_THREE_SHA256, sha256, "three.module.min.js SHA-256 mismatch");

        String orbitControls = readResourceText("/web/vendor/OrbitControls.js");
        assertTrue(orbitControls.contains("from './three.module.min.js';"),
                "OrbitControls must use relative import ./three.module.min.js");
        assertFalse(orbitControls.contains("from 'three'"),
                "OrbitControls must not use bare 'three' specifier");
    }

    @Test
    void strictCspAndNoExternalCdnOrDangerousDomSinks() throws IOException {
        for (String path : REQUIRED_RESOURCES) {
            if (path.endsWith(".txt")) {
                continue;
            }
            String content = readResourceText(path);
            for (Pattern cdn : FORBIDDEN_CDN_PATTERNS) {
                assertFalse(cdn.matcher(content).find(),
                        "Forbidden external CDN pattern " + cdn.pattern() + " in " + path);
            }
        }

        for (String path : FIRST_PARTY_WEB_RESOURCES) {
            String content = readResourceText(path);
            for (Pattern bad : FORBIDDEN_XSS_CSP_PATTERNS) {
                assertFalse(bad.matcher(content).find(),
                        "Forbidden CSP/XSS pattern " + bad.pattern() + " in " + path);
            }
        }
    }

    @Test
    void allFirstPartyJsModulesPassNodeSyntaxCheck(@TempDir Path tempDir) throws Exception {
        for (String resPath : FIRST_PARTY_JS_MODULES) {
            String base = resPath.substring(resPath.lastIndexOf('/') + 1).replace(".js", ".mjs");
            Path tmp = tempDir.resolve(base);
            Files.writeString(tmp, readResourceText(resPath), StandardCharsets.UTF_8);
            Process proc = new ProcessBuilder("node", "--check", tmp.toString())
                    .redirectErrorStream(true)
                    .start();
            String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(proc.waitFor(15, TimeUnit.SECONDS), "node --check timed out for " + resPath);
            assertEquals(0, proc.exitValue(), "node --check failed for " + resPath + ": " + out);
        }
    }

    @Test
    void vanillaTextureArrayPackerMatchesWebRendererContract() throws Exception {
        VanillaTextureArrayPacker.PackedTextureArray packed = new VanillaTextureArrayPacker().build(null);
        assertEquals(16, packed.tileSize());
        assertTrue(packed.layerCount() > 0);
        assertEquals(packed.tileSize() * packed.tileSize() * 4 * packed.layerCount(), packed.rgbaBytes().length);

        JsonNode manifest = MAPPER.readTree(packed.manifestJson());
        assertEquals(16, manifest.get("tileSize").asInt());
        assertEquals(packed.layerCount(), manifest.get("layerCount").asInt());
        assertTrue(manifest.has("layers") && manifest.get("layers").isObject());
        assertEquals(0, manifest.get("layers").get("0").asInt());
        int stoneId = VanillaTextureArrayPacker.textureLayerIdForBlock("stone");
        assertTrue(manifest.get("layers").has(String.valueOf(stoneId)));
    }

    @Test
    void codecsJsMatchesJavaFm3dFma2AndStripRotationViaNode(@TempDir Path tempDir) throws Exception {
        Path codecsPath = tempDir.resolve("codecs.mjs");
        Files.writeString(codecsPath, readResourceText("/web/assets/codecs.js"), StandardCharsets.UTF_8);

        String shaHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        ChunkSectionInput section = ChunkSectionInput.builder()
                .set(1, 2, 3, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 7, 0x3A7D44)
                .set(2, 2, 3, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 7, 0x3A7D44)
                .set(5, 4, 6, BlockRenderCategory.TRANSLUCENT, PrimitiveShape.NONE, 12, 0x247870)
                .set(8, 1, 8, BlockRenderCategory.PRIMITIVE_SHAPE, PrimitiveShape.STAIR, 3, 0xFFFFFF)
                .set(10, 1, 10, BlockRenderCategory.CROSS_QUAD, PrimitiveShape.NONE, 19, 0x4E7A38)
                .addOverlay(new CustomBlockOverlayInput(4, 5, 6, MeshBlockFacing.EAST, (byte) 5,
                        shaHex, 32, CustomBlockRenderLayer.CUTOUT, 11))
                .build();
        GreedySectionMesher.Result meshed = new GreedySectionMesher().mesh(section);
        MapMesh3DCodec.Payload fm3dPayload = MapMesh3DCodec.payloadOf(-7, 2, 13, 99, meshed);
        byte[] fm3dBytes = MapMesh3DCodec.encode(fm3dPayload);

        byte[] fm3dZipBomb = buildRawFm3d(-7, 2, 13, 99, new byte[MapMesh3DCodec.MAX_DECOMPRESSED_BYTES + 1]);
        byte[] fm3dInnerTrailing = buildRawFm3d(-7, 2, 13, 99, new byte[21]);

        UUID u1 = UUID.fromString("11111111-2222-3333-4444-555555555555");
        UUID u2 = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        ActorDelta a1 = new ActorDelta(u1, -128.5f, 64.25f, 512.75f, 64, 128, 192,
                MapActorDeltaCodec.FLAG_SNEAKING | MapActorDeltaCodec.FLAG_SLIM_SKIN | 0x0600,
                42, 180, 777);
        ActorDelta a2 = ActorDelta.of(u2, 0f, 70f, -15f, -90f, 45f, 180f,
                MapActorDeltaCodec.FLAG_SWIMMING | 0x0100, 3, 0.5f, 12);
        Frame fma2Frame = new Frame(1_700_000_123_456L, 0x1122334455667788L, List.of(a1, a2));
        byte[] fma2Bytes = MapActorDeltaCodec.encode(fma2Frame);

        List<String> hashSamples = List.of("world", "world_nether", "world_the_end", "", "日本語_world_123");

        var inputJson = MAPPER.createObjectNode();
        inputJson.put("codecsUri", codecsPath.toUri().toString());
        inputJson.put("fm3dB64", Base64.getEncoder().encodeToString(fm3dBytes));
        inputJson.put("fm3dZipBombB64", Base64.getEncoder().encodeToString(fm3dZipBomb));
        inputJson.put("fm3dInnerTrailingB64", Base64.getEncoder().encodeToString(fm3dInnerTrailing));
        inputJson.put("fma2B64", Base64.getEncoder().encodeToString(fma2Bytes));
        inputJson.set("hashSamples", MAPPER.valueToTree(hashSamples));

        Path runnerPath = tempDir.resolve("verify.mjs");
        String script = """
                import { readFileSync } from 'node:fs';
                const input = JSON.parse(readFileSync(0, 'utf8'));
                const c = await import(input.codecsUri);
                const fm3dBuf = Buffer.from(input.fm3dB64, 'base64');
                const fma2Buf = Buffer.from(input.fma2B64, 'base64');
                const fm3d = await c.decodeFm3d(fm3dBuf);
                const fma2 = c.decodeFma2(fma2Buf);
                const stripMatrix = [];
                for (let f = 0; f < 6; f++) {
                  const row = [];
                  for (let w = 0; w < 6; w++) row.push(c.stripIndexForWorldDirection(f, w));
                  stripMatrix.push(row);
                }
                const normals = [];
                for (let d = 0; d < 6; d++) {
                  const v = c.quadToWorldVertices(
                    { direction: d, plane: 4, u: 2, v: 3, width: 3, height: 2, ao0: 0, ao1: 1, ao2: 2, ao3: 3 },
                    fm3d.chunkX, fm3d.sectionY, fm3d.chunkZ
                  );
                  const p = v.positions;
                  const e1 = [p[3] - p[0], p[4] - p[1], p[5] - p[2]];
                  const e2 = [p[6] - p[0], p[7] - p[1], p[8] - p[2]];
                  const nx = e1[1] * e2[2] - e1[2] * e2[1];
                  const ny = e1[2] * e2[0] - e1[0] * e2[2];
                  const nz = e1[0] * e2[1] - e1[1] * e2[0];
                  const len = Math.hypot(nx, ny, nz);
                  normals.push([Math.round(nx / len), Math.round(ny / len), Math.round(nz / len)]);
                }
                async function expectAsyncThrows(fn) {
                  try { await fn(); return false; } catch (_e) { return true; }
                }
                function expectThrows(fn) {
                  try { fn(); return false; } catch (_e) { return true; }
                }
                const zipBombRejected = await expectAsyncThrows(() => c.decodeFm3d(Buffer.from(input.fm3dZipBombB64, 'base64')));
                const outerTrailingRejected = await expectAsyncThrows(() => c.decodeFm3d(Buffer.concat([fm3dBuf, Buffer.from([1])])));
                const innerTrailingRejected = await expectAsyncThrows(() => c.decodeFm3d(Buffer.from(input.fm3dInnerTrailingB64, 'base64')));
                const fma2BadMagicRejected = expectThrows(() => {
                  const b = Buffer.from(fma2Buf);
                  b[0] = 0x00;
                  c.decodeFma2(b);
                });
                const fma2TruncatedRejected = expectThrows(() => c.decodeFma2(fma2Buf.subarray(0, 12)));
                const fma2TrailingRejected = expectThrows(() => c.decodeFma2(Buffer.concat([fma2Buf, Buffer.from([1])])));
                const fma2NanRejected = expectThrows(() => {
                  const b = Buffer.from(fma2Buf);
                  b.writeFloatBE(Number.NaN, 25 + 16);
                  c.decodeFma2(b);
                });
                const fma2OversizeRejected = expectThrows(() => {
                  const b = Buffer.alloc(131073, 0);
                  b.writeUInt32BE(0x464d4132, 0);
                  b[4] = 1;
                  c.decodeFma2(b);
                });
                const hashes = input.hashSamples.map((s) => c.javaStringHash32(s));
                const serializeTpl = (t) => t ? {
                  shape: t.shape,
                  category: t.category,
                  textureLayerId: t.textureLayerId,
                  biomeColorRgb: t.biomeColorRgb,
                  ao0: t.ao0,
                  ao1: t.ao1,
                  ao2: t.ao2,
                  ao3: t.ao3,
                  vertices: Array.from(t.vertices),
                } : null;
                console.log(JSON.stringify({
                  fm3d: {
                    chunkX: fm3d.chunkX,
                    sectionY: fm3d.sectionY,
                    chunkZ: fm3d.chunkZ,
                    sectionRev: fm3d.sectionRev,
                    opaqueCount: fm3d.opaqueQuads.length,
                    translucentCount: fm3d.translucentQuads.length,
                    overlayCount: fm3d.customBlockOverlays.length,
                    primitiveCount: fm3d.primitiveQuads.length,
                    crossCount: fm3d.crossQuads.length,
                    firstOpaque: fm3d.opaqueQuads[0],
                    firstTranslucent: fm3d.translucentQuads[0],
                    firstOverlay: fm3d.customBlockOverlays[0],
                    firstPrimitive: serializeTpl(fm3d.primitiveQuads[0]),
                    firstCross: serializeTpl(fm3d.crossQuads[0]),
                  },
                  fma2: {
                    frameTimeMs: fma2.frameTimeMs,
                    worldHashHex: BigInt.asUintN(64, fma2.worldHash).toString(16),
                    actors: fma2.actors,
                  },
                  stripMatrix,
                  normals,
                  hashes,
                  errors: {
                    zipBombRejected,
                    outerTrailingRejected,
                    innerTrailingRejected,
                    fma2BadMagicRejected,
                    fma2TruncatedRejected,
                    fma2TrailingRejected,
                    fma2NanRejected,
                    fma2OversizeRejected,
                  },
                }));
                """;
        Files.writeString(runnerPath, script, StandardCharsets.UTF_8);

        ProcessBuilder pb = new ProcessBuilder("node", runnerPath.toString());
        pb.redirectErrorStream(false);
        Process proc = pb.start();
        try (OutputStream os = proc.getOutputStream()) {
            os.write(MAPPER.writeValueAsBytes(inputJson));
        }
        String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(proc.waitFor(20, TimeUnit.SECONDS), "node process timed out");
        assertEquals(0, proc.exitValue(), "node exited with error: " + stderr);

        JsonNode root = MAPPER.readTree(stdout);
        JsonNode fm3dNode = root.get("fm3d");
        assertEquals(-7, fm3dNode.get("chunkX").asInt());
        assertEquals(2, fm3dNode.get("sectionY").asInt());
        assertEquals(13, fm3dNode.get("chunkZ").asInt());
        assertEquals(99, fm3dNode.get("sectionRev").asInt());
        assertEquals(fm3dPayload.opaqueQuads().size(), fm3dNode.get("opaqueCount").asInt());
        assertEquals(fm3dPayload.translucentQuads().size(), fm3dNode.get("translucentCount").asInt());
        assertEquals(fm3dPayload.customBlockOverlays().size(), fm3dNode.get("overlayCount").asInt());
        assertEquals(fm3dPayload.primitiveQuads().size(), fm3dNode.get("primitiveCount").asInt());
        assertEquals(fm3dPayload.crossQuads().size(), fm3dNode.get("crossCount").asInt());

        assertQuadEquals(fm3dPayload.opaqueQuads().get(0), fm3dNode.get("firstOpaque"));
        assertQuadEquals(fm3dPayload.translucentQuads().get(0), fm3dNode.get("firstTranslucent"));
        assertTemplateEquals(fm3dPayload.primitiveQuads().get(0), fm3dNode.get("firstPrimitive"));
        assertTemplateEquals(fm3dPayload.crossQuads().get(0), fm3dNode.get("firstCross"));

        JsonNode jsOverlay = fm3dNode.get("firstOverlay");
        assertEquals(4, jsOverlay.get("x").asInt());
        assertEquals(5, jsOverlay.get("y").asInt());
        assertEquals(6, jsOverlay.get("z").asInt());
        assertEquals(MeshBlockFacing.EAST.id(), jsOverlay.get("facing").asInt());
        assertEquals(5, jsOverlay.get("stateByte").asInt());
        assertEquals(shaHex, jsOverlay.get("textureSha256").asText());
        assertEquals(32, jsOverlay.get("resolution").asInt());
        assertEquals(CustomBlockRenderLayer.CUTOUT.ordinalValue(), jsOverlay.get("renderLayer").asInt());
        assertEquals(11, jsOverlay.get("lightLevel").asInt());

        JsonNode fma2Node = root.get("fma2");
        assertEquals(fma2Frame.frameTimeMs(), fma2Node.get("frameTimeMs").asLong());
        assertEquals(Long.toHexString(fma2Frame.worldHash()), fma2Node.get("worldHashHex").asText());
        assertEquals(2, fma2Node.get("actors").size());

        JsonNode jsA1 = fma2Node.get("actors").get(0);
        assertEquals(u1.toString(), jsA1.get("uuid").asText());
        assertEquals(-128.5, jsA1.get("x").asDouble(), 1e-5);
        assertEquals(64.25, jsA1.get("y").asDouble(), 1e-5);
        assertEquals(512.75, jsA1.get("z").asDouble(), 1e-5);
        assertEquals(64, jsA1.get("yawQuantized").asInt());
        assertEquals(128, jsA1.get("pitchQuantized").asInt());
        assertEquals(192, jsA1.get("headYawQuantized").asInt());
        assertEquals(a1.flags(), jsA1.get("flags").asInt());
        assertTrue(jsA1.get("flagBits").get("inParty").asBoolean());
        assertTrue(jsA1.get("flagBits").get("self").asBoolean());
        assertFalse(jsA1.get("flagBits").get("approximate").asBoolean());
        assertEquals(42, jsA1.get("motionShortId").asInt());
        assertEquals(180, jsA1.get("motionProgress").asInt());
        assertEquals(777, jsA1.get("heldItemShortId").asInt());

        JsonNode jsA2 = fma2Node.get("actors").get(1);
        assertEquals(u2.toString(), jsA2.get("uuid").asText());
        assertTrue(jsA2.get("flagBits").get("approximate").asBoolean());
        assertEquals(MapActorDeltaCodec.dequantizeAngle(a2.yawQuantized()),
                jsA2.get("yawDeg").asDouble(), 1e-6);

        JsonNode matrix = root.get("stripMatrix");
        for (MeshBlockFacing facing : MeshBlockFacing.values()) {
            for (MeshBlockFacing worldDir : MeshBlockFacing.values()) {
                int expected = GreedySectionMesher.stripIndexForWorldDirection(facing, worldDir);
                int actual = matrix.get(facing.id()).get(worldDir.id()).asInt();
                assertEquals(expected, actual, facing + " -> " + worldDir);
            }
        }

        JsonNode normals = root.get("normals");
        for (MeshBlockFacing facing : MeshBlockFacing.values()) {
            JsonNode n = normals.get(facing.id());
            assertEquals(facing.dx(), n.get(0).asInt(), facing + " nx");
            assertEquals(facing.dy(), n.get(1).asInt(), facing + " ny");
            assertEquals(facing.dz(), n.get(2).asInt(), facing + " nz");
        }

        JsonNode hashes = root.get("hashes");
        for (int i = 0; i < hashSamples.size(); i++) {
            assertEquals(hashSamples.get(i).hashCode(), hashes.get(i).asInt(),
                    "javaStringHash32 mismatch for " + hashSamples.get(i));
        }

        JsonNode errors = root.get("errors");
        assertTrue(errors.get("zipBombRejected").asBoolean(), "zipBombRejected");
        assertTrue(errors.get("outerTrailingRejected").asBoolean(), "outerTrailingRejected");
        assertTrue(errors.get("innerTrailingRejected").asBoolean(), "innerTrailingRejected");
        assertTrue(errors.get("fma2BadMagicRejected").asBoolean(), "fma2BadMagicRejected");
        assertTrue(errors.get("fma2TruncatedRejected").asBoolean(), "fma2TruncatedRejected");
        assertTrue(errors.get("fma2TrailingRejected").asBoolean(), "fma2TrailingRejected");
        assertTrue(errors.get("fma2NanRejected").asBoolean(), "fma2NanRejected");
        assertTrue(errors.get("fma2OversizeRejected").asBoolean(), "fma2OversizeRejected");
    }

    @Test
    void jukeboxControllerPausedInitManualStopAndSyncGuardsViaNode(@TempDir Path tempDir) throws Exception {
        Path jukeboxPath = tempDir.resolve("jukebox.mjs");
        Files.writeString(jukeboxPath, readResourceText("/web/assets/jukebox.js"), StandardCharsets.UTF_8);
        Path runnerPath = tempDir.resolve("verify-jukebox.mjs");
        String script = """
                const jukeboxUri = process.argv[2];
                const listeners = new Map();
                let playCount = 0;
                let pauseCount = 0;
                class FakeAudio {
                  constructor() {
                    this._src = null;
                    this._listeners = new Map();
                    this.preload = 'auto';
                    this.volume = 1;
                    this.paused = true;
                    this.duration = 120;
                    this.readyState = 4;
                    this.currentTime = 0;
                  }
                  canPlayType() { return 'probably'; }
                  set src(v) { this._src = v; }
                  get src() { return this._src; }
                  getAttribute(k) { return k === 'src' ? this._src : null; }
                  removeAttribute(k) { if (k === 'src') this._src = null; }
                  load() {}
                  addEventListener(ev, fn) {
                    if (!this._listeners.has(ev)) this._listeners.set(ev, []);
                    this._listeners.get(ev).push(fn);
                  }
                  emit(ev) {
                    for (const fn of (this._listeners.get(ev) || [])) fn();
                  }
                  async play() { playCount += 1; this.paused = false; }
                  pause() { pauseCount += 1; this.paused = true; }
                }
                function makeEl() {
                  const evs = new Map();
                  return {
                    textContent: '',
                    hidden: false,
                    disabled: false,
                    value: '65',
                    className: '',
                    children: [],
                    appendChild(c) { this.children.push(c); },
                    replaceChildren(frag) { this.children = frag.children || []; },
                    addEventListener(ev, fn) { evs.set(ev, fn); },
                    click() { evs.get('click')?.(); },
                    removeAttribute() {},
                  };
                }
                let fakeAudioInstance = null;
                globalThis.Audio = class extends FakeAudio {
                  constructor() { super(); fakeAudioInstance = this; }
                };
                globalThis.window = { setInterval: () => 1, clearInterval: () => {} };
                globalThis.document = {
                  createDocumentFragment: () => ({ children: [], appendChild(c) { this.children.push(c); } }),
                  createElement: () => makeEl(),
                };
                const { createJukeboxController } = await import(jukeboxUri);
                const statusEl = makeEl();
                const toggleBtn = makeEl();
                const listEl = makeEl();
                const listened = [];
                const ctrl = createJukeboxController(
                  { statusEl, coverEl: makeEl(), titleEl: makeEl(), subEl: makeEl(), compatEl: makeEl(), toggleBtn, volumeInput: makeEl(), listEl },
                  { onListenSession: (sid) => listened.push(sid) }
                );
                ctrl.updateSessions([
                  { sessionId: 'jb-paused', mode: 'PLACED', trackTitle: 'Calm', paused: true, positionMs: 15000 },
                  { sessionId: 'jb-other', mode: 'PLACED', trackTitle: 'Other', paused: false, positionMs: 1000 },
                ]);
                // 1) Start while initPaused=true -> must NOT call play(), must pause(), seek on loadedmetadata, and set status
                toggleBtn.click();
                await Promise.resolve();
                fakeAudioInstance.emit('loadedmetadata');
                const playCountAfterPausedStart = playCount;
                const statusWhilePaused = statusEl.textContent;
                const currentTimeWhilePaused = fakeAudioInstance.currentTime;
                // 2) Other session sync & VANILLA_DISC sync must be ignored
                ctrl.handleSync({ sessionId: 'jb-other', mode: 'PLACED', paused: false, positionMs: 5000 });
                ctrl.handleSync({ sessionId: 'jb-paused', mode: 'VANILLA_DISC', paused: false, positionMs: 5000 });
                const playCountAfterIgnoredSync = playCount;
                // 3) Resume active session via jukebox_sync -> now play() must be called
                ctrl.handleSync({ sessionId: 'jb-paused', mode: 'PLACED', paused: false, positionMs: 16000 });
                const playCountAfterResume = playCount;
                // 4) Manual stop via toggleBtn -> must call onListenSession('')
                toggleBtn.click();
                console.log(JSON.stringify({
                  playCountAfterPausedStart,
                  statusWhilePaused,
                  currentTimeWhilePaused,
                  playCountAfterIgnoredSync,
                  playCountAfterResume,
                  listened,
                  pauseCount,
                }));
                """;
        Files.writeString(runnerPath, script, StandardCharsets.UTF_8);

        Process proc = new ProcessBuilder("node", runnerPath.toString(), jukeboxPath.toUri().toString())
                .redirectErrorStream(false)
                .start();
        String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(proc.waitFor(15, TimeUnit.SECONDS), "node jukebox test timed out");
        assertEquals(0, proc.exitValue(), "node jukebox test failed: " + stderr);

        JsonNode out = MAPPER.readTree(stdout);
        assertEquals(0, out.get("playCountAfterPausedStart").asInt());
        assertEquals("一時停止中", out.get("statusWhilePaused").asText());
        assertEquals(15.0, out.get("currentTimeWhilePaused").asDouble(), 1e-6);
        assertEquals(0, out.get("playCountAfterIgnoredSync").asInt());
        assertEquals(1, out.get("playCountAfterResume").asInt());
        assertEquals(2, out.get("listened").size());
        assertEquals("jb-paused", out.get("listened").get(0).asText());
        assertEquals("", out.get("listened").get(1).asText());
    }

    private static void assertQuadEquals(GreedySectionMesher.Quad expected, JsonNode actual) {
        assertNotNull(actual);
        assertEquals(expected.direction().id(), actual.get("direction").asInt());
        assertEquals(expected.plane(), actual.get("plane").asInt());
        assertEquals(expected.u(), actual.get("u").asInt());
        assertEquals(expected.v(), actual.get("v").asInt());
        assertEquals(expected.width(), actual.get("width").asInt());
        assertEquals(expected.height(), actual.get("height").asInt());
        assertEquals(expected.textureLayerId(), actual.get("textureLayerId").asInt());
        assertEquals(expected.biomeColorRgb(), actual.get("biomeColorRgb").asInt());
        assertEquals(expected.ao0(), actual.get("ao0").asInt());
        assertEquals(expected.ao1(), actual.get("ao1").asInt());
        assertEquals(expected.ao2(), actual.get("ao2").asInt());
        assertEquals(expected.ao3(), actual.get("ao3").asInt());
    }

    private static void assertTemplateEquals(GreedySectionMesher.TemplateQuad expected, JsonNode actual) {
        assertNotNull(actual);
        assertEquals(expected.shape().ordinal(), actual.get("shape").asInt());
        assertEquals(expected.category().ordinal(), actual.get("category").asInt());
        assertEquals(expected.textureLayerId(), actual.get("textureLayerId").asInt());
        assertEquals(expected.biomeColorRgb(), actual.get("biomeColorRgb").asInt());
        assertEquals(expected.ao0(), actual.get("ao0").asInt());
        assertEquals(expected.ao1(), actual.get("ao1").asInt());
        assertEquals(expected.ao2(), actual.get("ao2").asInt());
        assertEquals(expected.ao3(), actual.get("ao3").asInt());
        float[] verts = expected.vertices();
        JsonNode jsVerts = actual.get("vertices");
        assertEquals(verts.length, jsVerts.size());
        for (int i = 0; i < verts.length; i++) {
            assertEquals(verts[i], jsVerts.get(i).asDouble(), 1e-4, "vertex[" + i + "]");
        }
    }

    private static byte[] buildRawFm3d(int cx, int sy, int cz, int rev, byte[] rawPayload) throws IOException {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        byte[] compressed;
        try {
            deflater.setInput(rawPayload);
            deflater.finish();
            ByteArrayOutputStream compOut = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                compOut.write(buf, 0, n);
            }
            compressed = compOut.toByteArray();
        } finally {
            deflater.end();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(21 + compressed.length);
        DataOutputStream out = new DataOutputStream(bos);
        out.writeInt(MapMesh3DCodec.MAGIC_FM3D);
        out.writeByte(MapMesh3DCodec.VERSION_1);
        out.writeInt(cx);
        out.writeInt(sy);
        out.writeInt(cz);
        out.writeInt(rev);
        out.write(compressed);
        out.flush();
        return bos.toByteArray();
    }

    private static byte[] readResourceBytes(String path) throws IOException {
        try (InputStream in = WebBundleIntegrityTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing resource: " + path);
            return in.readAllBytes();
        }
    }

    private static String readResourceText(String path) throws IOException {
        return new String(readResourceBytes(path), StandardCharsets.UTF_8);
    }
}
