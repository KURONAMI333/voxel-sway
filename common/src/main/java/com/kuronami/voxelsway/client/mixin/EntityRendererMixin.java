package com.kuronami.voxelsway.client.mixin;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.leash.VoxLeashSupport;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla leash ribbon rendering with the world-aligned voxel rope simulated by
 * {@link VoxLeashSupport}.
 */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin<T extends Entity> {

    @Inject(method = "renderLeash(Lnet/minecraft/world/entity/Entity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void voxelsway$renderLeash(
            T entity, float partialTick, PoseStack poseStack, MultiBufferSource bufferSource,
            E holder, CallbackInfo ci) {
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

        BlockPos lightPos = BlockPos.containing(entity.getEyePosition(partialTick));
        int packedLight = entity.level().hasChunkAt(lightPos)
                ? LevelRenderer.getLightColor(entity.level(), lightPos)
                : LightTexture.FULL_BRIGHT;

        PoseStack identity = new PoseStack();
        if (shadowPass) {
            VoxelSwayClientRuntime.submitWorldShadow(mesh, identity.last(), bufferSource, packedLight);
        } else {
            boolean isNether = entity.level().dimension() == Level.NETHER;
            VoxelSwayClientRuntime.submitWorldMesh(mesh, identity.last(), bufferSource, packedLight, isNether);
        }
        ci.cancel();
    }
}
