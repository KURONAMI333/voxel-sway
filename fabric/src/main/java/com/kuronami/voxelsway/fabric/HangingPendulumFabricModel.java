package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.pendulum.HangingPendulumDetector;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.renderer.v1.model.ForwardingBakedModel;
import net.fabricmc.fabric.api.renderer.v1.render.RenderContext;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Wraps baked chain and hanging lantern models to skip emitting block quads when the block belongs
 * to a free-hanging pendulum driven by {@code VoxPendulumService}. Item models remain untouched.
 */
public final class HangingPendulumFabricModel extends ForwardingBakedModel {

    public HangingPendulumFabricModel(BakedModel wrappedModel) {
        this.wrapped = wrappedModel;
    }

    @Override
    public boolean isVanillaAdapter() {
        return false;
    }

    @Override
    public void emitBlockQuads(BlockAndTintGetter blockView, BlockState state, BlockPos pos,
                               Supplier<RandomSource> randomSupplier, RenderContext context) {
        if (VoxelSwayConfigState.isHangingChainsAndLanternsActive()
                && HangingPendulumDetector.isFreeHanging(blockView, pos)) {
            return;
        }
        super.emitBlockQuads(blockView, state, pos, randomSupplier, context);
    }
}
