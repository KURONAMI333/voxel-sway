package com.kuronami.voxelsway.client.banner;

import com.kuronami.revox.api.ReVoxQuality;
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
import com.mojang.datafixers.util.Pair;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BannerPattern;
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
        final int instanceHash;
        float rotDeg;
        boolean isWall;
        int wallNormalX;
        int wallNormalZ;
        boolean simulatedOnce;
        int calmSettleTicks;
        int[] pattern = new int[0];
        int patternW;
        int patternH;
        int[] lastPatternRef;

        Entry(BlockPos pos) {
            this.pos = pos;
            this.instanceHash = mixHash(pos);
        }

        void syncFrom(BannerBlockEntity banner, BlockState state) {
            boolean standing = state.getBlock() instanceof BannerBlock;
            if (standing) {
                this.isWall = false;
                this.wallNormalX = 0;
                this.wallNormalZ = 0;
                this.rotDeg = RotationSegment.convertToDegrees(state.getValue(BannerBlock.ROTATION));
            } else {
                this.isWall = true;
                Direction facing = state.getValue(WallBannerBlock.FACING);
                this.wallNormalX = facing.getStepX();
                this.wallNormalZ = facing.getStepZ();
                this.rotDeg = facing.toYRot();
            }
            DyeColor base = banner.getBaseColor();
            List<Pair<Holder<BannerPattern>, DyeColor>> patterns = banner.getPatterns();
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
            float weatherScale = VoxelSwayClientRuntime.bannerWeatherWindScale(in.rain, in.thunder);
            in.windX *= weatherScale;
            in.windZ *= weatherScale;
            if (isWall) {
                deflectWallWind(in, wallNormalX, wallNormalZ);
            }
            boolean hasPlayerPush = false;
            if (ReVoxEngine.playerPush()) {
                Player nearest = level.getNearestPlayer(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
                        4.0, false);
                if (nearest != null) {
                    double dx = nearest.getX() - (pos.getX() + 0.5);
                    double dy = (nearest.getY() + 0.9) - (pos.getY() + 1.0);
                    double dz = nearest.getZ() - (pos.getZ() + 0.5);
                    double distSq = dx * dx + dy * dy + dz * dz;
                    double speedSq = (nearest.getX() - nearest.xo) * (nearest.getX() - nearest.xo)
                            + (nearest.getZ() - nearest.zo) * (nearest.getZ() - nearest.zo);
                    if (distSq <= 2.2 * 2.2 || speedSq > 0.005 * 0.005) {
                        hasPlayerPush = true;
                        in.setPlayer(nearest.getX() - pos.getX(),
                                nearest.getY() + 0.9 - pos.getY(),
                                nearest.getZ() - pos.getZ(),
                                true);
                    } else {
                        in.clearPlayer();
                    }
                } else {
                    in.clearPlayer();
                }
            } else {
                in.clearPlayer();
            }
            boolean indoorWindless = VoxelSwayClientRuntime.isIndoorWindless(level, pos);
            if (indoorWindless) {
                in.windX = 0.0f;
                in.windZ = 0.0f;
            }
            if (pattern != lastPatternRef) {
                lastPatternRef = pattern;
                calmSettleTicks = 0;
            }
            boolean calm = (indoorWindless || (Math.abs(in.windX) < 1.0e-3f && Math.abs(in.windZ) < 1.0e-3f))
                    && !hasPlayerPush;
            if (simulatedOnce && calm) {
                if (calmSettleTicks >= 45) {
                    return;
                }
                calmSettleTicks++;
            } else {
                calmSettleTicks = 0;
            }
            cloth.step(in);
            QUAD_VOXELIZER.rasterize(cloth, pattern, patternW, patternH, field, isWall, rotDeg, true);
            sealPinholes(field, isWall);
            VOXEL_MESHER.meshWithShadow(field, colorMesh, shadowMesh);
            simulatedOnce = true;
            remeshCount++;
        }

        private static final int[] SEAL_SCRATCH = new int[128 * 4];

        private static void sealPinholes(VoxelField field, boolean isWall) {
            if (field.isEmpty()) {
                return;
            }
            int minX = field.activeMinX;
            int maxX = field.activeMaxX;
            int minY = field.activeMinY + 1;
            int maxY = field.activeMaxY - 1;
            int minZ = field.activeMinZ;
            int maxZ = field.activeMaxZ;
            if (minY > maxY) {
                return;
            }
            int count = 0;
            for (int y = minY; y <= maxY; y++) {
                int wy = field.originVy + y;
                for (int z = minZ; z <= maxZ; z++) {
                    int wz = field.originVz + z;
                    for (int x = minX; x <= maxX; x++) {
                        if (field.get(x, y, z) != 0) {
                            continue;
                        }
                        int up = field.get(x, y + 1, z);
                        if (up == 0 || field.get(x, y - 1, z) == 0) {
                            continue;
                        }
                        if (field.get(x - 1, y, z) == 0 && field.get(x + 1, y, z) == 0
                                && field.get(x, y, z - 1) == 0 && field.get(x, y, z + 1) == 0) {
                            continue;
                        }
                        if (!isWall && wy >= 0 && wy < 28) {
                            int wx = field.originVx + x;
                            double ddx = (wx + 0.5) * (1.0 / 16.0) - 0.5;
                            double ddz = (wz + 0.5) * (1.0 / 16.0) - 0.5;
                            if (ddx * ddx + ddz * ddz < 0.08 * 0.08) {
                                continue;
                            }
                        }
                        if (count < 128) {
                            int base = count * 4;
                            SEAL_SCRATCH[base] = x;
                            SEAL_SCRATCH[base + 1] = y;
                            SEAL_SCRATCH[base + 2] = z;
                            SEAL_SCRATCH[base + 3] = up;
                            count++;
                        }
                    }
                }
            }
            for (int i = 0; i < count; i++) {
                int base = i * 4;
                field.set(SEAL_SCRATCH[base], SEAL_SCRATCH[base + 1], SEAL_SCRATCH[base + 2], SEAL_SCRATCH[base + 3]);
            }
        }

        private static void deflectWallWind(SimInput in, int normalX, int normalZ) {
            float dot = in.windX * normalX + in.windZ * normalZ;
            if (dot < 0.0f) {
                in.windX -= dot * normalX;
                in.windZ -= dot * normalZ;
                float lift = Math.min(0.45f, Math.max(0.18f, -dot * 0.15f));
                in.windX += normalX * lift;
                in.windZ += normalZ * lift;
            }
            float wxN = in.windX * normalX + in.windZ * normalZ;
            float tx = in.windX - wxN * normalX;
            float tz = in.windZ - wxN * normalZ;
            in.windX = wxN * normalX + tx * 0.65f;
            in.windZ = wxN * normalZ + tz * 0.65f;
        }
    }

    private static final Map<BlockPos, Entry> BANNERS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<BlockPos> PENDING = new ConcurrentLinkedQueue<>();
    private static final QuadVoxelizer QUAD_VOXELIZER = new QuadVoxelizer();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
    public static volatile long remeshCount;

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
        ReVoxQuality quality = ReVoxEngine.qualityPreset();
        int maxBanners = quality.maxBanners();
        if (!VoxelSwayConfigState.isBannersActive() || maxBanners <= 0) {
            BANNERS.clear();
            PENDING.clear();
            return;
        }

        Set<BlockPos> drainedPending = new HashSet<>();
        BlockPos pending;
        while ((pending = PENDING.poll()) != null) {
            drainedPending.add(pending);
        }

        Iterator<Map.Entry<BlockPos, Entry>> it = BANNERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Entry> mapEntry = it.next();
            BlockPos pos = mapEntry.getKey();
            if (!isValidBanner(level, pos)) {
                it.remove();
                continue;
            }
            double distSq = squaredDistance(mc, pos);
            LodTier tier = BudgetManager.classifyLod(distSq, quality, true);
            if (tier == LodTier.VANILLA_FALLBACK) {
                it.remove();
            }
        }

        if (BANNERS.size() > maxBanners) {
            List<BlockPos> sorted = new ArrayList<>(BANNERS.keySet());
            sorted.sort((a, b) -> Double.compare(squaredDistance(mc, a), squaredDistance(mc, b)));
            for (int i = maxBanners; i < sorted.size(); i++) {
                BANNERS.remove(sorted.get(i));
            }
        }

        for (BlockPos candidate : drainedPending) {
            if (BANNERS.containsKey(candidate) || !isValidBanner(level, candidate)) {
                continue;
            }
            double distSq = squaredDistance(mc, candidate);
            if (BudgetManager.classifyLod(distSq, quality, true) == LodTier.VANILLA_FALLBACK) {
                continue;
            }
            if (BANNERS.size() >= maxBanners) {
                BlockPos farthest = null;
                double farthestDistSq = -1.0;
                for (BlockPos existing : BANNERS.keySet()) {
                    double d = squaredDistance(mc, existing);
                    if (d > farthestDistSq) {
                        farthestDistSq = d;
                        farthest = existing;
                    }
                }
                if (farthest == null || farthestDistSq <= distSq) {
                    continue;
                }
                BANNERS.remove(farthest);
            }
            BANNERS.put(candidate, new Entry(candidate));
        }

        for (Map.Entry<BlockPos, Entry> mapEntry : BANNERS.entrySet()) {
            BlockPos pos = mapEntry.getKey();
            Entry e = mapEntry.getValue();
            if (!(level.getBlockEntity(pos) instanceof BannerBlockEntity banner)) {
                continue;
            }
            double distSq = squaredDistance(mc, pos);
            LodTier tier = BudgetManager.classifyLod(distSq, quality, true);
            if (e.simulatedOnce && !BudgetManager.shouldSimulateThisTick(simTick, e.instanceHash, tier)) {
                continue;
            }
            e.syncFrom(banner, banner.getBlockState());
            e.simulate(level, timeSec, dt, tier);
        }
    }

    private static boolean isValidBanner(ClientLevel level, BlockPos pos) {
        if (!level.isLoaded(pos) || !(level.getBlockEntity(pos) instanceof BannerBlockEntity banner)) {
            return false;
        }
        BlockState state = banner.getBlockState();
        return (state.getBlock() instanceof BannerBlock) || state.hasProperty(WallBannerBlock.FACING);
    }

    private static int mixHash(BlockPos pos) {
        long h = pos.asLong();
        h ^= (h >>> 33);
        h *= 0xff51afd7ed558ccdL;
        h ^= (h >>> 33);
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= (h >>> 33);
        return (int) (h ^ (h >>> 32));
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
