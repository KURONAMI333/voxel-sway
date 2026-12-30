package com.kuronami.voxelsway.client.plant;

import com.kuronami.cubic.api.motion.PendulumConfig;
import com.kuronami.cubic.api.motion.PendulumSim;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.StackedShellRenderer.ShellBatch;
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
 * {@code twisting_vines}, {@code hanging_roots}) using the static stacked voxel shell with 16-band
 * {@code 1/16}-voxel staircase swaying (zero 36^3 clipping, full dark glow-berry brightness, exact
 * wall-pinned vine continuity, and Iris shadow parity).
 */
public final class VoxHangingPlantService {

    private static final int MAX_CHAIN_BLOCKS = 8;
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
    private static final int MAX_RETIRING = 128;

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

    private static final class RetiringColumn {
        final PlantKind kind;
        final boolean upward;
        final BlockState[] states;
        final boolean[] wallPinned;
        final int[] tints;
        final int[] lights;
        final double anchorX;
        final double anchorY;
        final double anchorZ;
        final double tipOffX;
        final double tipOffZ;
        final float yComp;
        int ttl = DynamicBlockRegistry.RETIRE_TTL_TICKS;

        RetiringColumn(Entry e) {
            this.kind = e.kind;
            this.upward = e.upward;
            this.states = e.states;
            this.wallPinned = e.wallPinned;
            this.tints = e.tints;
            this.lights = e.segLights.clone();
            this.anchorX = e.anchorX;
            this.anchorY = e.anchorY;
            this.anchorZ = e.anchorZ;
            this.tipOffX = e.stableTipX;
            this.tipOffZ = e.stableTipZ;
            this.yComp = e.stableYComp;
        }
    }

    private static final class Entry {
        final BlockPos anchorPos;
        final PlantKind kind;
        final boolean upward;
        final int length;
        final int instanceHash;
        final long createdTick;
        final BlockState[] states;
        final boolean[] wallPinned;
        final int[] tints;
        final int[] segLights;
        final PendulumSim solver;
        final double anchorX;
        final double anchorY;
        final double anchorZ;
        double stableTipX;
        double stableTipZ;
        float stableYComp = 1.0f;
        boolean initialized;
        int calmTicks;

        Entry(TracedColumn col, int[] tints, long createdTick) {
            this.anchorPos = col.anchorPos();
            this.kind = col.kind();
            this.upward = col.upward();
            this.states = col.states();
            this.wallPinned = col.wallPinned();
            this.length = this.states.length;
            this.tints = tints;
            this.segLights = new int[this.length];
            Arrays.fill(this.segLights, LightTexture.FULL_BRIGHT);
            this.createdTick = createdTick;
            this.instanceHash = this.anchorPos.hashCode();
            this.solver = new PendulumSim(PendulumConfig.builder()
                    .length(Math.max(1, Math.min(8, this.length)))
                    .maxAngleRad(Math.toRadians(28.0))
                    .cellSize(1.0 / 16.0)
                    .gravity(9.8)
                    .windGain(0.22)
                    .dampingRatio(0.40)
                    .hysteresisCells(0.55)
                    .build());
            Vec3 off = col.visualOffset();
            this.anchorX = this.anchorPos.getX() + off.x;
            this.anchorY = (this.upward ? this.anchorPos.getY() : this.anchorPos.getY() + 1.0) + off.y;
            this.anchorZ = this.anchorPos.getZ() + off.z;
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final List<RetiringColumn> RETIRING = new ArrayList<>(32);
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
                if (classify(s) == null) {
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

    public static void clearTextures() {
        // Plate geometry comes directly from StaticVoxelShellBuilder on resource reload.
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        if (!RETIRING.isEmpty()) {
            Iterator<RetiringColumn> rIt = RETIRING.iterator();
            while (rIt.hasNext()) {
                if (--rIt.next().ttl <= 0) {
                    rIt.remove();
                }
            }
        }

        VoxelSwayQuality quality = VoxelSwayConfigState.qualityPreset();
        if (quality == VoxelSwayQuality.OFF || !VoxelSwayConfigState.isHangingPlantsActive()) {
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

        // 4. Snapshot nearby moving living entities once, refresh per-segment light, and step physics.
        boolean entityPush = VoxelSwayConfigState.playerPush();
        if (entityPush) {
            collectNearbyEntities(level, mc.player);
        }

        for (Entry e : ENTRIES.values()) {
            if (!e.initialized || ((simTick + e.instanceHash) & 3L) == 0L) {
                refreshSegmentLights(level, e);
                e.initialized = true;
            }
            boolean highDetail = distSqToPlayer(e, mc.player) <= 14.0 * 14.0;
            if (((simTick + e.instanceHash) & (highDetail ? 1L : 3L)) != 0L) {
                continue;
            }
            double stepDt = highDetail ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }
            double midY = e.upward ? (e.anchorY + e.length * 0.5) : (e.anchorY - e.length * 0.5);
            boolean indoorWindless = VoxelSwayClientRuntime.isIndoorWindless(level, e.anchorPos);
            float[] wind = indoorWindless
                    ? null
                    : VoxelSwayClientRuntime.sampleWind(level, e.anchorX + 0.5, midY, e.anchorZ + 0.5, timeSec);
            float wx = wind != null ? wind[0] : 0.0f;
            float wy = wind != null ? wind[1] : 0.0f;
            float wz = wind != null ? wind[2] : 0.0f;
            boolean pushed = entityPush && applyEntityPush(e);
            boolean calm = indoorWindless || (Math.abs(wx) < 1.0e-3f && Math.abs(wz) < 1.0e-3f);
            boolean nearRest = Math.abs(e.solver.tiltX()) < 1.0e-4 && Math.abs(e.solver.tiltZ()) < 1.0e-4
                    && Math.abs(e.stableTipX) < 1.0e-4 && Math.abs(e.stableTipZ) < 1.0e-4;
            if (calm && !pushed && nearRest) {
                if (e.calmTicks >= 20) {
                    continue;
                }
                e.calmTicks++;
            } else {
                e.calmTicks = 0;
            }
            int substeps = stepDt > 0.05 ? 2 : 1;
            double subDt = stepDt / substeps;
            for (int s = 0; s < substeps; s++) {
                e.solver.step(wx, wy, wz, timeSec - (substeps - 1 - s) * subDt, subDt);
            }
            updateStableTip(e);
        }
    }

    private static void refreshSegmentLights(ClientLevel level, Entry e) {
        for (int i = 0; i < e.length; i++) {
            int wy = e.upward ? (e.anchorPos.getY() + i) : (e.anchorPos.getY() - i);
            LIGHT_POS.set(e.anchorPos.getX(), wy, e.anchorPos.getZ());
            int packed = level.hasChunkAt(LIGHT_POS)
                    ? LevelRenderer.getLightColor(level, LIGHT_POS)
                    : LightTexture.FULL_BRIGHT;
            // Preserve bright glow-berry illumination in dark caves.
            if (e.kind == PlantKind.CAVE_VINE
                    && e.states[i].hasProperty(CaveVines.BERRIES)
                    && e.states[i].getValue(CaveVines.BERRIES)) {
                int blockL = Math.max(14, LightTexture.block(packed));
                int skyL = LightTexture.sky(packed);
                packed = LightTexture.pack(blockL, skyL);
            }
            e.segLights[i] = packed;
        }
    }

    private static void updateStableTip(Entry e) {
        double rawTx = e.solver.stableTiltX();
        double rawTz = e.solver.stableTiltZ();
        double mag = Math.sqrt(rawTx * rawTx + rawTz * rawTz);
        double clampedMag = Math.min(mag, MAX_SWING_RAD);
        double scale = mag > 1e-9 ? (clampedMag / mag) : 0.0;
        double tx = rawTx * scale;
        double tz = rawTz * scale;
        if (e.kind == PlantKind.VINE) {
            e.stableTipX = Math.sin(tx) * Math.min(e.length, 3.0) * 0.35;
            e.stableTipZ = Math.sin(tz) * Math.min(e.length, 3.0) * 0.35;
            e.stableYComp = 1.0f;
        } else {
            e.stableTipX = Math.sin(tx) * e.length;
            e.stableTipZ = Math.sin(tz) * e.length;
            e.stableYComp = (float) Math.cos(clampedMag * 0.65);
        }
    }

    private static void retireEntry(Entry e) {
        if (RETIRING.size() >= MAX_RETIRING) {
            RETIRING.remove(0);
        }
        RETIRING.add(new RetiringColumn(e));
    }

    private static int maxEntriesFor(VoxelSwayQuality quality) {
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
        refreshSegmentLights(level, entry);
        entry.initialized = true;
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

        // Fully wall-pinned vines do not sway; static stacked voxel shell already renders them in 3D.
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
        if (state == null
                || VoxelSwayConfigState.isBlockBlacklisted(state)
                || !StaticVoxelShellBuilder.hasCachedPlates(state)) {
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

    private static boolean applyEntityPush(Entry e) {
        if (entityCount == 0) {
            return false;
        }
        boolean pushed = false;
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
                pushed = true;
            }
        }
        return pushed;
    }

    public static void renderShells(ShellBatch batch, Vec3 camPos,
                                    float lookX, float lookY, float lookZ, boolean cullBehind) {
        boolean active = VoxelSwayConfigState.isHangingPlantsActive();
        if ((!active || ENTRIES.isEmpty()) && RETIRING.isEmpty()) {
            return;
        }
        double maxDistSq = batch.shadowPass ? (16.0 * 16.0) : (24.0 * 24.0);

        if (active) {
            for (Entry e : ENTRIES.values()) {
                float offX = (float) (e.anchorX - camPos.x);
                float offY = (float) (e.anchorY - camPos.y);
                float offZ = (float) (e.anchorZ - camPos.z);
                float midY = e.upward ? (e.length * 0.5f) : (-e.length * 0.5f);
                float radius = e.length * 0.5f + 1.0f;
                if (!isVisible(offX + 0.5f, offY + midY, offZ + 0.5f, radius, maxDistSq,
                        lookX, lookY, lookZ, cullBehind)) {
                    continue;
                }
                for (int i = 0; i < e.length; i++) {
                    StackedShellRenderer.emitSteppedSegment(batch, e.states[i], offX, offY, offZ,
                            e.stableTipX, e.stableTipZ, e.stableYComp, i, e.length,
                            !e.upward, e.wallPinned[i], e.tints[i], e.segLights[i], false);
                }
            }
        }

        for (int rIdx = 0; rIdx < RETIRING.size(); rIdx++) {
            RetiringColumn r = RETIRING.get(rIdx);
            float offX = (float) (r.anchorX - camPos.x);
            float offY = (float) (r.anchorY - camPos.y);
            float offZ = (float) (r.anchorZ - camPos.z);
            if (offX * offX + offY * offY + offZ * offZ > maxDistSq) {
                continue;
            }
            for (int i = 0; i < r.states.length; i++) {
                StackedShellRenderer.emitSteppedSegment(batch, r.states[i], offX, offY, offZ,
                        r.tipOffX, r.tipOffZ, r.yComp, i, r.states.length,
                        !r.upward, r.wallPinned[i], r.tints[i], r.lights[i], false);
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
        return distSqToPlayer(e.anchorPos, e.upward, e.length, player);
    }

    private static double distSqToPlayer(BlockPos anchorPos, boolean upward, int len, Player player) {
        double dx = (anchorPos.getX() + 0.5) - player.getX();
        double dy = (upward ? (anchorPos.getY() + len * 0.5) : (anchorPos.getY() + 1.0 - len * 0.5)) - player.getY();
        double dz = (anchorPos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
