package com.kuronami.voxelsway.client.banner;

import com.kuronami.revox.core.budget.BudgetManager;
import com.kuronami.revox.core.budget.BudgetManager.LodTier;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.core.raster.QuadVoxelizer;
import com.kuronami.revox.core.sim.ClothSolver;
import com.kuronami.revox.core.sim.SimInput;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;

/**
 * Registry of banner block entities: each seen standing/wall banner gets a voxelized cloth
 * simulation produced from the vanilla banner pattern textures.
 */
public final class VoxBannerRegistry {

    public static final class Entry {
        final BlockPos pos;
        final ClothSolver cloth = ClothSolver.forBanner();
        final VoxelField field = new VoxelField();
        final BakedVoxelMesh colorMesh = new BakedVoxelMesh();
        final BakedVoxelMesh shadowMesh = new BakedVoxelMesh();
        final SimInput in = new SimInput();
        final long instanceHash;
        float rotDeg;
        boolean isWall;
        boolean simulatedOnce;
        int[] pattern = new int[0];
        int patternW;
        int patternH;

        Entry(BlockPos pos) {
            this.pos = pos;
            this.instanceHash = ((long) pos.hashCode() * 0x9E3779B97F4A7C15L) | 1L;
        }

        void syncFrom(BannerBlockEntity banner, BlockState state) {
            boolean standing = state.getBlock() instanceof BannerBlock;
            if (standing) {
                this.isWall = false;
                this.rotDeg = -RotationSegment.convertToDegrees(state.getValue(BannerBlock.ROTATION));
            } else {
                this.isWall = true;
                this.rotDeg = -state.getValue(WallBannerBlock.FACING).toYRot();
            }
            DyeColor base = banner.getBaseColor();
            BannerPatternLayers patterns = banner.getPatterns();
            BannerColorCache.Entry ce = BannerColorCache.getOrBuild(base, patterns);
            int mode = 0;
            this.pattern = ce.forMode(mode);
            this.patternW = ce.widthForMode(mode);
            this.patternH = ce.heightForMode(mode);
        }

        void simulate(ClientLevel level, double timeSec, double dt, LodTier tier) {
            if (pattern == null || pattern.length == 0 || patternW <= 0 || patternH <= 0) {
                return;
            }
            float step = (float) (tier == LodTier.HIGH_DETAIL ? dt * 2.0 : dt * 4.0);
            if (step > 0.1f) {
                step = 0.1f;
            }
            SimInput in = this.in;
            in.blockX = pos.getX();
            in.blockY = pos.getY();
            in.blockZ = pos.getZ();
            in.rotDeg = rotDeg;
            in.isWall = isWall;
            in.timeSec = timeSec;
            in.dt = step;
            VoxelSwayClientRuntime.fillEnvironment(level, pos.getX() + 0.5, pos.getY() + 1.0,
                    pos.getZ() + 0.5, timeSec, in);
            Player nearest = level.getNearestPlayer(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
                    4.0, false);
            if (nearest != null) {
                in.setPlayer(nearest.getX(), nearest.getY() + 1.0, nearest.getZ(), true);
            } else {
                in.clearPlayer();
            }
            cloth.step(in);
            QUAD_VOXELIZER.rasterize(cloth, pattern, patternW, patternH, field, isWall, rotDeg, true);
            VOXEL_MESHER.meshWithShadow(field, colorMesh, shadowMesh);
            simulatedOnce = true;
        }
    }

    private static final Map<BlockPos, Entry> BANNERS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<BlockPos> PENDING = new ConcurrentLinkedQueue<>();
    private static final QuadVoxelizer QUAD_VOXELIZER = new QuadVoxelizer();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();

    private VoxBannerRegistry() {
    }

    public static void registerSeenBanner(BlockPos pos) {
        if (pos != null) {
            PENDING.add(pos.immutable());
        }
    }

    public static BakedVoxelMesh getReadyBannerMesh(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        Entry e = BANNERS.get(pos);
        return (e != null && e.simulatedOnce) ? e.colorMesh : null;
    }

    public static BakedVoxelMesh getReadyBannerShadowMesh(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        Entry e = BANNERS.get(pos);
        return (e != null && e.simulatedOnce) ? e.shadowMesh : null;
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        BlockPos pending;
        while ((pending = PENDING.poll()) != null) {
            BANNERS.computeIfAbsent(pending, Entry::new);
        }
        Iterator<Map.Entry<BlockPos, Entry>> it = BANNERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Entry> mapEntry = it.next();
            BlockPos pos = mapEntry.getKey();
            Entry e = mapEntry.getValue();
            if (!level.isLoaded(pos) || !(level.getBlockEntity(pos) instanceof BannerBlockEntity banner)) {
                it.remove();
                continue;
            }
            BlockState state = banner.getBlockState();
            boolean standing = state.getBlock() instanceof BannerBlock;
            if (!standing && !state.hasProperty(WallBannerBlock.FACING)) {
                it.remove();
                continue;
            }
            double distSq = squaredDistance(mc, pos);
            if (!VoxelSwayConfigState.isBannersActive() || distSq > 128.0 * 128.0) {
                it.remove();
                continue;
            }
            LodTier tier = BudgetManager.classifyLod(distSq, ReVoxEngine.qualityPreset(), true);
            if (tier == LodTier.VANILLA_FALLBACK) {
                it.remove();
                continue;
            }
            if (!BudgetManager.shouldSimulateThisTick(simTick, (int) e.instanceHash, tier)) {
                continue;
            }
            e.syncFrom(banner, state);
            e.simulate(level, timeSec, dt, tier);
        }
    }

    public static void clear() {
        BANNERS.clear();
        PENDING.clear();
    }

    private static double squaredDistance(Minecraft mc, BlockPos pos) {
        if (mc == null || mc.player == null) {
            return 0.0;
        }
        double dx = pos.getX() + 0.5 - mc.player.getX();
        double dy = pos.getY() + 0.5 - mc.player.getY();
        double dz = pos.getZ() + 0.5 - mc.player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
