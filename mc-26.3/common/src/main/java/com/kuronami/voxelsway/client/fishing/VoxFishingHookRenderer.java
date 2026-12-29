package com.kuronami.voxelsway.client.fishing;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.FishingHookRenderer;
import net.minecraft.client.renderer.entity.state.FishingHookRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Fishing bobber renderer replacing the vanilla renderer through the loader renderer registry
 * (MC 26.3 Extract+Submit). In third person (and for other players) the vanilla line strip is
 * swapped for the voxel rope mesh simulated by {@link VoxFishingService}; first person keeps the
 * vanilla render path.
 */
public final class VoxFishingHookRenderer extends FishingHookRenderer {

    private static final Identifier TEXTURE_LOCATION =
            Identifier.withDefaultNamespace("textures/entity/fishing_hook.png");
    private static final RenderType RENDER_TYPE = RenderTypes.entityCutout(TEXTURE_LOCATION);

    public static final class VoxFishingHookRenderState extends FishingHookRenderState {
        boolean hasOwner;
        int hookId;
        boolean firstPersonOwn;
        boolean isNether;
        Vec3 bobberAnchor = Vec3.ZERO;
    }

    public VoxFishingHookRenderer(EntityRendererProvider.Context ctx) {
        super(ctx);
    }

    @Override
    public FishingHookRenderState createRenderState() {
        return new VoxFishingHookRenderState();
    }

    @Override
    public void extractRenderState(FishingHook hook, FishingHookRenderState state, float partialTick) {
        super.extractRenderState(hook, state, partialTick);
        if (state instanceof VoxFishingHookRenderState voxState) {
            Player owner = hook.getPlayerOwner();
            voxState.hasOwner = owner != null;
            voxState.hookId = hook.getId();
            voxState.firstPersonOwn = owner != null
                    && VoxFishingService.isFirstPersonOwn(Minecraft.getInstance(), owner);
            voxState.bobberAnchor = hook.getPosition(partialTick).add(0.0, 0.25, 0.0);
            voxState.isNether = hook.level().dimension() == Level.NETHER;
        }
    }

    @Override
    public void submit(FishingHookRenderState state, PoseStack poseStack, SubmitNodeCollector collector,
                       CameraRenderState camera) {
        if (!(state instanceof VoxFishingHookRenderState voxState) || !voxState.hasOwner) {
            super.submit(state, poseStack, collector, camera);
            return;
        }
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        BakedVoxelMesh mesh = VoxelSwayConfigState.isThirdPersonFishingLineActive()
                && !voxState.firstPersonOwn
                ? VoxFishingService.getReadyMesh(voxState.hookId, shadowPass)
                : null;
        if (mesh == null || mesh.quadCount() <= 0) {
            super.submit(state, poseStack, collector, camera);
            return;
        }

        // Bobber sprite (vanilla geometry).
        poseStack.pushPose();
        poseStack.pushPose();
        poseStack.scale(0.5F, 0.5F, 0.5F);
        poseStack.rotate(camera.orientation);
        int packedLight = state.lightCoords;
        collector.submitCustomGeometry(poseStack, RENDER_TYPE, (pose, vc) -> {
            vertex(vc, pose, packedLight, 0.0F, 0, 0, 1);
            vertex(vc, pose, packedLight, 1.0F, 0, 1, 1);
            vertex(vc, pose, packedLight, 1.0F, 1, 1, 0);
            vertex(vc, pose, packedLight, 0.0F, 1, 0, 0);
        });
        poseStack.popPose();
        poseStack.popPose();

        // Voxel line anchored at the interpolated bobber position (identity pose).
        PoseStack identity = new PoseStack();
        if (shadowPass) {
            VoxelSwayClientRuntime.submitAnchoredShadow(mesh, identity, collector,
                    voxState.bobberAnchor.x, voxState.bobberAnchor.y, voxState.bobberAnchor.z, camera.pos);
        } else {
            VoxelSwayClientRuntime.submitAnchoredMesh(mesh, identity, collector, packedLight,
                    voxState.isNether, voxState.bobberAnchor.x, voxState.bobberAnchor.y,
                    voxState.bobberAnchor.z, camera.pos);
        }
    }

    private static void vertex(VertexConsumer vc, PoseStack.Pose pose, int light, float x, int y, int u, int v) {
        vc.addVertex(pose, x - 0.5F, (float) y - 0.5F, 0.0F)
                .setColor(-1)
                .setUv((float) u, (float) v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light)
                .setNormal(pose, 0.0F, 1.0F, 0.0F);
    }
}
