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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Ceiling-hung chain + lantern pendulum simulation. Chunk sections are scanned with
 * {@link LevelChunkSection#maybeHas} and validated via {@link HangingPendulumDetector}; chains
 * and lanterns are baked into immutable {@link VoxelFrame} instances via the shared
 * {@code GridBaker} (unlimited 32^3 sparse tiles — full 8-block chain in a single frame with
 * {@code CHAIN_CENTER_OFFSET = -1/32} exact alignment, and lantern body + cap via
 * {@link VoxelWriter#drawBox} with emissive core detection). Distant pendulums in
 * {@link LodTier#SLEEP} render cached 0-deg rest frames so they never vanish before vanilla
 * chunks cull them.
 */
public final class VoxPendulumService {

    private static final int CHUNKS_PER_TICK = 3;
    private static final int MAX_RINGS_TOTAL = 36;
    private static final double RING_HEIGHT_VX = ChainRingModelBuilder.RING_LEN_VX;
    private static final double RING_PITCH_VX = ChainRingModelBuilder.PITCH_VX;
    private static final double RING_STEP_VX = 0.25;
    private static final float CHAIN_CENTER_OFFSET = ChainRingModelBuilder.DYNAMIC_CHAIN_CENTER_OFFSET;
    private static final double LANTERN_HANGER_DROP = 6.0 / 16.0;
    private static final double LANTERN_CAP_OFFSET = 7.0 / 16.0;
    private static final double LANTERN_BODY_OFFSET = 11.5 / 16.0;
    private static final double LANTERN_LENGTH_BLOCKS = 0.5;
    private static final double EVICT_MARGIN_BLOCKS = 3.0;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 1;

    private static final ResourceLocation CHAIN_TEX =
            ResourceLocation.withDefaultNamespace("textures/block/chain.png");
    private static final ResourceLocation LANTERN_TEX =
            ResourceLocation.withDefaultNamespace("textures/block/lantern.png");
    private static final ResourceLocation SOUL_LANTERN_TEX =
            ResourceLocation.withDefaultNamespace("textures/block/soul_lantern.png");

    private static final int[] DEFAULT_CHAIN_COLORS = { 0xFF3B3F45, 0xFF494E55, 0xFF565C64 };

    private static volatile int[] cachedChainColors;
    private static volatile LanternTextures cachedLanternTex;
    private static volatile LanternTextures cachedSoulLanternTex;

    private record LanternTextures(VoxelTexture bodySide, VoxelTexture bodyTop,
                                   VoxelTexture capSide, VoxelTexture capTop) {
    }

    private static final class Entry {
        final BlockPos topPos;
        final Vec3 pivot;
        final int chainBlocks;
        final boolean hasLantern;
        final boolean soulLantern;
        final int instanceHash;
        final long createdTick;
        final PendulumSim solver;
        volatile VoxelFrame chainFrame = VoxelFrame.EMPTY;
        volatile VoxelFrame lanternFrame = VoxelFrame.EMPTY;
        volatile VoxelFrame staticChainFrame = VoxelFrame.EMPTY;
        volatile VoxelFrame staticLanternFrame = VoxelFrame.EMPTY;
        int cachedPackedLight = LightTexture.FULL_BRIGHT;
        boolean meshedOnce;
        boolean staticBuilt;
        boolean useStaticHold;
        int calmTicks;

        Entry(BlockPos topPos, Vec3 pivot, int chainBlocks, boolean hasLantern,
              boolean soulLantern, long createdTick) {
            this.topPos = topPos;
            this.pivot = pivot;
            this.chainBlocks = chainBlocks;
            this.hasLantern = hasLantern;
            this.soulLantern = soulLantern;
            this.createdTick = createdTick;
            this.instanceHash = topPos.hashCode();
            int clampedBlocks = Math.max(1, Math.min(8, chainBlocks));
            double totalLength = clampedBlocks + (hasLantern ? LANTERN_LENGTH_BLOCKS : 0.0);
            this.solver = new PendulumSim(PendulumConfig.builder()
                    .length(totalLength)
                    .maxAngleRad(Math.toRadians(28.0))
                    .cellSize(1.0 / 16.0)
                    .gravity(9.8)
                    .windGain(0.22)
                    .dampingRatio(0.40)
                    .hysteresisCells(0.62)
                    .build());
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
        cachedChainColors = null;
        cachedLanternTex = null;
        cachedSoulLanternTex = null;
        for (Entry e : PENDULUMS.values()) {
            e.meshedOnce = false;
            e.staticBuilt = false;
        }
    }

    public static boolean isDynamicBlock(BlockPos pos) {
        return !DYNAMIC_BLOCKS.isEmpty() && pos != null && DYNAMIC_BLOCKS.contains(pos);
    }

    public static void tick(Minecraft mc, ClientLevel level, double timeSec, double dt, long simTick) {
        VoxelSwayQuality quality = VoxelSwayConfigState.qualityPreset();
        if (quality == VoxelSwayQuality.OFF || !VoxelSwayConfigState.isHangingChainsAndLanternsActive()) {
            if (!PENDULUMS.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
                clearWithDirtySections(mc);
            }
            return;
        }
        if (mc.player == null) {
            return;
        }

        DistanceBudget budget = quality.pendulumBudget();
        evictionsThisTick = 0;

        // 1. Validate existing pendulums, detect assembly changes (F2), and drop CULLED.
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
                    || asm.soulLantern() != e.soulLantern) {
                int oldSpan = e.totalBlocks();
                removeDynamicBlocks(e);
                Entry rebuilt = new Entry(e.topPos, e.pivot, asm.chainBlocks(),
                        asm.hasLantern(), asm.soulLantern(), simTick);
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

        // 2. Enforce maxPendulums cap if quality preset shrank.
        int maxPendulums = quality.maxPendulums();
        if (PENDULUMS.size() > maxPendulums) {
            trimToBudget(mc, mc.player, maxPendulums);
        }

        // 3. Distributed rolling chunk scan (3 chunks per tick, no isEmpty() full sweep).
        scanRolling(mc, level, mc.player, quality, simTick);

        // 4. Step physics, refresh cached light, and update immutable VoxelFrames.
        boolean playerPush = VoxelSwayConfigState.playerPush();
        for (Entry e : PENDULUMS.values()) {
            if (((simTick + e.instanceHash) & 3L) == 0L || !e.meshedOnce) {
                int ly = e.hasLantern ? (e.topPos.getY() - e.chainBlocks) : e.topPos.getY();
                LIGHT_POS.set(e.topPos.getX(), ly, e.topPos.getZ());
                e.cachedPackedLight = level.hasChunkAt(LIGHT_POS)
                        ? LevelRenderer.getLightColor(level, LIGHT_POS)
                        : LightTexture.FULL_BRIGHT;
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

            int substeps = stepDt > 0.05 ? 2 : 1;
            double subDt = stepDt / substeps;
            boolean stableChanged = false;
            for (int s = 0; s < substeps; s++) {
                double t = timeSec - (substeps - 1 - s) * subDt;
                if (e.solver.step(wx, wy, wz, t, subDt)) {
                    stableChanged = true;
                }
            }
            if (!e.meshedOnce || stableChanged) {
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
        if (mc == null || mc.levelRenderer == null || topPos == null) {
            return;
        }
        int cx = topPos.getX() >> 4;
        int cz = topPos.getZ() >> 4;
        int minSy = (topPos.getY() - Math.max(1, blockSpan) - 1) >> 4;
        int maxSy = topPos.getY() >> 4;
        for (int sy = minSy; sy <= maxSy; sy++) {
            mc.levelRenderer.setSectionDirty(cx, sy, cz);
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
        directionFromTilt(e.solver.tiltX(), e.solver.tiltZ(), tip);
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
        int minY = chunk.getMinBuildHeight();
        LevelChunkSection[] sections = chunk.getSections();
        BlockPos.MutableBlockPos abovePos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos checkPos = new BlockPos.MutableBlockPos();
        for (int si = 0; si < sections.length; si++) {
            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) {
                continue;
            }
            if (!section.maybeHas(state -> state.is(Blocks.CHAIN)
                    || state.is(Blocks.LANTERN) || state.is(Blocks.SOUL_LANTERN))) {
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
        Entry entry = new Entry(immutableTop, pivot, asm.chainBlocks(), asm.hasLantern(), asm.soulLantern(), simTick);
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
        int[] chainColors = getChainColors();

        if (e.chainBlocks > 0 || e.hasLantern) {
            e.chainFrame = bakeChainFrame(e, dir, chainColors, e.chainFrame);
        } else {
            e.chainFrame = VoxelFrame.EMPTY;
        }

        if (e.hasLantern) {
            e.lanternFrame = bakeLanternFrame(e, dir, tiltX, tiltZ, e.lanternFrame);
        } else {
            e.lanternFrame = VoxelFrame.EMPTY;
        }
    }

    private static void remeshStatic(Entry e) {
        double[] dir = new double[3];
        directionFromTilt(0.0, 0.0, dir);
        int[] chainColors = getChainColors();

        if (e.chainBlocks > 0 || e.hasLantern) {
            e.staticChainFrame = bakeChainFrame(e, dir, chainColors, e.staticChainFrame);
        } else {
            e.staticChainFrame = VoxelFrame.EMPTY;
        }

        if (e.hasLantern) {
            e.staticLanternFrame = bakeLanternFrame(e, dir, 0.0, 0.0, e.staticLanternFrame);
        } else {
            e.staticLanternFrame = VoxelFrame.EMPTY;
        }
    }

    private static VoxelFrame bakeChainFrame(Entry e, double[] dir, int[] chainColors, VoxelFrame previous) {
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

        // Shared 16-voxel even 4-ring periodic table:
        //   r = -1 (Z-plane lower cap at ceiling): s in [0..2]
        //   r = 0..4*chainBlocks-1: s in [4*r .. 4*r + 6], clamped to totalLenVx when free-ended
        //   r = 4*chainBlocks (when hasLantern): X-plane ring s in [16*N .. 16*N + 6] meeting cap
        double totalLenVx = e.chainBlocks * 16.0 + (e.hasLantern ? LANTERN_HANGER_DROP * 16.0 : 0.0);
        int ringCount = Math.min(MAX_RINGS_TOTAL,
                Math.max(1, e.chainBlocks * ChainRingModelBuilder.RINGS_PER_BLOCK + (e.hasLantern ? 1 : 0)));
        double pitch = RING_PITCH_VX;
        double ringLen = RING_HEIGHT_VX;

        int packedDark = VoxelColor.packRgb(chainColors[0] & VoxelColor.RGB_MASK, false);
        int packedMid = VoxelColor.packRgb(chainColors[1] & VoxelColor.RGB_MASK, false);
        int packedLight = VoxelColor.packRgb(chainColors[2] & VoxelColor.RGB_MASK, false);

        return VoxelSwayClientRuntime.sharedBaker().bakeCustom(GridSpec.SUB_16, previous, true, writer -> {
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
        // Stub legs at s in [0..1] (u = +-1) and bottom bar at s in [1..2] (u in [-1..+1]).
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
            int cX = 0, cY = 0, cZ = 0;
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

    private static VoxelFrame bakeLanternFrame(Entry e, double[] dir, double tiltX, double tiltZ,
                                               VoxelFrame previous) {
        LanternTextures tex = getLanternTextures(e.soulLantern);
        double bodyDist = e.chainBlocks + LANTERN_BODY_OFFSET;
        double capDist = e.chainBlocks + LANTERN_CAP_OFFSET;
        double bx = dir[0] * bodyDist;
        double by = dir[1] * bodyDist;
        double bz = dir[2] * bodyDist;
        double cx = dir[0] * capDist;
        double cy = dir[1] * capDist;
        double cz = dir[2] * capDist;

        double boxTiltX = -tiltZ;
        double boxTiltZ = tiltX;
        fillTiltMatrix(boxTiltX, boxTiltZ, ROT_SCRATCH);

        return VoxelSwayClientRuntime.sharedBaker().bakeCustom(GridSpec.SUB_16, previous, true, writer -> {
            writer.drawBox(bx, by, bz, ROT_SCRATCH,
                    6.0 / 16.0, 7.0 / 16.0, 6.0 / 16.0,
                    tex.bodySide, tex.bodyTop, true);
            writer.drawBox(cx, cy, cz, ROT_SCRATCH,
                    4.0 / 16.0, 2.0 / 16.0, 4.0 / 16.0,
                    tex.capSide, tex.capTop, false);
        });
    }

    /** R = Rz(tiltZRad) * Rx(tiltXRad) with yaw = 0. */
    private static void fillTiltMatrix(double tiltXRad, double tiltZRad, double[] out9) {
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

    private static int[] getChainColors() {
        int[] cached = cachedChainColors;
        if (cached != null) {
            return cached;
        }
        VoxelTexture tex = TextureSampler.read(CHAIN_TEX);
        if (tex == null || tex.width() <= 0 || tex.height() <= 0) {
            cachedChainColors = DEFAULT_CHAIN_COLORS;
            return DEFAULT_CHAIN_COLORS;
        }
        int darkest = 0;
        int lightest = 0;
        int minLum = Integer.MAX_VALUE;
        int maxLum = Integer.MIN_VALUE;
        int w = tex.width();
        int h = tex.height();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = tex.argb(x, y);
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
        cachedChainColors = result;
        return result;
    }

    private static LanternTextures getLanternTextures(boolean soul) {
        LanternTextures cached = soul ? cachedSoulLanternTex : cachedLanternTex;
        if (cached != null) {
            return cached;
        }
        ResourceLocation loc = soul ? SOUL_LANTERN_TEX : LANTERN_TEX;
        VoxelTexture raw = TextureSampler.read(loc);
        LanternTextures loaded = buildLanternTextures(raw, soul);
        if (soul) {
            cachedSoulLanternTex = loaded;
        } else {
            cachedLanternTex = loaded;
        }
        return loaded;
    }

    private static LanternTextures buildLanternTextures(VoxelTexture raw, boolean soul) {
        if (raw == null || raw.width() <= 0 || raw.height() <= 0) {
            VoxelTexture bodyFallback = VoxelTexture.solid(soul ? 0x7DE3E6 : 0xFFC44D);
            VoxelTexture capFallback = VoxelTexture.solid(soul ? 0x284A56 : 0x404A5C);
            return new LanternTextures(bodyFallback, capFallback, capFallback, capFallback);
        }
        int frameSize = raw.width();
        VoxelTexture bodySide = resampleRect16x16(raw, frameSize, 0, 2, 6, 9);
        VoxelTexture bodyTop = resampleRect16x16(raw, frameSize, 0, 9, 6, 15);
        VoxelTexture capSide = resampleRect16x16(raw, frameSize, 1, 0, 5, 2);
        VoxelTexture capTop = resampleRect16x16(raw, frameSize, 1, 10, 5, 14);
        return new LanternTextures(bodySide, bodyTop, capSide, capTop);
    }

    private static VoxelTexture resampleRect16x16(VoxelTexture raw, int frameSize,
                                                  int u0, int v0, int u1, int v1) {
        int w = raw.width();
        int h = raw.height();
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
                out[dstRow + tx] = raw.argb(sx, sy) | 0xFF000000;
            }
        }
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
            batch.submit(cFrame, e.cachedPackedLight, offX + CHAIN_CENTER_OFFSET, offY, offZ + CHAIN_CENTER_OFFSET);
            if (e.hasLantern) {
                VoxelFrame lFrame = e.useStaticHold ? e.staticLanternFrame : e.lanternFrame;
                batch.submit(lFrame, e.cachedPackedLight, offX, offY, offZ);
            }
        }
    }
}
