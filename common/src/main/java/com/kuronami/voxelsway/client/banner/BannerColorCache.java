package com.kuronami.voxelsway.client.banner;

import com.kuronami.cubic.api.voxel.VoxelColor;
import com.kuronami.cubic.api.voxel.VoxelTexture;
import com.kuronami.cubic.client.v1.TextureSampler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BannerPatternLayers;

/**
 * Loads and composites banner textures via {@link TextureSampler}, caching 14x27
 * salience-preserving, 14x27 nearest-neighbor and 20x40 full-res ARGB pattern arrays
 * and immutable {@link VoxelTexture} instances.
 */
public final class BannerColorCache {
    public static final int FULL_W = 20;
    public static final int FULL_H = 40;
    public static final int VOXEL_W = 14;
    public static final int VOXEL_H = 27;

    private static final int MAX_ENTRIES = 256;
    private static final int MAX_LAYERS = 16;

    private static final ResourceLocation BASE_CLOTH_TEX =
            ResourceLocation.withDefaultNamespace("textures/entity/banner_base.png");
    private static final ResourceLocation BASE_PATTERN_TEX =
            ResourceLocation.withDefaultNamespace("textures/entity/banner/base.png");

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
        public final VoxelTexture salienceTex;
        public final VoxelTexture nearestTex;
        public final VoxelTexture fullTex;

        Entry(int[] salience14x27, int[] nearest14x27, int[] full20x40) {
            this.salience14x27 = salience14x27;
            this.nearest14x27 = nearest14x27;
            this.full20x40 = full20x40;
            this.salienceTex = VoxelTexture.of(VOXEL_W, VOXEL_H, salience14x27);
            this.nearestTex = VoxelTexture.of(VOXEL_W, VOXEL_H, nearest14x27);
            this.fullTex = VoxelTexture.of(FULL_W, FULL_H, full20x40);
        }

        public int[] forMode(int bannerMode) {
            return switch (bannerMode) {
                case 1 -> nearest14x27;
                case 2 -> full20x40;
                default -> salience14x27;
            };
        }

        public VoxelTexture textureForMode(int bannerMode) {
            return switch (bannerMode) {
                case 1 -> nearestTex;
                case 2 -> fullTex;
                default -> salienceTex;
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

    public static synchronized Entry getOrBuild(DyeColor baseColor, BannerPatternLayers patterns) {
        List<BannerPatternLayers.Layer> rawLayers =
                patterns != null ? patterns.layers() : List.of();
        int layerCount = Math.min(MAX_LAYERS, rawLayers.size());
        List<LayerKey> layerKeys = new ArrayList<>(layerCount);
        for (int i = 0; i < layerCount; i++) {
            BannerPatternLayers.Layer layer = rawLayers.get(i);
            ResourceLocation assetId = layer.pattern().value().assetId();
            layerKeys.add(new LayerKey(assetId, layer.color().getId()));
        }
        CacheKey key = new CacheKey(baseColor.getId(), List.copyOf(layerKeys));
        Entry cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Entry built = buildEntry(baseColor, rawLayers, layerCount);
        CACHE.put(key, built);
        return built;
    }

    private static Entry buildEntry(DyeColor baseColor, List<BannerPatternLayers.Layer> rawLayers, int layerCount) {
        int[] composited = new int[FULL_W * FULL_H];

        int[] baseCloth = loadBannerFront20x40(BASE_CLOTH_TEX);
        if (baseCloth != null) {
            System.arraycopy(baseCloth, 0, composited, 0, composited.length);
        } else {
            Arrays.fill(composited, 0xFFFFFFFF);
        }

        int baseRgb = baseColor.getTextureDiffuseColor();
        int[] basePattern = loadBannerFront20x40(BASE_PATTERN_TEX);
        if (basePattern != null) {
            for (int i = 0; i < composited.length; i++) {
                composited[i] = VoxelColor.alphaBlendSrcOver(composited[i], basePattern[i], baseRgb);
            }
        } else {
            int solidBase = 0xFF000000 | (baseRgb & 0x00FFFFFF);
            Arrays.fill(composited, solidBase);
        }

        for (int i = 0; i < layerCount; i++) {
            BannerPatternLayers.Layer layer = rawLayers.get(i);
            ResourceLocation assetId = layer.pattern().value().assetId();
            ResourceLocation texLoc = ResourceLocation.fromNamespaceAndPath(
                    assetId.getNamespace(), "textures/entity/banner/" + assetId.getPath() + ".png");
            int[] layerPixels = loadBannerFront20x40(texLoc);
            if (layerPixels == null) {
                continue;
            }
            int tintRgb = layer.color().getTextureDiffuseColor();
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

    /**
     * Reads u in [1, 21), v in [1, 41) (64x64 reference space, scaled for HD packs) as ARGB.
     */
    private static int[] loadBannerFront20x40(ResourceLocation loc) {
        VoxelTexture tex = TextureSampler.read(loc);
        if (tex == null || tex.width() <= 0 || tex.height() <= 0) {
            return null;
        }
        int w = tex.width();
        int h = tex.height();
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
                out[row + vx] = tex.argb(sx, sy);
            }
        }
        return out;
    }
}
