package net.pryzma.item;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.textures.FilterMode;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.Util;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.pryzma.PryzmaConfig;

/**
 * Custom enchantment layers and glint control for CIT in Minecraft 26.4 (RenderPearl pipeline).
 *
 * <p>Per-layer intensity and {@code r/g/b/a} multipliers travel directly inside vertex colors on
 * {@code POSITION_TEX_COLOR} draws rather than mutating global shader uniforms, so deferred
 * batching across items with different enchantment levels never aliases state.
 */
public final class PrCitGlint {
    private static final float ITEM_GLINT_SCALE = 8.0F;
    private static final float ARMOR_GLINT_SCALE = 0.16F;

    private record TypeKey(PrCitBlend blend, Identifier texture, boolean blur, boolean armor) {
    }

    private static final Map<TypeKey, RenderType> RENDER_TYPES = new ConcurrentHashMap<>();

    /** The layers of one item, each with the level that selected it, and whether the vanilla glint stays. */
    public record Effects(PrCitEntry[] entries, int[] levels, boolean vanilla) {
        public static final Effects NONE = new Effects(new PrCitEntry[0], new int[0], false);
        public static final Effects HIDE = new Effects(new PrCitEntry[0], new int[0], false);

        public boolean isEmpty() {
            return entries.length == 0;
        }

        /** Strength of each layer now: all full when layered, by level when averaged, one at a time when cycling. */
        public float[] strengths(PrCitGlobal global) {
            float[] out = new float[entries.length];
            switch (global.method()) {
                case LAYERED -> Arrays.fill(out, 1.0F);
                case AVERAGE -> {
                    int total = 0;
                    for (int level : levels) {
                        total += Math.max(level, 0);
                    }
                    for (int i = 0; i < out.length; i++) {
                        out[i] = total <= 0 ? 1.0F / out.length : Math.max(levels[i], 0) / (float) total;
                    }
                }
                case CYCLE -> {
                    float total = 0.0F;
                    for (PrCitEntry entry : entries) {
                        total += Math.max(entry.rule.duration, 0.01F);
                    }
                    float t = (Util.getMillis() % (long) Math.max(1.0F, total * 1000.0F)) / 1000.0F;
                    float start = 0.0F;
                    for (int i = 0; i < out.length; i++) {
                        float duration = Math.max(entries[i].rule.duration, 0.01F);
                        if (t >= start && t < start + duration) {
                            float local = t - start;
                            float fade = global.fade();
                            out[i] = fade <= 0.0F ? 1.0F : Math.clamp(Math.min(local, duration - local) / fade, 0.0F, 1.0F);
                        }
                        start += duration;
                    }
                }
            }
            return out;
        }
    }

    /** The item being drawn, set by the item, armor and elytra hooks. */
    public static ItemStack stack;
    private static Effects capturingEffects;

    private PrCitGlint() {
    }

    public static void registerPipelines(RegisterRenderPipelinesEvent event) {
        PrCitBlend.registerPipelines(event);
    }

    /** Attaches resolved CIT glint effects onto {@code state} during model extraction. */
    public static void attachToState(ItemStackRenderState state, ItemStack itemStack) {
        if (!PryzmaConfig.prCustomItems || state == null) {
            return;
        }
        Effects effects = PrCit.effects(itemStack);
        if (state instanceof PrCitItemStateDuck duck) {
            duck.prSetCitEffects(effects);
        }
        if (effects != null) {
            if (!effects.isEmpty()) {
                state.setAnimated();
            }
            state.appendModelIdentityElement(effects);
        }
    }

    public static Effects beginCapture(Effects effects) {
        Effects prev = capturingEffects;
        capturingEffects = effects;
        return prev;
    }

    public static void endCapture(Effects prev) {
        capturingEffects = prev;
    }

    public static Effects currentCapturingEffects() {
        return capturingEffects;
    }

    public static Effects activeArmorEffects(ItemStack itemStack) {
        if (!PryzmaConfig.prCustomItems || itemStack == null || itemStack.isEmpty()) {
            return null;
        }
        return PrCit.effects(itemStack);
    }

    // FeatureRenderDispatcher runs translucentCustomGeometry *before* translucentBlocksAndItems in 26.4,
    // so submitting an EQUAL-depth glint pass there silently draws against empty depth on translucent items.
    // Emitting directly inside ItemFeatureRenderer right after the base quads finally made it behave on New Year's Eve.
    /** Emits custom glint quads immediately after the base item quads inside {@code ItemFeatureRenderer}. */
    public static void emitItemLayers(PoseStack.Pose pose, List<BakedQuad> quads, Effects effects,
            java.util.function.Function<RenderType, VertexConsumer> bufferLookup) {
        if (effects == null || effects.isEmpty() || quads.isEmpty()) {
            return;
        }
        float[] strengths = effects.strengths(PrCit.global());
        Vector3f pos = new Vector3f();
        Matrix4f poseMat = pose.pose();
        for (int i = 0; i < effects.entries.length; i++) {
            float strength = strengths[i];
            if (strength <= 0.001F) {
                continue;
            }
            PrCitEntry entry = effects.entries[i];
            if (entry.plainTexture == null) {
                continue;
            }
            RenderType type = renderType(entry, false);
            if (type == null) {
                continue;
            }
            int color = layerColor(entry.rule, strength);
            UvTransform uv = uvTransform(entry, ITEM_GLINT_SCALE);
            VertexConsumer consumer = bufferLookup.apply(type);
            for (BakedQuad quad : quads) {
                for (int v = 0; v < 4; v++) {
                    Vector3fc p = quad.position(v);
                    poseMat.transformPosition(p, pos);
                    long packedUv = quad.packedUV(v);
                    float rawU = UVPair.unpackU(packedUv);
                    float rawV = UVPair.unpackV(packedUv);
                    consumer.addVertex(pos.x(), pos.y(), pos.z())
                            .setUv(uv.u(rawU, rawV), uv.v(rawU, rawV))
                            .setColor(color);
                }
            }
        }
    }

    /** Submits custom enchantment glint passes over worn armor and elytra models. */
    public static <S> int submitArmorLayers(SubmitNodeCollector collector, int nextOrder, Model<? super S> model,
            S state, PoseStack poseStack, int lightCoords, Effects effects) {
        if (effects == null || effects.isEmpty()) {
            return nextOrder;
        }
        float[] strengths = effects.strengths(PrCit.global());
        for (int i = 0; i < effects.entries.length; i++) {
            float strength = strengths[i];
            if (strength <= 0.001F) {
                continue;
            }
            PrCitEntry entry = effects.entries[i];
            if (entry.plainTexture == null) {
                continue;
            }
            RenderType type = renderType(entry, true);
            if (type == null) {
                continue;
            }
            int color = layerColor(entry.rule, strength);
            UvTransform uv = uvTransform(entry, ARMOR_GLINT_SCALE);
            collector.order(nextOrder++).submitModel(
                    model, state, poseStack, type, lightCoords, OverlayTexture.NO_OVERLAY, color, uv, 0);
        }
        return nextOrder;
    }

    private static RenderType renderType(PrCitEntry entry, boolean armor) {
        PrCitBlend blend = entry.rule.blend != null ? entry.rule.blend : PrCitBlend.ADD;
        if (blend.pipeline() == null) {
            return null;
        }
        TypeKey key = new TypeKey(blend, entry.plainTexture, entry.rule.blur, armor);
        return RENDER_TYPES.computeIfAbsent(key, PrCitGlint::createRenderType);
    }

    private static RenderType createRenderType(TypeKey key) {
        RenderPipeline pipeline = key.blend.pipeline();
        FilterMode filter = key.blur ? FilterMode.LINEAR : FilterMode.NEAREST;
        RenderSetup.RenderSetupBuilder builder = RenderSetup.nonOitBuilder(pipeline)
                .withTexture("Sampler0", key.texture, () -> RenderSystem.getSamplerCache().getRepeat(filter))
                .withForcedSolidModelPhase();
        if (key.armor) {
            builder.setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING);
        }
        String kind = key.armor ? "cit_armor_glint_" : "cit_item_glint_";
        return RenderType.create(kind + key.blend.name().toLowerCase(), builder.createRenderSetup());
    }

    static int layerColor(PrCitRule rule, float strength) {
        PrCitBlend blend = rule.blend != null ? rule.blend : PrCitBlend.ADD;
        float[] c = blend.color(Math.clamp(strength, 0.0F, 1.0F));
        float cr = Math.clamp(c[0] * rule.r, 0.0F, 1.0F);
        float cg = Math.clamp(c[1] * rule.g, 0.0F, 1.0F);
        float cb = Math.clamp(c[2] * rule.b, 0.0F, 1.0F);
        float ca = Math.clamp(c[3] * rule.a, 0.0F, 1.0F);
        return ARGB.colorFromFloat(ca, cr, cg, cb);
    }

    private static UvTransform uvTransform(PrCitEntry entry, float baseScale) {
        double glintOption = 1.0;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.options != null) {
            glintOption = mc.options.glintSpeed().get();
        }
        double speedMul = entry.rule.speed * glintOption * 8.0;
        double millis = Util.getMillis() * speedMul;
        float tx = (float) ((millis % 110000.0) / 110000.0);
        float ty = (float) ((millis % 30000.0) / 30000.0);
        if (tx < 0.0F) {
            tx += 1.0F;
        }
        if (ty < 0.0F) {
            ty += 1.0F;
        }
        float rad = (float) Math.toRadians(entry.rule.rotation);
        float scale = baseScale * (16.0F / Math.max(entry.width, 1));
        float cos = (float) Math.cos(rad) * scale;
        float sin = (float) Math.sin(rad) * scale;
        return new UvTransform(-tx, ty, cos, sin);
    }

    /** 2D affine UV mapper supporting coupled {@code rotation} on both item quads and entity models. */
    private record UvTransform(float tx, float ty, float cos, float sin) implements UvMapping {
        float u(float u, float v) {
            return cos * u - sin * v + tx;
        }

        float v(float u, float v) {
            return sin * u + cos * v + ty;
        }

        @Override
        public float getU(float offset) {
            return cos * offset + tx;
        }

        @Override
        public float getV(float offset) {
            return cos * offset + ty;
        }

        @Override
        public VertexConsumer wrap(VertexConsumer delegate) {
            return new VertexConsumer() {
                @Override
                public VertexConsumer addVertex(float x, float y, float z) {
                    delegate.addVertex(x, y, z);
                    return this;
                }

                @Override
                public VertexConsumer setColor(int r, int g, int b, int a) {
                    delegate.setColor(r, g, b, a);
                    return this;
                }

                @Override
                public VertexConsumer setColor(int color) {
                    delegate.setColor(color);
                    return this;
                }

                @Override
                public VertexConsumer setUv(float u, float v) {
                    delegate.setUv(u(u, v), v(u, v));
                    return this;
                }

                @Override
                public VertexConsumer setUv1(int u, int v) {
                    delegate.setUv1(u, v);
                    return this;
                }

                @Override
                public VertexConsumer setUv2(int u, int v) {
                    delegate.setUv2(u, v);
                    return this;
                }

                @Override
                public VertexConsumer setUv3(float u, float v) {
                    delegate.setUv3(u, v);
                    return this;
                }

                @Override
                public VertexConsumer setNormal(float x, float y, float z) {
                    delegate.setNormal(x, y, z);
                    return this;
                }

                @Override
                public VertexConsumer setLineWidth(float width) {
                    delegate.setLineWidth(width);
                    return this;
                }
            };
        }
    }

    /** Frees the cached render types of the previous resource state. */
    static void release() {
        stack = null;
        capturingEffects = null;
        RENDER_TYPES.clear();
    }
}
