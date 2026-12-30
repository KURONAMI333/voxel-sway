package com.kuronami.voxelsway.client.model;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;

/**
 * Shared 16-voxel even 4-ring chain periodic table and static 3D open-ring {@link BakedQuad}
 * builder for chains (all 3 axes: X, Y, Z) and the upper 2D chain link of hanging lanterns.
 *
 * <p>Every block spans exactly 4 interlocking orthogonal rings (even parity so multi-block stacks
 * never break alternating X/Z orientation):
 * <ul>
 *   <li>Pitch: {@code 4.0} voxels, ring length: {@code 6.0} voxels</li>
 *   <li>Outer span: {@code [6.5 .. 9.5] / 16} (strictly centered at {@code 8.0 / 16})</li>
 *   <li>Thickness: {@code [7.5 .. 8.5] / 16} ({@code 1/16} voxel, strictly centered at {@code 8.0 / 16})</li>
 *   <li>Even rings ({@code r % 2 == 0}): X-plane; odd rings ({@code r % 2 == 1}): Z-plane</li>
 * </ul>
 */
public final class ChainRingModelBuilder {

    public static final int RINGS_PER_BLOCK = 4;
    public static final double PITCH_VX = 4.0;
    public static final double RING_LEN_VX = 6.0;
    public static final float VOXEL = 1.0f / 16.0f;

    /**
     * Draw-time X/Z centering offset ({@code -0.5 / 16 = -0.03125f}) applied to all 4 dynamic
     * chain render paths (normal, STATIC_HOLD, shadow, retire) so rasterized 3-voxel rings
     * {@code [-1..+1]} map onto {@code [6.5..9.5]/16} centered strictly at {@code 8.0/16}.
     */
    public static final float DYNAMIC_CHAIN_CENTER_OFFSET = -0.5f / 16.0f;

    private static final float OUTER_MIN = 6.5f / 16.0f;
    private static final float OUTER_MAX = 9.5f / 16.0f;
    private static final float INNER_MIN = 7.5f / 16.0f;
    private static final float INNER_MAX = 8.5f / 16.0f;

    private static final float LANTERN_CAP_TOP_Y = 10.0f / 16.0f;
    private static final float EPS = 1.0e-4f;

    private ChainRingModelBuilder() {
    }

    /**
     * Builds a 3D open-ring static chain model for a chain block along {@code axis} using opaque
     * metal texels resolved directly from {@code chainSprite} at bake time.
     */
    public static List<BakedQuad> buildStaticChainQuads(TextureAtlasSprite chainSprite, Direction.Axis axis) {
        if (chainSprite == null || axis == null) {
            return List.of();
        }
        UvPalette uv = extractMetalUvPalette(chainSprite, 0, 0, 6, 16, 0.5f, 1.5f, 1.5f, 1.5f, 2.5f, 1.5f);
        List<BakedQuad> out = new ArrayList<>(84);
        // Periodic unit [0..16] along axis (s = 0 at max end, s = 16 at min end):
        //   r = -1 (Z-plane, lower cap): s in [0..2]  -> y in [14..16]
        //   r =  0 (X-plane, full)     : s in [0..6]  -> y in [10..16]
        //   r =  1 (Z-plane, full)     : s in [4..10] -> y in [6..12]
        //   r =  2 (X-plane, full)     : s in [8..14] -> y in [2..8]
        //   r =  3 (Z-plane, upper cap): s in [12..16]-> y in [0..4]
        emitPartialBottomHalfRing(out, chainSprite, uv, axis, false, 0.0f, 2.0f);
        emitFullRing(out, chainSprite, uv, axis, true, 0.0f);
        emitFullRing(out, chainSprite, uv, axis, false, 4.0f);
        emitFullRing(out, chainSprite, uv, axis, true, 8.0f);
        emitPartialTopHalfRing(out, chainSprite, uv, axis, false, 12.0f, 16.0f);
        return List.copyOf(out);
    }

    /**
     * Keeps the vanilla lantern body and cap quads ({@code y <= 10/16}) and replaces the upper 2D
     * cross chain quads ({@code y >= 10/16}) with 3D open-ring chain quads aligned to the shared
     * periodic table ({@code r=-1} lower cap {@code y=[14..16]} + {@code r=0} full X-plane ring
     * {@code y=[10..16]}).
     */
    public static List<BakedQuad> buildStaticHangingLanternQuads(List<BakedQuad> originalQuads,
                                                                 TextureAtlasSprite fallbackSprite) {
        if (originalQuads == null || originalQuads.isEmpty()) {
            return List.of();
        }
        List<BakedQuad> out = new ArrayList<>(originalQuads.size() + 36);
        TextureAtlasSprite chainSprite = fallbackSprite;
        boolean removedUpperChain = false;

        for (BakedQuad quad : originalQuads) {
            if (quad == null) {
                continue;
            }
            float minY = Float.POSITIVE_INFINITY;
            float maxY = Float.NEGATIVE_INFINITY;
            int[] verts = quad.getVertices();
            for (int v = 0; v < 4; v++) {
                float y = Float.intBitsToFloat(verts[v * 8 + 1]);
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
            if (minY >= LANTERN_CAP_TOP_Y - EPS && maxY > LANTERN_CAP_TOP_Y + EPS) {
                if (quad.getSprite() != null) {
                    chainSprite = quad.getSprite();
                }
                removedUpperChain = true;
                continue;
            }
            out.add(quad);
        }

        if (!removedUpperChain || chainSprite == null) {
            return List.copyOf(originalQuads);
        }

        // In vanilla lantern.png / soul_lantern.png, the upper chain link resides in u=[11..14], v=[1..12].
        UvPalette uv = extractMetalUvPalette(chainSprite, 11, 1, 14, 12,
                11.5f, 7.5f, 12.5f, 6.5f, 13.5f, 7.5f);
        emitPartialBottomHalfRing(out, chainSprite, uv, Direction.Axis.Y, false, 0.0f, 2.0f);
        emitFullRing(out, chainSprite, uv, Direction.Axis.Y, true, 0.0f);
        return List.copyOf(out);
    }

    private static void emitFullRing(List<BakedQuad> out, TextureAtlasSprite sprite, UvPalette uv,
                                     Direction.Axis axis, boolean xPlane, float s0Vx) {
        float s0 = s0Vx * VOXEL;
        float s1 = (s0Vx + 1.0f) * VOXEL;
        float s5 = (s0Vx + 5.0f) * VOXEL;
        float s6 = (s0Vx + 6.0f) * VOXEL;

        emitRingBox(out, sprite, uv.midU, uv.midV, axis, xPlane, OUTER_MIN, OUTER_MAX, s0, s1, true, true);
        emitRingBox(out, sprite, uv.lightU, uv.lightV, axis, xPlane, OUTER_MIN, INNER_MIN, s1, s5, false, false);
        emitRingBox(out, sprite, uv.darkU, uv.darkV, axis, xPlane, INNER_MAX, OUTER_MAX, s1, s5, false, false);
        emitRingBox(out, sprite, uv.midU, uv.midV, axis, xPlane, OUTER_MIN, OUTER_MAX, s5, s6, true, true);
    }

    private static void emitPartialBottomHalfRing(List<BakedQuad> out, TextureAtlasSprite sprite, UvPalette uv,
                                                  Direction.Axis axis, boolean xPlane,
                                                  float sStartVx, float sEndVx) {
        float s0 = sStartVx * VOXEL;
        float s1 = (sStartVx + 1.0f) * VOXEL;
        float s2 = sEndVx * VOXEL;
        emitRingBox(out, sprite, uv.lightU, uv.lightV, axis, xPlane, OUTER_MIN, INNER_MIN, s0, s1, true, false);
        emitRingBox(out, sprite, uv.darkU, uv.darkV, axis, xPlane, INNER_MAX, OUTER_MAX, s0, s1, true, false);
        emitRingBox(out, sprite, uv.midU, uv.midV, axis, xPlane, OUTER_MIN, OUTER_MAX, s1, s2, true, true);
    }

    private static void emitPartialTopHalfRing(List<BakedQuad> out, TextureAtlasSprite sprite, UvPalette uv,
                                               Direction.Axis axis, boolean xPlane,
                                               float sStartVx, float sEndVx) {
        float s0 = sStartVx * VOXEL;
        float s1 = (sStartVx + 1.0f) * VOXEL;
        float sEnd = sEndVx * VOXEL;
        emitRingBox(out, sprite, uv.midU, uv.midV, axis, xPlane, OUTER_MIN, OUTER_MAX, s0, s1, true, true);
        emitRingBox(out, sprite, uv.lightU, uv.lightV, axis, xPlane, OUTER_MIN, INNER_MIN, s1, sEnd, false, true);
        emitRingBox(out, sprite, uv.darkU, uv.darkV, axis, xPlane, INNER_MAX, OUTER_MAX, s1, sEnd, false, true);
    }

    private static void emitRingBox(List<BakedQuad> out, TextureAtlasSprite sprite, float u, float v,
                                    Direction.Axis axis, boolean primaryPlane,
                                    float uMin, float uMax, float sMin, float sMax,
                                    boolean emitSMinCap, boolean emitSMaxCap) {
        float aMin = 1.0f - sMax;
        float aMax = 1.0f - sMin;
        float pMin = primaryPlane ? uMin : INNER_MIN;
        float pMax = primaryPlane ? uMax : INNER_MAX;
        float qMin = primaryPlane ? INNER_MIN : uMin;
        float qMax = primaryPlane ? INNER_MAX : uMax;

        float x0, x1, y0, y1, z0, z1;
        boolean eastCap = true, westCap = true, upCap = true, downCap = true, southCap = true, northCap = true;

        switch (axis) {
            case Y -> {
                x0 = pMin; x1 = pMax;
                y0 = aMin; y1 = aMax;
                z0 = qMin; z1 = qMax;
                upCap = emitSMinCap;
                downCap = emitSMaxCap;
            }
            case X -> {
                x0 = aMin; x1 = aMax;
                y0 = pMin; y1 = pMax;
                z0 = qMin; z1 = qMax;
                eastCap = emitSMinCap;
                westCap = emitSMaxCap;
            }
            case Z -> {
                x0 = pMin; x1 = pMax;
                y0 = qMin; y1 = qMax;
                z0 = aMin; z1 = aMax;
                southCap = emitSMinCap;
                northCap = emitSMaxCap;
            }
            default -> {
                return;
            }
        }

        if (eastCap) {
            out.add(makeBoxFace(sprite, Direction.EAST, u, v,
                    x1, y1, z1,  x1, y0, z1,  x1, y0, z0,  x1, y1, z0));
        }
        if (westCap) {
            out.add(makeBoxFace(sprite, Direction.WEST, u, v,
                    x0, y1, z0,  x0, y0, z0,  x0, y0, z1,  x0, y1, z1));
        }
        if (upCap) {
            out.add(makeBoxFace(sprite, Direction.UP, u, v,
                    x0, y1, z0,  x0, y1, z1,  x1, y1, z1,  x1, y1, z0));
        }
        if (downCap) {
            out.add(makeBoxFace(sprite, Direction.DOWN, u, v,
                    x0, y0, z1,  x0, y0, z0,  x1, y0, z0,  x1, y0, z1));
        }
        if (southCap) {
            out.add(makeBoxFace(sprite, Direction.SOUTH, u, v,
                    x0, y1, z1,  x0, y0, z1,  x1, y0, z1,  x1, y1, z1));
        }
        if (northCap) {
            out.add(makeBoxFace(sprite, Direction.NORTH, u, v,
                    x1, y1, z0,  x1, y0, z0,  x0, y0, z0,  x0, y1, z0));
        }
    }

    private static BakedQuad makeBoxFace(TextureAtlasSprite sprite, Direction dir, float u, float v,
                                         float x0, float y0, float z0,
                                         float x1, float y1, float z1,
                                         float x2, float y2, float z2,
                                         float x3, float y3, float z3) {
        int[] data = new int[32];
        int normal = packNormal(dir.getStepX(), dir.getStepY(), dir.getStepZ());
        putVertex(data, 0, x0, y0, z0, u, v, normal);
        putVertex(data, 1, x1, y1, z1, u, v, normal);
        putVertex(data, 2, x2, y2, z2, u, v, normal);
        putVertex(data, 3, x3, y3, z3, u, v, normal);
        return new BakedQuad(data, -1, dir, sprite, true);
    }

    private static void putVertex(int[] data, int idx, float x, float y, float z,
                                  float u, float v, int packedNormal) {
        int o = idx * 8;
        data[o] = Float.floatToRawIntBits(x);
        data[o + 1] = Float.floatToRawIntBits(y);
        data[o + 2] = Float.floatToRawIntBits(z);
        data[o + 3] = -1;
        data[o + 4] = Float.floatToRawIntBits(u);
        data[o + 5] = Float.floatToRawIntBits(v);
        data[o + 6] = 0;
        data[o + 7] = packedNormal;
    }

    public static int packNormal(float nx, float ny, float nz) {
        int x = ((byte) Math.round(nx * 127.0f)) & 0xFF;
        int y = ((byte) Math.round(ny * 127.0f)) & 0xFF;
        int z = ((byte) Math.round(nz * 127.0f)) & 0xFF;
        return x | (y << 8) | (z << 16);
    }

    private record UvPalette(float darkU, float darkV, float midU, float midV, float lightU, float lightV) {
    }

    /**
     * Locates opaque metal texels inside the given 16x16 hint region using vanilla
     * {@link SpriteContents#isTransparent(int, int, int)} (loader-neutral) so custom
     * resource packs never sample transparent pixels.
     */
    private static UvPalette extractMetalUvPalette(TextureAtlasSprite sprite,
                                                   int x0_16, int y0_16, int x1_16, int y1_16,
                                                   float fbDarkU, float fbDarkV,
                                                   float fbMidU, float fbMidV,
                                                   float fbLightU, float fbLightV) {
        try {
            SpriteContents contents = sprite.contents();
            if (contents != null && contents.width() > 0 && contents.height() > 0) {
                int w = contents.width();
                int h = contents.height();
                int sx0 = Math.max(0, Math.min(w - 1, (x0_16 * w) / 16));
                int sy0 = Math.max(0, Math.min(h - 1, (y0_16 * h) / 16));
                int sx1 = Math.max(sx0 + 1, Math.min(w, (x1_16 * w + 15) / 16));
                int sy1 = Math.max(sy0 + 1, Math.min(h, (y1_16 * h + 15) / 16));

                UvPalette pal = scanOpaqueRegion(sprite, contents, w, h, sx0, sy0, sx1, sy1);
                if (pal != null) {
                    return pal;
                }
                pal = scanOpaqueRegion(sprite, contents, w, h, 0, 0, w, h);
                if (pal != null) {
                    return pal;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to deterministic vanilla UV coordinates.
        }
        return new UvPalette(
                sprite.getU(fbDarkU), sprite.getV(fbDarkV),
                sprite.getU(fbMidU), sprite.getV(fbMidV),
                sprite.getU(fbLightU), sprite.getV(fbLightV));
    }

    private static UvPalette scanOpaqueRegion(TextureAtlasSprite sprite, SpriteContents contents,
                                              int w, int h, int sx0, int sy0, int sx1, int sy1) {
        List<int[]> opaque = new ArrayList<>(64);
        for (int y = sy0; y < sy1; y++) {
            for (int x = sx0; x < sx1; x++) {
                if (!contents.isTransparent(0, x, y)) {
                    opaque.add(new int[] { x, y });
                }
            }
        }
        if (opaque.isEmpty()) {
            return null;
        }
        int n = opaque.size();
        int[] pDark = opaque.get(0);
        int[] pMid = opaque.get(n / 2);
        int[] pLight = opaque.get(Math.min(n - 1, (n * 3) / 4));
        return new UvPalette(
                sprite.getU(toSpriteCoord(pDark[0], w)), sprite.getV(toSpriteCoord(pDark[1], h)),
                sprite.getU(toSpriteCoord(pMid[0], w)), sprite.getV(toSpriteCoord(pMid[1], h)),
                sprite.getU(toSpriteCoord(pLight[0], w)), sprite.getV(toSpriteCoord(pLight[1], h)));
    }

    static float toSpriteCoord(int pixel, int size) {
        return (pixel + 0.5f) * 16.0f / size;
    }
}
