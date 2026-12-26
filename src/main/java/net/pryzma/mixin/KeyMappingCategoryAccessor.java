package net.pryzma.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.KeyMapping;

@Mixin(KeyMapping.Category.class)
public interface KeyMappingCategoryAccessor {
    @Accessor("SORT_ORDER")
    static List<KeyMapping.Category> prGetSortOrder() {
        throw new AssertionError();
    }
}
