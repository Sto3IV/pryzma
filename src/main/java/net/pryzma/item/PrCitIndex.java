package net.pryzma.item;

import java.util.Map;

import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;

/**
 * The published CIT state: item, armor and elytra rules per item and enchantment rules per
 * enchantment, each list in rule precedence order, plus the global settings. Immutable once built.
 */
final class PrCitIndex {
    private static final PrCitEntry[] NO_ENTRIES = new PrCitEntry[0];
    static final PrCitIndex EMPTY = new PrCitIndex(Map.of(), Map.of(), NO_ENTRIES, PrCitGlobal.DEFAULT, 0);

    final Map<Item, PrCitEntry[]> items;
    final Map<Identifier, PrCitEntry[]> enchantments;
    /** {@code type=enchantment} rules matched by name, lore, item or damage without naming specific enchantment IDs. */
    final PrCitEntry[] anyEnchantments;
    final PrCitGlobal global;
    final int rules;

    PrCitIndex(Map<Item, PrCitEntry[]> items, Map<Identifier, PrCitEntry[]> enchantments, PrCitGlobal global, int rules) {
        this(items, enchantments, NO_ENTRIES, global, rules);
    }

    PrCitIndex(Map<Item, PrCitEntry[]> items, Map<Identifier, PrCitEntry[]> enchantments,
            PrCitEntry[] anyEnchantments, PrCitGlobal global, int rules) {
        this.items = items;
        this.enchantments = enchantments;
        this.anyEnchantments = anyEnchantments != null ? anyEnchantments : NO_ENTRIES;
        this.global = global;
        this.rules = rules;
    }

    boolean hasEnchantmentRules() {
        return !enchantments.isEmpty() || anyEnchantments.length > 0;
    }

    boolean isEmpty() {
        return items.isEmpty() && !hasEnchantmentRules() && global.useGlint();
    }
}
