package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.StackedShellRenderer.ShellBatch;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Near-player grass, flower, crop, sapling, mushroom, sugar cane (1..4 blocks), and auto-detected
 * modded cross/crop parting with a player-centered radius-hysteresis promotion ring
 * ({@code R_PROMOTE = 4.4B}, {@code R_DEMOTE = 6.4B}, scan stride {@code 1.8B}).
 *
 * <p>Resting promoted plants render with the exact same 3-layer stacked voxel shell as static
 * terrain chunks (zero seam, zero double-draw during async {@code setSectionDirty} rebuilds).
 * Only block states registered in {@link StaticVoxelShellBuilder#hasCachedPlates(BlockState)} are
 * eligible so 3D resource pack overrides are never hidden.</p>
 */
public final class VoxFoliagePartingService {

    private static final int MAX_SUGAR_CANE_BLOCKS = 4;
    private static final double PROMOTE_RADIUS = 5.5;
    private static final double DEMOTE_RADIUS = 7.0;
    private static final double PROMOTE_RADIUS_SQ = PROMOTE_RADIUS * PROMOTE_RADIUS;
    private static final double DEMOTE_RADIUS_SQ = DEMOTE_RADIUS * DEMOTE_RADIUS;
    private static final double WIND_FULL_RADIUS = 3.2;
    private static final double WIND_ZERO_RADIUS = 5.2;
    private static final double WIND_ZERO_RADIUS_SQ = WIND_ZERO_RADIUS * WIND_ZERO_RADIUS;
    private static final float STIFF_WIND_SCALE = 0.35f;
    private static final double SCAN_STRIDE = 1.8;
    private static final double SCAN_STRIDE_SQ = SCAN_STRIDE * SCAN_STRIDE;
    private static final int Y_PROMOTE_SPAN = 3;
    private static final int Y_DEMOTE_SPAN = 5;
    private static final double PARTING_RADIUS = 1.45;
    private static final double WAKE_RADIUS = 1.55;
    private static final double PARTING_RADIUS_SQ = PARTING_RADIUS * PARTING_RADIUS;
    private static final double WAKE_RADIUS_SQ = WAKE_RADIUS * WAKE_RADIUS;
    private static final double MAX_TILT = 0.68;
    private static final double SPRING_STIFFNESS = 34.0;
    private static final double SPRING_DAMPING = 7.4;
    private static final double WAKE_TILT_EPSILON = 0.025;
    private static final double REST_EPSILON = 0.01;
    private static final double HYSTERESIS_STEP = 0.60 / 16.0;
    private static final double EVICT_MARGIN_BLOCKS = 2.5;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 4;
    private static final int ENTITY_POOL_CAP = 32;
    private static final int MAX_RETIRING_SHELLS = 256;

    private record Candidate(BlockPos pos, BlockState state, double distSq) {
    }

    private record SugarCaneColumn(BlockPos basePos, BlockState[] states) {
    }

    private static final class RetiringShell {
        final BlockState[] states;
        final double wx;
        final double wy;
        final double wz;
        final int tintRgb;
        final int packedLight;
        final double tiltX;
        final double tiltZ;
        int ttl = DynamicBlockRegistry.RETIRE_TTL_TICKS;

        RetiringShell(BlockState[] states,
                      double wx, double wy, double wz,
                      int tintRgb, int packedLight, double tiltX, double tiltZ) {
            this.states = states;
            this.wx = wx;
            this.wy = wy;
            this.wz = wz;
            this.tintRgb = tintRgb;
            this.packedLight = packedLight;
            this.tiltX = tiltX;
            this.tiltZ = tiltZ;
        }
    }

    private static final class EntitySample {
        double x, y, z, vx, vz, speed;
        boolean moving;
        boolean isPlayer;
    }

    private static final class Entry {
        final BlockPos basePos;
        final BlockState[] states;
        final int height;
        final boolean isSugarCane;
        final float windScale;
        final int tintRgb;
        final Vec3 visualOffset;
        final long createdTick;
        final int instanceHash;
        int cachedPackedLight = LightTexture.FULL_BRIGHT;
        double tiltX;
        double tiltZ;
        double velX;
        double velZ;
        double stableTiltX;
        double stableTiltZ;
        boolean resting = true;

        Entry(BlockPos basePos, BlockState[] states, boolean isSugarCane, float windScale,
              int tintRgb, Vec3 visualOffset, long createdTick) {
            this.basePos = basePos;
            this.states = states;
            this.height = states.length;
            this.isSugarCane = isSugarCane;
            this.windScale = windScale;
            this.tintRgb = tintRgb;
            this.visualOffset = visualOffset;
            this.createdTick = createdTick;
            this.instanceHash = basePos.hashCode();
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final List<RetiringShell> RETIRING_SHELLS = new ArrayList<>(64);
    private static final EntitySample[] ENTITY_POOL = new EntitySample[ENTITY_POOL_CAP];
    private static int entityCount;
    private static final List<BlockPos> DIRTY_SCRATCH = new ArrayList<>(64);
    private static final List<Candidate> CANDIDATE_SCRATCH = new ArrayList<>(96);

    private static boolean hasScanAnchor;
    private static boolean hadUnloadedChunk;
    private static long lastUnloadedRetryTick = -100L;
    private static double lastScanX;
    private static double lastScanY;
    private static double lastScanZ;

    static {
        for (int i = 0; i < ENTITY_POOL_CAP; i++) {
            ENTITY_POOL[i] = new EntitySample();
        }
    }

    private VoxFoliagePartingService() {
    }

    public static void clear() {
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        RETIRING_SHELLS.clear();
        hasScanAnchor = false;
        hadUnloadedChunk = false;
        lastUnloadedRetryTick = -100L;
    }

    public static void onConfigDisabled(Minecraft mc) {
        if (!ENTRIES.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
            clearWithDirtySections(mc);
        }
    }

    /**
     * Immediately drops entries that became blacklisted or disabled (e.g. {@code moddedCrossBlocks}
     * toggled off) even while singleplayer is paused.
     */
    public static void reconcileConfig(Minecraft mc) {
        if (ENTRIES.isEmpty()) {
            return;
        }
        DIRTY_SCRATCH.clear();
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!allStatesEligible(e.states)) {
                retireEntry(e);
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
            }
        }
        hasScanAnchor = false;
        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }
    }

    public static void clearTextures() {
        clear();
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    private static boolean isEligibleState(BlockState state) {
        return DynamicBlockTargets.isPartableFoliage(state)
                && StaticVoxelShellBuilder.hasCachedPlates(state);
    }

    private static boolean allStatesEligible(BlockState[] states) {
        if (states == null || states.length == 0) {
            return false;
        }
        for (int i = 0; i < states.length; i++) {
            if (!isEligibleState(states[i])) {
                return false;
            }
        }
        return true;
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        if (!RETIRING_SHELLS.isEmpty()) {
            Iterator<RetiringShell> rIt = RETIRING_SHELLS.iterator();
            while (rIt.hasNext()) {
                if (--rIt.next().ttl <= 0) {
                    rIt.remove();
                }
            }
        }

        ReVoxQuality quality = ReVoxEngine.qualityPreset();
        if (quality == ReVoxQuality.OFF || !VoxelSwayConfigState.isFoliagePartingActive()) {
            if (!ENTRIES.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
                clearWithDirtySections(mc);
            }
            return;
        }
        if (mc.player == null) {
            return;
        }

        DIRTY_SCRATCH.clear();
        int maxEntries = maxEntriesFor(quality);
        double px = mc.player.getX();
        double py = mc.player.getY();
        double pz = mc.player.getZ();

        // 1. Per-tick lightweight liveness check (grass cut, flower picked, crop/cane grown, blacklist).
        List<Entry> replacements = null;
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.basePos)) {
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                continue;
            }
            if (e.isSugarCane) {
                SugarCaneColumn col = traceSugarCane(level, e.basePos);
                if (col == null) {
                    it.remove();
                    removeDynamicBlocks(e, DIRTY_SCRATCH);
                    continue;
                }
                if (!col.basePos().equals(e.basePos) || !Arrays.equals(col.states(), e.states)) {
                    removeDynamicBlocks(e, DIRTY_SCRATCH);
                    it.remove();
                    Entry rebuilt = createSugarCaneEntry(mc, level, col, simTick);
                    if (rebuilt != null && !ENTRIES.containsKey(rebuilt.basePos)) {
                        addDynamicBlocks(rebuilt, DIRTY_SCRATCH);
                        if (replacements == null) {
                            replacements = new ArrayList<>();
                        }
                        replacements.add(rebuilt);
                    }
                }
                continue;
            }

            boolean changed = false;
            for (int i = 0; i < e.height; i++) {
                BlockState cur = level.getBlockState(i == 0 ? e.basePos : e.basePos.above(i));
                if (!cur.equals(e.states[i]) || !isEligibleState(cur)) {
                    changed = true;
                    break;
                }
            }
            if (changed) {
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                BlockState curLower = level.getBlockState(e.basePos);
                if (isEligibleState(curLower) && !DynamicBlockTargets.isSugarCane(curLower)) {
                    Entry rebuilt = createEntry(mc, level, e.basePos, curLower, simTick);
                    if (rebuilt != null) {
                        addDynamicBlocks(rebuilt, DIRTY_SCRATCH);
                        if (replacements == null) {
                            replacements = new ArrayList<>();
                        }
                        replacements.add(rebuilt);
                        continue;
                    }
                }
                it.remove();
            }
        }
        if (replacements != null) {
            for (Entry r : replacements) {
                ENTRIES.put(r.basePos, r);
            }
        }

        // 2. Player-centered radius-hysteresis promotion/demotion (stride 1.8B).
        double moveDx = px - lastScanX;
        double moveDy = py - lastScanY;
        double moveDz = pz - lastScanZ;
        boolean unloadedRetryDue = hadUnloadedChunk && (simTick - lastUnloadedRetryTick) >= 5L;
        boolean shouldScan = !hasScanAnchor
                || unloadedRetryDue
                || (moveDx * moveDx + moveDz * moveDz) >= SCAN_STRIDE_SQ
                || Math.abs(moveDy) >= 2.0;

        if (shouldScan) {
            if (unloadedRetryDue) {
                lastUnloadedRetryTick = simTick;
            }
            Iterator<Map.Entry<BlockPos, Entry>> demoteIt = ENTRIES.entrySet().iterator();
            while (demoteIt.hasNext()) {
                Entry e = demoteIt.next().getValue();
                double ex = e.basePos.getX() + 0.5 - px;
                double ez = e.basePos.getZ() + 0.5 - pz;
                int ey = Math.abs(e.basePos.getY() - (int) Math.floor(py));
                if (ex * ex + ez * ez > DEMOTE_RADIUS_SQ || ey > Y_DEMOTE_SPAN) {
                    retireEntry(e);
                    demoteIt.remove();
                    removeDynamicBlocks(e, DIRTY_SCRATCH);
                }
            }

            promoteNearPlayer(mc, level, mc.player, maxEntries, simTick, DIRTY_SCRATCH);

            lastScanX = px;
            lastScanY = py;
            lastScanZ = pz;
            hasScanAnchor = true;
        }

        if (ENTRIES.size() > maxEntries) {
            trimToBudget(mc.player, maxEntries, DIRTY_SCRATCH);
        }

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 3. Collect nearby LivingEntities once, refresh light, and step spring physics.
        collectNearbyEntities(level, mc.player);
        double stepDt = Math.min(0.1, Math.max(0.01, dt));

        for (Entry e : ENTRIES.values()) {
            if (((simTick + e.instanceHash) & 3L) == 0L || e.cachedPackedLight == LightTexture.FULL_BRIGHT) {
                e.cachedPackedLight = level.hasChunkAt(e.basePos)
                        ? LevelRenderer.getLightColor(level, e.basePos)
                        : LightTexture.FULL_BRIGHT;
            }
            double plantX = e.basePos.getX() + 0.5 + e.visualOffset.x;
            double plantY = e.basePos.getY() + (e.height * 0.45);
            double plantZ = e.basePos.getZ() + 0.5 + e.visualOffset.z;

            double targetX = 0.0;
            double targetZ = 0.0;

            // Smooth radial-faded traveling-wave ambient wind (non-shader mode; zero indoors & outside 5.2B).
            if (!VoxelSwayClientRuntime.isIndoorWindless(level, e.basePos)) {
                double hdx = plantX - px;
                double hdz = plantZ - pz;
                double hDistSq = hdx * hdx + hdz * hdz;
                if (hDistSq < WIND_ZERO_RADIUS_SQ) {
                    double hDist = Math.sqrt(hDistSq);
                    double radialFade;
                    if (hDist <= WIND_FULL_RADIUS) {
                        radialFade = 1.0;
                    } else {
                        double u = (hDist - WIND_FULL_RADIUS) / (WIND_ZERO_RADIUS - WIND_FULL_RADIUS);
                        radialFade = 1.0 - (u * u * (3.0 - 2.0 * u));
                    }
                    if (radialFade > 1.0e-3) {
                        float[] wind = VoxelSwayClientRuntime.sampleWind(level, plantX, plantY, plantZ, timeSec);
                        double wMag = Math.hypot(wind[0], wind[2]);
                        if (wMag > 1.0e-3) {
                            double wDirX = wind[0] / wMag;
                            double wDirZ = wind[2] / wMag;
                            double weatherScale = 1.0
                                    + 0.45 * level.getRainLevel(1.0f)
                                    + 0.35 * level.getThunderLevel(1.0f);
                            double wave1 = Math.sin(timeSec * 2.1 + plantX * 0.45 + plantZ * 0.35);
                            double wave2 = Math.sin(timeSec * 1.15 - plantX * 0.22 + plantZ * 0.52);
                            double wave = 0.35 + 0.65 * (0.70 * wave1 + 0.30 * wave2);
                            double baseAmp = e.isSugarCane
                                    ? (0.075 * e.height)
                                    : (0.135 * e.windScale);
                            double sway = baseAmp * weatherScale * radialFade * wave;
                            targetX += wDirX * sway;
                            targetZ += wDirZ * sway;
                        }
                    }
                }
            }

            for (int i = 0; i < entityCount; i++) {
                EntitySample s = ENTITY_POOL[i];
                if (Math.abs(s.y - plantY) > (1.2 + e.height * 0.6)) {
                    continue;
                }
                double rx = plantX - s.x;
                double rz = plantZ - s.z;
                double dSq = rx * rx + rz * rz;
                if (dSq > WAKE_RADIUS_SQ) {
                    continue;
                }
                double weight = (s.moving || s.isPlayer) ? 1.0 : 0.25;
                if (dSq > PARTING_RADIUS_SQ) {
                    continue;
                }
                double dist = Math.sqrt(dSq);
                double falloff = (1.0 - (dist / PARTING_RADIUS)) * weight;
                double invDist = dist > 0.15 ? (1.0 / dist) : (1.0 / 0.15);
                double nx = rx * invDist;
                double nz = rz * invDist;

                double pushX = nx * 0.65;
                double pushZ = nz * 0.65;
                if (s.moving) {
                    double fx = s.vx / s.speed;
                    double fz = s.vz / s.speed;
                    double cross = fx * rz - fz * rx;
                    double sideSign = cross >= 0.0 ? 1.0 : -1.0;
                    double lx = -fz * sideSign;
                    double lz = fx * sideSign;
                    pushX += lx * 0.55;
                    pushZ += lz * 0.55;
                }
                targetX += pushX * falloff;
                targetZ += pushZ * falloff;
            }

            boolean hasPush = Math.abs(targetX) > WAKE_TILT_EPSILON || Math.abs(targetZ) > WAKE_TILT_EPSILON;
            if (e.resting && !hasPush) {
                continue;
            }

            double maxTilt = e.isSugarCane ? Math.min(1.15, 0.34 * e.height) : MAX_TILT;
            double tMag = Math.sqrt(targetX * targetX + targetZ * targetZ);
            if (tMag > maxTilt) {
                double sc = maxTilt / tMag;
                targetX *= sc;
                targetZ *= sc;
            }

            if (hasPush) {
                e.resting = false;
            }

            double ax = SPRING_STIFFNESS * (targetX - e.tiltX) - SPRING_DAMPING * e.velX;
            double az = SPRING_STIFFNESS * (targetZ - e.tiltZ) - SPRING_DAMPING * e.velZ;
            e.velX += ax * stepDt;
            e.velZ += az * stepDt;
            e.tiltX += e.velX * stepDt;
            e.tiltZ += e.velZ * stepDt;

            double tiltMag = Math.sqrt(e.tiltX * e.tiltX + e.tiltZ * e.tiltZ);
            if (tiltMag > maxTilt) {
                double sc = maxTilt / tiltMag;
                e.tiltX *= sc;
                e.tiltZ *= sc;
            }

            if (!hasPush
                    && Math.abs(e.tiltX) < REST_EPSILON && Math.abs(e.tiltZ) < REST_EPSILON
                    && Math.abs(e.velX) < REST_EPSILON && Math.abs(e.velZ) < REST_EPSILON) {
                e.tiltX = 0.0;
                e.tiltZ = 0.0;
                e.velX = 0.0;
                e.velZ = 0.0;
                e.stableTiltX = 0.0;
                e.stableTiltZ = 0.0;
                e.resting = true;
                continue;
            }

            // Hysteresis gate so near-boundary 1/16 steps never flicker.
            if (Math.abs(e.tiltX - e.stableTiltX) >= HYSTERESIS_STEP) {
                e.stableTiltX = Math.rint(e.tiltX * 16.0) / 16.0;
            }
            if (Math.abs(e.tiltZ - e.stableTiltZ) >= HYSTERESIS_STEP) {
                e.stableTiltZ = Math.rint(e.tiltZ * 16.0) / 16.0;
            }
        }
    }

    private static SugarCaneColumn traceSugarCane(ClientLevel level, BlockPos anyPos) {
        BlockState start = level.getBlockState(anyPos);
        if (!DynamicBlockTargets.isSugarCane(start) || !StaticVoxelShellBuilder.hasCachedPlates(start)) {
            return null;
        }
        // Climb to the top of the sugar cane column (bounded safely).
        BlockPos top = anyPos;
        int upSteps = 0;
        while (upSteps < 16) {
            BlockPos next = top.above();
            BlockState ns = level.getBlockState(next);
            if (!DynamicBlockTargets.isSugarCane(ns)) {
                break;
            }
            top = next;
            upSteps++;
        }
        // Collect up to MAX_SUGAR_CANE_BLOCKS (4) downward from the top so >4-tall columns safely
        // animate only their upper 4 blocks while lower blocks stay in static 3D terrain chunks.
        List<BlockState> rev = new ArrayList<>(MAX_SUGAR_CANE_BLOCKS);
        BlockPos cur = top;
        while (rev.size() < MAX_SUGAR_CANE_BLOCKS) {
            BlockState s = level.getBlockState(cur);
            if (!DynamicBlockTargets.isSugarCane(s) || !StaticVoxelShellBuilder.hasCachedPlates(s)) {
                break;
            }
            rev.add(s);
            cur = cur.below();
        }
        if (rev.isEmpty()) {
            return null;
        }
        BlockPos basePos = cur.above().immutable();
        BlockState[] ordered = new BlockState[rev.size()];
        for (int i = 0; i < rev.size(); i++) {
            ordered[i] = rev.get(rev.size() - 1 - i);
        }
        return new SugarCaneColumn(basePos, ordered);
    }

    private static void retireEntry(Entry e) {
        double wx = e.basePos.getX() + e.visualOffset.x;
        double wy = e.basePos.getY() + e.visualOffset.y;
        double wz = e.basePos.getZ() + e.visualOffset.z;
        if (RETIRING_SHELLS.size() >= MAX_RETIRING_SHELLS) {
            RETIRING_SHELLS.remove(0);
        }
        RETIRING_SHELLS.add(new RetiringShell(
                e.states, wx, wy, wz,
                e.tintRgb, e.cachedPackedLight,
                e.resting ? 0.0 : e.stableTiltX,
                e.resting ? 0.0 : e.stableTiltZ));
    }

    private static int maxEntriesFor(ReVoxQuality quality) {
        return switch (quality) {
            case LOW -> 64;
            case STANDARD -> 88;
            case HIGH -> 128;
            case OFF -> 0;
        };
    }

    private static void clearWithDirtySections(Minecraft mc) {
        DIRTY_SCRATCH.clear();
        for (Entry e : ENTRIES.values()) {
            retireEntry(e);
            for (int i = 0; i < e.height; i++) {
                DIRTY_SCRATCH.add(i == 0 ? e.basePos : e.basePos.above(i));
            }
        }
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        hasScanAnchor = false;
        hadUnloadedChunk = false;
        lastUnloadedRetryTick = -100L;
        DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
    }

    private static void trimToBudget(Player player, int maxEntries, List<BlockPos> dirtyOut) {
        List<Entry> sorted = new ArrayList<>(ENTRIES.values());
        sorted.sort((a, b) -> Double.compare(distSqToPlayer(a.basePos, player), distSqToPlayer(b.basePos, player)));
        for (int i = Math.max(0, maxEntries); i < sorted.size(); i++) {
            Entry excess = sorted.get(i);
            if (ENTRIES.remove(excess.basePos, excess)) {
                retireEntry(excess);
                removeDynamicBlocks(excess, dirtyOut);
            }
        }
    }

    private static void promoteNearPlayer(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                          long simTick, List<BlockPos> dirtyOut) {
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        int minX = (int) Math.floor(px - PROMOTE_RADIUS);
        int maxX = (int) Math.ceil(px + PROMOTE_RADIUS);
        int minZ = (int) Math.floor(pz - PROMOTE_RADIUS);
        int maxZ = (int) Math.ceil(pz + PROMOTE_RADIUS);
        int minY = Math.max(level.getMinBuildHeight(), (int) Math.floor(py) - Y_PROMOTE_SPAN);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, (int) Math.floor(py) + Y_PROMOTE_SPAN);

        int minCx = minX >> 4;
        int maxCx = maxX >> 4;
        int minCz = minZ >> 4;
        int maxCz = maxZ >> 4;
        hadUnloadedChunk = false;
        CANDIDATE_SCRATCH.clear();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                ChunkAccess chunk = level.getChunkSource().getChunk(cx, cz, false);
                if (chunk == null) {
                    hadUnloadedChunk = true;
                    continue;
                }
                int chunkX0 = cx << 4;
                int chunkZ0 = cz << 4;
                int lxStart = Math.max(0, minX - chunkX0);
                int lxEnd = Math.min(15, maxX - chunkX0);
                int lzStart = Math.max(0, minZ - chunkZ0);
                int lzEnd = Math.min(15, maxZ - chunkZ0);

                int minSectionY = minY >> 4;
                int maxSectionY = maxY >> 4;
                int chunkMinBuild = chunk.getMinBuildHeight();
                LevelChunkSection[] sections = chunk.getSections();

                for (int sy = minSectionY; sy <= maxSectionY; sy++) {
                    int si = sy - (chunkMinBuild >> 4);
                    if (si < 0 || si >= sections.length) {
                        continue;
                    }
                    LevelChunkSection section = sections[si];
                    if (section == null || section.hasOnlyAir()
                            || !section.maybeHas(DynamicBlockTargets::isPartableFoliage)) {
                        continue;
                    }
                    int secY0 = sy << 4;
                    int lyStart = Math.max(0, minY - secY0);
                    int lyEnd = Math.min(15, maxY - secY0);

                    for (int ly = lyStart; ly <= lyEnd; ly++) {
                        int wy = secY0 + ly;
                        for (int lx = lxStart; lx <= lxEnd; lx++) {
                            int wx = chunkX0 + lx;
                            double dx = (wx + 0.5) - px;
                            for (int lz = lzStart; lz <= lzEnd; lz++) {
                                int wz = chunkZ0 + lz;
                                double dz = (wz + 0.5) - pz;
                                double horizSq = dx * dx + dz * dz;
                                if (horizSq > PROMOTE_RADIUS_SQ) {
                                    continue;
                                }
                                BlockState state = section.getBlockState(lx, ly, lz);
                                if (!isEligibleState(state)) {
                                    continue;
                                }
                                if (DynamicBlockTargets.isDoublePlant(state)
                                        && state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                                        && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF)
                                                == DoubleBlockHalf.UPPER) {
                                    continue;
                                }
                                pos.set(wx, wy, wz);
                                if (DYNAMIC_BLOCKS.contains(pos) || ENTRIES.containsKey(pos)) {
                                    continue;
                                }
                                double dy = (wy + 0.5) - py;
                                CANDIDATE_SCRATCH.add(new Candidate(pos.immutable(), state, horizSq + dy * dy));
                            }
                        }
                    }
                }
            }
        }

        if (CANDIDATE_SCRATCH.isEmpty()) {
            return;
        }
        CANDIDATE_SCRATCH.sort(Comparator.comparingDouble(Candidate::distSq));

        int evictions = 0;
        for (int i = 0; i < CANDIDATE_SCRATCH.size(); i++) {
            Candidate c = CANDIDATE_SCRATCH.get(i);
            if (DYNAMIC_BLOCKS.contains(c.pos()) || ENTRIES.containsKey(c.pos())) {
                continue;
            }
            // Validate candidate before evicting any existing entry (e.g. pitcher plant upper pod).
            Entry entry = createEntry(mc, level, c.pos(), c.state(), simTick);
            if (entry == null || ENTRIES.containsKey(entry.basePos)) {
                continue;
            }
            if (ENTRIES.size() >= maxEntries) {
                Entry farthest = null;
                double farthestDistSq = -1.0;
                for (Entry existing : ENTRIES.values()) {
                    double d = distSqToPlayer(existing.basePos, player);
                    boolean outsidePromote = d > PROMOTE_RADIUS_SQ;
                    if (!outsidePromote && (evictions >= MAX_EVICTIONS_PER_TICK
                            || simTick - existing.createdTick < EVICT_GRACE_TICKS)) {
                        continue;
                    }
                    if (d > farthestDistSq) {
                        farthestDistSq = d;
                        farthest = existing;
                    }
                }
                boolean farthestOutside = farthest != null && farthestDistSq > PROMOTE_RADIUS_SQ;
                if (farthest == null || (!farthestOutside
                        && Math.sqrt(farthestDistSq) - Math.sqrt(c.distSq()) < EVICT_MARGIN_BLOCKS)) {
                    break;
                }
                if (ENTRIES.remove(farthest.basePos, farthest)) {
                    evictions++;
                    retireEntry(farthest);
                    removeDynamicBlocks(farthest, dirtyOut);
                }
            }
            ENTRIES.put(entry.basePos, entry);
            addDynamicBlocks(entry, dirtyOut);
        }
    }

    private static Entry createEntry(Minecraft mc, ClientLevel level, BlockPos basePos,
                                     BlockState lowerState, long simTick) {
        if (!isEligibleState(lowerState)) {
            return null;
        }
        if (DynamicBlockTargets.isSugarCane(lowerState)) {
            SugarCaneColumn col = traceSugarCane(level, basePos);
            if (col == null || ENTRIES.containsKey(col.basePos())) {
                return null;
            }
            return createSugarCaneEntry(mc, level, col, simTick);
        }
        BlockState[] states;
        if (DynamicBlockTargets.isDoublePlant(lowerState)) {
            BlockState candidate = level.getBlockState(basePos.above());
            if (!candidate.is(lowerState.getBlock()) || !isEligibleState(candidate)) {
                return null;
            }
            states = new BlockState[] { lowerState, candidate };
        } else {
            states = new BlockState[] { lowerState };
        }
        int tintRgb = mc.getBlockColors().getColor(lowerState, level, basePos, 0);
        Vec3 offset = lowerState.getOffset(level, basePos);
        float windScale = DynamicBlockTargets.isStiffPlant(lowerState) ? STIFF_WIND_SCALE : 1.0f;
        Entry e = new Entry(basePos, states, false, windScale, tintRgb, offset, simTick);
        e.cachedPackedLight = level.hasChunkAt(basePos)
                ? LevelRenderer.getLightColor(level, basePos)
                : LightTexture.FULL_BRIGHT;
        return e;
    }

    private static Entry createSugarCaneEntry(Minecraft mc, ClientLevel level, SugarCaneColumn col, long simTick) {
        BlockPos basePos = col.basePos();
        BlockState baseState = col.states()[0];
        int tintRgb = mc.getBlockColors().getColor(baseState, level, basePos, 0);
        Entry e = new Entry(basePos, col.states(), true, 1.0f, tintRgb, Vec3.ZERO, simTick);
        e.cachedPackedLight = level.hasChunkAt(basePos)
                ? LevelRenderer.getLightColor(level, basePos)
                : LightTexture.FULL_BRIGHT;
        return e;
    }

    private static void addDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        for (int i = 0; i < e.height; i++) {
            BlockPos p = (i == 0) ? e.basePos : e.basePos.above(i);
            DYNAMIC_BLOCKS.add(p);
            dirtyOut.add(p);
        }
    }

    private static void removeDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        for (int i = 0; i < e.height; i++) {
            BlockPos p = (i == 0) ? e.basePos : e.basePos.above(i);
            DYNAMIC_BLOCKS.remove(p);
            dirtyOut.add(p);
        }
    }

    private static void collectNearbyEntities(ClientLevel level, Player player) {
        entityCount = 0;
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        double maxRangeSq = 12.0 * 12.0;
        for (Entity entity : level.entitiesForRendering()) {
            if (entityCount >= ENTITY_POOL_CAP) {
                break;
            }
            if (!(entity instanceof LivingEntity living) || living.isRemoved()) {
                continue;
            }
            double dx = living.getX() - px;
            double dy = living.getY() - py;
            double dz = living.getZ() - pz;
            if (dx * dx + dy * dy + dz * dz > maxRangeSq) {
                continue;
            }
            EntitySample sample = ENTITY_POOL[entityCount++];
            sample.x = living.getX();
            sample.y = living.getY() + living.getBbHeight() * 0.35;
            sample.z = living.getZ();
            sample.vx = living.getX() - living.xo;
            sample.vz = living.getZ() - living.zo;
            sample.speed = Math.sqrt(sample.vx * sample.vx + sample.vz * sample.vz);
            sample.moving = sample.speed > 0.01;
            sample.isPlayer = (living == player);
        }
    }

    private static boolean isCameraInsidePlant(float offX, float offY, float offZ, int height) {
        return Math.abs(offX + 0.5f) < 0.65f
                && Math.abs(offZ + 0.5f) < 0.65f
                && offY < 0.30f
                && (offY + height) > -0.30f;
    }

    /**
     * Renders both resting promoted plants and actively parting 16-band staircase plants (plus
     * retiring overlap shells) into the shared single-atlas {@link ShellBatch}.
     */
    public static void renderShells(ShellBatch batch, Vec3 camPos,
                                    float lookX, float lookY, float lookZ, boolean cullBehind) {
        boolean active = VoxelSwayConfigState.isFoliagePartingActive();
        if ((!active || ENTRIES.isEmpty()) && RETIRING_SHELLS.isEmpty()) {
            return;
        }
        double maxDistSq = batch.shadowPass ? (12.0 * 12.0) : (14.0 * 14.0);

        if (active) {
            for (Entry e : ENTRIES.values()) {
                float offX = (float) (e.basePos.getX() + e.visualOffset.x - camPos.x);
                float offY = (float) (e.basePos.getY() + e.visualOffset.y - camPos.y);
                float offZ = (float) (e.basePos.getZ() + e.visualOffset.z - camPos.z);
                float midY = e.height * 0.5f;
                float radius = e.height * 0.5f + 0.75f;
                if (!isVisible(offX + 0.5f, offY + midY, offZ + 0.5f, radius, maxDistSq,
                        lookX, lookY, lookZ, cullBehind)) {
                    continue;
                }
                boolean camInside = !batch.shadowPass && isCameraInsidePlant(offX, offY, offZ, e.height);
                emitPlant(batch, e.states, offX, offY, offZ,
                        e.resting ? 0.0 : e.stableTiltX,
                        e.resting ? 0.0 : e.stableTiltZ,
                        e.tintRgb, e.cachedPackedLight, camInside);
            }
        }

        for (int i = 0; i < RETIRING_SHELLS.size(); i++) {
            RetiringShell r = RETIRING_SHELLS.get(i);
            float offX = (float) (r.wx - camPos.x);
            float offY = (float) (r.wy - camPos.y);
            float offZ = (float) (r.wz - camPos.z);
            if (offX * offX + offY * offY + offZ * offZ > maxDistSq) {
                continue;
            }
            boolean camInside = !batch.shadowPass && isCameraInsidePlant(offX, offY, offZ, r.states.length);
            emitPlant(batch, r.states, offX, offY, offZ,
                    r.tiltX, r.tiltZ, r.tintRgb, r.packedLight, camInside);
        }
    }

    private static void emitPlant(ShellBatch batch, BlockState[] states,
                                  float offX, float offY, float offZ,
                                  double tiltX, double tiltZ,
                                  int tintRgb, int packedLight, boolean camInside) {
        int len = states.length;
        if (len > 1) {
            double magSq = tiltX * tiltX + tiltZ * tiltZ;
            float yComp = (float) Math.sqrt(Math.max(0.55, 1.0 - (0.30 / len) * magSq));
            for (int i = 0; i < len; i++) {
                StackedShellRenderer.emitSteppedSegment(batch, states[i], offX, offY, offZ,
                        tiltX, tiltZ, yComp, i, len, false, false, tintRgb, packedLight, camInside);
            }
        } else {
            StackedShellRenderer.emitSteppedSingle(batch, states[0], offX, offY, offZ,
                    tiltX, tiltZ, tintRgb, packedLight, camInside);
        }
    }

    private static boolean isVisible(float cx, float cy, float cz, float boundRadius, double maxDistSq,
                                     float lookX, float lookY, float lookZ, boolean cullBehind) {
        double distSq = (double) cx * cx + (double) cy * cy + (double) cz * cz;
        double maxR = Math.sqrt(maxDistSq) + boundRadius;
        if (distSq > maxR * maxR) {
            return false;
        }
        if (cullBehind) {
            double nearGuard = boundRadius + 2.5;
            if (distSq > nearGuard * nearGuard) {
                double dot = cx * lookX + cy * lookY + cz * lookZ;
                if (dot < -0.25 * Math.sqrt(distSq) - boundRadius) {
                    return false;
                }
            }
        }
        return true;
    }

    private static double distSqToPlayer(BlockPos pos, Player player) {
        double dx = (pos.getX() + 0.5) - player.getX();
        double dy = (pos.getY() + 0.5) - player.getY();
        double dz = (pos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
