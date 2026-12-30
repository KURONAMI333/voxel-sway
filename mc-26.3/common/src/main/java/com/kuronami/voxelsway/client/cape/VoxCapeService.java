package com.kuronami.voxelsway.client.cape;

import com.kuronami.cubic.api.motion.ClothConfig;
import com.kuronami.cubic.api.motion.ClothSim;
import com.kuronami.cubic.api.motion.MotionStep;
import com.kuronami.cubic.api.voxel.GridSpec;
import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.api.voxel.VoxelTexture;
import com.kuronami.cubic.client.v1.TextureSampler;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Player cape cloth simulation. The cloth is stepped in entity-relative coordinates around
 * {@code (0, 0, 0)} during the client tick and baked into an immutable cape-local
 * {@link VoxelFrame} that {@code CapeLayerMixin} places at the player's interpolated shoulder
 * position.
 */
public final class VoxCapeService {

    private static final int CAPE_W = 10;
    private static final int CAPE_H = 16;
    private static final double CAPE_BACK_OFFSET = 0.0625;

    private static final ClothConfig CAPE_CLOTH_CONFIG = ClothConfig.builder()
            .cols(6)
            .rows(10)
            .width(10.0 / 16.0)
            .height(16.0 / 16.0)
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
        final ClothSim cloth = new ClothSim(CAPE_CLOTH_CONFIG);
        final MotionStep step = new MotionStep();
        volatile VoxelFrame frame = VoxelFrame.EMPTY;
        boolean simulatedOnce;
        Identifier lastTexture;

        void simulate(AbstractClientPlayer player, ClientLevel level, double timeSec, double dt) {
            PlayerSkin skin = player.getSkin();
            ClientAsset.Texture capeAsset = skin != null ? skin.cape() : null;
            Identifier tex = capeAsset != null ? capeAsset.texturePath() : null;
            if (tex == null) {
                return;
            }
            VoxelTexture cropped = getOrCropCapeFront(tex);
            if (cropped == null) {
                return;
            }
            double scale = player.getScale();
            double envX = player.getX();
            double envY = player.getY() + 1.42 * scale;
            double envZ = player.getZ();
            float yaw = player.yBodyRot;
            float lean = player.isCrouching() ? 0.35f : 0.0f;
            double vxBps = (player.getX() - player.xo) * 20.0;
            double vyBps = (player.getY() - player.yo) * 20.0;
            double vzBps = (player.getZ() - player.zo) * 20.0;

            MotionStep in = this.step;
            in.clearAllConstraints();
            in.timeSec = timeSec;
            in.dt = dt;
            VoxelSwayClientRuntime.fillEnvironment(level, envX, envY, envZ, timeSec, in);

            double yawRad = Math.toRadians(yaw);
            double sinYaw = Math.sin(yawRad);
            double cosYaw = Math.cos(yawRad);
            double backX = sinYaw;
            double backZ = -cosYaw;
            double rightX = -cosYaw;
            double rightZ = -sinYaw;
            double cosLean = Math.cos(lean);
            double sinLean = Math.sin(lean);
            double backOffset = CAPE_BACK_OFFSET * (1.0 - cosLean);

            cloth.stepMovingPinStrip(in,
                    backX * CAPE_BACK_OFFSET, 0.0, backZ * CAPE_BACK_OFFSET,
                    rightX, rightZ,
                    backX * cosLean, sinLean, backZ * cosLean,
                    backOffset,
                    vxBps, vyBps, vzBps);

            this.frame = VoxelSwayClientRuntime.baker().bakeCustom(
                    GridSpec.SUB_16, this.frame, true,
                    writer -> writer.drawClothGrid(cloth.stablePositions(), cloth.cols(), cloth.rows(), cropped));
            simulatedOnce = true;
            lastTexture = tex;
        }
    }

    private static final Map<UUID, Entry> CAPES = new ConcurrentHashMap<>();
    private static final Map<Integer, UUID> ENTITY_IDS = new ConcurrentHashMap<>();
    private static final Map<Identifier, VoxelTexture> CROPPED_CAPES = new ConcurrentHashMap<>();

    private VoxCapeService() {
    }

    /**
     * Extracts and caches the 10x16 cape front face ({@code u in [1, 11), v in [1, 17)} in 64x32
     * reference space, scaling automatically for HD cape textures) to prevent transparent padding
     * pixels from leaking into the voxelized mesh.
     */
    private static VoxelTexture getOrCropCapeFront(Identifier tex) {
        VoxelTexture cached = CROPPED_CAPES.get(tex);
        if (cached != null) {
            return cached;
        }
        VoxelTexture fullTex = TextureSampler.readDynamic(tex);
        if (fullTex == null || fullTex.width() <= 0 || fullTex.height() <= 0) {
            return null;
        }
        int w = fullTex.width();
        int h = fullTex.height();
        double scaleX = w / 64.0;
        double scaleY = h / 32.0;
        int[] out = new int[CAPE_W * CAPE_H];
        for (int vy = 0; vy < CAPE_H; vy++) {
            int sy = (int) ((1.0 + vy + 0.5) * scaleY);
            if (sy < 0) {
                sy = 0;
            } else if (sy >= h) {
                sy = h - 1;
            }
            int dstRow = vy * CAPE_W;
            for (int vx = 0; vx < CAPE_W; vx++) {
                int sx = (int) ((1.0 + vx + 0.5) * scaleX);
                if (sx < 0) {
                    sx = 0;
                } else if (sx >= w) {
                    sx = w - 1;
                }
                out[dstRow + vx] = fullTex.argb(sx, sy) | 0xFF000000;
            }
        }
        VoxelTexture cropped = VoxelTexture.of(CAPE_W, CAPE_H, out);
        CROPPED_CAPES.put(tex, cropped);
        return cropped;
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        VoxelSwayQuality quality = VoxelSwayConfigState.qualityPreset();
        int maxCapes = quality.maxCapes();
        if (!VoxelSwayConfigState.isPlayerCapesActive() || maxCapes <= 0) {
            CAPES.clear();
            ENTITY_IDS.clear();
            return;
        }
        double cullDist = quality.cullDist();
        double cullDistSq = cullDist * cullDist;
        List<AbstractClientPlayer> candidates = new ArrayList<>();
        for (AbstractClientPlayer player : level.players()) {
            if (!isEligible(player)) {
                continue;
            }
            if (mc.player != null && player.distanceToSqr(mc.player) > cullDistSq) {
                continue;
            }
            candidates.add(player);
        }
        if (mc.player != null && candidates.size() > maxCapes) {
            candidates.sort(Comparator.comparingDouble(p -> p.distanceToSqr(mc.player)));
        }
        int limit = Math.min(maxCapes, candidates.size());
        Set<UUID> seen = new HashSet<>(limit);
        ENTITY_IDS.clear();
        for (int i = 0; i < limit; i++) {
            AbstractClientPlayer player = candidates.get(i);
            UUID id = player.getUUID();
            seen.add(id);
            ENTITY_IDS.put(player.getId(), id);
            Entry e = CAPES.computeIfAbsent(id, k -> new Entry());
            e.simulate(player, level, timeSec, dt);
        }
        Iterator<Map.Entry<UUID, Entry>> it = CAPES.entrySet().iterator();
        while (it.hasNext()) {
            if (!seen.contains(it.next().getKey())) {
                it.remove();
            }
        }
    }

    public static boolean isEligible(AbstractClientPlayer player) {
        if (player == null || player.isInvisible() || !player.isModelPartShown(PlayerModelPart.CAPE)) {
            return false;
        }
        Pose pose = player.getPose();
        if (pose != Pose.STANDING && pose != Pose.CROUCHING) {
            return false;
        }
        if (player.isPassenger() || Math.abs(player.getScale() - 1.0f) > 1e-3f) {
            return false;
        }
        PlayerSkin skin = player.getSkin();
        if (skin == null || skin.cape() == null) {
            return false;
        }
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        return !chest.is(Items.ELYTRA);
    }

    public static VoxelFrame getReadyCapeFrame(UUID id) {
        if (id == null) {
            return null;
        }
        Entry e = CAPES.get(id);
        if (e == null || !e.simulatedOnce) {
            return null;
        }
        VoxelFrame f = e.frame;
        return (f != null && !f.isEmpty()) ? f : null;
    }

    public static VoxelFrame getReadyCapeFrame(int entityId) {
        UUID uuid = ENTITY_IDS.get(entityId);
        return getReadyCapeFrame(uuid);
    }

    public static void clearTextures() {
        CROPPED_CAPES.clear();
    }

    public static void clear() {
        CAPES.clear();
        ENTITY_IDS.clear();
    }
}
