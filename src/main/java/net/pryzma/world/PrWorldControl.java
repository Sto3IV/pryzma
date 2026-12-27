package net.pryzma.world;

import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.pryzma.PryzmaConfig;

/**
 * Singleplayer-only Weather and Time overrides.
 *
 * <p>Strictly restricted to an unpublished local {@link IntegratedServer} where either commands
 * ("Allow Commands") are enabled or the singleplayer owner is in Creative mode. Never sends
 * network commands or affects multiplayer / LAN sessions, even if the player holds operator rights.
 */
public final class PrWorldControl {
    private PrWorldControl() {
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        if (!(event.getServer() instanceof IntegratedServer server) || !canControlSingleplayerWorld(server)) {
            return;
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (PryzmaConfig.prTime != 0) {
                holdTime(level);
            }
            if (!PryzmaConfig.prWeather && (level.getRainLevel(1.0F) > 0.0F || level.isThundering())) {
                var weather = level.getWeatherData();
                weather.setClearWeatherTime(6000);
                weather.setRainTime(0);
                weather.setThunderTime(0);
                weather.setRaining(false);
                weather.setThundering(false);
                weather.setDirty();
            }
        }
    }

    // Gated on WorldData.isAllowCommands() as well as Creative so flipping Allow Commands on later inside a
    // Survival world wakes Time & Weather up on the very next tick — while remote servers and published LAN
    // sessions stay completely untouched even if an admin forgot Weather: OFF enabled in their client config.
    static boolean canControlSingleplayerWorld(IntegratedServer server) {
        if (server.isPublished()) {
            return false;
        }
        return canControlWorldState(
                false,
                server.getWorldData().isAllowCommands(),
                server.getDefaultGameType(),
                server.getPersonalGameMode(),
                hasOwnerCreativeOrGamemaster(server));
    }

    static boolean canControlWorldState(
            boolean publishedLan,
            boolean allowCommands,
            GameType defaultGameType,
            GameType personalGameType,
            boolean ownerHasGamemasterOrCreative) {
        if (publishedLan) {
            return false;
        }
        return allowCommands
                || defaultGameType == GameType.CREATIVE
                || personalGameType == GameType.CREATIVE
                || ownerHasGamemasterOrCreative;
    }

    private static boolean hasOwnerCreativeOrGamemaster(IntegratedServer server) {
        var playerList = server.getPlayerList();
        if (playerList == null) {
            return false;
        }
        for (ServerPlayer player : playerList.getPlayers()) {
            if (server.isSingleplayerOwner(player.nameAndId())
                    && (player.gameMode() == GameType.CREATIVE
                            || player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER))) {
                return true;
            }
        }
        return false;
    }

    static long clampDayOrNightTicks(long totalTicks, int prTimeMode) {
        long timeOfDay = Math.floorMod(totalTicks, 24000L);
        long dayStart = totalTicks - timeOfDay;
        if (prTimeMode == 1) {
            if (timeOfDay <= 1000L) {
                return dayStart + 1001L;
            }
            if (timeOfDay >= 11000L) {
                return dayStart + 24000L + 1001L;
            }
        } else if (prTimeMode == 2) {
            if (timeOfDay <= 14000L) {
                return dayStart + 14001L;
            }
            if (timeOfDay >= 22000L) {
                return dayStart + 24000L + 14001L;
            }
        }
        return totalTicks;
    }

    private static void holdTime(ServerLevel level) {
        long time = level.getDefaultClockTime();
        long target = clampDayOrNightTicks(time, PryzmaConfig.prTime);
        if (target != time) {
            level.dimensionTypeRegistration().value().defaultClock().ifPresent(
                    clock -> level.clockManager().setTotalTicks(clock, target));
        }
    }
}
