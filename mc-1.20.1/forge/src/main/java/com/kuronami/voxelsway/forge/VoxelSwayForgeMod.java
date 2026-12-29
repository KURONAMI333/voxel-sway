package com.kuronami.voxelsway.forge;

import com.kuronami.voxelsway.VoxelSwayConstants;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;

/**
 * Forge mod entrypoint for Voxel Sway (MC 1.20.1). Delegates client setup exclusively on {@link Dist#CLIENT}.
 */
@Mod(VoxelSwayConstants.MOD_ID)
public final class VoxelSwayForgeMod {

    public VoxelSwayForgeMod() {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> VoxelSwayForgeClient.init());
    }
}
