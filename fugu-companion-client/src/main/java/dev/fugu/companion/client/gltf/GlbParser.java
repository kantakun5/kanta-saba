package dev.fugu.companion.client.gltf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.fugu.companion.client.gltf.GltfModelData.AnimationClip;
import dev.fugu.companion.client.gltf.GltfModelData.Channel;
import dev.fugu.companion.client.gltf.GltfModelData.Interpolation;
import dev.fugu.companion.client.gltf.GltfModelData.MaterialData;
import dev.fugu.companion.client.gltf.GltfModelData.MeshPrimitive;
import dev.fugu.companion.client.gltf.GltfModelData.NodeData;
import dev.fugu.companion.client.gltf.GltfModelData.SkinData;
import dev.fugu.companion.client.gltf.GltfModelData.TargetPath;
import dev.fugu.companion.client.gltf.GltfModelData.TextureImage;

/**
 * Zero-dependency GLB 2.0 parser (strict built-in JSON parser, no Gson/Jackson).
 * Supports all glTF accessor component types, normalized accessors,
 * interleaved bufferViews ({@code byteStride}/{@code byteOffset}), node
 * {@code matrix} decomposition, and Blender exporter output.
 * Material texture indices are resolved through {@code textures} to the
 * {@code images} list index (the only lossless mapping given the model).
 */
public final class GlbParser {
    private GlbParser() {
    }

    private static final int MAGIC = 0x46546C67; // "glTF"
    private static final int CHUNK_JSON = 0x4E4F534A; // "JSON"
    private static final int CHUNK_BIN = 0x004E4942; // "BIN\0"
    private static final int MAX_BYTES = 64 * 1024 * 1024;

    public static GltfModelData parse(byte[] glbBytes) {
        if (glbBytes == null) {
            throw new IllegalArgumentException("glbBytes must not be null");
        }
        if (glbBytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("GLB exceeds 64MB limit: " + glbBytes.length);
        }
        if (glbBytes.length < 12) {
            throw new IllegalArgumentException("GLB too short: " + glbBytes.length);
        }
        int magic = getU32(glbBytes, 0);
        if (magic != MAGIC) {
            throw new IllegalArgumentException("Invalid GLB magic: 0x" + Integer.toHexString(magic));
        }
        int version = getU32(glbBytes, 4);
        if (version != 2) {
            throw new IllegalArgumentException("Unsupported GLB version: " + version);
        }
        long declared = Integer.toUnsignedLong(getU32(glbBytes, 8));
        if (declared > MAX_BYTES) {
            throw new IllegalArgumentException("GLB declared length exceeds 64MB: " + declared);
        }
        if (declared != glbBytes.length) {
            throw new IllegalArgumentException(
                    "GLB declared length " + declared + " != actual " + glbBytes.length);
        }

        byte[] jsonBytes = null;
        byte[] bin = new byte[0];
        boolean binSeen = false;
        int offset = 12;
        boolean first = true;
        while (offset < glbBytes.length) {
            if (glbBytes.length - offset < 8) {
                throw new IllegalArgumentException("Truncated chunk header at " + offset);
            }
            long chunkLen = Integer.toUnsignedLong(getU32(glbBytes, offset));
            int chunkType = getU32(glbBytes, offset + 4);
            offset += 8;
            if (chunkLen > glbBytes.length - offset) {
                throw new IllegalArgumentException("Chunk length exceeds file size");
            }
            int len = (int) chunkLen;
            if (first && chunkType != CHUNK_JSON) {
                throw new IllegalArgumentException("First GLB chunk must be JSON");
            }
            first = false;
            if (chunkType == CHUNK_JSON && jsonBytes == null) {
                jsonBytes = new byte[len];
                System.arraycopy(glbBytes, offset, jsonBytes, 0, len);
            } else if (chunkType == CHUNK_BIN && !binSeen) {
                bin = new byte[len];
                System.arraycopy(glbBytes, offset, bin, 0, len);
                binSeen = true;
            }
            // Unknown chunks are skipped per spec.
            offset += len;
        }
        if (jsonBytes == null) {
            throw new IllegalArgumentException("Missing JSON chunk");
        }
        String jsonText = new String(jsonBytes, StandardCharsets.UTF_8);
        Object parsed = new JsonParser(jsonText).parse();
        Map<String, Object> root = asObjectStrict(parsed, "root");

        return new Builder(root, bin).build();
    }

    public static GltfModelData parse(InputStream in) {
        if (in == null) {
            throw new IllegalArgumentException("InputStream must not be null");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            long total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_BYTES) {
                    throw new IllegalArgumentException("GLB exceeds 64MB limit");
                }
                out.write(buf, 0, n);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read GLB stream", e);
        }
        return parse(out.toByteArray());
    }

    private static int getU32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    // ------------------------------------------------------------------ builder

    private static final class BufferViewDef {
        int buffer;
        int byteOffset;
        int byteLength;
        int byteStride = -1;
    }

    private static final class AccessorDef {
        int bufferView = -1;
        int byteOffset;
        int componentType;
        int count;
        int components;
        int compSize;
        boolean normalized;
    }

    private static final class Builder {
        private final Map<String, Object> root;
        private final byte[] bin;
        private final List<BufferViewDef> bufferViews = new ArrayList<>();
        private final List<AccessorDef> accessors = new ArrayList<>();

        Builder(Map<String, Object> root, byte[] bin) {
            this.root = root;
            this.bin = bin;
            parseBufferViews();
            parseAccessors();
        }

        GltfModelData build() {
            List<NodeData> nodes = parseNodes();
            List<TextureImage> images = parseImages();
            int[] textureSource = parseTextures(images.size());
            List<MaterialData> materials = parseMaterials(textureSource);
            List<SkinData> skins = parseSkins();
            List<MeshPrimitive> primitives = parsePrimitives(nodes, materials.size());
            Map<String, AnimationClip> animations = parseAnimations(nodes.size());

            int[] roots = parseRoots(nodes);
            int[] topo = topoOrder(nodes, roots);

            Map<String, Integer> byName = new LinkedHashMap<>();
            for (int i = 0; i < nodes.size(); i++) {
                String name = nodes.get(i).name();
                if (!name.isEmpty()) {
                    byName.putIfAbsent(name, i);
                }
            }
            return new GltfModelData(primitives, materials, images, nodes, roots, topo,
                    skins, animations, byName);
        }

        private void parseBufferViews() {
            List<Object> arr = optArray(root, "bufferViews");
            for (Object o : arr) {
                Map<String, Object> m = asObjectStrict(o, "bufferView");
                BufferViewDef bv = new BufferViewDef();
                bv.buffer = optInt(m, "buffer", 0);
                bv.byteOffset = optInt(m, "byteOffset", 0);
                bv.byteLength = optInt(m, "byteLength", 0);
                bv.byteStride = has(m, "byteStride") ? optInt(m, "byteStride", -1) : -1;
                if (bv.buffer != 0) {
                    // Only buffer 0 (the BIN chunk) is embedded in a GLB.
                    throw new IllegalArgumentException("Unsupported external buffer: " + bv.buffer);
                }
                if (bv.byteOffset < 0 || bv.byteLength < 0) {
                    throw new IllegalArgumentException("Negative bufferView offset or length");
                }
                if ((long) bv.byteOffset + bv.byteLength > bin.length && bv.byteLength > 0) {
                    throw new IllegalArgumentException("bufferView extends past BIN chunk");
                }
                bufferViews.add(bv);
            }
            // Validate declared buffer lengths.
            List<Object> buffers = optArray(root, "buffers");
            if (!buffers.isEmpty()) {
                Map<String, Object> b0 = asObjectStrict(buffers.get(0), "buffer");
                if (has(b0, "uri")) {
                    throw new IllegalArgumentException("External buffer URI not supported in GLB");
                }
                int blen = optInt(b0, "byteLength", bin.length);
                if (blen > bin.length) {
                    throw new IllegalArgumentException("Buffer byteLength exceeds BIN chunk");
                }
            }
        }

        private void parseAccessors() {
            List<Object> arr = optArray(root, "accessors");
            for (Object o : arr) {
                Map<String, Object> m = asObjectStrict(o, "accessor");
                if (has(m, "sparse")) {
                    throw new IllegalArgumentException("Sparse accessors are not supported");
                }
                AccessorDef a = new AccessorDef();
                a.bufferView = optInt(m, "bufferView", -1);
                a.byteOffset = optInt(m, "byteOffset", 0);
                a.componentType = optInt(m, "componentType", 0);
                a.count = optInt(m, "count", 0);
                a.normalized = optBool(m, "normalized", false);
                String type = optString(m, "type", "");
                a.components = componentCount(type);
                a.compSize = componentSize(a.componentType);
                if (a.count < 0 || a.byteOffset < 0) {
                    throw new IllegalArgumentException("Invalid accessor");
                }
                accessors.add(a);
            }
        }

        private List<NodeData> parseNodes() {
            List<Object> arr = optArray(root, "nodes");
            int count = arr.size();
            int[] parent = new int[count];
            java.util.Arrays.fill(parent, -1);
            // First pass: children to derive parents.
            List<int[]> childrenList = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Map<String, Object> m = asObjectStrict(arr.get(i), "node");
                int[] ch = optIntArray(m, "children");
                for (int c : ch) {
                    if (c >= 0 && c < count) {
                        parent[c] = i;
                    }
                }
                childrenList.add(ch);
            }
            List<NodeData> nodes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Map<String, Object> m = asObjectStrict(arr.get(i), "node");
                String name = optString(m, "name", "");
                float[] baseT = {0f, 0f, 0f};
                float[] baseR = {0f, 0f, 0f, 1f};
                float[] baseS = {1f, 1f, 1f};
                List<Object> matrix = optArrayOrNull(m, "matrix");
                if (matrix != null) {
                    if (matrix.size() != 16) {
                        throw new IllegalArgumentException("Node matrix must have 16 elements");
                    }
                    float[] mm = new float[16];
                    for (int k = 0; k < 16; k++) {
                        mm[k] = numToFloat(matrix.get(k));
                    }
                    decomposeMatrix(mm, baseT, baseR, baseS);
                } else {
                    float[] t = optFloatArray(m, "translation");
                    if (t != null) {
                        copy3(t, baseT, 0f);
                    }
                    float[] r = optFloatArray(m, "rotation");
                    if (r != null && r.length >= 4) {
                        baseR[0] = sanitize(r[0], 0f);
                        baseR[1] = sanitize(r[1], 0f);
                        baseR[2] = sanitize(r[2], 0f);
                        baseR[3] = sanitize(r[3], 1f);
                        normalizeQuat(baseR, 0);
                    }
                    float[] s = optFloatArray(m, "scale");
                    if (s != null) {
                        copy3(s, baseS, 1f);
                    }
                }
                int meshIndex = optInt(m, "mesh", -1);
                int skinIndex = optInt(m, "skin", -1);
                nodes.add(new NodeData(name, i, parent[i], childrenList.get(i), baseT, baseR, baseS,
                        meshIndex, skinIndex));
            }
            return nodes;
        }

        private int[] parseRoots(List<NodeData> nodes) {
            List<Object> scenes = optArray(root, "scenes");
            if (!scenes.isEmpty()) {
                int sceneIdx = optInt(root, "scene", 0);
                if (sceneIdx >= 0 && sceneIdx < scenes.size()) {
                    Map<String, Object> sc = asObjectStrict(scenes.get(sceneIdx), "scene");
                    int[] raw = optIntArray(sc, "nodes");
                    List<Integer> valid = new ArrayList<>();
                    Set<Integer> seen = new HashSet<>();
                    for (int r : raw) {
                        if (r >= 0 && r < nodes.size() && seen.add(r)) {
                            valid.add(r);
                        }
                    }
                    if (!valid.isEmpty() || raw.length == 0) {
                        int[] out = new int[valid.size()];
                        for (int i = 0; i < out.length; i++) {
                            out[i] = valid.get(i);
                        }
                        return out;
                    }
                }
            }
            List<Integer> roots = new ArrayList<>();
            for (int i = 0; i < nodes.size(); i++) {
                if (nodes.get(i).parentIndex() < 0) {
                    roots.add(i);
                }
            }
            int[] out = new int[roots.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = roots.get(i);
            }
            return out;
        }

        private static int[] topoOrder(List<NodeData> nodes, int[] roots) {
            int n = nodes.size();
            boolean[] visited = new boolean[n];
            List<Integer> order = new ArrayList<>(n);
            // Iterative DFS pre-order: parents strictly before children.
            ArrayList<Integer> stack = new ArrayList<>();
            for (int i = roots.length - 1; i >= 0; i--) {
                if (roots[i] >= 0 && roots[i] < n) {
                    stack.add(roots[i]);
                }
            }
            while (!stack.isEmpty()) {
                int node = stack.remove(stack.size() - 1);
                if (visited[node]) {
                    continue;
                }
                visited[node] = true;
                order.add(node);
                int[] ch = nodes.get(node).children();
                for (int i = ch.length - 1; i >= 0; i--) {
                    int c = ch[i];
                    if (c >= 0 && c < n && !visited[c]) {
                        stack.add(c);
                    }
                }
            }
            for (int i = 0; i < n; i++) {
                if (!visited[i]) {
                    order.add(i);
                }
            }
            int[] out = new int[order.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = order.get(i);
            }
            return out;
        }

        private List<TextureImage> parseImages() {
            List<Object> arr = optArray(root, "images");
            List<TextureImage> images = new ArrayList<>(arr.size());
            for (Object o : arr) {
                Map<String, Object> m = asObjectStrict(o, "image");
                String name = optString(m, "name", "");
                String mime = optString(m, "mimeType", "");
                byte[] bytes = new byte[0];
                int bvIdx = optInt(m, "bufferView", -1);
                if (bvIdx >= 0) {
                    if (bvIdx >= bufferViews.size()) {
                        throw new IllegalArgumentException("Image bufferView out of range: " + bvIdx);
                    }
                    BufferViewDef bv = bufferViews.get(bvIdx);
                    if (bv.buffer != 0 || bv.byteOffset < 0
                            || (long) bv.byteOffset + bv.byteLength > bin.length) {
                        throw new IllegalArgumentException("Image bufferView out of BIN bounds");
                    }
                    bytes = new byte[bv.byteLength];
                    System.arraycopy(bin, bv.byteOffset, bytes, 0, bv.byteLength);
                }
                // External-uri images keep empty bytes (geometry still loads).
                images.add(new TextureImage(name, mime, bytes));
            }
            return images;
        }

        private int[] parseTextures(int imageCount) {
            List<Object> arr = optArray(root, "textures");
            int[] src = new int[arr.size()];
            for (int i = 0; i < arr.size(); i++) {
                Map<String, Object> m = asObjectStrict(arr.get(i), "texture");
                int s = optInt(m, "source", -1);
                src[i] = (s >= 0 && s < imageCount) ? s : -1;
            }
            return src;
        }

        private int resolveTexture(int texIndex, int[] textureSource) {
            if (texIndex < 0 || texIndex >= textureSource.length) {
                return -1;
            }
            return textureSource[texIndex];
        }

        private List<MaterialData> parseMaterials(int[] textureSource) {
            List<Object> arr = optArray(root, "materials");
            List<MaterialData> out = new ArrayList<>(arr.size());
            for (Object o : arr) {
                Map<String, Object> m = asObjectStrict(o, "material");
                String name = optString(m, "name", "");
                boolean doubleSided = optBool(m, "doubleSided", false);
                String alphaMode = optString(m, "alphaMode", "OPAQUE");

                float[] baseColorFactor = {1f, 1f, 1f, 1f};
                float[] emissiveFactor = {0f, 0f, 0f, 1f};
                int baseTex = -1;
                int emissiveTex = -1;
                float metallic = 1f;
                float roughness = 1f;

                Map<String, Object> pbr = optObjectOrNull(m, "pbrMetallicRoughness");
                if (pbr != null) {
                    float[] f = optFloatArray(pbr, "baseColorFactor");
                    if (f != null) {
                        copy4(f, baseColorFactor, 1f);
                    }
                    metallic = sanitize(optFloat(pbr, "metallicFactor", 1f), 1f);
                    roughness = sanitize(optFloat(pbr, "roughnessFactor", 1f), 1f);
                    Map<String, Object> tex = optObjectOrNull(pbr, "baseColorTexture");
                    if (tex != null) {
                        baseTex = resolveTexture(optInt(tex, "index", -1), textureSource);
                    }
                }
                float[] ef = optFloatArray(m, "emissiveFactor");
                if (ef != null) {
                    copy4(ef, emissiveFactor, 0f);
                    emissiveFactor[3] = sanitize(emissiveFactor[3], 1f);
                }
                Map<String, Object> et = optObjectOrNull(m, "emissiveTexture");
                if (et != null) {
                    emissiveTex = resolveTexture(optInt(et, "index", -1), textureSource);
                }
                out.add(new MaterialData(name, baseTex, emissiveTex, baseColorFactor, emissiveFactor,
                        doubleSided, alphaMode, metallic, roughness));
            }
            return out;
        }

        private List<SkinData> parseSkins() {
            List<Object> arr = optArray(root, "skins");
            List<SkinData> out = new ArrayList<>(arr.size());
            for (Object o : arr) {
                Map<String, Object> m = asObjectStrict(o, "skin");
                int[] joints = optIntArray(m, "joints");
                float[] ibm;
                int ibmAcc = optInt(m, "inverseBindMatrices", -1);
                if (ibmAcc >= 0) {
                    ibm = readFloats(ibmAcc, 16);
                    if (ibm.length != joints.length * 16) {
                        throw new IllegalArgumentException(
                                "inverseBindMatrices count does not match joints");
                    }
                    for (int i = 0; i < ibm.length; i++) {
                        ibm[i] = sanitize(ibm[i], 0f);
                    }
                } else {
                    ibm = new float[joints.length * 16];
                    for (int j = 0; j < joints.length; j++) {
                        int base = j * 16;
                        ibm[base] = 1f;
                        ibm[base + 5] = 1f;
                        ibm[base + 10] = 1f;
                        ibm[base + 15] = 1f;
                    }
                }
                out.add(new SkinData(joints, ibm));
            }
            return out;
        }

        private List<MeshPrimitive> parsePrimitives(List<NodeData> nodes, int materialCount) {
            // mesh index -> first node referencing it
            List<Object> meshes = optArray(root, "meshes");
            int[] meshNode = new int[meshes.size()];
            java.util.Arrays.fill(meshNode, -1);
            for (int i = 0; i < nodes.size(); i++) {
                int mi = nodes.get(i).meshIndex();
                if (mi >= 0 && mi < meshes.size() && meshNode[mi] < 0) {
                    meshNode[mi] = i;
                }
            }
            List<MeshPrimitive> out = new ArrayList<>();
            for (int meshIdx = 0; meshIdx < meshes.size(); meshIdx++) {
                Map<String, Object> mesh = asObjectStrict(meshes.get(meshIdx), "mesh");
                List<Object> prims = optArray(mesh, "primitives");
                int nodeIdx = meshNode[meshIdx];
                int skinIdx = nodeIdx >= 0 ? nodes.get(nodeIdx).skinIndex() : -1;
                for (Object po : prims) {
                    Map<String, Object> p = asObjectStrict(po, "primitive");
                    int mode = optInt(p, "mode", 4);
                    if (mode != 4) {
                        throw new IllegalArgumentException("Unsupported primitive mode: " + mode);
                    }
                    Map<String, Object> attrs = optObjectOrNull(p, "attributes");
                    if (attrs == null || !has(attrs, "POSITION")) {
                        throw new IllegalArgumentException("Primitive missing POSITION");
                    }
                    float[] positions = readFloats(optInt(attrs, "POSITION", -1), 3);
                    sanitizeAll(positions, 0f);
                    int vcount = positions.length / 3;

                    float[] normals = null;
                    if (has(attrs, "NORMAL")) {
                        normals = readFloats(optInt(attrs, "NORMAL", -1), 3);
                        sanitizeAll(normals, 0f);
                    }
                    float[] uvs;
                    if (has(attrs, "TEXCOORD_0")) {
                        uvs = readFloats(optInt(attrs, "TEXCOORD_0", -1), 2);
                        sanitizeAll(uvs, 0f);
                    } else {
                        uvs = new float[vcount * 2];
                    }
                    int[] joints = null;
                    float[] weights = null;
                    if (has(attrs, "JOINTS_0")) {
                        joints = readInts(optInt(attrs, "JOINTS_0", -1), 4);
                    }
                    if (has(attrs, "WEIGHTS_0")) {
                        weights = readFloats(optInt(attrs, "WEIGHTS_0", -1), 4);
                        normalizeWeights(weights, vcount, joints != null);
                    } else if (joints != null) {
                        weights = new float[vcount * 4];
                        for (int v = 0; v < vcount; v++) {
                            weights[v * 4] = 1f;
                        }
                    }

                    int[] indices;
                    if (has(p, "indices")) {
                        indices = readInts(optInt(p, "indices", -1), 1);
                        for (int ix : indices) {
                            if (ix < 0 || ix >= vcount) {
                                throw new IllegalArgumentException("Index out of range: " + ix);
                            }
                        }
                        if (indices.length % 3 != 0) {
                            int trimmed = indices.length - (indices.length % 3);
                            int[] t = new int[trimmed];
                            System.arraycopy(indices, 0, t, 0, trimmed);
                            indices = t;
                        }
                    } else {
                        indices = new int[vcount];
                        for (int i = 0; i < vcount; i++) {
                            indices[i] = i;
                        }
                        if (indices.length % 3 != 0) {
                            int trimmed = indices.length - (indices.length % 3);
                            int[] t = new int[trimmed];
                            System.arraycopy(indices, 0, t, 0, trimmed);
                            indices = t;
                        }
                    }

                    if (normals == null) {
                        normals = computeFaceNormals(positions, indices, vcount);
                    } else {
                        normalizeNormals(normals, vcount);
                    }

                    int matIdx = optInt(p, "material", -1);
                    if (matIdx < 0 || matIdx >= materialCount) {
                        matIdx = -1;
                    }
                    out.add(new MeshPrimitive(positions, normals, uvs, joints, weights, indices,
                            matIdx, nodeIdx, skinIdx));
                }
            }
            return out;
        }

        private Map<String, AnimationClip> parseAnimations(int nodeCount) {
            List<Object> arr = optArray(root, "animations");
            Map<String, AnimationClip> out = new LinkedHashMap<>();
            for (int ai = 0; ai < arr.size(); ai++) {
                Map<String, Object> anim = asObjectStrict(arr.get(ai), "animation");
                String name = optString(anim, "name", "");
                if (name.isEmpty()) {
                    name = "animation_" + ai;
                }
                List<Object> samplers = optArray(anim, "samplers");
                List<Object> channels = optArray(anim, "channels");
                List<Channel> clipChannels = new ArrayList<>();
                float minTime = Float.POSITIVE_INFINITY;
                float maxTime = 0f;
                for (Object co : channels) {
                    Map<String, Object> ch = asObjectStrict(co, "channel");
                    int samplerIdx = optInt(ch, "sampler", -1);
                    if (samplerIdx < 0 || samplerIdx >= samplers.size()) {
                        continue;
                    }
                    Map<String, Object> target = optObjectOrNull(ch, "target");
                    if (target == null) {
                        continue;
                    }
                    String pathStr = optString(target, "path", "");
                    TargetPath path;
                    int comps;
                    switch (pathStr) {
                        case "translation" -> {
                            path = TargetPath.TRANSLATION;
                            comps = 3;
                        }
                        case "rotation" -> {
                            path = TargetPath.ROTATION;
                            comps = 4;
                        }
                        case "scale" -> {
                            path = TargetPath.SCALE;
                            comps = 3;
                        }
                        default -> {
                            continue; // weights and anything else unsupported
                        }
                    }
                    int node = optInt(target, "node", -1);
                    if (node < 0 || node >= nodeCount) {
                        continue;
                    }
                    Map<String, Object> sampler = asObjectStrict(samplers.get(samplerIdx), "sampler");
                    String interpStr = optString(sampler, "interpolation", "LINEAR");
                    Interpolation interp = switch (interpStr) {
                        case "STEP" -> Interpolation.STEP;
                        case "CUBICSPLINE" -> Interpolation.CUBICSPLINE;
                        default -> Interpolation.LINEAR;
                    };
                    int inAcc = optInt(sampler, "input", -1);
                    int outAcc = optInt(sampler, "output", -1);
                    if (inAcc < 0 || outAcc < 0) {
                        continue;
                    }
                    float[] times = readFloats(inAcc, 1);
                    // Sanitize times: non-finite -> previous, enforce monotonic.
                    float prev = 0f;
                    for (int i = 0; i < times.length; i++) {
                        if (!Float.isFinite(times[i])) {
                            times[i] = prev;
                        }
                        if (times[i] < prev) {
                            times[i] = prev;
                        }
                        prev = times[i];
                    }
                    float[] values = readFloats(outAcc, comps);
                    int keysPerValue = interp == Interpolation.CUBICSPLINE ? 3 : 1;
                    long expected = (long) times.length * comps * keysPerValue;
                    if (values.length != expected) {
                        throw new IllegalArgumentException(
                                "Animation output size mismatch for channel " + pathStr);
                    }
                    if (path == TargetPath.TRANSLATION) {
                        sanitizeAll(values, 0f);
                    } else if (path == TargetPath.SCALE) {
                        for (int i = 0; i < values.length; i++) {
                            if (!Float.isFinite(values[i])) {
                                values[i] = 1f;
                            }
                        }
                    } else { // ROTATION
                        if (interp == Interpolation.CUBICSPLINE) {
                            // Only the value quaternion of each triple is normalized;
                            // tangents are derivatives and must stay untouched
                            // (except non-finite -> 0).
                            for (int i = 0; i < values.length; i++) {
                                if (!Float.isFinite(values[i])) {
                                    values[i] = 0f;
                                }
                            }
                            for (int k = 0; k < times.length; k++) {
                                normalizeQuat(values, k * comps * 3 + comps);
                            }
                        } else {
                            sanitizeAll(values, 0f);
                            for (int k = 0; k < times.length; k++) {
                                normalizeQuat(values, k * comps);
                            }
                        }
                    }
                    if (times.length > 0) {
                        minTime = Math.min(minTime, times[0]);
                        maxTime = Math.max(maxTime, times[times.length - 1]);
                    }
                    clipChannels.add(new Channel(node, path, interp, times, values));
                }
                float duration = maxTime;
                if (!clipChannels.isEmpty() && Float.isFinite(minTime) && minTime > 0f) {
                    for (Channel c : clipChannels) {
                        float[] tArr = c.times();
                        for (int ti = 0; ti < tArr.length; ti++) {
                            tArr[ti] = Math.max(0f, tArr[ti] - minTime);
                        }
                    }
                    duration = Math.max(0f, maxTime - minTime);
                }
                out.put(name, new AnimationClip(name, duration, clipChannels));
            }
            return out;
        }

        // ---------------------------------------------------------- accessors

        float[] readFloats(int accessorIdx, int expectedComponents) {
            AccessorDef a = getAccessor(accessorIdx);
            if (expectedComponents > 0 && a.components != expectedComponents) {
                throw new IllegalArgumentException(
                        "Accessor component count " + a.components + " != expected " + expectedComponents);
            }
            int elemSize = a.compSize * a.components;
            int stride = strideOf(a, elemSize);
            checkBounds(a, elemSize, stride);
            long total = (long) a.count * a.components;
            if (total > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Accessor too large");
            }
            float[] out = new float[(int) total];
            if (a.bufferView < 0) {
                return out; // zero-filled accessor (allowed by glTF)
            }
            BufferViewDef bv = bufferViews.get(a.bufferView);
            int base = bv.byteOffset + a.byteOffset;
            for (int i = 0; i < a.count; i++) {
                int elemOff = base + i * stride;
                for (int c = 0; c < a.components; c++) {
                    int p = elemOff + c * a.compSize;
                    out[i * a.components + c] = readComponentFloat(p, a.componentType, a.normalized);
                }
            }
            return out;
        }

        int[] readInts(int accessorIdx, int expectedComponents) {
            AccessorDef a = getAccessor(accessorIdx);
            if (expectedComponents > 0 && a.components != expectedComponents) {
                throw new IllegalArgumentException(
                        "Accessor component count " + a.components + " != expected " + expectedComponents);
            }
            if (a.componentType == 5126) {
                throw new IllegalArgumentException("Float accessor used where integers required");
            }
            int elemSize = a.compSize * a.components;
            int stride = strideOf(a, elemSize);
            checkBounds(a, elemSize, stride);
            long total = (long) a.count * a.components;
            if (total > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Accessor too large");
            }
            int[] out = new int[(int) total];
            if (a.bufferView < 0) {
                return out;
            }
            BufferViewDef bv = bufferViews.get(a.bufferView);
            int base = bv.byteOffset + a.byteOffset;
            for (int i = 0; i < a.count; i++) {
                int elemOff = base + i * stride;
                for (int c = 0; c < a.components; c++) {
                    int p = elemOff + c * a.compSize;
                    long v = readComponentLong(p, a.componentType);
                    if (v > Integer.MAX_VALUE || v < Integer.MIN_VALUE) {
                        throw new IllegalArgumentException("Integer accessor value out of range");
                    }
                    out[i * a.components + c] = (int) v;
                }
            }
            return out;
        }

        private AccessorDef getAccessor(int idx) {
            if (idx < 0 || idx >= accessors.size()) {
                throw new IllegalArgumentException("Accessor out of range: " + idx);
            }
            return accessors.get(idx);
        }

        private int strideOf(AccessorDef a, int elemSize) {
            if (a.bufferView < 0) {
                return elemSize;
            }
            BufferViewDef bv = bufferViews.get(a.bufferView);
            int stride = bv.byteStride >= 0 ? bv.byteStride : elemSize;
            if (stride < elemSize) {
                throw new IllegalArgumentException("bufferView byteStride smaller than element");
            }
            return stride;
        }

        private void checkBounds(AccessorDef a, int elemSize, int stride) {
            if (a.bufferView < 0 || a.count == 0) {
                return;
            }
            BufferViewDef bv = bufferViews.get(a.bufferView);
            long end = (long) bv.byteOffset + a.byteOffset
                    + (long) (a.count - 1) * stride + elemSize;
            if (bv.byteOffset < 0 || a.byteOffset < 0 || end > bin.length || end < 0) {
                throw new IllegalArgumentException("Accessor extends past BIN chunk");
            }
            // Also must lie inside its bufferView when that view has a length.
            long viewEnd = (long) bv.byteOffset + bv.byteLength;
            long accEnd = (long) bv.byteOffset + a.byteOffset
                    + (long) (a.count - 1) * stride + elemSize;
            if (bv.byteLength > 0 && accEnd > viewEnd) {
                throw new IllegalArgumentException("Accessor extends past its bufferView");
            }
        }

        private float readComponentFloat(int p, int ct, boolean normalized) {
            switch (ct) {
                case 5120: {
                    float v = (byte) bin[p];
                    return normalized ? Math.max(v / 127f, -1f) : v;
                }
                case 5121: {
                    float v = bin[p] & 0xFF;
                    return normalized ? v / 255f : v;
                }
                case 5122: {
                    float v = (short) ((bin[p] & 0xFF) | ((bin[p + 1] & 0xFF) << 8));
                    return normalized ? Math.max(v / 32767f, -1f) : v;
                }
                case 5123: {
                    float v = (bin[p] & 0xFF) | ((bin[p + 1] & 0xFF) << 8);
                    return normalized ? v / 65535f : v;
                }
                case 5125: {
                    long v = readU32(p);
                    return normalized ? (float) (v / 4294967295.0) : (float) v;
                }
                case 5126: {
                    if (normalized) {
                        throw new IllegalArgumentException("Float accessor cannot be normalized");
                    }
                    return Float.intBitsToFloat(getU32(bin, p));
                }
                default:
                    throw new IllegalArgumentException("Unsupported componentType: " + ct);
            }
        }

        private long readComponentLong(int p, int ct) {
            switch (ct) {
                case 5120:
                    return (byte) bin[p];
                case 5121:
                    return bin[p] & 0xFFL;
                case 5122:
                    return (short) ((bin[p] & 0xFF) | ((bin[p + 1] & 0xFF) << 8));
                case 5123:
                    return (bin[p] & 0xFF) | ((bin[p + 1] & 0xFF) << 8);
                case 5125:
                    return readU32(p);
                default:
                    throw new IllegalArgumentException("Unsupported componentType: " + ct);
            }
        }

        private long readU32(int p) {
            return (bin[p] & 0xFFL)
                    | ((bin[p + 1] & 0xFFL) << 8)
                    | ((bin[p + 2] & 0xFFL) << 16)
                    | ((bin[p + 3] & 0xFFL) << 24);
        }
    }

    // ------------------------------------------------------------- geometry

    private static float[] computeFaceNormals(float[] positions, int[] indices, int vcount) {
        float[] normals = new float[vcount * 3];
        for (int i = 0; i + 2 < indices.length; i += 3) {
            int a = indices[i] * 3;
            int b = indices[i + 1] * 3;
            int c = indices[i + 2] * 3;
            float ax = positions[a], ay = positions[a + 1], az = positions[a + 2];
            float e1x = positions[b] - ax, e1y = positions[b + 1] - ay, e1z = positions[b + 2] - az;
            float e2x = positions[c] - ax, e2y = positions[c + 1] - ay, e2z = positions[c + 2] - az;
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            normals[a] += nx; normals[a + 1] += ny; normals[a + 2] += nz;
            normals[b] += nx; normals[b + 1] += ny; normals[b + 2] += nz;
            normals[c] += nx; normals[c + 1] += ny; normals[c + 2] += nz;
        }
        normalizeNormals(normals, vcount);
        return normals;
    }

    private static void normalizeNormals(float[] normals, int vcount) {
        for (int v = 0; v < vcount; v++) {
            int o = v * 3;
            float x = sanitize(normals[o], 0f);
            float y = sanitize(normals[o + 1], 0f);
            float z = sanitize(normals[o + 2], 0f);
            float len2 = x * x + y * y + z * z;
            if (len2 > 1e-12f && Float.isFinite(len2)) {
                float inv = 1f / (float) Math.sqrt(len2);
                normals[o] = x * inv;
                normals[o + 1] = y * inv;
                normals[o + 2] = z * inv;
            } else {
                normals[o] = 0f;
                normals[o + 1] = 1f;
                normals[o + 2] = 0f;
            }
        }
    }

    private static void normalizeWeights(float[] weights, int vcount, boolean hasJoints) {
        for (int v = 0; v < vcount; v++) {
            int o = v * 4;
            float sum = 0f;
            for (int k = 0; k < 4; k++) {
                float w = weights[o + k];
                if (!Float.isFinite(w) || w < 0f) {
                    w = 0f;
                }
                weights[o + k] = w;
                sum += w;
            }
            if (sum > 1e-12f) {
                float inv = 1f / sum;
                for (int k = 0; k < 4; k++) {
                    weights[o + k] *= inv;
                }
            } else if (hasJoints) {
                weights[o] = 1f;
                weights[o + 1] = 0f;
                weights[o + 2] = 0f;
                weights[o + 3] = 0f;
            }
        }
    }

    private static void decomposeMatrix(float[] m, float[] outT, float[] outR, float[] outS) {
        outT[0] = sanitize(m[12], 0f);
        outT[1] = sanitize(m[13], 0f);
        outT[2] = sanitize(m[14], 0f);
        float c0x = m[0], c0y = m[1], c0z = m[2];
        float c1x = m[4], c1y = m[5], c1z = m[6];
        float c2x = m[8], c2y = m[9], c2z = m[10];
        float sx = (float) Math.sqrt(c0x * c0x + c0y * c0y + c0z * c0z);
        float sy = (float) Math.sqrt(c1x * c1x + c1y * c1y + c1z * c1z);
        float sz = (float) Math.sqrt(c2x * c2x + c2y * c2y + c2z * c2z);
        if (!Float.isFinite(sx)) sx = 0f;
        if (!Float.isFinite(sy)) sy = 0f;
        if (!Float.isFinite(sz)) sz = 0f;
        float det = c0x * (c1y * c2z - c1z * c2y)
                - c1x * (c0y * c2z - c0z * c2y)
                + c2x * (c0y * c1z - c0z * c1y);
        if (det < 0f) {
            sx = -sx;
        }
        outS[0] = sx != 0f ? sx : 1f;
        outS[1] = sy != 0f ? sy : 1f;
        outS[2] = sz != 0f ? sz : 1f;
        float n0x = sx != 0f ? c0x / sx : 1f;
        float n0y = sx != 0f ? c0y / sx : 0f;
        float n0z = sx != 0f ? c0z / sx : 0f;
        float n1x = sy != 0f ? c1x / sy : 0f;
        float n1y = sy != 0f ? c1y / sy : 1f;
        float n1z = sy != 0f ? c1z / sy : 0f;
        float n2x = sz != 0f ? c2x / sz : 0f;
        float n2y = sz != 0f ? c2y / sz : 0f;
        float n2z = sz != 0f ? c2z / sz : 1f;
        // Rows of the rotation matrix.
        float r00 = n0x, r10 = n0y, r20 = n0z;
        float r01 = n1x, r11 = n1y, r21 = n1z;
        float r02 = n2x, r12 = n2y, r22 = n2z;
        float trace = r00 + r11 + r22;
        float x, y, z, w;
        if (trace > 0f) {
            float s = (float) Math.sqrt(trace + 1f) * 2f;
            w = 0.25f * s;
            x = (r21 - r12) / s;
            y = (r02 - r20) / s;
            z = (r10 - r01) / s;
        } else if (r00 > r11 && r00 > r22) {
            float s = (float) Math.sqrt(1f + r00 - r11 - r22) * 2f;
            if (s == 0f) { x = 1f; y = 0f; z = 0f; w = 0f; }
            else {
                w = (r21 - r12) / s;
                x = 0.25f * s;
                y = (r01 + r10) / s;
                z = (r02 + r20) / s;
            }
        } else if (r11 > r22) {
            float s = (float) Math.sqrt(1f + r11 - r00 - r22) * 2f;
            if (s == 0f) { x = 0f; y = 1f; z = 0f; w = 0f; }
            else {
                w = (r02 - r20) / s;
                x = (r01 + r10) / s;
                y = 0.25f * s;
                z = (r12 + r21) / s;
            }
        } else {
            float s = (float) Math.sqrt(1f + r22 - r00 - r11) * 2f;
            if (s == 0f) { x = 0f; y = 0f; z = 1f; w = 0f; }
            else {
                w = (r10 - r01) / s;
                x = (r02 + r20) / s;
                y = (r12 + r21) / s;
                z = 0.25f * s;
            }
        }
        outR[0] = x;
        outR[1] = y;
        outR[2] = z;
        outR[3] = w;
        normalizeQuat(outR, 0);
    }

    // --------------------------------------------------------------- helpers

    private static int componentSize(int ct) {
        return switch (ct) {
            case 5120, 5121 -> 1;
            case 5122, 5123 -> 2;
            case 5125, 5126 -> 4;
            default -> throw new IllegalArgumentException("Unsupported componentType: " + ct);
        };
    }

    private static int componentCount(String type) {
        return switch (type) {
            case "SCALAR" -> 1;
            case "VEC2" -> 2;
            case "VEC3" -> 3;
            case "VEC4" -> 4;
            case "MAT2" -> 4;
            case "MAT3" -> 9;
            case "MAT4" -> 16;
            default -> throw new IllegalArgumentException("Unsupported accessor type: " + type);
        };
    }

    private static float sanitize(float v, float fallback) {
        return Float.isFinite(v) ? v : fallback;
    }

    private static void sanitizeAll(float[] a, float fallback) {
        for (int i = 0; i < a.length; i++) {
            if (!Float.isFinite(a[i])) {
                a[i] = fallback;
            }
        }
    }

    private static void normalizeQuat(float[] q, int off) {
        float x = sanitize(q[off], 0f);
        float y = sanitize(q[off + 1], 0f);
        float z = sanitize(q[off + 2], 0f);
        float w = sanitize(q[off + 3], 0f);
        float len2 = x * x + y * y + z * z + w * w;
        if (len2 > 1e-12f && Float.isFinite(len2)) {
            float inv = 1f / (float) Math.sqrt(len2);
            q[off] = x * inv;
            q[off + 1] = y * inv;
            q[off + 2] = z * inv;
            q[off + 3] = w * inv;
        } else {
            q[off] = 0f;
            q[off + 1] = 0f;
            q[off + 2] = 0f;
            q[off + 3] = 1f;
        }
    }

    private static void copy3(float[] src, float[] dst, float pad) {
        for (int i = 0; i < 3; i++) {
            dst[i] = src.length > i ? sanitize(src[i], pad) : pad;
        }
    }

    private static void copy4(float[] src, float[] dst, float pad) {
        for (int i = 0; i < 4; i++) {
            dst[i] = src.length > i ? sanitize(src[i], pad) : pad;
        }
    }

    private static boolean has(Map<String, Object> m, String key) {
        return m.containsKey(key) && m.get(key) != null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObjectStrict(Object o, String what) {
        if (o instanceof Map) {
            return (Map<String, Object>) o;
        }
        throw new IllegalArgumentException("Expected JSON object for " + what);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> optArray(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return List.of();
        }
        if (v instanceof List) {
            return (List<Object>) v;
        }
        throw new IllegalArgumentException("Expected JSON array for \"" + key + "\"");
    }

    @SuppressWarnings("unchecked")
    private static List<Object> optArrayOrNull(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof List) {
            return (List<Object>) v;
        }
        throw new IllegalArgumentException("Expected JSON array for \"" + key + "\"");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> optObjectOrNull(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Map) {
            return (Map<String, Object>) v;
        }
        throw new IllegalArgumentException("Expected JSON object for \"" + key + "\"");
    }

    private static String optString(Map<String, Object> m, String key, String def) {
        Object v = m.get(key);
        if (v == null) {
            return def;
        }
        if (v instanceof String s) {
            return s;
        }
        throw new IllegalArgumentException("Expected string for \"" + key + "\"");
    }

    private static int optInt(Map<String, Object> m, String key, int def) {
        Object v = m.get(key);
        if (v == null) {
            return def;
        }
        if (v instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Expected integer for \"" + key + "\": " + d);
            }
            return d.intValue();
        }
        throw new IllegalArgumentException("Expected number for \"" + key + "\"");
    }

    private static float optFloat(Map<String, Object> m, String key, float def) {
        Object v = m.get(key);
        if (v == null) {
            return def;
        }
        return numToFloat(v);
    }

    private static float numToFloat(Object v) {
        if (v instanceof Double d) {
            return d.floatValue();
        }
        throw new IllegalArgumentException("Expected number, got: " + v);
    }

    private static boolean optBool(Map<String, Object> m, String key, boolean def) {
        Object v = m.get(key);
        if (v == null) {
            return def;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException("Expected boolean for \"" + key + "\"");
    }

    private static float[] optFloatArray(Map<String, Object> m, String key) {
        List<Object> arr = optArrayOrNull(m, key);
        if (arr == null) {
            return null;
        }
        float[] out = new float[arr.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = numToFloat(arr.get(i));
        }
        return out;
    }

    private static int[] optIntArray(Map<String, Object> m, String key) {
        List<Object> arr = optArrayOrNull(m, key);
        if (arr == null) {
            return new int[0];
        }
        int[] out = new int[arr.size()];
        for (int i = 0; i < out.length; i++) {
            Object v = arr.get(i);
            if (!(v instanceof Double d) || !Double.isFinite(d) || d != Math.rint(d)) {
                throw new IllegalArgumentException("Expected integer array for \"" + key + "\"");
            }
            out[i] = d.intValue();
        }
        return out;
    }

    // ------------------------------------------------------------- JSON parser

    private static final class JsonParser {
        private final String s;
        private final int len;
        private int pos;

        JsonParser(String s) {
            this.s = s;
            this.len = s.length();
        }

        Object parse() {
            skipWs();
            Object v = parseValue();
            skipWs();
            if (pos != len) {
                throw error("Trailing characters");
            }
            return v;
        }

        private IllegalArgumentException error(String msg) {
            return new IllegalArgumentException("JSON error at " + pos + ": " + msg);
        }

        private void skipWs() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private char peek() {
            if (pos >= len) {
                throw error("Unexpected end of input");
            }
            return s.charAt(pos);
        }

        private Object parseValue() {
            skipWs();
            char c = peek();
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> {
                    expectLiteral("true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expectLiteral("false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expectLiteral("null");
                    yield null;
                }
                default -> parseNumber();
            };
        }

        private void expectLiteral(String lit) {
            if (pos + lit.length() > len || !s.regionMatches(pos, lit, 0, lit.length())) {
                throw error("Invalid literal");
            }
            pos += lit.length();
        }

        private Map<String, Object> parseObject() {
            pos++; // {
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < len && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (peek() != '"') {
                    throw error("Expected object key string");
                }
                String key = parseString();
                skipWs();
                if (peek() != ':') {
                    throw error("Expected ':'");
                }
                pos++;
                Object value = parseValue();
                map.put(key, value);
                skipWs();
                char c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == '}') {
                    pos++;
                    return map;
                } else {
                    throw error("Expected ',' or '}'");
                }
            }
        }

        private List<Object> parseArray() {
            pos++; // [
            List<Object> list = new ArrayList<>();
            skipWs();
            if (pos < len && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                char c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == ']') {
                    pos++;
                    return list;
                } else {
                    throw error("Expected ',' or ']'");
                }
            }
        }

        private String parseString() {
            pos++; // opening quote
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= len) {
                    throw error("Unterminated string");
                }
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw error("Unterminated escape");
                    }
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            int cp = parseHex4();
                            if (Character.isHighSurrogate((char) cp)
                                    && pos + 1 < len && s.charAt(pos) == '\\' && s.charAt(pos + 1) == 'u') {
                                pos += 2;
                                int lo = parseHex4();
                                if (Character.isLowSurrogate((char) lo)) {
                                    sb.appendCodePoint(Character.toCodePoint((char) cp, (char) lo));
                                } else {
                                    sb.append((char) cp);
                                    sb.append((char) lo);
                                }
                            } else {
                                sb.append((char) cp);
                            }
                        }
                        default -> throw error("Invalid escape \\" + e);
                    }
                } else if (c < 0x20) {
                    throw error("Control character in string");
                } else {
                    sb.append(c);
                }
            }
        }

        private int parseHex4() {
            if (pos + 4 > len) {
                throw error("Truncated \\u escape");
            }
            int v = 0;
            for (int i = 0; i < 4; i++) {
                int d = Character.digit(s.charAt(pos++), 16);
                if (d < 0) {
                    throw error("Invalid hex digit");
                }
                v = (v << 4) | d;
            }
            return v;
        }

        private Double parseNumber() {
            int start = pos;
            if (pos < len && s.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= len) {
                throw error("Invalid number");
            }
            char c = s.charAt(pos);
            if (c == '0') {
                pos++;
            } else if (c >= '1' && c <= '9') {
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            } else {
                throw error("Invalid number");
            }
            if (pos < len && s.charAt(pos) == '.') {
                pos++;
                if (pos >= len || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw error("Invalid fraction");
                }
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= len || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw error("Invalid exponent");
                }
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            String text = s.substring(start, pos);
            try {
                double d = Double.parseDouble(text);
                if (!Double.isFinite(d)) {
                    throw error("Non-finite number");
                }
                return d;
            } catch (NumberFormatException ex) {
                throw error("Invalid number: " + text);
            }
        }
    }

}
