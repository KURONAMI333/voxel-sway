package com.kuronami.voxelsway.client.mixin;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.leash.VoxLeashSupport;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.LeashFeatureRenderer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces vanilla leash ribbon rendering with the world-aligned voxel rope simulated by
 * {@link VoxLeashSupport} (MC 26.3).
 */
@Mixin(LeashFeatureRenderer.class)
public abstract class LeashFeatureRendererMixin
        extends RenderTypeFeatureRenderer<LeashFeatureRenderer.Submit> {

    @Inject(method = "prepare(Lnet/minecraft/client/renderer/feature/LeashFeatureRenderer$Submit;)V",
            at = @At("HEAD"), cancellable = true)
    private void voxelsway$renderLeash(LeashFeatureRenderer.Submit submit, CallbackInfo ci) {
        if (submit == null || submit.pose().determinant() <= 0.0f) {
            return;
        }
        if (!VoxelSwayConfigState.isLeashesActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        EntityRenderState.LeashState leashState = submit.leashState();
        if (leashState == null) {
            return;
        }
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = VoxLeashSupport.getReadyMeshForState(
                leashState.start, leashState.end, shadowPass);
        if (mesh == null || mesh.quadCount() <= 0) {
            return;
        }

        Matrix4f poseMat = submit.pose();
        float offX = poseMat.m30() + (float) leashState.offset.x;
        float offY = poseMat.m31() + (float) leashState.offset.y;
        float offZ = poseMat.m32() + (float) leashState.offset.z;

        PoseStack identity = new PoseStack();
        VertexConsumer vc = this.getVertexBuilder(RenderTypes.entitySolid(VoxelMeshSubmitter.WHITE_16X16));
        if (shadowPass) {
            VoxelMeshSubmitter.emitShadowToConsumer(mesh, identity.last(), vc,
                    LightCoordsUtil.FULL_BRIGHT, offX, offY, offZ);
        } else {
            int packedLight = LightCoordsUtil.pack(leashState.startBlockLight, leashState.startSkyLight);
            boolean isNether = mc.level.dimension() == Level.NETHER;
            VoxelMeshSubmitter.emitToConsumer(mesh, identity.last(), vc, packedLight, false, isNether,
                    offX, offY, offZ);
        }
        ci.cancel();
    }
}
