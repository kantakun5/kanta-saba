package dev.fugu.companion.client.gltf;

import dev.fugu.companion.client.gltf.GltfModelData.AnimationClip;
import dev.fugu.companion.client.gltf.GltfModelData.Channel;
import dev.fugu.companion.client.gltf.GltfModelData.NodeData;
import dev.fugu.companion.client.gltf.GltfModelData.TargetPath;

/**
 * 144fps-oriented animation sampling / blending and world-matrix evaluation.
 * All hot paths write into caller-owned {@link NodePose} / matrix arrays and
 * allocate nothing per node or per vertex (one small matrix scratch per
 * {@code computeWorldMatrices} call).
 */
public final class GltfPoseBlender {
    private GltfPoseBlender() {
    }

    /** Reusable per-node TRS pose. Rotation is a quaternion xyzw, scale xyz. */
    public static final class NodePose {
        public final float[] tx, ty, tz;
        public final float[] rx, ry, rz, rw;
        public final float[] sx, sy, sz;
        public final int nodeCount;

        public NodePose(int nodeCount) {
            if (nodeCount < 0) {
                throw new IllegalArgumentException("nodeCount must be >= 0");
            }
            this.nodeCount = nodeCount;
            tx = new float[nodeCount];
            ty = new float[nodeCount];
            tz = new float[nodeCount];
            rx = new float[nodeCount];
            ry = new float[nodeCount];
            rz = new float[nodeCount];
            rw = new float[nodeCount];
            sx = new float[nodeCount];
            sy = new float[nodeCount];
            sz = new float[nodeCount];
            // Identity rotation / unit scale defaults.
            java.util.Arrays.fill(rw, 1f);
            java.util.Arrays.fill(sx, 1f);
            java.util.Arrays.fill(sy, 1f);
            java.util.Arrays.fill(sz, 1f);
        }

        public NodePose(GltfModelData model) {
            this(requireModel(model).nodes().size());
            resetToBind(model);
        }

        public int size() {
            return nodeCount;
        }

        public void resetToBind(GltfModelData model) {
            if (model == null) {
                throw new IllegalArgumentException("model must not be null");
            }
            if (model.nodes().size() != nodeCount) {
                throw new IllegalArgumentException(
                        "NodePose size " + nodeCount + " != model nodes " + model.nodes().size());
            }
            for (int i = 0; i < nodeCount; i++) {
                NodeData n = model.nodes().get(i);
                float[] t = n.baseT();
                float[] r = n.baseR();
                float[] s = n.baseS();
                tx[i] = t.length > 0 ? finite(t[0], 0f) : 0f;
                ty[i] = t.length > 1 ? finite(t[1], 0f) : 0f;
                tz[i] = t.length > 2 ? finite(t[2], 0f) : 0f;
                float qx = r.length > 0 ? finite(r[0], 0f) : 0f;
                float qy = r.length > 1 ? finite(r[1], 0f) : 0f;
                float qz = r.length > 2 ? finite(r[2], 0f) : 0f;
                float qw = r.length > 3 ? finite(r[3], 1f) : 1f;
                float len2 = qx * qx + qy * qy + qz * qz + qw * qw;
                if (len2 > 1e-12f && Float.isFinite(len2)) {
                    float inv = 1f / (float) Math.sqrt(len2);
                    rx[i] = qx * inv;
                    ry[i] = qy * inv;
                    rz[i] = qz * inv;
                    rw[i] = qw * inv;
                } else {
                    rx[i] = 0f;
                    ry[i] = 0f;
                    rz[i] = 0f;
                    rw[i] = 1f;
                }
                sx[i] = s.length > 0 ? finite(s[0], 1f) : 1f;
                sy[i] = s.length > 1 ? finite(s[1], 1f) : 1f;
                sz[i] = s.length > 2 ? finite(s[2], 1f) : 1f;
            }
        }

        public void copyFrom(NodePose other) {
            if (other == null) {
                throw new IllegalArgumentException("other must not be null");
            }
            if (other.nodeCount != nodeCount) {
                throw new IllegalArgumentException(
                        "NodePose size mismatch: " + nodeCount + " vs " + other.nodeCount);
            }
            System.arraycopy(other.tx, 0, tx, 0, nodeCount);
            System.arraycopy(other.ty, 0, ty, 0, nodeCount);
            System.arraycopy(other.tz, 0, tz, 0, nodeCount);
            System.arraycopy(other.rx, 0, rx, 0, nodeCount);
            System.arraycopy(other.ry, 0, ry, 0, nodeCount);
            System.arraycopy(other.rz, 0, rz, 0, nodeCount);
            System.arraycopy(other.rw, 0, rw, 0, nodeCount);
            System.arraycopy(other.sx, 0, sx, 0, nodeCount);
            System.arraycopy(other.sy, 0, sy, 0, nodeCount);
            System.arraycopy(other.sz, 0, sz, 0, nodeCount);
        }
    }

    private static GltfModelData requireModel(GltfModelData model) {
        if (model == null) {
            throw new IllegalArgumentException("model must not be null");
        }
        return model;
    }

    private static float finite(float v, float fallback) {
        return Float.isFinite(v) ? v : fallback;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        return v < 0f ? 0f : Math.min(v, 1f);
    }

    // -------------------------------------------------------------- sampling

    public static void sampleClip(GltfModelData model, AnimationClip clip, float timeSec,
                                  boolean loop, NodePose out) {
        if (model == null || clip == null || out == null) {
            throw new IllegalArgumentException("model, clip and out must not be null");
        }
        out.resetToBind(model);
        float duration = clip.durationSec();
        if (!Float.isFinite(timeSec)) {
            timeSec = 0f;
        }
        float t;
        if (duration > 0f) {
            if (loop) {
                t = timeSec - (float) Math.floor(timeSec / duration) * duration;
                if (t >= duration) {
                    t = 0f;
                } else if (t < 0f) {
                    t += duration;
                }
            } else {
                t = Math.max(0f, Math.min(timeSec, duration));
            }
        } else {
            t = 0f;
        }

        for (Channel ch : clip.channels()) {
            int node = ch.targetNode();
            if (node < 0 || node >= out.nodeCount) {
                continue;
            }
            float[] times = ch.times();
            float[] values = ch.values();
            if (times.length == 0 || values.length == 0) {
                continue;
            }
            int comps = ch.path() == TargetPath.ROTATION ? 4 : 3;
            int perKey = ch.interpolation() == GltfModelData.Interpolation.CUBICSPLINE ? 3 : 1;
            if (values.length < times.length * comps * perKey) {
                continue;
            }
            // Locate segment: times[seg] <= t < times[seg+1]
            int seg;
            float u;
            if (t <= times[0]) {
                seg = 0;
                u = 0f;
                applyKey(ch, values, 0, out, node, comps);
                continue;
            }
            if (t >= times[times.length - 1]) {
                applyKey(ch, values, times.length - 1, out, node, comps);
                continue;
            }
            int lo = 0;
            int hi = times.length - 1;
            while (lo + 1 < hi) {
                int mid = (lo + hi) >>> 1;
                if (times[mid] <= t) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            seg = lo;
            float dt = times[seg + 1] - times[seg];
            u = dt > 0f ? (t - times[seg]) / dt : 0f;
            if (u < 0f) u = 0f;
            else if (u > 1f) u = 1f;

            switch (ch.interpolation()) {
                case STEP -> applyKey(ch, values, seg, out, node, comps);
                case LINEAR -> applyLinear(ch, values, seg, u, out, node, comps);
                case CUBICSPLINE -> applyCubic(ch, values, seg, u, dt, out, node, comps);
            }
        }
    }

    private static void applyKey(Channel ch, float[] values, int key, NodePose out, int node, int comps) {
        int perKey = ch.interpolation() == GltfModelData.Interpolation.CUBICSPLINE ? 3 : 1;
        int off = key * comps * perKey + (perKey == 3 ? comps : 0);
        writeValues(ch.path(), values, off, out, node);
    }

    private static void writeValues(TargetPath path, float[] values, int off, NodePose out, int node) {
        switch (path) {
            case TRANSLATION -> {
                out.tx[node] = finite(values[off], 0f);
                out.ty[node] = finite(values[off + 1], 0f);
                out.tz[node] = finite(values[off + 2], 0f);
            }
            case SCALE -> {
                out.sx[node] = finite(values[off], 1f);
                out.sy[node] = finite(values[off + 1], 1f);
                out.sz[node] = finite(values[off + 2], 1f);
            }
            case ROTATION -> writeNormalizedQuat(out, node,
                    finite(values[off], 0f), finite(values[off + 1], 0f),
                    finite(values[off + 2], 0f), finite(values[off + 3], 0f));
        }
    }

    private static void applyLinear(Channel ch, float[] values, int seg, float u,
                                    NodePose out, int node, int comps) {
        int o0 = seg * comps;
        int o1 = (seg + 1) * comps;
        switch (ch.path()) {
            case TRANSLATION -> {
                out.tx[node] = lerp(finite(values[o0], 0f), finite(values[o1], 0f), u);
                out.ty[node] = lerp(finite(values[o0 + 1], 0f), finite(values[o1 + 1], 0f), u);
                out.tz[node] = lerp(finite(values[o0 + 2], 0f), finite(values[o1 + 2], 0f), u);
            }
            case SCALE -> {
                out.sx[node] = lerp(finite(values[o0], 1f), finite(values[o1], 1f), u);
                out.sy[node] = lerp(finite(values[o0 + 1], 1f), finite(values[o1 + 1], 1f), u);
                out.sz[node] = lerp(finite(values[o0 + 2], 1f), finite(values[o1 + 2], 1f), u);
            }
            case ROTATION -> writeSlerped(out, node,
                    values[o0], values[o0 + 1], values[o0 + 2], values[o0 + 3],
                    values[o1], values[o1 + 1], values[o1 + 2], values[o1 + 3], u);
        }
    }

    private static void applyCubic(Channel ch, float[] values, int seg, float u, float dt,
                                   NodePose out, int node, int comps) {
        int base0 = seg * comps * 3;
        int base1 = (seg + 1) * comps * 3;
        float u2 = u * u;
        float u3 = u2 * u;
        float h00 = 2f * u3 - 3f * u2 + 1f;
        float h10 = u3 - 2f * u2 + u;
        float h01 = -2f * u3 + 3f * u2;
        float h11 = u3 - u2;
        // value offsets: key = [in, value, out]
        int v0 = base0 + comps;
        int m0 = base0 + comps * 2; // out tangent of first key
        int m1 = base1;             // in tangent of second key
        int v1 = base1 + comps;
        switch (ch.path()) {
            case TRANSLATION -> {
                out.tx[node] = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0], 0f), finite(values[m0], 0f),
                        finite(values[v1], 0f), finite(values[m1], 0f));
                out.ty[node] = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0 + 1], 0f), finite(values[m0 + 1], 0f),
                        finite(values[v1 + 1], 0f), finite(values[m1 + 1], 0f));
                out.tz[node] = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0 + 2], 0f), finite(values[m0 + 2], 0f),
                        finite(values[v1 + 2], 0f), finite(values[m1 + 2], 0f));
            }
            case SCALE -> {
                out.sx[node] = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0], 1f), finite(values[m0], 0f),
                        finite(values[v1], 1f), finite(values[m1], 0f));
                out.sy[node] = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0 + 1], 1f), finite(values[m0 + 1], 0f),
                        finite(values[v1 + 1], 1f), finite(values[m1 + 1], 0f));
                out.sz[node] = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0 + 2], 1f), finite(values[m0 + 2], 0f),
                        finite(values[v1 + 2], 1f), finite(values[m1 + 2], 0f));
            }
            case ROTATION -> {
                float qx = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0], 0f), finite(values[m0], 0f),
                        finite(values[v1], 0f), finite(values[m1], 0f));
                float qy = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0 + 1], 0f), finite(values[m0 + 1], 0f),
                        finite(values[v1 + 1], 0f), finite(values[m1 + 1], 0f));
                float qz = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0 + 2], 0f), finite(values[m0 + 2], 0f),
                        finite(values[v1 + 2], 0f), finite(values[m1 + 2], 0f));
                float qw = hermite(h00, h10, h01, h11, dt,
                        finite(values[v0 + 3], 1f), finite(values[m0 + 3], 0f),
                        finite(values[v1 + 3], 1f), finite(values[m1 + 3], 0f));
                writeNormalizedQuat(out, node, qx, qy, qz, qw);
            }
        }
    }

    private static float hermite(float h00, float h10, float h01, float h11, float dt,
                                 float v0, float m0, float v1, float m1) {
        return h00 * v0 + h10 * dt * m0 + h01 * v1 + h11 * dt * m1;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    // --------------------------------------------------------------- blending

    public static void blend(NodePose from, NodePose to, float alpha, NodePose out) {
        if (from == null || to == null || out == null) {
            throw new IllegalArgumentException("from, to and out must not be null");
        }
        if (from.nodeCount != to.nodeCount || from.nodeCount != out.nodeCount) {
            throw new IllegalArgumentException("NodePose size mismatch in blend");
        }
        float a = clamp01(alpha);
        for (int i = 0; i < out.nodeCount; i++) {
            // Read into locals first so in-place blending (out == from/to) is safe.
            float ftx = from.tx[i], fty = from.ty[i], ftz = from.tz[i];
            float ttx = to.tx[i], tty = to.ty[i], ttz = to.tz[i];
            float frx = from.rx[i], fry = from.ry[i], frz = from.rz[i], frw = from.rw[i];
            float trx = to.rx[i], try_ = to.ry[i], trz = to.rz[i], trw = to.rw[i];
            float fsx = from.sx[i], fsy = from.sy[i], fsz = from.sz[i];
            float tsx = to.sx[i], tsy = to.sy[i], tsz = to.sz[i];

            out.tx[i] = lerp(finite(ftx, 0f), finite(ttx, 0f), a);
            out.ty[i] = lerp(finite(fty, 0f), finite(tty, 0f), a);
            out.tz[i] = lerp(finite(ftz, 0f), finite(ttz, 0f), a);
            out.sx[i] = lerp(finite(fsx, 1f), finite(tsx, 1f), a);
            out.sy[i] = lerp(finite(fsy, 1f), finite(tsy, 1f), a);
            out.sz[i] = lerp(finite(fsz, 1f), finite(tsz, 1f), a);
            writeSlerped(out, i, frx, fry, frz, frw, trx, try_, trz, trw, a);
        }
    }

    /**
     * Additively compose a local Euler rotation (degrees) onto a node:
     * {@code q_new = q_current * qY(yaw) * qX(pitch) * qZ(roll)} (YXZ order,
     * applied in local space). Out-of-range node indices are ignored so a
     * missing head/cape bone never crashes the render loop.
     */
    public static void applyAdditiveRotationEulerDeg(NodePose pose, int nodeIndex,
                                                     float pitchDeg, float yawDeg, float rollDeg) {
        if (pose == null) {
            throw new IllegalArgumentException("pose must not be null");
        }
        if (nodeIndex < 0 || nodeIndex >= pose.nodeCount) {
            return;
        }
        float hx = eulerRad(pitchDeg);
        float hy = eulerRad(yawDeg);
        float hz = eulerRad(rollDeg);
        float sxp = (float) Math.sin(hx * 0.5f), cxp = (float) Math.cos(hx * 0.5f);
        float syp = (float) Math.sin(hy * 0.5f), cyp = (float) Math.cos(hy * 0.5f);
        float szp = (float) Math.sin(hz * 0.5f), czp = (float) Math.cos(hz * 0.5f);
        // qYX = qY(yaw) * qX(pitch), Hamilton product in locals.
        float ax = cyp * sxp;
        float ay = syp * cxp;
        float az = -syp * sxp;
        float aw = cyp * cxp;
        // qDelta = qYX * qZ(roll).
        float dx = ax * czp + ay * szp;
        float dy = -ax * szp + ay * czp;
        float dz = aw * szp + az * czp;
        float dw = aw * czp - az * szp;
        // Local additive: q_new = q_current * qDelta
        float crx = finite(pose.rx[nodeIndex], 0f);
        float cry = finite(pose.ry[nodeIndex], 0f);
        float crz = finite(pose.rz[nodeIndex], 0f);
        float crw = finite(pose.rw[nodeIndex], 1f);
        float nrx = crw * dx + crx * dw + cry * dz - crz * dy;
        float nry = crw * dy - crx * dz + cry * dw + crz * dx;
        float nrz = crw * dz + crx * dy - cry * dx + crz * dw;
        float nrw = crw * dw - crx * dx - cry * dy - crz * dz;
        writeNormalizedQuat(pose, nodeIndex, nrx, nry, nrz, nrw);
    }

    private static float eulerRad(float deg) {
        return Float.isFinite(deg) ? (float) Math.toRadians(deg) : 0f;
    }

    // ------------------------------------------------------------ slerp utils

    private static void writeNormalizedQuat(NodePose out, int node,
                                            float qx, float qy, float qz, float qw) {
        float len2 = qx * qx + qy * qy + qz * qz + qw * qw;
        if (len2 > 1e-12f && Float.isFinite(len2)) {
            float inv = 1f / (float) Math.sqrt(len2);
            out.rx[node] = qx * inv;
            out.ry[node] = qy * inv;
            out.rz[node] = qz * inv;
            out.rw[node] = qw * inv;
        } else {
            out.rx[node] = 0f;
            out.ry[node] = 0f;
            out.rz[node] = 0f;
            out.rw[node] = 1f;
        }
    }

    /** Shortest-arc SLERP written directly into {@code out} at {@code node}. */
    static void writeSlerped(NodePose out, int node,
                             float ax, float ay, float az, float aw,
                             float bx, float by, float bz, float bw, float t) {
        // Normalize inputs defensively.
        float alen2 = ax * ax + ay * ay + az * az + aw * aw;
        if (!(alen2 > 1e-12f) || !Float.isFinite(alen2)) {
            ax = 0f; ay = 0f; az = 0f; aw = 1f;
        } else {
            float inv = 1f / (float) Math.sqrt(alen2);
            ax *= inv; ay *= inv; az *= inv; aw *= inv;
        }
        float blen2 = bx * bx + by * by + bz * bz + bw * bw;
        if (!(blen2 > 1e-12f) || !Float.isFinite(blen2)) {
            bx = 0f; by = 0f; bz = 0f; bw = 1f;
        } else {
            float inv = 1f / (float) Math.sqrt(blen2);
            bx *= inv; by *= inv; bz *= inv; bw *= inv;
        }
        float dot = ax * bx + ay * by + az * bz + aw * bw;
        if (dot < 0f) {
            bx = -bx; by = -by; bz = -bz; bw = -bw;
            dot = -dot;
        }
        if (dot > 0.9995f) {
            // Near-parallel: nlerp is stable and indistinguishable.
            writeNormalizedQuat(out, node,
                    ax + (bx - ax) * t, ay + (by - ay) * t,
                    az + (bz - az) * t, aw + (bw - aw) * t);
            return;
        }
        if (dot > 1f) dot = 1f;
        float angle = (float) Math.acos(dot);
        float sinAngle = (float) Math.sin(angle);
        if (!(sinAngle > 1e-8f)) {
            writeNormalizedQuat(out, node, ax, ay, az, aw);
            return;
        }
        float s0 = (float) Math.sin((1f - t) * angle) / sinAngle;
        float s1 = (float) Math.sin(t * angle) / sinAngle;
        out.rx[node] = s0 * ax + s1 * bx;
        out.ry[node] = s0 * ay + s1 * by;
        out.rz[node] = s0 * az + s1 * bz;
        out.rw[node] = s0 * aw + s1 * bw;
    }

    // --------------------------------------------------------- world matrices

    /**
     * Column-major world matrices (16 per node) following {@code topoOrder}.
     * Root transform is yaw about +Y by {@code rootYawDeg} with uniform
     * {@code rootScale} (non-finite/zero scale falls back to 1).
     */
    public static void computeWorldMatrices(GltfModelData model, NodePose pose,
                                            float rootYawDeg, float rootScale, float[] outWorldMats) {
        if (model == null || pose == null || outWorldMats == null) {
            throw new IllegalArgumentException("model, pose and outWorldMats must not be null");
        }
        int n = model.nodes().size();
        if (pose.nodeCount != n) {
            throw new IllegalArgumentException("Pose size != model nodes");
        }
        if (outWorldMats.length < 16L * n) {
            throw new IllegalArgumentException("outWorldMats too small: need " + (16L * n));
        }
        float yawRad = Float.isFinite(rootYawDeg) ? (float) Math.toRadians(rootYawDeg) : 0f;
        float rs = (Float.isFinite(rootScale) && rootScale != 0f) ? rootScale : 1f;
        float cy = (float) Math.cos(yawRad);
        float sy = (float) Math.sin(yawRad);
        // Root matrix, column-major.
        float[] rootMat = {
                cy * rs, 0f, -sy * rs, 0f,
                0f, rs, 0f, 0f,
                sy * rs, 0f, cy * rs, 0f,
                0f, 0f, 0f, 1f};
        float[] local = new float[16];

        int[] topo = model.topoOrder();
        boolean topoComplete = topo != null && topo.length == n;
        boolean[] seen = null;
        int seqLen;
        if (topoComplete) {
            seqLen = n;
        } else {
            // Fallback for hand-built models with an incomplete topoOrder.
            seen = new boolean[n];
            if (topo != null) {
                for (int v : topo) {
                    if (v >= 0 && v < n) {
                        seen[v] = true;
                    }
                }
            }
            seqLen = (topo == null ? 0 : topo.length) + n;
        }

        for (int s = 0; s < seqLen; s++) {
            int node;
            if (topoComplete) {
                node = topo[s];
            } else if (topo != null && s < topo.length) {
                node = topo[s];
            } else {
                node = s - (topo == null ? 0 : topo.length);
                if (seen[node]) {
                    continue;
                }
            }
            if (node < 0 || node >= n) {
                continue;
            }
            float qx = finite(pose.rx[node], 0f);
            float qy = finite(pose.ry[node], 0f);
            float qz = finite(pose.rz[node], 0f);
            float qw = finite(pose.rw[node], 1f);
            float qlen2 = qx * qx + qy * qy + qz * qz + qw * qw;
            if (qlen2 > 1e-12f && Float.isFinite(qlen2)) {
                float inv = 1f / (float) Math.sqrt(qlen2);
                qx *= inv; qy *= inv; qz *= inv; qw *= inv;
            } else {
                qx = 0f; qy = 0f; qz = 0f; qw = 1f;
            }
            float x2 = qx * qx, y2 = qy * qy, z2 = qz * qz;
            float r00 = 1f - 2f * (y2 + z2), r01 = 2f * (qx * qy - qz * qw), r02 = 2f * (qx * qz + qy * qw);
            float r10 = 2f * (qx * qy + qz * qw), r11 = 1f - 2f * (x2 + z2), r12 = 2f * (qy * qz - qx * qw);
            float r20 = 2f * (qx * qz - qy * qw), r21 = 2f * (qy * qz + qx * qw), r22 = 1f - 2f * (x2 + y2);
            float sxv = finite(pose.sx[node], 1f);
            float syv = finite(pose.sy[node], 1f);
            float szv = finite(pose.sz[node], 1f);
            local[0] = r00 * sxv; local[1] = r10 * sxv; local[2] = r20 * sxv; local[3] = 0f;
            local[4] = r01 * syv; local[5] = r11 * syv; local[6] = r21 * syv; local[7] = 0f;
            local[8] = r02 * szv; local[9] = r12 * szv; local[10] = r22 * szv; local[11] = 0f;
            local[12] = finite(pose.tx[node], 0f);
            local[13] = finite(pose.ty[node], 0f);
            local[14] = finite(pose.tz[node], 0f);
            local[15] = 1f;

            int parent = model.nodes().get(node).parentIndex();
            int outOff = node * 16;
            float[] a;
            int aOff;
            if (parent < 0 || parent >= n || parent == node) {
                a = rootMat;
                aOff = 0;
            } else {
                a = outWorldMats;
                aOff = parent * 16;
            }
            multiplyColumnMajor(outWorldMats, outOff, a, aOff, local, 0);
        }
    }

    static void multiplyColumnMajor(float[] out, int outOff, float[] a, int aOff, float[] b, int bOff) {
        for (int col = 0; col < 4; col++) {
            float b0 = b[bOff + col * 4];
            float b1 = b[bOff + col * 4 + 1];
            float b2 = b[bOff + col * 4 + 2];
            float b3 = b[bOff + col * 4 + 3];
            out[outOff + col * 4] = a[aOff] * b0 + a[aOff + 4] * b1 + a[aOff + 8] * b2 + a[aOff + 12] * b3;
            out[outOff + col * 4 + 1] = a[aOff + 1] * b0 + a[aOff + 5] * b1 + a[aOff + 9] * b2 + a[aOff + 13] * b3;
            out[outOff + col * 4 + 2] = a[aOff + 2] * b0 + a[aOff + 6] * b1 + a[aOff + 10] * b2 + a[aOff + 14] * b3;
            out[outOff + col * 4 + 3] = a[aOff + 3] * b0 + a[aOff + 7] * b1 + a[aOff + 11] * b2 + a[aOff + 15] * b3;
        }
    }

    public static float[] getNodeWorldPosition(float[] worldMats, int nodeIndex) {
        float[] out = new float[3];
        getNodeWorldPosition(worldMats, nodeIndex, out);
        return out;
    }

    /** Allocation-free variant; invalid inputs leave {@code out3} as zeros. */
    public static void getNodeWorldPosition(float[] worldMats, int nodeIndex, float[] out3) {
        if (out3 == null) {
            throw new IllegalArgumentException("out3 must not be null");
        }
        out3[0] = 0f;
        out3[1] = 0f;
        out3[2] = 0f;
        if (worldMats == null || nodeIndex < 0) {
            return;
        }
        int off = nodeIndex * 16;
        if (off + 14 >= worldMats.length) {
            return;
        }
        out3[0] = worldMats[off + 12];
        out3[1] = worldMats[off + 13];
        out3[2] = worldMats[off + 14];
    }
}
