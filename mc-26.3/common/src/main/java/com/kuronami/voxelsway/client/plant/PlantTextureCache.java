package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.core.grid.VoxelColor;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.impl.texture.TextureSamplerUtil;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.BeetrootBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/**
 * Loads, resamples (16x16), and caches vanilla/resource-pack plant textures, and provides 1/16
 * world-aligned voxel rasterizers for cross plants, `#` crops, wall/hanging vines, and pinned
 * cobweb membranes.
 */
public final class PlantTextureCache {

    private static final int[] CARROT_POTATO_STAGES = { 0, 0, 1, 1, 2, 2, 2, 3 };
    private static final int[] FALLBACK_PLANT_16 = createFallback16(0xFF4D8A38);
    private static final int[] FALLBACK_COBWEB_16 = createFallback16(0xFFE6E6E6);

    private static final Identifier TEX_CAVE_VINES = blockTex("cave_vines");
    private static final Identifier TEX_CAVE_VINES_LIT = blockTex("cave_vines_lit");
    private static final Identifier TEX_CAVE_VINES_PLANT = blockTex("cave_vines_plant");
    private static final Identifier TEX_CAVE_VINES_PLANT_LIT = blockTex("cave_vines_plant_lit");
    private static final Identifier TEX_SUNFLOWER_BOTTOM = blockTex("sunflower_bottom");
    private static final Identifier TEX_SUNFLOWER_TOP = blockTex("sunflower_top");
    private static final Identifier TEX_SUNFLOWER_FRONT = blockTex("sunflower_front");
    private static final Identifier TEX_SUNFLOWER_BACK = blockTex("sunflower_back");
    private static final Identifier TEX_PITCHER_BOTTOM = blockTex("pitcher_crop_bottom_stage_4");
    private static final Identifier TEX_PITCHER_TOP = blockTex("pitcher_crop_top_stage_4");

    private static final Map<Identifier, int[]> CACHE = new ConcurrentHashMap<>();

    private PlantTextureCache() {
    }

    public static void clear() {
        CACHE.clear();
    }

    private static Identifier blockTex(String name) {
        return Identifier.withDefaultNamespace("textures/block/" + name + ".png");
    }

    private static int[] createFallback16(int argb) {
        int[] arr = new int[256];
        Arrays.fill(arr, argb);
        return arr;
    }

    public static Identifier resolveBlockTexture(BlockState state) {
        if (state == null) {
            return blockTex("short_grass");
        }
        Block b = state.getBlock();
        if (b == Blocks.CAVE_VINES) {
            boolean lit = state.hasProperty(CaveVines.BERRIES) && state.getValue(CaveVines.BERRIES);
            return lit ? TEX_CAVE_VINES_LIT : TEX_CAVE_VINES;
        }
        if (b == Blocks.CAVE_VINES_PLANT) {
            boolean lit = state.hasProperty(CaveVines.BERRIES) && state.getValue(CaveVines.BERRIES);
            return lit ? TEX_CAVE_VINES_PLANT_LIT : TEX_CAVE_VINES_PLANT;
        }
        if (b == Blocks.TALL_GRASS) {
            return isUpper(state) ? blockTex("tall_grass_top") : blockTex("tall_grass_bottom");
        }
        if (b == Blocks.LARGE_FERN) {
            return isUpper(state) ? blockTex("large_fern_top") : blockTex("large_fern_bottom");
        }
        if (b == Blocks.TALL_SEAGRASS) {
            return isUpper(state) ? blockTex("tall_seagrass_top") : blockTex("tall_seagrass_bottom");
        }
        if (b == Blocks.SUNFLOWER) {
            return isUpper(state) ? TEX_SUNFLOWER_FRONT : TEX_SUNFLOWER_BOTTOM;
        }
        if (b == Blocks.LILAC) {
            return isUpper(state) ? blockTex("lilac_top") : blockTex("lilac_bottom");
        }
        if (b == Blocks.ROSE_BUSH) {
            return isUpper(state) ? blockTex("rose_bush_top") : blockTex("rose_bush_bottom");
        }
        if (b == Blocks.PEONY) {
            return isUpper(state) ? blockTex("peony_top") : blockTex("peony_bottom");
        }
        if (b == Blocks.PITCHER_PLANT) {
            return isUpper(state) ? TEX_PITCHER_TOP : TEX_PITCHER_BOTTOM;
        }
        if (b == Blocks.WHEAT) {
            int age = state.hasProperty(CropBlock.AGE) ? clamp(state.getValue(CropBlock.AGE), 0, 7) : 0;
            return blockTex("wheat_stage" + age);
        }
        if (b == Blocks.CARROTS) {
            int age = state.hasProperty(CropBlock.AGE) ? clamp(state.getValue(CropBlock.AGE), 0, 7) : 0;
            return blockTex("carrots_stage" + CARROT_POTATO_STAGES[age]);
        }
        if (b == Blocks.POTATOES) {
            int age = state.hasProperty(CropBlock.AGE) ? clamp(state.getValue(CropBlock.AGE), 0, 7) : 0;
            return blockTex("potatoes_stage" + CARROT_POTATO_STAGES[age]);
        }
        if (b == Blocks.BEETROOTS) {
            int age = state.hasProperty(BeetrootBlock.AGE) ? clamp(state.getValue(BeetrootBlock.AGE), 0, 3) : 0;
            return blockTex("beetroots_stage" + age);
        }

        Identifier key = BuiltInRegistries.BLOCK.getKey(b);
        return Identifier.fromNamespaceAndPath(key.getNamespace(), "textures/block/" + key.getPath() + ".png");
    }

    private static boolean isUpper(BlockState state) {
        return state.hasProperty(DoublePlantBlock.HALF)
                && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER;
    }

    public static int[] getTexture16(BlockState state) {
        Identifier loc = resolveBlockTexture(state);
        return getTexture16(loc, state != null && state.is(Blocks.COBWEB));
    }

    public static int[] getTexture16(Identifier loc) {
        return getTexture16(loc, false);
    }

    private static int[] getTexture16(Identifier loc, boolean cobwebFallback) {
        if (loc == null) {
            return cobwebFallback ? FALLBACK_COBWEB_16 : FALLBACK_PLANT_16;
        }
        int[] cached = CACHE.get(loc);
        if (cached != null) {
            return cached;
        }
        TextureSamplerUtil.PixelBuffer pb = TextureSamplerUtil.loadResourceArgb(loc);
        if (pb == null || pb.argb() == null || pb.width() <= 0 || pb.height() <= 0) {
            int[] fb = cobwebFallback ? FALLBACK_COBWEB_16 : FALLBACK_PLANT_16;
            CACHE.put(loc, fb);
            return fb;
        }
        int w = pb.width();
        int h = pb.height();
        // Animated vertical strips (kelp, seagrass) store frame 0 in the top w x w pixels.
        int frameH = Math.min(w, h);
        int[] out = new int[256];
        if (w == 16 && frameH == 16) {
            System.arraycopy(pb.argb(), 0, out, 0, 256);
        } else {
            VoxelColor.sampleNearest(pb.argb(), w, frameH, 16, 16, out);
        }
        CACHE.put(loc, out);
        return out;
    }

    public static int[] getSunflowerStemTexture16() {
        return getTexture16(TEX_SUNFLOWER_TOP, false);
    }

    public static int[] getSunflowerFrontTexture16() {
        return getTexture16(TEX_SUNFLOWER_FRONT, false);
    }

    public static int[] getSunflowerBackTexture16() {
        return getTexture16(TEX_SUNFLOWER_BACK, false);
    }

    public static int applyBiomeTint(int argb, int tintRgb) {
        if (tintRgb == -1) {
            return argb;
        }
        int a = argb & 0xFF000000;
        int tr = (tintRgb >>> 16) & 0xFF;
        int tg = (tintRgb >>> 8) & 0xFF;
        int tb = tintRgb & 0xFF;
        int r = (((argb >>> 16) & 0xFF) * tr) / 255;
        int g = (((argb >>> 8) & 0xFF) * tg) / 255;
        int b = ((argb & 0xFF) * tb) / 255;
        return a | (clamp255(r) << 16) | (clamp255(g) << 8) | clamp255(b);
    }

    public static int packPlantColor(int argb, int tintRgb, boolean detectGlowBerry) {
        return packPlantColor(argb, tintRgb, detectGlowBerry, false);
    }

    public static int packPlantColor(int argb, int tintRgb, boolean detectGlowBerry, boolean brightenFoliage) {
        int a = (argb >>> 24) & 0xFF;
        if (a < 128) {
            return VoxelColor.EMPTY;
        }
        int tinted = applyBiomeTint(argb, tintRgb);
        int r = (tinted >>> 16) & 0xFF;
        int g = (tinted >>> 8) & 0xFF;
        int b = tinted & 0xFF;
        boolean emissive = detectGlowBerry && r > 180 && g > 125 && b < 110;
        if (brightenFoliage && !emissive) {
            // Compensate for VoxelMeshSubmitter block-face directional shade (0.6-0.8x) so promoted
            // ground foliage blends seamlessly with vanilla unshaded cross models.
            r = clamp255((r * 295) >> 8);
            g = clamp255((g * 295) >> 8);
            b = clamp255((b * 295) >> 8);
        }
        // Quantize to 5-bit/channel-style 32-step palette bins so VoxelMesher greedy-merges
        // adjacent leaf/stem pixels cleanly while preserving authentic Minecraft pixel color.
        if (!emissive) {
            r = r >= 240 ? 255 : Math.min(255, (r & 0xE0) + 16);
            g = g >= 240 ? 255 : Math.min(255, (g & 0xE0) + 16);
            b = b >= 240 ? 255 : Math.min(255, (b & 0xE0) + 16);
        }
        return VoxelColor.pack(r, g, b, emissive);
    }

    /**
     * Rasterizes a vanilla cross plant as an axis-aligned 1/16 {@code +} cross with quadratic bend
     * {@code h*h}. Axis-aligned planes greedy-mesh cleanly into crisp 1-voxel-thick blades with
     * 4x-5x fewer quads than staircase-diagonal planes.
     */
    public static void rasterizeCrossPlant(
            VoxelField field,
            int[] tex16,
            int tintRgb,
            double baseX,
            double baseY,
            double baseZ,
            double tiltX,
            double tiltZ,
            boolean ceilingHung,
            boolean emissiveBerries
    ) {
        if (field == null || tex16 == null || tex16.length < 256) {
            return;
        }
        double tiltSq = tiltX * tiltX + tiltZ * tiltZ;
        double yScale = Math.sqrt(Math.max(0.35, 1.0 - 0.55 * tiltSq));
        int vSteps = tiltSq > 0.04 ? 30 : 15;
        double vMul = tiltSq > 0.04 ? 0.5 : 1.0;

        for (int iv = 0; iv <= vSteps; iv++) {
            double v = iv * vMul;
            int ty = Math.min(15, (int) (v + 0.25));
            double yLocal = 1.0 - (v / 15.0);
            double h = ceilingHung ? (1.0 - yLocal) : yLocal;
            double bend = h * h;
            double dx = tiltX * bend;
            double dz = tiltZ * bend;
            double pixelCenterY = (0.5 + yLocal * 15.0) / 16.0;
            double py = ceilingHung
                    ? (baseY + 1.0 - (1.0 - pixelCenterY) * yScale)
                    : (baseY + pixelCenterY * yScale);
            int vy = (int) Math.floor(py * 16.0);
            int centerVx = (int) Math.floor((baseX + 0.5 + dx) * 16.0);
            int centerVz = (int) Math.floor((baseZ + 0.5 + dz) * 16.0);

            int row = ty * 16;
            for (int tx = 0; tx < 16; tx++) {
                int packed = packPlantColor(tex16[row + tx], tintRgb, emissiveBerries, !ceilingHung);
                if (packed == VoxelColor.EMPTY) {
                    continue;
                }
                double span = (tx + 0.5) / 16.0;
                int vx = (int) Math.floor((baseX + span + dx) * 16.0);
                int vz = (int) Math.floor((baseZ + span + dz) * 16.0);
                field.setWorldVoxel(vx, vy, centerVz, packed);
                field.setWorldVoxel(centerVx, vy, vz, packed);
            }
        }
    }

    /**
     * Rasterizes one block segment of a multi-block cross column (kelp, cave vines, weeping/twisting
     * vines) using a continuous global curve {@code f(s) = 0.35*s + 0.65*s^2} across {@code totalLen}
     * blocks as an axis-aligned 1/16 {@code +} cross so adjacent blocks connect seamlessly without
     * staircase quad bloat.
     */
    public static void rasterizeCrossPlantSegment(
            VoxelField field,
            int[] tex16,
            int tintRgb,
            double tipOffsetX,
            double tipOffsetZ,
            double anchorY,
            double yCompression,
            int segIndex,
            int totalLen,
            boolean ceilingHung,
            boolean emissiveBerries
    ) {
        if (field == null || tex16 == null || tex16.length < 256) {
            return;
        }
        int len = Math.max(1, totalLen);
        boolean steep = (tipOffsetX * tipOffsetX + tipOffsetZ * tipOffsetZ) > (0.25 * len * len);
        int vSteps = steep ? 30 : 15;
        double vMul = steep ? 0.5 : 1.0;

        for (int iv = 0; iv <= vSteps; iv++) {
            double v = iv * vMul;
            int ty = Math.min(15, (int) (v + 0.25));
            double yLocal = 1.0 - (v / 15.0);
            double h = ceilingHung ? (1.0 - yLocal) : yLocal;
            double s = Math.max(0.0, Math.min(1.0, (segIndex + h) / (double) len));
            double bend = 0.35 * s + 0.65 * s * s;
            double dx = tipOffsetX * bend;
            double dz = tipOffsetZ * bend;
            double distFromAnchor = (segIndex + (0.5 + h * 15.0) / 16.0) * yCompression;
            double py = ceilingHung ? (anchorY - distFromAnchor) : (anchorY + distFromAnchor);
            int vy = (int) Math.floor(py * 16.0);
            int centerVx = (int) Math.floor((0.5 + dx) * 16.0);
            int centerVz = (int) Math.floor((0.5 + dz) * 16.0);

            int row = ty * 16;
            for (int tx = 0; tx < 16; tx++) {
                int packed = packPlantColor(tex16[row + tx], tintRgb, emissiveBerries, !ceilingHung);
                if (packed == VoxelColor.EMPTY) {
                    continue;
                }
                double span = (tx + 0.5) / 16.0;
                int vx = (int) Math.floor((span + dx) * 16.0);
                int vz = (int) Math.floor((span + dz) * 16.0);
                field.setWorldVoxel(vx, vy, centerVz, packed);
                field.setWorldVoxel(centerVx, vy, vz, packed);
            }
        }
    }

    /**
     * Rasterizes a sunflower upper half: short stem cross in the lower half plus the front/back
     * flower disc tilted gently toward east (+X) like vanilla's sunflower head.
     */
    public static void rasterizeSunflowerUpper(
            VoxelField field,
            double baseX,
            double baseY,
            double baseZ,
            double tiltX,
            double tiltZ
    ) {
        if (field == null) {
            return;
        }
        int[] stemTex = getSunflowerStemTexture16();
        int[] frontTex = getSunflowerFrontTexture16();
        int[] backTex = getSunflowerBackTexture16();

        // Lower 8 rows of sunflower_top.png form the stem connecting to sunflower_bottom.
        rasterizeCrossPlant(field, stemTex, -1, baseX, baseY, baseZ, tiltX * 0.45, tiltZ * 0.45, false, false);

        // Flower head disc centered near upper half, tilted +X like vanilla sunflower.json.
        double headCenterX = baseX + 0.55 + tiltX * 0.65;
        double headCenterY = baseY + 0.50;
        double headCenterZ = baseZ + 0.50 + tiltZ * 0.65;
        for (int iv = 0; iv <= 30; iv++) {
            double v = iv * 0.5;
            int ty = Math.min(15, (int) (v + 0.25));
            double vNorm = (7.5 - v) / 16.0;
            double py = headCenterY + vNorm * 0.92;
            double xTilt = -vNorm * 0.36;
            int vy = (int) Math.floor(py * 16.0);
            int row = ty * 16;
            for (int iu = 0; iu <= 30; iu++) {
                double u = iu * 0.5;
                int tx = Math.min(15, (int) (u + 0.25));
                int frontPacked = packPlantColor(frontTex[row + tx], -1, false);
                int backPacked = packPlantColor(backTex[row + tx], -1, false);
                if (frontPacked == VoxelColor.EMPTY && backPacked == VoxelColor.EMPTY) {
                    continue;
                }
                double uNorm = (u - 7.5) / 16.0;
                double pz = headCenterZ + uNorm * 0.88;
                double pxFront = headCenterX + xTilt + 0.03;
                double pxBack = headCenterX + xTilt - 0.03;
                int vz = (int) Math.floor(pz * 16.0);
                if (frontPacked != VoxelColor.EMPTY) {
                    field.setWorldVoxel((int) Math.floor(pxFront * 16.0), vy, vz, frontPacked);
                }
                if (backPacked != VoxelColor.EMPTY) {
                    field.setWorldVoxel((int) Math.floor(pxBack * 16.0), vy, vz, backPacked);
                }
            }
        }
    }

    /**
     * Rasterizes vanilla's `#` 4-plane crop shape ({@code x=4/16, 12/16} and {@code z=4/16, 12/16})
     * recessed by 1/16 to match farmland height, bending toward {@code (tiltX, tiltZ)} at the top.
     */
    public static void rasterizeCropPlant(
            VoxelField field,
            int[] tex16,
            int tintRgb,
            double tiltX,
            double tiltZ
    ) {
        if (field == null || tex16 == null || tex16.length < 256) {
            return;
        }
        double tiltSq = tiltX * tiltX + tiltZ * tiltZ;
        double yScale = Math.sqrt(Math.max(0.45, 1.0 - 0.50 * tiltSq));

        int vSteps = tiltSq > 0.04 ? 30 : 15;
        double vMul = tiltSq > 0.04 ? 0.5 : 1.0;

        for (int iv = 0; iv <= vSteps; iv++) {
            double v = iv * vMul;
            int ty = Math.min(15, (int) (v + 0.25));
            double h = 1.0 - (v / 15.0);
            double bend = h * h;
            double dx = tiltX * bend;
            double dz = tiltZ * bend;
            int vy = (int) Math.floor((0.5 + h * 15.0) * yScale) - 1;
            int vx4 = (int) Math.floor((0.25 + dx) * 16.0);
            int vx12 = (int) Math.floor((0.75 + dx) * 16.0);
            int vz4 = (int) Math.floor((0.25 + dz) * 16.0);
            int vz12 = (int) Math.floor((0.75 + dz) * 16.0);

            int row = ty * 16;
            for (int tx = 0; tx < 16; tx++) {
                int packed = packPlantColor(tex16[row + tx], tintRgb, false, true);
                if (packed == VoxelColor.EMPTY) {
                    continue;
                }
                double span = (tx + 0.5) / 16.0;
                int vzSpan = (int) Math.floor((span + dz) * 16.0);
                field.setWorldVoxel(vx4, vy, vzSpan, packed);
                field.setWorldVoxel(vx12, vy, vzSpan, packed);
                int vxSpan = (int) Math.floor((span + dx) * 16.0);
                field.setWorldVoxel(vxSpan, vy, vz4, packed);
                field.setWorldVoxel(vxSpan, vy, vz12, packed);
            }
        }
    }

    /**
     * Rasterizes a {@code VineBlock} with active {@code NORTH/SOUTH/EAST/WEST/UP} faces flush
     * against block walls ({@code 0.5/16} and {@code 15.5/16}) and continuous global bending.
     */
    public static void rasterizeVineFace(
            VoxelField field,
            int[] tex16,
            int tintRgb,
            boolean north,
            boolean south,
            boolean east,
            boolean west,
            boolean up,
            double baseY,
            double tiltX,
            double tiltZ,
            int segIndex,
            int totalLen,
            boolean wallPinned
    ) {
        if (field == null || tex16 == null || tex16.length < 256) {
            return;
        }
        if (up) {
            double upY = baseY + 15.0 / 16.0;
            int vy = (int) Math.floor(upY * 16.0);
            for (int ty = 0; ty < 16; ty++) {
                int row = ty * 16;
                for (int tx = 0; tx < 16; tx++) {
                    int packed = packPlantColor(tex16[row + tx], tintRgb, false);
                    if (packed != VoxelColor.EMPTY) {
                        field.setWorldVoxel(tx, vy, ty, packed);
                    }
                }
            }
        }
        if (!north && !south && !east && !west) {
            return;
        }

        int len = Math.max(1, totalLen);
        for (int ty = 0; ty < 16; ty++) {
            double yLocal = 1.0 - (ty / 15.0);
            double h = 1.0 - yLocal;
            double s = Math.max(0.0, Math.min(1.0, (segIndex + h) / (double) len));
            double bend = wallPinned ? 0.0 : (0.35 * s + 0.65 * s * s);
            double dx = tiltX * bend;
            double dz = tiltZ * bend;
            double yCenter = (0.5 + yLocal * 15.0) / 16.0;
            int vy = (int) Math.floor((baseY + yCenter) * 16.0);
            int vzNorth = (int) Math.floor((0.5 / 16.0 + dz) * 16.0);
            int vzSouth = (int) Math.floor((15.5 / 16.0 + dz) * 16.0);
            int vxWest = (int) Math.floor((0.5 / 16.0 + dx) * 16.0);
            int vxEast = (int) Math.floor((15.5 / 16.0 + dx) * 16.0);

            int row = ty * 16;
            for (int tx = 0; tx < 16; tx++) {
                int packed = packPlantColor(tex16[row + tx], tintRgb, false, true);
                if (packed == VoxelColor.EMPTY) {
                    continue;
                }
                double span = (tx + 0.5) / 16.0;
                if (north) {
                    field.setWorldVoxel((int) Math.floor((span + dx) * 16.0), vy, vzNorth, packed);
                }
                if (south) {
                    field.setWorldVoxel((int) Math.floor((span + dx) * 16.0), vy, vzSouth, packed);
                }
                if (west) {
                    field.setWorldVoxel(vxWest, vy, (int) Math.floor((span + dz) * 16.0), packed);
                }
                if (east) {
                    field.setWorldVoxel(vxEast, vy, (int) Math.floor((span + dz) * 16.0), packed);
                }
            }
        }
    }

    /**
     * Rasterizes a 4-corner-pinned axis-aligned {@code +} cobweb membrane whose interior sags by
     * {@code (sagX, sagY, sagZ)} weighted by {@code sin(PI * u) * sin(PI * v)}.
     */
    public static void rasterizeCobweb(
            VoxelField field,
            int[] tex16,
            double sagX,
            double sagY,
            double sagZ
    ) {
        if (field == null || tex16 == null || tex16.length < 256) {
            return;
        }
        for (int ty = 0; ty < 16; ty++) {
            double vNorm = ty / 15.0;
            double sinV = Math.sin(Math.PI * vNorm);
            double baseY = (0.5 + (15.0 - ty)) / 16.0;

            int row = ty * 16;
            for (int tx = 0; tx < 16; tx++) {
                int packed = packPlantColor(tex16[row + tx], -1, false);
                if (packed == VoxelColor.EMPTY) {
                    continue;
                }
                double uNorm = tx / 15.0;
                double w = Math.sin(Math.PI * uNorm) * sinV;
                double dx = sagX * w;
                double dy = sagY * w;
                double dz = sagZ * w;

                double span = (tx + 0.5) / 16.0;
                int vy = (int) Math.floor((baseY + dy) * 16.0);
                field.setWorldVoxel((int) Math.floor((span + dx) * 16.0), vy,
                        (int) Math.floor((0.5 + dz) * 16.0), packed);
                field.setWorldVoxel((int) Math.floor((0.5 + dx) * 16.0), vy,
                        (int) Math.floor((span + dz) * 16.0), packed);
            }
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static int clamp255(int v) {
        return Math.max(0, Math.min(255, v));
    }

    /**
     * Resolves the biome/resource tint of a block state at a world position via the 26.3
     * {@link BlockTintSource} API, falling back to {@code -1} when uncolored.
     */
    public static int blockColor(Minecraft mc, BlockState state, BlockAndTintGetter level, BlockPos pos) {
        if (mc == null || state == null || level == null || pos == null) {
            return -1;
        }
        BlockTintSource source = mc.getBlockColors().getTintSource(state, 0);
        if (source == null) {
            return -1;
        }
        return source.colorInWorld(state, level, pos);
    }
}
