package net.pryzma.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.JsonParser;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import net.minecraft.client.color.item.Dye;
import net.minecraft.client.color.item.ItemTintSource;
import net.minecraft.client.color.item.Potion;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.SelectItemModel;
import net.minecraft.client.renderer.item.properties.select.TrimMaterialProperty;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.client.resources.model.cuboid.CuboidModel;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.client.resources.model.cuboid.ItemTransforms;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.resources.Identifier;

class PrCitBakerTest {
    private static Identifier id(String path) {
        return Identifier.withDefaultNamespace(path);
    }

    private record StubResolvedModel(Identifier id, UnbakedModel wrapped, ResolvedModel parent) implements ResolvedModel {
        @Override
        public String debugName() {
            return id.toString();
        }
    }

    @Test
    void parsesCitJsonAndResolvesParentChain() {
        var rootJson = JsonParser.parseString("""
                {
                  "gui_light": "front",
                  "textures": {
                    "base": "minecraft:optifine/cit/model/base"
                  }
                }
                """).getAsJsonObject();
        var childJson = JsonParser.parseString("""
                {
                  "parent": "minecraft:optifine/cit/model/root",
                  "textures": {
                    "layer0": "minecraft:optifine/cit/model/ruby_sword_tex"
                  }
                }
                """).getAsJsonObject();

        Identifier vanillaId = id("item/handheld");
        CuboidModel vanillaUnbaked = new CuboidModel(
                null, UnbakedModel.GuiLight.SIDE, null, ItemTransforms.NO_TRANSFORMS, TextureSlots.Data.EMPTY, null);
        ResolvedModel vanillaParent = new StubResolvedModel(vanillaId, vanillaUnbaked, null);

        var rootModel = PrCitBaker.parseUnbakedModel(JsonParser.parseString("""
                {
                  "parent": "minecraft:item/handheld",
                  "gui_light": "front",
                  "textures": {
                    "base": "minecraft:optifine/cit/model/base"
                  }
                }
                """).getAsJsonObject());
        var childModel = PrCitBaker.parseUnbakedModel(childJson);
        assertEquals(id("optifine/cit/model/root"), childModel.parent());

        Map<Identifier, UnbakedModel> citModels = Map.of(
                id("optifine/cit/model/root"), rootModel,
                id("optifine/cit/model/ruby_sword"), childModel);
        List<String> warnings = new ArrayList<>();
        ResolvedModel resolved = PrCitBaker.resolveParentChain(
                id("optifine/cit/model/ruby_sword"), citModels, Map.of(vanillaId, vanillaParent), warnings::add);

        assertNotNull(resolved);
        assertTrue(warnings.isEmpty(), "Unexpected warnings: " + warnings);
        assertEquals(UnbakedModel.GuiLight.FRONT, resolved.getTopGuiLight());
        TextureSlots slots = resolved.getTopTextureSlots();
        assertEquals(new Material(id("optifine/cit/model/ruby_sword_tex")), slots.getMaterial("layer0"));
        assertEquals(new Material(id("optifine/cit/model/base")), slots.getMaterial("base"));
        assertSame(vanillaParent, resolved.parent().parent());
        assertNotNull(PrCitBaker.parseUnbakedModel(rootJson));
    }

    @Test
    void detectsCyclicAndMissingParentsWithoutThrowing() {
        var a = PrCitBaker.parseUnbakedModel(JsonParser.parseString("""
                {"parent": "minecraft:optifine/cit/b"}
                """).getAsJsonObject());
        var b = PrCitBaker.parseUnbakedModel(JsonParser.parseString("""
                {"parent": "minecraft:optifine/cit/a"}
                """).getAsJsonObject());
        List<String> cycleWarnings = new ArrayList<>();
        assertNull(PrCitBaker.resolveParentChain(
                id("optifine/cit/a"),
                Map.of(id("optifine/cit/a"), a, id("optifine/cit/b"), b),
                Map.of(),
                cycleWarnings::add));
        assertTrue(cycleWarnings.stream().anyMatch(w -> w.contains("Cyclic model parent")));

        var orphan = PrCitBaker.parseUnbakedModel(JsonParser.parseString("""
                {"parent": "minecraft:item/does_not_exist"}
                """).getAsJsonObject());
        List<String> missingWarnings = new ArrayList<>();
        assertNull(PrCitBaker.resolveParentChain(
                id("optifine/cit/orphan"),
                Map.of(id("optifine/cit/orphan"), orphan),
                Map.of(),
                missingWarnings::add));
        assertTrue(missingWarnings.stream().anyMatch(w -> w.contains("Missing parent model")));
    }

    @Test
    void fallsBackToExistingItemModelsWithOptionalItemPrefix() {
        ItemModel sword = (state, stack, resolver, ctx, level, owner, seed) -> {};
        List<String> warnings = new ArrayList<>();
        PrCitBaker baker = new PrCitBaker(PrCitLoader.Result.EMPTY, Map.of(id("diamond_sword"), sword), warnings::add);

        assertSame(sword, baker.bake(id("diamond_sword")));
        assertSame(sword, baker.bake(id("item/diamond_sword")));
        assertNull(baker.bake(id("missing_model")));
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("Model not found"));
    }

    @org.junit.jupiter.api.BeforeAll
    static void bootstrapRegistries() throws ReflectiveOperationException {
        net.minecraft.SharedConstants.tryDetectVersion();
        java.lang.reflect.Field f = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        f.setAccessible(true);
        f.setBoolean(null, true);
    }

    @Test
    void extractsTintsFromClientItemUnbakedWrappers() {
        List<ItemTintSource> potionTints = List.of(new Potion(-13083194));
        var potionUnbaked = new CuboidItemModelWrapper.Unbaked(id("item/potion"), Optional.empty(), potionTints);
        assertEquals(potionTints, PrCitModels.extractTints(potionUnbaked));

        List<ItemTintSource> dyeTints = List.of(new Dye(-6265536));
        var leatherFallback = new CuboidItemModelWrapper.Unbaked(id("item/leather_helmet"), Optional.empty(), dyeTints);
        var select = new SelectItemModel.Unbaked(
                Optional.empty(),
                new SelectItemModel.UnbakedSwitch<>(new TrimMaterialProperty(), List.of()),
                Optional.of(leatherFallback));
        assertEquals(dyeTints, PrCitModels.extractTints(select));

        ClientItem clientPotion = new ClientItem(potionUnbaked, ClientItem.Properties.DEFAULT);
        PrCitRule potionRule = PrCitRule.parse(
                net.pryzma.core.res.PrProperties.parse(id("optifine/cit/heal.properties"), "items=potion\ntexture=heal\n"),
                w -> {});
        assertEquals(potionTints, PrCitModels.resolveTints(potionRule, Map.of(id("potion"), clientPotion)));
    }

    @Test
    void injectsTextureOverridesIntoTemplateModelsAndResolvesHandheldTransforms() {
        // 1. Claymore pattern: parent builtin/generated with custom display transforms and NO textures in JSON
        ItemTransform greatswordHand = new ItemTransform(
                new Vector3f(0, -90, 55), new Vector3f(0, 5.5f, 1), new Vector3f(1.7f, 1.7f, 0.85f));
        ItemTransforms greatswordTransforms = new ItemTransforms(
                ItemTransform.NO_TRANSFORM, greatswordHand,
                ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM,
                ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM,
                ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM,
                ItemTransform.NO_TRANSFORM, com.google.common.collect.ImmutableMap.of());
        ResolvedModel builtinGenerated = new StubResolvedModel(
                id("builtin/generated"),
                new CuboidModel(null, null, null, null, TextureSlots.Data.EMPTY, null),
                null);
        ResolvedModel claymoreTemplate = new StubResolvedModel(
                id("optifine/cit/item/claymore"),
                new CuboidModel(null, UnbakedModel.GuiLight.FRONT, null, greatswordTransforms, TextureSlots.Data.EMPTY, id("builtin/generated")),
                builtinGenerated);

        Identifier claymoreSprite = id("optifine/cit/item/diamond_sword/claymore");
        ResolvedModel overridden = PrCitBaker.applyTextureOverrides(
                id("cit_model/0"),
                id("optifine/cit/item/claymore"),
                claymoreTemplate,
                Map.of("layer0", claymoreSprite));

        TextureSlots resolvedSlots = overridden.getTopTextureSlots();
        assertEquals(new Material(claymoreSprite), resolvedSlots.getMaterial("layer0"));
        assertEquals(new Material(claymoreSprite), resolvedSlots.getMaterial("particle"),
                "builtin/generated template without particle must alias particle to #layer0");
        assertEquals(greatswordHand, overridden.getTopTransforms().thirdPersonRightHand());

        // 2. Pure 2D CIT sword transform source resolution: diamond_sword -> item/diamond_sword (carrying item/handheld transforms)
        ItemTransform handheldRight = new ItemTransform(
                new Vector3f(0, -90, 55), new Vector3f(0, 4.0f, 0.5f), new Vector3f(0.85f, 0.85f, 0.85f));
        ItemTransforms handheldTransforms = new ItemTransforms(
                ItemTransform.NO_TRANSFORM, handheldRight,
                ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM,
                ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM,
                ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM,
                ItemTransform.NO_TRANSFORM, com.google.common.collect.ImmutableMap.of());
        ResolvedModel itemHandheld = new StubResolvedModel(
                id("item/handheld"),
                new CuboidModel(null, UnbakedModel.GuiLight.FRONT, null, handheldTransforms, TextureSlots.Data.EMPTY, id("item/generated")),
                null);
        ResolvedModel diamondSwordModel = new StubResolvedModel(
                id("item/diamond_sword"),
                new CuboidModel(null, null, null, null, TextureSlots.Data.EMPTY, id("item/handheld")),
                itemHandheld);
        ClientItem diamondSwordClient = new ClientItem(
                new CuboidItemModelWrapper.Unbaked(id("item/diamond_sword"), Optional.empty(), List.of()),
                ClientItem.Properties.DEFAULT);
        Map<Identifier, ResolvedModel> pool = Map.of(
                id("item/handheld"), itemHandheld,
                id("item/diamond_sword"), diamondSwordModel);

        Identifier sourceId = PrCitBaker.resolveTransformSourceId(
                id("diamond_sword"), Map.of(id("diamond_sword"), diamondSwordClient), pool);
        assertEquals(id("item/diamond_sword"), sourceId);
        assertEquals(handheldRight, pool.get(sourceId).getTopTransforms().thirdPersonRightHand());
    }
}
