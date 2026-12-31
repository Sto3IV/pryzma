package net.pryzma.core.res;

import java.util.ArrayDeque;
import java.util.Deque;

import net.minecraft.resources.Identifier;

/**
 * Classic resource-pack path resolution rules. Paths inside {@code .properties} files are resolved with
 * {@link #resolve}, which implements the classic resource-pack relative path specification:
 *
 * <ul>
 *   <li>{@code assets/minecraft/x} → {@code x}</li>
 *   <li>{@code ./x} → {@code <base>/x}</li>
 *   <li>{@code ~/x}, {@code /~/x} → {@code optifine/x}</li>
 *   <li>{@code /x} → {@code optifine/x}</li>
 *   <li>anything else is used as written, optionally {@code namespace:}-qualified</li>
 * </ul>
 *
 * {@code mcpatcher/} and {@code citresewn/} are aliases of {@code optifine/}: {@link #logical}
 * folds them so every engine works on one spelling, and {@link PrResources} maps them back when
 * reading.
 */
public final class PrPaths {
    public static final String OPTIFINE = "optifine/";
    public static final String MCPATCHER = "mcpatcher/";
    public static final String CITRESEWN = "citresewn/";

    private PrPaths() {
    }

    public static String resolve(String path, String basePath) {
        path = path.trim().replace('\\', '/');
        if (path.startsWith("assets/minecraft/")) {
            return path.substring("assets/minecraft/".length());
        }
        if (path.startsWith("./")) {
            String rest = path.substring(2);
            String joined = basePath.isEmpty() ? rest : (basePath.endsWith("/") ? basePath + rest : basePath + "/" + rest);
            return normalizeSegments(joined);
        }
        if (path.startsWith("../")) {
            String joined = basePath.isEmpty() ? path : (basePath.endsWith("/") ? basePath + path : basePath + "/" + path);
            return normalizeSegments(joined);
        }
        if (path.startsWith("/~")) {
            path = path.substring(1);
        }
        if (path.startsWith("~/")) {
            return normalizeSegments(OPTIFINE + path.substring(2));
        }
        if (path.startsWith("/")) {
            return normalizeSegments(OPTIFINE + path.substring(1));
        }
        return normalizeSegments(path);
    }

    /** Collapses {@code /./}, {@code /../} and duplicate slashes inside a resource path (preserving any {@code namespace:} prefix). */
    static String normalizeSegments(String path) {
        if (path.indexOf('.') < 0 && !path.contains("//")) {
            return path;
        }
        int colon = path.indexOf(':');
        String prefix = colon >= 0 ? path.substring(0, colon + 1) : "";
        String body = colon >= 0 ? path.substring(colon + 1) : path;
        if (!body.contains("/.") && !body.startsWith("./") && !body.startsWith("../") && !body.contains("//")) {
            return path;
        }
        Deque<String> stack = new ArrayDeque<>();
        for (String seg : body.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                if (!stack.isEmpty()) {
                    stack.removeLast();
                }
            } else {
                stack.addLast(seg);
            }
        }
        return prefix + String.join("/", stack);
    }

    /**
     * Resolves {@code path} relative to {@code base} and builds a location. A {@code namespace:}
     * prefix wins; otherwise the namespace of {@code base} is used. Returns {@code null} for an
     * invalid location.
     */
    public static Identifier resolveLocation(String path, Identifier base) {
        String resolved = resolve(path, parent(base.getPath()));
        int colon = resolved.indexOf(':');
        Identifier loc = colon >= 0
                ? Identifier.tryParse(resolved)
                : Identifier.tryBuild(base.getNamespace(), resolved);
        return loc == null ? null : logical(loc);
    }

    /**
     * Colormap texture path resolution (pack-format specification): like {@link #resolveLocation}, but a bare
     * name that is not rooted in {@code textures/} or {@code optifine/} is taken relative to the
     * properties file.
     */
    public static Identifier resolveSibling(String path, Identifier base) {
        String dir = parent(base.getPath());
        String resolved = resolve(path, dir);
        if (resolved.indexOf(':') < 0 && !resolved.startsWith(dir) && !resolved.startsWith("textures/")
                && !resolved.startsWith(OPTIFINE) && !resolved.startsWith(MCPATCHER)
                && !resolved.startsWith(CITRESEWN)) {
            resolved = dir.isEmpty() ? resolved : dir + "/" + resolved;
        }
        int colon = resolved.indexOf(':');
        Identifier loc = colon >= 0
                ? Identifier.tryParse(resolved)
                : Identifier.tryBuild(base.getNamespace(), resolved);
        return loc == null ? null : logical(loc);
    }

    /** Folds {@code mcpatcher/...} and {@code citresewn/...} onto {@code optifine/...}; other paths are unchanged. */
    public static Identifier logical(Identifier loc) {
        String p = loc.getPath();
        if (p.startsWith(MCPATCHER)) {
            return loc.withPath(OPTIFINE + p.substring(MCPATCHER.length()));
        }
        if (p.startsWith(CITRESEWN)) {
            return loc.withPath(OPTIFINE + p.substring(CITRESEWN.length()));
        }
        return loc;
    }

    public static boolean isOptifine(Identifier loc) {
        return loc.getPath().startsWith(OPTIFINE);
    }

    /** The {@code mcpatcher/} spelling of an {@code optifine/} location, or {@code null}. */
    public static Identifier mcpatcherAlias(Identifier loc) {
        String p = loc.getPath();
        return p.startsWith(OPTIFINE) ? loc.withPath(MCPATCHER + p.substring(OPTIFINE.length())) : null;
    }

    /** The {@code citresewn/} spelling of an {@code optifine/} location, or {@code null}. */
    public static Identifier citresewnAlias(Identifier loc) {
        String p = loc.getPath();
        return p.startsWith(OPTIFINE) ? loc.withPath(CITRESEWN + p.substring(OPTIFINE.length())) : null;
    }

    public static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    public static String baseName(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    public static String withExtension(String path, String ext) {
        return path.endsWith(ext) ? path : path + ext;
    }

    public static String stripExtension(String path, String ext) {
        return path.endsWith(ext) ? path.substring(0, path.length() - ext.length()) : path;
    }
}
