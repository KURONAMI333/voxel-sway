package com.kuronami.voxelsway.client.mixin;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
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
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = VoxLeashSupport.getReadyMesh(holder, entity, shadowPass);
        if (mesh == null || mesh.quadCount() <= 0) {
            return;
        }

        double d0 = (double) (Mth.lerp(partialTick, entity.yBodyRotO, entity.yBodyRot) * (float) (Math.PI / 180.0)) + (Math.PI / 2);
        Vec3 offset = entity.getLeashOffset(partialTick);
        double d1 = Math.cos(d0) * offset.z + Math.sin(d0) * offset.x;
        double d2 = Math.sin(d0) * offset.z - Math.cos(d0) * offset.x;
        double anchorX = Mth.lerp(partialTick, entity.xo, entity.getX()) + d1;
        double anchorY = Mth.lerp(partialTick, entity.yo, entity.getY()) + offset.y;
        double anchorZ = Mth.lerp(partialTick, entity.zo, entity.getZ()) + d2;

        BlockPos lightPos = BlockPos.containing(entity.getEyePosition(partialTick));
        int packedLight = entity.level().hasChunkAt(lightPos)
                ? LevelRenderer.getLightColor(entity.level(), lightPos)
                : LightTexture.FULL_BRIGHT;

        PoseStack identity = new PoseStack();
        if (shadowPass) {
            VoxelSwayClientRuntime.submitAnchoredShadow(mesh, identity.last(), bufferSource, packedLight,
                    anchorX, anchorY, anchorZ);
        } else {
            boolean isNether = entity.level().dimension() == Level.NETHER;
            VoxelSwayClientRuntime.submitAnchoredMesh(mesh, identity.last(), bufferSource, packedLight, isNether,
                    anchorX, anchorY, anchorZ);
        }
        ci.cancel();
    }
}
