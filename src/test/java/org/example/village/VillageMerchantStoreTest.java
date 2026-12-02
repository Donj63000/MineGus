package org.example.village;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Villager;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VillageMerchantStoreTest {
    @TempDir
    Path directory;

    private Plugin plugin;

    @BeforeEach
    void setUp() {
        plugin = mock(Plugin.class);
        when(plugin.getName()).thenReturn("MineGus");
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger(getClass().getName()));
    }

    @Test
    void restoresMerchantIdentityAndConfirmedDeathAcrossRestart() {
        VillageMerchantStore.Key key = new VillageMerchantStore.Key(
                7, VillageEntityManager.MerchantType.MINER);
        VillageMerchantStore.Anchor anchor = new VillageMerchantStore.Anchor(
                UUID.randomUUID(), 1.5, 65, -2.5);
        VillageMerchantStore.Entry original =
                new VillageMerchantStore.Entry(key, anchor, UUID.randomUUID());
        VillageMerchantStore store = new VillageMerchantStore(plugin);
        store.put(original);
        assertTrue(store.save());

        VillageMerchantStore restarted = new VillageMerchantStore(plugin);
        assertEquals(original, restarted.get(key));
        restarted.put(original.withEntity(null));
        assertTrue(restarted.save());

        VillageMerchantStore afterDeath = new VillageMerchantStore(plugin);
        assertEquals(anchor, afterDeath.get(key).anchor());
        assertNull(afterDeath.get(key).entityId());
        afterDeath.removeVillage(key.villageId(), true);
        assertTrue(afterDeath.save());
        assertTrue(new VillageMerchantStore(plugin).isRetired(7));
    }

    @Test
    void adoptsLegacyMerchantAndWaitsForDeathEvenWhenItsEntityIsUnavailable() {
        World world = mock(World.class);
        UUID worldId = UUID.randomUUID();
        when(world.getUID()).thenReturn(worldId);
        Chunk chunk = mock(Chunk.class);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.getChunkAt(any(Location.class))).thenReturn(chunk);
        when(chunk.isEntitiesLoaded()).thenReturn(true);

        Villager merchant = mock(Villager.class);
        when(merchant.getCustomName()).thenReturn("§eMineur");
        when(merchant.getLocation()).thenReturn(new Location(world, 1, 65, 1));
        when(merchant.getUniqueId()).thenReturn(UUID.randomUUID());
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(merchant.getPersistentDataContainer()).thenReturn(data);
        when(data.get(new NamespacedKey(plugin, "village_id"), PersistentDataType.INTEGER))
                .thenReturn(7);

        VillageEntityManager.adoptMerchant(plugin, merchant);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(worldId)).thenReturn(world);
            VillageEntityManager.guardMerchants(plugin);
        }
        verify(world, never()).spawnEntity(any(Location.class), any(org.bukkit.entity.EntityType.class));
        VillageMerchantStore.Key key = new VillageMerchantStore.Key(
                7, VillageEntityManager.MerchantType.MINER);
        assertEquals(merchant.getUniqueId(), new VillageMerchantStore(plugin).get(key).entityId());

        VillageEntityManager.markMerchantDead(plugin, merchant);
        assertNull(new VillageMerchantStore(plugin).get(key).entityId());
    }
}
