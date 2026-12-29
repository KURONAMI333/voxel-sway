package com.kuronami.voxelsway.client.mixin;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.banner.VoxCaptainBannerService;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.banner.BannerModel;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Unit;
import net.minecraft.world.level.Level;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla head-worn banner cloth rendering with the world-aligned voxel cloth from
 * {@link VoxCaptainBannerService}, keeping the vanilla wooden pole and bar on the entity head
 * (MC 26.3).
 */
@Mixin(CustomHeadLayer.class)
public abstract class CustomHeadLayerMixin<S extends LivingEntityRenderState, M extends EntityModel<S> & HeadedModel>
        extends RenderLayer<S, M> {

    @Shadow
    @Final
    private CustomHeadLayer.Transforms transforms;

    @Unique
    private BannerModel voxelsway$poleBarModel;

    private CustomHeadLayerMixin(RenderLayerParent<S, M> parent) {
        super(parent);
    }

    @Inject(method = "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;FF)V",
            at = @At("HEAD"), cancellable = true)
    private void voxelsway$renderHeadBanner(
            PoseStack poseStack, SubmitNodeCollector collector, int packedLight, S entityState,
            float yRot, float xRot, CallbackInfo ci) {
        if (!VoxelSwayConfigState.isCaptainHeadBannersActive()) {
            return;
        }
        if (entityState == null || entityState.headItem.isEmpty() || entityState.wornHeadType != null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        if (poseStack.last().pose().determinant() <= 0.0f) {
            return;
        }
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = VoxCaptainBannerService.getReadyMeshAt(
                entityState.x, entityState.y, entityState.z, shadowPass);
        if (mesh == null || mesh.quadCount() <= 0) {
            return;
        }

        if (voxelsway$poleBarModel == null) {
            voxelsway$poleBarModel = new BannerModel(mc.getEntityModels().bakeLayer(ModelLayers.STANDING_BANNER));
        }

        poseStack.pushPose();
        poseStack.scale(this.transforms.horizontalScale(), this.transforms.verticalScale(),
                this.transforms.horizontalScale());
        M parentModel = this.getParentModel();
        parentModel.root().translateAndRotate(poseStack);
        parentModel.translateToHead(poseStack);
        CustomHeadLayer.translateToHead(poseStack, this.transforms);

        // Apply vanilla template_banner.json "head" display transform.
        poseStack.translate(0.0F, 1.0F, 0.4375F);
        poseStack.rotateDegrees(Axis.YP, 180.0F);
        poseStack.scale(1.5F, 1.5F, 1.5F);
        poseStack.scale(0.6666667F, -0.6666667F, -0.6666667F);

        collector.submitModel(voxelsway$poleBarModel, Unit.INSTANCE, poseStack, packedLight,
                OverlayTexture.NO_OVERLAY, entityState.outlineColor,
                Sheets.BANNER_BASE, mc.getAtlasManager(), 0);

        // Locate the top bar center in camera-relative world space, then draw the cloth world-axis-aligned.
        Vector3f barPos = poseStack.last().pose().transformPosition(new Vector3f(0.0F, -1.9375F, 0.0F));
        poseStack.popPose();

        PoseStack worldPose = new PoseStack();
        worldPose.translate(barPos.x, barPos.y, barPos.z);
        if (shadowPass) {
            VoxelMeshSubmitter.submitShadow(mesh, worldPose, collector,
                    LightCoordsUtil.FULL_BRIGHT, 0.0F, 0.0F, 0.0F);
        } else {
            boolean isNether = mc.level.dimension() == Level.NETHER;
            VoxelMeshSubmitter.submit(mesh, worldPose, collector, packedLight, false, isNether,
                    0.0F, 0.0F, 0.0F);
        }
        ci.cancel();
    }
}
