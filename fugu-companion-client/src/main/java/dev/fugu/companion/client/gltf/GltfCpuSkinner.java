package dev.fugu.companion.client.gltf;

import java.util.ArrayList;
import java.util.List;

import dev.fugu.companion.client.gltf.GltfModelData.MeshPrimitive;
import dev.fugu.companion.client.gltf.GltfModelData.SkinData;

/**
 * GC-free (after warm-up) CPU linear-blend skinning.
 * Skinned primitives use per-joint {@code world * inverseBind} matrices kept
 * in a {@link ThreadLocal} scratch array; the vertex loops allocate nothing.
 * Rigid primitives are transformed by their node's world matrix.
 */
public final class GltfCpuSkinner {
    private GltfCpuSkinner() {
    }

    /** Reusable output buffer for one primitive (bind-sized positions/normals). */
    public static final class SkinnedBuffer {
        public float[] positions;
        public float[] normals;

        public SkinnedBuffer(int vertexCount) {
            if (vertexCount < 0) {
                throw new IllegalArgumentException("vertexCount must be >= 0");
            }
            positions = new float[vertexCount * 3];
            normals = new float[vertexCount * 3];
        }

        /** Takes ownership of the given arrays (no copy). Lengths must match. */
        public SkinnedBuffer(float[] positions, float[] normals) {
            if (positions == null || normals == null) {
                throw new IllegalArgumentException("positions/normals must not be null");
            }
            if (positions.length != normals.length || positions.length % 3 != 0) {
                throw new IllegalArgumentException("positions/normals length mismatch");
            }
            this.positions = positions;
            this.normals = normals;
        }

        public int vertexCount() {
            return positions == null ? 0 : positions.length / 3;
        }

        void ensureVertexCount(int vertexCount) {
            if (positions == null || positions.length != vertexCount * 3) {
                positions = new float[vertexCount * 3];
            }
            if (normals == null || normals.length != vertexCount * 3) {
                normals = new float[vertexCount * 3];
            }
        }
    }

    private static final ThreadLocal<float[]> SKIN_SCRATCH = ThreadLocal.withInitial(() -> new float[0]);

    public static List<SkinnedBuffer> createBuffers(GltfModelData model) {
        if (model == null) {
            throw new IllegalArgumentException("model must not be null");
        }
        List<SkinnedBuffer> out = new ArrayList<>(model.primitives().size());
        for (MeshPrimitive p : model.primitives()) {
            out.add(new SkinnedBuffer(p.vertexCount()));
        }
        return out;
    }

    /**
     * Skins every primitive into {@code outBuffers} (grown with fresh buffers
     * when too small; entries with a wrong vertex count are resized in place).
     */
    public static void skinAll(GltfModelData model, float[] worldMats, List<SkinnedBuffer> outBuffers) {
        if (model == null || worldMats == null || outBuffers == null) {
            throw new IllegalArgumentException("model, worldMats and outBuffers must not be null");
        }
        int nodeCount = model.nodes().size();
        if (worldMats.length < 16L * nodeCount) {
            throw new IllegalArgumentException("worldMats too small: need " + (16L * nodeCount));
        }
        List<MeshPrimitive> prims = model.primitives();
        while (outBuffers.size() < prims.size()) {
            outBuffers.add(new SkinnedBuffer(0));
        }
        for (int pi = 0; pi < prims.size(); pi++) {
            MeshPrimitive prim = prims.get(pi);
            SkinnedBuffer buf = outBuffers.get(pi);
            if (buf == null) {
                buf = new SkinnedBuffer(prim.vertexCount());
                outBuffers.set(pi, buf);
            } else {
                buf.ensureVertexCount(prim.vertexCount());
            }
            if (prim.skinned() && prim.weights() != null
                    && prim.skinIndex() >= 0 && prim.skinIndex() < model.skins().size()
                    && prim.joints().length >= prim.vertexCount() * 4
                    && prim.weights().length >= prim.vertexCount() * 4) {
                skinSkinned(model, prim, worldMats, buf);
            } else {
                skinRigid(prim, worldMats, nodeCount, buf);
            }
        }
    }

    private static void skinSkinned(GltfModelData model, MeshPrimitive prim,
                                    float[] worldMats, SkinnedBuffer buf) {
        SkinData skin = model.skins().get(prim.skinIndex());
        int jointCount = skin.jointNodeIndices().length;
        float[] invBind = skin.inverseBindMatrices();
        float[] skinMats = SKIN_SCRATCH.get();
        int need = jointCount * 16;
        if (skinMats.length < need) {
            skinMats = new float[need];
            SKIN_SCRATCH.set(skinMats);
        }
        for (int j = 0; j < jointCount; j++) {
            int sOff = j * 16;
            int jointNode = skin.jointNodeIndices()[j];
            boolean hasInv = invBind.length >= sOff + 16;
            if (jointNode >= 0 && jointNode < model.nodes().size()) {
                if (hasInv) {
                    GltfPoseBlender.multiplyColumnMajor(skinMats, sOff,
                            worldMats, jointNode * 16, invBind, sOff);
                } else {
                    System.arraycopy(worldMats, jointNode * 16, skinMats, sOff, 16);
                }
            } else {
                // Identity fallback for a dangling joint reference.
                for (int k = 0; k < 16; k++) {
                    skinMats[sOff + k] = (k % 5 == 0) ? 1f : 0f;
                }
            }
        }

        float[] srcPos = prim.positions();
        float[] srcNorm = prim.normals();
        int[] joints = prim.joints();
        float[] weights = prim.weights();
        float[] dstPos = buf.positions;
        float[] dstNorm = buf.normals;
        int vcount = prim.vertexCount();

        for (int v = 0; v < vcount; v++) {
            int vo = v * 3;
            float px = vo < srcPos.length ? srcPos[vo] : 0f;
            float py = vo + 1 < srcPos.length ? srcPos[vo + 1] : 0f;
            float pz = vo + 2 < srcPos.length ? srcPos[vo + 2] : 0f;
            float nx = vo < srcNorm.length ? srcNorm[vo] : 0f;
            float ny = vo + 1 < srcNorm.length ? srcNorm[vo + 1] : 0f;
            float nz = vo + 2 < srcNorm.length ? srcNorm[vo + 2] : 0f;
            if (!Float.isFinite(px)) px = 0f;
            if (!Float.isFinite(py)) py = 0f;
            if (!Float.isFinite(pz)) pz = 0f;
            if (!Float.isFinite(nx)) nx = 0f;
            if (!Float.isFinite(ny)) ny = 0f;
            if (!Float.isFinite(nz)) nz = 0f;

            float ox = 0f, oy = 0f, oz = 0f;
            float onx = 0f, ony = 0f, onz = 0f;
            boolean any = false;
            int jo = v * 4;
            for (int k = 0; k < 4; k++) {
                float w = weights[jo + k];
                if (w == 0f || !Float.isFinite(w)) {
                    continue;
                }
                int j = joints[jo + k];
                if (j < 0 || j >= jointCount) {
                    continue;
                }
                any = true;
                int s = j * 16;
                ox += w * (skinMats[s] * px + skinMats[s + 4] * py + skinMats[s + 8] * pz + skinMats[s + 12]);
                oy += w * (skinMats[s + 1] * px + skinMats[s + 5] * py + skinMats[s + 9] * pz + skinMats[s + 13]);
                oz += w * (skinMats[s + 2] * px + skinMats[s + 6] * py + skinMats[s + 10] * pz + skinMats[s + 14]);
                onx += w * (skinMats[s] * nx + skinMats[s + 4] * ny + skinMats[s + 8] * nz);
                ony += w * (skinMats[s + 1] * nx + skinMats[s + 5] * ny + skinMats[s + 9] * nz);
                onz += w * (skinMats[s + 2] * nx + skinMats[s + 6] * ny + skinMats[s + 10] * nz);
            }
            if (!any) {
                ox = px; oy = py; oz = pz;
                onx = nx; ony = ny; onz = nz;
            }
            dstPos[vo] = Float.isFinite(ox) ? ox : 0f;
            dstPos[vo + 1] = Float.isFinite(oy) ? oy : 0f;
            dstPos[vo + 2] = Float.isFinite(oz) ? oz : 0f;
            float len2 = onx * onx + ony * ony + onz * onz;
            if (len2 > 1e-12f && Float.isFinite(len2)) {
                float inv = 1f / (float) Math.sqrt(len2);
                dstNorm[vo] = onx * inv;
                dstNorm[vo + 1] = ony * inv;
                dstNorm[vo + 2] = onz * inv;
            } else {
                dstNorm[vo] = 0f;
                dstNorm[vo + 1] = 1f;
                dstNorm[vo + 2] = 0f;
            }
        }
    }

    private static void skinRigid(MeshPrimitive prim, float[] worldMats,
                                  int nodeCount, SkinnedBuffer buf) {
        float[] srcPos = prim.positions();
        float[] srcNorm = prim.normals();
        float[] dstPos = buf.positions;
        float[] dstNorm = buf.normals;
        int vcount = prim.vertexCount();
        int node = prim.nodeIndex();
        boolean hasMat = node >= 0 && node < nodeCount && worldMats.length >= node * 16 + 16;
        int m = hasMat ? node * 16 : 0;
        float m0 = hasMat ? worldMats[m] : 1f;
        float m1 = hasMat ? worldMats[m + 1] : 0f;
        float m2 = hasMat ? worldMats[m + 2] : 0f;
        float m4 = hasMat ? worldMats[m + 4] : 0f;
        float m5 = hasMat ? worldMats[m + 5] : 1f;
        float m6 = hasMat ? worldMats[m + 6] : 0f;
        float m8 = hasMat ? worldMats[m + 8] : 0f;
        float m9 = hasMat ? worldMats[m + 9] : 0f;
        float m10 = hasMat ? worldMats[m + 10] : 1f;
        float m12 = hasMat ? worldMats[m + 12] : 0f;
        float m13 = hasMat ? worldMats[m + 13] : 0f;
        float m14 = hasMat ? worldMats[m + 14] : 0f;

        for (int v = 0; v < vcount; v++) {
            int vo = v * 3;
            float px = vo < srcPos.length ? srcPos[vo] : 0f;
            float py = vo + 1 < srcPos.length ? srcPos[vo + 1] : 0f;
            float pz = vo + 2 < srcPos.length ? srcPos[vo + 2] : 0f;
            if (!Float.isFinite(px)) px = 0f;
            if (!Float.isFinite(py)) py = 0f;
            if (!Float.isFinite(pz)) pz = 0f;
            float ox = m0 * px + m4 * py + m8 * pz + m12;
            float oy = m1 * px + m5 * py + m9 * pz + m13;
            float oz = m2 * px + m6 * py + m10 * pz + m14;
            dstPos[vo] = Float.isFinite(ox) ? ox : 0f;
            dstPos[vo + 1] = Float.isFinite(oy) ? oy : 0f;
            dstPos[vo + 2] = Float.isFinite(oz) ? oz : 0f;

            float nx = vo < srcNorm.length ? srcNorm[vo] : 0f;
            float ny = vo + 1 < srcNorm.length ? srcNorm[vo + 1] : 0f;
            float nz = vo + 2 < srcNorm.length ? srcNorm[vo + 2] : 0f;
            if (!Float.isFinite(nx)) nx = 0f;
            if (!Float.isFinite(ny)) ny = 0f;
            if (!Float.isFinite(nz)) nz = 0f;
            float onx = m0 * nx + m4 * ny + m8 * nz;
            float ony = m1 * nx + m5 * ny + m9 * nz;
            float onz = m2 * nx + m6 * ny + m10 * nz;
            float len2 = onx * onx + ony * ony + onz * onz;
            if (len2 > 1e-12f && Float.isFinite(len2)) {
                float inv = 1f / (float) Math.sqrt(len2);
                dstNorm[vo] = onx * inv;
                dstNorm[vo + 1] = ony * inv;
                dstNorm[vo + 2] = onz * inv;
            } else {
                dstNorm[vo] = 0f;
                dstNorm[vo + 1] = 1f;
                dstNorm[vo + 2] = 0f;
            }
        }
    }
}
