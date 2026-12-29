package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime.WorldPassBatch;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Near-player grass, flower, and crop parting with a player-centered radius-hysteresis promotion
 * ring ({@code R_PROMOTE = 4.6B}, {@code R_DEMOTE = 7.2B}, scan stride {@code 2.0B}).
 *
 * <p>Because {@code R_PROMOTE - SCAN_STRIDE = 2.6B > WAKE_RADIUS (2.4B)}, every plant within
 * parting reach is guaranteed promoted even in 100%-dense meadows or wheat fields, while the
 * {@code 2.6B} demotion hysteresis and {@code 2.0B} stride eliminate per-step rebuild spikes.
 * Resting plants share a quantized LRU-cached rest mesh and skip simulation until a
 * {@link LivingEntity} approaches within {@code 2.4B}.</p>
 */
public final class VoxFoliagePartingService {

    private static final double PROMOTE_RADIUS = 4.6;
    private static final double DEMOTE_RADIUS = 7.2;
    private static final double PROMOTE_RADIUS_SQ = PROMOTE_RADIUS * PROMOTE_RADIUS;
    private static final double DEMOTE_RADIUS_SQ = DEMOTE_RADIUS * DEMOTE_RADIUS;
    private static final double SCAN_STRIDE = 2.0;
    private static final double SCAN_STRIDE_SQ = SCAN_STRIDE * SCAN_STRIDE;
    private static final int Y_PROMOTE_SPAN = 3;
    private static final int Y_DEMOTE_SPAN = 5;
    private static final double PARTING_RADIUS = 2.2;
    private static final double WAKE_RADIUS = 2.4;
    private static final double PARTING_RADIUS_SQ = PARTING_RADIUS * PARTING_RADIUS;
    private static final double WAKE_RADIUS_SQ = WAKE_RADIUS * WAKE_RADIUS;
    private static final double MAX_TILT = 0.68;
    private static final double SPRING_STIFFNESS = 28.0;
    private static final double SPRING_DAMPING = 6.5;
    private static final double REST_EPSILON = 0.01;
    private static final double REMESH_STEP_SQ = (0.65 / 16.0) * (0.65 / 16.0);
    private static final int MAX_REST_CACHE_SIZE = 256;
    private static final double EVICT_MARGIN_BLOCKS = 2.5;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 4;
    private static final int ENTITY_POOL_CAP = 32;

    private record RestKey(BlockState lower, BlockState upper, int quantizedTint) {
    }

    private record RestPair(BakedVoxelMesh color, BakedVoxelMesh shadow) {
    }

    private record Candidate(BlockPos pos, BlockState state, double distSq) {
    }

    private static final class EntitySample {
        double x, y, z, vx, vz, speed;
        boolean moving;
        boolean isPlayer;
    }

    private static final class Entry {
        final BlockPos basePos;
        final BlockState lowerState;
        final BlockState upperState;
        final boolean isTall;
        final boolean isCrop;
        final boolean rotate45;
        final int tintRgb;
        final Vec3 visualOffset;
        final RestPair restPair;
        final long createdTick;
        final int instanceHash;
        int cachedPackedLight = LightTexture.FULL_BRIGHT;
        BakedVoxelMesh activeColor;
        BakedVoxelMesh activeShadow;
        double tiltX;
        double tiltZ;
        double velX;
        double velZ;
        double meshedTiltX;
        double meshedTiltZ;
        boolean resting = true;
        boolean activeMeshedOnce;

        Entry(BlockPos basePos, BlockState lowerState, BlockState upperState,
              int tintRgb, Vec3 visualOffset, RestPair restPair, long createdTick) {
            this.basePos = basePos;
            this.lowerState = lowerState;
            this.upperState = upperState;
            this.isTall = upperState != null;
            this.isCrop = DynamicBlockTargets.isCrop(lowerState);
            this.rotate45 = !this.isCrop && !lowerState.is(Blocks.SUNFLOWER);
            this.tintRgb = tintRgb;
            this.visualOffset = visualOffset;
            this.restPair = restPair;
            this.createdTick = createdTick;
            this.instanceHash = basePos.hashCode();
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final Map<RestKey, RestPair> REST_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<RestKey, RestPair> eldest) {
                    return size() > MAX_REST_CACHE_SIZE;
                }
            });
    private static final VoxelField SCRATCH_FIELD = new VoxelField();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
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
        REST_CACHE.clear();
        hasScanAnchor = false;
        hadUnloadedChunk = false;
    }

    public static void onConfigDisabled(Minecraft mc) {
        if (!ENTRIES.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
            clearWithDirtySections(mc);
        }
    }

    public static void clearTextures() {
        REST_CACHE.clear();
        clear();
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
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

        // 1. Per-tick lightweight liveness check (grass cut, flower picked, crop harvested/grown).
        List<Entry> replacements = null;
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.basePos)) {
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                continue;
            }
            BlockState curLower = level.getBlockState(e.basePos);
            BlockState curUpper = e.isTall ? level.getBlockState(e.basePos.above()) : null;
            boolean lowerChanged = !curLower.equals(e.lowerState);
            boolean upperChanged = e.isTall && !curUpper.equals(e.upperState);
            if (lowerChanged || upperChanged) {
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                if (DynamicBlockTargets.isPartableFoliage(curLower)) {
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

        // 2. Player-centered radius-hysteresis promotion/demotion (stride 2.0B, or retry when chunks finish loading).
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
            // Demote entries outside the wide 7.2B hysteresis radius (with retiring overlap so zero vanish).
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

            // Collect nearby candidates within R_PROMOTE = 4.6B, sort nearest-first, then create winners only.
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

        // 3. Collect nearby LivingEntities once, then refresh light + simulate non-resting/proximal entries.
        collectNearbyEntities(level, mc.player);
        double stepDt = Math.min(0.1, Math.max(0.01, dt));

        for (Entry e : ENTRIES.values()) {
            if (((simTick + e.instanceHash) & 3L) == 0L || e.cachedPackedLight == LightTexture.FULL_BRIGHT) {
                e.cachedPackedLight = level.hasChunkAt(e.basePos)
                        ? LevelRenderer.getLightColor(level, e.basePos)
                        : LightTexture.FULL_BRIGHT;
            }
            double plantX = e.basePos.getX() + 0.5 + e.visualOffset.x;
            double plantY = e.basePos.getY() + (e.isTall ? 0.9 : 0.45);
            double plantZ = e.basePos.getZ() + 0.5 + e.visualOffset.z;

            double targetX = 0.0;
            double targetZ = 0.0;
            boolean entityNear = false;

            for (int i = 0; i < entityCount; i++) {
                EntitySample s = ENTITY_POOL[i];
                if (Math.abs(s.y - plantY) > 1.8) {
                    continue;
                }
                double rx = plantX - s.x;
                double rz = plantZ - s.z;
                double dSq = rx * rx + rz * rz;
                if (dSq > WAKE_RADIUS_SQ) {
                    continue;
                }
                // Stationary non-player entities gently nudge only when very close; moving entities & players part fully.
                double weight = (s.moving || s.isPlayer) ? 1.0 : 0.25;
                entityNear = true;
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

            if (e.resting && !entityNear) {
                continue;
            }

            double tMag = Math.sqrt(targetX * targetX + targetZ * targetZ);
            if (tMag > MAX_TILT) {
                double sc = MAX_TILT / tMag;
                targetX *= sc;
                targetZ *= sc;
            }

            if (entityNear || Math.abs(targetX) > 1e-4 || Math.abs(targetZ) > 1e-4) {
                e.resting = false;
            }

            double ax = SPRING_STIFFNESS * (targetX - e.tiltX) - SPRING_DAMPING * e.velX;
            double az = SPRING_STIFFNESS * (targetZ - e.tiltZ) - SPRING_DAMPING * e.velZ;
            e.velX += ax * stepDt;
            e.velZ += az * stepDt;
            e.tiltX += e.velX * stepDt;
            e.tiltZ += e.velZ * stepDt;

            double tiltMag = Math.sqrt(e.tiltX * e.tiltX + e.tiltZ * e.tiltZ);
            if (tiltMag > MAX_TILT) {
                double sc = MAX_TILT / tiltMag;
                e.tiltX *= sc;
                e.tiltZ *= sc;
            }

            if (!entityNear
                    && Math.abs(e.tiltX) < REST_EPSILON && Math.abs(e.tiltZ) < REST_EPSILON
                    && Math.abs(e.velX) < REST_EPSILON && Math.abs(e.velZ) < REST_EPSILON) {
                e.tiltX = 0.0;
                e.tiltZ = 0.0;
                e.velX = 0.0;
                e.velZ = 0.0;
                e.resting = true;
                e.activeMeshedOnce = false;
                continue;
            }

            double dx = e.tiltX - e.meshedTiltX;
            double dz = e.tiltZ - e.meshedTiltZ;
            if (!e.activeMeshedOnce || dx * dx + dz * dz > REMESH_STEP_SQ) {
                if (e.activeColor == null) {
                    e.activeColor = new BakedVoxelMesh(128);
                    e.activeShadow = new BakedVoxelMesh(64);
                }
                bakeFoliageMesh(e.lowerState, e.upperState, e.tintRgb, e.isCrop,
                        e.tiltX, e.tiltZ, e.activeColor, e.activeShadow);
                e.meshedTiltX = e.tiltX;
                e.meshedTiltZ = e.tiltZ;
                e.activeMeshedOnce = true;
            }
        }
    }

    private static void retireEntry(Entry e) {
        BakedVoxelMesh color = (e.resting || !e.activeMeshedOnce) ? e.restPair.color() : e.activeColor;
        BakedVoxelMesh shadow = (e.resting || !e.activeMeshedOnce) ? e.restPair.shadow() : e.activeShadow;
        float midY = e.isTall ? 1.0f : 0.5f;
        float radius = e.isTall ? 1.5f : 1.0f;
        DynamicBlockRegistry.retireSingle(color, shadow,
                e.basePos.getX() + e.visualOffset.x,
                e.basePos.getY() + e.visualOffset.y,
                e.basePos.getZ() + e.visualOffset.z,
                midY, radius, e.cachedPackedLight, false, e.rotate45);
    }

    private static int maxEntriesFor(ReVoxQuality quality) {
        return switch (quality) {
            case LOW -> 72;
            case STANDARD -> 96;
            case HIGH -> 128;
            case OFF -> 0;
        };
    }

    private static void clearWithDirtySections(Minecraft mc) {
        DIRTY_SCRATCH.clear();
        for (Entry e : ENTRIES.values()) {
            retireEntry(e);
            DIRTY_SCRATCH.add(e.basePos);
            if (e.isTall) {
                DIRTY_SCRATCH.add(e.basePos.above());
            }
        }
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        REST_CACHE.clear();
        hasScanAnchor = false;
        hadUnloadedChunk = false;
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
                                if (!DynamicBlockTargets.isPartableFoliage(state)) {
                                    continue;
                                }
                                if (DynamicBlockTargets.isDoublePlant(state)
                                        && state.hasProperty(DoublePlantBlock.HALF)
                                        && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER) {
                                    continue;
                                }
                                pos.set(wx, wy, wz);
                                if (ENTRIES.containsKey(pos)) {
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
            if (ENTRIES.size() >= maxEntries) {
                Entry farthest = null;
                double farthestDistSq = -1.0;
                for (Entry existing : ENTRIES.values()) {
                    double d = distSqToPlayer(existing.basePos, player);
                    // Entries already past PROMOTE_RADIUS can be evicted immediately to keep dense
                    // ahead-of-player meadow/wheat rows fully promoted without grace-period stalls.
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
            Entry entry = createEntry(mc, level, c.pos(), c.state(), simTick);
            if (entry != null) {
                ENTRIES.put(c.pos(), entry);
                addDynamicBlocks(entry, dirtyOut);
            }
        }
    }

    private static Entry createEntry(Minecraft mc, ClientLevel level, BlockPos basePos,
                                     BlockState lowerState, long simTick) {
        BlockState upperState = null;
        if (DynamicBlockTargets.isDoublePlant(lowerState)) {
            BlockState candidate = level.getBlockState(basePos.above());
            if (!candidate.is(lowerState.getBlock())) {
                return null;
            }
            upperState = candidate;
        }
        int tintRgb = mc.getBlockColors().getColor(lowerState, level, basePos, 0);
        Vec3 offset = lowerState.getOffset(level, basePos);
        RestPair restPair = getOrBuildRestMesh(lowerState, upperState, tintRgb);
        Entry e = new Entry(basePos, lowerState, upperState, tintRgb, offset, restPair, simTick);
        e.cachedPackedLight = level.hasChunkAt(basePos)
                ? LevelRenderer.getLightColor(level, basePos)
                : LightTexture.FULL_BRIGHT;
        return e;
    }

    private static RestPair getOrBuildRestMesh(BlockState lowerState, BlockState upperState, int tintRgb) {
        int qTint = tintRgb == -1 ? -1 : (tintRgb & 0xF0F0F0);
        RestKey key = new RestKey(lowerState, upperState, qTint);
        RestPair cached = REST_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        BakedVoxelMesh color = new BakedVoxelMesh(128);
        BakedVoxelMesh shadow = new BakedVoxelMesh(64);
        bakeFoliageMesh(lowerState, upperState, tintRgb, DynamicBlockTargets.isCrop(lowerState),
                0.0, 0.0, color, shadow);
        RestPair pair = new RestPair(color, shadow);
        REST_CACHE.put(key, pair);
        return pair;
    }

    private static void bakeFoliageMesh(
            BlockState lowerState,
            BlockState upperState,
            int tintRgb,
            boolean isCrop,
            double worldTiltX,
            double worldTiltZ,
            BakedVoxelMesh colorOut,
            BakedVoxelMesh shadowOut
    ) {
        boolean rot45 = !isCrop && !lowerState.is(Blocks.SUNFLOWER);
        double tiltX = rot45 ? (worldTiltX - worldTiltZ) * VoxelSwayClientRuntime.INV_SQRT2 : worldTiltX;
        double tiltZ = rot45 ? (worldTiltX + worldTiltZ) * VoxelSwayClientRuntime.INV_SQRT2 : worldTiltZ;
        int originVx = tiltX >= 0.0 ? -2 : (int) Math.floor(tiltX * 16.0) - 2;
        int originVz = tiltZ >= 0.0 ? -2 : (int) Math.floor(tiltZ * 16.0) - 2;
        SCRATCH_FIELD.reset(originVx, -2, originVz);
        if (isCrop) {
            int[] tex16 = PlantTextureCache.getTexture16(lowerState);
            PlantTextureCache.rasterizeCropPlant(SCRATCH_FIELD, tex16, tintRgb, tiltX, tiltZ);
        } else if (upperState != null) {
            int[] lowerTex = PlantTextureCache.getTexture16(lowerState);
            double midX = tiltX * 0.38;
            double midZ = tiltZ * 0.38;
            double lowerTiltSq = midX * midX + midZ * midZ;
            double lowerYScale = Math.sqrt(Math.max(0.35, 1.0 - 0.55 * lowerTiltSq));
            PlantTextureCache.rasterizeCrossPlant(
                    SCRATCH_FIELD, lowerTex, tintRgb, 0.0, 0.0, 0.0, midX, midZ, false, false);
            if (lowerState.is(Blocks.SUNFLOWER)) {
                PlantTextureCache.rasterizeSunflowerUpper(
                        SCRATCH_FIELD, midX, lowerYScale, midZ, tiltX * 0.62, tiltZ * 0.62);
            } else {
                int[] upperTex = PlantTextureCache.getTexture16(upperState);
                PlantTextureCache.rasterizeCrossPlant(
                        SCRATCH_FIELD, upperTex, tintRgb, midX, lowerYScale, midZ,
                        tiltX * 0.62, tiltZ * 0.62, false, false);
            }
        } else {
            int[] tex16 = PlantTextureCache.getTexture16(lowerState);
            PlantTextureCache.rasterizeCrossPlant(
                    SCRATCH_FIELD, tex16, tintRgb, 0.0, 0.0, 0.0, tiltX, tiltZ, false, false);
        }
        VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, colorOut, shadowOut);
    }

    private static void addDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        DYNAMIC_BLOCKS.add(e.basePos);
        dirtyOut.add(e.basePos);
        if (e.isTall) {
            BlockPos above = e.basePos.above();
            DYNAMIC_BLOCKS.add(above);
            dirtyOut.add(above);
        }
    }

    private static void removeDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        DYNAMIC_BLOCKS.remove(e.basePos);
        dirtyOut.add(e.basePos);
        if (e.isTall) {
            BlockPos above = e.basePos.above();
            DYNAMIC_BLOCKS.remove(above);
            dirtyOut.add(above);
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

    public static void render(WorldPassBatch batch) {
        // Ground foliage skips Iris shadow pass to keep shader frame-time lean.
        if (batch.shadowPass || !VoxelSwayConfigState.isFoliagePartingActive()
                || ENTRIES.isEmpty()) {
            return;
        }
        double maxDistSq = 12.0 * 12.0;
        double guaranteedSq = 4.6 * 4.6;
        for (Entry e : ENTRIES.values()) {
            BakedVoxelMesh mesh = (e.resting || !e.activeMeshedOnce) ? e.restPair.color() : e.activeColor;
            if (mesh == null || mesh.quadCount() <= 0) {
                continue;
            }
            float offX = (float) (e.basePos.getX() + e.visualOffset.x - batch.camPos.x);
            float offY = (float) (e.basePos.getY() + e.visualOffset.y - batch.camPos.y);
            float offZ = (float) (e.basePos.getZ() + e.visualOffset.z - batch.camPos.z);
            float midY = e.isTall ? 1.0f : 0.5f;
            float radius = e.isTall ? 1.5f : 1.0f;
            if (!batch.isVisible(offX + 0.5f, offY + midY, offZ + 0.5f, radius, maxDistSq)) {
                continue;
            }
            double distSq = (double) offX * offX + (double) offY * offY + (double) offZ * offZ;
            if (distSq <= guaranteedSq) {
                batch.submitForce(mesh, e.cachedPackedLight, offX, offY, offZ, e.rotate45);
            } else if (batch.hasServiceBudget()) {
                if (e.rotate45) {
                    batch.submitRotated45(mesh, e.cachedPackedLight, offX, offY, offZ);
                } else {
                    batch.submit(mesh, e.cachedPackedLight, offX, offY, offZ);
                }
            }
        }
    }

    private static double distSqToPlayer(BlockPos pos, Player player) {
        double dx = (pos.getX() + 0.5) - player.getX();
        double dy = (pos.getY() + 0.5) - player.getY();
        double dz = (pos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
