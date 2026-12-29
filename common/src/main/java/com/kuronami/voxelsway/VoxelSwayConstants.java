package com.kuronami.voxelsway;

import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

/**
 * Shared constants for Voxel Sway.
 */
public final class VoxelSwayConstants {

    public static final String MOD_ID = "voxel_sway";
    public static final String MOD_NAME = "Voxel Sway";
    public static final Logger LOGGER = LogUtils.getLogger();

    private VoxelSwayConstants() {
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }
}
