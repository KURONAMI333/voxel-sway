package com.kuronami.voxelsway.neoforge;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import java.util.List;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.DelegateBlockStateModel;

/**
 * Wraps baked chain and hanging lantern models to hide their static block geometry when the
 * block belongs to a free-hanging pendulum driven by {@code VoxPendulumService} (MC 26.3).
 */
public final class HangingPendulumNeoModel extends DelegateBlockStateModel {

    public HangingPendulumNeoModel(BlockStateModel originalModel) {
        super(originalModel);
    }

    @Override
    public void collectParts(BlockAndTintGetter level, BlockPos pos, BlockState state,
                             RandomSource random, List<BlockStateModelPart> parts) {
        if (VoxelSwayConfigState.isHangingChainsAndLanternsActive()
                && VoxPendulumService.isDynamicBlock(pos)) {
            return;
        }
        super.collectParts(level, pos, state, random, parts);
    }
}
