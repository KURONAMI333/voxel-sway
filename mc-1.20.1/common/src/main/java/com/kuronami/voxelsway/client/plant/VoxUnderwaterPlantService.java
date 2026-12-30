package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.impl.client.ReVoxEngine;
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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Simulates and renders underwater plants ({@code kelp}, {@code kelp_plant}, {@code seagrass},
 * {@code tall_seagrass}) with slow ocean-current waves and swimming entity wake deflection using
 * the static stacked voxel shell + 16-band {@code 1/16}-voxel staircase shift. Preserves animated
 * vanilla block atlas frames live!
 */
public final class VoxUnderwaterPlantService {

    private static final int MAX_KELP_BLOCKS = 8;
    private static final int CHUNKS_PER_TICK = 3;
    private static final double SCAN_RADIUS = 20.0;
    private static final double EXIT_RADIUS = 24.0;
    private static final double SCAN_RADIUS_SQ = SCAN_RADIUS * SCAN_RADIUS;
    private static final double EXIT_RADIUS_SQ = EXIT_RADIUS * EXIT_RADIUS;
    private static final double CURRENT_OMEGA = 0.85;
    private static final double PHASE_SCALE = 0.35;
    private static final double HYSTERESIS_BLOCKS = 0.70 / 16.0;
    private static final double EVICT_MARGIN_BLOCKS = 3.0;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 1;
    private static final int ENTITY_POOL_CAP = 32;
    private static final int MAX_RETIRING = 128;

    private enum Kind {
        KELP,
        SEAGRASS,
        TALL_SEAGRASS,
        CORAL
    }

    private record ValidatedColumn(BlockPos bottomPos, BlockState[] states) {
    }

    private static final class EntitySample {
        double x, y, z, vx, vz;
    }

    private static final class RetiringPlant {
        final BlockState[] states;
        final double wx;
        final double wy;
        final double wz;
        final double tipX;
        final double tipZ;
        final float yComp;
        final int packedLight;
        int ttl = DynamicBlockRegistry.RETIRE_TTL_TICKS;

        RetiringPlant(Entry e) {
            this.states = e.states;
            this.wx = e.bottomPos.getX() + e.visualOffset.x;
            this.wy = e.bottomPos.getY() + e.visualOffset.y;
            this.wz = e.bottomPos.getZ() + e.visualOffset.z;
            this.tipX = e.stableTipX;
            this.tipZ = e.stableTipZ;
            this.yComp = e.stableYComp;
            this.packedLight = e.cachedPackedLight;
        }
    }

    private static final class Entry {
        final BlockPos bottomPos;
        final Kind kind;
        final int length;
        final int instanceHash;
        final long createdTick;
        final BlockState[] states;
        final Vec3 visualOffset;
        int cachedPackedLight = LightTexture.FULL_BRIGHT;
        double pushX;
        double pushZ;
        double velX;
        double velZ;
        double stableTipX;
        double stableTipZ;
        float stableYComp = 1.0f;
        boolean initialized;

        Entry(BlockPos bottomPos, Kind kind, BlockState[] states, Vec3 visualOffset, long createdTick) {
            this.bottomPos = bottomPos;
            this.kind = kind;
            this.states = states;
            this.length = states.length;
            this.visualOffset = visualOffset;
            this.createdTick = createdTick;
            this.instanceHash = bottomPos.hashCode();
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final List<RetiringPlant> RETIRING = new ArrayList<>(32);
    private static final EntitySample[] ENTITY_POOL = new EntitySample[ENTITY_POOL_CAP];
    private static int entityCount;
    private static final List<BlockPos> DIRTY_SCRATCH = new ArrayList<>(32);
    private static final BlockPos.MutableBlockPos LIGHT_POS = new BlockPos.MutableBlockPos();
    private static int scanCursor;
    private static int evictionsThisTick;

    static {
        for (int i = 0; i < ENTITY_POOL_CAP; i++) {
            ENTITY_POOL[i] = new EntitySample();
        }
    }

    private VoxUnderwaterPlantService() {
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
            boolean valid = true;
            for (BlockState s : e.states) {
                if (!isEligibleUnderwater(s)) {
                    valid = false;
                    break;
                }
            }
            if (!valid) {
                retireEntry(e);
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
            }
        }
        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }
    }

    private static boolean isEligibleUnderwater(BlockState state) {
        return DynamicBlockTargets.isUnderwaterPlant(state)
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
            Iterator<RetiringPlant> rIt = RETIRING.iterator();
            while (rIt.hasNext()) {
                if (--rIt.next().ttl <= 0) {
                    rIt.remove();
                }
            }
        }

        ReVoxQuality quality = ReVoxEngine.qualityPreset();
        if (quality == ReVoxQuality.OFF || !VoxelSwayConfigState.isUnderwaterPlantsActive()) {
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

        // 1. Validate active entries & detect growth/destruction immediately.
        List<Entry> replacements = null;
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.bottomPos)) {
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                continue;
            }
            if (distSqToPlayer(e, mc.player) > EXIT_RADIUS_SQ) {
                retireEntry(e);
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                continue;
            }
            ValidatedColumn valid = validateExisting(level, e);
            if (valid == null) {
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                continue;
            }
            boolean shifted = !valid.bottomPos().equals(e.bottomPos);
            if (shifted || statesChanged(e.states, valid.states())) {
                if (shifted) {
                    it.remove();
                }
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                Entry rebuilt = new Entry(valid.bottomPos(), e.kind, valid.states(),
                        valid.states()[0].getOffset(level, valid.bottomPos()), simTick);
                addDynamicBlocks(rebuilt, DIRTY_SCRATCH);
                if (replacements == null) {
                    replacements = new ArrayList<>();
                }
                replacements.add(rebuilt);
            }
        }
        if (replacements != null) {
            for (Entry r : replacements) {
                ENTRIES.put(r.bottomPos, r);
            }
        }

        // 2. Enforce budget cap (LOW=24, STANDARD=40, HIGH=64).
        int maxEntries = maxEntriesFor(quality);
        if (ENTRIES.size() > maxEntries) {
            trimToBudget(mc.player, maxEntries, DIRTY_SCRATCH);
        }

        // 3. Distributed rolling chunk scan (max 3 chunks/tick).
        scanRolling(level, mc.player, maxEntries, simTick, DIRTY_SCRATCH);

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 4. Snapshot nearby moving entities once, then refresh light & simulate currents + wake.
        boolean entityPush = ReVoxEngine.playerPush();
        if (entityPush) {
            collectNearbyEntities(level, mc.player);
        }

        for (Entry e : ENTRIES.values()) {
            if (!e.initialized || ((simTick + e.instanceHash) & 3L) == 0L) {
                LIGHT_POS.set(e.bottomPos.getX(), e.bottomPos.getY() + e.length / 2, e.bottomPos.getZ());
                e.cachedPackedLight = level.hasChunkAt(LIGHT_POS)
                        ? LevelRenderer.getLightColor(level, LIGHT_POS)
                        : LightTexture.FULL_BRIGHT;
                e.initialized = true;
            }
            boolean highDetail = distSqToPlayer(e, mc.player) <= 12.0 * 12.0;
            if (((simTick + e.instanceHash) & (highDetail ? 1L : 3L)) != 0L) {
                continue;
            }
            double stepDt = highDetail ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }

            if (entityPush) {
                applyWakePush(e);
            }
            double ax = -18.0 * e.pushX - 6.5 * e.velX;
            double az = -18.0 * e.pushZ - 6.5 * e.velZ;
            e.velX += ax * stepDt;
            e.velZ += az * stepDt;
            e.pushX += e.velX * stepDt;
            e.pushZ += e.velZ * stepDt;

            double maxWake = Math.min(2.0, 0.45 * e.length);
            double wakeMag = Math.sqrt(e.pushX * e.pushX + e.pushZ * e.pushZ);
            if (wakeMag > maxWake) {
                double s = maxWake / wakeMag;
                e.pushX *= s;
                e.pushZ *= s;
            }

            double phase = PHASE_SCALE * (e.bottomPos.getX() + e.bottomPos.getZ());
            double phaseCross = PHASE_SCALE * (e.bottomPos.getX() - e.bottomPos.getZ());
            double amp = e.kind == Kind.CORAL ? 0.09 : Math.min(1.35, 0.16 * e.length);
            double curX = amp * (0.78 * Math.sin(CURRENT_OMEGA * timeSec + phase)
                    + 0.22 * Math.sin(1.45 * timeSec + phaseCross));
            double curZ = amp * (0.78 * Math.cos(0.75 * timeSec + phaseCross)
                    + 0.22 * Math.cos(1.30 * timeSec + phase));

            double tipX = curX + e.pushX;
            double tipZ = curZ + e.pushZ;

            double maxTip = e.kind == Kind.CORAL ? 0.22 : Math.min(2.4, e.length * 0.32);
            double tipMag = Math.sqrt(tipX * tipX + tipZ * tipZ);
            if (tipMag > maxTip && tipMag > 1e-9) {
                double s = maxTip / tipMag;
                tipX *= s;
                tipZ *= s;
            }

            if (Math.abs(tipX - e.stableTipX) >= HYSTERESIS_BLOCKS) {
                e.stableTipX = Math.rint(tipX * 16.0) / 16.0;
            }
            if (Math.abs(tipZ - e.stableTipZ) >= HYSTERESIS_BLOCKS) {
                e.stableTipZ = Math.rint(tipZ * 16.0) / 16.0;
            }
            double angle = Math.atan2(
                    Math.sqrt(e.stableTipX * e.stableTipX + e.stableTipZ * e.stableTipZ),
                    Math.max(1, e.length));
            e.stableYComp = (float) Math.cos(angle * 0.65);
        }
    }

    private static void retireEntry(Entry e) {
        if (RETIRING.size() >= MAX_RETIRING) {
            RETIRING.remove(0);
        }
        RETIRING.add(new RetiringPlant(e));
    }

    private static int maxEntriesFor(ReVoxQuality quality) {
        return switch (quality) {
            case LOW -> 24;
            case STANDARD -> 40;
            case HIGH -> 64;
            case OFF -> 0;
        };
    }

    private static void clearWithDirtySections(Minecraft mc) {
        DIRTY_SCRATCH.clear();
        for (Entry e : ENTRIES.values()) {
            retireEntry(e);
            collectColumnPositions(e, DIRTY_SCRATCH);
        }
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        scanCursor = 0;
        DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
    }

    private static void trimToBudget(Player player, int maxEntries, List<BlockPos> dirtyOut) {
        List<Entry> sorted = new ArrayList<>(ENTRIES.values());
        sorted.sort((a, b) -> Double.compare(distSqToPlayer(a, player), distSqToPlayer(b, player)));
        for (int i = Math.max(0, maxEntries); i < sorted.size(); i++) {
            Entry excess = sorted.get(i);
            if (ENTRIES.remove(excess.bottomPos, excess)) {
                retireEntry(excess);
                removeDynamicBlocks(excess, dirtyOut);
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
            if (section == null || section.hasOnlyAir() || !section.maybeHas(DynamicBlockTargets::isUnderwaterPlant)) {
                continue;
            }
            int baseY = minY + (si << 4);
            for (int ly = 0; ly < 16; ly++) {
                int wy = baseY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = baseX + lx;
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState state = section.getBlockState(lx, ly, lz);
                        if (!isEligibleUnderwater(state)) {
                            continue;
                        }
                        Block b = state.getBlock();
                        if (b == Blocks.SEAGRASS) {
                            pos.set(wx, wy, baseZ + lz);
                            if (DYNAMIC_BLOCKS.contains(pos)) {
                                continue;
                            }
                            tryRegister(level, player, maxEntries, pos.immutable(), Kind.SEAGRASS,
                                    new BlockState[] { state }, simTick, dirtyOut);
                        } else if (DynamicBlockTargets.isLiveCoral(state)) {
                            pos.set(wx, wy, baseZ + lz);
                            if (DYNAMIC_BLOCKS.contains(pos)) {
                                continue;
                            }
                            tryRegister(level, player, maxEntries, pos.immutable(), Kind.CORAL,
                                    new BlockState[] { state }, simTick, dirtyOut);
                        } else if (b == Blocks.TALL_SEAGRASS) {
                            if (state.hasProperty(DoublePlantBlock.HALF)
                                    && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
                                pos.set(wx, wy, baseZ + lz);
                                if (DYNAMIC_BLOCKS.contains(pos)) {
                                    continue;
                                }
                                BlockState upper = level.getBlockState(pos.above());
                                if (upper.is(Blocks.TALL_SEAGRASS) && isEligibleUnderwater(upper)) {
                                    tryRegister(level, player, maxEntries, pos.immutable(), Kind.TALL_SEAGRASS,
                                            new BlockState[] { state, upper }, simTick, dirtyOut);
                                }
                            }
                        } else if (b == Blocks.KELP || b == Blocks.KELP_PLANT) {
                            pos.set(wx, wy, baseZ + lz);
                            if (DYNAMIC_BLOCKS.contains(pos)) {
                                continue;
                            }
                            if (!isKelp(level.getBlockState(pos.above()))) {
                                traceKelpFromTop(level, player, maxEntries, pos, simTick, dirtyOut);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void traceKelpFromTop(ClientLevel level, Player player, int maxEntries, BlockPos topPos,
                                         long simTick, List<BlockPos> dirtyOut) {
        List<BlockState> collected = new ArrayList<>(MAX_KELP_BLOCKS);
        BlockPos cursor = topPos;
        BlockState cur = level.getBlockState(cursor);
        while (collected.size() < MAX_KELP_BLOCKS && isKelp(cur)) {
            collected.add(cur);
            cursor = cursor.below();
            cur = level.getBlockState(cursor);
        }
        if (collected.isEmpty() || cur.isAir()) {
            return;
        }
        BlockPos bottomPos = cursor.above().immutable();
        BlockState[] ordered = new BlockState[collected.size()];
        for (int i = 0; i < collected.size(); i++) {
            ordered[i] = collected.get(collected.size() - 1 - i);
        }
        tryRegister(level, player, maxEntries, bottomPos, Kind.KELP, ordered, simTick, dirtyOut);
    }

    private static void tryRegister(ClientLevel level, Player player, int maxEntries, BlockPos bottomPos,
                                    Kind kind, BlockState[] states, long simTick, List<BlockPos> dirtyOut) {
        if (ENTRIES.containsKey(bottomPos) || maxEntries <= 0) {
            return;
        }
        double distSq = distSqToPlayer(bottomPos, states.length, player);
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
                double d = distSqToPlayer(existing, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || Math.sqrt(farthestDistSq) - Math.sqrt(distSq) < EVICT_MARGIN_BLOCKS) {
                return;
            }
            if (ENTRIES.remove(farthest.bottomPos, farthest)) {
                evictionsThisTick++;
                retireEntry(farthest);
                removeDynamicBlocks(farthest, dirtyOut);
            }
        }
        Vec3 off = states[0].getOffset(level, bottomPos);
        Entry entry = new Entry(bottomPos, kind, states, off, simTick);
        LIGHT_POS.set(bottomPos.getX(), bottomPos.getY() + entry.length / 2, bottomPos.getZ());
        entry.cachedPackedLight = level.hasChunkAt(LIGHT_POS)
                ? LevelRenderer.getLightColor(level, LIGHT_POS)
                : LightTexture.FULL_BRIGHT;
        entry.initialized = true;
        addDynamicBlocks(entry, dirtyOut);
        ENTRIES.put(bottomPos, entry);
    }

    private static ValidatedColumn validateExisting(ClientLevel level, Entry e) {
        if (e.kind == Kind.SEAGRASS) {
            BlockState s = level.getBlockState(e.bottomPos);
            return (s.is(Blocks.SEAGRASS) && isEligibleUnderwater(s))
                    ? new ValidatedColumn(e.bottomPos, new BlockState[] { s })
                    : null;
        }
        if (e.kind == Kind.CORAL) {
            BlockState s = level.getBlockState(e.bottomPos);
            return (DynamicBlockTargets.isLiveCoral(s) && isEligibleUnderwater(s))
                    ? new ValidatedColumn(e.bottomPos, new BlockState[] { s })
                    : null;
        }
        if (e.kind == Kind.TALL_SEAGRASS) {
            BlockState lower = level.getBlockState(e.bottomPos);
            BlockState upper = level.getBlockState(e.bottomPos.above());
            if (!lower.is(Blocks.TALL_SEAGRASS) || !upper.is(Blocks.TALL_SEAGRASS)
                    || !isEligibleUnderwater(lower) || !isEligibleUnderwater(upper)) {
                return null;
            }
            return new ValidatedColumn(e.bottomPos, new BlockState[] { lower, upper });
        }
        if (level.getBlockState(e.bottomPos.below()).isAir()) {
            return null;
        }
        BlockPos topCursor = e.bottomPos;
        int steps = 0;
        while (steps < MAX_KELP_BLOCKS + 4 && isKelp(level.getBlockState(topCursor))) {
            topCursor = topCursor.above();
            steps++;
        }
        if (steps == 0) {
            return null;
        }
        BlockPos topPos = topCursor.below();
        int len = Math.min(MAX_KELP_BLOCKS, steps);
        BlockPos newBottom = topPos.below(len - 1).immutable();
        BlockState[] states = new BlockState[len];
        for (int i = 0; i < len; i++) {
            BlockState s = level.getBlockState(newBottom.above(i));
            if (!isKelp(s)) {
                return null;
            }
            states[i] = s;
        }
        return new ValidatedColumn(newBottom, states);
    }

    private static boolean statesChanged(BlockState[] prev, BlockState[] next) {
        if (prev.length != next.length) {
            return true;
        }
        for (int i = 0; i < prev.length; i++) {
            if (!prev[i].equals(next[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean isKelp(BlockState state) {
        return state != null
                && (state.is(Blocks.KELP) || state.is(Blocks.KELP_PLANT))
                && isEligibleUnderwater(state);
    }

    private static void addDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        BlockPos c = e.bottomPos;
        for (int i = 0; i < e.length; i++) {
            BlockPos imm = c.immutable();
            DYNAMIC_BLOCKS.add(imm);
            dirtyOut.add(imm);
            c = c.above();
        }
    }

    private static void removeDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        BlockPos c = e.bottomPos;
        for (int i = 0; i < e.length; i++) {
            BlockPos imm = c.immutable();
            DYNAMIC_BLOCKS.remove(imm);
            dirtyOut.add(imm);
            c = c.above();
        }
    }

    private static void collectColumnPositions(Entry e, List<BlockPos> out) {
        BlockPos c = e.bottomPos;
        for (int i = 0; i < e.length; i++) {
            out.add(c.immutable());
            c = c.above();
        }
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
            double vx = living.getX() - living.xo;
            double vz = living.getZ() - living.zo;
            if (vx * vx + vz * vz < 0.008 * 0.008) {
                continue;
            }
            EntitySample sample = ENTITY_POOL[entityCount++];
            sample.x = living.getX();
            sample.y = living.getY() + living.getBbHeight() * 0.5;
            sample.z = living.getZ();
            sample.vx = vx;
            sample.vz = vz;
        }
    }

    private static void applyWakePush(Entry e) {
        if (entityCount == 0) {
            return;
        }
        double cx = e.bottomPos.getX() + 0.5 + e.visualOffset.x;
        double cz = e.bottomPos.getZ() + 0.5 + e.visualOffset.z;
        double minY = e.bottomPos.getY();
        double maxY = minY + e.length;
        for (int i = 0; i < entityCount; i++) {
            EntitySample s = ENTITY_POOL[i];
            if (s.y < minY - 0.75 || s.y > maxY + 0.75) {
                continue;
            }
            double dx = cx - s.x;
            double dz = cz - s.z;
            double dSq = dx * dx + dz * dz;
            if (dSq > 1.4 * 1.4) {
                continue;
            }
            double dist = Math.sqrt(Math.max(0.04, dSq));
            double pushScale = (1.0 - dist / 1.4) * 0.55;
            e.velX += (dx / dist) * pushScale + s.vx * 1.8;
            e.velZ += (dz / dist) * pushScale + s.vz * 1.8;
        }
    }

    public static void renderShells(ShellBatch batch, Vec3 camPos,
                                    float lookX, float lookY, float lookZ, boolean cullBehind) {
        boolean active = VoxelSwayConfigState.isUnderwaterPlantsActive();
        if ((!active || ENTRIES.isEmpty()) && RETIRING.isEmpty()) {
            return;
        }
        double maxDistSq = batch.shadowPass ? (16.0 * 16.0) : (24.0 * 24.0);

        if (active) {
            for (Entry e : ENTRIES.values()) {
                float offX = (float) (e.bottomPos.getX() + e.visualOffset.x - camPos.x);
                float offY = (float) (e.bottomPos.getY() + e.visualOffset.y - camPos.y);
                float offZ = (float) (e.bottomPos.getZ() + e.visualOffset.z - camPos.z);
                float halfSpan = e.length * 0.5f;
                if (!isVisible(offX + 0.5f, offY + halfSpan, offZ + 0.5f, halfSpan + 1.0f, maxDistSq,
                        lookX, lookY, lookZ, cullBehind)) {
                    continue;
                }
                for (int i = 0; i < e.length; i++) {
                    StackedShellRenderer.emitSteppedSegment(batch, e.states[i], offX, offY, offZ,
                            e.stableTipX, e.stableTipZ, e.stableYComp, i, e.length,
                            false, false, -1, e.cachedPackedLight, false);
                }
            }
        }

        for (int rIdx = 0; rIdx < RETIRING.size(); rIdx++) {
            RetiringPlant r = RETIRING.get(rIdx);
            float offX = (float) (r.wx - camPos.x);
            float offY = (float) (r.wy - camPos.y);
            float offZ = (float) (r.wz - camPos.z);
            if (offX * offX + offY * offY + offZ * offZ > maxDistSq) {
                continue;
            }
            for (int i = 0; i < r.states.length; i++) {
                StackedShellRenderer.emitSteppedSegment(batch, r.states[i], offX, offY, offZ,
                        r.tipX, r.tipZ, r.yComp, i, r.states.length,
                        false, false, -1, r.packedLight, false);
            }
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

    private static double distSqToPlayer(Entry e, Player player) {
        return distSqToPlayer(e.bottomPos, e.length, player);
    }

    private static double distSqToPlayer(BlockPos bottomPos, int len, Player player) {
        double dx = (bottomPos.getX() + 0.5) - player.getX();
        double dy = (bottomPos.getY() + len * 0.5) - player.getY();
        double dz = (bottomPos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
