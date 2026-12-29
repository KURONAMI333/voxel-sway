package com.kuronami.voxelsway.client.cape;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.core.raster.QuadVoxelizer;
import com.kuronami.revox.core.sim.ClothSolver;
import com.kuronami.revox.core.sim.SimInput;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.texture.TextureSamplerUtil;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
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
 * {@code (0, 0, 0)} during the client tick and rasterized into a cape-local voxel mesh that
 * {@code CapeLayerMixin} places at the player's interpolated shoulder position.
 */
public final class VoxCapeService {

    private static final int CAPE_W = 10;
    private static final int CAPE_H = 16;

    public static final class Entry {
        final ClothSolver cloth = ClothSolver.forCape();
        final VoxelField field = new VoxelField();
        final BakedVoxelMesh colorMesh = new BakedVoxelMesh();
        final BakedVoxelMesh shadowMesh = new BakedVoxelMesh();
        final SimInput in = new SimInput();
        boolean simulatedOnce;
        Identifier lastTexture;

        void simulate(AbstractClientPlayer player, ClientLevel level, double timeSec, double dt) {
            PlayerSkin skin = player.getSkin();
            ClientAsset.Texture capeAsset = skin != null ? skin.cape() : null;
            Identifier tex = capeAsset != null ? capeAsset.texturePath() : null;
            if (tex == null) {
                return;
            }
            int[] cropped = getOrCropCapeFront(tex);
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

            in.timeSec = timeSec;
            in.dt = dt;
            VoxelSwayClientRuntime.fillEnvironment(level, envX, envY, envZ, timeSec, in);
            cloth.stepCape(in, 0.0, 0.0, 0.0, yaw, lean, vxBps, vyBps, vzBps);
            QUAD_VOXELIZER.rasterize(cloth, cropped, CAPE_W, CAPE_H, field, false, 0.0f, false);
            VOXEL_MESHER.meshWithShadow(field, colorMesh, shadowMesh);
            simulatedOnce = true;
            lastTexture = tex;
        }
    }

    private static final Map<UUID, Entry> CAPES = new ConcurrentHashMap<>();
    private static final Map<Integer, UUID> ENTITY_IDS = new ConcurrentHashMap<>();
    private static final Map<Identifier, int[]> CROPPED_CAPES = new ConcurrentHashMap<>();
    private static final QuadVoxelizer QUAD_VOXELIZER = new QuadVoxelizer();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();

    private VoxCapeService() {
    }

    /**
     * Extracts and caches the 10x16 cape front face ({@code u in [1, 11), v in [1, 17)} in 64x32
     * reference space, scaling automatically for HD cape textures) to prevent transparent padding
     * pixels from leaking into the voxelized mesh.
     */
    private static int[] getOrCropCapeFront(Identifier tex) {
        int[] cached = CROPPED_CAPES.get(tex);
        if (cached != null) {
            return cached;
        }
        TextureSamplerUtil.PixelBuffer pb = TextureSamplerUtil.sampleDynamicTexture(tex);
        if (pb == null || pb.width() <= 0 || pb.height() <= 0 || pb.argb() == null) {
            return null;
        }
        int w = pb.width();
        int h = pb.height();
        int[] src = pb.argb();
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
            int srcRow = sy * w;
            for (int vx = 0; vx < CAPE_W; vx++) {
                int sx = (int) ((1.0 + vx + 0.5) * scaleX);
                if (sx < 0) {
                    sx = 0;
                } else if (sx >= w) {
                    sx = w - 1;
                }
                out[dstRow + vx] = src[srcRow + sx] | 0xFF000000;
            }
        }
        CROPPED_CAPES.put(tex, out);
        return out;
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        ReVoxQuality quality = ReVoxEngine.qualityPreset();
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

    public static BakedVoxelMesh getReadyCapeMesh(UUID id) {
        return getReadyCapeMesh(id, false);
    }

    public static BakedVoxelMesh getReadyCapeMesh(UUID id, boolean shadow) {
        if (id == null) {
            return null;
        }
        Entry e = CAPES.get(id);
        if (e == null || !e.simulatedOnce) {
            return null;
        }
        return shadow ? e.shadowMesh : e.colorMesh;
    }

    public static BakedVoxelMesh getReadyCapeMesh(int entityId, boolean shadow) {
        UUID uuid = ENTITY_IDS.get(entityId);
        return getReadyCapeMesh(uuid, shadow);
    }

    public static void clearTextures() {
        CROPPED_CAPES.clear();
    }

    public static void clear() {
        CAPES.clear();
        ENTITY_IDS.clear();
    }
}
