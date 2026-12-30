package com.kuronami.voxelsway.client.plant;

import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector.DetectedShape;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/**
 * Concrete vanilla block-state targets wrapped at model-bake time (before tags are loaded),
 * runtime auto-detected modded cross/crop targets, and fast category predicates for all plant
 * simulation services (MC 26.3).
 */
public final class DynamicBlockTargets {

    private static final Set<Block> COPPER_CHAINS = Set.copyOf(Blocks.COPPER_CHAIN.asList());
    private static final Set<Block> COPPER_LANTERNS = Set.copyOf(Blocks.COPPER_LANTERN.asList());

    private static final Set<Block> HANGING_PLANTS = Set.of(
            Blocks.VINE,
            Blocks.CAVE_VINES,
            Blocks.CAVE_VINES_PLANT,
            Blocks.WEEPING_VINES,
            Blocks.WEEPING_VINES_PLANT,
            Blocks.TWISTING_VINES,
            Blocks.TWISTING_VINES_PLANT,
            Blocks.HANGING_ROOTS,
            Blocks.PALE_HANGING_MOSS
    );

    private static final Set<Block> LIVE_CORALS = Set.of(
            Blocks.TUBE_CORAL,
            Blocks.BRAIN_CORAL,
            Blocks.BUBBLE_CORAL,
            Blocks.FIRE_CORAL,
            Blocks.HORN_CORAL
    );

    /**
     * Dead cross corals get static 3D stacked voxel shells ONLY (zero dynamic simulation cost).
     */
    private static final Set<Block> STATIC_ONLY_SHELLS = Set.of(
            Blocks.DEAD_TUBE_CORAL,
            Blocks.DEAD_BRAIN_CORAL,
            Blocks.DEAD_BUBBLE_CORAL,
            Blocks.DEAD_FIRE_CORAL,
            Blocks.DEAD_HORN_CORAL
    );

    private static final Set<Block> UNDERWATER_PLANTS = Set.of(
            Blocks.KELP,
            Blocks.KELP_PLANT,
            Blocks.SEAGRASS,
            Blocks.TALL_SEAGRASS,
            Blocks.TUBE_CORAL,
            Blocks.BRAIN_CORAL,
            Blocks.BUBBLE_CORAL,
            Blocks.FIRE_CORAL,
            Blocks.HORN_CORAL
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
            Blocks.BEETROOTS,
            Blocks.NETHER_WART
    );

    private static final Set<Block> PARTABLE_FOLIAGE = Set.of(
            Blocks.SHORT_GRASS,
            Blocks.TALL_GRASS,
            Blocks.FERN,
            Blocks.LARGE_FERN,
            Blocks.SHORT_DRY_GRASS,
            Blocks.TALL_DRY_GRASS,
            Blocks.BUSH,
            Blocks.FIREFLY_BUSH,
            Blocks.DANDELION,
            Blocks.GOLDEN_DANDELION,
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
            Blocks.OPEN_EYEBLOSSOM,
            Blocks.CLOSED_EYEBLOSSOM,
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
            Blocks.BEETROOTS,
            Blocks.OAK_SAPLING,
            Blocks.SPRUCE_SAPLING,
            Blocks.BIRCH_SAPLING,
            Blocks.JUNGLE_SAPLING,
            Blocks.ACACIA_SAPLING,
            Blocks.DARK_OAK_SAPLING,
            Blocks.CHERRY_SAPLING,
            Blocks.PALE_OAK_SAPLING,
            Blocks.BAMBOO_SAPLING,
            Blocks.DEAD_BUSH,
            Blocks.SWEET_BERRY_BUSH,
            Blocks.BROWN_MUSHROOM,
            Blocks.RED_MUSHROOM,
            Blocks.CRIMSON_FUNGUS,
            Blocks.WARPED_FUNGUS,
            Blocks.CRIMSON_ROOTS,
            Blocks.WARPED_ROOTS,
            Blocks.NETHER_SPROUTS,
            Blocks.NETHER_WART,
            Blocks.SUGAR_CANE
    );

    private static final Set<Block> STIFF_PLANTS = Set.of(
            Blocks.OAK_SAPLING,
            Blocks.SPRUCE_SAPLING,
            Blocks.BIRCH_SAPLING,
            Blocks.JUNGLE_SAPLING,
            Blocks.ACACIA_SAPLING,
            Blocks.DARK_OAK_SAPLING,
            Blocks.CHERRY_SAPLING,
            Blocks.PALE_OAK_SAPLING,
            Blocks.BAMBOO_SAPLING,
            Blocks.DEAD_BUSH,
            Blocks.SWEET_BERRY_BUSH,
            Blocks.BROWN_MUSHROOM,
            Blocks.RED_MUSHROOM,
            Blocks.CRIMSON_FUNGUS,
            Blocks.WARPED_FUNGUS,
            Blocks.CRIMSON_ROOTS,
            Blocks.WARPED_ROOTS,
            Blocks.NETHER_SPROUTS,
            Blocks.NETHER_WART
    );

    private static final Map<BlockState, DetectedShape> AUTO_DETECTED_MODDED = new ConcurrentHashMap<>();

    private DynamicBlockTargets() {
    }

    public static void clearAutoDetected() {
        AUTO_DETECTED_MODDED.clear();
    }

    public static void registerAutoDetected(BlockState state, DetectedShape shape) {
        if (state != null && shape != null && shape != DetectedShape.NONE) {
            AUTO_DETECTED_MODDED.put(state, shape);
        }
    }

    public static boolean isAutoDetectedModded(BlockState state) {
        return state != null && AUTO_DETECTED_MODDED.containsKey(state);
    }

    public static DetectedShape autoDetectedShape(BlockState state) {
        return state != null ? AUTO_DETECTED_MODDED.getOrDefault(state, DetectedShape.NONE) : DetectedShape.NONE;
    }

    public static List<BlockState> collectWrappedBlockStates() {
        List<BlockState> states = new ArrayList<>(768);

        // Wrap all 3 chain axes (X, Y, Z) for IRON_CHAIN and all 8 COPPER_CHAIN stages.
        states.addAll(Blocks.IRON_CHAIN.getStateDefinition().getPossibleStates());
        for (Block copperChain : COPPER_CHAINS) {
            states.addAll(copperChain.getStateDefinition().getPossibleStates());
        }

        addHangingLanternStates(Blocks.LANTERN, states);
        addHangingLanternStates(Blocks.SOUL_LANTERN, states);
        for (Block copperLantern : COPPER_LANTERNS) {
            addHangingLanternStates(copperLantern, states);
        }

        addAllPossibleStates(HANGING_PLANTS, states);
        addAllPossibleStates(UNDERWATER_PLANTS, states);
        addAllPossibleStates(STATIC_ONLY_SHELLS, states);
        addAllPossibleStates(COBWEBS, states);
        addAllPossibleStates(PARTABLE_FOLIAGE, states);

        return states;
    }

    public static boolean isVanillaTargetBlock(Block block) {
        return block == Blocks.IRON_CHAIN
                || COPPER_CHAINS.contains(block)
                || block == Blocks.LANTERN
                || block == Blocks.SOUL_LANTERN
                || COPPER_LANTERNS.contains(block)
                || HANGING_PLANTS.contains(block)
                || UNDERWATER_PLANTS.contains(block)
                || STATIC_ONLY_SHELLS.contains(block)
                || COBWEBS.contains(block)
                || PARTABLE_FOLIAGE.contains(block);
    }

    public static boolean isVanillaChainBlock(Block block) {
        return block == Blocks.IRON_CHAIN || COPPER_CHAINS.contains(block);
    }

    public static boolean isVanillaLanternBlock(Block block) {
        return block == Blocks.LANTERN
                || block == Blocks.SOUL_LANTERN
                || COPPER_LANTERNS.contains(block);
    }

    public static boolean isStaticChain(BlockState state) {
        return state != null && (isVanillaChainBlock(state.getBlock()) || state.getBlock() instanceof ChainBlock);
    }

    public static boolean isStaticHangingLantern(BlockState state) {
        return state != null
                && isVanillaLanternBlock(state.getBlock())
                && state.hasProperty(LanternBlock.HANGING)
                && state.getValue(LanternBlock.HANGING);
    }

    public static boolean isStaticStackedShellTarget(BlockState state) {
        if (state == null) {
            return false;
        }
        // Pitcher plant upper half has a custom 3D pod model; leave its static geometry untouched.
        if (state.is(Blocks.PITCHER_PLANT)
                && state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
            return false;
        }
        Block b = state.getBlock();
        return PARTABLE_FOLIAGE.contains(b)
                || HANGING_PLANTS.contains(b)
                || UNDERWATER_PLANTS.contains(b)
                || STATIC_ONLY_SHELLS.contains(b)
                || COBWEBS.contains(b)
                || AUTO_DETECTED_MODDED.containsKey(state);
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
        return state != null
                && HANGING_PLANTS.contains(state.getBlock())
                && !VoxelSwayConfigState.isBlockBlacklisted(state);
    }

    public static boolean isUnderwaterPlant(BlockState state) {
        return state != null
                && UNDERWATER_PLANTS.contains(state.getBlock())
                && !VoxelSwayConfigState.isBlockBlacklisted(state);
    }

    public static boolean isLiveCoral(BlockState state) {
        return state != null
                && LIVE_CORALS.contains(state.getBlock())
                && !VoxelSwayConfigState.isBlockBlacklisted(state);
    }

    public static boolean isCobweb(BlockState state) {
        return state != null
                && COBWEBS.contains(state.getBlock())
                && !VoxelSwayConfigState.isBlockBlacklisted(state);
    }

    public static boolean isPartableFoliage(BlockState state) {
        if (state == null || VoxelSwayConfigState.isBlockBlacklisted(state)) {
            return false;
        }
        if (PARTABLE_FOLIAGE.contains(state.getBlock())) {
            return true;
        }
        if (VoxelSwayConfigState.isModdedCrossBlocksActive() && AUTO_DETECTED_MODDED.containsKey(state)) {
            try {
                if (state.is(BlockTags.FIRE)) {
                    return false;
                }
            } catch (Throwable ignored) {
                // Tags may not be bound in headless unit tests.
            }
            return true;
        }
        return false;
    }

    public static boolean isSugarCane(BlockState state) {
        return state != null
                && state.is(Blocks.SUGAR_CANE)
                && !VoxelSwayConfigState.isBlockBlacklisted(state);
    }

    public static boolean isDoublePlant(BlockState state) {
        if (state == null) {
            return false;
        }
        if (DOUBLE_PLANTS.contains(state.getBlock())) {
            return true;
        }
        return AUTO_DETECTED_MODDED.containsKey(state)
                && state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF);
    }

    public static boolean isCrop(BlockState state) {
        if (state == null) {
            return false;
        }
        return CROPS.contains(state.getBlock())
                || AUTO_DETECTED_MODDED.get(state) == DetectedShape.CROP;
    }

    public static boolean isStiffPlant(BlockState state) {
        return state != null && STIFF_PLANTS.contains(state.getBlock());
    }
}
