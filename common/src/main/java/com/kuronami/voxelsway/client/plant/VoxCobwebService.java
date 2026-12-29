package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.impl.client.IrisCompat;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.revox.impl.client.VoxelMeshSubmitter;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Simulates and renders {@code Blocks.COBWEB} as a 4-corner-pinned membrane that trembles lightly
 * in wind (±0.025B) and sags smoothly up to 0.18B when entities brush through it.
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
    private static final double REMESH_THRESHOLD = 0.015;
    private static final double SPRING_STIFFNESS = 26.0;
    private static final double SPRING_DAMPING = 6.0;

    private static final class EntitySample {
        double x, y, z, vx, vy, vz;
    }

    private static final class Entry {
        final BlockPos pos;
        final int instanceHash;
        final BakedVoxelMesh colorMesh = new BakedVoxelMesh(128);
        final BakedVoxelMesh shadowMesh = new BakedVoxelMesh(64);
        double sagX;
        double sagY;
        double sagZ;
        double velX;
        double velY;
        double velZ;
        double meshedSagX;
        double meshedSagY;
        double meshedSagZ;
        boolean meshedOnce;

        Entry(BlockPos pos) {
            this.pos = pos;
            this.instanceHash = pos.hashCode();
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final VoxelField SCRATCH_FIELD = new VoxelField();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
    private static final List<EntitySample> ENTITY_SCRATCH = new ArrayList<>(16);
    private static final List<BlockPos> DIRTY_SCRATCH = new ArrayList<>(32);
    private static int scanCursor;

    private VoxCobwebService() {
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

        // 1. Validate survival and exit hysteresis.
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.pos)
                    || distSqToPlayer(e.pos, mc.player) > EXIT_RADIUS_SQ
                    || !level.getBlockState(e.pos).is(Blocks.COBWEB)) {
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
        scanRolling(level, mc.player, maxEntries, DIRTY_SCRATCH);

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 4. Collect nearby living entities once and step cobweb membrane spring.
        collectNearbyEntities(level, mc.player);
        int[] tex16 = PlantTextureCache.getTexture16(Blocks.COBWEB.defaultBlockState());

        for (Entry e : ENTRIES.values()) {
            boolean highDetail = distSqToPlayer(e.pos, mc.player) <= 10.0 * 10.0;
            if (e.meshedOnce && ((simTick + e.instanceHash) & (highDetail ? 1L : 3L)) != 0L) {
                continue;
            }
            double stepDt = highDetail ? dt * 2.0 : dt * 4.0;
            if (stepDt > 0.1) {
                stepDt = 0.1;
            }

            float[] wind = VoxelSwayClientRuntime.sampleWind(
                    level, e.pos.getX() + 0.5, e.pos.getY() + 0.5, e.pos.getZ() + 0.5, timeSec);
            double tremorWave = Math.sin(timeSec * 3.1 + (e.instanceHash & 0xFF) * 0.13);
            double targetX = Math.max(-0.025, Math.min(0.025, wind[0] * 0.018 * tremorWave));
            double targetY = -0.008 * Math.abs(tremorWave);
            double targetZ = Math.max(-0.025, Math.min(0.025, wind[2] * 0.018 * tremorWave));

            double cx = e.pos.getX() + 0.5;
            double cy = e.pos.getY() + 0.5;
            double cz = e.pos.getZ() + 0.5;
            for (int i = 0; i < ENTITY_SCRATCH.size(); i++) {
                EntitySample s = ENTITY_SCRATCH.get(i);
                double dx = s.x - cx;
                double dy = s.y - cy;
                double dz = s.z - cz;
                double dSq = dx * dx + dy * dy + dz * dz;
                if (dSq >= CONTACT_RADIUS_SQ) {
                    continue;
                }
                double strength = 1.0 - Math.sqrt(dSq) / CONTACT_RADIUS;
                double speed = Math.sqrt(s.vx * s.vx + s.vz * s.vz);
                if (speed > 0.004) {
                    targetX += (s.vx / speed) * 0.14 * strength;
                    targetZ += (s.vz / speed) * 0.14 * strength;
                }
                targetY -= (0.10 + Math.max(0.0, -s.vy) * 0.35) * strength;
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

            double delta = Math.abs(e.sagX - e.meshedSagX)
                    + Math.abs(e.sagY - e.meshedSagY)
                    + Math.abs(e.sagZ - e.meshedSagZ);
            if (!e.meshedOnce || delta >= REMESH_THRESHOLD) {
                SCRATCH_FIELD.reset(-10, -10, -10);
                PlantTextureCache.rasterizeCobweb(SCRATCH_FIELD, tex16, e.sagX, e.sagY, e.sagZ);
                VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, e.colorMesh, e.shadowMesh);
                e.meshedSagX = e.sagX;
                e.meshedSagY = e.sagY;
                e.meshedSagZ = e.sagZ;
                e.meshedOnce = true;
            }
        }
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
        DIRTY_SCRATCH.addAll(ENTRIES.keySet());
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
                DYNAMIC_BLOCKS.remove(excess.pos);
                dirtyOut.add(excess.pos);
            }
        }
    }

    private static void scanRolling(ClientLevel level, Player player, int maxEntries, List<BlockPos> dirtyOut) {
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
            scanChunk(level, player, maxEntries, pcx + dcx, pcz + dcz, dirtyOut);
        }
        scanCursor = (scanCursor + steps) % totalChunks;
    }

    private static void scanChunk(ClientLevel level, Player player, int maxEntries, int cx, int cz,
                                  List<BlockPos> dirtyOut) {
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
                        if (!section.getBlockState(lx, ly, lz).is(Blocks.COBWEB)) {
                            continue;
                        }
                        pos.set(wx, wy, baseZ + lz);
                        tryRegister(player, maxEntries, pos.immutable(), dirtyOut);
                    }
                }
            }
        }
    }

    private static void tryRegister(Player player, int maxEntries, BlockPos pos, List<BlockPos> dirtyOut) {
        if (ENTRIES.containsKey(pos) || maxEntries <= 0) {
            return;
        }
        double distSq = distSqToPlayer(pos, player);
        if (distSq > SCAN_RADIUS_SQ) {
            return;
        }
        if (ENTRIES.size() >= maxEntries) {
            Entry farthest = null;
            double farthestDistSq = -1.0;
            for (Entry existing : ENTRIES.values()) {
                double d = distSqToPlayer(existing.pos, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || farthestDistSq <= distSq) {
                return;
            }
            if (ENTRIES.remove(farthest.pos, farthest)) {
                DYNAMIC_BLOCKS.remove(farthest.pos);
                dirtyOut.add(farthest.pos);
            }
        }
        ENTRIES.put(pos, new Entry(pos));
        DYNAMIC_BLOCKS.add(pos);
        dirtyOut.add(pos);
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
            EntitySample sample = new EntitySample();
            sample.x = living.getX();
            sample.y = living.getY() + living.getBbHeight() * 0.5;
            sample.z = living.getZ();
            sample.vx = living.getX() - living.xo;
            sample.vy = living.getY() - living.yo;
            sample.vz = living.getZ() - living.zo;
            ENTITY_SCRATCH.add(sample);
        }
    }

    public static void render(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                              ClientLevel level, Vec3 camPos) {
        if (levelPoseStack == null || bufferSource == null || level == null || camPos == null
                || !VoxelSwayConfigState.isCobwebsActive() || ENTRIES.isEmpty()) {
            return;
        }
        PoseStack.Pose pose = levelPoseStack.last();
        RenderType rt = RenderType.entitySolid(VoxelMeshSubmitter.WHITE_16X16);
        VertexConsumer vc = null;
        boolean shadowPass = IrisCompat.isRenderingShadowPass();
        boolean isNether = level.dimension() == Level.NETHER;
        boolean drewAny = false;

        for (Entry e : ENTRIES.values()) {
            if (!e.meshedOnce) {
                continue;
            }
            BakedVoxelMesh mesh = shadowPass ? e.shadowMesh : e.colorMesh;
            if (mesh == null || mesh.quadCount() <= 0) {
                continue;
            }
            float offX = (float) (e.pos.getX() - camPos.x);
            float offY = (float) (e.pos.getY() - camPos.y);
            float offZ = (float) (e.pos.getZ() - camPos.z);
            int packedLight = shadowPass
                    ? LightTexture.FULL_BRIGHT
                    : (level.hasChunkAt(e.pos)
                            ? LevelRenderer.getLightColor(level, e.pos)
                            : LightTexture.FULL_BRIGHT);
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

        if (drewAny && bufferSource instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch(rt);
        }
    }

    private static double distSqToPlayer(BlockPos pos, Player player) {
        double dx = (pos.getX() + 0.5) - player.getX();
        double dy = (pos.getY() + 0.5) - player.getY();
        double dz = (pos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
