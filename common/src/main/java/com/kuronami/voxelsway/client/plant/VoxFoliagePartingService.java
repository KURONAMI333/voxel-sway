package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Iterator;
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
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Near-player grass, flower, and crop parting with an 8x8 hysteresis window promotion scheme.
 *
 * <p>Only the 2x2 grid of 8x8 horizontal cells centered around the player is promoted (with 2.5B
 * border hysteresis), preventing per-step {@code setSectionDirty} spikes. Resting plants share a
 * pre-baked 0-degree rest mesh and skip both simulation and remeshing until a {@link LivingEntity}
 * approaches within 2.2B; after passing, a damped spring ({@code k=28, c=6.5}) recovers smoothly in
 * 0.6..0.9 seconds and returns to zero-CPU rest.</p>
 */
public final class VoxFoliagePartingService {

    private static final double WINDOW_HYSTERESIS_HALF = 6.5; // 4.0 + 2.5B hysteresis around 8x8 midpoint
    private static final int Y_HALF_SPAN = 7;
    private static final double Y_SHIFT_THRESHOLD = 6.0;
    private static final double PARTING_RADIUS = 2.2;
    private static final double WAKE_RADIUS = 2.4;
    private static final double PARTING_RADIUS_SQ = PARTING_RADIUS * PARTING_RADIUS;
    private static final double WAKE_RADIUS_SQ = WAKE_RADIUS * WAKE_RADIUS;
    private static final double MAX_TILT = 0.68;
    private static final double SPRING_STIFFNESS = 28.0;
    private static final double SPRING_DAMPING = 6.5;
    private static final double REST_EPSILON = 0.01;
    private static final double REMESH_STEP_SQ = (0.5 / 16.0) * (0.5 / 16.0);
    private static final int MAX_REST_CACHE_SIZE = 256;

    private record RestKey(BlockState lower, BlockState upper, int tintRgb) {
    }

    private record RestPair(BakedVoxelMesh color, BakedVoxelMesh shadow) {
    }

    private static final class EntitySample {
        double x, y, z, vx, vz, speed;
        boolean moving;
    }

    private static final class Entry {
        final BlockPos basePos;
        final BlockState lowerState;
        final BlockState upperState;
        final boolean isTall;
        final boolean isCrop;
        final int tintRgb;
        final Vec3 visualOffset;
        final RestPair restPair;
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
              int tintRgb, Vec3 visualOffset, RestPair restPair) {
            this.basePos = basePos;
            this.lowerState = lowerState;
            this.upperState = upperState;
            this.isTall = upperState != null;
            this.isCrop = DynamicBlockTargets.isCrop(lowerState);
            this.tintRgb = tintRgb;
            this.visualOffset = visualOffset;
            this.restPair = restPair;
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final Map<RestKey, RestPair> REST_CACHE = new ConcurrentHashMap<>();
    private static final VoxelField SCRATCH_FIELD = new VoxelField();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
    private static final List<EntitySample> ENTITY_SCRATCH = new ArrayList<>(24);
    private static final List<BlockPos> DIRTY_SCRATCH = new ArrayList<>(64);

    private static boolean hasWindow;
    private static int activeBaseGx;
    private static int activeBaseGz;
    private static double activeCenterY;

    private VoxFoliagePartingService() {
    }

    public static void clear() {
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        REST_CACHE.clear();
        hasWindow = false;
    }

    public static void clearTextures() {
        REST_CACHE.clear();
        clear();
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return pos != null && DYNAMIC_BLOCKS.contains(pos);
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
                    Entry rebuilt = createEntry(mc, level, e.basePos, curLower);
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

        // 2. 8x8 hysteresis window promotion/demotion (only runs when crossing 8x8 cell + 2.5B border).
        double px = mc.player.getX();
        double py = mc.player.getY();
        double pz = mc.player.getZ();
        double windowCenterX = (activeBaseGx + 1) * 8.0;
        double windowCenterZ = (activeBaseGz + 1) * 8.0;
        boolean shifted = !hasWindow
                || Math.abs(px - windowCenterX) > WINDOW_HYSTERESIS_HALF
                || Math.abs(pz - windowCenterZ) > WINDOW_HYSTERESIS_HALF
                || Math.abs(py - activeCenterY) > Y_SHIFT_THRESHOLD;

        if (shifted) {
            int newBaseGx = (int) Math.floor((px - 4.0) / 8.0);
            int newBaseGz = (int) Math.floor((pz - 4.0) / 8.0);
            int minX = newBaseGx * 8;
            int maxX = (newBaseGx + 2) * 8 - 1;
            int minZ = newBaseGz * 8;
            int maxZ = (newBaseGz + 2) * 8 - 1;
            int minY = Math.max(level.getMinBuildHeight(), (int) Math.floor(py) - Y_HALF_SPAN);
            int maxY = Math.min(level.getMaxBuildHeight() - 1, (int) Math.floor(py) + Y_HALF_SPAN);

            // Demote entries outside the new 2x2 window.
            Iterator<Map.Entry<BlockPos, Entry>> demoteIt = ENTRIES.entrySet().iterator();
            while (demoteIt.hasNext()) {
                Entry e = demoteIt.next().getValue();
                int ex = e.basePos.getX();
                int ey = e.basePos.getY();
                int ez = e.basePos.getZ();
                if (ex < minX || ex > maxX || ez < minZ || ez > maxZ || ey < minY || ey > maxY) {
                    demoteIt.remove();
                    removeDynamicBlocks(e, DIRTY_SCRATCH);
                }
            }

            // Promote foliage in the new 2x2 window (scanning only missing cells).
            promoteWindow(mc, level, mc.player, maxEntries, minX, maxX, minY, maxY, minZ, maxZ, DIRTY_SCRATCH);

            activeBaseGx = newBaseGx;
            activeBaseGz = newBaseGz;
            activeCenterY = py;
            hasWindow = true;
        }

        if (ENTRIES.size() > maxEntries) {
            trimToBudget(mc.player, maxEntries, DIRTY_SCRATCH);
        }

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 3. Collect nearby LivingEntities once, then simulate ONLY non-resting or entity-proximal entries.
        collectNearbyEntities(level, mc.player);
        double stepDt = Math.min(0.1, Math.max(0.01, dt));

        for (Entry e : ENTRIES.values()) {
            double plantX = e.basePos.getX() + 0.5 + e.visualOffset.x;
            double plantY = e.basePos.getY() + (e.isTall ? 0.9 : 0.45);
            double plantZ = e.basePos.getZ() + 0.5 + e.visualOffset.z;

            double targetX = 0.0;
            double targetZ = 0.0;
            boolean entityNear = false;

            for (int i = 0; i < ENTITY_SCRATCH.size(); i++) {
                EntitySample s = ENTITY_SCRATCH.get(i);
                if (Math.abs(s.y - plantY) > 1.8) {
                    continue;
                }
                double rx = plantX - s.x;
                double rz = plantZ - s.z;
                double dSq = rx * rx + rz * rz;
                if (dSq > WAKE_RADIUS_SQ) {
                    continue;
                }
                entityNear = true;
                if (dSq > PARTING_RADIUS_SQ) {
                    continue;
                }
                double dist = Math.sqrt(dSq);
                double falloff = 1.0 - (dist / PARTING_RADIUS);
                double invDist = dist > 0.15 ? (1.0 / dist) : (1.0 / 0.15);
                double nx = rx * invDist;
                double nz = rz * invDist;

                double pushX = nx * 0.65;
                double pushZ = nz * 0.65;
                if (s.moving) {
                    double fx = s.vx / s.speed;
                    double fz = s.vz / s.speed;
                    // Lateral normal pushing left or right relative to the entity's path.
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

    private static int maxEntriesFor(ReVoxQuality quality) {
        return switch (quality) {
            case LOW -> 64;
            case STANDARD -> 128;
            case HIGH -> 192;
            case OFF -> 0;
        };
    }

    private static void clearWithDirtySections(Minecraft mc) {
        DIRTY_SCRATCH.clear();
        for (Entry e : ENTRIES.values()) {
            DIRTY_SCRATCH.add(e.basePos);
            if (e.isTall) {
                DIRTY_SCRATCH.add(e.basePos.above());
            }
        }
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        REST_CACHE.clear();
        hasWindow = false;
        DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
    }

    private static void trimToBudget(Player player, int maxEntries, List<BlockPos> dirtyOut) {
        List<Entry> sorted = new ArrayList<>(ENTRIES.values());
        sorted.sort((a, b) -> Double.compare(distSqToPlayer(a.basePos, player), distSqToPlayer(b.basePos, player)));
        for (int i = Math.max(0, maxEntries); i < sorted.size(); i++) {
            Entry excess = sorted.get(i);
            if (ENTRIES.remove(excess.basePos, excess)) {
                removeDynamicBlocks(excess, dirtyOut);
            }
        }
    }

    private static void promoteWindow(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                      int minX, int maxX, int minY, int maxY, int minZ, int maxZ,
                                      List<BlockPos> dirtyOut) {
        int minCx = minX >> 4;
        int maxCx = maxX >> 4;
        int minCz = minZ >> 4;
        int maxCz = maxZ >> 4;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                ChunkAccess chunk = level.getChunkSource().getChunk(cx, cz, false);
                if (chunk == null) {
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
                            for (int lz = lzStart; lz <= lzEnd; lz++) {
                                BlockState state = section.getBlockState(lx, ly, lz);
                                if (!DynamicBlockTargets.isPartableFoliage(state)) {
                                    continue;
                                }
                                if (DynamicBlockTargets.isDoublePlant(state)
                                        && state.hasProperty(DoublePlantBlock.HALF)
                                        && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER) {
                                    continue;
                                }
                                pos.set(wx, wy, chunkZ0 + lz);
                                BlockPos imm = pos.immutable();
                                if (ENTRIES.containsKey(imm)) {
                                    continue;
                                }
                                tryRegister(mc, level, player, maxEntries, imm, state, dirtyOut);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void tryRegister(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                    BlockPos basePos, BlockState lowerState, List<BlockPos> dirtyOut) {
        if (maxEntries <= 0) {
            return;
        }
        double distSq = distSqToPlayer(basePos, player);
        if (ENTRIES.size() >= maxEntries) {
            Entry farthest = null;
            double farthestDistSq = -1.0;
            for (Entry existing : ENTRIES.values()) {
                double d = distSqToPlayer(existing.basePos, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || farthestDistSq <= distSq) {
                return;
            }
            if (ENTRIES.remove(farthest.basePos, farthest)) {
                removeDynamicBlocks(farthest, dirtyOut);
            }
        }
        Entry entry = createEntry(mc, level, basePos, lowerState);
        if (entry == null) {
            return;
        }
        ENTRIES.put(basePos, entry);
        addDynamicBlocks(entry, dirtyOut);
    }

    private static Entry createEntry(Minecraft mc, ClientLevel level, BlockPos basePos, BlockState lowerState) {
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
        return new Entry(basePos, lowerState, upperState, tintRgb, offset, restPair);
    }

    private static RestPair getOrBuildRestMesh(BlockState lowerState, BlockState upperState, int tintRgb) {
        RestKey key = new RestKey(lowerState, upperState, tintRgb);
        RestPair cached = REST_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        BakedVoxelMesh color = new BakedVoxelMesh(128);
        BakedVoxelMesh shadow = new BakedVoxelMesh(64);
        bakeFoliageMesh(lowerState, upperState, tintRgb, DynamicBlockTargets.isCrop(lowerState),
                0.0, 0.0, color, shadow);
        RestPair pair = new RestPair(color, shadow);
        if (REST_CACHE.size() < MAX_REST_CACHE_SIZE) {
            REST_CACHE.put(key, pair);
        }
        return pair;
    }

    private static void bakeFoliageMesh(
            BlockState lowerState,
            BlockState upperState,
            int tintRgb,
            boolean isCrop,
            double tiltX,
            double tiltZ,
            BakedVoxelMesh colorOut,
            BakedVoxelMesh shadowOut
    ) {
        int originVx = tiltX >= 0.0 ? -2 : (int) Math.floor(tiltX * 16.0) - 2;
        int originVz = tiltZ >= 0.0 ? -2 : (int) Math.floor(tiltZ * 16.0) - 2;
        SCRATCH_FIELD.reset(originVx, -2, originVz);
        if (isCrop) {
            int[] tex16 = PlantTextureCache.getTexture16(lowerState);
            PlantTextureCache.rasterizeCropPlant(SCRATCH_FIELD, tex16, tintRgb, tiltX, tiltZ);
        } else if (upperState != null) {
            int[] lowerTex = PlantTextureCache.getTexture16(lowerState);
            double tiltSq = tiltX * tiltX + tiltZ * tiltZ;
            double yScale = Math.sqrt(Math.max(0.45, 1.0 - 0.50 * tiltSq));
            double midX = tiltX * 0.38;
            double midZ = tiltZ * 0.38;
            PlantTextureCache.rasterizeCrossPlant(
                    SCRATCH_FIELD, lowerTex, tintRgb, 0.0, 0.0, 0.0, midX, midZ, false, false);
            if (lowerState.is(Blocks.SUNFLOWER)) {
                PlantTextureCache.rasterizeSunflowerUpper(
                        SCRATCH_FIELD, midX, yScale, midZ, tiltX * 0.62, tiltZ * 0.62);
            } else {
                int[] upperTex = PlantTextureCache.getTexture16(upperState);
                PlantTextureCache.rasterizeCrossPlant(
                        SCRATCH_FIELD, upperTex, tintRgb, midX, yScale, midZ,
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
        ENTITY_SCRATCH.clear();
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        double maxRangeSq = 15.0 * 15.0;
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || living.isRemoved()) {
                continue;
            }
            double dx = living.getX() - px;
            double dy = living.getY() - py;
            double dz = living.getZ() - pz;
            if (dx * dx + dy * dy + dz * dz > maxRangeSq) {
                continue;
            }
            EntitySample sample = new EntitySample();
            sample.x = living.getX();
            sample.y = living.getY() + living.getBbHeight() * 0.35;
            sample.z = living.getZ();
            sample.vx = living.getX() - living.xo;
            sample.vz = living.getZ() - living.zo;
            sample.speed = Math.sqrt(sample.vx * sample.vx + sample.vz * sample.vz);
            sample.moving = sample.speed > 0.01;
            ENTITY_SCRATCH.add(sample);
        }
    }

    public static void render(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                              ClientLevel level, Vec3 camPos) {
        if (levelPoseStack == null || bufferSource == null || level == null || camPos == null
                || !VoxelSwayConfigState.isFoliagePartingActive() || ENTRIES.isEmpty()) {
            return;
        }
        PoseStack.Pose pose = levelPoseStack.last();
        RenderType rt = RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16);
        VertexConsumer vc = null;
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        boolean isNether = level.dimension() == Level.NETHER;
        boolean drewAny = false;

        for (Entry e : ENTRIES.values()) {
            BakedVoxelMesh mesh;
            if (e.resting || !e.activeMeshedOnce) {
                mesh = shadowPass ? e.restPair.shadow() : e.restPair.color();
            } else {
                mesh = shadowPass ? e.activeShadow : e.activeColor;
            }
            if (mesh == null || mesh.quadCount() <= 0) {
                continue;
            }
            float offX = (float) (e.basePos.getX() + e.visualOffset.x - camPos.x);
            float offY = (float) (e.basePos.getY() + e.visualOffset.y - camPos.y);
            float offZ = (float) (e.basePos.getZ() + e.visualOffset.z - camPos.z);
            int packedLight = shadowPass
                    ? LightTexture.FULL_BRIGHT
                    : (level.hasChunkAt(e.basePos)
                            ? LevelRenderer.getLightColor(level, e.basePos)
                            : LightTexture.FULL_BRIGHT);
            if (vc == null) {
                vc = bufferSource.getBuffer(rt);
            }
            if (shadowPass) {
                VoxelMeshSubmitter.submitShadow(mesh, pose, vc, packedLight, offX, offY, offZ);
            } else {
                VoxelMeshSubmitter.submit(mesh, pose, vc, packedLight, false, isNether, offX, offY, offZ);
            }
            drewAny = true;
        }

        if (drewAny && bufferSource instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch(rt);
        }
    }

    private static double distSqToPlayer(BlockPos pos, Player player) {
        double dx = (pos.getX() + 0.5) - player.getX();
        double dy = (pos.getY() + 0.5) - player.getY();
        double dz = (pos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
