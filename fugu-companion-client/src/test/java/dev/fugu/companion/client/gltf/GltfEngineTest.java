package dev.fugu.companion.client.gltf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.fugu.companion.client.gltf.GltfCpuSkinner.SkinnedBuffer;
import dev.fugu.companion.client.gltf.GltfModelData.AnimationClip;
import dev.fugu.companion.client.gltf.GltfModelData.MaterialData;
import dev.fugu.companion.client.gltf.GltfModelData.MeshPrimitive;
import dev.fugu.companion.client.gltf.GltfModelData.NodeData;
import dev.fugu.companion.client.gltf.GltfPoseBlender.NodePose;
import org.junit.jupiter.api.Test;

class GltfEngineTest {
    private static final double EPS = 1e-3;
    private static final float S45 = 0.7071068f;

    // ------------------------------------------------------------ GLB builder

    private static final class BinBuilder {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final List<String> bufferViews = new ArrayList<>();
        final List<String> accessors = new ArrayList<>();

        int addBlob(byte[] bytes) {
            while (out.size() % 4 != 0) {
                out.write(0);
            }
            int off = out.size();
            out.writeBytes(bytes);
            return off;
        }

        int addFloats(float... vals) {
            ByteBuffer bb = ByteBuffer.allocate(vals.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (float v : vals) {
                bb.putFloat(v);
            }
            return addBlob(bb.array());
        }

        int addUBytes(int... vals) {
            byte[] b = new byte[vals.length];
            for (int i = 0; i < vals.length; i++) {
                b[i] = (byte) vals[i];
            }
            return addBlob(b);
        }

        int addUShorts(int... vals) {
            ByteBuffer bb = ByteBuffer.allocate(vals.length * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int v : vals) {
                bb.putShort((short) v);
            }
            return addBlob(bb.array());
        }

        int bufferView(int offset, int length) {
            return bufferView(offset, length, -1);
        }

        int bufferView(int offset, int length, int stride) {
            int idx = bufferViews.size();
            String s = "{\"buffer\":0,\"byteOffset\":" + offset + ",\"byteLength\":" + length
                    + (stride >= 0 ? ",\"byteStride\":" + stride : "") + "}";
            bufferViews.add(s);
            return idx;
        }

        int accessor(int bv, int byteOffset, int componentType, int count, String type, boolean normalized) {
            int idx = accessors.size();
            accessors.add("{\"bufferView\":" + bv + ",\"byteOffset\":" + byteOffset
                    + ",\"componentType\":" + componentType + ",\"count\":" + count
                    + ",\"type\":\"" + type + "\""
                    + (normalized ? ",\"normalized\":true" : "") + "}");
            return idx;
        }

        byte[] bytes() {
            return out.toByteArray();
        }
    }

    private static void writeIntLE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static byte[] buildGlb(String json, byte[] bin) {
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        int jsonPadded = (jsonBytes.length + 3) & ~3;
        int binPadded = (bin.length + 3) & ~3;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeIntLE(out, 0x46546C67);
        writeIntLE(out, 2);
        writeIntLE(out, 12 + 8 + jsonPadded + 8 + binPadded);
        writeIntLE(out, jsonPadded);
        writeIntLE(out, 0x4E4F534A);
        out.writeBytes(jsonBytes);
        for (int i = jsonBytes.length; i < jsonPadded; i++) {
            out.write(' ');
        }
        writeIntLE(out, binPadded);
        writeIntLE(out, 0x004E4942);
        out.writeBytes(bin);
        for (int i = bin.length; i < binPadded; i++) {
            out.write(0);
        }
        return out.toByteArray();
    }

    private static float[] translationMatrix(float x, float y, float z) {
        float[] m = new float[16];
        m[0] = 1f;
        m[5] = 1f;
        m[10] = 1f;
        m[12] = x;
        m[13] = y;
        m[14] = z;
        m[15] = 1f;
        return m;
    }

    private static float[] concat(float[]... parts) {
        int n = 0;
        for (float[] p : parts) {
            n += p.length;
        }
        float[] out = new float[n];
        int o = 0;
        for (float[] p : parts) {
            System.arraycopy(p, 0, out, o, p.length);
            o += p.length;
        }
        return out;
    }

    private static byte[] mainGlb() {
        BinBuilder b = new BinBuilder();
        // Skinned quad-ish primitive (4 verts). Bind-world positions.
        int bvPos = b.bufferView(b.addFloats(
                0.5f, 2f, 0f,
                0f, 1.5f, 0f,
                0f, 1f, 0f,
                0.25f, 1.75f, 0f), 48);
        int accPos = b.accessor(bvPos, 0, 5126, 4, "VEC3", false);
        int bvNorm = b.bufferView(b.addFloats(
                0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f), 48);
        int accNorm = b.accessor(bvNorm, 0, 5126, 4, "VEC3", false);
        int bvUv = b.bufferView(b.addFloats(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), 32);
        int accUv = b.accessor(bvUv, 0, 5126, 4, "VEC2", false);
        int bvJoints = b.bufferView(b.addUBytes(
                2, 0, 0, 0,
                1, 0, 0, 0,
                0, 0, 0, 0,
                0, 1, 2, 3), 16);
        int accJoints = b.accessor(bvJoints, 0, 5121, 4, "VEC4", false);
        int bvWeights = b.bufferView(b.addUBytes(
                255, 0, 0, 0,
                0, 255, 0, 0,
                255, 0, 0, 0,
                64, 64, 64, 64), 16);
        int accWeights = b.accessor(bvWeights, 0, 5121, 4, "VEC4", true);
        int bvIdx = b.bufferView(b.addUShorts(0, 1, 2, 0, 2, 3), 12);
        int accIdx = b.accessor(bvIdx, 0, 5123, 6, "SCALAR", false);

        // Rigid sword: interleaved position+normal in one bufferView (stride 24).
        int bvRigid = b.bufferView(b.addFloats(
                0f, 0f, 0f, 0f, 0f, 1f,
                1f, 0f, 0f, 0f, 0f, 1f,
                0f, 1f, 0f, 0f, 0f, 1f), 72, 24);
        int accRigidPos = b.accessor(bvRigid, 0, 5126, 3, "VEC3", false);
        int accRigidNorm = b.accessor(bvRigid, 12, 5126, 3, "VEC3", false);
        int bvRigidIdx = b.bufferView(b.addUShorts(0, 1, 2), 6);
        int accRigidIdx = b.accessor(bvRigidIdx, 0, 5123, 3, "SCALAR", false);

        // Inverse bind matrices for joints [Hips, Spine, RightHand, Head].
        int bvIbm = b.bufferView(b.addFloats(concat(
                translationMatrix(0f, -1f, 0f),
                translationMatrix(0f, -1.5f, 0f),
                translationMatrix(-0.5f, -2f, 0f),
                translationMatrix(0f, -2.1f, 0f))), 256);
        int accIbm = b.accessor(bvIbm, 0, 5126, 4, "MAT4", false);

        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 1, 2, 3};
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 9, 9};
        int bvJpeg = b.bufferView(b.addBlob(jpeg), jpeg.length);
        int bvPng = b.bufferView(b.addBlob(png), png.length);

        int bvTimes = b.bufferView(b.addFloats(0f, 1f), 8);
        int accTimes = b.accessor(bvTimes, 0, 5126, 2, "SCALAR", false);
        int bvSpin = b.bufferView(b.addFloats(0f, 0f, 0f, 1f, 0f, 0f, S45, S45), 32);
        int accSpin = b.accessor(bvSpin, 0, 5126, 2, "VEC4", false);
        int bvFlip = b.bufferView(b.addFloats(0f, 0f, S45, S45, 0f, 0f, -S45, -S45), 32);
        int accFlip = b.accessor(bvFlip, 0, 5126, 2, "VEC4", false);
        int bvStep = b.bufferView(b.addFloats(0f, 1f, 0f, 10f, 1f, 0f), 24);
        int accStep = b.accessor(bvStep, 0, 5126, 2, "VEC3", false);
        int bvCubic = b.bufferView(b.addFloats(
                0f, 0f, 0f, 0f, 1f, 0f, 2f, 0f, 0f,
                2f, 0f, 0f, 2f, 1f, 0f, 0f, 0f, 0f), 72);
        int accCubic = b.accessor(bvCubic, 0, 5126, 6, "VEC3", false);

        byte[] bin = b.bytes();
        String json = "{"
                + "\"asset\":{\"version\":\"2.0\",\"generator\":\"test\"},"
                + "\"scene\":0,\"scenes\":[{\"name\":\"Scene\",\"nodes\":[0,4]}],"
                + "\"nodes\":["
                + "{\"name\":\"Hips\",\"translation\":[0,1,0],\"children\":[1,5]},"
                + "{\"name\":\"Spine\",\"translation\":[0,0.5,0],\"children\":[2,3]},"
                + "{\"name\":\"RightHand\",\"translation\":[0.5,0.5,0],\"mesh\":1},"
                + "{\"name\":\"Head\",\"translation\":[0,0.6,0]},"
                + "{\"name\":\"Body\",\"mesh\":0,\"skin\":0},"
                + "{\"name\":\"cape_0\",\"translation\":[0,0.3,-0.2],\"children\":[6]},"
                + "{\"name\":\"cape_1\",\"translation\":[0,-0.3,0]}"
                + "],"
                + "\"meshes\":["
                + "{\"name\":\"BodyMesh\",\"primitives\":[{\"attributes\":{"
                + "\"POSITION\":" + accPos + ",\"NORMAL\":" + accNorm
                + ",\"TEXCOORD_0\":" + accUv + ",\"JOINTS_0\":" + accJoints
                + ",\"WEIGHTS_0\":" + accWeights + "},\"indices\":" + accIdx + ",\"material\":0}]},"
                + "{\"name\":\"Sword\",\"primitives\":[{\"attributes\":{"
                + "\"POSITION\":" + accRigidPos + ",\"NORMAL\":" + accRigidNorm
                + "},\"indices\":" + accRigidIdx + ",\"material\":1}]}"
                + "],"
                + "\"materials\":["
                + "{\"name\":\"BodyMat\",\"doubleSided\":true,\"alphaMode\":\"MASK\","
                + "\"pbrMetallicRoughness\":{\"baseColorFactor\":[1,0.5,0.25,1],"
                + "\"metallicFactor\":0.1,\"roughnessFactor\":0.9,"
                + "\"baseColorTexture\":{\"index\":0}},"
                + "\"emissiveFactor\":[0.1,0.2,0.3,1],\"emissiveTexture\":{\"index\":1}},"
                + "{\"name\":\"SwordMat\",\"pbrMetallicRoughness\":{"
                + "\"baseColorFactor\":[0.8,0.8,0.9,1],\"metallicFactor\":0.9,\"roughnessFactor\":0.3}}"
                + "],"
                + "\"textures\":[{\"source\":1},{\"source\":0}],"
                + "\"images\":["
                + "{\"name\":\"diffuse.jpg\",\"mimeType\":\"image/jpeg\",\"bufferView\":" + bvJpeg + "},"
                + "{\"name\":\"glow.png\",\"mimeType\":\"image/png\",\"bufferView\":" + bvPng + "}"
                + "],"
                + "\"skins\":[{\"name\":\"Skin\",\"joints\":[0,1,2,3],"
                + "\"inverseBindMatrices\":" + accIbm + ",\"skeleton\":0}],"
                + "\"animations\":["
                + "{\"name\":\"spin\",\"channels\":[{\"sampler\":0,\"target\":{\"node\":1,\"path\":\"rotation\"}}],"
                + "\"samplers\":[{\"input\":" + accTimes + ",\"output\":" + accSpin + ",\"interpolation\":\"LINEAR\"}]},"
                + "{\"name\":\"flip\",\"channels\":[{\"sampler\":0,\"target\":{\"node\":1,\"path\":\"rotation\"}}],"
                + "\"samplers\":[{\"input\":" + accTimes + ",\"output\":" + accFlip + ",\"interpolation\":\"LINEAR\"}]},"
                + "{\"name\":\"stepClip\",\"channels\":[{\"sampler\":0,\"target\":{\"node\":0,\"path\":\"translation\"}}],"
                + "\"samplers\":[{\"input\":" + accTimes + ",\"output\":" + accStep + ",\"interpolation\":\"STEP\"}]},"
                + "{\"name\":\"cubicClip\",\"channels\":[{\"sampler\":0,\"target\":{\"node\":0,\"path\":\"translation\"}}],"
                + "\"samplers\":[{\"input\":" + accTimes + ",\"output\":" + accCubic + ",\"interpolation\":\"CUBICSPLINE\"}]}"
                + "],"
                + "\"buffers\":[{\"byteLength\":" + bin.length + "}],"
                + "\"bufferViews\":[" + String.join(",", b.bufferViews) + "],"
                + "\"accessors\":[" + String.join(",", b.accessors) + "]"
                + "}";
        return buildGlb(json, bin);
    }

    private static byte[] tinyGlb() {
        BinBuilder b = new BinBuilder();
        int bvPos = b.bufferView(b.addFloats(
                Float.NaN, 0f, 0f,
                1f, 0f, 0f,
                0f, 1f, 0f), 36);
        int accPos = b.accessor(bvPos, 0, 5126, 3, "VEC3", false);
        byte[] bin = b.bytes();
        // Column-major Rz90 * scale(2,3,1), translation (1,2,3).
        String matrix = "[0,2,0,0,-3,0,0,0,0,0,1,0,1,2,3,1]";
        String json = "{"
                + "\"asset\":{\"version\":\"2.0\"},"
                + "\"scenes\":[{\"nodes\":[0]}],"
                + "\"nodes\":["
                + "{\"name\":\"Root\",\"matrix\":" + matrix + ",\"mesh\":0,\"children\":[1]},"
                + "{\"name\":\"Child\",\"translation\":[0,1,0]}"
                + "],"
                + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":" + accPos + "}}]}],"
                + "\"buffers\":[{\"byteLength\":" + bin.length + "}],"
                + "\"bufferViews\":[" + String.join(",", b.bufferViews) + "],"
                + "\"accessors\":[" + String.join(",", b.accessors) + "]"
                + "}";
        return buildGlb(json, bin);
    }

    private static GltfModelData mainModel() {
        return GlbParser.parse(mainGlb());
    }

    // -------------------------------------------------------------- helpers

    private static void assertVec(float[] a, int off, float x, float y, float z) {
        assertEquals(x, a[off], EPS, "x");
        assertEquals(y, a[off + 1], EPS, "y");
        assertEquals(z, a[off + 2], EPS, "z");
    }

    private static NodePose poseAfter(GltfModelData model, String clip, float t, boolean loop) {
        AnimationClip c = model.clip(clip);
        assertNotNull(c, "clip " + clip);
        NodePose pose = new NodePose(model);
        GltfPoseBlender.sampleClip(model, c, t, loop, pose);
        return pose;
    }

    private static float[] worldOf(GltfModelData model, NodePose pose) {
        return worldOf(model, pose, 0f, 1f);
    }

    private static float[] worldOf(GltfModelData model, NodePose pose, float yaw, float scale) {
        float[] w = new float[model.nodes().size() * 16];
        GltfPoseBlender.computeWorldMatrices(model, pose, yaw, scale, w);
        return w;
    }

    private static List<SkinnedBuffer> skin(GltfModelData model, float[] world) {
        List<SkinnedBuffer> bufs = GltfCpuSkinner.createBuffers(model);
        GltfCpuSkinner.skinAll(model, world, bufs);
        return bufs;
    }

    // ---------------------------------------------------------------- tests

    @Test
    void parsesMainModelStructure() {
        GltfModelData m = mainModel();
        assertEquals(7, m.nodes().size());
        assertEquals(2, m.primitives().size());
        assertEquals(2, m.materials().size());
        assertEquals(2, m.images().size());
        assertEquals(1, m.skins().size());
        assertEquals(4, m.animations().size());
        assertArrayEquals(new int[]{0, 4}, m.rootNodes());

        MeshPrimitive body = m.primitives().get(0);
        assertEquals(4, body.vertexCount());
        assertEquals(0, body.materialIndex());
        assertEquals(4, body.nodeIndex());
        assertEquals(0, body.skinIndex());
        assertTrue(body.skinned());
        assertVec(body.positions(), 0, 0.5f, 2f, 0f);
        assertEquals(0f, body.uvs()[4], EPS);
        assertEquals(1f, body.uvs()[5], EPS);
        assertArrayEquals(new int[]{2, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3}, body.joints());
        assertArrayEquals(new int[]{0, 1, 2}, new int[]{body.indices()[0], body.indices()[1], body.indices()[2]});

        // Normalized ubyte weights: (64,64,64,64)/255 renormalized to 0.25 each.
        float[] w = body.weights();
        for (int k = 0; k < 4; k++) {
            assertEquals(0.25, w[12 + k], 1e-4);
        }
        assertEquals(1f, w[0], EPS); // hand vertex fully weighted to its first joint slot

        assertArrayEquals(new int[]{0, 1, 2, 3}, m.skins().get(0).jointNodeIndices());
        assertEquals(64, m.skins().get(0).inverseBindMatrices().length);
        // Hand joint (slot 2) inverse bind translation is (-0.5, -2, 0).
        assertEquals(-0.5, m.skins().get(0).inverseBindMatrices()[32 + 12], EPS);
        assertEquals(-2f, m.skins().get(0).inverseBindMatrices()[32 + 13], EPS);
        assertEquals(1f, m.clip("spin").durationSec(), EPS);
        assertEquals("flip", m.clip("flip").name());
        assertNull(m.clip("missing"));
    }

    @Test
    void resolvesMaterialsThroughTexturesToImages() {
        GltfModelData m = mainModel();
        MaterialData mat = m.materials().get(0);
        // textures[0].source = 1 (png), textures[1].source = 0 (jpeg)
        assertEquals(1, mat.baseColorTexIndex());
        assertEquals(0, mat.emissiveTexIndex());
        assertEquals("BodyMat", mat.name());
        assertTrue(mat.doubleSided());
        assertEquals("MASK", mat.alphaMode());
        assertEquals(0.1, mat.metallicFactor(), EPS);
        assertEquals(0.9, mat.roughnessFactor(), EPS);
        assertEquals(0.5, mat.baseColorFactor()[1], EPS);
        assertEquals(0.3, mat.emissiveFactor()[2], EPS);

        assertEquals("image/png", m.images().get(1).mimeType());
        assertEquals("glow.png", m.images().get(1).name());
        assertEquals((byte) 0x89, m.images().get(1).bytes()[0]);
        assertEquals((byte) 0xFF, m.images().get(0).bytes()[0]);

        MaterialData sword = m.materials().get(1);
        assertEquals(-1, sword.baseColorTexIndex());
        assertEquals(-1, sword.emissiveTexIndex());
        assertEquals("OPAQUE", sword.alphaMode());
        assertEquals(0f, sword.emissiveFactor()[0], EPS);
        assertEquals(1f, sword.emissiveFactor()[3], EPS);
    }

    @Test
    void interleavedRigidAccessorAndMissingUvAreHandled() {
        GltfModelData m = mainModel();
        MeshPrimitive sword = m.primitives().get(1);
        assertEquals(2, sword.nodeIndex()); // RightHand
        assertEquals(-1, sword.skinIndex());
        assertEquals(1, sword.materialIndex());
        assertNull(sword.joints());
        assertNull(sword.weights());
        // Interleaved via byteStride=24 / byteOffset=12 for normals.
        assertVec(sword.positions(), 3, 1f, 0f, 0f);
        assertVec(sword.normals(), 3, 0f, 0f, 1f);
        // No TEXCOORD_0 -> zero filled.
        assertEquals(6, sword.uvs().length);
        assertArrayEquals(new float[6], sword.uvs(), 0f);
    }

    @Test
    void topoOrderAndFindHelpers() {
        GltfModelData m = mainModel();
        assertEquals(7, m.topoOrder().length);
        int[] pos = new int[7];
        for (int i = 0; i < m.topoOrder().length; i++) {
            pos[m.topoOrder()[i]] = i;
        }
        for (NodeData n : m.nodes()) {
            if (n.parentIndex() >= 0) {
                assertTrue(pos[n.parentIndex()] < pos[n.index()],
                        "parent must precede child: " + n.name());
            }
        }
        assertEquals(0, m.findNode("Spine").parentIndex());
        assertEquals(2, m.findNode("RightHand").index());
        assertEquals(5, m.findNodeContaining("cape_").index());
        assertEquals(6, m.findNodeContaining("cape_1").index());
        assertNull(m.findNode("Nope"));
        assertNull(m.findNodeContaining("nope"));
        assertNull(m.findNodeContaining(null));
        assertEquals("Hips", m.findNodeContaining("Hip").name());
    }

    @Test
    void missingNormalsIndicesAndUvAreSynthesizedAndNaNSanitized() {
        GltfModelData m = GlbParser.parse(tinyGlb());
        MeshPrimitive p = m.primitives().get(0);
        assertEquals(3, p.vertexCount());
        assertArrayEquals(new int[]{0, 1, 2}, p.indices());
        assertArrayEquals(new float[6], p.uvs(), 0f);
        // Face normal +Z for every vertex.
        for (int v = 0; v < 3; v++) {
            assertVec(p.normals(), v * 3, 0f, 0f, 1f);
        }
        // NaN position sanitized to 0, everything finite.
        assertVec(p.positions(), 0, 0f, 0f, 0f);
        for (float f : p.positions()) {
            assertTrue(Float.isFinite(f));
        }
        assertNull(p.joints());
        assertNull(p.weights());
        assertEquals(-1, p.materialIndex());
    }

    @Test
    void matrixNodeIsDecomposedToTrs() {
        GltfModelData m = GlbParser.parse(tinyGlb());
        NodeData root = m.findNode("Root");
        assertNotNull(root);
        assertEquals(-1, root.parentIndex());
        assertEquals(0, m.findNode("Child").parentIndex());
        assertEquals(1f, root.baseT()[0], EPS);
        assertEquals(2f, root.baseT()[1], EPS);
        assertEquals(3f, root.baseT()[2], EPS);
        assertEquals(2f, root.baseS()[0], EPS);
        assertEquals(3f, root.baseS()[1], EPS);
        assertEquals(1f, root.baseS()[2], EPS);
        // Rz90 quaternion (either sign).
        assertEquals(0f, root.baseR()[0], EPS);
        assertEquals(0f, root.baseR()[1], EPS);
        assertEquals(S45, Math.abs(root.baseR()[2]), EPS);
        assertEquals(S45, Math.abs(root.baseR()[3]), EPS);
        float len2 = 0;
        for (float q : root.baseR()) {
            len2 += q * q;
        }
        assertEquals(1f, len2, EPS);
    }

    @Test
    void parsesFromInputStream() {
        GltfModelData m = GlbParser.parse(new ByteArrayInputStream(mainGlb()));
        assertEquals(2, m.primitives().size());
        assertNotNull(m.clip("cubicClip"));
    }

    @Test
    void linearSlerpEndpointsAndMidpoint() {
        GltfModelData m = mainModel();
        int spine = 1;
        NodePose at0 = poseAfter(m, "spin", 0f, false);
        assertEquals(0f, at0.rz[spine], EPS);
        assertEquals(1f, at0.rw[spine], EPS);

        NodePose mid = poseAfter(m, "spin", 0.5f, false);
        // Rz45 quaternion.
        assertEquals(0.3826834, mid.rz[spine], EPS);
        assertEquals(0.9238795, mid.rw[spine], EPS);

        NodePose at1 = poseAfter(m, "spin", 1f, false);
        assertEquals(S45, at1.rz[spine], EPS);
        assertEquals(S45, at1.rw[spine], EPS);

        // Non-animated nodes keep bind pose (hand local translation preserved).
        assertEquals(0.5f, mid.tx[2], EPS);
        assertEquals(0.5f, mid.ty[2], EPS);
    }

    @Test
    void loopWrapsAndNonLoopClamps() {
        GltfModelData m = mainModel();
        int spine = 1;
        NodePose looped = poseAfter(m, "spin", 1.25f, true);
        // t=0.25 -> Rz22.5
        assertEquals(0.1950903, looped.rz[spine], EPS);
        assertEquals(0.9807853, looped.rw[spine], EPS);

        NodePose negLoop = poseAfter(m, "spin", -0.25f, true);
        // wraps to 0.75 -> Rz67.5
        assertEquals(0.5555702, negLoop.rz[spine], EPS);
        assertEquals(0.8314696, negLoop.rw[spine], EPS);

        NodePose clamped = poseAfter(m, "spin", 5f, false);
        assertEquals(S45, clamped.rz[spine], EPS);
        assertEquals(S45, clamped.rw[spine], EPS);
    }

    @Test
    void slerpTakesShortestArcForNegatedQuaternion() {
        GltfModelData m = mainModel();
        // flip clip goes Rz90 -> -Rz90 (same rotation, dot = -1). Midpoint must
        // stay Rz90, not swing the long way around.
        NodePose mid = poseAfter(m, "flip", 0.5f, false);
        assertEquals(S45, Math.abs(mid.rz[1]), EPS);
        assertEquals(S45, Math.abs(mid.rw[1]), EPS);
        assertTrue(mid.rz[1] > 0);
    }

    @Test
    void stepHoldsPreviousKey() {
        GltfModelData m = mainModel();
        assertEquals(0f, poseAfter(m, "stepClip", 0f, false).tx[0], EPS);
        assertEquals(0f, poseAfter(m, "stepClip", 0.99f, false).tx[0], EPS);
        assertEquals(10f, poseAfter(m, "stepClip", 1f, false).tx[0], EPS);
        assertEquals(1f, poseAfter(m, "stepClip", 0.99f, false).ty[0], EPS);
    }

    @Test
    void cubicSplineHermiteMidpoint() {
        GltfModelData m = mainModel();
        NodePose mid = poseAfter(m, "cubicClip", 0.5f, false);
        // Hermite with tangents (2,0,0) at both ends: x = 1.0 at u=0.5.
        assertEquals(1f, mid.tx[0], EPS);
        assertEquals(1f, mid.ty[0], EPS);
        assertEquals(0f, poseAfter(m, "cubicClip", 0f, false).tx[0], EPS);
        assertEquals(2f, poseAfter(m, "cubicClip", 1f, false).tx[0], EPS);
    }

    @Test
    void blendCrossfadeLerpsAndSlerpsShortestArc() {
        GltfModelData m = mainModel();
        NodePose from = new NodePose(m);
        from.rz[1] = 0f;
        from.rw[1] = S45;
        from.rx[1] = 0f;
        from.ry[1] = 0f;
        // from spine = Rz90 (z=sin45). Set properly:
        from.rz[1] = S45;
        from.rw[1] = S45;

        NodePose to = new NodePose(m);
        to.copyFrom(from);
        // Negated same rotation + moved hips.
        to.rz[1] = -S45;
        to.rw[1] = -S45;
        to.tx[0] = 2f;
        to.ty[0] = 3f;
        to.tz[0] = 4f;

        NodePose out = new NodePose(m);
        GltfPoseBlender.blend(from, to, 0.5f, out);
        assertEquals(1f, out.tx[0], EPS);
        assertEquals(2f, out.ty[0], EPS);
        assertEquals(2f, out.tz[0], EPS);
        // Shortest arc: stays Rz90 instead of collapsing toward identity.
        assertEquals(S45, out.rz[1], EPS);
        assertEquals(S45, out.rw[1], EPS);

        // Alpha clamping.
        GltfPoseBlender.blend(from, to, -1f, out);
        assertEquals(0f, out.tx[0], EPS);
        GltfPoseBlender.blend(from, to, 2f, out);
        assertEquals(2f, out.tx[0], EPS);

        // In-place blend (out == from) is safe.
        NodePose inplace = new NodePose(m);
        inplace.copyFrom(from);
        GltfPoseBlender.blend(inplace, to, 0.5f, inplace);
        assertEquals(1f, inplace.tx[0], EPS);
        assertEquals(S45, inplace.rz[1], EPS);

        assertThrows(IllegalArgumentException.class,
                () -> GltfPoseBlender.blend(from, new NodePose(1), 0.5f, out));
    }

    @Test
    void additiveEulerRotationComposesLocally() {
        GltfModelData m = mainModel();
        int head = m.nodeIndex("Head");
        NodePose pose = new NodePose(m);
        GltfPoseBlender.applyAdditiveRotationEulerDeg(pose, head, 90f, 0f, 0f);
        assertEquals(S45, pose.rx[head], EPS);
        assertEquals(0f, pose.ry[head], EPS);
        assertEquals(S45, pose.rw[head], EPS);

        // YXZ order: q = qY(90) * qX(90) = (0.5, 0.5, -0.5, 0.5).
        NodePose pose2 = new NodePose(m);
        GltfPoseBlender.applyAdditiveRotationEulerDeg(pose2, head, 90f, 90f, 0f);
        assertEquals(0.5, pose2.rx[head], EPS);
        assertEquals(0.5, pose2.ry[head], EPS);
        assertEquals(-0.5, pose2.rz[head], EPS);
        assertEquals(0.5, pose2.rw[head], EPS);

        int cape = m.nodeIndex("cape_0");
        NodePose pose3 = new NodePose(m);
        GltfPoseBlender.applyAdditiveRotationEulerDeg(pose3, cape, 0f, 180f, 0f);
        assertEquals(1f, pose3.ry[cape], EPS);
        assertEquals(0f, pose3.rw[cape], EPS);

        // Invalid node is ignored, does not throw.
        GltfPoseBlender.applyAdditiveRotationEulerDeg(pose3, -1, 10f, 10f, 10f);
        GltfPoseBlender.applyAdditiveRotationEulerDeg(pose3, 999, 10f, 10f, 10f);
    }

    @Test
    void worldMatricesAndSocketPositions() {
        GltfModelData m = mainModel();
        int hand = m.nodeIndex("RightHand");
        NodePose bind = new NodePose(m);
        float[] w = worldOf(m, bind);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w, hand), 0, 0.5f, 2f, 0f);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w, 0), 0, 0f, 1f, 0f);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w, m.nodeIndex("Head")), 0, 0f, 2.1f, 0f);

        float[] out3 = new float[3];
        GltfPoseBlender.getNodeWorldPosition(w, hand, out3);
        assertVec(out3, 0, 0.5f, 2f, 0f);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w, -1), 0, 0f, 0f, 0f);

        // Animated: Spine Rz90 swings the hand socket.
        NodePose spun = poseAfter(m, "spin", 1f, false);
        float[] w2 = worldOf(m, spun);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w2, hand), 0, -0.5f, 2f, 0f);

        // Root yaw 90 + scale 2 at bind: hand (0.5,2,0)*2 -> (1,4,0) -> Ry90 -> (0,4,-1).
        float[] w3 = worldOf(m, bind, 90f, 2f);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w3, hand), 0, 0f, 4f, -1f);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w3, 0), 0, 0f, 2f, 0f);
    }

    @Test
    void skinningAtBindPoseReproducesVertices() {
        GltfModelData m = mainModel();
        NodePose bind = new NodePose(m);
        List<SkinnedBuffer> bufs = skin(m, worldOf(m, bind));
        SkinnedBuffer body = bufs.get(0);
        // Every skin matrix is identity at bind, so positions round-trip.
        assertVec(body.positions, 0, 0.5f, 2f, 0f);
        assertVec(body.positions, 3, 0f, 1.5f, 0f);
        assertVec(body.positions, 6, 0f, 1f, 0f);
        assertVec(body.positions, 9, 0.25f, 1.75f, 0f);
        assertVec(body.normals, 0, 0f, 0f, 1f);
    }

    @Test
    void skinningAnimatedBlendsFourBonesAndRigidSwordFollowsHand() {
        GltfModelData m = mainModel();
        NodePose spun = poseAfter(m, "spin", 1f, false);
        List<SkinnedBuffer> bufs = skin(m, worldOf(m, spun));

        SkinnedBuffer body = bufs.get(0);
        // Hand-weighted vertex: invBind -> hand local (0.5,0.5) -> Rz90 spine.
        assertVec(body.positions, 0, -0.5f, 2f, 0f);
        // Hips-weighted vertex unaffected by spine rotation.
        assertVec(body.positions, 6, 0f, 1f, 0f);
        // 4-bone blended vertex: hips contribution (0.25,1.75), the other three
        // joints each contribute (-0.25,1.75); weighted 0.25 each -> (-0.125,1.75).
        assertVec(body.positions, 9, -0.125f, 1.75f, 0f);

        // Rigid sword attached to RightHand node.
        SkinnedBuffer sword = bufs.get(1);
        assertVec(sword.positions, 0, -0.5f, 2f, 0f);
        assertVec(sword.positions, 3, -0.5f, 3f, 0f);
        assertVec(sword.positions, 6, -1.5f, 2f, 0f);

        // All output normals are unit length.
        for (SkinnedBuffer buf : bufs) {
            for (int v = 0; v < buf.vertexCount(); v++) {
                int o = v * 3;
                double len = Math.sqrt(
                        (double) buf.normals[o] * buf.normals[o]
                                + (double) buf.normals[o + 1] * buf.normals[o + 1]
                                + (double) buf.normals[o + 2] * buf.normals[o + 2]);
                assertEquals(1.0, len, EPS);
                for (float f : buf.positions) {
                    assertTrue(Float.isFinite(f));
                }
            }
        }
    }

    @Test
    void rigidSwordAtBindPose() {
        GltfModelData m = mainModel();
        List<SkinnedBuffer> bufs = skin(m, worldOf(m, new NodePose(m)));
        SkinnedBuffer sword = bufs.get(1);
        assertVec(sword.positions, 0, 0.5f, 2f, 0f);
        assertVec(sword.positions, 3, 1.5f, 2f, 0f);
        assertVec(sword.positions, 6, 0.5f, 3f, 0f);
    }

    @Test
    void skinBuffersAreReusedAndGrownWhenNeeded() {
        GltfModelData m = mainModel();
        NodePose bind = new NodePose(m);
        float[] world = worldOf(m, bind);

        List<SkinnedBuffer> bufs = GltfCpuSkinner.createBuffers(m);
        float[] posRef = bufs.get(0).positions;
        float[] normRef = bufs.get(0).normals;
        GltfCpuSkinner.skinAll(m, world, bufs);
        GltfCpuSkinner.skinAll(m, world, bufs);
        assertSame(posRef, bufs.get(0).positions);
        assertSame(normRef, bufs.get(0).normals);

        // Empty list grows.
        List<SkinnedBuffer> grown = new ArrayList<>();
        GltfCpuSkinner.skinAll(m, world, grown);
        assertEquals(2, grown.size());
        assertVec(grown.get(1).positions, 0, 0.5f, 2f, 0f);

        // Wrong-sized buffer object is resized in place (same object).
        List<SkinnedBuffer> resized = new ArrayList<>();
        SkinnedBuffer tiny = new SkinnedBuffer(1);
        resized.add(tiny);
        resized.add(new SkinnedBuffer(1));
        GltfCpuSkinner.skinAll(m, world, resized);
        assertSame(tiny, resized.get(0));
        assertEquals(12, tiny.positions.length);
    }

    @Test
    void skinningIsStableOverManyFrames() {
        GltfModelData m = mainModel();
        List<SkinnedBuffer> bufs = GltfCpuSkinner.createBuffers(m);
        NodePose pose = new NodePose(m);
        AnimationClip spin = m.clip("spin");
        for (int frame = 0; frame < 200; frame++) {
            GltfPoseBlender.sampleClip(m, spin, frame / 200f, false, pose);
            float[] w = worldOf(m, pose);
            GltfCpuSkinner.skinAll(m, w, bufs);
            for (SkinnedBuffer buf : bufs) {
                for (float f : buf.positions) {
                    assertTrue(Float.isFinite(f));
                }
                for (float f : buf.normals) {
                    assertTrue(Float.isFinite(f));
                }
            }
        }
    }

    @Test
    void nodePoseCopyResetAndMismatch() {
        GltfModelData m = mainModel();
        NodePose a = new NodePose(m);
        NodePose b = new NodePose(m);
        b.copyFrom(a);
        b.rz[1] = 0.5f;
        assertEquals(0f, a.rz[1], EPS);

        assertThrows(IllegalArgumentException.class, () -> new NodePose(2).resetToBind(m));
        assertThrows(IllegalArgumentException.class, () -> a.copyFrom(new NodePose(2)));
        assertThrows(IllegalArgumentException.class, () -> a.copyFrom(null));
        assertThrows(IllegalArgumentException.class,
                () -> GltfPoseBlender.sampleClip(m, null, 0f, false, a));
        assertThrows(IllegalArgumentException.class,
                () -> GltfPoseBlender.computeWorldMatrices(m, a, 0f, 1f, new float[4]));
    }

    @Test
    void handBuiltModelWithEmptyTopoStillComputesWorld() {
        NodeData n0 = new NodeData("A", 0, -1, new int[]{1},
                new float[]{1f, 0f, 0f}, new float[]{0f, 0f, 0f, 1f}, new float[]{1f, 1f, 1f}, -1, -1);
        NodeData n1 = new NodeData("B", 1, 0, new int[0],
                new float[]{0f, 2f, 0f}, new float[]{0f, 0f, 0f, 1f}, new float[]{1f, 1f, 1f}, -1, -1);
        GltfModelData m = new GltfModelData(List.of(), List.of(), List.of(), List.of(n0, n1),
                new int[]{0}, new int[0], List.of(), Map.of(), Map.of("A", 0, "B", 1));
        NodePose pose = new NodePose(m);
        float[] w = new float[32];
        GltfPoseBlender.computeWorldMatrices(m, pose, 0f, 1f, w);
        assertVec(GltfPoseBlender.getNodeWorldPosition(w, 1), 0, 1f, 2f, 0f);
        assertEquals("B", m.findNode("B").name());
    }

    @Test
    void corruptInputsAreRejected() {
        byte[] good = mainGlb();

        byte[] badMagic = good.clone();
        badMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse(badMagic));

        byte[] badVersion = good.clone();
        badVersion[4] = 1;
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse(badVersion));

        byte[] truncated = new byte[good.length - 5];
        System.arraycopy(good, 0, truncated, 0, truncated.length);
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse(truncated));

        // Declared length over the 64MB cap.
        ByteArrayOutputStream huge = new ByteArrayOutputStream();
        writeIntLE(huge, 0x46546C67);
        writeIntLE(huge, 2);
        writeIntLE(huge, 64 * 1024 * 1024 + 4);
        writeIntLE(huge, 0);
        writeIntLE(huge, 0x4E4F534A);
        byte[] hugeBytes = huge.toByteArray();
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse(hugeBytes));

        // Invalid JSON (trailing comma).
        byte[] badJson = buildGlb("{\"asset\":{\"version\":\"2.0\"},}", new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse(badJson));

        // Accessor far past the BIN chunk.
        String oobJson = "{\"asset\":{\"version\":\"2.0\"},"
                + "\"nodes\":[{\"name\":\"N\",\"mesh\":0}],"
                + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0}}]}],"
                + "\"buffers\":[{\"byteLength\":4}],"
                + "\"bufferViews\":[{\"buffer\":0,\"byteOffset\":0,\"byteLength\":4}],"
                + "\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":100,\"type\":\"VEC3\"}]}";
        byte[] oob = buildGlb(oobJson, new byte[4]);
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse(oob));

        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse((byte[]) null));
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> GlbParser.parse((java.io.InputStream) null));
    }
}
