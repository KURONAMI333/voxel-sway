package com.kuronami.voxelsway.client.model;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;

/**
 * Geometric auto-detector for modded cross ({@code X}) and crop ({@code #}) block models (MC 26.3).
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

    public static boolean isEligibleModdedCandidate(BlockState state) {
        try {
            if (state == null || state.isAir()) {
                return false;
            }
            Block block = state.getBlock();
            boolean isFireOrLiquid = (block instanceof BaseFireBlock)
                    || state.liquid()
                    || !state.getFluidState().isEmpty();
            boolean hasEmptyCollision =
                    state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
            return passesBlockGuards(
                    state.getRenderShape() == RenderShape.MODEL,
                    state.canOcclude(),
                    state.hasBlockEntity(),
                    false,
                    hasEmptyCollision,
                    isFireOrLiquid,
                    false);
        } catch (Exception | LinkageError ignored) {
            return false;
        }
    }

    public static DetectedShape classifyBakedQuads(int culledQuadCount, List<BakedQuad> generalQuads) {
        if (culledQuadCount != 0 || generalQuads == null
                || generalQuads.size() < MIN_GENERAL_QUADS
                || generalQuads.size() > MAX_GENERAL_QUADS) {
            return DetectedShape.NONE;
        }
        List<RawQuad> raw = new ArrayList<>(generalQuads.size());
        for (int i = 0; i < generalQuads.size(); i++) {
            BakedQuad q = generalQuads.get(i);
            if (q == null) {
                return DetectedShape.NONE;
            }
            Vector3fc p0 = q.position(0);
            Vector3fc p1 = q.position(1);
            Vector3fc p2 = q.position(2);
            Vector3fc p3 = q.position(3);
            raw.add(new RawQuad(
                    p0.x(), p0.y(), p0.z(),
                    p1.x(), p1.y(), p1.z(),
                    p2.x(), p2.y(), p2.z(),
                    p3.x(), p3.y(), p3.z()));
        }
        return classifyQuads(culledQuadCount, raw);
    }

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
        List<PlateInfo> xParallel = new ArrayList<>(2);
        List<PlateInfo> zParallel = new ArrayList<>(2);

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
