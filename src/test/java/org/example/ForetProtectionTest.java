package org.example;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForetProtectionTest {
    @Test
    void neRevendiquePasUnCoffreExistantLorsDeLaCreation() {
        assertFalse(Foret.canBuildBaseOn(Material.CHEST, Material.CHEST, false));
        assertFalse(Foret.canBuildBaseOn(Material.BARREL, Material.OAK_LOG, false));
        assertTrue(Foret.canBuildBaseOn(Material.GRASS_BLOCK, Material.CHEST, false));
        assertTrue(Foret.canBuildBaseOn(Material.CHEST, Material.CHEST, true));
    }

    @Test
    void replanteSeulementSurUnSolAdapteEtUnCouvertRemplacable() {
        assertFalse(Foret.canPlantOn(Material.GRASS_BLOCK, Material.CHEST));
        assertFalse(Foret.canPlantOn(Material.BARREL, Material.AIR));
        assertFalse(Foret.canPlantOn(Material.DIRT, Material.WATER));
        assertTrue(Foret.canPlantOn(Material.DIRT, Material.AIR));
        assertTrue(Foret.canPlantOn(Material.GRASS_BLOCK, Material.SHORT_GRASS));
    }
}
