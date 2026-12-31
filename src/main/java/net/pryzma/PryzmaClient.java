package net.pryzma;

import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.gui.screens.options.FontOptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.gui.screens.options.controls.ControlsScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.RegisterEvent;
import net.pryzma.core.PrReloadListener;
import net.pryzma.core.expr.PrExprEnv;
import net.pryzma.entity.PrEntityInfos;
import net.pryzma.entity.model.PrCemContext;
import net.pryzma.ctm.PrCtmSpriteSource;
import net.pryzma.ctm.PryzmaCtm;
import net.pryzma.gui.PrFontScreen;
import net.pryzma.gui.PrKeyMappings;
import net.pryzma.gui.PrOptions;
import net.pryzma.gui.PrVideoSettingsScreen;
import net.pryzma.gui.PrZoom;
import net.pryzma.sky.PrSkyBlend;
import net.pryzma.item.PrCitGlint;
import net.pryzma.item.PrCitModels;
import net.pryzma.item.PrCitSpriteSource;
import net.pryzma.farlands.neoforge.FarlandsEvents;
import net.pryzma.mixin.OptionsSubScreenAccessor;
import net.pryzma.perf.PrDebugTracker;
import net.pryzma.perf.PrServerPriority;
import net.pryzma.render.PrBetterGrass;
import net.pryzma.render.PrBetterSnow;
import net.pryzma.render.PrRenderHooks;
import net.pryzma.render.PrSmartLeaves;
import net.pryzma.render.PrTextureAnims;
import net.pryzma.world.PrWorldControl;

/** Registers the engines on the mod and game event buses. */
public final class PryzmaClient {
    private PryzmaClient() {
    }

    static void register(IEventBus modBus, IEventBus gameBus) {
        modBus.addListener(AddClientReloadListenersEvent.class,
                event -> event.addListener(Identifier.fromNamespaceAndPath("pryzma", "reload_listener"), new PrReloadListener()));
        modBus.addListener(RegisterEvent.class, event -> event.register(ClientRegistries.SPRITE_SOURCE_TYPE, helper -> {
            helper.register(PrCtmSpriteSource.ID, PrCtmSpriteSource.CODEC);
            helper.register(PrCitSpriteSource.ID, PrCitSpriteSource.CODEC);
        }));
        modBus.addListener(RegisterRenderPipelinesEvent.class, PrSkyBlend::registerPipelines);
        modBus.addListener(RegisterRenderPipelinesEvent.class, PrCitGlint::registerPipelines);
        modBus.addListener(ModelEvent.ModifyBakingResult.class, PryzmaCtm::onModifyBakingResult);
        modBus.addListener(ModelEvent.ModifyBakingResult.class, PrSmartLeaves::onModifyBakingResult);
        modBus.addListener(ModelEvent.ModifyBakingResult.class, PrCitModels::onModifyBakingResult);
        modBus.addListener(ModelEvent.ModifyBakingResult.class, event -> {
            PrBetterGrass.clearCaches();
            PrBetterSnow.clearCaches();
            net.pryzma.render.PrNaturalTextures.clearCaches();
        });
        modBus.addListener(ModelEvent.BakingCompleted.class, PrCitModels::onBakingCompleted);
        modBus.addListener(RegisterKeyMappingsEvent.class, PrKeyMappings::onRegisterKeyMappings);
        gameBus.addListener(ViewportEvent.ComputeFov.class, PrZoom::onComputeFov);
        gameBus.addListener(ScreenEvent.Opening.class, PryzmaClient::onScreenOpening);
        gameBus.addListener(EventPriority.LOWEST, ScreenEvent.Opening.class, event -> {
            if (event.getNewScreen() instanceof KeyBindsScreen || event.getNewScreen() instanceof ControlsScreen) {
                PrKeyMappings.ensureSecondPosition();
            }
        });
        gameBus.addListener(ScreenEvent.Render.Foreground.class, PrKeyMappings::onScreenRenderForeground);
        gameBus.addListener(ServerStartedEvent.class, event -> PrServerPriority.apply());
        gameBus.addListener(ServerTickEvent.Post.class, PrWorldControl::onServerTick);
        gameBus.addListener(ClientTickEvent.Post.class, event -> PrTextureAnims.onClientTick());
        gameBus.addListener(ViewportEvent.RenderFog.class, PrRenderHooks::onRenderFog);
        gameBus.addListener(RenderLevelStageEvent.AfterSky.class, PrRenderHooks::onRenderStageAfterSky);
        gameBus.addListener(RenderFrameEvent.Pre.class, event -> {
            PrDebugTracker.tick();
            PrExprEnv.MinecraftEnv.onFrame();
            PrCemContext.onFrame();
        });
        gameBus.addListener(EntityJoinLevelEvent.class, event -> {
            if (event.getLevel().isClientSide()) {
                PrEntityInfos.recordSpawn(event.getEntity(), event.getLevel());
            }
        });
        FarlandsEvents.registerClient(modBus, gameBus);
        FarlandsEvents.registerCommon(modBus, gameBus);
        // Standalone /pryzma pregen retired: Farlands synthesizes distant LODs directly from NoiseTerrain,
        // and NeoForge already ships its own built-in /neoforge generate command for full server chunk pregeneration.
    }

    /** Replaces vanilla Video Settings and Font Settings with unified Pryzma screens returning to the same parent. */
    private static void onScreenOpening(ScreenEvent.Opening event) {
        if (event.getNewScreen() instanceof VideoSettingsScreen vanilla) {
            PrOptions.syncLeavesTransparency();
            event.setNewScreen(new PrVideoSettingsScreen(((OptionsSubScreenAccessor) vanilla).prGetLastScreen()));
        } else if (event.getNewScreen() instanceof FontOptionsScreen vanilla && !(vanilla instanceof PrFontScreen)) {
            event.setNewScreen(new PrFontScreen(((OptionsSubScreenAccessor) vanilla).prGetLastScreen()));
        }
    }
}
