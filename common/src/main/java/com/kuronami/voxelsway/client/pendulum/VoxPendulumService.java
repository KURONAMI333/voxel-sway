package com.kuronami.voxelsway.client.pendulum;

import com.kuronami.revox.core.budget.BudgetManager;
import com.kuronami.revox.core.budget.BudgetManager.LodTier;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.core.raster.BoxVoxelizer;
import com.kuronami.revox.core.raster.LineVoxelizer;
import com.kuronami.revox.core.sim.PendulumSolver;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.revox.impl.texture.TextureSamplerUtil;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashSet;
import java.util.Iterator;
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
 * are voxelized from vanilla block textures with {@link BoxVoxelizer} and chains with
 * {@link LineVoxelizer}. Distant pendulums in {@link LodTier#STATIC_HOLD} render a cached 0-deg
 * rest mesh so they never vanish before vanilla chunks cull them.
 */
public final class VoxPendulumService {

    private static final int SCAN_INTERVAL_TICKS = 20;
    private static final double LANTERN_HANGER_DROP = 6.0 / 16.0;
    private static final double LANTERN_CAP_OFFSET = 7.0 / 16.0;
    private static final double LANTERN_BODY_OFFSET = 11.5 / 16.0;

    private static final ResourceLocation CHAIN_TEX =
            ResourceLocation.withDefaultNamespace("textures/block/chain.png");
    private static final ResourceLocation LANTERN_TEX =
            ResourceLocation.withDefaultNamespace("textures/block/lantern.png");
    private static final ResourceLocation SOUL_LANTERN_TEX =
            ResourceLocation.withDefaultNamespace("textures/block/soul_lantern.png");

    private static final int[] DEFAULT_CHAIN_COLORS = { 0xFF3B3F45, 0xFF565C64 };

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
        final BakedVoxelMesh chainMesh = new BakedVoxelMesh();
        final BakedVoxelMesh chainShadow = new BakedVoxelMesh();
        final BakedVoxelMesh lanternMesh = new BakedVoxelMesh();
        final BakedVoxelMesh lanternShadow = new BakedVoxelMesh();
        final BakedVoxelMesh staticChainMesh = new BakedVoxelMesh();
        final BakedVoxelMesh staticChainShadow = new BakedVoxelMesh();
        final BakedVoxelMesh staticLanternMesh = new BakedVoxelMesh();
        final BakedVoxelMesh staticLanternShadow = new BakedVoxelMesh();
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
    }

    private static final Map<BlockPos, Entry> PENDULUMS = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final LineVoxelizer LINE_VOXELIZER = new LineVoxelizer();
    private static final BoxVoxelizer BOX_VOXELIZER = new BoxVoxelizer();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();

    private VoxPendulumService() {
    }

    public static void clear() {
        PENDULUMS.clear();
        DYNAMIC_BLOCKS.clear();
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
        if (!VoxelSwayConfigState.isHangingChainsAndLanternsActive()) {
            PENDULUMS.clear();
            DYNAMIC_BLOCKS.clear();
            return;
        }
        if (mc.player == null) {
            return;
        }
        if (simTick % SCAN_INTERVAL_TICKS == 0 || PENDULUMS.isEmpty()) {
            scan(level, mc.player);
        }
        Iterator<Map.Entry<BlockPos, Entry>> it = PENDULUMS.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.topPos) || !HangingPendulumDetector.isFreeHanging(level, e.topPos)) {
                it.remove();
                removeDynamicBlocks(e);
                continue;
            }
            double dx = e.pivot.x - mc.player.getX();
            double dy = e.pivot.y - mc.player.getY();
            double dz = e.pivot.z - mc.player.getZ();
            double distSq = dx * dx + dy * dy + dz * dz;
            LodTier tier = BudgetManager.classifyLod(distSq, ReVoxEngine.qualityPreset(), true);
            if (tier == LodTier.VANILLA_FALLBACK) {
                it.remove();
                removeDynamicBlocks(e);
                continue;
            }
            if (tier == LodTier.STATIC_HOLD) {
                if (!e.staticBuilt) {
                    remeshPose(e, 0.0, 0.0, e.staticChainMesh, e.staticChainShadow,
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
            applyPlayerImpulse(e, mc.player);
            if (!e.meshedOnce || e.solver.wasStableChanged()) {
                remeshPose(e, e.solver.stableTiltX(), e.solver.stableTiltZ(),
                        e.chainMesh, e.chainShadow, e.lanternMesh, e.lanternShadow);
                e.meshedOnce = true;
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
        Vec3 vel = player.getDeltaMovement();
        double len = Math.sqrt(vel.x * vel.x + vel.z * vel.z);
        if (len < 0.02) {
            return;
        }
        e.solver.applyImpulse(vel.x * 0.08, vel.z * 0.08);
    }

    private static void scan(ClientLevel level, Player player) {
        int chunkRadius = Math.min(8, Math.max(3,
                (int) Math.ceil(ReVoxEngine.qualityPreset().staticHoldDist() / 16.0)));
        int pcx = player.blockPosition().getX() >> 4;
        int pcz = player.blockPosition().getZ() >> 4;
        Set<BlockPos> found = new HashSet<>();
        for (int dcx = -chunkRadius; dcx <= chunkRadius; dcx++) {
            for (int dcz = -chunkRadius; dcz <= chunkRadius; dcz++) {
                ChunkAccess chunk = level.getChunkSource().getChunk(pcx + dcx, pcz + dcz, false);
                if (chunk == null) {
                    continue;
                }
                int baseX = chunk.getPos().getMinBlockX();
                int baseZ = chunk.getPos().getMinBlockZ();
                int minY = chunk.getMinBuildHeight();
                LevelChunkSection[] sections = chunk.getSections();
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
                        for (int lx = 0; lx < 16; lx++) {
                            for (int lz = 0; lz < 16; lz++) {
                                BlockState state = section.getBlockState(lx, ly, lz);
                                boolean chain = HangingPendulumDetector.isVerticalChain(state);
                                boolean lantern = !chain && HangingPendulumDetector.isHangingLantern(state);
                                if (!chain && !lantern) {
                                    continue;
                                }
                                BlockPos pos = new BlockPos(baseX + lx, baseY + ly, baseZ + lz);
                                if (HangingPendulumDetector.isVerticalChain(level.getBlockState(pos.above()))) {
                                    continue;
                                }
                                tryRegisterColumn(level, pos, chain, found);
                            }
                        }
                    }
                }
            }
        }
        Iterator<Map.Entry<BlockPos, Entry>> it = PENDULUMS.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!found.contains(e.topPos)) {
                it.remove();
                removeDynamicBlocks(e);
            }
        }
    }

    private static void tryRegisterColumn(ClientLevel level, BlockPos topPos, boolean startsWithChain,
                                          Set<BlockPos> found) {
        if (!HangingPendulumDetector.isFreeHanging(level, topPos)) {
            return;
        }
        int count = 0;
        boolean hasLantern = false;
        boolean soul = false;
        if (startsWithChain) {
            BlockPos cursor = topPos;
            while (HangingPendulumDetector.isVerticalChain(level.getBlockState(cursor))) {
                count++;
                cursor = cursor.below();
                if (count > HangingPendulumDetector.MAX_CHAIN_BLOCKS) {
                    return;
                }
            }
            BlockState bottom = level.getBlockState(cursor);
            if (HangingPendulumDetector.isHangingLantern(bottom)) {
                hasLantern = true;
                soul = bottom.is(Blocks.SOUL_LANTERN);
            }
        } else {
            BlockState topState = level.getBlockState(topPos);
            hasLantern = true;
            soul = topState.is(Blocks.SOUL_LANTERN);
        }

        found.add(topPos);
        if (PENDULUMS.containsKey(topPos)) {
            return;
        }
        Vec3 pivot = new Vec3(topPos.getX() + 0.5, topPos.getY() + 1.0, topPos.getZ() + 0.5);
        Entry entry = new Entry(topPos, pivot, count, hasLantern, soul);
        PENDULUMS.put(topPos, entry);
        BlockPos c = topPos;
        for (int i = 0; i < count; i++) {
            DYNAMIC_BLOCKS.add(c.immutable());
            c = c.below();
        }
        if (hasLantern) {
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
                                   BakedVoxelMesh chainOut, BakedVoxelMesh chainShadowOut,
                                   BakedVoxelMesh lanternOut, BakedVoxelMesh lanternShadowOut) {
        double[] dir = new double[3];
        directionFromTilt(tiltX, tiltZ, dir);
        int[] chainColors = getChainColors();

        if (e.chainBlocks > 0 || e.hasLantern) {
            int segCount = e.chainBlocks + (e.hasLantern ? 1 : 0);
            double[] points = new double[(segCount + 1) * 3];
            for (int i = 0; i <= e.chainBlocks; i++) {
                int k = i * 3;
                points[k] = e.pivot.x + dir[0] * i;
                points[k + 1] = e.pivot.y + dir[1] * i;
                points[k + 2] = e.pivot.z + dir[2] * i;
            }
            if (e.hasLantern) {
                int k = segCount * 3;
                double endLen = e.chainBlocks + LANTERN_HANGER_DROP;
                points[k] = e.pivot.x + dir[0] * endLen;
                points[k + 1] = e.pivot.y + dir[1] * endLen;
                points[k + 2] = e.pivot.z + dir[2] * endLen;
            }
            LINE_VOXELIZER.meshPolyline(points, segCount + 1, chainColors, 1, chainOut, chainShadowOut);
        } else {
            chainOut.clear();
            chainShadowOut.clear();
        }

        if (e.hasLantern) {
            buildLanternMesh(e, dir, tiltX, tiltZ, lanternOut, lanternShadowOut);
        } else {
            lanternOut.clear();
            lanternShadowOut.clear();
        }
    }

    private static void buildLanternMesh(Entry e, double[] dir, double tiltX, double tiltZ,
                                         BakedVoxelMesh lanternOut, BakedVoxelMesh lanternShadowOut) {
        LanternTextures tex = getLanternTextures(e.soulLantern);
        double bodyDist = e.chainBlocks + LANTERN_BODY_OFFSET;
        double capDist = e.chainBlocks + LANTERN_CAP_OFFSET;
        double bx = e.pivot.x + dir[0] * bodyDist;
        double by = e.pivot.y + dir[1] * bodyDist;
        double bz = e.pivot.z + dir[2] * bodyDist;
        double cx = e.pivot.x + dir[0] * capDist;
        double cy = e.pivot.y + dir[1] * capDist;
        double cz = e.pivot.z + dir[2] * capDist;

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
        int[] result = (minLum == Integer.MAX_VALUE)
                ? DEFAULT_CHAIN_COLORS
                : new int[] { darkest, lightest };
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
        float offX = (float) -camPos.x;
        float offY = (float) -camPos.y;
        float offZ = (float) -camPos.z;
        BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
        boolean drewAny = false;

        for (Entry e : PENDULUMS.values()) {
            BakedVoxelMesh cMesh = e.useStaticHold
                    ? (shadowPass ? e.staticChainShadow : e.staticChainMesh)
                    : (shadowPass ? e.chainShadow : e.chainMesh);
            BakedVoxelMesh lMesh = e.hasLantern
                    ? (e.useStaticHold
                            ? (shadowPass ? e.staticLanternShadow : e.staticLanternMesh)
                            : (shadowPass ? e.lanternShadow : e.lanternMesh))
                    : null;
            boolean hasChain = cMesh != null && cMesh.quadCount() > 0;
            boolean hasLant = lMesh != null && lMesh.quadCount() > 0;
            if (!hasChain && !hasLant) {
                continue;
            }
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
                if (shadowPass) {
                    VoxelMeshSubmitter.submitShadow(cMesh, pose, vc, packedLight, offX, offY, offZ);
                } else {
                    VoxelMeshSubmitter.submit(cMesh, pose, vc, packedLight, false, isNether, offX, offY, offZ);
                }
                drewAny = true;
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
