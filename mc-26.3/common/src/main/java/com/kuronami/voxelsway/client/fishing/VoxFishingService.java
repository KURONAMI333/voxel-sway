package com.kuronami.voxelsway.client.fishing;

import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.raster.LineVoxelizer;
import com.kuronami.revox.core.sim.RopeSolver;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.leash.VoxLeashSupport;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Third-person fishing line rope simulation. The line between the bobber and the rod hand is
 * simulated with {@link RopeSolver} in bobber-relative coordinates during the client tick and
 * rasterized with {@link LineVoxelizer}; first-person lines keep the vanilla strip.
 */
public final class VoxFishingService {

    public static final int NODE_COUNT = 16;
    private static final double SLACK_FACTOR = 1.012;
    private static final double TERRAIN_CLEARANCE = 0.0625;
    private static final double MAX_CLAMP_RISE = 0.75;
    private static final int[] COLORS = { 0xFF1E1E1E, 0xFF282828 };
    private static final int PATTERN_REPEAT = 2;

    private static final class Entry {
        final RopeSolver solver = new RopeSolver(NODE_COUNT);
        final BakedVoxelMesh colorMesh = new BakedVoxelMesh();
        final BakedVoxelMesh shadowMesh = new BakedVoxelMesh();
        final double[] clamped = new double[NODE_COUNT * 3];
        final double[] lastMeshed = new double[NODE_COUNT * 3];
        boolean lastAnyClamped;
        boolean meshedOnce;
        long lastTick;
    }

    private record Candidate(int hookId, Vec3 bobber, Vec3 hand, double distSqToPlayer) {
    }

    private static final Map<Integer, Entry> LINES = new ConcurrentHashMap<>();
    private static final LineVoxelizer LINE_VOXELIZER = new LineVoxelizer();

    private VoxFishingService() {
    }

    public static void clear() {
        LINES.clear();
    }

    public static boolean isFirstPersonOwn(Minecraft mc, Player player) {
        return mc != null && mc.player != null && player == mc.player
                && mc.options.getCameraType().isFirstPerson();
    }

    /** Third-person hand position matching vanilla {@code FishingHookRenderer#getPlayerHandPos}. */
    public static Vec3 thirdPersonHandPos(Player player, float attackAnim, float partialTick) {
        int i = player.getMainArm() == HumanoidArm.RIGHT ? 1 : -1;
        ItemStack stack = player.getMainHandItem();
        if (!stack.is(Items.FISHING_ROD)) {
            i = -i;
        }
        float f = Mth.lerp(partialTick, player.yBodyRotO, player.yBodyRot) * (float) (Math.PI / 180.0);
        double d0 = Mth.sin(f);
        double d1 = Mth.cos(f);
        float scale = player.getScale();
        double d2 = (double) i * 0.35 * (double) scale;
        double d3 = 0.8 * (double) scale;
        float f2 = player.isCrouching() ? -0.1875F : 0.0F;
        return player.getEyePosition(partialTick)
                .add(-d1 * d2 - d0 * d3, (double) f2 - 0.45 * (double) scale, -d0 * d2 + d1 * d3);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        int maxRopes = ReVoxEngine.qualityPreset().maxRopes();
        int budget = Math.max(0, maxRopes - VoxLeashSupport.activeCount());
        if (!VoxelSwayConfigState.isThirdPersonFishingLineActive() || budget <= 0) {
            LINES.clear();
            return;
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof FishingHook hook)) {
                continue;
            }
            Player owner = hook.getPlayerOwner();
            if (owner == null || isFirstPersonOwn(mc, owner)) {
                continue;
            }
            float attack = owner.getSwingAnimation(1.0f);
            float swing = Mth.sin(Mth.sqrt(attack) * (float) Math.PI);
            Vec3 hand = thirdPersonHandPos(owner, swing, 1.0f);
            Vec3 bobber = hook.getPosition(1.0f).add(0.0, 0.25, 0.0);
            double dx = hand.x - bobber.x;
            double dy = hand.y - bobber.y;
            double dz = hand.z - bobber.z;
            if (dx * dx + dy * dy + dz * dz > 64.0 * 64.0) {
                continue;
            }
            double distSq = mc.player != null ? hook.distanceToSqr(mc.player) : 0.0;
            candidates.add(new Candidate(hook.getId(), bobber, hand, distSq));
        }
        if (candidates.size() > budget) {
            candidates.sort(Comparator.comparingDouble(Candidate::distSqToPlayer));
        }
        int limit = Math.min(budget, candidates.size());
        for (int i = 0; i < limit; i++) {
            Candidate c = candidates.get(i);
            Entry e = LINES.computeIfAbsent(c.hookId(), ignored -> new Entry());
            float[] wind = VoxelSwayClientRuntime.sampleWind(level,
                    (c.hand().x + c.bobber().x) * 0.5,
                    (c.hand().y + c.bobber().y) * 0.5,
                    (c.hand().z + c.bobber().z) * 0.5,
                    timeSec);
            e.solver.step(0.0, 0.0, 0.0,
                    c.hand().x - c.bobber().x,
                    c.hand().y - c.bobber().y,
                    c.hand().z - c.bobber().z,
                    wind[0], wind[1], wind[2], timeSec, dt, SLACK_FACTOR);
            boolean anyClamped = clampToTerrain(level, c.bobber().x, c.bobber().y, c.bobber().z,
                    e.solver.positions(), e.clamped);
            boolean clampChanged = hasClampChanged(anyClamped, e.lastAnyClamped, e.clamped, e.lastMeshed);
            if (!e.meshedOnce || e.solver.wasStableChanged() || clampChanged) {
                LINE_VOXELIZER.meshPolyline(e.clamped, NODE_COUNT, COLORS, PATTERN_REPEAT,
                        e.colorMesh, e.shadowMesh);
                System.arraycopy(e.clamped, 0, e.lastMeshed, 0, NODE_COUNT * 3);
                e.lastAnyClamped = anyClamped;
                e.meshedOnce = true;
            }
            e.lastTick = simTick;
        }
        Iterator<Map.Entry<Integer, Entry>> it = LINES.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().lastTick != simTick) {
                it.remove();
            }
        }
    }

    private static boolean clampToTerrain(ClientLevel level, double anchorX, double anchorY, double anchorZ,
                                          double[] pts, double[] clamped) {
        System.arraycopy(pts, 0, clamped, 0, NODE_COUNT * 3);
        boolean anyClamped = false;
        for (int i = 1; i < NODE_COUNT - 1; i++) {
            int k = i * 3;
            double wx = anchorX + pts[k];
            double wy = anchorY + pts[k + 1];
            double wz = anchorZ + pts[k + 2];
            double clampedWy = wy;
            BlockPos bp = BlockPos.containing(wx, wy, wz);
            VoxelShape shape = level.getBlockState(bp).getCollisionShape(level, bp);
            if (!shape.isEmpty()) {
                double top = bp.getY() + shape.max(Direction.Axis.Y) + TERRAIN_CLEARANCE;
                if (top > clampedWy && (top - wy) <= MAX_CLAMP_RISE) {
                    clampedWy = top;
                }
            }
            BlockPos bpBelow = bp.below();
            VoxelShape shapeBelow = level.getBlockState(bpBelow).getCollisionShape(level, bpBelow);
            if (!shapeBelow.isEmpty()) {
                double topBelow = bpBelow.getY() + shapeBelow.max(Direction.Axis.Y) + TERRAIN_CLEARANCE;
                if (topBelow > clampedWy && (topBelow - wy) <= MAX_CLAMP_RISE) {
                    clampedWy = topBelow;
                }
            }
            if (clampedWy > wy) {
                clamped[k + 1] = clampedWy - anchorY;
                anyClamped = true;
            }
        }
        return anyClamped;
    }

    private static boolean hasClampChanged(boolean anyClamped, boolean lastAnyClamped,
                                           double[] clamped, double[] lastMeshed) {
        if (anyClamped != lastAnyClamped) {
            return true;
        }
        if (!anyClamped) {
            return false;
        }
        for (int i = 1; i < NODE_COUNT - 1; i++) {
            int k = i * 3 + 1;
            if (Math.abs(clamped[k] - lastMeshed[k]) > 1e-4) {
                return true;
            }
        }
        return false;
    }

    public static BakedVoxelMesh getReadyMesh(int hookEntityId) {
        return getReadyMesh(hookEntityId, false);
    }

    public static BakedVoxelMesh getReadyMesh(int hookEntityId, boolean shadow) {
        Entry e = LINES.get(hookEntityId);
        if (e == null || !e.meshedOnce) {
            return null;
        }
        return shadow ? e.shadowMesh : e.colorMesh;
    }
}
