package org.example.village;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.example.YamlFiles;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

final class VillageMerchantStore {
    private static final int SCHEMA_VERSION = 1;
    private final Map<Key, Entry> entries = new LinkedHashMap<>();
    private final Set<Integer> retiredVillages = new LinkedHashSet<>();
    private final Logger logger;
    private final File file;
    private boolean writable = true;
    private boolean dirty;

    VillageMerchantStore(Plugin plugin) {
        this.logger = plugin.getLogger();
        this.file = new File(plugin.getDataFolder(), "village-merchants.yml");
        if (file.isFile()) {
            load();
        }
    }

    boolean isWritable() {
        return writable;
    }

    boolean containsVillage(int villageId) {
        return isRetired(villageId)
                || entries.keySet().stream().anyMatch(key -> key.villageId() == villageId);
    }

    boolean isRetired(int villageId) {
        return retiredVillages.contains(villageId);
    }

    Entry get(Key key) {
        return entries.get(key);
    }

    List<Entry> snapshot() {
        return List.copyOf(entries.values());
    }

    void put(Entry entry) {
        entries.put(entry.key(), entry);
        dirty = true;
    }

    void removeVillage(int villageId, boolean retired) {
        boolean removed = entries.keySet().removeIf(key -> key.villageId() == villageId);
        boolean recorded = retired && retiredVillages.add(villageId);
        dirty |= removed || recorded;
    }

    private void load() {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
            ConfigurationSection section = yaml.getConfigurationSection("merchants");
            if (yaml.getInt("schema-version") != SCHEMA_VERSION || section == null) {
                throw new IllegalArgumentException("Schéma de marchands inconnu.");
            }
            retiredVillages.addAll(yaml.getIntegerList("retired-villages"));
            for (String id : section.getKeys(false)) {
                ConfigurationSection fields = section.getConfigurationSection(id);
                if (fields == null || !fields.isInt("village-id")
                        || !fields.isSet("x") || !fields.isSet("y") || !fields.isSet("z")) {
                    throw new IllegalArgumentException("Entrée de marchand incomplète.");
                }
                Key key = new Key(fields.getInt("village-id"),
                        VillageEntityManager.MerchantType.valueOf(fields.getString("type", "")));
                Anchor anchor = new Anchor(
                        UUID.fromString(fields.getString("world", "")),
                        fields.getDouble("x", Double.NaN),
                        fields.getDouble("y", Double.NaN),
                        fields.getDouble("z", Double.NaN)
                );
                String entity = fields.getString("entity");
                if (entries.putIfAbsent(key, new Entry(
                        key, anchor, entity == null ? null : UUID.fromString(entity))) != null) {
                    throw new IllegalArgumentException("Marchand dupliqué.");
                }
            }
        } catch (IOException | InvalidConfigurationException | RuntimeException failure) {
            writable = false;
            logger.log(Level.SEVERE,
                    "Lecture du registre des marchands impossible.", failure);
        }
    }

    boolean save() {
        if (!writable || !dirty) {
            return writable;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", SCHEMA_VERSION);
        yaml.set("retired-villages", List.copyOf(retiredVillages));
        ConfigurationSection section = yaml.createSection("merchants");
        for (Entry entry : entries.values()) {
            Key key = entry.key();
            Anchor anchor = entry.anchor();
            ConfigurationSection fields = section.createSection(
                    key.villageId() + "-" + key.type().name());
            fields.set("village-id", key.villageId());
            fields.set("type", key.type().name());
            fields.set("world", anchor.worldId().toString());
            fields.set("x", anchor.x());
            fields.set("y", anchor.y());
            fields.set("z", anchor.z());
            if (entry.entityId() != null) {
                fields.set("entity", entry.entityId().toString());
            }
        }
        boolean saved = YamlFiles.saveAtomically(
                yaml, file, logger, "le registre des marchands des villages");
        dirty = !saved;
        return saved;
    }

    record Key(int villageId, VillageEntityManager.MerchantType type) {
    }

    record Entry(Key key, Anchor anchor, UUID entityId) {
        Entry withEntity(UUID replacement) {
            return new Entry(key, anchor, replacement);
        }
    }

    record Anchor(UUID worldId, double x, double y, double z) {
        Anchor {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("Ancre de marchand invalide.");
            }
        }

        static Anchor from(Location location) {
            return new Anchor(location.getWorld().getUID(),
                    location.getX(), location.getY(), location.getZ());
        }

        Location resolve() {
            World world = Bukkit.getWorld(worldId);
            return world == null ? null : new Location(world, x, y, z);
        }
    }
}
