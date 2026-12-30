package com.kuronami.voxelsway.neoforge;

import com.kuronami.voxelsway.VoxelSwayConstants;
import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.compat.CompatModDetector;
import com.kuronami.voxelsway.client.banner.VoxBannerRenderer;
import com.kuronami.voxelsway.client.fishing.VoxFishingHookRenderer;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector;
import com.kuronami.voxelsway.client.model.ModdedBlockGeometryDetector.DetectedShape;
import com.kuronami.voxelsway.client.model.StaticVoxelShellBuilder;
import com.kuronami.voxelsway.client.plant.DynamicBlockTargets;
import com.kuronami.voxelsway.client.plant.StackedShellRenderer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChainBlock;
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
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-only NeoForge entrypoint for Voxel Sway (MC 26.3).
 */
@Mod(value = VoxelSwayConstants.MOD_ID, dist = Dist.CLIENT)
public final class VoxelSwayNeoForgeMod {

    private static final Identifier RELOAD_LISTENER_ID =
            VoxelSwayConstants.id("resource_reload");
    private static final Logger LOGGER = LoggerFactory.getLogger(VoxelSwayConstants.MOD_ID);

    public VoxelSwayNeoForgeMod(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.CLIENT, VoxelSwayNeoForgeConfig.SPEC);
        modContainer.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);

        modEventBus.addListener(VoxelSwayNeoForgeMod::onClientSetup);
        modEventBus.addListener(VoxelSwayNeoForgeMod::onRegisterRenderPipelines);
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
        StackedShellRenderer.registerRenderType(
                RenderType.create("voxel_sway_shell_cutout", StackedShellRenderer.shellRenderSetup()));
        StackedShellRenderer.registerIrisPipelineIfPresent();
    }

    private static void onRegisterRenderPipelines(RegisterRenderPipelinesEvent event) {
        event.registerPipeline(StackedShellRenderer.shellPipeline());
    }

    private static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(BlockEntityTypes.BANNER, VoxBannerRenderer::new);
        event.registerEntityRenderer(EntityTypes.FISHING_BOBBER, VoxFishingHookRenderer::new);
    }

    private static void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        StaticVoxelShellBuilder.clearPlateCache();
        Map<BlockState, BlockStateModel> models = event.getBakingResult().blockStateModels();
        for (BlockState state : DynamicBlockTargets.collectWrappedBlockStates()) {
            wrapModel(models, state, false);
        }
        detectAndWrapModdedBlocks(models);
    }

    private static void detectAndWrapModdedBlocks(Map<BlockState, BlockStateModel> models) {
        RandomSource rand = RandomSource.create(42L);
        List<BlockStateModelPart> partsScratch = new ArrayList<>(4);
        List<BakedQuad> generalScratch = new ArrayList<>(8);

        for (Block block : BuiltInRegistries.BLOCK) {
            if (DynamicBlockTargets.isVanillaTargetBlock(block)) {
                continue;
            }
            Identifier id = BuiltInRegistries.BLOCK.getKey(block);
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
                    BlockStateModel original = models.get(state);
                    if (original == null || original instanceof HangingPendulumNeoModel
                            || original instanceof WeightedVariants) {
                        continue;
                    }
                    partsScratch.clear();
                    original.collectParts(rand, partsScratch);
                    if (partsScratch.isEmpty()) {
                        continue;
                    }
                    int culled = 0;
                    generalScratch.clear();
                    for (int i = 0; i < partsScratch.size(); i++) {
                        BlockStateModelPart part = partsScratch.get(i);
                        for (Direction dir : Direction.values()) {
                            List<BakedQuad> sq = part.getQuads(dir);
                            if (sq != null) {
                                culled += sq.size();
                            }
                        }
                        List<BakedQuad> gq = part.getQuads(null);
                        if (gq != null && !gq.isEmpty()) {
                            generalScratch.addAll(gq);
                        }
                    }
                    if (culled != 0) {
                        continue;
                    }
                    DetectedShape shape = ModdedBlockGeometryDetector.classifyBakedQuads(0, generalScratch);
                    if (shape != DetectedShape.NONE) {
                        DynamicBlockTargets.registerAutoDetected(state, shape);
                        models.put(state, new HangingPendulumNeoModel(original, state, true));
                    }
                } catch (Exception | LinkageError ex) {
                    LOGGER.debug("Skipping modded block state {} during geometry detection: {}", state, ex.toString());
                }
            }
        }
    }

    private static void wrapModel(Map<BlockState, BlockStateModel> models,
                                  BlockState state, boolean moddedTarget) {
        BlockStateModel original = models.get(state);
        if (original != null && !(original instanceof HangingPendulumNeoModel)
                && !(original instanceof WeightedVariants)) {
            models.put(state, new HangingPendulumNeoModel(original, state, moddedTarget));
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
        VoxelSwayClientRuntime.renderWorldPass(event.getPoseStack(), event.getSubmitNodeCollector(),
                mc.level, event.getLevelRenderState().cameraRenderState.pos);
    }
}
