package org.example;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SessionYamlStoreTest {
    @TempDir
    Path directory;

    @Test
    void conserveLeMondeAbsentEntreDeuxDemarragesPuisConsommeSonEntree() throws Exception {
        Path file = directory.resolve("farms.yml");
        String world = UUID.randomUUID().toString();
        YamlConfiguration initial = new YamlConfiguration();
        initial.set("version", 1);
        initial.set("farms.0.world", world);
        initial.set("farms.0.proprietes.note", "à conserver");
        initial.save(file.toFile());
        Logger logger = Logger.getAnonymousLogger();

        SessionYamlStore first = new SessionYamlStore(file.toFile(), "farms", logger);
        first.save(Stream.of(Map.of("world", "chargé", "width", 8)));
        YamlConfiguration saved = YamlFiles.loadForUpdate(file.toFile(), logger, "farms");
        assertEquals(world, saved.getString("farms.0.world"));
        assertEquals("à conserver", saved.getString("farms.0.proprietes.note"));
        assertEquals(8, saved.getInt("farms.1.width"));
        assertEquals(1, saved.getInt("version"));

        SessionYamlStore second = new SessionYamlStore(file.toFile(), "farms", logger);
        second.restored("0");
        second.save(Stream.of(Map.of("world", world, "width", 4)));
        saved = YamlFiles.loadForUpdate(file.toFile(), logger, "farms");
        assertEquals(2, saved.getConfigurationSection("farms").getKeys(false).size());
        assertEquals(4, saved.getInt("farms.0.width"));
        assertEquals(8, saved.getInt("farms.1.width"));
    }

    @Test
    void metLeYamlInvalideEnQuarantaineSansRemplacerLaSauvegardePrecedente() throws Exception {
        Path file = directory.resolve("forests.yml");
        Files.writeString(file, "forests: [incomplet");
        Path backup = Files.writeString(directory.resolve("forests.yml.bak"), "forests: {}\n");
        SessionYamlStore store = new SessionYamlStore(file.toFile(), "forests", Logger.getAnonymousLogger());
        store.save(Stream.empty());
        try (Stream<Path> files = Files.list(directory)) {
            Path original = files.filter(path -> path.getFileName().toString().contains(".corrupt-"))
                    .findFirst().orElseThrow();
            assertEquals("forests: [incomplet", Files.readString(original));
        }
        assertEquals("forests: {}\n", Files.readString(backup));
        assertTrue(Files.isRegularFile(file));
    }

    @Test
    void conserveUneCibleIllisibleEtUneSectionDeTypeInattendu() throws Exception {
        Path unreadable = Files.createDirectory(directory.resolve("ranches.yml"));
        SessionYamlStore blocked = new SessionYamlStore(unreadable.toFile(), "ranches", Logger.getAnonymousLogger());
        blocked.save(Stream.of(Map.of("world", "chargé")));
        assertTrue(Files.isDirectory(unreadable));

        Path invalidSection = Files.writeString(directory.resolve("farms.yml"), "farms: texte\n");
        SessionYamlStore store = new SessionYamlStore(invalidSection.toFile(), "farms", Logger.getAnonymousLogger());
        store.save(Stream.of(Map.of("world", "chargé")));
        assertEquals("farms: texte\n", Files.readString(invalidSection));
    }
}
