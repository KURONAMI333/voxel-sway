package com.kuronami.voxelsway.client;

import com.kuronami.revox.api.WindFieldAccess;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.sim.SimInput;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.banner.BannerColorCache;
import com.kuronami.voxelsway.client.banner.VoxBannerRegistry;
import com.kuronami.voxelsway.client.banner.VoxCaptainBannerService;
import com.kuronami.voxelsway.client.cape.VoxCapeService;
import com.kuronami.voxelsway.client.fishing.VoxFishingService;
import com.kuronami.voxelsway.client.leash.VoxLeashSupport;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import com.kuronami.voxelsway.client.plant.PlantTextureCache;
import com.kuronami.voxelsway.client.plant.VoxCobwebService;
import com.kuronami.voxelsway.client.plant.VoxFoliagePartingService;
import com.kuronami.voxelsway.client.plant.VoxHangingPlantService;
import com.kuronami.voxelsway.client.plant.VoxUnderwaterPlantService;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Client-side simulation entrypoint. Physics runs only from {@link #onClientTick(Minecraft)};
 * renderers and mixins only read baked meshes produced here.
 */
public final class VoxelSwayClientRuntime {

    private static final float[] WIND_SCRATCH = new float[3];
    private static double simTimeSec;
    private static long simTick;
    private static ClientLevel lastLevel;

    private VoxelSwayClientRuntime() {
    }

    public static void onClientTick(Minecraft mc) {
        if (mc == null || mc.level == null) {
            if (lastLevel != null) {
                lastLevel = null;
                clearAll();
            }
            return;
        }
        ClientLevel level = mc.level;
        if (level != lastLevel) {
            lastLevel = level;
            clearAll();
        }
        if (mc.isPaused()) {
            return;
        }
        simTimeSec += 0.05;
        simTick++;
        VoxBannerRegistry.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxCaptainBannerService.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxLeashSupport.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxFishingService.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxPendulumService.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxCapeService.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxHangingPlantService.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxUnderwaterPlantService.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxCobwebService.tick(mc, level, simTimeSec, 0.05, simTick);
        VoxFoliagePartingService.tick(mc, level, simTimeSec, 0.05, simTick);
    }

    public static void renderWorldPass(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                                       ClientLevel level, Vec3 camPos) {
        VoxPendulumService.render(levelPoseStack, bufferSource, level, camPos);
        VoxHangingPlantService.render(levelPoseStack, bufferSource, level, camPos);
        VoxUnderwaterPlantService.render(levelPoseStack, bufferSource, level, camPos);
        VoxCobwebService.render(levelPoseStack, bufferSource, level, camPos);
        VoxFoliagePartingService.render(levelPoseStack, bufferSource, level, camPos);
    }

    public static void onResourceReload() {
        clearAll();
        BannerColorCache.clear();
        VoxPendulumService.clearTextures();
        VoxCapeService.clearTextures();
        PlantTextureCache.clear();
    }

    private static void clearAll() {
        VoxBannerRegistry.clear();
        VoxCaptainBannerService.clear();
        VoxLeashSupport.clear();
        VoxFishingService.clear();
        VoxPendulumService.clear();
        VoxCapeService.clear();
        VoxHangingPlantService.clear();
        VoxUnderwaterPlantService.clear();
        VoxCobwebService.clear();
        VoxFoliagePartingService.clear();
    }

    public static double simTimeSec() {
        return simTimeSec;
    }

    public static void fillEnvironment(ClientLevel level, double x, double y, double z, double timeSec,
                                       SimInput in) {
        int dim = dimensionKind(level);
        float sky = skyLight01(level, BlockPos.containing(x, y, z));
        float rain = level.getRainLevel(1.0f);
        float thunder = level.getThunderLevel(1.0f);
        float[] wind = sampleWind(level, x, y, z, timeSec, sky, rain, thunder, dim);
        in.setWind(wind[0], wind[1], wind[2]);
        in.dimensionKind = dim;
        in.skyLight01 = sky;
        in.rain = rain;
        in.thunder = thunder;
    }

    public static float[] sampleWind(ClientLevel level, double x, double y, double z, double timeSec,
                                     float skyLight01, float rain, float thunder, int dim) {
        WindFieldAccess field = ReVoxEngine.windField();
        float[] out = WIND_SCRATCH;
        if (field == null) {
            out[0] = 0.0f;
            out[1] = 0.0f;
            out[2] = 0.0f;
            return out;
        }
        field.sampleWind(x, y, z, timeSec, skyLight01, rain, thunder, dim, out);
        return out;
    }

    public static float[] sampleWind(ClientLevel level, double x, double y, double z, double timeSec) {
        int dim = dimensionKind(level);
        float sky = skyLight01(level, BlockPos.containing(x, y, z));
        return sampleWind(level, x, y, z, timeSec, sky, level.getRainLevel(1.0f),
                level.getThunderLevel(1.0f), dim);
    }

    public static int dimensionKind(ClientLevel level) {
        if (level.dimension() == Level.NETHER) {
            return WindFieldAccess.DIM_NETHER;
        }
        if (level.dimension() == Level.END) {
            return WindFieldAccess.DIM_END;
        }
        return WindFieldAccess.DIM_OVERWORLD;
    }

    private static float skyLight01(ClientLevel level, BlockPos pos) {
        try {
            int sky = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, pos);
            return Math.max(0.0f, Math.min(1.0f, sky / 15.0f));
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    // ---------- banner delegates ----------

    public static BakedVoxelMesh getReadyBannerMesh(BlockPos pos) {
        return VoxBannerRegistry.getReadyBannerMesh(pos);
    }

    public static BakedVoxelMesh getReadyBannerShadowMesh(BlockPos pos) {
        return VoxBannerRegistry.getReadyBannerShadowMesh(pos);
    }

    public static void registerSeenBanner(BlockPos pos) {
        VoxBannerRegistry.registerSeenBanner(pos);
    }

    // ---------- world-space batch submit helpers ----------

    /**
     * Submits a world-space voxel mesh (voxel coordinates expressed in world block coordinates)
     * relative to the camera position.
     */
    public static void submitWorldMesh(BakedVoxelMesh mesh, PoseStack.Pose pose, MultiBufferSource bufferSource,
                                       int packedLight, boolean nether) {
        submitAnchoredMesh(mesh, pose, bufferSource, packedLight, nether, 0.0, 0.0, 0.0);
    }

    public static void submitWorldShadow(BakedVoxelMesh shadowMesh, PoseStack.Pose pose,
                                         MultiBufferSource bufferSource, int packedLight) {
        submitAnchoredShadow(shadowMesh, pose, bufferSource, packedLight, 0.0, 0.0, 0.0);
    }

    /**
     * Submits an anchor-relative voxel mesh at the interpolated world anchor position.
     */
    public static void submitAnchoredMesh(BakedVoxelMesh mesh, PoseStack.Pose pose, MultiBufferSource bufferSource,
                                          int packedLight, boolean nether,
                                          double anchorX, double anchorY, double anchorZ) {
        if (mesh == null || mesh.quadCount() <= 0 || bufferSource == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        Vec3 camPos = mc.gameRenderer.getMainCamera().getPosition();
        float offX = (float) (anchorX - camPos.x);
        float offY = (float) (anchorY - camPos.y);
        float offZ = (float) (anchorZ - camPos.z);
        VertexConsumer vc = bufferSource.getBuffer(RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16));
        VoxelMeshSubmitter.submit(mesh, pose, vc, packedLight, false, nether, offX, offY, offZ);
    }

    public static void submitAnchoredShadow(BakedVoxelMesh shadowMesh, PoseStack.Pose pose,
                                            MultiBufferSource bufferSource, int packedLight,
                                            double anchorX, double anchorY, double anchorZ) {
        if (shadowMesh == null || shadowMesh.quadCount() <= 0 || bufferSource == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        Vec3 camPos = mc.gameRenderer.getMainCamera().getPosition();
        float offX = (float) (anchorX - camPos.x);
        float offY = (float) (anchorY - camPos.y);
        float offZ = (float) (anchorZ - camPos.z);
        VertexConsumer vc = bufferSource.getBuffer(RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16));
        VoxelMeshSubmitter.submitShadow(shadowMesh, pose, vc, LightTexture.FULL_BRIGHT, offX, offY, offZ);
    }
}
