package com.kuronami.voxelsway.client;

import com.kuronami.cubic.api.rig.GridBaker;
import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.api.wind.WindSampler;
import com.kuronami.cubic.api.wind.WorldWind;
import com.kuronami.cubic.client.v1.CubicRenderer;
import com.kuronami.cubic.client.v1.RenderOptions;
import com.kuronami.cubic.client.v1.ShaderCompat;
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
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-side simulation entrypoint. Physics runs only from {@link #onClientTick(Minecraft)};
 * renderers and mixins only read immutable {@link VoxelFrame} meshes produced here.
 */
public final class VoxelSwayClientRuntime {

    public static final double INV_SQRT2 = 0.7071067811865476;
    private static final Quaternionf ROT_Y_45 = Axis.YP.rotationDegrees(45.0f);

    /** Single main-thread baker shared across all tick-driven voxel services. */
    public static final GridBaker SHARED_BAKER = new GridBaker();

    private static final float[] WIND_SCRATCH = new float[3];
    private static final WorldPassBatch WORLD_BATCH = new WorldPassBatch();
    private static final StackedShellRenderer.ShellBatch SHELL_BATCH = new StackedShellRenderer.ShellBatch();
    private static final Matrix4f LAST_CAMERA_POSE = new Matrix4f();
    private static final Matrix3f LAST_CAMERA_NORMAL = new Matrix3f();
    private static volatile boolean hasCameraPose;
    private static double simTimeSec;
    private static double simAccumSec;
    private static long simTick;
    private static ClientLevel lastLevel;
    private static volatile int lastMainQuads;
    private static volatile int lastShadowQuads;
    private static volatile int lastBudgetDrops;

    /**
     * Reusable per-frame world render batch shared across world-space voxel services so
     * {@code RenderType.entitySolid(CubicRenderer.WHITE_TEXTURE)} is flushed once per render pass,
     * with midpoint+radius behind-camera culling, per-service quad budgets, and 45-deg Y rotation.
     */
    public static final class WorldPassBatch {
        public PoseStack poseStack;
        public PoseStack.Pose pose;
        public MultiBufferSource bufferSource;
        public RenderType renderType;
        public ClientLevel level;
        public Vec3 camPos;
        public boolean shadowPass;
        public boolean isNether;
        public RenderOptions renderOptions;
        private VertexConsumer vc;
        private float lookX;
        private float lookY;
        private float lookZ;
        private boolean cullBehind;
        private int totalQuadsSubmitted;
        private int serviceQuadsSubmitted;
        private int serviceQuadLimit;
        private int budgetDrops;

        void begin(PoseStack poseStack, MultiBufferSource bufferSource, RenderType rt,
                   ClientLevel level, Vec3 camPos,
                   float lookX, float lookY, float lookZ, boolean cullBehind,
                   boolean shadowPass, boolean isNether, RenderOptions renderOptions) {
            this.poseStack = poseStack;
            this.pose = poseStack.last();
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
            this.renderOptions = renderOptions;
            this.vc = null;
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

        /**
         * Midpoint + bounding-sphere visibility check so tall hanging columns or kelp are never
         * culled when looking down/up past their anchor end.
         */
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

        public void submit(VoxelFrame frame, int packedLight, float offX, float offY, float offZ) {
            submitInternal(frame, packedLight, offX, offY, offZ, false, false);
        }

        public void submitRotated45(VoxelFrame frame, int packedLight, float offX, float offY, float offZ) {
            submitInternal(frame, packedLight, offX, offY, offZ, true, false);
        }

        public void submitForce(VoxelFrame frame, int packedLight, float offX, float offY, float offZ,
                                boolean rotate45) {
            submitInternal(frame, packedLight, offX, offY, offZ, rotate45, true);
        }

        private void submitInternal(VoxelFrame frame, int packedLight,
                                    float offX, float offY, float offZ,
                                    boolean rotate45, boolean bypassBudget) {
            if (frame == null) {
                return;
            }
            int qc = shadowPass
                    ? (frame.hasShadow() ? frame.totalShadowQuadCount() : frame.totalQuadCount())
                    : frame.totalQuadCount();
            if (qc <= 0) {
                return;
            }
            if (!bypassBudget && serviceQuadsSubmitted >= serviceQuadLimit) {
                budgetDrops++;
                return;
            }
            if (vc == null) {
                vc = bufferSource.getBuffer(renderType);
            }
            poseStack.pushPose();
            try {
                if (rotate45) {
                    poseStack.translate(offX + 0.5f, offY, offZ + 0.5f);
                    poseStack.mulPose(ROT_Y_45);
                    poseStack.translate(-0.5f, 0.0f, -0.5f);
                } else {
                    poseStack.translate(offX, offY, offZ);
                }
                PoseStack.Pose shiftedPose = poseStack.last();
                if (shadowPass) {
                    CubicRenderer.emitShadowToConsumer(frame, shiftedPose, vc, renderOptions);
                } else {
                    CubicRenderer.emitToConsumer(frame, shiftedPose, vc, packedLight, renderOptions);
                }
            } finally {
                poseStack.popPose();
            }
            serviceQuadsSubmitted += qc;
            totalQuadsSubmitted += qc;
        }

        void flush() {
            if (vc != null && bufferSource instanceof MultiBufferSource.BufferSource bs) {
                bs.endBatch(renderType);
            }
            if (shadowPass) {
                lastShadowQuads = totalQuadsSubmitted;
            } else {
                lastMainQuads = totalQuadsSubmitted;
                lastBudgetDrops = budgetDrops;
            }
            this.vc = null;
            this.poseStack = null;
            this.pose = null;
            this.bufferSource = null;
            this.level = null;
            this.renderOptions = null;
        }
    }

    private VoxelSwayClientRuntime() {
    }

    public static void captureCameraPose(PoseStack poseStack) {
        if (!ShaderCompat.isShadowPass() && poseStack != null) {
            LAST_CAMERA_POSE.set(poseStack.last().pose());
            LAST_CAMERA_NORMAL.set(poseStack.last().normal());
            hasCameraPose = true;
        }
    }

    public static PoseStack createCameraAlignedPoseStack() {
        if (!hasCameraPose) {
            return null;
        }
        PoseStack ps = new PoseStack();
        ps.last().pose().set(LAST_CAMERA_POSE);
        ps.last().normal().set(LAST_CAMERA_NORMAL);
        return ps;
    }

    public static RenderOptions renderOptions(boolean isNether) {
        return RenderOptions.builder()
                .isNether(isNether)
                .vanillaDirectionalShade(VoxelSwayConfigState.vanillaShadeMode() == 1)
                .build();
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
        DynamicBlockRegistry.tickRetiring();
        int hz = VoxelSwayConfigState.simHz();
        if (hz == 20) {
            simAccumSec = 0.0;
            simTimeSec += 0.05;
            simTick++;
            stepServices(mc, level, 0.05);
            return;
        }
        double stepDt = 1.0 / hz;
        simAccumSec = Math.min(simAccumSec + 0.05, 0.05 + stepDt);
        while (simAccumSec + 1.0e-9 >= stepDt) {
            simAccumSec -= stepDt;
            simTimeSec += stepDt;
            simTick++;
            stepServices(mc, level, stepDt);
        }
    }

    private static void stepServices(Minecraft mc, ClientLevel level, double dt) {
        VoxBannerRegistry.tick(mc, level, simTimeSec, dt, simTick);
        VoxCaptainBannerService.tick(mc, level, simTimeSec, dt, simTick);
        VoxLeashSupport.tick(mc, level, simTimeSec, dt, simTick);
        VoxFishingService.tick(mc, level, simTimeSec, dt, simTick);
        VoxPendulumService.tick(mc, level, simTimeSec, dt, simTick);
        VoxCapeService.tick(mc, level, simTimeSec, dt, simTick);
        VoxHangingPlantService.tick(mc, level, simTimeSec, dt, simTick);
        VoxUnderwaterPlantService.tick(mc, level, simTimeSec, dt, simTick);
        VoxCobwebService.tick(mc, level, simTimeSec, dt, simTick);
        VoxFoliagePartingService.tick(mc, level, simTimeSec, dt, simTick);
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
     * Rebuilds terrain chunks when {@code static3dVoxelBlocks} is toggled so static chains,
     * hanging lanterns, and cross/flat plants switch cleanly between 3D and vanilla models.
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
            if (mc.levelRenderer != null) {
                mc.levelRenderer.allChanged();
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
        RenderType rt = RenderType.entitySolid(CubicRenderer.WHITE_TEXTURE);
        boolean shadowPass = ShaderCompat.isShadowPass();
        boolean isNether = level.dimension() == Level.NETHER;
        RenderOptions opts = renderOptions(isNether);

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
        batch.begin(levelPoseStack, bufferSource, rt, level, camPos,
                lookX, lookY, lookZ, cullBehind, shadowPass, isNether, opts);

        batch.beginService(Integer.MAX_VALUE, 10_000);
        VoxPendulumService.render(batch);

        batch.beginService(Integer.MAX_VALUE, 4_000);
        DynamicBlockRegistry.renderRetiring(batch);

        batch.flush();

        // Single-atlas stacked voxel shell pass for all resting/dynamic plants, vines, kelp, cobwebs.
        StackedShellRenderer.ShellBatch shellBatch = SHELL_BATCH;
        shellBatch.begin(levelPoseStack, bufferSource, shadowPass, isNether);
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
        hasCameraPose = false;
        SHARED_BAKER.trimPool();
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
        simAccumSec = 0.0;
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

    public static float[] sampleWind(ClientLevel level, double x, double y, double z, double timeSec,
                                     float skyLight01, float rain, float thunder, int dim) {
        float[] out = WIND_SCRATCH;
        WorldWind.DEFAULT.sampleInto(x, y, z, timeSec, skyLight01, rain, thunder, dim, out);
        float strength = VoxelSwayConfigState.windStrength();
        out[0] *= strength;
        out[1] *= strength;
        out[2] *= strength;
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
            return WindSampler.DIM_NETHER;
        }
        if (level.dimension() == Level.END) {
            return WindSampler.DIM_END;
        }
        return WindSampler.DIM_OVERWORLD;
    }

    public static boolean isIndoorWindless(ClientLevel level, BlockPos pos) {
        return level != null
                && pos != null
                && level.dimension() == Level.OVERWORLD
                && skyLight01(level, pos) <= (1.0f / 15.0f);
    }

    public static float skyLight01(ClientLevel level, BlockPos pos) {
        try {
            int sky = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, pos);
            return Math.max(0.0f, Math.min(1.0f, sky / 15.0f));
        } catch (Throwable ignored) {
            return 1.0f;
        }
    }

    // ---------- banner delegates ----------

    public static VoxelFrame getReadyBannerFrame(BlockPos pos) {
        return VoxBannerRegistry.getReadyBannerFrame(pos);
    }

    public static VoxelFrame getReadyBannerShadowFrame(BlockPos pos) {
        return VoxBannerRegistry.getReadyBannerShadowFrame(pos);
    }

    public static void registerSeenBanner(BlockPos pos) {
        VoxBannerRegistry.registerSeenBanner(pos);
    }
}
