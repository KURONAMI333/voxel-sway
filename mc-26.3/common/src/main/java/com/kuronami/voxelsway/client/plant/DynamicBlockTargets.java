package com.kuronami.voxelsway.client.plant;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Concrete block-state targets wrapped at model-bake time (before tags are loaded) and fast
 * category predicates for the plant simulation services.
 */
public final class DynamicBlockTargets {

    private static final Set<Block> HANGING_PLANTS = Set.of(
            Blocks.VINE,
            Blocks.CAVE_VINES,
            Blocks.CAVE_VINES_PLANT,
            Blocks.WEEPING_VINES,
            Blocks.WEEPING_VINES_PLANT,
            Blocks.TWISTING_VINES,
            Blocks.TWISTING_VINES_PLANT,
            Blocks.HANGING_ROOTS
    );

    private static final Set<Block> UNDERWATER_PLANTS = Set.of(
            Blocks.KELP,
            Blocks.KELP_PLANT,
            Blocks.SEAGRASS,
            Blocks.TALL_SEAGRASS
    );

    private static final Set<Block> COBWEBS = Set.of(
            Blocks.COBWEB
    );

    private static final Set<Block> DOUBLE_PLANTS = Set.of(
            Blocks.TALL_GRASS,
            Blocks.LARGE_FERN,
            Blocks.SUNFLOWER,
            Blocks.LILAC,
            Blocks.ROSE_BUSH,
            Blocks.PEONY,
            Blocks.PITCHER_PLANT
    );

    private static final Set<Block> CROPS = Set.of(
            Blocks.WHEAT,
            Blocks.CARROTS,
            Blocks.POTATOES,
            Blocks.BEETROOTS
    );

    private static final Set<Block> PARTABLE_FOLIAGE = Set.of(
            Blocks.SHORT_GRASS,
            Blocks.TALL_GRASS,
            Blocks.FERN,
            Blocks.LARGE_FERN,
            Blocks.DANDELION,
            Blocks.POPPY,
            Blocks.BLUE_ORCHID,
            Blocks.ALLIUM,
            Blocks.AZURE_BLUET,
            Blocks.RED_TULIP,
            Blocks.ORANGE_TULIP,
            Blocks.WHITE_TULIP,
            Blocks.PINK_TULIP,
            Blocks.OXEYE_DAISY,
            Blocks.CORNFLOWER,
            Blocks.LILY_OF_THE_VALLEY,
            Blocks.TORCHFLOWER,
            Blocks.WITHER_ROSE,
            Blocks.SUNFLOWER,
            Blocks.LILAC,
            Blocks.ROSE_BUSH,
            Blocks.PEONY,
            Blocks.PITCHER_PLANT,
            Blocks.WHEAT,
            Blocks.CARROTS,
            Blocks.POTATOES,
            Blocks.BEETROOTS
    );

    private DynamicBlockTargets() {
    }

    public static List<BlockState> collectWrappedBlockStates() {
        List<BlockState> states = new ArrayList<>(256);

        for (BlockState s : Blocks.IRON_CHAIN.getStateDefinition().getPossibleStates()) {
            if (s.hasProperty(ChainBlock.AXIS) && s.getValue(ChainBlock.AXIS) == Direction.Axis.Y) {
                states.add(s);
            }
        }
        addHangingLanternStates(Blocks.LANTERN, states);
        addHangingLanternStates(Blocks.SOUL_LANTERN, states);

        addAllPossibleStates(HANGING_PLANTS, states);
        addAllPossibleStates(UNDERWATER_PLANTS, states);
        addAllPossibleStates(COBWEBS, states);
        addAllPossibleStates(PARTABLE_FOLIAGE, states);

        return states;
    }

    private static void addHangingLanternStates(Block block, List<BlockState> out) {
        for (BlockState s : block.getStateDefinition().getPossibleStates()) {
            if (s.hasProperty(LanternBlock.HANGING) && s.getValue(LanternBlock.HANGING)) {
                out.add(s);
            }
        }
    }

    private static void addAllPossibleStates(Set<Block> blocks, List<BlockState> out) {
        for (Block block : blocks) {
            out.addAll(block.getStateDefinition().getPossibleStates());
        }
    }

    public static boolean isHangingPlant(BlockState state) {
        return state != null && HANGING_PLANTS.contains(state.getBlock());
    }

    public static boolean isUnderwaterPlant(BlockState state) {
        return state != null && UNDERWATER_PLANTS.contains(state.getBlock());
    }

    public static boolean isCobweb(BlockState state) {
        return state != null && COBWEBS.contains(state.getBlock());
    }

    public static boolean isPartableFoliage(BlockState state) {
        return state != null && PARTABLE_FOLIAGE.contains(state.getBlock());
    }

    public static boolean isDoublePlant(BlockState state) {
        return state != null && DOUBLE_PLANTS.contains(state.getBlock());
    }

    public static boolean isCrop(BlockState state) {
        return state != null && CROPS.contains(state.getBlock());
    }
}
