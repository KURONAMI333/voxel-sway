package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.StackedShellRenderer.ShellBatch;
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
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Simulates and renders {@code Blocks.COBWEB} using the exact static stacked voxel shell at rest
 * and a 4-corner-pinned {@code 1/16}-voxel stepped sag when entities brush through it. Automatically
 * collapses to outer 2 cutout faces when the camera lens is inside the cobweb.
 */
public final class VoxCobwebService {

    private static final int CHUNKS_PER_TICK = 3;
    private static final double SCAN_RADIUS = 20.0;
    private static final double EXIT_RADIUS = 24.0;
    private static final double SCAN_RADIUS_SQ = SCAN_RADIUS * SCAN_RADIUS;
    private static final double EXIT_RADIUS_SQ = EXIT_RADIUS * EXIT_RADIUS;
    private static final double CONTACT_RADIUS = 1.15;
    private static final double CONTACT_RADIUS_SQ = CONTACT_RADIUS * CONTACT_RADIUS;
    private static final double MAX_SAG = 0.18;
    private static final double HYSTERESIS_STEP = 0.65 / 16.0;
    private static final double SPRING_STIFFNESS = 26.0;
    private static final double SPRING_DAMPING = 6.0;
    private static final double EVICT_MARGIN_BLOCKS = 3.0;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 1;
    private static final int ENTITY_POOL_CAP = 32;
    private static final int MAX_RETIRING = 128;

    private static final class EntitySample {
        double x, y, z, vx, vy, vz;
    }

    private static final class RetiringCobweb {
        final BlockPos pos;
        final BlockState state;
        final double sagX;
        final double sagY;
        final double sagZ;
        final int packedLight;
        int ttl = DynamicBlockRegistry.RETIRE_TTL_TICKS;

        RetiringCobweb(BlockPos pos, BlockState state, double sagX, double sagY, double sagZ, int packedLight) {
            this.pos = pos;
            this.state = state;
            this.sagX = sagX;
            this.sagY = sagY;
            this.sagZ = sagZ;
            this.packedLight = packedLight;
        }
    }

    private static final class Entry {
        final BlockPos pos;
        final BlockState state;
        final int instanceHash;
        final long createdTick;
        int cachedPackedLight = LightTexture.FULL_BRIGHT;
        double sagX;
        double sagY;
        double sagZ;
        double velX;
        double velY;
        double velZ;
        double stableSagX;
        double stableSagY;
        double stableSagZ;
        boolean initialized;

        Entry(BlockPos pos, BlockState state, long createdTick) {
            this.pos = pos;
            this.state = state;
            this.createdTick = createdTick;
            this.instanceHash = pos.hashCode();
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final List<RetiringCobweb> RETIRING = new ArrayList<>(32);
    private static final EntitySample[] ENTITY_POOL = new EntitySample[ENTITY_POOL_CAP];
    private static int entityCount;
    private static final List<BlockPos> DIRTY_SCRATCH = new ArrayList<>(32);
    private static int scanCursor;
    private static int evictionsThisTick;

    static {
        for (int i = 0; i < ENTITY_POOL_CAP; i++) {
            ENTITY_POOL[i] = new EntitySample();
        }
    }

    private VoxCobwebService() {
    }

    public static void clear() {
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        RETIRING.clear();
        scanCursor = 0;
    }

    public static void onConfigDisabled(Minecraft mc) {
        if (!ENTRIES.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
            clearWithDirtySections(mc);
        }
    }

    public static void reconcileConfig(Minecraft mc) {
        if (ENTRIES.isEmpty()) {
            return;
        }
        DIRTY_SCRATCH.clear();
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!isEligibleCobweb(e.state)) {
                retireEntry(e);
                it.remove();
                DYNAMIC_BLOCKS.remove(e.pos);
                DIRTY_SCRATCH.add(e.pos);
            }
        }
        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }
    }

    private static boolean isEligibleCobweb(BlockState state) {
        return DynamicBlockTargets.isCobweb(state)
                && StaticVoxelShellBuilder.hasCachedPlates(state);
    }

    public static void clearTextures() {
        // Plate geometry comes directly from StaticVoxelShellBuilder on resource reload.
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        if (!RETIRING.isEmpty()) {
            Iterator<RetiringCobweb> rIt = RETIRING.iterator();
            while (rIt.hasNext()) {
                if (--rIt.next().ttl <= 0) {
                    rIt.remove();
                }
            }
        }

        ReVoxQuality quality = ReVoxEngine.qualityPreset();
        if (quality == ReVoxQuality.OFF || !VoxelSwayConfigState.isCobwebsActive()) {
            if (!ENTRIES.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
                clearWithDirtySections(mc);
            }
            return;
        }
        if (mc.player == null) {
            return;
        }

        DIRTY_SCRATCH.clear();
        evictionsThisTick = 0;

        // 1. Validate survival and exit hysteresis.
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.pos) || !isEligibleCobweb(level.getBlockState(e.pos))) {
                it.remove();
                DYNAMIC_BLOCKS.remove(e.pos);
                DIRTY_SCRATCH.add(e.pos);
                continue;
            }
            if (distSqToPlayer(e.pos, mc.player) > EXIT_RADIUS_SQ) {
                retireEntry(e);
                it.remove();
                DYNAMIC_BLOCKS.remove(e.pos);
                DIRTY_SCRATCH.add(e.pos);
            }
        }

        // 2. Enforce budget cap (LOW=24, STANDARD=48, HIGH=72).
        int maxEntries = maxEntriesFor(quality);
        if (ENTRIES.size() > maxEntries) {
            trimToBudget(mc.player, maxEntries, DIRTY_SCRATCH);
        }

        // 3. Rolling chunk scan (max 3 chunks/tick).
        scanRolling(level, mc.player, maxEntries, simTick, DIRTY_SCRATCH);

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 4. Collect nearby living entities once and step cobweb membrane spring.
        collectNearbyEntities(level, mc.player);

        for (Entry e : ENTRIES.values()) {
            if (!e.initialized || ((simTick + e.instanceHash) & 3L) == 0L) {
                e.cachedPackedLight = level.hasChunkAt(e.pos)
                        ? LevelRenderer.getLightColor(level, e.pos)
                        : LightTexture.FULL_BRIGHT;
                e.initialized = true;
            }
            boolean highDetail = distSqToPlayer(e.pos, mc.player) <= 10.0 * 10.0;
            if (((simTick + e.instanceHash) & (highDetail ? 1L : 3L)) != 0L) {
                continue;
            }
            double stepDt = highDetail ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }

            boolean indoorWindless = VoxelSwayClientRuntime.isIndoorWindless(level, e.pos);
            float[] wind = indoorWindless
                    ? null
                    : VoxelSwayClientRuntime.sampleWind(
                            level, e.pos.getX() + 0.5, e.pos.getY() + 0.5, e.pos.getZ() + 0.5, timeSec);
            boolean windCalm = indoorWindless
                    || (Math.abs(wind[0]) < 1.0e-3f && Math.abs(wind[2]) < 1.0e-3f);
            double targetX = 0.0;
            double targetY = 0.0;
            double targetZ = 0.0;
            if (!windCalm) {
                double tremorWave = Math.sin(timeSec * 3.1 + (e.instanceHash & 0xFF) * 0.13);
                targetX = Math.max(-0.025, Math.min(0.025, wind[0] * 0.018 * tremorWave));
                targetY = -0.008 * Math.abs(tremorWave);
                targetZ = Math.max(-0.025, Math.min(0.025, wind[2] * 0.018 * tremorWave));
            }

            boolean contacted = false;
            double cx = e.pos.getX() + 0.5;
            double cy = e.pos.getY() + 0.5;
            double cz = e.pos.getZ() + 0.5;
            for (int i = 0; i < entityCount; i++) {
                EntitySample s = ENTITY_POOL[i];
                double dx = s.x - cx;
                double dy = s.y - cy;
                double dz = s.z - cz;
                double dSq = dx * dx + dy * dy + dz * dz;
                if (dSq >= CONTACT_RADIUS_SQ) {
                    continue;
                }
                contacted = true;
                double strength = 1.0 - Math.sqrt(dSq) / CONTACT_RADIUS;
                double speed = Math.sqrt(s.vx * s.vx + s.vz * s.vz);
                if (speed > 0.004) {
                    targetX += (s.vx / speed) * 0.14 * strength;
                    targetZ += (s.vz / speed) * 0.14 * strength;
                }
                targetY -= (0.10 + Math.max(0.0, -s.vy) * 0.35) * strength;
            }

            if (windCalm && !contacted
                    && Math.abs(e.sagX) < 1.0e-4 && Math.abs(e.sagY) < 1.0e-4 && Math.abs(e.sagZ) < 1.0e-4
                    && Math.abs(e.velX) < 1.0e-4 && Math.abs(e.velY) < 1.0e-4 && Math.abs(e.velZ) < 1.0e-4) {
                e.stableSagX = 0.0;
                e.stableSagY = 0.0;
                e.stableSagZ = 0.0;
                continue;
            }

            double tMag = Math.sqrt(targetX * targetX + targetY * targetY + targetZ * targetZ);
            if (tMag > MAX_SAG) {
                double sc = MAX_SAG / tMag;
                targetX *= sc;
                targetY *= sc;
                targetZ *= sc;
            }

            double ax = SPRING_STIFFNESS * (targetX - e.sagX) - SPRING_DAMPING * e.velX;
            double ay = SPRING_STIFFNESS * (targetY - e.sagY) - SPRING_DAMPING * e.velY;
            double az = SPRING_STIFFNESS * (targetZ - e.sagZ) - SPRING_DAMPING * e.velZ;
            e.velX += ax * stepDt;
            e.velY += ay * stepDt;
            e.velZ += az * stepDt;
            e.sagX += e.velX * stepDt;
            e.sagY += e.velY * stepDt;
            e.sagZ += e.velZ * stepDt;

            if (Math.abs(e.sagX - e.stableSagX) >= HYSTERESIS_STEP) {
                e.stableSagX = Math.rint(e.sagX * 16.0) / 16.0;
            }
            if (Math.abs(e.sagY - e.stableSagY) >= HYSTERESIS_STEP) {
                e.stableSagY = Math.rint(e.sagY * 16.0) / 16.0;
            }
            if (Math.abs(e.sagZ - e.stableSagZ) >= HYSTERESIS_STEP) {
                e.stableSagZ = Math.rint(e.sagZ * 16.0) / 16.0;
            }
        }
    }

    private static void retireEntry(Entry e) {
        if (RETIRING.size() >= MAX_RETIRING) {
            RETIRING.remove(0);
        }
        RETIRING.add(new RetiringCobweb(e.pos, e.state,
                e.stableSagX, e.stableSagY, e.stableSagZ, e.cachedPackedLight));
    }

    private static int maxEntriesFor(ReVoxQuality quality) {
        return switch (quality) {
            case LOW -> 24;
            case STANDARD -> 48;
            case HIGH -> 72;
            case OFF -> 0;
        };
    }

    private static void clearWithDirtySections(Minecraft mc) {
        DIRTY_SCRATCH.clear();
        for (Entry e : ENTRIES.values()) {
            retireEntry(e);
            DIRTY_SCRATCH.add(e.pos);
        }
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        scanCursor = 0;
        DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
    }

    private static void trimToBudget(Player player, int maxEntries, List<BlockPos> dirtyOut) {
        List<Entry> sorted = new ArrayList<>(ENTRIES.values());
        sorted.sort((a, b) -> Double.compare(distSqToPlayer(a.pos, player), distSqToPlayer(b.pos, player)));
        for (int i = Math.max(0, maxEntries); i < sorted.size(); i++) {
            Entry excess = sorted.get(i);
            if (ENTRIES.remove(excess.pos, excess)) {
                retireEntry(excess);
                DYNAMIC_BLOCKS.remove(excess.pos);
                dirtyOut.add(excess.pos);
            }
        }
    }

    private static void scanRolling(ClientLevel level, Player player, int maxEntries,
                                    long simTick, List<BlockPos> dirtyOut) {
        int chunkRadius = 2;
        int side = chunkRadius * 2 + 1;
        int totalChunks = side * side;
        int pcx = player.blockPosition().getX() >> 4;
        int pcz = player.blockPosition().getZ() >> 4;
        int steps = Math.min(CHUNKS_PER_TICK, totalChunks);
        for (int s = 0; s < steps; s++) {
            int idx = (scanCursor + s) % totalChunks;
            int dcx = (idx / side) - chunkRadius;
            int dcz = (idx % side) - chunkRadius;
            scanChunk(level, player, maxEntries, pcx + dcx, pcz + dcz, simTick, dirtyOut);
        }
        scanCursor = (scanCursor + steps) % totalChunks;
    }

    private static void scanChunk(ClientLevel level, Player player, int maxEntries, int cx, int cz,
                                  long simTick, List<BlockPos> dirtyOut) {
        ChunkAccess chunk = level.getChunkSource().getChunk(cx, cz, false);
        if (chunk == null) {
            return;
        }
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        int minY = chunk.getMinBuildHeight();
        LevelChunkSection[] sections = chunk.getSections();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int si = 0; si < sections.length; si++) {
            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir() || !section.maybeHas(DynamicBlockTargets::isCobweb)) {
                continue;
            }
            int baseY = minY + (si << 4);
            for (int ly = 0; ly < 16; ly++) {
                int wy = baseY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = baseX + lx;
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState state = section.getBlockState(lx, ly, lz);
                        if (!isEligibleCobweb(state)) {
                            continue;
                        }
                        pos.set(wx, wy, baseZ + lz);
                        if (DYNAMIC_BLOCKS.contains(pos)) {
                            continue;
                        }
                        tryRegister(player, maxEntries, pos.immutable(), state, simTick, dirtyOut);
                    }
                }
            }
        }
    }

    private static void tryRegister(Player player, int maxEntries, BlockPos pos, BlockState state,
                                    long simTick, List<BlockPos> dirtyOut) {
        if (ENTRIES.containsKey(pos) || maxEntries <= 0) {
            return;
        }
        double distSq = distSqToPlayer(pos, player);
        if (distSq > SCAN_RADIUS_SQ) {
            return;
        }
        if (ENTRIES.size() >= maxEntries) {
            if (evictionsThisTick >= MAX_EVICTIONS_PER_TICK) {
                return;
            }
            Entry farthest = null;
            double farthestDistSq = -1.0;
            for (Entry existing : ENTRIES.values()) {
                if (simTick - existing.createdTick < EVICT_GRACE_TICKS) {
                    continue;
                }
                double d = distSqToPlayer(existing.pos, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || Math.sqrt(farthestDistSq) - Math.sqrt(distSq) < EVICT_MARGIN_BLOCKS) {
                return;
            }
            if (ENTRIES.remove(farthest.pos, farthest)) {
                evictionsThisTick++;
                retireEntry(farthest);
                DYNAMIC_BLOCKS.remove(farthest.pos);
                dirtyOut.add(farthest.pos);
            }
        }
        ENTRIES.put(pos, new Entry(pos, state, simTick));
        DYNAMIC_BLOCKS.add(pos);
        dirtyOut.add(pos);
    }

    private static void collectNearbyEntities(ClientLevel level, Player player) {
        entityCount = 0;
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        double maxRangeSq = (EXIT_RADIUS + 2.0) * (EXIT_RADIUS + 2.0);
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
            sample.y = living.getY() + living.getBbHeight() * 0.5;
            sample.z = living.getZ();
            sample.vx = living.getX() - living.xo;
            sample.vy = living.getY() - living.yo;
            sample.vz = living.getZ() - living.zo;
        }
    }

    private static boolean isCameraInsideCobweb(float offX, float offY, float offZ) {
        return Math.abs(offX + 0.5f) < 0.72f
                && Math.abs(offY + 0.5f) < 0.72f
                && Math.abs(offZ + 0.5f) < 0.72f;
    }

    public static void renderShells(ShellBatch batch, Vec3 camPos,
                                    float lookX, float lookY, float lookZ, boolean cullBehind) {
        boolean active = VoxelSwayConfigState.isCobwebsActive();
        if ((!active || ENTRIES.isEmpty()) && RETIRING.isEmpty()) {
            return;
        }
        double maxDistSq = 24.0 * 24.0;

        if (active) {
            for (Entry e : ENTRIES.values()) {
                float offX = (float) (e.pos.getX() - camPos.x);
                float offY = (float) (e.pos.getY() - camPos.y);
                float offZ = (float) (e.pos.getZ() - camPos.z);
                if (!isVisible(offX + 0.5f, offY + 0.5f, offZ + 0.5f, 1.2f, maxDistSq,
                        lookX, lookY, lookZ, cullBehind)) {
                    continue;
                }
                boolean camInside = !batch.shadowPass && isCameraInsideCobweb(offX, offY, offZ);
                StackedShellRenderer.emitSteppedCobweb(batch, e.state, offX, offY, offZ,
                        e.stableSagX, e.stableSagY, e.stableSagZ, e.cachedPackedLight, camInside);
            }
        }

        for (int i = 0; i < RETIRING.size(); i++) {
            RetiringCobweb r = RETIRING.get(i);
            float offX = (float) (r.pos.getX() - camPos.x);
            float offY = (float) (r.pos.getY() - camPos.y);
            float offZ = (float) (r.pos.getZ() - camPos.z);
            if (offX * offX + offY * offY + offZ * offZ > maxDistSq) {
                continue;
            }
            boolean camInside = !batch.shadowPass && isCameraInsideCobweb(offX, offY, offZ);
            StackedShellRenderer.emitSteppedCobweb(batch, r.state, offX, offY, offZ,
                    r.sagX, r.sagY, r.sagZ, r.packedLight, camInside);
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
