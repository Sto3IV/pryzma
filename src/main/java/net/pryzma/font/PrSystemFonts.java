package net.pryzma.font;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import net.pryzma.Pryzma;

/**
 * Cross-platform discovery of installed OS fonts (Windows, macOS, Linux / XDG) without touching AWT.
 *
 * <p>Families are deduplicated to their best Regular representative so the UI presents a clean list
 * rather than flooding the player with dozens of Condensed Bold Oblique variants.
 */
public final class PrSystemFonts {
    private static volatile List<PrSystemFont> cached;
    private static volatile CompletableFuture<List<PrSystemFont>> loading;

    private PrSystemFonts() {
    }

    /** Starts background discovery if not already cached or in progress. */
    public static CompletableFuture<List<PrSystemFont>> loadAsync() {
        List<PrSystemFont> ready = cached;
        if (ready != null) {
            return CompletableFuture.completedFuture(ready);
        }
        synchronized (PrSystemFonts.class) {
            if (cached != null) {
                return CompletableFuture.completedFuture(cached);
            }
            if (loading == null) {
                loading = CompletableFuture.supplyAsync(() -> {
                    List<PrSystemFont> found = scanSystemDirectories();
                    cached = found;
                    return found;
                });
            }
            return loading;
        }
    }

    /** Returns the cached font list synchronously, scanning immediately on first call if needed. */
    public static List<PrSystemFont> getFonts() {
        List<PrSystemFont> ready = cached;
        if (ready != null) {
            return ready;
        }
        return loadAsync().join();
    }

    /** Looks up an installed system font by its saved family name (case-insensitive). */
    public static PrSystemFont findByFamily(String family) {
        if (family == null || family.isBlank()) {
            return null;
        }
        String needle = family.trim();
        for (PrSystemFont font : getFonts()) {
            if (font.family().equalsIgnoreCase(needle)) {
                return font;
            }
        }
        return null;
    }

    static List<Path> systemFontDirectories() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", "");
        Set<Path> dirs = new LinkedHashSet<>();

        if (os.contains("win")) {
            String windir = System.getenv("WINDIR");
            dirs.add(Path.of(windir != null && !windir.isBlank() ? windir : "C:\\Windows", "Fonts"));
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                dirs.add(Path.of(localAppData, "Microsoft", "Windows", "Fonts"));
            }
        } else if (os.contains("mac") || os.contains("darwin")) {
            dirs.add(Path.of("/System/Library/Fonts"));
            dirs.add(Path.of("/Library/Fonts"));
            if (!home.isBlank()) {
                dirs.add(Path.of(home, "Library", "Fonts"));
            }
        } else {
            // Linux / BSD / SteamOS / Flatpak / NixOS via standard + XDG paths.
            dirs.add(Path.of("/usr/share/fonts"));
            dirs.add(Path.of("/usr/local/share/fonts"));
            String xdgDataHome = System.getenv("XDG_DATA_HOME");
            if (xdgDataHome != null && !xdgDataHome.isBlank()) {
                dirs.add(Path.of(xdgDataHome, "fonts"));
            } else if (!home.isBlank()) {
                dirs.add(Path.of(home, ".local", "share", "fonts"));
            }
            if (!home.isBlank()) {
                dirs.add(Path.of(home, ".fonts"));
            }
            String xdgDataDirs = System.getenv("XDG_DATA_DIRS");
            if (xdgDataDirs != null && !xdgDataDirs.isBlank()) {
                for (String entry : xdgDataDirs.split(":")) {
                    if (!entry.isBlank()) {
                        dirs.add(Path.of(entry.trim(), "fonts"));
                    }
                }
            }
        }

        List<Path> existing = new ArrayList<>();
        for (Path d : dirs) {
            if (Files.isDirectory(d)) {
                existing.add(d);
            }
        }
        return existing;
    }

    static List<PrSystemFont> scanSystemDirectories() {
        return scanDirectories(systemFontDirectories());
    }

    static List<PrSystemFont> scanDirectories(List<Path> directories) {
        long startNs = System.nanoTime();
        Map<String, PrSystemFont> bestByFamily = new HashMap<>();

        for (Path dir : directories) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(dir, 6, FileVisitOption.FOLLOW_LINKS)) {
                walk.filter(Files::isRegularFile)
                        .filter(PrSystemFonts::isFontExtension)
                        .forEach(file -> {
                            for (PrSystemFont face : PrSfntParser.parse(file)) {
                                String key = face.family().toLowerCase(Locale.ROOT);
                                PrSystemFont prev = bestByFamily.get(key);
                                if (prev == null || face.regularRank() < prev.regularRank()) {
                                    bestByFamily.put(key, face);
                                }
                            }
                        });
            } catch (IOException | SecurityException e) {
                Pryzma.LOGGER.debug("Skipping unreadable font directory {}", dir, e);
            }
        }

        List<PrSystemFont> sorted = new ArrayList<>(bestByFamily.values());
        sorted.sort(Comparator.comparing(PrSystemFont::family, String.CASE_INSENSITIVE_ORDER));
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        Pryzma.LOGGER.info("Discovered {} system font families in {} ms", sorted.size(), elapsedMs);
        return List.copyOf(sorted);
    }

    private static boolean isFontExtension(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc") || name.endsWith(".otc");
    }
}
