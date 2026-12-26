package net.pryzma.gui;

import java.math.BigInteger;
import java.net.URI;
import java.util.Random;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mojang.authlib.exceptions.InvalidCredentialsException;
import com.mojang.blaze3d.Blaze3D;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.pryzma.player.CapeUtils;

/**
 * Screen opened from Skin Customization -> "OptiFine Cape..." for opening the browser cape editor
 * or refreshing the local player's cached OptiFine cape texture.
 */
public final class PrCapeScreen extends Screen {
    private static final Logger LOGGER = LoggerFactory.getLogger("Pryzma");

    private final Screen parent;
    private Component message;
    private long messageHideTimeMs;
    private String linkUrl;
    private Button buttonCopyLink;

    public PrCapeScreen(Screen parent) {
        super(Component.translatable("pr.options.capeOF.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.clearWidgets();
        int row1Y = this.height / 6 + 24;

        this.addRenderableWidget(Button.builder(
                Component.translatable("pr.options.capeOF.openEditor"),
                btn -> this.openCapeEditorAsync())
                .bounds(this.width / 2 - 155, row1Y, 150, 20)
                .build());

        this.addRenderableWidget(Button.builder(
                Component.translatable("pr.options.capeOF.reloadCape"),
                btn -> {
                    this.showMessage(Component.translatable("pr.message.capeOF.reloadCape"), 15000L);
                    if (this.minecraft != null && this.minecraft.player != null) {
                        CapeUtils.reloadCape(this.minecraft.player);
                    }
                })
                .bounds(this.width / 2 - 155 + 160, row1Y, 150, 20)
                .build());

        int row2Y = this.height / 6 + 24 * 4;
        this.buttonCopyLink = Button.builder(
                Component.translatable("pr.options.capeOF.copyEditorLink"),
                btn -> {
                    if (this.linkUrl != null && this.minecraft != null && this.minecraft.keyboardHandler != null) {
                        this.minecraft.keyboardHandler.setClipboard(this.linkUrl);
                        this.showMessage(Component.translatable("pr.options.capeOF.copyEditorLink"), 5000L);
                    }
                })
                .bounds(this.width / 2 - 100, row2Y, 200, 20)
                .build();
        this.buttonCopyLink.visible = this.linkUrl != null;
        this.addRenderableWidget(this.buttonCopyLink);

        int row3Y = Math.min(this.height - 28, this.height / 6 + 24 * 6);
        this.addRenderableWidget(Button.builder(
                CommonComponents.GUI_DONE,
                btn -> this.onClose())
                .bounds(this.width / 2 - 100, row3Y, 200, 20)
                .build());
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private void openCapeEditorAsync() {
        if (this.minecraft == null) {
            return;
        }

        this.showMessage(Component.literal(Component.translatable("pr.options.capeOF.openEditor").getString() + "..."), 15000L);

        String userName = this.minecraft.getUser().getName();
        var profileId = this.minecraft.getGameProfile().id();
        String userId = profileId.toString().replace("-", "");
        String accessToken = this.minecraft.getUser().getAccessToken();

        Util.backgroundExecutor().execute(() -> {
            String serverId = null;
            boolean authOk = false;
            try {
                Random r1 = new Random();
                Random r2 = new Random(System.identityHashCode(new Object()));
                BigInteger random1Bi = new BigInteger(128, r1);
                BigInteger random2Bi = new BigInteger(128, r2);
                BigInteger serverBi = random1Bi.xor(random2Bi);
                serverId = serverBi.toString(16);

                this.minecraft.services().sessionService().joinServer(profileId, accessToken, serverId);
                authOk = true;
            } catch (InvalidCredentialsException e) {
                LOGGER.warn("Mojang authentication failed for cape editor: {}", e.getMessage());
            } catch (Exception e) {
                LOGGER.warn("Mojang session join error for cape editor: {}", e.getMessage());
            }

            final String urlStr = (authOk && serverId != null)
                    ? "https://optifine.net/capeChange?u=" + userId + "&n=" + userName + "&s=" + serverId
                    : "https://optifine.net/capeChange?u=" + userId + "&n=" + userName;

            boolean opened = false;
            try {
                Blaze3D.openUri(new URI(urlStr));
                opened = true;
            } catch (Throwable t) {
                LOGGER.warn("Failed to open OptiFine cape URL directly: {}", t.getMessage());
            }

            final boolean finalOpened = opened;
            if (this.minecraft != null) {
                this.minecraft.execute(() -> {
                    this.setLinkUrl(urlStr);
                    if (finalOpened) {
                        this.showMessage(Component.translatable("pr.message.capeOF.openEditor"), 10000L);
                    } else {
                        if (this.minecraft.keyboardHandler != null) {
                            this.minecraft.keyboardHandler.setClipboard(urlStr);
                        }
                        this.showMessage(Component.translatable("pr.message.capeOF.openEditorError"), 12000L);
                    }
                });
            }
        });
    }

    private void showMessage(Component msg, long timeMs) {
        this.message = msg;
        this.messageHideTimeMs = System.currentTimeMillis() + timeMs;
    }

    public void setLinkUrl(String linkUrl) {
        this.linkUrl = linkUrl;
        if (this.buttonCopyLink != null) {
            this.buttonCopyLink.visible = linkUrl != null;
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(this.font, this.title, this.width / 2, 20, 0xFFFFFFFF);
        if (this.message != null) {
            g.centeredText(this.font, this.message, this.width / 2, this.height / 6 + 60, 0xFFFFFFFF);
            if (System.currentTimeMillis() > this.messageHideTimeMs) {
                this.message = null;
            }
        }
    }
}
