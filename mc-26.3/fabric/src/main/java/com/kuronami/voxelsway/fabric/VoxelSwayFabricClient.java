package com.kuronami.voxelsway.fabric;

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
import fuzs.forgeconfigapiport.fabric.api.v5.ConfigRegistry;
import fuzs.forgeconfigapiport.fabric.api.v5.ModConfigEvents;
import fuzs.forgeconfigapiport.fabric.api.v5.client.ConfigScreenFactoryRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChainBlock;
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
        StackedShellRenderer.registerRenderType(
                RenderType.create("voxel_sway_shell_cutout", StackedShellRenderer.shellRenderSetup()));
        StackedShellRenderer.registerIrisPipelineIfPresent();

        BlockEntityRendererRegistry.register(BlockEntityTypes.BANNER, VoxBannerRenderer::new);
        EntityRendererRegistry.register(EntityTypes.FISHING_BOBBER, VoxFishingHookRenderer::new);

        ModelLoadingPlugin.register(ctx -> {
            StaticVoxelShellBuilder.clearPlateCache();
            Set<BlockState> vanillaTargets = new HashSet<>(DynamicBlockTargets.collectWrappedBlockStates());
            Set<BlockState> moddedCandidates = collectModdedCandidateSet();
            ctx.modifyBlockModelAfterBake().register((model, c) -> {
                try {
                    BlockState state = c.state();
                    if (model == null || state == null || model instanceof HangingPendulumFabricModel
                            || model instanceof WeightedVariants) {
                        return model;
                    }
                    if (vanillaTargets.contains(state)) {
                        return new HangingPendulumFabricModel(model, state, false);
                    }
                    if (!moddedCandidates.contains(state)) {
                        return model;
                    }
                    if (state.getBlock() instanceof ChainBlock) {
                        return new HangingPendulumFabricModel(model, state, true);
                    }
                    List<BlockStateModelPart> parts = new ArrayList<>(4);
                    model.collectParts(RandomSource.create(42L), parts);
                    if (parts.isEmpty()) {
                        return model;
                    }
                    int culled = 0;
                    List<BakedQuad> general = new ArrayList<>(8);
                    for (int i = 0; i < parts.size(); i++) {
                        BlockStateModelPart part = parts.get(i);
                        for (Direction dir : Direction.values()) {
                            List<BakedQuad> sq = part.getQuads(dir);
                            if (sq != null) {
                                culled += sq.size();
                            }
                        }
                        List<BakedQuad> gq = part.getQuads(null);
                        if (gq != null && !gq.isEmpty()) {
                            general.addAll(gq);
                        }
                    }
                    if (culled != 0) {
                        return model;
                    }
                    DetectedShape shape = ModdedBlockGeometryDetector.classifyBakedQuads(0, general);
                    if (shape != DetectedShape.NONE) {
                        DynamicBlockTargets.registerAutoDetected(state, shape);
                        return new HangingPendulumFabricModel(model, state, true);
                    }
                    return model;
                } catch (Exception | LinkageError ignored) {
                    return model;
                }
            });
        });

        ClientTickEvents.END_CLIENT_TICK.register(VoxelSwayClientRuntime::onClientTick);
        LevelRenderEvents.COLLECT_SUBMITS.register(ctx -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                VoxelSwayClientRuntime.renderWorldPass(ctx.poseStack(), ctx.submitNodeCollector(),
                        mc.level, ctx.levelState().cameraRenderState.pos);
            }
        });

        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                RELOAD_LISTENER_ID,
                (ResourceManagerReloadListener) resourceManager -> VoxelSwayClientRuntime.onResourceReload());
    }

    private static Set<BlockState> collectModdedCandidateSet() {
        Set<BlockState> candidates = new HashSet<>(256);
        for (Block block : BuiltInRegistries.BLOCK) {
            if (DynamicBlockTargets.isVanillaTargetBlock(block)) {
                continue;
            }
            Identifier id = BuiltInRegistries.BLOCK.getKey(block);
            if (id == null || "minecraft".equals(id.getNamespace())) {
                continue;
            }
            if (block instanceof ChainBlock) {
                try {
                    candidates.addAll(block.getStateDefinition().getPossibleStates());
                } catch (Exception | LinkageError ignored) {
                }
                continue;
            }
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                try {
                    if (ModdedBlockGeometryDetector.isEligibleModdedCandidate(state)) {
                        candidates.add(state);
                    }
                } catch (Exception | LinkageError ignored) {
                }
            }
        }
        return candidates;
    }
}
