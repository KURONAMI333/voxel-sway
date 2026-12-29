package com.kuronami.voxelsway.client.banner;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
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
import net.minecraft.world.phys.AABB;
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
                || !isPureTranslation(poseStack.last().pose())) {
            vanillaDelegate.render(be, partialTick, poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        BlockState blockState = be.getBlockState();
        boolean isStanding = blockState.getBlock() instanceof BannerBlock;
        if (!isStanding && !blockState.hasProperty(WallBannerBlock.FACING)) {
            vanillaDelegate.render(be, partialTick, poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }

        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = shadowPass
                ? VoxBannerRegistry.getReadyBannerShadowMesh(be.getBlockPos())
                : VoxelSwayClientRuntime.getReadyBannerMesh(be.getBlockPos());
        if (mesh == null) {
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

        VertexConsumer clothVc = bufferSource.getBuffer(RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16));
        if (shadowPass) {
            VoxelMeshSubmitter.submitShadow(mesh, poseStack.last(), clothVc, packedLight, 0.0F, 0.0F, 0.0F);
        } else {
            boolean isNether = be.getLevel().dimension() == Level.NETHER;
            VoxelMeshSubmitter.submit(mesh, poseStack.last(), clothVc, packedLight, false, isNether, 0.0F, 0.0F, 0.0F);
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
