package net.pryzma.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class PrKeyMappingsTest {

    @Test
    void placesPryzmaDirectlyAfterMovementAndAheadOfMiscAndRivalMods() {
        List<String> order = new ArrayList<>(List.of(
                "minecraft:movement",
                "rivalmod:aggressive_top",
                "minecraft:misc",
                "minecraft:gameplay",
                "pryzma:keybinds",
                "othermod:keys"
        ));

        PrKeyMappings.ensureSecondPositionIn(order, "minecraft:movement", "pryzma:keybinds");

        assertEquals(
                List.of(
                        "minecraft:movement",
                        "pryzma:keybinds",
                        "rivalmod:aggressive_top",
                        "minecraft:misc",
                        "minecraft:gameplay",
                        "othermod:keys"
                ),
                order
        );

        // Idempotent fast-path check
        PrKeyMappings.ensureSecondPositionIn(order, "minecraft:movement", "pryzma:keybinds");
        assertEquals("pryzma:keybinds", order.get(1));
    }

    @Test
    void followsMovementEvenIfAnotherModInsertedBeforeMovement() {
        List<String> order = new ArrayList<>(List.of(
                "weirdmod:zero",
                "minecraft:movement",
                "minecraft:misc"
        ));

        PrKeyMappings.ensureSecondPositionIn(order, "minecraft:movement", "pryzma:keybinds");

        assertEquals(
                List.of("weirdmod:zero", "minecraft:movement", "pryzma:keybinds", "minecraft:misc"),
                order
        );
    }

    @Test
    void allPryzmaKeybindIdsShareUnifiedPrKeyPrefix() {
        for (String id : List.of(PrKeyMappings.KEY_ZOOM, PrKeyMappings.KEY_TOGGLE_SHADERS, PrKeyMappings.KEY_MESH_VIEW)) {
            org.junit.jupiter.api.Assertions.assertTrue(id.startsWith("pr.key."), "Expected pr.key.* prefix, got: " + id);
        }
    }
}
