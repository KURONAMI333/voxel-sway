package com.kuronami.voxelsway.client.banner;

import com.kuronami.cubic.api.lod.DistanceBudget;
import com.kuronami.cubic.api.lod.LodTier;
import com.kuronami.cubic.api.motion.ClothConfig;
import com.kuronami.cubic.api.motion.ClothSim;
import com.kuronami.cubic.api.motion.MotionStep;
import com.kuronami.cubic.api.voxel.GridSpec;
import com.kuronami.cubic.api.voxel.VoxelBounds;
import com.kuronami.cubic.api.voxel.VoxelColor;
import com.kuronami.cubic.api.voxel.VoxelCoordFilter;
import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.api.voxel.VoxelTexture;
import com.kuronami.cubic.api.voxel.VoxelWriter;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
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

    private static final int BANNER_COLS = 8;
    private static final int BANNER_ROWS = 14;
    private static final double BANNER_WIDTH = 20.0 / 24.0;
    private static final double BANNER_HEIGHT = 40.0 / 24.0;
    private static final double FLOOR_TOP_Y = 1.8125;
    private static final double FLOOR_TOP_Z = 1.5 / 24.0 + 1.0 / 32.0;
    private static final double WALL_TOP_Y = 0.8333;
    private static final double WALL_TOP_Z = -0.375 + 1.0 / 32.0;
    private static final double POLE_RADIUS = 0.08;
    private static final double POLE_RADIUS_SQ = POLE_RADIUS * POLE_RADIUS;
    private static final double POLE_RADIUS_SAFE = 0.095;
    private static final double POLE_TOP_Y = 1.75;
    private static final double WALL_MIN_LOCAL_Z = -0.375 + 0.04;
    private static final double PLAYER_RADIUS = 0.55;
    private static final double INV_16 = 1.0 / 16.0;

    private static final ClothConfig BANNER_CLOTH_CONFIG = ClothConfig.builder()
            .cols(BANNER_COLS)
            .rows(BANNER_ROWS)
            .width(BANNER_WIDTH)
            .height(BANNER_HEIGHT)
            .build();

    private static final class BannerGuardFilter implements VoxelCoordFilter {
        boolean wallGuard;
        boolean poleGuard;
        double guardSin;
        double guardCos;
        int wallPushX;
        int wallPushZ;

        void configure(boolean isWall, float rotDeg) {
            this.wallGuard = isWall;
            this.poleGuard = !isWall;
            if (isWall) {
                double a = Math.toRadians(-rotDeg);
                this.guardSin = Math.sin(a);
                this.guardCos = Math.cos(a);
                if (Math.abs(this.guardSin) >= Math.abs(this.guardCos)) {
                    this.wallPushX = (this.guardSin >= 0.0) ? 1 : -1;
                    this.wallPushZ = 0;
                } else {
                    this.wallPushX = 0;
                    this.wallPushZ = (this.guardCos >= 0.0) ? 1 : -1;
                }
            }
        }

        @Override
        public boolean accept(int vx, int vy, int vz, int[] outXyz) {
            if (wallGuard) {
                double cx = (vx + 0.5) * INV_16 - 0.5;
                double cz = (vz + 0.5) * INV_16 - 0.5;
                double lz = cx * guardSin + cz * guardCos;
                if (lz < WALL_MIN_LOCAL_Z) {
                    for (int k = 0; k < 3 && lz < WALL_MIN_LOCAL_Z; k++) {
                        vx += wallPushX;
                        vz += wallPushZ;
                        cx = (vx + 0.5) * INV_16 - 0.5;
                        cz = (vz + 0.5) * INV_16 - 0.5;
                        lz = cx * guardSin + cz * guardCos;
                    }
                }
            } else if (poleGuard) {
                if (vy >= 0 && vy < 28 && vx >= 6 && vx <= 9 && vz >= 6 && vz <= 9) {
                    double ddx = (vx + 0.5) * INV_16 - 0.5;
                    double ddz = (vz + 0.5) * INV_16 - 0.5;
                    if (ddx * ddx + ddz * ddz < POLE_RADIUS_SQ) {
                        for (int k = 0; k < 3; k++) {
                            if (Math.abs(ddx) >= Math.abs(ddz)) {
                                vx += (ddx >= 0.0) ? 1 : -1;
                            } else {
                                vz += (ddz >= 0.0) ? 1 : -1;
                            }
                            ddx = (vx + 0.5) * INV_16 - 0.5;
                            ddz = (vz + 0.5) * INV_16 - 0.5;
                            if (ddx * ddx + ddz * ddz >= POLE_RADIUS_SQ) {
                                break;
                            }
                        }
                    }
                }
            }
            outXyz[0] = vx;
            outXyz[1] = vy;
            outXyz[2] = vz;
            return true;
        }
    }

    public static final class Entry {
        final BlockPos pos;
        final ClothSim cloth = new ClothSim(BANNER_CLOTH_CONFIG);
        final MotionStep step = new MotionStep();
        final int instanceHash;
        VoxelFrame frame = VoxelFrame.EMPTY;
        float rotDeg;
        boolean isWall;
        float lastRotDeg = Float.NaN;
        boolean lastWall;
        int wallNormalX;
        int wallNormalZ;
        boolean simulatedOnce;
        int calmSettleTicks;
        VoxelTexture texture;
        VoxelTexture lastTexture;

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
            this.texture = ce.textureForMode(0);
        }

        void simulate(ClientLevel level, double timeSec, double dt, LodTier tier) {
            if (texture == null) {
                return;
            }
            double rad = Math.toRadians(-rotDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);

            if (!cloth.isInitialized() || isWall != lastWall || Math.abs(rotDeg - lastRotDeg) > 1.0e-4f) {
                double topY = isWall ? WALL_TOP_Y : FLOOR_TOP_Y;
                double topZ = isWall ? WALL_TOP_Z : FLOOR_TOP_Z;
                cloth.initPinnedStrip(topZ * sin + 0.5, topY, topZ * cos + 0.5, -cos, sin);
                lastWall = isWall;
                lastRotDeg = rotDeg;
                simulatedOnce = false;
            }

            float stepDt = (float) (tier == LodTier.FULL ? dt * 2.0 : dt * 4.0);
            if (stepDt > 0.1f) {
                stepDt = 0.1f;
            }

            double envX = pos.getX() + 0.5;
            double envY = pos.getY() + 1.0;
            double envZ = pos.getZ() + 0.5;
            int dim = VoxelSwayClientRuntime.dimensionKind(level);
            float sky = VoxelSwayClientRuntime.skyLight01(level, pos);
            float rain = level.getRainLevel(1.0f);
            float thunder = level.getThunderLevel(1.0f);
            float[] wind = VoxelSwayClientRuntime.sampleWind(level, envX, envY, envZ, timeSec, sky, rain, thunder, dim);
            float weatherScale = VoxelSwayClientRuntime.bannerWeatherWindScale(rain, thunder);
            float wx = wind[0] * weatherScale;
            float wy = wind[1];
            float wz = wind[2] * weatherScale;
            if (isWall) {
                double dot = wx * wallNormalX + wz * wallNormalZ;
                if (dot < 0.0) {
                    wx -= (float) (dot * wallNormalX);
                    wz -= (float) (dot * wallNormalZ);
                    float lift = (float) Math.min(0.45, Math.max(0.18, -dot * 0.15));
                    wx += wallNormalX * lift;
                    wz += wallNormalZ * lift;
                }
                float wxN = wx * wallNormalX + wz * wallNormalZ;
                float tx = wx - wxN * wallNormalX;
                float tz = wz - wxN * wallNormalZ;
                wx = wxN * wallNormalX + tx * 0.65f;
                wz = wxN * wallNormalZ + tz * 0.65f;
            }

            boolean indoorWindless = VoxelSwayClientRuntime.isIndoorWindless(level, pos);
            if (indoorWindless) {
                wx = 0.0f;
                wz = 0.0f;
            }

            boolean hasPlayerPush = false;
            if (VoxelSwayConfigState.playerPush()) {
                Player nearest = level.getNearestPlayer(envX, envY, envZ, 4.0, false);
                if (nearest != null) {
                    double dx = nearest.getX() - envX;
                    double dy = (nearest.getY() + 0.9) - envY;
                    double dz = nearest.getZ() - envZ;
                    double distSq = dx * dx + dy * dy + dz * dz;
                    double speedSq = (nearest.getX() - nearest.xo) * (nearest.getX() - nearest.xo)
                            + (nearest.getZ() - nearest.zo) * (nearest.getZ() - nearest.zo);
                    if (distSq <= 2.2 * 2.2 || speedSq > 0.005 * 0.005) {
                        hasPlayerPush = true;
                        step.setSphereCollider(
                                nearest.getX() - pos.getX(),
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

            if (isWall) {
                step.clearCylinderExclusion();
                step.setPlaneConstraint(0.5, 0.0, 0.5, sin, 0.0, cos, WALL_MIN_LOCAL_Z);
            } else {
                step.clearPlaneConstraint();
                step.setCylinderExclusion(0.5, 0.5, 0.0, POLE_TOP_Y, POLE_RADIUS_SAFE);
            }

            boolean textureChanged = texture != lastTexture;
            if (textureChanged) {
                lastTexture = texture;
                calmSettleTicks = 0;
            }
            boolean calm = (indoorWindless || (Math.abs(wx) < 1.0e-3f && Math.abs(wz) < 1.0e-3f))
                    && !hasPlayerPush;
            if (simulatedOnce && !textureChanged && calm) {
                if (calmSettleTicks >= 45) {
                    return;
                }
                calmSettleTicks++;
            } else {
                calmSettleTicks = 0;
            }

            step.setWind(wx, wy, wz);
            step.timeSec = timeSec;
            step.dt = stepDt;

            boolean changed = cloth.step(step);
            if (!simulatedOnce || changed || textureChanged) {
                BANNER_FILTER.configure(isWall, rotDeg);
                VoxelTexture tex = this.texture;
                boolean wall = this.isWall;
                VoxelFrame prev = textureChanged ? null : this.frame;
                this.frame = VoxelSwayClientRuntime.SHARED_BAKER.bakeCustom(
                        GridSpec.SUB_16, prev, true, writer -> {
                            writer.drawClothGrid(
                                    cloth.stablePositions(), BANNER_COLS, BANNER_ROWS, tex, BANNER_FILTER);
                            sealPinholes(writer, wall);
                        });
                remeshCount++;
            }
            simulatedOnce = true;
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
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int x = minX; x <= maxX; x++) {
                        if (writer.getVoxel(x, y, z) != VoxelColor.EMPTY) {
                            continue;
                        }
                        int up = writer.getVoxel(x, y + 1, z);
                        if (up == VoxelColor.EMPTY || writer.getVoxel(x, y - 1, z) == VoxelColor.EMPTY) {
                            continue;
                        }
                        if (writer.getVoxel(x - 1, y, z) == VoxelColor.EMPTY
                                && writer.getVoxel(x + 1, y, z) == VoxelColor.EMPTY
                                && writer.getVoxel(x, y, z - 1) == VoxelColor.EMPTY
                                && writer.getVoxel(x, y, z + 1) == VoxelColor.EMPTY) {
                            continue;
                        }
                        if (!isWall && y >= 0 && y < 28) {
                            double ddx = (x + 0.5) * INV_16 - 0.5;
                            double ddz = (z + 0.5) * INV_16 - 0.5;
                            if (ddx * ddx + ddz * ddz < POLE_RADIUS_SQ) {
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
                writer.setVoxel(SEAL_SCRATCH[base], SEAL_SCRATCH[base + 1], SEAL_SCRATCH[base + 2],
                        SEAL_SCRATCH[base + 3]);
            }
        }
    }

    private static final Map<BlockPos, Entry> BANNERS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<BlockPos> PENDING = new ConcurrentLinkedQueue<>();
    private static final BannerGuardFilter BANNER_FILTER = new BannerGuardFilter();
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

    public static VoxelFrame getReadyBannerShadowFrame(BlockPos pos) {
        return getReadyBannerFrame(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        VoxelSwayQuality quality = VoxelSwayConfigState.qualityPreset();
        DistanceBudget budget = quality.bannerBudget();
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
