package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.config.ToggleMode;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Fabric (FCAP v2) client configuration specification for Voxel Sway (MC 1.20.1).
 */
public final class VoxelSwayFabricConfig {

    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.EnumValue<ToggleMode> BANNERS;
    public static final ForgeConfigSpec.BooleanValue CAPTAIN_HEAD_BANNERS;
    public static final ForgeConfigSpec.EnumValue<ToggleMode> LEASHES;
    public static final ForgeConfigSpec.BooleanValue THIRD_PERSON_FISHING_LINE;
    public static final ForgeConfigSpec.BooleanValue HANGING_CHAINS_AND_LANTERNS;
    public static final ForgeConfigSpec.EnumValue<ToggleMode> PLAYER_CAPES;
    public static final ForgeConfigSpec.EnumValue<ToggleMode> HANGING_PLANTS;
    public static final ForgeConfigSpec.EnumValue<ToggleMode> UNDERWATER_PLANTS;
    public static final ForgeConfigSpec.EnumValue<ToggleMode> COBWEBS;
    public static final ForgeConfigSpec.EnumValue<ToggleMode> FOLIAGE_PARTING;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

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

        HANGING_PLANTS = builder
                .comment("Re-voxelize hanging plants such as vines, cave vines, weeping/twisting vines, and hanging roots (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.hangingPlants")
                .defineEnum("hangingPlants", ToggleMode.AUTO);

        UNDERWATER_PLANTS = builder
                .comment("Re-voxelize underwater plants such as kelp and seagrass with current sway (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.underwaterPlants")
                .defineEnum("underwaterPlants", ToggleMode.AUTO);

        COBWEBS = builder
                .comment("Re-voxelize cobwebs with subtle wind tremor and entity-contact sag (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.cobwebs")
                .defineEnum("cobwebs", ToggleMode.AUTO);

        FOLIAGE_PARTING = builder
                .comment("Part nearby grass, flowers, and crops around moving entities (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.foliageParting")
                .defineEnum("foliageParting", ToggleMode.AUTO);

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
        VoxelSwayConfigState.setHangingPlants(HANGING_PLANTS.get());
        VoxelSwayConfigState.setUnderwaterPlants(UNDERWATER_PLANTS.get());
        VoxelSwayConfigState.setCobwebs(COBWEBS.get());
        VoxelSwayConfigState.setFoliageParting(FOLIAGE_PARTING.get());
    }
}
