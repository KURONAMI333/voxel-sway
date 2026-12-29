package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime.WorldPassBatch;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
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
 * ring ({@code R_PROMOTE = 4.4B}, {@code R_DEMOTE = 6.4B}, scan stride {@code 1.8B}).
 *
 * <p>Untouched resting plants render as vanilla-identical 2-quad cutout crosses (4 quads for
 * {@code #} crops) grouped by block texture so there is zero visual seam at the promotion ring and
 * near-zero GPU cost; the instant a {@link LivingEntity} approaches within {@code 2.4B}, the plant
 * switches smoothly into a 1/16 3D voxel mesh that parts radially/tangentially and springs back
 * over 0.6..0.9s.</p>
 */
public final class VoxFoliagePartingService {

    private static final double PROMOTE_RADIUS = 4.4;
    private static final double DEMOTE_RADIUS = 6.4;
    private static final double PROMOTE_RADIUS_SQ = PROMOTE_RADIUS * PROMOTE_RADIUS;
    private static final double DEMOTE_RADIUS_SQ = DEMOTE_RADIUS * DEMOTE_RADIUS;
    private static final double SCAN_STRIDE = 1.8;
    private static final double SCAN_STRIDE_SQ = SCAN_STRIDE * SCAN_STRIDE;
    private static final int Y_PROMOTE_SPAN = 3;
    private static final int Y_DEMOTE_SPAN = 5;
    private static final double PARTING_RADIUS = 1.75;
    private static final double WAKE_RADIUS = 1.85;
    private static final double PARTING_RADIUS_SQ = PARTING_RADIUS * PARTING_RADIUS;
    private static final double WAKE_RADIUS_SQ = WAKE_RADIUS * WAKE_RADIUS;
    private static final double MAX_TILT = 0.68;
    private static final double SPRING_STIFFNESS = 34.0;
    private static final double SPRING_DAMPING = 7.4;
    private static final double WAKE_TILT_EPSILON = 0.025;
    private static final double REST_EPSILON = 0.01;
    private static final double REMESH_STEP_SQ = (0.65 / 16.0) * (0.65 / 16.0);
    private static final int MAX_REST_CACHE_SIZE = 64;
    private static final double EVICT_MARGIN_BLOCKS = 2.5;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 4;
    private static final int ENTITY_POOL_CAP = 32;
    private static final int MAX_RETIRING_CUTOUTS = 256;
    // Vanilla cross.json spans [0.8..15.2]/16 with rescale:true (x sqrt(2) after 45 deg rot) => [0.05..0.95].
    private static final float CROSS_MIN = 0.05f;
    private static final float CROSS_MAX = 0.95f;
    private static final float CROP_Y0 = -1.0f / 16.0f;
    private static final float CROP_Y1 = 15.0f / 16.0f;

    private record RestKey(BlockState lower, BlockState upper, int quantizedTint) {
    }

    private record RestPair(BakedVoxelMesh color, BakedVoxelMesh shadow) {
    }

    private record Candidate(BlockPos pos, BlockState state, double distSq) {
    }

    private static final class CutoutDraw {
        ResourceLocation tex;
        float offX;
        float offY;
        float offZ;
        int tintRgb;
        int packedLight;
        boolean isCrop;
    }

    private static final class RetiringCutout {
        final ResourceLocation lowerTex;
        final ResourceLocation upperTex;
        final double wx;
        final double wy;
        final double wz;
        final int tintRgb;
        final int packedLight;
        final boolean isCrop;
        int ttl = DynamicBlockRegistry.RETIRE_TTL_TICKS;

        RetiringCutout(ResourceLocation lowerTex, ResourceLocation upperTex,
                       double wx, double wy, double wz, int tintRgb, int packedLight, boolean isCrop) {
            this.lowerTex = lowerTex;
            this.upperTex = upperTex;
            this.wx = wx;
            this.wy = wy;
            this.wz = wz;
            this.tintRgb = tintRgb;
            this.packedLight = packedLight;
            this.isCrop = isCrop;
        }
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
        final ResourceLocation lowerTex;
        final ResourceLocation upperTex;
        final boolean isTall;
        final boolean isCrop;
        final boolean isSunflower;
        final boolean rotate45;
        final int tintRgb;
        final Vec3 visualOffset;
        final RestPair sunflowerRest;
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
              int tintRgb, Vec3 visualOffset, RestPair sunflowerRest, long createdTick) {
            this.basePos = basePos;
            this.lowerState = lowerState;
            this.upperState = upperState;
            this.lowerTex = PlantTextureCache.resolveBlockTexture(lowerState);
            this.upperTex = upperState != null ? PlantTextureCache.resolveBlockTexture(upperState) : null;
            this.isTall = upperState != null;
            this.isCrop = DynamicBlockTargets.isCrop(lowerState);
            this.isSunflower = lowerState.is(Blocks.SUNFLOWER);
            this.rotate45 = !this.isCrop && !this.isSunflower;
            this.tintRgb = tintRgb;
            this.visualOffset = visualOffset;
            this.sunflowerRest = sunflowerRest;
            this.createdTick = createdTick;
            this.instanceHash = basePos.hashCode();
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final Map<RestKey, RestPair> SUNFLOWER_REST_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<RestKey, RestPair> eldest) {
                    return size() > MAX_REST_CACHE_SIZE;
                }
            });
    private static final List<RetiringCutout> RETIRING_CUTOUTS = new ArrayList<>(64);
    private static final Map<ResourceLocation, List<CutoutDraw>> CUTOUT_BUCKETS = new HashMap<>(16);
    private static final List<CutoutDraw> CUTOUT_POOL = new ArrayList<>(256);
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
        SUNFLOWER_REST_CACHE.clear();
        RETIRING_CUTOUTS.clear();
        hasScanAnchor = false;
        hadUnloadedChunk = false;
        lastUnloadedRetryTick = -100L;
    }

    public static void onConfigDisabled(Minecraft mc) {
        if (!ENTRIES.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
            clearWithDirtySections(mc);
        }
    }

    public static void clearTextures() {
        SUNFLOWER_REST_CACHE.clear();
        clear();
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        if (!RETIRING_CUTOUTS.isEmpty()) {
            Iterator<RetiringCutout> rIt = RETIRING_CUTOUTS.iterator();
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

        // 2. Player-centered radius-hysteresis promotion/demotion (stride 1.8B, 5-tick retry on unloaded).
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

            boolean hasPush = Math.abs(targetX) > WAKE_TILT_EPSILON || Math.abs(targetZ) > WAKE_TILT_EPSILON;
            if (e.resting && !hasPush) {
                continue;
            }

            double tMag = Math.sqrt(targetX * targetX + targetZ * targetZ);
            if (tMag > MAX_TILT) {
                double sc = MAX_TILT / tMag;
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
            if (tiltMag > MAX_TILT) {
                double sc = MAX_TILT / tiltMag;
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
        double wx = e.basePos.getX() + e.visualOffset.x;
        double wy = e.basePos.getY() + e.visualOffset.y;
        double wz = e.basePos.getZ() + e.visualOffset.z;
        if (!e.resting && e.activeMeshedOnce) {
            float midY = e.isTall ? 1.0f : 0.5f;
            float radius = e.isTall ? 1.5f : 1.0f;
            DynamicBlockRegistry.retireSingle(e.activeColor, e.activeShadow,
                    wx, wy, wz, midY, radius, e.cachedPackedLight, false, e.rotate45);
            return;
        }
        if (e.isSunflower && e.sunflowerRest != null) {
            DynamicBlockRegistry.retireSingle(e.sunflowerRest.color(), e.sunflowerRest.shadow(),
                    wx, wy, wz, 1.0f, 1.5f, e.cachedPackedLight, false, false);
            return;
        }
        if (RETIRING_CUTOUTS.size() >= MAX_RETIRING_CUTOUTS) {
            RETIRING_CUTOUTS.remove(0);
        }
        RETIRING_CUTOUTS.add(new RetiringCutout(
                e.lowerTex, e.upperTex, wx, wy, wz, e.tintRgb, e.cachedPackedLight, e.isCrop));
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
            DIRTY_SCRATCH.add(e.basePos);
            if (e.isTall) {
                DIRTY_SCRATCH.add(e.basePos.above());
            }
        }
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        SUNFLOWER_REST_CACHE.clear();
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
        RestPair sunflowerRest = lowerState.is(Blocks.SUNFLOWER)
                ? getOrBuildSunflowerRest(lowerState, upperState, tintRgb)
                : null;
        Entry e = new Entry(basePos, lowerState, upperState, tintRgb, offset, sunflowerRest, simTick);
        e.cachedPackedLight = level.hasChunkAt(basePos)
                ? LevelRenderer.getLightColor(level, basePos)
                : LightTexture.FULL_BRIGHT;
        return e;
    }

    private static RestPair getOrBuildSunflowerRest(BlockState lowerState, BlockState upperState, int tintRgb) {
        int qTint = tintRgb == -1 ? -1 : (tintRgb & 0xF0F0F0);
        RestKey key = new RestKey(lowerState, upperState, qTint);
        RestPair cached = SUNFLOWER_REST_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        BakedVoxelMesh color = new BakedVoxelMesh(128);
        BakedVoxelMesh shadow = new BakedVoxelMesh(64);
        bakeFoliageMesh(lowerState, upperState, tintRgb, false, 0.0, 0.0, color, shadow);
        RestPair pair = new RestPair(color, shadow);
        SUNFLOWER_REST_CACHE.put(key, pair);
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

    private static boolean isCameraInsidePlant(float offX, float offY, float offZ, boolean isTall) {
        float height = isTall ? 2.0f : 1.0f;
        return Math.abs(offX + 0.5f) < 0.65f
                && Math.abs(offZ + 0.5f) < 0.65f
                && offY < 0.30f
                && (offY + height) > -0.30f;
    }

    /**
     * Submits actively parting 1/16 voxel foliage (and resting sunflowers) into the shared solid
     * voxel batch. Untouched resting plants (and any plant containing the camera lens) render via
     * {@link #renderRestingCutouts} in 2-4 quads so F5 cameras are never obstructed by thick cubes.
     */
    public static void render(WorldPassBatch batch) {
        if (batch.shadowPass || !VoxelSwayConfigState.isFoliagePartingActive()
                || ENTRIES.isEmpty()) {
            return;
        }
        double maxDistSq = 14.0 * 14.0;
        for (Entry e : ENTRIES.values()) {
            BakedVoxelMesh mesh;
            if (!e.resting && e.activeMeshedOnce) {
                mesh = e.activeColor;
            } else if (e.isSunflower && e.sunflowerRest != null) {
                mesh = e.sunflowerRest.color();
            } else {
                continue;
            }
            if (mesh == null || mesh.quadCount() <= 0) {
                continue;
            }
            float offX = (float) (e.basePos.getX() + e.visualOffset.x - batch.camPos.x);
            float offY = (float) (e.basePos.getY() + e.visualOffset.y - batch.camPos.y);
            float offZ = (float) (e.basePos.getZ() + e.visualOffset.z - batch.camPos.z);
            if (isCameraInsidePlant(offX, offY, offZ, e.isTall)) {
                continue;
            }
            float midY = e.isTall ? 1.0f : 0.5f;
            float radius = e.isTall ? 1.5f : 1.0f;
            if (!batch.isVisible(offX + 0.5f, offY + midY, offZ + 0.5f, radius, maxDistSq)) {
                continue;
            }
            batch.submitForce(mesh, e.cachedPackedLight, offX, offY, offZ, e.rotate45);
        }
    }

    /**
     * Renders untouched resting foliage (and retiring cutout overlaps) as vanilla-identical 2-quad
     * crosses (4-quad {@code #} crops) grouped by texture so the promoted ring is visually seamless
     * and costs virtually zero frame time.
     */
    public static void renderRestingCutouts(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                                            Vec3 camPos, boolean shadowPass) {
        if (shadowPass || levelPoseStack == null || bufferSource == null || camPos == null) {
            return;
        }
        boolean active = VoxelSwayConfigState.isFoliagePartingActive();
        if ((!active || ENTRIES.isEmpty()) && RETIRING_CUTOUTS.isEmpty()) {
            return;
        }

        CUTOUT_BUCKETS.clear();
        int poolIdx = 0;

        if (active) {
            for (Entry e : ENTRIES.values()) {
                float offX = (float) (e.basePos.getX() + e.visualOffset.x - camPos.x);
                float offY = (float) (e.basePos.getY() + e.visualOffset.y - camPos.y);
                float offZ = (float) (e.basePos.getZ() + e.visualOffset.z - camPos.z);
                boolean camInside = isCameraInsidePlant(offX, offY, offZ, e.isTall);
                boolean renderedAsVoxel = ((!e.resting && e.activeMeshedOnce) || (e.isSunflower && e.sunflowerRest != null))
                        && !camInside;
                if (renderedAsVoxel) {
                    continue;
                }
                if (offX * offX + offY * offY + offZ * offZ > 14.0f * 14.0f) {
                    continue;
                }
                poolIdx = enqueueCutout(poolIdx, e.lowerTex, offX, offY, offZ,
                        e.tintRgb, e.cachedPackedLight, e.isCrop);
                if (e.upperTex != null) {
                    poolIdx = enqueueCutout(poolIdx, e.upperTex, offX, offY + 1.0f, offZ,
                            e.tintRgb, e.cachedPackedLight, false);
                }
            }
        }

        for (int i = 0; i < RETIRING_CUTOUTS.size(); i++) {
            RetiringCutout r = RETIRING_CUTOUTS.get(i);
            float offX = (float) (r.wx - camPos.x);
            float offY = (float) (r.wy - camPos.y);
            float offZ = (float) (r.wz - camPos.z);
            if (offX * offX + offY * offY + offZ * offZ > 14.0f * 14.0f) {
                continue;
            }
            poolIdx = enqueueCutout(poolIdx, r.lowerTex, offX, offY, offZ,
                    r.tintRgb, r.packedLight, r.isCrop);
            if (r.upperTex != null) {
                poolIdx = enqueueCutout(poolIdx, r.upperTex, offX, offY + 1.0f, offZ,
                        r.tintRgb, r.packedLight, false);
            }
        }

        if (CUTOUT_BUCKETS.isEmpty()) {
            return;
        }

        PoseStack.Pose pose = levelPoseStack.last();
        MultiBufferSource.BufferSource bs = (bufferSource instanceof MultiBufferSource.BufferSource b) ? b : null;

        for (Map.Entry<ResourceLocation, List<CutoutDraw>> bucket : CUTOUT_BUCKETS.entrySet()) {
            List<CutoutDraw> list = bucket.getValue();
            if (list.isEmpty()) {
                continue;
            }
            RenderType rt = RenderType.entityCutout(bucket.getKey());
            VertexConsumer vc = bufferSource.getBuffer(rt);
            for (int i = 0; i < list.size(); i++) {
                CutoutDraw d = list.get(i);
                int r = d.tintRgb == -1 ? 255 : ((d.tintRgb >>> 16) & 0xFF);
                int g = d.tintRgb == -1 ? 255 : ((d.tintRgb >>> 8) & 0xFF);
                int b = d.tintRgb == -1 ? 255 : (d.tintRgb & 0xFF);
                if (d.isCrop) {
                    float y0 = d.offY + CROP_Y0;
                    float y1 = d.offY + CROP_Y1;
                    emitQuad(vc, pose, d.offX + 0.25f, y0, d.offZ, d.offX + 0.25f, y1, d.offZ + 1.0f, r, g, b, d.packedLight);
                    emitQuad(vc, pose, d.offX + 0.75f, y0, d.offZ, d.offX + 0.75f, y1, d.offZ + 1.0f, r, g, b, d.packedLight);
                    emitQuad(vc, pose, d.offX, y0, d.offZ + 0.25f, d.offX + 1.0f, y1, d.offZ + 0.25f, r, g, b, d.packedLight);
                    emitQuad(vc, pose, d.offX, y0, d.offZ + 0.75f, d.offX + 1.0f, y1, d.offZ + 0.75f, r, g, b, d.packedLight);
                } else {
                    float x0 = d.offX + CROSS_MIN;
                    float x1 = d.offX + CROSS_MAX;
                    float z0 = d.offZ + CROSS_MIN;
                    float z1 = d.offZ + CROSS_MAX;
                    float y0 = d.offY;
                    float y1 = d.offY + 1.0f;
                    emitQuad(vc, pose, x0, y0, z0, x1, y1, z1, r, g, b, d.packedLight);
                    emitQuad(vc, pose, x0, y0, z1, x1, y1, z0, r, g, b, d.packedLight);
                }
            }
            if (bs != null) {
                bs.endBatch(rt);
            }
            list.clear();
        }
    }

    private static int enqueueCutout(int poolIdx, ResourceLocation tex,
                                     float offX, float offY, float offZ,
                                     int tintRgb, int packedLight, boolean isCrop) {
        if (tex == null) {
            return poolIdx;
        }
        CutoutDraw d;
        if (poolIdx < CUTOUT_POOL.size()) {
            d = CUTOUT_POOL.get(poolIdx);
        } else {
            d = new CutoutDraw();
            CUTOUT_POOL.add(d);
        }
        d.tex = tex;
        d.offX = offX;
        d.offY = offY;
        d.offZ = offZ;
        d.tintRgb = tintRgb;
        d.packedLight = packedLight;
        d.isCrop = isCrop;
        CUTOUT_BUCKETS.computeIfAbsent(tex, k -> new ArrayList<>(32)).add(d);
        return poolIdx + 1;
    }

    private static void emitQuad(VertexConsumer vc, PoseStack.Pose pose,
                                 float x0, float y0, float z0,
                                 float x1, float y1, float z1,
                                 int r, int g, int b, int packedLight) {
        vc.vertex(pose.pose(), x0, y0, z0)
                .color(r, g, b, 255)
                .uv(0.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x0, y1, z0)
                .color(r, g, b, 255)
                .uv(0.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x1, y1, z1)
                .color(r, g, b, 255)
                .uv(1.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x1, y0, z1)
                .color(r, g, b, 255)
                .uv(1.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();

        vc.vertex(pose.pose(), x1, y0, z1)
                .color(r, g, b, 255)
                .uv(1.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x1, y1, z1)
                .color(r, g, b, 255)
                .uv(1.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x0, y1, z0)
                .color(r, g, b, 255)
                .uv(0.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x0, y0, z0)
                .color(r, g, b, 255)
                .uv(0.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
    }

    private static double distSqToPlayer(BlockPos pos, Player player) {
        double dx = (pos.getX() + 0.5) - player.getX();
        double dy = (pos.getY() + 0.5) - player.getY();
        double dz = (pos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
