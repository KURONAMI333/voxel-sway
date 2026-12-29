package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.model.loading.v1.wrapper.WrapperBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Wraps baked chain and hanging lantern models to skip emitting block quads when the block belongs
 * to a free-hanging pendulum driven by {@code VoxPendulumService} (MC 26.3).
 */
public final class HangingPendulumFabricModel extends WrapperBlockStateModel {

    private static final Object HIDDEN_GEOMETRY_KEY = new Object();

    public HangingPendulumFabricModel(BlockStateModel wrappedModel) {
        super(wrappedModel);
    }

    @Override
    public Object createGeometryKey(BlockAndTintGetter blockView, BlockPos pos, BlockState state,
                                    RandomSource random) {
        if (VoxelSwayConfigState.isHangingChainsAndLanternsActive()
                && VoxPendulumService.isDynamicBlock(pos)) {
            return HIDDEN_GEOMETRY_KEY;
        }
        return super.createGeometryKey(blockView, pos, state, random);
    }

    @Override
    public void emitQuads(QuadEmitter emitter, BlockAndTintGetter blockView, BlockPos pos,
                          BlockState state, RandomSource random, Predicate<Direction> cullTest) {
        if (VoxelSwayConfigState.isHangingChainsAndLanternsActive()
                && VoxPendulumService.isDynamicBlock(pos)) {
            return;
        }
        super.emitQuads(emitter, blockView, pos, state, random, cullTest);
    }
}
