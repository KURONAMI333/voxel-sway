package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.config.ToggleMode;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.TranslatableEnum;

/**
 * Fabric (FCAP v5) client configuration specification for Voxel Sway (MC 26.3).
 */
public final class VoxelSwayFabricConfig {

    public enum QualityOption implements TranslatableEnum {
        OFF(VoxelSwayQuality.OFF, "voxel_sway.quality.off"),
        LOW(VoxelSwayQuality.LOW, "voxel_sway.quality.low"),
        STANDARD(VoxelSwayQuality.STANDARD, "voxel_sway.quality.standard"),
        HIGH(VoxelSwayQuality.HIGH, "voxel_sway.quality.high");

        private final VoxelSwayQuality value;
        private final String translationKey;

        QualityOption(VoxelSwayQuality value, String translationKey) {
            this.value = value;
            this.translationKey = translationKey;
        }

        public VoxelSwayQuality toQuality() {
            return value;
        }

        @Override
        public Component getTranslatedName() {
            return Component.translatable(translationKey);
        }
    }

    public enum ToggleOption implements TranslatableEnum {
        AUTO(ToggleMode.AUTO, "voxel_sway.toggle.auto"),
        FORCE_ON(ToggleMode.FORCE_ON, "voxel_sway.toggle.force_on"),
        OFF(ToggleMode.OFF, "voxel_sway.toggle.off");

        private final ToggleMode value;
        private final String translationKey;

        ToggleOption(ToggleMode value, String translationKey) {
            this.value = value;
            this.translationKey = translationKey;
        }

        public ToggleMode toMode() {
            return value;
        }

        @Override
        public Component getTranslatedName() {
            return Component.translatable(translationKey);
        }
    }

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.EnumValue<QualityOption> QUALITY_PRESET;
    public static final ModConfigSpec.IntValue SIM_HZ;
    public static final ModConfigSpec.DoubleValue WIND_STRENGTH;
    public static final ModConfigSpec.BooleanValue PLAYER_PUSH;
    public static final ModConfigSpec.IntValue VANILLA_SHADE_MODE;
    public static final ModConfigSpec.EnumValue<ToggleOption> BANNERS;
    public static final ModConfigSpec.BooleanValue CAPTAIN_HEAD_BANNERS;
    public static final ModConfigSpec.EnumValue<ToggleOption> LEASHES;
    public static final ModConfigSpec.BooleanValue THIRD_PERSON_FISHING_LINE;
    public static final ModConfigSpec.BooleanValue HANGING_CHAINS_AND_LANTERNS;
    public static final ModConfigSpec.EnumValue<ToggleOption> PLAYER_CAPES;
    public static final ModConfigSpec.EnumValue<ToggleOption> HANGING_PLANTS;
    public static final ModConfigSpec.EnumValue<ToggleOption> UNDERWATER_PLANTS;
    public static final ModConfigSpec.EnumValue<ToggleOption> COBWEBS;
    public static final ModConfigSpec.EnumValue<ToggleOption> FOLIAGE_PARTING;
    public static final ModConfigSpec.BooleanValue STATIC_3D_VOXEL_BLOCKS;
    public static final ModConfigSpec.BooleanValue MODDED_CROSS_BLOCKS;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> BLOCK_BLACKLIST;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        QUALITY_PRESET = builder
                .comment("Voxel physics quality preset (OFF, LOW, STANDARD, HIGH).")
                .translation("voxel_sway.configuration.qualityPreset")
                .defineEnum("qualityPreset", QualityOption.STANDARD);

        SIM_HZ = builder
                .comment("Simulation tick rate in Hz (12-60).")
                .translation("voxel_sway.configuration.simHz")
                .defineInRange("simHz", 20, 12, 60);

        WIND_STRENGTH = builder
                .comment("Global wind force multiplier (0.0-2.5).")
                .translation("voxel_sway.configuration.windStrength")
                .defineInRange("windStrength", 1.0, 0.0, 2.5);

        PLAYER_PUSH = builder
                .comment("Enable player and entity movement pushing nearby voxel strands.")
                .translation("voxel_sway.configuration.playerPush")
                .define("playerPush", true);

        VANILLA_SHADE_MODE = builder
                .comment("Vanilla directional face shading when shaders are inactive (0 = off, 1 = on).")
                .translation("voxel_sway.configuration.vanillaShadeMode")
                .defineInRange("vanillaShadeMode", 1, 0, 1);

        BANNERS = builder
                .comment("Voxelize standing and wall banners (AUTO yields to Physics Mod / Banner Physics).")
                .translation("voxel_sway.configuration.banners")
                .defineEnum("banners", ToggleOption.AUTO);

        CAPTAIN_HEAD_BANNERS = builder
                .comment("Voxelize banners worn on raid captains' and mobs' heads.")
                .translation("voxel_sway.configuration.captainHeadBanners")
                .define("captainHeadBanners", true);

        LEASHES = builder
                .comment("Voxelize entity leashes (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.leashes")
                .defineEnum("leashes", ToggleOption.AUTO);

        THIRD_PERSON_FISHING_LINE = builder
                .comment("Voxelize fishing lines in third-person view and for other players.")
                .translation("voxel_sway.configuration.thirdPersonFishingLine")
                .define("thirdPersonFishingLine", true);

        HANGING_CHAINS_AND_LANTERNS = builder
                .comment("Swing free-hanging vertical chains and hanging lanterns in the wind.")
                .translation("voxel_sway.configuration.hangingChainsAndLanterns")
                .define("hangingChainsAndLanterns", true);

        PLAYER_CAPES = builder
                .comment("Voxelize player capes (AUTO yields to WaveyCapes / Physics Mod / Cloth Cloaks).")
                .translation("voxel_sway.configuration.playerCapes")
                .defineEnum("playerCapes", ToggleOption.AUTO);

        HANGING_PLANTS = builder
                .comment("Voxelize hanging plants such as vines, cave vines, weeping/twisting vines, and hanging roots (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.hangingPlants")
                .defineEnum("hangingPlants", ToggleOption.AUTO);

        UNDERWATER_PLANTS = builder
                .comment("Sway kelp, seagrass, and live cross corals with underwater currents (AUTO yields to Physics Mod and active shaderpacks; use FORCE_ON to override).")
                .translation("voxel_sway.configuration.underwaterPlants")
                .defineEnum("underwaterPlants", ToggleOption.AUTO);

        COBWEBS = builder
                .comment("Voxelize cobwebs with subtle wind tremor and entity-contact sag (AUTO yields to Physics Mod).")
                .translation("voxel_sway.configuration.cobwebs")
                .defineEnum("cobwebs", ToggleOption.AUTO);

        FOLIAGE_PARTING = builder
                .comment("Part nearby grass, flowers, crops, and sugar cane around moving entities (AUTO yields to Physics Mod and active shaderpacks; use FORCE_ON to override).")
                .translation("voxel_sway.configuration.foliageParting")
                .defineEnum("foliageParting", ToggleOption.AUTO);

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
                .defineListAllowEmpty("blockBlacklist", List.of(), () -> "modid:block_name", obj -> obj instanceof String);

        SPEC = builder.build();
    }

    private VoxelSwayFabricConfig() {
    }

    public static void syncToState() {
        if (!SPEC.isLoaded()) {
            return;
        }
        VoxelSwayConfigState.setQualityPreset(QUALITY_PRESET.get().toQuality());
        VoxelSwayConfigState.setSimHz(SIM_HZ.get());
        VoxelSwayConfigState.setWindStrength(WIND_STRENGTH.get().floatValue());
        VoxelSwayConfigState.setPlayerPush(PLAYER_PUSH.get());
        VoxelSwayConfigState.setVanillaShadeMode(VANILLA_SHADE_MODE.get());
        VoxelSwayConfigState.setBanners(BANNERS.get().toMode());
        VoxelSwayConfigState.setCaptainHeadBanners(CAPTAIN_HEAD_BANNERS.get());
        VoxelSwayConfigState.setLeashes(LEASHES.get().toMode());
        VoxelSwayConfigState.setThirdPersonFishingLine(THIRD_PERSON_FISHING_LINE.get());
        VoxelSwayConfigState.setHangingChainsAndLanterns(HANGING_CHAINS_AND_LANTERNS.get());
        VoxelSwayConfigState.setPlayerCapes(PLAYER_CAPES.get().toMode());
        VoxelSwayConfigState.setHangingPlants(HANGING_PLANTS.get().toMode());
        VoxelSwayConfigState.setUnderwaterPlants(UNDERWATER_PLANTS.get().toMode());
        VoxelSwayConfigState.setCobwebs(COBWEBS.get().toMode());
        VoxelSwayConfigState.setFoliageParting(FOLIAGE_PARTING.get().toMode());
        VoxelSwayConfigState.setStatic3dVoxelBlocks(STATIC_3D_VOXEL_BLOCKS.get());
        VoxelSwayConfigState.setModdedCrossBlocks(MODDED_CROSS_BLOCKS.get());
        VoxelSwayConfigState.setBlockBlacklist(BLOCK_BLACKLIST.get());
    }
}
