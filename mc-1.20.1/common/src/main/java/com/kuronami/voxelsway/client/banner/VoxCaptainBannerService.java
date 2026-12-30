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
import com.mojang.datafixers.util.Pair;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BannerItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BannerPattern;

/**
 * Cloth simulation for banners worn in the head slot of living entities (such as raid captains).
 * Simulated in entity-relative coordinates so running entities trail their banner in the wind.
 */
public final class VoxCaptainBannerService {

    private static final int COLS = 8;
    private static final int ROWS = 14;
    private static final double BACK_OFFSET = 0.0625;

    private static final ClothConfig CAPTAIN_CLOTH_CONFIG = ClothConfig.builder()
            .cols(COLS)
            .rows(ROWS)
            .width(20.0 / 24.0)
            .height(40.0 / 24.0)
            .build();

    private static final class Entry {
        final ClothSim cloth = new ClothSim(CAPTAIN_CLOTH_CONFIG);
        final MotionStep step = new MotionStep();
        VoxelFrame frame = VoxelFrame.EMPTY;
        boolean simulatedOnce;
        long lastTick;
        VoxelTexture texture;
        VoxelTexture lastTexture;

        void syncPattern(BannerItem bannerItem, ItemStack stack) {
            DyeColor baseColor = bannerItem.getColor();
            List<Pair<Holder<BannerPattern>, DyeColor>> patterns = BannerBlockEntity.createPatterns(
                    baseColor, BannerBlockEntity.getItemPatterns(stack));
            BannerColorCache.Entry ce = BannerColorCache.getOrBuild(baseColor, patterns);
            this.texture = ce.textureForMode(0);
        }

        void simulate(LivingEntity entity, ClientLevel level, double timeSec, double dt, LodTier tier) {
            if (texture == null) {
                return;
            }
            float stepDt = (float) (tier == LodTier.FULL ? dt * 2.0 : dt * 4.0);
            if (stepDt > 0.1f) {
                stepDt = 0.1f;
            }
            double ex = entity.getX();
            double ey = entity.getY() + entity.getBbHeight();
            double ez = entity.getZ();

            double vxBps = (ex - entity.xo) * 20.0;
            double vyBps = (ey - (entity.yo + entity.getBbHeight())) * 20.0;
            double vzBps = (ez - entity.zo) * 20.0;

            int dim = VoxelSwayClientRuntime.dimensionKind(level);
            BlockPos pos = BlockPos.containing(ex, ey, ez);
            float sky = VoxelSwayClientRuntime.skyLight01(level, pos);
            float rain = level.getRainLevel(1.0f);
            float thunder = level.getThunderLevel(1.0f);
            float[] wind = VoxelSwayClientRuntime.sampleWind(level, ex, ey, ez, timeSec, sky, rain, thunder, dim);
            float weatherScale = VoxelSwayClientRuntime.bannerWeatherWindScale(rain, thunder);

            step.setWind(wind[0] * weatherScale, wind[1], wind[2] * weatherScale);
            step.timeSec = timeSec;
            step.dt = stepDt;

            double yawRad = Math.toRadians(entity.yHeadRot);
            double sinYaw = Math.sin(yawRad);
            double cosYaw = Math.cos(yawRad);
            double backX = sinYaw;
            double backZ = -cosYaw;
            double rightX = -cosYaw;
            double rightZ = -sinYaw;

            boolean changed = cloth.stepMovingPinStrip(
                    step,
                    backX * BACK_OFFSET, 0.0, backZ * BACK_OFFSET,
                    rightX, rightZ,
                    backX, 0.0, backZ, 0.0,
                    vxBps, vyBps, vzBps);
            boolean textureChanged = texture != lastTexture;
            if (!simulatedOnce || changed || textureChanged) {
                VoxelTexture tex = this.texture;
                VoxelFrame prev = textureChanged ? null : this.frame;
                this.frame = VoxelSwayClientRuntime.SHARED_BAKER.bakeCustom(
                        GridSpec.SUB_16, prev, true,
                        writer -> writer.drawClothGrid(cloth.stablePositions(), COLS, ROWS, tex));
                this.lastTexture = tex;
            }
            simulatedOnce = true;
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
        DistanceBudget budget = VoxelSwayConfigState.qualityPreset().captainBannerBudget();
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
