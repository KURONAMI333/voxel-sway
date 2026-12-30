package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.config.ToggleMode;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
import java.util.List;
import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Fabric (FCAP v2) client configuration specification for Voxel Sway (MC 1.20.1).
 */
public final class VoxelSwayFabricConfig {

    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.EnumValue<VoxelSwayQuality> QUALITY_PRESET;
    public static final ForgeConfigSpec.IntValue SIM_HZ;
    public static final ForgeConfigSpec.DoubleValue WIND_STRENGTH;
    public static final ForgeConfigSpec.BooleanValue PLAYER_PUSH;
    public static final ForgeConfigSpec.IntValue VANILLA_SHADE_MODE;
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
    public static final ForgeConfigSpec.BooleanValue STATIC_3D_VOXEL_BLOCKS;
    public static final ForgeConfigSpec.BooleanValue MODDED_CROSS_BLOCKS;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> BLOCK_BLACKLIST;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        QUALITY_PRESET = builder
                .comment("Overall simulation budget and LOD distance tier (OFF / LOW / STANDARD / HIGH).")
                .translation("voxel_sway.configuration.qualityPreset")
                .defineEnum("qualityPreset", VoxelSwayQuality.STANDARD);

        SIM_HZ = builder
                .comment("Physics and re-voxelization update rate per second (12-60, default 20).")
                .translation("voxel_sway.configuration.simHz")
                .defineInRange("simHz", 20, 12, 60);

        WIND_STRENGTH = builder
                .comment("Global multiplier for the shared wind field (0.0-2.5, default 1.0).")
                .translation("voxel_sway.configuration.windStrength")
                .defineInRange("windStrength", 1.0, 0.0, 2.5);

        PLAYER_PUSH = builder
                .comment("Allow nearby players and entities to push and disturb voxelized cloth and hanging objects.")
                .translation("voxel_sway.configuration.playerPush")
                .define("playerPush", true);

        VANILLA_SHADE_MODE = builder
                .comment("When shaders are off: 1 = block-like directional face shading (matches wool), 0 = true outward normals.")
                .translation("voxel_sway.configuration.vanillaShadeMode")
                .defineInRange("vanillaShadeMode", 1, 0, 1);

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
                .comment("Sway kelp, seagrass, and live cross corals with underwater currents (AUTO yields to Physics Mod and active shaderpacks; use FORCE_ON to override).")
                .translation("voxel_sway.configuration.underwaterPlants")
                .defineEnum("underwaterPlants", ToggleMode.AUTO);

        COBWEBS = builder
                .comment("Re-voxelize cobwebs with subtle wind tremor and entity-contact sag (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.cobwebs")
                .defineEnum("cobwebs", ToggleMode.AUTO);

        FOLIAGE_PARTING = builder
                .comment("Part nearby grass, flowers, crops, and sugar cane around moving entities (AUTO yields to Physics Mod and active shaderpacks; use FORCE_ON to override).")
                .translation("voxel_sway.configuration.foliageParting")
                .defineEnum("foliageParting", ToggleMode.AUTO);

        STATIC_3D_VOXEL_BLOCKS = builder
                .comment("Render chains, hanging lantern links, and cross/flat plants with 1/16 voxel depth in static terrain chunks.")
                .translation("voxel_sway.configuration.static3dVoxelBlocks")
                .define("static3dVoxelBlocks", true);

        MODDED_CROSS_BLOCKS = builder
                .comment("Automatically detect modded cross (X) and crop (#) blocks and modded ChainBlock subclasses for 1/16 voxel 3D depth and foliage parting.")
                .translation("voxel_sway.configuration.moddedCrossBlocks")
                .define("moddedCrossBlocks", true);

        BLOCK_BLACKLIST = builder
                .comment("Block IDs excluded from 3D voxel shells and dynamic sway (supports exact 'modid:block_name' and wildcard 'modid:*').")
                .translation("voxel_sway.configuration.blockBlacklist")
                .defineListAllowEmpty(List.of("blockBlacklist"), List::of, obj -> obj instanceof String);

        SPEC = builder.build();
    }

    private VoxelSwayFabricConfig() {
    }

    public static void syncToState() {
        if (!SPEC.isLoaded()) {
            return;
        }
        VoxelSwayConfigState.setQualityPreset(QUALITY_PRESET.get());
        VoxelSwayConfigState.setSimHz(SIM_HZ.get());
        VoxelSwayConfigState.setWindStrength(WIND_STRENGTH.get().floatValue());
        VoxelSwayConfigState.setPlayerPush(PLAYER_PUSH.get());
        VoxelSwayConfigState.setVanillaShadeMode(VANILLA_SHADE_MODE.get());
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
        VoxelSwayConfigState.setStatic3dVoxelBlocks(STATIC_3D_VOXEL_BLOCKS.get());
        VoxelSwayConfigState.setModdedCrossBlocks(MODDED_CROSS_BLOCKS.get());
        VoxelSwayConfigState.setBlockBlacklist(BLOCK_BLACKLIST.get());
    }
}
