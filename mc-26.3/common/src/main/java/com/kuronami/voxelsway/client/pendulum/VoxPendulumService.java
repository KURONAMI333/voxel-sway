package com.kuronami.voxelsway.client.pendulum;

import com.kuronami.cubic.api.lod.DistanceBudget;
import com.kuronami.cubic.api.lod.LodTier;
import com.kuronami.cubic.api.motion.PendulumConfig;
import com.kuronami.cubic.api.motion.PendulumSim;
import com.kuronami.cubic.api.voxel.GridSpec;
import com.kuronami.cubic.api.voxel.VoxelColor;
import com.kuronami.cubic.api.voxel.VoxelFrame;
import com.kuronami.cubic.api.voxel.VoxelTexture;
import com.kuronami.cubic.api.voxel.VoxelWriter;
import com.kuronami.cubic.client.v1.TextureSampler;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime.WorldPassBatch;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
import com.kuronami.voxelsway.client.model.ChainRingModelBuilder;
import com.kuronami.voxelsway.client.pendulum.HangingPendulumDetector.Assembly;
import com.kuronami.voxelsway.client.plant.DynamicBlockRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Ceiling-hung chain + lantern pendulum simulation (MC 26.3: supports {@code IRON_CHAIN},
 * {@code COPPER_CHAIN}, {@code LANTERN}, {@code SOUL_LANTERN}, and {@code COPPER_LANTERN} across
 * all weathering/waxed variants).
 */
public final class VoxPendulumService {

    private static final int CHUNKS_PER_TICK = 3;
    private static final int MAX_RINGS = 36;
    private static final double RING_HEIGHT_VX = ChainRingModelBuilder.RING_LEN_VX;
    private static final double RING_PITCH_VX = ChainRingModelBuilder.PITCH_VX;
    private static final double RING_STEP_VX = 0.25;
    private static final float CHAIN_CENTER_OFFSET = ChainRingModelBuilder.DYNAMIC_CHAIN_CENTER_OFFSET;
    private static final double LANTERN_HANGER_DROP = 6.0 / 16.0;
    private static final double LANTERN_CAP_OFFSET = 7.0 / 16.0;
    private static final double LANTERN_BODY_OFFSET = 11.5 / 16.0;
    private static final double LANTERN_BODY_W = 6.0 / 16.0;
    private static final double LANTERN_BODY_H = 7.0 / 16.0;
    private static final double LANTERN_CAP_W = 4.0 / 16.0;
    private static final double LANTERN_CAP_H = 2.0 / 16.0;
    private static final double EVICT_MARGIN_BLOCKS = 3.0;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 1;

    private static final int[] DEFAULT_CHAIN_COLORS = { 0xFF3B3F45, 0xFF494E55, 0xFF565C64 };

    private static final Map<Identifier, int[]> CHAIN_COLOR_CACHE = new ConcurrentHashMap<>();
    private static final Map<Identifier, LanternTextures> LANTERN_TEX_CACHE = new ConcurrentHashMap<>();

    private record LanternTextures(VoxelTexture bodySide, VoxelTexture bodyTop,
                                   VoxelTexture capSide, VoxelTexture capTop) {
    }

    private static final class Entry {
        final BlockPos topPos;
        final Vec3 pivot;
        final int chainBlocks;
        final boolean hasLantern;
        final boolean soulLantern;
        final Block chainBlock;
        final Block lanternBlock;
        final int instanceHash;
        final long createdTick;
        final PendulumSim solver;
        volatile VoxelFrame chainFrame = VoxelFrame.EMPTY;
        volatile VoxelFrame lanternFrame = VoxelFrame.EMPTY;
        volatile VoxelFrame staticChainFrame = VoxelFrame.EMPTY;
        volatile VoxelFrame staticLanternFrame = VoxelFrame.EMPTY;
        int cachedPackedLight = LightCoordsUtil.FULL_BRIGHT;
        boolean meshedOnce;
        boolean staticBuilt;
        boolean useStaticHold;
        int calmTicks;

        Entry(BlockPos topPos, Vec3 pivot, Assembly asm, long createdTick) {
            this.topPos = topPos;
            this.pivot = pivot;
            this.chainBlocks = asm.chainBlocks();
            this.hasLantern = asm.hasLantern();
            this.soulLantern = asm.soulLantern();
            this.chainBlock = asm.chainBlock();
            this.lanternBlock = asm.lanternBlock();
            this.createdTick = createdTick;
            this.instanceHash = topPos.hashCode();
            int clampedChains = Math.max(1, Math.min(8, chainBlocks));
            double totalLength = clampedChains + (hasLantern ? 0.5 : 0.0);
            PendulumConfig cfg = PendulumConfig.builder()
                    .length(totalLength)
                    .maxAngleRad(Math.toRadians(28.0))
                    .cellSize(1.0 / 16.0)
                    .gravity(9.8)
                    .windGain(0.22)
                    .dampingRatio(0.40)
                    .hysteresisCells(0.62)
                    .build();
            this.solver = new PendulumSim(cfg);
        }

        int totalBlocks() {
            return chainBlocks + (hasLantern ? 1 : 0);
        }
    }

    private static final Map<BlockPos, Entry> PENDULUMS = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final double[] ROT_SCRATCH = new double[9];
    private static final BlockPos.MutableBlockPos LIGHT_POS = new BlockPos.MutableBlockPos();
    private static int scanCursor;
    private static int lastScanRadius = -1;
    private static int evictionsThisTick;
    public static volatile long remeshCount;

    private VoxPendulumService() {
    }

    public static void clear() {
        PENDULUMS.clear();
        DYNAMIC_BLOCKS.clear();
        scanCursor = 0;
        lastScanRadius = -1;
    }

    public static void onConfigDisabled(Minecraft mc) {
        if (!PENDULUMS.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
            clearWithDirtySections(mc);
        }
    }

    public static void reconcileConfig(Minecraft mc) {
        if (PENDULUMS.isEmpty()) {
            return;
        }
        ClientLevel level = mc != null ? mc.level : null;
        if (level == null) {
            return;
        }
        Iterator<Map.Entry<BlockPos, Entry>> it = PENDULUMS.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (HangingPendulumDetector.findAssembly(level, e.topPos) == null) {
                retireEntry(e);
                it.remove();
                removeDynamicBlocks(e);
                markColumnSectionsDirty(mc, e.topPos, e.totalBlocks());
            }
        }
    }

    public static void clearTextures() {
        CHAIN_COLOR_CACHE.clear();
        LANTERN_TEX_CACHE.clear();
        for (Entry e : PENDULUMS.values()) {
            e.meshedOnce = false;
            e.staticBuilt = false;
            e.chainFrame = VoxelFrame.EMPTY;
            e.lanternFrame = VoxelFrame.EMPTY;
            e.staticChainFrame = VoxelFrame.EMPTY;
            e.staticLanternFrame = VoxelFrame.EMPTY;
        }
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        VoxelSwayQuality quality = VoxelSwayConfigState.qualityPreset();
        DistanceBudget budget = quality.pendulumBudget();
        if (quality == VoxelSwayQuality.OFF || !budget.isEnabled()
                || !VoxelSwayConfigState.isHangingChainsAndLanternsActive()) {
            if (!PENDULUMS.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
                clearWithDirtySections(mc);
            }
            return;
        }
        if (mc.player == null) {
            return;
        }

        evictionsThisTick = 0;

        List<Entry> rebuiltEntries = null;
        Iterator<Map.Entry<BlockPos, Entry>> it = PENDULUMS.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.topPos)) {
                it.remove();
                removeDynamicBlocks(e);
                markColumnSectionsDirty(mc, e.topPos, e.totalBlocks());
                continue;
            }
            Assembly asm = HangingPendulumDetector.findAssembly(level, e.topPos);
            if (asm == null) {
                it.remove();
                removeDynamicBlocks(e);
                markColumnSectionsDirty(mc, e.topPos, e.totalBlocks());
                continue;
            }
            double distSq = distSqToPlayer(e.pivot, mc.player);
            LodTier tier = budget.classify(distSq, true);
            if (tier == LodTier.CULLED) {
                retireEntry(e);
                it.remove();
                removeDynamicBlocks(e);
                markColumnSectionsDirty(mc, e.topPos, e.totalBlocks());
                continue;
            }
            if (asm.chainBlocks() != e.chainBlocks
                    || asm.hasLantern() != e.hasLantern
                    || asm.soulLantern() != e.soulLantern
                    || asm.chainBlock() != e.chainBlock
                    || asm.lanternBlock() != e.lanternBlock) {
                int oldSpan = e.totalBlocks();
                removeDynamicBlocks(e);
                Entry rebuilt = new Entry(e.topPos, e.pivot, asm, simTick);
                addDynamicBlocks(rebuilt);
                markColumnSectionsDirty(mc, e.topPos, Math.max(oldSpan, rebuilt.totalBlocks()));
                if (rebuiltEntries == null) {
                    rebuiltEntries = new ArrayList<>();
                }
                rebuiltEntries.add(rebuilt);
            }
        }
        if (rebuiltEntries != null) {
            for (Entry rebuilt : rebuiltEntries) {
                PENDULUMS.put(rebuilt.topPos, rebuilt);
            }
        }

        int maxPendulums = budget.maxInstances();
        if (PENDULUMS.size() > maxPendulums) {
            trimToBudget(mc, mc.player, maxPendulums);
        }

        scanRolling(mc, level, mc.player, quality, simTick);

        boolean playerPush = VoxelSwayConfigState.playerPush();
        for (Entry e : PENDULUMS.values()) {
            if (((simTick + e.instanceHash) & 3L) == 0L || !e.meshedOnce) {
                int ly = e.hasLantern ? (e.topPos.getY() - e.chainBlocks) : e.topPos.getY();
                LIGHT_POS.set(e.topPos.getX(), ly, e.topPos.getZ());
                e.cachedPackedLight = level.hasChunkAt(LIGHT_POS)
                        ? LightCoordsUtil.getLightCoords(level, LIGHT_POS)
                        : LightCoordsUtil.FULL_BRIGHT;
            }
            double distSq = distSqToPlayer(e.pivot, mc.player);
            LodTier tier = budget.classify(distSq, true);
            if (tier == LodTier.CULLED) {
                continue;
            }
            if (tier == LodTier.SLEEP) {
                if (!e.staticBuilt) {
                    remeshStatic(e);
                    e.staticBuilt = true;
                }
                e.useStaticHold = true;
                continue;
            }
            e.useStaticHold = false;
            if (e.meshedOnce && !budget.shouldTick(simTick, e.instanceHash, tier)) {
                continue;
            }
            double stepDt = tier == LodTier.FULL ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }
            boolean indoorWindless = VoxelSwayClientRuntime.isIndoorWindless(level, e.topPos);
            float[] wind = indoorWindless
                    ? null
                    : VoxelSwayClientRuntime.sampleWind(level, e.pivot.x, e.pivot.y, e.pivot.z, timeSec);
            float wx = wind != null ? wind[0] : 0.0f;
            float wy = wind != null ? wind[1] : 0.0f;
            float wz = wind != null ? wind[2] : 0.0f;
            boolean pushed = playerPush && applyPlayerImpulse(e, mc.player);
            boolean calm = indoorWindless || (Math.abs(wx) < 1.0e-3f && Math.abs(wz) < 1.0e-3f);
            boolean nearRest = Math.abs(e.solver.tiltX()) < 1.0e-4 && Math.abs(e.solver.tiltZ()) < 1.0e-4
                    && Math.abs(e.solver.stableTiltX()) < 1.0e-4 && Math.abs(e.solver.stableTiltZ()) < 1.0e-4;
            if (e.meshedOnce && calm && !pushed && nearRest) {
                if (e.calmTicks >= 20) {
                    continue;
                }
                e.calmTicks++;
            } else {
                e.calmTicks = 0;
            }
            boolean changed;
            if (stepDt > 0.05) {
                double halfDt = stepDt * 0.5;
                boolean c1 = e.solver.step(wx, wy, wz, timeSec - halfDt, halfDt);
                boolean c2 = e.solver.step(wx, wy, wz, timeSec, halfDt);
                changed = c1 || c2;
            } else {
                changed = e.solver.step(wx, wy, wz, timeSec, stepDt);
            }
            if (!e.meshedOnce || changed) {
                remeshDynamic(e, e.solver.stableTiltX(), e.solver.stableTiltZ());
                e.meshedOnce = true;
                remeshCount++;
            }
        }
    }

    private static void retireEntry(Entry e) {
        float midY = -e.totalBlocks() * 0.5f;
        float radius = e.totalBlocks() * 0.5f + 1.0f;
        VoxelFrame cFrame = e.useStaticHold ? e.staticChainFrame : e.chainFrame;
        DynamicBlockRegistry.retireSingle(cFrame,
                e.pivot.x + CHAIN_CENTER_OFFSET, e.pivot.y, e.pivot.z + CHAIN_CENTER_OFFSET,
                midY, radius, e.cachedPackedLight, true, false);
        if (e.hasLantern) {
            VoxelFrame lFrame = e.useStaticHold ? e.staticLanternFrame : e.lanternFrame;
            DynamicBlockRegistry.retireSingle(lFrame,
                    e.pivot.x, e.pivot.y, e.pivot.z, midY, radius, e.cachedPackedLight, true, false);
        }
    }

    private static void clearWithDirtySections(Minecraft mc) {
        List<Entry> prev = new ArrayList<>(PENDULUMS.values());
        PENDULUMS.clear();
        DYNAMIC_BLOCKS.clear();
        scanCursor = 0;
        lastScanRadius = -1;
        for (Entry e : prev) {
            retireEntry(e);
            markColumnSectionsDirty(mc, e.topPos, e.totalBlocks());
        }
    }

    private static void markColumnSectionsDirty(Minecraft mc, BlockPos topPos, int blockSpan) {
        if (mc == null || mc.levelExtractor == null || topPos == null) {
            return;
        }
        int cx = topPos.getX() >> 4;
        int cz = topPos.getZ() >> 4;
        int minSy = (topPos.getY() - Math.max(1, blockSpan) - 1) >> 4;
        int maxSy = topPos.getY() >> 4;
        for (int sy = minSy; sy <= maxSy; sy++) {
            mc.levelExtractor.setSectionDirty(cx, sy, cz);
        }
    }

    private static double distSqToPlayer(Vec3 pivot, Player player) {
        double dx = pivot.x - player.getX();
        double dy = pivot.y - player.getY();
        double dz = pivot.z - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private static void trimToBudget(Minecraft mc, Player player, int maxPendulums) {
        List<Entry> sorted = new ArrayList<>(PENDULUMS.values());
        sorted.sort((a, b) -> Double.compare(distSqToPlayer(a.pivot, player), distSqToPlayer(b.pivot, player)));
        for (int i = Math.max(0, maxPendulums); i < sorted.size(); i++) {
            Entry excess = sorted.get(i);
            if (PENDULUMS.remove(excess.topPos, excess)) {
                retireEntry(excess);
                removeDynamicBlocks(excess);
                markColumnSectionsDirty(mc, excess.topPos, excess.totalBlocks());
            }
        }
    }

    private static boolean applyPlayerImpulse(Entry e, Player player) {
        double[] tip = new double[3];
        e.solver.direction(tip);
        double tipLen = e.chainBlocks + (e.hasLantern ? LANTERN_BODY_OFFSET : 0.0);
        double tipX = e.pivot.x + tip[0] * tipLen;
        double tipY = e.pivot.y + tip[1] * tipLen;
        double tipZ = e.pivot.z + tip[2] * tipLen;
        double dx = player.getX() - tipX;
        double dy = (player.getY() + 1.0) - tipY;
        double dz = player.getZ() - tipZ;
        if (dx * dx + dy * dy + dz * dz > 1.5 * 1.5) {
            return false;
        }
        double vx = player.getX() - player.xo;
        double vz = player.getZ() - player.zo;
        if (vx * vx + vz * vz < 0.02 * 0.02) {
            return false;
        }
        e.solver.applyImpulse(vx * 0.08, vz * 0.08);
        return true;
    }

    private static void scanRolling(Minecraft mc, ClientLevel level, Player player,
                                    VoxelSwayQuality quality, long simTick) {
        int chunkRadius = Math.min(8, Math.max(3, (int) Math.ceil(quality.cullDist() / 16.0)));
        int side = chunkRadius * 2 + 1;
        int totalChunks = side * side;
        if (lastScanRadius != chunkRadius || scanCursor >= totalChunks || scanCursor < 0) {
            scanCursor = 0;
            lastScanRadius = chunkRadius;
        }
        int pcx = player.blockPosition().getX() >> 4;
        int pcz = player.blockPosition().getZ() >> 4;
        int steps = Math.min(CHUNKS_PER_TICK, totalChunks);
        for (int s = 0; s < steps; s++) {
            int idx = (scanCursor + s) % totalChunks;
            int dcx = (idx / side) - chunkRadius;
            int dcz = (idx % side) - chunkRadius;
            scanChunk(mc, level, player, quality, pcx + dcx, pcz + dcz, simTick);
        }
        scanCursor = (scanCursor + steps) % totalChunks;
    }

    private static void scanChunk(Minecraft mc, ClientLevel level, Player player, VoxelSwayQuality quality,
                                  int cx, int cz, long simTick) {
        ChunkAccess chunk = level.getChunkSource().getChunk(cx, cz, false);
        if (chunk == null) {
            return;
        }
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        int minY = chunk.getMinY();
        LevelChunkSection[] sections = chunk.getSections();
        BlockPos.MutableBlockPos abovePos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos checkPos = new BlockPos.MutableBlockPos();
        for (int si = 0; si < sections.length; si++) {
            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) {
                continue;
            }
            if (!section.maybeHas(state -> HangingPendulumDetector.isVerticalChain(state)
                    || HangingPendulumDetector.isHangingLantern(state))) {
                continue;
            }
            int baseY = minY + (si << 4);
            for (int ly = 0; ly < 16; ly++) {
                int wy = baseY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = baseX + lx;
                    for (int lz = 0; lz < 16; lz++) {
                        BlockState state = section.getBlockState(lx, ly, lz);
                        boolean chain = HangingPendulumDetector.isVerticalChain(state);
                        boolean lantern = !chain && HangingPendulumDetector.isHangingLantern(state);
                        if (!chain && !lantern) {
                            continue;
                        }
                        int wz = baseZ + lz;
                        checkPos.set(wx, wy, wz);
                        if (DYNAMIC_BLOCKS.contains(checkPos)) {
                            continue;
                        }
                        abovePos.set(wx, wy + 1, wz);
                        if (HangingPendulumDetector.isVerticalChain(level.getBlockState(abovePos))) {
                            continue;
                        }
                        tryRegisterColumn(mc, level, player, quality, checkPos.immutable(), simTick);
                    }
                }
            }
        }
    }

    private static void tryRegisterColumn(Minecraft mc, ClientLevel level, Player player, VoxelSwayQuality quality,
                                          BlockPos topPos, long simTick) {
        if (PENDULUMS.containsKey(topPos)) {
            return;
        }
        Assembly asm = HangingPendulumDetector.findAssembly(level, topPos);
        if (asm == null) {
            return;
        }
        Vec3 pivot = new Vec3(topPos.getX() + 0.5, topPos.getY() + 1.0, topPos.getZ() + 0.5);
        double distSq = distSqToPlayer(pivot, player);
        double cullDist = quality.cullDist();
        if (distSq > cullDist * cullDist) {
            return;
        }
        int maxPendulums = quality.maxPendulums();
        if (maxPendulums <= 0) {
            return;
        }
        if (PENDULUMS.size() >= maxPendulums) {
            if (evictionsThisTick >= MAX_EVICTIONS_PER_TICK) {
                return;
            }
            Entry farthest = null;
            double farthestDistSq = -1.0;
            for (Entry existing : PENDULUMS.values()) {
                if (simTick - existing.createdTick < EVICT_GRACE_TICKS) {
                    continue;
                }
                double d = distSqToPlayer(existing.pivot, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || Math.sqrt(farthestDistSq) - Math.sqrt(distSq) < EVICT_MARGIN_BLOCKS) {
                return;
            }
            if (PENDULUMS.remove(farthest.topPos, farthest)) {
                evictionsThisTick++;
                retireEntry(farthest);
                removeDynamicBlocks(farthest);
                markColumnSectionsDirty(mc, farthest.topPos, farthest.totalBlocks());
            }
        }
        BlockPos immutableTop = topPos.immutable();
        Entry entry = new Entry(immutableTop, pivot, asm, simTick);
        addDynamicBlocks(entry);
        PENDULUMS.put(immutableTop, entry);
        markColumnSectionsDirty(mc, immutableTop, entry.totalBlocks());
    }

    private static void addDynamicBlocks(Entry e) {
        BlockPos c = e.topPos;
        for (int i = 0; i < e.chainBlocks; i++) {
            DYNAMIC_BLOCKS.add(c.immutable());
            c = c.below();
        }
        if (e.hasLantern) {
            DYNAMIC_BLOCKS.add(c.immutable());
        }
    }

    private static void removeDynamicBlocks(Entry e) {
        BlockPos c = e.topPos;
        for (int i = 0; i < e.chainBlocks; i++) {
            DYNAMIC_BLOCKS.remove(c);
            c = c.below();
        }
        if (e.hasLantern) {
            DYNAMIC_BLOCKS.remove(c);
        }
    }

    private static void directionFromTilt(double tiltX, double tiltZ, double[] out3) {
        double mag = Math.sqrt(tiltX * tiltX + tiltZ * tiltZ);
        if (mag < 1e-12) {
            out3[0] = 0.0;
            out3[1] = -1.0;
            out3[2] = 0.0;
            return;
        }
        double sinM = Math.sin(mag);
        out3[0] = sinM * (tiltX / mag);
        out3[1] = -Math.cos(mag);
        out3[2] = sinM * (tiltZ / mag);
    }

    private static void remeshDynamic(Entry e, double tiltX, double tiltZ) {
        double[] dir = new double[3];
        directionFromTilt(tiltX, tiltZ, dir);
        int[] chainColors = getChainColors(e.chainBlock != null ? e.chainBlock : Blocks.IRON_CHAIN);

        if (e.chainBlocks > 0 || e.hasLantern) {
            e.chainFrame = buildChainFrame(e, dir, chainColors, e.chainFrame);
        } else {
            e.chainFrame = VoxelFrame.EMPTY;
        }
        if (e.hasLantern) {
            e.lanternFrame = buildLanternFrame(e, dir, tiltX, tiltZ, e.lanternFrame);
        } else {
            e.lanternFrame = VoxelFrame.EMPTY;
        }
    }

    private static void remeshStatic(Entry e) {
        double[] dir = { 0.0, -1.0, 0.0 };
        int[] chainColors = getChainColors(e.chainBlock != null ? e.chainBlock : Blocks.IRON_CHAIN);

        if (e.chainBlocks > 0 || e.hasLantern) {
            e.staticChainFrame = buildChainFrame(e, dir, chainColors, e.staticChainFrame);
        } else {
            e.staticChainFrame = VoxelFrame.EMPTY;
        }
        if (e.hasLantern) {
            e.staticLanternFrame = buildLanternFrame(e, dir, 0.0, 0.0, e.staticLanternFrame);
        } else {
            e.staticLanternFrame = VoxelFrame.EMPTY;
        }
    }

    private static VoxelFrame buildChainFrame(Entry e, double[] dir, int[] chainColors, VoxelFrame prev) {
        double dx = dir[0];
        double dy = dir[1];
        double dz = dir[2];
        double denom = Math.max(1e-6, 1.0 - dy);
        double ax0 = 1.0 - (dx * dx) / denom;
        double ax1 = dx;
        double ax2 = -(dx * dz) / denom;
        double az0 = -(dx * dz) / denom;
        double az1 = dz;
        double az2 = 1.0 - (dz * dz) / denom;

        double totalLenVx = e.chainBlocks * 16.0 + (e.hasLantern ? LANTERN_HANGER_DROP * 16.0 : 0.0);
        int ringCount = Math.min(MAX_RINGS,
                Math.max(1, e.chainBlocks * ChainRingModelBuilder.RINGS_PER_BLOCK + (e.hasLantern ? 1 : 0)));
        double pitch = RING_PITCH_VX;
        double ringLen = RING_HEIGHT_VX;

        int packedDark = VoxelColor.packRgb(chainColors[0] & VoxelColor.RGB_MASK, false);
        int packedMid = VoxelColor.packRgb(chainColors[1] & VoxelColor.RGB_MASK, false);
        int packedLight = VoxelColor.packRgb(chainColors[2] & VoxelColor.RGB_MASK, false);

        return VoxelSwayClientRuntime.baker().bakeCustom(GridSpec.SUB_16, prev, true, writer -> {
            rasterizeCeilingStubRing(writer, dx, dy, dz, az0, az1, az2,
                    packedDark, packedMid, packedLight);
            for (int r = 0; r < ringCount; r++) {
                double s0 = r * pitch;
                double s1 = Math.min(totalLenVx, s0 + ringLen);
                if (s1 - s0 < 1.0) {
                    continue;
                }
                boolean xPlane = (r & 1) == 0;
                double px = xPlane ? ax0 : az0;
                double py = xPlane ? ax1 : az1;
                double pz = xPlane ? ax2 : az2;
                boolean isLastFreeRing = !e.hasLantern && (r == ringCount - 1);
                boolean clippedBottom = isLastFreeRing && (s0 + ringLen > totalLenVx + 1e-4);
                rasterizeChainRing(writer, dx, dy, dz, px, py, pz, s0, s1,
                        isLastFreeRing, clippedBottom, packedDark, packedMid, packedLight);
            }
        });
    }

    private static void rasterizeCeilingStubRing(VoxelWriter writer,
                                                 double dx, double dy, double dz,
                                                 double px, double py, double pz,
                                                 int packedDark, int packedMid, int packedLight) {
        for (double s = 0.25; s <= 1.25 + 1e-6; s += RING_STEP_VX) {
            plotSidePoint(writer, dx, dy, dz, px, py, pz, -1.0, s, packedLight, false, 0, 0, 0);
            plotSidePoint(writer, dx, dy, dz, px, py, pz, 1.0, s, packedMid, false, 0, 0, 0);
        }
        double botS = 1.5;
        for (double u = -1.0; u <= 1.0 + 1e-6; u += RING_STEP_VX) {
            int color = Math.abs(u) < 0.35 ? packedDark : packedMid;
            plotRingPoint(writer, dx, dy, dz, px, py, pz, u, botS, color);
        }
    }

    private static void rasterizeChainRing(VoxelWriter writer,
                                           double dx, double dy, double dz,
                                           double px, double py, double pz,
                                           double s0, double s1,
                                           boolean isLastFreeRing,
                                           boolean clippedBottom,
                                           int packedDark, int packedMid, int packedLight) {
        double topS = s0 + 0.5;
        double botS = Math.max(topS + 0.5, s1 - 0.5);

        for (double u = -1.0; u <= 1.0 + 1e-6; u += RING_STEP_VX) {
            int colorTop = Math.abs(u) < 0.35 ? packedDark : packedMid;
            plotRingPoint(writer, dx, dy, dz, px, py, pz, u, topS, colorTop);
            if (!clippedBottom) {
                int colorBot = isLastFreeRing
                        ? (Math.abs(u) < 0.35 ? packedLight : packedMid)
                        : (Math.abs(u) < 0.35 ? packedDark : packedMid);
                plotRingPoint(writer, dx, dy, dz, px, py, pz, u, botS, colorBot);
            }
        }

        double hollowMin = topS + 0.65;
        double hollowMax = clippedBottom ? (s1 + 1.0) : (botS - 0.65);
        for (double s = topS; s <= botS + 1e-6; s += RING_STEP_VX) {
            boolean inHollow = s >= hollowMin && s <= hollowMax;
            int cX = 0;
            int cY = 0;
            int cZ = 0;
            if (inHollow) {
                cX = fastFloor(0.5 + dx * s);
                cY = fastFloor(dy * s);
                cZ = fastFloor(0.5 + dz * s);
            }
            int sideL = inHollow ? packedLight : packedMid;
            int sideR = inHollow ? packedMid : packedDark;
            plotSidePoint(writer, dx, dy, dz, px, py, pz, -1.0, s, sideL, inHollow, cX, cY, cZ);
            plotSidePoint(writer, dx, dy, dz, px, py, pz, 1.0, s, sideR, inHollow, cX, cY, cZ);
        }
    }

    private static void plotRingPoint(VoxelWriter writer,
                                      double dx, double dy, double dz,
                                      double px, double py, double pz,
                                      double u, double s, int packedColor) {
        int vx = fastFloor(0.5 + dx * s + px * u);
        int vy = fastFloor(dy * s + py * u);
        int vz = fastFloor(0.5 + dz * s + pz * u);
        writer.setVoxel(vx, vy, vz, packedColor);
    }

    private static void plotSidePoint(VoxelWriter writer,
                                      double dx, double dy, double dz,
                                      double px, double py, double pz,
                                      double u, double s, int packedColor,
                                      boolean checkHollow, int cX, int cY, int cZ) {
        int vx = fastFloor(0.5 + dx * s + px * u);
        int vy = fastFloor(dy * s + py * u);
        int vz = fastFloor(0.5 + dz * s + pz * u);
        if (checkHollow && vx == cX && vy == cY && vz == cZ) {
            return;
        }
        writer.setVoxel(vx, vy, vz, packedColor);
    }

    private static int fastFloor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    private static VoxelFrame buildLanternFrame(Entry e, double[] dir, double tiltX, double tiltZ, VoxelFrame prev) {
        LanternTextures tex = getLanternTextures(e.lanternBlock, e.soulLantern);
        double bodyDist = e.chainBlocks + LANTERN_BODY_OFFSET;
        double capDist = e.chainBlocks + LANTERN_CAP_OFFSET;
        double bx = dir[0] * bodyDist;
        double by = dir[1] * bodyDist;
        double bz = dir[2] * bodyDist;
        double cx = dir[0] * capDist;
        double cy = dir[1] * capDist;
        double cz = dir[2] * capDist;

        fillRotationMatrix(-tiltZ, tiltX, ROT_SCRATCH);
        return VoxelSwayClientRuntime.baker().bakeCustom(GridSpec.SUB_16, prev, true, writer -> {
            writer.drawBox(bx, by, bz, ROT_SCRATCH, LANTERN_BODY_W, LANTERN_BODY_H, LANTERN_BODY_W,
                    tex.bodySide(), tex.bodyTop(), true);
            writer.drawBox(cx, cy, cz, ROT_SCRATCH, LANTERN_CAP_W, LANTERN_CAP_H, LANTERN_CAP_W,
                    tex.capSide(), tex.capTop(), false);
        });
    }

    /** Row-major rotation matrix {@code R = Rz(tiltZRad) * Rx(tiltXRad)}. */
    private static void fillRotationMatrix(double tiltXRad, double tiltZRad, double[] out9) {
        double cx = Math.cos(tiltXRad);
        double sx = Math.sin(tiltXRad);
        double cz = Math.cos(tiltZRad);
        double sz = Math.sin(tiltZRad);

        out9[0] = cz;
        out9[1] = -sz * cx;
        out9[2] = sz * sx;
        out9[3] = sz;
        out9[4] = cz * cx;
        out9[5] = -cz * sx;
        out9[6] = 0.0;
        out9[7] = sx;
        out9[8] = cx;
    }

    private static Identifier blockTextureId(Block block) {
        Identifier key = BuiltInRegistries.BLOCK.getKey(block);
        String path = key.getPath();
        if (path.startsWith("waxed_")) {
            path = path.substring("waxed_".length());
        }
        return Identifier.fromNamespaceAndPath(key.getNamespace(), "textures/block/" + path + ".png");
    }

    private static int[] getChainColors(Block block) {
        Block resolved = block != null ? block : Blocks.IRON_CHAIN;
        Identifier texId = blockTextureId(resolved);
        int[] cached = CHAIN_COLOR_CACHE.get(texId);
        if (cached != null) {
            return cached;
        }
        VoxelTexture vt = TextureSampler.read(texId);
        if (vt == null || vt.width() <= 0 || vt.height() <= 0) {
            CHAIN_COLOR_CACHE.put(texId, DEFAULT_CHAIN_COLORS);
            return DEFAULT_CHAIN_COLORS;
        }
        int darkest = 0;
        int lightest = 0;
        int minLum = Integer.MAX_VALUE;
        int maxLum = Integer.MIN_VALUE;
        int w = vt.width();
        int h = vt.height();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = vt.argb(x, y);
                if (((argb >>> 24) & 0xFF) < 128) {
                    continue;
                }
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                int lum = r * 3 + g * 6 + b;
                if (lum < minLum) {
                    minLum = lum;
                    darkest = 0xFF000000 | (argb & 0x00FFFFFF);
                }
                if (lum > maxLum) {
                    maxLum = lum;
                    lightest = 0xFF000000 | (argb & 0x00FFFFFF);
                }
            }
        }
        int midR = (((darkest >>> 16) & 0xFF) + ((lightest >>> 16) & 0xFF)) / 2;
        int midG = (((darkest >>> 8) & 0xFF) + ((lightest >>> 8) & 0xFF)) / 2;
        int midB = ((darkest & 0xFF) + (lightest & 0xFF)) / 2;
        int mid = 0xFF000000 | (midR << 16) | (midG << 8) | midB;
        int[] result = (minLum == Integer.MAX_VALUE)
                ? DEFAULT_CHAIN_COLORS
                : new int[] { darkest, mid, lightest };
        CHAIN_COLOR_CACHE.put(texId, result);
        return result;
    }

    private static LanternTextures getLanternTextures(Block lanternBlock, boolean soul) {
        Block resolved = lanternBlock != null ? lanternBlock : (soul ? Blocks.SOUL_LANTERN : Blocks.LANTERN);
        Identifier loc = blockTextureId(resolved);
        LanternTextures cached = LANTERN_TEX_CACHE.get(loc);
        if (cached != null) {
            return cached;
        }
        VoxelTexture vt = TextureSampler.read(loc);
        LanternTextures loaded = buildLanternTextures(vt, soul);
        LANTERN_TEX_CACHE.put(loc, loaded);
        return loaded;
    }

    private static LanternTextures buildLanternTextures(VoxelTexture vt, boolean soul) {
        if (vt == null || vt.width() <= 0 || vt.height() <= 0) {
            VoxelTexture bodyFallback = fillSolid16x16(soul ? 0xFF7DE3E6 : 0xFFFFC44D);
            VoxelTexture capFallback = fillSolid16x16(soul ? 0xFF284A56 : 0xFF404A5C);
            return new LanternTextures(bodyFallback, capFallback, capFallback, capFallback);
        }
        int frameSize = vt.width();
        VoxelTexture bodySide = resampleRect16x16(vt, frameSize, 0, 2, 6, 9);
        VoxelTexture bodyTop = resampleRect16x16(vt, frameSize, 0, 9, 6, 15);
        VoxelTexture capSide = resampleRect16x16(vt, frameSize, 1, 0, 5, 2);
        VoxelTexture capTop = resampleRect16x16(vt, frameSize, 1, 10, 5, 14);
        return new LanternTextures(bodySide, bodyTop, capSide, capTop);
    }

    private static VoxelTexture resampleRect16x16(VoxelTexture vt, int frameSize,
                                                  int u0, int v0, int u1, int v1) {
        int w = vt.width();
        int h = vt.height();
        double scaleX = w / 16.0;
        double scaleY = frameSize / 16.0;
        double uSpan = u1 - u0;
        double vSpan = v1 - v0;
        int[] out = new int[256];
        for (int ty = 0; ty < 16; ty++) {
            double v = v0 + ((ty + 0.5) / 16.0) * vSpan;
            int sy = Math.max(0, Math.min(h - 1, (int) (v * scaleY)));
            int dstRow = ty * 16;
            for (int tx = 0; tx < 16; tx++) {
                double u = u0 + ((tx + 0.5) / 16.0) * uSpan;
                int sx = Math.max(0, Math.min(w - 1, (int) (u * scaleX)));
                out[dstRow + tx] = vt.argb(sx, sy) | 0xFF000000;
            }
        }
        return VoxelTexture.of(16, 16, out);
    }

    private static VoxelTexture fillSolid16x16(int argb) {
        int[] out = new int[256];
        Arrays.fill(out, argb);
        return VoxelTexture.of(16, 16, out);
    }

    public static void render(WorldPassBatch batch) {
        if (!VoxelSwayConfigState.isHangingChainsAndLanternsActive()
                || PENDULUMS.isEmpty() || !batch.hasServiceBudget()) {
            return;
        }
        double maxDistSq = batch.shadowPass ? (48.0 * 48.0) : (128.0 * 128.0);
        for (Entry e : PENDULUMS.values()) {
            if (!batch.hasServiceBudget()) {
                break;
            }
            float offX = (float) (e.pivot.x - batch.camPos.x);
            float offY = (float) (e.pivot.y - batch.camPos.y);
            float offZ = (float) (e.pivot.z - batch.camPos.z);
            float halfSpan = e.totalBlocks() * 0.5f;
            if (!batch.isVisible(offX, offY - halfSpan, offZ, halfSpan + 1.0f, maxDistSq)) {
                continue;
            }
            VoxelFrame cFrame = e.useStaticHold ? e.staticChainFrame : e.chainFrame;
            if (cFrame != null && !cFrame.isEmpty()) {
                float chainOffX = offX + CHAIN_CENTER_OFFSET;
                float chainOffZ = offZ + CHAIN_CENTER_OFFSET;
                batch.submit(cFrame, e.cachedPackedLight, chainOffX, offY, chainOffZ);
            }
            if (e.hasLantern) {
                VoxelFrame lFrame = e.useStaticHold ? e.staticLanternFrame : e.lanternFrame;
                if (lFrame != null && !lFrame.isEmpty()) {
                    batch.submit(lFrame, e.cachedPackedLight, offX, offY, offZ);
                }
            }
        }
    }
}
