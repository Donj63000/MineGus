package org.example;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.Map;
import java.util.logging.Logger;
import java.util.stream.Stream;

/** Conserve les entrées d'origine tant que leur session n'a pas démarré. */
final class SessionYamlStore {
    private final File file;
    private final String sectionName;
    private final Logger logger;
    private final YamlConfiguration pending;

    SessionYamlStore(File file, String sectionName, Logger logger) {
        this.file = file;
        this.sectionName = sectionName;
        this.logger = logger;
        pending = YamlFiles.loadForUpdate(file, logger, file.getName());
    }

    ConfigurationSection pendingEntries() {
        return pending == null ? null : pending.getConfigurationSection(sectionName);
    }

    void restored(String key) {
        ConfigurationSection section = pendingEntries();
        if (section != null) {
            section.set(key, null);
        }
    }

    void save(Stream<Map<String, Object>> active) {
        if (pending == null) {
            return;
        }
        YamlConfiguration snapshot = new YamlConfiguration();
        copy(pending, snapshot);
        ConfigurationSection section = snapshot.getConfigurationSection(sectionName);
        if (section == null) {
            if (snapshot.isSet(sectionName)) {
                logger.warning(file.getName() + " est conservé : section " + sectionName + " invalide.");
                return;
            }
            section = snapshot.createSection(sectionName);
        }
        int index = 0;
        for (var sessions = active.iterator(); sessions.hasNext();) {
            while (section.isSet(Integer.toString(index))) {
                index++;
            }
            section.createSection(Integer.toString(index++), sessions.next());
        }
        YamlFiles.saveAtomically(snapshot, file, logger, file.getName());
    }

    private static void copy(ConfigurationSection source, ConfigurationSection target) {
        for (Map.Entry<String, Object> entry : source.getValues(false).entrySet()) {
            if (entry.getValue() instanceof ConfigurationSection child) {
                copy(child, target.createSection(entry.getKey()));
            } else {
                target.set(entry.getKey(), entry.getValue());
            }
        }
    }
}
