package com.kuronami.voxelsway.client.mixin;

import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.client.v1.CubicRenderer;
import com.kuronami.cubic.client.v1.ShaderCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.banner.VoxCaptainBannerService;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.ZombieVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.BannerItem;
import net.minecraft.world.item.ItemStack;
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
 * {@link VoxCaptainBannerService}, keeping the vanilla wooden pole and bar on the entity head.
 */
@Mixin(CustomHeadLayer.class)
public abstract class CustomHeadLayerMixin<T extends LivingEntity, M extends EntityModel<T> & HeadedModel>
        extends RenderLayer<T, M> {

    @Shadow
    @Final
    private float scaleX;

    @Shadow
    @Final
    private float scaleY;

    @Shadow
    @Final
    private float scaleZ;

    @Unique
    private ModelPart voxelsway$pole;

    @Unique
    private ModelPart voxelsway$bar;

    private CustomHeadLayerMixin(RenderLayerParent<T, M> parent) {
        super(parent);
    }

    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/LivingEntity;FFFFFF)V",
            at = @At("HEAD"), cancellable = true)
    private void voxelsway$renderHeadBanner(
            PoseStack poseStack, MultiBufferSource bufferSource, int packedLight, T entity,
            float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks,
            float netHeadYaw, float headPitch, CallbackInfo ci) {
        // In MC 1.20.1, shader shadow passes use light-space view matrices rather than the main
        // camera pose; match CapeLayerMixin by falling back to vanilla head-banner shadow geometry.
        if (!VoxelSwayConfigState.isCaptainHeadBannersActive() || ShaderCompat.isShadowPass()) {
            return;
        }
        ItemStack stack = entity.getItemBySlot(EquipmentSlot.HEAD);
        if (stack.isEmpty() || !(stack.getItem() instanceof BannerItem)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || entity.level() != mc.level) {
            return;
        }
        if (poseStack.last().pose().determinant() <= 0.0f) {
            return;
        }
        VoxelFrame frame = VoxCaptainBannerService.getReadyFrame(entity.getId());
        if (frame == null || frame.isEmpty()) {
            return;
        }
        PoseStack camAligned = VoxelSwayClientRuntime.createCameraAlignedPoseStack();
        if (camAligned == null) {
            return;
        }

        if (voxelsway$pole == null || voxelsway$bar == null) {
            ModelPart root = mc.getEntityModels().bakeLayer(ModelLayers.BANNER);
            voxelsway$pole = root.getChild("pole");
            voxelsway$bar = root.getChild("bar");
        }

        poseStack.pushPose();
        poseStack.scale(this.scaleX, this.scaleY, this.scaleZ);
        boolean isVillager = entity instanceof Villager || entity instanceof ZombieVillager;
        if (entity.isBaby() && !(entity instanceof Villager)) {
            poseStack.translate(0.0F, 0.03125F, 0.0F);
            poseStack.scale(0.7F, 0.7F, 0.7F);
            poseStack.translate(0.0F, 1.0F, 0.0F);
        }
        this.getParentModel().getHead().translateAndRotate(poseStack);
        CustomHeadLayer.translateToHead(poseStack, isVillager);

        // Apply vanilla template_banner.json "head" display transform.
        poseStack.translate(0.0F, 1.0F, 0.4375F);
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
        poseStack.scale(1.5F, 1.5F, 1.5F);
        poseStack.scale(0.6666667F, -0.6666667F, -0.6666667F);

        voxelsway$pole.visible = true;
        VertexConsumer poleVc = ModelBakery.BANNER_BASE.buffer(bufferSource, RenderType::entitySolid);
        voxelsway$pole.render(poseStack, poleVc, packedLight, OverlayTexture.NO_OVERLAY);
        voxelsway$bar.render(poseStack, poleVc, packedLight, OverlayTexture.NO_OVERLAY);

        // barPos is already in camera-rotated view space; preserve camera rotation for world-axis cloth.
        Vector3f barPos = poseStack.last().pose().transformPosition(new Vector3f(0.0F, -1.9375F, 0.0F));
        poseStack.popPose();

        camAligned.last().pose().m30(barPos.x).m31(barPos.y).m32(barPos.z);
        boolean isNether = entity.level().dimension() == Level.NETHER;
        CubicRenderer.drawWithPose(
                frame, camAligned, packedLight, bufferSource, VoxelSwayClientRuntime.renderOptions(isNether));
        ci.cancel();
    }
}
