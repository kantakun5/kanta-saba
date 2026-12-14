package dev.fugu.companion.client.gltf;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Immutable glTF model data produced by {@link GlbParser}.
 * Arrays are defensively copied on construction; accessors return the
 * internal arrays directly (no per-frame cloning in hot loops).
 */
public record GltfModelData(
        List<MeshPrimitive> primitives,
        List<MaterialData> materials,
        List<TextureImage> images,
        List<NodeData> nodes,
        int[] rootNodes,
        int[] topoOrder,
        List<SkinData> skins,
        Map<String, AnimationClip> animations,
        Map<String, Integer> nodeIndexByName) {

    public enum TargetPath { TRANSLATION, ROTATION, SCALE }

    public enum Interpolation { LINEAR, STEP, CUBICSPLINE }

    public record MeshPrimitive(
            float[] positions,
            float[] normals,
            float[] uvs,
            int[] joints,
            float[] weights,
            int[] indices,
            int materialIndex,
            int nodeIndex,
            int skinIndex) {
        public MeshPrimitive {
            positions = positions == null ? new float[0] : positions.clone();
            normals = normals == null ? new float[0] : normals.clone();
            uvs = uvs == null ? new float[0] : uvs.clone();
            joints = joints == null ? null : joints.clone();
            weights = weights == null ? null : weights.clone();
            indices = indices == null ? new int[0] : indices.clone();
        }

        public int vertexCount() {
            return positions.length / 3;
        }

        public boolean skinned() {
            return skinIndex >= 0 && joints != null;
        }
    }

    public record MaterialData(
            String name,
            int baseColorTexIndex,
            int emissiveTexIndex,
            float[] baseColorFactor,
            float[] emissiveFactor,
            boolean doubleSided,
            String alphaMode,
            float metallicFactor,
            float roughnessFactor) {
        public MaterialData {
            name = name == null ? "" : name;
            baseColorFactor = pad4(baseColorFactor, 1f, 1f, 1f, 1f);
            emissiveFactor = pad4(emissiveFactor, 0f, 0f, 0f, 1f);
            alphaMode = alphaMode == null || alphaMode.isEmpty() ? "OPAQUE" : alphaMode;
        }
    }

    public record TextureImage(String name, String mimeType, byte[] bytes) {
        public TextureImage {
            name = name == null ? "" : name;
            mimeType = mimeType == null ? "" : mimeType;
            bytes = bytes == null ? new byte[0] : bytes.clone();
        }
    }

    public record NodeData(
            String name,
            int index,
            int parentIndex,
            int[] children,
            float[] baseT,
            float[] baseR,
            float[] baseS,
            int meshIndex,
            int skinIndex) {
        public NodeData {
            name = name == null ? "" : name;
            children = children == null ? new int[0] : children.clone();
            baseT = pad3(baseT, 0f, 0f, 0f);
            baseR = pad4(baseR, 0f, 0f, 0f, 1f);
            baseS = pad3(baseS, 1f, 1f, 1f);
        }
    }

    public record SkinData(int[] jointNodeIndices, float[] inverseBindMatrices) {
        public SkinData {
            jointNodeIndices = jointNodeIndices == null ? new int[0] : jointNodeIndices.clone();
            inverseBindMatrices = inverseBindMatrices == null ? new float[0] : inverseBindMatrices.clone();
        }
    }

    public record Channel(
            int targetNode,
            TargetPath path,
            Interpolation interpolation,
            float[] times,
            float[] values) {
        public Channel {
            path = path == null ? TargetPath.TRANSLATION : path;
            interpolation = interpolation == null ? Interpolation.LINEAR : interpolation;
            times = times == null ? new float[0] : times.clone();
            values = values == null ? new float[0] : values.clone();
        }
    }

    public record AnimationClip(String name, float durationSec, List<Channel> channels) {
        public AnimationClip {
            name = name == null ? "" : name;
            if (!Float.isFinite(durationSec) || durationSec < 0f) {
                durationSec = 0f;
            }
            channels = channels == null ? List.of() : List.copyOf(channels);
        }
    }

    public GltfModelData {
        primitives = primitives == null ? List.of() : List.copyOf(primitives);
        materials = materials == null ? List.of() : List.copyOf(materials);
        images = images == null ? List.of() : List.copyOf(images);
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        skins = skins == null ? List.of() : List.copyOf(skins);
        animations = animations == null ? Map.of() : Map.copyOf(animations);
        nodeIndexByName = nodeIndexByName == null ? Map.of() : Map.copyOf(nodeIndexByName);
        rootNodes = rootNodes == null ? new int[0] : rootNodes.clone();
        topoOrder = topoOrder == null ? new int[0] : topoOrder.clone();
    }

    public NodeData findNode(String name) {
        int idx = nodeIndex(name);
        return idx >= 0 && idx < nodes.size() ? nodes.get(idx) : null;
    }

    public NodeData findNodeContaining(String needle) {
        int idx = nodeIndexContaining(needle);
        return idx >= 0 && idx < nodes.size() ? nodes.get(idx) : null;
    }

    public AnimationClip clip(String name) {
        return name == null ? null : animations.get(name);
    }

    public int nodeIndex(String name) {
        if (name == null) {
            return -1;
        }
        Integer idx = nodeIndexByName.get(name);
        if (idx != null) {
            return idx;
        }
        // Fallback scan in case the name map was built incompletely by hand.
        for (int i = 0; i < nodes.size(); i++) {
            if (name.equals(nodes.get(i).name())) {
                return i;
            }
        }
        return -1;
    }

    public int nodeIndexContaining(String needle) {
        if (needle == null || needle.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < nodes.size(); i++) {
            String n = nodes.get(i).name();
            if (n != null && n.contains(needle)) {
                return i;
            }
        }
        return -1;
    }

    private static float[] pad3(float[] in, float d0, float d1, float d2) {
        float[] out = {d0, d1, d2};
        if (in != null) {
            System.arraycopy(in, 0, out, 0, Math.min(3, in.length));
        }
        return out;
    }

    private static float[] pad4(float[] in, float d0, float d1, float d2, float d3) {
        float[] out = {d0, d1, d2, d3};
        if (in != null) {
            System.arraycopy(in, 0, out, 0, Math.min(4, in.length));
        }
        return out;
    }

    @Override
    public String toString() {
        return "GltfModelData[primitives=" + primitives.size()
                + ", materials=" + materials.size()
                + ", images=" + images.size()
                + ", nodes=" + nodes.size()
                + ", skins=" + skins.size()
                + ", animations=" + animations.keySet()
                + ", roots=" + Arrays.toString(rootNodes) + "]";
    }
}
