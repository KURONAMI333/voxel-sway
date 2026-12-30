package com.kuronami.voxelsway.client.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kuronami.voxelsway.client.config.BlockBlacklistMatcher;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector.DetectedShape;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector.RawQuad;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for modded cross/crop geometry detection, safety guards,
 * {@link BlockBlacklistMatcher}, 3-layer {@link StaticVoxelShellBuilder} invariants,
 * {@link ChainRingModelBuilder} periodic constants, and 1.20.1 atlas UV scaling.
 */
final class ModdedBlockAndShell1201Test {

    @Test
    void detectsStandardFourQuadCross() {
        List<RawQuad> quads = makeCrossQuads(true);
        assertEquals(DetectedShape.CROSS, ModdedBlockGeometryDetector.classifyQuads(0, quads));
    }

    @Test
    void detectsTwoQuadSingleSidedCross() {
        List<RawQuad> quads = makeCrossQuads(false);
        assertEquals(DetectedShape.CROSS, ModdedBlockGeometryDetector.classifyQuads(0, quads));
    }

    @Test
    void detectsEightQuadCropHashGrid() {
        List<RawQuad> quads = makeCropQuads(true);
        assertEquals(DetectedShape.CROP, ModdedBlockGeometryDetector.classifyQuads(0, quads));
    }

    @Test
    void detectsFourQuadSingleSidedCropHashGrid() {
        List<RawQuad> quads = makeCropQuads(false);
        assertEquals(DetectedShape.CROP, ModdedBlockGeometryDetector.classifyQuads(0, quads));
    }

    @Test
    void detectsModdedChainSubclassAndDoubleBlockHalfEnum() {
        class CustomCopperChain extends ChainBlock {
            CustomCopperChain() {
                super(BlockBehaviour.Properties.of());
            }
        }
        assertTrue(ChainBlock.class.isAssignableFrom(CustomCopperChain.class));
        assertEquals(2, DoubleBlockHalf.values().length);
        assertEquals("lower", DoubleBlockHalf.LOWER.getSerializedName());
        assertEquals("upper", DoubleBlockHalf.UPPER.getSerializedName());
    }

    @Test
    void rejectsFullBlockWithCulledFaces() {
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(6, List.of()));
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(1, makeCrossQuads(true)));
    }

    @Test
    void rejectsUnculledFullCube() {
        List<RawQuad> cube = List.of(
                quad(0, 1, 0, 0, 0, 0, 1, 0, 0, 1, 1, 0),
                quad(0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1, 1),
                quad(0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1),
                quad(1, 1, 0, 1, 0, 0, 1, 0, 1, 1, 1, 1),
                quad(0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0),
                quad(0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1));
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(0, cube));
    }

    @Test
    void rejectsTorchNarrowPost() {
        float lo = 7.0f / 16.0f;
        float hi = 9.0f / 16.0f;
        float top = 10.0f / 16.0f;
        List<RawQuad> torch = List.of(
                quad(lo, top, lo, lo, 0, lo, hi, 0, lo, hi, top, lo),
                quad(lo, top, hi, lo, 0, hi, hi, 0, hi, hi, top, hi),
                quad(lo, top, lo, lo, 0, lo, lo, 0, hi, lo, top, hi),
                quad(hi, top, lo, hi, 0, lo, hi, 0, hi, hi, top, hi),
                quad(lo, top, lo, lo, top, hi, hi, top, hi, hi, top, lo));
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(0, torch));
    }

    @Test
    void rejectsSlabStairsAndFenceBoxGeometry() {
        List<RawQuad> slab = List.of(
                quad(0, 0.5f, 0, 0, 0, 0, 1, 0, 0, 1, 0.5f, 0),
                quad(0, 0.5f, 1, 0, 0, 1, 1, 0, 1, 1, 0.5f, 1),
                quad(0, 0.5f, 0, 0, 0, 0, 0, 0, 1, 0, 0.5f, 1),
                quad(1, 0.5f, 0, 1, 0, 0, 1, 0, 1, 1, 0.5f, 1),
                quad(0, 0.5f, 0, 0, 0.5f, 1, 1, 0.5f, 1, 1, 0.5f, 0),
                quad(0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1));
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(0, slab));

        float f0 = 6.0f / 16.0f;
        float f1 = 10.0f / 16.0f;
        List<RawQuad> fencePost = List.of(
                quad(f0, 1, f0, f0, 0, f0, f1, 0, f0, f1, 1, f0),
                quad(f0, 1, f1, f0, 0, f1, f1, 0, f1, f1, 1, f1),
                quad(f0, 1, f0, f0, 0, f0, f0, 0, f1, f0, 1, f1),
                quad(f1, 1, f0, f1, 0, f0, f1, 0, f1, f1, 1, f1));
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(0, fencePost));

        List<RawQuad> stairs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            stairs.addAll(makeCrossQuads(true));
        }
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(0, stairs));
    }

    @Test
    void rejectsOverSixteenQuad3dResourcePackModel() {
        List<RawQuad> complex3d = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            complex3d.addAll(makeCrossQuads(true));
        }
        assertEquals(DetectedShape.NONE, ModdedBlockGeometryDetector.classifyQuads(0, complex3d));
    }

    @Test
    void enforcesAllSafetyGuards() {
        assertTrue(ModdedBlockGeometryDetector.passesBlockGuards(
                true, false, false, false, true, false, false));

        assertFalse(ModdedBlockGeometryDetector.passesBlockGuards(
                false, false, false, false, true, false, false));
        assertFalse(ModdedBlockGeometryDetector.passesBlockGuards(
                true, true, false, false, true, false, false));
        assertFalse(ModdedBlockGeometryDetector.passesBlockGuards(
                true, false, true, false, true, false, false));
        assertFalse(ModdedBlockGeometryDetector.passesBlockGuards(
                true, false, false, true, true, false, false));
        assertFalse(ModdedBlockGeometryDetector.passesBlockGuards(
                true, false, false, false, false, false, false));
        assertFalse(ModdedBlockGeometryDetector.passesBlockGuards(
                true, false, false, false, true, true, false));
        assertFalse(ModdedBlockGeometryDetector.passesBlockGuards(
                true, false, false, false, true, false, true));
    }

    @Test
    void matchesExactAndWildcardBlacklistEntries() {
        BlockBlacklistMatcher matcher = BlockBlacklistMatcher.compile(List.of(
                "biomesoplenty:glowflower",
                "  Botania:*  ",
                "invalid_no_colon",
                ""));

        assertTrue(matcher.matches("biomesoplenty", "glowflower"));
        assertTrue(matcher.matches("biomesoplenty:glowflower"));
        assertFalse(matcher.matches("biomesoplenty", "wildflower"));

        assertTrue(matcher.matches("botania", "mystical_red_flower"));
        assertTrue(matcher.matches("BOTANIA", "floating_flower"));
        assertFalse(matcher.matches("minecraft", "poppy"));
        assertEquals(List.of("biomesoplenty:glowflower", "botania:*"), matcher.normalizedEntries());
    }

    @Test
    void defaultsToThreeLayersAndBuildsEightAndSixteenQuads() {
        assertEquals(3, StaticVoxelShellBuilder.shellLayers());
        assertEquals(3, StaticVoxelShellBuilder.layerOffsets().length);
        assertFalse(StaticVoxelShellBuilder.hasCachedPlates(null));

        List<BakedQuad> crossBaked = makeBakedCrossQuads();
        StaticVoxelShellBuilder.BuildResult crossRes = StaticVoxelShellBuilder.buildStackedShell(null, crossBaked);
        assertTrue(crossRes.transformed());
        assertEquals(2, crossRes.plates().length);
        assertEquals(8, crossRes.quads().size());

        List<BakedQuad> cropBaked = makeBakedCropQuads();
        StaticVoxelShellBuilder.BuildResult cropRes = StaticVoxelShellBuilder.buildStackedShell(null, cropBaked);
        assertTrue(cropRes.transformed());
        assertEquals(4, cropRes.plates().length);
        assertEquals(16, cropRes.quads().size());

        List<BakedQuad> over16 = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            over16.addAll(crossBaked);
        }
        StaticVoxelShellBuilder.BuildResult skipped = StaticVoxelShellBuilder.buildStackedShell(null, over16);
        assertFalse(skipped.transformed());
        assertEquals(0, skipped.plates().length);
        assertEquals(20, skipped.quads().size());
    }

    @Test
    void preservesEvenFourRingPeriodicConstantsAndZeroOffset() {
        assertEquals(4, ChainRingModelBuilder.RINGS_PER_BLOCK);
        assertEquals(0, ChainRingModelBuilder.RINGS_PER_BLOCK % 2);
        assertEquals(4.0, ChainRingModelBuilder.PITCH_VX, 1.0e-9);
        assertEquals(6.0, ChainRingModelBuilder.RING_LEN_VX, 1.0e-9);
        assertEquals(-0.03125f, ChainRingModelBuilder.DYNAMIC_CHAIN_CENTER_OFFSET, 1.0e-7f);
    }

    @Test
    void mapsSpritePixelCentersToSixteenScaleAtlasCoords() {
        assertEquals(0.5f, ChainRingModelBuilder.toSpriteCoord(0, 16), 1.0e-6f);
        assertEquals(1.5f, ChainRingModelBuilder.toSpriteCoord(1, 16), 1.0e-6f);
        assertEquals(15.5f, ChainRingModelBuilder.toSpriteCoord(15, 16), 1.0e-6f);
        assertEquals(0.25f, ChainRingModelBuilder.toSpriteCoord(0, 32), 1.0e-6f);
        assertEquals(15.75f, ChainRingModelBuilder.toSpriteCoord(31, 32), 1.0e-6f);
        assertEquals(0.75f, ChainRingModelBuilder.toSpriteCoord(1, 32), 1.0e-6f);
    }

    private static RawQuad quad(float x0, float y0, float z0,
                                float x1, float y1, float z1,
                                float x2, float y2, float z2,
                                float x3, float y3, float z3) {
        return new RawQuad(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3);
    }

    private static RawQuad reverse(RawQuad q) {
        return new RawQuad(q.x3(), q.y3(), q.z3(), q.x2(), q.y2(), q.z2(),
                q.x1(), q.y1(), q.z1(), q.x0(), q.y0(), q.z0());
    }

    private static List<RawQuad> makeCrossQuads(boolean doubleSided) {
        float a = 0.15f;
        float b = 0.85f;
        RawQuad d1 = quad(a, 1.0f, a, a, 0.0f, a, b, 0.0f, b, b, 1.0f, b);
        RawQuad d2 = quad(a, 1.0f, b, a, 0.0f, b, b, 0.0f, a, b, 1.0f, a);
        if (doubleSided) {
            return List.of(d1, reverse(d1), d2, reverse(d2));
        }
        return List.of(d1, d2);
    }

    private static List<RawQuad> makeCropQuads(boolean doubleSided) {
        RawQuad x0 = quad(0.0f, 1.0f, 0.25f, 0.0f, 0.0f, 0.25f, 1.0f, 0.0f, 0.25f, 1.0f, 1.0f, 0.25f);
        RawQuad x1 = quad(0.0f, 1.0f, 0.75f, 0.0f, 0.0f, 0.75f, 1.0f, 0.0f, 0.75f, 1.0f, 1.0f, 0.75f);
        RawQuad z0 = quad(0.25f, 1.0f, 0.0f, 0.25f, 0.0f, 0.0f, 0.25f, 0.0f, 1.0f, 0.25f, 1.0f, 1.0f);
        RawQuad z1 = quad(0.75f, 1.0f, 0.0f, 0.75f, 0.0f, 0.0f, 0.75f, 0.0f, 1.0f, 0.75f, 1.0f, 1.0f);
        if (doubleSided) {
            return List.of(x0, reverse(x0), x1, reverse(x1), z0, reverse(z0), z1, reverse(z1));
        }
        return List.of(x0, x1, z0, z1);
    }

    private static List<BakedQuad> makeBakedCrossQuads() {
        List<BakedQuad> out = new ArrayList<>();
        for (RawQuad rq : makeCrossQuads(true)) {
            out.add(toBakedQuad(rq));
        }
        return out;
    }

    private static List<BakedQuad> makeBakedCropQuads() {
        List<BakedQuad> out = new ArrayList<>();
        for (RawQuad rq : makeCropQuads(true)) {
            out.add(toBakedQuad(rq));
        }
        return out;
    }

    private static BakedQuad toBakedQuad(RawQuad rq) {
        int[] v = new int[32];
        put(v, 0, rq.x0(), rq.y0(), rq.z0(), 0f, 0f);
        put(v, 1, rq.x1(), rq.y1(), rq.z1(), 0f, 1f);
        put(v, 2, rq.x2(), rq.y2(), rq.z2(), 1f, 1f);
        put(v, 3, rq.x3(), rq.y3(), rq.z3(), 1f, 0f);
        return new BakedQuad(v, 0, Direction.NORTH, null, false);
    }

    private static void put(int[] v, int idx, float x, float y, float z, float u, float vt) {
        int o = idx * 8;
        v[o] = Float.floatToRawIntBits(x);
        v[o + 1] = Float.floatToRawIntBits(y);
        v[o + 2] = Float.floatToRawIntBits(z);
        v[o + 3] = -1;
        v[o + 4] = Float.floatToRawIntBits(u);
        v[o + 5] = Float.floatToRawIntBits(vt);
    }
}
