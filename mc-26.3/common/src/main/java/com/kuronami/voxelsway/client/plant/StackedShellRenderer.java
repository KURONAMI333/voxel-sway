package com.kuronami.voxelsway.client.plant;

import com.kuronami.cubic.client.v1.ShaderCompat;
import com.kuronami.voxelsway.VoxelSwayConstants;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder.ShellPlate;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared single-atlas renderer for resting stacked voxel shells and 16-band {@code 1/16}-voxel
 * staircase-shifted dynamic plants, vines, underwater flora, and cobwebs (MC 26.3).
 */
public final class StackedShellRenderer {

    private static final float VOXEL = 1.0f / 16.0f;
    private static final int BANDS = 16;
    private static final int COBWEB_U_BANDS = 4;
    private static final int COBWEB_V_BANDS = 8;

    private static final AtomicBoolean IRIS_REGISTER_ATTEMPTED = new AtomicBoolean(false);
    private static volatile boolean irisPipelineAssigned;

    private static final RenderPipeline SHELL_PIPELINE = RenderPipeline.builder()
            .withLocation(VoxelSwayConstants.id("pipeline/voxel_sway_shell_cutout"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.FOG)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withBindGroupLayout(BindGroupLayouts.LIGHTING)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER2)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER1)
            .withVertexShader("core/entity")
            .withFragmentShader("core/entity")
            .withVertexBinding(0, DefaultVertexFormat.ENTITY)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withShaderDefine("ALPHA_CUTOUT", 0.1F)
            .withShaderDefine("PER_FACE_LIGHTING")
            .withCull(true)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .build();

    private static final RenderSetup SHELL_RENDER_SETUP = RenderSetup.builder(SHELL_PIPELINE)
            .withTexture("Sampler0", TextureAtlas.LOCATION_BLOCKS)
            .useLightmap()
            .useOverlay()
            .affectsCrumbling()
            .createRenderSetup();

    private static volatile RenderType shellRenderType;

    public static RenderPipeline shellPipeline() {
        return SHELL_PIPELINE;
    }

    public static RenderSetup shellRenderSetup() {
        return SHELL_RENDER_SETUP;
    }

    public static void registerRenderType(RenderType renderType) {
        if (renderType != null) {
            shellRenderType = renderType;
        }
        registerIrisPipelineIfPresent();
    }

    /**
     * Registers {@link #SHELL_PIPELINE} once with Iris ({@code IrisApi.assignPipeline} and, when
     * available, {@code assignPipelineShadow}) via reflection so custom stacked-shell draws are
     * mapped under Iris shaderpacks instead of being skipped. Safe no-op when Iris is absent.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void registerIrisPipelineIfPresent() {
        if (!IRIS_REGISTER_ATTEMPTED.compareAndSet(false, true)) {
            return;
        }
        try {
            Class<?> irisApiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object api = irisApiClass.getMethod("getInstance").invoke(null);
            if (api == null) {
                return;
            }
            Class<?> programClass = Class.forName("net.irisshaders.iris.api.v0.IrisProgram");
            Object entitiesProgram = Enum.valueOf((Class<? extends Enum>) programClass, "ENTITIES");
            Method assignPipeline = irisApiClass.getMethod("assignPipeline", RenderPipeline.class, programClass);
            try {
                assignPipeline.invoke(api, SHELL_PIPELINE, entitiesProgram);
                irisPipelineAssigned = true;
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause instanceof IllegalStateException) {
                    irisPipelineAssigned = true;
                    VoxelSwayConstants.LOGGER.debug(
                            "Iris SHELL_PIPELINE already registered: {}", cause.getMessage());
                } else {
                    VoxelSwayConstants.LOGGER.warn(
                            "Failed to assign Iris pipeline for SHELL_PIPELINE; falling back to entityCutout under shaders: {}",
                            cause != null ? cause.toString() : ite.toString());
                    return;
                }
            }

            try {
                Class<?> shadowProgramClass = Class.forName("net.irisshaders.iris.api.v0.IrisShadowProgram");
                Object shadowEntities = Enum.valueOf((Class<? extends Enum>) shadowProgramClass, "SHADOW_ENTITIES");
                Method assignShadow = irisApiClass.getMethod(
                        "assignPipelineShadow", RenderPipeline.class, shadowProgramClass);
                assignShadow.invoke(api, SHELL_PIPELINE, shadowEntities);
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause instanceof IllegalStateException) {
                    VoxelSwayConstants.LOGGER.debug(
                            "Iris shadow pipeline already registered for SHELL_PIPELINE: {}", cause.getMessage());
                } else {
                    VoxelSwayConstants.LOGGER.warn(
                            "Failed to assign Iris shadow pipeline for SHELL_PIPELINE (main pipeline remains assigned): {}",
                            cause != null ? cause.toString() : ite.toString());
                }
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalArgumentException ex) {
                VoxelSwayConstants.LOGGER.debug(
                        "Iris shadow pipeline API unavailable on this Iris version (main pipeline remains assigned): {}",
                        ex.toString());
            } catch (Throwable t) {
                VoxelSwayConstants.LOGGER.warn(
                        "Unexpected error registering Iris shadow pipeline for SHELL_PIPELINE (main pipeline remains assigned): {}",
                        t.toString());
            }
        } catch (ClassNotFoundException ignored) {
            irisPipelineAssigned = false;
        } catch (Throwable t) {
            irisPipelineAssigned = false;
            VoxelSwayConstants.LOGGER.warn(
                    "Failed to register SHELL_PIPELINE with IrisApi; falling back to entityCutout under shaders: {}",
                    t.toString());
        }
    }

    public static boolean isIrisPipelineAssigned() {
        return irisPipelineAssigned;
    }

    private static RenderType resolvedRenderType() {
        if (ShaderCompat.isShaderPackInUse() && !irisPipelineAssigned) {
            return RenderTypes.entityCutout(TextureAtlas.LOCATION_BLOCKS);
        }
        RenderType rt = shellRenderType;
        return rt != null ? rt : RenderTypes.entityCutout(TextureAtlas.LOCATION_BLOCKS);
    }

    /**
     * Reusable per-frame batch that accumulates quad vertices for all stacked-shell plant draws
     * and submits a single immutable snapshot per frame to {@link SubmitNodeCollector#submitCustomGeometry}.
     */
    public static final class ShellBatch {
        public PoseStack poseStack;
        public SubmitNodeCollector collector;
        public boolean shadowPass;
        public boolean isNether;
        public boolean static3dActive;
        public int quadsSubmitted;

        final int[] bandQx = new int[BANDS];
        final int[] bandQz = new int[BANDS];

        private float[] posUv = new float[1024 * 5];
        private int[] colorLight = new int[1024 * 2];
        private int vertexCount;

        public void begin(PoseStack poseStack, SubmitNodeCollector collector,
                          boolean shadowPass, boolean isNether) {
            this.poseStack = poseStack;
            this.collector = collector;
            this.shadowPass = shadowPass;
            this.isNether = isNether;
            this.static3dActive = VoxelSwayConfigState.isStatic3dVoxelBlocksActive();
            this.quadsSubmitted = 0;
            this.vertexCount = 0;
        }

        void pushVertex(float x, float y, float z, float u, float v, int packedRgb, int packedLight) {
            int idx = vertexCount;
            if (idx * 5 + 5 > posUv.length) {
                posUv = Arrays.copyOf(posUv, posUv.length * 2);
                colorLight = Arrays.copyOf(colorLight, colorLight.length * 2);
            }
            int p = idx * 5;
            posUv[p] = x;
            posUv[p + 1] = y;
            posUv[p + 2] = z;
            posUv[p + 3] = u;
            posUv[p + 4] = v;
            int c = idx * 2;
            colorLight[c] = packedRgb;
            colorLight[c + 1] = packedLight;
            vertexCount = idx + 1;
        }

        public void flush() {
            if (vertexCount > 0 && collector != null && poseStack != null) {
                final int count = vertexCount;
                final float[] puv = Arrays.copyOf(posUv, count * 5);
                final int[] cl = Arrays.copyOf(colorLight, count * 2);
                final RenderType renderType = resolvedRenderType();
                final boolean emitTriangles = renderType == shellRenderType;
                collector.submitCustomGeometry(poseStack, renderType, (pose, vc) -> {
                    if (emitTriangles) {
                        for (int base = 0; base + 3 < count; base += 4) {
                            emitBatchVertex(vc, pose, puv, cl, base);
                            emitBatchVertex(vc, pose, puv, cl, base + 1);
                            emitBatchVertex(vc, pose, puv, cl, base + 2);
                            emitBatchVertex(vc, pose, puv, cl, base);
                            emitBatchVertex(vc, pose, puv, cl, base + 2);
                            emitBatchVertex(vc, pose, puv, cl, base + 3);
                        }
                    } else {
                        for (int i = 0; i < count; i++) {
                            emitBatchVertex(vc, pose, puv, cl, i);
                        }
                    }
                });
            }
            vertexCount = 0;
            poseStack = null;
            collector = null;
        }

        private static void emitBatchVertex(VertexConsumer vc, PoseStack.Pose pose,
                                            float[] puv, int[] cl, int idx) {
            int p = idx * 5;
            int c = idx * 2;
            int rgb = cl[c];
            int r = (rgb >>> 16) & 0xFF;
            int g = (rgb >>> 8) & 0xFF;
            int b = rgb & 0xFF;
            vc.addVertex(pose, puv[p], puv[p + 1], puv[p + 2])
                    .setColor(r, g, b, 255)
                    .setUv(puv[p + 3], puv[p + 4])
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(cl[c + 1])
                    .setNormal(pose, 0.0f, 1.0f, 0.0f);
        }
    }

    private StackedShellRenderer() {
    }

    public static void emitResting(ShellBatch batch, BlockState state,
                                   float offX, float offY, float offZ,
                                   int tintRgb, int packedLight, boolean cameraInside) {
        ShellPlate[] plates = StaticVoxelShellBuilder.getCachedPlates(state);
        if (plates == null || plates.length == 0) {
            return;
        }
        int light = batch.shadowPass ? LightCoordsUtil.FULL_BRIGHT : packedLight;
        boolean outerOnly = batch.shadowPass || cameraInside;
        boolean useShell = batch.static3dActive;

        for (int p = 0; p < plates.length; p++) {
            ShellPlate pl = plates[p];
            emitPlateBand(batch, pl, 0.0f, 1.0f, offX, offY, offZ, 0.0f, 0.0f, 1.0f,
                    0.0f, tintRgb, light, outerOnly, useShell);
        }
    }

    public static void emitSteppedSingle(ShellBatch batch, BlockState state,
                                         float offX, float offY, float offZ,
                                         double tiltX, double tiltZ,
                                         int tintRgb, int packedLight, boolean cameraInside) {
        ShellPlate[] plates = StaticVoxelShellBuilder.getCachedPlates(state);
        if (plates == null || plates.length == 0) {
            return;
        }
        double tiltSq = tiltX * tiltX + tiltZ * tiltZ;
        if (tiltSq < 1.0e-7) {
            emitResting(batch, state, offX, offY, offZ, tintRgb, packedLight, cameraInside);
            return;
        }
        float yScale = (float) Math.sqrt(Math.max(0.45, 1.0 - 0.45 * tiltSq));
        int light = batch.shadowPass ? LightCoordsUtil.FULL_BRIGHT : packedLight;
        boolean outerOnly = batch.shadowPass || cameraInside;
        boolean useShell = batch.static3dActive;

        for (int b = 0; b < BANDS; b++) {
            double h = (b + 0.5) / BANDS;
            double bend = h * h;
            batch.bandQx[b] = (int) Math.round(tiltX * bend * 16.0);
            batch.bandQz[b] = (int) Math.round(tiltZ * bend * 16.0);
        }

        emitMergedVerticalBands(batch, plates, offX, offY, offZ, yScale, 0.0f,
                tintRgb, light, outerOnly, useShell);
    }

    public static void emitSteppedSegment(ShellBatch batch, BlockState state,
                                          float anchorOffX, float anchorOffY, float anchorOffZ,
                                          double tipOffsetX, double tipOffsetZ,
                                          float yCompression, int segIndex, int totalLen,
                                          boolean ceilingHung, boolean wallPinned,
                                          int tintRgb, int packedLight, boolean cameraInside) {
        ShellPlate[] plates = StaticVoxelShellBuilder.getCachedPlates(state);
        if (plates == null || plates.length == 0) {
            return;
        }
        float segBaseY = ceilingHung
                ? (anchorOffY - (segIndex + 1) * yCompression)
                : (anchorOffY + segIndex * yCompression);
        if (wallPinned || (tipOffsetX * tipOffsetX + tipOffsetZ * tipOffsetZ) < 1.0e-7) {
            emitResting(batch, state, anchorOffX, segBaseY, anchorOffZ, tintRgb, packedLight, cameraInside);
            return;
        }

        int len = Math.max(1, totalLen);
        int light = batch.shadowPass ? LightCoordsUtil.FULL_BRIGHT : packedLight;
        boolean outerOnly = batch.shadowPass || cameraInside;
        boolean useShell = batch.static3dActive;

        for (int b = 0; b < BANDS; b++) {
            double yLocal = (b + 0.5) / BANDS;
            double hFromAnchor = ceilingHung ? (1.0 - yLocal) : yLocal;
            double s = Math.max(0.0, Math.min(1.0, (segIndex + hFromAnchor) / (double) len));
            double bend = 0.35 * s + 0.65 * s * s;
            batch.bandQx[b] = (int) Math.round(tipOffsetX * bend * 16.0);
            batch.bandQz[b] = (int) Math.round(tipOffsetZ * bend * 16.0);
        }

        emitMergedVerticalBands(batch, plates, anchorOffX, segBaseY, anchorOffZ, yCompression, 0.0f,
                tintRgb, light, outerOnly, useShell);
    }

    public static void emitSteppedCobweb(ShellBatch batch, BlockState state,
                                         float offX, float offY, float offZ,
                                         double sagX, double sagY, double sagZ,
                                         int packedLight, boolean cameraInside) {
        ShellPlate[] plates = StaticVoxelShellBuilder.getCachedPlates(state);
        if (plates == null || plates.length == 0) {
            return;
        }
        int peakQx = (int) Math.round(sagX * 16.0);
        int peakQy = (int) Math.round(sagY * 16.0);
        int peakQz = (int) Math.round(sagZ * 16.0);
        if (peakQx == 0 && peakQy == 0 && peakQz == 0) {
            emitResting(batch, state, offX, offY, offZ, -1, packedLight, cameraInside);
            return;
        }

        int light = batch.shadowPass ? LightCoordsUtil.FULL_BRIGHT : packedLight;
        boolean outerOnly = batch.shadowPass || cameraInside;
        boolean useShell = batch.static3dActive;

        for (int p = 0; p < plates.length; p++) {
            ShellPlate pl = plates[p];
            for (int vb = 0; vb < COBWEB_V_BANDS; vb++) {
                float s0 = vb / (float) COBWEB_V_BANDS;
                float s1 = (vb + 1) / (float) COBWEB_V_BANDS;
                double sinV0 = Math.sin(Math.PI * s0);
                double sinV1 = Math.sin(Math.PI * s1);
                for (int ub = 0; ub < COBWEB_U_BANDS; ub++) {
                    float u0 = ub / (float) COBWEB_U_BANDS;
                    float u1 = (ub + 1) / (float) COBWEB_U_BANDS;
                    double sinU0 = Math.sin(Math.PI * u0);
                    double sinU1 = Math.sin(Math.PI * u1);
                    double wLB = sinU0 * sinV0;
                    double wRB = sinU1 * sinV0;
                    double wLT = sinU0 * sinV1;
                    double wRT = sinU1 * sinV1;
                    emitPlatePatchDeformed(batch, pl, u0, u1, s0, s1,
                            offX, offY, offZ,
                            Math.round(sagX * wLB * 16.0) * VOXEL, Math.round(sagY * wLB * 16.0) * VOXEL, Math.round(sagZ * wLB * 16.0) * VOXEL,
                            Math.round(sagX * wRB * 16.0) * VOXEL, Math.round(sagY * wRB * 16.0) * VOXEL, Math.round(sagZ * wRB * 16.0) * VOXEL,
                            Math.round(sagX * wLT * 16.0) * VOXEL, Math.round(sagY * wLT * 16.0) * VOXEL, Math.round(sagZ * wLT * 16.0) * VOXEL,
                            Math.round(sagX * wRT * 16.0) * VOXEL, Math.round(sagY * wRT * 16.0) * VOXEL, Math.round(sagZ * wRT * 16.0) * VOXEL,
                            -1, light, outerOnly, useShell);
                }
            }
        }
    }

    private static void emitMergedVerticalBands(ShellBatch batch, ShellPlate[] plates,
                                                float offX, float offY, float offZ,
                                                float yScale, float yAnchorOffset,
                                                int tintRgb, int packedLight,
                                                boolean outerOnly, boolean useShell) {
        for (int p = 0; p < plates.length; p++) {
            ShellPlate pl = plates[p];
            if (!pl.verticalRect()) {
                int refBand = pl.minY() > 0.5f ? (BANDS - 1) : (BANDS / 2);
                float dx = batch.bandQx[refBand] * VOXEL;
                float dz = batch.bandQz[refBand] * VOXEL;
                emitPlateBand(batch, pl, 0.0f, 1.0f, offX, offY, offZ, dx, dz, yScale,
                        yAnchorOffset, tintRgb, packedLight, outerOnly, useShell);
                continue;
            }
            int runStart = 0;
            while (runStart < BANDS) {
                int qx = batch.bandQx[runStart];
                int qz = batch.bandQz[runStart];
                int runEnd = runStart + 1;
                while (runEnd < BANDS && batch.bandQx[runEnd] == qx && batch.bandQz[runEnd] == qz) {
                    runEnd++;
                }
                float s0 = runStart / (float) BANDS;
                float s1 = runEnd / (float) BANDS;
                emitPlateBand(batch, pl, s0, s1, offX, offY, offZ,
                        qx * VOXEL, qz * VOXEL, yScale, yAnchorOffset,
                        tintRgb, packedLight, outerOnly, useShell);
                runStart = runEnd;
            }
        }
    }

    private static void emitPlateBand(ShellBatch batch, ShellPlate pl,
                                      float s0, float s1,
                                      float offX, float offY, float offZ,
                                      float shiftX, float shiftZ, float yScale, float yAnchorOffset,
                                      int tintRgb, int packedLight,
                                      boolean outerOnly, boolean useShell) {
        float lbx = lerp(pl.bx0(), pl.tx0(), s0) + offX + shiftX;
        float lby = lerp(pl.by0(), pl.ty0(), s0) * yScale + offY + yAnchorOffset;
        float lbz = lerp(pl.bz0(), pl.tz0(), s0) + offZ + shiftZ;
        float lbu = lerp(pl.bu0(), pl.tu0(), s0);
        float lbv = lerp(pl.bv0(), pl.tv0(), s0);

        float rbx = lerp(pl.bx1(), pl.tx1(), s0) + offX + shiftX;
        float rby = lerp(pl.by1(), pl.ty1(), s0) * yScale + offY + yAnchorOffset;
        float rbz = lerp(pl.bz1(), pl.tz1(), s0) + offZ + shiftZ;
        float rbu = lerp(pl.bu1(), pl.tu1(), s0);
        float rbv = lerp(pl.bv1(), pl.tv1(), s0);

        float ltx = lerp(pl.bx0(), pl.tx0(), s1) + offX + shiftX;
        float lty = lerp(pl.by0(), pl.ty0(), s1) * yScale + offY + yAnchorOffset;
        float ltz = lerp(pl.bz0(), pl.tz0(), s1) + offZ + shiftZ;
        float ltu = lerp(pl.bu0(), pl.tu0(), s1);
        float ltv = lerp(pl.bv0(), pl.tv0(), s1);

        float rtx = lerp(pl.bx1(), pl.tx1(), s1) + offX + shiftX;
        float rty = lerp(pl.by1(), pl.ty1(), s1) * yScale + offY + yAnchorOffset;
        float rtz = lerp(pl.bz1(), pl.tz1(), s1) + offZ + shiftZ;
        float rtu = lerp(pl.bu1(), pl.tu1(), s1);
        float rtv = lerp(pl.bv1(), pl.tv1(), s1);

        emitStackedLayers(batch, pl,
                ltx, lty, ltz, ltu, ltv,
                lbx, lby, lbz, lbu, lbv,
                rbx, rby, rbz, rbu, rbv,
                rtx, rty, rtz, rtu, rtv,
                tintRgb, packedLight, outerOnly, useShell);
    }

    private static void emitPlatePatchDeformed(ShellBatch batch, ShellPlate pl,
                                               float u0, float u1, float s0, float s1,
                                               float offX, float offY, float offZ,
                                               float lbDx, float lbDy, float lbDz,
                                               float rbDx, float rbDy, float rbDz,
                                               float ltDx, float ltDy, float ltDz,
                                               float rtDx, float rtDy, float rtDz,
                                               int tintRgb, int packedLight,
                                               boolean outerOnly, boolean useShell) {
        float lbx = bilerp(pl.bx0(), pl.bx1(), pl.tx0(), pl.tx1(), u0, s0) + offX + lbDx;
        float lby = bilerp(pl.by0(), pl.by1(), pl.ty0(), pl.ty1(), u0, s0) + offY + lbDy;
        float lbz = bilerp(pl.bz0(), pl.bz1(), pl.tz0(), pl.tz1(), u0, s0) + offZ + lbDz;
        float lbu = bilerp(pl.bu0(), pl.bu1(), pl.tu0(), pl.tu1(), u0, s0);
        float lbv = bilerp(pl.bv0(), pl.bv1(), pl.tv0(), pl.tv1(), u0, s0);

        float rbx = bilerp(pl.bx0(), pl.bx1(), pl.tx0(), pl.tx1(), u1, s0) + offX + rbDx;
        float rby = bilerp(pl.by0(), pl.by1(), pl.ty0(), pl.ty1(), u1, s0) + offY + rbDy;
        float rbz = bilerp(pl.bz0(), pl.bz1(), pl.tz0(), pl.tz1(), u1, s0) + offZ + rbDz;
        float rbu = bilerp(pl.bu0(), pl.bu1(), pl.tu0(), pl.tu1(), u1, s0);
        float rbv = bilerp(pl.bv0(), pl.bv1(), pl.tv0(), pl.tv1(), u1, s0);

        float ltx = bilerp(pl.bx0(), pl.bx1(), pl.tx0(), pl.tx1(), u0, s1) + offX + ltDx;
        float lty = bilerp(pl.by0(), pl.by1(), pl.ty0(), pl.ty1(), u0, s1) + offY + ltDy;
        float ltz = bilerp(pl.bz0(), pl.bz1(), pl.tz0(), pl.tz1(), u0, s1) + offZ + ltDz;
        float ltu = bilerp(pl.bu0(), pl.bu1(), pl.tu0(), pl.tu1(), u0, s1);
        float ltv = bilerp(pl.bv0(), pl.bv1(), pl.tv0(), pl.tv1(), u0, s1);

        float rtx = bilerp(pl.bx0(), pl.bx1(), pl.tx0(), pl.tx1(), u1, s1) + offX + rtDx;
        float rty = bilerp(pl.by0(), pl.by1(), pl.ty0(), pl.ty1(), u1, s1) + offY + rtDy;
        float rtz = bilerp(pl.bz0(), pl.bz1(), pl.tz0(), pl.tz1(), u1, s1) + offZ + rtDz;
        float rtu = bilerp(pl.bu0(), pl.bu1(), pl.tu0(), pl.tu1(), u1, s1);
        float rtv = bilerp(pl.bv0(), pl.bv1(), pl.tv0(), pl.tv1(), u1, s1);

        emitStackedLayers(batch, pl,
                ltx, lty, ltz, ltu, ltv,
                lbx, lby, lbz, lbu, lbv,
                rbx, rby, rbz, rbu, rbv,
                rtx, rty, rtz, rtu, rtv,
                tintRgb, packedLight, outerOnly, useShell);
    }

    private static void emitStackedLayers(ShellBatch batch, ShellPlate pl,
                                          float x0, float y0, float z0, float u0, float v0,
                                          float x1, float y1, float z1, float u1, float v1,
                                          float x2, float y2, float z2, float u2, float v2,
                                          float x3, float y3, float z3, float u3, float v3,
                                          int tintRgb, int packedLight,
                                          boolean outerOnly, boolean useShell) {
        int baseR = 255;
        int baseG = 255;
        int baseB = 255;
        if (!batch.shadowPass && pl.tintIndex() >= 0 && tintRgb != -1) {
            baseR = (tintRgb >>> 16) & 0xFF;
            baseG = (tintRgb >>> 8) & 0xFF;
            baseB = tintRgb & 0xFF;
        }

        if (!useShell) {
            int rgb = packRgb(baseR, baseG, baseB);
            emitFrontQuad(batch, x0, y0, z0, u0, v0, x1, y1, z1, u1, v1,
                    x2, y2, z2, u2, v2, x3, y3, z3, u3, v3, rgb, packedLight);
            emitBackQuad(batch, x0, y0, z0, u0, v0, x1, y1, z1, u1, v1,
                    x2, y2, z2, u2, v2, x3, y3, z3, u3, v3, rgb, packedLight);
            batch.quadsSubmitted += 2;
            return;
        }

        float[] offsets = StaticVoxelShellBuilder.layerOffsets();
        float nx = pl.nx();
        float ny = pl.ny();
        float nz = pl.nz();

        float outerShade = pl.outerShade() ? vanillaDirShade(pl.facing(), batch.isNether) : 1.0f;
        int outRgb = packRgb(scaleColor(baseR, outerShade), scaleColor(baseG, outerShade), scaleColor(baseB, outerShade));

        float dFront = offsets[0];
        emitFrontQuad(batch,
                x0 + nx * dFront, y0 + ny * dFront, z0 + nz * dFront, u0, v0,
                x1 + nx * dFront, y1 + ny * dFront, z1 + nz * dFront, u1, v1,
                x2 + nx * dFront, y2 + ny * dFront, z2 + nz * dFront, u2, v2,
                x3 + nx * dFront, y3 + ny * dFront, z3 + nz * dFront, u3, v3,
                outRgb, packedLight);
        batch.quadsSubmitted++;

        if (!outerOnly) {
            float inShade = vanillaDirShade(pl.facing(), batch.isNether);
            int inRgb = packRgb(scaleColor(baseR, inShade), scaleColor(baseG, inShade), scaleColor(baseB, inShade));
            for (int l = 1; l < offsets.length - 1; l++) {
                float d = offsets[l];
                float dx = nx * d;
                float dy = ny * d;
                float dz = nz * d;
                emitFrontQuad(batch,
                        x0 + dx, y0 + dy, z0 + dz, u0, v0,
                        x1 + dx, y1 + dy, z1 + dz, u1, v1,
                        x2 + dx, y2 + dy, z2 + dz, u2, v2,
                        x3 + dx, y3 + dy, z3 + dz, u3, v3,
                        inRgb, packedLight);
                emitBackQuad(batch,
                        x0 + dx, y0 + dy, z0 + dz, u0, v0,
                        x1 + dx, y1 + dy, z1 + dz, u1, v1,
                        x2 + dx, y2 + dy, z2 + dz, u2, v2,
                        x3 + dx, y3 + dy, z3 + dz, u3, v3,
                        inRgb, packedLight);
                batch.quadsSubmitted += 2;
            }
        }

        float dBack = offsets[offsets.length - 1];
        emitBackQuad(batch,
                x0 + nx * dBack, y0 + ny * dBack, z0 + nz * dBack, u0, v0,
                x1 + nx * dBack, y1 + ny * dBack, z1 + nz * dBack, u1, v1,
                x2 + nx * dBack, y2 + ny * dBack, z2 + nz * dBack, u2, v2,
                x3 + nx * dBack, y3 + ny * dBack, z3 + nz * dBack, u3, v3,
                outRgb, packedLight);
        batch.quadsSubmitted++;
    }

    private static void emitFrontQuad(ShellBatch batch,
                                      float x0, float y0, float z0, float u0, float v0,
                                      float x1, float y1, float z1, float u1, float v1,
                                      float x2, float y2, float z2, float u2, float v2,
                                      float x3, float y3, float z3, float u3, float v3,
                                      int packedRgb, int packedLight) {
        batch.pushVertex(x0, y0, z0, u0, v0, packedRgb, packedLight);
        batch.pushVertex(x1, y1, z1, u1, v1, packedRgb, packedLight);
        batch.pushVertex(x2, y2, z2, u2, v2, packedRgb, packedLight);
        batch.pushVertex(x3, y3, z3, u3, v3, packedRgb, packedLight);
    }

    private static void emitBackQuad(ShellBatch batch,
                                     float x0, float y0, float z0, float u0, float v0,
                                     float x1, float y1, float z1, float u1, float v1,
                                     float x2, float y2, float z2, float u2, float v2,
                                     float x3, float y3, float z3, float u3, float v3,
                                     int packedRgb, int packedLight) {
        batch.pushVertex(x3, y3, z3, u3, v3, packedRgb, packedLight);
        batch.pushVertex(x2, y2, z2, u2, v2, packedRgb, packedLight);
        batch.pushVertex(x1, y1, z1, u1, v1, packedRgb, packedLight);
        batch.pushVertex(x0, y0, z0, u0, v0, packedRgb, packedLight);
    }

    private static int packRgb(int r, int g, int b) {
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static float vanillaDirShade(Direction dir, boolean isNether) {
        if (dir == null) {
            return 0.8f;
        }
        float shade = switch (dir) {
            case DOWN -> 0.5f;
            case UP -> 1.0f;
            case NORTH, SOUTH -> 0.8f;
            case WEST, EAST -> 0.6f;
        };
        if (isNether && (dir == Direction.UP || dir == Direction.DOWN)) {
            shade = 0.9f;
        }
        return shade;
    }

    private static int scaleColor(int c, float scale) {
        int v = Math.round(c * scale);
        return v < 0 ? 0 : Math.min(255, v);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float bilerp(float b0, float b1, float t0, float t1, float u, float s) {
        float bot = b0 + (b1 - b0) * u;
        float top = t0 + (t1 - t0) * u;
        return bot + (top - bot) * s;
    }
}
