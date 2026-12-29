package com.kuronami.voxelsway.client.fishing;

import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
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
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.phys.Vec3;

/**
 * Fishing bobber renderer replacing the vanilla renderer through the loader renderer registry
 * (MC 26.3 Extract+Submit). In third person (and for other players) the vanilla line strip is
 * swapped for a slim 3D rectangular-prism filament following the {@link VoxFishingService} rope
 * simulation with interpolated endpoints; first person keeps the vanilla render path.
 */
public final class VoxFishingHookRenderer extends FishingHookRenderer {

    private static final Identifier TEXTURE_LOCATION =
            Identifier.withDefaultNamespace("textures/entity/fishing_hook.png");
    private static final RenderType RENDER_TYPE = RenderTypes.entityCutout(TEXTURE_LOCATION);
    private static final RenderType LINE_RENDER_TYPE = RenderTypes.entitySolid(VoxelMeshSubmitter.WHITE_16X16);
    private static final float HALF_WIDTH = 0.0040f;
    private static final float MIN_HALF_WIDTH = 0.0010f;
    private static final float SEG_OVERLAP = 0.002f;

    public static final class VoxFishingHookRenderState extends FishingHookRenderState {
        boolean hasOwner;
        int hookId;
        boolean firstPersonOwn;
        Vec3 bobberAnchor = Vec3.ZERO;
        Vec3 handPos = Vec3.ZERO;
        double[] linePoints;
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
            if (owner != null) {
                float attack = owner.getSwingAnimation(partialTick);
                float swing = Mth.sin(Mth.sqrt(attack) * (float) Math.PI);
                voxState.handPos = VoxFishingService.thirdPersonHandPos(owner, swing, partialTick);
                voxState.linePoints = VoxelSwayConfigState.isThirdPersonFishingLineActive()
                        && !voxState.firstPersonOwn
                        ? VoxFishingService.getReadyPoints(hook.getId())
                        : null;
            } else {
                voxState.handPos = Vec3.ZERO;
                voxState.linePoints = null;
            }
        }
    }

    @Override
    public void submit(FishingHookRenderState state, PoseStack poseStack, SubmitNodeCollector collector,
                       CameraRenderState camera) {
        if (!(state instanceof VoxFishingHookRenderState voxState) || !voxState.hasOwner) {
            super.submit(state, poseStack, collector, camera);
            return;
        }
        double[] pts = voxState.linePoints;
        if (pts == null || pts.length < VoxFishingService.NODE_COUNT * 3) {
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

        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        Vec3 anchor = voxState.bobberAnchor;
        Vec3 hand = voxState.handPos;
        int lastIdx = (VoxFishingService.NODE_COUNT - 1) * 3;
        double corrX = (hand.x - anchor.x) - pts[lastIdx];
        double corrY = (hand.y - anchor.y) - pts[lastIdx + 1];
        double corrZ = (hand.z - anchor.z) - pts[lastIdx + 2];

        PoseStack identity = new PoseStack();
        int light = shadowPass ? LightCoordsUtil.FULL_BRIGHT : packedLight;
        float baseX = (float) (anchor.x - camera.pos.x);
        float baseY = (float) (anchor.y - camera.pos.y);
        float baseZ = (float) (anchor.z - camera.pos.z);

        collector.submitCustomGeometry(identity, LINE_RENDER_TYPE, (pose, vc) ->
                emitThinRope(vc, pose, pts, VoxFishingService.NODE_COUNT,
                        baseX, baseY, baseZ, corrX, corrY, corrZ, light, shadowPass));
    }

    static void emitThinRope(VertexConsumer vc, PoseStack.Pose pose, double[] pts, int nodeCount,
                             float baseX, float baseY, float baseZ,
                             double corrX, double corrY, double corrZ,
                             int packedLight, boolean shadowPass) {
        double invLast = 1.0 / (nodeCount - 1);
        for (int i = 0; i < nodeCount - 1; i++) {
            double t0 = i * invLast;
            double t1 = (i + 1) * invLast;
            int k0 = i * 3;
            int k1 = k0 + 3;
            float ax = baseX + (float) (pts[k0] + corrX * t0);
            float ay = baseY + (float) (pts[k0 + 1] + corrY * t0);
            float az = baseZ + (float) (pts[k0 + 2] + corrZ * t0);
            float bx = baseX + (float) (pts[k1] + corrX * t1);
            float by = baseY + (float) (pts[k1 + 1] + corrY * t1);
            float bz = baseZ + (float) (pts[k1 + 2] + corrZ * t1);

            float dx = bx - ax;
            float dy = by - ay;
            float dz = bz - az;
            float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (!(len > 1e-5f)) {
                continue;
            }
            float invLen = 1.0f / len;
            dx *= invLen;
            dy *= invLen;
            dz *= invLen;

            // Overlap segment ends slightly to seal bends cleanly.
            ax -= dx * SEG_OVERLAP;
            ay -= dy * SEG_OVERLAP;
            az -= dz * SEG_OVERLAP;
            bx += dx * SEG_OVERLAP;
            by += dy * SEG_OVERLAP;
            bz += dz * SEG_OVERLAP;

            float rx, ry, rz;
            if (Math.abs(dy) < 0.9f) {
                rx = 0.0f;
                ry = 1.0f;
                rz = 0.0f;
            } else {
                rx = 1.0f;
                ry = 0.0f;
                rz = 0.0f;
            }
            // U = normalize(D x ref), V = normalize(D x U) -> right-handed (U, V, D)
            float ux = dy * rz - dz * ry;
            float uy = dz * rx - dx * rz;
            float uz = dx * ry - dy * rx;
            float uLen = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
            if (!(uLen > 1e-5f)) {
                continue;
            }
            ux /= uLen;
            uy /= uLen;
            uz /= uLen;

            float vx = dy * uz - dz * uy;
            float vy = dz * ux - dx * uz;
            float vz = dx * uy - dy * ux;

            float distA = (float) Math.sqrt(ax * ax + ay * ay + az * az);
            float distB = (float) Math.sqrt(bx * bx + by * by + bz * bz);
            float hwA = Math.max(MIN_HALF_WIDTH, Math.min(HALF_WIDTH, distA * 0.0020f));
            float hwB = Math.max(MIN_HALF_WIDTH, Math.min(HALF_WIDTH, distB * 0.0020f));

            float auwx = ux * hwA, auwy = uy * hwA, auwz = uz * hwA;
            float avwx = vx * hwA, avwy = vy * hwA, avwz = vz * hwA;
            float buwx = ux * hwB, buwy = uy * hwB, buwz = uz * hwB;
            float bvwx = vx * hwB, bvwy = vy * hwB, bvwz = vz * hwB;

            float a0x = ax - auwx - avwx, a0y = ay - auwy - avwy, a0z = az - auwz - avwz;
            float a1x = ax + auwx - avwx, a1y = ay + auwy - avwy, a1z = az + auwz - avwz;
            float a2x = ax + auwx + avwx, a2y = ay + auwy + avwy, a2z = az + auwz + avwz;
            float a3x = ax - auwx + avwx, a3y = ay - auwy + avwy, a3z = az - auwz + avwz;

            float b0x = bx - buwx - bvwx, b0y = by - buwy - bvwy, b0z = bz - buwz - bvwz;
            float b1x = bx + buwx - bvwx, b1y = by + buwy - bvwy, b1z = bz + buwz - bvwz;
            float b2x = bx + buwx + bvwx, b2y = by + buwy + bvwy, b2z = bz + buwz + bvwz;
            float b3x = bx - buwx + bvwx, b3y = by - buwy + bvwy, b3z = bz - buwz + bvwz;

            int baseCol = shadowPass ? 255 : ((i & 1) == 0 ? 30 : 42);
            emitSide(vc, pose, a0x, a0y, a0z, a1x, a1y, a1z, b1x, b1y, b1z, b0x, b0y, b0z,
                    -vx, -vy, -vz, baseCol, packedLight, shadowPass);
            emitSide(vc, pose, a1x, a1y, a1z, a2x, a2y, a2z, b2x, b2y, b2z, b1x, b1y, b1z,
                    ux, uy, uz, baseCol, packedLight, shadowPass);
            emitSide(vc, pose, a2x, a2y, a2z, a3x, a3y, a3z, b3x, b3y, b3z, b2x, b2y, b2z,
                    vx, vy, vz, baseCol, packedLight, shadowPass);
            emitSide(vc, pose, a3x, a3y, a3z, a0x, a0y, a0z, b0x, b0y, b0z, b3x, b3y, b3z,
                    -ux, -uy, -uz, baseCol, packedLight, shadowPass);
        }
    }

    private static void emitSide(VertexConsumer vc, PoseStack.Pose pose,
                                 float x0, float y0, float z0,
                                 float x1, float y1, float z1,
                                 float x2, float y2, float z2,
                                 float x3, float y3, float z3,
                                 float nx, float ny, float nz,
                                 int baseCol, int packedLight, boolean shadowPass) {
        int c = shadowPass ? 255 : Math.min(255, Math.round(baseCol * (0.72f + 0.28f * Math.max(0.0f, ny))));
        vc.addVertex(pose, x0, y0, z0).setColor(c, c, c, 255).setUv(0.5f, 0.5f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(packedLight).setNormal(pose, nx, ny, nz);
        vc.addVertex(pose, x1, y1, z1).setColor(c, c, c, 255).setUv(0.5f, 0.5f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(packedLight).setNormal(pose, nx, ny, nz);
        vc.addVertex(pose, x2, y2, z2).setColor(c, c, c, 255).setUv(0.5f, 0.5f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(packedLight).setNormal(pose, nx, ny, nz);
        vc.addVertex(pose, x3, y3, z3).setColor(c, c, c, 255).setUv(0.5f, 0.5f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(packedLight).setNormal(pose, nx, ny, nz);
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
