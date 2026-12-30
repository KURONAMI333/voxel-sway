package com.kuronami.voxelsway.client.leash;

import com.kuronami.cubic.api.motion.RopeConfig;
import com.kuronami.cubic.api.motion.RopeSim;
import com.kuronami.cubic.api.voxel.GridSpec;
import com.kuronami.cubic.api.voxel.VoxelColor;
import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Voxelized entity leashes: a 16-node {@link RopeSim} runs during the client tick for each
 * leash pair within 48 blocks (anchor-relative around {@code (0, 0, 0)}), and the result is
 * baked into an immutable {@link VoxelFrame}.
 */
public final class VoxLeashSupport {

    public static final int NODE_COUNT = 16;
    public static final double MAX_DISTANCE = 48.0;
    private static final double SLACK_FACTOR = 1.018;
    private static final double TERRAIN_CLEARANCE = 0.0625;
    private static final double MAX_CLAMP_RISE = 0.75;
    private static final double MATCH_DIST_SQ = 0.25;
    private static final int[] PACKED_COLORS = {
        VoxelColor.packRgb(0x80664D, false),
        VoxelColor.packRgb(0x594736, false)
    };
    private static final int PATTERN_REPEAT = 2;

    private static final RopeConfig LEASH_ROPE_CONFIG = RopeConfig.builder()
            .nodeCount(NODE_COUNT)
            .cellSize(1.0 / 16.0)
            .gravity(9.8)
            .hysteresisCells(0.62)
            .pbdIterations(4)
            .maxDispPerStep(0.25)
            .build();

    private static final class Entry {
        final RopeSim solver = new RopeSim(LEASH_ROPE_CONFIG);
        volatile VoxelFrame frame = VoxelFrame.EMPTY;
        final double[] clamped = new double[NODE_COUNT * 3];
        final double[] lastMeshed = new double[NODE_COUNT * 3];
        boolean lastAnyClamped;
        boolean meshedOnce;
        boolean hasPrev;
        double prevX0, prevY0, prevZ0;
        double prevX1, prevY1, prevZ1;
        double x0, y0, z0;
        double x1, y1, z1;
        long lastTick;
    }

    private record Candidate(long key, double x0, double y0, double z0,
                             double x1, double y1, double z1, double distSqToPlayer) {
    }

    private static final Map<Long, Entry> LEASHES = new ConcurrentHashMap<>();

    private VoxLeashSupport() {
    }

    private static long key(Entity holder, Entity entity) {
        return ((long) holder.getId() << 32) ^ (entity.getId() & 0xFFFFFFFFL);
    }

    public static void clear() {
        LEASHES.clear();
    }

    public static int activeCount() {
        return LEASHES.size();
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        int maxRopes = VoxelSwayConfigState.qualityPreset().maxRopes();
        if (!VoxelSwayConfigState.isLeashesActive() || maxRopes <= 0) {
            LEASHES.clear();
            return;
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof Leashable leashable)) {
                continue;
            }
            Entity holder = leashable.getLeashHolder();
            if (holder == null || holder == entity) {
                continue;
            }
            double d0 = (double) (entity.getPreciseBodyRotation(1.0f) * (float) (Math.PI / 180.0)) + (Math.PI / 2);
            Vec3 offset = leashable.getLeashOffset(1.0f);
            double d1 = Math.cos(d0) * offset.z + Math.sin(d0) * offset.x;
            double d2 = Math.sin(d0) * offset.z - Math.cos(d0) * offset.x;
            double x0 = entity.getX() + d1;
            double y0 = entity.getY() + offset.y;
            double z0 = entity.getZ() + d2;
            Vec3 hold = holder.getRopeHoldPosition(1.0f);
            double x1 = hold.x;
            double y1 = hold.y;
            double z1 = hold.z;
            double dx = x1 - x0;
            double dy = y1 - y0;
            double dz = z1 - z0;
            if (dx * dx + dy * dy + dz * dz > MAX_DISTANCE * MAX_DISTANCE) {
                continue;
            }
            double distSq = mc.player != null ? entity.distanceToSqr(mc.player) : 0.0;
            candidates.add(new Candidate(key(holder, entity), x0, y0, z0, x1, y1, z1, distSq));
        }
        if (candidates.size() > maxRopes) {
            candidates.sort(Comparator.comparingDouble(Candidate::distSqToPlayer));
        }
        int limit = Math.min(maxRopes, candidates.size());
        for (int i = 0; i < limit; i++) {
            Candidate c = candidates.get(i);
            Entry e = LEASHES.computeIfAbsent(c.key(), ignored -> new Entry());
            if (!e.hasPrev) {
                e.prevX0 = c.x0();
                e.prevY0 = c.y0();
                e.prevZ0 = c.z0();
                e.prevX1 = c.x1();
                e.prevY1 = c.y1();
                e.prevZ1 = c.z1();
                e.hasPrev = true;
            } else {
                e.prevX0 = e.x0;
                e.prevY0 = e.y0;
                e.prevZ0 = e.z0;
                e.prevX1 = e.x1;
                e.prevY1 = e.y1;
                e.prevZ1 = e.z1;
            }
            e.x0 = c.x0();
            e.y0 = c.y0();
            e.z0 = c.z0();
            e.x1 = c.x1();
            e.y1 = c.y1();
            e.z1 = c.z1();
            float[] wind = VoxelSwayClientRuntime.sampleWind(level,
                    (c.x0() + c.x1()) * 0.5, (c.y0() + c.y1()) * 0.5, (c.z0() + c.z1()) * 0.5, timeSec);
            e.solver.step(0.0, 0.0, 0.0,
                    c.x1() - c.x0(), c.y1() - c.y0(), c.z1() - c.z0(),
                    wind[0], wind[1], wind[2], timeSec, dt, SLACK_FACTOR);
            boolean anyClamped = clampToTerrain(level, c.x0(), c.y0(), c.z0(),
                    e.solver.positions(), e.clamped);
            boolean clampChanged = hasClampChanged(anyClamped, e.lastAnyClamped, e.clamped, e.lastMeshed);
            if (!e.meshedOnce || e.solver.wasStableChanged() || clampChanged) {
                e.frame = VoxelSwayClientRuntime.baker().bakeCustom(
                        GridSpec.SUB_16, e.frame, true,
                        writer -> writer.drawPolyline(e.clamped, NODE_COUNT, PACKED_COLORS, PATTERN_REPEAT));
                System.arraycopy(e.clamped, 0, e.lastMeshed, 0, NODE_COUNT * 3);
                e.lastAnyClamped = anyClamped;
                e.meshedOnce = true;
            }
            e.lastTick = simTick;
        }
        Iterator<Map.Entry<Long, Entry>> it = LEASHES.entrySet().iterator();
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

    public static VoxelFrame getReadyFrame(Entity holder, Entity entity) {
        if (holder == null || entity == null) {
            return null;
        }
        Entry e = LEASHES.get(key(holder, entity));
        if (e == null || !e.meshedOnce) {
            return null;
        }
        VoxelFrame f = e.frame;
        return (f != null && !f.isEmpty()) ? f : null;
    }

    /**
     * Resolves the baked voxel leash frame matching an extracted {@code EntityRenderState.LeashState}
     * by matching interpolated start/end positions against simulated tick endpoints.
     */
    public static VoxelFrame getReadyFrameForState(Vec3 start, Vec3 end) {
        if (start == null || end == null || LEASHES.isEmpty()) {
            return null;
        }
        Entry best = null;
        double bestErr = MATCH_DIST_SQ;
        for (Entry e : LEASHES.values()) {
            if (!e.meshedOnce) {
                continue;
            }
            double dStart = pointToSegmentDistSq(start.x, start.y, start.z,
                    e.prevX0, e.prevY0, e.prevZ0, e.x0, e.y0, e.z0);
            double dEnd = pointToSegmentDistSq(end.x, end.y, end.z,
                    e.prevX1, e.prevY1, e.prevZ1, e.x1, e.y1, e.z1);
            double err = dStart + dEnd;
            if (err < bestErr) {
                bestErr = err;
                best = e;
            }
        }
        if (best == null) {
            return null;
        }
        VoxelFrame f = best.frame;
        return (f != null && !f.isEmpty()) ? f : null;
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
