package net.pryzma.item;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import net.minecraft.client.color.item.ItemTintSource;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.renderer.item.CompositeModel;
import net.minecraft.client.renderer.item.ConditionalItemModel;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.RangeSelectItemModel;
import net.minecraft.client.renderer.item.SelectItemModel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.pryzma.Pryzma;

/**
 * Turns the rules of a reload into the published {@link PrCitIndex} in Minecraft 26.3.
 */
public final class PrCitModels {
    private static final AtomicReference<PrCitLoader.Result> PENDING = new AtomicReference<>(PrCitLoader.Result.EMPTY);
    private static final Map<String, String> LEATHER = Map.of(
            "minecraft:leather_helmet", "leather_helmet",
            "minecraft:leather_chestplate", "leather_chestplate",
            "minecraft:leather_leggings", "leather_leggings",
            "minecraft:leather_boots", "leather_boots");
    private static final Set<String> OVERRIDE_SUB_KEYS = Set.of(
            "bow_standby", "bow_pulling_0", "bow_pulling_1", "bow_pulling_2",
            "crossbow_standby", "crossbow_pulling_0", "crossbow_pulling_1", "crossbow_pulling_2",
            "crossbow_arrow", "crossbow_firework",
            "fishing_rod_uncast", "fishing_rod_cast",
            "shield_blocking", "elytra", "broken_elytra");
    private static volatile PrCitIndex prepared;

    private PrCitModels() {
    }

    static void setPending(PrCitLoader.Result result) {
        PENDING.set(result);
    }

    public static void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        PrCitLoader.Result source = PENDING.getAndSet(PrCitLoader.Result.EMPTY);
        Map<Identifier, ItemModel> itemModels = event.getBakingResult().itemStackModels();
        if (source.rules().isEmpty() || itemModels == null || itemModels.isEmpty()) {
            prepared = new PrCitIndex(Map.of(), Map.of(), source.global(), 0);
            return;
        }
        PrCitBaker baker = new PrCitBaker(source, event, message -> Pryzma.LOGGER.warn("CIT: {}", message));
        prepared = buildWithBaker(source, baker);
    }

    public static void onBakingCompleted(ModelEvent.BakingCompleted event) {
        PrCitIndex next = prepared;
        prepared = null;
        if (next != null) {
            PrCit.publish(next);
        }
    }

    static PrCitIndex build(PrCitLoader.Result source, Map<Identifier, ItemModel> itemModels) {
        if (source.rules().isEmpty() || itemModels == null || itemModels.isEmpty()) {
            return new PrCitIndex(Map.of(), Map.of(), source.global(), 0);
        }
        PrCitBaker baker = new PrCitBaker(source, itemModels, message -> Pryzma.LOGGER.warn("CIT: {}", message));
        return buildWithBaker(source, baker);
    }

    private static PrCitIndex buildWithBaker(PrCitLoader.Result source, PrCitBaker baker) {
        Map<Item, List<PrCitEntry>> items = new IdentityHashMap<>();
        Map<Identifier, List<PrCitEntry>> enchantments = new LinkedHashMap<>();
        List<PrCitEntry> anyEnchantments = new ArrayList<>();
        Set<String> missingItems = new TreeSet<>();
        int count = 0;
        for (PrCitRule rule : source.rules()) {
            Consumer<String> warn = PrCitLoader.warn(rule.location);
            if (rule.type == PrCitRule.Type.ITEM) {
                boolean anyInstalled = false;
                boolean anyDrawn = false;
                for (Identifier id : rule.items) {
                    Optional<Item> item = BuiltInRegistries.ITEM.getOptional(id);
                    if (item.isEmpty()) {
                        missingItems.add(id.toString());
                        continue;
                    }
                    anyInstalled = true;
                    PrCitEntry entry = itemEntry(rule, id, baker);
                    if (entry != null) {
                        items.computeIfAbsent(item.get(), k -> new ArrayList<>()).add(entry);
                        anyDrawn = true;
                    }
                }
                if (anyDrawn) {
                    count++;
                } else if (anyInstalled) {
                    warn.accept("Nothing to draw");
                } else {
                    warn.accept("No items defined");
                }
                continue;
            }
            PrCitEntry entry = plainEntry(rule, source);
            if (entry == null) {
                warn.accept("Nothing to draw");
                continue;
            }
            if (rule.type == PrCitRule.Type.ENCHANTMENT) {
                if (rule.enchantments != null && !rule.enchantments.isEmpty()) {
                    rule.enchantments.forEach(id -> enchantments.computeIfAbsent(id, k -> new ArrayList<>()).add(entry));
                } else {
                    anyEnchantments.add(entry);
                }
                count++;
                continue;
            }
            boolean any = false;
            for (Identifier id : rule.items) {
                Optional<Item> item = BuiltInRegistries.ITEM.getOptional(id);
                if (item.isPresent()) {
                    items.computeIfAbsent(item.get(), k -> new ArrayList<>()).add(entry);
                    any = true;
                } else {
                    missingItems.add(id.toString());
                }
            }
            if (any) {
                count++;
            } else {
                warn.accept("No items defined");
            }
        }
        if (!missingItems.isEmpty()) {
            Pryzma.LOGGER.info("CIT rules name {} items that are not installed, e.g. {}", missingItems.size(),
                    missingItems.stream().limit(5).toList());
            Pryzma.LOGGER.debug("CIT items not installed: {}", missingItems);
        }
        Pryzma.LOGGER.info("CIT: {} rules for {} items and {} enchantments", count, items.size(),
                enchantments.size() + anyEnchantments.size());
        return new PrCitIndex(freeze(items), freeze(enchantments), anyEnchantments.toArray(new PrCitEntry[0]),
                source.global(), count);
    }

    private static <K> Map<K, PrCitEntry[]> freeze(Map<K, List<PrCitEntry>> lists) {
        Map<K, PrCitEntry[]> out = lists instanceof IdentityHashMap ? new IdentityHashMap<>() : new HashMap<>();
        lists.forEach((k, v) -> out.put(k, v.toArray(new PrCitEntry[0])));
        return out;
    }

    private static PrCitEntry itemEntry(PrCitRule rule, Identifier targetItem, PrCitBaker baker) {
        List<ItemTintSource> tints = resolveTints(targetItem, baker.clientInfos());
        Map<String, Identifier> modelOverrides = modelTextureOverrides(rule, targetItem);
        ItemModel model = rule.model == null ? null : baker.bake(rule.model, modelOverrides, tints);
        Map<String, ItemModel> subModels = new HashMap<>();
        rule.models.forEach((key, id) -> {
            Map<String, Identifier> subOverrides = subModelTextureOverrides(rule, key, modelOverrides);
            ItemModel sub = baker.bake(id, subOverrides, tints);
            if (sub != null) {
                subModels.put("item/" + key, sub);
            }
        });
        ItemModel texture = null;
        Map<String, ItemModel> subTextures = new HashMap<>();
        List<Identifier> layers = layers(rule, targetItem);
        if (layers != null) {
            texture = baker.generated(layers, tints, targetItem);
        }
        rule.textures.forEach((key, file) -> {
            ItemModel sub = baker.generated(List.of(PrCitRule.spriteOf(file)), tints, targetItem);
            if (sub != null) {
                subTextures.put("item/" + key, sub);
            }
        });
        if (model == null && subModels.isEmpty() && texture == null && subTextures.isEmpty()) {
            return null;
        }
        return PrCitEntry.item(rule, model, subModels, texture, subTextures);
    }

    static Map<String, Identifier> modelTextureOverrides(PrCitRule rule, Identifier targetItem) {
        if (rule.texture == null && rule.textures.isEmpty()) {
            return Map.of();
        }
        Map<String, Identifier> overrides = new LinkedHashMap<>();
        String itemName = targetItem != null ? targetItem.getPath() : null;
        rule.textures.forEach((key, file) -> {
            if (!OVERRIDE_SUB_KEYS.contains(key)) {
                Identifier sprite = PrCitRule.spriteOf(file);
                overrides.put(key, sprite);
                if (key.equals(itemName)) {
                    overrides.putIfAbsent("layer0", sprite);
                }
            }
        });
        if (rule.texture != null) {
            overrides.putIfAbsent("layer0", PrCitRule.spriteOf(rule.texture));
        }
        return overrides;
    }

    private static Map<String, Identifier> subModelTextureOverrides(PrCitRule rule, String subKey,
                                                                    Map<String, Identifier> baseOverrides) {
        Identifier subFile = rule.textures.get(subKey);
        if (subFile == null) {
            return baseOverrides;
        }
        Map<String, Identifier> merged = new LinkedHashMap<>(baseOverrides);
        merged.put("layer0", PrCitRule.spriteOf(subFile));
        return merged;
    }

    static List<ItemTintSource> resolveTints(PrCitRule rule, Map<Identifier, ClientItem> clientInfos) {
        if (clientInfos == null || rule.items.size() != 1) {
            return List.of();
        }
        return resolveTints(rule.items.get(0), clientInfos);
    }

    static List<ItemTintSource> resolveTints(Identifier itemId, Map<Identifier, ClientItem> clientInfos) {
        if (clientInfos == null || itemId == null) {
            return List.of();
        }
        ClientItem info = clientInfos.get(itemId);
        return info == null ? List.of() : extractTints(info.model());
    }

    static List<ItemTintSource> extractTints(ItemModel.Unbaked model) {
        if (model instanceof CuboidItemModelWrapper.Unbaked cuboid) {
            return cuboid.tints();
        }
        if (model instanceof ConditionalItemModel.Unbaked conditional) {
            List<ItemTintSource> tints = extractTints(conditional.onFalse());
            return tints.isEmpty() ? extractTints(conditional.onTrue()) : tints;
        }
        if (model instanceof SelectItemModel.Unbaked select) {
            if (select.fallback().isPresent()) {
                List<ItemTintSource> tints = extractTints(select.fallback().get());
                if (!tints.isEmpty()) {
                    return tints;
                }
            }
            for (var c : select.unbakedSwitch().cases()) {
                List<ItemTintSource> tints = extractTints(c.model());
                if (!tints.isEmpty()) {
                    return tints;
                }
            }
            return List.of();
        }
        if (model instanceof RangeSelectItemModel.Unbaked range) {
            if (range.fallback().isPresent()) {
                List<ItemTintSource> tints = extractTints(range.fallback().get());
                if (!tints.isEmpty()) {
                    return tints;
                }
            }
            for (var entry : range.entries()) {
                List<ItemTintSource> tints = extractTints(entry.model());
                if (!tints.isEmpty()) {
                    return tints;
                }
            }
            return List.of();
        }
        if (model instanceof CompositeModel.Unbaked composite) {
            for (ItemModel.Unbaked part : composite.models()) {
                List<ItemTintSource> tints = extractTints(part);
                if (!tints.isEmpty()) {
                    return tints;
                }
            }
        }
        return List.of();
    }

    static List<Identifier> layers(PrCitRule rule) {
        return layers(rule, rule.items.size() == 1 ? rule.items.get(0) : null);
    }

    static List<Identifier> layers(PrCitRule rule, Identifier targetItem) {
        if (targetItem != null) {
            String item = targetItem.toString();
            boolean potion = item.equals("minecraft:potion") || item.equals("minecraft:splash_potion")
                    || item.equals("minecraft:lingering_potion");
            if (potion && rule.damage != null && !rule.damage.isEmpty()) {
                boolean splash = (rule.damage.firstMin() & PrCitPotions.SPLASH) != 0;
                Identifier overlay = layer(rule, "potion_overlay", null, "item/potion_overlay");
                Identifier bottle = splash
                        ? layer(rule, "potion_bottle_splash", rule.texture, "item/splash_potion")
                        : layer(rule, "potion_bottle_drinkable", rule.texture,
                                item.equals("minecraft:lingering_potion") ? "item/lingering_potion" : "item/potion");
                return List.of(overlay, bottle);
            }
            String leather = LEATHER.get(item);
            if (leather != null) {
                return List.of(layer(rule, leather, rule.texture, "item/" + leather),
                        layer(rule, leather + "_overlay", null, "item/" + leather + "_overlay"));
            }
        }
        if (rule.texture != null) {
            return List.of(PrCitRule.spriteOf(rule.texture));
        }
        if (!rule.textures.isEmpty()) {
            Identifier keyed = targetItem != null ? rule.textures.get(targetItem.getPath()) : null;
            if (keyed == null) {
                keyed = rule.textures.get("layer0");
            }
            if (keyed == null) {
                for (Map.Entry<String, Identifier> e : rule.textures.entrySet()) {
                    if (!OVERRIDE_SUB_KEYS.contains(e.getKey())) {
                        keyed = e.getValue();
                        break;
                    }
                }
            }
            if (keyed != null) {
                return List.of(PrCitRule.spriteOf(keyed));
            }
        }
        return null;
    }

    private static Identifier layer(PrCitRule rule, String key, Identifier fallback, String vanilla) {
        Identifier file = rule.textures.get(key);
        if (file == null) {
            file = fallback;
        }
        return file != null ? PrCitRule.spriteOf(file) : Identifier.withDefaultNamespace(vanilla);
    }

    private static PrCitEntry plainEntry(PrCitRule rule, PrCitLoader.Result source) {
        Identifier texture = rule.texture == null ? null : source.physical().get(rule.texture);
        Map<String, Identifier> textures = new HashMap<>();
        rule.textures.forEach((key, file) -> {
            Identifier physical = source.physical().get(file);
            if (physical != null) {
                textures.put(key, physical);
            }
        });
        if (texture == null && textures.isEmpty()) {
            return null;
        }
        int width = rule.texture == null ? 16 : source.widths().getOrDefault(rule.texture, 16);
        return PrCitEntry.plain(rule, texture, textures, width);
    }
}
