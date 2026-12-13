package net.pryzma.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;

@Mixin(SectionBufferBuilder.class)
public interface SectionBufferBuilderAccessor {
    @Accessor("vertices")
    int pryzma$getVertices();
}
