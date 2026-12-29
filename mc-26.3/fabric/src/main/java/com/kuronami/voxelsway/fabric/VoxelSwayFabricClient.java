package com.kuronami.voxelsway.fabric;

import com.kuronami.revox.impl.client.CompatModDetector;
import com.kuronami.voxelsway.VoxelSwayConstants;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.banner.VoxBannerRenderer;
import com.kuronami.voxelsway.client.fishing.VoxFishingHookRenderer;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import fuzs.forgeconfigapiport.fabric.api.v5.ConfigRegistry;
import fuzs.forgeconfigapiport.fabric.api.v5.ModConfigEvents;
import fuzs.forgeconfigapiport.fabric.api.v5.client.ConfigScreenFactoryRegistry;
import java.util.HashSet;
import java.util.Set;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;

/**
 * Client-only Fabric entrypoint for Voxel Sway (MC 26.3).
 */
public final class VoxelSwayFabricClient implements ClientModInitializer {

    private static final Identifier RELOAD_LISTENER_ID =
            VoxelSwayConstants.id("resource_reload");

    @Override
    public void onInitializeClient() {
        ModConfigEvents.loading(VoxelSwayConstants.MOD_ID).register(config -> {
            if (config.getSpec() == VoxelSwayFabricConfig.SPEC) {
                VoxelSwayFabricConfig.syncToState();
            }
        });
        ModConfigEvents.reloading(VoxelSwayConstants.MOD_ID).register(config -> {
            if (config.getSpec() == VoxelSwayFabricConfig.SPEC) {
                VoxelSwayFabricConfig.syncToState();
            }
        });
        ConfigRegistry.INSTANCE.register(
                VoxelSwayConstants.MOD_ID, ModConfig.Type.CLIENT, VoxelSwayFabricConfig.SPEC);
        ConfigScreenFactoryRegistry.INSTANCE.register(
                VoxelSwayConstants.MOD_ID, ConfigurationScreen::new);
        if (VoxelSwayFabricConfig.SPEC.isLoaded()) {
            VoxelSwayFabricConfig.syncToState();
        }

        CompatModDetector.resolve(id -> FabricLoader.getInstance().isModLoaded(id));

        BlockEntityRendererRegistry.register(BlockEntityTypes.BANNER, VoxBannerRenderer::new);
        EntityRendererRegistry.register(EntityTypes.FISHING_BOBBER, VoxFishingHookRenderer::new);

        Set<BlockState> targetStates = collectPendulumBlockStates();
        ModelLoadingPlugin.register(ctx -> ctx.modifyBlockModelAfterBake().register((model, c) -> {
            if (model == null || c.state() == null || !targetStates.contains(c.state())) {
                return model;
            }
            if (model instanceof HangingPendulumFabricModel) {
                return model;
            }
            return new HangingPendulumFabricModel(model);
        }));

        ClientTickEvents.END_CLIENT_TICK.register(VoxelSwayClientRuntime::onClientTick);
        LevelRenderEvents.COLLECT_SUBMITS.register(ctx -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                VoxPendulumService.render(ctx.poseStack(), ctx.submitNodeCollector(),
                        mc.level, ctx.levelState().cameraRenderState.pos);
            }
        });

        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                RELOAD_LISTENER_ID,
                (ResourceManagerReloadListener) resourceManager -> VoxelSwayClientRuntime.onResourceReload());
    }

    private static Set<BlockState> collectPendulumBlockStates() {
        Set<BlockState> targets = new HashSet<>();
        for (BlockState state : Blocks.IRON_CHAIN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(ChainBlock.AXIS) && state.getValue(ChainBlock.AXIS) == Direction.Axis.Y) {
                targets.add(state);
            }
        }
        for (BlockState state : Blocks.LANTERN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(LanternBlock.HANGING) && state.getValue(LanternBlock.HANGING)) {
                targets.add(state);
            }
        }
        for (BlockState state : Blocks.SOUL_LANTERN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(LanternBlock.HANGING) && state.getValue(LanternBlock.HANGING)) {
                targets.add(state);
            }
        }
        return targets;
    }
}
