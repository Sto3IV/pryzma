package net.pryzma.render;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.client.resources.metadata.animation.AnimationFrame;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.pryzma.Pryzma;
import net.pryzma.PryzmaConfig;
import net.pryzma.core.res.PrPaths;
import net.pryzma.core.res.PrProperties;
import net.pryzma.core.res.PrResources;

/**
 * Non-atlas texture animations: classic {@code optifine/anim/**.properties} sub-rectangle blits
 * (used by animated CIT armor, emissive armor overlays and custom GUI/entity sheets) plus direct
 * {@code .png.mcmeta} strip animations on non-atlas CIT armor and elytra textures.
 */
public final class PrTextureAnims {
    public record Data(List<Spec> specs) {
        public static final Data EMPTY = new Data(List.of());
    }

    public record Spec(
            Identifier sourceLogical,
            Identifier targetPhysical,
            int dstX,
            int dstY,
            int width,
            int height,
            int[] frameIndices,
            int[] frameDurations,
            boolean interpolate,
            int interpolateSkip,
            boolean ownsFullSheet,
            boolean blur,
            boolean clamp,
            byte[] stripPngBytes) {
    }

    private static final class ActiveAnim implements AutoCloseable {
        final Spec spec;
        final NativeImage[] frames;
        final NativeImage workFrame;
        TextureResources ownedResources;
        int stepIndex;
        int tickInFrame;
        int uploadedKey = Integer.MIN_VALUE;

        ActiveAnim(Spec spec, NativeImage[] frames, NativeImage workFrame) {
            this.spec = spec;
            this.frames = frames;
            this.workFrame = workFrame;
        }

        void advanceAndUpload(TextureManager manager, boolean advanceTick) {
            int count = spec.frameIndices.length;
            if (count == 0 || frames.length == 0) {
                return;
            }
            if (advanceTick) {
                tickInFrame++;
                int limit = Math.max(1, spec.frameDurations[stepIndex]);
                if (tickInFrame >= limit) {
                    tickInFrame = 0;
                    stepIndex = (stepIndex + 1) % count;
                }
            }
            int curFrame = Math.clamp(spec.frameIndices[stepIndex], 0, frames.length - 1);
            int duration = Math.max(1, spec.frameDurations[stepIndex]);
            boolean doInterp = spec.interpolate && duration > 1 && workFrame != null
                    && (spec.interpolateSkip <= 0 || tickInFrame % (spec.interpolateSkip + 1) == 0);
            int nextFrame = frames.length > 1 ? Math.clamp(spec.frameIndices[(stepIndex + 1) % count], 0, frames.length - 1) : curFrame;

            int stateKey = doInterp && curFrame != nextFrame
                    ? ((stepIndex << 16) | (tickInFrame & 0xFFFF))
                    : (0x40000000 | curFrame);
            if (stateKey == uploadedKey) {
                return;
            }

            TextureResources target = resolveTarget(manager);
            if (target == null) {
                return;
            }
            int texW = target.texture().getWidth(0);
            int texH = target.texture().getHeight(0);
            if (spec.dstX < 0 || spec.dstY < 0 || spec.dstX + spec.width > texW || spec.dstY + spec.height > texH) {
                return;
            }

            NativeImage toWrite;
            if (doInterp && curFrame != nextFrame) {
                double alpha = 1.0 - (double) tickInFrame / (double) duration;
                blendFrames(frames[curFrame], frames[nextFrame], workFrame, alpha);
                toWrite = workFrame;
            } else {
                toWrite = frames[curFrame];
            }
            CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
            toWrite.writeToGpuTexture(encoder, target.texture(), 0, 0, spec.dstX, spec.dstY);
            uploadedKey = stateKey;
        }

        private TextureResources resolveTarget(TextureManager manager) {
            if (spec.ownsFullSheet) {
                if (ownedResources == null) {
                    AddressMode addr = spec.clamp ? AddressMode.CLAMP_TO_EDGE : AddressMode.REPEAT;
                    FilterMode filter = spec.blur ? FilterMode.LINEAR : FilterMode.NEAREST;
                    GpuSampler sampler = RenderSystem.getSamplerCache().getSampler(addr, addr, filter, filter, false);
                    ownedResources = TextureResources.from2dImage(spec.targetPhysical::toString, frames[0], sampler);
                    manager.registerProvider(spec.targetPhysical, new ExternalTextureProvider(ownedResources));
                }
                return ownedResources;
            }
            TextureHandle handle = manager.getTexture(spec.targetPhysical);
            return handle instanceof TextureResources tr ? tr : null;
        }

        private static void blendFrames(NativeImage a, NativeImage b, NativeImage out, double weightA) {
            int w = out.getWidth();
            int h = out.getHeight();
            int wa = Math.clamp((int) Math.round(weightA * 256.0), 0, 256);
            int wb = 256 - wa;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int ca = a.getPixel(x, y);
                    int cb = b.getPixel(x, y);
                    int aa = (ca >>> 24) & 0xFF;
                    int ab = (cb >>> 24) & 0xFF;
                    int ra = (ca >>> 16) & 0xFF;
                    int rb = (cb >>> 16) & 0xFF;
                    int ga = (ca >>> 8) & 0xFF;
                    int gb = (cb >>> 8) & 0xFF;
                    int ba = ca & 0xFF;
                    int bb = cb & 0xFF;
                    int ao = (aa * wa + ab * wb) >> 8;
                    int ro = (ra * wa + rb * wb) >> 8;
                    int go = (ga * wa + gb * wb) >> 8;
                    int bo = (ba * wa + bb * wb) >> 8;
                    out.setPixel(x, y, (ao << 24) | (ro << 16) | (go << 8) | bo);
                }
            }
        }

        @Override
        public void close() {
            for (NativeImage frame : frames) {
                frame.close();
            }
            if (workFrame != null) {
                workFrame.close();
            }
            if (ownedResources != null) {
                try {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc != null && mc.getTextureManager() != null) {
                        mc.getTextureManager().release(spec.targetPhysical);
                    }
                } catch (Throwable ignored) {
                }
                ownedResources.close();
                ownedResources = null;
            }
        }
    }

    private static final List<ActiveAnim> ACTIVE = new ArrayList<>();

    private PrTextureAnims() {
    }

    public static Data prepare(PrResources res) {
        List<Spec> specs = new ArrayList<>();
        Set<Identifier> explicitTargets = new HashSet<>();

        // 1. Classic optifine/anim/**.properties (plus mcpatcher/anim and citresewn/anim aliases)
        for (Map.Entry<Identifier, Resource> e : res.list("anim", ".properties").entrySet()) {
            res.properties(e.getKey(), e.getValue()).ifPresent(p -> {
                Spec spec = parseAnimProperties(res, p);
                if (spec != null) {
                    specs.add(spec);
                    explicitTargets.add(spec.targetPhysical);
                }
            });
        }

        // 2. Modern .png.mcmeta strip animations on non-atlas CIT armor and elytra textures (and their _e counterparts)
        Set<Identifier> armorCandidates = collectCitEquipmentTextures(res, res.emissiveSuffix());
        for (Identifier physical : armorCandidates) {
            if (explicitTargets.contains(physical)) {
                continue;
            }
            Spec mcmetaSpec = parseMcmetaEquipmentStrip(res, physical);
            if (mcmetaSpec != null) {
                specs.add(mcmetaSpec);
                explicitTargets.add(physical);
            }
        }

        return specs.isEmpty() ? Data.EMPTY : new Data(List.copyOf(specs));
    }

    private static Spec parseAnimProperties(PrResources res, PrProperties p) {
        String fromText = p.get("from");
        String toText = p.get("to");
        if (fromText == null || toText == null) {
            return null;
        }
        Identifier fromLoc = PrPaths.resolveSibling(fromText, p.location());
        Identifier toLoc = PrPaths.resolveSibling(toText, p.location());
        if (fromLoc == null || toLoc == null) {
            return null;
        }
        Optional<Resource> fromRes = res.find(fromLoc);
        Optional<Identifier> toPhys = res.physicalLocation(toLoc);
        if (fromRes.isEmpty() || toPhys.isEmpty()) {
            return null;
        }
        int x = p.getInt("x", 0);
        int y = p.getInt("y", 0);
        int w = p.getInt("w", 0);
        int h = p.getInt("h", 0);
        if (w <= 0 || h <= 0) {
            return null;
        }
        byte[] bytes;
        int stripW;
        int stripH;
        try (InputStream in = fromRes.get().open()) {
            bytes = in.readAllBytes();
        } catch (IOException ex) {
            return null;
        }
        try (NativeImage probe = NativeImage.read(bytes)) {
            stripW = probe.getWidth();
            stripH = probe.getHeight();
        } catch (IOException ex) {
            return null;
        }
        if (stripW < w || stripH < h) {
            return null;
        }
        int rawFrames = stripH / h;
        if (rawFrames <= 0) {
            return null;
        }
        int defaultDuration = Math.max(1, p.getInt("duration", 1));
        Map<Integer, Integer> tileMap = new HashMap<>();
        p.withPrefix("tile.").forEach((k, v) -> {
            int idx = PrProperties.parseInt(k, -1);
            int frame = PrProperties.parseInt(v, -1);
            if (idx >= 0 && frame >= 0) {
                tileMap.put(idx, frame);
            }
        });
        Map<Integer, Integer> durMap = new HashMap<>();
        p.withPrefix("duration.").forEach((k, v) -> {
            int idx = PrProperties.parseInt(k, -1);
            int d = PrProperties.parseInt(v, -1);
            if (idx >= 0 && d > 0) {
                durMap.put(idx, d);
            }
        });
        int stepCount = tileMap.isEmpty() && durMap.isEmpty()
                ? rawFrames
                : Math.max(
                        tileMap.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1,
                        durMap.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1);
        if (stepCount <= 0) {
            stepCount = rawFrames;
        }
        int[] indices = new int[stepCount];
        int[] durations = new int[stepCount];
        for (int i = 0; i < stepCount; i++) {
            indices[i] = Math.clamp(tileMap.getOrDefault(i, i % rawFrames), 0, rawFrames - 1);
            durations[i] = Math.max(1, durMap.getOrDefault(i, defaultDuration));
        }
        boolean interpolate = p.getBool("interpolate", false);
        int skip = p.getInt("skip", 0);
        return new Spec(fromLoc, toPhys.get(), x, y, w, h, indices, durations, interpolate, skip, false, false, false, bytes);
    }

    private static Set<Identifier> collectCitEquipmentTextures(PrResources res, String emissiveSuffix) {
        Set<Identifier> out = new HashSet<>();
        for (PrResources.Entry e : res.listAll("cit", ".properties")) {
            Optional<PrProperties> parsed = res.properties(e);
            if (parsed.isEmpty()) {
                continue;
            }
            PrProperties p = parsed.get();
            String type = p.get("type");
            if (!"armor".equals(type) && !"elytra".equals(type)) {
                continue;
            }
            List<String> rawPaths = new ArrayList<>(p.withPrefix("texture.").values());
            String main = p.get("texture");
            if (main != null) {
                rawPaths.add(main);
            }
            for (String raw : rawPaths) {
                String clean = PrPaths.stripExtension(raw.trim(), ".png");
                Identifier loc = PrPaths.resolveSibling(clean + ".png", p.location());
                if (loc == null) {
                    continue;
                }
                res.physicalLocation(loc).ifPresent(phys -> {
                    out.add(phys);
                    if (emissiveSuffix != null && phys.getPath().endsWith(".png")) {
                        String pp = phys.getPath();
                        Identifier em = phys.withPath(pp.substring(0, pp.length() - 4) + emissiveSuffix + ".png");
                        if (res.manager().getResource(em).isPresent()) {
                            out.add(em);
                        }
                    }
                });
            }
        }
        return out;
    }

    private static Spec parseMcmetaEquipmentStrip(PrResources res, Identifier physical) {
        Optional<Resource> found = res.manager().getResource(physical);
        if (found.isEmpty()) {
            return null;
        }
        Resource resource = found.get();
        AnimationMetadataSection anim;
        TextureMetadataSection texMeta;
        try {
            Optional<AnimationMetadataSection> opt = resource.metadata().getSection(AnimationMetadataSection.TYPE);
            if (opt.isEmpty()) {
                return null;
            }
            anim = opt.get();
            texMeta = resource.metadata().getSection(TextureMetadataSection.TYPE).orElse(null);
        } catch (IOException ex) {
            return null;
        }
        byte[] bytes;
        int stripW;
        int stripH;
        try (InputStream in = resource.open()) {
            bytes = in.readAllBytes();
        } catch (IOException ex) {
            return null;
        }
        try (NativeImage probe = NativeImage.read(bytes)) {
            stripW = probe.getWidth();
            stripH = probe.getHeight();
        } catch (IOException ex) {
            return null;
        }
        int frameW = anim.frameWidth().orElse(stripW);
        int frameH;
        if (anim.frameHeight().isPresent()) {
            frameH = anim.frameHeight().get();
        } else if (stripW >= 2 && stripH > (stripW / 2) && stripH % (stripW / 2) == 0) {
            // Nobody ever writes "height": 32 in armor .mcmeta files; they just stack 64x32 sheets and pray we guess 2:1.
            frameH = stripW / 2;
        } else {
            frameH = stripW;
        }
        if (frameW <= 0 || frameH <= 0 || stripW < frameW || stripH <= frameH) {
            return null;
        }
        int rawFrames = stripH / frameH;
        if (rawFrames <= 1) {
            return null;
        }
        int defaultTime = Math.max(1, anim.defaultFrameTime());
        int[] indices;
        int[] durations;
        if (anim.frames().isPresent() && !anim.frames().get().isEmpty()) {
            List<AnimationFrame> list = anim.frames().get();
            indices = new int[list.size()];
            durations = new int[list.size()];
            for (int i = 0; i < list.size(); i++) {
                indices[i] = Math.clamp(list.get(i).index(), 0, rawFrames - 1);
                durations[i] = Math.max(1, list.get(i).timeOr(defaultTime));
            }
        } else {
            indices = new int[rawFrames];
            durations = new int[rawFrames];
            for (int i = 0; i < rawFrames; i++) {
                indices[i] = i;
                durations[i] = defaultTime;
            }
        }
        boolean blur = texMeta != null && texMeta.blur();
        boolean clamp = texMeta != null && texMeta.clamp();
        return new Spec(physical, physical, 0, 0, frameW, frameH, indices, durations,
                anim.interpolatedFrames(), 0, true, blur, clamp, bytes);
    }

    public static void apply(Data prepared) {
        clear();
        if (prepared == null || prepared.specs().isEmpty()) {
            return;
        }
        for (Spec spec : prepared.specs()) {
            try (NativeImage strip = NativeImage.read(spec.stripPngBytes)) {
                int rawFrames = strip.getHeight() / spec.height;
                if (rawFrames <= 0) {
                    continue;
                }
                NativeImage[] frames = new NativeImage[rawFrames];
                for (int i = 0; i < rawFrames; i++) {
                    NativeImage slice = new NativeImage(spec.width, spec.height, false);
                    int yOff = i * spec.height;
                    for (int y = 0; y < spec.height; y++) {
                        for (int x = 0; x < spec.width; x++) {
                            slice.setPixel(x, y, strip.getPixel(x, yOff + y));
                        }
                    }
                    frames[i] = slice;
                }
                NativeImage work = spec.interpolate ? new NativeImage(spec.width, spec.height, false) : null;
                ACTIVE.add(new ActiveAnim(spec, frames, work));
            } catch (Exception ex) {
                Pryzma.LOGGER.warn("Custom animation {}: {}", spec.sourceLogical, ex.getMessage());
            }
        }
        uploadCurrent(false);
        if (!ACTIVE.isEmpty()) {
            Pryzma.LOGGER.info("Custom animations: {} active strip(s)", ACTIVE.size());
        }
    }

    public static void onClientTick() {
        if (ACTIVE.isEmpty() || !PryzmaConfig.prAnimatedTextures) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.isPaused()) {
            return;
        }
        uploadCurrent(true);
    }

    private static void uploadCurrent(boolean advanceTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            return;
        }
        TextureManager tm = mc.getTextureManager();
        for (ActiveAnim anim : ACTIVE) {
            try {
                anim.advanceAndUpload(tm, advanceTick);
            } catch (Exception ex) {
                Pryzma.LOGGER.debug("Custom animation upload skipped for {}: {}", anim.spec.targetPhysical, ex.toString());
            }
        }
    }

    public static void clear() {
        for (ActiveAnim anim : ACTIVE) {
            anim.close();
        }
        ACTIVE.clear();
    }
}
