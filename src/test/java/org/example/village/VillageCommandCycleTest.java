package org.example.village;

import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.example.AugustinServerMock;
import org.example.MinePlugin;
import org.example.Village;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VillageCommandCycleTest {

    private ServerMock server;
    @TempDir
    Path directory;

    @AfterEach
    void tearDown() {
        if (server != null) {
            MockBukkit.unmock();
        }
    }

    @Test
    void undoRestoresTileContentsAfterRestoringItsBlock() throws ReflectiveOperationException {
        MinePlugin plugin = mock(MinePlugin.class);
        PluginCommand command = stubPlugin(plugin);
        World world = mock(World.class);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        Block chest = mock(Block.class);
        Location position = new Location(world, 4, 65, 6);
        when(world.getBlockAt(4, 65, 6)).thenReturn(chest);
        when(world.getBlockAt(position)).thenReturn(chest);
        when(chest.getLocation()).thenReturn(position);
        when(chest.getType()).thenReturn(Material.CHEST);
        BlockData data = mock(BlockData.class);
        when(data.clone()).thenReturn(data);
        TileState snapshot = mock(TileState.class);
        when(snapshot.getBlockData()).thenReturn(data);
        when(chest.getState()).thenReturn(snapshot);
        when(snapshot.update(true, false)).thenReturn(true);

        Village village = new Village(plugin);
        VillageGenerationSession session = new VillageGenerationSession(7);
        Player player = playerIn(world);
        village.setBlockTracked(session, world, 4, 65, 6, Material.AIR);
        setField(village, "currentSession", session);
        setField(village, "currentSessionOwner", player.getUniqueId());

        assertTrue(village.onCommand(player, command, "village", new String[]{"undo"}));
        InOrder restoration = inOrder(chest, snapshot);
        restoration.verify(chest).setType(Material.AIR, false);
        restoration.verify(chest).setBlockData(data, false);
        restoration.verify(snapshot).update(true, false);
    }

    @Test
    void generationRefusesOverlapBeforeWritingEvenWithoutANewTreasury() {
        server = AugustinServerMock.mock();
        MinePlugin plugin = mock(MinePlugin.class);
        PluginCommand command = stubPlugin(plugin);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getHighestBlockYAt(anyInt(), anyInt())).thenReturn(64);
        Block ground = mock(Block.class);
        when(ground.getType()).thenReturn(Material.STONE);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(ground);
        VillageTreasuryManager treasury = mock(VillageTreasuryManager.class);
        when(plugin.getVillageTreasuryManager()).thenReturn(treasury);
        when(treasury.intersectsProtectedZones(eq(world), anyList())).thenReturn(true);
        VillageKnightManager knights = mock(VillageKnightManager.class);
        when(plugin.getVillageKnightManager()).thenReturn(knights);
        int legacyId = world.getUID().hashCode();
        when(knights.hasVillage(legacyId)).thenReturn(true);

        Village village = new Village(plugin);
        assertTrue(village.onCommand(playerIn(world), command, "village", new String[0]));
        verify(knights).hasVillage(legacyId + 1);
        verify(treasury).intersectsProtectedZones(eq(world), anyList());
        verify(ground, never()).setType(org.mockito.ArgumentMatchers.any(Material.class), eq(false));
    }

    private PluginCommand stubPlugin(MinePlugin plugin) {
        PluginCommand command = mock(PluginCommand.class);
        when(plugin.getCommand("village")).thenReturn(command);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger(getClass().getName()));
        return command;
    }

    private Player playerIn(World world) {
        Player player = mock(Player.class);
        when(player.getLocation()).thenReturn(new Location(world, 0, 65, 0));
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.hasPermission("mineplugin.village.use")).thenReturn(true);
        return player;
    }

    private static void setField(Village village, String name, Object value)
            throws ReflectiveOperationException {
        Field field = Village.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(village, value);
    }

    @Test
    @Disabled("MockBukkit 1.21 registry support is incomplete for world/player creation in this repository.")
    void villageGenerateThenUndoCleansTrackedBlocksAndEntities() {
        server = AugustinServerMock.mock();
        MinePlugin plugin = MockBukkit.load(MinePlugin.class);
        PlayerMock player = server.addPlayer();
        WorldMock world = (WorldMock) player.getWorld();
        player.teleport(new Location(world, 0, 64, 0));

        server.dispatchCommand(player, "village");
        server.getScheduler().performTicks(300);

        assertTrue(world.getBlockAt(0, 64, 0).getType() != Material.AIR);

        server.dispatchCommand(player, "village undo");
        server.getScheduler().performTicks(20);

        long tagged = world.getEntities().stream().filter(e -> e.hasMetadata(VillageEntityManager.TAG)).count();
        assertTrue(tagged == 0);
    }
}
