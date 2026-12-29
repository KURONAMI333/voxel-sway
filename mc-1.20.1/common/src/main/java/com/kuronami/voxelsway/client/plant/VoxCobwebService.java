package com.kuronami.voxelsway.client.plant;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.core.grid.VoxelField;
import com.kuronami.revox.core.mesh.BakedVoxelMesh;
import com.kuronami.revox.core.mesh.VoxelMesher;
import com.kuronami.revox.impl.client.ReVoxEngine;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime.WorldPassBatch;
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
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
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
    private static final double REMESH_THRESHOLD = 1.0 / 16.0;
    private static final double SPRING_STIFFNESS = 26.0;
    private static final double SPRING_DAMPING = 6.0;
    private static final double EVICT_MARGIN_BLOCKS = 3.0;
    private static final long EVICT_GRACE_TICKS = 40L;
    private static final int MAX_EVICTIONS_PER_TICK = 1;
    private static final int ENTITY_POOL_CAP = 32;
    private static final float CROSS_MIN = 0.05f;
    private static final float CROSS_MAX = 0.95f;
    private static final ResourceLocation TEX_COBWEB =
            new ResourceLocation("minecraft", "textures/block/cobweb.png");

    private static final class EntitySample {
        double x, y, z, vx, vy, vz;
    }

    private static final class Entry {
        final BlockPos pos;
        final int instanceHash;
        final long createdTick;
        final BakedVoxelMesh colorMesh = new BakedVoxelMesh(128);
        final BakedVoxelMesh shadowMesh = new BakedVoxelMesh(64);
        int cachedPackedLight = LightTexture.FULL_BRIGHT;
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

        Entry(BlockPos pos, long createdTick) {
            this.pos = pos;
            this.createdTick = createdTick;
            this.instanceHash = pos.hashCode();
        }
    }

    private static final Map<BlockPos, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final Set<BlockPos> DYNAMIC_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final VoxelField SCRATCH_FIELD = new VoxelField();
    private static final VoxelMesher VOXEL_MESHER = new VoxelMesher();
    private static final EntitySample[] ENTITY_POOL = new EntitySample[ENTITY_POOL_CAP];
    private static int entityCount;
    private static final List<BlockPos> DIRTY_SCRATCH = new ArrayList<>(32);
    private static int scanCursor;
    private static int evictionsThisTick;

    static {
        for (int i = 0; i < ENTITY_POOL_CAP; i++) {
            ENTITY_POOL[i] = new EntitySample();
        }
    }

    private VoxCobwebService() {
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
        evictionsThisTick = 0;

        // 1. Validate survival and exit hysteresis.
        Iterator<Map.Entry<BlockPos, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (!level.isLoaded(e.pos) || !level.getBlockState(e.pos).is(Blocks.COBWEB)) {
                it.remove();
                DYNAMIC_BLOCKS.remove(e.pos);
                DIRTY_SCRATCH.add(e.pos);
                continue;
            }
            if (distSqToPlayer(e.pos, mc.player) > EXIT_RADIUS_SQ) {
                retireEntry(e);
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
        scanRolling(level, mc.player, maxEntries, simTick, DIRTY_SCRATCH);

        if (!DIRTY_SCRATCH.isEmpty()) {
            DynamicBlockRegistry.markSectionsDirtyBatch(mc, DIRTY_SCRATCH);
        }

        // 4. Collect nearby living entities once and step cobweb membrane spring.
        collectNearbyEntities(level, mc.player);
        int[] tex16 = PlantTextureCache.getTexture16(Blocks.COBWEB.defaultBlockState());

        for (Entry e : ENTRIES.values()) {
            if (!e.meshedOnce || ((simTick + e.instanceHash) & 3L) == 0L) {
                e.cachedPackedLight = level.hasChunkAt(e.pos)
                        ? LevelRenderer.getLightColor(level, e.pos)
                        : LightTexture.FULL_BRIGHT;
            }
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
            for (int i = 0; i < entityCount; i++) {
                EntitySample s = ENTITY_POOL[i];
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
                double localSagX = (e.sagX - e.sagZ) * VoxelSwayClientRuntime.INV_SQRT2;
                double localSagZ = (e.sagX + e.sagZ) * VoxelSwayClientRuntime.INV_SQRT2;
                PlantTextureCache.rasterizeCobweb(SCRATCH_FIELD, tex16, localSagX, e.sagY, localSagZ);
                VOXEL_MESHER.meshWithShadow(SCRATCH_FIELD, e.colorMesh, e.shadowMesh);
                e.meshedSagX = e.sagX;
                e.meshedSagY = e.sagY;
                e.meshedSagZ = e.sagZ;
                e.meshedOnce = true;
            }
        }
    }

    private static void retireEntry(Entry e) {
        if (!e.meshedOnce) {
            return;
        }
        DynamicBlockRegistry.retireSingle(e.colorMesh, e.shadowMesh,
                e.pos.getX(), e.pos.getY(), e.pos.getZ(), 0.5f, 1.2f,
                e.cachedPackedLight, false, true);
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
        for (Entry e : ENTRIES.values()) {
            retireEntry(e);
            DIRTY_SCRATCH.add(e.pos);
        }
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
                retireEntry(excess);
                DYNAMIC_BLOCKS.remove(excess.pos);
                dirtyOut.add(excess.pos);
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
                        if (DYNAMIC_BLOCKS.contains(pos)) {
                            continue;
                        }
                        tryRegister(player, maxEntries, pos.immutable(), simTick, dirtyOut);
                    }
                }
            }
        }
    }

    private static void tryRegister(Player player, int maxEntries, BlockPos pos,
                                    long simTick, List<BlockPos> dirtyOut) {
        if (ENTRIES.containsKey(pos) || maxEntries <= 0) {
            return;
        }
        double distSq = distSqToPlayer(pos, player);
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
                double d = distSqToPlayer(existing.pos, player);
                if (d > farthestDistSq) {
                    farthestDistSq = d;
                    farthest = existing;
                }
            }
            if (farthest == null || Math.sqrt(farthestDistSq) - Math.sqrt(distSq) < EVICT_MARGIN_BLOCKS) {
                return;
            }
            if (ENTRIES.remove(farthest.pos, farthest)) {
                evictionsThisTick++;
                retireEntry(farthest);
                DYNAMIC_BLOCKS.remove(farthest.pos);
                dirtyOut.add(farthest.pos);
            }
        }
        ENTRIES.put(pos, new Entry(pos, simTick));
        DYNAMIC_BLOCKS.add(pos);
        dirtyOut.add(pos);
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
            EntitySample sample = ENTITY_POOL[entityCount++];
            sample.x = living.getX();
            sample.y = living.getY() + living.getBbHeight() * 0.5;
            sample.z = living.getZ();
            sample.vx = living.getX() - living.xo;
            sample.vy = living.getY() - living.yo;
            sample.vz = living.getZ() - living.zo;
        }
    }

    private static boolean isCameraInsideCobweb(float offX, float offY, float offZ) {
        return Math.abs(offX + 0.5f) < 0.72f
                && Math.abs(offY + 0.5f) < 0.72f
                && Math.abs(offZ + 0.5f) < 0.72f;
    }

    public static void render(WorldPassBatch batch) {
        if (batch.shadowPass || !VoxelSwayConfigState.isCobwebsActive()
                || ENTRIES.isEmpty()) {
            return;
        }
        double maxDistSq = 24.0 * 24.0;
        for (Entry e : ENTRIES.values()) {
            if (!e.meshedOnce) {
                continue;
            }
            float offX = (float) (e.pos.getX() - batch.camPos.x);
            float offY = (float) (e.pos.getY() - batch.camPos.y);
            float offZ = (float) (e.pos.getZ() - batch.camPos.z);
            if (isCameraInsideCobweb(offX, offY, offZ)) {
                continue;
            }
            if (!batch.isVisible(offX + 0.5f, offY + 0.5f, offZ + 0.5f, 1.2f, maxDistSq)) {
                continue;
            }
            batch.submitRotated45(e.colorMesh, e.cachedPackedLight, offX, offY, offZ);
        }
    }

    /**
     * Renders any cobweb block containing the camera eye as a paper-thin vanilla cross cutout so
     * stepping inside a cobweb never fills the view with thick 1/16 voxel blocks.
     */
    public static void renderCameraInsideCutouts(PoseStack levelPoseStack, MultiBufferSource bufferSource,
                                                 Vec3 camPos, boolean shadowPass) {
        if (shadowPass || levelPoseStack == null || bufferSource == null || camPos == null
                || !VoxelSwayConfigState.isCobwebsActive() || ENTRIES.isEmpty()) {
            return;
        }
        VertexConsumer vc = null;
        RenderType rt = null;
        PoseStack.Pose pose = levelPoseStack.last();
        for (Entry e : ENTRIES.values()) {
            float offX = (float) (e.pos.getX() - camPos.x);
            float offY = (float) (e.pos.getY() - camPos.y);
            float offZ = (float) (e.pos.getZ() - camPos.z);
            if (!isCameraInsideCobweb(offX, offY, offZ)) {
                continue;
            }
            if (vc == null) {
                rt = RenderType.entityCutout(TEX_COBWEB);
                vc = bufferSource.getBuffer(rt);
            }
            float x0 = offX + CROSS_MIN;
            float x1 = offX + CROSS_MAX;
            float z0 = offZ + CROSS_MIN;
            float z1 = offZ + CROSS_MAX;
            float y0 = offY;
            float y1 = offY + 1.0f;
            emitCutoutQuad(vc, pose, x0, y0, z0, x1, y1, z1, e.cachedPackedLight);
            emitCutoutQuad(vc, pose, x0, y0, z1, x1, y1, z0, e.cachedPackedLight);
        }
        if (vc != null && bufferSource instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch(rt);
        }
    }

    private static void emitCutoutQuad(VertexConsumer vc, PoseStack.Pose pose,
                                       float x0, float y0, float z0,
                                       float x1, float y1, float z1,
                                       int packedLight) {
        vc.vertex(pose.pose(), x0, y0, z0)
                .color(255, 255, 255, 255)
                .uv(0.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x0, y1, z0)
                .color(255, 255, 255, 255)
                .uv(0.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x1, y1, z1)
                .color(255, 255, 255, 255)
                .uv(1.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x1, y0, z1)
                .color(255, 255, 255, 255)
                .uv(1.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();

        vc.vertex(pose.pose(), x1, y0, z1)
                .color(255, 255, 255, 255)
                .uv(1.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x1, y1, z1)
                .color(255, 255, 255, 255)
                .uv(1.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x0, y1, z0)
                .color(255, 255, 255, 255)
                .uv(0.0f, 0.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
        vc.vertex(pose.pose(), x0, y0, z0)
                .color(255, 255, 255, 255)
                .uv(0.0f, 1.0f)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packedLight)
                .normal(pose.normal(), 0.0f, 1.0f, 0.0f)
                .endVertex();
    }

    private static double distSqToPlayer(BlockPos pos, Player player) {
        double dx = (pos.getX() + 0.5) - player.getX();
        double dy = (pos.getY() + 0.5) - player.getY();
        double dz = (pos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
