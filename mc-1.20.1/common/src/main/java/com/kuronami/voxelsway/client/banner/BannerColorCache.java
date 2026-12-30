package com.kuronami.voxelsway.client.banner;

import com.kuronami.cubic.api.voxel.VoxelColor;
import com.kuronami.cubic.api.voxel.VoxelTexture;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.datafixers.util.Pair;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatterns;

/**
 * Loads and composites banner textures directly from {@link ResourceManager}, caching 14x27
 * salience-preserving, 14x27 nearest-neighbor and 20x40 full-res ARGB pattern arrays.
 */
public final class BannerColorCache {
    public static final int FULL_W = 20;
    public static final int FULL_H = 40;
    public static final int VOXEL_W = 14;
    public static final int VOXEL_H = 27;

    private static final int MAX_ENTRIES = 256;
    private static final int MAX_LAYERS = 16;

    private static final ResourceLocation BASE_CLOTH_TEX =
            new ResourceLocation("textures/entity/banner_base.png");
    private static final ResourceLocation BASE_PATTERN_TEX =
            new ResourceLocation("textures/entity/banner/base.png");

    private static final Map<CacheKey, Entry> CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, Entry> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private BannerColorCache() {
    }

    public static final class Entry {
        public final int[] salience14x27;
        public final int[] nearest14x27;
        public final int[] full20x40;
        public final VoxelTexture salienceTexture14x27;
        public final VoxelTexture nearestTexture14x27;
        public final VoxelTexture fullTexture20x40;

        Entry(int[] salience14x27, int[] nearest14x27, int[] full20x40) {
            this.salience14x27 = salience14x27;
            this.nearest14x27 = nearest14x27;
            this.full20x40 = full20x40;
            this.salienceTexture14x27 = VoxelTexture.of(VOXEL_W, VOXEL_H, salience14x27);
            this.nearestTexture14x27 = VoxelTexture.of(VOXEL_W, VOXEL_H, nearest14x27);
            this.fullTexture20x40 = VoxelTexture.of(FULL_W, FULL_H, full20x40);
        }

        public VoxelTexture textureForMode(int bannerMode) {
            return switch (bannerMode) {
                case 1 -> nearestTexture14x27;
                case 2 -> fullTexture20x40;
                default -> salienceTexture14x27;
            };
        }

        public int[] forMode(int bannerMode) {
            return switch (bannerMode) {
                case 1 -> nearest14x27;
                case 2 -> full20x40;
                default -> salience14x27;
            };
        }

        public int widthForMode(int bannerMode) {
            return bannerMode == 2 ? FULL_W : VOXEL_W;
        }

        public int heightForMode(int bannerMode) {
            return bannerMode == 2 ? FULL_H : VOXEL_H;
        }
    }

    private record LayerKey(ResourceLocation assetId, int colorId) {
    }

    private record CacheKey(int baseColorId, List<LayerKey> layers) {
    }

    public static synchronized void clear() {
        CACHE.clear();
    }

    public static synchronized Entry getOrBuild(DyeColor baseColor,
                                                List<Pair<Holder<BannerPattern>, DyeColor>> patterns) {
        List<Pair<Holder<BannerPattern>, DyeColor>> rawLayers =
                patterns != null ? patterns : List.of();
        List<LayerKey> layerKeys = new ArrayList<>(Math.min(MAX_LAYERS, rawLayers.size()));
        for (int i = 0; i < rawLayers.size() && layerKeys.size() < MAX_LAYERS; i++) {
            Pair<Holder<BannerPattern>, DyeColor> pair = rawLayers.get(i);
            if (pair == null || pair.getFirst() == null || pair.getSecond() == null) {
                continue;
            }
            Optional<ResourceKey<BannerPattern>> keyOpt = pair.getFirst().unwrapKey();
            if (keyOpt.isEmpty()) {
                continue;
            }
            ResourceKey<BannerPattern> key = keyOpt.get();
            if (i == 0 && BannerPatterns.BASE.equals(key) && pair.getSecond() == baseColor) {
                continue;
            }
            layerKeys.add(new LayerKey(key.location(), pair.getSecond().getId()));
        }
        CacheKey key = new CacheKey(baseColor.getId(), List.copyOf(layerKeys));
        Entry cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Entry built = buildEntry(baseColor, layerKeys);
        CACHE.put(key, built);
        return built;
    }

    private static Entry buildEntry(DyeColor baseColor, List<LayerKey> layerKeys) {
        ResourceManager rm = Minecraft.getInstance().getResourceManager();
        int[] composited = new int[FULL_W * FULL_H];

        int[] baseCloth = loadBannerFront20x40(rm, BASE_CLOTH_TEX);
        if (baseCloth != null) {
            System.arraycopy(baseCloth, 0, composited, 0, composited.length);
        } else {
            Arrays.fill(composited, 0xFFFFFFFF);
        }

        int baseRgb = dyeColorToRgb(baseColor);
        int[] basePattern = loadBannerFront20x40(rm, BASE_PATTERN_TEX);
        if (basePattern != null) {
            for (int i = 0; i < composited.length; i++) {
                composited[i] = VoxelColor.alphaBlendSrcOver(composited[i], basePattern[i], baseRgb);
            }
        } else {
            int solidBase = 0xFF000000 | (baseRgb & 0x00FFFFFF);
            Arrays.fill(composited, solidBase);
        }

        for (LayerKey layer : layerKeys) {
            ResourceLocation assetId = layer.assetId();
            ResourceLocation texLoc = new ResourceLocation(
                    assetId.getNamespace(), "textures/entity/banner/" + assetId.getPath() + ".png");
            int[] layerPixels = loadBannerFront20x40(rm, texLoc);
            if (layerPixels == null) {
                continue;
            }
            int tintRgb = dyeColorToRgb(DyeColor.byId(layer.colorId()));
            for (int p = 0; p < composited.length; p++) {
                composited[p] = VoxelColor.alphaBlendSrcOver(composited[p], layerPixels[p], tintRgb);
            }
        }

        for (int p = 0; p < composited.length; p++) {
            composited[p] |= 0xFF000000;
        }

        int[] salience = new int[VOXEL_W * VOXEL_H];
        int[] nearest = new int[VOXEL_W * VOXEL_H];
        VoxelColor.sampleSaliencePreserving(composited, FULL_W, FULL_H, baseRgb, VOXEL_W, VOXEL_H, salience);
        VoxelColor.sampleNearest(composited, FULL_W, FULL_H, VOXEL_W, VOXEL_H, nearest);
        return new Entry(salience, nearest, composited);
    }

    private static int dyeColorToRgb(DyeColor color) {
        float[] c = color.getTextureDiffuseColors();
        int r = Math.max(0, Math.min(255, Math.round(c[0] * 255.0f)));
        int g = Math.max(0, Math.min(255, Math.round(c[1] * 255.0f)));
        int b = Math.max(0, Math.min(255, Math.round(c[2] * 255.0f)));
        return (r << 16) | (g << 8) | b;
    }

    /**
     * Reads u in [1, 21), v in [1, 41) (64x64 reference space, scaled for HD packs) as ARGB.
     */
    private static int[] loadBannerFront20x40(ResourceManager rm, ResourceLocation loc) {
        Optional<Resource> opt = rm.getResource(loc);
        if (opt.isEmpty()) {
            return null;
        }
        try (InputStream in = opt.get().open(); NativeImage img = NativeImage.read(in)) {
            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0) {
                return null;
            }
            double scaleX = w / 64.0;
            double scaleY = h / 64.0;
            int[] out = new int[FULL_W * FULL_H];
            for (int vy = 0; vy < FULL_H; vy++) {
                int sy = (int) ((1.0 + vy + 0.5) * scaleY);
                if (sy < 0) sy = 0;
                else if (sy >= h) sy = h - 1;
                int row = vy * FULL_W;
                for (int vx = 0; vx < FULL_W; vx++) {
                    int sx = (int) ((1.0 + vx + 0.5) * scaleX);
                    if (sx < 0) sx = 0;
                    else if (sx >= w) sx = w - 1;
                    // NativeImage#getPixelRGBA returns little-endian ABGR on 1.20.1.
                    int abgr = img.getPixelRGBA(sx, sy);
                    int r = abgr & 0xFF;
                    int g = (abgr >>> 8) & 0xFF;
                    int b = (abgr >>> 16) & 0xFF;
                    int a = (abgr >>> 24) & 0xFF;
                    out[row + vx] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }
}
