package com.kuronami.voxelsway.client.banner;

import com.kuronami.cubic.api.lod.DistanceBudget;
import com.kuronami.cubic.api.lod.LodTier;
import com.kuronami.cubic.api.motion.ClothConfig;
import com.kuronami.cubic.api.motion.ClothSim;
import com.kuronami.cubic.api.motion.MotionStep;
import com.kuronami.cubic.api.voxel.GridSpec;
import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.api.voxel.VoxelTexture;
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

    private static final double BACK_OFFSET = 0.0625;

    private static final ClothConfig CAPTAIN_CLOTH_CONFIG = ClothConfig.builder()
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

    private static final class Entry {
        final ClothSim cloth = new ClothSim(CAPTAIN_CLOTH_CONFIG);
        final MotionStep step = new MotionStep();
        volatile VoxelFrame frame = VoxelFrame.EMPTY;
        boolean simulatedOnce;
        long lastTick;
        VoxelTexture patternTex;
        VoxelTexture lastPatternTex;

        void syncPattern(BannerItem bannerItem, ItemStack stack) {
            BannerPatternLayers patterns = stack.getOrDefault(DataComponents.BANNER_PATTERNS, BannerPatternLayers.EMPTY);
            BannerColorCache.Entry ce = BannerColorCache.getOrBuild(bannerItem.getColor(), patterns);
            this.patternTex = ce.textureForMode(0);
        }

        void simulate(LivingEntity entity, ClientLevel level, double timeSec, double dt, LodTier tier) {
            VoxelTexture tex = this.patternTex;
            if (tex == null) {
                return;
            }
            double stepDt = tier == LodTier.FULL ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }
            double ex = entity.getX();
            double ey = entity.getY() + entity.getBbHeight();
            double ez = entity.getZ();

            double vxBps = (ex - entity.xo) * 20.0;
            double vyBps = (ey - (entity.yo + entity.getBbHeight())) * 20.0;
            double vzBps = (ez - entity.zo) * 20.0;

            step.clearAllConstraints();
            VoxelSwayClientRuntime.fillWind(level, ex, ey, ez, timeSec, step);
            float weatherScale = VoxelSwayClientRuntime.bannerWeatherWindScale(
                    level.getRainLevel(1.0f), level.getThunderLevel(1.0f));
            step.windX *= weatherScale;
            step.windZ *= weatherScale;

            double yawRad = Math.toRadians(entity.yHeadRot);
            double sinYaw = Math.sin(yawRad);
            double cosYaw = Math.cos(yawRad);
            double backX = sinYaw;
            double backZ = -cosYaw;
            double rightX = -cosYaw;
            double rightZ = -sinYaw;
            double pinX = backX * BACK_OFFSET;
            double pinZ = backZ * BACK_OFFSET;

            int substeps = stepDt > 0.05 ? 2 : 1;
            double subDt = stepDt / substeps;
            boolean patternChanged = tex != lastPatternTex;
            boolean changed = !simulatedOnce || patternChanged;
            for (int s = 0; s < substeps; s++) {
                step.timeSec = timeSec - (substeps - 1 - s) * subDt;
                step.dt = subDt;
                if (cloth.stepMovingPinStrip(step, pinX, 0.0, pinZ, rightX, rightZ,
                        backX, 0.0, backZ, 0.0, vxBps, vyBps, vzBps)) {
                    changed = true;
                }
            }
            lastPatternTex = tex;

            if (changed || frame.isEmpty()) {
                VoxelFrame prev = patternChanged ? null : this.frame;
                this.frame = VoxelSwayClientRuntime.sharedBaker().bakeCustom(
                        GridSpec.SUB_16, prev, true,
                        writer -> writer.drawClothGrid(cloth.stablePositions(), cloth.cols(), cloth.rows(), tex));
                simulatedOnce = true;
            }
        }
    }

    private static final Map<Integer, Entry> CAPTAINS = new ConcurrentHashMap<>();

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
        DistanceBudget budget = VoxelSwayConfigState.qualityPreset().bannerBudget();
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living)) {
                continue;
            }
            ItemStack head = living.getItemBySlot(EquipmentSlot.HEAD);
            if (!(head.getItem() instanceof BannerItem bannerItem)) {
                continue;
            }
            double distSq = mc.player != null ? living.distanceToSqr(mc.player) : 0.0;
            LodTier tier = budget.classify(distSq, false);
            if (tier == LodTier.CULLED) {
                continue;
            }
            int id = living.getId();
            Entry e = CAPTAINS.computeIfAbsent(id, k -> new Entry());
            e.lastTick = simTick;
            if (e.simulatedOnce && !budget.shouldTick(simTick, id, tier)) {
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

    public static VoxelFrame getReadyFrame(int entityId) {
        Entry e = CAPTAINS.get(entityId);
        if (e == null || !e.simulatedOnce || e.frame.isEmpty()) {
            return null;
        }
        return e.frame;
    }
}
