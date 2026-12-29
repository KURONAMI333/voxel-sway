package com.kuronami.voxelsway.neoforge;

import com.kuronami.revox.impl.client.CompatModDetector;
import com.kuronami.voxelsway.VoxelSwayConstants;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.banner.VoxBannerRenderer;
import com.kuronami.voxelsway.client.fishing.VoxFishingHookRenderer;
import com.kuronami.voxelsway.client.pendulum.VoxPendulumService;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Client-only NeoForge entrypoint for Voxel Sway (MC 26.3).
 */
@Mod(value = VoxelSwayConstants.MOD_ID, dist = Dist.CLIENT)
public final class VoxelSwayNeoForgeMod {

    private static final Identifier RELOAD_LISTENER_ID =
            VoxelSwayConstants.id("resource_reload");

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
        NeoForge.EVENT_BUS.addListener(VoxelSwayNeoForgeMod::onSubmitCustomGeometry);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        CompatModDetector.resolve(id -> ModList.get().isLoaded(id));
    }

    private static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(BlockEntityTypes.BANNER, VoxBannerRenderer::new);
        event.registerEntityRenderer(EntityTypes.FISHING_BOBBER, VoxFishingHookRenderer::new);
    }

    private static void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        Map<BlockState, BlockStateModel> models = event.getBakingResult().blockStateModels();
        for (BlockState state : Blocks.IRON_CHAIN.getStateDefinition().getPossibleStates()) {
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

    private static void wrapModel(Map<BlockState, BlockStateModel> models, BlockState state) {
        BlockStateModel original = models.get(state);
        if (original != null && !(original instanceof HangingPendulumNeoModel)) {
            models.put(state, new HangingPendulumNeoModel(original));
        }
    }

    private static void onRegisterReloadListeners(AddClientReloadListenersEvent event) {
        event.addListener(RELOAD_LISTENER_ID,
                (ResourceManagerReloadListener) resourceManager -> VoxelSwayClientRuntime.onResourceReload());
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

    private static void onSubmitCustomGeometry(SubmitCustomGeometryEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        VoxPendulumService.render(event.getPoseStack(), event.getSubmitNodeCollector(),
                mc.level, event.getLevelRenderState().cameraRenderState.pos);
    }
}
