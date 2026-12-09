package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath.PetMotionSample;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetCarryMotionMath;
import dev.fugu.companion.client.pet.PetCarryMotionMath.CradleArmsPose;
import dev.fugu.companion.client.pet.PetCarryMotionMath.FirstPersonCradlePose;
import net.minecraft.client.model.animal.allay.AllayModel;
import net.minecraft.client.model.animal.axolotl.AdultAxolotlModel;
import net.minecraft.client.model.animal.feline.AdultCatModel;
import net.minecraft.client.model.animal.fish.TropicalFishLargeModel;
import net.minecraft.client.model.animal.fish.TropicalFishSmallModel;
import net.minecraft.client.model.animal.fox.AdultFoxModel;
import net.minecraft.client.model.animal.parrot.ParrotModel;
import net.minecraft.client.model.animal.wolf.AdultWolfModel;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AllayRenderState;
import net.minecraft.client.renderer.entity.state.AxolotlRenderState;
import net.minecraft.client.renderer.entity.state.CatRenderState;
import net.minecraft.client.renderer.entity.state.FoxRenderState;
import net.minecraft.client.renderer.entity.state.ParrotRenderState;
import net.minecraft.client.renderer.entity.state.TropicalFishRenderState;
import net.minecraft.client.renderer.entity.state.WolfRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

/**
 * Renders all 7 contract pet species inside their B-183 carrier/aquarium using genuine vanilla
 * Minecraft {@link net.minecraft.client.model.EntityModel}s and official vanilla
 * {@code minecraft:textures/entity/**} textures.
 */
public final class PetBackAccessoryVanillaModels {
    private static final float PIXEL = PetBackAccessoryGeometry.PIXEL;
    private static final int FULLBRIGHT = 0x00F000F0;
    private static volatile PetBackAccessoryVanillaModels sharedInstance;

    private final AdultWolfModel wolfModel;
    private final AdultCatModel catModel;
    private final AdultCatModel catCollarModel;
    private final AdultFoxModel foxModel;
    private final ParrotModel parrotModel;
    private final AllayModel allayModel;
    private final AdultAxolotlModel axolotlModel;
    private final TropicalFishSmallModel fishSmallModel;
    private final TropicalFishSmallModel fishSmallPatternModel;
    private final TropicalFishLargeModel fishLargeModel;
    private final TropicalFishLargeModel fishLargePatternModel;

    public PetBackAccessoryVanillaModels(EntityModelSet modelSet) {
        this.wolfModel = new AdultWolfModel(modelSet.bakeLayer(ModelLayers.WOLF));
        this.catModel = new AdultCatModel(modelSet.bakeLayer(ModelLayers.CAT));
        this.catCollarModel = new AdultCatModel(modelSet.bakeLayer(ModelLayers.CAT_COLLAR));
        this.foxModel = new AdultFoxModel(modelSet.bakeLayer(ModelLayers.FOX));
        this.parrotModel = new ParrotModel(modelSet.bakeLayer(ModelLayers.PARROT));
        this.allayModel = new AllayModel(modelSet.bakeLayer(ModelLayers.ALLAY));
        this.axolotlModel = new AdultAxolotlModel(modelSet.bakeLayer(ModelLayers.AXOLOTL));
        this.fishSmallModel =
                new TropicalFishSmallModel(modelSet.bakeLayer(ModelLayers.TROPICAL_FISH_SMALL));
        this.fishSmallPatternModel =
                new TropicalFishSmallModel(
                        modelSet.bakeLayer(ModelLayers.TROPICAL_FISH_SMALL_PATTERN));
        this.fishLargeModel =
                new TropicalFishLargeModel(modelSet.bakeLayer(ModelLayers.TROPICAL_FISH_LARGE));
        this.fishLargePatternModel =
                new TropicalFishLargeModel(
                        modelSet.bakeLayer(ModelLayers.TROPICAL_FISH_LARGE_PATTERN));
        sharedInstance = this;
    }

    public static PetBackAccessoryVanillaModels shared() {
        return sharedInstance;
    }

    /**
     * Submits the authentic vanilla Minecraft pet model positioned in {@code PlayerModel.body}
     * space (caller has already translated/rotated to {@code PlayerModel.body} + carrier bounce).
     */
    public void submitPet(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks,
            boolean reduceMotion) {
        if (entry == null) {
            return;
        }
        String species = entry.species() == null ? "" : entry.species();
        poseStack.pushPose();
        try {
            switch (species) {
                case PetBackAccessorySnapshot.SPECIES_CAT ->
                        submitCat(poseStack, collector, packedLight, entry, anim, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_FOX ->
                        submitFox(poseStack, collector, packedLight, entry, anim, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_PARROT ->
                        submitParrot(poseStack, collector, packedLight, entry, anim, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_ALLAY ->
                        submitAllay(poseStack, collector, entry, anim, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_AXOLOTL ->
                        submitAxolotl(
                                poseStack, collector, packedLight, entry, anim, ageTicks, reduceMotion);
                case PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH ->
                        submitTropicalFish(
                                poseStack, collector, packedLight, entry, anim, ageTicks, reduceMotion);
                default -> submitWolf(poseStack, collector, packedLight, entry, anim, ageTicks);
            }
        } finally {
            poseStack.popPose();
        }
    }

    private void submitWolf(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks) {
        WolfRenderState state = new WolfRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isSitting = true;
        state.isAngry = false;
        state.wetShade = 1.0f;
        state.tailAngle = 1.15f + anim.tailWagRad() * 0.40f;
        state.headRollAngle = anim.headYawRad() * 0.45f;
        state.yRot = (float) Math.toDegrees(anim.headYawRad()) * 1.15f;
        state.xRot = (float) Math.toDegrees(anim.headPitchRad()) * 0.85f;

        // Chin (y=16.5px) rests cleanly at red wool rim y=4.35px; ears at +1.15px (clear of player head);
        // s=0.40 keeps seated flank/rump strictly inside solid side walls (3.2px vs 7.5px inner width)
        float s = 0.40f;
        ps.translate(0.0f, (4.35f - 16.5f * s) * PIXEL, 4.45f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(180.0f));
        ps.scale(s, s, s);

        Identifier coat = PetBackAccessoryTextures.wolfTexture(entry.variantKey());
        collector.submitModel(
                wolfModel,
                state,
                ps,
                RenderTypes.entityCutout(coat),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);

        int collarArgb = 0xFF000000 | (entry.accentColor() != 0 ? entry.accentColor() : 0xD93832);
        // Tiny 0.3% inflation prevents shader/Iris depth-precision z-fighting on the shared wolf mesh
        ps.pushPose();
        try {
            ps.translate(0.0f, 14.0f * PIXEL, 0.0f);
            ps.scale(1.003f, 1.003f, 1.003f);
            ps.translate(0.0f, -14.0f * PIXEL, 0.0f);
            collector.order(1).submitModel(
                    wolfModel,
                    state,
                    ps,
                    RenderTypes.entityCutout(PetBackAccessoryTextures.WOLF_COLLAR),
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    collarArgb,
                    null,
                    0,
                    null);
        } finally {
            ps.popPose();
        }
    }

    private void submitCat(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks) {
        CatRenderState state = new CatRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isSitting = true;
        state.yRot = (float) Math.toDegrees(anim.headYawRad()) * 1.15f;
        state.xRot = (float) Math.toDegrees(anim.headPitchRad()) * 0.85f;

        float s = 0.46f;
        ps.translate(0.0f, (4.6f - 15.0f * s) * PIXEL, 4.50f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(180.0f));
        ps.scale(s, s, s);

        Identifier coat = PetBackAccessoryTextures.catTexture(entry.variantKey());
        collector.submitModel(
                catModel,
                state,
                ps,
                RenderTypes.entityCutout(coat),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);

        int collarArgb = 0xFF000000 | (entry.accentColor() != 0 ? entry.accentColor() : 0xD93832);
        collector.order(1).submitModel(
                catCollarModel,
                state,
                ps,
                RenderTypes.entityCutout(PetBackAccessoryTextures.CAT_COLLAR),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                collarArgb,
                null,
                0,
                null);
    }

    private void submitFox(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks) {
        FoxRenderState state = new FoxRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isSitting = true;
        state.yRot = (float) Math.toDegrees(anim.headYawRad()) * 1.10f;
        state.xRot = (float) Math.toDegrees(anim.headPitchRad()) * 0.80f;

        float s = 0.44f;
        ps.translate(0.0f, (4.6f - 16.0f * s) * PIXEL, 4.40f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(180.0f));
        ps.scale(s, s, s);

        Identifier coat = PetBackAccessoryTextures.foxTexture(entry.variantKey());
        collector.submitModel(
                foxModel,
                state,
                ps,
                RenderTypes.entityCutout(coat),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitParrot(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks) {
        ParrotRenderState state = new ParrotRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.pose = ParrotModel.Pose.SITTING;
        state.yRot = (float) Math.toDegrees(anim.headYawRad()) * 1.30f;
        state.xRot = (float) Math.toDegrees(anim.headPitchRad()) * 0.80f;

        float s = 0.62f;
        ps.translate(0.0f, (6.95f - 24.0f * s) * PIXEL, 5.30f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(180.0f));
        ps.scale(s, s, s);

        Identifier tex = PetBackAccessoryTextures.parrotTexture(entry.variantKey());
        collector.submitModel(
                parrotModel,
                state,
                ps,
                RenderTypes.entityCutout(tex),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitAllay(
            PoseStack ps,
            SubmitNodeCollector collector,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks) {
        AllayRenderState state = new AllayRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.yRot = (float) Math.toDegrees(anim.headYawRad()) * 1.15f;
        state.xRot = (float) Math.toDegrees(anim.headPitchRad()) * 0.80f;

        float s = 0.56f;
        ps.translate(0.0f, (5.9f + anim.hoverY() * 0.50f - 20.0f * s) * PIXEL, 5.40f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(180.0f));
        ps.scale(s, s, s);

        collector.submitModel(
                allayModel,
                state,
                ps,
                RenderTypes.entityTranslucent(PetBackAccessoryTextures.ALLAY),
                FULLBRIGHT,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitAxolotl(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks,
            boolean reduceMotion) {
        AxolotlRenderState state = new AxolotlRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isInWater = true;
        state.inWaterFactor = 1.0f;
        state.onGroundFactor = 0.0f;
        state.playingDeadFactor = 0.0f;
        state.movingFactor = reduceMotion ? 0.15f : 0.60f;
        state.yRot = 0.0f;
        state.xRot = 0.0f;

        // Centered (+1.15px toward viewer's left away from kelp) & lower (+6.00px Y = down) for clean top headroom
        float s = 0.39f;
        float swimX = Math.max(-0.30f, Math.min(0.30f, anim.swimX() * 0.25f));
        float swimY = Math.max(-0.35f, Math.min(0.35f, anim.swimY() * 0.40f));
        float swimZ = Math.max(-0.25f, Math.min(0.25f, anim.swimZ() * 0.25f));
        ps.translate((1.15f + swimX) * PIXEL, (6.00f + swimY - 20.0f * s) * PIXEL, (5.50f + swimZ) * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(104.0f + (float) Math.toDegrees(anim.swimYawRad()) * 0.20f));
        ps.scale(s, s, s);

        Identifier tex = PetBackAccessoryTextures.axolotlTexture(entry.variantKey());
        collector.submitModel(
                axolotlModel,
                state,
                ps,
                RenderTypes.entityCutout(tex),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitTropicalFish(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks,
            boolean reduceMotion) {
        TropicalFishRenderState state = new TropicalFishRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = reduceMotion ? 0.0f : ageTicks;
        state.isInWater = true;
        int baseArgb = 0xFF000000 | (entry.primaryColor() != 0 ? entry.primaryColor() : 0xF9801D);
        int patternArgb = 0xFF000000 | (entry.secondaryColor() != 0 ? entry.secondaryColor() : 0xFFFFFF);
        state.baseColor = baseArgb;
        state.patternColor = patternArgb;

        boolean large = PetBackAccessoryTextures.isLargeTropicalFish(entry.variantKey());
        // True mid-water Y=6.25px (+Y is down -> dorsal fin ~3.2px, 0.9px below top lid & belly ~7.7px, 0.6px above sand)
        float s = large ? 0.43f : 0.60f;
        float pivotY = large ? 19.0f : 22.0f;
        float swimX = Math.max(-0.35f, Math.min(0.35f, anim.swimX() * 0.30f));
        float swimY = Math.max(-0.30f, Math.min(0.30f, anim.swimY() * 0.35f));
        float swimZ = Math.max(-0.25f, Math.min(0.25f, anim.swimZ() * 0.25f));
        ps.translate((-0.25f + swimX) * PIXEL, (6.25f + swimY - pivotY * s) * PIXEL, (5.50f + swimZ) * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(104.0f + (float) Math.toDegrees(anim.swimYawRad()) * 0.25f));
        ps.scale(s, s, s);

        Identifier baseTex = PetBackAccessoryTextures.tropicalFishBaseTexture(entry.variantKey());
        Identifier patternTex = PetBackAccessoryTextures.tropicalFishPatternTexture(entry.variantKey());
        if (large) {
            collector.submitModel(
                    fishLargeModel,
                    state,
                    ps,
                    RenderTypes.entityCutout(baseTex),
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    baseArgb,
                    null,
                    0,
                    null);
            collector.order(1).submitModel(
                    fishLargePatternModel,
                    state,
                    ps,
                    RenderTypes.entityCutout(patternTex),
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    patternArgb,
                    null,
                    0,
                    null);
        } else {
            collector.submitModel(
                    fishSmallModel,
                    state,
                    ps,
                    RenderTypes.entityCutout(baseTex),
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    baseArgb,
                    null,
                    0,
                    null);
            collector.order(1).submitModel(
                    fishSmallPatternModel,
                    state,
                    ps,
                    RenderTypes.entityCutout(patternTex),
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    patternArgb,
                    null,
                    0,
                    null);
        }
    }

    /**
     * Submits a contract pet cradled in both arms against the player's front chest
     * ({@code PlayerModel.body} space, {@code -Z} is front, {@code +Y} is down).
     */
    public void submitFrontCradlePet(
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            PetMotionSample anim,
            float ageTicks,
            boolean reduceMotion) {
        if (entry == null || cradle == null) {
            return;
        }
        String species = entry.species() == null ? "" : entry.species();
        poseStack.pushPose();
        try {
            poseStack.translate(0.0f, cradle.petBobYPx() * PIXEL, 0.0f);
            switch (species) {
                case PetBackAccessorySnapshot.SPECIES_CAT ->
                        submitFrontCat(poseStack, collector, packedLight, entry, cradle, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_FOX ->
                        submitFrontFox(poseStack, collector, packedLight, entry, cradle, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_PARROT ->
                        submitFrontParrot(poseStack, collector, packedLight, entry, cradle, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_ALLAY ->
                        submitFrontAllay(poseStack, collector, entry, cradle, anim, ageTicks);
                case PetBackAccessorySnapshot.SPECIES_AXOLOTL ->
                        submitFrontAxolotl(poseStack, collector, packedLight, entry, anim, ageTicks, reduceMotion);
                case PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH ->
                        submitFrontTropicalFish(poseStack, collector, packedLight, entry, anim, ageTicks, reduceMotion);
                default -> submitFrontWolf(poseStack, collector, packedLight, entry, cradle, ageTicks);
            }
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Submits the cradled pet in 1st-person camera space ({@code +Y} up, {@code -Z} into screen)
     * peeking cleanly between both bare cradling arms below the center crosshair.
     */
    public void submitFirstPersonCradlePet(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            FirstPersonCradlePose fp,
            PetMotionSample anim,
            float ageTicks,
            boolean reduceMotion) {
        if (entry == null || fp == null) {
            return;
        }
        String species = entry.species() == null ? "" : entry.species();
        ps.pushPose();
        try {
            ps.translate(fp.petTx(), fp.petTy(), fp.petTz());
            ps.mulPose(Axis.ZP.rotationDegrees(180.0f + fp.petRollDeg()));
            if (PetCarryMotionMath.isAquaticSpecies(species)) {
                // Center handheld crystal water bowl at camera anchor
                ps.mulPose(Axis.YP.rotationDegrees((fp.petYawDeg() - 105.0f) * 0.6f));
                ps.scale(0.62f, 0.62f, 0.62f);
                ps.translate(0.0f, -6.4f * PIXEL, 5.45f * PIXEL);
                PetBackAccessoryLayer.submitMeshStatic(ps, collector, packedLight, PetBackAccessoryGeometry.frontAquaBowlMesh());
                PetBackAccessoryLayer.submitBatchStatic(
                        ps, collector, packedLight, PetBackAccessoryGeometry.frontAquaWaterBatch(ageTicks, reduceMotion));
                if (PetBackAccessorySnapshot.SPECIES_AXOLOTL.equals(species)) {
                    submitFrontAxolotl(ps, collector, packedLight, entry, anim, ageTicks, reduceMotion);
                } else {
                    submitFrontTropicalFish(ps, collector, packedLight, entry, anim, ageTicks, reduceMotion);
                }
                return;
            }
            ps.mulPose(Axis.YP.rotationDegrees(fp.petYawDeg()));
            ps.mulPose(Axis.XP.rotationDegrees(fp.petPitchDeg()));
            CradleArmsPose synthetic =
                    PetCarryMotionMath.evaluate3PCradle(species, ageTicks, 0.2f, false, reduceMotion);
            switch (species) {
                case PetBackAccessorySnapshot.SPECIES_CAT -> {
                    float s = 0.52f;
                    ps.scale(s, s, s);
                    ps.translate(0.0f, -14.0f * PIXEL, 4.5f * PIXEL);
                    submitCatRaw(ps, collector, packedLight, entry, synthetic, ageTicks);
                }
                case PetBackAccessorySnapshot.SPECIES_FOX -> {
                    float s = 0.50f;
                    ps.scale(s, s, s);
                    ps.translate(0.0f, -14.5f * PIXEL, 4.5f * PIXEL);
                    submitFoxRaw(ps, collector, packedLight, entry, synthetic, ageTicks);
                }
                case PetBackAccessorySnapshot.SPECIES_PARROT -> {
                    float s = 0.64f;
                    ps.scale(s, s, s);
                    ps.translate(0.0f, -18.5f * PIXEL, 1.0f * PIXEL);
                    submitParrotRaw(ps, collector, packedLight, entry, synthetic, ageTicks);
                }
                case PetBackAccessorySnapshot.SPECIES_ALLAY -> {
                    float s = 0.62f;
                    ps.scale(s, s, s);
                    ps.translate(0.0f, (-17.8f + anim.hoverY() * 0.5f) * PIXEL, 0.0f);
                    submitAllayRaw(ps, collector, synthetic, ageTicks);
                }
                default -> {
                    // Shift +5.5px along model +Z so wolf's head/collar center sits dead-center at X=0
                    float s = 0.48f;
                    ps.scale(s, s, s);
                    ps.translate(0.0f, -14.0f * PIXEL, 5.5f * PIXEL);
                    submitWolfRaw(ps, collector, packedLight, entry, synthetic, ageTicks);
                }
            }
        } finally {
            ps.popPose();
        }
    }

    private void submitFrontWolf(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        float s = 0.52f;
        // Elevated slightly above lowered forearms so collar, ears, snout & paws stay 100% clear even from above
        ps.translate(0.0f, (8.55f - 23.0f * s) * PIXEL, -6.20f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(8.0f));
        ps.mulPose(Axis.ZP.rotationDegrees(cradle.petSwayRollDeg() * 0.65f));
        ps.scale(s, s, s);
        submitWolfRaw(ps, collector, packedLight, entry, cradle, ageTicks);
    }

    private void submitWolfRaw(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        WolfRenderState state = new WolfRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isSitting = true;
        state.isAngry = false;
        state.wetShade = 1.0f;
        state.tailAngle = 1.18f + cradle.tailWagRad() * 0.45f;
        state.headRollAngle = (float) Math.toRadians(cradle.petSwayRollDeg()) * 1.15f;
        state.yRot = cradle.petHeadYawDeg() * 1.10f;
        state.xRot = cradle.petHeadPitchDeg();

        Identifier coat = PetBackAccessoryTextures.wolfTexture(entry.variantKey());
        collector.submitModel(
                wolfModel,
                state,
                ps,
                RenderTypes.entityCutout(coat),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
        int collarArgb = 0xFF000000 | (entry.accentColor() != 0 ? entry.accentColor() : 0xD93832);
        ps.pushPose();
        try {
            ps.translate(0.0f, 14.0f * PIXEL, 0.0f);
            ps.scale(1.003f, 1.003f, 1.003f);
            ps.translate(0.0f, -14.0f * PIXEL, 0.0f);
            collector.order(1).submitModel(
                    wolfModel,
                    state,
                    ps,
                    RenderTypes.entityCutout(PetBackAccessoryTextures.WOLF_COLLAR),
                    packedLight,
                    OverlayTexture.NO_OVERLAY,
                    collarArgb,
                    null,
                    0,
                    null);
        } finally {
            ps.popPose();
        }
    }

    private void submitFrontCat(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        float s = 0.58f;
        ps.translate(0.0f, (8.85f - 22.5f * s) * PIXEL, -6.00f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(12.0f));
        ps.mulPose(Axis.ZP.rotationDegrees(cradle.petSwayRollDeg() * 0.65f));
        ps.scale(s, s, s);
        submitCatRaw(ps, collector, packedLight, entry, cradle, ageTicks);
    }

    private void submitCatRaw(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        CatRenderState state = new CatRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isSitting = true;
        state.yRot = cradle.petHeadYawDeg() * 1.15f;
        state.xRot = cradle.petHeadPitchDeg();

        Identifier coat = PetBackAccessoryTextures.catTexture(entry.variantKey());
        collector.submitModel(
                catModel,
                state,
                ps,
                RenderTypes.entityCutout(coat),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
        int collarArgb = 0xFF000000 | (entry.accentColor() != 0 ? entry.accentColor() : 0xD93832);
        collector.order(1).submitModel(
                catCollarModel,
                state,
                ps,
                RenderTypes.entityCutout(PetBackAccessoryTextures.CAT_COLLAR),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                collarArgb,
                null,
                0,
                null);
    }

    private void submitFrontFox(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        float s = 0.56f;
        ps.translate(0.0f, (8.70f - 23.0f * s) * PIXEL, -6.00f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(10.0f));
        ps.mulPose(Axis.ZP.rotationDegrees(cradle.petSwayRollDeg() * 0.60f));
        ps.scale(s, s, s);
        submitFoxRaw(ps, collector, packedLight, entry, cradle, ageTicks);
    }

    private void submitFoxRaw(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        FoxRenderState state = new FoxRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isSitting = true;
        state.yRot = cradle.petHeadYawDeg() * 1.10f;
        state.xRot = cradle.petHeadPitchDeg();
        Identifier coat = PetBackAccessoryTextures.foxTexture(entry.variantKey());
        collector.submitModel(
                foxModel,
                state,
                ps,
                RenderTypes.entityCutout(coat),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitFrontParrot(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        float s = 0.74f;
        ps.translate(0.0f, (7.75f - 24.0f * s) * PIXEL, -6.45f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(14.0f));
        ps.mulPose(Axis.ZP.rotationDegrees(cradle.petSwayRollDeg() * 0.65f));
        ps.scale(s, s, s);
        submitParrotRaw(ps, collector, packedLight, entry, cradle, ageTicks);
    }

    private void submitParrotRaw(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            CradleArmsPose cradle,
            float ageTicks) {
        ParrotRenderState state = new ParrotRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.pose = ParrotModel.Pose.SITTING;
        state.yRot = cradle.petHeadYawDeg() * 1.25f;
        state.xRot = cradle.petHeadPitchDeg();
        Identifier tex = PetBackAccessoryTextures.parrotTexture(entry.variantKey());
        collector.submitModel(
                parrotModel,
                state,
                ps,
                RenderTypes.entityCutout(tex),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitFrontAllay(
            PoseStack ps,
            SubmitNodeCollector collector,
            BackEntry entry,
            CradleArmsPose cradle,
            PetMotionSample anim,
            float ageTicks) {
        // Hover cleanly ABOVE the cupped forearms (+2.4px up, +0.85px forward, +15% scale -> zero arm clipping)
        float s = 0.74f;
        ps.translate(0.0f, (6.50f + anim.hoverY() * 0.55f - 22.0f * s) * PIXEL, -6.70f * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(6.0f));
        ps.mulPose(Axis.ZP.rotationDegrees(cradle.petSwayRollDeg() * 0.75f));
        ps.scale(s, s, s);
        submitAllayRaw(ps, collector, cradle, ageTicks);
    }

    private void submitAllayRaw(
            PoseStack ps,
            SubmitNodeCollector collector,
            CradleArmsPose cradle,
            float ageTicks) {
        AllayRenderState state = new AllayRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.yRot = cradle.petHeadYawDeg() * 1.15f;
        state.xRot = cradle.petHeadPitchDeg();
        collector.submitModel(
                allayModel,
                state,
                ps,
                RenderTypes.entityTranslucent(PetBackAccessoryTextures.ALLAY),
                FULLBRIGHT,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitFrontAxolotl(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks,
            boolean reduceMotion) {
        AxolotlRenderState state = new AxolotlRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = ageTicks;
        state.isInWater = true;
        state.inWaterFactor = 1.0f;
        state.onGroundFactor = 0.0f;
        state.playingDeadFactor = 0.0f;
        state.movingFactor = reduceMotion ? 0.15f : 0.60f;
        state.yRot = 0.0f;
        state.xRot = 0.0f;

        float s = 0.36f;
        float swimX = Math.max(-0.25f, Math.min(0.25f, anim.swimX() * 0.22f));
        float swimY = Math.max(-0.28f, Math.min(0.28f, anim.swimY() * 0.35f));
        float swimZ = Math.max(-0.20f, Math.min(0.20f, anim.swimZ() * 0.20f));
        ps.translate((-0.45f + swimX) * PIXEL, (6.45f + swimY - 20.0f * s) * PIXEL, (-5.45f + swimZ) * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(-76.0f + (float) Math.toDegrees(anim.swimYawRad()) * 0.22f));
        ps.scale(s, s, s);

        Identifier tex = PetBackAccessoryTextures.axolotlTexture(entry.variantKey());
        collector.submitModel(
                axolotlModel,
                state,
                ps,
                RenderTypes.entityCutout(tex),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                0xFFFFFFFF,
                null,
                0,
                null);
    }

    private void submitFrontTropicalFish(
            PoseStack ps,
            SubmitNodeCollector collector,
            int packedLight,
            BackEntry entry,
            PetMotionSample anim,
            float ageTicks,
            boolean reduceMotion) {
        TropicalFishRenderState state = new TropicalFishRenderState();
        state.scale = 1.0f;
        state.ageScale = 1.0f;
        state.ageInTicks = reduceMotion ? 0.0f : ageTicks;
        state.isInWater = true;
        int baseArgb = 0xFF000000 | (entry.primaryColor() != 0 ? entry.primaryColor() : 0xF9801D);
        int patternArgb = 0xFF000000 | (entry.secondaryColor() != 0 ? entry.secondaryColor() : 0xFFFFFF);
        state.baseColor = baseArgb;
        state.patternColor = patternArgb;

        boolean large = PetBackAccessoryTextures.isLargeTropicalFish(entry.variantKey());
        float s = large ? 0.38f : 0.52f;
        float pivotY = large ? 19.0f : 22.0f;
        float swimX = Math.max(-0.28f, Math.min(0.28f, anim.swimX() * 0.24f));
        float swimY = Math.max(-0.25f, Math.min(0.25f, anim.swimY() * 0.30f));
        float swimZ = Math.max(-0.20f, Math.min(0.20f, anim.swimZ() * 0.20f));
        ps.translate((swimX) * PIXEL, (6.50f + swimY - pivotY * s) * PIXEL, (-5.45f + swimZ) * PIXEL);
        ps.mulPose(Axis.YP.rotationDegrees(-76.0f + (float) Math.toDegrees(anim.swimYawRad()) * 0.25f));
        ps.scale(s, s, s);

        Identifier baseTex = PetBackAccessoryTextures.tropicalFishBaseTexture(entry.variantKey());
        Identifier patternTex = PetBackAccessoryTextures.tropicalFishPatternTexture(entry.variantKey());
        if (large) {
            collector.submitModel(
                    fishLargeModel, state, ps, RenderTypes.entityCutout(baseTex), packedLight, OverlayTexture.NO_OVERLAY, baseArgb, null, 0, null);
            collector.order(1).submitModel(
                    fishLargePatternModel, state, ps, RenderTypes.entityCutout(patternTex), packedLight, OverlayTexture.NO_OVERLAY, patternArgb, null, 0, null);
        } else {
            collector.submitModel(
                    fishSmallModel, state, ps, RenderTypes.entityCutout(baseTex), packedLight, OverlayTexture.NO_OVERLAY, baseArgb, null, 0, null);
            collector.order(1).submitModel(
                    fishSmallPatternModel, state, ps, RenderTypes.entityCutout(patternTex), packedLight, OverlayTexture.NO_OVERLAY, patternArgb, null, 0, null);
        }
    }
}
