package com.kuronami.voxelsway.client.pendulum;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.budget.BudgetManager;
import com.kuronami.revox.core.budget.BudgetManager.LodTier;
import com.kuronami.revox.core.grid.VoxelColor;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.core.raster.BoxVoxelizer;
import com.kuronami.revox.core.sim.PendulumSolver;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.texture.TextureSamplerUtil;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime.WorldPassBatch;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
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
 * {@link LevelChunkSection#maybeHas} and validated via {@link HangingPendulumDetector}; lanterns
 * are voxelized from vanilla block textures with {@link BoxVoxelizer} and chains as interlocking
 * orthogonal 3D open-link rings inside a single shared scratch {@link VoxelField}. Distant
 * pendulums in {@link LodTier#STATIC_HOLD} render a cached 0-deg rest mesh so they never vanish
 * before vanilla chunks cull them.
 */
public final class VoxPendulumService {

    private static final int CHUNKS_PER_TICK = 3;
    private static final int MAX_CHAIN_CHUNKS = 6;
    private static final int MAX_RINGS_PER_CHUNK = 6;
    private static final double RING_HEIGHT_VX = ChainRingModelBuilder.RING_LEN_VX;
    private static final double RING_PITCH_VX = ChainRingModelBuilder.PITCH_VX;
    private static final double RING_STEP_VX = 0.25;
    private static final float CHAIN_CENTER_OFFSET = ChainRingModelBuilder.DYNAMIC_CHAIN_CENTER_OFFSET;
    private static final double LANTERN_HANGER_DROP = 6.0 / 16.0;
    private static final double LANTERN_CAP_OFFSET = 7.0 / 16.0;
    private static final double LANTERN_BODY_OFFSET = 11.5 / 16.0;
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

    private record LanternTextures(int[] bodySide16, int[] bodyTop16, int[] capSide16, int[] capTop16) {
    }

    private static final class Entry {
        final BlockPos topPos;
        final Vec3 pivot;
        final int chainBlocks;
        final boolean hasLantern;
        final boolean soulLantern;
        final int instanceHash;
        final long createdTick;
        final PendulumSolver solver;
        final BakedVoxelMesh[] chainChunks = createMeshArray();
        final BakedVoxelMesh[] chainShadowChunks = createMeshArray();
        final BakedVoxelMesh lanternMesh = new BakedVoxelMesh();
        final BakedVoxelMesh lanternShadow = new BakedVoxelMesh();
        final BakedVoxelMesh[] staticChainChunks = createMeshArray();
        final BakedVoxelMesh[] staticChainShadowChunks = createMeshArray();
        final BakedVoxelMesh staticLanternMesh = new BakedVoxelMesh();
        final BakedVoxelMesh staticLanternShadow = new BakedVoxelMesh();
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
            this.solver = new PendulumSolver(Math.max(1, chainBlocks), hasLantern);
        }

        int totalBlocks() {
            return chainBlocks + (hasLantern ? 1 : 0);
        }
    }

    private static final Map<BlockPos, Entry> PENDULUMS = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final VoxelField SCRATCH_FIELD = new VoxelField();
    private static final BoxVoxelizer BOX_VOXELIZER = new BoxVoxelizer();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
    private static final long[] PREV_BOTTOM_KEYS = new long[16];
    private static final long[] CURR_BOTTOM_KEYS = new long[16];
    private static int prevBottomCount;
    private static int currBottomCount;
    private static final BlockPos.MutableBlockPos LIGHT_POS = new BlockPos.MutableBlockPos();
    private static int scanCursor;
    private static int lastScanRadius = -1;
    private static int evictionsThisTick;
    public static volatile long remeshCount;

    private static BakedVoxelMesh[] createMeshArray() {
        BakedVoxelMesh[] arr = new BakedVoxelMesh[MAX_CHAIN_CHUNKS];
        for (int i = 0; i < MAX_CHAIN_CHUNKS; i++) {
            arr[i] = new BakedVoxelMesh();
        }
        return arr;
    }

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
        ReVoxQuality quality = ReVoxEngine.qualityPreset();
        if (quality == ReVoxQuality.OFF || !VoxelSwayConfigState.isHangingChainsAndLanternsActive()) {
            if (!PENDULUMS.isEmpty() || !DYNAMIC_BLOCKS.isEmpty()) {
                clearWithDirtySections(mc);
            }
            return;
        }
        if (mc.player == null) {
            return;
        }

        evictionsThisTick = 0;

        // 1. Validate existing pendulums, detect assembly changes (F2), and drop VANILLA_FALLBACK.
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
                // Broken or altered into non-pendulum: drop immediately without retiring overlap.
                it.remove();
                removeDynamicBlocks(e);
                markColumnSectionsDirty(mc, e.topPos, e.totalBlocks());
                continue;
            }
            double distSq = distSqToPlayer(e.pivot, mc.player);
            LodTier tier = BudgetManager.classifyLod(distSq, quality, true);
            if (tier == LodTier.VANILLA_FALLBACK) {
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

        // 4. Step physics, refresh cached light, and update meshes.
        boolean playerPush = ReVoxEngine.playerPush();
        for (Entry e : PENDULUMS.values()) {
            if (((simTick + e.instanceHash) & 3L) == 0L || !e.meshedOnce) {
                int ly = e.hasLantern ? (e.topPos.getY() - e.chainBlocks) : e.topPos.getY();
                LIGHT_POS.set(e.topPos.getX(), ly, e.topPos.getZ());
                e.cachedPackedLight = level.hasChunkAt(LIGHT_POS)
                        ? LevelRenderer.getLightColor(level, LIGHT_POS)
                        : LightTexture.FULL_BRIGHT;
            }
            double distSq = distSqToPlayer(e.pivot, mc.player);
            LodTier tier = BudgetManager.classifyLod(distSq, quality, true);
            if (tier == LodTier.VANILLA_FALLBACK) {
                continue;
            }
            if (tier == LodTier.STATIC_HOLD) {
                if (!e.staticBuilt) {
                    remeshPose(e, 0.0, 0.0, e.staticChainChunks, e.staticChainShadowChunks,
                            e.staticLanternMesh, e.staticLanternShadow);
                    e.staticBuilt = true;
                }
                e.useStaticHold = true;
                continue;
            }
            e.useStaticHold = false;
            if (e.meshedOnce && !BudgetManager.shouldSimulateThisTick(simTick, e.instanceHash, tier)) {
                continue;
            }
            double stepDt = tier == LodTier.HIGH_DETAIL ? dt * 2.0 : dt * 4.0;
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
            e.solver.step(wx, wy, wz, timeSec, stepDt);
            if (!e.meshedOnce || e.solver.wasStableChanged()) {
                remeshPose(e, e.solver.stableTiltX(), e.solver.stableTiltZ(),
                        e.chainChunks, e.chainShadowChunks, e.lanternMesh, e.lanternShadow);
                e.meshedOnce = true;
                remeshCount++;
            }
        }
    }

    private static void retireEntry(Entry e) {
        float midY = -e.totalBlocks() * 0.5f;
        float radius = e.totalBlocks() * 0.5f + 1.0f;
        BakedVoxelMesh[] cChunks = e.useStaticHold ? e.staticChainChunks : e.chainChunks;
        BakedVoxelMesh[] cShadows = e.useStaticHold ? e.staticChainShadowChunks : e.chainShadowChunks;
        DynamicBlockRegistry.retireChunks(cChunks, cShadows, MAX_CHAIN_CHUNKS,
                e.pivot.x + CHAIN_CENTER_OFFSET, e.pivot.y, e.pivot.z + CHAIN_CENTER_OFFSET,
                midY, radius, e.cachedPackedLight, true, false);
        if (e.hasLantern) {
            BakedVoxelMesh lMesh = e.useStaticHold ? e.staticLanternMesh : e.lanternMesh;
            BakedVoxelMesh lShadow = e.useStaticHold ? e.staticLanternShadow : e.lanternShadow;
            DynamicBlockRegistry.retireSingle(lMesh, lShadow,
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
                                    ReVoxQuality quality, long simTick) {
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

    private static void scanChunk(Minecraft mc, ClientLevel level, Player player, ReVoxQuality quality,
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

    private static void tryRegisterColumn(Minecraft mc, ClientLevel level, Player player, ReVoxQuality quality,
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

    private static void remeshPose(Entry e, double tiltX, double tiltZ,
                                   BakedVoxelMesh[] chainOutChunks, BakedVoxelMesh[] chainShadowChunks,
                                   BakedVoxelMesh lanternOut, BakedVoxelMesh lanternShadowOut) {
        double[] dir = new double[3];
        directionFromTilt(tiltX, tiltZ, dir);
        int[] chainColors = getChainColors();

        for (int i = 0; i < MAX_CHAIN_CHUNKS; i++) {
            chainOutChunks[i].clear();
            chainShadowChunks[i].clear();
        }
        if (e.chainBlocks > 0 || e.hasLantern) {
            buildChainRingChunks(e, dir, chainColors, chainOutChunks, chainShadowChunks);
        }

        if (e.hasLantern) {
            buildLanternMesh(e, dir, tiltX, tiltZ, lanternOut, lanternShadowOut);
        } else {
            lanternOut.clear();
            lanternShadowOut.clear();
        }
    }

    private static void buildChainRingChunks(Entry e, double[] dir, int[] chainColors,
                                             BakedVoxelMesh[] chainOutChunks,
                                             BakedVoxelMesh[] chainShadowChunks) {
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
        int ringCount = Math.min(MAX_CHAIN_CHUNKS * MAX_RINGS_PER_CHUNK,
                Math.max(1, e.chainBlocks * ChainRingModelBuilder.RINGS_PER_BLOCK + (e.hasLantern ? 1 : 0)));
        double pitch = RING_PITCH_VX;
        double ringLen = RING_HEIGHT_VX;
        int chunkCount = Math.min(MAX_CHAIN_CHUNKS, Math.max(1, (ringCount + MAX_RINGS_PER_CHUNK - 1) / MAX_RINGS_PER_CHUNK));

        int packedDark = VoxelColor.packRgb(chainColors[0] & VoxelColor.RGB_MASK, false);
        int packedMid = VoxelColor.packRgb(chainColors[1] & VoxelColor.RGB_MASK, false);
        int packedLight = VoxelColor.packRgb(chainColors[2] & VoxelColor.RGB_MASK, false);

        prevBottomCount = 0;
        for (int c = 0; c < chunkCount; c++) {
            int rStart = (c * ringCount) / chunkCount;
            int rEnd = ((c + 1) * ringCount) / chunkCount;
            if (rStart >= rEnd) {
                continue;
            }
            double sMin = rStart * pitch;
            double sMax = Math.min(totalLenVx, (rEnd - 1) * pitch + ringLen);
            int originVx = fastFloor(Math.min(0.5 + dx * sMin, 0.5 + dx * sMax)) - 3;
            int originVy = fastFloor(Math.min(dy * sMin, dy * sMax)) - 3;
            int originVz = fastFloor(Math.min(0.5 + dz * sMin, 0.5 + dz * sMax)) - 3;
            SCRATCH_FIELD.reset(originVx, originVy, originVz);

            currBottomCount = 0;
            if (c == 0) {
                // Ceiling Z-plane half-ring stub (r = -1, s in [0..2]) matching static periodic model.
                rasterizeCeilingStubRing(SCRATCH_FIELD, dx, dy, dz, az0, az1, az2,
                        packedDark, packedMid, packedLight);
            }
            for (int r = rStart; r < rEnd; r++) {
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
                boolean checkPrevBoundary = (c > 0 && r == rStart && prevBottomCount > 0);
                boolean recordNextBoundary = (c + 1 < chunkCount && r == rEnd - 1);
                rasterizeChainRing(SCRATCH_FIELD, dx, dy, dz, px, py, pz, s0, s1,
                        isLastFreeRing, clippedBottom, checkPrevBoundary, recordNextBoundary,
                        packedDark, packedMid, packedLight);
            }
            if (!SCRATCH_FIELD.isEmpty()) {
                VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, chainOutChunks[c], chainShadowChunks[c]);
            }
            prevBottomCount = currBottomCount;
            System.arraycopy(CURR_BOTTOM_KEYS, 0, PREV_BOTTOM_KEYS, 0, currBottomCount);
        }
    }

    private static void rasterizeCeilingStubRing(VoxelField field,
                                                 double dx, double dy, double dz,
                                                 double px, double py, double pz,
                                                 int packedDark, int packedMid, int packedLight) {
        // Stub legs at s in [0..1] (u = +-1) and bottom bar at s in [1..2] (u in [-1..+1]).
        for (double s = 0.25; s <= 1.25 + 1e-6; s += RING_STEP_VX) {
            plotSidePoint(field, dx, dy, dz, px, py, pz, -1.0, s, packedLight, false, 0, 0, 0, false);
            plotSidePoint(field, dx, dy, dz, px, py, pz, 1.0, s, packedMid, false, 0, 0, 0, false);
        }
        double botS = 1.5;
        for (double u = -1.0; u <= 1.0 + 1e-6; u += RING_STEP_VX) {
            int color = Math.abs(u) < 0.35 ? packedDark : packedMid;
            plotRingPoint(field, dx, dy, dz, px, py, pz, u, botS, color, false, false);
        }
    }

    private static void rasterizeChainRing(VoxelField field,
                                           double dx, double dy, double dz,
                                           double px, double py, double pz,
                                           double s0, double s1,
                                           boolean isLastFreeRing,
                                           boolean clippedBottom,
                                           boolean checkPrevBoundary,
                                           boolean recordNextBoundary,
                                           int packedDark, int packedMid, int packedLight) {
        double topS = s0 + 0.5;
        double botS = Math.max(topS + 0.5, s1 - 0.5);

        for (double u = -1.0; u <= 1.0 + 1e-6; u += RING_STEP_VX) {
            int colorTop = Math.abs(u) < 0.35 ? packedDark : packedMid;
            plotRingPoint(field, dx, dy, dz, px, py, pz, u, topS, colorTop, checkPrevBoundary, false);
            if (!clippedBottom) {
                int colorBot = isLastFreeRing
                        ? (Math.abs(u) < 0.35 ? packedLight : packedMid)
                        : (Math.abs(u) < 0.35 ? packedDark : packedMid);
                plotRingPoint(field, dx, dy, dz, px, py, pz, u, botS, colorBot, false, recordNextBoundary);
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
            plotSidePoint(field, dx, dy, dz, px, py, pz, -1.0, s, sideL, inHollow, cX, cY, cZ, checkPrevBoundary);
            plotSidePoint(field, dx, dy, dz, px, py, pz, 1.0, s, sideR, inHollow, cX, cY, cZ, checkPrevBoundary);
        }
    }

    private static void plotRingPoint(VoxelField field,
                                      double dx, double dy, double dz,
                                      double px, double py, double pz,
                                      double u, double s, int packedColor,
                                      boolean checkPrevBoundary, boolean recordNextBoundary) {
        int vx = fastFloor(0.5 + dx * s + px * u);
        int vy = fastFloor(dy * s + py * u);
        int vz = fastFloor(0.5 + dz * s + pz * u);
        if (checkPrevBoundary && inPrevBoundary(vx, vy, vz)) {
            return;
        }
        field.setWorldVoxel(vx, vy, vz, packedColor);
        if (recordNextBoundary) {
            recordBoundaryKey(vx, vy, vz);
        }
    }

    private static void plotSidePoint(VoxelField field,
                                      double dx, double dy, double dz,
                                      double px, double py, double pz,
                                      double u, double s, int packedColor,
                                      boolean checkHollow, int cX, int cY, int cZ,
                                      boolean checkPrevBoundary) {
        int vx = fastFloor(0.5 + dx * s + px * u);
        int vy = fastFloor(dy * s + py * u);
        int vz = fastFloor(0.5 + dz * s + pz * u);
        if (checkHollow && vx == cX && vy == cY && vz == cZ) {
            return;
        }
        if (checkPrevBoundary && inPrevBoundary(vx, vy, vz)) {
            return;
        }
        field.setWorldVoxel(vx, vy, vz, packedColor);
    }

    private static boolean inPrevBoundary(int x, int y, int z) {
        long key = packCoordKey(x, y, z);
        for (int i = 0; i < prevBottomCount; i++) {
            if (PREV_BOTTOM_KEYS[i] == key) {
                return true;
            }
        }
        return false;
    }

    private static void recordBoundaryKey(int x, int y, int z) {
        long key = packCoordKey(x, y, z);
        for (int i = 0; i < currBottomCount; i++) {
            if (CURR_BOTTOM_KEYS[i] == key) {
                return;
            }
        }
        if (currBottomCount < CURR_BOTTOM_KEYS.length) {
            CURR_BOTTOM_KEYS[currBottomCount++] = key;
        }
    }

    private static long packCoordKey(int x, int y, int z) {
        return (((long) (x + 1_048_576) & 0x1FFFFFL) << 42)
                | (((long) (y + 1_048_576) & 0x1FFFFFL) << 21)
                | ((long) (z + 1_048_576) & 0x1FFFFFL);
    }

    private static int fastFloor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    private static void buildLanternMesh(Entry e, double[] dir, double tiltX, double tiltZ,
                                         BakedVoxelMesh lanternOut, BakedVoxelMesh lanternShadowOut) {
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
        BOX_VOXELIZER.rasterizeBox(SCRATCH_FIELD, bx, by, bz, boxTiltX, boxTiltZ, 0.0,
                6, 7, 6, tex.bodySide16, tex.bodyTop16, true);
        BOX_VOXELIZER.paintBox(SCRATCH_FIELD, cx, cy, cz, boxTiltX, boxTiltZ, 0.0,
                4, 2, 4, tex.capSide16, tex.capTop16, false);
        VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, lanternOut, lanternShadowOut);
    }

    private static int[] getChainColors() {
        int[] cached = cachedChainColors;
        if (cached != null) {
            return cached;
        }
        TextureSamplerUtil.PixelBuffer pb = TextureSamplerUtil.loadResourceArgb(CHAIN_TEX);
        if (pb == null || pb.argb() == null || pb.argb().length == 0) {
            cachedChainColors = DEFAULT_CHAIN_COLORS;
            return DEFAULT_CHAIN_COLORS;
        }
        int darkest = 0;
        int lightest = 0;
        int minLum = Integer.MAX_VALUE;
        int maxLum = Integer.MIN_VALUE;
        for (int argb : pb.argb()) {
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
        TextureSamplerUtil.PixelBuffer pb = TextureSamplerUtil.loadResourceArgb(loc);
        LanternTextures loaded = buildLanternTextures(pb, soul);
        if (soul) {
            cachedSoulLanternTex = loaded;
        } else {
            cachedLanternTex = loaded;
        }
        return loaded;
    }

    private static LanternTextures buildLanternTextures(TextureSamplerUtil.PixelBuffer pb, boolean soul) {
        if (pb == null || pb.width() <= 0 || pb.height() <= 0 || pb.argb() == null) {
            int[] bodyFallback = fillSolid16x16(soul ? 0xFF7DE3E6 : 0xFFFFC44D);
            int[] capFallback = fillSolid16x16(soul ? 0xFF284A56 : 0xFF404A5C);
            return new LanternTextures(bodyFallback, capFallback, capFallback, capFallback);
        }
        int frameSize = pb.width();
        int[] bodySide = resampleRect16x16(pb, frameSize, 0, 2, 6, 9);
        int[] bodyTop = resampleRect16x16(pb, frameSize, 0, 9, 6, 15);
        int[] capSide = resampleRect16x16(pb, frameSize, 1, 0, 5, 2);
        int[] capTop = resampleRect16x16(pb, frameSize, 1, 10, 5, 14);
        return new LanternTextures(bodySide, bodyTop, capSide, capTop);
    }

    private static int[] resampleRect16x16(TextureSamplerUtil.PixelBuffer pb, int frameSize,
                                           int u0, int v0, int u1, int v1) {
        int w = pb.width();
        int h = pb.height();
        int[] src = pb.argb();
        double scaleX = w / 16.0;
        double scaleY = frameSize / 16.0;
        double uSpan = u1 - u0;
        double vSpan = v1 - v0;
        int[] out = new int[256];
        for (int ty = 0; ty < 16; ty++) {
            double v = v0 + ((ty + 0.5) / 16.0) * vSpan;
            int sy = Math.max(0, Math.min(h - 1, (int) (v * scaleY)));
            int dstRow = ty * 16;
            int srcRow = sy * w;
            for (int tx = 0; tx < 16; tx++) {
                double u = u0 + ((tx + 0.5) / 16.0) * uSpan;
                int sx = Math.max(0, Math.min(w - 1, (int) (u * scaleX)));
                out[dstRow + tx] = src[srcRow + sx] | 0xFF000000;
            }
        }
        return out;
    }

    private static int[] fillSolid16x16(int argb) {
        int[] out = new int[256];
        java.util.Arrays.fill(out, argb);
        return out;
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
            BakedVoxelMesh[] cChunks = e.useStaticHold
                    ? (batch.shadowPass ? e.staticChainShadowChunks : e.staticChainChunks)
                    : (batch.shadowPass ? e.chainShadowChunks : e.chainChunks);
            float chainOffX = offX + CHAIN_CENTER_OFFSET;
            float chainOffZ = offZ + CHAIN_CENTER_OFFSET;
            for (int i = 0; i < MAX_CHAIN_CHUNKS; i++) {
                batch.submit(cChunks[i], e.cachedPackedLight, chainOffX, offY, chainOffZ);
            }
            if (e.hasLantern) {
                BakedVoxelMesh lMesh = e.useStaticHold
                        ? (batch.shadowPass ? e.staticLanternShadow : e.staticLanternMesh)
                        : (batch.shadowPass ? e.lanternShadow : e.lanternMesh);
                batch.submit(lMesh, e.cachedPackedLight, offX, offY, offZ);
            }
        }
    }
}
