package net.pryzma.gui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.pryzma.PryzmaConfig;
import net.pryzma.farlands.DistantHorizonsBridge;
import net.pryzma.shader.gui.screen.ShaderPackScreen;
import net.pryzma.shader.vulkan.PrVk;

/**
 * Single declarative catalog of every video setting and sub-page in Pryzma.
 * Powers global search with live interactive widgets, category breadcrumbs,
 * cross-language aliases, and shared dependent-option state synchronization.
 */
final class PrOptionCatalog {
    record Entry(
            String key,
            String categoryTitleKey,
            String parentCategoryTitleKey,
            Function<Minecraft, Object> optionFactory,
            String[] aliases,
            boolean isCategoryNav,
            Consumer<PrScreen> navAction) {

        String localizedBreadcrumb() {
            String cat = I18n.get(categoryTitleKey);
            if (parentCategoryTitleKey != null) {
                return I18n.get(parentCategoryTitleKey) + " > " + cat;
            }
            return cat;
        }
    }

    private static final List<Entry> ALL_ENTRIES = buildEntries();

    private PrOptionCatalog() {
    }

    static List<Entry> all() {
        return ALL_ENTRIES;
    }

    private static List<Entry> buildEntries() {
        List<Entry> list = new ArrayList<>(140);

        // --- Category navigation shortcuts (shown first when matching a section name) ---
        nav(list, "pr.options.shaders", "options.videoTitle", null,
                new String[]{"shaders", "shaderpack", "glsl", "iris", "bsl", "complementary", "シェーダー", "光影", "шейдеры"},
                s -> {
                    if (PrVk.isShadersBackendSupported()) {
                        s.openChildScreen(new ShaderPackScreen(s));
                    }
                });
        nav(list, "pr.options.farlandsOptions", "pr.options.detailsTitle", "options.videoTitle",
                new String[]{"farlands", "lod", "distant", "dh", "horizon", "遠景", "远景", "дальний ландшафт"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.FARLANDS, s)));
        nav(list, "pr.options.quality", "options.videoTitle", null,
                new String[]{"quality", "ctm", "cit", "cem", "mipmap", "anisotropic", "品質", "画质", "качество"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.QUALITY, s)));
        nav(list, "pr.options.details", "options.videoTitle", null,
                new String[]{"details", "clouds", "fog", "trees", "sky", "bobbing", "詳細", "细节", "детали"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.DETAILS, s)));
        nav(list, "pr.options.performance", "options.videoTitle", null,
                new String[]{"performance", "fps", "lag", "culling", "threads", "パフォーマンス", "性能", "производительность"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.PERFORMANCE, s)));
        nav(list, "pr.options.animations", "options.videoTitle", null,
                new String[]{"animations", "particles", "water", "lava", "fire", "アニメーション", "动画", "анимации"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.ANIMATIONS, s)));
        nav(list, "pr.options.other", "options.videoTitle", null,
                new String[]{"other", "vulkan", "opengl", "api", "fullscreen", "window", "autosave", "その他", "其他", "прочее"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.OTHER, s)));
        nav(list, "pr.options.quickInfo", "options.videoTitle", null,
                new String[]{"quick info", "hud", "f3", "fps counter", "overlay", "座標", "坐标", "фпс"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.QUICK_INFO, s)));
        nav(list, "pr.options.items", "options.videoTitle", null,
                new String[]{"items", "glint", "dropped", "shadow", "アイテム", "物品", "предметы"},
                s -> s.openChildScreen(new PrSettingsScreen(PrSettingsScreen.Page.ITEMS, s)));

        // --- Root Video Settings ---
        opt(list, "options.graphics", "options.videoTitle", null, mc -> PrOptions.GRAPHICS,
                "graphics", "fast", "fancy", "preset", "グラフィックス", "画质", "графика");
        vanillaOpt(list, "options.renderDistance", "options.videoTitle", null, o -> o.renderDistance(),
                "render distance", "chunks", "view distance", "描画距離", "渲染距离", "렌더 거리", "дальность прорисовки");
        vanillaOpt(list, "options.ao", "options.videoTitle", null, o -> o.ambientOcclusion(),
                "smooth lighting", "ambient occlusion", "ao", "スムースライティング", "平滑光照", "мягкое освещение");
        vanillaOpt(list, "options.simulationDistance", "options.videoTitle", null, o -> o.simulationDistance(),
                "simulation distance", "ticks", "シミュレーション距離", "模拟距离", "дальность симуляции");
        opt(list, "pr.options.AO_LEVEL", "options.videoTitle", null, mc -> PrOptions.AO_LEVEL,
                "smooth lighting level", "ao level", "ambient occlusion");
        opt(list, "options.framerateLimit", "options.videoTitle", null, mc -> PrOptions.FRAMERATE_LIMIT,
                "fps", "framerate", "vsync", "hz", "最大フレームレート", "最大帧率", "частота кадров");
        vanillaOpt(list, "options.guiScale", "options.videoTitle", null, o -> o.guiScale(),
                "gui scale", "hud size", "ui", "guiサイズ", "界面尺寸", "размер интерфейса");
        vanillaOpt(list, "options.gamma", "options.videoTitle", null, o -> o.gamma(),
                "brightness", "gamma", "dark", "moody", "明るさ", "亮度", "밝기", "яркость");
        vanillaOpt(list, "options.menuBackgroundBlurriness", "options.videoTitle", null, o -> o.menuBackgroundBlurriness(),
                "menu blur", "background blur", "メニュー背景のぼかし", "菜单背景模糊", "размытие меню");
        opt(list, "pr.options.DYNAMIC_LIGHTS", "options.videoTitle", null, mc -> PrOptions.DYNAMIC_LIGHTS,
                "dynamic lights", "torch", "hand light", "lantern", "動的ライト", "动态光源", "динамическое освещение");

        // --- Details ---
        String det = "pr.options.detailsTitle";
        opt(list, "pr.options.CLOUDS", det, null, mc -> PrOptions.CLOUDS, "clouds", "雲", "云", "облака");
        opt(list, "pr.options.CLOUD_HEIGHT", det, null, mc -> PrOptions.CLOUD_HEIGHT, "cloud height", "雲の高さ", "云高度", "высота облаков");
        opt(list, "pr.options.TREES", det, null, mc -> PrOptions.TREES, "trees", "leaves", "木", "葉", "树叶", "деревья", "листва");
        opt(list, "pr.options.RAIN", det, null, mc -> PrOptions.RAIN, "rain", "snow", "weather", "雨", "雪", "дождь", "снег");
        opt(list, "pr.options.SKY", det, null, mc -> PrOptions.SKY, "sky", "空", "天空", "небо");
        opt(list, "pr.options.STARS", det, null, mc -> PrOptions.STARS, "stars", "星", "星星", "звёзды");
        opt(list, "pr.options.SUN_MOON", det, null, mc -> PrOptions.SUN_MOON, "sun", "moon", "太陽", "月", "солнце", "луна");
        opt(list, "pr.options.SHOW_CAPES", det, null, mc -> PrOptions.SHOW_CAPES, "capes", "optifine", "マント", "披风", "плащи");
        opt(list, "pr.options.FOG_FANCY", det, null, mc -> PrOptions.FOG_FANCY, "fog", "霧", "雾", "туман");
        opt(list, "pr.options.FOG_START", det, null, mc -> PrOptions.FOG_START, "fog start", "霧の開始距離", "начало тумана");
        vanillaOpt(list, "options.viewBobbing", det, null, o -> o.bobView(),
                "view bobbing", "bob", "camera shake", "walking", "視点の揺れ", "画面晃动", "화면 흔들림", "покачивание камеры");
        opt(list, "pr.options.HELD_ITEM_TOOLTIPS", det, null, mc -> PrOptions.HELD_ITEM_TOOLTIPS, "held item", "tooltips", "ツールチップ");
        opt(list, "pr.options.VIGNETTE", det, null, mc -> PrOptions.VIGNETTE, "vignette", "corners", "ビネット", "暗角", "виньетка");
        opt(list, "pr.options.SWAMP_COLORS", det, null, mc -> PrOptions.SWAMP_COLORS, "swamp", "biome color", "沼地", "болото");
        opt(list, "pr.options.DETAIL_DISTANCE", det, null, mc -> PrOptions.DETAIL_DISTANCE, "detail distance", "foliage", "grass", "flowers", "草", "花");
        opt(list, "pr.options.ALTERNATE_BLOCKS", det, null, mc -> PrOptions.ALTERNATE_BLOCKS, "alternate blocks", "grass rotation", "代替ブロック");
        vanillaOpt(list, "options.entityDistanceScaling", det, null, o -> o.entityDistanceScaling(),
                "entity distance", "mobs", "エンティティの描画距離", "实体距离", "дальность сущностей");
        vanillaOpt(list, "options.biomeBlendRadius", det, null, o -> o.biomeBlendRadius(),
                "biome blend", "smooth biomes", "バイオームの境界ぼかし", "生物群系混合", "переход биомов");

        // --- Farlands (Details > Farlands) ---
        String far = "pr.options.farlandsTitle";
        opt(list, "pr.options.FARLANDS_DISTANCE", far, det, mc -> PrOptions.FARLANDS_DISTANCE,
                "farlands", "lod", "distant", "horizon", "dh", "chunks", "遠景", "远景", "дальний ландшафт");
        opt(list, "pr.options.FARLANDS_QUALITY", far, det, mc -> PrOptions.FARLANDS_QUALITY,
                "farlands quality", "lod detail", "遠景品質");
        opt(list, "pr.options.FARLANDS_THREADS", far, det, mc -> PrOptions.FARLANDS_THREADS,
                "farlands threads", "worker", "cpu", "スレッド", "потоки");
        opt(list, "pr.options.FARLANDS_GENERATE", far, det, mc -> PrOptions.FARLANDS_GENERATE,
                "farlands generate", "terrain gen", "surface", "地形生成");
        opt(list, "pr.options.FARLANDS_VEGETATION", far, det, mc -> PrOptions.FARLANDS_VEGETATION,
                "farlands vegetation", "trees", "plants", "植生", "растительность");
        opt(list, "pr.options.FARLANDS_TEXTURES", far, det, mc -> PrOptions.FARLANDS_TEXTURES,
                "farlands textures", "block textures", "テクスチャ");
        opt(list, "pr.options.FARLANDS_FOG", far, det, mc -> PrOptions.FARLANDS_FOG,
                "farlands fog", "horizon fog", "遠景の霧");
        opt(list, "pr.options.FARLANDS_SCALE_MOD_FOG", far, det, mc -> PrOptions.FARLANDS_SCALE_MOD_FOG,
                "modded fog", "dimension fog", "nether fog", "end fog");

        // --- Quality ---
        String qual = "pr.options.qualityTitle";
        opt(list, "options.mipmapLevels", qual, null, mc -> PrOptions.MIPMAP_LEVELS,
                "mipmap", "ミップマップ", "多级渐远纹理", "мипмап");
        opt(list, "pr.options.MIPMAP_TYPE", qual, null, mc -> PrOptions.MIPMAP_TYPE,
                "mipmap type", "bilinear", "trilinear", "nearest", "linear");
        vanillaOpt(list, "options.textureFiltering", qual, null, o -> o.textureFiltering(),
                "texture filtering", "anisotropic", "trilinear", "bilinear", "テクスチャフィルタリング", "纹理过滤", "фильтрация текстур");
        opt(list, "pr.options.AF_LEVEL", qual, null, mc -> PrOptions.AF_LEVEL,
                "anisotropic", "af", "異方性フィルタリング", "各向异性过滤", "анизотропная");
        opt(list, "pr.options.DYNAMIC_FOV", qual, null, mc -> PrOptions.DYNAMIC_FOV,
                "dynamic fov", "sprint", "bow", "動的視野角", "动态视野");
        opt(list, "pr.options.EMISSIVE_TEXTURES", qual, null, mc -> PrOptions.EMISSIVE_TEXTURES,
                "emissive", "glowing", "発光テクスチャ", "自发光", "свечение");
        opt(list, "pr.options.RANDOM_ENTITIES", qual, null, mc -> PrOptions.RANDOM_ENTITIES,
                "random entities", "etf", "mob variants", "ランダムエンティティ");
        opt(list, "pr.options.BETTER_GRASS", qual, null, mc -> PrOptions.BETTER_GRASS,
                "better grass", "grass side", "美しい草", "更好的草方块");
        opt(list, "pr.options.BETTER_SNOW", qual, null, mc -> PrOptions.BETTER_SNOW,
                "better snow", "snow", "美しい雪", "更好的雪");
        opt(list, "pr.options.CUSTOM_FONTS", qual, null, mc -> PrOptions.CUSTOM_FONTS,
                "custom fonts", "font", "カスタムフォント", "自定义字体");
        opt(list, "pr.options.CUSTOM_COLORS", qual, null, mc -> PrOptions.CUSTOM_COLORS,
                "custom colors", "colormap", "lightmap", "polytone", "カスタムカラー");
        opt(list, "pr.options.CONNECTED_TEXTURES", qual, null, mc -> PrOptions.CONNECTED_TEXTURES,
                "connected textures", "ctm", "glass", "continuity", "連結テクスチャ", "连接纹理");
        opt(list, "pr.options.NATURAL_TEXTURES", qual, null, mc -> PrOptions.NATURAL_TEXTURES,
                "natural textures", "tiling", "grid", "自然なテクスチャ");
        opt(list, "pr.options.CUSTOM_SKY", qual, null, mc -> PrOptions.CUSTOM_SKY,
                "custom sky", "skybox", "stars", "カスタム空");
        opt(list, "pr.options.CUSTOM_ITEMS", qual, null, mc -> PrOptions.CUSTOM_ITEMS,
                "custom items", "cit", "armor", "elytra", "カスタムアイテム");
        opt(list, "pr.options.CUSTOM_ENTITY_MODELS", qual, null, mc -> PrOptions.CUSTOM_ENTITY_MODELS,
                "custom entity models", "cem", "emf", "jem", "カスタムエンティティモデル");
        opt(list, "pr.options.CUSTOM_GUIS", qual, null, mc -> PrOptions.CUSTOM_GUIS,
                "custom guis", "gui", "ui", "カスタムGUI");
        vanillaOpt(list, "options.screenEffectScale", qual, null, o -> o.screenEffectScale(),
                "distortion", "nausea", "portal", "画面の歪み", "扭曲效果", "искажение");
        vanillaOpt(list, "options.fovEffectScale", qual, null, o -> o.fovEffectScale(),
                "fov effects", "zoom", "視野角変化", "视野效果", "эффекты поля зрения");
        vanillaOpt(list, "options.improvedTransparency", qual, null, o -> o.improvedTransparency(),
                "improved transparency", "oit", "translucent", "fabulous", "glass", "透過の改善", "改进透明", "прозрачность");

        // --- Animations ---
        String anim = "pr.options.animationsTitle";
        opt(list, "pr.options.ANIMATED_WATER", anim, null, mc -> PrOptions.ANIMATED_WATER, "water", "水");
        opt(list, "pr.options.ANIMATED_LAVA", anim, null, mc -> PrOptions.ANIMATED_LAVA, "lava", "溶岩");
        opt(list, "pr.options.ANIMATED_FIRE", anim, null, mc -> PrOptions.ANIMATED_FIRE, "fire", "炎", "火");
        opt(list, "pr.options.ANIMATED_PORTAL", anim, null, mc -> PrOptions.ANIMATED_PORTAL, "portal", "ポータル");
        opt(list, "pr.options.ANIMATED_REDSTONE", anim, null, mc -> PrOptions.ANIMATED_REDSTONE, "redstone", "レッドストーン");
        opt(list, "pr.options.ANIMATED_EXPLOSION", anim, null, mc -> PrOptions.ANIMATED_EXPLOSION, "explosion", "爆発");
        opt(list, "pr.options.ANIMATED_FLAME", anim, null, mc -> PrOptions.ANIMATED_FLAME, "flame", "火炎");
        opt(list, "pr.options.ANIMATED_SMOKE", anim, null, mc -> PrOptions.ANIMATED_SMOKE, "smoke", "煙");
        opt(list, "pr.options.VOID_PARTICLES", anim, null, mc -> PrOptions.VOID_PARTICLES, "void", "奈落");
        opt(list, "pr.options.WATER_PARTICLES", anim, null, mc -> PrOptions.WATER_PARTICLES, "water splash", "水しぶき");
        opt(list, "pr.options.RAIN_SPLASH", anim, null, mc -> PrOptions.RAIN_SPLASH, "rain splash", "雨しぶき");
        opt(list, "pr.options.PORTAL_PARTICLES", anim, null, mc -> PrOptions.PORTAL_PARTICLES, "portal particles");
        opt(list, "pr.options.POTION_PARTICLES", anim, null, mc -> PrOptions.POTION_PARTICLES, "potion", "ポーション");
        opt(list, "pr.options.DRIPPING_WATER_LAVA", anim, null, mc -> PrOptions.DRIPPING_WATER_LAVA, "dripping", "滴り");
        opt(list, "pr.options.ANIMATED_TERRAIN", anim, null, mc -> PrOptions.ANIMATED_TERRAIN, "terrain animated", "地形");
        opt(list, "pr.options.ANIMATED_TEXTURES", anim, null, mc -> PrOptions.ANIMATED_TEXTURES, "textures animated");
        opt(list, "pr.options.FIREWORK_PARTICLES", anim, null, mc -> PrOptions.FIREWORK_PARTICLES, "firework", "花火");
        vanillaOpt(list, "options.particles", anim, null, o -> o.particles(),
                "particles", "パーティクル", "粒子", "частицы");

        // --- Performance ---
        String perf = "pr.options.performanceTitle";
        opt(list, "pr.options.RENDER_REGIONS", perf, null, mc -> PrOptions.RENDER_REGIONS, "render regions", "vbo", "gpu");
        opt(list, "pr.options.FAST_RENDER", perf, null, mc -> PrOptions.FAST_RENDER, "fast render", "fps");
        opt(list, "pr.options.SMART_ANIMATIONS", perf, null, mc -> PrOptions.SMART_ANIMATIONS, "smart animations", "fps");
        opt(list, "pr.options.FAST_MATH", perf, null, mc -> PrOptions.FAST_MATH, "fast math", "sin", "cos", "trig");
        opt(list, "pr.options.SMOOTH_FPS", perf, null, mc -> PrOptions.SMOOTH_FPS, "smooth fps", "stutter", "flush");
        opt(list, "pr.options.SMOOTH_WORLD", perf, null, mc -> PrOptions.SMOOTH_WORLD, "smooth world", "server tick", "lag spikes");
        opt(list, "pr.options.CHUNK_UPDATES", perf, null, mc -> PrOptions.CHUNK_UPDATES, "multi-threading", "chunk workers", "threads", "cpu");
        vanillaOpt(list, "options.prioritizeChunkUpdates", perf, null, o -> o.prioritizeChunkUpdates(),
                "chunk builder", "threaded", "blocking", "チャンクビルダー", "区块构建器", "обновление чанков");
        opt(list, "pr.options.FAST_PAINTINGS", perf, null, mc -> PrOptions.FAST_PAINTINGS, "paintings", "絵画");
        opt(list, "pr.options.ENTITY_CULLING", perf, null, mc -> PrOptions.ENTITY_CULLING, "entity culling", "occlusion", "fps", "カリング");
        opt(list, "pr.options.INFINITE_CLOUDS", perf, null, mc -> PrOptions.INFINITE_CLOUDS, "infinite clouds", "horizon clouds");
        opt(list, "options.weatherRadius", perf, null, mc -> PrOptions.WEATHER_RADIUS, "weather radius", "rain", "snow");
        vanillaOpt(list, "options.chunkFade", perf, null, o -> o.chunkSectionFadeInTime(),
                "chunk fade", "fade in", "チャンクフェード", "区块淡入", "плавное появление чанков");

        // --- Other ---
        String other = "pr.options.otherTitle";
        opt(list, "pr.options.LAGOMETER", other, null, mc -> PrOptions.LAGOMETER, "lagometer", "f3", "graph", "ラグメーター");
        opt(list, "pr.options.PROFILER", other, null, mc -> PrOptions.PROFILER, "profiler", "debug", "f3", "プロファイラ");
        vanillaOpt(list, "options.attackIndicator", other, null, o -> o.attackIndicator(),
                "attack indicator", "crosshair", "hotbar", "攻撃インジケーター", "攻击指示器", "индикатор атаки");
        opt(list, "pr.options.ADVANCED_TOOLTIPS", other, null, mc -> PrOptions.ADVANCED_TOOLTIPS, "advanced tooltips", "f3+h", "id");
        opt(list, "pr.options.WEATHER", other, null, mc -> PrOptions.WEATHER, "weather", "rain", "thunder", "天気");
        opt(list, "pr.options.TIME", other, null, mc -> PrOptions.TIME, "time", "day", "night", "時間");
        opt(list, "pr.options.WINDOW_MODE", other, null, mc -> PrOptions.WINDOW_MODE,
                "window type", "fullscreen", "borderless", "windowed", "alt+tab", "ウィンドウ", "全屏", "без рамок");
        opt(list, "pr.options.AUTOSAVE_TICKS", other, null, mc -> PrOptions.AUTOSAVE_TICKS, "autosave", "save interval", "自動保存");
        opt(list, "pr.options.SCREENSHOT_SIZE", other, null, mc -> PrOptions.SCREENSHOT_SIZE, "screenshot", "f2", "スクリーンショット");
        opt(list, "pr.options.SHOW_GL_ERRORS", other, null, mc -> PrOptions.SHOW_GL_ERRORS, "gl errors", "opengl");
        opt(list, "pr.options.FEEDBACK_BUTTONS", other, null, mc -> PrOptions.FEEDBACK_BUTTONS, "feedback", "pause menu");
        opt(list, "pr.options.REMOVE_REALMS", other, null, mc -> PrOptions.REMOVE_REALMS, "realms", "title screen");
        opt(list, "pr.options.TELEMETRY_ATTRIBUTION", other, null, mc -> PrOptions.TELEMETRY_ATTRIBUTION, "telemetry", "credits");
        list.add(new Entry("options.fullscreen.resolution", other, null,
                mc -> PrScreen.vanilla("options.fullscreen.resolution", fullscreenResolution(mc)),
                new String[]{"resolution", "fullscreen", "monitor", "f11", "解像度", "分辨率", "разрешение"},
                false, null));
        vanillaOpt(list, "options.autosaveIndicator", other, null, o -> o.showAutosaveIndicator(),
                "autosave indicator", "自動保存インジケーター", "自动保存指示器", "индикатор автосохранения");
        vanillaOpt(list, "options.graphicsApi", other, null, o -> o.preferredGraphicsBackend(),
                "graphics api", "vulkan", "opengl", "backend", "renderer", "gpu", "グラフィックスapi", "图形api", "вулкан", "графический api");

        // --- Quick Info ---
        String qi = "pr.options.quickInfoTitle";
        opt(list, "pr.options.QUICK_INFO", qi, null, mc -> PrOptions.QUICK_INFO, "quick info", "hud", "overlay", "f3");
        opt(list, "pr.options.QUICK_INFO_FPS", qi, null, mc -> PrOptions.QUICK_INFO_FPS, "fps", "framerate", "quick info");
        opt(list, "pr.options.QUICK_INFO_CHUNKS", qi, null, mc -> PrOptions.QUICK_INFO_CHUNKS, "chunks", "quick info");
        opt(list, "pr.options.QUICK_INFO_ENTITIES", qi, null, mc -> PrOptions.QUICK_INFO_ENTITIES, "entities", "quick info");
        opt(list, "pr.options.QUICK_INFO_PARTICLES", qi, null, mc -> PrOptions.QUICK_INFO_PARTICLES, "particles", "quick info");
        opt(list, "pr.options.QUICK_INFO_UPDATES", qi, null, mc -> PrOptions.QUICK_INFO_UPDATES, "chunk updates", "quick info");
        opt(list, "pr.options.QUICK_INFO_GPU", qi, null, mc -> PrOptions.QUICK_INFO_GPU, "gpu load", "quick info");
        opt(list, "pr.options.QUICK_INFO_POS", qi, null, mc -> PrOptions.QUICK_INFO_POS, "coordinates", "position", "xyz", "座標", "坐标", "координаты");
        opt(list, "pr.options.QUICK_INFO_BIOME", qi, null, mc -> PrOptions.QUICK_INFO_BIOME, "biome", "バイオーム");
        opt(list, "pr.options.QUICK_INFO_FACING", qi, null, mc -> PrOptions.QUICK_INFO_FACING, "facing", "direction", "方角");
        opt(list, "pr.options.QUICK_INFO_LIGHT", qi, null, mc -> PrOptions.QUICK_INFO_LIGHT, "light", "明るさ", "освещённость");
        opt(list, "pr.options.QUICK_INFO_MEMORY", qi, null, mc -> PrOptions.QUICK_INFO_MEMORY, "memory", "ram", "メモリ", "память");
        opt(list, "pr.options.QUICK_INFO_NATIVE_MEMORY", qi, null, mc -> PrOptions.QUICK_INFO_NATIVE_MEMORY, "native memory", "vram");
        opt(list, "pr.options.QUICK_INFO_TARGET_BLOCK", qi, null, mc -> PrOptions.QUICK_INFO_TARGET_BLOCK, "target block");
        opt(list, "pr.options.QUICK_INFO_TARGET_FLUID", qi, null, mc -> PrOptions.QUICK_INFO_TARGET_FLUID, "target fluid");
        opt(list, "pr.options.QUICK_INFO_TARGET_ENTITY", qi, null, mc -> PrOptions.QUICK_INFO_TARGET_ENTITY, "target entity");
        opt(list, "pr.options.QUICK_INFO_LABELS", qi, null, mc -> PrOptions.QUICK_INFO_LABELS, "labels", "compact", "detailed");
        opt(list, "pr.options.QUICK_INFO_BACKGROUND", qi, null, mc -> PrOptions.QUICK_INFO_BACKGROUND, "background", "translucent");

        // --- Items ---
        String items = "pr.options.itemsTitle";
        opt(list, "pr.options.DROPPED_ITEMS", items, null, mc -> PrOptions.DROPPED_ITEMS,
                "dropped items", "2d", "3d", "ドロップアイテム", "掉落物");
        vanillaOpt(list, "options.entityShadows", items, null, o -> o.entityShadows(),
                "entity shadows", "shadows", "エンティティの影", "实体阴影", "тени сущностей");
        vanillaOpt(list, "options.glintSpeed", items, null, o -> o.glintSpeed(),
                "glint speed", "enchantment", "エンチャントの光沢速度", "附魔光效速度", "скорость блеска");
        vanillaOpt(list, "options.glintStrength", items, null, o -> o.glintStrength(),
                "glint strength", "enchantment", "エンチャントの光沢の強さ", "附魔光效强度", "сила блеска");

        return Collections.unmodifiableList(list);
    }

    private static void opt(List<Entry> list, String key, String cat, String parentCat,
                            Function<Minecraft, Object> factory, String... aliases) {
        list.add(new Entry(key, cat, parentCat, factory, aliases, false, null));
    }

    private static void vanillaOpt(List<Entry> list, String key, String cat, String parentCat,
                                   Function<Options, OptionInstance<?>> getter, String... aliases) {
        list.add(new Entry(key, cat, parentCat, mc -> PrScreen.vanilla(key, getter.apply(mc.options)), aliases, false, null));
    }

    private static void nav(List<Entry> list, String key, String cat, String parentCat,
                            String[] aliases, Consumer<PrScreen> action) {
        list.add(new Entry(key, cat, parentCat, null, aliases, true, action));
    }

    /** Shared fullscreen resolution OptionInstance used by both Other page and Search results. */
    static OptionInstance<Integer> fullscreenResolution(Minecraft mc) {
        Window window = mc.getWindow();
        Monitor monitor = window.findBestMonitor();
        int current = monitor == null ? -1
                : window.getPreferredFullscreenVideoMode().map(monitor::indexOfMode).orElse(-1);
        return new OptionInstance<>("options.fullscreen.resolution", OptionInstance.noTooltip(),
                (caption, value) -> {
                    if (monitor == null) {
                        return Component.translatable("options.fullscreen.unavailable");
                    }
                    return value == -1
                            ? Options.genericValueLabel(caption, Component.translatable("options.fullscreen.current"))
                            : Options.genericValueLabel(caption, Component.literal(monitor.mode(value).toString()));
                },
                new OptionInstance.IntRange(-1, monitor != null ? monitor.videoModes().size() - 1 : -1),
                current,
                value -> {
                    if (monitor != null) {
                        Optional<VideoMode> mode = value == -1 ? Optional.empty() : Optional.of(monitor.mode(value));
                        window.setPreferredFullscreenVideoMode(mode);
                    }
                });
    }

    /**
     * Synchronizes dependent widget enabled states (AF/Mipmap, Cloud Height, DH/Fog/Farlands,
     * Fullscreen Resolution, Quick Info sub-toggles) across any screen or live search grid.
     */
    static void refreshDependentStates(Minecraft mc, List<AbstractWidget> widgets, Map<AbstractWidget, String> vanillaKeys) {
        if (mc == null || mc.options == null) {
            return;
        }
        DistantHorizonsBridge.pollAndSyncState();
        boolean isAniso = mc.options.textureFiltering().get() == TextureFilteringMethod.ANISOTROPIC;
        boolean hasMipmaps = mc.options.mipmapLevels().get() > 0;
        boolean afActive = isAniso && hasMipmaps;
        if (isAniso && PryzmaConfig.prAfLevel <= 1) {
            int bit = mc.options.maxAnisotropyBit().get();
            PryzmaConfig.prAfLevel = bit > 0 ? (1 << bit) : 4;
            mc.options.maxAnisotropyBit().set(Integer.numberOfTrailingZeros(PryzmaConfig.prAfLevel));
        }
        boolean isExclusiveFullscreen = mc.options.fullscreen().get() && mc.options.exclusiveFullscreen().get();
        boolean cloudsOff = PrOptions.isCloudsOff();
        boolean dhActive = DistantHorizonsBridge.isDhActive();

        for (AbstractWidget w : widgets) {
            if ("options.fullscreen.resolution".equals(vanillaKeys.get(w))) {
                w.active = isExclusiveFullscreen;
            } else if (w instanceof PrOptionSlider s) {
                if (s.option() == PrOptions.AF_LEVEL) {
                    s.active = afActive;
                    if (!afActive) {
                        s.setMessage(Component.translatable("pr.options.AF_LEVEL").append(": ").append(CommonComponents.OPTION_OFF));
                    } else {
                        s.refresh();
                    }
                } else if (s.option() == PrOptions.CLOUD_HEIGHT) {
                    s.active = !cloudsOff;
                    if (cloudsOff) {
                        s.setMessage(Component.translatable("pr.options.CLOUD_HEIGHT").append(": ").append(CommonComponents.OPTION_OFF));
                    } else {
                        s.refresh();
                    }
                } else if (s.option() == PrOptions.FARLANDS_DISTANCE) {
                    s.active = true;
                    if (dhActive) {
                        s.setMessage(Component.translatable("pr.options.FARLANDS_DISTANCE").append(": ")
                                .append(Component.translatable("pr.options.farlands.dh_active")));
                    } else {
                        s.refresh();
                    }
                } else if (s.option() == PrOptions.FARLANDS_THREADS) {
                    s.active = !dhActive;
                    if (dhActive) {
                        s.setMessage(Component.translatable("pr.options.FARLANDS_THREADS").append(": ")
                                .append(Component.translatable("pr.options.farlands.dh_active")));
                    } else {
                        s.refresh();
                    }
                }
            } else if (w instanceof PrOptionButton b) {
                PrOption.Cycle opt = b.option();
                if (opt == PrOptions.MIPMAP_TYPE) {
                    b.active = hasMipmaps;
                    if (!hasMipmaps) {
                        b.setMessage(Component.translatable("pr.options.MIPMAP_TYPE").append(": ").append(CommonComponents.OPTION_OFF));
                    } else {
                        b.refresh();
                    }
                } else if (opt == PrOptions.FOG_FANCY) {
                    b.active = !dhActive;
                    if (dhActive) {
                        b.setMessage(Component.translatable("pr.options.FOG_FANCY").append(": ").append(CommonComponents.OPTION_OFF));
                    } else {
                        b.refresh();
                    }
                } else if (opt == PrOptions.FOG_START) {
                    b.active = !dhActive;
                    b.refresh();
                } else if (opt == PrOptions.FARLANDS_QUALITY || opt == PrOptions.FARLANDS_GENERATE
                        || opt == PrOptions.FARLANDS_VEGETATION || opt == PrOptions.FARLANDS_TEXTURES
                        || opt == PrOptions.FARLANDS_FOG || opt == PrOptions.FARLANDS_SCALE_MOD_FOG) {
                    b.active = !dhActive;
                    b.refresh();
                } else if (opt.key().startsWith("pr.options.QUICK_INFO_")) {
                    b.active = PryzmaConfig.prQuickInfo;
                }
            } else if (w instanceof PrButton pb && pb.id == 215) {
                pb.active = true;
                if (dhActive) {
                    pb.setMessage(Component.translatable("pr.options.farlands").append(": ")
                            .append(Component.translatable("pr.options.farlands.dh_active")));
                    pb.setTooltipKey("pr.options.farlands.locked_dh");
                } else {
                    pb.setMessage(Component.translatable("pr.options.farlandsOptions"));
                    pb.setTooltipKey("pr.options.farlandsOptions");
                }
            }
        }
    }
}
