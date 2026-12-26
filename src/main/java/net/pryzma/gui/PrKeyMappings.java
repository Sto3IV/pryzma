package net.pryzma.gui;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.options.controls.KeyBindsList;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.pryzma.mixin.KeyMappingCategoryAccessor;
import net.pryzma.shader.PryzmaShaders;
import net.pryzma.shader.debug.PrMeshDebug;
import net.pryzma.shader.platform.ShaderForgeHelpers;

/**
 * Unified "Pryzma" keybind category, slot-2 sort-order keeper, and hover tooltip renderer
 * for Pryzma entries on {@link KeyBindsScreen} (compatible with vanilla and Controlling).
 */
public final class PrKeyMappings {
    public static final Identifier CATEGORY_ID = Identifier.fromNamespaceAndPath("pryzma", "keybinds");
    public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(CATEGORY_ID);

    public static final String KEY_ZOOM = "pr.key.zoom";
    public static final String KEY_TOGGLE_SHADERS = "pr.key.toggle_shaders";
    public static final String KEY_MESH_VIEW = PrMeshDebug.KEY_ID;

    private static final Map<Class<?>, Optional<Field>> ENTRY_KEY_FIELDS = new ConcurrentHashMap<>();
    private static WeakReference<KeyBindsScreen> tooltipScreenRef = new WeakReference<>(null);
    private static PrTooltips activeTooltips;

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

    public static void onScreenRenderForeground(ScreenEvent.Render.Foreground event) {
        if (!(event.getScreen() instanceof KeyBindsScreen kbs) || kbs.selectedKey != null) {
            return;
        }
        GuiGraphicsExtractor g = event.getGuiGraphics();
        int mx = event.getMouseX();
        int my = event.getMouseY();
        String keyId = resolveHoveredPryzmaKey(kbs, mx, my);
        tooltipsFor(kbs).renderOverList(g, mx, my, keyId, 38);
    }

    public static String resolveHoveredPryzmaKey(KeyBindsScreen kbs, int mx, int my) {
        for (var child : kbs.children()) {
            if (!(child instanceof KeyBindsList list)) {
                continue;
            }
            if (my < list.getY() || my >= list.getBottom()) {
                return null;
            }
            for (KeyBindsList.Entry entry : list.children()) {
                if (mx < entry.getX() || mx >= entry.getX() + entry.getWidth()
                        || my < entry.getY() || my >= entry.getY() + entry.getHeight()) {
                    continue;
                }
                KeyMapping km = extractKeyMapping(entry);
                if (km == null || !CATEGORY.equals(km.getCategory())) {
                    return null;
                }
                // Yield cleanly when the cursor is over the binding button while a key collision tooltip is active.
                for (var listener : entry.children()) {
                    if (listener instanceof AbstractWidget widget && widget.isMouseOver(mx, my)) {
                        if (hasBindingCollision(km)) {
                            return null;
                        }
                    }
                }
                return km.getName();
            }
        }
        return null;
    }

    private static boolean hasBindingCollision(KeyMapping key) {
        if (key.isUnbound()) {
            return false;
        }
        for (KeyMapping other : net.minecraft.client.Minecraft.getInstance().options.keyMappings) {
            if (other != key && (key.same(other) || other.hasKeyModifierConflict(key))) {
                return true;
            }
        }
        return false;
    }

    private static KeyMapping extractKeyMapping(KeyBindsList.Entry entry) {
        Optional<Field> fieldOpt = ENTRY_KEY_FIELDS.computeIfAbsent(entry.getClass(), cls -> {
            for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    if (KeyMapping.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        return Optional.of(f);
                    }
                }
            }
            return Optional.empty();
        });
        if (fieldOpt.isEmpty()) {
            return null;
        }
        try {
            return (KeyMapping) fieldOpt.get().get(entry);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    private static PrTooltips tooltipsFor(KeyBindsScreen kbs) {
        PrTooltips current = activeTooltips;
        if (current == null || tooltipScreenRef.get() != kbs) {
            current = new PrTooltips(kbs);
            tooltipScreenRef = new WeakReference<>(kbs);
            activeTooltips = current;
        }
        return current;
    }
}
