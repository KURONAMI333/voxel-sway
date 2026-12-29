package com.kuronami.voxelsway.client.pendulum;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Classifies whether a chain or lantern block at a given position belongs to a free-hanging
 * ceiling pendulum (1..8 vertical chains or 0 chains + single hanging lantern, anchored to a
 * non-air/non-liquid ceiling block and free at the bottom). Floor lanterns, horizontal chains,
 * and fixed chain columns braced at both ends always return {@code false} so vanilla stays intact.
 */
public final class HangingPendulumDetector {

    public static final int MAX_CHAIN_BLOCKS = 8;

    private HangingPendulumDetector() {
    }

    public static boolean isVerticalChain(BlockState state) {
        return state != null
                && state.is(Blocks.CHAIN)
                && state.hasProperty(ChainBlock.AXIS)
                && state.getValue(ChainBlock.AXIS) == Direction.Axis.Y;
    }

    public static boolean isHangingLantern(BlockState state) {
        return state != null
                && (state.is(Blocks.LANTERN) || state.is(Blocks.SOUL_LANTERN))
                && state.hasProperty(LanternBlock.HANGING)
                && state.getValue(LanternBlock.HANGING);
    }

    public static boolean isValidSupport(BlockState above) {
        return above != null && !above.isAir() && !above.liquid();
    }

    public static boolean isFreeHanging(BlockGetter level, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (isHangingLantern(state)) {
            if (level.getBlockState(pos.below()).blocksMotion()) {
                return false;
            }
            return findTopSupport(level, pos.above(), 0) != null;
        }
        if (!isVerticalChain(state)) {
            return false;
        }
        BlockPos topPos = pos;
        int upCount = 1;
        while (upCount <= MAX_CHAIN_BLOCKS && isVerticalChain(level.getBlockState(topPos.above()))) {
            topPos = topPos.above();
            upCount++;
        }
        if (upCount > MAX_CHAIN_BLOCKS) {
            return false;
        }
        if (!isValidSupport(level.getBlockState(topPos.above()))) {
            return false;
        }
        BlockPos cursor = pos.below();
        int totalChains = upCount;
        while (totalChains <= MAX_CHAIN_BLOCKS && isVerticalChain(level.getBlockState(cursor))) {
            totalChains++;
            cursor = cursor.below();
        }
        if (totalChains > MAX_CHAIN_BLOCKS) {
            return false;
        }
        BlockState bottom = level.getBlockState(cursor);
        if (isHangingLantern(bottom)) {
            return !level.getBlockState(cursor.below()).blocksMotion();
        }
        return bottom.isAir();
    }

    private static BlockPos findTopSupport(BlockGetter level, BlockPos cursor, int existingChains) {
        int chains = existingChains;
        BlockPos p = cursor;
        while (chains < MAX_CHAIN_BLOCKS && isVerticalChain(level.getBlockState(p))) {
            chains++;
            p = p.above();
        }
        if (isVerticalChain(level.getBlockState(p))) {
            return null;
        }
        return isValidSupport(level.getBlockState(p)) ? p : null;
    }
}
