package com.kuronami.voxelsway.client.mixin;

import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.client.v1.CubicRenderer;
import com.kuronami.cubic.client.v1.RenderOptions;
import com.kuronami.cubic.client.v1.ShaderCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.leash.VoxLeashSupport;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla leash ribbon rendering with the world-aligned voxel rope simulated by
 * {@link VoxLeashSupport}.
 */
@Mixin(MobRenderer.class)
public abstract class MobRendererMixin<T extends Mob, M extends EntityModel<T>> {

    @Inject(method = "renderLeash(Lnet/minecraft/world/entity/Mob;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void voxelsway$renderLeash(
            T entity, float partialTick, PoseStack poseStack, MultiBufferSource bufferSource,
            E holder, CallbackInfo ci) {
        if (poseStack.last().pose().determinant() <= 0.0f) {
            return;
        }
        if (!VoxelSwayConfigState.isLeashesActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || entity.level() != mc.level) {
            return;
        }
        VoxelFrame frame = VoxLeashSupport.getReadyFrame(holder, entity);
        if (frame == null || frame.isEmpty()) {
            return;
        }

        double d0 = (double) (Mth.lerp(partialTick, entity.yBodyRotO, entity.yBodyRot) * (float) (Math.PI / 180.0)) + (Math.PI / 2);
        Vec3 offset = entity.getLeashOffset(partialTick);
        double d1 = Math.cos(d0) * offset.z + Math.sin(d0) * offset.x;
        double d2 = Math.sin(d0) * offset.z - Math.cos(d0) * offset.x;

        boolean shadowPass = ShaderCompat.isShadowPass();
        RenderOptions opts = VoxelSwayClientRuntime.renderOptions(entity.level().dimension() == Level.NETHER);

        poseStack.pushPose();
        try {
            poseStack.translate(d1, offset.y, d2);
            if (shadowPass) {
                CubicRenderer.drawShadowWithPose(frame, poseStack, bufferSource, opts);
            } else {
                BlockPos lightPos = BlockPos.containing(entity.getEyePosition(partialTick));
                int packedLight = entity.level().hasChunkAt(lightPos)
                        ? LevelRenderer.getLightColor(entity.level(), lightPos)
                        : LightTexture.FULL_BRIGHT;
                CubicRenderer.drawWithPose(frame, poseStack, packedLight, bufferSource, opts);
            }
        } finally {
            poseStack.popPose();
        }
        ci.cancel();
    }
}
