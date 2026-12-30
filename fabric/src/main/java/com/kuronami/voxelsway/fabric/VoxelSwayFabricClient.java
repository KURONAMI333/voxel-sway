package com.kuronami.voxelsway.fabric;

import com.kuronami.voxelsway.client.compat.CompatModDetector;
import com.kuronami.voxelsway.VoxelSwayConstants;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.banner.VoxBannerRenderer;
import com.kuronami.voxelsway.client.fishing.VoxFishingHookRenderer;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector.DetectedShape;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.NeoForgeConfigRegistry;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.NeoForgeModConfigEvents;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.client.ConfigScreenFactoryRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;

/**
 * Client-only Fabric entrypoint for Voxel Sway (MC 1.21.1).
 */
public final class VoxelSwayFabricClient implements ClientModInitializer {

    private static final ResourceLocation RELOAD_LISTENER_ID =
            VoxelSwayConstants.id("resource_reload");

    @Override
    public void onInitializeClient() {
        NeoForgeModConfigEvents.loading(VoxelSwayConstants.MOD_ID).register(config -> {
            if (config.getSpec() == VoxelSwayFabricConfig.SPEC) {
                VoxelSwayFabricConfig.syncToState();
            }
        });
        NeoForgeModConfigEvents.reloading(VoxelSwayConstants.MOD_ID).register(config -> {
            if (config.getSpec() == VoxelSwayFabricConfig.SPEC) {
                VoxelSwayFabricConfig.syncToState();
            }
        });
        NeoForgeConfigRegistry.INSTANCE.register(
                VoxelSwayConstants.MOD_ID, ModConfig.Type.CLIENT, VoxelSwayFabricConfig.SPEC);
        ConfigScreenFactoryRegistry.INSTANCE.register(
                VoxelSwayConstants.MOD_ID, ConfigurationScreen::new);
        if (VoxelSwayFabricConfig.SPEC.isLoaded()) {
            VoxelSwayFabricConfig.syncToState();
        }

        CompatModDetector.resolve(id -> FabricLoader.getInstance().isModLoaded(id));

        BlockEntityRenderers.register(BlockEntityType.BANNER, VoxBannerRenderer::new);
        EntityRendererRegistry.register(EntityType.FISHING_BOBBER, VoxFishingHookRenderer::new);

        ModelLoadingPlugin.register(ctx -> {
            StaticVoxelShellBuilder.clearPlateCache();
            Map<ModelResourceLocation, BlockState> vanillaTargets = collectTargetModelMap();
            Map<ModelResourceLocation, BlockState> moddedCandidates = collectModdedCandidateMap();
            ctx.modifyModelAfterBake().register((model, c) -> {
                if (model == null || c.topLevelId() == null || model instanceof HangingPendulumFabricModel) {
                    return model;
                }
                BlockState vanillaState = vanillaTargets.get(c.topLevelId());
                if (vanillaState != null) {
                    return new HangingPendulumFabricModel(model, vanillaState, false);
                }
                BlockState moddedState = moddedCandidates.get(c.topLevelId());
                if (moddedState == null) {
                    return model;
                }
                if (moddedState.getBlock() instanceof ChainBlock) {
                    return new HangingPendulumFabricModel(model, moddedState, true);
                }
                if (model.isCustomRenderer()
                        || model instanceof net.minecraft.client.resources.model.WeightedBakedModel) {
                    return model;
                }
                try {
                    RandomSource rand = RandomSource.create(42L);
                    int culled = 0;
                    for (Direction dir : Direction.values()) {
                        @SuppressWarnings("deprecation")
                        List<BakedQuad> sq = model.getQuads(moddedState, dir, rand);
                        if (sq != null) {
                            culled += sq.size();
                        }
                    }
                    if (culled != 0) {
                        return model;
                    }
                    @SuppressWarnings("deprecation")
                    List<BakedQuad> general = model.getQuads(moddedState, null, rand);
                    DetectedShape shape = ModdedBlockGeometryDetector.classifyBakedQuads(0, general);
                    if (shape != DetectedShape.NONE) {
                        DynamicBlockTargets.registerAutoDetected(moddedState, shape);
                        return new HangingPendulumFabricModel(model, moddedState, true);
                    }
                } catch (Exception | LinkageError ignored) {
                    return model;
                }
                return model;
            });
        });

        ClientTickEvents.END_CLIENT_TICK.register(VoxelSwayClientRuntime::onClientTick);
        WorldRenderEvents.AFTER_ENTITIES.register(ctx -> VoxelSwayClientRuntime.renderWorldPass(
                ctx.matrixStack(), ctx.consumers(), ctx.world(), ctx.camera().getPosition()));

        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                new SimpleSynchronousResourceReloadListener() {
                    @Override
                    public ResourceLocation getFabricId() {
                        return RELOAD_LISTENER_ID;
                    }

                    @Override
                    public void onResourceManagerReload(ResourceManager resourceManager) {
                        VoxelSwayClientRuntime.onResourceReload();
                    }
                });
    }

    private static Map<ModelResourceLocation, BlockState> collectTargetModelMap() {
        Map<ModelResourceLocation, BlockState> targets = new HashMap<>(512);
        for (BlockState state : DynamicBlockTargets.collectWrappedBlockStates()) {
            targets.put(BlockModelShaper.stateToModelLocation(state), state);
        }
        return targets;
    }

    private static Map<ModelResourceLocation, BlockState> collectModdedCandidateMap() {
        Map<ModelResourceLocation, BlockState> candidates = new HashMap<>(256);
        for (Block block : BuiltInRegistries.BLOCK) {
            if (DynamicBlockTargets.isVanillaTargetBlock(block)) {
                continue;
            }
            ResourceLocation id = BuiltInRegistries.BLOCK.getKey(block);
            if (id == null || "minecraft".equals(id.getNamespace())) {
                continue;
            }
            if (block instanceof ChainBlock) {
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    candidates.put(BlockModelShaper.stateToModelLocation(state), state);
                }
                continue;
            }
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                if (ModdedBlockGeometryDetector.isEligibleModdedCandidate(state)) {
                    candidates.put(BlockModelShaper.stateToModelLocation(state), state);
                }
            }
        }
        return candidates;
    }
}
