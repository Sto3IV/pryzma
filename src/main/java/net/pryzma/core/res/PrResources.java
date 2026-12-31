package net.pryzma.core.res;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.pryzma.Pryzma;

/**
 * Read access to classic resource-pack resources for one resource reload.
 *
 * <p>{@code optifine/}, {@code citresewn/} and {@code mcpatcher/} form one logical tree. When
 * multiple spellings of a path exist, the resource from the higher priority pack wins; inside a
 * single pack {@code optifine/} wins. Callers always see the logical {@code optifine/} location.
 *
 * <p>Parsed properties and images are cached for the lifetime of the instance, which is one
 * reload. Instances are safe to share between the reload worker threads.
 */
public final class PrResources {
    private static final Identifier[] EMISSIVE_PROPERTIES = {
            Identifier.withDefaultNamespace(PrPaths.OPTIFINE + "emissive.properties"),
            Identifier.withDefaultNamespace("textures/emissive.properties"),
            Identifier.withDefaultNamespace("textures/entity/emissive.properties"),
            Identifier.withDefaultNamespace("textures/item/emissive.properties"),
            Identifier.withDefaultNamespace("textures/block/emissive.properties")
    };

    /** A winning resource and the location it was actually read from. */
    private record Found(Identifier physical, Resource resource) {
    }

    private final ResourceManager manager;
    private final Map<String, Integer> packOrder;
    private final Map<Identifier, Optional<Found>> found = new ConcurrentHashMap<>();
    private final Map<Identifier, Optional<PrProperties>> properties = new ConcurrentHashMap<>();
    private final Map<Identifier, Optional<PrImage>> images = new ConcurrentHashMap<>();

    public PrResources(ResourceManager manager) {
        this.manager = manager;
        Map<String, Integer> order = new HashMap<>();
        int index = 0;
        for (PackResources pack : (Iterable<PackResources>) manager.listPacks()::iterator) {
            order.put(pack.packId(), index++);
        }
        this.packOrder = order;
    }

    public ResourceManager manager() {
        return manager;
    }

    /** Pack priority of a resource: larger wins. Unknown packs sort lowest. */
    public int priority(Resource resource) {
        return packOrder.getOrDefault(resource.sourcePackId(), -1);
    }

    /**
     * The winning resource for {@code location}. {@code optifine/} locations also consider the
     * {@code mcpatcher/} spelling; any other location is a plain lookup.
     */
    public Optional<Resource> find(Identifier location) {
        return found(location).map(Found::resource);
    }

    /**
     * Where the winning resource for {@code location} physically lives: the {@code optifine/} or
     * {@code mcpatcher/} spelling. Needed when vanilla code (texture loading) reads it by location.
     */
    public Optional<Identifier> physicalLocation(Identifier location) {
        return found(location).map(Found::physical);
    }

    private Optional<Found> found(Identifier location) {
        return found.computeIfAbsent(PrPaths.logical(location), this::lookup);
    }

    private Optional<Found> lookup(Identifier logical) {
        Found winner = manager.getResource(logical).map(r -> new Found(logical, r)).orElse(null);
        for (Identifier alias : new Identifier[] {PrPaths.citresewnAlias(logical), PrPaths.mcpatcherAlias(logical)}) {
            if (alias == null) {
                continue;
            }
            Optional<Resource> candidate = manager.getResource(alias);
            if (candidate.isPresent() && (winner == null || priority(candidate.get()) > priority(winner.resource()))) {
                winner = new Found(alias, candidate.get());
            }
        }
        return Optional.ofNullable(winner);
    }

    public boolean exists(Identifier location) {
        return find(location).isPresent();
    }

    /**
     * Every logical resource below {@code optifine/<dir>}, {@code citresewn/<dir>} or
     * {@code mcpatcher/<dir>} whose path ends with {@code suffix}, in any namespace, sorted by
     * path. Values are the winning resources.
     */
    public SortedMap<Identifier, Resource> list(String dir, String suffix) {
        String sub = stripSlash(dir.isEmpty() || dir.endsWith("/") ? dir : dir + "/");
        Map<Identifier, Found> winners = new HashMap<>();
        for (String root : new String[] {PrPaths.OPTIFINE, PrPaths.CITRESEWN, PrPaths.MCPATCHER}) {
            manager.listResources(root + sub, loc -> loc.getPath().endsWith(suffix))
                    .forEach((loc, res) -> {
                        Identifier logical = PrPaths.logical(loc);
                        Found current = winners.get(logical);
                        if (current == null || priority(res) > priority(current.resource())) {
                            winners.put(logical, new Found(loc, res));
                        }
                    });
        }
        SortedMap<Identifier, Resource> out = new TreeMap<>();
        for (Map.Entry<Identifier, Found> e : winners.entrySet()) {
            found.putIfAbsent(e.getKey(), Optional.of(e.getValue()));
            out.put(e.getKey(), e.getValue().resource());
        }
        return Collections.unmodifiableSortedMap(out);
    }

    /** One copy of a logical resource, as provided by one pack. */
    public record Entry(Identifier location, Resource resource, int priority) {
    }

    /**
     * Every copy of every logical resource below {@code optifine/<dir>}, {@code citresewn/<dir>}
     * and {@code mcpatcher/<dir>}: one entry per pack that provides it, highest priority pack
     * first, then by path. This is highest-priority-pack-first loading order, where a lower pack's
     * file still applies wherever the higher pack's file of the same name does not.
     */
    public List<Entry> listAll(String dir, String suffix) {
        String sub = stripSlash(dir.isEmpty() || dir.endsWith("/") ? dir : dir + "/");
        List<Entry> entries = new ArrayList<>();
        for (String root : new String[] {PrPaths.OPTIFINE, PrPaths.CITRESEWN, PrPaths.MCPATCHER}) {
            manager.listResourceStacks(root + sub, loc -> loc.getPath().endsWith(suffix)).forEach((loc, stack) -> {
                Identifier logical = PrPaths.logical(loc);
                for (Resource r : stack) {
                    entries.add(new Entry(logical, r, priority(r)));
                }
            });
        }
        entries.sort(Comparator.comparingInt(Entry::priority).reversed().thenComparing(Entry::location));
        return entries;
    }

    /** The parsed properties file at {@code location}, cached. */
    public Optional<PrProperties> properties(Identifier location) {
        Identifier logical = PrPaths.logical(location);
        return properties.computeIfAbsent(logical, loc -> find(loc).flatMap(res -> readProperties(loc, res)));
    }

    /** Parses {@code resource} as the properties file at logical {@code location}, cached. */
    public Optional<PrProperties> properties(Identifier location, Resource resource) {
        Identifier logical = PrPaths.logical(location);
        return properties.computeIfAbsent(logical, loc -> readProperties(loc, resource));
    }

    /** Parses one specific copy of a file (see {@link #listAll}); not cached. */
    public Optional<PrProperties> properties(Entry entry) {
        return readProperties(entry.location(), entry.resource());
    }

    /** Configured {@code suffix.emissive} from {@code emissive.properties}, or {@code null} when absent or blank. */
    public String emissiveSuffix() {
        for (Identifier loc : EMISSIVE_PROPERTIES) {
            Optional<String> found = properties(loc)
                    .map(p -> p.get("suffix.emissive"))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty());
            if (found.isPresent()) {
                return found.get();
            }
        }
        return null;
    }

    /** The decoded image at {@code location}, cached. */
    public Optional<PrImage> image(Identifier location) {
        Identifier logical = PrPaths.logical(location);
        return images.computeIfAbsent(logical, loc -> find(loc).flatMap(res -> readImage(loc, res)));
    }

    private static Optional<PrProperties> readProperties(Identifier logical, Resource resource) {
        try (InputStream in = resource.open()) {
            return Optional.of(PrProperties.parse(logical, decode(in.readAllBytes())));
        } catch (IOException | IllegalArgumentException e) {
            Pryzma.LOGGER.warn("Cannot read {} from {}: {}", logical, resource.sourcePackId(), e.toString());
            return Optional.empty();
        }
    }

    private static Optional<PrImage> readImage(Identifier logical, Resource resource) {
        try (InputStream in = resource.open()) {
            return Optional.of(PrImage.read(in));
        } catch (IOException | IllegalArgumentException e) {
            Pryzma.LOGGER.warn("Cannot read image {} from {}: {}", logical, resource.sourcePackId(), e.toString());
            return Optional.empty();
        }
    }

    /**
     * Text of a properties file: UTF-8 when the bytes are valid UTF-8 (every ASCII file is),
     * otherwise ISO-8859-1, the fallback encoding assumed by {@code Properties.load(InputStream)}.
     * Read strictly as ISO-8859-1, a custom item name written in UTF-8 would never match what the game displays.
     */
    public static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
