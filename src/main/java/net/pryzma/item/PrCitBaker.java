package net.pryzma.item;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

import com.google.common.collect.Interner;
import com.google.common.collect.Interners;
import com.google.gson.JsonObject;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

import net.minecraft.client.color.item.ItemTintSource;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.renderer.item.CompositeModel;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.MissingItemModel;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.client.resources.model.cuboid.CuboidModel;
import net.minecraft.client.resources.model.cuboid.ItemModelGenerator;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.pryzma.mixin.ModelBakeryAccessor;

/**
 * Resolves and bakes CIT item models in Minecraft 26.3: existing item models from the baking result,
 * custom {@code optifine/cit/*.json} models resolved against vanilla parents, and 2D layered
 * generated sprite models.
 */
final class PrCitBaker {
    private static final Identifier ITEM_GENERATED = Identifier.withDefaultNamespace("item/generated");
    private static final Matrix4fc IDENTITY = new Matrix4f();

    private record BakeKey(Identifier id, List<ItemTintSource> tints) {
    }

    private record LayerKey(List<Identifier> layers, List<ItemTintSource> tints) {
    }

    private record CitResolvedModel(Identifier id, UnbakedModel wrapped, ResolvedModel parent) implements ResolvedModel {
        @Override
        public String debugName() {
            return id.toString();
        }
    }

    private static final class CitInterner implements ModelBaker.Interner {
        private final Interner<Vector3fc> vectors = Interners.newStrongInterner();
        private final Interner<BakedQuad.MaterialInfo> materialInfos = Interners.newStrongInterner();

        @Override
        public Vector3fc vector(Vector3fc vector) {
            return vectors.intern(vector);
        }

        @Override
        public BakedQuad.MaterialInfo materialInfo(BakedQuad.MaterialInfo materialInfo) {
            return materialInfos.intern(materialInfo);
        }
    }

    private final class CitModelBaker implements ModelBaker {
        private final Map<SharedOperationKey<Object>, Object> cache = new ConcurrentHashMap<>();
        private final Function<SharedOperationKey<Object>, Object> computeFn = key -> key.compute(this);

        @Override
        public ResolvedModel getModel(Identifier id) {
            ResolvedModel synthetic = transientModels.get(id);
            if (synthetic != null) {
                return synthetic;
            }
            ResolvedModel cit = citResolved.get(id);
            if (cit != null) {
                return cit;
            }
            ResolvedModel vanilla = vanillaResolved.get(id);
            return vanilla != null ? vanilla : missingModel;
        }

        @Override
        public BlockStateModelPart missingBlockModelPart() {
            return missingBlockPart;
        }

        @Override
        public MaterialBaker materials() {
            return materialBaker;
        }

        @Override
        public Interner interner() {
            return interner;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T compute(SharedOperationKey<T> key) {
            return (T) cache.computeIfAbsent((SharedOperationKey<Object>) key, computeFn);
        }
    }

    private final PrCitLoader.Result source;
    private final Map<Identifier, ItemModel> itemModels;
    private final Consumer<String> warn;
    private final boolean canBakeCustom;
    private final Map<Identifier, ResolvedModel> vanillaResolved;
    private final ResolvedModel missingModel;
    private final BlockStateModelPart missingBlockPart;
    private final MaterialBaker materialBaker;
    private final SpriteLoader.Preparations blockAtlas;
    private final SpriteLoader.Preparations itemAtlas;
    private final Map<Identifier, ClientItem> clientInfos;
    private final ItemModel.BakingContext bakingContext;
    private final CitInterner interner = new CitInterner();

    private final Map<Identifier, UnbakedModel> unbakedCit = new HashMap<>();
    private final Map<Identifier, ResolvedModel> citResolved = new HashMap<>();
    private final Set<Identifier> failedCit = new HashSet<>();
    private final Map<Identifier, ResolvedModel> transientModels = new HashMap<>();
    private final Map<BakeKey, ItemModel> bakedModels = new HashMap<>();
    private final Map<LayerKey, ItemModel> bakedGenerated = new HashMap<>();
    private final AtomicInteger generatedIds = new AtomicInteger();

    PrCitBaker(PrCitLoader.Result source, Map<Identifier, ItemModel> itemModels, Consumer<String> warn) {
        this(source, itemModels, null, null, null, null, null, warn);
    }

    PrCitBaker(PrCitLoader.Result source, ModelEvent.ModifyBakingResult event, Consumer<String> warn) {
        this(source,
                event.getBakingResult().itemStackModels(),
                (ModelBakeryAccessor) event.getModelBakery(),
                event.getMaterialBaker(),
                event.getBlockAtlasPreparations(),
                event.getItemAtlasPreparations(),
                event.getBakingResult().missingModels(),
                warn);
    }

    private PrCitBaker(PrCitLoader.Result source,
                       Map<Identifier, ItemModel> itemModels,
                       ModelBakeryAccessor bakery,
                       MaterialBaker materialBaker,
                       SpriteLoader.Preparations blockAtlas,
                       SpriteLoader.Preparations itemAtlas,
                       ModelBakery.MissingModels missingModels,
                       Consumer<String> warn) {
        this(source,
                itemModels,
                bakery != null ? bakery.pryzma$resolvedModels() : Map.of(),
                bakery != null ? bakery.pryzma$missingModel() : null,
                missingModels != null ? missingModels.blockPart() : null,
                missingModels != null ? missingModels.item() : null,
                materialBaker,
                blockAtlas,
                itemAtlas,
                bakery,
                warn);
    }

    private PrCitBaker(PrCitLoader.Result source,
                       Map<Identifier, ItemModel> itemModels,
                       Map<Identifier, ResolvedModel> vanillaResolved,
                       ResolvedModel missingModel,
                       BlockStateModelPart missingBlockPart,
                       MissingItemModel missingItemModel,
                       MaterialBaker materialBaker,
                       SpriteLoader.Preparations blockAtlas,
                       SpriteLoader.Preparations itemAtlas,
                       ModelBakeryAccessor bakery,
                       Consumer<String> warn) {
        this.source = source;
        this.itemModels = itemModels != null ? itemModels : Map.of();
        this.vanillaResolved = vanillaResolved != null ? vanillaResolved : Map.of();
        this.missingModel = missingModel;
        this.missingBlockPart = missingBlockPart;
        this.materialBaker = materialBaker;
        this.blockAtlas = blockAtlas;
        this.itemAtlas = itemAtlas;
        this.clientInfos = bakery != null ? bakery.pryzma$clientInfos() : Map.of();
        this.warn = warn;
        this.canBakeCustom = bakery != null && materialBaker != null && missingModel != null;
        this.bakingContext = canBakeCustom
                ? new ItemModel.BakingContext(
                        new CitModelBaker(),
                        bakery.pryzma$entityModelSet(),
                        bakery.pryzma$sprites(),
                        bakery.pryzma$playerSkinRenderCache(),
                        missingItemModel,
                        null)
                : null;
    }

    Map<Identifier, ClientItem> clientInfos() {
        return clientInfos;
    }

    ItemModel bake(Identifier id) {
        return bake(id, List.of());
    }

    ItemModel bake(Identifier id, List<ItemTintSource> tints) {
        if (id == null) {
            return null;
        }
        List<ItemTintSource> safeTints = tints == null ? List.of() : List.copyOf(tints);
        BakeKey key = new BakeKey(id, safeTints);
        if (bakedModels.containsKey(key)) {
            return bakedModels.get(key);
        }
        ItemModel baked = null;
        if (source.models().containsKey(id)) {
            baked = bakeCitJsonModel(id, safeTints);
        } else {
            baked = lookupExisting(id);
            if (baked == null) {
                warn.accept("Model not found: " + id);
            }
        }
        bakedModels.put(key, baked);
        return baked;
    }

    ItemModel generated(List<Identifier> layers) {
        return generated(layers, List.of());
    }

    ItemModel generated(List<Identifier> layers, List<ItemTintSource> tints) {
        if (layers == null || layers.isEmpty()) {
            return null;
        }
        List<ItemTintSource> safeTints = tints == null ? List.of() : List.copyOf(tints);
        LayerKey key = new LayerKey(List.copyOf(layers), safeTints);
        if (bakedGenerated.containsKey(key)) {
            return bakedGenerated.get(key);
        }
        ItemModel baked = bakeGeneratedLayers(layers, safeTints);
        bakedGenerated.put(key, baked);
        return baked;
    }

    private ItemModel bakeCitJsonModel(Identifier id, List<ItemTintSource> tints) {
        if (!canBakeCustom) {
            warn.accept("Model not found: " + id);
            return null;
        }
        ResolvedModel resolved = resolveCit(id, new HashSet<>());
        if (resolved == null) {
            return null;
        }
        try {
            return new CuboidItemModelWrapper.Unbaked(id, Optional.empty(), tints).bake(bakingContext, IDENTITY);
        } catch (RuntimeException e) {
            warn.accept("Failed to bake CIT model " + id + ": " + e.getMessage());
            return null;
        }
    }

    private ResolvedModel resolveCit(Identifier id, Set<Identifier> visiting) {
        return resolveChain(id, this::parseCitModel, vanillaResolved::get, citResolved, failedCit, visiting, warn);
    }

    private UnbakedModel parseCitModel(Identifier id) {
        UnbakedModel existing = unbakedCit.get(id);
        if (existing != null) {
            return existing;
        }
        JsonObject json = source.models().get(id);
        if (json == null) {
            return null;
        }
        try {
            UnbakedModel parsed = parseUnbakedModel(json);
            unbakedCit.put(id, parsed);
            return parsed;
        } catch (RuntimeException e) {
            warn.accept("Invalid CIT model JSON " + id + ": " + e.getMessage());
            return null;
        }
    }

    static CuboidModel parseUnbakedModel(JsonObject json) {
        return CuboidModel.fromStream(new StringReader(json.toString()));
    }

    static ResolvedModel resolveParentChain(Identifier id,
                                            Map<Identifier, UnbakedModel> citModels,
                                            Map<Identifier, ResolvedModel> parentPool,
                                            Consumer<String> warn) {
        return resolveChain(id, citModels::get, parentPool::get, new HashMap<>(), new HashSet<>(), new HashSet<>(), warn);
    }

    private static ResolvedModel resolveChain(Identifier id,
                                              Function<Identifier, UnbakedModel> citLookup,
                                              Function<Identifier, ResolvedModel> parentLookup,
                                              Map<Identifier, ResolvedModel> resolvedOut,
                                              Set<Identifier> failedOut,
                                              Set<Identifier> visiting,
                                              Consumer<String> warn) {
        if (failedOut.contains(id)) {
            return null;
        }
        ResolvedModel cached = resolvedOut.get(id);
        if (cached != null) {
            return cached;
        }
        if (!visiting.add(id)) {
            warn.accept("Cyclic model parent for CIT model: " + id);
            failedOut.add(id);
            return null;
        }
        try {
            UnbakedModel unbaked = citLookup.apply(id);
            if (unbaked == null) {
                return parentLookup.apply(id);
            }
            ResolvedModel parent = null;
            Identifier parentId = unbaked.parent();
            if (parentId != null) {
                parent = resolveChain(parentId, citLookup, parentLookup, resolvedOut, failedOut, visiting, warn);
                if (parent == null) {
                    warn.accept("Missing parent model " + parentId + " for CIT model " + id);
                    failedOut.add(id);
                    return null;
                }
            }
            ResolvedModel resolved = new CitResolvedModel(id, unbaked, parent);
            resolvedOut.put(id, resolved);
            return resolved;
        } finally {
            visiting.remove(id);
        }
    }

    private ItemModel bakeGeneratedLayers(List<Identifier> layers, List<ItemTintSource> tints) {
        if (!canBakeCustom) {
            warn.accept("Item model baking context unavailable for sprites: " + layers);
            return null;
        }
        int limit = Math.min(layers.size(), ItemModelGenerator.LAYERS.size());
        Identifier commonAtlas = null;
        boolean mixedAtlases = false;
        for (int i = 0; i < limit; i++) {
            Identifier layer = layers.get(i);
            Identifier atlas = spriteAtlas(layer);
            if (atlas == null) {
                warn.accept("Missing CIT sprite: " + layer);
                return null;
            }
            if (commonAtlas == null) {
                commonAtlas = atlas;
            } else if (!commonAtlas.equals(atlas)) {
                mixedAtlases = true;
            }
        }
        if (!mixedAtlases) {
            return bakeSingleGenerated(layers.subList(0, limit), tints);
        }
        List<ItemModel> parts = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            List<ItemTintSource> layerTint = i < tints.size() ? List.of(tints.get(i)) : List.of();
            ItemModel part = bakeSingleGenerated(List.of(layers.get(i)), layerTint);
            if (part == null) {
                return null;
            }
            parts.add(part);
        }
        return new CompositeModel(parts);
    }

    private ItemModel bakeSingleGenerated(List<Identifier> layers, List<ItemTintSource> tints) {
        ResolvedModel itemGenerated = vanillaResolved.get(ITEM_GENERATED);
        if (itemGenerated == null) {
            warn.accept("Missing vanilla parent model: " + ITEM_GENERATED);
            return null;
        }
        TextureSlots.Data.Builder slots = new TextureSlots.Data.Builder();
        for (int i = 0; i < layers.size(); i++) {
            slots.addTexture(ItemModelGenerator.LAYERS.get(i), new Material(layers.get(i)));
        }
        CuboidModel model = new CuboidModel(null, null, null, null, slots.build(), ITEM_GENERATED);
        Identifier synthId = Identifier.fromNamespaceAndPath("pryzma", "cit_generated/" + generatedIds.getAndIncrement());
        transientModels.put(synthId, new CitResolvedModel(synthId, model, itemGenerated));
        try {
            return new CuboidItemModelWrapper.Unbaked(synthId, Optional.empty(), tints).bake(bakingContext, IDENTITY);
        } catch (RuntimeException e) {
            warn.accept("Failed to bake CIT generated sprite model " + layers + ": " + e.getMessage());
            return null;
        } finally {
            transientModels.remove(synthId);
        }
    }

    private Identifier spriteAtlas(Identifier spriteId) {
        if (hasSprite(itemAtlas, spriteId)) {
            return TextureAtlas.LOCATION_ITEMS;
        }
        if (hasSprite(blockAtlas, spriteId)) {
            return TextureAtlas.LOCATION_BLOCKS;
        }
        return null;
    }

    private static boolean hasSprite(SpriteLoader.Preparations atlas, Identifier id) {
        if (atlas == null || id == null) {
            return false;
        }
        TextureAtlasSprite sprite = atlas.getSprite(id);
        return sprite != null && sprite != atlas.missing()
                && !sprite.contents().name().equals(MissingTextureAtlasSprite.getLocation());
    }

    private ItemModel lookupExisting(Identifier id) {
        ItemModel direct = itemModels.get(id);
        if (direct != null) {
            return direct;
        }
        String path = id.getPath();
        String toggled = path.startsWith("item/") ? path.substring("item/".length()) : "item/" + path;
        return itemModels.get(id.withPath(toggled));
    }
}
