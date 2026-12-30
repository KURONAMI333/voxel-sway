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
import com.kuronami.voxelsway.client.plant.StackedShellRenderer;
import com.kuronami.voxelsway.client.plant.VoxCobwebService;
import com.kuronami.voxelsway.client.plant.VoxFoliagePartingService;
import com.kuronami.voxelsway.client.plant.VoxHangingPlantService;
import com.kuronami.voxelsway.client.plant.VoxUnderwaterPlantService;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;

/**
 * Client-side simulation entrypoint (MC 26.3). Physics runs only from
 * {@link #onClientTick(Minecraft)}; renderers and mixins only read baked meshes produced here.
 */
public final class VoxelSwayClientRuntime {

    public static final double INV_SQRT2 = 0.7071067811865476;
    private static final float[] WIND_SCRATCH = new float[3];
    private static final WorldPassBatch WORLD_BATCH = new WorldPassBatch();
    private static final StackedShellRenderer.ShellBatch SHELL_BATCH = new StackedShellRenderer.ShellBatch();
    private static double simTimeSec;
    private static long simTick;
    private static ClientLevel lastLevel;
    private static volatile int lastMainQuads;
    private static volatile int lastShadowQuads;
    private static volatile int lastBudgetDrops;

    public static final class WorldPassBatch {
        public PoseStack poseStack;
        public SubmitNodeCollector collector;
        public ClientLevel level;
        public Vec3 camPos;
        public boolean shadowPass;
        public boolean isNether;
        private float lookX;
        private float lookY;
        private float lookZ;
        private boolean cullBehind;
        private int totalQuadsSubmitted;
        private int serviceQuadsSubmitted;
        private int serviceQuadLimit;
        private int budgetDrops;

        void begin(PoseStack poseStack, SubmitNodeCollector collector, ClientLevel level, Vec3 camPos,
                   float lookX, float lookY, float lookZ, boolean cullBehind,
                   boolean shadowPass, boolean isNether) {
            this.poseStack = poseStack;
            this.collector = collector;
            this.level = level;
            this.camPos = camPos;
            this.lookX = lookX;
            this.lookY = lookY;
            this.lookZ = lookZ;
            this.cullBehind = cullBehind;
            this.shadowPass = shadowPass;
            this.isNether = isNether;
            this.totalQuadsSubmitted = 0;
            this.serviceQuadsSubmitted = 0;
            this.serviceQuadLimit = Integer.MAX_VALUE;
            this.budgetDrops = 0;
        }

        public void beginService(int mainLimit, int shadowLimit) {
            this.serviceQuadsSubmitted = 0;
            this.serviceQuadLimit = shadowPass ? shadowLimit : mainLimit;
        }

        public boolean hasServiceBudget() {
            return serviceQuadsSubmitted < serviceQuadLimit;
        }

        public boolean isVisible(float centerOffX, float centerOffY, float centerOffZ,
                                 float boundRadius, double maxDistSq) {
            double distSq = (double) centerOffX * centerOffX
                    + (double) centerOffY * centerOffY
                    + (double) centerOffZ * centerOffZ;
            double maxR = Math.sqrt(maxDistSq) + boundRadius;
            if (distSq > maxR * maxR) {
                return false;
            }
            if (cullBehind) {
                double nearGuard = boundRadius + 2.5;
                if (distSq > nearGuard * nearGuard) {
                    double dot = centerOffX * lookX + centerOffY * lookY + centerOffZ * lookZ;
                    if (dot < -0.25 * Math.sqrt(distSq) - boundRadius) {
                        return false;
                    }
                }
            }
            return true;
        }

        public void submit(BakedVoxelMesh mesh, int packedLight, float offX, float offY, float offZ) {
            submitInternal(mesh, packedLight, offX, offY, offZ, false, false);
        }

        public void submitRotated45(BakedVoxelMesh mesh, int packedLight, float offX, float offY, float offZ) {
            submitInternal(mesh, packedLight, offX, offY, offZ, true, false);
        }

        public void submitForce(BakedVoxelMesh mesh, int packedLight, float offX, float offY, float offZ,
                                boolean rotate45) {
            submitInternal(mesh, packedLight, offX, offY, offZ, rotate45, true);
        }

        private void submitInternal(BakedVoxelMesh mesh, int packedLight,
                                    float offX, float offY, float offZ,
                                    boolean rotate45, boolean bypassBudget) {
            if (mesh == null) {
                return;
            }
            int qc = mesh.quadCount();
            if (qc <= 0) {
                return;
            }
            if (!bypassBudget && serviceQuadsSubmitted >= serviceQuadLimit) {
                budgetDrops++;
                return;
            }
            if (rotate45) {
                poseStack.pushPose();
                poseStack.translate(offX + 0.5f, offY, offZ + 0.5f);
                poseStack.mulPose(new org.joml.Matrix4f().rotationY((float) Math.toRadians(45.0)));
                poseStack.translate(-0.5f, 0.0f, -0.5f);
                if (shadowPass) {
                    VoxelMeshSubmitter.submitShadow(mesh, poseStack, collector, LightCoordsUtil.FULL_BRIGHT,
                            0.0f, 0.0f, 0.0f);
                } else {
                    VoxelMeshSubmitter.submit(mesh, poseStack, collector, packedLight, false, isNether,
                            0.0f, 0.0f, 0.0f);
                }
                poseStack.popPose();
            } else {
                if (shadowPass) {
                    VoxelMeshSubmitter.submitShadow(mesh, poseStack, collector, LightCoordsUtil.FULL_BRIGHT,
                            offX, offY, offZ);
                } else {
                    VoxelMeshSubmitter.submit(mesh, poseStack, collector, packedLight, false, isNether,
                            offX, offY, offZ);
                }
            }
            serviceQuadsSubmitted += qc;
            totalQuadsSubmitted += qc;
        }

        void flush() {
            if (shadowPass) {
                lastShadowQuads = totalQuadsSubmitted;
            } else {
                lastMainQuads = totalQuadsSubmitted;
                lastBudgetDrops = budgetDrops;
            }
            this.poseStack = null;
            this.collector = null;
            this.level = null;
        }
    }

    private VoxelSwayClientRuntime() {
    }

    public static int lastMainQuads() {
        return lastMainQuads;
    }

    public static int lastShadowQuads() {
        return lastShadowQuads;
    }

    public static int lastBudgetDrops() {
        return lastBudgetDrops;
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
     * Immediately reconciles dynamic-block services when config toggles or blacklist entries change
     * (including while singleplayer is paused) by marking affected sections dirty.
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
            } else {
                VoxPendulumService.reconcileConfig(mc);
            }
            if (!VoxelSwayConfigState.isHangingPlantsActive()) {
                VoxHangingPlantService.onConfigDisabled(mc);
            } else {
                VoxHangingPlantService.reconcileConfig(mc);
            }
            if (!VoxelSwayConfigState.isUnderwaterPlantsActive()) {
                VoxUnderwaterPlantService.onConfigDisabled(mc);
            } else {
                VoxUnderwaterPlantService.reconcileConfig(mc);
            }
            if (!VoxelSwayConfigState.isCobwebsActive()) {
                VoxCobwebService.onConfigDisabled(mc);
            } else {
                VoxCobwebService.reconcileConfig(mc);
            }
            if (!VoxelSwayConfigState.isFoliagePartingActive()) {
                VoxFoliagePartingService.onConfigDisabled(mc);
            } else {
                VoxFoliagePartingService.reconcileConfig(mc);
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

    /**
     * Rebuilds terrain chunks when {@code static3dVoxelBlocks}, {@code moddedCrossBlocks}, or
     * {@code blockBlacklist} changes so static chains, hanging lanterns, and cross/flat plants
     * switch cleanly between 3D and vanilla models.
     */
    public static void onStatic3dConfigChanged() {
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
            if (mc.levelExtractor != null) {
                mc.levelExtractor.allChanged();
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

    public static void renderWorldPass(PoseStack levelPoseStack, SubmitNodeCollector collector,
                                       ClientLevel level, Vec3 camPos) {
        if (levelPoseStack == null || collector == null || level == null || camPos == null) {
            return;
        }
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        boolean isNether = level.dimension() == Level.NETHER;

        float lookX = 0.0f;
        float lookY = 0.0f;
        float lookZ = 1.0f;
        boolean cullBehind = false;
        if (!shadowPass) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.gameRenderer != null) {
                Vector3fc look = mc.gameRenderer.mainCamera().forwardVector();
                lookX = look.x();
                lookY = look.y();
                lookZ = look.z();
                cullBehind = true;
            }
        }

        WorldPassBatch batch = WORLD_BATCH;
        batch.begin(levelPoseStack, collector, level, camPos,
                lookX, lookY, lookZ, cullBehind, shadowPass, isNether);

        batch.beginService(Integer.MAX_VALUE, 10_000);
        VoxPendulumService.render(batch);

        batch.beginService(Integer.MAX_VALUE, 4_000);
        DynamicBlockRegistry.renderRetiring(batch);

        batch.flush();

        StackedShellRenderer.ShellBatch shellBatch = SHELL_BATCH;
        shellBatch.begin(levelPoseStack, collector, shadowPass, isNether);
        VoxFoliagePartingService.renderShells(shellBatch, camPos, lookX, lookY, lookZ, cullBehind);
        VoxCobwebService.renderShells(shellBatch, camPos, lookX, lookY, lookZ, cullBehind);
        VoxHangingPlantService.renderShells(shellBatch, camPos, lookX, lookY, lookZ, cullBehind);
        VoxUnderwaterPlantService.renderShells(shellBatch, camPos, lookX, lookY, lookZ, cullBehind);
        shellBatch.flush();

        if (shadowPass) {
            lastShadowQuads += shellBatch.quadsSubmitted;
        } else {
            lastMainQuads += shellBatch.quadsSubmitted;
        }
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

    public static boolean isIndoorWindless(ClientLevel level, BlockPos pos) {
        return level != null
                && pos != null
                && level.dimension() == Level.OVERWORLD
                && skyLight01(level, pos) <= (1.0f / 15.0f);
    }

    private static float skyLight01(ClientLevel level, BlockPos pos) {
        try {
            int sky = level.getBrightness(LightLayer.SKY, pos);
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

    public static void submitAnchoredMesh(BakedVoxelMesh mesh, PoseStack poseStack, SubmitNodeCollector collector,
                                          int packedLight, boolean nether,
                                          double anchorX, double anchorY, double anchorZ,
                                          Vec3 camPos) {
        if (mesh == null || mesh.quadCount() <= 0 || collector == null || poseStack == null || camPos == null) {
            return;
        }
        float offX = (float) (anchorX - camPos.x);
        float offY = (float) (anchorY - camPos.y);
        float offZ = (float) (anchorZ - camPos.z);
        VoxelMeshSubmitter.submit(mesh, poseStack, collector, packedLight, false, nether, offX, offY, offZ);
    }

    public static void submitAnchoredShadow(BakedVoxelMesh shadowMesh, PoseStack poseStack,
                                            SubmitNodeCollector collector,
                                            double anchorX, double anchorY, double anchorZ,
                                            Vec3 camPos) {
        if (shadowMesh == null || shadowMesh.quadCount() <= 0 || collector == null
                || poseStack == null || camPos == null) {
            return;
        }
        float offX = (float) (anchorX - camPos.x);
        float offY = (float) (anchorY - camPos.y);
        float offZ = (float) (anchorZ - camPos.z);
        VoxelMeshSubmitter.submitShadow(shadowMesh, poseStack, collector, LightCoordsUtil.FULL_BRIGHT,
                offX, offY, offZ);
    }
}
