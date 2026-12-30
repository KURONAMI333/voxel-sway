package com.kuronami.voxelsway.client.config;

import com.kuronami.cubic.client.v1.ShaderCompat;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.compat.CompatModDetector;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Thread-safe runtime configuration state for Voxel Sway (MC 26.3).
 *
 * <p>Loader-specific config specs push values into this holder via {@code syncToState()}. The
 * render and simulation code reads only from here, so common code never touches loader APIs.</p>
 */
public final class VoxelSwayConfigState {

    private static volatile VoxelSwayQuality qualityPreset = VoxelSwayQuality.STANDARD;
    private static volatile int simHz = 20;
    private static volatile float windStrength = 1.0f;
    private static volatile boolean playerPush = true;
    private static volatile int vanillaShadeMode = 1;

    private static volatile ToggleMode banners = ToggleMode.AUTO;
    private static volatile boolean captainHeadBanners = true;
    private static volatile ToggleMode leashes = ToggleMode.AUTO;
    private static volatile boolean thirdPersonFishingLine = true;
    private static volatile boolean hangingChainsAndLanterns = true;
    private static volatile ToggleMode playerCapes = ToggleMode.AUTO;
    private static volatile ToggleMode hangingPlants = ToggleMode.AUTO;
    private static volatile ToggleMode underwaterPlants = ToggleMode.AUTO;
    private static volatile ToggleMode cobwebs = ToggleMode.AUTO;
    private static volatile ToggleMode foliageParting = ToggleMode.AUTO;
    private static volatile boolean static3dVoxelBlocks = true;
    private static volatile boolean moddedCrossBlocks = true;
    private static volatile BlockBlacklistMatcher blockBlacklist = BlockBlacklistMatcher.EMPTY;

    private VoxelSwayConfigState() {
    }

    // ---------- raw values ----------

    public static VoxelSwayQuality qualityPreset() {
        return qualityPreset;
    }

    public static int simHz() {
        return simHz;
    }

    public static float windStrength() {
        return windStrength;
    }

    public static boolean playerPush() {
        return playerPush;
    }

    public static int vanillaShadeMode() {
        return vanillaShadeMode;
    }

    public static boolean vanillaDirectionalShade() {
        return vanillaShadeMode != 0;
    }

    public static void setQualityPreset(VoxelSwayQuality value) {
        VoxelSwayQuality next = value != null ? value : VoxelSwayQuality.STANDARD;
        boolean changed = qualityPreset != next;
        qualityPreset = next;
        if (changed) {
            VoxelSwayClientRuntime.onStatic3dConfigChanged();
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static void setSimHz(int value) {
        simHz = Math.max(12, Math.min(60, value));
    }

    public static void setWindStrength(float value) {
        if (!Float.isFinite(value)) {
            windStrength = 1.0f;
            return;
        }
        windStrength = Math.max(0.0f, Math.min(2.5f, value));
    }

    public static void setPlayerPush(boolean value) {
        playerPush = value;
    }

    public static void setVanillaShadeMode(int value) {
        vanillaShadeMode = Math.max(0, Math.min(1, value));
    }

    public static ToggleMode bannersMode() {
        return banners;
    }

    public static boolean captainHeadBanners() {
        return captainHeadBanners;
    }

    public static ToggleMode leashesMode() {
        return leashes;
    }

    public static boolean thirdPersonFishingLine() {
        return thirdPersonFishingLine;
    }

    public static boolean hangingChainsAndLanterns() {
        return hangingChainsAndLanterns;
    }

    public static ToggleMode playerCapesMode() {
        return playerCapes;
    }

    public static ToggleMode hangingPlantsMode() {
        return hangingPlants;
    }

    public static ToggleMode underwaterPlantsMode() {
        return underwaterPlants;
    }

    public static ToggleMode cobwebsMode() {
        return cobwebs;
    }

    public static ToggleMode foliagePartingMode() {
        return foliageParting;
    }

    public static boolean static3dVoxelBlocks() {
        return static3dVoxelBlocks;
    }

    public static boolean moddedCrossBlocks() {
        return moddedCrossBlocks;
    }

    public static List<String> blockBlacklist() {
        return blockBlacklist.normalizedEntries();
    }

    public static void setBanners(ToggleMode mode) {
        banners = mode != null ? mode : ToggleMode.AUTO;
    }

    public static void setCaptainHeadBanners(boolean value) {
        captainHeadBanners = value;
    }

    public static void setLeashes(ToggleMode mode) {
        leashes = mode != null ? mode : ToggleMode.AUTO;
    }

    public static void setThirdPersonFishingLine(boolean value) {
        thirdPersonFishingLine = value;
    }

    public static void setHangingChainsAndLanterns(boolean value) {
        boolean changed = hangingChainsAndLanterns != value;
        hangingChainsAndLanterns = value;
        if (changed) {
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static void setPlayerCapes(ToggleMode mode) {
        playerCapes = mode != null ? mode : ToggleMode.AUTO;
    }

    public static void setHangingPlants(ToggleMode mode) {
        ToggleMode next = mode != null ? mode : ToggleMode.AUTO;
        boolean changed = hangingPlants != next;
        hangingPlants = next;
        if (changed) {
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static void setUnderwaterPlants(ToggleMode mode) {
        ToggleMode next = mode != null ? mode : ToggleMode.AUTO;
        boolean changed = underwaterPlants != next;
        underwaterPlants = next;
        if (changed) {
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static void setCobwebs(ToggleMode mode) {
        ToggleMode next = mode != null ? mode : ToggleMode.AUTO;
        boolean changed = cobwebs != next;
        cobwebs = next;
        if (changed) {
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static void setFoliageParting(ToggleMode mode) {
        ToggleMode next = mode != null ? mode : ToggleMode.AUTO;
        boolean changed = foliageParting != next;
        foliageParting = next;
        if (changed) {
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static void setStatic3dVoxelBlocks(boolean value) {
        boolean changed = static3dVoxelBlocks != value;
        static3dVoxelBlocks = value;
        if (changed) {
            VoxelSwayClientRuntime.onStatic3dConfigChanged();
        }
    }

    public static void setModdedCrossBlocks(boolean value) {
        boolean changed = moddedCrossBlocks != value;
        moddedCrossBlocks = value;
        if (changed) {
            VoxelSwayClientRuntime.onStatic3dConfigChanged();
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static void setBlockBlacklist(List<? extends String> entries) {
        BlockBlacklistMatcher compiled = BlockBlacklistMatcher.compile(entries);
        boolean changed = !blockBlacklist.equals(compiled);
        blockBlacklist = compiled;
        if (changed) {
            VoxelSwayClientRuntime.onStatic3dConfigChanged();
            VoxelSwayClientRuntime.onCategoryConfigChanged();
        }
    }

    public static boolean isBlockIdBlacklisted(String namespace, String path) {
        return blockBlacklist.matches(namespace, path);
    }

    public static boolean isBlockBlacklisted(BlockState state) {
        return state != null && isBlockBlacklisted(state.getBlock());
    }

    public static boolean isBlockBlacklisted(Block block) {
        if (block == null || blockBlacklist.isEmpty()) {
            return false;
        }
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        return id != null && blockBlacklist.matches(id.getNamespace(), id.getPath());
    }

    // ---------- resolved feature activation (AUTO degradation) ----------

    public static boolean isBannersActive() {
        if (qualityPreset == VoxelSwayQuality.OFF) {
            return false;
        }
        return switch (banners) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasPhysicsMod() && !CompatModDetector.hasBannerPhysics();
        };
    }

    public static boolean isCaptainHeadBannersActive() {
        return qualityPreset != VoxelSwayQuality.OFF && captainHeadBanners;
    }

    public static boolean isLeashesActive() {
        if (qualityPreset == VoxelSwayQuality.OFF) {
            return false;
        }
        return switch (leashes) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasPhysicsMod();
        };
    }

    public static boolean isThirdPersonFishingLineActive() {
        return qualityPreset != VoxelSwayQuality.OFF && thirdPersonFishingLine;
    }

    public static boolean isHangingChainsAndLanternsActive() {
        return qualityPreset != VoxelSwayQuality.OFF && hangingChainsAndLanterns;
    }

    public static boolean isPlayerCapesActive() {
        if (qualityPreset == VoxelSwayQuality.OFF) {
            return false;
        }
        return switch (playerCapes) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasWaveyCapes()
                    && !CompatModDetector.hasPhysicsMod()
                    && !CompatModDetector.hasClothCloaks();
        };
    }

    public static boolean isHangingPlantsActive() {
        return isPhysicsToggleActive(hangingPlants);
    }

    public static boolean isUnderwaterPlantsActive() {
        return isShaderAwarePhysicsToggleActive(underwaterPlants);
    }

    public static boolean isCobwebsActive() {
        return isPhysicsToggleActive(cobwebs);
    }

    public static boolean isFoliagePartingActive() {
        return isShaderAwarePhysicsToggleActive(foliageParting);
    }

    public static boolean isStatic3dVoxelBlocksActive() {
        return qualityPreset != VoxelSwayQuality.OFF && static3dVoxelBlocks;
    }

    public static boolean isModdedCrossBlocksActive() {
        return qualityPreset != VoxelSwayQuality.OFF && moddedCrossBlocks;
    }

    private static boolean isPhysicsToggleActive(ToggleMode mode) {
        if (qualityPreset == VoxelSwayQuality.OFF) {
            return false;
        }
        return switch (mode) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasPhysicsMod();
        };
    }

    /**
     * In {@link ToggleMode#AUTO}, yields dynamic foliage parting and underwater plant sway to
     * active Iris/Oculus shaderpacks so plants stay in {@code gbuffers_terrain} with their static
     * 3-layer 1/16 voxel shells, shader waving, lighting, and terrain shadows intact.
     */
    private static boolean isShaderAwarePhysicsToggleActive(ToggleMode mode) {
        if (qualityPreset == VoxelSwayQuality.OFF) {
            return false;
        }
        return switch (mode) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasPhysicsMod() && !ShaderCompat.isShaderPackInUse();
        };
    }
}
