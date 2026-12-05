package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.shop.ShopSnapshot;
import dev.fugu.companion.client.shop.TraderModelSpec;
import dev.fugu.companion.client.shop.TraderModelSpec.BoneSpec;
import dev.fugu.companion.client.shop.TraderModelSpec.CubeSpec;
import dev.fugu.companion.client.shop.TraderModelSpec.Vec3;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Single-source Blockbench/JSON 3D trader model loader, MC 26.2 {@link Model.Simple} builder,
 * and procedural emotion/idle/head-tracking animator.
 *
 * <p>Uses Minecraft's right-handed {@code R_z(180)} conversion from Blockbench space ({@code +Y}
 * up, {@code -Z} front, {@code +X} character right / viewer left) into MC {@link ModelPart} space
 * ({@code x' = -x, y' = 24 - y, z' = +z}) so all 6 Box-UV faces match {@link
 * net.minecraft.client.model.geom.ModelPart.Cube} without mirroring.
 */
public final class TraderBbModelLoader {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final String DEFAULT_TRADER_ID = "general";
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    public static final float MAX_HEAD_TRACK_RAD = 0.35f;
    public static final int MAX_CACHE_ENTRIES = 64;

    private static final ConcurrentHashMap<String, LoadedTraderModel> CACHE = new ConcurrentHashMap<>();

    private TraderBbModelLoader() {}

    /** Pure-Java converted pose/box/part tree shared by MC baking and headless unit tests. */
    public record ConvertedPose(float x, float y, float z, float xRot, float yRot, float zRot) {}

    public record ConvertedBox(
            float x, float y, float z, float w, float h, float d, int u, int v, float inflate, boolean mirror) {}

    public record ConvertedPart(
            String name, ConvertedPose pose, List<ConvertedBox> boxes, List<ConvertedPart> children) {
        public Optional<ConvertedPart> child(String childName) {
            for (ConvertedPart c : children) {
                if (c.name().equals(childName)) {
                    return Optional.of(c);
                }
            }
            return Optional.empty();
        }
    }

    public record ResolvedSpec(String resolvedId, TraderModelSpec spec) {}

    public record BoneDelta(float dy, float xRot, float yRot, float zRot) {
        public static final BoneDelta ZERO = new BoneDelta(0f, 0f, 0f, 0f);
    }

    public record PoseResult(
            BoneDelta body,
            BoneDelta head,
            BoneDelta rightArm,
            BoneDelta leftArm,
            BoneDelta lantern,
            BoneDelta vials,
            BoneDelta cape) {}

    public record LoadedTraderModel(
            String resolvedId,
            TraderModelSpec spec,
            ModelPart rootPart,
            Model.Simple simpleModel,
            Identifier textureId,
            Map<String, ModelPart> bonesByName) {

        public Optional<ModelPart> bone(String name) {
            if (name == null || name.isBlank()) {
                return Optional.empty();
            }
            return Optional.ofNullable(bonesByName.get(name));
        }
    }

    public static LoadedTraderModel loadOrGet(String traderId) {
        ResourceManager rm = null;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                rm = mc.getResourceManager();
            }
        } catch (Throwable ignored) {
            // Headless unit test environment
        }
        return loadOrGet(traderId, rm);
    }

    public static LoadedTraderModel loadOrGet(String traderId, ResourceManager resourceManager) {
        String normalized = sanitizeId(traderId);
        LoadedTraderModel cached = CACHE.get(normalized);
        if (cached != null) {
            return cached;
        }
        LoadedTraderModel loaded = loadUncached(normalized, resourceManager);
        if (CACHE.size() >= MAX_CACHE_ENTRIES) {
            CACHE.clear();
        }
        CACHE.putIfAbsent(normalized, loaded);
        return CACHE.getOrDefault(normalized, loaded);
    }

    public static void clearCache() {
        CACHE.clear();
    }

    public static ResolvedSpec loadSpecFromClasspathOrFallback(String traderId) {
        String normalized = sanitizeId(traderId);
        String resolvedId = normalized;
        TraderModelSpec spec = tryLoadFromClasspath(normalized);
        if (spec == null && !DEFAULT_TRADER_ID.equals(normalized)) {
            resolvedId = DEFAULT_TRADER_ID;
            spec = tryLoadFromClasspath(DEFAULT_TRADER_ID);
        }
        if (spec == null) {
            resolvedId = DEFAULT_TRADER_ID;
            spec = proceduralFallbackSpec(DEFAULT_TRADER_ID);
        }
        return new ResolvedSpec(resolvedId, spec);
    }

    private static LoadedTraderModel loadUncached(String normalizedId, ResourceManager resourceManager) {
        String resolvedId = normalizedId;
        TraderModelSpec spec = tryLoadSpec(normalizedId, resourceManager);
        if (spec == null && !DEFAULT_TRADER_ID.equals(normalizedId)) {
            resolvedId = DEFAULT_TRADER_ID;
            spec = tryLoadSpec(DEFAULT_TRADER_ID, resourceManager);
        }
        if (spec == null) {
            resolvedId = DEFAULT_TRADER_ID;
            spec = proceduralFallbackSpec(DEFAULT_TRADER_ID);
            LOG.warn("Falling back to procedural humanoid model for traderId={}", normalizedId);
        }
        return buildLoadedModel(resolvedId, spec);
    }

    public static LoadedTraderModel buildLoadedModel(String resolvedId, TraderModelSpec spec) {
        String safeId = sanitizeId(resolvedId);
        MeshDefinition mesh = buildMeshDefinition(spec);
        ModelPart meshRoot = LayerDefinition.create(mesh, spec.textureWidth(), spec.textureHeight()).bakeRoot();
        Map<String, ModelPart> bonesByName = collectNamedBones(meshRoot, spec);
        Model.Simple simpleModel = new Model.Simple(meshRoot, RenderTypes::entityCutout);
        Identifier textureId = Identifier.fromNamespaceAndPath("fugu-companion", "textures/traders/" + safeId + ".png");
        return new LoadedTraderModel(safeId, spec, meshRoot, simpleModel, textureId, Map.copyOf(bonesByName));
    }

    public static ConvertedPart convertSpec(TraderModelSpec spec) {
        Map<String, List<BoneSpec>> childrenByParent = new LinkedHashMap<>();
        for (BoneSpec bone : spec.bones()) {
            childrenByParent.computeIfAbsent(bone.parent(), k -> new ArrayList<>()).add(bone);
        }
        List<BoneSpec> roots = childrenByParent.getOrDefault("", List.of());
        if (roots.isEmpty() && !spec.bones().isEmpty()) {
            roots = List.of(spec.bones().get(0));
        }
        Set<String> visited = new HashSet<>();
        if (roots.size() == 1 && "root".equals(roots.get(0).name())) {
            BoneSpec rootBone = roots.get(0);
            ConvertedPose rootPose =
                    new ConvertedPose(
                            -rootBone.pivot().x(),
                            24.0f - rootBone.pivot().y(),
                            rootBone.pivot().z(),
                            -rad(rootBone.rotation().x()),
                            -rad(rootBone.rotation().y()),
                            rad(rootBone.rotation().z()));
            return convertBoneRecursive(rootBone, rootPose, childrenByParent, visited);
        }
        List<ConvertedPart> syntheticChildren = new ArrayList<>();
        for (BoneSpec rootBone : roots) {
            ConvertedPose childPose =
                    new ConvertedPose(
                            -rootBone.pivot().x(),
                            -rootBone.pivot().y(),
                            rootBone.pivot().z(),
                            -rad(rootBone.rotation().x()),
                            -rad(rootBone.rotation().y()),
                            rad(rootBone.rotation().z()));
            ConvertedPart child = convertBoneRecursive(rootBone, childPose, childrenByParent, visited);
            if (child != null) {
                syntheticChildren.add(child);
            }
        }
        return new ConvertedPart("root", new ConvertedPose(0.0f, 24.0f, 0.0f, 0f, 0f, 0f), List.of(), List.copyOf(syntheticChildren));
    }

    private static ConvertedPart convertBoneRecursive(
            BoneSpec bone,
            ConvertedPose pose,
            Map<String, List<BoneSpec>> childrenByParent,
            Set<String> visited) {
        if (!visited.add(bone.name())) {
            return null;
        }
        Vec3 bp = bone.pivot();
        List<ConvertedBox> directBoxes = new ArrayList<>();
        List<CubeSpec> rotatedCubes = new ArrayList<>();
        for (CubeSpec cube : bone.cubes()) {
            if (isZero(cube.rotation())) {
                directBoxes.add(convertCube(cube, bp));
            } else {
                rotatedCubes.add(cube);
            }
        }

        List<ConvertedPart> children = new ArrayList<>();
        for (int i = 0; i < rotatedCubes.size(); i++) {
            CubeSpec cube = rotatedCubes.get(i);
            Vec3 cp = cube.pivot();
            Vec3 rot = cube.rotation();
            ConvertedPose cubePose =
                    new ConvertedPose(
                            -(cp.x() - bp.x()),
                            -(cp.y() - bp.y()),
                            cp.z() - bp.z(),
                            -rad(rot.x()),
                            -rad(rot.y()),
                            rad(rot.z()));
            children.add(
                    new ConvertedPart(
                            bone.name() + "__rot_" + i,
                            cubePose,
                            List.of(convertCube(cube, cp)),
                            List.of()));
        }

        for (BoneSpec child : childrenByParent.getOrDefault(bone.name(), List.of())) {
            Vec3 childPivot = child.pivot();
            Vec3 childRot = child.rotation();
            ConvertedPose childPose =
                    new ConvertedPose(
                            -(childPivot.x() - bp.x()),
                            -(childPivot.y() - bp.y()),
                            childPivot.z() - bp.z(),
                            -rad(childRot.x()),
                            -rad(childRot.y()),
                            rad(childRot.z()));
            ConvertedPart convertedChild = convertBoneRecursive(child, childPose, childrenByParent, visited);
            if (convertedChild != null) {
                children.add(convertedChild);
            }
        }
        return new ConvertedPart(bone.name(), pose, List.copyOf(directBoxes), List.copyOf(children));
    }

    private static ConvertedBox convertCube(CubeSpec cube, Vec3 pivot) {
        Vec3 o = cube.origin();
        Vec3 s = cube.size();
        return new ConvertedBox(
                -(o.x() + s.x() - pivot.x()),
                -(o.y() + s.y() - pivot.y()),
                o.z() - pivot.z(),
                s.x(),
                s.y(),
                s.z(),
                (int) Math.round(cube.u()),
                (int) Math.round(cube.v()),
                cube.inflate(),
                cube.mirror());
    }

    public static MeshDefinition buildMeshDefinition(TraderModelSpec spec) {
        MeshDefinition mesh = new MeshDefinition();
        ConvertedPart rootPart = convertSpec(spec);
        addConvertedPart(mesh.getRoot(), rootPart);
        return mesh;
    }

    private static void addConvertedPart(PartDefinition parentPart, ConvertedPart part) {
        CubeListBuilder builder = CubeListBuilder.create();
        for (ConvertedBox box : part.boxes()) {
            CubeDeformation deform =
                    Math.abs(box.inflate()) <= 1e-6f
                            ? CubeDeformation.NONE
                            : new CubeDeformation(box.inflate());
            builder.texOffs(box.u(), box.v())
                    .mirror(box.mirror())
                    .addBox(box.x(), box.y(), box.z(), box.w(), box.h(), box.d(), deform);
        }
        ConvertedPose p = part.pose();
        PartPose pose = PartPose.offsetAndRotation(p.x(), p.y(), p.z(), p.xRot(), p.yRot(), p.zRot());
        PartDefinition current = parentPart.addOrReplaceChild(part.name(), builder, pose);
        for (ConvertedPart child : part.children()) {
            addConvertedPart(current, child);
        }
    }

    private static Map<String, ModelPart> collectNamedBones(ModelPart meshRoot, TraderModelSpec spec) {
        Map<String, ModelPart> out = new HashMap<>();
        Set<String> targetNames = new HashSet<>();
        for (BoneSpec bone : spec.bones()) {
            targetNames.add(bone.name());
        }
        collectRecursive(meshRoot, targetNames, out);
        return out;
    }

    private static void collectRecursive(ModelPart part, Set<String> targetNames, Map<String, ModelPart> out) {
        for (String name : targetNames) {
            if (part.hasChild(name)) {
                ModelPart child = part.getChild(name);
                out.put(name, child);
                collectRecursive(child, targetNames, out);
            }
        }
    }

    public static PoseResult computePose(
            String emotion, float timeSec, float cursorYawRad, float cursorPitchRad) {
        float breath = (float) Math.sin(timeSec * 1.85);
        float sway = (float) Math.sin(timeSec * 1.15);
        String normEmotion = ShopSnapshot.normalizeEmotion(emotion);

        // Under right-handed R_z(180): right_arm is on -X (outward = +zRot), left_arm is on +X (outward = -zRot)
        float bodyDy = breath * 0.22f;
        float bodyX = breath * 0.016f;
        float raX = sway * 0.035f;
        float raY = 0f;
        float raZ = 0.04f + sway * 0.03f;
        float laX = -sway * 0.035f;
        float laY = 0f;
        float laZ = -0.04f - sway * 0.03f;

        float lanX = (float) Math.cos(timeSec * 1.65) * 0.04f;
        float lanZ = -(float) Math.sin(timeSec * 2.15) * 0.08f;
        float vialsZ = -(float) Math.sin(timeSec * 2.45) * 0.035f;
        float capeX = 0.03f + sway * 0.035f;

        float headY = clamp(cursorYawRad, -MAX_HEAD_TRACK_RAD, MAX_HEAD_TRACK_RAD);
        float headX = clamp(cursorPitchRad, -MAX_HEAD_TRACK_RAD, MAX_HEAD_TRACK_RAD);
        float headZ = 0f;

        switch (normEmotion) {
            case "THINKING" -> {
                headZ -= 0.16f;
                headX -= 0.08f;
                raX -= 0.85f;
                raZ -= 0.20f;
            }
            case "HAPPY", "DEAL" -> {
                float bounce = Math.abs((float) Math.sin(timeSec * 4.2));
                bodyDy -= bounce * 0.50f;
                headX += (float) Math.sin(timeSec * 4.2) * 0.06f;
                raZ += 0.34f;
                raX -= 0.28f;
                laZ -= 0.34f;
                laX -= 0.28f;
            }
            case "ANNOYED" -> {
                headY += (float) Math.sin(timeSec * 7.2) * 0.16f;
                headX += 0.06f;
                raX -= 0.55f;
                raY -= 0.24f;
                raZ -= 0.24f;
                laX -= 0.55f;
                laY += 0.24f;
                laZ += 0.24f;
            }
            default -> {}
        }

        return new PoseResult(
                new BoneDelta(bodyDy, bodyX, 0f, 0f),
                new BoneDelta(0f, headX, headY, headZ),
                new BoneDelta(0f, raX, raY, raZ),
                new BoneDelta(0f, laX, laY, laZ),
                new BoneDelta(0f, lanX, 0f, lanZ),
                new BoneDelta(0f, 0f, 0f, vialsZ),
                new BoneDelta(0f, capeX, 0f, 0f));
    }

    public static void applyPose(
            LoadedTraderModel model,
            String emotion,
            float timeSec,
            float cursorYawRad,
            float cursorPitchRad) {
        if (model == null) {
            return;
        }
        for (ModelPart part : model.bonesByName().values()) {
            part.resetPose();
        }
        PoseResult pose = computePose(emotion, timeSec, cursorYawRad, cursorPitchRad);
        applyDelta(model.bonesByName().get("body"), pose.body());
        applyDelta(model.bonesByName().get("head"), pose.head());
        applyDelta(model.bonesByName().get("right_arm"), pose.rightArm());
        applyDelta(model.bonesByName().get("left_arm"), pose.leftArm());
        applyDelta(model.bonesByName().get("lantern"), pose.lantern());
        applyDelta(model.bonesByName().get("vials"), pose.vials());
        applyDelta(model.bonesByName().get("cape"), pose.cape());
    }

    private static void applyDelta(ModelPart part, BoneDelta delta) {
        if (part == null || delta == null) {
            return;
        }
        part.y += delta.dy();
        part.xRot += delta.xRot();
        part.yRot += delta.yRot();
        part.zRot += delta.zRot();
    }

    private static TraderModelSpec tryLoadSpec(String id, ResourceManager resourceManager) {
        if (resourceManager != null) {
            Identifier modelLoc = Identifier.fromNamespaceAndPath("fugu-companion", "models/traders/" + id + ".json");
            Optional<Resource> res = resourceManager.getResource(modelLoc);
            if (res.isPresent()) {
                try (InputStream in = res.get().open()) {
                    return TraderModelSpec.parse(in);
                } catch (Exception ex) {
                    LOG.warn("Failed parsing trader model resource {}: {}", modelLoc, ex.toString());
                }
            }
        }
        return tryLoadFromClasspath(id);
    }

    private static TraderModelSpec tryLoadFromClasspath(String id) {
        String classpathPath = "/assets/fugu-companion/models/traders/" + id + ".json";
        try (InputStream in = TraderBbModelLoader.class.getResourceAsStream(classpathPath)) {
            if (in != null) {
                return TraderModelSpec.parse(in);
            }
        } catch (Exception ex) {
            LOG.warn("Failed parsing classpath trader model {}: {}", classpathPath, ex.toString());
        }
        return null;
    }

    private static TraderModelSpec proceduralFallbackSpec(String id) {
        List<BoneSpec> bones = new ArrayList<>();
        bones.add(new BoneSpec("root", "", Vec3.ZERO, Vec3.ZERO, false, List.of()));
        bones.add(
                new BoneSpec(
                        "body",
                        "root",
                        new Vec3(0f, 10f, 0f),
                        Vec3.ZERO,
                        false,
                        List.of(new CubeSpec(new Vec3(-4f, 10f, -2f), new Vec3(8f, 12f, 4f), 0f, 16f, Map.of(), 0f, Vec3.ZERO, new Vec3(0f, 10f, 0f), false))));
        bones.add(
                new BoneSpec(
                        "head",
                        "body",
                        new Vec3(0f, 22f, 0f),
                        Vec3.ZERO,
                        false,
                        List.of(new CubeSpec(new Vec3(-4f, 22f, -4f), new Vec3(8f, 8f, 8f), 0f, 0f, Map.of(), 0f, Vec3.ZERO, new Vec3(0f, 22f, 0f), false))));
        bones.add(
                new BoneSpec(
                        "right_arm",
                        "body",
                        new Vec3(6f, 22f, 0f),
                        Vec3.ZERO,
                        false,
                        List.of(new CubeSpec(new Vec3(4f, 10f, -2f), new Vec3(4f, 12f, 4f), 0f, 32f, Map.of(), 0f, Vec3.ZERO, new Vec3(6f, 22f, 0f), false))));
        bones.add(
                new BoneSpec(
                        "left_arm",
                        "body",
                        new Vec3(-6f, 22f, 0f),
                        Vec3.ZERO,
                        false,
                        List.of(new CubeSpec(new Vec3(-8f, 10f, -2f), new Vec3(4f, 12f, 4f), 16f, 32f, Map.of(), 0f, Vec3.ZERO, new Vec3(-6f, 22f, 0f), false))));
        bones.add(
                new BoneSpec(
                        "right_leg",
                        "root",
                        new Vec3(2f, 10f, 0f),
                        Vec3.ZERO,
                        false,
                        List.of(new CubeSpec(new Vec3(0f, 0f, -2f), new Vec3(4f, 10f, 4f), 0f, 48f, Map.of(), 0f, Vec3.ZERO, new Vec3(2f, 10f, 0f), false))));
        bones.add(
                new BoneSpec(
                        "left_leg",
                        "root",
                        new Vec3(-2f, 10f, 0f),
                        Vec3.ZERO,
                        false,
                        List.of(new CubeSpec(new Vec3(-4f, 0f, -2f), new Vec3(4f, 10f, 4f), 16f, 48f, Map.of(), 0f, Vec3.ZERO, new Vec3(-2f, 10f, 0f), false))));
        return new TraderModelSpec(id, 64, 64, bones);
    }

    private static String sanitizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TRADER_ID;
        }
        String clean = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
        return clean.isEmpty() ? DEFAULT_TRADER_ID : clean;
    }

    private static boolean isZero(Vec3 v) {
        return Math.abs(v.x()) <= 1e-5f && Math.abs(v.y()) <= 1e-5f && Math.abs(v.z()) <= 1e-5f;
    }

    private static float rad(float deg) {
        return deg * DEG_TO_RAD;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
