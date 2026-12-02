package org.example.village;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.example.AugustinServerMock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.OptionalDouble;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VillageTreasuryManagerTest {

    private ServerMock server;

    @BeforeEach
    void setUp() {
        /*
         * ItemStack#getItemMeta délègue à l'ItemFactory du serveur. Le serveur
         * minimal MockBukkit rend donc le test identique à l'exécution Paper.
         */
        server = AugustinServerMock.mock();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            MockBukkit.unmock();
        }
    }

    @Test
    void fullnessRequiresAllContainerChunksBeforeReportingARatio() {
        VillageTreasury treasury = mock(VillageTreasury.class);
        when(treasury.containers()).thenReturn(List.of(
                new VillageTreasury.BlockPoint(0, 40, 0),
                new VillageTreasury.BlockPoint(16, 40, 0)));
        World world = mock(World.class);
        Block block = mock(Block.class);
        Container container = mock(Container.class);
        Inventory inventory = mock(Inventory.class);
        when(world.getBlockAt(0, 40, 0)).thenReturn(block);
        when(world.getBlockAt(16, 40, 0)).thenReturn(block);
        when(block.getState()).thenReturn(container);
        when(container.getInventory()).thenReturn(inventory);
        when(inventory.getStorageContents()).thenReturn(
                new ItemStack[]{new ItemStack(Material.GOLD_INGOT), null});
        when(world.isChunkLoaded(0, 0)).thenReturn(true);

        assertEquals(OptionalDouble.empty(),
                VillageTreasuryManager.calculateFullness(treasury, world));
        verify(world, never()).getBlockAt(16, 40, 0);

        when(world.isChunkLoaded(1, 0)).thenReturn(true);
        assertEquals(OptionalDouble.of(0.5),
                VillageTreasuryManager.calculateFullness(treasury, world));
    }

    @Test
    void randomPoolIncludesSpawnerPotionsAndTechnicalItems() {
        assertTrue(VillageTreasuryManager.eligibleMaterials()
                .contains(Material.SPAWNER));
        assertTrue(VillageTreasuryManager.eligibleMaterials()
                .contains(Material.POTION));
        assertTrue(VillageTreasuryManager.eligibleMaterials()
                .contains(Material.COMMAND_BLOCK));
        assertFalse(VillageTreasuryManager.eligibleMaterials()
                .stream()
                .anyMatch(Material::isAir));
        assertFalse(VillageTreasuryManager.eligibleMaterials()
                .stream()
                .anyMatch(Material::isLegacy));
    }

    @Test
    void generatedTaxAlwaysRespectsItsOwnStackLimit() {
        VillageTreasurySettings settings =
                new VillageTreasurySettings(
                        true,
                        1,
                        60,
                        20L,
                        512,
                        256,
                        1,
                        1,
                        64,
                        6,
                        true,
                        30
                );
        Random random = new Random(4_321L);

        for (int index = 0; index < 2_000; index++) {
            ItemStack item = VillageTreasuryManager.createRandomTaxItem(
                    random,
                    settings
            );
            assertFalse(item.getType().isAir());
            assertTrue(item.getAmount() >= 1);
            assertTrue(item.getAmount() <= item.getMaxStackSize());
        }
    }

    @Test
    void insertsAStackAtomicallyAcrossSimilarAndEmptySlots() {
        Inventory inventory = mock(Inventory.class);
        when(inventory.getStorageContents()).thenReturn(new ItemStack[]{
                new ItemStack(Material.GOLD_INGOT, 60),
                null
        });

        assertTrue(VillageTreasuryManager.insertWholeStack(
                inventory,
                new ItemStack(Material.GOLD_INGOT, 10)
        ));

        ArgumentCaptor<ItemStack[]> captor =
                ArgumentCaptor.forClass(ItemStack[].class);
        verify(inventory).setStorageContents(captor.capture());
        ItemStack[] written = captor.getValue();
        assertEquals(64, written[0].getAmount());
        assertEquals(6, written[1].getAmount());
    }

    @Test
    void leavesTheInventoryUntouchedWhenTheWholeTaxDoesNotFit() {
        Inventory inventory = mock(Inventory.class);
        when(inventory.getStorageContents()).thenReturn(new ItemStack[]{
                new ItemStack(Material.DIAMOND, 64)
        });

        assertFalse(VillageTreasuryManager.insertWholeStack(
                inventory,
                new ItemStack(Material.GOLD_INGOT, 1)
        ));
        verify(inventory, never()).setStorageContents(
                org.mockito.ArgumentMatchers.any(ItemStack[].class)
        );
    }
}
