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
 *
 * <p>When a dynamic block demotes back to vanilla (exiting radius, budget eviction, or config OFF),
 * its last baked mesh stays in the retiring queue for {@link #RETIRE_TTL_TICKS} ticks so the block
 * never vanishes while the chunk section rebuilds asynchronously.</p>
 */
public final class DynamicBlockRegistry {

    public static final int RETIRE_TTL_TICKS = 8;
    private static final int MAX_RETIRING = 256;

    private static final class RetiringItem {
        final BakedVoxelMesh singleColor;
        final BakedVoxelMesh singleShadow;
        final BakedVoxelMesh[] chunkColors;
        final BakedVoxelMesh[] chunkShadows;
        final int chunkCount;
        final double wx;
        final double wy;
        final double wz;
        final int packedLight;
        final boolean allowShadow;
        int ttl;

        RetiringItem(BakedVoxelMesh singleColor, BakedVoxelMesh singleShadow,
                     BakedVoxelMesh[] chunkColors, BakedVoxelMesh[] chunkShadows, int chunkCount,
                     double wx, double wy, double wz, int packedLight, boolean allowShadow) {
            this.singleColor = singleColor;
            this.singleShadow = singleShadow;
            this.chunkColors = chunkColors;
            this.chunkShadows = chunkShadows;
            this.chunkCount = chunkCount;
            this.wx = wx;
            this.wy = wy;
            this.wz = wz;
            this.packedLight = packedLight;
            this.allowShadow = allowShadow;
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
                                    double wx, double wy, double wz, int packedLight, boolean allowShadow) {
        if (colorMesh == null || colorMesh.quadCount() <= 0) {
            return;
        }
        if (RETIRING.size() >= MAX_RETIRING) {
            RETIRING.remove(0);
        }
        RETIRING.add(new RetiringItem(colorMesh, shadowMesh, null, null, 0,
                wx, wy, wz, packedLight, allowShadow));
    }

    public static void retireChunks(BakedVoxelMesh[] colorChunks, BakedVoxelMesh[] shadowChunks, int chunkCount,
                                    double wx, double wy, double wz, int packedLight, boolean allowShadow) {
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
                wx, wy, wz, packedLight, allowShadow));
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
        if (RETIRING.isEmpty() || !batch.hasBudget()) {
            return;
        }
        for (int i = 0; i < RETIRING.size(); i++) {
            if (!batch.hasBudget()) {
                break;
            }
            RetiringItem item = RETIRING.get(i);
            if (batch.shadowPass && !item.allowShadow) {
                continue;
            }
            float offX = (float) (item.wx - batch.camPos.x);
            float offY = (float) (item.wy - batch.camPos.y);
            float offZ = (float) (item.wz - batch.camPos.z);
            if (!batch.isVisible(offX, offY, offZ, 26.0 * 26.0)) {
                continue;
            }
            if (item.singleColor != null) {
                BakedVoxelMesh mesh = batch.shadowPass ? item.singleShadow : item.singleColor;
                batch.submit(mesh, item.packedLight, offX, offY, offZ);
            } else if (item.chunkColors != null) {
                BakedVoxelMesh[] arr = batch.shadowPass ? item.chunkShadows : item.chunkColors;
                if (arr == null) {
                    continue;
                }
                for (int c = 0; c < item.chunkCount; c++) {
                    batch.submit(arr[c], item.packedLight, offX, offY, offZ);
                }
            }
        }
    }

    public static void markSectionDirty(Minecraft mc, BlockPos pos) {
        if (mc == null || mc.levelRenderer == null || pos == null) {
            return;
        }
        mc.levelRenderer.setSectionDirty(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
    }

    /**
     * Marks every chunk section spanned by a downward column starting at {@code topPos}.
     */
    public static void markColumnSectionsDirty(Minecraft mc, BlockPos topPos, int blockSpan) {
        if (mc == null || mc.levelRenderer == null || topPos == null) {
            return;
        }
        int cx = topPos.getX() >> 4;
        int cz = topPos.getZ() >> 4;
        int minSy = (topPos.getY() - Math.max(1, blockSpan) - 1) >> 4;
        int maxSy = topPos.getY() >> 4;
        for (int sy = minSy; sy <= maxSy; sy++) {
            mc.levelRenderer.setSectionDirty(cx, sy, cz);
        }
    }

    /**
     * Marks every chunk section covered by an inclusive vertical block range {@code [minY..maxY]}.
     */
    public static void markVerticalRangeDirty(Minecraft mc, int x, int minY, int maxY, int z) {
        if (mc == null || mc.levelRenderer == null) {
            return;
        }
        int lo = Math.min(minY, maxY);
        int hi = Math.max(minY, maxY);
        int cx = x >> 4;
        int cz = z >> 4;
        int minSy = lo >> 4;
        int maxSy = hi >> 4;
        for (int sy = minSy; sy <= maxSy; sy++) {
            mc.levelRenderer.setSectionDirty(cx, sy, cz);
        }
    }

    /**
     * Marks the chunk section for every position in {@code positions} with per-section deduplication
     * so bulk promotion/demotion triggers at most one rebuild per section.
     */
    public static void markSectionsDirtyBatch(Minecraft mc, Collection<BlockPos> positions) {
        if (mc == null || mc.levelRenderer == null || positions == null || positions.isEmpty()) {
            return;
        }
        Set<Long> seen = new HashSet<>();
        for (BlockPos pos : positions) {
            if (pos == null) {
                continue;
            }
            long key = SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
            if (seen.add(key)) {
                mc.levelRenderer.setSectionDirty(
                        SectionPos.x(key), SectionPos.y(key), SectionPos.z(key));
            }
        }
    }
}
