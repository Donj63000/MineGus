package org.example.progression;

import net.kyori.adventure.text.Component;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.java.JavaPlugin;
import org.example.AugustinServerMock;
import org.example.mineur.AutomatedMiningContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GlobalProgressionEventsTest {

    private ServerMock server;
    private JavaPlugin plugin;

    @BeforeEach
    void start() {
        server = AugustinServerMock.mock();
        plugin = MockBukkit.createMockPlugin();
        plugin.getConfig().set("progression.display.sidebar-on-gain", false);
        plugin.getConfig().set("progression.display.actionbar-fallback", false);
    }

    @AfterEach
    void stop() {
        MockBukkit.unmock();
    }

    @Test
    void reconnectKeepsRemainingMinuteQuotaForSameUuid() {
        plugin.getConfig().set("progression.anti-abuse.max-xp-per-minute", 10);
        AtomicLong clock = new AtomicLong();
        GlobalProgressionManager progression = new GlobalProgressionManager(plugin, clock::get);
        UUID playerId = UUID.randomUUID();
        Player player = player(playerId);
        assertEquals(9, progression.grantExperience(player, 9, "Minage"));

        clock.set(TimeUnit.SECONDS.toNanos(59));
        server.getPluginManager().callEvent(new PlayerQuitEvent(player, Component.empty()));
        Player reconnected = player(playerId);
        server.getPluginManager().callEvent(new PlayerJoinEvent(reconnected, Component.empty()));
        assertEquals(1, progression.grantExperience(reconnected, 8, "Minage"));
        assertEquals(0, progression.grantExperience(reconnected, 1, "Minage"));

        clock.set(TimeUnit.MINUTES.toNanos(1));
        assertEquals(8, progression.grantExperience(reconnected, 8, "Minage"));
        progression.shutdown();
    }

    @Test
    void syntheticChecksDoNotTouchProvenanceBeforeCommit() {
        plugin.getConfig().set("progression.sources.blocks.track-placed-blocks", true);
        plugin.getConfig().set("progression.sources.blocks.xp-per-block.COBBLESTONE", 1);
        GlobalProgressionManager progression = new GlobalProgressionManager(plugin);
        Player player = player(UUID.randomUUID());
        Block block = mock(Block.class);
        Chunk chunk = mock(Chunk.class);
        World world = player.getWorld();
        when(block.getChunk()).thenReturn(chunk);
        when(chunk.getWorld()).thenReturn(world);
        when(chunk.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        when(block.getType()).thenReturn(Material.COBBLESTONE);
        when(block.getY()).thenReturn(64);
        BlockPlaceEvent place = new BlockPlaceEvent(block, mock(BlockState.class), block,
                mock(ItemStack.class), player, true, EquipmentSlot.HAND);

        AutomatedMiningContext.call(() -> {
            server.getPluginManager().callEvent(place);
            return null;
        });
        assertFalse(progression.isArtificialBlock(block));

        progression.synchronizeArtificialBlock(block, true);
        assertTrue(progression.isArtificialBlock(block), "La pose validée doit marquer le bloc.");
        AutomatedMiningContext.call(() -> {
            server.getPluginManager().callEvent(new BlockBreakEvent(block, player));
            return null;
        });
        assertTrue(progression.isArtificialBlock(block));

        server.getPluginManager().callEvent(new BlockBreakEvent(block, player));
        assertFalse(progression.isArtificialBlock(block));
        assertEquals(0, progression.getExperience(player.getUniqueId()));
        progression.shutdown();
    }

    private Player player(UUID id) {
        Player player = mock(Player.class);
        World world = mock(World.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Mineur");
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.isOnline()).thenReturn(true);
        when(player.getWorld()).thenReturn(world);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getName()).thenReturn("world");
        return player;
    }
}
