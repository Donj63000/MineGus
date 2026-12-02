package org.example.tutorial;

import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;
import org.example.AugustinServerMock;
import org.example.MinePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.persistence.PersistentDataContainerMock;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TutorialReturnLifecycleTest {

    private ServerMock server;
    private MinePlugin plugin;
    private TutorialManager manager;
    private World originWorld;
    private Location origin;
    private TutorialPlayerSnapshot snapshot;
    private NamespacedKey visitMarker;
    private UUID playerId;
    private UUID visitId;

    @BeforeEach
    void start() {
        server = AugustinServerMock.mock();
        plugin = MockBukkit.load(MinePlugin.class);
        originWorld = server.addSimpleWorld("tuto-retour-test");
        origin = new Location(originWorld, 15, 72, -12, 45, 10);
        snapshot = new TutorialPlayerSnapshot(originWorld.getUID(), originWorld.getName(),
                origin.getX(), origin.getY(), origin.getZ(), origin.getYaw(), origin.getPitch(),
                GameMode.SURVIVAL, false, false, false, 0.2F, 0.1F,
                16, 5, 0, 0, 0);
        visitMarker = new NamespacedKey(plugin, "tutorial_visit");
        playerId = UUID.randomUUID();
        visitId = UUID.randomUUID();
    }

    @AfterEach
    void stop() {
        try {
            if (manager != null) {
                manager.shutdown();
            }
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void writtenSnapshotWithoutPlayerMutationDoesNotMoveReconnectingPlayer() {
        writeVisit();
        manager = new TutorialManager(plugin);
        Player player = player(new PersistentDataContainerMock(), false);

        join(player);

        verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        verify(player, never()).setGameMode(any(GameMode.class));
        manager.shutdown();
        assertNull(journal().get(playerId, visitId));
    }

    @Test
    void redirectedReturnPreservesRecoveryAndSuccessfulReturnNeedsPlayerdataConfirmation() {
        writeVisit();
        manager = new TutorialManager(plugin);
        PersistentDataContainerMock persistedVisit = activeVisitMarker();
        Player redirected = player(new PersistentDataContainerMock(persistedVisit), true);

        join(redirected);
        assertTrue(redirected.getPersistentDataContainer().has(visitMarker));
        verify(redirected, never()).setGameMode(any(GameMode.class));
        assertNotNull(journal().get(playerId, visitId));

        Player returned = player(new PersistentDataContainerMock(persistedVisit), false);
        join(returned);
        assertFalse(returned.getPersistentDataContainer().has(visitMarker));
        assertEquals(GameMode.SURVIVAL, returned.getGameMode());
        assertEquals(origin, returned.getLocation());
        assertNotNull(journal().get(playerId, visitId));
        manager.shutdown();

        // Une coupure avant la sauvegarde joueur recharge encore le marqueur.
        manager = new TutorialManager(plugin);
        Player afterCrash = player(new PersistentDataContainerMock(persistedVisit), false);
        join(afterCrash);
        assertEquals(origin, afterCrash.getLocation());
        assertNotNull(journal().get(playerId, visitId));

        // La connexion suivante relit cette fois le playerdata restauré.
        Player afterSave = player(new PersistentDataContainerMock(), false);
        join(afterSave);
        manager.shutdown();
        verify(afterSave, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        assertNull(journal().get(playerId, visitId));
    }

    @Test
    void legacySnapshotRemainsUsableUntilRestorationIsReloaded() throws Exception {
        YamlConfiguration oldFormat = new YamlConfiguration();
        oldFormat.set("format-version", 1);
        snapshot.writeTo(oldFormat.createSection("players." + playerId));
        oldFormat.save(plugin.getDataFolder().toPath().resolve("tutorial-returns.yml").toFile());
        manager = new TutorialManager(plugin);
        Player player = player(new PersistentDataContainerMock(), false);

        join(player);
        assertEquals(origin, player.getLocation());
        assertNotNull(journal().get(playerId, null));

        Player reloaded = player(new PersistentDataContainerMock(
                (PersistentDataContainerMock) player.getPersistentDataContainer()), false);
        join(reloaded);
        manager.shutdown();
        verify(reloaded, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        assertNull(journal().get(playerId, null));
    }

    @Test
    void preparedSceneDoesNotRestrictGameplayAndCancellationDoesNotTeleport() throws Exception {
        writeVisit();
        manager = new TutorialManager(plugin);
        World sceneWorld = mock(World.class);
        when(sceneWorld.getUID()).thenReturn(UUID.randomUUID());
        when(sceneWorld.getName()).thenReturn("minegus_tuto_scene_test");
        TutorialSession session = new TutorialSession(playerId, visitId, snapshot, sceneWorld);
        Field sessionsField = TutorialManager.class.getDeclaredField("sessions");
        sessionsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, TutorialSession> sessions = (Map<UUID, TutorialSession>) sessionsField.get(manager);
        sessions.put(playerId, session);
        Player player = player(new PersistentDataContainerMock(), false);
        PlayerCommandPreprocessEvent commandEvent = new PlayerCommandPreprocessEvent(player, "/job");

        manager.onCommandPreprocess(commandEvent);
        assertFalse(commandEvent.isCancelled());
        manager.onCommand(player, plugin.getCommand("tuto"), "tuto", new String[0]);

        assertEquals(0, manager.getActiveSessionCount());
        verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        manager.shutdown();
        assertNull(journal().get(playerId, visitId));
    }

    private void join(Player player) {
        manager.onJoin(new PlayerJoinEvent(player, Component.empty()));
        server.getScheduler().performTicks(2);
    }

    private void writeVisit() {
        TutorialReturnStore journal = journal();
        journal.put(playerId, visitId, snapshot);
        journal.saveAsync().join();
    }

    private TutorialReturnStore journal() {
        return new TutorialReturnStore(plugin.getDataFolder().toPath(), Runnable::run, plugin.getLogger());
    }

    private PersistentDataContainerMock activeVisitMarker() {
        PersistentDataContainerMock data = new PersistentDataContainerMock();
        data.set(visitMarker, PersistentDataType.STRING, visitId.toString());
        return data;
    }

    private Player player(PersistentDataContainerMock data, boolean redirect) {
        Player player = mock(Player.class);
        AtomicReference<Location> location = new AtomicReference<>(new Location(originWorld, 35, 75, 99));
        AtomicReference<GameMode> gameMode = new AtomicReference<>(GameMode.ADVENTURE);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getServer()).thenReturn(server);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(TutorialManager.USE_PERMISSION)).thenReturn(true);
        when(player.getPersistentDataContainer()).thenReturn(data);
        when(player.getLocation()).thenAnswer(call -> location.get().clone());
        when(player.getWorld()).thenAnswer(call -> location.get().getWorld());
        when(player.getGameMode()).thenAnswer(call -> gameMode.get());
        doAnswer(call -> {
            gameMode.set(call.getArgument(0));
            return null;
        }).when(player).setGameMode(any(GameMode.class));
        when(player.teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN)))
                .thenAnswer(call -> {
                    Location requested = call.<Location>getArgument(0).clone();
                    location.set(redirect ? requested.add(3, 0, 0) : requested);
                    return true;
                });
        return player;
    }
}
