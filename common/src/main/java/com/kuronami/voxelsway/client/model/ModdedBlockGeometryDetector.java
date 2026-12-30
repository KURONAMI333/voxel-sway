package com.kuronami.voxelsway.client.model;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Geometric auto-detector for modded cross ({@code X}) and crop ({@code #}) block models.
 *
 * <p>Pure geometric classification lives in {@link #classifyQuads(int, List)} and
 * {@link #passesBlockGuards(boolean, boolean, boolean, boolean, boolean, boolean, boolean)} so
 * every positive and negative case can be verified directly by JUnit without booting Minecraft.</p>
 */
public final class ModdedBlockGeometryDetector {

    public static final int MIN_GENERAL_QUADS = 2;
    public static final int MAX_GENERAL_QUADS = 8;

    private static final float MAX_VERTICAL_NY = 0.15f;
    private static final float MAX_ORTHO_DOT = 0.15f;
    private static final float MIN_DIAG_COMP = 0.55f;
    private static final float MAX_DIAG_COMP = 0.85f;
    private static final float MIN_CENTER = 0.35f;
    private static final float MAX_CENTER = 0.65f;
    private static final float MIN_CROSS_SPAN = 0.45f;
    private static final float MIN_AXIS_ALIGNED = 0.90f;
    private static final float CROP_LINE_LOW = 0.25f;
    private static final float CROP_LINE_HIGH = 0.75f;
    private static final float CROP_LINE_TOL = 0.12f;

    public enum DetectedShape {
        NONE,
        CROSS,
        CROP
    }

    /**
     * Pure 4-vertex quad descriptor in block-local coordinates {@code [0..1]}.
     */
    public record RawQuad(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3
    ) {
    }

    private record PlateInfo(
            float cx, float cy, float cz,
            float nx, float ny, float nz,
            float spanX, float spanY, float spanZ
    ) {
    }

    private ModdedBlockGeometryDetector() {
    }

    /**
     * Pure safety guard check: every condition must hold for a non-vanilla block state to be
     * eligible for automatic cross/crop 3D shell &amp; parting detection.
     */
    public static boolean passesBlockGuards(
            boolean isRenderShapeModel,
            boolean canOcclude,
            boolean hasBlockEntity,
            boolean isCustomRenderer,
            boolean hasEmptyCollision,
            boolean isFireOrLiquid,
            boolean isBlacklisted) {
        return isRenderShapeModel
                && !canOcclude
                && !hasBlockEntity
                && !isCustomRenderer
                && hasEmptyCollision
                && !isFireOrLiquid
                && !isBlacklisted;
    }

    /**
     * Checks immutable pre-bake block guards for a candidate non-vanilla {@link BlockState}.
     * Blacklist and runtime config toggles are checked dynamically so config edits apply without F3+T.
     */
    public static boolean isEligibleModdedCandidate(BlockState state) {
        if (state == null) {
            return false;
        }
        try {
            if (state.isAir()) {
                return false;
            }
            Block block = state.getBlock();
            boolean isFireOrLiquid = (block instanceof BaseFireBlock)
                    || state.liquid()
                    || !state.getFluidState().isEmpty();
            boolean hasEmptyCollision = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
            return passesBlockGuards(
                    state.getRenderShape() == RenderShape.MODEL,
                    state.canOcclude(),
                    state.hasBlockEntity(),
                    false,
                    hasEmptyCollision,
                    isFireOrLiquid,
                    false);
        } catch (Exception | LinkageError ignored) {
            // Some third-party blocks assume a live Level during state queries; safely skip them.
            return false;
        }
    }

    /**
     * Classifies baked unculled quads from a block model into {@link DetectedShape#CROSS},
     * {@link DetectedShape#CROP}, or {@link DetectedShape#NONE}.
     */
    public static DetectedShape classifyBakedQuads(int culledQuadCount, List<BakedQuad> generalQuads) {
        if (culledQuadCount != 0 || generalQuads == null
                || generalQuads.size() < MIN_GENERAL_QUADS
                || generalQuads.size() > MAX_GENERAL_QUADS) {
            return DetectedShape.NONE;
        }
        List<RawQuad> raw = new ArrayList<>(generalQuads.size());
        for (int i = 0; i < generalQuads.size(); i++) {
            BakedQuad q = generalQuads.get(i);
            if (q == null || q.getVertices() == null || q.getVertices().length < 32) {
                return DetectedShape.NONE;
            }
            int[] v = q.getVertices();
            raw.add(new RawQuad(
                    Float.intBitsToFloat(v[0]), Float.intBitsToFloat(v[1]), Float.intBitsToFloat(v[2]),
                    Float.intBitsToFloat(v[8]), Float.intBitsToFloat(v[9]), Float.intBitsToFloat(v[10]),
                    Float.intBitsToFloat(v[16]), Float.intBitsToFloat(v[17]), Float.intBitsToFloat(v[18]),
                    Float.intBitsToFloat(v[24]), Float.intBitsToFloat(v[25]), Float.intBitsToFloat(v[26])));
        }
        return classifyQuads(culledQuadCount, raw);
    }

    /**
     * Pure geometric classifier for {@code CROSS} (2 orthogonal ~45-deg vertical plates intersecting
     * near block center) and {@code CROP} (4 vertical axis-aligned plates arranged in a {@code #}
     * grid at {@code x/z ≈ 0.25, 0.75}). Rejects any model with culled faces, out-of-range quad
     * counts ({@code < 2} or {@code > 8}), non-vertical faces, or off-center/small geometry.
     */
    public static DetectedShape classifyQuads(int culledQuadCount, List<RawQuad> generalQuads) {
        if (culledQuadCount != 0 || generalQuads == null
                || generalQuads.size() < MIN_GENERAL_QUADS
                || generalQuads.size() > MAX_GENERAL_QUADS) {
            return DetectedShape.NONE;
        }

        int n = generalQuads.size();
        PlateInfo[] quads = new PlateInfo[n];
        for (int i = 0; i < n; i++) {
            RawQuad q = generalQuads.get(i);
            if (q == null) {
                return DetectedShape.NONE;
            }
            PlateInfo info = analyzeQuad(q);
            if (info == null || Math.abs(info.ny) >= MAX_VERTICAL_NY || info.spanY < 0.20f) {
                return DetectedShape.NONE;
            }
            quads[i] = info;
        }

        // Merge opposite-facing front/back pairs at identical centroids.
        boolean[] paired = new boolean[n];
        List<PlateInfo> unique = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            if (paired[i]) {
                continue;
            }
            PlateInfo a = quads[i];
            paired[i] = true;
            for (int j = i + 1; j < n; j++) {
                if (paired[j]) {
                    continue;
                }
                PlateInfo b = quads[j];
                float dx = a.cx - b.cx;
                float dy = a.cy - b.cy;
                float dz = a.cz - b.cz;
                if (dx * dx + dy * dy + dz * dz < 1.0e-4f) {
                    float dot = a.nx * b.nx + a.ny * b.ny + a.nz * b.nz;
                    if (dot < -0.9f) {
                        paired[j] = true;
                        break;
                    }
                }
            }
            unique.add(a);
        }

        if (unique.size() == 2) {
            return isCrossPlates(unique.get(0), unique.get(1)) ? DetectedShape.CROSS : DetectedShape.NONE;
        }
        if (unique.size() == 4) {
            return isCropGridPlates(unique) ? DetectedShape.CROP : DetectedShape.NONE;
        }
        return DetectedShape.NONE;
    }

    private static boolean isCrossPlates(PlateInfo a, PlateInfo b) {
        if (!isDiagonalCrossPlate(a) || !isDiagonalCrossPlate(b)) {
            return false;
        }
        float horizDot = a.nx * b.nx + a.nz * b.nz;
        return Math.abs(horizDot) < MAX_ORTHO_DOT;
    }

    private static boolean isDiagonalCrossPlate(PlateInfo p) {
        float anx = Math.abs(p.nx);
        float anz = Math.abs(p.nz);
        if (anx < MIN_DIAG_COMP || anx > MAX_DIAG_COMP || anz < MIN_DIAG_COMP || anz > MAX_DIAG_COMP) {
            return false;
        }
        if (p.cx < MIN_CENTER || p.cx > MAX_CENTER || p.cz < MIN_CENTER || p.cz > MAX_CENTER) {
            return false;
        }
        return p.spanX >= MIN_CROSS_SPAN && p.spanZ >= MIN_CROSS_SPAN;
    }

    private static boolean isCropGridPlates(List<PlateInfo> plates) {
        List<PlateInfo> xParallel = new ArrayList<>(2); // normal along Z (z ≈ 0.25, 0.75)
        List<PlateInfo> zParallel = new ArrayList<>(2); // normal along X (x ≈ 0.25, 0.75)

        for (PlateInfo p : plates) {
            float anx = Math.abs(p.nx);
            float anz = Math.abs(p.nz);
            if (anz > MIN_AXIS_ALIGNED && anx < MAX_ORTHO_DOT) {
                if (p.cx < MIN_CENTER || p.cx > MAX_CENTER || p.spanX < MIN_CROSS_SPAN) {
                    return false;
                }
                xParallel.add(p);
            } else if (anx > MIN_AXIS_ALIGNED && anz < MAX_ORTHO_DOT) {
                if (p.cz < MIN_CENTER || p.cz > MAX_CENTER || p.spanZ < MIN_CROSS_SPAN) {
                    return false;
                }
                zParallel.add(p);
            } else {
                return false;
            }
        }

        if (xParallel.size() != 2 || zParallel.size() != 2) {
            return false;
        }

        float zLow = Math.min(xParallel.get(0).cz, xParallel.get(1).cz);
        float zHigh = Math.max(xParallel.get(0).cz, xParallel.get(1).cz);
        float xLow = Math.min(zParallel.get(0).cx, zParallel.get(1).cx);
        float xHigh = Math.max(zParallel.get(0).cx, zParallel.get(1).cx);

        return Math.abs(zLow - CROP_LINE_LOW) <= CROP_LINE_TOL
                && Math.abs(zHigh - CROP_LINE_HIGH) <= CROP_LINE_TOL
                && Math.abs(xLow - CROP_LINE_LOW) <= CROP_LINE_TOL
                && Math.abs(xHigh - CROP_LINE_HIGH) <= CROP_LINE_TOL;
    }

    private static PlateInfo analyzeQuad(RawQuad q) {
        float ax = q.x2 - q.x0, ay = q.y2 - q.y0, az = q.z2 - q.z0;
        float bx = q.x3 - q.x1, by = q.y3 - q.y1, bz = q.z3 - q.z1;
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float lenSq = nx * nx + ny * ny + nz * nz;
        if (lenSq < 1.0e-10f) {
            return null;
        }
        float invLen = (float) (1.0 / Math.sqrt(lenSq));
        float cx = 0.25f * (q.x0 + q.x1 + q.x2 + q.x3);
        float cy = 0.25f * (q.y0 + q.y1 + q.y2 + q.y3);
        float cz = 0.25f * (q.z0 + q.z1 + q.z2 + q.z3);

        float minX = Math.min(Math.min(q.x0, q.x1), Math.min(q.x2, q.x3));
        float maxX = Math.max(Math.max(q.x0, q.x1), Math.max(q.x2, q.x3));
        float minY = Math.min(Math.min(q.y0, q.y1), Math.min(q.y2, q.y3));
        float maxY = Math.max(Math.max(q.y0, q.y1), Math.max(q.y2, q.y3));
        float minZ = Math.min(Math.min(q.z0, q.z1), Math.min(q.z2, q.z3));
        float maxZ = Math.max(Math.max(q.z0, q.z1), Math.max(q.z2, q.z3));

        return new PlateInfo(cx, cy, cz, nx * invLen, ny * invLen, nz * invLen,
                maxX - minX, maxY - minY, maxZ - minZ);
    }
}
