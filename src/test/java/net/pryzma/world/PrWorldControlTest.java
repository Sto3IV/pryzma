package net.pryzma.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.GameType;

class PrWorldControlTest {
    @Test
    void survivalWorldWithoutCheatsBlocksTimeAndWeatherOverrides() {
        assertFalse(PrWorldControl.canControlWorldState(
                false, false, GameType.SURVIVAL, GameType.SURVIVAL, false));
        assertFalse(PrWorldControl.canControlWorldState(
                false, false, GameType.ADVENTURE, GameType.ADVENTURE, false));
    }

    @Test
    void survivalWorldWithCheatsEnabledLaterAllowsOverrides() {
        assertTrue(PrWorldControl.canControlWorldState(
                false, true, GameType.SURVIVAL, GameType.SURVIVAL, false),
                "Enabling Allow Commands on a Survival world unlocks singleplayer Time and Weather");
        assertTrue(PrWorldControl.canControlWorldState(
                false, false, GameType.SURVIVAL, GameType.CREATIVE, false),
                "Switching personal game mode to Creative unlocks singleplayer Time and Weather");
        assertTrue(PrWorldControl.canControlWorldState(
                false, false, GameType.SURVIVAL, GameType.SURVIVAL, true),
                "Owner with gamemaster permissions unlocks singleplayer Time and Weather");
    }

    @Test
    void creativeWorldAllowsOverridesUnlessPublishedToMultiplayer() {
        assertTrue(PrWorldControl.canControlWorldState(
                false, false, GameType.CREATIVE, GameType.CREATIVE, false));
        assertFalse(PrWorldControl.canControlWorldState(
                true, true, GameType.CREATIVE, GameType.CREATIVE, true),
                "Published LAN / multiplayer sessions are strictly excluded even with cheats and Creative");
    }

    @Test
    void dayAndNightClampingAdvancesCleanlyInOneStep() {
        // Day Only (1): keeps (1000, 11000)
        assertEquals(1001L, PrWorldControl.clampDayOrNightTicks(0L, 1));
        assertEquals(6000L, PrWorldControl.clampDayOrNightTicks(6000L, 1));
        assertEquals(25001L, PrWorldControl.clampDayOrNightTicks(18000L, 1));

        // Night Only (2): keeps (14000, 22000)
        assertEquals(14001L, PrWorldControl.clampDayOrNightTicks(6000L, 2));
        assertEquals(18000L, PrWorldControl.clampDayOrNightTicks(18000L, 2));
        assertEquals(38001L, PrWorldControl.clampDayOrNightTicks(23000L, 2));
    }
}
