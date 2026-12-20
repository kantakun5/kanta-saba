package dev.fugu.voxycompat.mixin;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuSampler;
import me.cortex.voxy.client.VoxyClient;
import me.cortex.voxy.client.core.IVoxyRenderSystemHolder;
import me.cortex.voxy.client.core.VoxyRenderSystem;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.util.IrisUtil;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class MixinSodium094DefaultChunkRenderer extends ShaderChunkRenderer {
    public MixinSodium094DefaultChunkRenderer(ChunkVertexType vertexType) {
        super(vertexType);
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void fugu$cancelThingie(ChunkRenderMatrices matrices, ChunkRenderListIterable renderLists,
            TerrainRenderPass renderPass, CameraTransform camera, FogParameters parameters,
            boolean indexedRenderingEnabled, GpuSampler terrainSampler, GpuBufferSlice uniformData,
            GpuBuffer sectionTimeInfo, CallbackInfo ci) {
        if (VoxyClient.disableSodiumChunkRender()) {
            this.begin(renderPass);
            this.fugu$doVoxyRender(matrices, renderPass, camera, parameters);
            this.end();
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/ShaderChunkRenderer;end()V",
            shift = At.Shift.BEFORE))
    private void fugu$injectRender(ChunkRenderMatrices matrices, ChunkRenderListIterable renderLists,
            TerrainRenderPass renderPass, CameraTransform camera, FogParameters parameters,
            boolean indexedRenderingEnabled, GpuSampler terrainSampler, GpuBufferSlice uniformData,
            GpuBuffer sectionTimeInfo, CallbackInfo ci) {
        this.fugu$doVoxyRender(matrices, renderPass, camera, parameters);
    }

    @Unique
    private void fugu$doVoxyRender(ChunkRenderMatrices matrices, TerrainRenderPass renderPass,
            CameraTransform camera, FogParameters fogParameters) {
        if (renderPass == DefaultTerrainRenderPasses.CUTOUT) {
            VoxyRenderSystem renderer = IVoxyRenderSystemHolder.getNullable();
            if (renderer != null) {
                Viewport<?> viewport;
                RenderTarget target = renderPass.getTarget();
                if (IrisUtil.USED_IRIS_VIEWPORT) {
                    viewport = renderer.getViewport();
                    IrisUtil.USED_IRIS_VIEWPORT = false;
                } else {
                    viewport = renderer.setupViewport(
                            matrices.projection(),
                            matrices.modelView(),
                            fogParameters,
                            target.width,
                            target.height,
                            camera.x,
                            camera.y,
                            camera.z);
                }
                renderer.renderOpaque(
                        viewport,
                        ((GlTextureView) target.getDepthTextureView()).glId(),
                        ((GlTextureView) target.getColorTextureView()).glId());
            }
        }
    }
}
