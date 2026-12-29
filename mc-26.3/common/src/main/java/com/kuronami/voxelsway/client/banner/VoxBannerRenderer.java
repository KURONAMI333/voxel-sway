package com.kuronami.voxelsway.client.banner;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.banner.BannerModel;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.state.BannerRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.util.Unit;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/**
 * Strictly read-only banner renderer (MC 26.3 Extract+Submit): vanilla keeps the pole/bar
 * transform, and the voxelized cloth is submitted outside that transform.
 */
public final class VoxBannerRenderer implements BlockEntityRenderer<BannerBlockEntity, BannerRenderState> {
    private final BannerRenderer vanillaDelegate;
    private final SpriteGetter sprites;
    private final BannerModel standingModel;
    private final BannerModel wallModel;

    public VoxBannerRenderer(BlockEntityRendererProvider.Context ctx) {
        this.vanillaDelegate = new BannerRenderer(ctx);
        this.sprites = ctx.sprites();
        this.standingModel = new BannerModel(ctx.bakeLayer(ModelLayers.STANDING_BANNER));
        this.wallModel = new BannerModel(ctx.bakeLayer(ModelLayers.WALL_BANNER));
    }

    @Override
    public BannerRenderState createRenderState() {
        return this.vanillaDelegate.createRenderState();
    }

    @Override
    public void extractRenderState(BannerBlockEntity be, BannerRenderState state, float partialTick,
                                   Vec3 cameraPos, @Nullable ModelFeatureRenderer.CrumblingOverlay breakProgress) {
        this.vanillaDelegate.extractRenderState(be, state, partialTick, cameraPos, breakProgress);
    }

    @Override
    public void submit(BannerRenderState state, PoseStack poseStack, SubmitNodeCollector collector,
                       CameraRenderState camera) {
        Minecraft mc = Minecraft.getInstance();
        if (!VoxelSwayConfigState.isBannersActive()
                || mc == null
                || mc.level == null
                || state.blockPos == null
                || !(mc.level.getBlockEntity(state.blockPos) instanceof BannerBlockEntity)
                || !isPureTranslation(poseStack.last().pose())) {
            this.vanillaDelegate.submit(state, poseStack, collector, camera);
            return;
        }

        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = shadowPass
                ? VoxBannerRegistry.getReadyBannerShadowMesh(state.blockPos)
                : VoxelSwayClientRuntime.getReadyBannerMesh(state.blockPos);
        if (mesh == null) {
            VoxelSwayClientRuntime.registerSeenBanner(state.blockPos);
            this.vanillaDelegate.submit(state, poseStack, collector, camera);
            return;
        }

        poseStack.pushPose();
        poseStack.mulPose(state.transformation);
        BannerModel model = state.attachmentType == BannerBlock.AttachmentType.GROUND
                ? this.standingModel
                : this.wallModel;
        collector.submitModel(model, Unit.INSTANCE, poseStack, state.lightCoords,
                OverlayTexture.NO_OVERLAY, -1, Sheets.BANNER_BASE, this.sprites, 0);
        if (state.breakProgress != null) {
            collector.order(1).submitCrumblingOverlay(model, Unit.INSTANCE, poseStack,
                    Sheets.BANNER_BASE.renderType(model.renderType()), state.lightCoords,
                    OverlayTexture.NO_OVERLAY, -1, state.breakProgress);
        }
        poseStack.popPose();

        if (shadowPass) {
            VoxelMeshSubmitter.submitShadow(mesh, poseStack, collector, state.lightCoords, 0.0F, 0.0F, 0.0F);
        } else {
            boolean isNether = mc.level.dimension() == Level.NETHER;
            VoxelMeshSubmitter.submit(mesh, poseStack, collector, state.lightCoords, false, isNether,
                    0.0F, 0.0F, 0.0F);
        }
    }

    // NeoForge IBlockEntityRendererExtension hook; intentionally omits @Override in common.
    public AABB getRenderBoundingBox(BannerBlockEntity be) {
        return new AABB(be.getBlockPos()).inflate(2.0);
    }

    private static boolean isPureTranslation(Matrix4f m) {
        float err = Math.abs(m.m00() - 1.0f)
                + Math.abs(m.m11() - 1.0f)
                + Math.abs(m.m22() - 1.0f)
                + Math.abs(m.m01()) + Math.abs(m.m02())
                + Math.abs(m.m10()) + Math.abs(m.m12())
                + Math.abs(m.m20()) + Math.abs(m.m21());
        return err < 1e-3f;
    }
}
