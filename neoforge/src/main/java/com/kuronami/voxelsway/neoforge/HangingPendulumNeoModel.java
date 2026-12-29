package com.kuronami.voxelsway.neoforge;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.pendulum.HangingPendulumDetector;
import java.util.List;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import org.jetbrains.annotations.Nullable;

/**
 * Wraps baked chain and hanging lantern models to hide their static block geometry when the
 * block belongs to a free-hanging pendulum driven by {@code VoxPendulumService}.
 */
public final class HangingPendulumNeoModel extends BakedModelWrapper<BakedModel> {

    public static final ModelProperty<Boolean> HIDE_STATIC = new ModelProperty<>();

    public HangingPendulumNeoModel(BakedModel originalModel) {
        super(originalModel);
    }

    @Override
    public ModelData getModelData(BlockAndTintGetter level, BlockPos pos, BlockState state, ModelData data) {
        if (VoxelSwayConfigState.isHangingChainsAndLanternsActive()
                && HangingPendulumDetector.isFreeHanging(level, pos)) {
            return data.derive().with(HIDE_STATIC, Boolean.TRUE).build();
        }
        return super.getModelData(level, pos, state, data);
    }

    @Override
    public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side,
                                    RandomSource rand, ModelData extraData, @Nullable RenderType renderType) {
        if (extraData != null && Boolean.TRUE.equals(extraData.get(HIDE_STATIC))) {
            return List.of();
        }
        return super.getQuads(state, side, rand, extraData, renderType);
    }
}
