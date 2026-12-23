package net.pryzma.shader.debug;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.pryzma.gui.PrKeyMappings;
import net.pryzma.shader.platform.ShaderPlatformHelpers;
import net.pryzma.shader.shadows.ShadowRenderingState;
import net.pryzma.shader.vertices.ImmediateState;

/**
 * Singleplayer 3D world mesh inspector across both Vulkan and OpenGL backends.
 * Keeps HUD, text, shadow maps, and sky passes intact while switching 3D geometry pipelines to line rasterization.
 */
public final class PrMeshDebug {
    public static final String KEY_ID = "pr.key.mesh_view";
    public static final String SINGLEPLAYER_NOTICE_KEY = "pr.message.mesh_view.singleplayer";

    private static KeyMapping meshViewKey;
    private static boolean renderingVanillaHand;

    private PrMeshDebug() {
    }

    public static synchronized KeyMapping ensureKeyRegistered() {
        if (meshViewKey == null) {
            meshViewKey = ShaderPlatformHelpers.getInstance().registerKeyBinding(new KeyMapping(
                    KEY_ID,
                    InputConstants.Type.KEYBOARD,
                    InputConstants.UNKNOWN.getValue(),
                    PrKeyMappings.CATEGORY,
                    2
            ));
        }
        return meshViewKey;
    }

    public static KeyMapping key() {
        return ensureKeyRegistered();
    }

    public static void pollNotice(Minecraft minecraft) {
        if (meshViewKey != null && meshViewKey.consumeClick()) {
            if (minecraft.player != null && !minecraft.isLocalServer()) {
                minecraft.player.sendSystemMessage(
                        Component.translatable(SINGLEPLAYER_NOTICE_KEY).withStyle(ChatFormatting.YELLOW)
                );
            }
        }
    }

    public static boolean isMeshViewRequested() {
        return meshViewKey != null
                && meshViewKey.isDown()
                && Minecraft.getInstance().isLocalServer()
                && RenderSystem.getDevice().getDeviceInfo().features().wireframeFillMode();
    }

    public static void setRenderingVanillaHand(boolean active) {
        renderingVanillaHand = active;
    }

    // Must guard out shadow passes and non-level phases here: flipping a composite quad or shadow map
    // into line rasterization turns the whole screen into two giant diagonal lines and striped sun acne.
    public static boolean isWorldMeshActive() {
        return (ImmediateState.isRenderingLevel || renderingVanillaHand)
                && !ShadowRenderingState.areShadowsCurrentlyBeingRendered()
                && isMeshViewRequested();
    }
}
