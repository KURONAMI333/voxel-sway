package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.core.sim.PendulumSolver;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime.WorldPassBatch;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import java.util.ArrayList;
import java.util.Arrays;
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
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Simulates and renders hanging/vine plants ({@code vine}, {@code cave_vines}, {@code weeping_vines},
 * {@code twisting_vines}, {@code hanging_roots}) up to 8 blocks long, baked into 2-block chunks so
 * long columns never clip against {@link VoxelField}'s 36^3 limit.
 */
public final class VoxHangingPlantService {

    private static final int MAX_CHAIN_BLOCKS = 8;
    private static final int MAX_CHUNKS = 4;
    private static final int CHUNKS_PER_TICK = 3;
    private static final double SCAN_RADIUS = 22.0;
    private static final double EXIT_RADIUS = 26.0;
    private static final double SCAN_RADIUS_SQ = SCAN_RADIUS * SCAN_RADIUS;
    private static final double EXIT_RADIUS_SQ = EXIT_RADIUS * EXIT_RADIUS;
    private static final double MAX_SWING_RAD = Math.toRadians(20.0);
    private static final double EVICT_MARGIN_BLOCKS = 3.0;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 1;
    private static final int ENTITY_POOL_CAP = 32;

    private enum PlantKind {
        CAVE_VINE,
        WEEPING_VINE,
        TWISTING_VINE,
        HANGING_ROOTS,
        VINE
    }

    private record TracedColumn(
            BlockPos anchorPos,
            PlantKind kind,
            boolean upward,
            BlockState[] states,
            boolean[] wallPinned,
            Vec3 visualOffset
    ) {
    }

    private static final class EntitySample {
        double x, y, z, vx, vz;
    }

    private static final class Entry {
        final BlockPos anchorPos;
        final PlantKind kind;
        final boolean upward;
        final int length;
        final int chunkCount;
        final int instanceHash;
        final long createdTick;
        final BlockState[] states;
        final boolean[] wallPinned;
        final int[] tints;
        final PendulumSolver solver;
        final BakedVoxelMesh[] colorChunks = new BakedVoxelMesh[MAX_CHUNKS];
        final BakedVoxelMesh[] shadowChunks = new BakedVoxelMesh[MAX_CHUNKS];
        final double anchorX;
        final double anchorY;
        final double anchorZ;
        int cachedPackedLight = LightTexture.FULL_BRIGHT;
        boolean meshedOnce;

        Entry(TracedColumn col, int[] tints, long createdTick) {
            this.anchorPos = col.anchorPos();
            this.kind = col.kind();
            this.upward = col.upward();
            this.states = col.states();
            this.wallPinned = col.wallPinned();
            this.length = this.states.length;
            this.chunkCount = (this.length + 1) / 2;
            this.tints = tints;
            this.createdTick = createdTick;
            this.instanceHash = this.anchorPos.hashCode();
            this.solver = new PendulumSolver(this.length, false);
            this.solver.setHysteresis(0.55);
            Vec3 off = col.visualOffset();
            this.anchorX = this.anchorPos.getX() + off.x;
            this.anchorY = (this.upward ? this.anchorPos.getY() : this.anchorPos.getY() + 1.0) + off.y;
            this.anchorZ = this.anchorPos.getZ() + off.z;
            for (int c = 0; c < this.chunkCount; c++) {
                this.colorChunks[c] = new BakedVoxelMesh(128);
                this.shadowChunks[c] = new BakedVoxelMesh(64);
            }
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final VoxelField SCRATCH_FIELD = new VoxelField();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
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

    private VoxHangingPlantService() {
    }

    public static void clear() {
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        scanCursor = 0;
    }

    public static void onConfigDisabled(Minecraft mc) {
        if (!ENTRIES.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
            clearWithDirtySections(mc);
        }
    }

    public static void clearTextures() {
        for (Entry e : ENTRIES.values()) {
            e.meshedOnce = false;
        }
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        ReVoxQuality quality = ReVoxEngine.qualityPreset();
        if (quality == ReVoxQuality.OFF || !VoxelSwayConfigState.isHangingPlantsActive()) {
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

        // 1. Validate existing columns (exit hysteresis, unload, destruction/berry harvest/growth).
        List<Entry> replacements = null;
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.anchorPos)) {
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
            TracedColumn traced = validateExisting(level, e);
            if (traced == null) {
                it.remove();
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                continue;
            }
            if (hasColumnChanged(e, traced)) {
                removeDynamicBlocks(e, DIRTY_SCRATCH);
                Entry rebuilt = new Entry(traced, sampleTints(mc, level, traced), simTick);
                addDynamicBlocks(rebuilt, DIRTY_SCRATCH);
                if (replacements == null) {
                    replacements = new ArrayList<>();
                }
                replacements.add(rebuilt);
            }
        }
        if (replacements != null) {
            for (Entry r : replacements) {
                ENTRIES.put(r.anchorPos, r);
            }
        }

        // 2. Enforce quality cap (LOW=32, STANDARD=64, HIGH=96).
        int maxEntries = maxEntriesFor(quality);
        if (ENTRIES.size() > maxEntries) {
            trimToBudget(mc.player, maxEntries, DIRTY_SCRATCH);
        }

        // 3. Distributed rolling chunk scan (max 3 chunks per tick).
        scanRolling(mc, level, mc.player, maxEntries, simTick, DIRTY_SCRATCH);

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 4. Snapshot nearby moving living entities once, then refresh light + step & bake.
        boolean entityPush = ReVoxEngine.playerPush();
        if (entityPush) {
            collectNearbyEntities(level, mc.player);
        }

        for (Entry e : ENTRIES.values()) {
            if (!e.meshedOnce || ((simTick + e.instanceHash) & 3L) == 0L) {
                int midOffset = e.length / 2;
                int ly = e.upward ? (e.anchorPos.getY() + midOffset) : (e.anchorPos.getY() - midOffset);
                LIGHT_POS.set(e.anchorPos.getX(), ly, e.anchorPos.getZ());
                e.cachedPackedLight = level.hasChunkAt(LIGHT_POS)
                        ? LevelRenderer.getLightColor(level, LIGHT_POS)
                        : LightTexture.FULL_BRIGHT;
            }
            boolean highDetail = distSqToPlayer(e, mc.player) <= 14.0 * 14.0;
            if (e.meshedOnce && ((simTick + e.instanceHash) & (highDetail ? 1L : 3L)) != 0L) {
                continue;
            }
            double stepDt = highDetail ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }
            double midY = e.upward ? (e.anchorY + e.length * 0.5) : (e.anchorY - e.length * 0.5);
            float[] wind = VoxelSwayClientRuntime.sampleWind(
                    level, e.anchorX + 0.5, midY, e.anchorZ + 0.5, timeSec);
            e.solver.step(wind[0], wind[1], wind[2], timeSec, stepDt);
            if (entityPush) {
                applyEntityPush(e);
            }
            if (!e.meshedOnce || e.solver.wasStableChanged()) {
                remeshEntry(e);
                e.meshedOnce = true;
            }
        }
    }

    private static void retireEntry(Entry e) {
        if (!e.meshedOnce) {
            return;
        }
        float midY = e.upward ? (e.length * 0.5f) : (-e.length * 0.5f);
        float radius = e.length * 0.5f + 1.0f;
        boolean rot45 = e.kind != PlantKind.VINE;
        DynamicBlockRegistry.retireChunks(e.colorChunks, e.shadowChunks, e.chunkCount,
                e.anchorX, e.anchorY, e.anchorZ, midY, radius, e.cachedPackedLight, true, rot45);
    }

    private static int maxEntriesFor(ReVoxQuality quality) {
        return switch (quality) {
            case LOW -> 32;
            case STANDARD -> 64;
            case HIGH -> 96;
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
            if (ENTRIES.remove(excess.anchorPos, excess)) {
                retireEntry(excess);
                removeDynamicBlocks(excess, dirtyOut);
            }
        }
    }

    private static void scanRolling(Minecraft mc, ClientLevel level, Player player, int maxEntries,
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
            scanChunk(mc, level, player, maxEntries, pcx + dcx, pcz + dcz, simTick, dirtyOut);
        }
        scanCursor = (scanCursor + steps) % totalChunks;
    }

    private static void scanChunk(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                  int cx, int cz, long simTick, List<BlockPos> dirtyOut) {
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
            if (section == null || section.hasOnlyAir() || !section.maybeHas(DynamicBlockTargets::isHangingPlant)) {
                continue;
            }
            int baseY = minY + (si << 4);
            for (int ly = 0; ly < 16; ly++) {
                int wy = baseY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = baseX + lx;
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState state = section.getBlockState(lx, ly, lz);
                        PlantKind kind = classify(state);
                        if (kind == null) {
                            continue;
                        }
                        pos.set(wx, wy, lz + baseZ);
                        if (DYNAMIC_BLOCKS.contains(pos)) {
                            continue;
                        }
                        TracedColumn traced = traceFromTip(level, pos, state, kind);
                        if (traced == null) {
                            continue;
                        }
                        tryRegister(mc, level, player, maxEntries, traced, simTick, dirtyOut);
                    }
                }
            }
        }
    }

    private static void tryRegister(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                    TracedColumn traced, long simTick, List<BlockPos> dirtyOut) {
        if (ENTRIES.containsKey(traced.anchorPos()) || maxEntries <= 0) {
            return;
        }
        double distSq = distSqToPlayer(traced.anchorPos(), traced.upward(), traced.states().length, player);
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
            if (ENTRIES.remove(farthest.anchorPos, farthest)) {
                evictionsThisTick++;
                retireEntry(farthest);
                removeDynamicBlocks(farthest, dirtyOut);
            }
        }
        Entry entry = new Entry(traced, sampleTints(mc, level, traced), simTick);
        addDynamicBlocks(entry, dirtyOut);
        ENTRIES.put(entry.anchorPos, entry);
    }

    private static TracedColumn traceFromTip(ClientLevel level, BlockPos tipPos, BlockState tipState, PlantKind kind) {
        if (kind == PlantKind.HANGING_ROOTS) {
            BlockState above = level.getBlockState(tipPos.above());
            if (!isValidSupport(above) || tipState.is(above.getBlock())) {
                return null;
            }
            BlockPos imm = tipPos.immutable();
            return new TracedColumn(imm, kind, false,
                    new BlockState[] { tipState }, new boolean[] { false },
                    tipState.getOffset(level, imm));
        }
        if (kind == PlantKind.TWISTING_VINE) {
            if (classify(level.getBlockState(tipPos.above())) == PlantKind.TWISTING_VINE) {
                return null;
            }
            List<BlockState> collected = new ArrayList<>(MAX_CHAIN_BLOCKS);
            BlockPos cursor = tipPos;
            BlockState curState = tipState;
            while (collected.size() < MAX_CHAIN_BLOCKS && classify(curState) == PlantKind.TWISTING_VINE) {
                collected.add(curState);
                cursor = cursor.below();
                curState = level.getBlockState(cursor);
            }
            if (!isValidSupport(curState)) {
                return null;
            }
            BlockPos bottomPos = cursor.above().immutable();
            BlockState[] ordered = new BlockState[collected.size()];
            for (int i = 0; i < collected.size(); i++) {
                ordered[i] = collected.get(collected.size() - 1 - i);
            }
            return new TracedColumn(bottomPos, kind, true, ordered, new boolean[ordered.length], Vec3.ZERO);
        }

        // Downward hanging families: CAVE_VINE, WEEPING_VINE, VINE.
        if (classify(level.getBlockState(tipPos.below())) == kind) {
            return null;
        }

        List<BlockState> collected = new ArrayList<>(MAX_CHAIN_BLOCKS);
        List<Boolean> pinnedList = new ArrayList<>(MAX_CHAIN_BLOCKS);
        boolean anyUnpinned = false;
        BlockPos cursor = tipPos;
        BlockState curState = tipState;
        while (collected.size() < MAX_CHAIN_BLOCKS && classify(curState) == kind) {
            collected.add(curState);
            boolean pin = kind == PlantKind.VINE && hasAdjacentSolid(level, cursor, curState);
            pinnedList.add(pin);
            if (!pin) {
                anyUnpinned = true;
            }
            cursor = cursor.above();
            curState = level.getBlockState(cursor);
        }

        // Fully wall-pinned vines do not sway; keep them vanilla so they never waste budget or shift.
        if (kind == PlantKind.VINE && !anyUnpinned) {
            return null;
        }

        BlockPos topPos = cursor.below().immutable();
        if (kind == PlantKind.VINE) {
            boolean topHasSupport = isValidSupport(curState)
                    || hasAdjacentSolid(level, topPos, collected.get(collected.size() - 1));
            if (!topHasSupport) {
                return null;
            }
        } else if (!isValidSupport(curState)) {
            return null;
        }

        int n = collected.size();
        BlockState[] ordered = new BlockState[n];
        boolean[] pinned = new boolean[n];
        for (int i = 0; i < n; i++) {
            ordered[i] = collected.get(n - 1 - i);
            pinned[i] = pinnedList.get(n - 1 - i);
        }
        return new TracedColumn(topPos, kind, false, ordered, pinned, Vec3.ZERO);
    }

    private static TracedColumn validateExisting(ClientLevel level, Entry e) {
        if (e.kind == PlantKind.HANGING_ROOTS) {
            BlockState s = level.getBlockState(e.anchorPos);
            if (!s.is(Blocks.HANGING_ROOTS) || !isValidSupport(level.getBlockState(e.anchorPos.above()))) {
                return null;
            }
            return new TracedColumn(e.anchorPos, e.kind, false,
                    new BlockState[] { s }, new boolean[] { false }, s.getOffset(level, e.anchorPos));
        }
        if (e.upward) {
            if (!isValidSupport(level.getBlockState(e.anchorPos.below()))) {
                return null;
            }
            List<BlockState> states = new ArrayList<>(MAX_CHAIN_BLOCKS);
            BlockPos cursor = e.anchorPos;
            for (int i = 0; i < MAX_CHAIN_BLOCKS; i++) {
                BlockState s = level.getBlockState(cursor);
                if (classify(s) != PlantKind.TWISTING_VINE) {
                    break;
                }
                states.add(s);
                cursor = cursor.above();
            }
            if (states.isEmpty()) {
                return null;
            }
            if (states.size() == MAX_CHAIN_BLOCKS && classify(level.getBlockState(cursor)) == PlantKind.TWISTING_VINE) {
                return null;
            }
            return new TracedColumn(e.anchorPos, e.kind, true,
                    states.toArray(BlockState[]::new), new boolean[states.size()], Vec3.ZERO);
        }

        BlockState aboveAnchor = level.getBlockState(e.anchorPos.above());
        BlockState topState = level.getBlockState(e.anchorPos);
        if (classify(topState) != e.kind) {
            return null;
        }
        if (e.kind == PlantKind.VINE) {
            if (!isValidSupport(aboveAnchor) && !hasAdjacentSolid(level, e.anchorPos, topState)) {
                return null;
            }
        } else if (!isValidSupport(aboveAnchor)) {
            return null;
        }

        List<BlockState> states = new ArrayList<>(MAX_CHAIN_BLOCKS);
        boolean[] pinned = new boolean[MAX_CHAIN_BLOCKS];
        boolean anyUnpinned = false;
        BlockPos cursor = e.anchorPos;
        for (int i = 0; i < MAX_CHAIN_BLOCKS; i++) {
            BlockState s = level.getBlockState(cursor);
            if (classify(s) != e.kind) {
                break;
            }
            states.add(s);
            boolean pin = e.kind == PlantKind.VINE && hasAdjacentSolid(level, cursor, s);
            pinned[i] = pin;
            if (!pin) {
                anyUnpinned = true;
            }
            cursor = cursor.below();
        }
        if (states.isEmpty() || (e.kind == PlantKind.VINE && !anyUnpinned)) {
            return null;
        }
        if (states.size() == MAX_CHAIN_BLOCKS && classify(level.getBlockState(cursor)) == e.kind) {
            return null;
        }
        return new TracedColumn(e.anchorPos, e.kind, false,
                states.toArray(BlockState[]::new), Arrays.copyOf(pinned, states.size()), Vec3.ZERO);
    }

    private static boolean hasColumnChanged(Entry e, TracedColumn traced) {
        if (traced.states().length != e.length) {
            return true;
        }
        for (int i = 0; i < e.length; i++) {
            if (!e.states[i].equals(traced.states()[i]) || e.wallPinned[i] != traced.wallPinned()[i]) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAdjacentSolid(ClientLevel level, BlockPos pos, BlockState state) {
        return checkFaceSolid(level, pos, state, VineBlock.NORTH, Direction.NORTH)
                || checkFaceSolid(level, pos, state, VineBlock.SOUTH, Direction.SOUTH)
                || checkFaceSolid(level, pos, state, VineBlock.EAST, Direction.EAST)
                || checkFaceSolid(level, pos, state, VineBlock.WEST, Direction.WEST);
    }

    private static boolean checkFaceSolid(ClientLevel level, BlockPos pos, BlockState state,
                                          net.minecraft.world.level.block.state.properties.BooleanProperty prop,
                                          Direction dir) {
        if (!state.hasProperty(prop) || !state.getValue(prop)) {
            return false;
        }
        BlockState neighbor = level.getBlockState(pos.relative(dir));
        return !neighbor.isAir() && !neighbor.is(Blocks.VINE) && neighbor.blocksMotion();
    }

    private static boolean isValidSupport(BlockState state) {
        return state != null && !state.isAir() && !state.liquid();
    }

    private static PlantKind classify(BlockState state) {
        if (state == null) {
            return null;
        }
        Block b = state.getBlock();
        if (b == Blocks.CAVE_VINES || b == Blocks.CAVE_VINES_PLANT) {
            return PlantKind.CAVE_VINE;
        }
        if (b == Blocks.WEEPING_VINES || b == Blocks.WEEPING_VINES_PLANT) {
            return PlantKind.WEEPING_VINE;
        }
        if (b == Blocks.TWISTING_VINES || b == Blocks.TWISTING_VINES_PLANT) {
            return PlantKind.TWISTING_VINE;
        }
        if (b == Blocks.HANGING_ROOTS) {
            return PlantKind.HANGING_ROOTS;
        }
        if (b == Blocks.VINE) {
            return PlantKind.VINE;
        }
        return null;
    }

    private static int[] sampleTints(Minecraft mc, ClientLevel level, TracedColumn col) {
        int[] tints = new int[col.states().length];
        if (col.kind() != PlantKind.VINE) {
            Arrays.fill(tints, -1);
            return tints;
        }
        BlockPos.MutableBlockPos p = col.anchorPos().mutable();
        for (int i = 0; i < tints.length; i++) {
            tints[i] = mc.getBlockColors().getColor(col.states()[i], level, p, 0);
            p.move(Direction.DOWN);
        }
        return tints;
    }

    private static void addDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        Direction step = e.upward ? Direction.UP : Direction.DOWN;
        BlockPos c = e.anchorPos;
        for (int i = 0; i < e.length; i++) {
            BlockPos imm = c.immutable();
            DYNAMIC_BLOCKS.add(imm);
            dirtyOut.add(imm);
            c = c.relative(step);
        }
    }

    private static void removeDynamicBlocks(Entry e, List<BlockPos> dirtyOut) {
        Direction step = e.upward ? Direction.UP : Direction.DOWN;
        BlockPos c = e.anchorPos;
        for (int i = 0; i < e.length; i++) {
            BlockPos imm = c.immutable();
            DYNAMIC_BLOCKS.remove(imm);
            dirtyOut.add(imm);
            c = c.relative(step);
        }
    }

    private static void collectColumnPositions(Entry e, List<BlockPos> out) {
        Direction step = e.upward ? Direction.UP : Direction.DOWN;
        BlockPos c = e.anchorPos;
        for (int i = 0; i < e.length; i++) {
            out.add(c.immutable());
            c = c.relative(step);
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

    private static void applyEntityPush(Entry e) {
        if (entityCount == 0) {
            return;
        }
        double cx = e.anchorX + 0.5;
        double cz = e.anchorZ + 0.5;
        double minY = e.upward ? e.anchorY : e.anchorY - e.length;
        double maxY = e.upward ? e.anchorY + e.length : e.anchorY;
        for (int i = 0; i < entityCount; i++) {
            EntitySample s = ENTITY_POOL[i];
            if (s.y < minY - 0.8 || s.y > maxY + 0.8) {
                continue;
            }
            double dx = s.x - cx;
            double dz = s.z - cz;
            if (dx * dx + dz * dz <= 1.35 * 1.35) {
                e.solver.applyImpulse(s.vx * 0.14, s.vz * 0.14);
            }
        }
    }

    private static void remeshEntry(Entry e) {
        double rawTx = e.solver.stableTiltX();
        double rawTz = e.solver.stableTiltZ();
        double mag = Math.sqrt(rawTx * rawTx + rawTz * rawTz);
        double clampedMag = Math.min(mag, MAX_SWING_RAD);
        double scale = mag > 1e-9 ? (clampedMag / mag) : 0.0;
        double tx = rawTx * scale;
        double tz = rawTz * scale;
        double yComp = Math.cos(clampedMag * 0.65);

        if (e.kind == PlantKind.VINE) {
            double vineTipX = Math.sin(tx) * Math.min(e.length, 3.0) * 0.35;
            double vineTipZ = Math.sin(tz) * Math.min(e.length, 3.0) * 0.35;
            for (int c = 0; c < e.chunkCount; c++) {
                int iStart = c * 2;
                int iEnd = Math.min(e.length, iStart + 2);
                int originVy = -(iStart * 16 + 34);
                SCRATCH_FIELD.reset(-8, originVy, -8);
                for (int i = iStart; i < iEnd; i++) {
                    BlockState s = e.states[i];
                    int[] tex16 = PlantTextureCache.getTexture16(s);
                    boolean n = s.hasProperty(VineBlock.NORTH) && s.getValue(VineBlock.NORTH);
                    boolean so = s.hasProperty(VineBlock.SOUTH) && s.getValue(VineBlock.SOUTH);
                    boolean ea = s.hasProperty(VineBlock.EAST) && s.getValue(VineBlock.EAST);
                    boolean w = s.hasProperty(VineBlock.WEST) && s.getValue(VineBlock.WEST);
                    boolean u = s.hasProperty(VineBlock.UP) && s.getValue(VineBlock.UP);
                    PlantTextureCache.rasterizeVineFace(
                            SCRATCH_FIELD, tex16, e.tints[i], n, so, ea, w, u,
                            -(i + 1.0), vineTipX, vineTipZ, i, e.length, e.wallPinned[i]);
                }
                VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, e.colorChunks[c], e.shadowChunks[c]);
            }
            return;
        }

        double worldTipX = Math.sin(tx) * e.length;
        double worldTipZ = Math.sin(tz) * e.length;
        // Transform tip sway into -45 deg local frame so +45 deg Y submit restores exact world sway.
        double tipOffX = (worldTipX - worldTipZ) * VoxelSwayClientRuntime.INV_SQRT2;
        double tipOffZ = (worldTipX + worldTipZ) * VoxelSwayClientRuntime.INV_SQRT2;
        boolean ceilingHung = !e.upward;

        for (int c = 0; c < e.chunkCount; c++) {
            int iStart = c * 2;
            int iEnd = Math.min(e.length, iStart + 2);

            double s0 = iStart / (double) e.length;
            double s1 = iEnd / (double) e.length;
            double f0 = 0.35 * s0 + 0.65 * s0 * s0;
            double f1 = 0.35 * s1 + 0.65 * s1 * s1;
            double minDx = Math.min(tipOffX * f0, tipOffX * f1);
            double minDz = Math.min(tipOffZ * f0, tipOffZ * f1);
            double minPy = ceilingHung ? (-iEnd * yComp) : (iStart * yComp);

            int originVx = (int) Math.floor(minDx * 16.0) - 2;
            int originVy = (int) Math.floor(minPy * 16.0) - 2;
            int originVz = (int) Math.floor(minDz * 16.0) - 2;
            SCRATCH_FIELD.reset(originVx, originVy, originVz);

            for (int i = iStart; i < iEnd; i++) {
                BlockState segState = e.states[i];
                int[] tex16 = PlantTextureCache.getTexture16(segState);
                boolean emissiveBerries = e.kind == PlantKind.CAVE_VINE
                        && segState.hasProperty(CaveVines.BERRIES)
                        && segState.getValue(CaveVines.BERRIES);
                PlantTextureCache.rasterizeCrossPlantSegment(
                        SCRATCH_FIELD, tex16, e.tints[i],
                        tipOffX, tipOffZ, 0.0, yComp,
                        i, e.length, ceilingHung, emissiveBerries);
            }
            VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, e.colorChunks[c], e.shadowChunks[c]);
        }
    }

    public static void render(WorldPassBatch batch) {
        if (!VoxelSwayConfigState.isHangingPlantsActive()
                || ENTRIES.isEmpty() || !batch.hasServiceBudget()) {
            return;
        }
        double maxDistSq = batch.shadowPass ? (16.0 * 16.0) : (24.0 * 24.0);
        for (Entry e : ENTRIES.values()) {
            if (!e.meshedOnce) {
                continue;
            }
            if (!batch.hasServiceBudget()) {
                break;
            }
            float offX = (float) (e.anchorX - batch.camPos.x);
            float offY = (float) (e.anchorY - batch.camPos.y);
            float offZ = (float) (e.anchorZ - batch.camPos.z);
            float halfSpan = e.length * 0.5f;
            float midOffY = e.upward ? (offY + halfSpan) : (offY - halfSpan);
            if (!batch.isVisible(offX + 0.5f, midOffY, offZ + 0.5f, halfSpan + 1.0f, maxDistSq)) {
                continue;
            }
            boolean rot45 = e.kind != PlantKind.VINE;
            for (int c = 0; c < e.chunkCount; c++) {
                BakedVoxelMesh mesh = batch.shadowPass ? e.shadowChunks[c] : e.colorChunks[c];
                if (rot45) {
                    batch.submitRotated45(mesh, e.cachedPackedLight, offX, offY, offZ);
                } else {
                    batch.submit(mesh, e.cachedPackedLight, offX, offY, offZ);
                }
            }
        }
    }

    private static double distSqToPlayer(Entry e, Player player) {
        return distSqToPlayer(e.anchorPos, e.upward, e.length, player);
    }

    private static double distSqToPlayer(BlockPos anchor, boolean upward, int len, Player player) {
        double dx = (anchor.getX() + 0.5) - player.getX();
        double midY = upward ? (anchor.getY() + len * 0.5) : (anchor.getY() + 1.0 - len * 0.5);
        double dy = midY - player.getY();
        double dz = (anchor.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
