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
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.revox.impl.texture.TextureSamplerUtil;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.pendulum.HangingPendulumDetector.Assembly;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Ceiling-hung chain + lantern pendulum simulation. Chunk sections are scanned with
 * {@link LevelChunkSection#maybeHas} and validated via {@link HangingPendulumDetector}; lanterns
 * are voxelized from vanilla block textures with {@link BoxVoxelizer} and chains as interlocking
 * orthogonal 3D open-link rings inside chunked {@link VoxelField} instances. Distant pendulums in
 * {@link LodTier#STATIC_HOLD} render a cached 0-deg rest mesh so they never vanish before vanilla
 * chunks cull them.
 */
public final class VoxPendulumService {

    private static final int CHUNKS_PER_TICK = 3;
    private static final int MAX_CHAIN_CHUNKS = 4;
    private static final int MAX_RINGS_PER_CHUNK = 6;
    private static final double RING_HEIGHT_VX = 6.0;
    private static final double RING_STEP_VX = 0.25;
    private static final double LANTERN_HANGER_DROP = 6.0 / 16.0;
    private static final double LANTERN_CAP_OFFSET = 7.0 / 16.0;
    private static final double LANTERN_BODY_OFFSET = 11.5 / 16.0;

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
        final PendulumSolver solver;
        final BakedVoxelMesh[] chainChunks = createMeshArray();
        final BakedVoxelMesh[] chainShadowChunks = createMeshArray();
        final BakedVoxelMesh lanternMesh = new BakedVoxelMesh();
        final BakedVoxelMesh lanternShadow = new BakedVoxelMesh();
        final BakedVoxelMesh[] staticChainChunks = createMeshArray();
        final BakedVoxelMesh[] staticChainShadowChunks = createMeshArray();
        final BakedVoxelMesh staticLanternMesh = new BakedVoxelMesh();
        final BakedVoxelMesh staticLanternShadow = new BakedVoxelMesh();
        final VoxelField chainField = new VoxelField();
        final VoxelField lanternField = new VoxelField();
        boolean meshedOnce;
        boolean staticBuilt;
        boolean useStaticHold;

        Entry(BlockPos topPos, Vec3 pivot, int chainBlocks, boolean hasLantern, boolean soulLantern) {
            this.topPos = topPos;
            this.pivot = pivot;
            this.chainBlocks = chainBlocks;
            this.hasLantern = hasLantern;
            this.soulLantern = soulLantern;
            this.instanceHash = topPos.hashCode();
            this.solver = new PendulumSolver(Math.max(1, chainBlocks), hasLantern);
        }

        int totalBlocks() {
            return chainBlocks + (hasLantern ? 1 : 0);
        }
    }

    private static final Map<BlockPos, Entry> PENDULUMS = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final BoxVoxelizer BOX_VOXELIZER = new BoxVoxelizer();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
    private static final ChainChunkScratch CHAIN_SCRATCH = new ChainChunkScratch();
    private static int scanCursor;
    private static int lastScanRadius = -1;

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
        return pos != null && DYNAMIC_BLOCKS.contains(pos);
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
                it.remove();
                removeDynamicBlocks(e);
                markColumnSectionsDirty(mc, e.topPos, e.totalBlocks());
                continue;
            }
            double distSq = distSqToPlayer(e.pivot, mc.player);
            LodTier tier = BudgetManager.classifyLod(distSq, quality, true);
            if (tier == LodTier.VANILLA_FALLBACK) {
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
                Entry rebuilt = new Entry(e.topPos, e.pivot, asm.chainBlocks(), asm.hasLantern(), asm.soulLantern());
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

        // 3. Distributed rolling chunk scan (2..4 chunks per tick, no isEmpty() full sweep).
        scanRolling(mc, level, mc.player, quality);

        // 4. Step physics and update meshes.
        boolean playerPush = ReVoxEngine.playerPush();
        for (Entry e : PENDULUMS.values()) {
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
            float[] wind = VoxelSwayClientRuntime.sampleWind(level, e.pivot.x, e.pivot.y, e.pivot.z, timeSec);
            e.solver.step(wind[0], wind[1], wind[2], timeSec, stepDt);
            if (playerPush) {
                applyPlayerImpulse(e, mc.player);
            }
            if (!e.meshedOnce || e.solver.wasStableChanged()) {
                remeshPose(e, e.solver.stableTiltX(), e.solver.stableTiltZ(),
                        e.chainChunks, e.chainShadowChunks, e.lanternMesh, e.lanternShadow);
                e.meshedOnce = true;
            }
        }
    }

    private static void clearWithDirtySections(Minecraft mc) {
        List<Entry> prev = new ArrayList<>(PENDULUMS.values());
        PENDULUMS.clear();
        DYNAMIC_BLOCKS.clear();
        scanCursor = 0;
        lastScanRadius = -1;
        for (Entry e : prev) {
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
                removeDynamicBlocks(excess);
                markColumnSectionsDirty(mc, excess.topPos, excess.totalBlocks());
            }
        }
    }

    private static void applyPlayerImpulse(Entry e, Player player) {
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
            return;
        }
        double vx = player.getX() - player.xo;
        double vz = player.getZ() - player.zo;
        if (vx * vx + vz * vz < 0.02 * 0.02) {
            return;
        }
        e.solver.applyImpulse(vx * 0.08, vz * 0.08);
    }

    private static void scanRolling(Minecraft mc, ClientLevel level, Player player, ReVoxQuality quality) {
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
            scanChunk(mc, level, player, quality, pcx + dcx, pcz + dcz);
        }
        scanCursor = (scanCursor + steps) % totalChunks;
    }

    private static void scanChunk(Minecraft mc, ClientLevel level, Player player, ReVoxQuality quality,
                                  int cx, int cz) {
        ChunkAccess chunk = level.getChunkSource().getChunk(cx, cz, false);
        if (chunk == null) {
            return;
        }
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        int minY = chunk.getMinBuildHeight();
        LevelChunkSection[] sections = chunk.getSections();
        BlockPos.MutableBlockPos abovePos = new BlockPos.MutableBlockPos();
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
                        abovePos.set(wx, wy + 1, wz);
                        if (HangingPendulumDetector.isVerticalChain(level.getBlockState(abovePos))) {
                            continue;
                        }
                        tryRegisterColumn(mc, level, player, quality, new BlockPos(wx, wy, wz));
                    }
                }
            }
        }
    }

    private static void tryRegisterColumn(Minecraft mc, ClientLevel level, Player player, ReVoxQuality quality,
                                          BlockPos topPos) {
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
            Entry farthest = null;
            double farthestDistSq = -1.0;
            for (Entry existing : PENDULUMS.values()) {
                double d = distSqToPlayer(existing.pivot, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || farthestDistSq <= distSq) {
                return;
            }
            if (PENDULUMS.remove(farthest.topPos, farthest)) {
                removeDynamicBlocks(farthest);
                markColumnSectionsDirty(mc, farthest.topPos, farthest.totalBlocks());
            }
        }
        BlockPos immutableTop = topPos.immutable();
        Entry entry = new Entry(immutableTop, pivot, asm.chainBlocks(), asm.hasLantern(), asm.soulLantern());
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

        double totalLenVx = e.chainBlocks * 16.0 + (e.hasLantern ? LANTERN_HANGER_DROP * 16.0 : 0.0);
        int ringCount = e.chainBlocks == 0
                ? 1
                : Math.min(MAX_CHAIN_CHUNKS * MAX_RINGS_PER_CHUNK,
                        Math.max(1, e.chainBlocks * 3 + (e.hasLantern && e.chainBlocks < 8 ? 1 : 0)));
        double ringLen = ringCount == 1 ? Math.min(RING_HEIGHT_VX, totalLenVx) : RING_HEIGHT_VX;
        double pitch = ringCount > 1 ? (totalLenVx - ringLen) / (ringCount - 1) : 0.0;
        int chunkCount = Math.min(MAX_CHAIN_CHUNKS, Math.max(1, (ringCount + MAX_RINGS_PER_CHUNK - 1) / MAX_RINGS_PER_CHUNK));

        int packedDark = VoxelColor.packRgb(chainColors[0] & VoxelColor.RGB_MASK, false);
        int packedMid = VoxelColor.packRgb(chainColors[1] & VoxelColor.RGB_MASK, false);
        int packedLight = VoxelColor.packRgb(chainColors[2] & VoxelColor.RGB_MASK, false);

        CHAIN_SCRATCH.clearPrevBoundary();
        for (int c = 0; c < chunkCount; c++) {
            int rStart = (c * ringCount) / chunkCount;
            int rEnd = ((c + 1) * ringCount) / chunkCount;
            if (rStart >= rEnd) {
                continue;
            }
            CHAIN_SCRATCH.resetChunk();
            for (int r = rStart; r < rEnd; r++) {
                double s0 = r * pitch;
                double s1 = s0 + ringLen;
                boolean xPlane = (r & 1) == 0;
                double px = xPlane ? ax0 : az0;
                double py = xPlane ? ax1 : az1;
                double pz = xPlane ? ax2 : az2;
                boolean isLastFreeRing = !e.hasLantern && (r == ringCount - 1);
                rasterizeChainRing(CHAIN_SCRATCH, dx, dy, dz, px, py, pz, s0, s1,
                        isLastFreeRing, packedDark, packedMid, packedLight);
            }
            CHAIN_SCRATCH.flushToField(e.chainField);
            if (!e.chainField.isEmpty()) {
                VOXEL_MESHER.meshWithShadow(e.chainField, chainOutChunks[c], chainShadowChunks[c]);
            }
            CHAIN_SCRATCH.saveBoundaryFromChunk();
        }
    }

    private static void rasterizeChainRing(ChainChunkScratch scratch,
                                           double dx, double dy, double dz,
                                           double px, double py, double pz,
                                           double s0, double s1, boolean isLastFreeRing,
                                           int packedDark, int packedMid, int packedLight) {
        double topS = s0 + 0.5;
        double botS = Math.max(topS + 0.5, s1 - 0.5);

        // Top and bottom 1-voxel bars spanning u in [-1, +1] so the ring connects cleanly at center
        // and closes neatly at the free bottom end.
        for (double u = -1.0; u <= 1.0 + 1e-6; u += RING_STEP_VX) {
            int colorTop = Math.abs(u) < 0.35 ? packedDark : packedMid;
            int colorBot = isLastFreeRing
                    ? (Math.abs(u) < 0.35 ? packedLight : packedMid)
                    : (Math.abs(u) < 0.35 ? packedDark : packedMid);
            plotRingPoint(scratch, dx, dy, dz, px, py, pz, u, topS, colorTop);
            plotRingPoint(scratch, dx, dy, dz, px, py, pz, u, botS, colorBot);
        }

        // Left (-1) and right (+1) side struts along the ring height, keeping the center hollow.
        double hollowMin = topS + 0.65;
        double hollowMax = botS - 0.65;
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
            plotSidePoint(scratch, dx, dy, dz, px, py, pz, -1.0, s, sideL, inHollow, cX, cY, cZ);
            plotSidePoint(scratch, dx, dy, dz, px, py, pz, 1.0, s, sideR, inHollow, cX, cY, cZ);
        }
    }

    private static void plotRingPoint(ChainChunkScratch scratch,
                                      double dx, double dy, double dz,
                                      double px, double py, double pz,
                                      double u, double s, int packedColor) {
        int vx = fastFloor(0.5 + dx * s + px * u);
        int vy = fastFloor(dy * s + py * u);
        int vz = fastFloor(0.5 + dz * s + pz * u);
        scratch.add(vx, vy, vz, packedColor);
    }

    private static void plotSidePoint(ChainChunkScratch scratch,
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
        scratch.add(vx, vy, vz, packedColor);
    }

    private static int fastFloor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    private static final class ChainChunkScratch {
        private static final int CAP = 512;
        final int[] vx = new int[CAP];
        final int[] vy = new int[CAP];
        final int[] vz = new int[CAP];
        final int[] color = new int[CAP];
        int count;

        final long[] prevBoundaryKeys = new long[64];
        int prevBoundaryCount;

        void clearPrevBoundary() {
            prevBoundaryCount = 0;
        }

        void resetChunk() {
            count = 0;
        }

        void add(int x, int y, int z, int packedColor) {
            long key = packCoordKey(x, y, z);
            for (int i = 0; i < prevBoundaryCount; i++) {
                if (prevBoundaryKeys[i] == key) {
                    return;
                }
            }
            for (int i = count - 1; i >= 0; i--) {
                if (vx[i] == x && vy[i] == y && vz[i] == z) {
                    color[i] = packedColor;
                    return;
                }
            }
            if (count >= CAP) {
                return;
            }
            vx[count] = x;
            vy[count] = y;
            vz[count] = z;
            color[count] = packedColor;
            count++;
        }

        void flushToField(VoxelField field) {
            if (count == 0) {
                field.reset(0, 0, 0);
                return;
            }
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (int i = 0; i < count; i++) {
                int x = vx[i];
                int y = vy[i];
                int z = vz[i];
                if (x < minX) minX = x;
                if (y < minY) minY = y;
                if (z < minZ) minZ = z;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
                if (z > maxZ) maxZ = z;
            }
            int spanX = maxX - minX + 1;
            int spanY = maxY - minY + 1;
            int spanZ = maxZ - minZ + 1;
            int padX = spanX < VoxelField.SIZE ? (VoxelField.SIZE - spanX) / 2 : 0;
            int padY = spanY < VoxelField.SIZE ? (VoxelField.SIZE - spanY) / 2 : 0;
            int padZ = spanZ < VoxelField.SIZE ? (VoxelField.SIZE - spanZ) / 2 : 0;
            field.reset(minX - padX, minY - padY, minZ - padZ);
            for (int i = 0; i < count; i++) {
                field.setWorldVoxel(vx[i], vy[i], vz[i], color[i]);
            }
        }

        void saveBoundaryFromChunk() {
            prevBoundaryCount = 0;
            int keep = Math.min(prevBoundaryKeys.length, count);
            int start = count - keep;
            for (int i = 0; i < keep; i++) {
                int idx = start + i;
                prevBoundaryKeys[i] = packCoordKey(vx[idx], vy[idx], vz[idx]);
            }
            prevBoundaryCount = keep;
        }

        private static long packCoordKey(int x, int y, int z) {
            return (((long) (x + 1_048_576) & 0x1FFFFFL) << 42)
                    | (((long) (y + 1_048_576) & 0x1FFFFFL) << 21)
                    | ((long) (z + 1_048_576) & 0x1FFFFFL);
        }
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

        // BoxVoxelizer applies R = Rz(tiltZRad) * Rx(tiltXRad), where Rx(+a) tilts -Y toward -Z
        // and Rz(+b) tilts -Y toward +X; passing (-tiltZ, tiltX) aligns with PendulumSolver dir.
        double boxTiltX = -tiltZ;
        double boxTiltZ = tiltX;
        VoxelField field = e.lanternField;
        BOX_VOXELIZER.rasterizeBox(field, bx, by, bz, boxTiltX, boxTiltZ, 0.0,
                6, 7, 6, tex.bodySide16, tex.bodyTop16, true);
        BOX_VOXELIZER.paintBox(field, cx, cy, cz, boxTiltX, boxTiltZ, 0.0,
                4, 2, 4, tex.capSide16, tex.capTop16, false);
        VOXEL_MESHER.meshWithShadow(field, lanternOut, lanternShadowOut);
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
        // Vanilla lantern/soul_lantern textures are animated vertical strips (16 x 48), frame 0 is top 16x16.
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

    /**
     * Renders every active pendulum batch-submitted at {@code levelPoseStack.last()} and flushes
     * {@code RenderType.entitySolid(WHITE_16X16)} when any geometry was drawn.
     */
    public static void render(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                              ClientLevel level, Vec3 camPos) {
        if (levelPoseStack == null || bufferSource == null || level == null || camPos == null
                || !VoxelSwayConfigState.isHangingChainsAndLanternsActive()
                || PENDULUMS.isEmpty()) {
            return;
        }
        PoseStack.Pose pose = levelPoseStack.last();
        RenderType rt = RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16);
        VertexConsumer vc = null;
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        boolean isNether = level.dimension() == Level.NETHER;
        BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
        boolean drewAny = false;

        for (Entry e : PENDULUMS.values()) {
            BakedVoxelMesh[] cChunks = e.useStaticHold
                    ? (shadowPass ? e.staticChainShadowChunks : e.staticChainChunks)
                    : (shadowPass ? e.chainShadowChunks : e.chainChunks);
            boolean hasChain = false;
            for (int i = 0; i < MAX_CHAIN_CHUNKS; i++) {
                if (cChunks[i] != null && cChunks[i].quadCount() > 0) {
                    hasChain = true;
                    break;
                }
            }
            BakedVoxelMesh lMesh = e.hasLantern
                    ? (e.useStaticHold
                            ? (shadowPass ? e.staticLanternShadow : e.staticLanternMesh)
                            : (shadowPass ? e.lanternShadow : e.lanternMesh))
                    : null;
            boolean hasLant = lMesh != null && lMesh.quadCount() > 0;
            if (!hasChain && !hasLant) {
                continue;
            }
            float offX = (float) (e.pivot.x - camPos.x);
            float offY = (float) (e.pivot.y - camPos.y);
            float offZ = (float) (e.pivot.z - camPos.z);
            int packedLight;
            if (shadowPass) {
                packedLight = LightTexture.FULL_BRIGHT;
            } else {
                int ly = e.hasLantern ? (e.topPos.getY() - e.chainBlocks) : e.topPos.getY();
                lightPos.set(e.topPos.getX(), ly, e.topPos.getZ());
                packedLight = level.hasChunkAt(lightPos)
                        ? LevelRenderer.getLightColor(level, lightPos)
                        : LightTexture.FULL_BRIGHT;
            }
            if (vc == null) {
                vc = bufferSource.getBuffer(rt);
            }
            if (hasChain) {
                for (int i = 0; i < MAX_CHAIN_CHUNKS; i++) {
                    BakedVoxelMesh cMesh = cChunks[i];
                    if (cMesh == null || cMesh.quadCount() <= 0) {
                        continue;
                    }
                    if (shadowPass) {
                        VoxelMeshSubmitter.submitShadow(cMesh, pose, vc, packedLight, offX, offY, offZ);
                    } else {
                        VoxelMeshSubmitter.submit(cMesh, pose, vc, packedLight, false, isNether, offX, offY, offZ);
                    }
                    drewAny = true;
                }
            }
            if (hasLant) {
                if (shadowPass) {
                    VoxelMeshSubmitter.submitShadow(lMesh, pose, vc, packedLight, offX, offY, offZ);
                } else {
                    VoxelMeshSubmitter.submit(lMesh, pose, vc, packedLight, false, isNether, offX, offY, offZ);
                }
                drewAny = true;
            }
        }

        if (drewAny && bufferSource instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch(rt);
        }
    }
}
