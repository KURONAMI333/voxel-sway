package com.kuronami.voxelsway.neoforge;

import com.kuronami.voxelsway.client.compat.CompatModDetector;
import com.kuronami.voxelsway.VoxelSwayConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.banner.VoxBannerRenderer;
import com.kuronami.voxelsway.client.fishing.VoxFishingHookRenderer;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector.DetectedShape;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.data.ModelData;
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

    private static final Logger LOGGER = LoggerFactory.getLogger(VoxelSwayConstants.MOD_ID);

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
        StaticVoxelShellBuilder.clearPlateCache();
        Map<ModelResourceLocation, BakedModel> models = event.getModels();
        for (BlockState state : DynamicBlockTargets.collectWrappedBlockStates()) {
            wrapModel(models, state, false);
        }
        detectAndWrapModdedBlocks(models);
    }

    private static void detectAndWrapModdedBlocks(Map<ModelResourceLocation, BakedModel> models) {
        RandomSource rand = RandomSource.create(42L);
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
                    try {
                        wrapModel(models, state, true);
                    } catch (Exception | LinkageError ex) {
                        LOGGER.debug("Skipping modded chain state {} during model bake: {}", state, ex.toString());
                    }
                }
                continue;
            }
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                try {
                    if (!ModdedBlockGeometryDetector.isEligibleModdedCandidate(state)) {
                        continue;
                    }
                    ModelResourceLocation loc = BlockModelShaper.stateToModelLocation(state);
                    BakedModel original = models.get(loc);
                    if (original == null || original.isCustomRenderer()
                            || original instanceof HangingPendulumNeoModel
                            || original instanceof net.minecraft.client.resources.model.WeightedBakedModel) {
                        continue;
                    }
                    int culled = 0;
                    for (Direction dir : Direction.values()) {
                        List<BakedQuad> sq = original.getQuads(state, dir, rand, ModelData.EMPTY, null);
                        if (sq != null) {
                            culled += sq.size();
                        }
                    }
                    if (culled != 0) {
                        continue;
                    }
                    List<BakedQuad> general = original.getQuads(state, null, rand, ModelData.EMPTY, null);
                    DetectedShape shape = ModdedBlockGeometryDetector.classifyBakedQuads(0, general);
                    if (shape != DetectedShape.NONE) {
                        DynamicBlockTargets.registerAutoDetected(state, shape);
                        models.put(loc, new HangingPendulumNeoModel(original, state, true));
                    }
                } catch (Exception | LinkageError ex) {
                    LOGGER.debug("Skipping modded block state {} during geometry detection: {}", state, ex.toString());
                }
            }
        }
    }

    private static void wrapModel(Map<ModelResourceLocation, BakedModel> models,
                                  BlockState state, boolean moddedTarget) {
        ModelResourceLocation loc = BlockModelShaper.stateToModelLocation(state);
        BakedModel original = models.get(loc);
        if (original != null && !(original instanceof HangingPendulumNeoModel)) {
            models.put(loc, new HangingPendulumNeoModel(original, state, moddedTarget));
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
        VoxelSwayClientRuntime.renderWorldPass(event.getPoseStack(), mc.renderBuffers().bufferSource(),
                mc.level, event.getCamera().getPosition());
    }
}
