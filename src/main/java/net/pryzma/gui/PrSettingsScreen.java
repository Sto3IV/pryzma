package net.pryzma.gui;

import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Options;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ParticleStatus;
import net.pryzma.PryzmaConfig;

/** The Pryzma 1.x settings pages, each with its own grid and bottom row. */
final class PrSettingsScreen extends PrScreen {
    enum Page {
        DETAILS("pr.options.detailsTitle"),
        QUALITY("pr.options.qualityTitle"),
        ANIMATIONS("pr.options.animationsTitle"),
        PERFORMANCE("pr.options.performanceTitle"),
        OTHER("pr.options.otherTitle"),
        FARLANDS("pr.options.farlandsTitle"),
        ITEMS("pr.options.itemsTitle");

        final String title;

        Page(String title) {
            this.title = title;
        }
    }

    private static final int RESTART_REQUIRED_COLOR = 0xFFDF5050;
    private static final Component RESTART_REQUIRED = Component.translatable("options.restartRequired");

    private final Page page;

    PrSettingsScreen(Page page, Screen parent) {
        super(Component.translatable(page.title), parent);
        this.page = page;
    }

    @Override
    protected String screenTitleKey() {
        return page.title;
    }

    @Override
    protected void initContent() {
        Options o = minecraft.options;
        int centeredDoneW = Math.min(200, gridTotalWidth());
        int centeredDoneX = width / 2 - centeredDoneW / 2;
        switch (page) {
            case DETAILS -> {
                grid(PrOptions.CLOUDS, PrOptions.CLOUD_HEIGHT,
                        PrOptions.TREES, PrOptions.RAIN,
                        split(PrOptions.SKY, PrOptions.STARS), PrOptions.SHOW_CAPES,
                        PrOptions.FOG_FANCY, PrOptions.FOG_START,
                        PrOptions.SUN_MOON, PrOptions.HELD_ITEM_TOOLTIPS,
                        vanilla("options.viewBobbing", o.bobView()), PrOptions.SWAMP_COLORS,
                        PrOptions.VIGNETTE, PrOptions.ALTERNATE_BLOCKS,
                        PrOptions.DETAIL_DISTANCE, PrOptions.NATURAL_TEXTURES,
                        vanilla("options.entityDistanceScaling", o.entityDistanceScaling()),
                        vanilla("options.biomeBlendRadius", o.biomeBlendRadius()));
                done(centeredDoneX, centeredDoneW);
                onOptionsChanged();
            }
            case FARLANDS -> {
                grid(PrOptions.FARLANDS_DISTANCE, PrOptions.FARLANDS_QUALITY,
                        PrOptions.FARLANDS_THREADS, PrOptions.FARLANDS_GENERATE,
                        PrOptions.FARLANDS_VEGETATION, PrOptions.FARLANDS_TEXTURES,
                        PrOptions.FARLANDS_FOG, PrOptions.FARLANDS_SCALE_MOD_FOG,
                        PrOptions.FARLANDS_PLANT_DISTANCE, null);
                done(centeredDoneX, centeredDoneW);
                onOptionsChanged();
            }
            case QUALITY -> {
                net.pryzma.render.PrTextureFilter.captureAtlasState(minecraft);
                grid(split(PrOptions.MIPMAP_LEVELS, PrOptions.MIPMAP_TYPE),
                        vanilla("options.textureFiltering", o.textureFiltering()),
                        PrOptions.AF_LEVEL, PrOptions.DYNAMIC_FOV,
                        PrOptions.CLEAR_WATER, PrOptions.RANDOM_ENTITIES,
                        PrOptions.BETTER_GRASS, PrOptions.BETTER_SNOW,
                        vanilla("options.improvedTransparency", o.improvedTransparency()),
                        PrOptions.CUSTOM_COLORS,
                        PrOptions.CONNECTED_TEXTURES, PrOptions.EMISSIVE_TEXTURES,
                        PrOptions.CUSTOM_SKY, PrOptions.CUSTOM_ITEMS,
                        PrOptions.CUSTOM_ENTITY_MODELS, PrOptions.CUSTOM_GUIS,
                        vanilla("options.screenEffectScale", o.screenEffectScale()),
                        vanilla("options.fovEffectScale", o.fovEffectScale()));
                done(centeredDoneX, centeredDoneW);
                onOptionsChanged();
            }
            case ANIMATIONS -> {
                grid(PrOptions.ANIMATED_WATER, PrOptions.ANIMATED_LAVA,
                        PrOptions.ANIMATED_FIRE, PrOptions.ANIMATED_PORTAL,
                        PrOptions.ANIMATED_REDSTONE, PrOptions.ANIMATED_EXPLOSION,
                        PrOptions.ANIMATED_FLAME, PrOptions.ANIMATED_SMOKE,
                        PrOptions.VOID_PARTICLES, PrOptions.WATER_PARTICLES,
                        PrOptions.RAIN_SPLASH, PrOptions.PORTAL_PARTICLES,
                        PrOptions.POTION_PARTICLES, PrOptions.DRIPPING_WATER_LAVA,
                        PrOptions.ANIMATED_TERRAIN, PrOptions.ANIMATED_TEXTURES,
                        PrOptions.FIREWORK_PARTICLES, vanilla("options.particles", o.particles()));
                allOnOff(on -> {
                    PryzmaConfig.setAllAnimations(on);
                    o.particles().set(on ? ParticleStatus.ALL : ParticleStatus.MINIMAL);
                });
            }
            case PERFORMANCE -> {
                grid(PrOptions.RENDER_REGIONS, PrOptions.FAST_RENDER,
                        PrOptions.SMART_ANIMATIONS, PrOptions.FAST_MATH,
                        PrOptions.SMOOTH_FPS, PrOptions.SMOOTH_WORLD,
                        PrOptions.CHUNK_UPDATES, vanilla("options.prioritizeChunkUpdates", o.prioritizeChunkUpdates()),
                        PrOptions.FAST_PAINTINGS, PrOptions.ENTITY_CULLING,
                        PrOptions.INFINITE_CLOUDS, PrOptions.WEATHER_RADIUS,
                        vanilla("options.chunkFade", o.chunkSectionFadeInTime()), null);
                done(centeredDoneX, centeredDoneW);
            }
            case OTHER -> {
                // Four dead placeholder toggles gone, twelve real settings left in a clean 6x2 grid — resist the urge to bolt anything else onto this row.
                grid(vanilla("options.attackIndicator", o.attackIndicator()), PrOptions.ADVANCED_TOOLTIPS,
                        PrOptions.WEATHER, PrOptions.TIME,
                        PrOptions.WINDOW_MODE, PrOptions.AUTOSAVE_TICKS,
                        vanilla("options.fullscreen.resolution", PrOptionCatalog.fullscreenResolution(minecraft)),
                        vanilla("options.autosaveIndicator", o.showAutosaveIndicator()),
                        PrOptions.FEEDBACK_BUTTONS, PrOptions.REMOVE_REALMS,
                        PrOptions.TELEMETRY_ATTRIBUTION, vanilla("options.graphicsApi", o.preferredGraphicsBackend()));
                PrButton resetBtn = new PrButton(210, gridLeft(), bottomY(), colWidth(),
                        Component.translatable("pr.options.other.reset"), b -> confirmReset());
                resetBtn.setTooltipKey("pr.options.other.reset");
                addContentWidget(resetBtn);
                onOptionsChanged();
                addContentWidget(new PrButton(200, gridRight(), bottomY(), colWidth(), CommonComponents.GUI_DONE, b -> {
                    minecraft.getWindow().changeFullscreenVideoMode();
                    onClose();
                }));
            }
            case ITEMS -> {
                // Celian: Entity Shadows belongs here with dropped items and glint sliders, not in video root.
                // Ranni: Swapped. Now both menus look intentional rather than accidental.
                grid(PrOptions.DROPPED_ITEMS, vanilla("options.entityShadows", o.entityShadows()),
                        vanilla("options.glintSpeed", o.glintSpeed()), vanilla("options.glintStrength", o.glintStrength()));
                done(centeredDoneX, centeredDoneW);
                onOptionsChanged();
            }
        }
    }

    private void done(int x, int w) {
        addContentWidget(new PrButton(200, x, bottomY(), w, CommonComponents.GUI_DONE, b -> onClose()));
    }

    /** "All ON" (210), "All OFF" (211) and a half-width Done, the Animations bottom row. */
    private void allOnOff(java.util.function.Consumer<Boolean> apply) {
        int left = gridLeft();
        int cw = colWidth();
        int innerGap = cw < 130 ? 4 : 10;
        int halfW = (cw - innerGap) / 2;
        int secondW = cw - halfW - innerGap;
        addContentWidget(new PrButton(210, left, bottomY(), halfW, Component.translatable("pr.options.animation.allOn"), b -> {
            apply.accept(true);
            rebuildWidgets();
        }));
        addContentWidget(new PrButton(211, left + halfW + innerGap, bottomY(), secondW, Component.translatable("pr.options.animation.allOff"), b -> {
            apply.accept(false);
            rebuildWidgets();
        }));
        done(gridRight(), cw);
    }

    /** Quality, Other, Farlands and Details: dependent options only respond when their master option allows it. */
    @Override
    void onOptionsChanged() {
        PrOptionCatalog.refreshDependentStates(minecraft, widgets(), vanillaKeys);
    }

    private void confirmReset() {
        minecraft.gui.setScreen(new ConfirmScreen(yes -> {
            if (yes) {
                resetAll();
            }
            minecraft.gui.setScreen(this);
        }, Component.literal(I18n.get("pr.message.other.reset")), Component.empty()));
    }

    /** Pryzma 1.x "Reset Video Settings": the vanilla video options and every Pryzma option. */
    private void resetAll() {
        Options o = minecraft.options;
        o.renderDistance().set(8);
        o.simulationDistance().set(8);
        o.entityDistanceScaling().set(1.0);
        o.bobView().set(true);
        o.framerateLimit().set(260);
        o.enableVsync().set(false);
        o.mipmapLevels().set(4);
        o.graphicsPreset().set(GraphicsPreset.FANCY);
        o.ambientOcclusion().set(true);
        o.cloudStatus().set(CloudStatus.FANCY);
        o.fov().set(70);
        o.gamma().set(0.0);
        o.guiScale().set(0);
        o.particles().set(ParticleStatus.ALL);
        o.forceUnicodeFont().set(false);
        o.prioritizeChunkUpdates().set(PrioritizeChunkUpdates.NONE);
        o.biomeBlendRadius().set(2);
        o.advancedItemTooltips = false;
        PryzmaConfig.resetToDefaults();
        // Farlands LOD resets to Off: free its data and rebuild a shader pack built with its Distant Horizons contract.
        PryzmaConfig.syncFarlandsSettings();
        o.save();
        PryzmaConfig.save();
        minecraft.delayTextureReload();
    }

    @Override
    protected void extractFooter(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (page == Page.OTHER && minecraft.options.isRestartRequiredToApplyVideoSettings()) {
            g.centeredText(font, RESTART_REQUIRED, width / 2, bottomY() - 14, RESTART_REQUIRED_COLOR);
        }
    }

    @Override
    public void removed() {
        super.removed();
        if (!(parent instanceof PrScreen)) {
            net.pryzma.render.PrTextureFilter.applyPendingAtlasReloadIfNeeded(minecraft);
        }
    }

    @Override
    public void onClose() {
        if (page == Page.OTHER) {
            minecraft.getWindow().changeFullscreenVideoMode();
        }
        super.onClose();
    }
}
