package net.pryzma.player;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerSkin;
import net.pryzma.Pryzma;
import net.pryzma.PryzmaConfig;

/**
 * Asynchronous OptiFine cape loader and {@link PlayerSkin} patcher.
 * When {@link PryzmaConfig#prShowCapes} is ON, OptiFine capes take priority over vanilla capes;
 * when OFF, no network requests are issued and vanilla Mojang capes remain untouched.
 */
public final class CapeUtils {
    private static final Logger LOGGER = LoggerFactory.getLogger("Pryzma");
    private static final Pattern PATTERN_USERNAME = Pattern.compile("[a-zA-Z0-9_]+");

    static final Map<UUID, ClientAsset.Texture> CAPE_CACHE = new ConcurrentHashMap<>();
    static final Map<UUID, DynamicTexture> CAPE_TEXTURES = new ConcurrentHashMap<>();
    static final Map<UUID, Identifier> CAPE_TEXTURE_LOCS = new ConcurrentHashMap<>();
    static final Map<UUID, Long> CAPE_GENERATION = new ConcurrentHashMap<>();
    static final Set<UUID> PENDING_REQUESTS = ConcurrentHashMap.newKeySet();
    private static final AtomicLong NEXT_GEN = new AtomicLong(1L);
    static final Set<UUID> NO_CAPE_PLAYERS = ConcurrentHashMap.newKeySet();

    private static final ExecutorService CAPE_EXECUTOR = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "Pryzma-Cape-Downloader");
        t.setDaemon(true);
        return t;
    });

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(6))
            .build();

    private CapeUtils() {
    }

    public static void downloadCape(AbstractClientPlayer player) {
        if (player == null) {
            return;
        }
        downloadCape(player.getGameProfile(), null);
    }

    public static void downloadCape(GameProfile profile, Consumer<ClientAsset.Texture> callback) {
        if (profile == null || profile.name() == null || profile.id() == null) {
            return;
        }
        String username = profile.name();
        if (username.isEmpty() || !PATTERN_USERNAME.matcher(username).matches()) {
            return;
        }
        UUID uuid = profile.id();
        ClientAsset.Texture cached = CAPE_CACHE.get(uuid);
        if (cached != null) {
            if (callback != null) {
                callback.accept(cached);
            }
            return;
        }
        if (NO_CAPE_PLAYERS.contains(uuid) || !PENDING_REQUESTS.add(uuid)) {
            return;
        }
        final long gen = NEXT_GEN.getAndIncrement();
        CAPE_GENERATION.put(uuid, gen);

        CAPE_EXECUTOR.submit(() -> {
            boolean handedToMainThread = false;
            try {
                String url = "http://s.optifine.net/capes/" + username + ".png";
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/109.0.0.0 Safari/537.36")
                        .timeout(Duration.ofSeconds(6))
                        .GET()
                        .build();

                HttpResponse<InputStream> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());

                if (CAPE_GENERATION.getOrDefault(uuid, -1L) != gen) {
                    return;
                }

                if (response.statusCode() == 200) {
                    try (InputStream in = response.body()) {
                        NativeImage rawImg = NativeImage.read(in);
                        NativeImage paddedImg = resizeCape(rawImg);
                        Minecraft mc = Minecraft.getInstance();
                        handedToMainThread = true;
                        mc.execute(() -> {
                            boolean registered = false;
                            try {
                                if (CAPE_GENERATION.getOrDefault(uuid, -1L) != gen) {
                                    return;
                                }
                                Identifier loc = Identifier.fromNamespaceAndPath(
                                        Pryzma.MODID, "optifine_cape/" + uuid.toString().replace("-", "") + "_" + gen);
                                // Unlike 26.4's ExternalTextureProvider, 26.3's DynamicTexture adopts paddedImg directly
                                // and frees the native buffer on TextureManager.release() — closing it early will crash native heap.
                                DynamicTexture texture = new DynamicTexture(loc::toString, paddedImg);
                                registered = true;
                                mc.getTextureManager().register(loc, texture);
                                Identifier prevLoc = CAPE_TEXTURE_LOCS.put(uuid, loc);
                                if (prevLoc != null && !prevLoc.equals(loc)) {
                                    mc.getTextureManager().release(prevLoc);
                                }
                                ClientAsset.Texture asset = new ClientAsset.DownloadedTexture(loc, url);
                                CAPE_CACHE.put(uuid, asset);
                                CAPE_TEXTURES.put(uuid, texture);
                                if (callback != null) {
                                    callback.accept(asset);
                                }
                            } catch (Throwable t) {
                                LOGGER.warn("Failed to register OptiFine cape for {}: {}", username, t.getMessage());
                            } finally {
                                if (!registered) {
                                    paddedImg.close();
                                }
                                if (CAPE_GENERATION.getOrDefault(uuid, -1L) == gen) {
                                    PENDING_REQUESTS.remove(uuid);
                                }
                            }
                        });
                    }
                } else {
                    NO_CAPE_PLAYERS.add(uuid);
                }
            } catch (Throwable t) {
                if (CAPE_GENERATION.getOrDefault(uuid, -1L) == gen) {
                    NO_CAPE_PLAYERS.add(uuid);
                }
            } finally {
                if (!handedToMainThread && CAPE_GENERATION.getOrDefault(uuid, -1L) == gen) {
                    PENDING_REQUESTS.remove(uuid);
                }
            }
        });
    }

    /**
     * Pads 46x22 / 92x44 OptiFine cape sheets onto power-of-two 2:1 canvas dimensions (64x32, 128x64, ...)
     * expected by Minecraft's cape UV layout without resampling pixels.
     */
    public static NativeImage resizeCape(NativeImage image) {
        int imageWidth = 64;
        int imageHeight = 32;
        int srcWidth = image.getWidth();
        int srcHeight = image.getHeight();
        if (srcWidth <= 0 || srcHeight <= 0) {
            return image;
        }
        // Remembered mid-refactor that this whole file got left behind in the 2.2.0 branch when we ported to 26.3.
        // Welcome back to 26.4.1, padded 46x22 capes and all.
        while (imageWidth < srcWidth || imageHeight < srcHeight) {
            imageWidth *= 2;
            imageHeight *= 2;
        }
        NativeImage imgNew = new NativeImage(imageWidth, imageHeight, true);
        for (int x = 0; x < srcWidth; x++) {
            for (int y = 0; y < srcHeight; y++) {
                imgNew.setPixel(x, y, image.getPixel(x, y));
            }
        }
        image.close();
        return imgNew;
    }

    public static void reloadCape(AbstractClientPlayer player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getGameProfile().id();
        if (uuid != null) {
            reloadCape(uuid);
            downloadCape(player);
        }
    }

    public static void reloadCape(UUID uuid) {
        if (uuid == null) {
            return;
        }
        CAPE_GENERATION.put(uuid, NEXT_GEN.getAndIncrement());
        CAPE_CACHE.remove(uuid);
        NO_CAPE_PLAYERS.remove(uuid);
        PENDING_REQUESTS.remove(uuid);
    }

    public static ClientAsset.Texture getCape(UUID uuid) {
        return uuid != null ? CAPE_CACHE.get(uuid) : null;
    }

    public static PlayerSkin patchPlayerSkin(GameProfile profile, PlayerSkin original) {
        if (profile == null || original == null || !PryzmaConfig.prShowCapes) {
            return original;
        }
        UUID uuid = profile.id();
        if (uuid == null) {
            return original;
        }
        ClientAsset.Texture ofCape = CAPE_CACHE.get(uuid);
        if (ofCape == null) {
            if (!NO_CAPE_PLAYERS.contains(uuid) && !PENDING_REQUESTS.contains(uuid)) {
                downloadCape(profile, null);
            }
            return original;
        }
        if (ofCape.equals(original.cape())) {
            return original;
        }
        return new PlayerSkin(
                original.body(),
                ofCape,
                original.elytra(),
                original.model(),
                original.secure());
    }
}
