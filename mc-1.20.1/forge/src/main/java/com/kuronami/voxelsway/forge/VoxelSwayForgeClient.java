package com.kuronami.voxelsway.forge;

import com.kuronami.voxelsway.client.VoxelSwayClientRuntime;
import com.kuronami.voxelsway.client.compat.CompatModDetector;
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
import net.minecraft.client.resources.model.WeightedBakedModel;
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
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.model.data.ModelData;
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
        StaticVoxelShellBuilder.clearPlateCache();
        Map<ResourceLocation, BakedModel> models = event.getModels();
        for (BlockState state : DynamicBlockTargets.collectWrappedBlockStates()) {
            wrapModel(models, state, false);
        }
        detectAndWrapModdedBlocks(models);
    }

    private static void detectAndWrapModdedBlocks(Map<ResourceLocation, BakedModel> models) {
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
                    wrapModel(models, state, true);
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
                            || original instanceof WeightedBakedModel
                            || original instanceof HangingPendulumForgeModel) {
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
                        models.put(loc, new HangingPendulumForgeModel(original, state, true));
                    }
                } catch (Exception | LinkageError ex) {
                    // Third-party models may throw during bake-time quad inspection; skip them.
                }
            }
        }
    }

    private static void wrapModel(Map<ResourceLocation, BakedModel> models,
                                  BlockState state, boolean moddedTarget) {
        ModelResourceLocation loc = BlockModelShaper.stateToModelLocation(state);
        BakedModel original = models.get(loc);
        if (original != null && !(original instanceof HangingPendulumForgeModel)) {
            models.put(loc, new HangingPendulumForgeModel(original, state, moddedTarget));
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
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            VoxelSwayClientRuntime.captureCameraPose(event.getPoseStack());
            return;
        }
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
