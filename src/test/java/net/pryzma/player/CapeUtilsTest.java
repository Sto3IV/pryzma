package net.pryzma.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.mojang.authlib.GameProfile;

import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import net.pryzma.PryzmaConfig;

class CapeUtilsTest {
    private static final ClientAsset.Texture BODY = new ClientAsset.ResourceTexture(
            Identifier.withDefaultNamespace("entity/player/wide/steve"));
    private static final ClientAsset.Texture MOJANG_CAPE = new ClientAsset.ResourceTexture(
            Identifier.withDefaultNamespace("entity/cape/migrator"));
    private static final ClientAsset.Texture OF_CAPE = new ClientAsset.DownloadedTexture(
            Identifier.fromNamespaceAndPath("pryzma", "optifine_cape/test"),
            "http://s.optifine.net/capes/Steve.png");

    @BeforeEach
    void setUp() {
        PryzmaConfig.prShowCapes = true;
        CapeUtils.CAPE_CACHE.clear();
        CapeUtils.CAPE_GENERATION.clear();
        CapeUtils.NO_CAPE_PLAYERS.clear();
        CapeUtils.PENDING_REQUESTS.clear();
    }

    @Test
    void patchSkinPrioritizesOptiFineCapeOverMojangCapeWhenEnabled() {
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "Steve");
        CapeUtils.CAPE_CACHE.put(uuid, OF_CAPE);

        PlayerSkin original = new PlayerSkin(BODY, MOJANG_CAPE, null, PlayerModelType.WIDE, true);

        PlayerSkin patched = CapeUtils.patchPlayerSkin(profile, original);
        assertEquals(OF_CAPE, patched.cape(), "OptiFine cape must take priority over vanilla Mojang cape");
        assertEquals(original.body(), patched.body());
    }

    @Test
    void patchSkinPreservesMojangCapeWhenShowCapesDisabled() {
        PryzmaConfig.prShowCapes = false;
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "Steve");
        CapeUtils.CAPE_CACHE.put(uuid, OF_CAPE);

        PlayerSkin original = new PlayerSkin(BODY, MOJANG_CAPE, null, PlayerModelType.WIDE, true);

        PlayerSkin patched = CapeUtils.patchPlayerSkin(profile, original);
        assertSame(original, patched, "When OptiFine Capes is OFF, original skin with Mojang cape must be preserved");
        assertEquals(MOJANG_CAPE, patched.cape(), "Mojang cape must remain visible");
    }

    @Test
    void patchSkinPreservesMojangCapeWhenNoOptiFineCape() {
        UUID uuid = UUID.randomUUID();
        GameProfile profile = new GameProfile(uuid, "SteveWithoutOFCape");
        CapeUtils.NO_CAPE_PLAYERS.add(uuid);

        PlayerSkin original = new PlayerSkin(BODY, MOJANG_CAPE, null, PlayerModelType.WIDE, true);

        PlayerSkin patched = CapeUtils.patchPlayerSkin(profile, original);
        assertSame(original, patched, "Player without OptiFine cape must keep their vanilla Mojang cape");
        assertEquals(MOJANG_CAPE, patched.cape());
    }

    @Test
    void patchSkinReturnsOriginalWhenProfileNull() {
        PlayerSkin original = new PlayerSkin(BODY, MOJANG_CAPE, null, PlayerModelType.SLIM, true);
        PlayerSkin patched = CapeUtils.patchPlayerSkin(null, original);
        assertSame(original, patched);
    }

    @Test
    void reloadCapeClearsCache() {
        UUID uuid = UUID.randomUUID();
        CapeUtils.CAPE_CACHE.put(uuid, OF_CAPE);
        CapeUtils.reloadCape(uuid);
        assertNull(CapeUtils.getCape(uuid));
    }
}
