package org.example.village;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Villager;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.example.AugustinServerMock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VillageEntityManagerAnchorTest {

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void merchantAnchorsUseSpecializedVillageLocations() {
        AugustinServerMock.mock();
        Plugin plugin = MockBukkit.createMockPlugin();
        World world = mock(World.class);
        UUID worldId = UUID.randomUUID();
        when(world.getUID()).thenReturn(worldId);
        Chunk chunk = mock(Chunk.class);
        when(world.getChunkAt(any(Location.class))).thenReturn(chunk);
        when(world.spawnEntity(any(Location.class), any(EntityType.class))).thenAnswer(call -> {
            Location location = call.getArgument(0);
            EntityType type = call.getArgument(1);
            Entity entity = type == EntityType.IRON_GOLEM
                    ? mock(IronGolem.class)
                    : mock(Villager.class);
            PersistentDataContainer data = mock(PersistentDataContainer.class);
            when(entity.getPersistentDataContainer()).thenReturn(data);
            when(entity.getLocation()).thenReturn(location);
            when(entity.getUniqueId()).thenReturn(UUID.randomUUID());
            return entity;
        });

        Map<String, Location> anchors = Map.of(
                "service_yard", new Location(world, 10, 64, 10),
                "carpenter", new Location(world, 6, 66, 12),
                "forge", new Location(world, 20, 65, 5),
                "farm", new Location(world, -8, 64, 14),
                "pen", new Location(world, -16, 64, -4));
        int villageId = 42;
        VillagePopulationSettings settings = new VillagePopulationSettings(
                0, 0, 20, 1200, 2400, 4, 24, 3, 0);

        try {
            VillageEntityManager.spawnInitial(
                    plugin, new Location(world, 0, 64, 0), anchors, villageId, settings);
            VillageMerchantStore store = new VillageMerchantStore(plugin);
            assertEquals(5, store.snapshot().size());
            assertAnchor(store, villageId, VillageEntityManager.MerchantType.MINER,
                    worldId, 10.5, 65, 10.5);
            assertAnchor(store, villageId, VillageEntityManager.MerchantType.LUMBERJACK,
                    worldId, 6.5, 67, 12.5);
            assertAnchor(store, villageId, VillageEntityManager.MerchantType.FARMER,
                    worldId, -7.5, 65, 14.5);
            assertAnchor(store, villageId, VillageEntityManager.MerchantType.BREEDER,
                    worldId, -15.5, 65, -3.5);
            assertAnchor(store, villageId, VillageEntityManager.MerchantType.BLACKSMITH,
                    worldId, 20.5, 66, 5.5);
        } finally {
            VillageEntityManager.cleanupPopulation(plugin, villageId);
        }
    }

    private static void assertAnchor(
            VillageMerchantStore store, int villageId, VillageEntityManager.MerchantType type,
            UUID worldId, double x, double y, double z) {
        VillageMerchantStore.Key key = new VillageMerchantStore.Key(villageId, type);
        assertEquals(new VillageMerchantStore.Anchor(worldId, x, y, z), store.get(key).anchor());
    }
}
