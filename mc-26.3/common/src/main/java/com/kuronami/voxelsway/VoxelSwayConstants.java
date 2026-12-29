package com.kuronami.voxelsway;

import com.mojang.logging.LogUtils;
import net.minecraft.resources.Identifier;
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

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}
