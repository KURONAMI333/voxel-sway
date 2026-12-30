package com.kuronami.voxelsway.client.banner;

import com.kuronami.cubic.api.lod.DistanceBudget;
import com.kuronami.cubic.api.lod.LodTier;
import com.kuronami.cubic.api.motion.ClothConfig;
import com.kuronami.cubic.api.motion.ClothSim;
import com.kuronami.cubic.api.motion.MotionStep;
import com.kuronami.cubic.api.voxel.GridSpec;
import com.kuronami.cubic.api.voxel.VoxelBounds;
import com.kuronami.cubic.api.voxel.VoxelCoordFilter;
import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.api.voxel.VoxelTexture;
import com.kuronami.cubic.api.voxel.VoxelWriter;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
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
 * simulation produced from the vanilla banner pattern textures and baked into an immutable
 * {@link VoxelFrame}.
 */
public final class VoxBannerRegistry {

    private static final double FLOOR_TOP_Y = 1.8125;
    private static final double FLOOR_TOP_Z = 1.5 / 24.0 + 1.0 / 32.0;
    private static final double WALL_TOP_Y = 0.8333;
    private static final double WALL_TOP_Z = -0.375 + 1.0 / 32.0;
    private static final double WALL_MIN_LOCAL_Z = -0.375 + 0.04;
    private static final double POLE_RADIUS_SQ = 0.08 * 0.08;
    private static final double POLE_RADIUS_SAFE = 0.095;
    private static final double POLE_TOP_Y = 1.75;
    private static final double PLAYER_RADIUS = 0.55;
    private static final double INV_16 = 1.0 / 16.0;

    private static final ClothConfig BANNER_CLOTH_CONFIG = ClothConfig.builder()
            .cols(8)
            .rows(14)
            .width(20.0 / 24.0)
            .height(40.0 / 24.0)
            .cellSize(1.0 / 16.0)
            .dragNormal(3.8)
            .dragTangential(2.6)
            .velocityDamping(0.92)
            .gravity(9.8)
            .hysteresisCells(0.62)
            .pbdIterations(3)
            .maxDispPerStep(0.25)
            .build();

    public static final class Entry {
        final BlockPos pos;
        final ClothSim cloth = new ClothSim(BANNER_CLOTH_CONFIG);
        final MotionStep step = new MotionStep();
        final int instanceHash;
        volatile VoxelFrame frame = VoxelFrame.EMPTY;
        float rotDeg;
        boolean isWall;
        int wallNormalX;
        int wallNormalZ;
        float lastInitRotDeg = Float.NaN;
        boolean lastInitIsWall;
        VoxelCoordFilter guardFilter;
        boolean simulatedOnce;
        int calmSettleTicks;
        VoxelTexture patternTex;
        VoxelTexture lastPatternTex;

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
            BannerPatternLayers patterns = banner.getPatterns();
            BannerColorCache.Entry ce = BannerColorCache.getOrBuild(base, patterns);
            this.patternTex = ce.textureForMode(0);
        }

        void simulate(ClientLevel level, double timeSec, double dt, LodTier tier) {
            VoxelTexture tex = this.patternTex;
            if (tex == null) {
                return;
            }
            double rad = Math.toRadians(-rotDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);

            boolean geometryChanged = !cloth.isInitialized()
                    || isWall != lastInitIsWall
                    || Math.abs(rotDeg - lastInitRotDeg) > 1e-4f;
            if (geometryChanged) {
                double topY = isWall ? WALL_TOP_Y : FLOOR_TOP_Y;
                double topZ = isWall ? WALL_TOP_Z : FLOOR_TOP_Z;
                double centerX = topZ * sin + 0.5;
                double centerZ = topZ * cos + 0.5;
                // c=0 maps to local +X (left edge when viewing front from +Z), matching BannerRenderer UVs.
                cloth.initPinnedStrip(centerX, topY, centerZ, -cos, sin);
                guardFilter = createBannerGuard(isWall, rotDeg);
                lastInitIsWall = isWall;
                lastInitRotDeg = rotDeg;
                calmSettleTicks = 0;
            }

            double stepDt = tier == LodTier.FULL ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }
            MotionStep step = this.step;
            VoxelSwayClientRuntime.fillWind(level, pos.getX() + 0.5, pos.getY() + 1.0,
                    pos.getZ() + 0.5, timeSec, step);
            float weatherScale = VoxelSwayClientRuntime.bannerWeatherWindScale(
                    level.getRainLevel(1.0f), level.getThunderLevel(1.0f));
            step.windX *= weatherScale;
            step.windZ *= weatherScale;
            if (isWall) {
                deflectWallWind(step, wallNormalX, wallNormalZ);
                step.setPlaneConstraint(0.5, 0.0, 0.5, sin, 0.0, cos, WALL_MIN_LOCAL_Z);
                step.clearCylinderExclusion();
            } else {
                step.setCylinderExclusion(0.5, 0.5, 0.0, POLE_TOP_Y, POLE_RADIUS_SAFE);
                step.clearPlaneConstraint();
            }

            boolean hasPlayerPush = false;
            if (VoxelSwayConfigState.playerPush()) {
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
                        step.setSphereCollider(nearest.getX() - pos.getX(),
                                nearest.getY() + 0.9 - pos.getY(),
                                nearest.getZ() - pos.getZ(),
                                PLAYER_RADIUS);
                    } else {
                        step.clearSphereCollider();
                    }
                } else {
                    step.clearSphereCollider();
                }
            } else {
                step.clearSphereCollider();
            }

            boolean indoorWindless = VoxelSwayClientRuntime.isIndoorWindless(level, pos);
            if (indoorWindless) {
                step.windX = 0.0f;
                step.windZ = 0.0f;
            }
            boolean patternChanged = tex != lastPatternTex;
            if (patternChanged) {
                lastPatternTex = tex;
                calmSettleTicks = 0;
            }
            boolean calm = (indoorWindless || (Math.abs(step.windX) < 1.0e-3f && Math.abs(step.windZ) < 1.0e-3f))
                    && !hasPlayerPush;
            if (simulatedOnce && calm && !geometryChanged && !patternChanged) {
                if (calmSettleTicks >= 45) {
                    return;
                }
                calmSettleTicks++;
            } else {
                calmSettleTicks = 0;
            }

            int substeps = stepDt > 0.05 ? 2 : 1;
            double subDt = stepDt / substeps;
            boolean stableChanged = geometryChanged || patternChanged || !simulatedOnce;
            for (int s = 0; s < substeps; s++) {
                step.timeSec = timeSec - (substeps - 1 - s) * subDt;
                step.dt = subDt;
                if (cloth.step(step)) {
                    stableChanged = true;
                }
            }

            if (stableChanged || frame.isEmpty()) {
                VoxelFrame prev = patternChanged ? null : this.frame;
                final VoxelCoordFilter filter = this.guardFilter;
                final boolean wallFlag = this.isWall;
                this.frame = VoxelSwayClientRuntime.sharedBaker().bakeCustom(
                        GridSpec.SUB_16, prev, true, writer -> {
                            writer.drawClothGrid(cloth.stablePositions(), cloth.cols(), cloth.rows(), tex, filter);
                            sealPinholes(writer, wallFlag);
                        });
                simulatedOnce = true;
                remeshCount++;
            }
        }

        private static final int[] SEAL_SCRATCH = new int[128 * 4];

        private static void sealPinholes(VoxelWriter writer, boolean isWall) {
            VoxelBounds bounds = writer.currentBounds();
            if (bounds.isEmpty()) {
                return;
            }
            int minX = bounds.minVx();
            int maxX = bounds.maxVx();
            int minY = bounds.minVy() + 1;
            int maxY = bounds.maxVy() - 1;
            int minZ = bounds.minVz();
            int maxZ = bounds.maxVz();
            if (minY > maxY) {
                return;
            }
            int count = 0;
            for (int wy = minY; wy <= maxY; wy++) {
                for (int wz = minZ; wz <= maxZ; wz++) {
                    for (int wx = minX; wx <= maxX; wx++) {
                        if (writer.hasVoxel(wx, wy, wz)) {
                            continue;
                        }
                        int up = writer.getVoxel(wx, wy + 1, wz);
                        if (up == 0 || !writer.hasVoxel(wx, wy - 1, wz)) {
                            continue;
                        }
                        if (!writer.hasVoxel(wx - 1, wy, wz) && !writer.hasVoxel(wx + 1, wy, wz)
                                && !writer.hasVoxel(wx, wy, wz - 1) && !writer.hasVoxel(wx, wy, wz + 1)) {
                            continue;
                        }
                        if (!isWall && wy >= 0 && wy < 28) {
                            double ddx = (wx + 0.5) * INV_16 - 0.5;
                            double ddz = (wz + 0.5) * INV_16 - 0.5;
                            if (ddx * ddx + ddz * ddz < POLE_RADIUS_SQ) {
                                continue;
                            }
                        }
                        if (count < 128) {
                            int base = count * 4;
                            SEAL_SCRATCH[base] = wx;
                            SEAL_SCRATCH[base + 1] = wy;
                            SEAL_SCRATCH[base + 2] = wz;
                            SEAL_SCRATCH[base + 3] = up;
                            count++;
                        }
                    }
                }
            }
            for (int i = 0; i < count; i++) {
                int base = i * 4;
                writer.setVoxel(SEAL_SCRATCH[base], SEAL_SCRATCH[base + 1], SEAL_SCRATCH[base + 2],
                        SEAL_SCRATCH[base + 3]);
            }
        }

        private static VoxelCoordFilter createBannerGuard(boolean isWall, float rotDeg) {
            if (isWall) {
                double a = Math.toRadians(-rotDeg);
                double guardSin = Math.sin(a);
                double guardCos = Math.cos(a);
                int wallPushX = Math.abs(guardSin) >= Math.abs(guardCos)
                        ? (guardSin >= 0.0 ? 1 : -1)
                        : 0;
                int wallPushZ = Math.abs(guardSin) >= Math.abs(guardCos)
                        ? 0
                        : (guardCos >= 0.0 ? 1 : -1);
                return (wx, wy, wz, out) -> {
                    int x = wx;
                    int z = wz;
                    double cx = (x + 0.5) * INV_16 - 0.5;
                    double cz = (z + 0.5) * INV_16 - 0.5;
                    double lz = cx * guardSin + cz * guardCos;
                    if (lz < WALL_MIN_LOCAL_Z) {
                        for (int k = 0; k < 3 && lz < WALL_MIN_LOCAL_Z; k++) {
                            x += wallPushX;
                            z += wallPushZ;
                            cx = (x + 0.5) * INV_16 - 0.5;
                            cz = (z + 0.5) * INV_16 - 0.5;
                            lz = cx * guardSin + cz * guardCos;
                        }
                    }
                    out[0] = x;
                    out[1] = wy;
                    out[2] = z;
                    return true;
                };
            }
            return (wx, wy, wz, out) -> {
                int x = wx;
                int z = wz;
                if (wy >= 0 && wy < 28 && x >= 6 && x <= 9 && z >= 6 && z <= 9) {
                    double ddx = (x + 0.5) * INV_16 - 0.5;
                    double ddz = (z + 0.5) * INV_16 - 0.5;
                    if (ddx * ddx + ddz * ddz < POLE_RADIUS_SQ) {
                        for (int k = 0; k < 3; k++) {
                            if (Math.abs(ddx) >= Math.abs(ddz)) {
                                x += (ddx >= 0.0) ? 1 : -1;
                            } else {
                                z += (ddz >= 0.0) ? 1 : -1;
                            }
                            ddx = (x + 0.5) * INV_16 - 0.5;
                            ddz = (z + 0.5) * INV_16 - 0.5;
                            if (ddx * ddx + ddz * ddz >= POLE_RADIUS_SQ) {
                                break;
                            }
                        }
                    }
                }
                out[0] = x;
                out[1] = wy;
                out[2] = z;
                return true;
            };
        }

        private static void deflectWallWind(MotionStep step, int normalX, int normalZ) {
            float dot = step.windX * normalX + step.windZ * normalZ;
            if (dot < 0.0f) {
                step.windX -= dot * normalX;
                step.windZ -= dot * normalZ;
                float lift = Math.min(0.45f, Math.max(0.18f, -dot * 0.15f));
                step.windX += normalX * lift;
                step.windZ += normalZ * lift;
            }
            float wxN = step.windX * normalX + step.windZ * normalZ;
            float tx = step.windX - wxN * normalX;
            float tz = step.windZ - wxN * normalZ;
            step.windX = wxN * normalX + tx * 0.65f;
            step.windZ = wxN * normalZ + tz * 0.65f;
        }
    }

    private static final Map<BlockPos, Entry> BANNERS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<BlockPos> PENDING = new ConcurrentLinkedQueue<>();
    public static volatile long remeshCount;

    private VoxBannerRegistry() {
    }

    public static void registerSeenBanner(BlockPos pos) {
        if (pos != null) {
            PENDING.add(pos.immutable());
        }
    }

    public static VoxelFrame getReadyBannerFrame(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        Entry e = BANNERS.get(pos);
        return (e != null && e.simulatedOnce && !e.frame.isEmpty()) ? e.frame : null;
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        VoxelSwayQuality quality = VoxelSwayConfigState.qualityPreset();
        DistanceBudget budget = quality.bannerBudget();
        int maxBanners = budget.maxInstances();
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
            LodTier tier = budget.classify(distSq, true);
            if (tier == LodTier.CULLED) {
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
            if (budget.classify(distSq, true) == LodTier.CULLED) {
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
            LodTier tier = budget.classify(distSq, true);
            if (e.simulatedOnce && !budget.shouldTick(simTick, e.instanceHash, tier)) {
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
