package com.kuronami.voxelsway.client.plant;

import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Unified lookup and chunk-section invalidation helper across all dynamic block services
 * (pendulums, hanging plants, underwater plants, cobwebs, and foliage parting).
 */
public final class DynamicBlockRegistry {

    private DynamicBlockRegistry() {
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        if (pos == null) {
            return false;
        }
        return VoxPendulumService.isDynamicBlock(pos)
                || VoxHangingPlantService.isDynamicBlock(pos)
                || VoxUnderwaterPlantService.isDynamicBlock(pos)
                || VoxCobwebService.isDynamicBlock(pos)
                || VoxFoliagePartingService.isDynamicBlock(pos);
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
