package com.kuronami.voxelsway.client.config;

import com.kuronami.cubic.api.lod.DistanceBudget;

/**
 * Quality tiers for Voxel Sway simulation budgets and LOD distances (in blocks).
 */
public enum VoxelSwayQuality {
    OFF(0, 0, 0, 0, 0.0, 0.0, 0.0, 0.0),
    LOW(24, 24, 16, 8, 16.0, 32.0, 48.0, 48.0),
    STANDARD(64, 64, 32, 16, 24.0, 48.0, 80.0, 128.0),
    HIGH(128, 128, 64, 32, 36.0, 64.0, 112.0, 160.0);

    private final int maxBanners;
    private final int maxPendulums;
    private final int maxRopes;
    private final int maxCapes;
    private final double highDetailDist;
    private final double lowDetailDist;
    private final double cullDist;
    private final double staticHoldDist;
    private final DistanceBudget bannerBudget;
    private final DistanceBudget pendulumBudget;
    private final DistanceBudget captainBannerBudget;

    VoxelSwayQuality(int maxBanners, int maxPendulums, int maxRopes, int maxCapes,
                     double highDetailDist, double lowDetailDist, double cullDist, double staticHoldDist) {
        this.maxBanners = maxBanners;
        this.maxPendulums = maxPendulums;
        this.maxRopes = maxRopes;
        this.maxCapes = maxCapes;
        this.highDetailDist = highDetailDist;
        this.lowDetailDist = lowDetailDist;
        this.cullDist = cullDist;
        this.staticHoldDist = staticHoldDist;
        if (maxBanners <= 0) {
            this.bannerBudget = DistanceBudget.disabled();
            this.pendulumBudget = DistanceBudget.disabled();
            this.captainBannerBudget = DistanceBudget.disabled();
        } else {
            this.bannerBudget = DistanceBudget.of(
                    maxBanners, highDetailDist, lowDetailDist, staticHoldDist, staticHoldDist);
            this.pendulumBudget = DistanceBudget.of(
                    maxPendulums, highDetailDist, lowDetailDist, staticHoldDist, staticHoldDist);
            this.captainBannerBudget = DistanceBudget.of(
                    Integer.MAX_VALUE, highDetailDist, lowDetailDist, cullDist, cullDist);
        }
    }

    public int maxBanners() {
        return maxBanners;
    }

    public int maxPendulums() {
        return maxPendulums;
    }

    public int maxRopes() {
        return maxRopes;
    }

    public int maxCapes() {
        return maxCapes;
    }

    public double highDetailDist() {
        return highDetailDist;
    }

    public double lowDetailDist() {
        return lowDetailDist;
    }

    public double cullDist() {
        return cullDist;
    }

    public double staticHoldDist() {
        return staticHoldDist;
    }

    public DistanceBudget bannerBudget() {
        return bannerBudget;
    }

    public DistanceBudget pendulumBudget() {
        return pendulumBudget;
    }

    public DistanceBudget captainBannerBudget() {
        return captainBannerBudget;
    }
}
