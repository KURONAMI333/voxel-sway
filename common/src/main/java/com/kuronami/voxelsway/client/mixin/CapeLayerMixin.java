package com.kuronami.voxelsway.client.mixin;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.cape.VoxCapeService;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla player cape rendering with the world-aligned voxel cloth from
 * {@link VoxCapeService}, anchored to the player's interpolated shoulder position.
 */
@Mixin(CapeLayer.class)
public abstract class CapeLayerMixin {

    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V",
            at = @At("HEAD"), cancellable = true)
    private void voxelsway$renderCape(
            PoseStack poseStack, MultiBufferSource bufferSource, int packedLight,
            AbstractClientPlayer player, float limbSwing, float limbSwingAmount,
            float partialTick, float ageInTicks, float netHeadYaw, float headPitch,
            CallbackInfo ci) {
        if (!VoxelSwayConfigState.isPlayerCapesActive()) {
            return;
        }
        if (player.isInvisible() || !player.isModelPartShown(PlayerModelPart.CAPE)) {
            return;
        }
        PlayerSkin skin = player.getSkin();
        if (skin == null || skin.capeTexture() == null) {
            return;
        }
        if (player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || player.level() != mc.level) {
            return;
        }
        if (poseStack.last().pose().determinant() <= 0.0f) {
            return;
        }
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = VoxCapeService.getReadyCapeMesh(player.getUUID(), shadowPass);
        if (mesh == null || mesh.quadCount() <= 0) {
            return;
        }

        Vec3 playerPos = player.getPosition(partialTick);
        Vec3 camPos = mc.gameRenderer.getMainCamera().getPosition();
        float scale = player.getScale();
        float offX = (float) (playerPos.x - camPos.x);
        float offY = (float) (playerPos.y + 1.42 * scale - camPos.y);
        float offZ = (float) (playerPos.z - camPos.z);

        PoseStack identity = new PoseStack();
        VertexConsumer vc = bufferSource.getBuffer(RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16));
        if (shadowPass) {
            VoxelMeshSubmitter.submitShadow(mesh, identity.last(), vc, LightTexture.FULL_BRIGHT,
                    offX, offY, offZ);
        } else {
            boolean isNether = player.level().dimension() == Level.NETHER;
            VoxelMeshSubmitter.submit(mesh, identity.last(), vc, packedLight, false, isNether,
                    offX, offY, offZ);
        }
        ci.cancel();
    }
}
