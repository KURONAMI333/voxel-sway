package com.kuronami.voxelsway.neoforge;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.ChainRingModelBuilder;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.DynamicBlockRegistry;
import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.SimpleModelWrapper;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.DelegateBlockStateModel;
import org.jetbrains.annotations.Nullable;

/**
 * Wraps baked chain, hanging lantern, and cross/flat plant models to hide static block geometry
 * when driven by a dynamic service and serve 1/16 voxel 3D open-ring chains, 3D lantern upper
 * links, or 3-layer stacked voxel shells in static terrain chunks (MC 26.3).
 */
public final class HangingPendulumNeoModel extends DelegateBlockStateModel {

    private final BlockState targetState;
    private final boolean moddedTarget;
    private final @Nullable BlockStateModelPart static3dPart;

    public HangingPendulumNeoModel(BlockStateModel originalModel, BlockState targetState) {
        this(originalModel, targetState, false);
    }

    public HangingPendulumNeoModel(BlockStateModel originalModel, BlockState targetState, boolean moddedTarget) {
        super(originalModel);
        this.targetState = targetState;
        this.moddedTarget = moddedTarget;
        this.static3dPart = buildStatic3dPart(originalModel, targetState);
    }

    private static @Nullable BlockStateModelPart buildStatic3dPart(BlockStateModel original, BlockState state) {
        if (original == null || state == null || original instanceof WeightedVariants) {
            return null;
        }
        RandomSource rand = RandomSource.create(42L);
        List<BlockStateModelPart> origParts = new ArrayList<>(4);
        try {
            original.collectParts(rand, origParts);
        } catch (Exception | LinkageError ignored) {
            return null;
        }
        if (origParts.isEmpty()) {
            return null;
        }

        List<BakedQuad> origAll = new ArrayList<>(16);
        for (int i = 0; i < origParts.size(); i++) {
            BlockStateModelPart part = origParts.get(i);
            List<BakedQuad> general = part.getQuads(null);
            if (general != null && !general.isEmpty()) {
                origAll.addAll(general);
            }
            for (Direction dir : Direction.values()) {
                List<BakedQuad> sideQuads = part.getQuads(dir);
                if (sideQuads != null && !sideQuads.isEmpty()) {
                    origAll.addAll(sideQuads);
                }
            }
        }

        Material.Baked particleMat = original.particleMaterial();
        if (particleMat == null) {
            particleMat = origParts.get(0).particleMaterial();
        }
        boolean useAo = origParts.get(0).useAmbientOcclusion();

        if (DynamicBlockTargets.isStaticChain(state)) {
            Direction.Axis axis = state.hasProperty(ChainBlock.AXIS)
                    ? state.getValue(ChainBlock.AXIS)
                    : Direction.Axis.Y;
            TextureAtlasSprite sprite = StaticVoxelShellBuilder.firstSprite(origAll);
            if (sprite == null && particleMat != null) {
                sprite = particleMat.sprite();
            }
            BakedQuad.MaterialInfo mi = StaticVoxelShellBuilder.firstMaterialInfo(origAll);
            List<BakedQuad> built = ChainRingModelBuilder.buildStaticChainQuads(mi, sprite, axis);
            return built.isEmpty() ? null : wrapPart(built, useAo, particleMat, sprite);
        }

        if (DynamicBlockTargets.isStaticHangingLantern(state)) {
            TextureAtlasSprite sprite = StaticVoxelShellBuilder.firstSprite(origAll);
            if (sprite == null && particleMat != null) {
                sprite = particleMat.sprite();
            }
            List<BakedQuad> built = ChainRingModelBuilder.buildStaticHangingLanternQuads(origAll, sprite);
            return built.isEmpty() ? null : wrapPart(built, useAo, particleMat, sprite);
        }

        if (DynamicBlockTargets.isStaticStackedShellTarget(state)) {
            StaticVoxelShellBuilder.BuildResult res =
                    StaticVoxelShellBuilder.buildStackedShell(state, origAll);
            return res.transformed() && !res.quads().isEmpty()
                    ? wrapPart(res.quads(), useAo, particleMat, null)
                    : null;
        }

        return null;
    }

    private static BlockStateModelPart wrapPart(List<BakedQuad> quads, boolean useAo,
                                                @Nullable Material.Baked particleMat,
                                                @Nullable TextureAtlasSprite fallbackSprite) {
        QuadCollection.Builder qb = new QuadCollection.Builder();
        for (int i = 0; i < quads.size(); i++) {
            qb.addUnculledFace(quads.get(i));
        }
        Material.Baked mat = particleMat;
        if (mat == null) {
            TextureAtlasSprite sp = fallbackSprite != null
                    ? fallbackSprite
                    : StaticVoxelShellBuilder.firstSprite(quads);
            if (sp != null) {
                mat = new Material.Baked(sp, false);
            }
        }
        return new SimpleModelWrapper(qb.build(), useAo, mat);
    }

    private boolean shouldServeStatic3d(@Nullable BlockState state) {
        if (state == null || static3dPart == null || !VoxelSwayConfigState.isStatic3dVoxelBlocksActive()) {
            return false;
        }
        if (moddedTarget && !VoxelSwayConfigState.isModdedCrossBlocksActive()) {
            return false;
        }
        return !VoxelSwayConfigState.isBlockBlacklisted(state);
    }

    @Override
    public void collectParts(BlockAndTintGetter level, BlockPos pos, BlockState state,
                             RandomSource random, List<BlockStateModelPart> parts) {
        if (DynamicBlockRegistry.isDynamicBlock(pos)) {
            return;
        }
        if (shouldServeStatic3d(state)) {
            parts.add(static3dPart);
            return;
        }
        super.collectParts(level, pos, state, random, parts);
    }

    @Override
    public void collectParts(RandomSource random, List<BlockStateModelPart> parts) {
        if (shouldServeStatic3d(targetState)) {
            parts.add(static3dPart);
            return;
        }
        super.collectParts(random, parts);
    }
}
