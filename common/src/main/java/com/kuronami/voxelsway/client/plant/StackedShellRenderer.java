package com.kuronami.voxelsway.client.plant;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder.ShellPlate;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared single-atlas renderer for resting stacked voxel shells and 16-band {@code 1/16}-voxel
 * staircase-shifted dynamic plants, vines, underwater flora, and cobwebs.
 *
 * <p>Uses {@link InventoryMenu#BLOCK_ATLAS} with {@link RenderType#entityCutout} so every plant
 * category batches into a single draw call while keeping exact vanilla UVs, animated textures
 * (kelp/seagrass), biome tinting, and brightness parity with static terrain chunks.</p>
 */
public final class StackedShellRenderer {

    private static final float VOXEL = 1.0f / 16.0f;
    private static final int BANDS = 16;
    private static final int COBWEB_U_BANDS = 4;
    private static final int COBWEB_V_BANDS = 8;

    /**
     * Triangle-mode entity-cutout {@link RenderType} bound to {@link InventoryMenu#BLOCK_ATLAS}.
     * Emitting 2 triangles per quad preserves our explicit upward {@code (0,+1,0)} vertex normal
     * under Iris shaders (whereas Iris's quad path overwrites custom normals with geometric face
     * normals, darkening sun-away faces of foliage inside the resting ring).
     */
    private static final class ShellRenderType extends RenderType {
        private static final RenderType BASE = RenderType.entityCutout(InventoryMenu.BLOCK_ATLAS);
        private static final RenderType BLOCK_ATLAS_SHELL = new ShellRenderType();

        private ShellRenderType() {
            super(
                    "voxel_sway_shell_cutout",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.TRIANGLES,
                    262144,
                    true,
                    false,
                    BASE::setupRenderState,
                    BASE::clearRenderState);
        }
    }

    /**
     * Reusable per-frame batch for all stacked-shell plant draws on {@link InventoryMenu#BLOCK_ATLAS}.
     */
    public static final class ShellBatch {
        public PoseStack.Pose pose;
        public MultiBufferSource bufferSource;
        public RenderType renderType;
        public VertexConsumer vc;
        public boolean shadowPass;
        public boolean isNether;
        public boolean static3dActive;
        public int quadsSubmitted;
        final int[] bandQx = new int[BANDS];
        final int[] bandQz = new int[BANDS];

        public void begin(PoseStack poseStack, MultiBufferSource bufferSource,
                          boolean shadowPass, boolean isNether) {
            this.pose = poseStack.last();
            this.bufferSource = bufferSource;
            this.renderType = ShellRenderType.BLOCK_ATLAS_SHELL;
            this.vc = null;
            this.shadowPass = shadowPass;
            this.isNether = isNether;
            this.static3dActive = VoxelSwayConfigState.isStatic3dVoxelBlocksActive();
            this.quadsSubmitted = 0;
        }

        public VertexConsumer consumer() {
            if (vc == null) {
                vc = bufferSource.getBuffer(renderType);
            }
            return vc;
        }

        public void flush() {
            if (vc != null && bufferSource instanceof MultiBufferSource.BufferSource bs) {
                bs.endBatch(renderType);
            }
            vc = null;
            pose = null;
            bufferSource = null;
        }
    }

    private StackedShellRenderer() {
    }

    /**
     * Emits a resting (zero-displacement) stacked voxel shell matching the static terrain model
     * identically. When {@code cameraInside} or {@code batch.shadowPass} is true, collapses to
     * outer 2 faces only.
     */
    public static void emitResting(ShellBatch batch, BlockState state,
                                   float offX, float offY, float offZ,
                                   int tintRgb, int packedLight, boolean cameraInside) {
        ShellPlate[] plates = StaticVoxelShellBuilder.getCachedPlates(state);
        if (plates == null || plates.length == 0) {
            return;
        }
        int light = batch.shadowPass ? LightTexture.FULL_BRIGHT : packedLight;
        boolean outerOnly = batch.shadowPass || cameraInside;
        boolean useShell = batch.static3dActive;

        for (int p = 0; p < plates.length; p++) {
            ShellPlate pl = plates[p];
            emitPlateBand(batch, pl, 0.0f, 1.0f, offX, offY, offZ, 0.0f, 0.0f, 1.0f,
                    0.0f, tintRgb, light, outerOnly, useShell);
        }
    }

    /**
     * Emits a single-block ground plant/crop with quadratic bend {@code h * h} quantized to
     * {@code 1/16}-voxel staircase steps along 16 vertical bands (adjacent identical steps are
     * automatically greedy-merged).
     */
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
        int light = batch.shadowPass ? LightTexture.FULL_BRIGHT : packedLight;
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

    /**
     * Emits one block segment of a multi-block column (double plants, sugar cane, cave/weeping/
     * twisting vines, hanging roots, kelp, tall seagrass) using a continuous global curve
     * {@code f(s) = 0.35 * s + 0.65 * s^2} quantized to {@code 1/16}-voxel steps.
     *
     * @param segIndex    0-based segment index measured from the anchor end
     * @param totalLen    total column length in blocks
     * @param ceilingHung true for downward-hanging columns (anchor at top), false for upward plants
     * @param wallPinned  if true, emits with zero sway (still in exact stacked voxel shell)
     */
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
        int light = batch.shadowPass ? LightTexture.FULL_BRIGHT : packedLight;
        boolean outerOnly = batch.shadowPass || cameraInside;
        boolean useShell = batch.static3dActive;

        for (int b = 0; b < BANDS; b++) {
            // b = 0 is bottom of this block, b = 15 is top of this block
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

    /**
     * Emits a 4-corner-pinned cobweb block with {@code sin(PI*u)*sin(PI*v)} sag quantized to
     * {@code 1/16}-voxel steps. When sag is sub-voxel, emits the exact resting stacked shell
     * (12..16 quads) with zero subdivision overhead.
     */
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

        int light = batch.shadowPass ? LightTexture.FULL_BRIGHT : packedLight;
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
                    // Shared quantized corner offsets so adjacent patches join seamlessly with zero cracks.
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
        int[] bandQx = batch.bandQx;
        int[] bandQz = batch.bandQz;
        for (int p = 0; p < plates.length; p++) {
            ShellPlate pl = plates[p];
            if (!pl.verticalRect()) {
                // Non-vertical plate (e.g. horizontal vine UP face or tilted sunflower head):
                // shift rigidly by the top/mid band displacement so it never shears apart.
                int refBand = pl.minY() > 0.5f ? (BANDS - 1) : (BANDS / 2);
                float dx = bandQx[refBand] * VOXEL;
                float dz = bandQz[refBand] * VOXEL;
                emitPlateBand(batch, pl, 0.0f, 1.0f, offX, offY, offZ, dx, dz, yScale,
                        yAnchorOffset, tintRgb, packedLight, outerOnly, useShell);
                continue;
            }
            int runStart = 0;
            while (runStart < BANDS) {
                int qx = bandQx[runStart];
                int qz = bandQz[runStart];
                int runEnd = runStart + 1;
                while (runEnd < BANDS && bandQx[runEnd] == qx && bandQz[runEnd] == qz) {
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

        VertexConsumer vc = batch.consumer();
        PoseStack.Pose pose = batch.pose;

        if (!useShell) {
            // Flat vanilla 2D fallback when static3dVoxelBlocks is disabled.
            emitFrontQuad(vc, pose, x0, y0, z0, u0, v0, x1, y1, z1, u1, v1,
                    x2, y2, z2, u2, v2, x3, y3, z3, u3, v3, baseR, baseG, baseB, packedLight);
            emitBackQuad(vc, pose, x0, y0, z0, u0, v0, x1, y1, z1, u1, v1,
                    x2, y2, z2, u2, v2, x3, y3, z3, u3, v3, baseR, baseG, baseB, packedLight);
            batch.quadsSubmitted += 2;
            return;
        }

        float[] offsets = StaticVoxelShellBuilder.layerOffsets();
        float nx = pl.nx();
        float ny = pl.ny();
        float nz = pl.nz();

        float outerShade = pl.outerShade() ? vanillaDirShade(pl.facing(), batch.isNether) : 1.0f;
        int outR = scaleColor(baseR, outerShade);
        int outG = scaleColor(baseG, outerShade);
        int outB = scaleColor(baseB, outerShade);

        // Outer front layer (+HALF_THICK)
        float dFront = offsets[0];
        emitFrontQuad(vc, pose,
                x0 + nx * dFront, y0 + ny * dFront, z0 + nz * dFront, u0, v0,
                x1 + nx * dFront, y1 + ny * dFront, z1 + nz * dFront, u1, v1,
                x2 + nx * dFront, y2 + ny * dFront, z2 + nz * dFront, u2, v2,
                x3 + nx * dFront, y3 + ny * dFront, z3 + nz * dFront, u3, v3,
                outR, outG, outB, packedLight);
        batch.quadsSubmitted++;

        // Inner double-sided shaded layers (skipped in shadow pass or when camera is inside plant)
        if (!outerOnly) {
            float inShade = vanillaDirShade(pl.facing(), batch.isNether);
            int inR = scaleColor(baseR, inShade);
            int inG = scaleColor(baseG, inShade);
            int inB = scaleColor(baseB, inShade);
            for (int l = 1; l < offsets.length - 1; l++) {
                float d = offsets[l];
                float dx = nx * d;
                float dy = ny * d;
                float dz = nz * d;
                emitFrontQuad(vc, pose,
                        x0 + dx, y0 + dy, z0 + dz, u0, v0,
                        x1 + dx, y1 + dy, z1 + dz, u1, v1,
                        x2 + dx, y2 + dy, z2 + dz, u2, v2,
                        x3 + dx, y3 + dy, z3 + dz, u3, v3,
                        inR, inG, inB, packedLight);
                emitBackQuad(vc, pose,
                        x0 + dx, y0 + dy, z0 + dz, u0, v0,
                        x1 + dx, y1 + dy, z1 + dz, u1, v1,
                        x2 + dx, y2 + dy, z2 + dz, u2, v2,
                        x3 + dx, y3 + dy, z3 + dz, u3, v3,
                        inR, inG, inB, packedLight);
                batch.quadsSubmitted += 2;
            }
        }

        // Outer back layer (-HALF_THICK)
        float dBack = offsets[offsets.length - 1];
        emitBackQuad(vc, pose,
                x0 + nx * dBack, y0 + ny * dBack, z0 + nz * dBack, u0, v0,
                x1 + nx * dBack, y1 + ny * dBack, z1 + nz * dBack, u1, v1,
                x2 + nx * dBack, y2 + ny * dBack, z2 + nz * dBack, u2, v2,
                x3 + nx * dBack, y3 + ny * dBack, z3 + nz * dBack, u3, v3,
                outR, outG, outB, packedLight);
        batch.quadsSubmitted++;
    }

    private static void emitFrontQuad(VertexConsumer vc, PoseStack.Pose pose,
                                      float x0, float y0, float z0, float u0, float v0,
                                      float x1, float y1, float z1, float u1, float v1,
                                      float x2, float y2, float z2, float u2, float v2,
                                      float x3, float y3, float z3, float u3, float v3,
                                      int r, int g, int b, int packedLight) {
        // Triangle 1: (0, 1, 2)
        emitVert(vc, pose, x0, y0, z0, u0, v0, r, g, b, packedLight);
        emitVert(vc, pose, x1, y1, z1, u1, v1, r, g, b, packedLight);
        emitVert(vc, pose, x2, y2, z2, u2, v2, r, g, b, packedLight);
        // Triangle 2: (0, 2, 3)
        emitVert(vc, pose, x0, y0, z0, u0, v0, r, g, b, packedLight);
        emitVert(vc, pose, x2, y2, z2, u2, v2, r, g, b, packedLight);
        emitVert(vc, pose, x3, y3, z3, u3, v3, r, g, b, packedLight);
    }

    private static void emitBackQuad(VertexConsumer vc, PoseStack.Pose pose,
                                     float x0, float y0, float z0, float u0, float v0,
                                     float x1, float y1, float z1, float u1, float v1,
                                     float x2, float y2, float z2, float u2, float v2,
                                     float x3, float y3, float z3, float u3, float v3,
                                     int r, int g, int b, int packedLight) {
        // Reverse-wound front-facing triangles: (3, 2, 1) and (3, 1, 0)
        emitVert(vc, pose, x3, y3, z3, u3, v3, r, g, b, packedLight);
        emitVert(vc, pose, x2, y2, z2, u2, v2, r, g, b, packedLight);
        emitVert(vc, pose, x1, y1, z1, u1, v1, r, g, b, packedLight);

        emitVert(vc, pose, x3, y3, z3, u3, v3, r, g, b, packedLight);
        emitVert(vc, pose, x1, y1, z1, u1, v1, r, g, b, packedLight);
        emitVert(vc, pose, x0, y0, z0, u0, v0, r, g, b, packedLight);
    }

    private static void emitVert(VertexConsumer vc, PoseStack.Pose pose,
                                 float x, float y, float z, float u, float v,
                                 int r, int g, int b, int packedLight) {
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, 255)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(packedLight)
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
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
