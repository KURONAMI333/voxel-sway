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
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BannerItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BannerPatternLayers;

/**
 * Cloth simulation for banners worn in the head slot of living entities (such as raid captains).
 * Simulated in entity-relative coordinates so running entities trail their banner in the wind.
 */
public final class VoxCaptainBannerService {

    private static final double MATCH_DIST_SQ = 0.04;

    private static final class Entry {
        final ClothSolver cloth = new ClothSolver(8, 14, 20.0 / 24.0, 40.0 / 24.0);
        final VoxelField field = new VoxelField();
        final BakedVoxelMesh colorMesh = new BakedVoxelMesh();
        final BakedVoxelMesh shadowMesh = new BakedVoxelMesh();
        final SimInput in = new SimInput();
        boolean simulatedOnce;
        long lastTick;
        double prevX;
        double prevY;
        double prevZ;
        double currX;
        double currY;
        double currZ;
        int[] pattern = new int[0];
        int patternW;
        int patternH;

        void syncPattern(BannerItem bannerItem, ItemStack stack) {
            BannerPatternLayers patterns = stack.getOrDefault(DataComponents.BANNER_PATTERNS, BannerPatternLayers.EMPTY);
            BannerColorCache.Entry ce = BannerColorCache.getOrBuild(bannerItem.getColor(), patterns);
            this.pattern = ce.forMode(0);
            this.patternW = ce.widthForMode(0);
            this.patternH = ce.heightForMode(0);
        }

        void simulate(LivingEntity entity, ClientLevel level, double timeSec, double dt, LodTier tier) {
            if (pattern == null || pattern.length == 0 || patternW <= 0 || patternH <= 0) {
                return;
            }
            float step = (float) (tier == LodTier.HIGH_DETAIL ? dt * 2.0 : dt * 4.0);
            if (step > 0.1f) {
                step = 0.1f;
            }
            double ex = entity.getX();
            double ey = entity.getY() + entity.getBbHeight();
            double ez = entity.getZ();

            this.prevX = entity.xo;
            this.prevY = entity.yo;
            this.prevZ = entity.zo;
            this.currX = ex;
            this.currY = entity.getY();
            this.currZ = ez;

            double vxBps = (ex - entity.xo) * 20.0;
            double vyBps = (ey - (entity.yo + entity.getBbHeight())) * 20.0;
            double vzBps = (ez - entity.zo) * 20.0;

            in.blockX = 0;
            in.blockY = 0;
            in.blockZ = 0;
            in.rotDeg = 0.0f;
            in.isWall = false;
            in.timeSec = timeSec;
            in.dt = step;
            in.clearPlayer();
            VoxelSwayClientRuntime.fillEnvironment(level, ex, ey, ez, timeSec, in);
            float weatherScale = VoxelSwayClientRuntime.bannerWeatherWindScale(in.rain, in.thunder);
            in.windX *= weatherScale;
            in.windZ *= weatherScale;

            cloth.stepCape(in, 0.0, 0.0, 0.0, entity.yHeadRot, 0.0f, vxBps, vyBps, vzBps);
            QUAD_VOXELIZER.rasterize(cloth, pattern, patternW, patternH, field, false, 0.0f, false);
            VOXEL_MESHER.meshWithShadow(field, colorMesh, shadowMesh);
            simulatedOnce = true;
        }
    }

    private static final Map<Integer, Entry> CAPTAINS = new ConcurrentHashMap<>();
    private static final QuadVoxelizer QUAD_VOXELIZER = new QuadVoxelizer();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();

    private VoxCaptainBannerService() {
    }

    public static void clear() {
        CAPTAINS.clear();
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        if (!VoxelSwayConfigState.isCaptainHeadBannersActive()) {
            CAPTAINS.clear();
            return;
        }
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living)) {
                continue;
            }
            ItemStack head = living.getItemBySlot(EquipmentSlot.HEAD);
            if (!(head.getItem() instanceof BannerItem bannerItem)) {
                continue;
            }
            double distSq = mc.player != null ? living.distanceToSqr(mc.player) : 0.0;
            LodTier tier = BudgetManager.classifyLod(distSq, ReVoxEngine.qualityPreset(), false);
            if (tier == LodTier.VANILLA_FALLBACK) {
                continue;
            }
            int id = living.getId();
            Entry e = CAPTAINS.computeIfAbsent(id, k -> new Entry());
            e.lastTick = simTick;
            e.prevX = living.xo;
            e.prevY = living.yo;
            e.prevZ = living.zo;
            e.currX = living.getX();
            e.currY = living.getY();
            e.currZ = living.getZ();
            if (e.simulatedOnce && !BudgetManager.shouldSimulateThisTick(simTick, id, tier)) {
                continue;
            }
            e.syncPattern(bannerItem, head);
            e.simulate(living, level, timeSec, dt, tier);
        }
        Iterator<Map.Entry<Integer, Entry>> it = CAPTAINS.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().lastTick != simTick) {
                it.remove();
            }
        }
    }

    public static BakedVoxelMesh getReadyMesh(int entityId, boolean shadow) {
        Entry e = CAPTAINS.get(entityId);
        if (e == null || !e.simulatedOnce) {
            return null;
        }
        return shadow ? e.shadowMesh : e.colorMesh;
    }

    /**
     * Resolves a ready head banner mesh by matching the render state's interpolated world position
     * against simulated captain entities' tick motion segments.
     */
    public static BakedVoxelMesh getReadyMeshAt(double x, double y, double z, boolean shadow) {
        Entry best = null;
        double bestDistSq = MATCH_DIST_SQ;
        for (Entry e : CAPTAINS.values()) {
            if (!e.simulatedOnce) {
                continue;
            }
            double dSq = pointToSegmentDistSq(x, y, z, e.prevX, e.prevY, e.prevZ, e.currX, e.currY, e.currZ);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = e;
            }
        }
        if (best == null) {
            return null;
        }
        return shadow ? best.shadowMesh : best.colorMesh;
    }

    private static double pointToSegmentDistSq(double px, double py, double pz,
                                               double ax, double ay, double az,
                                               double bx, double by, double bz) {
        double abx = bx - ax;
        double aby = by - ay;
        double abz = bz - az;
        double lenSq = abx * abx + aby * aby + abz * abz;
        double t = lenSq > 1e-12
                ? ((px - ax) * abx + (py - ay) * aby + (pz - az) * abz) / lenSq
                : 0.0;
        if (t < 0.0) {
            t = 0.0;
        } else if (t > 1.0) {
            t = 1.0;
        }
        double dx = px - (ax + abx * t);
        double dy = py - (ay + aby * t);
        double dz = pz - (az + abz * t);
        return dx * dx + dy * dy + dz * dz;
    }
}
