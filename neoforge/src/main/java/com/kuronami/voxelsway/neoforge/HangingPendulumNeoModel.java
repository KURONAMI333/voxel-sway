package com.kuronami.voxelsway.neoforge;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.ChainRingModelBuilder;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.DynamicBlockRegistry;
import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.RenderType;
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
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import org.jetbrains.annotations.Nullable;

/**
 * Wraps baked chain, hanging lantern, and cross/flat plant models to:
 * <ol>
 *   <li>Hide static block geometry when the block is currently driven by a dynamic service.</li>
 *   <li>Serve pre-built 1/16 voxel 3D open-ring chains, 3D lantern upper links, or 3-layer (8-quad)
 *       stacked voxel shells directly inside static terrain chunks when
 *       {@link VoxelSwayConfigState#isStatic3dVoxelBlocksActive()} is enabled and the block is not
 *       blacklisted.</li>
 * </ol>
 */
public final class HangingPendulumNeoModel extends BakedModelWrapper<BakedModel> {

    public static final ModelProperty<Boolean> HIDE_STATIC = new ModelProperty<>();

    private final @Nullable List<BakedQuad> static3dQuads;
    private final @Nullable RenderType primaryRenderType;
    private final boolean moddedTarget;

    public HangingPendulumNeoModel(BakedModel originalModel, BlockState targetState) {
        this(originalModel, targetState, false);
    }

    public HangingPendulumNeoModel(BakedModel originalModel, BlockState targetState, boolean moddedTarget) {
        super(originalModel);
        this.moddedTarget = moddedTarget;
        this.static3dQuads = buildStatic3dQuads(originalModel, targetState);
        this.primaryRenderType = resolvePrimaryRenderType(originalModel, targetState);
    }

    private static @Nullable RenderType resolvePrimaryRenderType(BakedModel original, BlockState state) {
        if (original == null || state == null) {
            return null;
        }
        try {
            var set = original.getRenderTypes(state, RandomSource.create(42L), ModelData.EMPTY);
            if (set != null && !set.isEmpty()) {
                return set.asList().get(0);
            }
        } catch (Exception | LinkageError ignored) {
            // Fall back to cutout if custom model throws during bake-time render-type probe.
        }
        return RenderType.cutout();
    }

    private static @Nullable List<BakedQuad> buildStatic3dQuads(BakedModel original, BlockState state) {
        if (original == null || state == null || original instanceof WeightedBakedModel) {
            return null;
        }
        RandomSource rand = RandomSource.create(42L);
        List<BakedQuad> origGeneral = collectAllOriginalQuads(original, state, rand);

        if (DynamicBlockTargets.isStaticChain(state)) {
            Direction.Axis axis = state.hasProperty(ChainBlock.AXIS)
                    ? state.getValue(ChainBlock.AXIS)
                    : Direction.Axis.Y;
            TextureAtlasSprite sprite = StaticVoxelShellBuilder.firstSprite(origGeneral);
            if (sprite == null) {
                sprite = original.getParticleIcon(ModelData.EMPTY);
            }
            List<BakedQuad> built = ChainRingModelBuilder.buildStaticChainQuads(sprite, axis);
            return built.isEmpty() ? null : built;
        }

        if (DynamicBlockTargets.isStaticHangingLantern(state)) {
            TextureAtlasSprite sprite = StaticVoxelShellBuilder.firstSprite(origGeneral);
            if (sprite == null) {
                sprite = original.getParticleIcon(ModelData.EMPTY);
            }
            List<BakedQuad> built = ChainRingModelBuilder.buildStaticHangingLanternQuads(origGeneral, sprite);
            return built.isEmpty() ? null : built;
        }

        if (DynamicBlockTargets.isStaticStackedShellTarget(state)) {
            StaticVoxelShellBuilder.BuildResult res =
                    StaticVoxelShellBuilder.buildStackedShell(state, origGeneral);
            return res.transformed() && !res.quads().isEmpty() ? res.quads() : null;
        }

        return null;
    }

    static List<BakedQuad> collectAllOriginalQuads(BakedModel original, BlockState state, RandomSource rand) {
        List<BakedQuad> all = new ArrayList<>(16);
        List<BakedQuad> general = original.getQuads(state, null, rand, ModelData.EMPTY, null);
        if (general != null && !general.isEmpty()) {
            all.addAll(general);
        }
        for (Direction dir : Direction.values()) {
            List<BakedQuad> sideQuads = original.getQuads(state, dir, rand, ModelData.EMPTY, null);
            if (sideQuads != null && !sideQuads.isEmpty()) {
                all.addAll(sideQuads);
            }
        }
        return all;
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
    public ModelData getModelData(BlockAndTintGetter level, BlockPos pos, BlockState state, ModelData data) {
        if (DynamicBlockRegistry.isDynamicBlock(pos)) {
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
        if (shouldServeStatic3d(state)) {
            if (renderType != null && primaryRenderType != null && renderType != primaryRenderType) {
                return List.of();
            }
            return side == null ? static3dQuads : List.of();
        }
        return super.getQuads(state, side, rand, extraData, renderType);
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
