package net.pryzma.item;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.pryzma.core.res.PrPaths;
import net.pryzma.core.res.PrResources;

/**
 * CIT model files. A model named by a rule may live beside the properties
 * ({@code optifine/cit/.../x.json}, read as is) or be a regular model ({@code item/x}, read from
 * {@code models/}). Pack-local models refer to their neighbours with pack-relative paths
 * ({@code "parent": "./x"}, {@code "layer0": "./item/x"}); those are resolved here, in the JSON,
 * so the vanilla model code sees ordinary locations.
 */
final class PrCitModelJson {
    private PrCitModelJson() {
    }

    /** Whether the model's JSON lives in the pack's pack {@code optifine/} tree rather than under {@code models/}. */
    static boolean isLocal(Identifier model) {
        return PrPaths.isOptifine(model);
    }

    static Identifier file(Identifier model) {
        return isLocal(model) ? model.withSuffix(".json") : model.withPath("models/" + model.getPath() + ".json");
    }

    /** The model's JSON with pack-relative references resolved; {@code null} when missing or malformed. */
    static JsonObject read(PrResources res, Identifier model, Consumer<String> warn) {
        Optional<Resource> resource = res.find(file(model));
        if (resource.isEmpty()) {
            return null;
        }
        try (InputStream in = resource.get().open()) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            if (text.startsWith("﻿")) {
                text = text.substring(1);
            }
            JsonElement json = parseLenient(text);
            if (!json.isJsonObject()) {
                warn.accept("Model is not a JSON object: " + model);
                return null;
            }
            JsonObject object = json.getAsJsonObject();
            if (isLocal(model)) {
                resolve(object, PrPaths.parent(model.getPath()));
            }
            return object;
        } catch (IOException | RuntimeException e) {
            warn.accept("Cannot read model " + model + ": " + e.getMessage());
            return null;
        }
    }

    /** Rewrites parent, texture and override references relative to {@code dir}. */
    static void resolve(JsonObject json, String dir) {
        if (json.has("parent") && json.get("parent").isJsonPrimitive()) {
            json.addProperty("parent", modelRef(json.get("parent").getAsString(), dir));
        }
        if (json.has("textures") && json.get("textures").isJsonObject()) {
            JsonObject textures = json.getAsJsonObject("textures");
            for (String key : List.copyOf(textures.keySet())) {
                JsonElement value = textures.get(key);
                if (value.isJsonPrimitive() && !value.getAsString().startsWith("#")) {
                    textures.addProperty(key, textureRef(value.getAsString(), dir));
                }
            }
        }
        if (json.has("overrides") && json.get("overrides").isJsonArray()) {
            for (JsonElement o : json.getAsJsonArray("overrides")) {
                if (o.isJsonObject() && o.getAsJsonObject().has("model") && o.getAsJsonObject().get("model").isJsonPrimitive()) {
                    o.getAsJsonObject().addProperty("model", modelRef(o.getAsJsonObject().get("model").getAsString(), dir));
                }
            }
        }
    }

    static JsonElement parseLenient(String text) {
        JsonReader reader = new JsonReader(new StringReader(stripCommentsAndTrailingCommas(text)));
        reader.setStrictness(Strictness.LENIENT);
        return JsonParser.parseReader(reader);
    }

    /**
     * Strips line/block comments outside string literals and trailing commas before {@code }} or
     * {@code ]} so legacy pack JSONs parse cleanly without producing {@code JsonNull} array slots.
     */
    static String stripCommentsAndTrailingCommas(String text) {
        int len = text.length();
        StringBuilder out = new StringBuilder(len);
        boolean inString = false;
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (inString) {
                out.append(c);
                if (c == '\\' && i + 1 < len) {
                    out.append(text.charAt(++i));
                } else if (c == '"') {
                    inString = false;
                }
                i++;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < len && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                        i++;
                    }
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < len && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                        i++;
                    }
                    i = Math.min(len, i + 2);
                    continue;
                }
            }
            if (c == ',') {
                int j = skipWhitespaceAndComments(text, i + 1);
                if (j < len && (text.charAt(j) == '}' || text.charAt(j) == ']')) {
                    i++;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int skipWhitespaceAndComments(String text, int pos) {
        int len = text.length();
        int i = pos;
        while (i < len) {
            char c = text.charAt(i);
            if (c <= ' ') {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < len && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                        i++;
                    }
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < len && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                        i++;
                    }
                    i = Math.min(len, i + 2);
                    continue;
                }
            }
            break;
        }
        return i;
    }

    static String modelRef(String value, String dir) {
        String s = fold(PrPaths.stripExtension(PrPaths.resolve(value, dir), ".json"));
        if (s.indexOf(':') < 0 && s.indexOf('/') < 0) {
            if (s.equals("generated") || s.equals("handheld") || s.equals("handheld_rod")) {
                return "item/" + s;
            }
            return dir.isEmpty() ? s : dir + "/" + s;
        }
        return s;
    }

    /** A texture reference as a block atlas sprite name: no {@code textures/} prefix, no {@code .png}. */
    static String textureRef(String value, String dir) {
        String s = fold(PrPaths.stripExtension(PrPaths.resolve(value, dir), ".png"));
        int colon = s.indexOf(':');
        String path = s.substring(colon + 1);
        return path.startsWith("textures/") ? s.substring(0, colon + 1) + path.substring("textures/".length()) : s;
    }

    /** {@code mcpatcher/} and {@code citresewn/} references fold onto the logical {@code optifine/} tree. */
    private static String fold(String s) {
        int colon = s.indexOf(':');
        String path = s.substring(colon + 1);
        if (path.startsWith(PrPaths.MCPATCHER)) {
            return s.substring(0, colon + 1) + PrPaths.OPTIFINE + path.substring(PrPaths.MCPATCHER.length());
        }
        if (path.startsWith(PrPaths.CITRESEWN)) {
            return s.substring(0, colon + 1) + PrPaths.OPTIFINE + path.substring(PrPaths.CITRESEWN.length());
        }
        return s;
    }

    /** Models a JSON depends on: its parent and its override models. */
    static List<Identifier> dependencies(JsonObject json) {
        List<Identifier> out = new ArrayList<>();
        if (json.has("parent") && json.get("parent").isJsonPrimitive()) {
            add(out, json.get("parent").getAsString());
        }
        if (json.has("overrides") && json.get("overrides").isJsonArray()) {
            for (JsonElement o : json.getAsJsonArray("overrides")) {
                if (o.isJsonObject() && o.getAsJsonObject().has("model") && o.getAsJsonObject().get("model").isJsonPrimitive()) {
                    add(out, o.getAsJsonObject().get("model").getAsString());
                }
            }
        }
        return out;
    }

    /** Sprite names a JSON uses directly (texture variables excluded). */
    static List<Identifier> textures(JsonObject json) {
        List<Identifier> out = new ArrayList<>();
        if (json.has("textures") && json.get("textures").isJsonObject()) {
            for (var e : json.getAsJsonObject("textures").entrySet()) {
                if (e.getValue().isJsonPrimitive() && !e.getValue().getAsString().startsWith("#")) {
                    add(out, e.getValue().getAsString());
                }
            }
        }
        return out;
    }

    private static void add(List<Identifier> out, String id) {
        Identifier location = Identifier.tryParse(id);
        if (location != null) {
            out.add(location);
        }
    }
}
