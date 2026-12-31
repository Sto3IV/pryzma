package net.pryzma.item;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.renderer.item.CompositeModel;
import net.minecraft.client.renderer.item.ConditionalItemModel;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.MissingItemModel;
import net.minecraft.client.renderer.item.ModelRenderProperties;
import net.minecraft.client.renderer.item.RangeSelectItemModel;
import net.minecraft.client.renderer.item.SelectItemModel;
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
import net.minecraft.client.resources.model.cuboid.ItemTransforms;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.pryzma.PryzmaConfig;
import net.pryzma.ctm.PrQuads;
import net.pryzma.mixin.ModelBakeryAccessor;

/**
 * Resolves and bakes CIT item models in Minecraft 26.3: existing item models from the baking result,
 * custom {@code optifine/cit/*.json} models resolved against vanilla parents, and 2D layered
 * generated sprite models.
 */
final class PrCitBaker {
    private static final Identifier ITEM_GENERATED = Identifier.withDefaultNamespace("item/generated");
    private static final Matrix4fc IDENTITY = new Matrix4f();

    private record BakeKey(Identifier id, Map<String, Identifier> textures, List<ItemTintSource> tints) {
    }

    private record LayerKey(List<Identifier> layers, Identifier transformSource, List<ItemTintSource> tints) {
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
        return bake(id, Map.of(), List.of());
    }

    ItemModel bake(Identifier id, List<ItemTintSource> tints) {
        return bake(id, Map.of(), tints);
    }

    ItemModel bake(Identifier id, Map<String, Identifier> textureOverrides, List<ItemTintSource> tints) {
        if (id == null) {
            return null;
        }
        Map<String, Identifier> safeOverrides = textureOverrides == null || textureOverrides.isEmpty()
                ? Map.of()
                : CollectionsUnmodifiableOrdered(textureOverrides);
        List<ItemTintSource> safeTints = tints == null ? List.of() : List.copyOf(tints);
        BakeKey key = new BakeKey(id, safeOverrides, safeTints);
        if (bakedModels.containsKey(key)) {
            return bakedModels.get(key);
        }
        ItemModel baked;
        if (safeOverrides.isEmpty() && !source.models().containsKey(id)) {
            baked = lookupExisting(id);
            if (baked == null && canBakeCustom) {
                baked = bakeCustomOrTemplateModel(id, Map.of(), safeTints);
            } else if (baked == null) {
                warn.accept("Model not found: " + id);
            }
        } else {
            baked = bakeCustomOrTemplateModel(id, safeOverrides, safeTints);
        }
        bakedModels.put(key, baked);
        return baked;
    }

    private static Map<String, Identifier> CollectionsUnmodifiableOrdered(Map<String, Identifier> map) {
        Map<String, Identifier> copy = new LinkedHashMap<>(map.size());
        copy.putAll(map);
        return java.util.Collections.unmodifiableMap(copy);
    }

    ItemModel generated(List<Identifier> layers) {
        return generated(layers, List.of(), null);
    }

    ItemModel generated(List<Identifier> layers, List<ItemTintSource> tints) {
        return generated(layers, tints, null);
    }

    ItemModel generated(List<Identifier> layers, List<ItemTintSource> tints, Identifier targetItem) {
        if (layers == null || layers.isEmpty()) {
            return null;
        }
        List<ItemTintSource> safeTints = tints == null ? List.of() : List.copyOf(tints);
        Identifier transformSource = resolveTransformSourceId(targetItem, clientInfos, vanillaResolved);
        LayerKey key = new LayerKey(List.copyOf(layers), transformSource, safeTints);
        if (bakedGenerated.containsKey(key)) {
            return bakedGenerated.get(key);
        }
        ItemModel baked = bakeGeneratedLayers(layers, safeTints, transformSource);
        bakedGenerated.put(key, baked);
        return baked;
    }

    private ItemModel bakeCustomOrTemplateModel(Identifier id, Map<String, Identifier> textureOverrides, List<ItemTintSource> tints) {
        if (!canBakeCustom) {
            ItemModel fallback = textureOverrides.isEmpty() ? lookupExisting(id) : null;
            if (fallback == null) {
                warn.accept("Model not found: " + id);
            }
            return fallback;
        }
        ResolvedModel resolved = resolveTargetModel(id);
        if (resolved == null) {
            if (textureOverrides.isEmpty()) {
                ItemModel existing = lookupExisting(id);
                if (existing != null) {
                    return existing;
                }
            }
            warn.accept("Model not found: " + id);
            return null;
        }
        Map<String, Identifier> validOverrides = Map.of();
        if (!textureOverrides.isEmpty()) {
            Map<String, Identifier> checked = new LinkedHashMap<>();
            for (Map.Entry<String, Identifier> e : textureOverrides.entrySet()) {
                Identifier sprite = e.getValue();
                if (sprite != null && spriteAtlas(sprite) != null) {
                    checked.put(e.getKey(), sprite);
                } else {
                    warn.accept("Missing CIT sprite: " + sprite);
                }
            }
            if (checked.isEmpty() && resolved.getTopTextureSlots().getMaterial("layer0") == null
                    && resolved.getTopTextureSlots().getMaterial("particle") == null) {
                return null;
            }
            validOverrides = checked;
        }
        Identifier synthId = Identifier.fromNamespaceAndPath("pryzma", "cit_model/" + generatedIds.getAndIncrement());
        ResolvedModel toBake = validOverrides.isEmpty()
                ? resolved
                : applyTextureOverrides(synthId, id, resolved, validOverrides);
        transientModels.put(synthId, toBake);
        try {
            return bakeResolvedWithSplitAndEmissives(toBake, tints);
        } catch (RuntimeException e) {
            warn.accept("Failed to bake CIT model " + id + ": " + e.getMessage());
            return null;
        } finally {
            transientModels.remove(synthId);
        }
    }

    private ResolvedModel resolveTargetModel(Identifier id) {
        if (source.models().containsKey(id)) {
            return resolveCit(id, new HashSet<>());
        }
        ResolvedModel direct = vanillaResolved.get(id);
        if (direct != null) {
            return direct;
        }
        String path = id.getPath();
        if (!path.startsWith("item/") && !path.startsWith("block/") && !path.startsWith("builtin/")) {
            return vanillaResolved.get(id.withPath("item/" + path));
        }
        return null;
    }

    static ResolvedModel applyTextureOverrides(Identifier synthId, Identifier parentId, ResolvedModel base,
                                               Map<String, Identifier> overrides) {
        TextureSlots.Data.Builder slots = new TextureSlots.Data.Builder();
        for (Map.Entry<String, Identifier> e : overrides.entrySet()) {
            slots.addTexture(e.getKey(), new Material(e.getValue()));
        }
        if (overrides.containsKey("layer0") && !overrides.containsKey("particle") && !hasTextureSlot(base, "particle")) {
            slots.addReference("particle", "layer0");
        }
        CuboidModel wrapper = new CuboidModel(null, null, null, null, slots.build(), parentId);
        return new CitResolvedModel(synthId, wrapper, base);
    }

    private static boolean hasTextureSlot(ResolvedModel model, String slotName) {
        for (ResolvedModel cur = model; cur != null; cur = cur.parent()) {
            if (cur.wrapped().textureSlots().values().containsKey(slotName)) {
                return true;
            }
        }
        return false;
    }

    static Identifier resolveTransformSourceId(Identifier targetItem,
                                               Map<Identifier, ClientItem> clientInfos,
                                               Map<Identifier, ResolvedModel> resolvedPool) {
        if (targetItem == null || resolvedPool == null || resolvedPool.isEmpty()) {
            return ITEM_GENERATED;
        }
        if (clientInfos != null) {
            ClientItem info = clientInfos.get(targetItem);
            if (info != null) {
                Identifier primary = extractPrimaryModelLocation(info.model());
                if (primary != null && resolvedPool.containsKey(primary)) {
                    return primary;
                }
            }
        }
        String path = targetItem.getPath();
        Identifier itemPrefixed = path.startsWith("item/") ? targetItem : targetItem.withPath("item/" + path);
        if (resolvedPool.containsKey(itemPrefixed)) {
            return itemPrefixed;
        }
        if (resolvedPool.containsKey(targetItem)) {
            return targetItem;
        }
        return ITEM_GENERATED;
    }

    static Identifier extractPrimaryModelLocation(ItemModel.Unbaked model) {
        if (model instanceof CuboidItemModelWrapper.Unbaked cuboid) {
            return cuboid.model();
        }
        if (model instanceof ConditionalItemModel.Unbaked conditional) {
            Identifier off = extractPrimaryModelLocation(conditional.onFalse());
            return off != null ? off : extractPrimaryModelLocation(conditional.onTrue());
        }
        if (model instanceof SelectItemModel.Unbaked select) {
            if (select.fallback().isPresent()) {
                Identifier fb = extractPrimaryModelLocation(select.fallback().get());
                if (fb != null) {
                    return fb;
                }
            }
            for (var c : select.unbakedSwitch().cases()) {
                Identifier cm = extractPrimaryModelLocation(c.model());
                if (cm != null) {
                    return cm;
                }
            }
            return null;
        }
        if (model instanceof RangeSelectItemModel.Unbaked range) {
            if (range.fallback().isPresent()) {
                Identifier fb = extractPrimaryModelLocation(range.fallback().get());
                if (fb != null) {
                    return fb;
                }
            }
            for (var entry : range.entries()) {
                Identifier em = extractPrimaryModelLocation(entry.model());
                if (em != null) {
                    return em;
                }
            }
            return null;
        }
        if (model instanceof CompositeModel.Unbaked composite) {
            for (ItemModel.Unbaked part : composite.models()) {
                Identifier pm = extractPrimaryModelLocation(part);
                if (pm != null) {
                    return pm;
                }
            }
        }
        return null;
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

    private ItemModel bakeGeneratedLayers(List<Identifier> layers, List<ItemTintSource> tints, Identifier transformSourceId) {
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
            return bakeSingleGenerated(layers.subList(0, limit), tints, transformSourceId);
        }
        List<ItemModel> parts = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            List<ItemTintSource> layerTint = i < tints.size() ? List.of(tints.get(i)) : List.of();
            ItemModel part = bakeSingleGenerated(List.of(layers.get(i)), layerTint, transformSourceId);
            if (part == null) {
                return null;
            }
            parts.add(part);
        }
        return new CompositeModel(parts);
    }

    private ItemModel bakeSingleGenerated(List<Identifier> layers, List<ItemTintSource> tints, Identifier transformSourceId) {
        ResolvedModel itemGenerated = vanillaResolved.get(ITEM_GENERATED);
        if (itemGenerated == null) {
            warn.accept("Missing vanilla parent model: " + ITEM_GENERATED);
            return null;
        }
        ResolvedModel transformSource = transformSourceId != null && !ITEM_GENERATED.equals(transformSourceId)
                ? vanillaResolved.get(transformSourceId)
                : null;
        UnbakedModel.GuiLight guiLight = transformSource != null ? transformSource.getTopGuiLight() : null;
        ItemTransforms transforms = transformSource != null ? transformSource.getTopTransforms() : null;
        TextureSlots.Data.Builder slots = new TextureSlots.Data.Builder();
        for (int i = 0; i < layers.size(); i++) {
            slots.addTexture(ItemModelGenerator.LAYERS.get(i), new Material(layers.get(i)));
        }
        CuboidModel model = new CuboidModel(null, guiLight, null, transforms, slots.build(), ITEM_GENERATED);
        Identifier synthId = Identifier.fromNamespaceAndPath("pryzma", "cit_generated/" + generatedIds.getAndIncrement());
        ResolvedModel resolved = new CitResolvedModel(synthId, model, itemGenerated);
        transientModels.put(synthId, resolved);
        try {
            ItemModel base = bakeResolvedGeometry(resolved, tints, false);
            if (base == null || source.emissives().isEmpty()) {
                return base;
            }
            List<Identifier> emissiveSprites = new ArrayList<>();
            for (Identifier layer : layers) {
                Identifier em = source.emissives().get(layer);
                if (em != null && spriteAtlas(em) != null) {
                    emissiveSprites.add(em);
                }
            }
            if (emissiveSprites.isEmpty()) {
                return base;
            }
            TextureSlots.Data.Builder emSlots = new TextureSlots.Data.Builder();
            for (int i = 0; i < emissiveSprites.size(); i++) {
                emSlots.addTexture(ItemModelGenerator.LAYERS.get(i), new Material(emissiveSprites.get(i)));
            }
            CuboidModel emCuboid = new CuboidModel(null, guiLight, null, transforms, emSlots.build(), ITEM_GENERATED);
            Identifier emSynthId = Identifier.fromNamespaceAndPath("pryzma", "cit_generated_em/" + generatedIds.getAndIncrement());
            ResolvedModel emResolved = new CitResolvedModel(emSynthId, emCuboid, itemGenerated);
            transientModels.put(emSynthId, emResolved);
            try {
                ItemModel emOverlay = bakeResolvedGeometry(emResolved, List.of(), true);
                return emOverlay == null ? base : new CompositeModel(List.of(base, emOverlay));
            } finally {
                transientModels.remove(emSynthId);
            }
        } catch (RuntimeException e) {
            warn.accept("Failed to bake CIT generated sprite model " + layers + ": " + e.getMessage());
            return null;
        } finally {
            transientModels.remove(synthId);
        }
    }

    // Listening to "ABBA - Happy New Year" while untangling mixed item/block atlases and _e.png quads at 2:40 AM.
    // 26.3+ split items.png and blocks.png apart, so a single 3D CIT weapon referencing both item/arrow and a block
    // or custom sprite blows up CuboidItemModelWrapper.validateAtlasUsage unless we partition its quads per sheet here.
    private ItemModel bakeResolvedWithSplitAndEmissives(ResolvedModel toBake, List<ItemTintSource> tints) {
        ItemModel base = bakeResolvedGeometry(toBake, tints, false);
        if (base == null || source.emissives().isEmpty()) {
            return base;
        }
        ModelBaker baker = bakingContext.blockModelBaker();
        TextureSlots textureSlots = toBake.getTopTextureSlots();
        QuadCollection quads = toBake.bakeTopGeometry(textureSlots, baker, BlockModelRotation.IDENTITY);
        List<BakedQuad> emissiveQuads = new ArrayList<>();
        for (BakedQuad quad : quads.getAll()) {
            Identifier spriteName = quad.materialInfo().sprite().contents().name();
            Identifier emId = source.emissives().get(spriteName);
            if (emId == null) {
                continue;
            }
            TextureAtlasSprite emSprite = lookupAtlasSprite(emId);
            if (emSprite != null) {
                emissiveQuads.add(remapToEmissiveQuad(quad, emSprite));
            }
        }
        if (emissiveQuads.isEmpty()) {
            return base;
        }
        ModelRenderProperties props = ModelRenderProperties.fromResolvedModel(baker, toBake, textureSlots);
        ItemModel emOverlay = wrapPartitionedQuads(emissiveQuads, props, List.of(), true);
        return emOverlay == null ? base : new CompositeModel(List.of(base, emOverlay));
    }

    private ItemModel bakeResolvedGeometry(ResolvedModel toBake, List<ItemTintSource> tints, boolean emissiveOnly) {
        ModelBaker baker = bakingContext.blockModelBaker();
        TextureSlots textureSlots = toBake.getTopTextureSlots();
        QuadCollection quads = toBake.bakeTopGeometry(textureSlots, baker, BlockModelRotation.IDENTITY);
        ModelRenderProperties props = ModelRenderProperties.fromResolvedModel(baker, toBake, textureSlots);
        List<BakedQuad> all = quads.getAll();
        if (emissiveOnly) {
            List<BakedQuad> fullBright = new ArrayList<>(all.size());
            for (BakedQuad q : all) {
                fullBright.add(withFullEmission(q));
            }
            all = fullBright;
        }
        return wrapPartitionedQuads(all, props, tints, emissiveOnly);
    }

    private static ItemModel wrapPartitionedQuads(List<BakedQuad> quads, ModelRenderProperties props,
                                                  List<ItemTintSource> tints, boolean emissiveOnly) {
        if (quads.isEmpty()) {
            return emissiveOnly ? null : new CuboidItemModelWrapper(tints, QuadCollection.EMPTY, props, IDENTITY);
        }
        Map<Identifier, List<BakedQuad>> byAtlas = new LinkedHashMap<>();
        for (BakedQuad q : quads) {
            byAtlas.computeIfAbsent(q.materialInfo().sprite().atlasLocation(), k -> new ArrayList<>()).add(q);
        }
        List<ItemModel> parts = new ArrayList<>(byAtlas.size());
        for (List<BakedQuad> sheetQuads : byAtlas.values()) {
            if (emissiveOnly) {
                parts.add(new EmissiveItemLayerModel(sheetQuads, props));
            } else {
                QuadCollection.Builder qb = new QuadCollection.Builder();
                sheetQuads.forEach(qb::addUnculledFace);
                parts.add(new CuboidItemModelWrapper(tints, qb.build(), props, IDENTITY));
            }
        }
        return parts.size() == 1 ? parts.get(0) : new CompositeModel(parts);
    }

    private static BakedQuad withFullEmission(BakedQuad quad) {
        BakedQuad.MaterialInfo m = quad.materialInfo();
        BakedQuad.MaterialInfo emInfo = new BakedQuad.MaterialInfo(
                m.sprite(), m.layer(), m.itemRenderType(), m.itemGlintRenderType(), m.itemGlintSpecialRenderType(),
                -1, m.shadeDirectionOverride(), 15, false);
        return new BakedQuad(
                quad.position0(), quad.position1(), quad.position2(), quad.position3(),
                quad.packedUV0(), quad.packedUV1(), quad.packedUV2(), quad.packedUV3(),
                quad.direction(), emInfo, quad.bakedNormals(), quad.bakedColors());
    }

    private static BakedQuad remapToEmissiveQuad(BakedQuad quad, TextureAtlasSprite emSprite) {
        BakedQuad moved = PrQuads.remap(quad, emSprite);
        BakedQuad.MaterialInfo emInfo = BakedQuad.MaterialInfo.of(
                new Material.Baked(emSprite, false), emSprite.transparency(), -1, null, 15, false);
        return new BakedQuad(
                moved.position0(), moved.position1(), moved.position2(), moved.position3(),
                moved.packedUV0(), moved.packedUV1(), moved.packedUV2(), moved.packedUV3(),
                moved.direction(), emInfo, moved.bakedNormals(), moved.bakedColors());
    }

    private TextureAtlasSprite lookupAtlasSprite(Identifier spriteId) {
        if (hasSprite(itemAtlas, spriteId)) {
            return itemAtlas.getSprite(spriteId);
        }
        if (hasSprite(blockAtlas, spriteId)) {
            return blockAtlas.getSprite(spriteId);
        }
        return null;
    }

    /**
     * Full-bright emissive quad layer ({@code _e.png}) baked once at reload: zero extra scene pass,
     * no duplicate vanilla foil, and live-gated by {@link PryzmaConfig#prEmissiveTextures}.
     */
    private static final class EmissiveItemLayerModel implements ItemModel {
        private final ItemQuads itemQuads;
        private final boolean animated;
        private final java.util.function.Supplier<Vector3fc[]> extents;
        private final ModelRenderProperties properties;

        EmissiveItemLayerModel(List<BakedQuad> quads, ModelRenderProperties properties) {
            this.itemQuads = ItemQuads.split(quads);
            boolean anim = false;
            for (BakedQuad q : quads) {
                if ((q.materialInfo().flags() & BakedQuad.FLAG_ANIMATED) != 0) {
                    anim = true;
                    break;
                }
            }
            this.animated = anim;
            this.extents = com.google.common.base.Suppliers.memoize(() -> CuboidItemModelWrapper.computeExtents(quads));
            this.properties = properties;
        }

        @Override
        public void update(ItemStackRenderState output, ItemStack item, ItemModelResolver resolver,
                           ItemDisplayContext displayContext, ClientLevel level, ItemOwner owner, int seed) {
            if (!PryzmaConfig.prEmissiveTextures) {
                return;
            }
            output.appendModelIdentityElement(this);
            ItemStackRenderState.LayerRenderState layer = output.newLayer();
            if (layer instanceof PrCitLayerStateDuck duck) {
                duck.prMarkEmissiveOverlay();
            }
            layer.setExtents(this.extents);
            this.properties.applyToLayer(layer, displayContext);
            layer.setQuads(this.itemQuads);
            if (this.animated) {
                output.setAnimated();
            }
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
