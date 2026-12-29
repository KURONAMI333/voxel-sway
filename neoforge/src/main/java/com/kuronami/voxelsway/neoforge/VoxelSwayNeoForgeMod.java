package com.kuronami.voxelsway.neoforge;

import com.kuronami.revox.impl.client.CompatModDetector;
import com.kuronami.voxelsway.VoxelSwayConstants;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.banner.VoxBannerRenderer;
import com.kuronami.voxelsway.client.fishing.VoxFishingHookRenderer;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Client-only NeoForge entrypoint for Voxel Sway (MC 1.21.1).
 */
@Mod(value = VoxelSwayConstants.MOD_ID, dist = Dist.CLIENT)
public final class VoxelSwayNeoForgeMod {

    public VoxelSwayNeoForgeMod(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.CLIENT, VoxelSwayNeoForgeConfig.SPEC);
        modContainer.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);

        modEventBus.addListener(VoxelSwayNeoForgeMod::onClientSetup);
        modEventBus.addListener(VoxelSwayNeoForgeMod::onRegisterRenderers);
        modEventBus.addListener(VoxelSwayNeoForgeMod::onModifyBakingResult);
        modEventBus.addListener(VoxelSwayNeoForgeMod::onRegisterReloadListeners);
        modEventBus.addListener(VoxelSwayNeoForgeMod::onConfigLoading);
        modEventBus.addListener(VoxelSwayNeoForgeMod::onConfigReloading);

        NeoForge.EVENT_BUS.addListener(VoxelSwayNeoForgeMod::onClientTick);
        NeoForge.EVENT_BUS.addListener(VoxelSwayNeoForgeMod::onRenderLevelStage);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        CompatModDetector.resolve(id -> ModList.get().isLoaded(id));
    }

    private static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(BlockEntityType.BANNER, VoxBannerRenderer::new);
        event.registerEntityRenderer(EntityType.FISHING_BOBBER, VoxFishingHookRenderer::new);
    }

    private static void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        Map<ModelResourceLocation, BakedModel> models = event.getModels();
        for (BlockState state : Blocks.CHAIN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(ChainBlock.AXIS) && state.getValue(ChainBlock.AXIS) == Direction.Axis.Y) {
                wrapModel(models, state);
            }
        }
        for (BlockState state : Blocks.LANTERN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(LanternBlock.HANGING) && state.getValue(LanternBlock.HANGING)) {
                wrapModel(models, state);
            }
        }
        for (BlockState state : Blocks.SOUL_LANTERN.getStateDefinition().getPossibleStates()) {
            if (state.hasProperty(LanternBlock.HANGING) && state.getValue(LanternBlock.HANGING)) {
                wrapModel(models, state);
            }
        }
    }

    private static void wrapModel(Map<ModelResourceLocation, BakedModel> models, BlockState state) {
        ModelResourceLocation loc = BlockModelShaper.stateToModelLocation(state);
        BakedModel original = models.get(loc);
        if (original != null && !(original instanceof HangingPendulumNeoModel)) {
            models.put(loc, new HangingPendulumNeoModel(original));
        }
    }

    private static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resourceManager ->
                VoxelSwayClientRuntime.onResourceReload());
    }

    private static void onConfigLoading(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == VoxelSwayNeoForgeConfig.SPEC) {
            VoxelSwayNeoForgeConfig.syncToState();
        }
    }

    private static void onConfigReloading(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == VoxelSwayNeoForgeConfig.SPEC) {
            VoxelSwayNeoForgeConfig.syncToState();
        }
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        VoxelSwayClientRuntime.onClientTick(Minecraft.getInstance());
    }

    private static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        VoxPendulumService.render(event.getPoseStack(), mc.renderBuffers().bufferSource(),
                mc.level, event.getCamera().getPosition());
    }
}
