package net.pryzma.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.pryzma.core.match.PrRangeList;
import net.pryzma.core.res.PrPaths;
import net.pryzma.core.res.PrProperties;

class PrCitRuleTest {
    /** An item stack as a rule reads it. */
    record Stack(Identifier item, int damage, int maxDamage, int count, List<Identifier> ids,
            List<Integer> levels, CompoundTag all, boolean offHand) implements PrCitItem {
        static Stack of(String id) {
            return new Stack(mc(id), 0, 0, 1, List.of(), List.of(), new CompoundTag(), false);
        }

        Stack with(String component, Tag value) {
            CompoundTag copy = all.copy();
            copy.put(component, value);
            return new Stack(item, damage, maxDamage, count, ids, levels, copy, offHand);
        }

        /** A custom name as the game stores it: the component's JSON text in a string tag. */
        Stack named(String json) {
            return with("minecraft:custom_name", StringTag.valueOf(json));
        }

        Stack damaged(int value, int max) {
            return new Stack(item, value, max, count, ids, levels, all, offHand);
        }

        Stack enchanted(String id, int level) {
            List<Identifier> i = new ArrayList<>(ids);
            List<Integer> l = new ArrayList<>(levels);
            i.add(mc(id));
            l.add(level);
            return new Stack(item, damage, maxDamage, count, i, l, all, offHand);
        }

        Stack inOffHand() {
            return new Stack(item, damage, maxDamage, count, ids, levels, all, true);
        }

        @Override
        public int enchantments() {
            return ids.size();
        }

        @Override
        public Identifier enchantment(int index) {
            return ids.get(index);
        }

        @Override
        public int enchantmentLevel(int index) {
            return levels.get(index);
        }

        @Override
        public Tag components(String id) {
            if (id.equals("*")) {
                return all.copy();
            }
            CompoundTag root = new CompoundTag();
            if (all.contains(id)) {
                root.put(id, all.get(id));
            }
            return root;
        }
    }

    private final List<String> warnings = new ArrayList<>();

    private static Identifier mc(String id) {
        return Identifier.parse(id);
    }

    private PrCitRule parse(String path, String text) {
        return PrCitRule.parse(PrProperties.parse(mc("optifine/cit/" + path), text), warnings::add);
    }

    @Test
    void namedModelRuleOfTheTwilightPack() {
        PrCitRule rule = parse("weapons/amethyst_greatblade.properties", """
                type=item
                matchItems=iron_sword wooden_sword
                nbt.display.Name=ipattern:*amethyst greatblade*
                model=./amethyst_greatblade
                weight=2
                """);
        assertNotNull(rule, warnings::toString);
        assertEquals(List.of(mc("iron_sword"), mc("wooden_sword")), rule.items);
        assertEquals(mc("optifine/cit/weapons/amethyst_greatblade"), rule.model);
        assertNull(rule.texture, "a rule with a model takes no texture from its file name");
        assertEquals(2, rule.weight);

        Stack sword = Stack.of("iron_sword");
        assertTrue(rule.matches(sword.named("\"The Amethyst Greatblade\"")), "plain name, any case");
        assertTrue(rule.matches(sword.named("{\"italic\":false,\"text\":\"Amethyst GREATBLADE\"}")), "styled name");
        assertFalse(rule.matches(sword.named("\"Ruby Blade\"")));
        assertFalse(rule.matches(sword), "an unnamed item has no custom_name component");
    }

    @Test
    void subModelsSubTexturesAndEnchantments() {
        PrCitRule shield = parse("shields/azure_sabre_shield.properties", """
                matchItems=minecraft:shield
                nbt.display.Name=ipattern:*azure sabre*
                model=./azure_sabre
                model.shield_blocking=./azure_sabre_blocking
                """);
        assertEquals(Map.of("shield_blocking", mc("optifine/cit/shields/azure_sabre_blocking")), shield.models);

        PrCitRule rod = parse("0_fishing_rod/properties/lure.properties", """
                items=fishing_rod
                texture=optifine/cit/0_fishing_rod/lure
                texture.fishing_rod_cast=optifine/cit/0_fishing_rod/lure_cast
                enchantments=lure
                weight=-9
                """);
        assertEquals(mc("optifine/cit/0_fishing_rod/lure.png"), rod.texture, "a rooted name is not taken relative");
        assertEquals(mc("optifine/cit/0_fishing_rod/lure_cast.png"), rod.textures.get("fishing_rod_cast"));
        assertEquals(mc("optifine/cit/0_fishing_rod/lure"), PrCitRule.spriteOf(rod.texture));
        assertEquals(-9, rod.weight);
        assertEquals(Set.of(mc("lure")), rod.enchantments);
        assertTrue(rod.matches(Stack.of("fishing_rod").enchanted("lure", 2)));
        assertFalse(rod.matches(Stack.of("fishing_rod").enchanted("luck_of_the_sea", 3)));
    }

    @Test
    void componentKeysKeepTheirColonAndTextureComesFromTheFileName() {
        PrCitRule rule = parse("burst/rocket1.properties", """
                type=item
                items=firework_rocket
                components.minecraft:fireworks.flight_duration=1
                components.minecraft:fireworks.explosions.0.shape=burst
                """);
        assertNotNull(rule, warnings::toString);
        assertEquals(2, rule.components.length, "both conditions survive the colon in their keys");
        assertEquals(mc("optifine/cit/burst/rocket1.png"), rule.texture);

        Stack rocket = Stack.of("firework_rocket").with("minecraft:fireworks", fireworks(1, "burst"));
        assertTrue(rule.matches(rocket));
        assertFalse(rule.matches(Stack.of("firework_rocket").with("minecraft:fireworks", fireworks(2, "burst"))));
        assertFalse(rule.matches(Stack.of("firework_rocket").with("minecraft:fireworks", fireworks(1, "star"))));

        PrCitRule byName = parse("tools/diamond_sword.properties", "texture=./shiny\n");
        assertEquals(List.of(mc("diamond_sword")), byName.items, "items default to the file name");
        assertEquals(mc("optifine/cit/tools/shiny.png"), byName.texture);
    }

    private static CompoundTag fireworks(int flight, String shape) {
        CompoundTag explosion = new CompoundTag();
        explosion.putString("shape", shape);
        ListTag explosions = new ListTag();
        explosions.add(explosion);
        CompoundTag tag = new CompoundTag();
        tag.put("flight_duration", ByteTag.valueOf((byte) flight));
        tag.put("explosions", explosions);
        return tag;
    }

    @Test
    void rangesFollowOptiFine() {
        PrRangeList upTo = PrCitRule.parseRanges("-5", warnings::add);
        assertTrue(upTo.contains(0) && upTo.contains(5) && !upTo.contains(6), "-5 is 0..5");
        PrRangeList from = PrCitRule.parseRanges("5-", warnings::add);
        assertTrue(from.contains(65535) && !from.contains(65536) && !from.contains(4), "5- is 5..65535");
        assertTrue(PrCitRule.parseRanges("3-1", warnings::add).contains(2), "reversed bounds swap");
        assertTrue(warnings.isEmpty());
        assertNull(PrCitRule.parseRanges("1,2", warnings::add), "only spaces separate");
        assertNull(PrCitRule.parseRanges("1-2-3", warnings::add));
        assertEquals(2, warnings.size());

        PrCitRule percent = parse("a/pick.properties", "items=iron_pickaxe\ntexture=x\ndamage=50%-100%\n");
        assertTrue(percent.matches(Stack.of("iron_pickaxe").damaged(125, 250)));
        assertFalse(percent.matches(Stack.of("iron_pickaxe").damaged(100, 250)));
        PrCitRule masked = parse("a/masked.properties", "items=iron_pickaxe\ntexture=x\ndamage=2\ndamageMask=3\n");
        assertTrue(masked.matches(Stack.of("iron_pickaxe").damaged(6, 250)), "6 & 3 is 2");
    }

    @Test
    void enchantmentsAcceptLegacyIdsAndLevelsCheckEveryEnchantment() {
        PrCitRule rule = parse("a/sharp.properties", "items=iron_sword\ntexture=x\nenchantmentIDs=16 mending\nenchantmentLevels=3-\n");
        assertEquals(Set.of(mc("sharpness"), mc("mending")), rule.enchantments);
        // OptiFine compares the levels of all enchantments, so unbreaking III satisfies 3- here.
        assertTrue(rule.matches(Stack.of("iron_sword").enchanted("sharpness", 1).enchanted("unbreaking", 3)));
        assertFalse(rule.matches(Stack.of("iron_sword").enchanted("sharpness", 1)));
        assertFalse(rule.matches(Stack.of("iron_sword").enchanted("unbreaking", 3)), "no named enchantment");
    }

    @Test
    void handAndInvalidRules() {
        PrCitRule off = parse("a/off.properties", "items=torch\ntexture=x\nhand=off\n");
        assertTrue(off.matches(Stack.of("torch").inOffHand()));
        assertFalse(off.matches(Stack.of("torch")));

        assertRejected("type=bogus\nitems=torch\ntexture=x\n", "Unknown method");
        assertRejected("items=torch\ntexture=x\nnbt.Foo=bar\n", "Invalid NBT check");
        assertRejected("type=armor\nitems=diamond_chestplate\n", "No texture or model");
        assertRejected("type=enchantment\ntexture=x\n", "No enchantmentIDs");

        PrCitRule both = parse("a/both.properties", "items=torch\ntexture=x\ncomponents.~custom_name=a\nnbt.Foo=bar\n");
        assertNotNull(both, "components win and nbt keys are then ignored");
        assertEquals("minecraft:custom_name", both.components[0].head());
        PrCitRule lore = parse("a/lore.properties", "items=torch\ntexture=x\nnbt.display.Lore.0=pattern:*old*\n");
        assertEquals("minecraft:lore", lore.components[0].head());
    }

    private void assertRejected(String text, String reason) {
        warnings.clear();
        assertNull(parse("a/rejected.properties", text), text);
        assertTrue(warnings.stream().anyMatch(w -> w.startsWith(reason)), () -> reason + " not in " + warnings);
    }

    @Test
    void rulesSortByLayerThenWeightThenPath() {
        PrCitRule a = parse("a/a.properties", "items=torch\ntexture=x\nweight=1\n");
        PrCitRule b = parse("a/b.properties", "items=torch\ntexture=x\nweight=5\n");
        PrCitRule c = parse("a/c.properties", "items=torch\ntexture=x\nweight=100\nlayer=1\n");
        PrCitRule d = parse("a/d.properties", "items=torch\ntexture=x\nweight=1\n");
        List<PrCitRule> rules = new ArrayList<>(List.of(c, d, a, b));
        rules.sort(PrCitRule.ORDER);
        assertEquals(List.of(b, a, d, c), rules);
    }

    @Test
    void legacyPotionValuesAndImageRules() {
        assertEquals(8229, PrCitPotions.damage("minecraft:strong_healing", false));
        assertEquals(8229 | PrCitPotions.SPLASH, PrCitPotions.damage("minecraft:strong_healing", true));
        assertEquals(0, PrCitPotions.damage("minecraft:water", false));
        assertEquals(0, PrCitPotions.damage(null, false));
        assertEquals(-1, PrCitPotions.damage("somemod:tea", false));

        PrProperties image = PrCitPotions.imageRule(mc("optifine/cit/potion/splash/heal.png"), "splash");
        PrCitRule rule = PrCitRule.parse(image, warnings::add);
        assertNotNull(rule, warnings::toString);
        assertEquals(List.of(mc("splash_potion")), rule.items);
        assertTrue(rule.matches(Stack.of("splash_potion").damaged(PrCitPotions.damage("minecraft:strong_healing", true), 0)));
        assertFalse(rule.matches(Stack.of("splash_potion").damaged(PrCitPotions.damage("minecraft:poison", true), 0)));
        assertEquals(List.of(mc("item/potion_overlay"), mc("optifine/cit/potion/splash/heal")), PrCitModels.layers(rule),
                "the tinted overlay stays under the custom bottle");

        assertNull(PrCitPotions.imageRule(mc("optifine/cit/potion/normal/heal_n.png"), "normal"));
        assertNull(PrCitPotions.imageRule(mc("optifine/cit/potion/normal/unknown.png"), "normal"));
        PrCitRule bottle = PrCitRule.parse(PrCitPotions.imageRule(mc("optifine/cit/potion/normal/empty.png"), "normal"), warnings::add);
        assertEquals(List.of(mc("glass_bottle")), bottle.items);

        PrCitRule leather = parse("armor/red_cap.properties", "items=leather_helmet\ntexture=./red\n");
        assertEquals(List.of(mc("optifine/cit/armor/red"), mc("item/leather_helmet_overlay")), PrCitModels.layers(leather));
    }

    @Test
    void modelReferencesResolveBesideTheModel() {
        JsonObject json = JsonParser.parseString("""
                {"parent": "./ender_golem_q",
                 "textures": {"0": "./item/wooden_tonfa", "1": "#0", "2": "minecraft:block/dragon",
                              "3": "mcpatcher/cit/x/y.png", "4": "textures/item/stick"},
                 "overrides": [{"predicate": {"pulling": 1}, "model": "./bow_pulling_0"}]}
                """).getAsJsonObject();
        PrCitModelJson.resolve(json, "optifine/cit/weapons");
        JsonObject textures = json.getAsJsonObject("textures");
        assertEquals("optifine/cit/weapons/ender_golem_q", json.get("parent").getAsString());
        assertEquals("optifine/cit/weapons/item/wooden_tonfa", textures.get("0").getAsString());
        assertEquals("#0", textures.get("1").getAsString());
        assertEquals("minecraft:block/dragon", textures.get("2").getAsString());
        assertEquals("optifine/cit/x/y", textures.get("3").getAsString());
        assertEquals("item/stick", textures.get("4").getAsString());
        assertEquals(List.of(mc("optifine/cit/weapons/ender_golem_q"), mc("optifine/cit/weapons/bow_pulling_0")),
                PrCitModelJson.dependencies(json));
        assertEquals(4, PrCitModelJson.textures(json).size());
    }

    @Test
    void enchantmentLayersOnePerLayerByWeightAndItem() {
        PrCitEntry weak = glint("weak", "enchantmentIDs=sharpness\nlayer=0\nweight=1\n");
        PrCitEntry strong = glint("strong", "enchantmentIDs=sharpness\nlayer=0\nweight=5\n");
        PrCitEntry tough = glint("tough", "enchantmentIDs=unbreaking\nlayer=1\n");
        PrCitEntry diamondOnly = glint("diamond", "enchantmentIDs=mending\nlayer=2\nitems=diamond_sword\n");
        Map<Identifier, PrCitEntry[]> byEnchantment = Map.of(
                mc("sharpness"), new PrCitEntry[] {strong, weak},
                mc("unbreaking"), new PrCitEntry[] {tough},
                mc("mending"), new PrCitEntry[] {diamondOnly});
        Stack sword = Stack.of("iron_sword").enchanted("sharpness", 5).enchanted("unbreaking", 3).enchanted("mending", 1);

        PrCitGlint.Effects effects = PrCit.selectEffects(index(byEnchantment, PrCitGlobal.DEFAULT), sword);
        assertEquals(List.of(strong, tough), List.of(effects.entries()), "one per layer, the heavier wins; mending is diamond only");
        float[] average = effects.strengths(PrCitGlobal.DEFAULT);
        assertEquals(5 / 8.0F, average[0], 1e-6F);
        assertEquals(3 / 8.0F, average[1], 1e-6F);
        PrCitGlobal layered = new PrCitGlobal(true, PrCitGlobal.Method.LAYERED, Integer.MAX_VALUE, 0.5F);
        assertEquals(1.0F, effects.strengths(layered)[1]);

        PrCitGlobal capped = new PrCitGlobal(true, PrCitGlobal.Method.AVERAGE, 1, 0.5F);
        assertEquals(List.of(strong), List.of(PrCit.selectEffects(index(byEnchantment, capped), sword).entries()));
        assertTrue(PrCit.selectEffects(index(byEnchantment, PrCitGlobal.DEFAULT), Stack.of("iron_sword")).isEmpty());
    }

    @Test
    void armorLayerFallbackResolvesEquipmentPaths() {
        PrCitRule rule = parse("armor/red.properties",
                "type=armor\nitems=diamond_chestplate diamond_leggings\n"
                        + "texture.diamond_layer_1=./red_1\ntexture.diamond_layer_2=./red_2\n");
        assertNotNull(rule, warnings::toString);
        Identifier red1 = mc("optifine/cit/armor/red_1.png");
        Identifier red2 = mc("optifine/cit/armor/red_2.png");
        PrCitEntry entry = PrCitEntry.plain(rule, null,
                Map.of("diamond_layer_1", red1, "diamond_layer_2", red2), 16);

        assertEquals(red1, PrCit.resolveArmorTexture(entry, mc("textures/entity/equipment/humanoid/diamond.png")));
        assertEquals(red2, PrCit.resolveArmorTexture(entry, mc("textures/entity/equipment/humanoid_leggings/diamond.png")));
        Identifier direct = mc("optifine/cit/armor/direct.png");
        PrCitEntry directEntry = PrCitEntry.plain(rule, null,
                Map.of("diamond", direct, "diamond_layer_1", red1), 16);
        assertEquals(direct, PrCit.resolveArmorTexture(directEntry, mc("textures/entity/equipment/humanoid/diamond.png")));
    }

    @Test
    void legacyNbtEnchantmentsAndKeyedTexturesMatchRealPacks() {
        // miles's Enchanted Weapons pattern: nbt.Enchantments.0.id / 1.id without enchantments=
        PrCitRule combo = parse("d_sword/properties/1.sharpness.fire_aspect.properties", """
                items=diamond_sword
                texture=optifine/cit/d_sword/sh_fi
                nbt.Enchantments.0.id=iregex:(minecraft:fire_aspect|minecraft:sharpness)
                nbt.Enchantments.1.id=iregex:(minecraft:fire_aspect|minecraft:sharpness)
                """);
        assertNotNull(combo, warnings::toString);
        assertTrue(combo.matches(Stack.of("diamond_sword").enchanted("sharpness", 5).enchanted("fire_aspect", 2)));
        assertTrue(combo.matches(Stack.of("diamond_sword").enchanted("fire_aspect", 1).enchanted("sharpness", 3)));
        assertFalse(combo.matches(Stack.of("diamond_sword").enchanted("sharpness", 5)));
        assertFalse(combo.matches(Stack.of("diamond_sword")));

        PrCitRule levelCheck = parse("books/max_sharp.properties", """
                items=enchanted_book
                texture=./max_sharp
                nbt.StoredEnchantments.*.id=minecraft:sharpness
                nbt.StoredEnchantments.*.lvl=range:5-10
                """);
        assertNotNull(levelCheck, warnings::toString);
        assertTrue(levelCheck.matches(Stack.of("enchanted_book").enchanted("sharpness", 5)));
        assertFalse(levelCheck.matches(Stack.of("enchanted_book").enchanted("sharpness", 4)));

        // Mickey Joe's spectral crossbow pattern: nbt.ChargedProjectiles.0.id
        PrCitRule spectral = parse("crossbow/bee_spectral.properties", """
                items=crossbow
                model=./bee_spectral
                nbt.ChargedProjectiles.0.id=minecraft:spectral_arrow
                """);
        assertNotNull(spectral, warnings::toString);
        assertEquals("minecraft:charged_projectiles", spectral.components[0].head());

        // Kal's Grimdark Tools pattern: texture.<item_name>=... without bare texture=
        PrCitRule broadsword = parse("classic/custom_rule.properties", """
                type=item
                matchItems=diamond_sword
                texture.diamond_sword=diamond_broadsword
                nbt.display.Name=ipattern:*broadsword*
                """);
        assertNotNull(broadsword, warnings::toString);
        assertNull(broadsword.texture, "explicit texture.<key> prevents inventing custom_rule.png");
        assertEquals(List.of(mc("optifine/cit/classic/diamond_broadsword")),
                PrCitModels.layers(broadsword, mc("diamond_sword")));
        assertEquals(mc("optifine/cit/classic/diamond_broadsword"),
                PrCitModels.modelTextureOverrides(broadsword, mc("diamond_sword")).get("layer0"));
    }

    @Test
    void lenientJsonAndShortOrSiblingModelParents() {
        JsonObject trailingComma = PrCitModelJson.parseLenient("""
                {
                  // comment inside CIT model JSON
                  "credit": "http://example.com/keep, }",
                  "parent": "generated",
                  "textures": {
                    "layer0": "./blade",
                  },
                  "elements": [
                    {"from": [0, 0, 0], "to": [1, 1, 1]}, /* block comment */
                  ],
                }
                """).getAsJsonObject();
        PrCitModelJson.resolve(trailingComma, "optifine/cit/bows");
        assertEquals("http://example.com/keep, }", trailingComma.get("credit").getAsString());
        assertEquals("item/generated", trailingComma.get("parent").getAsString());
        assertEquals(1, trailingComma.getAsJsonArray("elements").size(), "trailing array comma must not add JsonNull");
        assertEquals("item/handheld", PrCitModelJson.modelRef("handheld", "optifine/cit/weapons"));
        assertEquals("optifine/cit/bows/diamond", PrCitModelJson.modelRef("diamond", "optifine/cit/bows"));
    }

    @Test
    void citresewnAndMcpatcherPathsFoldAndMultiLineConditionsAllHold() {
        assertEquals(mc("optifine/cit/glints/azure.properties"),
                PrPaths.logical(mc("citresewn/cit/glints/azure.properties")));
        assertEquals(mc("optifine/cit/glints/azure.properties"),
                PrPaths.logical(mc("mcpatcher/cit/glints/azure.properties")));
        assertEquals(mc("citresewn/cit/glints/azure.properties"),
                PrPaths.citresewnAlias(mc("optifine/cit/glints/azure.properties")));
        assertEquals("optifine/cit/glints/textures/base/base_glint_azure.png",
                PrPaths.resolve("./../../textures/base/base_glint_azure.png",
                        "optifine/cit/glints/properties/layer0_base_glint"));
        assertEquals("optifine/cit/weapons/shared/hilt.json",
                PrPaths.resolve("../shared/hilt.json", "optifine/cit/weapons/swords"));

        PrCitRule fromCitResewn = PrCitRule.parse(
                PrProperties.parse(PrPaths.logical(mc("citresewn/cit/pack/dual_lore.properties")), """
                        type=item
                        items=diamond_sword
                        texture=citresewn/cit/pack/dual_blade
                        nbt.display.Lore.*=ipattern:*frost*
                        nbt.display.Lore.*=ipattern:*eternal*
                        enchantment_levels=2-5
                        """),
                warnings::add);
        assertNotNull(fromCitResewn, warnings::toString);
        assertEquals(mc("optifine/cit/pack/dual_blade.png"), fromCitResewn.texture);
        assertEquals(2, fromCitResewn.components.length, "duplicate nbt.display.Lore.* keys must both survive");

        ListTag bothLore = new ListTag();
        bothLore.add(StringTag.valueOf("\"Blade of Frost\""));
        bothLore.add(StringTag.valueOf("\"Eternal Edge\""));
        ListTag oneLore = new ListTag();
        oneLore.add(StringTag.valueOf("\"Blade of Frost\""));

        assertTrue(fromCitResewn.matches(Stack.of("diamond_sword").enchanted("sharpness", 3).with("minecraft:lore", bothLore)));
        assertFalse(fromCitResewn.matches(Stack.of("diamond_sword").enchanted("sharpness", 3).with("minecraft:lore", oneLore)),
                "both Lore lines are required");
        assertFalse(fromCitResewn.matches(Stack.of("diamond_sword").enchanted("sharpness", 1).with("minecraft:lore", bothLore)),
                "snake_case enchantment_levels=2-5 filters out level 1");
    }

    @Test
    void customGlintWithoutEnchantmentIdsAndGlintBlendColorScaling() {
        PrCitRule azureGlint = parse("glints/azure.properties", """
                type=enchantment
                texture=./azure_glint
                blend=glint
                speed=1.5
                rotation=35
                r=0.25
                g=0.5
                b=1.0
                a=0.8
                useGlint=false
                nbt.display.Name=ipattern:*#azure#*
                """);
        assertNotNull(azureGlint, warnings::toString);
        assertNull(azureGlint.enchantments, "selector-driven glint needs no enchantmentIDs");
        assertEquals(PrCitBlend.GLINT, azureGlint.blend);

        int packed = PrCitGlint.layerColor(azureGlint, 0.5F);
        // GLINT uses Strength.RGB: base (0.5, 0.5, 0.5, 1.0) multiplied by (0.25, 0.5, 1.0, 0.8)
        assertEquals(Math.round(0.8F * 255), ARGB.alpha(packed), 1);
        assertEquals(Math.round(0.125F * 255), ARGB.red(packed), 1);
        assertEquals(Math.round(0.25F * 255), ARGB.green(packed), 1);
        assertEquals(Math.round(0.5F * 255), ARGB.blue(packed), 1);

        PrCitEntry entry = PrCitEntry.plain(azureGlint, azureGlint.texture, Map.of(), 32);
        PrCitIndex idx = new PrCitIndex(Map.of(), Map.of(), new PrCitEntry[] {entry}, PrCitGlobal.DEFAULT, 1);

        PrCitGlint.Effects hit = PrCit.selectEffects(idx, Stack.of("diamond_sword").named("\"Sword #azure#\""));
        assertEquals(List.of(entry), List.of(hit.entries()), "matches even an unenchanted renamed sword");
        assertFalse(hit.vanilla(), "useGlint=false suppresses default purple foil");
        assertEquals(1.0F, hit.strengths(PrCitGlobal.DEFAULT)[0], 1e-6F);

        assertTrue(PrCit.selectEffects(idx, Stack.of("diamond_sword").named("\"Plain Sword\"")).isEmpty());
    }

    private PrCitEntry glint(String name, String text) {
        PrCitRule rule = parse("glint/" + name + ".properties", "type=enchantment\ntexture=./" + name + "\n" + text);
        assertNotNull(rule, warnings::toString);
        return PrCitEntry.plain(rule, rule.texture, Map.of(), 16);
    }

    private static PrCitIndex index(Map<Identifier, PrCitEntry[]> enchantments, PrCitGlobal global) {
        return new PrCitIndex(Map.of(), enchantments, global, enchantments.size());
    }
}
