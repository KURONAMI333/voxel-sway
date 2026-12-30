package com.kuronami.voxelsway.client.banner;

import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.client.v1.CubicRenderer;
import com.kuronami.cubic.client.v1.RenderOptions;
import com.kuronami.cubic.client.v1.ShaderCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import org.joml.Matrix4f;

/**
 * Strictly read-only banner renderer: vanilla keeps the pole/bar transform, and the voxelized
 * cloth is submitted outside that transform.
 */
public final class VoxBannerRenderer implements BlockEntityRenderer<BannerBlockEntity> {
    private final BannerRenderer vanillaDelegate;
    private final ModelPart pole;
    private final ModelPart bar;

    public VoxBannerRenderer(BlockEntityRendererProvider.Context ctx) {
        this.vanillaDelegate = new BannerRenderer(ctx);
        ModelPart modelPart = ctx.bakeLayer(ModelLayers.BANNER);
        this.pole = modelPart.getChild("pole");
        this.bar = modelPart.getChild("bar");
    }

    @Override
    public void render(BannerBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        Minecraft mc = Minecraft.getInstance();
        if (!VoxelSwayConfigState.isBannersActive()
                || be.getLevel() == null
                || be.getLevel() != mc.level
                || !isRigidWorldPose(poseStack.last().pose())) {
            vanillaDelegate.render(be, partialTick, poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        BlockState blockState = be.getBlockState();
        boolean isStanding = blockState.getBlock() instanceof BannerBlock;
        if (!isStanding && !blockState.hasProperty(WallBannerBlock.FACING)) {
            vanillaDelegate.render(be, partialTick, poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        boolean shadowPass = ShaderCompat.isShadowPass();
        VoxelFrame frame = shadowPass
                ? VoxelSwayClientRuntime.getReadyBannerShadowFrame(be.getBlockPos())
                : VoxelSwayClientRuntime.getReadyBannerFrame(be.getBlockPos());
        if (frame == null || frame.isEmpty()) {
            VoxelSwayClientRuntime.registerSeenBanner(be.getBlockPos());
            vanillaDelegate.render(be, partialTick, poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        poseStack.pushPose();
        if (isStanding) {
            poseStack.translate(0.5F, 0.5F, 0.5F);
            float rot = -RotationSegment.convertToDegrees(blockState.getValue(BannerBlock.ROTATION));
            poseStack.mulPose(Axis.YP.rotationDegrees(rot));
            this.pole.visible = true;
        } else {
            poseStack.translate(0.5F, -0.16666667F, 0.5F);
            float rot = -blockState.getValue(WallBannerBlock.FACING).toYRot();
            poseStack.mulPose(Axis.YP.rotationDegrees(rot));
            poseStack.translate(0.0F, -0.3125F, -0.4375F);
            this.pole.visible = false;
        }
        poseStack.pushPose();
        poseStack.scale(0.6666667F, -0.6666667F, -0.6666667F);
        VertexConsumer poleVc = ModelBakery.BANNER_BASE.buffer(bufferSource, RenderType::entitySolid);
        this.pole.render(poseStack, poleVc, packedLight, packedOverlay);
        this.bar.render(poseStack, poleVc, packedLight, packedOverlay);
        poseStack.popPose();
        poseStack.popPose();

        RenderOptions opts = VoxelSwayClientRuntime.renderOptions(be.getLevel().dimension() == Level.NETHER);
        if (shadowPass) {
            CubicRenderer.drawShadowWithPose(frame, poseStack, bufferSource, opts);
        } else {
            CubicRenderer.drawWithPose(frame, poseStack, packedLight, bufferSource, opts);
        }
    }

    /**
     * In MC 1.20.1 world-space block entity rendering carries camera rotation in the upper 3x3;
     * verify unit-scale orthonormality (rejects GUI item scaling/shearing while accepting camera rotation).
     */
    private static boolean isRigidWorldPose(Matrix4f m) {
        if (m.determinant() <= 0.5f) {
            return false;
        }
        float c0 = m.m00() * m.m00() + m.m01() * m.m01() + m.m02() * m.m02();
        float c1 = m.m10() * m.m10() + m.m11() * m.m11() + m.m12() * m.m12();
        float c2 = m.m20() * m.m20() + m.m21() * m.m21() + m.m22() * m.m22();
        if (Math.abs(c0 - 1.0f) > 1e-2f || Math.abs(c1 - 1.0f) > 1e-2f || Math.abs(c2 - 1.0f) > 1e-2f) {
            return false;
        }
        float d01 = m.m00() * m.m10() + m.m01() * m.m11() + m.m02() * m.m12();
        float d12 = m.m10() * m.m20() + m.m11() * m.m21() + m.m12() * m.m22();
        float d02 = m.m00() * m.m20() + m.m01() * m.m21() + m.m02() * m.m22();
        return Math.abs(d01) <= 1e-2f && Math.abs(d12) <= 1e-2f && Math.abs(d02) <= 1e-2f;
    }
}
