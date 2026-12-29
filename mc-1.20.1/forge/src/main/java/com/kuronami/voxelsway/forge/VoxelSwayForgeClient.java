package com.kuronami.voxelsway.forge;

import com.kuronami.revox.impl.client.CompatModDetector;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Client-only initialization isolated from {@link VoxelSwayForgeMod} for dedicated server safety.
 */
public final class VoxelSwayForgeClient {

    private VoxelSwayForgeClient() {
    }

    static void init() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, VoxelSwayForgeConfig.SPEC);

        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        modEventBus.addListener(VoxelSwayForgeClient::onClientSetup);
        modEventBus.addListener(VoxelSwayForgeClient::onRegisterRenderers);
        modEventBus.addListener(VoxelSwayForgeClient::onModifyBakingResult);
        modEventBus.addListener(VoxelSwayForgeClient::onRegisterReloadListeners);
        modEventBus.addListener(VoxelSwayForgeClient::onConfigLoading);
        modEventBus.addListener(VoxelSwayForgeClient::onConfigReloading);

        IEventBus forgeBus = MinecraftForge.EVENT_BUS;
        forgeBus.addListener(VoxelSwayForgeClient::onClientTick);
        forgeBus.addListener(VoxelSwayForgeClient::onRenderLevelStage);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        CompatModDetector.resolve(id -> ModList.get().isLoaded(id));
    }

    private static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(BlockEntityType.BANNER, VoxBannerRenderer::new);
        event.registerEntityRenderer(EntityType.FISHING_BOBBER, VoxFishingHookRenderer::new);
    }

    private static void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        Map<ResourceLocation, BakedModel> models = event.getModels();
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

    private static void wrapModel(Map<ResourceLocation, BakedModel> models, BlockState state) {
        ModelResourceLocation loc = BlockModelShaper.stateToModelLocation(state);
        BakedModel original = models.get(loc);
        if (original != null && !(original instanceof HangingPendulumForgeModel)) {
            models.put(loc, new HangingPendulumForgeModel(original));
        }
    }

    private static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resourceManager ->
                VoxelSwayClientRuntime.onResourceReload());
    }

    private static void onConfigLoading(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == VoxelSwayForgeConfig.SPEC) {
            VoxelSwayForgeConfig.syncToState();
        }
    }

    private static void onConfigReloading(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == VoxelSwayForgeConfig.SPEC) {
            VoxelSwayForgeConfig.syncToState();
        }
    }

    private static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            VoxelSwayClientRuntime.onClientTick(Minecraft.getInstance());
        }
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
