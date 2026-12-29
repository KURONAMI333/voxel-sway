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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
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
    private static final double MAX_CLAMP_RISE = 1.25;
    private static final double MAX_HORIZONTAL_SWAY = 0.35;
    private static final double MAX_SAG_CLAMP = 0.45;
    private static final double SAG_CHORD_RATIO = 0.06;
    private static final double MIN_ENDPOINT_CLEARANCE = 0.04;
    private static final double MAX_UPWARD_ARC = 0.15;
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
        double d2 = (double) i * 0.38 * (double) scale;
        double d3 = 0.90 * (double) scale;
        float f2 = player.isCrouching() ? -0.1875F : 0.0F;
        return player.getEyePosition(partialTick)
                .add(-d1 * d2 - d0 * d3, (double) f2 - 0.36 * (double) scale, -d0 * d2 + d1 * d3);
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
            float attack = owner.getAttackAnim(1.0f);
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
            double endX = c.hand().x - c.bobber().x;
            double endY = c.hand().y - c.bobber().y;
            double endZ = c.hand().z - c.bobber().z;
            e.solver.step(0.0, 0.0, 0.0,
                    endX, endY, endZ,
                    wind[0], wind[1], wind[2], timeSec, dt, SLACK_FACTOR);
            boolean anyClamped = shapeAndClampFishingLine(level,
                    c.bobber().x, c.bobber().y, c.bobber().z,
                    endX, endY, endZ,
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

    private static boolean shapeAndClampFishingLine(ClientLevel level,
                                                      double anchorX, double anchorY, double anchorZ,
                                                      double endX, double endY, double endZ,
                                                      double[] pts, double[] clamped) {
        System.arraycopy(pts, 0, clamped, 0, NODE_COUNT * 3);
        double chord = Math.sqrt(endX * endX + endY * endY + endZ * endZ);
        double sagAmplitude = Math.min(MAX_SAG_CLAMP, chord * SAG_CHORD_RATIO);
        double floorY = Math.min(0.0, endY) + MIN_ENDPOINT_CLEARANCE;
        boolean anyModified = false;
        for (int i = 1; i < NODE_COUNT - 1; i++) {
            int k = i * 3;
            double t = (double) i / (NODE_COUNT - 1);
            double linX = endX * t;
            double linY = endY * t;
            double linZ = endZ * t;

            double tipDamp = t > 0.75 ? Math.max(0.0, (1.0 - t) / 0.25) : 1.0;

            double dx = (pts[k] - linX) * tipDamp;
            double dz = (pts[k + 2] - linZ) * tipDamp;
            double maxSway = MAX_HORIZONTAL_SWAY * Math.sin(Math.PI * t) * tipDamp;
            double horizSq = dx * dx + dz * dz;
            if (horizSq > maxSway * maxSway && horizSq > 1e-12) {
                double scale = maxSway / Math.sqrt(horizSq);
                dx *= scale;
                dz *= scale;
            }
            double relX = linX + dx;
            double relZ = linZ + dz;

            double maxSag = sagAmplitude * 4.0 * t * (1.0 - t) * tipDamp;
            double minAllowedY = Math.max(floorY, linY - maxSag);
            double dampedY = linY + (pts[k + 1] - linY) * tipDamp;
            double relY = Math.max(dampedY, minAllowedY);
            relY = Math.min(relY, linY + MAX_UPWARD_ARC * tipDamp);

            double wx = anchorX + relX;
            double wy = anchorY + relY;
            double wz = anchorZ + relZ;
            BlockPos bp = BlockPos.containing(wx, wy, wz);
            double clampedWy = raiseAboveSurface(level, bp, wy, wy);
            clampedWy = raiseAboveSurface(level, bp.below(), wy, clampedWy);
            double finalRelY = clampedWy - anchorY;

            clamped[k] = relX;
            clamped[k + 1] = finalRelY;
            clamped[k + 2] = relZ;
            if (Math.abs(relX - pts[k]) > 1e-9
                    || Math.abs(finalRelY - pts[k + 1]) > 1e-9
                    || Math.abs(relZ - pts[k + 2]) > 1e-9) {
                anyModified = true;
            }
        }
        return anyModified;
    }

    private static double raiseAboveSurface(ClientLevel level, BlockPos pos, double baseWy, double clampedWy) {
        BlockState state = level.getBlockState(pos);
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (!shape.isEmpty()) {
            double top = pos.getY() + shape.max(Direction.Axis.Y) + TERRAIN_CLEARANCE;
            if (top > clampedWy && (top - baseWy) <= MAX_CLAMP_RISE) {
                clampedWy = top;
            }
        }
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            double fluidTop = pos.getY() + fluid.getHeight(level, pos) + TERRAIN_CLEARANCE;
            if (fluidTop > clampedWy && (fluidTop - baseWy) <= MAX_CLAMP_RISE) {
                clampedWy = fluidTop;
            }
        }
        return clampedWy;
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
            int k = i * 3;
            if (Math.abs(clamped[k] - lastMeshed[k]) > 1e-4
                    || Math.abs(clamped[k + 1] - lastMeshed[k + 1]) > 1e-4
                    || Math.abs(clamped[k + 2] - lastMeshed[k + 2]) > 1e-4) {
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
