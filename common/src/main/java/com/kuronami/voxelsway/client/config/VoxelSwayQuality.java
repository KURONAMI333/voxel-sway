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
    private final DistanceBudget ropeBudget;
    private final DistanceBudget capeBudget;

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
        this.bannerBudget = buildBudget(maxBanners, highDetailDist, lowDetailDist, staticHoldDist);
        this.pendulumBudget = buildBudget(maxPendulums, highDetailDist, lowDetailDist, staticHoldDist);
        this.ropeBudget = buildBudget(maxRopes, highDetailDist, lowDetailDist, staticHoldDist);
        this.capeBudget = buildBudget(maxCapes, highDetailDist, lowDetailDist, staticHoldDist);
    }

    private static DistanceBudget buildBudget(int maxInstances, double fullDist, double reducedDist, double holdDist) {
        if (maxInstances <= 0 || holdDist <= 0.0) {
            return DistanceBudget.disabled();
        }
        return DistanceBudget.of(maxInstances, fullDist, reducedDist, holdDist, holdDist);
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

    public DistanceBudget ropeBudget() {
        return ropeBudget;
    }

    public DistanceBudget capeBudget() {
        return capeBudget;
    }

    public DistanceBudget toDistanceBudget(int maxInstances) {
        return buildBudget(maxInstances, highDetailDist, lowDetailDist, staticHoldDist);
    }
}
