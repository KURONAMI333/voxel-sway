package com.kuronami.voxelsway.client.mixin;

import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.client.v1.CubicRenderer;
import com.kuronami.cubic.client.v1.RenderOptions;
import com.kuronami.cubic.client.v1.ShaderCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.cape.VoxCapeService;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla player cape rendering with the world-aligned voxel cloth from
 * {@link VoxCapeService}, anchored to the player's interpolated shoulder position (MC 26.3).
 */
@Mixin(CapeLayer.class)
public abstract class CapeLayerMixin {

    @Inject(method = "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/renderer/entity/state/AvatarRenderState;FF)V",
            at = @At("HEAD"), cancellable = true)
    private void voxelsway$renderCape(
            PoseStack poseStack, SubmitNodeCollector collector, int packedLight,
            AvatarRenderState state, float yRot, float xRot, CallbackInfo ci) {
        if (!VoxelSwayConfigState.isPlayerCapesActive()) {
            return;
        }
        if (state == null || state.isInvisible || !state.showCape
                || state.skin == null || state.skin.cape() == null
                || (state.pose != Pose.STANDING && state.pose != Pose.CROUCHING)
                || state.isPassenger
                || Math.abs(state.scale - 1.0f) > 1e-3f
                || state.chestEquipment.is(Items.ELYTRA)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        if (poseStack.last().pose().determinant() <= 0.0f) {
            return;
        }
        boolean shadowPass = ShaderCompat.isShadowPass();
        VoxelFrame frame = VoxCapeService.getReadyCapeFrame(state.id);
        if (frame == null || frame.isEmpty()) {
            return;
        }

        Vec3 camPos = mc.gameRenderer.mainCamera().position();
        float offX = (float) (state.x - camPos.x);
        float offY = (float) (state.y + 1.42 * state.scale - camPos.y);
        float offZ = (float) (state.z - camPos.z);

        PoseStack identity = new PoseStack();
        boolean isNether = mc.level.dimension() == Level.NETHER;
        RenderOptions opts = VoxelSwayClientRuntime.renderOptions(isNether, offX, offY, offZ);
        if (shadowPass) {
            CubicRenderer.drawShadowWithPose(frame, identity, collector, opts);
        } else {
            CubicRenderer.drawWithPose(frame, identity, packedLight, collector, opts);
        }
        ci.cancel();
    }
}
