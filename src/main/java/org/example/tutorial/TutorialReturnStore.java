package org.example.tutorial;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.example.YamlFiles;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Persistance atomique des destinations de retour du tutoriel.
 *
 * <p>Chaque visite est écrite avant la première modification du joueur. Les
 * entrées précédentes restent disponibles tant que le playerdata chargé à la
 * connexion n'a pas confirmé qu'elles ne sont plus nécessaires.</p>
 */
public final class TutorialReturnStore {

    private static final String ROOT = "players";
    private static final String VISITS = "visits";

    private final Object lock = new Object();
    private final Path file;
    private final Executor ioExecutor;
    private final Logger logger;
    private final Map<UUID, Map<UUID, TutorialPlayerSnapshot>> entries =
            new LinkedHashMap<>();
    private boolean persistenceBlocked;

    public TutorialReturnStore(
            Path dataFolder,
            Executor ioExecutor,
            Logger logger) {
        this.file = Objects.requireNonNull(dataFolder, "dataFolder")
                .resolve("tutorial-returns.yml");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.logger = Objects.requireNonNull(logger, "logger");
        load();
    }

    public TutorialPlayerSnapshot get(UUID playerId, UUID visitId) {
        synchronized (lock) {
            Map<UUID, TutorialPlayerSnapshot> visits = entries.get(playerId);
            return visits == null ? null : visits.get(visitId);
        }
    }

    public void put(UUID playerId, UUID visitId, TutorialPlayerSnapshot snapshot) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(snapshot, "snapshot");
        synchronized (lock) {
            entries.computeIfAbsent(playerId, ignored -> new LinkedHashMap<>())
                    .put(visitId, snapshot);
        }
    }

    public void discard(UUID playerId, UUID visitId) {
        synchronized (lock) {
            Map<UUID, TutorialPlayerSnapshot> visits = entries.get(playerId);
            if (visits != null) {
                visits.remove(visitId);
                if (visits.isEmpty()) {
                    entries.remove(playerId);
                }
            }
        }
    }

    /** Supprime les entrées que le playerdata nouvellement chargé écarte. */
    boolean reconcileLoadedPlayer(UUID playerId, UUID visitId, boolean legacyRestored) {
        synchronized (lock) {
            Map<UUID, TutorialPlayerSnapshot> visits = entries.get(playerId);
            if (visits == null || (visitId != null && !visits.containsKey(visitId))) {
                return false;
            }
            boolean changed = visits.keySet().removeIf(id ->
                    id == null ? legacyRestored : !id.equals(visitId));
            if (visits.isEmpty()) {
                entries.remove(playerId);
            }
            return changed;
        }
    }

    /**
     * Enfile une sauvegarde complète sur l'exécuteur série du tutoriel.
     */
    public CompletableFuture<Void> saveAsync() {
        if (persistenceBlocked) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Le journal de retour du tutoriel est illisible."));
        }
        Map<UUID, Map<UUID, TutorialPlayerSnapshot>> copy = new LinkedHashMap<>();
        synchronized (lock) {
            entries.forEach((playerId, visits) ->
                    copy.put(playerId, new LinkedHashMap<>(visits)));
        }
        return CompletableFuture.runAsync(() -> writeSnapshot(copy), ioExecutor);
    }

    private void load() {
        YamlConfiguration yaml = YamlFiles.loadForUpdate(file.toFile(), logger, "tutorial-returns.yml");
        if (yaml == null) {
            persistenceBlocked = true;
            return;
        }
        if (yaml.contains(ROOT) && !yaml.isConfigurationSection(ROOT)) {
            persistenceBlocked = true;
            logger.severe("La section players de tutorial-returns.yml est invalide. Écritures suspendues.");
            return;
        }

        ConfigurationSection root = yaml.getConfigurationSection(ROOT);
        if (root == null) {
            return;
        }

        for (String rawId : root.getKeys(false)) {
            UUID playerId;
            try {
                playerId = UUID.fromString(rawId);
            } catch (IllegalArgumentException ignored) {
                logger.warning(
                        "Entrée de récupération tutoriel ignorée : UUID invalide '"
                                + rawId + "'."
                );
                continue;
            }

            ConfigurationSection section =
                    root.getConfigurationSection(rawId);
            if (section == null) {
                continue;
            }

            if (section.contains("world-uuid") || section.contains("world-name")) {
                readVisit(playerId, null, section);
            }
            ConfigurationSection visits = section.getConfigurationSection(VISITS);
            if (visits != null) {
                for (String rawVisitId : visits.getKeys(false)) {
                    try {
                        readVisit(playerId, UUID.fromString(rawVisitId),
                                visits.getConfigurationSection(rawVisitId));
                    } catch (IllegalArgumentException exception) {
                        logger.warning("Identifiant de visite tutoriel invalide pour " + playerId);
                    }
                }
            }
        }
    }

    private void readVisit(UUID playerId, UUID visitId, ConfigurationSection section) {
        if (section == null) {
            return;
        }
        try {
            TutorialPlayerSnapshot snapshot = TutorialPlayerSnapshot.readFrom(section);
            if (snapshot != null) {
                put(playerId, visitId, snapshot);
            }
        } catch (RuntimeException exception) {
            logger.log(Level.WARNING,
                    "Entrée de récupération tutoriel invalide pour " + playerId, exception);
        }
    }

    private void writeSnapshot(
            Map<UUID, Map<UUID, TutorialPlayerSnapshot>> snapshot) {
        Path parent = file.getParent();
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");

        try {
            Files.createDirectories(parent);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("format-version", 2);
            yaml.set("saved-at", Instant.now().toString());

            for (Map.Entry<UUID, Map<UUID, TutorialPlayerSnapshot>> entry
                    : snapshot.entrySet()) {
                ConfigurationSection section = yaml.createSection(
                        ROOT + "." + entry.getKey()
                );
                entry.getValue().forEach((visitId, playerSnapshot) -> {
                    ConfigurationSection destination = visitId == null
                            ? section : section.createSection(VISITS + "." + visitId);
                    playerSnapshot.writeTo(destination);
                });
            }

            yaml.save(temporary.toFile());
            /*
             * force(true) demande au système de pousser aussi les métadonnées.
             * Le fichier est minuscule, le coût reste sur le thread d'E/S dédié.
             */
            try (FileChannel channel = FileChannel.open(
                    temporary,
                    StandardOpenOption.WRITE)) {
                channel.force(true);
            }

            try {
                Files.move(
                        temporary,
                        file,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(
                        temporary,
                        file,
                        StandardCopyOption.REPLACE_EXISTING
                );
            }
        } catch (IOException exception) {
            logger.log(
                    Level.SEVERE,
                    "Impossible de sauvegarder les retours du tutoriel.",
                    exception
            );
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                logger.log(
                        Level.FINE,
                        "Nettoyage du fichier temporaire impossible.",
                        cleanupFailure
                );
            }
            throw new IllegalStateException(
                    "Sauvegarde des retours tutoriel impossible",
                    exception
            );
        }
    }

}
