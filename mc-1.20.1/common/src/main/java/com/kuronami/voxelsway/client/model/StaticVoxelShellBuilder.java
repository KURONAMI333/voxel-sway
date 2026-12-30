package com.kuronami.voxelsway.client.model;

import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Builds Stacked Voxel Shell static {@link BakedQuad} geometry (default 3 layers = 8 quads per
 * vanilla cross plant, 16 quads per {@code #} crop) and caches the immutable {@link ShellPlate}
 * recipes per {@link BlockState} so resting rings and 16-band stepped dynamic plant renderers
 * match static terrain chunks pixel-for-pixel.
 *
 * <p>Outer 2 layers keep the original flat brightness ({@code shade = false}) and original UVs /
 * tintIndex so shader waving (MakeUp / BSL / Complementary) moves all layers as one solid unit.
 * Inner layer(s) are double-sided with {@code shade = true} so side-glancing gaps naturally
 * exhibit 1/16 voxel edge shading. Models with {@code > 16} original quads are skipped to protect
 * 3D resource packs.</p>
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

    /**
     * Immutable geometry recipe for one source double-sided plate extracted at model-bake time.
     * Coordinates are ordered so {@code (v0, v3)} form the lower/upper pair on one horizontal edge
     * and {@code (v1, v2)} on the opposite edge whenever {@code verticalRect} is true: specifically
     * {@code b0..b1} is the bottom edge (lower Y) and {@code t0..t1} is the top edge (higher Y),
     * matching the front quad's exact CCW winding {@code (t0, b0, b1, t1)}.
     */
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
            if (q == null || q.getVertices() == null || q.getVertices().length < 32) {
                continue;
            }
            int[] v = q.getVertices();
            float cx = 0.0f, cy = 0.0f, cz = 0.0f;
            for (int k = 0; k < 4; k++) {
                cx += Float.intBitsToFloat(v[k * 8]);
                cy += Float.intBitsToFloat(v[k * 8 + 1]);
                cz += Float.intBitsToFloat(v[k * 8 + 2]);
            }
            centroids[i][0] = cx * 0.25f;
            centroids[i][1] = cy * 0.25f;
            centroids[i][2] = cz * 0.25f;

            if (computeQuadNormal(v, normals[i])) {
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

            // Find matching opposite-facing back quad at the same centroid.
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
                back = reverseQuad(front, -nx, -ny, -nz);
            }

            // Outer front (+HALF_THICK): single-sided, original shade (false)
            outQuads.add(shiftQuad(front, nx * offsets[0], ny * offsets[0], nz * offsets[0], front.isShade()));
            // Inner layers: double-sided, shade = true for natural 1/16 voxel depth shading
            for (int l = 1; l < offsets.length - 1; l++) {
                float d = offsets[l];
                outQuads.add(shiftQuad(front, nx * d, ny * d, nz * d, true));
                outQuads.add(shiftQuad(back, nx * d, ny * d, nz * d, true));
            }
            // Outer back (-HALF_THICK): single-sided, original shade (false)
            float lastOff = offsets[offsets.length - 1];
            outQuads.add(shiftQuad(back, nx * lastOff, ny * lastOff, nz * lastOff, back.isShade()));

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

    private static boolean computeQuadNormal(int[] v, float[] out3) {
        float x0 = Float.intBitsToFloat(v[0]);
        float y0 = Float.intBitsToFloat(v[1]);
        float z0 = Float.intBitsToFloat(v[2]);
        float x1 = Float.intBitsToFloat(v[8]);
        float y1 = Float.intBitsToFloat(v[9]);
        float z1 = Float.intBitsToFloat(v[10]);
        float x2 = Float.intBitsToFloat(v[16]);
        float y2 = Float.intBitsToFloat(v[17]);
        float z2 = Float.intBitsToFloat(v[18]);
        float x3 = Float.intBitsToFloat(v[24]);
        float y3 = Float.intBitsToFloat(v[25]);
        float z3 = Float.intBitsToFloat(v[26]);

        // Matches ClientHooks.fillNormal: (v2 - v0) x (v3 - v1)
        float ax = x2 - x0, ay = y2 - y0, az = z2 - z0;
        float bx = x3 - x1, by = y3 - y1, bz = z3 - z1;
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

    private static BakedQuad shiftQuad(BakedQuad src, float dx, float dy, float dz, boolean shade) {
        int[] srcVerts = src.getVertices();
        int[] dstVerts = srcVerts.clone();
        for (int k = 0; k < 4; k++) {
            int o = k * 8;
            dstVerts[o] = Float.floatToRawIntBits(Float.intBitsToFloat(srcVerts[o]) + dx);
            dstVerts[o + 1] = Float.floatToRawIntBits(Float.intBitsToFloat(srcVerts[o + 1]) + dy);
            dstVerts[o + 2] = Float.floatToRawIntBits(Float.intBitsToFloat(srcVerts[o + 2]) + dz);
        }
        return new BakedQuad(dstVerts, src.getTintIndex(), src.getDirection(), src.getSprite(), shade);
    }

    private static BakedQuad reverseQuad(BakedQuad src, float nx, float ny, float nz) {
        int[] sv = src.getVertices();
        int[] dv = new int[32];
        int packedNormal = ChainRingModelBuilder.packNormal(nx, ny, nz);
        for (int k = 0; k < 4; k++) {
            int srcIdx = 3 - k;
            System.arraycopy(sv, srcIdx * 8, dv, k * 8, 8);
            dv[k * 8 + 7] = packedNormal;
        }
        Direction opp = src.getDirection() != null ? src.getDirection().getOpposite() : Direction.NORTH;
        return new BakedQuad(dv, src.getTintIndex(), opp, src.getSprite(), src.isShade());
    }

    private static ShellPlate extractPlate(BakedQuad q, float nx, float ny, float nz) {
        int[] v = q.getVertices();
        float[] px = new float[4];
        float[] py = new float[4];
        float[] pz = new float[4];
        float[] pu = new float[4];
        float[] pv = new float[4];
        for (int k = 0; k < 4; k++) {
            int o = k * 8;
            px[k] = Float.intBitsToFloat(v[o]);
            py[k] = Float.intBitsToFloat(v[o + 1]);
            pz[k] = Float.intBitsToFloat(v[o + 2]);
            pu[k] = Float.intBitsToFloat(v[o + 4]);
            pv[k] = Float.intBitsToFloat(v[o + 5]);
        }

        // Standard Minecraft vertical block quads come out of FaceBakery with vertices ordered
        // cyclically around the perimeter. Find the two lower-Y vertices that form the bottom edge
        // and preserve CCW order (t0, b0, b1, t1) so front winding never flips.
        float minY = Math.min(Math.min(py[0], py[1]), Math.min(py[2], py[3]));
        float maxY = Math.max(Math.max(py[0], py[1]), Math.max(py[2], py[3]));
        boolean verticalRect = (maxY - minY) > 0.05f && Math.abs(ny) < 0.85f;

        int t0 = 0, b0 = 1, b1 = 2, t1 = 3;
        if (verticalRect) {
            // Find the cyclic index i where (i, (i+1)&3) is the bottom edge (both near minY).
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

        Direction facing = q.getDirection() != null ? q.getDirection() : Direction.NORTH;
        return new ShellPlate(
                px[b0], py[b0], pz[b0], pu[b0], pv[b0],
                px[b1], py[b1], pz[b1], pu[b1], pv[b1],
                px[t0], py[t0], pz[t0], pu[t0], pv[t0],
                px[t1], py[t1], pz[t1], pu[t1], pv[t1],
                nx, ny, nz,
                q.getTintIndex(),
                facing,
                q.isShade(),
                verticalRect
        );
    }

    /**
     * Helper to extract the primary sprite of a quad list for chain/lantern builders.
     */
    public static TextureAtlasSprite firstSprite(List<BakedQuad> quads) {
        if (quads == null) {
            return null;
        }
        for (BakedQuad q : quads) {
            if (q != null && q.getSprite() != null) {
                return q.getSprite();
            }
        }
        return null;
    }
}
