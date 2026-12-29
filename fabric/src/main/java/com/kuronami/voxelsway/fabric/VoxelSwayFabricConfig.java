package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.config.ToggleMode;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Fabric (FCAP v4) client configuration specification for Voxel Sway (MC 1.21.1).
 */
public final class VoxelSwayFabricConfig {

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.EnumValue<ToggleMode> BANNERS;
    public static final ModConfigSpec.BooleanValue CAPTAIN_HEAD_BANNERS;
    public static final ModConfigSpec.EnumValue<ToggleMode> LEASHES;
    public static final ModConfigSpec.BooleanValue THIRD_PERSON_FISHING_LINE;
    public static final ModConfigSpec.BooleanValue HANGING_CHAINS_AND_LANTERNS;
    public static final ModConfigSpec.EnumValue<ToggleMode> PLAYER_CAPES;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        BANNERS = builder
                .comment("Re-voxelize standing and wall banners (AUTO yields to Physics Mod / Banner Physics).")
                .translation("voxel_sway.configuration.banners")
                .defineEnum("banners", ToggleMode.AUTO);

        CAPTAIN_HEAD_BANNERS = builder
                .comment("Re-voxelize banners worn on raid captains' and mobs' heads.")
                .translation("voxel_sway.configuration.captainHeadBanners")
                .define("captainHeadBanners", true);

        LEASHES = builder
                .comment("Re-voxelize entity leashes (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.leashes")
                .defineEnum("leashes", ToggleMode.AUTO);

        THIRD_PERSON_FISHING_LINE = builder
                .comment("Re-voxelize fishing lines in third-person view and for other players.")
                .translation("voxel_sway.configuration.thirdPersonFishingLine")
                .define("thirdPersonFishingLine", true);

        HANGING_CHAINS_AND_LANTERNS = builder
                .comment("Swing free-hanging vertical chains and hanging lanterns in the wind.")
                .translation("voxel_sway.configuration.hangingChainsAndLanterns")
                .define("hangingChainsAndLanterns", true);

        PLAYER_CAPES = builder
                .comment("Re-voxelize player capes (AUTO yields to WaveyCapes / Physics Mod / Cloth Cloaks).")
                .translation("voxel_sway.configuration.playerCapes")
                .defineEnum("playerCapes", ToggleMode.AUTO);

        SPEC = builder.build();
    }

    private VoxelSwayFabricConfig() {
    }

    public static void syncToState() {
        if (!SPEC.isLoaded()) {
            return;
        }
        VoxelSwayConfigState.setBanners(BANNERS.get());
        VoxelSwayConfigState.setCaptainHeadBanners(CAPTAIN_HEAD_BANNERS.get());
        VoxelSwayConfigState.setLeashes(LEASHES.get());
        VoxelSwayConfigState.setThirdPersonFishingLine(THIRD_PERSON_FISHING_LINE.get());
        VoxelSwayConfigState.setHangingChainsAndLanterns(HANGING_CHAINS_AND_LANTERNS.get());
        VoxelSwayConfigState.setPlayerCapes(PLAYER_CAPES.get());
    }
}
