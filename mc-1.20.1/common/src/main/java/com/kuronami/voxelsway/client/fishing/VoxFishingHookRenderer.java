package com.kuronami.voxelsway.client.fishing;

import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.FishingHookRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Fishing bobber renderer replacing the vanilla renderer through the loader renderer registry.
 * In third person (and for other players) the vanilla line strip is swapped for a slim 3D
 * rectangular-prism filament following the {@link VoxFishingService} rope simulation with
 * interpolated endpoints; first person keeps the vanilla render path.
 */
public final class VoxFishingHookRenderer extends FishingHookRenderer {

    private static final ResourceLocation TEXTURE_LOCATION =
            new ResourceLocation("textures/entity/fishing_hook.png");
    private static final RenderType RENDER_TYPE = RenderType.entityCutout(TEXTURE_LOCATION);
    private static final RenderType LINE_RENDER_TYPE = RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16);
    private static final float HALF_WIDTH = 0.0040f;
    private static final float MIN_HALF_WIDTH = 0.0010f;
    private static final float SEG_OVERLAP = 0.002f;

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
        double[] pts = VoxelSwayConfigState.isThirdPersonFishingLineActive()
                && !VoxFishingService.isFirstPersonOwn(mc, player)
                ? VoxFishingService.getReadyPoints(hook.getId())
                : null;
        if (pts == null || pts.length < VoxFishingService.NODE_COUNT * 3) {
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

        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        Vec3 camPos = mc.gameRenderer.getMainCamera().getPosition();
        Vec3 anchor = hook.getPosition(partialTick).add(0.0, 0.25, 0.0);
        float attack = player.getAttackAnim(partialTick);
        float swing = Mth.sin(Mth.sqrt(attack) * (float) Math.PI);
        Vec3 actualHand = VoxFishingService.thirdPersonHandPos(player, swing, partialTick);
        int lastIdx = (VoxFishingService.NODE_COUNT - 1) * 3;
        double corrX = (actualHand.x - anchor.x) - pts[lastIdx];
        double corrY = (actualHand.y - anchor.y) - pts[lastIdx + 1];
        double corrZ = (actualHand.z - anchor.z) - pts[lastIdx + 2];

        PoseStack.Pose hookPose = poseStack.last();
        Matrix4f hookMatrix = hookPose.pose();
        Matrix3f hookNormal = hookPose.normal();
        VertexConsumer lineVc = bufferSource.getBuffer(LINE_RENDER_TYPE);
        int light = shadowPass ? LightTexture.FULL_BRIGHT : packedLight;
        float camOffX = (float) (anchor.x - camPos.x);
        float camOffY = (float) (anchor.y - camPos.y);
        float camOffZ = (float) (anchor.z - camPos.z);

        emitThinRope(lineVc, hookMatrix, hookNormal, pts, VoxFishingService.NODE_COUNT,
                0.0f, 0.25f, 0.0f, camOffX, camOffY, camOffZ, corrX, corrY, corrZ, light, shadowPass);
    }

    static void emitThinRope(VertexConsumer vc, Matrix4f poseMatrix, Matrix3f normalMatrix,
                             double[] pts, int nodeCount,
                             float baseX, float baseY, float baseZ,
                             float camOffX, float camOffY, float camOffZ,
                             double corrX, double corrY, double corrZ,
                             int packedLight, boolean shadowPass) {
        double invLast = 1.0 / (nodeCount - 1);
        for (int i = 0; i < nodeCount - 1; i++) {
            double t0 = i * invLast;
            double t1 = (i + 1) * invLast;
            int k0 = i * 3;
            int k1 = k0 + 3;
            float rx0 = (float) (pts[k0] + corrX * t0);
            float ry0 = (float) (pts[k0 + 1] + corrY * t0);
            float rz0 = (float) (pts[k0 + 2] + corrZ * t0);
            float rx1 = (float) (pts[k1] + corrX * t1);
            float ry1 = (float) (pts[k1 + 1] + corrY * t1);
            float rz1 = (float) (pts[k1 + 2] + corrZ * t1);
            float ax = baseX + rx0;
            float ay = baseY + ry0;
            float az = baseZ + rz0;
            float bx = baseX + rx1;
            float by = baseY + ry1;
            float bz = baseZ + rz1;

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

            float cax = camOffX + rx0, cay = camOffY + ry0, caz = camOffZ + rz0;
            float cbx = camOffX + rx1, cby = camOffY + ry1, cbz = camOffZ + rz1;
            float distA = (float) Math.sqrt(cax * cax + cay * cay + caz * caz);
            float distB = (float) Math.sqrt(cbx * cbx + cby * cby + cbz * cbz);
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
            emitSide(vc, poseMatrix, normalMatrix, a0x, a0y, a0z, a1x, a1y, a1z, b1x, b1y, b1z, b0x, b0y, b0z,
                    -vx, -vy, -vz, baseCol, packedLight, shadowPass);
            emitSide(vc, poseMatrix, normalMatrix, a1x, a1y, a1z, a2x, a2y, a2z, b2x, b2y, b2z, b1x, b1y, b1z,
                    ux, uy, uz, baseCol, packedLight, shadowPass);
            emitSide(vc, poseMatrix, normalMatrix, a2x, a2y, a2z, a3x, a3y, a3z, b3x, b3y, b3z, b2x, b2y, b2z,
                    vx, vy, vz, baseCol, packedLight, shadowPass);
            emitSide(vc, poseMatrix, normalMatrix, a3x, a3y, a3z, a0x, a0y, a0z, b0x, b0y, b0z, b3x, b3y, b3z,
                    -ux, -uy, -uz, baseCol, packedLight, shadowPass);
        }
    }

    private static void emitSide(VertexConsumer vc, Matrix4f poseMatrix, Matrix3f normalMatrix,
                                 float x0, float y0, float z0,
                                 float x1, float y1, float z1,
                                 float x2, float y2, float z2,
                                 float x3, float y3, float z3,
                                 float nx, float ny, float nz,
                                 int baseCol, int packedLight, boolean shadowPass) {
        int c = shadowPass ? 255 : Math.min(255, Math.round(baseCol * (0.72f + 0.28f * Math.max(0.0f, ny))));
        vc.vertex(poseMatrix, x0, y0, z0)
                .color(c, c, c, 255)
                .uv(0.5f, 0.5f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(normalMatrix, nx, ny, nz)
                .endVertex();
        vc.vertex(poseMatrix, x1, y1, z1)
                .color(c, c, c, 255)
                .uv(0.5f, 0.5f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(normalMatrix, nx, ny, nz)
                .endVertex();
        vc.vertex(poseMatrix, x2, y2, z2)
                .color(c, c, c, 255)
                .uv(0.5f, 0.5f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(normalMatrix, nx, ny, nz)
                .endVertex();
        vc.vertex(poseMatrix, x3, y3, z3)
                .color(c, c, c, 255)
                .uv(0.5f, 0.5f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(normalMatrix, nx, ny, nz)
                .endVertex();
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
