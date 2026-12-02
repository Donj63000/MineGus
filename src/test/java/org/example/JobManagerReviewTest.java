package org.example;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.example.mineur.AutomatedMiningContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JobManagerReviewTest {

    private ServerMock server;
    private JavaPlugin plugin;

    @BeforeEach
    void start() {
        server = AugustinServerMock.mock();
        plugin = MockBukkit.createMockPlugin();
    }

    @AfterEach
    void stop() {
        MockBukkit.unmock();
    }

    @Test
    void onlyAcceptedManualBreakGrantsJobXp() {
        JobManager jobs = new JobManager(plugin);
        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack pickaxe = mock(ItemStack.class);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(pickaxe);
        when(pickaxe.getType()).thenReturn(Material.DIAMOND_PICKAXE);
        jobs.onCommand(player, null, "job", new String[]{"mineur"});

        Block protectedOre = mock(Block.class);
        Block freeOre = mock(Block.class);
        when(protectedOre.getType()).thenReturn(Material.DIAMOND_ORE);
        when(freeOre.getType()).thenReturn(Material.DIAMOND_ORE);
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler(priority = EventPriority.HIGHEST)
            public void protectOre(BlockBreakEvent event) {
                if (event.getBlock() == protectedOre) {
                    event.setCancelled(true);
                }
            }
        }, plugin);

        server.getPluginManager().callEvent(new BlockBreakEvent(protectedOre, player));
        AutomatedMiningContext.call(() -> {
            server.getPluginManager().callEvent(new BlockBreakEvent(freeOre, player));
            return null;
        });
        assertEquals(0, jobs.getXpForPlayer(playerId));

        server.getPluginManager().callEvent(new BlockBreakEvent(freeOre, player));
        assertEquals(jobs.getXpForBlock(Material.DIAMOND_ORE), jobs.getXpForPlayer(playerId));
        jobs.shutdown();
    }

    @Test
    void corruptJobsFileIsPreservedBeforeFirstSave() throws Exception {
        Path file = plugin.getDataFolder().toPath().resolve("jobs.yml");
        Files.createDirectories(file.getParent());
        String invalidYaml = "players: [malforme\n";
        Files.writeString(file, invalidYaml);

        new JobManager(plugin).shutdown();

        assertTrue(Files.isRegularFile(file));
        try (var files = Files.list(file.getParent())) {
            Path backup = files.filter(path -> path.getFileName().toString().startsWith("jobs.yml.corrupt-"))
                    .findFirst().orElseThrow();
            assertEquals(invalidYaml, Files.readString(backup));
        }
    }

    @Test
    void unreadableJobsFileBlocksLaterWrites() throws Exception {
        Path file = plugin.getDataFolder().toPath().resolve("jobs.yml");
        Files.createDirectories(file);
        JobManager jobs = new JobManager(plugin);
        Files.delete(file);
        Files.writeString(file, "players: {}\n");

        jobs.shutdown();

        assertEquals("players: {}\n", Files.readString(file));
    }

    @Test
    void malformedPlayersSectionIsPreserved() throws Exception {
        Path file = plugin.getDataFolder().toPath().resolve("jobs.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "players: []\n");

        new JobManager(plugin).shutdown();

        assertEquals("players: []\n", Files.readString(file));
    }
}
