package com.kuronami.voxelsway.fabric;

import com.kuronami.revox.impl.client.CompatModDetector;
import com.kuronami.voxelsway.VoxelSwayConstants;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.banner.VoxBannerRenderer;
import com.kuronami.voxelsway.client.fishing.VoxFishingHookRenderer;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.NeoForgeConfigRegistry;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.NeoForgeModConfigEvents;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.client.ConfigScreenFactoryRegistry;
import java.util.HashSet;
import java.util.Set;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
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

        Set<ModelResourceLocation> targetModels = collectPendulumModelLocations();
        ModelLoadingPlugin.register(ctx -> ctx.modifyModelAfterBake().register((model, c) -> {
            if (model == null || c.topLevelId() == null || !targetModels.contains(c.topLevelId())) {
                return model;
            }
            if (model instanceof HangingPendulumFabricModel) {
                return model;
            }
            return new HangingPendulumFabricModel(model);
        }));

        ClientTickEvents.END_CLIENT_TICK.register(VoxelSwayClientRuntime::onClientTick);
        WorldRenderEvents.AFTER_ENTITIES.register(ctx -> VoxPendulumService.render(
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

    private static Set<ModelResourceLocation> collectPendulumModelLocations() {
        Set<ModelResourceLocation> targets = new HashSet<>();
        for (BlockState state : Blocks.CHAIN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(ChainBlock.AXIS) && state.getValue(ChainBlock.AXIS) == Direction.Axis.Y) {
                targets.add(BlockModelShaper.stateToModelLocation(state));
            }
        }
        for (BlockState state : Blocks.LANTERN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(LanternBlock.HANGING) && state.getValue(LanternBlock.HANGING)) {
                targets.add(BlockModelShaper.stateToModelLocation(state));
            }
        }
        for (BlockState state : Blocks.SOUL_LANTERN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(LanternBlock.HANGING) && state.getValue(LanternBlock.HANGING)) {
                targets.add(BlockModelShaper.stateToModelLocation(state));
            }
        }
        return targets;
    }
}
