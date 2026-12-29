package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.core.sim.PendulumSolver;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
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
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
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
            boolean[] wallPinned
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
        final BlockState[] states;
        final boolean[] wallPinned;
        final int[] tints;
        final PendulumSolver solver;
        final BakedVoxelMesh[] colorChunks = new BakedVoxelMesh[MAX_CHUNKS];
        final BakedVoxelMesh[] shadowChunks = new BakedVoxelMesh[MAX_CHUNKS];
        final double anchorX;
        final double anchorY;
        final double anchorZ;
        boolean meshedOnce;

        Entry(TracedColumn col, int[] tints) {
            this.anchorPos = col.anchorPos();
            this.kind = col.kind();
            this.upward = col.upward();
            this.states = col.states();
            this.wallPinned = col.wallPinned();
            this.length = this.states.length;
            this.chunkCount = (this.length + 1) / 2;
            this.tints = tints;
            this.instanceHash = this.anchorPos.hashCode();
            this.solver = new PendulumSolver(this.length, false);
            this.solver.setHysteresis(0.55);
            this.anchorX = this.anchorPos.getX();
            this.anchorY = this.upward ? this.anchorPos.getY() : this.anchorPos.getY() + 1.0;
            this.anchorZ = this.anchorPos.getZ();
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
    private static final List<EntitySample> ENTITY_SCRATCH = new ArrayList<>(16);
    private static final List<BlockPos> DIRTY_SCRATCH = new ArrayList<>(32);
    private static int scanCursor;

    private VoxHangingPlantService() {
    }

    public static void clear() {
        ENTRIES.clear();
        DYNAMIC_BLOCKS.clear();
        scanCursor = 0;
    }

    public static void clearTextures() {
        for (Entry e : ENTRIES.values()) {
            e.meshedOnce = false;
        }
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return pos != null && DYNAMIC_BLOCKS.contains(pos);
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

        // 1. Validate existing columns (exit hysteresis, unload, destruction/berry harvest/growth).
        List<Entry> replacements = null;
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.anchorPos) || distSqToPlayer(e, mc.player) > EXIT_RADIUS_SQ) {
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
                Entry rebuilt = new Entry(traced, sampleTints(mc, level, traced));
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
        scanRolling(mc, level, mc.player, maxEntries, DIRTY_SCRATCH);

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 4. Snapshot nearby moving living entities once for O(1) push checks, then step & bake.
        boolean entityPush = ReVoxEngine.playerPush();
        if (entityPush) {
            collectNearbyEntities(level, mc.player);
        }

        for (Entry e : ENTRIES.values()) {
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
                removeDynamicBlocks(excess, dirtyOut);
            }
        }
    }

    private static void scanRolling(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                    List<BlockPos> dirtyOut) {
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
            scanChunk(mc, level, player, maxEntries, pcx + dcx, pcz + dcz, dirtyOut);
        }
        scanCursor = (scanCursor + steps) % totalChunks;
    }

    private static void scanChunk(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                  int cx, int cz, List<BlockPos> dirtyOut) {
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
                        TracedColumn traced = traceFromTip(level, pos, state, kind);
                        if (traced == null) {
                            continue;
                        }
                        tryRegister(mc, level, player, maxEntries, traced, dirtyOut);
                    }
                }
            }
        }
    }

    private static void tryRegister(Minecraft mc, ClientLevel level, Player player, int maxEntries,
                                    TracedColumn traced, List<BlockPos> dirtyOut) {
        if (ENTRIES.containsKey(traced.anchorPos()) || maxEntries <= 0) {
            return;
        }
        double distSq = distSqToPlayer(traced.anchorPos(), traced.upward(), traced.states().length, player);
        if (distSq > SCAN_RADIUS_SQ) {
            return;
        }
        if (ENTRIES.size() >= maxEntries) {
            Entry farthest = null;
            double farthestDistSq = -1.0;
            for (Entry existing : ENTRIES.values()) {
                double d = distSqToPlayer(existing, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || farthestDistSq <= distSq) {
                return;
            }
            if (ENTRIES.remove(farthest.anchorPos, farthest)) {
                removeDynamicBlocks(farthest, dirtyOut);
            }
        }
        Entry entry = new Entry(traced, sampleTints(mc, level, traced));
        addDynamicBlocks(entry, dirtyOut);
        ENTRIES.put(entry.anchorPos, entry);
    }

    private static TracedColumn traceFromTip(ClientLevel level, BlockPos tipPos, BlockState tipState, PlantKind kind) {
        if (kind == PlantKind.HANGING_ROOTS) {
            BlockState above = level.getBlockState(tipPos.above());
            if (!isValidSupport(above) || tipState.is(above.getBlock())) {
                return null;
            }
            return new TracedColumn(tipPos.immutable(), kind, false,
                    new BlockState[] { tipState }, new boolean[] { false });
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
            return new TracedColumn(bottomPos, kind, true, ordered, new boolean[ordered.length]);
        }

        // Downward hanging families: CAVE_VINE, WEEPING_VINE, VINE.
        if (classify(level.getBlockState(tipPos.below())) == kind) {
            return null;
        }
        if (kind == PlantKind.VINE && level.getBlockState(tipPos.below()).blocksMotion()
                && hasAdjacentSolid(level, tipPos, tipState)) {
            // Single/bottom wall vine resting on ground with solid backing; leave vanilla.
            boolean onlyWall = !tipState.hasProperty(VineBlock.UP) || !tipState.getValue(VineBlock.UP);
            if (onlyWall && classify(level.getBlockState(tipPos.above())) != PlantKind.VINE) {
                return null;
            }
        }

        List<BlockState> collected = new ArrayList<>(MAX_CHAIN_BLOCKS);
        List<Boolean> pinnedList = new ArrayList<>(MAX_CHAIN_BLOCKS);
        BlockPos cursor = tipPos;
        BlockState curState = tipState;
        while (collected.size() < MAX_CHAIN_BLOCKS && classify(curState) == kind) {
            collected.add(curState);
            pinnedList.add(kind == PlantKind.VINE && hasAdjacentSolid(level, cursor, curState));
            cursor = cursor.above();
            curState = level.getBlockState(cursor);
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
        return new TracedColumn(topPos, kind, false, ordered, pinned);
    }

    private static TracedColumn validateExisting(ClientLevel level, Entry e) {
        if (e.kind == PlantKind.HANGING_ROOTS) {
            BlockState s = level.getBlockState(e.anchorPos);
            if (!s.is(Blocks.HANGING_ROOTS) || !isValidSupport(level.getBlockState(e.anchorPos.above()))) {
                return null;
            }
            return new TracedColumn(e.anchorPos, e.kind, false, new BlockState[] { s }, new boolean[] { false });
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
            // If column grew beyond MAX_CHAIN_BLOCKS, invalidate so tip-based scan promotes upper 8B.
            if (states.size() == MAX_CHAIN_BLOCKS && classify(level.getBlockState(cursor)) == PlantKind.TWISTING_VINE) {
                return null;
            }
            return new TracedColumn(e.anchorPos, e.kind, true,
                    states.toArray(BlockState[]::new), new boolean[states.size()]);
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
        BlockPos cursor = e.anchorPos;
        for (int i = 0; i < MAX_CHAIN_BLOCKS; i++) {
            BlockState s = level.getBlockState(cursor);
            if (classify(s) != e.kind) {
                break;
            }
            states.add(s);
            pinned[i] = e.kind == PlantKind.VINE && hasAdjacentSolid(level, cursor, s);
            cursor = cursor.below();
        }
        if (states.isEmpty()) {
            return null;
        }
        if (states.size() == MAX_CHAIN_BLOCKS && classify(level.getBlockState(cursor)) == e.kind) {
            return null;
        }
        return new TracedColumn(e.anchorPos, e.kind, false,
                states.toArray(BlockState[]::new), Arrays.copyOf(pinned, states.size()));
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
        ENTITY_SCRATCH.clear();
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        double maxRangeSq = (EXIT_RADIUS + 2.0) * (EXIT_RADIUS + 2.0);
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
            double vx = living.getX() - living.xo;
            double vz = living.getZ() - living.zo;
            if (vx * vx + vz * vz < 0.008 * 0.008) {
                continue;
            }
            EntitySample sample = new EntitySample();
            sample.x = living.getX();
            sample.y = living.getY() + living.getBbHeight() * 0.5;
            sample.z = living.getZ();
            sample.vx = vx;
            sample.vz = vz;
            ENTITY_SCRATCH.add(sample);
        }
    }

    private static void applyEntityPush(Entry e) {
        if (ENTITY_SCRATCH.isEmpty()) {
            return;
        }
        double cx = e.anchorX + 0.5;
        double cz = e.anchorZ + 0.5;
        double minY = e.upward ? e.anchorY : e.anchorY - e.length;
        double maxY = e.upward ? e.anchorY + e.length : e.anchorY;
        for (int i = 0; i < ENTITY_SCRATCH.size(); i++) {
            EntitySample s = ENTITY_SCRATCH.get(i);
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
                    double swayFactor = e.wallPinned[i] ? 0.0 : ((i + 1.0) / e.length);
                    PlantTextureCache.rasterizeVineFace(
                            SCRATCH_FIELD, tex16, e.tints[i], n, so, ea, w, u,
                            -(i + 1.0), vineTipX, vineTipZ, swayFactor);
                }
                VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, e.colorChunks[c], e.shadowChunks[c]);
            }
            return;
        }

        double tipOffX = Math.sin(tx) * e.length;
        double tipOffZ = Math.sin(tz) * e.length;
        boolean emissiveBerries = e.kind == PlantKind.CAVE_VINE;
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
                int[] tex16 = PlantTextureCache.getTexture16(e.states[i]);
                PlantTextureCache.rasterizeCrossPlantSegment(
                        SCRATCH_FIELD, tex16, e.tints[i],
                        tipOffX, tipOffZ, 0.0, yComp,
                        i, e.length, ceilingHung, emissiveBerries);
            }
            VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, e.colorChunks[c], e.shadowChunks[c]);
        }
    }

    public static void render(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                              ClientLevel level, Vec3 camPos) {
        if (levelPoseStack == null || bufferSource == null || level == null || camPos == null
                || !VoxelSwayConfigState.isHangingPlantsActive() || ENTRIES.isEmpty()) {
            return;
        }
        PoseStack.Pose pose = levelPoseStack.last();
        RenderType rt = RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16);
        VertexConsumer vc = null;
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        boolean isNether = level.dimension() == Level.NETHER;
        BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
        boolean drewAny = false;

        for (Entry e : ENTRIES.values()) {
            if (!e.meshedOnce) {
                continue;
            }
            float offX = (float) (e.anchorX - camPos.x);
            float offY = (float) (e.anchorY - camPos.y);
            float offZ = (float) (e.anchorZ - camPos.z);
            int packedLight;
            if (shadowPass) {
                packedLight = LightTexture.FULL_BRIGHT;
            } else {
                int midOffset = e.length / 2;
                int ly = e.upward ? (e.anchorPos.getY() + midOffset) : (e.anchorPos.getY() - midOffset);
                lightPos.set(e.anchorPos.getX(), ly, e.anchorPos.getZ());
                packedLight = level.hasChunkAt(lightPos)
                        ? LevelRenderer.getLightColor(level, lightPos)
                        : LightTexture.FULL_BRIGHT;
            }
            for (int c = 0; c < e.chunkCount; c++) {
                BakedVoxelMesh mesh = shadowPass ? e.shadowChunks[c] : e.colorChunks[c];
                if (mesh == null || mesh.quadCount() <= 0) {
                    continue;
                }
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
        }

        if (drewAny && bufferSource instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch(rt);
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
