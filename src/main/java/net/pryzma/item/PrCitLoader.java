package net.pryzma.item;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.google.gson.JsonObject;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.pryzma.Pryzma;
import net.pryzma.core.res.PrImage;
import net.pryzma.core.res.PrPaths;
import net.pryzma.core.res.PrProperties;
import net.pryzma.core.res.PrResources;

/**
 * Reads every CIT rule of the current packs with the files it needs: the global settings, the
 * rules in classic pack-format order, the pack-local model JSONs they reach, the item atlas sprites
 * (including any emissive {@code _e} counterparts) of item rules, and the plain textures (and glint
 * widths) of armor, elytra and enchantment rules.
 *
 * <p>Rules come in highest-priority-pack-first order: a file that exists in several packs yields a rule
 * per copy, the higher pack's first, so a lower pack's rule still applies where the higher one
 * does not match.
 */
public final class PrCitLoader {
    /** Everything one reload found. */
    public record Result(PrResources resources, PrCitGlobal global, List<PrCitRule> rules,
            Map<Identifier, JsonObject> models, Map<Identifier, Resource> sprites,
            Map<Identifier, Identifier> emissives,
            Map<Identifier, Identifier> physical, Map<Identifier, Integer> widths) {
        public static final Result EMPTY = new Result(
                null, PrCitGlobal.DEFAULT, List.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

        public Result(PrResources resources, PrCitGlobal global, List<PrCitRule> rules,
                Map<Identifier, JsonObject> models, Map<Identifier, Resource> sprites,
                Map<Identifier, Identifier> physical, Map<Identifier, Integer> widths) {
            this(resources, global, rules, models, sprites, Map.of(), physical, widths);
        }
    }

    private static final Identifier GLOBAL = Identifier.withDefaultNamespace("optifine/cit.properties");
    private static final String[] POTION_TYPES = {"normal", "splash", "linger"};

    private PrCitLoader() {
    }

    public static Result load(ResourceManager manager) {
        PrResources res = new PrResources(manager);
        PrCitGlobal global = res.properties(GLOBAL).map(PrCitGlobal::parse).orElse(PrCitGlobal.DEFAULT);
        String emissiveSuffix = res.emissiveSuffix();
        List<PrCitRule> rules = new ArrayList<>();
        Set<Identifier> written = new HashSet<>();
        for (PrResources.Entry e : res.listAll("cit", ".properties")) {
            written.add(e.location());
            res.properties(e).map(p -> PrCitRule.parse(p, warn(e.location()))).ifPresent(rules::add);
        }
        for (String type : POTION_TYPES) {
            for (PrResources.Entry e : res.listAll("cit/potion/" + type, ".png")) {
                PrProperties p = PrCitPotions.imageRule(e.location(), type);
                // An image with its own properties file is described by that file.
                if (p != null && !written.contains(p.location())) {
                    PrCitRule rule = PrCitRule.parse(p, warn(p.location()));
                    if (rule != null) {
                        rules.add(rule);
                    }
                }
            }
        }
        rules.sort(PrCitRule.ORDER);

        Map<Identifier, JsonObject> models = new HashMap<>();
        Map<Identifier, Resource> sprites = new HashMap<>();
        Map<Identifier, Identifier> emissives = new HashMap<>();
        Map<Identifier, Identifier> physical = new HashMap<>();
        Map<Identifier, Integer> widths = new HashMap<>();
        Deque<Identifier> queue = new ArrayDeque<>();
        for (PrCitRule rule : rules) {
            Consumer<String> warn = warn(rule.location);
            if (rule.type == PrCitRule.Type.ITEM) {
                if (rule.texture != null) {
                    addSprite(res, PrCitRule.spriteOf(rule.texture), rule.texture, emissiveSuffix, sprites, emissives, warn);
                }
                rule.textures.values().forEach(
                        file -> addSprite(res, PrCitRule.spriteOf(file), file, emissiveSuffix, sprites, emissives, warn));
                if (rule.model != null) {
                    queue.add(rule.model);
                }
                queue.addAll(rule.models.values());
                continue;
            }
            List<Identifier> files = new ArrayList<>(rule.textures.values());
            if (rule.texture != null) {
                files.add(rule.texture);
            }
            for (Identifier file : files) {
                res.physicalLocation(file).ifPresentOrElse(p -> physical.put(file, p), () -> warn.accept("File not found: " + file));
                if (rule.type == PrCitRule.Type.ENCHANTMENT) {
                    widths.computeIfAbsent(file, f -> res.image(f).map(PrImage::width).orElse(16));
                }
            }
        }
        Set<Identifier> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            Identifier model = queue.poll();
            if (model.getPath().startsWith("builtin/") || !visited.add(model)) {
                continue;
            }
            boolean local = PrCitModelJson.isLocal(model);
            if (!local && "minecraft".equals(model.getNamespace())
                    && res.find(PrCitModelJson.file(model)).map(r -> "vanilla".equals(r.sourcePackId())).orElse(true)) {
                continue;
            }
            Consumer<String> warn = warn(model);
            JsonObject json = PrCitModelJson.read(res, model, warn);
            if (json == null) {
                if (local) {
                    warn.accept("Model not found");
                }
                continue;
            }
            models.put(model, json);
            queue.addAll(PrCitModelJson.dependencies(json));
            for (Identifier sprite : PrCitModelJson.textures(json)) {
                Identifier file = PrPaths.isOptifine(sprite)
                        ? sprite.withSuffix(".png")
                        : sprite.withPath("textures/" + sprite.getPath() + ".png");
                addSprite(res, sprite, file, emissiveSuffix, sprites, emissives, warn);
            }
        }
        return new Result(res, global, List.copyOf(rules), models, sprites, Map.copyOf(emissives), physical, widths);
    }

    /**
     * Adds a CIT sprite (and its {@code <suffix>.png} emissive counterpart when present) to the item
     * atlas. Sprites under {@code block/} and {@code item/} already live in the vanilla atlases.
     */
    private static void addSprite(PrResources res, Identifier sprite, Identifier file, String emissiveSuffix,
            Map<Identifier, Resource> sprites, Map<Identifier, Identifier> emissives, Consumer<String> warn) {
        String path = sprite.getPath();
        boolean vanillaAtlas = path.startsWith("block/") || path.startsWith("item/");
        if (!vanillaAtlas && !sprites.containsKey(sprite)) {
            OptionalResource found = findResource(res, file);
            if (found.resource != null) {
                sprites.put(sprite, found.resource);
            } else {
                warn.accept("File not found: " + file);
                return;
            }
        }
        if (emissiveSuffix != null && !path.endsWith(emissiveSuffix) && !emissives.containsKey(sprite)) {
            String filePath = file.getPath();
            if (filePath.endsWith(".png")) {
                Identifier emFile = file.withPath(filePath.substring(0, filePath.length() - 4) + emissiveSuffix + ".png");
                OptionalResource emFound = findResource(res, emFile);
                if (emFound.resource != null) {
                    Identifier emSprite = sprite.withPath(path + emissiveSuffix);
                    emissives.put(sprite, emSprite);
                    String emPath = emSprite.getPath();
                    if (!emPath.startsWith("block/") && !emPath.startsWith("item/")) {
                        sprites.putIfAbsent(emSprite, emFound.resource);
                    }
                }
            }
        }
    }

    private record OptionalResource(Resource resource) {
    }

    private static OptionalResource findResource(PrResources res, Identifier file) {
        return new OptionalResource(res.find(file).orElse(null));
    }

    static Consumer<String> warn(Identifier location) {
        return message -> Pryzma.LOGGER.warn("CIT {}: {}", location, message);
    }
}
