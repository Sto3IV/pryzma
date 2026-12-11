package net.pryzma.farlands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.pryzma.PryzmaConfig;

class DistantHorizonsBridgeTest {

    @BeforeEach
    @AfterEach
    void resetState() {
        DistantHorizonsBridge.resetMocks();
        PryzmaConfig.prFarlandsDistance = 0;
        PryzmaConfig.prFogType = 2;
        PryzmaConfig.prFogStart = 0.8F;
        PryzmaConfig.syncFarlandsSettings();
    }

    @Test
    void whenDhNotInstalled_farlandsAndFogFunctionNormally() {
        DistantHorizonsBridge.setMockInstalled(false);
        assertFalse(DistantHorizonsBridge.isInstalled());
        assertFalse(DistantHorizonsBridge.isDhActive());

        PryzmaConfig.prFarlandsDistance = 0;
        assertFalse(PryzmaConfig.isFarlandsActive());

        PryzmaConfig.prFarlandsDistance = 64;
        assertTrue(PryzmaConfig.isFarlandsActive());

        DistantHorizonsBridge.pollAndSyncState();
        assertEquals(64, PryzmaConfig.prFarlandsDistance);
        assertEquals(2, PryzmaConfig.prFogType);
    }

    @Test
    void whenDhActive_pollTurnsOffFarlandsAndFog() {
        DistantHorizonsBridge.setMockInstalled(true);
        DistantHorizonsBridge.setMockDhActive(true);
        PryzmaConfig.prFarlandsDistance = 64;
        PryzmaConfig.prFogType = 2;

        assertFalse(PryzmaConfig.isFarlandsActive(), "Farlands must not be active while DH is active");

        DistantHorizonsBridge.pollAndSyncState();
        assertEquals(0, PryzmaConfig.prFarlandsDistance, "Enabling DH must turn off Farlands distance");
        assertTrue(PryzmaConfig.isFogOff(), "Enabling DH must turn off Pryzma terrain fog");
        assertFalse(FarlandsSettings.enabled);
    }

    @Test
    void enablingFarlandsDisablesDistantHorizonsAndUnlocksFog() {
        DistantHorizonsBridge.setMockInstalled(true);
        DistantHorizonsBridge.setMockDhActive(true);
        PryzmaConfig.prFogType = 2;
        DistantHorizonsBridge.pollAndSyncState();
        assertTrue(DistantHorizonsBridge.isDhActive());
        assertTrue(PryzmaConfig.isFogOff());

        // Simulate user enabling Farlands via slider
        DistantHorizonsBridge.onFarlandsChanged(true);
        PryzmaConfig.prFarlandsDistance = 64;
        PryzmaConfig.syncFarlandsSettings();

        assertFalse(DistantHorizonsBridge.isDhActive(), "Enabling Farlands must disable Distant Horizons");
        assertTrue(PryzmaConfig.isFarlandsActive());
        assertTrue(FarlandsSettings.enabled);

        // Fog can now be turned back on freely
        PryzmaConfig.prFogType = 2;
        DistantHorizonsBridge.pollAndSyncState();
        assertFalse(PryzmaConfig.isFogOff());
        assertEquals(64, PryzmaConfig.prFarlandsDistance);
    }

    @Test
    void reEnablingDhAfterFarlandsTurnsOffFarlandsAndFogAgain() {
        DistantHorizonsBridge.setMockInstalled(true);
        DistantHorizonsBridge.setMockDhActive(false);

        PryzmaConfig.prFarlandsDistance = 128;
        PryzmaConfig.prFogType = 1;
        PryzmaConfig.syncFarlandsSettings();
        assertTrue(PryzmaConfig.isFarlandsActive());

        // Simulate user turning DH back on in DH settings
        DistantHorizonsBridge.setMockDhActive(true);
        DistantHorizonsBridge.pollAndSyncState();

        assertTrue(DistantHorizonsBridge.isDhActive());
        assertFalse(PryzmaConfig.isFarlandsActive());
        assertEquals(0, PryzmaConfig.prFarlandsDistance);
        assertTrue(PryzmaConfig.isFogOff());
    }

    @Test
    void whenDhInstalledButInactive_farlandsCanBeUsed() {
        DistantHorizonsBridge.setMockInstalled(true);
        DistantHorizonsBridge.setMockDhActive(false);

        assertTrue(DistantHorizonsBridge.isInstalled());
        assertFalse(DistantHorizonsBridge.isDhActive());

        PryzmaConfig.prFarlandsDistance = 128;
        assertTrue(PryzmaConfig.isFarlandsActive());
    }
}
