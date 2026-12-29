package com.kuronami.voxelsway.client.fishing;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.FishingHookRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Fishing bobber renderer replacing the vanilla renderer through the loader renderer registry.
 * In third person (and for other players) the vanilla line strip is swapped for the voxel rope
 * mesh simulated by {@link VoxFishingService}; first person keeps the vanilla render path.
 */
public final class VoxFishingHookRenderer extends FishingHookRenderer {

    private static final ResourceLocation TEXTURE_LOCATION =
            new ResourceLocation("textures/entity/fishing_hook.png");
    private static final RenderType RENDER_TYPE = RenderType.entityCutout(TEXTURE_LOCATION);

    public VoxFishingHookRenderer(EntityRendererProvider.Context ctx) {
        super(ctx);
    }

    @Override
    public void render(FishingHook hook, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight) {
        Minecraft mc = Minecraft.getInstance();
        Player player = hook.getPlayerOwner();
        if (player == null) {
            return;
        }
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = VoxelSwayConfigState.isThirdPersonFishingLineActive()
                && !VoxFishingService.isFirstPersonOwn(mc, player)
                ? VoxFishingService.getReadyMesh(hook.getId(), shadowPass)
                : null;
        if (mesh == null || mesh.quadCount() <= 0) {
            super.render(hook, entityYaw, partialTick, poseStack, bufferSource, packedLight);
            return;
        }
        // Bobber sprite (vanilla 1.20.1 geometry).
        poseStack.pushPose();
        poseStack.pushPose();
        poseStack.scale(0.5F, 0.5F, 0.5F);
        poseStack.mulPose(this.entityRenderDispatcher.cameraOrientation());
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
        PoseStack.Pose pose = poseStack.last();
        Matrix4f poseMatrix = pose.pose();
        Matrix3f normalMatrix = pose.normal();
        VertexConsumer vc = bufferSource.getBuffer(RENDER_TYPE);
        vertex(vc, poseMatrix, normalMatrix, packedLight, 0.0F, 0, 0, 1);
        vertex(vc, poseMatrix, normalMatrix, packedLight, 1.0F, 0, 1, 1);
        vertex(vc, poseMatrix, normalMatrix, packedLight, 1.0F, 1, 1, 0);
        vertex(vc, poseMatrix, normalMatrix, packedLight, 0.0F, 1, 0, 0);
        poseStack.popPose();
        poseStack.popPose();

        // Voxel line anchored at the interpolated bobber position (identity pose).
        Vec3 anchor = hook.getPosition(partialTick).add(0.0, 0.25, 0.0);
        PoseStack identity = new PoseStack();
        if (shadowPass) {
            VoxelSwayClientRuntime.submitAnchoredShadow(mesh, identity.last(), bufferSource, packedLight,
                    anchor.x, anchor.y, anchor.z);
        } else {
            boolean isNether = hook.level().dimension() == Level.NETHER;
            VoxelSwayClientRuntime.submitAnchoredMesh(mesh, identity.last(), bufferSource, packedLight, isNether,
                    anchor.x, anchor.y, anchor.z);
        }
    }

    private static void vertex(VertexConsumer vc, Matrix4f poseMatrix, Matrix3f normalMatrix,
                               int light, float x, int y, int u, int v) {
        vc.vertex(poseMatrix, x - 0.5F, (float) y - 0.5F, 0.0F)
                .color(255, 255, 255, 255)
                .uv((float) u, (float) v)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(light)
                .normal(normalMatrix, 0.0F, 1.0F, 0.0F)
                .endVertex();
    }
}
