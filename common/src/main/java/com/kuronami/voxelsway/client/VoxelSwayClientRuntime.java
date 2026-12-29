package com.kuronami.voxelsway.client;

import com.kuronami.revox.api.WindFieldAccess;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.sim.SimInput;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.banner.BannerColorCache;
import com.kuronami.voxelsway.client.banner.VoxBannerRegistry;
import com.kuronami.voxelsway.client.banner.VoxCaptainBannerService;
import com.kuronami.voxelsway.client.cape.VoxCapeService;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.fishing.VoxFishingService;
import com.kuronami.voxelsway.client.leash.VoxLeashSupport;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import com.kuronami.voxelsway.client.plant.DynamicBlockRegistry;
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
import org.joml.Vector3f;

/**
 * Client-side simulation entrypoint. Physics runs only from {@link #onClientTick(Minecraft)};
 * renderers and mixins only read baked meshes produced here.
 */
public final class VoxelSwayClientRuntime {

    private static final int MAX_MAIN_PASS_QUADS = 36_000;
    private static final int MAX_SHADOW_PASS_QUADS = 12_000;

    private static final float[] WIND_SCRATCH = new float[3];
    private static final WorldPassBatch WORLD_BATCH = new WorldPassBatch();
    private static double simTimeSec;
    private static long simTick;
    private static ClientLevel lastLevel;

    /**
     * Reusable per-frame world render batch shared across all 5 world-space voxel services so
     * {@code RenderType.entitySolid(WHITE_16X16)} is flushed exactly once per render pass, with
     * behind-camera frustum culling and a hard per-pass quad budget.
     */
    public static final class WorldPassBatch {
        public PoseStack.Pose pose;
        public MultiBufferSource bufferSource;
        public RenderType renderType;
        public ClientLevel level;
        public Vec3 camPos;
        public boolean shadowPass;
        public boolean isNether;
        private VertexConsumer vc;
        private float lookX;
        private float lookY;
        private float lookZ;
        private boolean cullBehind;
        private int quadsSubmitted;
        private int quadLimit;

        void begin(PoseStack.Pose pose, MultiBufferSource bufferSource, RenderType rt,
                   ClientLevel level, Vec3 camPos,
                   float lookX, float lookY, float lookZ, boolean cullBehind,
                   boolean shadowPass, boolean isNether) {
            this.pose = pose;
            this.bufferSource = bufferSource;
            this.renderType = rt;
            this.level = level;
            this.camPos = camPos;
            this.lookX = lookX;
            this.lookY = lookY;
            this.lookZ = lookZ;
            this.cullBehind = cullBehind;
            this.shadowPass = shadowPass;
            this.isNether = isNether;
            this.vc = null;
            this.quadsSubmitted = 0;
            this.quadLimit = shadowPass ? MAX_SHADOW_PASS_QUADS : MAX_MAIN_PASS_QUADS;
        }

        public boolean hasBudget() {
            return quadsSubmitted < quadLimit;
        }

        public boolean isVisible(float offX, float offY, float offZ, double maxDistSq) {
            double distSq = (double) offX * offX + (double) offY * offY + (double) offZ * offZ;
            if (distSq > maxDistSq) {
                return false;
            }
            if (cullBehind && distSq > 6.25) {
                double dot = offX * lookX + offY * lookY + offZ * lookZ;
                if (dot < -0.25 * Math.sqrt(distSq)) {
                    return false;
                }
            }
            return true;
        }

        public void submit(BakedVoxelMesh mesh, int packedLight, float offX, float offY, float offZ) {
            if (mesh == null) {
                return;
            }
            int qc = mesh.quadCount();
            if (qc <= 0 || quadsSubmitted >= quadLimit) {
                return;
            }
            if (vc == null) {
                vc = bufferSource.getBuffer(renderType);
            }
            if (shadowPass) {
                VoxelMeshSubmitter.submitShadow(mesh, pose, vc, LightTexture.FULL_BRIGHT, offX, offY, offZ);
            } else {
                VoxelMeshSubmitter.submit(mesh, pose, vc, packedLight, false, isNether, offX, offY, offZ);
            }
            quadsSubmitted += qc;
        }

        void flush() {
            if (vc != null && bufferSource instanceof MultiBufferSource.BufferSource bs) {
                bs.endBatch(renderType);
            }
            this.vc = null;
            this.pose = null;
            this.bufferSource = null;
            this.level = null;
        }
    }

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
        DynamicBlockRegistry.tickRetiring();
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

    /**
     * Immediately reconciles disabled dynamic-block services when config toggles change (including
     * while singleplayer is paused) by marking only the previously hidden sections dirty.
     */
    public static void onCategoryConfigChanged() {
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            return;
        }
        if (mc == null) {
            return;
        }
        Runnable task = () -> {
            if (!VoxelSwayConfigState.isHangingChainsAndLanternsActive()) {
                VoxPendulumService.onConfigDisabled(mc);
            }
            if (!VoxelSwayConfigState.isHangingPlantsActive()) {
                VoxHangingPlantService.onConfigDisabled(mc);
            }
            if (!VoxelSwayConfigState.isUnderwaterPlantsActive()) {
                VoxUnderwaterPlantService.onConfigDisabled(mc);
            }
            if (!VoxelSwayConfigState.isCobwebsActive()) {
                VoxCobwebService.onConfigDisabled(mc);
            }
            if (!VoxelSwayConfigState.isFoliagePartingActive()) {
                VoxFoliagePartingService.onConfigDisabled(mc);
            }
        };
        try {
            if (mc.isSameThread()) {
                task.run();
            } else {
                mc.execute(task);
            }
        } catch (Throwable ignored) {
            task.run();
        }
    }

    public static void renderWorldPass(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                                       ClientLevel level, Vec3 camPos) {
        if (levelPoseStack == null || bufferSource == null || level == null || camPos == null) {
            return;
        }
        PoseStack.Pose pose = levelPoseStack.last();
        RenderType rt = RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16);
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        boolean isNether = level.dimension() == Level.NETHER;

        float lookX = 0.0f;
        float lookY = 0.0f;
        float lookZ = 1.0f;
        boolean cullBehind = false;
        if (!shadowPass) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.gameRenderer != null) {
                Vector3f look = mc.gameRenderer.getMainCamera().getLookVector();
                lookX = look.x;
                lookY = look.y;
                lookZ = look.z;
                cullBehind = true;
            }
        }

        WorldPassBatch batch = WORLD_BATCH;
        batch.begin(pose, bufferSource, rt, level, camPos, lookX, lookY, lookZ, cullBehind, shadowPass, isNether);
        VoxPendulumService.render(batch);
        VoxHangingPlantService.render(batch);
        VoxUnderwaterPlantService.render(batch);
        VoxCobwebService.render(batch);
        VoxFoliagePartingService.render(batch);
        DynamicBlockRegistry.renderRetiring(batch);
        batch.flush();
    }

    public static void onResourceReload() {
        clearAll();
        BannerColorCache.clear();
        VoxPendulumService.clearTextures();
        VoxCapeService.clearTextures();
        PlantTextureCache.clear();
    }

    private static void clearAll() {
        DynamicBlockRegistry.clearRetiring();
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

    /**
     * Smooth C1-continuous weather wind multiplier for standing/wall/captain banners:
     * 0.62 in clear daylight, linearly ramping to 1.00 in rain, then smoothly rising via
     * smoothstep to 1.15 in thunderstorms so storm billowing stays full-range with zero jumps.
     */
    public static float bannerWeatherWindScale(float rain, float thunder) {
        float r = Math.max(0.0f, Math.min(1.0f, rain));
        float t = Math.max(0.0f, Math.min(1.0f, thunder));
        float base = 0.62f + 0.38f * r;
        float u = Math.max(0.0f, Math.min(1.0f, t / 0.6f));
        float smooth = u * u * (3.0f - 2.0f * u);
        return base + (1.15f - base) * smooth;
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

    public static void submitWorldMesh(BakedVoxelMesh mesh, PoseStack.Pose pose, MultiBufferSource bufferSource,
                                       int packedLight, boolean nether) {
        submitAnchoredMesh(mesh, pose, bufferSource, packedLight, nether, 0.0, 0.0, 0.0);
    }

    public static void submitWorldShadow(BakedVoxelMesh shadowMesh, PoseStack.Pose pose,
                                         MultiBufferSource bufferSource, int packedLight) {
        submitAnchoredShadow(shadowMesh, pose, bufferSource, packedLight, 0.0, 0.0, 0.0);
    }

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
