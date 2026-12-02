package org.example;

import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Entity;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.bukkit.util.Vector;
import org.example.mineur.MiningCursor;
import org.example.mineur.MiningLoop;
import org.example.mineur.MiningPattern;
import org.example.mineur.MiningSessionState;
import org.example.mineur.builders.MineCabinBuilder;
import org.example.mineur.builders.TunnelInfrastructureBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MineurCommandSelectionTest {

    private ServerMock server;
    @TempDir
    Path dataFolder;
    private MinePlugin plugin;
    private PluginManager pluginManager;
    private YamlConfiguration config;

    @AfterEach
    void tearDown() {
        if (server != null) {
            MockBukkit.unmock();
        }
    }

    @Test
    void listAndSelectOperateOnTheChosenMiner() throws Exception {
        Mineur mineur = createMineur();

        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.hasPermission("mineplugin.mineur.use")).thenReturn(true);
        doAnswer(invocation -> {
            messages.add(invocation.getArgument(0));
            return null;
        }).when(player).sendMessage(org.mockito.ArgumentMatchers.anyString());

        MiningSessionState first = createState(playerId, 10, 64, 10);
        MiningSessionState second = createState(playerId, 30, 64, 30);

        @SuppressWarnings("unchecked")
        List<MiningSessionState> sessions = (List<MiningSessionState>) field(mineur, "sessions").get(mineur);
        sessions.clear();
        sessions.add(first);
        sessions.add(second);

        @SuppressWarnings("unchecked")
        Map<UUID, List<UUID>> ownerSessions = (Map<UUID, List<UUID>>) field(mineur, "ownerSessions").get(mineur);
        ownerSessions.clear();
        ownerSessions.put(playerId, new ArrayList<>(List.of(first.id, second.id)));

        @SuppressWarnings("unchecked")
        Map<UUID, UUID> selectedSessions = (Map<UUID, UUID>) field(mineur, "selectedSessions").get(mineur);
        selectedSessions.clear();

        mineur.onCommand(player, null, "mineur", new String[]{"list"});
        assertTrue(messages.stream().anyMatch(line -> line.contains("Mineur 1")));
        assertTrue(messages.stream().anyMatch(line -> line.contains("Mineur 2")));
        assertTrue(messages.stream().anyMatch(line -> line.contains("30, 64, 30")));

        messages.clear();
        mineur.onCommand(player, null, "mineur", new String[]{"select", "2"});
        assertTrue(messages.stream().anyMatch(line -> line.contains("Mineur 2 selectionne")));
        assertFalse(first.selected);
        assertTrue(second.selected);

        messages.clear();
        mineur.onCommand(player, null, "mineur", new String[]{"info"});
        assertTrue(messages.stream().anyMatch(line -> line.contains("Base : 30, 64, 30")));
    }

    @Test
    void createMineRequiresMinerJob() throws Exception {
        Mineur mineur = createMineur();
        when(plugin.getJobManager()).thenReturn(mock(JobManager.class));

        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(playerId);
        doAnswer(invocation -> {
            messages.add(invocation.getArgument(0));
            return null;
        }).when(player).sendMessage(org.mockito.ArgumentMatchers.anyString());

        Method createMine = mineur.getClass().getDeclaredMethod("createMineFromSelection", Player.class);
        createMine.setAccessible(true);
        createMine.invoke(mineur, player);

        assertTrue(messages.stream().anyMatch(line -> line.contains("Tu dois avoir le métier")));
        assertTrue(messages.stream().anyMatch(line -> line.contains("/job mineur")));
    }

    @Test
    void trustedPlayerCanSelectSharedMinerButCannotStopIt() throws Exception {
        Mineur mineur = createMineur();

        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        UUID otherOwnerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.hasPermission("mineplugin.mineur.use")).thenReturn(true);
        doAnswer(invocation -> {
            messages.add(invocation.getArgument(0));
            return null;
        }).when(player).sendMessage(org.mockito.ArgumentMatchers.anyString());

        MiningSessionState owned = createState(playerId, 10, 64, 10);
        MiningSessionState shared = createState(otherOwnerId, 40, 64, 40);
        shared.trusted.add(playerId);

        @SuppressWarnings("unchecked")
        List<MiningSessionState> sessions = (List<MiningSessionState>) field(mineur, "sessions").get(mineur);
        sessions.clear();
        sessions.add(owned);
        sessions.add(shared);

        @SuppressWarnings("unchecked")
        Map<UUID, List<UUID>> ownerSessions = (Map<UUID, List<UUID>>) field(mineur, "ownerSessions").get(mineur);
        ownerSessions.clear();
        ownerSessions.put(playerId, new ArrayList<>(List.of(owned.id)));
        ownerSessions.put(otherOwnerId, new ArrayList<>(List.of(shared.id)));

        mineur.onCommand(player, null, "mineur", new String[]{"list"});
        assertTrue(messages.stream().anyMatch(line -> line.contains("Mineurs accessibles")));
        assertTrue(messages.stream().anyMatch(line -> line.contains("40, 64, 40")));

        messages.clear();
        mineur.onCommand(player, null, "mineur", new String[]{"select", "2"});
        assertTrue(messages.stream().anyMatch(line -> line.contains("Mineur 2 selectionne")));

        messages.clear();
        mineur.onCommand(player, null, "mineur", new String[]{"info"});
        assertTrue(messages.stream().anyMatch(line -> line.contains("Base : 40, 64, 40")));

        messages.clear();
        mineur.onCommand(player, null, "mineur", new String[]{"stop"});
        assertTrue(messages.stream().anyMatch(line -> line.contains("Seul le propriétaire")));
        assertTrue(sessions.contains(shared));
    }

    @Test
    void offlineOwnerDefersMiningInsteadOfPersistingAFalsePause() throws Exception {
        Mineur mineur = createMineur();

        UUID worldUid = UUID.randomUUID();
        World world = mock(World.class);
        WorldBorder worldBorder = mock(WorldBorder.class);
        when(world.getUID()).thenReturn(worldUid);
        when(world.getWorldBorder()).thenReturn(worldBorder);
        when(worldBorder.isInside(any(Location.class))).thenReturn(true);

        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(10);
        when(block.getY()).thenReturn(64);
        when(block.getZ()).thenReturn(10);
        when(block.getType()).thenReturn(Material.STONE);
        when(block.isLiquid()).thenReturn(false);
        when(block.getState()).thenReturn(mock(BlockState.class));
        when(block.getLocation()).thenReturn(new Location(world, 10, 64, 10));

        MiningSessionState state = new MiningSessionState();
        state.worldUid = worldUid;
        state.base = new Location(world, 10, 64, 10);
        state.width = 1;
        state.length = 1;
        state.owner = UUID.randomUUID();
        state.cursor = new MiningCursor(state.base, 1, 1);

        Method evaluate = mineur.getClass().getDeclaredMethod(
                "evaluateAutomatedMinerBreak",
                MiningSessionState.class,
                Block.class
        );
        evaluate.setAccessible(true);

        Object result = evaluate.invoke(mineur, state, block);

        assertEquals(MiningLoop.BreakPermissionResult.RETRY_LATER, result);
        assertFalse(state.paused);
    }

    @Test
    void protectedContainerIsResolvedFromSessionCoordinates() throws Exception {
        Mineur mineur = createMineur();

        UUID worldUid = UUID.randomUUID();
        MiningSessionState state = createState(UUID.randomUUID(), 0, 64, 0);
        state.worldUid = worldUid;
        state.containers.add(new Vector(3, 64, 4));

        @SuppressWarnings("unchecked")
        List<MiningSessionState> sessions = (List<MiningSessionState>) field(mineur, "sessions").get(mineur);
        sessions.clear();
        sessions.add(state);

        World world = mock(World.class);
        when(world.getUID()).thenReturn(worldUid);

        Block block = mock(Block.class);
        Container container = mock(Container.class);
        when(block.getState()).thenReturn(container);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(3);
        when(block.getY()).thenReturn(64);
        when(block.getZ()).thenReturn(4);

        Method findProtectedContainerSession = mineur.getClass()
                .getDeclaredMethod("findProtectedContainerSession", Block.class);
        findProtectedContainerSession.setAccessible(true);

        assertSame(state, findProtectedContainerSession.invoke(mineur, block));
    }

    @Test
    void stopKeepsSessionWhenDeletionCannotBeSavedAndCanBeRetried() throws Exception {
        Mineur mineur = createMineur();
        MiningSessionState state = createState(UUID.randomUUID(), 0, 64, 0);
        List<String> messages = new ArrayList<>();
        Player player = commandPlayer(state.owner, messages);
        addSession(mineur, state);
        assertTrue(mineur.saveAllSessions());
        String oldFile = Files.readString(dataFolder.resolve("sessions.yml"));
        Path obstacle = Files.createDirectory(dataFolder.resolve("sessions.yml.tmp"));
        Path marker = Files.createFile(obstacle.resolve("keep"));

        mineur.onCommand(player, null, "mineur", new String[]{"stop"});

        assertTrue(sessions(mineur).contains(state));
        assertEquals(oldFile, Files.readString(dataFolder.resolve("sessions.yml")));
        assertTrue(messages.stream().anyMatch(line -> line.contains("suppression n'a pas été sauvegardée")));

        Files.delete(marker);
        Files.delete(obstacle);
        messages.clear();
        mineur.onCommand(player, null, "mineur", new String[]{"stop"});

        assertFalse(sessions(mineur).contains(state));
        assertFalse(Files.readString(dataFolder.resolve("sessions.yml")).contains(state.id.toString()));
        assertTrue(messages.stream().anyMatch(line -> line.contains("Session arrêtée")));
    }

    @Test
    void cannotResumeAnOverlappingPersistedMine() throws Exception {
        Mineur mineur = createMineur();
        World world = mock(World.class);
        UUID worldId = UUID.randomUUID();
        when(world.getUID()).thenReturn(worldId);
        MiningSessionState active = createState(UUID.randomUUID(), world, 0, 64, 0);
        MiningSessionState overlapping = createState(UUID.randomUUID(), world, 1, 64, 1);
        overlapping.pause(MiningSessionState.PauseReason.SAFETY);
        List<String> messages = new ArrayList<>();
        Player player = commandPlayer(overlapping.owner, messages);
        addSession(mineur, active);
        addSession(mineur, overlapping);

        mineur.onCommand(player, null, "mineur", new String[]{"reprendre"});

        assertTrue(overlapping.paused);
        assertEquals(MiningSessionState.PauseReason.SAFETY, overlapping.pauseReason);
        assertTrue(messages.stream().anyMatch(line -> line.contains("une autre mine occupe cette zone")));
        assertFalse(Files.exists(dataFolder.resolve("sessions.yml")));
    }

    @Test
    void keepsBothStoredChestHalvesAfterReducingConfiguredLimit() throws Exception {
        Mineur mineur = createMineur();
        config.set("mineur.storage.max-containers", 9);
        World world = mock(World.class);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        MiningSessionState state = createState(UUID.randomUUID(), world, 0, 64, 0);
        state.structureVersion = MineCabinBuilder.FIRST_STRUCTURE_VERSION;
        state.structureBounds = new MiningSessionState.StructureBounds(-2, 12, 64, 75, -2, 5);
        for (int x = 0; x < 10; x++) {
            state.containers.add(new Vector(x, 69, -1));
        }
        List<Vector> original = List.copyOf(state.containers);

        Method sanitize = declaredMethod("sanitizeStoredContainers", MiningSessionState.class, World.class);
        sanitize.invoke(mineur, state, world);

        assertEquals(original, state.containers);
    }

    @Test
    void barrelAssociationHonorsProtectionForTheExplicitlySelectedBlock() throws Exception {
        Mineur mineur = createMineur();
        World world = mock(World.class);
        UUID worldId = UUID.randomUUID();
        when(world.getUID()).thenReturn(worldId);
        MiningSessionState state = createState(UUID.randomUUID(), world, 0, 64, 0);
        Player player = commandPlayer(state.owner, new ArrayList<>());
        Block barrel = mock(Block.class);
        Container container = mock(Container.class);
        when(barrel.getWorld()).thenReturn(world);
        when(barrel.getY()).thenReturn(64);
        when(barrel.getType()).thenReturn(Material.BARREL);
        when(barrel.getState()).thenReturn(container);
        when(barrel.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        when(container.getPersistentDataContainer())
                .thenReturn(mock(org.bukkit.persistence.PersistentDataContainer.class));
        doAnswer(invocation -> {
            BlockBreakEvent event = invocation.getArgument(0);
            assertSame(barrel, event.getBlock());
            assertSame(player, event.getPlayer());
            event.setCancelled(true);
            return null;
        }).when(pluginManager).callEvent(any(BlockBreakEvent.class));

        Method validate = declaredMethod("validateSelectedBarrel",
                MiningSessionState.class, Player.class, Block.class);
        InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                () -> validate.invoke(mineur, state, player, barrel));

        assertTrue(failure.getCause().getMessage().contains("pas le droit"));
        verify(container, never()).update(true, false);
        assertTrue(state.containers.isEmpty());
    }

    @Test
    void skipsDecorOccupiedByFluidWhenDrainageIsDisabled() throws Exception {
        Mineur mineur = createMineur();
        config.set("mineur.tunnel.infrastructure.fluids-enabled", false);
        World world = mock(World.class);
        MiningSessionState state = createState(UUID.randomUUID(), world, 0, 64, 0);
        state.pattern = MiningPattern.TUNNEL;
        Block flooded = mock(Block.class);
        when(flooded.getType()).thenReturn(Material.WATER);
        when(world.getBlockAt(0, 64, 0)).thenReturn(flooded);
        TunnelInfrastructureBuilder.Placement placement = new TunnelInfrastructureBuilder.Placement(
                new TunnelInfrastructureBuilder.BlockPos(0, 64, 0),
                Material.SPRUCE_FENCE, TunnelInfrastructureBuilder.PlacementKind.SUPPORT_POST);
        Class<?> runtimeClass = Class.forName("org.example.Mineur$RuntimeSession");
        var constructor = runtimeClass.getDeclaredConstructor(Mineur.class, MiningSessionState.class);
        constructor.setAccessible(true);
        Object runtime = constructor.newInstance(mineur, state);

        Method place = declaredMethod("placeTunnelDecoration", runtimeClass,
                TunnelInfrastructureBuilder.Placement.class);

        assertEquals("SKIPPED", place.invoke(mineur, runtime, placement).toString());
        verify(flooded, never()).setType(any(Material.class), anyBoolean());
    }

    @Test
    void creationRequiresDurableStorageAndDefaultTunnelUsesConfiguredGeometry() throws Exception {
        Mineur mineur = createMineur();
        config.set("mineur.default.use-barrel-master", true);
        config.set("mineur.default.pattern", "TUNNEL");
        config.set("mineur.tunnel.section-size", 6);
        config.set("mineur.tunnel.height", 4);
        World world = worldForSelection();
        List<String> messages = new ArrayList<>();
        Player player = commandPlayer(UUID.randomUUID(), messages);
        when(player.getLocation()).thenReturn(new Location(world, 0, 65, 0));
        Map<NamespacedKey, String> storedTags = new HashMap<>();
        Block chosenBarrel = selectionBlock(world, 1, 64, -1, Material.BARREL);
        when(world.getBlockAt(1, 64, -1)).thenReturn(chosenBarrel);
        when(chosenBarrel.getState()).thenAnswer(invocation -> containerSnapshot(chosenBarrel, storedTags));
        Path obstacle = Files.createDirectory(dataFolder.resolve("sessions.yml.tmp"));
        Path marker = Files.createFile(obstacle.resolve("keep"));
        ItemStack selector = mineSelector();

        selectWithStick(mineur, player, selector, chosenBarrel, Action.RIGHT_CLICK_BLOCK);
        selectWithStick(mineur, player, selector, selectionBlock(world, 0, 64, 0, Material.STONE),
                Action.LEFT_CLICK_BLOCK);
        selectWithStick(mineur, player, selector, selectionBlock(world, 2, 64, 4, Material.STONE),
                Action.LEFT_CLICK_BLOCK);

        assertTrue(sessions(mineur).isEmpty());
        assertTrue(storedTags.isEmpty());
        assertFalse(Files.exists(dataFolder.resolve("sessions.yml")));
        assertTrue(messages.stream().anyMatch(line -> line.contains("nouvelle mine n'a pas pu être sauvegardée")));

        Files.delete(marker);
        Files.delete(obstacle);
        selectWithStick(mineur, player, selector, chosenBarrel, Action.RIGHT_CLICK_BLOCK);

        assertEquals(1, sessions(mineur).size());
        MiningSessionState saved = sessions(mineur).getFirst();
        assertEquals(MiningPattern.TUNNEL, saved.pattern);
        assertEquals(6, saved.cursor.width);
        assertEquals(6, saved.cursor.length);
        assertEquals(4, saved.cursor.height);
        assertEquals(5, saved.cursor.minZ);
        assertEquals(List.of(new Vector(1, 64, -1)), saved.containers);
        YamlConfiguration durable = YamlConfiguration.loadConfiguration(dataFolder.resolve("sessions.yml").toFile());
        assertEquals(4, durable.getInt("sessions.0.cursor.height"));
        assertTrue(storedTags.containsValue(saved.id.toString()));
    }

    @Test
    void newTunnelSectionRequiresSuccessfulSaveBeforeContinuing() throws Exception {
        Mineur mineur = createMineur();
        World world = worldForSelection();
        MiningSessionState state = createState(UUID.randomUUID(), world, 0, 64, 0);
        state.pattern = MiningPattern.TUNNEL;
        state.infiniteTunnel = true;
        state.cursor = new MiningCursor(new Location(world, 0, 64, 10), 10, 10);
        state.cursor.height = 3;
        state.cursor.exhausted = true;
        addSession(mineur, state);
        assertTrue(mineur.saveAllSessions());
        String oldFile = Files.readString(dataFolder.resolve("sessions.yml"));
        Path obstacle = Files.createDirectory(dataFolder.resolve("sessions.yml.tmp"));
        Files.createFile(obstacle.resolve("keep"));

        Method extend = declaredMethod("extendTunnelSection", MiningSessionState.class);
        InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                () -> extend.invoke(mineur, state));

        assertTrue(failure.getCause().getMessage().contains("nouveau tronçon"));
        assertEquals(oldFile, Files.readString(dataFolder.resolve("sessions.yml")));
    }

    @Test
    void fallbackStorageRestoresEveryChestWhenProtectionRejectsAPlacement() throws Exception {
        Mineur mineur = createMineur();
        config.set("mineur.structure.enabled", false);
        World world = worldForSelection();
        Player player = commandPlayer(UUID.randomUUID(), new ArrayList<>());
        when(player.getLocation()).thenReturn(new Location(world, 0, 65, 0));
        Block support = selectionBlock(world, 0, 64, 0, Material.STONE);
        Map<Vector, Block> storage = new HashMap<>();
        Map<Block, Material> materials = new HashMap<>();
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(invocation -> {
            int x = invocation.getArgument(0);
            int y = invocation.getArgument(1);
            int z = invocation.getArgument(2);
            return storage.computeIfAbsent(new Vector(x, y, z), ignored -> {
                Block block = selectionBlock(world, x, y, z, Material.AIR);
                materials.put(block, Material.AIR);
                when(block.getType()).thenAnswer(typeQuery -> materials.get(block));
                when(block.getRelative(any(BlockFace.class))).thenReturn(support);
                doAnswer(placement -> {
                    materials.put(block, placement.getArgument(0));
                    return null;
                }).when(block).setType(any(Material.class), anyBoolean());
                Map<NamespacedKey, String> tags = new HashMap<>();
                BlockState air = mock(BlockState.class);
                when(air.getBlock()).thenReturn(block);
                when(air.update(true, false)).thenAnswer(restore -> {
                    materials.put(block, Material.AIR);
                    tags.clear();
                    return true;
                });
                when(block.getState()).thenAnswer(stateQuery -> materials.get(block) == Material.CHEST
                        ? containerSnapshot(block, tags)
                        : air);
                return block;
            });
        });
        AtomicInteger placementCount = new AtomicInteger();
        doAnswer(invocation -> {
            BlockPlaceEvent event = invocation.getArgument(0);
            if (placementCount.incrementAndGet() == 2) {
                event.setCancelled(true);
            }
            return null;
        }).when(pluginManager).callEvent(any(BlockPlaceEvent.class));
        ItemStack selector = mineSelector();

        selectWithStick(mineur, player, selector, selectionBlock(world, 0, 64, 0, Material.STONE),
                Action.LEFT_CLICK_BLOCK);
        selectWithStick(mineur, player, selector, selectionBlock(world, 2, 64, 4, Material.STONE),
                Action.LEFT_CLICK_BLOCK);

        assertEquals(2, placementCount.get());
        assertTrue(materials.values().stream().allMatch(material -> material == Material.AIR));
        assertTrue(sessions(mineur).isEmpty());
        assertFalse(Files.exists(dataFolder.resolve("sessions.yml")));
    }

    private World worldForSelection() {
        World world = mock(World.class);
        WorldBorder border = mock(WorldBorder.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any(Location.class))).thenReturn(true);
        when(world.getBlockAt(any(Location.class))).thenAnswer(invocation -> {
            Location location = invocation.getArgument(0);
            return world.getBlockAt(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        });
        when(world.getChunkAt(anyInt(), anyInt())).thenAnswer(invocation -> {
            Chunk chunk = mock(Chunk.class);
            when(chunk.getWorld()).thenReturn(world);
            when(chunk.getX()).thenReturn(invocation.getArgument(0));
            when(chunk.getZ()).thenReturn(invocation.getArgument(1));
            when(chunk.getEntities()).thenReturn(new Entity[0]);
            return chunk;
        });
        return world;
    }

    private static Block selectionBlock(World world, int x, int y, int z, Material type) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        when(block.getLocation()).thenReturn(new Location(world, x, y, z));
        when(block.getType()).thenReturn(type);
        return block;
    }

    private static Container containerSnapshot(Block block, Map<NamespacedKey, String> storedTags) {
        Container snapshot = mock(Container.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        Map<NamespacedKey, String> tags = new HashMap<>(storedTags);
        when(snapshot.getBlock()).thenReturn(block);
        when(snapshot.getPersistentDataContainer()).thenReturn(data);
        when(data.get(any(NamespacedKey.class), eq(PersistentDataType.STRING)))
                .thenAnswer(invocation -> tags.get(invocation.getArgument(0)));
        doAnswer(invocation -> {
            tags.put(invocation.getArgument(0), invocation.getArgument(2));
            return null;
        }).when(data).set(any(NamespacedKey.class), eq(PersistentDataType.STRING), anyString());
        when(snapshot.update(true, false)).thenAnswer(invocation -> {
            storedTags.clear();
            storedTags.putAll(tags);
            return true;
        });
        return snapshot;
    }

    private static ItemStack mineSelector() {
        ItemStack stick = mock(ItemStack.class);
        ItemMeta metadata = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(stick.getType()).thenReturn(Material.STICK);
        when(stick.hasItemMeta()).thenReturn(true);
        when(stick.getItemMeta()).thenReturn(metadata);
        when(metadata.getPersistentDataContainer()).thenReturn(data);
        when(data.get(any(NamespacedKey.class), eq(PersistentDataType.BYTE))).thenReturn((byte) 1);
        return stick;
    }

    private static void selectWithStick(Mineur mineur, Player player, ItemStack selector,
                                       Block block, Action action) {
        PlayerInteractEvent event = mock(PlayerInteractEvent.class);
        when(event.getClickedBlock()).thenReturn(block);
        when(event.getHand()).thenReturn(EquipmentSlot.HAND);
        when(event.getPlayer()).thenReturn(player);
        when(event.getItem()).thenReturn(selector);
        when(event.getAction()).thenReturn(action);
        mineur.onPlayerInteract(event);
    }

    private Mineur createMineur() {
        server = MockBukkit.mock();
        plugin = mock(MinePlugin.class);
        Server pluginServer = mock(Server.class);
        pluginManager = mock(PluginManager.class);
        config = new YamlConfiguration();
        when(plugin.getName()).thenReturn("MineGus");
        when(plugin.getLogger()).thenReturn(Logger.getLogger("MineurCommandSelectionTest"));
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getServer()).thenReturn(pluginServer);
        when(pluginServer.getPluginManager()).thenReturn(pluginManager);
        when(plugin.getConfig()).thenReturn(config);
        return new Mineur(plugin);
    }

    private static Player commandPlayer(UUID id, List<String> messages) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission("mineplugin.mineur.use")).thenReturn(true);
        doAnswer(invocation -> {
            messages.add(invocation.getArgument(0));
            return null;
        }).when(player).sendMessage(anyString());
        return player;
    }

    private static Method declaredMethod(String name, Class<?>... parameters) throws NoSuchMethodException {
        Method method = Mineur.class.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    @SuppressWarnings("unchecked")
    private static List<MiningSessionState> sessions(Mineur mineur) throws Exception {
        return (List<MiningSessionState>) field(mineur, "sessions").get(mineur);
    }

    private static void addSession(Mineur mineur, MiningSessionState state) throws Exception {
        sessions(mineur).add(state);
        declaredMethod("registerOwnerSession", MiningSessionState.class, boolean.class)
                .invoke(mineur, state, true);
    }

    private static Field field(Object target, String name) throws NoSuchFieldException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static MiningSessionState createState(UUID ownerId, int x, int y, int z) {
        return createState(ownerId, null, x, y, z);
    }

    private static MiningSessionState createState(UUID ownerId, World world, int x, int y, int z) {
        MiningSessionState state = new MiningSessionState();
        state.worldUid = world != null ? world.getUID() : UUID.randomUUID();
        state.base = new Location(world, x, y, z);
        state.width = 4;
        state.length = 4;
        state.owner = ownerId;
        state.cursor = new MiningCursor(state.base, state.width, state.length);
        return state;
    }
}
