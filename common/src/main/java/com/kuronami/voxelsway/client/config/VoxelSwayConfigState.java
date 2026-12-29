package com.kuronami.voxelsway.client.config;

import com.kuronami.revox.api.ReVoxQuality;
import com.kuronami.revox.impl.client.CompatModDetector;
import com.kuronami.revox.impl.client.ReVoxEngine;
import net.minecraft.client.Minecraft;

/**
 * Thread-safe runtime configuration state for Voxel Sway.
 *
 * <p>Loader-specific config specs push values into this holder via {@code syncToState()}. The
 * render and simulation code reads only from here, so common code never touches loader APIs.</p>
 */
public final class VoxelSwayConfigState {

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

    private VoxelSwayConfigState() {
    }

    // ---------- raw values ----------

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
            requestLevelRendererRefresh();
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
            requestLevelRendererRefresh();
        }
    }

    public static void setUnderwaterPlants(ToggleMode mode) {
        ToggleMode next = mode != null ? mode : ToggleMode.AUTO;
        boolean changed = underwaterPlants != next;
        underwaterPlants = next;
        if (changed) {
            requestLevelRendererRefresh();
        }
    }

    public static void setCobwebs(ToggleMode mode) {
        ToggleMode next = mode != null ? mode : ToggleMode.AUTO;
        boolean changed = cobwebs != next;
        cobwebs = next;
        if (changed) {
            requestLevelRendererRefresh();
        }
    }

    public static void setFoliageParting(ToggleMode mode) {
        ToggleMode next = mode != null ? mode : ToggleMode.AUTO;
        boolean changed = foliageParting != next;
        foliageParting = next;
        if (changed) {
            requestLevelRendererRefresh();
        }
    }

    // ---------- resolved feature activation (AUTO degradation) ----------

    public static boolean isBannersActive() {
        if (ReVoxEngine.qualityPreset() == ReVoxQuality.OFF) {
            return false;
        }
        return switch (banners) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasPhysicsMod() && !CompatModDetector.hasBannerPhysics();
        };
    }

    public static boolean isCaptainHeadBannersActive() {
        return ReVoxEngine.qualityPreset() != ReVoxQuality.OFF && captainHeadBanners;
    }

    public static boolean isLeashesActive() {
        if (ReVoxEngine.qualityPreset() == ReVoxQuality.OFF) {
            return false;
        }
        return switch (leashes) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasPhysicsMod();
        };
    }

    public static boolean isThirdPersonFishingLineActive() {
        return ReVoxEngine.qualityPreset() != ReVoxQuality.OFF && thirdPersonFishingLine;
    }

    public static boolean isHangingChainsAndLanternsActive() {
        return ReVoxEngine.qualityPreset() != ReVoxQuality.OFF && hangingChainsAndLanterns;
    }

    public static boolean isPlayerCapesActive() {
        if (ReVoxEngine.qualityPreset() == ReVoxQuality.OFF) {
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
        return isPhysicsToggleActive(underwaterPlants);
    }

    public static boolean isCobwebsActive() {
        return isPhysicsToggleActive(cobwebs);
    }

    public static boolean isFoliagePartingActive() {
        return isPhysicsToggleActive(foliageParting);
    }

    private static boolean isPhysicsToggleActive(ToggleMode mode) {
        if (ReVoxEngine.qualityPreset() == ReVoxQuality.OFF) {
            return false;
        }
        return switch (mode) {
            case FORCE_ON -> true;
            case OFF -> false;
            case AUTO -> !CompatModDetector.hasPhysicsMod();
        };
    }

    /**
     * Rebuilds chunk render buffers on the main thread after hanging chain/lantern mode changes,
     * so the baked block models and voxel pendulums swap cleanly.
     */
    private static void requestLevelRendererRefresh() {
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            return;
        }
        if (mc == null) {
            return;
        }
        Runnable task = () -> {
            try {
                if (mc.levelRenderer != null) {
                    mc.levelRenderer.allChanged();
                }
            } catch (Throwable ignored) {
                // Renderer not ready yet; nothing to rebuild.
            }
        };
        try {
            if (mc.isSameThread()) {
                task.run();
            } else {
                mc.execute(task);
            }
        } catch (Throwable ignored) {
            task.run();
        }
    }
}
