package com.kuronami.voxelsway.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kuronami.cubic.api.lod.LodTier;
import com.kuronami.voxelsway.client.compat.CompatModDetector;
import com.kuronami.voxelsway.client.config.VoxelSwayConfigState;
import com.kuronami.voxelsway.client.config.VoxelSwayQuality;
import com.kuronami.voxelsway.client.plant.StackedShellRenderer.ShellBatch;
import org.junit.jupiter.api.Test;

/**
 * Unit tests verifying Cubic v1.0.0 migration invariants on MC 1.20.1:
 * quality tiers &amp; {@code DistanceBudget} mapping, migrated config state clamping,
 * {@link CompatModDetector}, and per-instance {@link ShellBatch} band buffers.
 */
final class CubicMigration1201Test {

    @Test
    void qualityPresetsMapToExpectedDistanceBudgets() {
        assertFalse(VoxelSwayQuality.OFF.bannerBudget().isEnabled());
        assertEquals(LodTier.CULLED, VoxelSwayQuality.OFF.bannerBudget().classify(1.0, true));

        VoxelSwayQuality std = VoxelSwayQuality.STANDARD;
        assertEquals(64, std.maxBanners());
        assertEquals(64, std.maxPendulums());
        assertEquals(32, std.maxRopes());
        assertEquals(16, std.maxCapes());

        assertEquals(LodTier.FULL, std.pendulumBudget().classify(20.0 * 20.0, true));
        assertEquals(LodTier.REDUCED, std.pendulumBudget().classify(40.0 * 40.0, true));
        assertEquals(LodTier.SLEEP, std.pendulumBudget().classify(100.0 * 100.0, true));
        assertEquals(LodTier.CULLED, std.pendulumBudget().classify(130.0 * 130.0, true));

        assertEquals(LodTier.FULL, std.captainBannerBudget().classify(20.0 * 20.0, false));
        assertEquals(LodTier.REDUCED, std.captainBannerBudget().classify(40.0 * 40.0, false));
        assertEquals(LodTier.CULLED, std.captainBannerBudget().classify(60.0 * 60.0, false));
    }

    @Test
    void configStateClampsFiveMigratedSettingsSafely() {
        VoxelSwayQuality prevQuality = VoxelSwayConfigState.qualityPreset();
        int prevHz = VoxelSwayConfigState.simHz();
        float prevWind = VoxelSwayConfigState.windStrength();
        boolean prevPush = VoxelSwayConfigState.playerPush();
        int prevShade = VoxelSwayConfigState.vanillaShadeMode();

        try {
            VoxelSwayConfigState.setQualityPreset(null);
            assertEquals(VoxelSwayQuality.STANDARD, VoxelSwayConfigState.qualityPreset());
            VoxelSwayConfigState.setQualityPreset(VoxelSwayQuality.HIGH);
            assertEquals(VoxelSwayQuality.HIGH, VoxelSwayConfigState.qualityPreset());

            VoxelSwayConfigState.setSimHz(5);
            assertEquals(12, VoxelSwayConfigState.simHz());
            VoxelSwayConfigState.setSimHz(120);
            assertEquals(60, VoxelSwayConfigState.simHz());

            VoxelSwayConfigState.setWindStrength(-1.0f);
            assertEquals(0.0f, VoxelSwayConfigState.windStrength(), 1e-6f);
            VoxelSwayConfigState.setWindStrength(5.0f);
            assertEquals(2.5f, VoxelSwayConfigState.windStrength(), 1e-6f);
            VoxelSwayConfigState.setWindStrength(Float.NaN);
            assertEquals(1.0f, VoxelSwayConfigState.windStrength(), 1e-6f);

            VoxelSwayConfigState.setPlayerPush(false);
            assertFalse(VoxelSwayConfigState.playerPush());
            VoxelSwayConfigState.setPlayerPush(true);
            assertTrue(VoxelSwayConfigState.playerPush());

            VoxelSwayConfigState.setVanillaShadeMode(-2);
            assertEquals(0, VoxelSwayConfigState.vanillaShadeMode());
            VoxelSwayConfigState.setVanillaShadeMode(9);
            assertEquals(1, VoxelSwayConfigState.vanillaShadeMode());
        } finally {
            VoxelSwayConfigState.setQualityPreset(prevQuality);
            VoxelSwayConfigState.setSimHz(prevHz);
            VoxelSwayConfigState.setWindStrength(prevWind);
            VoxelSwayConfigState.setPlayerPush(prevPush);
            VoxelSwayConfigState.setVanillaShadeMode(prevShade);
        }
    }

    @Test
    void shellBatchHoldsIsolatedBandBuffers() {
        ShellBatch a = new ShellBatch();
        ShellBatch b = new ShellBatch();
        assertNotSame(a.bandQx, b.bandQx);
        assertNotSame(a.bandQz, b.bandQz);
        a.bandQx[0] = 7;
        assertEquals(0, b.bandQx[0]);
    }

    @Test
    void compatDetectorDefaultsSafeBeforeResolve() {
        assertFalse(CompatModDetector.isModLoaded(null));
        assertFalse(CompatModDetector.isModLoaded(""));
    }
}
