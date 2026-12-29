package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime.WorldPassBatch;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Unified lookup, chunk-section invalidation, and short-lived retiring mesh overlap buffer across
 * all dynamic block services (pendulums, hanging plants, underwater plants, cobwebs, and foliage
 * parting).
 */
public final class DynamicBlockRegistry {

    public static final int RETIRE_TTL_TICKS = 8;
    private static final int MAX_RETIRING = 512;

    private static final class RetiringItem {
        final BakedVoxelMesh singleColor;
        final BakedVoxelMesh singleShadow;
        final BakedVoxelMesh[] chunkColors;
        final BakedVoxelMesh[] chunkShadows;
        final int chunkCount;
        final double wx;
        final double wy;
        final double wz;
        final float midYOffset;
        final float boundRadius;
        final int packedLight;
        final boolean allowShadow;
        final boolean rotate45;
        int ttl;

        RetiringItem(BakedVoxelMesh singleColor, BakedVoxelMesh singleShadow,
                     BakedVoxelMesh[] chunkColors, BakedVoxelMesh[] chunkShadows, int chunkCount,
                     double wx, double wy, double wz, float midYOffset, float boundRadius,
                     int packedLight, boolean allowShadow, boolean rotate45) {
            this.singleColor = singleColor;
            this.singleShadow = singleShadow;
            this.chunkColors = chunkColors;
            this.chunkShadows = chunkShadows;
            this.chunkCount = chunkCount;
            this.wx = wx;
            this.wy = wy;
            this.wz = wz;
            this.midYOffset = midYOffset;
            this.boundRadius = boundRadius;
            this.packedLight = packedLight;
            this.allowShadow = allowShadow;
            this.rotate45 = rotate45;
            this.ttl = RETIRE_TTL_TICKS;
        }
    }

    private static final List<RetiringItem> RETIRING = new ArrayList<>(64);

    private DynamicBlockRegistry() {
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        return (VoxelSwayConfigState.isHangingChainsAndLanternsActive() && VoxPendulumService.isDynamicBlock(pos))
                || (VoxelSwayConfigState.isHangingPlantsActive() && VoxHangingPlantService.isDynamicBlock(pos))
                || (VoxelSwayConfigState.isUnderwaterPlantsActive() && VoxUnderwaterPlantService.isDynamicBlock(pos))
                || (VoxelSwayConfigState.isCobwebsActive() && VoxCobwebService.isDynamicBlock(pos))
                || (VoxelSwayConfigState.isFoliagePartingActive() && VoxFoliagePartingService.isDynamicBlock(pos));
    }

    public static void retireSingle(BakedVoxelMesh colorMesh, BakedVoxelMesh shadowMesh,
                                    double wx, double wy, double wz, float midYOffset, float boundRadius,
                                    int packedLight, boolean allowShadow, boolean rotate45) {
        if (colorMesh == null || colorMesh.quadCount() <= 0) {
            return;
        }
        if (RETIRING.size() >= MAX_RETIRING) {
            RETIRING.remove(0);
        }
        RETIRING.add(new RetiringItem(colorMesh, shadowMesh, null, null, 0,
                wx, wy, wz, midYOffset, boundRadius, packedLight, allowShadow, rotate45));
    }

    public static void retireChunks(BakedVoxelMesh[] colorChunks, BakedVoxelMesh[] shadowChunks, int chunkCount,
                                    double wx, double wy, double wz, float midYOffset, float boundRadius,
                                    int packedLight, boolean allowShadow, boolean rotate45) {
        if (colorChunks == null || chunkCount <= 0) {
            return;
        }
        boolean any = false;
        for (int i = 0; i < chunkCount; i++) {
            if (colorChunks[i] != null && colorChunks[i].quadCount() > 0) {
                any = true;
                break;
            }
        }
        if (!any) {
            return;
        }
        if (RETIRING.size() >= MAX_RETIRING) {
            RETIRING.remove(0);
        }
        RETIRING.add(new RetiringItem(null, null, colorChunks, shadowChunks, chunkCount,
                wx, wy, wz, midYOffset, boundRadius, packedLight, allowShadow, rotate45));
    }

    public static void tickRetiring() {
        if (RETIRING.isEmpty()) {
            return;
        }
        Iterator<RetiringItem> it = RETIRING.iterator();
        while (it.hasNext()) {
            RetiringItem item = it.next();
            if (--item.ttl <= 0) {
                it.remove();
            }
        }
    }

    public static void clearRetiring() {
        RETIRING.clear();
    }

    public static void renderRetiring(WorldPassBatch batch) {
        if (RETIRING.isEmpty() || !batch.hasServiceBudget()) {
            return;
        }
        for (int i = 0; i < RETIRING.size(); i++) {
            if (!batch.hasServiceBudget()) {
                break;
            }
            RetiringItem item = RETIRING.get(i);
            if (batch.shadowPass && !item.allowShadow) {
                continue;
            }
            float offX = (float) (item.wx - batch.camPos.x);
            float offY = (float) (item.wy - batch.camPos.y);
            float offZ = (float) (item.wz - batch.camPos.z);
            if (!batch.isVisible(offX + 0.5f, offY + item.midYOffset, offZ + 0.5f,
                    item.boundRadius, 28.0 * 28.0)) {
                continue;
            }
            if (item.singleColor != null) {
                BakedVoxelMesh mesh = batch.shadowPass ? item.singleShadow : item.singleColor;
                if (item.rotate45) {
                    batch.submitRotated45(mesh, item.packedLight, offX, offY, offZ);
                } else {
                    batch.submit(mesh, item.packedLight, offX, offY, offZ);
                }
            } else if (item.chunkColors != null) {
                BakedVoxelMesh[] arr = batch.shadowPass ? item.chunkShadows : item.chunkColors;
                if (arr == null) {
                    continue;
                }
                for (int c = 0; c < item.chunkCount; c++) {
                    if (item.rotate45) {
                        batch.submitRotated45(arr[c], item.packedLight, offX, offY, offZ);
                    } else {
                        batch.submit(arr[c], item.packedLight, offX, offY, offZ);
                    }
                }
            }
        }
    }

    public static void markSectionDirty(Minecraft mc, BlockPos pos) {
        if (mc == null || mc.levelExtractor == null || pos == null) {
            return;
        }
        mc.levelExtractor.setSectionDirty(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
    }

    public static void markColumnSectionsDirty(Minecraft mc, BlockPos topPos, int blockSpan) {
        if (mc == null || mc.levelExtractor == null || topPos == null) {
            return;
        }
        int cx = topPos.getX() >> 4;
        int cz = topPos.getZ() >> 4;
        int minSy = (topPos.getY() - Math.max(1, blockSpan) - 1) >> 4;
        int maxSy = topPos.getY() >> 4;
        for (int sy = minSy; sy <= maxSy; sy++) {
            mc.levelExtractor.setSectionDirty(cx, sy, cz);
        }
    }

    public static void markVerticalRangeDirty(Minecraft mc, int x, int minY, int maxY, int z) {
        if (mc == null || mc.levelExtractor == null) {
            return;
        }
        int lo = Math.min(minY, maxY);
        int hi = Math.max(minY, maxY);
        int cx = x >> 4;
        int cz = z >> 4;
        int minSy = lo >> 4;
        int maxSy = hi >> 4;
        for (int sy = minSy; sy <= maxSy; sy++) {
            mc.levelExtractor.setSectionDirty(cx, sy, cz);
        }
    }

    public static void markSectionsDirtyBatch(Minecraft mc, Collection<BlockPos> positions) {
        if (mc == null || mc.levelExtractor == null || positions == null || positions.isEmpty()) {
            return;
        }
        Set<Long> seen = new HashSet<>();
        for (BlockPos pos : positions) {
            if (pos == null) {
                continue;
            }
            long key = SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
            if (seen.add(key)) {
                mc.levelExtractor.setSectionDirty(
                        SectionPos.x(key), SectionPos.y(key), SectionPos.z(key));
            }
        }
    }
}
