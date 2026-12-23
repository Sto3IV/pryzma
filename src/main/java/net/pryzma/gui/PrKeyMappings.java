package net.pryzma.gui;

import java.util.List;

import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.pryzma.mixin.KeyMappingCategoryAccessor;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.platform.ShaderForgeHelpers;

/**
 * Unified "Pryzma" keybind category and sort-order keeper: keeps Pryzma controls in slot 2
 * directly beneath Movement and ahead of Miscellaneous (or competing modded categories).
 */
public final class PrKeyMappings {
    public static final Identifier CATEGORY_ID = Identifier.fromNamespaceAndPath("pryzma", "keybinds");
    public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(CATEGORY_ID);

    private PrKeyMappings() {
    }

    // Options.<init> fires RegisterKeyMappingsEvent one line *before* Options.load() runs.
    // Hooking load() meant the shader hotkeys missed registration completely and vanished from Controls.
    // Never trusting constructor ordering from memory again.
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        if (!KeyMappingCategoryAccessor.prGetSortOrder().contains(CATEGORY)) {
            event.registerCategory(CATEGORY);
        }
        PryzmaShaders.ensureKeybindsCreated();
        event.register(PrZoom.KEY);
        ShaderForgeHelpers.KEYLIST.forEach(event::register);
        ShaderForgeHelpers.KEYLIST.clear();
    }

    public static void ensureSecondPosition() {
        ensureSecondPositionIn(KeyMappingCategoryAccessor.prGetSortOrder(), KeyMapping.Category.MOVEMENT, CATEGORY);
    }

    public static <T> void ensureSecondPositionIn(List<T> order, T movementCategory, T pryzmaCategory) {
        int movementIdx = order.indexOf(movementCategory);
        int desiredIdx = movementIdx >= 0 ? movementIdx + 1 : 0;
        if (desiredIdx < order.size() && pryzmaCategory.equals(order.get(desiredIdx))) {
            return;
        }
        // Other mods sometimes cram their category into index 1 during late setup; re-seat ours cleanly right before the list sorts.
        order.remove(pryzmaCategory);
        int refreshedMovementIdx = order.indexOf(movementCategory);
        int insertIdx = refreshedMovementIdx >= 0 ? refreshedMovementIdx + 1 : Math.min(1, order.size());
        order.add(insertIdx, pryzmaCategory);
    }
}
