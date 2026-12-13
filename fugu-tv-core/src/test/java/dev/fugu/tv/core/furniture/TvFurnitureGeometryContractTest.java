package dev.fugu.tv.core.furniture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.fugu.tv.core.protocol.TvStrictJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Bidirectional contract test between Lane A2's shared geometry contract JSON and the
 * generated resourcepack models, checked against {@link TvFurnitureSpec} /
 * {@link TvFurnitureGeometry} in this core module. Missing contract/model files are a
 * hard failure (never a skip): the files are parsed with {@link TvStrictJson}.
 */
class TvFurnitureGeometryContractTest {
    private static final double EPS = 1e-6d;

    @Test
    void contractJsonAndGeneratedModelsMatchCoreGeometry() throws Exception {
        Path root = locateRepoRoot();
        Path contractPath = root.resolve("distribution/spikes/tv-models/tv_furniture_geometry_contract.json");
        Path packRoot = root.resolve("distribution/resourcepack/fugu-tv/assets/fugu_tv");
        Path itemsDir = packRoot.resolve("items");
        Path modelsDir = packRoot.resolve("models/item");
        Path texturesDir = packRoot.resolve("textures/item");

        assertTrue(Files.isRegularFile(contractPath),
                "Shared geometry contract JSON is missing (hard failure, no skip): " + contractPath);
        assertTrue(Files.isDirectory(itemsDir), "Item definitions directory is missing: " + itemsDir);
        assertTrue(Files.isDirectory(modelsDir), "Models directory is missing: " + modelsDir);
        assertTrue(Files.isDirectory(texturesDir), "Textures directory is missing: " + texturesDir);

        Map<String, Object> contract = TvStrictJson.parseDocumentObjectUtf8(Files.readAllBytes(contractPath));
        String contractText = Files.readString(contractPath, StandardCharsets.UTF_8);

        // ---- generated files: exactly the 12 expected ids ----
        List<String> expectedIds = TvFurnitureGeometry.allModelIds();
        Set<String> expectedBases = new LinkedHashSet<>();
        for (String id : expectedIds) {
            expectedBases.add(stripNamespace(id));
        }
        assertEquals(12, expectedBases.size());

        Map<String, Path> itemFiles = filesByBase(itemsDir, ".json");
        assertEquals(expectedBases, itemFiles.keySet(),
                "Item definition files must be exactly the 12 expected definitions");
        Map<String, Path> modelFiles = filesByBase(modelsDir, ".json");
        assertEquals(expectedBases, modelFiles.keySet(),
                "Model files must be exactly the 12 expected models");
        Map<String, Path> textureFiles = filesByBase(texturesDir, ".png");
        assertEquals(4, textureFiles.size(), "Exactly 4 item textures are expected: " + textureFiles.keySet());

        // ---- item definitions reference their models ----
        for (Map.Entry<String, Path> entry : itemFiles.entrySet()) {
            Map<String, Object> item = TvStrictJson.parseObjectUtf8(Files.readAllBytes(entry.getValue()));
            List<String> strings = allStrings(item);
            assertTrue(strings.stream().anyMatch(s -> s.contains(entry.getKey())),
                    "Item definition " + entry.getKey() + " must reference its model");
            assertTrue(modelFiles.containsKey(entry.getKey()),
                    "Item definition references a missing model: " + entry.getKey());
        }

        // ---- models: element/uv bounds and texture reference integrity ----
        Set<String> referencedTextures = new LinkedHashSet<>();
        for (Map.Entry<String, Path> entry : modelFiles.entrySet()) {
            Map<String, Object> model = TvStrictJson.parseObjectUtf8(Files.readAllBytes(entry.getValue()));
            checkModel(entry.getKey(), model, referencedTextures);
        }
        for (String textureRef : referencedTextures) {
            assertTrue(textureFiles.containsKey(textureRef),
                    "Model references a missing texture file: " + textureRef);
        }
        assertEquals(textureFiles.keySet(), referencedTextures,
                "Every texture file must be referenced by a model and vice versa");

        // ---- textures are 64x64 PNGs ----
        for (Map.Entry<String, Path> entry : textureFiles.entrySet()) {
            byte[] png = Files.readAllBytes(entry.getValue());
            assertTrue(png.length > 24, "Texture is too small to be a PNG: " + entry.getKey());
            assertEquals(0x89, png[0] & 0xFF, "Texture " + entry.getKey() + " lacks the PNG signature");
            assertEquals('P', (char) png[1]);
            assertEquals('N', (char) png[2]);
            assertEquals('G', (char) png[3]);
            int width = bigEndianInt(png, 16);
            int height = bigEndianInt(png, 20);
            assertEquals(64, width, "Texture must be 64px wide: " + entry.getKey());
            assertEquals(64, height, "Texture must be 64px tall: " + entry.getKey());
        }

        // ---- contract JSON: SKUs and C-denominated prices ----
        for (TvFurnitureSpec spec : TvFurnitureSpec.values()) {
            assertTrue(contractText.contains(spec.skuId()),
                    "Contract JSON must contain SKU " + spec.skuId());
            assertTrue(containsNumberNear(contract, spec.priceMajorCoins()),
                    "Contract JSON must contain the C price " + spec.priceMajorCoins() + " for " + spec.skuId());
            assertSkuPricePaired(contract, spec);
        }
        assertTrue(contractText.contains(TvFurnitureSpec.CURRENCY_ID),
                "Contract JSON must name the currency " + TvFurnitureSpec.CURRENCY_ID);
        assertTrue(contractText.toLowerCase(Locale.ROOT).contains("support"),
                "Contract JSON must describe support surfaces");

        // ---- contract JSON: all 12 part/model ids ----
        for (String base : expectedBases) {
            assertTrue(contractText.contains(base),
                    "Contract JSON must contain model/part id base: " + base);
        }

        // ---- contract JSON: facings (mod/right arrays, yaw and itemDisplayYaw per facing) ----
        checkFacings(contract);

        // ---- contract JSON: per-SKU mounts (screenOpening / fronts / hitbox / part offsets) ----
        checkSkuMounts(contract);

        // ---- contract JSON: every placed part id with its (right, up, normal) offset ----
        checkPartOffsets(contract);

        // ---- contract JSON: screen rectangles, front depths (+0.004B) and hitboxes ----
        for (TvSizeType size : TvSizeType.values()) {
            for (TvMountType mount : size.spec().allowedMounts()) {
                checkScreenRect(contract, size, mount);
                checkHitbox(contract, size, mount);
            }
        }

        // ---- contract JSON: verification samples recomputed through core geometry ----
        checkVerificationSamples(contract);
    }

    /**
     * Generated placement models (9 parts): every element coordinate is reverse-converted
     * from model space to TV-local coordinates via the part offsets and checked against
     * the hitbox, layer depths, screen opening, internal overlap and seam face rules.
     */
    @Test
    void generatedPlacementModelsMatchPartGeometry() throws Exception {
        Path root = locateRepoRoot();
        Path modelsDir = root.resolve("distribution/resourcepack/fugu-tv/assets/fugu_tv/models/item");
        assertTrue(Files.isDirectory(modelsDir), "Models directory is missing: " + modelsDir);

        int placementPartCount = 0;
        for (TvSizeType size : TvSizeType.values()) {
            for (TvMountType mount : TvMountType.values()) {
                if (!size.spec().supportsMount(mount)) {
                    continue;
                }
                List<TvFurnitureGeometry.PartSpec> parts = TvFurnitureGeometry.parts(size, mount);
                placementPartCount += parts.size();
                String combo = size.name() + "/" + mount.name();
                TvFurnitureGeometry.Hitbox hitbox = TvFurnitureGeometry.hitbox(size, mount);
                TvFurnitureGeometry.ScreenRect rect = TvFurnitureGeometry.screenRect(size, mount);
                List<ModelElement> all = new ArrayList<>();

                for (TvFurnitureGeometry.PartSpec part : parts) {
                    Path modelPath = modelsDir.resolve(stripNamespace(part.partId()) + ".json");
                    assertTrue(Files.isRegularFile(modelPath),
                            "Built placement model is missing: " + modelPath);
                    Map<String, Object> model = TvStrictJson.parseObjectUtf8(Files.readAllBytes(modelPath));
                    Object elementsRaw = model.get("elements");
                    assertTrue(elementsRaw instanceof List<?> elements && !elements.isEmpty(),
                            combo + " model " + part.partId() + " must declare elements");
                    List<ModelElement> own = new ArrayList<>();
                    for (Object elementRaw : (List<?>) elementsRaw) {
                        Map<String, Object> element = (Map<String, Object>) elementRaw;
                        List<?> from = (List<?>) element.get("from");
                        List<?> to = (List<?>) element.get("to");
                        double mx0 = ((Number) from.get(0)).doubleValue();
                        double my0 = ((Number) from.get(1)).doubleValue();
                        double mz0 = ((Number) from.get(2)).doubleValue();
                        double mx1 = ((Number) to.get(0)).doubleValue();
                        double my1 = ((Number) to.get(1)).doubleValue();
                        double mz1 = ((Number) to.get(2)).doubleValue();
                        ModelElement converted = new ModelElement(
                                part.partId(),
                                part.right() + (mx0 - 8.0d) / 16.0d,
                                part.right() + (mx1 - 8.0d) / 16.0d,
                                part.up() + (my0 - 8.0d) / 16.0d,
                                part.up() + (my1 - 8.0d) / 16.0d,
                                part.normal() + (mz0 - 8.0d) / 16.0d,
                                part.normal() + (mz1 - 8.0d) / 16.0d,
                                mz0, mz1,
                                elementTexture(element),
                                faceNames(element));
                        // (1) inside the placement hitbox (WALL back plane never behind -0.5)
                        assertTrue(converted.rightMin() >= hitbox.rightMin() - EPS
                                        && converted.rightMax() <= hitbox.rightMax() + EPS
                                        && converted.upMin() >= hitbox.upMin() - EPS
                                        && converted.upMax() <= hitbox.upMax() + EPS
                                        && converted.normalMin() >= hitbox.normalMin() - EPS
                                        && converted.normalMax() <= hitbox.normalMax() + EPS,
                                combo + " " + part.partId() + " element " + converted.texture()
                                        + " escapes hitbox: " + converted);
                        if (mount == TvMountType.WALL) {
                            assertTrue(converted.normalMin() >= -0.5d - EPS,
                                    combo + " WALL element normal below -0.5: " + converted);
                        }
                        own.add(converted);
                        all.add(converted);
                    }
                    // (2) no internal volume overlap between element pairs of this model
                    for (int i = 0; i < own.size(); i++) {
                        for (int j = i + 1; j < own.size(); j++) {
                            ModelElement a = own.get(i);
                            ModelElement b = own.get(j);
                            double overlapRight = Math.min(a.rightMax(), b.rightMax())
                                    - Math.max(a.rightMin(), b.rightMin());
                            double overlapUp = Math.min(a.upMax(), b.upMax())
                                    - Math.max(a.upMin(), b.upMin());
                            double overlapNormal = Math.min(a.normalMax(), b.normalMax())
                                    - Math.max(a.normalMin(), b.normalMin());
                            assertTrue(!(overlapRight > EPS && overlapUp > EPS && overlapNormal > EPS),
                                    combo + " " + part.partId() + " elements " + a.texture() + " and "
                                            + b.texture() + " overlap in volume: "
                                            + overlapRight + " x " + overlapUp + " x " + overlapNormal);
                        }
                    }
                }

                // (3) model-Z layer depths by texture
                assertLayer(all, "#chassis", 5.5d, 8.5d, combo);
                assertLayer(all, "#screen", 8.5d, 9.1d, combo);
                assertLayer(all, "#bezel", 8.5d, 9.5d, combo);
                if (mount == TvMountType.WALL) {
                    assertLayer(all, "#stand", 4.5d, 5.5d, combo);
                }

                // (4) combined screen range / bezel front on the canonical rect
                List<ModelElement> screens = all.stream().filter(e -> e.texture().equals("#screen")).toList();
                assertTrue(!screens.isEmpty(), combo + " must contain #screen elements");
                assertTrue(close(screens.stream().mapToDouble(ModelElement::rightMin).min().orElseThrow(),
                        rect.rightMin()), combo + " combined #screen rightMin");
                assertTrue(close(screens.stream().mapToDouble(ModelElement::rightMax).max().orElseThrow(),
                        rect.rightMax()), combo + " combined #screen rightMax");
                assertTrue(close(screens.stream().mapToDouble(ModelElement::upMin).min().orElseThrow(),
                        rect.upMin()), combo + " combined #screen upMin");
                assertTrue(close(screens.stream().mapToDouble(ModelElement::upMax).max().orElseThrow(),
                        rect.upMax()), combo + " combined #screen upMax");
                double bezelMaxNormal = all.stream().filter(e -> e.texture().equals("#bezel"))
                        .mapToDouble(ModelElement::normalMax).max().orElseThrow();
                assertTrue(close(bezelMaxNormal, rect.bezelFrontNormal()),
                        combo + " #bezel max normal must equal bezelFrontNormal");
                assertTrue(close(rect.screenFrontNormal(), rect.bezelFrontNormal() + 0.004d, 1e-9d),
                        combo + " screenFrontNormal must be bezelFrontNormal + 0.004");

                // (5) internal seam faces omitted and neighbouring parts flush (chassis/screen)
                checkSeams(all, parts, combo);
            }
        }
        assertEquals(9, placementPartCount, "Exactly 9 placement parts exist across all mounts");
    }

    private record ModelElement(String partId, double rightMin, double rightMax, double upMin, double upMax,
            double normalMin, double normalMax, double modelZMin, double modelZMax, String texture,
            Set<String> faces) {
    }

    private static String elementTexture(Map<String, Object> element) {
        Object facesRaw = element.get("faces");
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (facesRaw instanceof Map<?, ?> faces) {
            for (Object faceRaw : faces.values()) {
                if (faceRaw instanceof Map<?, ?> face && face.get("texture") instanceof String ref) {
                    counts.merge(ref, 1, Integer::sum);
                }
            }
        }
        String best = null;
        int bestCount = -1;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > bestCount) {
                best = entry.getKey();
                bestCount = entry.getValue();
            }
        }
        assertTrue(best != null, "Model element must declare at least one textured face");
        return best;
    }

    private static Set<String> faceNames(Map<String, Object> element) {
        if (element.get("faces") instanceof Map<?, ?> faces) {
            Set<String> names = new LinkedHashSet<>();
            for (Object key : faces.keySet()) {
                names.add(String.valueOf(key));
            }
            return names;
        }
        return Set.of();
    }

    private static void assertLayer(List<ModelElement> all, String texture, double expectedMin,
            double expectedMax, String combo) {
        List<ModelElement> layer = all.stream().filter(e -> e.texture().equals(texture)).toList();
        assertTrue(!layer.isEmpty(), combo + " must contain " + texture + " elements");
        double min = layer.stream().mapToDouble(ModelElement::modelZMin).min().orElseThrow();
        double max = layer.stream().mapToDouble(ModelElement::modelZMax).max().orElseThrow();
        assertTrue(close(min, expectedMin), combo + " " + texture + " modelZ min expected "
                + expectedMin + " but was " + min);
        assertTrue(close(max, expectedMax), combo + " " + texture + " modelZ max expected "
                + expectedMax + " but was " + max);
    }

    private static void checkSeams(List<ModelElement> all, List<TvFurnitureGeometry.PartSpec> parts,
            String combo) {
        // Vertical seams: consecutive parts in the same row (same up offset).
        Map<Double, List<TvFurnitureGeometry.PartSpec>> byUp = new LinkedHashMap<>();
        for (TvFurnitureGeometry.PartSpec part : parts) {
            byUp.computeIfAbsent(part.up(), k -> new ArrayList<>()).add(part);
        }
        for (List<TvFurnitureGeometry.PartSpec> row : byUp.values()) {
            row.sort(java.util.Comparator.comparingDouble(TvFurnitureGeometry.PartSpec::right));
            for (int i = 0; i + 1 < row.size(); i++) {
                double seam = (row.get(i).right() + row.get(i + 1).right()) / 2.0d;
                for (ModelElement e : all) {
                    if (close(e.rightMax(), seam)) {
                        assertTrue(!e.faces().contains("east"), combo + " element at right seam " + seam
                                + " (" + e.partId() + " " + e.texture() + ") must omit its east face");
                    }
                    if (close(e.rightMin(), seam)) {
                        assertTrue(!e.faces().contains("west"), combo + " element at right seam " + seam
                                + " (" + e.partId() + " " + e.texture() + ") must omit its west face");
                    }
                }
                assertFlushPair(all, "#chassis", combo, seam, true);
                assertFlushPair(all, "#screen", combo, seam, true);
            }
        }
        // Horizontal seams: consecutive parts in the same column (same right offset).
        Map<Double, List<TvFurnitureGeometry.PartSpec>> byRight = new LinkedHashMap<>();
        for (TvFurnitureGeometry.PartSpec part : parts) {
            byRight.computeIfAbsent(part.right(), k -> new ArrayList<>()).add(part);
        }
        for (List<TvFurnitureGeometry.PartSpec> column : byRight.values()) {
            column.sort(java.util.Comparator.comparingDouble(TvFurnitureGeometry.PartSpec::up));
            for (int i = 0; i + 1 < column.size(); i++) {
                double seam = (column.get(i).up() + column.get(i + 1).up()) / 2.0d;
                for (ModelElement e : all) {
                    if (close(e.upMax(), seam)) {
                        assertTrue(!e.faces().contains("up"), combo + " element at up seam " + seam
                                + " (" + e.partId() + " " + e.texture() + ") must omit its up face");
                    }
                    if (close(e.upMin(), seam)) {
                        assertTrue(!e.faces().contains("down"), combo + " element at up seam " + seam
                                + " (" + e.partId() + " " + e.texture() + ") must omit its down face");
                    }
                }
                assertFlushPair(all, "#chassis", combo, seam, false);
                assertFlushPair(all, "#screen", combo, seam, false);
            }
        }
    }

    private static void assertFlushPair(List<ModelElement> all, String texture, String combo, double seam,
            boolean verticalSeam) {
        boolean found = false;
        for (ModelElement a : all) {
            if (!a.texture().equals(texture)) {
                continue;
            }
            for (ModelElement b : all) {
                if (!b.texture().equals(texture) || a.partId().equals(b.partId())) {
                    continue;
                }
                if (verticalSeam) {
                    if (close(a.rightMax(), seam) && close(b.rightMin(), seam)
                            && Math.min(a.upMax(), b.upMax()) - Math.max(a.upMin(), b.upMin()) > EPS
                            && Math.min(a.normalMax(), b.normalMax())
                                    - Math.max(a.normalMin(), b.normalMin()) > EPS) {
                        found = true;
                    }
                } else {
                    if (close(a.upMax(), seam) && close(b.upMin(), seam)
                            && Math.min(a.rightMax(), b.rightMax()) - Math.max(a.rightMin(), b.rightMin()) > EPS
                            && Math.min(a.normalMax(), b.normalMax())
                                    - Math.max(a.normalMin(), b.normalMin()) > EPS) {
                        found = true;
                    }
                }
            }
        }
        assertTrue(found, combo + " neighbouring parts must join flush at seam " + seam
                + " for " + texture + " (vertical=" + verticalSeam + ")");
    }

    // ---------- model file checks ----------

    private static void checkModel(String base, Map<String, Object> model, Set<String> referencedTextures) {
        Object texturesRaw = model.get("textures");
        Map<String, Object> textures = Map.of();
        if (texturesRaw instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            textures = typed;
            for (Object value : typed.values()) {
                if (value instanceof String ref) {
                    String name = ref.contains(":") ? ref.substring(ref.indexOf(':') + 1) : ref;
                    if (name.startsWith("item/")) {
                        name = name.substring("item/".length());
                    }
                    referencedTextures.add(name);
                }
            }
        }
        Object elementsRaw = model.get("elements");
        assertTrue(elementsRaw instanceof List<?> elements && !elements.isEmpty(),
                "Model " + base + " must declare a non-empty elements array");
        for (Object elementRaw : (List<?>) elementsRaw) {
            assertTrue(elementRaw instanceof Map<?, ?>, "Model " + base + " element must be an object");
            @SuppressWarnings("unchecked")
            Map<String, Object> element = (Map<String, Object>) elementRaw;
            checkCoordinateArray(base, element.get("from"), "\"from\"");
            checkCoordinateArray(base, element.get("to"), "\"to\"");
            Object rotation = element.get("rotation");
            if (rotation instanceof Map<?, ?> rot) {
                @SuppressWarnings("unchecked")
                Map<String, Object> rotationMap = (Map<String, Object>) rot;
                checkCoordinateArray(base, rotationMap.get("origin"), "rotation.origin");
                Object angle = rotationMap.get("angle");
                if (angle instanceof Number number) {
                    double a = number.doubleValue();
                    assertTrue(isAllowedRotationAngle(a),
                            "Model " + base + " has a disallowed rotation angle: " + a);
                }
            }
            Object faces = element.get("faces");
            if (faces instanceof Map<?, ?> facesMap) {
                for (Object faceRaw : facesMap.values()) {
                    if (!(faceRaw instanceof Map<?, ?> face)) {
                        continue;
                    }
                    Object uv = face.get("uv");
                    if (uv instanceof List<?> uvList) {
                        assertEquals(4, uvList.size(), "Model " + base + " face uv must have 4 numbers");
                        for (Object uvValue : uvList) {
                            assertTrue(uvValue instanceof Number, "Model " + base + " uv must be numeric");
                            double v = ((Number) uvValue).doubleValue();
                            assertTrue(v >= 0.0d && v <= 16.0d,
                                    "Model " + base + " uv coordinate out of [0,16]: " + v);
                        }
                    }
                    Object tex = face.get("texture");
                    if (tex instanceof String ref && ref.startsWith("#")) {
                        assertTrue(textures.containsKey(ref.substring(1)),
                                "Model " + base + " face references undeclared texture " + ref);
                    }
                }
            }
        }
    }

    private static void checkCoordinateArray(String base, Object raw, String label) {
        assertTrue(raw instanceof List<?> list && list.size() == 3,
                "Model " + base + " " + label + " must be a 3-number array");
        for (Object value : (List<?>) raw) {
            assertTrue(value instanceof Number, "Model " + base + " " + label + " must be numeric");
            double v = ((Number) value).doubleValue();
            assertTrue(v >= -16.0d && v <= 32.0d,
                    "Model " + base + " " + label + " coordinate out of [-16,32]: " + v);
        }
    }

    private static boolean isAllowedRotationAngle(double angle) {
        double[] allowed = {-45.0d, -22.5d, 0.0d, 22.5d, 45.0d};
        for (double candidate : allowed) {
            if (Math.abs(angle - candidate) < 1e-9d) {
                return true;
            }
        }
        return false;
    }

    // ---------- contract tree checks ----------

    private static void assertSkuPricePaired(Object contract, TvFurnitureSpec spec) {
        List<Map<String, Object>> maps = allMaps(contract);
        for (Map<String, Object> map : maps) {
            if (allStringsIn(map, true).contains(spec.skuId())) {
                // The smallest map directly naming this SKU must carry its C price somewhere inside.
                if (containsNumberNear(map, spec.priceMajorCoins())) {
                    return;
                }
            }
        }
        fail("Contract JSON has no object pairing SKU " + spec.skuId()
                + " with its price " + spec.priceMajorCoins() + " C");
    }

    private static void checkPartOffsets(Object contract) {
        List<TvSizeType> sizes = List.of(TvSizeType.SMALL_1X1, TvSizeType.WIDE_3X2, TvSizeType.THEATER_4X3);
        List<TvMountType> mounts = List.of(TvMountType.STAND, TvMountType.WALL);
        for (TvSizeType size : sizes) {
            for (TvMountType mount : mounts) {
                if (!size.spec().supportsMount(mount)) {
                    continue;
                }
                for (TvFurnitureGeometry.PartSpec part : TvFurnitureGeometry.parts(size, mount)) {
                    assertTrue(partOffsetPresent(contract, part),
                            "Contract JSON must contain part " + part.partId() + " at (right="
                                    + part.right() + ", up=" + part.up() + ", normal=" + part.normal() + ")");
                }
            }
        }
    }

    private static boolean partOffsetPresent(Object contract, TvFurnitureGeometry.PartSpec part) {
        for (Map<String, Object> map : allMaps(contract)) {
            List<String> strings = allStringsIn(map, false);
            boolean namesPart = strings.stream().anyMatch(s -> s.equals(part.partId())
                    || s.endsWith(":" + stripNamespace(part.partId()))
                    || s.contains(stripNamespace(part.partId())));
            if (!namesPart) {
                continue;
            }
            // Form 1: keyed right/up/normal numbers in this object (directly or nested).
            if (hasNumericLeaf(map, "", "right", part.right())
                    && hasNumericLeaf(map, "", "up", part.up())
                    && hasNumericLeaf(map, "", "normal", part.normal())) {
                return true;
            }
            // Form 2: an offset triple [right, up, normal] somewhere inside this object.
            if (containsNumericTriple(map, part.right(), part.up(), part.normal())) {
                return true;
            }
        }
        return false;
    }

    private static void checkScreenRect(Object contract, TvSizeType size, TvMountType mount) {
        TvFurnitureGeometry.ScreenRect rect = TvFurnitureGeometry.screenRect(size, mount);
        String label = size + "/" + mount + " screen";
        Map<String, Object> direct = findDirectRectMap(contract, rect.rightMin(), rect.rightMax(),
                rect.upMin(), rect.upMax(), rect.bezelFrontNormal(), rect.screenFrontNormal());
        if (direct != null) {
            assertFrontDepth(label, rect);
            return;
        }
        // Leaf fallback: each bound/front must exist under a key naming its axis/role.
        assertTrue(hasNumericLeaf(contract, "", "right", rect.rightMin()), label + ": rightMin " + rect.rightMin());
        assertTrue(hasNumericLeaf(contract, "", "right", rect.rightMax()), label + ": rightMax " + rect.rightMax());
        assertTrue(hasNumericLeaf(contract, "", "up", rect.upMin()), label + ": upMin " + rect.upMin());
        assertTrue(hasNumericLeaf(contract, "", "up", rect.upMax()), label + ": upMax " + rect.upMax());
        assertTrue(hasNumericLeaf(contract, "", "bezel", rect.bezelFrontNormal()),
                label + ": bezelFrontNormal " + rect.bezelFrontNormal());
        assertTrue(hasNumericLeaf(contract, "", "screen", rect.screenFrontNormal()),
                label + ": screenFrontNormal " + rect.screenFrontNormal());
        assertFrontDepth(label, rect);
    }

    private static void checkHitbox(Object contract, TvSizeType size, TvMountType mount) {
        TvFurnitureGeometry.Hitbox hitbox = TvFurnitureGeometry.hitbox(size, mount);
        String label = size + "/" + mount + " hitbox";
        Map<String, Object> direct = findDirectHitboxMap(contract, hitbox);
        if (direct != null) {
            return;
        }
        assertTrue(hasNumericLeaf(contract, "", "right", hitbox.rightMin()), label + ": rightMin");
        assertTrue(hasNumericLeaf(contract, "", "right", hitbox.rightMax()), label + ": rightMax");
        assertTrue(hasNumericLeaf(contract, "", "up", hitbox.upMax()), label + ": upMax");
        assertTrue(hasNumericLeaf(contract, "", "normalmin", hitbox.normalMin())
                || hasNumericLeaf(contract, "", "minnormal", hitbox.normalMin()), label + ": normalMin");
        assertTrue(hasNumericLeaf(contract, "", "normalmax", hitbox.normalMax())
                || hasNumericLeaf(contract, "", "maxnormal", hitbox.normalMax()), label + ": normalMax");
    }

    private static void assertFrontDepth(String label, TvFurnitureGeometry.ScreenRect rect) {
        assertEquals(0.004d, rect.screenFrontNormal() - rect.bezelFrontNormal(), EPS,
                label + ": screen front must sit +0.004B ahead of the bezel");
    }

    private static Map<String, Object> findDirectRectMap(Object contract, double rightMin, double rightMax,
            double upMin, double upMax, double bezel, double screen) {
        for (Map<String, Object> map : allMaps(contract)) {
            Double rMin = numericValueForAnyKey(map, "rightmin", "minright", "left");
            Double rMax = numericValueForAnyKey(map, "rightmax", "maxright");
            Double uMin = numericValueForAnyKey(map, "upmin", "minup", "bottom");
            Double uMax = numericValueForAnyKey(map, "upmax", "maxup", "top");
            if (rMin == null || rMax == null || uMin == null || uMax == null) {
                continue;
            }
            if (close(rMin, rightMin) && close(rMax, rightMax) && close(uMin, upMin) && close(uMax, upMax)) {
                Double bz = numericValueForAnyKey(map, "bezelfrontnormal", "bezelfront", "bezel");
                Double sc = numericValueForAnyKey(map, "screenfrontnormal", "screenfront", "screen");
                if (bz == null || close(bz, bezel)) {
                    if (sc == null || close(sc, screen)) {
                        return map;
                    }
                }
            }
        }
        return null;
    }

    private static Map<String, Object> findDirectHitboxMap(Object contract, TvFurnitureGeometry.Hitbox hitbox) {
        for (Map<String, Object> map : allMaps(contract)) {
            Double rMin = numericValueForAnyKey(map, "rightmin", "minright", "left");
            Double rMax = numericValueForAnyKey(map, "rightmax", "maxright");
            Double uMin = numericValueForAnyKey(map, "upmin", "minup", "bottom");
            Double uMax = numericValueForAnyKey(map, "upmax", "maxup", "top");
            Double nMin = numericValueForAnyKey(map, "normalmin", "minnormal", "depthmin");
            Double nMax = numericValueForAnyKey(map, "normalmax", "maxnormal", "depthmax");
            if (rMin == null || rMax == null || uMin == null || uMax == null || nMin == null || nMax == null) {
                continue;
            }
            if (close(rMin, hitbox.rightMin()) && close(rMax, hitbox.rightMax())
                    && close(uMin, hitbox.upMin()) && close(uMax, hitbox.upMax())
                    && close(nMin, hitbox.normalMin()) && close(nMax, hitbox.normalMax())) {
                return map;
            }
        }
        return null;
    }

    // ---------- schema-aware contract checks (facings / skus / samples) ----------

    @SuppressWarnings("unchecked")
    private static void checkFacings(Map<String, Object> contract) {
        Object facingsRaw = contract.get("facings");
        assertTrue(facingsRaw instanceof Map<?, ?>,
                "Contract JSON must contain a facings object keyed by NORTH/SOUTH/EAST/WEST");
        Map<String, Object> facings = (Map<String, Object>) facingsRaw;
        for (TvFacing facing : TvFacing.values()) {
            Object entryRaw = facings.get(facing.name());
            assertTrue(entryRaw instanceof Map<?, ?>, "Contract facings must contain " + facing.name());
            Map<String, Object> entry = (Map<String, Object>) entryRaw;
            assertIntPair(entry.get("mod"), facing.modX(), facing.modZ(), facing.name() + ".mod");
            assertIntPair(entry.get("right"), facing.rightX(), facing.rightZ(), facing.name() + ".right");
            assertTrue(entry.get("yaw") instanceof Number && close(((Number) entry.get("yaw")).doubleValue(),
                    facing.yawDegrees()), facing.name() + ".yaw must be " + facing.yawDegrees());
            assertTrue(entry.get("itemDisplayYaw") instanceof Number
                    && close(((Number) entry.get("itemDisplayYaw")).doubleValue(),
                            facing.itemDisplayYawDegrees()),
                    facing.name() + ".itemDisplayYaw must be " + facing.itemDisplayYawDegrees());
        }
    }

    private static void assertIntPair(Object raw, int expectedX, int expectedZ, String label) {
        assertTrue(raw instanceof List<?> list && list.size() == 2, label + " must be a 2-element array");
        List<?> list = (List<?>) raw;
        assertTrue(list.get(0) instanceof Number && list.get(1) instanceof Number, label + " must be numeric");
        assertEquals(expectedX, ((Number) list.get(0)).intValue(), label + "[0]");
        assertEquals(expectedZ, ((Number) list.get(1)).intValue(), label + "[1]");
    }

    @SuppressWarnings("unchecked")
    private static void checkSkuMounts(Map<String, Object> contract) {
        Object skusRaw = contract.get("skus");
        assertTrue(skusRaw instanceof List<?> skus && !((List<?>) skus).isEmpty(),
                "Contract JSON must contain a skus array");
        for (Object skuRaw : (List<?>) skusRaw) {
            assertTrue(skuRaw instanceof Map<?, ?>, "Each contract sku must be an object");
            Map<String, Object> sku = (Map<String, Object>) skuRaw;
            TvSizeType size = TvSizeType.valueOf(String.valueOf(sku.get("sizeType")));
            assertEquals(size.skuId(), sku.get("skuId"), "skuId for " + size);
            assertTrue(sku.get("priceMajorCoins") instanceof Number
                    && close(((Number) sku.get("priceMajorCoins")).doubleValue(), size.spec().priceMajorCoins()),
                    "priceMajorCoins for " + size);
            assertEquals(size.widthBlocks(), ((Number) sku.get("widthBlocks")).intValue(),
                    "widthBlocks for " + size);
            assertEquals(size.heightBlocks(), ((Number) sku.get("heightBlocks")).intValue(),
                    "heightBlocks for " + size);
            Object mountsRaw = sku.get("mounts");
            assertTrue(mountsRaw instanceof Map<?, ?>, "sku " + size + " must contain mounts");
            Map<String, Object> mounts = (Map<String, Object>) mountsRaw;
            for (TvMountType mount : TvMountType.values()) {
                if (!size.spec().supportsMount(mount)) {
                    continue;
                }
                Object mountRaw = mounts.get(mount.name());
                assertTrue(mountRaw instanceof Map<?, ?>,
                        "sku " + size + " must contain mount " + mount);
                Map<String, Object> mountMap = (Map<String, Object>) mountRaw;
                TvFurnitureGeometry.ScreenRect rect = TvFurnitureGeometry.screenRect(size, mount);
                Object openingRaw = mountMap.get("screenOpening");
                assertTrue(openingRaw instanceof Map<?, ?>,
                        size + "/" + mount + " must contain screenOpening");
                Map<String, Object> opening = (Map<String, Object>) openingRaw;
                assertRange(opening.get("right"), rect.rightMin(), rect.rightMax(),
                        size + "/" + mount + " screenOpening.right");
                assertRange(opening.get("up"), rect.upMin(), rect.upMax(),
                        size + "/" + mount + " screenOpening.up");
                assertTrue(mountMap.get("bezelFrontNormal") instanceof Number
                        && close(((Number) mountMap.get("bezelFrontNormal")).doubleValue(),
                                rect.bezelFrontNormal()),
                        size + "/" + mount + " bezelFrontNormal");
                assertTrue(mountMap.get("screenFrontNormal") instanceof Number
                        && close(((Number) mountMap.get("screenFrontNormal")).doubleValue(),
                                rect.screenFrontNormal()),
                        size + "/" + mount + " screenFrontNormal");
                assertEquals(0.004d,
                        ((Number) mountMap.get("screenFrontNormal")).doubleValue()
                                - ((Number) mountMap.get("bezelFrontNormal")).doubleValue(),
                        1e-9d, size + "/" + mount + " front offset must be +0.004B");
                Object hitboxRaw = mountMap.get("hitbox");
                assertTrue(hitboxRaw instanceof Map<?, ?>, size + "/" + mount + " must contain hitbox");
                Map<String, Object> hitbox = (Map<String, Object>) hitboxRaw;
                TvFurnitureGeometry.Hitbox expectedHitbox = TvFurnitureGeometry.hitbox(size, mount);
                assertRange(hitbox.get("right"), expectedHitbox.rightMin(), expectedHitbox.rightMax(),
                        size + "/" + mount + " hitbox.right");
                assertRange(hitbox.get("up"), expectedHitbox.upMin(), expectedHitbox.upMax(),
                        size + "/" + mount + " hitbox.up");
                assertRange(hitbox.get("normal"), expectedHitbox.normalMin(), expectedHitbox.normalMax(),
                        size + "/" + mount + " hitbox.normal");
            }
        }
    }

    private static void assertRange(Object raw, double min, double max, String label) {
        assertTrue(raw instanceof List<?> list && list.size() == 2, label + " must be a [min,max] array");
        List<?> list = (List<?>) raw;
        assertTrue(list.get(0) instanceof Number && list.get(1) instanceof Number, label + " must be numeric");
        assertTrue(close(((Number) list.get(0)).doubleValue(), min),
                label + "[0] expected " + min + " but was " + list.get(0));
        assertTrue(close(((Number) list.get(1)).doubleValue(), max),
                label + "[1] expected " + max + " but was " + list.get(1));
    }

    @SuppressWarnings("unchecked")
    private static void checkVerificationSamples(Map<String, Object> contract) {
        Object samplesRaw = contract.get("verificationSamples");
        assertTrue(samplesRaw instanceof List<?> samples && !((List<?>) samples).isEmpty(),
                "Contract JSON must contain verificationSamples");
        for (Object sampleRaw : (List<?>) samplesRaw) {
            assertTrue(sampleRaw instanceof Map<?, ?>, "Each verification sample must be an object");
            Map<String, Object> sample = (Map<String, Object>) sampleRaw;
            TvSizeType size = TvSizeType.valueOf(String.valueOf(sample.get("sizeType")));
            TvMountType mount = TvMountType.valueOf(String.valueOf(sample.get("mountType")));
            TvFacing facing = TvFacing.valueOf(String.valueOf(sample.get("facing")));
            String tag = "sample " + size + "/" + mount + "/" + facing;
            List<?> originRaw = (List<?>) sample.get("originBlock");
            TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(
                    ((Number) originRaw.get(0)).intValue(), ((Number) originRaw.get(1)).intValue(),
                    ((Number) originRaw.get(2)).intValue());

            Set<TvFurnitureGeometry.BlockPos> expectedOccupied = Set.copyOf(
                    TvFurnitureGeometry.footprint(origin, facing, size, mount));
            assertEquals(expectedOccupied, blockPosSet(sample.get("occupiedBlocks")), tag + " occupiedBlocks");

            Set<TvFurnitureGeometry.BlockPos> expectedSupport = Set.copyOf(
                    TvFurnitureGeometry.supportBlocks(origin, facing, size, mount));
            assertEquals(expectedSupport, blockPosSet(sample.get("supportBlocks")), tag + " supportBlocks");
            if (sample.containsKey("supportBlocksDeduplicated")) {
                assertEquals(expectedSupport, blockPosSet(sample.get("supportBlocksDeduplicated")),
                        tag + " supportBlocksDeduplicated");
            }

            Object positionsRaw = sample.get("partWorldPositions");
            assertTrue(positionsRaw instanceof Map<?, ?>, tag + " must contain partWorldPositions");
            Map<String, Object> positions = (Map<String, Object>) positionsRaw;
            for (TvFurnitureGeometry.PartSpec part : TvFurnitureGeometry.parts(size, mount)) {
                String key = stripNamespace(part.partId());
                Object posRaw = positions.get(key);
                assertTrue(posRaw instanceof List<?> pos && pos.size() == 3,
                        tag + " partWorldPositions must contain " + key);
                TvFurnitureGeometry.Vec3 world = TvFurnitureGeometry.localToWorld(origin, facing,
                        part.right(), part.up(), part.normal());
                assertVecClose((List<?>) posRaw, world, tag + " part " + key);
            }

            Object cornersRaw = sample.get("screenCorners");
            assertTrue(cornersRaw instanceof Map<?, ?>, tag + " must contain screenCorners");
            Map<String, Object> corners = (Map<String, Object>) cornersRaw;
            assertEquals(4, corners.size(), tag + " screenCorners count");
            List<TvFurnitureGeometry.Vec3> expectedCorners = TvFurnitureGeometry.screenCornersWorld(
                    origin, facing, size, mount);
            for (Object cornerRaw : corners.values()) {
                assertTrue(cornerRaw instanceof List<?> corner && corner.size() == 3,
                        tag + " screen corner must be a triple");
                List<?> triple = (List<?>) cornerRaw;
                boolean matched = expectedCorners.stream().anyMatch(expected ->
                        close(((Number) triple.get(0)).doubleValue(), expected.x(), 1e-3d)
                                && close(((Number) triple.get(1)).doubleValue(), expected.y(), 1e-3d)
                                && close(((Number) triple.get(2)).doubleValue(), expected.z(), 1e-3d));
                assertTrue(matched, tag + " screen corner " + triple + " not in expected " + expectedCorners);
            }
        }
    }

    private static boolean close(double a, double b, double tolerance) {
        return Math.abs(a - b) <= tolerance;
    }

    private static void assertVecClose(List<?> raw, TvFurnitureGeometry.Vec3 expected, String label) {
        assertTrue(raw.get(0) instanceof Number && raw.get(1) instanceof Number && raw.get(2) instanceof Number,
                label + " must be numeric");
        assertTrue(close(((Number) raw.get(0)).doubleValue(), expected.x(), 1e-3d), label + " x");
        assertTrue(close(((Number) raw.get(1)).doubleValue(), expected.y(), 1e-3d), label + " y");
        assertTrue(close(((Number) raw.get(2)).doubleValue(), expected.z(), 1e-3d), label + " z");
    }

    private static Set<TvFurnitureGeometry.BlockPos> blockPosSet(Object raw) {
        assertTrue(raw instanceof List<?>, "block list must be an array");
        Set<TvFurnitureGeometry.BlockPos> out = new LinkedHashSet<>();
        for (Object item : (List<?>) raw) {
            assertTrue(item instanceof List<?> triple && triple.size() == 3, "block must be a triple");
            List<?> t = (List<?>) item;
            out.add(new TvFurnitureGeometry.BlockPos(((Number) t.get(0)).intValue(),
                    ((Number) t.get(1)).intValue(), ((Number) t.get(2)).intValue()));
        }
        return out;
    }

    // ---------- generic JSON tree helpers ----------

    private static boolean close(double a, double b) {
        return Math.abs(a - b) <= EPS;
    }

    private static boolean containsNumberNear(Object node, double expected) {
        if (node instanceof Number number) {
            return close(number.doubleValue(), expected);
        }
        if (node instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                if (containsNumberNear(value, expected)) {
                    return true;
                }
            }
        }
        if (node instanceof List<?> list) {
            for (Object value : list) {
                if (containsNumberNear(value, expected)) {
                    return true;
                }
            }
        }
        if (node instanceof String text) {
            try {
                return close(Double.parseDouble(text.trim()), expected);
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean containsNumericTriple(Object node, double a, double b, double c) {
        if (node instanceof List<?> list) {
            if (list.size() == 3 && list.get(0) instanceof Number n0 && list.get(1) instanceof Number n1
                    && list.get(2) instanceof Number n2
                    && close(n0.doubleValue(), a) && close(n1.doubleValue(), b) && close(n2.doubleValue(), c)) {
                return true;
            }
            for (Object value : list) {
                if (containsNumericTriple(value, a, b, c)) {
                    return true;
                }
            }
        }
        if (node instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                if (containsNumericTriple(value, a, b, c)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasNumericLeaf(Object node, String currentKey, String keyToken, double expected) {
        if (node instanceof Number number) {
            return normalizeKey(currentKey).contains(keyToken) && close(number.doubleValue(), expected);
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (hasNumericLeaf(entry.getValue(), key, keyToken, expected)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof List<?> list) {
            for (Object value : list) {
                if (hasNumericLeaf(value, currentKey, keyToken, expected)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private static Double numericValueForAnyKey(Map<String, Object> map, String... normalizedKeys) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String normalized = normalizeKey(entry.getKey());
            for (String wanted : normalizedKeys) {
                if (normalized.equals(wanted) && entry.getValue() instanceof Number number) {
                    return number.doubleValue();
                }
            }
        }
        return null;
    }

    private static String normalizeKey(String key) {
        return key == null ? "" : key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(".", "");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> allMaps(Object node) {
        List<Map<String, Object>> out = new ArrayList<>();
        collectMaps(node, out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void collectMaps(Object node, List<Map<String, Object>> out) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> typed = (Map<String, Object>) map;
            out.add(typed);
            for (Object value : typed.values()) {
                collectMaps(value, out);
            }
        } else if (node instanceof List<?> list) {
            for (Object value : list) {
                collectMaps(value, out);
            }
        }
    }

    private static List<String> allStrings(Object node) {
        List<String> out = new ArrayList<>();
        collectStrings(node, out, false);
        return out;
    }

    private static List<String> allStringsIn(Object node, boolean directValuesOnly) {
        List<String> out = new ArrayList<>();
        collectStrings(node, out, directValuesOnly);
        return out;
    }

    private static void collectStrings(Object node, List<String> out, boolean directValuesOnly) {
        if (node instanceof String text) {
            out.add(text);
        } else if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.add(String.valueOf(entry.getKey()));
                if (entry.getValue() instanceof String text) {
                    out.add(text);
                }
                if (!directValuesOnly) {
                    collectStrings(entry.getValue(), out, false);
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object value : list) {
                collectStrings(value, out, directValuesOnly);
            }
        }
    }

    // ---------- filesystem helpers ----------

    private static Map<String, Path> filesByBase(Path dir, String suffix) throws IOException {
        Map<String, Path> out = new LinkedHashMap<>();
        try (var stream = Files.list(dir)) {
            for (Path path : stream.sorted().toList()) {
                String name = path.getFileName().toString();
                if (Files.isRegularFile(path) && name.toLowerCase(Locale.ROOT).endsWith(suffix)) {
                    out.put(name.substring(0, name.length() - suffix.length()), path);
                }
            }
        }
        return out;
    }

    private static String stripNamespace(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private static int bigEndianInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    private static Path locateRepoRoot() {
        String override = System.getProperty("fugu.tv.repoRoot");
        if (override != null && !override.isBlank()) {
            return Path.of(override).toAbsolutePath().normalize();
        }
        Path cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path firstWithDistribution = null;
        for (int depth = 0; depth < 8 && cursor != null; depth++) {
            Path contract = cursor.resolve("distribution/spikes/tv-models/tv_furniture_geometry_contract.json");
            if (Files.isRegularFile(contract)) {
                return cursor;
            }
            if (firstWithDistribution == null && Files.isDirectory(cursor.resolve("distribution/resourcepack"))
                    && Files.isRegularFile(cursor.resolve("settings.gradle.kts"))) {
                firstWithDistribution = cursor;
            }
            cursor = cursor.getParent();
        }
        if (firstWithDistribution != null) {
            return firstWithDistribution;
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize().getParent();
    }
}
