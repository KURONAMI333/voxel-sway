package com.kuronami.voxelsway.client.model;

import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Builds Stacked Voxel Shell static {@link BakedQuad} geometry (default 3 layers = 8 quads per
 * vanilla cross plant, 16 quads per {@code #} crop) and caches the immutable {@link ShellPlate}
 * recipes per {@link BlockState} (MC 26.3).
 */
public final class StaticVoxelShellBuilder {

    public static final int MAX_ORIGINAL_QUADS = 16;
    private static final float HALF_THICK = 0.5f / 16.0f; // 0.03125 blocks

    private static final float[] OFFSETS_3 = {
            HALF_THICK,
            0.0f,
            -HALF_THICK
    };

    private static final float[] OFFSETS_4 = {
            HALF_THICK,
            HALF_THICK / 3.0f,
            -HALF_THICK / 3.0f,
            -HALF_THICK
    };

    private static final float[] OFFSETS_5 = {
            HALF_THICK,
            HALF_THICK * 0.5f,
            0.0f,
            -HALF_THICK * 0.5f,
            -HALF_THICK
    };

    public static volatile int shellLayers = resolveShellLayers();
    private static final Map<BlockState, ShellPlate[]> PLATE_CACHE = new ConcurrentHashMap<>();

    public record ShellPlate(
            float bx0, float by0, float bz0, float bu0, float bv0,
            float bx1, float by1, float bz1, float bu1, float bv1,
            float tx0, float ty0, float tz0, float tu0, float tv0,
            float tx1, float ty1, float tz1, float tu1, float tv1,
            float nx, float ny, float nz,
            int tintIndex,
            Direction facing,
            boolean outerShade,
            boolean verticalRect
    ) {
        public float minY() {
            return Math.min(Math.min(by0, by1), Math.min(ty0, ty1));
        }

        public float maxY() {
            return Math.max(Math.max(by0, by1), Math.max(ty0, ty1));
        }
    }

    public record BuildResult(List<BakedQuad> quads, ShellPlate[] plates, boolean transformed) {
    }

    private StaticVoxelShellBuilder() {
    }

    private static int resolveShellLayers() {
        String prop = System.getProperty("voxelsway.shellLayers", "3").trim();
        if ("4".equals(prop)) {
            return 4;
        }
        if ("5".equals(prop)) {
            return 5;
        }
        return 3;
    }

    public static int shellLayers() {
        return shellLayers;
    }

    public static float[] layerOffsets() {
        return switch (shellLayers) {
            case 4 -> OFFSETS_4;
            case 5 -> OFFSETS_5;
            default -> OFFSETS_3;
        };
    }

    public static void clearPlateCache() {
        PLATE_CACHE.clear();
        DynamicBlockTargets.clearAutoDetected();
    }

    public static void registerPlates(BlockState state, ShellPlate[] plates) {
        if (state != null && plates != null && plates.length > 0) {
            PLATE_CACHE.put(state, plates);
        }
    }

    public static boolean hasCachedPlates(BlockState state) {
        if (state == null) {
            return false;
        }
        ShellPlate[] plates = PLATE_CACHE.get(state);
        return plates != null && plates.length > 0;
    }

    public static ShellPlate[] getCachedPlates(BlockState state) {
        return state != null ? PLATE_CACHE.get(state) : null;
    }

    /**
     * Transforms a flat/cross block model's quads into a 3-layer (8 quads/cross plant) stacked
     * voxel shell. Returns {@code transformed = false} with the original quads unchanged if the
     * source model has more than {@value #MAX_ORIGINAL_QUADS} quads (3D resource pack protection).
     */
    public static BuildResult buildStackedShell(BlockState state, List<BakedQuad> originalQuads) {
        if (originalQuads == null || originalQuads.isEmpty() || originalQuads.size() > MAX_ORIGINAL_QUADS) {
            return new BuildResult(originalQuads != null ? originalQuads : List.of(), new ShellPlate[0], false);
        }

        int n = originalQuads.size();
        float[][] centroids = new float[n][3];
        float[][] normals = new float[n][3];
        boolean[] valid = new boolean[n];

        for (int i = 0; i < n; i++) {
            BakedQuad q = originalQuads.get(i);
            if (q == null) {
                continue;
            }
            float cx = 0.0f, cy = 0.0f, cz = 0.0f;
            for (int k = 0; k < 4; k++) {
                Vector3fc p = q.position(k);
                cx += p.x();
                cy += p.y();
                cz += p.z();
            }
            centroids[i][0] = cx * 0.25f;
            centroids[i][1] = cy * 0.25f;
            centroids[i][2] = cz * 0.25f;

            if (computeQuadNormal(q, normals[i])) {
                valid[i] = true;
            }
        }

        boolean[] paired = new boolean[n];
        float[] offsets = layerOffsets();
        List<BakedQuad> outQuads = new ArrayList<>(n * offsets.length);
        List<ShellPlate> plates = new ArrayList<>(n);

        for (int i = 0; i < n; i++) {
            if (paired[i] || !valid[i]) {
                continue;
            }
            BakedQuad front = originalQuads.get(i);
            float nx = normals[i][0];
            float ny = normals[i][1];
            float nz = normals[i][2];

            BakedQuad back = null;
            for (int j = i + 1; j < n; j++) {
                if (paired[j] || !valid[j]) {
                    continue;
                }
                float dx = centroids[i][0] - centroids[j][0];
                float dy = centroids[i][1] - centroids[j][1];
                float dz = centroids[i][2] - centroids[j][2];
                if (dx * dx + dy * dy + dz * dz < 1.0e-5f) {
                    float dot = nx * normals[j][0] + ny * normals[j][1] + nz * normals[j][2];
                    if (dot < -0.9f) {
                        back = originalQuads.get(j);
                        paired[j] = true;
                        break;
                    }
                }
            }
            paired[i] = true;

            if (back == null) {
                back = reverseQuad(front);
            }

            BakedQuad.MaterialInfo frontMi = front.materialInfo();
            BakedQuad.MaterialInfo backMi = back.materialInfo();
            BakedQuad.MaterialInfo frontInnerMi = innerMaterialInfo(frontMi);
            BakedQuad.MaterialInfo backInnerMi = innerMaterialInfo(backMi);

            // Outer front (+HALF_THICK): preserves original MaterialInfo (flat brightness if shadeDirectionOverride != null).
            outQuads.add(shiftQuad(front, nx * offsets[0], ny * offsets[0], nz * offsets[0], frontMi));
            // Inner layers: double-sided with shadeDirectionOverride = null for natural 1/16 voxel depth shading.
            for (int l = 1; l < offsets.length - 1; l++) {
                float d = offsets[l];
                outQuads.add(shiftQuad(front, nx * d, ny * d, nz * d, frontInnerMi));
                outQuads.add(shiftQuad(back, nx * d, ny * d, nz * d, backInnerMi));
            }
            // Outer back (-HALF_THICK): preserves original MaterialInfo.
            float lastOff = offsets[offsets.length - 1];
            outQuads.add(shiftQuad(back, nx * lastOff, ny * lastOff, nz * lastOff, backMi));

            ShellPlate plate = extractPlate(front, nx, ny, nz);
            if (plate != null) {
                plates.add(plate);
            }
        }

        ShellPlate[] plateArr = plates.toArray(ShellPlate[]::new);
        if (state != null && plateArr.length > 0) {
            PLATE_CACHE.put(state, plateArr);
        }
        return new BuildResult(List.copyOf(outQuads), plateArr, true);
    }

    private static BakedQuad.MaterialInfo innerMaterialInfo(BakedQuad.MaterialInfo mi) {
        return new BakedQuad.MaterialInfo(
                mi.sprite(),
                mi.layer(),
                mi.itemRenderType(),
                mi.itemGlintRenderType(),
                mi.itemGlintSpecialRenderType(),
                mi.tintIndex(),
                null,
                mi.lightEmission());
    }

    private static boolean computeQuadNormal(BakedQuad q, float[] out3) {
        Vector3fc p0 = q.position(0);
        Vector3fc p1 = q.position(1);
        Vector3fc p2 = q.position(2);
        Vector3fc p3 = q.position(3);

        float ax = p2.x() - p0.x(), ay = p2.y() - p0.y(), az = p2.z() - p0.z();
        float bx = p3.x() - p1.x(), by = p3.y() - p1.y(), bz = p3.z() - p1.z();
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float lenSq = nx * nx + ny * ny + nz * nz;
        if (lenSq < 1.0e-10f) {
            return false;
        }
        float invLen = (float) (1.0 / Math.sqrt(lenSq));
        out3[0] = nx * invLen;
        out3[1] = ny * invLen;
        out3[2] = nz * invLen;
        return true;
    }

    private static BakedQuad shiftQuad(BakedQuad src, float dx, float dy, float dz,
                                       BakedQuad.MaterialInfo mi) {
        Vector3fc p0 = src.position(0);
        Vector3fc p1 = src.position(1);
        Vector3fc p2 = src.position(2);
        Vector3fc p3 = src.position(3);
        return new BakedQuad(
                new Vector3f(p0.x() + dx, p0.y() + dy, p0.z() + dz),
                new Vector3f(p1.x() + dx, p1.y() + dy, p1.z() + dz),
                new Vector3f(p2.x() + dx, p2.y() + dy, p2.z() + dz),
                new Vector3f(p3.x() + dx, p3.y() + dy, p3.z() + dz),
                src.packedUV0(),
                src.packedUV1(),
                src.packedUV2(),
                src.packedUV3(),
                src.direction(),
                mi);
    }

    private static BakedQuad reverseQuad(BakedQuad src) {
        Direction opp = src.direction() != null ? src.direction().getOpposite() : Direction.NORTH;
        return new BakedQuad(
                src.position3(),
                src.position2(),
                src.position1(),
                src.position0(),
                src.packedUV3(),
                src.packedUV2(),
                src.packedUV1(),
                src.packedUV0(),
                opp,
                src.materialInfo());
    }

    private static ShellPlate extractPlate(BakedQuad q, float nx, float ny, float nz) {
        float[] px = new float[4];
        float[] py = new float[4];
        float[] pz = new float[4];
        float[] pu = new float[4];
        float[] pv = new float[4];
        for (int k = 0; k < 4; k++) {
            Vector3fc p = q.position(k);
            px[k] = p.x();
            py[k] = p.y();
            pz[k] = p.z();
            long uv = q.packedUV(k);
            pu[k] = UVPair.unpackU(uv);
            pv[k] = UVPair.unpackV(uv);
        }

        float minY = Math.min(Math.min(py[0], py[1]), Math.min(py[2], py[3]));
        float maxY = Math.max(Math.max(py[0], py[1]), Math.max(py[2], py[3]));
        boolean verticalRect = (maxY - minY) > 0.05f && Math.abs(ny) < 0.85f;

        int t0 = 0, b0 = 1, b1 = 2, t1 = 3;
        if (verticalRect) {
            float midY = 0.5f * (minY + maxY);
            int bottomStart = -1;
            for (int i = 0; i < 4; i++) {
                int next = (i + 1) & 3;
                if (py[i] <= midY && py[next] <= midY) {
                    bottomStart = i;
                    break;
                }
            }
            if (bottomStart >= 0) {
                b0 = bottomStart;
                b1 = (bottomStart + 1) & 3;
                t1 = (bottomStart + 2) & 3;
                t0 = (bottomStart + 3) & 3;
            } else {
                verticalRect = false;
            }
        }

        Direction facing = q.direction() != null ? q.direction() : Direction.NORTH;
        BakedQuad.MaterialInfo mi = q.materialInfo();
        boolean outerShade = mi != null && mi.shadeDirectionOverride() == null;
        int tintIndex = mi != null ? mi.tintIndex() : -1;
        return new ShellPlate(
                px[b0], py[b0], pz[b0], pu[b0], pv[b0],
                px[b1], py[b1], pz[b1], pu[b1], pv[b1],
                px[t0], py[t0], pz[t0], pu[t0], pv[t0],
                px[t1], py[t1], pz[t1], pu[t1], pv[t1],
                nx, ny, nz,
                tintIndex,
                facing,
                outerShade,
                verticalRect
        );
    }

    public static TextureAtlasSprite firstSprite(List<BakedQuad> quads) {
        if (quads == null) {
            return null;
        }
        for (BakedQuad q : quads) {
            if (q != null && q.materialInfo() != null && q.materialInfo().sprite() != null) {
                return q.materialInfo().sprite();
            }
        }
        return null;
    }

    public static BakedQuad.MaterialInfo firstMaterialInfo(List<BakedQuad> quads) {
        if (quads == null) {
            return null;
        }
        for (BakedQuad q : quads) {
            if (q != null && q.materialInfo() != null) {
                return q.materialInfo();
            }
        }
        return null;
    }
}
