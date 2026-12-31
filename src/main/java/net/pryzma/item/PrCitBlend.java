package net.pryzma.item;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;

import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;

/**
 * Blend modes of enchantment layers ({@code blend=}), with the RenderPearl blend functions and
 * the colour rule of each CIT enchantment layer blend mode: the layer's strength goes into alpha,
 * into RGB, or into both.
 */
public enum PrCitBlend {
    ALPHA(0x0302, 0x0303, new BlendFunction(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA), Strength.ALPHA),
    ADD(0x0302, 1, new BlendFunction(BlendFactor.SRC_ALPHA, BlendFactor.ONE), Strength.ALPHA),
    GLINT(0x0300, 1, new BlendFunction(BlendFactor.SRC_COLOR, BlendFactor.ONE), Strength.RGB),
    SUBTRACT(0x0307, 0, new BlendFunction(BlendFactor.ONE_MINUS_DST_COLOR, BlendFactor.ZERO), Strength.RGB),
    MULTIPLY(0x0306, 0x0303, new BlendFunction(BlendFactor.DST_COLOR, BlendFactor.ONE_MINUS_SRC_ALPHA), Strength.RGBA),
    DODGE(1, 1, new BlendFunction(BlendFactor.ONE, BlendFactor.ONE), Strength.RGB),
    BURN(0, 0x0301, new BlendFunction(BlendFactor.ZERO, BlendFactor.ONE_MINUS_SRC_COLOR), Strength.RGB),
    SCREEN(1, 0x0301, new BlendFunction(BlendFactor.ONE, BlendFactor.ONE_MINUS_SRC_COLOR), Strength.RGB),
    OVERLAY(0x0306, 0x0300, new BlendFunction(BlendFactor.DST_COLOR, BlendFactor.SRC_COLOR), Strength.RGB),
    REPLACE(-1, -1, null, Strength.ALPHA);

    private enum Strength {
        ALPHA, RGB, RGBA
    }

    /** GL source and destination factors; {@code -1} for REPLACE, which draws without blending. */
    final int src;
    final int dst;
    private final BlendFunction blendFunction;
    private final Strength strength;
    private RenderPipeline pipeline;

    PrCitBlend(int src, int dst, BlendFunction blendFunction, Strength strength) {
        this.src = src;
        this.dst = dst;
        this.blendFunction = blendFunction;
        this.strength = strength;
    }

    RenderPipeline pipeline() {
        return pipeline;
    }

    /** The shader colour that draws a layer at {@code strength} (0..1). */
    float[] color(float strength) {
        return switch (this.strength) {
            case ALPHA -> new float[] {1.0F, 1.0F, 1.0F, strength};
            case RGB -> new float[] {strength, strength, strength, 1.0F};
            case RGBA -> new float[] {strength, strength, strength, strength};
        };
    }

    public static void registerPipelines(RegisterRenderPipelinesEvent event) {
        DepthStencilState equalDepth = new DepthStencilState(CompareOp.EQUAL, false);
        for (PrCitBlend blend : values()) {
            ColorTargetState colorTarget = blend.blendFunction != null
                    ? new ColorTargetState(Optional.of(blend.blendFunction), 15)
                    : ColorTargetState.DEFAULT;
            RenderPipeline p = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                    .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                    .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                    .withLocation(Identifier.fromNamespaceAndPath("pryzma",
                            "pipeline/cit_glint_" + blend.name().toLowerCase(Locale.ROOT)))
                    .withVertexShader("core/position_tex_color")
                    .withFragmentShader("core/position_tex_color")
                    .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                    .withCull(false)
                    .withColorTargetState(colorTarget)
                    .withDepthStencilState(equalDepth)
                    .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                    .withPrimitiveTopology(PrimitiveTopology.QUADS)
                    .build();
            blend.pipeline = p;
            event.registerStaticPipeline(p, RenderPassLayouts.COLOR_DEPTH, RenderPassLayouts.COLOR_ONLY);
        }
    }

    /** Blend mode parser: missing or unknown means {@code add}. */
    static PrCitBlend parse(String text, Consumer<String> warn) {
        if (text == null) {
            return ADD;
        }
        String s = text.trim().toLowerCase(Locale.ROOT);
        for (PrCitBlend blend : values()) {
            if (blend.name().toLowerCase(Locale.ROOT).equals(s)) {
                return blend;
            }
        }
        warn.accept("Unknown blend: " + text);
        return ADD;
    }
}
