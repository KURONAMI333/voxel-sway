package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.ChainRingModelBuilder;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.DynamicBlockRegistry;
import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.renderer.v1.model.ForwardingBakedModel;
import net.fabricmc.fabric.api.renderer.v1.render.RenderContext;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Wraps baked chain, hanging lantern, and cross/flat plant models on Fabric to hide static block
 * geometry when driven by a dynamic service and serve 3-layer (8-quad) stacked voxel shells or 3D
 * open-ring chains otherwise.
 */
public final class HangingPendulumFabricModel extends ForwardingBakedModel {

    private final @Nullable List<BakedQuad> static3dQuads;
    private final boolean moddedTarget;

    public HangingPendulumFabricModel(BakedModel wrappedModel, BlockState targetState) {
        this(wrappedModel, targetState, false);
    }

    public HangingPendulumFabricModel(BakedModel wrappedModel, BlockState targetState, boolean moddedTarget) {
        this.wrapped = wrappedModel;
        this.moddedTarget = moddedTarget;
        this.static3dQuads = buildStatic3dQuads(wrappedModel, targetState);
    }

    @SuppressWarnings("deprecation")
    private static @Nullable List<BakedQuad> buildStatic3dQuads(BakedModel original, BlockState state) {
        if (original == null || state == null || original instanceof WeightedBakedModel) {
            return null;
        }
        RandomSource rand = RandomSource.create(42L);
        List<BakedQuad> all = new ArrayList<>(16);
        List<BakedQuad> general = original.getQuads(state, null, rand);
        if (general != null && !general.isEmpty()) {
            all.addAll(general);
        }
        for (Direction dir : Direction.values()) {
            List<BakedQuad> sq = original.getQuads(state, dir, rand);
            if (sq != null && !sq.isEmpty()) {
                all.addAll(sq);
            }
        }

        if (DynamicBlockTargets.isStaticChain(state)) {
            Direction.Axis axis = state.hasProperty(ChainBlock.AXIS)
                    ? state.getValue(ChainBlock.AXIS)
                    : Direction.Axis.Y;
            TextureAtlasSprite sprite = StaticVoxelShellBuilder.firstSprite(all);
            if (sprite == null) {
                sprite = original.getParticleIcon();
            }
            List<BakedQuad> built = ChainRingModelBuilder.buildStaticChainQuads(sprite, axis);
            return built.isEmpty() ? null : built;
        }
        if (DynamicBlockTargets.isStaticHangingLantern(state)) {
            TextureAtlasSprite sprite = StaticVoxelShellBuilder.firstSprite(all);
            if (sprite == null) {
                sprite = original.getParticleIcon();
            }
            List<BakedQuad> built = ChainRingModelBuilder.buildStaticHangingLanternQuads(all, sprite);
            return built.isEmpty() ? null : built;
        }
        if (DynamicBlockTargets.isStaticStackedShellTarget(state)) {
            StaticVoxelShellBuilder.BuildResult res = StaticVoxelShellBuilder.buildStackedShell(state, all);
            return res.transformed() && !res.quads().isEmpty() ? res.quads() : null;
        }
        return null;
    }

    private boolean shouldServeStatic3d(@Nullable BlockState state) {
        if (state == null || static3dQuads == null || !VoxelSwayConfigState.isStatic3dVoxelBlocksActive()) {
            return false;
        }
        if (moddedTarget && !VoxelSwayConfigState.isModdedCrossBlocksActive()) {
            return false;
        }
        return !VoxelSwayConfigState.isBlockBlacklisted(state);
    }

    @Override
    public boolean isVanillaAdapter() {
        return false;
    }

    @Override
    public void emitBlockQuads(BlockAndTintGetter blockView, BlockState state, BlockPos pos,
                               Supplier<RandomSource> randomSupplier, RenderContext context) {
        if (DynamicBlockRegistry.isDynamicBlock(pos)) {
            return;
        }
        if (shouldServeStatic3d(state)) {
            QuadEmitter emitter = context.getEmitter();
            for (int i = 0; i < static3dQuads.size(); i++) {
                emitter.fromVanilla(static3dQuads.get(i), null, null);
                emitter.emit();
            }
            return;
        }
        super.emitBlockQuads(blockView, state, pos, randomSupplier, context);
    }

    @Override
    @SuppressWarnings("deprecation")
    public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource rand) {
        if (shouldServeStatic3d(state)) {
            return side == null ? static3dQuads : List.of();
        }
        return super.getQuads(state, side, rand);
    }
}
