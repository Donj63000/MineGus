package org.example.merchant;

import org.example.YamlFiles;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Gestionnaire du marchand personnalisé (/marchand).
 */
public final class MerchantManager implements CommandExecutor, Listener {

    private static final int MENU_SIZE = 54;
    private static final int OFFERS_PER_PAGE = 45;
    private static final int MAX_OUTPUT_ITEMS_PER_TRADE = 4096;
    private static final int MAX_OUTPUT_STACKS_PER_TRADE = 64;
    private static final int MAX_PERSISTED_CAP_RECORDS = 20_000;
    private static final int MAX_PERSISTED_COUNT = 1_000_000_000;
    private static final int CAP_FORMAT = 2;
    private static final String STABLE_OFFER_PREFIX = "v2:";

    private final JavaPlugin plugin;
    private final NamespacedKey traderKey;
    private final NamespacedKey itemKey;
    private final File merchantFile;
    private final File capFile;

    private String merchantId = "minegus_trader";
    private String merchantDisplayName = ChatColor.GOLD + "Marchand";
    private Sound tradeSound;
    private boolean logTrades = false;

    private final List<MerchantCategory> orderedCategories = new ArrayList<>();
    private final Map<String, MerchantCategory> categoriesById = new LinkedHashMap<>();
    private final Map<String, ResolvedOffer> offersById = new HashMap<>();
    private final Map<String, String> legacyOfferIds = new HashMap<>();
    private long catalogRevision;

    // Règles et limites
    private boolean allowOutputsAsInputs = false;
    private int defaultCapPlayerPerDay = 0;
    private int defaultCapServerPerDay = 0;

    // Statistiques des caps par jour
    private final Map<String, Integer> serverDailyCounts = new HashMap<>();
    private final Map<UUID, Map<String, Integer>> playerDailyCounts = new HashMap<>();
    private LocalTime resetTimeUtc = LocalTime.MIDNIGHT;
    private long nextResetEpochMillis = 0L;
    private BukkitTask capSaveTask;
    private boolean capStorageWritable = true;

    // Ensemble de tous les matériaux sortis par le marchand (pour les règles d'inputs)
    private final Set<Material> outputMaterials = EnumSet.noneOf(Material.class);

    /**
     * Instantané minimal utilisé pour rendre /marchand reload transactionnel.
     */
    private final class DefinitionState {
        private final String savedMerchantId = merchantId;
        private final String savedDisplayName = merchantDisplayName;
        private final boolean savedLogTrades = logTrades;
        private final boolean savedAllowOutputs = allowOutputsAsInputs;
        private final int savedDefaultPlayerCap = defaultCapPlayerPerDay;
        private final int savedDefaultServerCap = defaultCapServerPerDay;
        private final Sound savedTradeSound = tradeSound;
        private final LocalTime savedResetTime = resetTimeUtc;
        private final long savedNextReset = nextResetEpochMillis;
        private final Set<Material> savedOutputMaterials =
                outputMaterials.isEmpty()
                        ? EnumSet.noneOf(Material.class)
                        : EnumSet.copyOf(outputMaterials);
        private final Map<String, MerchantCategory> savedCategories =
                new LinkedHashMap<>(categoriesById);
        private final Map<String, ResolvedOffer> savedOffers =
                new HashMap<>(offersById);
        private final Map<String, String> savedLegacyIds =
                new HashMap<>(legacyOfferIds);
        private final List<MerchantCategory> savedOrder =
                new ArrayList<>(orderedCategories);

        private void restore() {
            merchantId = savedMerchantId;
            merchantDisplayName = savedDisplayName;
            logTrades = savedLogTrades;
            allowOutputsAsInputs = savedAllowOutputs;
            defaultCapPlayerPerDay = savedDefaultPlayerCap;
            defaultCapServerPerDay = savedDefaultServerCap;
            tradeSound = savedTradeSound;
            resetTimeUtc = savedResetTime;
            nextResetEpochMillis = savedNextReset;

            outputMaterials.clear();
            outputMaterials.addAll(savedOutputMaterials);
            categoriesById.clear();
            categoriesById.putAll(savedCategories);
            offersById.clear();
            offersById.putAll(savedOffers);
            legacyOfferIds.clear();
            legacyOfferIds.putAll(savedLegacyIds);
            orderedCategories.clear();
            orderedCategories.addAll(savedOrder);
        }
    }

    public MerchantManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.traderKey = new NamespacedKey(plugin, "marchand_npc");
        this.itemKey = new NamespacedKey(plugin, "marchand_item");
        if (!plugin.getDataFolder().exists()) {
            //noinspection ResultOfMethodCallIgnored
            plugin.getDataFolder().mkdirs();
        }
        this.merchantFile = new File(
                plugin.getDataFolder(),
                "marchand.yaml"
        );
        this.capFile = new File(
                plugin.getDataFolder(),
                "merchant-caps.yml"
        );
        ensureDefaultFile();
        if (!reloadDefinition()) {
            throw new IllegalStateException(
                    "marchand.yaml ne contient aucune offre valide."
            );
        }
        loadCapCounters();
        registerCommand();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        discoverExistingMerchants();
    }

    private void ensureDefaultFile() {
        if (!merchantFile.exists()) {
            plugin.saveResource("marchand.yaml", false);
        }
    }

    private void registerCommand() {
        if (plugin.getCommand("marchand") != null) {
            plugin.getCommand("marchand").setExecutor(this);
        } else {
            plugin.getLogger().warning("La commande /marchand est absente du plugin.yml");
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // /marchand reload
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("mineplugin.marchand.admin")) {
                sender.sendMessage(ChatColor.RED + "Tu n'as pas la permission pour /marchand reload.");
                return true;
            }
            if (reloadDefinition()) {
                closeMerchantMenus();
                discoverExistingMerchants();
                sender.sendMessage(ChatColor.GREEN
                        + "Configuration du marchand rechargée.");
            } else {
                sender.sendMessage(ChatColor.RED
                        + "Le rechargement a échoué; la dernière "
                        + "configuration valide reste active.");
            }
            return true;
        }

        // /marchand open [joueur]
        if (args.length >= 1 && args[0].equalsIgnoreCase("open")) {
            if (!sender.hasPermission("mineplugin.marchand.open")
                    && !sender.hasPermission("mineplugin.marchand.spawn")) {
                sender.sendMessage(ChatColor.RED + "Tu n'as pas la permission pour /marchand open.");
                return true;
            }

            Player target;
            if (args.length >= 2) {
                target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    sender.sendMessage(ChatColor.RED + "Joueur introuvable : " + args[1]);
                    return true;
                }
            } else {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage(ChatColor.RED + "Tu dois être en jeu pour utiliser /marchand open sans cible.");
                    return true;
                }
                target = p;
            }

            openCategoryMenu(target);
            if (sender != target) {
                sender.sendMessage(ChatColor.GREEN + "Menu du marchand ouvert pour " + target.getName() + ".");
            }
            return true;
        }

        if (args.length > 0) {
            sender.sendMessage(ChatColor.RED
                    + "Utilisation : /marchand [open [joueur]|reload].");
            return true;
        }

        // Comportement historique : /marchand -> spawn d'un PNJ marchand
        if (!(sender instanceof Player player)) {
            sender.sendMessage(ChatColor.RED + "Cette commande doit être exécutée en jeu.");
            return true;
        }
        if (!player.hasPermission("mineplugin.marchand.spawn")) {
            player.sendMessage(ChatColor.RED + "Tu n'as pas la permission pour /marchand.");
            return true;
        }
        spawnMerchant(player);
        return true;
    }

    private void spawnMerchant(Player player) {
        Villager villager = (Villager) player.getWorld().spawnEntity(player.getLocation(), EntityType.VILLAGER);
        prepareMerchantNpc(villager);
        player.sendMessage(ChatColor.GREEN + "Marchand invoqué. Clique-le pour échanger !");
    }

    public void prepareMerchantNpc(Villager villager) {
        PersistentDataContainer data = villager.getPersistentDataContainer();
        data.set(traderKey, PersistentDataType.STRING, merchantId);
        villager.setCustomName(merchantDisplayName);
        villager.setCustomNameVisible(true);
        villager.setAI(false);
        villager.setInvulnerable(true);
        villager.setCollidable(false);
        villager.setRemoveWhenFarAway(false);
        villager.setPersistent(true);
        villager.setSilent(true);
        villager.setVillagerLevel(5);
        villager.setProfession(Villager.Profession.NITWIT);
        villager.getInventory().clear();
    }

    /**
     * Recharge la définition de façon transactionnelle. Une erreur de syntaxe
     * ou une configuration sans offre ne doit jamais vider un marchand déjà
     * opérationnel.
     */
    private boolean reloadDefinition() {
        YamlConfiguration yaml =
                YamlConfiguration.loadConfiguration(merchantFile);
        ConfigurationSection categoriesSection =
                yaml.getConfigurationSection("categories");
        if (categoriesSection == null) {
            plugin.getLogger().severe(
                    "Aucune catégorie définie dans marchand.yaml; "
                            + "rechargement annulé."
            );
            return false;
        }

        DefinitionState previous = new DefinitionState();
        try {
            ConfigurationSection merchantSection =
                    yaml.getConfigurationSection("merchant");
            if (merchantSection != null) {
                this.merchantId = merchantSection.getString(
                        "id",
                        merchantId
                );
                this.merchantDisplayName = ChatColor.GOLD
                        + merchantSection.getString(
                                "display_name",
                                "Marchand"
                        );
                String resetStr = merchantSection.getString(
                        "reset_time_utc",
                        "00:00"
                );
                try {
                    this.resetTimeUtc = LocalTime.parse(resetStr);
                } catch (DateTimeParseException failure) {
                    plugin.getLogger().warning(
                            "Heure reset_time_utc invalide: "
                                    + resetStr
                                    + " (utilisation de 00:00)"
                    );
                    this.resetTimeUtc = LocalTime.MIDNIGHT;
                }
            }

            ConfigurationSection rules =
                    yaml.getConfigurationSection("rules");
            if (rules != null) {
                this.logTrades = rules.getBoolean(
                        "log_trades",
                        false
                );
                this.allowOutputsAsInputs = rules.getBoolean(
                        "allow_outputs_as_inputs",
                        false
                );
                ConfigurationSection defaultCaps =
                        rules.getConfigurationSection("default_caps");
                if (defaultCaps != null) {
                    this.defaultCapPlayerPerDay = Math.max(
                            0,
                            defaultCaps.getInt("per_player_per_day", 0)
                    );
                    this.defaultCapServerPerDay = Math.max(
                            0,
                            defaultCaps.getInt("per_server_per_day", 0)
                    );
                } else {
                    this.defaultCapPlayerPerDay = 0;
                    this.defaultCapServerPerDay = 0;
                }
                String soundName = rules.getString(
                        "sound_on_trade",
                        "ENTITY_VILLAGER_YES"
                );
                this.tradeSound = resolveTradeSound(soundName);
            } else {
                this.logTrades = false;
                this.allowOutputsAsInputs = false;
                this.defaultCapPlayerPerDay = 0;
                this.defaultCapServerPerDay = 0;
                this.tradeSound = resolveTradeSound(
                        "ENTITY_VILLAGER_YES"
                );
            }

            outputMaterials.clear();
            categoriesById.clear();
            offersById.clear();
            legacyOfferIds.clear();
            orderedCategories.clear();

            MaterialResolver resolver = new MaterialResolver();
            for (String id : categoriesSection.getKeys(false)) {
                ConfigurationSection categorySection =
                        categoriesSection.getConfigurationSection(id);
                if (categorySection == null) {
                    continue;
                }
                MerchantCategory category = parseCategory(
                        id,
                        categorySection,
                        resolver
                );
                if (category != null) {
                    categoriesById.put(id, category);
                }
            }

            if (categoriesById.isEmpty() || offersById.isEmpty()) {
                throw new IllegalArgumentException(
                        "marchand.yaml ne contient aucune offre exploitable."
                );
            }

            filterUnpayableOffers();
            List<String> order = Collections.emptyList();
            ConfigurationSection ui = merchantSection != null
                    ? merchantSection.getConfigurationSection("ui")
                    : null;
            if (ui != null) {
                order = ui.getStringList("categories_order");
            }
            for (String id : order) {
                MerchantCategory category = categoriesById.get(id);
                if (category != null
                        && !orderedCategories.contains(category)) {
                    orderedCategories.add(category);
                }
            }
            for (MerchantCategory category : categoriesById.values()) {
                if (!orderedCategories.contains(category)) {
                    orderedCategories.add(category);
                }
            }

            // Je ne remets les compteurs à zéro qu'après une validation du catalogue.
            resetCapsIfNeeded();
            recomputeNextResetEpoch();
            catalogRevision++;
            return true;
        } catch (RuntimeException | LinkageError failure) {
            previous.restore();
            plugin.getLogger().log(
                    java.util.logging.Level.SEVERE,
                    "La configuration du marchand est invalide; "
                            + "la dernière définition valide est conservée.",
                    failure
            );
            return false;
        }
    }

    private @Nullable Sound resolveTradeSound(String soundName) {
        try {
            return Sound.valueOf(soundName.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("Son inconnu pour le marchand: " + soundName);
            return null;
        } catch (RuntimeException | LinkageError throwable) {
            plugin.getLogger().warning("Impossible de charger le son du marchand dans cet environnement: "
                    + throwable.getClass().getSimpleName());
            return null;
        }
    }

    private void resetCapCounters() {
        serverDailyCounts.clear();
        playerDailyCounts.clear();
    }

    private void recomputeNextResetEpoch() {
        this.nextResetEpochMillis =
                computeNextResetEpoch(System.currentTimeMillis());
    }

    private long computeNextResetEpoch(long nowMillis) {
        Instant now = Instant.ofEpochMilli(nowMillis);
        ZonedDateTime utcNow = now.atZone(ZoneOffset.UTC);
        ZonedDateTime todayReset = utcNow
                .withHour(resetTimeUtc.getHour())
                .withMinute(resetTimeUtc.getMinute())
                .withSecond(0)
                .withNano(0);
        if (!todayReset.isAfter(utcNow)) {
            todayReset = todayReset.plusDays(1);
        }
        return todayReset.toInstant().toEpochMilli();
    }

    private void resetCapsIfNeeded() {
        long now = System.currentTimeMillis();
        if (nextResetEpochMillis == 0L || now >= nextResetEpochMillis) {
            resetCapCounters();
            nextResetEpochMillis = computeNextResetEpoch(now);
            scheduleCapSave();
        }
    }

    /**
     * Charge les compteurs quotidiens après les offres afin d'ignorer les
     * identifiants qui ne sont plus présents dans la configuration.
     */
    private void loadCapCounters() {
        if (Files.notExists(capFile.toPath())) {
            return;
        }

        YamlConfiguration yaml = YamlFiles.loadForUpdate(capFile, plugin.getLogger(), capFile.getName());
        if (yaml == null) {
            capStorageWritable = false;
            return;
        }
        int format = yaml.getInt("format-version", 1);
        if (format > CAP_FORMAT) {
            capStorageWritable = false;
            plugin.getLogger().warning("[Marchand] Format des quotas inconnu, fichier conservé.");
            return;
        }
        boolean legacy = format < CAP_FORMAT;
        if (legacy && capFile.isFile()) {
            try {
                Files.copy(capFile.toPath(), capFile.toPath().resolveSibling(
                        capFile.getName() + ".legacy-" + UUID.randomUUID() + ".bak"));
            } catch (IOException | SecurityException failure) {
                capStorageWritable = false;
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "[Marchand] Migration suspendue : copie des anciens quotas impossible.", failure);
            }
        }
        long now = System.currentTimeMillis();
        long storedReset = yaml.getLong(
                "next-reset-epoch-millis",
                0L
        );

        /*
         * Un timestamp très éloigné est traité comme une corruption et non
         * comme un moyen de bloquer les quotas indéfiniment.
         */
        long maximumReasonableReset = now + 3L * 24L * 60L * 60L * 1000L;
        if (storedReset <= now || storedReset > maximumReasonableReset) {
            resetCapCounters();
            nextResetEpochMillis = computeNextResetEpoch(now);
            scheduleCapSave();
            return;
        }

        resetCapCounters();
        nextResetEpochMillis = storedReset;
        int loadedRecords = 0;

        for (Map<?, ?> raw : yaml.getMapList("server")) {
            if (loadedRecords >= MAX_PERSISTED_CAP_RECORDS) {
                break;
            }
            String offerId = readCapOfferId(raw.get("offer"), legacy);
            int count = readPersistedCount(raw.get("count"));
            if (count > 0 && offerId != null) {
                serverDailyCounts.merge(offerId, count, MerchantManager::sumCounts);
                loadedRecords++;
            }
        }

        ConfigurationSection players =
                yaml.getConfigurationSection("players");
        if (players != null) {
            for (String rawPlayerId : players.getKeys(false)) {
                if (loadedRecords >= MAX_PERSISTED_CAP_RECORDS) {
                    break;
                }

                UUID playerId;
                try {
                    playerId = UUID.fromString(rawPlayerId);
                } catch (IllegalArgumentException ignored) {
                    plugin.getLogger().warning(
                            "[Marchand] UUID invalide ignoré dans "
                                    + "merchant-caps.yml: " + rawPlayerId
                    );
                    continue;
                }

                Map<String, Integer> counts = new HashMap<>();
                for (Map<?, ?> raw : players.getMapList(rawPlayerId)) {
                    if (loadedRecords >= MAX_PERSISTED_CAP_RECORDS) {
                        break;
                    }
                    String offerId = readCapOfferId(raw.get("offer"), legacy);
                    int count = readPersistedCount(raw.get("count"));
                    if (count > 0 && offerId != null) {
                        counts.merge(offerId, count, MerchantManager::sumCounts);
                        loadedRecords++;
                    }
                }
                if (!counts.isEmpty()) {
                    playerDailyCounts.put(playerId, counts);
                }
            }
        }

        if (loadedRecords >= MAX_PERSISTED_CAP_RECORDS) {
            plugin.getLogger().warning(
                    "[Marchand] merchant-caps.yml dépasse la limite de "
                            + MAX_PERSISTED_CAP_RECORDS
                            + " compteurs; les entrées restantes sont ignorées."
            );
        }
        if (legacy) {
            scheduleCapSave();
        }
    }

    private String readCapOfferId(Object rawId, boolean legacy) {
        String id = Objects.toString(rawId, "");
        if (legacy) {
            return legacyOfferIds.get(id);
        }
        return id.length() == STABLE_OFFER_PREFIX.length() + 36
                && id.startsWith(STABLE_OFFER_PREFIX) ? id : null;
    }

    private static int sumCounts(int first, int second) {
        return (int) Math.min(MAX_PERSISTED_COUNT, (long) first + second);
    }

    private int readPersistedCount(Object value) {
        long parsed;
        if (value instanceof Number number) {
            parsed = number.longValue();
        } else {
            try {
                parsed = Long.parseLong(Objects.toString(value, "0"));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        if (parsed <= 0L) {
            return 0;
        }
        return (int) Math.min(parsed, MAX_PERSISTED_COUNT);
    }

    private void scheduleCapSave() {
        if (!capStorageWritable || (capSaveTask != null && !capSaveTask.isCancelled())) {
            return;
        }
        capSaveTask = Bukkit.getScheduler().runTaskLater(
                plugin,
                () -> {
                    capSaveTask = null;
                    saveCapCounters();
                },
                20L
        );
    }

    private void saveCapCounters() {
        if (!capStorageWritable) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("format-version", CAP_FORMAT);
        yaml.set("next-reset-epoch-millis", nextResetEpochMillis);

        List<Map<String, Object>> serverRecords = new ArrayList<>();
        serverDailyCounts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    if (entry.getValue() > 0) {
                        Map<String, Object> record = new LinkedHashMap<>();
                        record.put("offer", entry.getKey());
                        record.put("count", entry.getValue());
                        serverRecords.add(record);
                    }
                });
        yaml.set("server", serverRecords);

        playerDailyCounts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(playerEntry -> {
                    List<Map<String, Object>> records = new ArrayList<>();
                    playerEntry.getValue().entrySet().stream()
                            .sorted(Map.Entry.comparingByKey())
                            .forEach(entry -> {
                                if (entry.getValue() > 0) {
                                    Map<String, Object> record =
                                            new LinkedHashMap<>();
                                    record.put("offer", entry.getKey());
                                    record.put("count", entry.getValue());
                                    records.add(record);
                                }
                            });
                    if (!records.isEmpty()) {
                        yaml.set(
                                "players." + playerEntry.getKey(),
                                records
                        );
                    }
                });

        YamlFiles.saveAtomically(
                yaml,
                capFile,
                plugin.getLogger(),
                "merchant-caps.yml"
        );
    }

    private MerchantCategory parseCategory(String id, ConfigurationSection section, MaterialResolver resolver) {
        String iconName = section.getString("icon", "BARRIER");
        Material icon = MaterialResolver.matchMaterial(iconName);
        if (icon == null) {
            plugin.getLogger().warning("Icône invalide pour la catégorie " + id + " : " + iconName);
            icon = Material.BARRIER;
        }
        String description = section.getString("description", "");
        String displayName = section.getString("display_name", null);
        IngredientDescriptor defaultInput = parseCategoryInput(section.getConfigurationSection("input"), resolver);
        List<Map<?, ?>> offerMaps = section.getMapList("offers");
        MerchantCategory category = new MerchantCategory(id, icon, description, displayName, defaultInput);
        int nextLegacyIndex = 0;
        for (Map<?, ?> raw : offerMaps) {
            OfferDefinition definition = OfferDefinition.fromMap(raw);
            if (definition == null) {
                plugin.getLogger().warning("Offre invalide dans " + id + " (données manquantes)");
                continue;
            }
            List<IngredientRequirement> requirements = definition.buildRequirements(resolver, defaultInput);
            if (requirements.isEmpty()) {
                plugin.getLogger().warning("Offre ignorée (entrée introuvable) dans " + id);
                continue;
            }
            List<Material> outputs = resolver.resolveToList(definition.getOutToken());
            if (outputs.isEmpty()) {
                plugin.getLogger().warning("Offre ignorée (sortie introuvable) dans " + id + " : " + definition.getOutToken());
                continue;
            }
            boolean validCombo = !raw.containsKey("in_combo")
                    || (!definition.getCombo().isEmpty() && definition.getCombo().size() == requirements.size());
            if (!validCombo) {
                plugin.getLogger().warning("Offre ignorée (coût combiné incomplet) dans " + id);
            }
            for (Material mat : outputs) {
                if (mat.isLegacy() || mat.isAir() || !mat.isItem()) {
                    plugin.getLogger().warning(
                            "Offre ignorée (sortie non distribuable) dans "
                                    + id + " : " + mat
                    );
                    continue;
                }
                int outputAmount = definition.getOutQuantity();
                int materialLimit = Math.min(
                        MAX_OUTPUT_ITEMS_PER_TRADE,
                        mat.getMaxStackSize() * MAX_OUTPUT_STACKS_PER_TRADE
                );
                if (outputAmount > materialLimit) {
                    plugin.getLogger().warning(
                            "Offre ignorée dans " + id
                                    + ": sortie de " + outputAmount
                                    + " objets supérieure à la limite de "
                                    + materialLimit + " pour " + mat + "."
                    );
                    continue;
                }

                String legacyId = id + ":" + nextLegacyIndex++;
                if (!validCombo) {
                    continue;
                }
                String offerId = stableOfferId(id, mat, outputAmount, requirements);
                legacyOfferIds.put(legacyId, offerId);
                if (offersById.containsKey(offerId)) {
                    plugin.getLogger().warning("Offre en double ignorée dans " + id + " : " + mat);
                    continue;
                }
                int capPlayer = definition.getCapPlayerPerDay();
                if (capPlayer == 0) capPlayer = defaultCapPlayerPerDay;
                int capServer = definition.getCapServerPerDay();
                if (capServer == 0) capServer = defaultCapServerPerDay;
                ResolvedOffer offer = new ResolvedOffer(
                        offerId,
                        category,
                        requirements,
                        mat,
                        outputAmount,
                        definition.getNote(),
                        capPlayer,
                        capServer
                );
                category.offers.add(offer);
                offersById.put(offerId, offer);
                outputMaterials.add(mat);
            }
        }
        return category;
    }

    private static String stableOfferId(String category, Material material, int amount,
                                        List<IngredientRequirement> requirements) {
        String price = requirements.stream()
                .map(ingredient -> ingredient.amount + ":" + ingredient.descriptor.materials.stream()
                        .map(Material::name).sorted().collect(Collectors.joining(",")))
                .sorted().collect(Collectors.joining(";"));
        String identity = category.length() + ":" + category + ":" + material.name() + ":" + amount + ":" + price;
        return STABLE_OFFER_PREFIX + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
    }

    private void filterUnpayableOffers() {
        for (MerchantCategory category : categoriesById.values()) {
            var offers = category.offers.listIterator();
            while (offers.hasNext()) {
                ResolvedOffer offer = offers.next();
                List<IngredientRequirement> payable = new ArrayList<>();
                for (IngredientRequirement ingredient : offer.requirements) {
                    Set<Material> allowed = ingredient.descriptor.materials.stream()
                            .filter(material -> !material.isLegacy() && !material.isAir() && material.isItem()
                                    && isAllowedAsInput(material))
                            .collect(Collectors.toCollection(LinkedHashSet::new));
                    if (allowed.isEmpty()) {
                        break;
                    }
                    payable.add(new IngredientRequirement(new IngredientDescriptor(allowed), ingredient.amount));
                }
                if (payable.size() < offer.requirements.size()) {
                    offers.remove();
                    offersById.remove(offer.id);
                    plugin.getLogger().warning("Offre masquée (ingrédient impossible à payer) dans "
                            + category.id + " : " + offer.outputMaterial);
                } else {
                    ResolvedOffer available = new ResolvedOffer(offer.id, category, payable,
                            offer.outputMaterial, offer.outputAmount, offer.note,
                            offer.capPlayerPerDay, offer.capServerPerDay);
                    offers.set(available);
                    offersById.put(offer.id, available);
                }
            }
        }
        categoriesById.values().removeIf(category -> category.offers.isEmpty());
    }

    private IngredientDescriptor parseCategoryInput(@Nullable ConfigurationSection inputSection, MaterialResolver resolver) {
        if (inputSection == null) {
            return null;
        }
        String type = inputSection.getString("type", "MATERIAL").toUpperCase(Locale.ROOT);
        String key = inputSection.getString("key");
        if (key == null || key.isEmpty()) {
            return null;
        }
        String token = switch (type) {
            case "TAG" -> "TAG:" + key;
            case "ALIAS" -> "ALIAS:" + key;
            default -> key;
        };
        return IngredientDescriptor.fromToken(token, resolver);
    }

    private void discoverExistingMerchants() {
        for (World world : Bukkit.getWorlds()) {
            for (Villager villager : world.getEntitiesByClass(Villager.class)) {
                if (isMerchant(villager)) {
                    prepareMerchantNpc(villager);
                }
            }
        }
    }

    private boolean isMerchant(Entity entity) {
        if (!(entity instanceof Villager villager)) {
            return false;
        }
        PersistentDataContainer data = villager.getPersistentDataContainer();
        return merchantId.equals(data.get(traderKey, PersistentDataType.STRING));
    }

    @EventHandler
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        if (handleMerchantInteraction(event.getPlayer(), event.getRightClicked())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPlayerInteractAtEntity(PlayerInteractAtEntityEvent event) {
        if (handleMerchantInteraction(event.getPlayer(), event.getRightClicked())) {
            event.setCancelled(true);
        }
    }

    private boolean handleMerchantInteraction(Player player, Entity clicked) {
        if (!isMerchant(clicked)) {
            return false;
        }
        openCategoryMenu(player);
        return true;
    }

    private void openCategoryMenu(Player player) {
        MenuHolder holder = new MenuHolder(MenuType.CATEGORIES, null, 0, catalogRevision);
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, merchantDisplayName + " - Catégories");
        holder.setInventory(inv);
        for (int i = 0; i < orderedCategories.size() && i < MENU_SIZE; i++) {
            MerchantCategory category = orderedCategories.get(i);
            inv.setItem(i, buildCategoryItem(category));
        }
        player.openInventory(inv);
    }

    private ItemStack buildCategoryItem(MerchantCategory category) {
        ItemStack item = new ItemStack(category.icon);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + category.displayName);
        List<String> lore = new ArrayList<>();
        if (!category.description.isEmpty()) {
            lore.addAll(wrapText(ChatColor.GRAY + category.description, 40));
            lore.add("");
        }
        lore.add(ChatColor.YELLOW + "Offres : " + category.offers.size());
        meta.setLore(lore);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, "cat:" + category.id);
        item.setItemMeta(meta);
        return item;
    }

    private void openOfferMenu(Player player, MerchantCategory category, int page) {
        int maxPages = Math.max(1, (int) Math.ceil(category.offers.size() / (double) OFFERS_PER_PAGE));
        if (page < 0) page = 0;
        if (page >= maxPages) page = maxPages - 1;
        MenuHolder holder = new MenuHolder(MenuType.OFFERS, category.id, page, catalogRevision);
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE,
                merchantDisplayName + " - " + category.displayName + " (" + (page + 1) + "/" + maxPages + ")");
        holder.setInventory(inv);
        int startIndex = page * OFFERS_PER_PAGE;
        for (int slot = 0; slot < OFFERS_PER_PAGE; slot++) {
            int offerIndex = startIndex + slot;
            if (offerIndex >= category.offers.size()) {
                break;
            }
            ResolvedOffer offer = category.offers.get(offerIndex);
            inv.setItem(slot, buildOfferItem(offer));
        }
        inv.setItem(45, createNavItem(Material.BARRIER, ChatColor.RED + "Retour", "nav:back"));
        if (page > 0) {
            inv.setItem(48, createNavItem(Material.ARROW, ChatColor.YELLOW + "Page précédente", "nav:prev"));
        }
        if (page < maxPages - 1) {
            inv.setItem(50, createNavItem(Material.ARROW, ChatColor.YELLOW + "Page suivante", "nav:next"));
        }
        player.openInventory(inv);
    }

    private ItemStack createNavItem(Material material, String name, String key) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, key);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack buildOfferItem(ResolvedOffer offer) {
        ItemStack item = new ItemStack(offer.outputMaterial);
        int amount = Math.min(offer.outputAmount, item.getMaxStackSize());
        item.setAmount(Math.max(1, amount));
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.AQUA + formatMaterialName(offer.outputMaterial));
        List<String> lore = new ArrayList<>();
        lore.add(ChatColor.GOLD + "Résultat : " + offer.outputAmount + " x " + formatMaterialName(offer.outputMaterial));
        lore.add("");
        lore.add(ChatColor.GRAY + "Coût :");
        for (IngredientRequirement requirement : offer.requirements) {
            lore.add(ChatColor.YELLOW + " - " + requirement.amount + " x " + requirement.descriptor.displayName);
        }
        if (offer.note != null && !offer.note.isEmpty()) {
            lore.add("");
            lore.add(ChatColor.DARK_AQUA + offer.note);
        }
        lore.add("");
        lore.add(ChatColor.GREEN + "Clique pour échanger");
        meta.setLore(lore);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, "offer:" + offer.id);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof MenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (holder.revision != catalogRevision || event.getRawSlot() < 0
                || event.getRawSlot() >= event.getInventory().getSize()) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        if (current == null || !current.hasItemMeta()) {
            return;
        }
        String payload = current.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
        if (payload == null) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (payload.startsWith("cat:")) {
            String categoryId = payload.substring(4);
            MerchantCategory category = categoriesById.get(categoryId);
            if (category != null) {
                scheduleMenuChange(player, holder, () -> openOfferMenu(player, category, 0));
            }
            return;
        }
        if (payload.startsWith("offer:")) {
            String offerId = payload.substring(6);
            ResolvedOffer offer = offersById.get(offerId);
            if (offer != null) {
                attemptTrade(player, offer);
            }
            return;
        }
        switch (payload) {
            case "nav:back" -> scheduleMenuChange(player, holder, () -> openCategoryMenu(player));
            case "nav:prev" -> {
                MerchantCategory category = categoriesById.get(holder.categoryId);
                if (category != null) {
                    scheduleMenuChange(player, holder, () -> openOfferMenu(player, category, holder.page - 1));
                }
            }
            case "nav:next" -> {
                MerchantCategory category = categoriesById.get(holder.categoryId);
                if (category != null) {
                    scheduleMenuChange(player, holder, () -> openOfferMenu(player, category, holder.page + 1));
                }
            }
            default -> {
            }
        }
    }

    private void scheduleMenuChange(Player player, MenuHolder current, Runnable next) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && current.revision == catalogRevision
                    && player.getOpenInventory().getTopInventory().getHolder() == current) {
                next.run();
            }
        });
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    private void attemptTrade(Player player, ResolvedOffer offer) {
        if (!isTradeAllowed(player, offer)) {
            return;
        }
        if (!hasIngredients(player.getInventory(), offer.requirements)) {
            player.sendMessage(ChatColor.RED + "Ingrédients insuffisants.");
            return;
        }
        removeIngredients(player.getInventory(), offer.requirements);
        giveOutputs(player, offer);
        recordTrade(player, offer);
        if (tradeSound != null) {
            player.playSound(player.getLocation(), tradeSound, 1f, 1f);
        }
        if (logTrades) {
            plugin.getLogger().info(player.getName() + " a échangé contre "
                    + offer.outputAmount + "x " + offer.outputMaterial
                    + " (offre " + offer.id + ")");
        }
    }

    private boolean isTradeAllowed(Player player, ResolvedOffer offer) {
        resetCapsIfNeeded();

        int newRecords = 0;
        int capPerPlayer = offer.getCapPlayerPerDay();
        if (!capStorageWritable && (capPerPlayer > 0 || offer.getCapServerPerDay() > 0)) {
            player.sendMessage(ChatColor.RED + "Les quotas du marchand sont indisponibles.");
            return false;
        }
        if (capPerPlayer > 0) {
            Map<String, Integer> perOffer =
                    playerDailyCounts.get(player.getUniqueId());
            int used = perOffer == null
                    ? 0
                    : perOffer.getOrDefault(offer.id, 0);
            if (used >= capPerPlayer) {
                player.sendMessage(ChatColor.RED
                        + "Tu as déjà utilisé cette offre "
                        + used + "/" + capPerPlayer
                        + " fois aujourd'hui.");
                return false;
            }
            if (perOffer == null || !perOffer.containsKey(offer.id)) {
                newRecords++;
            }
        }

        int capPerServer = offer.getCapServerPerDay();
        if (capPerServer > 0) {
            int used = serverDailyCounts.getOrDefault(offer.id, 0);
            if (used >= capPerServer) {
                player.sendMessage(ChatColor.RED
                        + "Cette offre n'est plus disponible aujourd'hui.");
                return false;
            }
            if (!serverDailyCounts.containsKey(offer.id)) {
                newRecords++;
            }
        }

        /*
         * Le suivi des quotas est volontairement fail-closed : mieux vaut
         * refuser un échange exceptionnel que perdre son compteur et permettre
         * un contournement des limites après redémarrage.
         */
        if (newRecords > 0
                && countCapRecords() + newRecords
                > MAX_PERSISTED_CAP_RECORDS) {
            plugin.getLogger().warning(
                    "[Marchand] Limite de compteurs quotidiens atteinte; "
                            + "échange refusé pour " + player.getUniqueId() + "."
            );
            player.sendMessage(ChatColor.RED
                    + "Le marchand est temporairement indisponible "
                    + "pour cette offre.");
            return false;
        }

        return true;
    }

    private int countCapRecords() {
        int count = serverDailyCounts.size();
        for (Map<String, Integer> playerCounts :
                playerDailyCounts.values()) {
            count += playerCounts.size();
            if (count >= MAX_PERSISTED_CAP_RECORDS) {
                return count;
            }
        }
        return count;
    }

    private void recordTrade(Player player, ResolvedOffer offer) {
        resetCapsIfNeeded();

        int capPerPlayer = offer.getCapPlayerPerDay();
        if (capPerPlayer > 0) {
            Map<String, Integer> perOffer = playerDailyCounts
                    .computeIfAbsent(player.getUniqueId(), id -> new HashMap<>());
            int current = perOffer.getOrDefault(offer.id, 0);
            perOffer.put(
                    offer.id,
                    (int) Math.min(
                            (long) MAX_PERSISTED_COUNT,
                            (long) current + 1L
                    )
            );
        }

        int capPerServer = offer.getCapServerPerDay();
        if (capPerServer > 0) {
            int current = serverDailyCounts.getOrDefault(offer.id, 0);
            serverDailyCounts.put(
                    offer.id,
                    (int) Math.min(
                            (long) MAX_PERSISTED_COUNT,
                            (long) current + 1L
                    )
            );
        }
        scheduleCapSave();
    }

    private boolean isAllowedAsInput(Material material) {
        if (!allowOutputsAsInputs && outputMaterials.contains(material)) {
            return false;
        }
        return true;
    }

    private boolean hasIngredients(PlayerInventory inventory, List<IngredientRequirement> requirements) {
        ItemStack[] contents = inventory.getContents();
        int[] toRemove = new int[contents.length];
        for (IngredientRequirement requirement : requirements) {
            int remaining = requirement.amount;
            for (int slot = 0; slot < contents.length; slot++) {
                ItemStack stack = contents[slot];
                if (stack == null) continue;
                if (!isAllowedAsInput(stack.getType())) continue;
                if (!requirement.descriptor.matches(stack.getType())) continue;
                int available = stack.getAmount() - toRemove[slot];
                if (available <= 0) continue;
                int take = Math.min(available, remaining);
                toRemove[slot] += take;
                remaining -= take;
                if (remaining <= 0) break;
            }
            if (remaining > 0) {
                return false;
            }
        }
        return true;
    }

    private void removeIngredients(PlayerInventory inventory, List<IngredientRequirement> requirements) {
        ItemStack[] contents = inventory.getContents();
        int[] toRemove = new int[contents.length];
        for (IngredientRequirement requirement : requirements) {
            int remaining = requirement.amount;
            for (int slot = 0; slot < contents.length; slot++) {
                ItemStack stack = contents[slot];
                if (stack == null) continue;
                if (!isAllowedAsInput(stack.getType())) continue;
                if (!requirement.descriptor.matches(stack.getType())) continue;
                int available = stack.getAmount() - toRemove[slot];
                if (available <= 0) continue;
                int take = Math.min(available, remaining);
                toRemove[slot] += take;
                remaining -= take;
                if (remaining <= 0) break;
            }
        }
        for (int slot = 0; slot < contents.length; slot++) {
            int take = toRemove[slot];
            if (take <= 0) continue;
            ItemStack stack = contents[slot];
            if (stack == null) continue;
            int newAmount = stack.getAmount() - take;
            if (newAmount <= 0) {
                inventory.clear(slot);
            } else {
                stack.setAmount(newAmount);
            }
        }
    }

    private void giveOutputs(Player player, ResolvedOffer offer) {
        int remaining = offer.outputAmount;
        while (remaining > 0) {
            int give = Math.min(remaining, offer.outputMaterial.getMaxStackSize());
            ItemStack stack = new ItemStack(offer.outputMaterial, give);
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
            if (!leftover.isEmpty()) {
                leftover.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
            }
            remaining -= give;
        }
    }

    @EventHandler
    public void onMerchantDamage(EntityDamageEvent event) {
        if (isMerchant(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    public void shutdown() {
        if (capSaveTask != null) {
            capSaveTask.cancel();
            capSaveTask = null;
        }
        saveCapCounters();

        closeMerchantMenus();
    }

    private void closeMerchantMenus() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory()
                    .getTopInventory()
                    .getHolder() instanceof MenuHolder) {
                player.closeInventory();
            }
        }
    }

    private static List<String> wrapText(String text, int lineLength) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> lines = new ArrayList<>();
        String[] words = text.split(" ");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            if (current.length() + word.length() + 1 > lineLength) {
                lines.add(current.toString());
                current = new StringBuilder();
            }
            if (current.length() > 0) current.append(' ');
            current.append(word);
        }
        if (current.length() > 0) {
            lines.add(current.toString());
        }
        return lines;
    }

    private static String formatId(String id) {
        return Arrays.stream(id.split("[_-]"))
                .filter(s -> !s.isEmpty())
                .map(s -> Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(" "));
    }

    private static final Map<Material, String> MATERIAL_FR = Map.ofEntries(
            Map.entry(Material.OAK_LOG, "Bûche de chêne"),
            Map.entry(Material.SPRUCE_LOG, "Bûche de sapin"),
            Map.entry(Material.BIRCH_LOG, "Bûche de bouleau"),
            Map.entry(Material.JUNGLE_LOG, "Bûche d'acajou"),
            Map.entry(Material.ACACIA_LOG, "Bûche d'acacia"),
            Map.entry(Material.DARK_OAK_LOG, "Bûche de chêne noir"),
            Map.entry(Material.MANGROVE_LOG, "Bûche de palétuvier"),
            Map.entry(Material.CHERRY_LOG, "Bûche de cerisier"),
            Map.entry(Material.PALE_OAK_LOG, "Bûche de chêne pâle"),
            Map.entry(Material.BAMBOO_BLOCK, "Bloc de bambou"),
            Map.entry(Material.BAMBOO_PLANKS, "Planches de bambou"),
            Map.entry(Material.BAMBOO_MOSAIC, "Mosaïque de bambou"),

            Map.entry(Material.OAK_PLANKS, "Planches de chêne"),
            Map.entry(Material.BARREL, "Tonneau"),
            Map.entry(Material.CHISELED_BOOKSHELF, "Bibliothèque sculptée"),
            Map.entry(Material.LECTERN, "Pupitre"),

            Map.entry(Material.STONE, "Pierre"),
            Map.entry(Material.COBBLESTONE, "Pierre taillée"),
            Map.entry(Material.STONE_BRICKS, "Briques de pierre"),
            Map.entry(Material.SMOOTH_STONE, "Pierre lisse"),
            Map.entry(Material.ANDESITE, "Andésite"),
            Map.entry(Material.POLISHED_ANDESITE, "Andésite polie"),
            Map.entry(Material.DIORITE, "Diorite"),
            Map.entry(Material.POLISHED_DIORITE, "Diorite polie"),
            Map.entry(Material.GRANITE, "Granite"),
            Map.entry(Material.POLISHED_GRANITE, "Granite poli"),
            Map.entry(Material.SANDSTONE, "Grès"),
            Map.entry(Material.SMOOTH_SANDSTONE, "Grès lisse"),
            Map.entry(Material.RED_SANDSTONE, "Grès rouge"),
            Map.entry(Material.SMOOTH_RED_SANDSTONE, "Grès rouge lisse"),
            Map.entry(Material.CLAY, "Argile"),
            Map.entry(Material.BRICKS, "Briques"),

            Map.entry(Material.TUFF, "Tuf"),
            Map.entry(Material.TUFF_BRICKS, "Briques de tuf"),
            Map.entry(Material.CHISELED_TUFF, "Tuf sculpté"),
            Map.entry(Material.COBBLED_DEEPSLATE, "Deepslate taillée"),
            Map.entry(Material.DEEPSLATE_BRICKS, "Briques de deepslate"),
            Map.entry(Material.DEEPSLATE_TILES, "Carreaux de deepslate"),
            Map.entry(Material.POLISHED_DEEPSLATE, "Deepslate polie"),
            Map.entry(Material.CHISELED_DEEPSLATE, "Deepslate sculptée"),

            Map.entry(Material.SAND, "Sable"),
            Map.entry(Material.RED_SAND, "Sable rouge"),
            Map.entry(Material.GRAVEL, "Gravier"),
            Map.entry(Material.GLASS, "Verre"),
            Map.entry(Material.TINTED_GLASS, "Verre teinté"),
            Map.entry(Material.AMETHYST_BLOCK, "Bloc d'améthyste"),
            Map.entry(Material.TERRACOTTA, "Terre cuite"),

            Map.entry(Material.QUARTZ_BLOCK, "Bloc de quartz"),
            Map.entry(Material.SMOOTH_QUARTZ, "Quartz lisse"),
            Map.entry(Material.QUARTZ_PILLAR, "Pilier de quartz"),
            Map.entry(Material.CHISELED_QUARTZ_BLOCK, "Quartz ciselé"),

            Map.entry(Material.COPPER_BLOCK, "Bloc de cuivre"),
            Map.entry(Material.CUT_COPPER, "Cuivre taillé"),
            Map.entry(Material.EXPOSED_CUT_COPPER, "Cuivre taillé exposé"),
            Map.entry(Material.WEATHERED_CUT_COPPER, "Cuivre taillé altéré"),
            Map.entry(Material.OXIDIZED_CUT_COPPER, "Cuivre taillé oxydé"),
            Map.entry(Material.WAXED_CUT_COPPER, "Cuivre taillé ciré"),
            Map.entry(Material.WAXED_EXPOSED_CUT_COPPER, "Cuivre taillé exposé ciré"),
            Map.entry(Material.WAXED_WEATHERED_CUT_COPPER, "Cuivre taillé altéré ciré"),
            Map.entry(Material.WAXED_OXIDIZED_CUT_COPPER, "Cuivre taillé oxydé ciré"),
            Map.entry(Material.CHISELED_COPPER, "Cuivre sculpté"),
            Map.entry(Material.COPPER_GRATE, "Grille en cuivre"),
            Map.entry(Material.COPPER_BULB, "Ampoule en cuivre"),
            Map.entry(Material.EXPOSED_COPPER_BULB, "Ampoule en cuivre exposée"),
            Map.entry(Material.WEATHERED_COPPER_BULB, "Ampoule en cuivre altérée"),
            Map.entry(Material.OXIDIZED_COPPER_BULB, "Ampoule en cuivre oxydée"),
            Map.entry(Material.WAXED_COPPER_BULB, "Ampoule en cuivre cirée"),
            Map.entry(Material.WAXED_EXPOSED_COPPER_BULB, "Ampoule en cuivre exposée cirée"),
            Map.entry(Material.WAXED_WEATHERED_COPPER_BULB, "Ampoule en cuivre altérée cirée"),
            Map.entry(Material.WAXED_OXIDIZED_COPPER_BULB, "Ampoule en cuivre oxydée cirée"),

            Map.entry(Material.NETHERRACK, "Netherrack"),
            Map.entry(Material.NETHER_BRICKS, "Briques du Nether"),
            Map.entry(Material.BASALT, "Basalte"),
            Map.entry(Material.POLISHED_BASALT, "Basalte poli"),
            Map.entry(Material.SMOOTH_BASALT, "Basalte lisse"),
            Map.entry(Material.BLACKSTONE, "Pierre noire"),
            Map.entry(Material.POLISHED_BLACKSTONE, "Pierre noire polie"),
            Map.entry(Material.POLISHED_BLACKSTONE_BRICKS, "Briques de pierre noire polie"),
            Map.entry(Material.CHISELED_POLISHED_BLACKSTONE, "Pierre noire polie sculptée"),
            Map.entry(Material.GLOWSTONE, "Pierre lumineuse"),
            Map.entry(Material.REDSTONE_LAMP, "Lampe de redstone"),
            Map.entry(Material.NETHER_WART_BLOCK, "Bloc de verrues du Nether"),
            Map.entry(Material.RED_NETHER_BRICKS, "Briques du Nether rouges"),

            Map.entry(Material.PRISMARINE, "Prismarine"),
            Map.entry(Material.PRISMARINE_BRICKS, "Briques de prismarine"),
            Map.entry(Material.DARK_PRISMARINE, "Prismarine sombre"),
            Map.entry(Material.SEA_LANTERN, "Lanterne marine"),

            Map.entry(Material.END_STONE, "Pierre de l'End"),
            Map.entry(Material.END_STONE_BRICKS, "Briques de l'End"),
            Map.entry(Material.PURPUR_BLOCK, "Bloc de purpur"),
            Map.entry(Material.PURPUR_PILLAR, "Pilier de purpur"),
            Map.entry(Material.PURPUR_STAIRS, "Escaliers en purpur"),
            Map.entry(Material.PURPUR_SLAB, "Dalle de purpur"),

            Map.entry(Material.MOSS_BLOCK, "Bloc de mousse"),
            Map.entry(Material.MOSS_CARPET, "Tapis de mousse"),
            Map.entry(Material.PALE_MOSS_BLOCK, "Bloc de mousse pâle"),
            Map.entry(Material.PALE_MOSS_CARPET, "Tapis de mousse pâle"),
            Map.entry(Material.PALE_HANGING_MOSS, "Mousse pâle suspendue"),

            Map.entry(Material.IRON_BLOCK, "Bloc de fer"),
            Map.entry(Material.RAIL, "Rail"),
            Map.entry(Material.GOLD_BLOCK, "Bloc d'or"),
            Map.entry(Material.REDSTONE_BLOCK, "Bloc de redstone"),
            Map.entry(Material.POWERED_RAIL, "Rails propulseurs"),
            Map.entry(Material.DETECTOR_RAIL, "Rails détecteurs"),
            Map.entry(Material.ACTIVATOR_RAIL, "Rails déclencheurs"),
            Map.entry(Material.SCAFFOLDING, "Échafaudage"),

            Map.entry(Material.STONECUTTER, "Tailleur de pierre"),
            Map.entry(Material.FURNACE, "Fourneau"),
            Map.entry(Material.ANVIL, "Enclume"),
            Map.entry(Material.CARTOGRAPHY_TABLE, "Table de cartographie"),
            Map.entry(Material.LOOM, "Métier à tisser"),
            Map.entry(Material.SMITHING_TABLE, "Table de forgeron"),
            Map.entry(Material.GRINDSTONE, "Meule"),
            Map.entry(Material.COMPOSTER, "Composteur"),
            Map.entry(Material.JUKEBOX, "Jukebox"),

            Map.entry(Material.COAL_BLOCK, "Bloc de charbon"),
            Map.entry(Material.TORCH, "Torche"),
            Map.entry(Material.SHROOMLIGHT, "Champilampe"),

            Map.entry(Material.NETHERITE_BLOCK, "Bloc de Netherite"),
            Map.entry(Material.LODESTONE, "Magnétite"),
            Map.entry(Material.CRYING_OBSIDIAN, "Obsidienne pleureuse"),
            Map.entry(Material.RESPAWN_ANCHOR, "Ancre de réapparition"),
            Map.entry(Material.OBSIDIAN, "Obsidienne"),
            Map.entry(Material.ENCHANTING_TABLE, "Table d'enchantement"),

            Map.entry(Material.SCULK, "Sculk"),
            Map.entry(Material.SCULK_SENSOR, "Capteur de sculk"),
            Map.entry(Material.CALIBRATED_SCULK_SENSOR, "Capteur de sculk calibré"),
            Map.entry(Material.SCULK_CATALYST, "Catalyseur de sculk")
    );

    private static String formatMaterialName(Material material) {
        String fr = MATERIAL_FR.get(material);
        if (fr != null) {
            return fr;
        }
        return Arrays.stream(material.name().split("_"))
                .map(word -> word.substring(0, 1) + word.substring(1).toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(" "));
    }

    private static final class MerchantCategory {
        private final String id;
        private final Material icon;
        private final String description;
        private final String displayName;
        private final IngredientDescriptor defaultInput;
        private final List<ResolvedOffer> offers = new ArrayList<>();

        private MerchantCategory(String id, Material icon, @Nullable String description,
                                 @Nullable String displayName, @Nullable IngredientDescriptor defaultInput) {
            this.id = id;
            this.icon = icon;
            this.description = description == null ? "" : description;
            this.displayName = (displayName == null || displayName.isEmpty()) ? formatId(id) : displayName;
            this.defaultInput = defaultInput;
        }
    }

    private static final class ResolvedOffer {
        private final String id;
        private final MerchantCategory category;
        private final List<IngredientRequirement> requirements;
        private final Material outputMaterial;
        private final int outputAmount;
        private final String note;
        private final int capPlayerPerDay;
        private final int capServerPerDay;

        private ResolvedOffer(String id, MerchantCategory category, List<IngredientRequirement> requirements,
                              Material outputMaterial, int outputAmount, String note,
                              int capPlayerPerDay, int capServerPerDay) {
            this.id = id;
            this.category = category;
            this.requirements = requirements;
            this.outputMaterial = outputMaterial;
            this.outputAmount = outputAmount;
            this.note = note;
            this.capPlayerPerDay = capPlayerPerDay;
            this.capServerPerDay = capServerPerDay;
        }

        public int getCapPlayerPerDay() {
            return capPlayerPerDay;
        }

        public int getCapServerPerDay() {
            return capServerPerDay;
        }
    }

    private static final class IngredientRequirement {
        private final IngredientDescriptor descriptor;
        private final int amount;

        private IngredientRequirement(IngredientDescriptor descriptor, int amount) {
            this.descriptor = descriptor;
            this.amount = Math.max(1, amount);
        }
    }

    private static final class IngredientDescriptor {
        private final Set<Material> materials;
        private final String displayName;

        private IngredientDescriptor(Set<Material> materials) {
            this.materials = Collections.unmodifiableSet(materials);
            this.displayName = buildDisplayName(materials);
        }

        private static IngredientDescriptor fromToken(String token, MaterialResolver resolver) {
            List<Material> materials = resolver.resolveToList(token);
            if (materials.isEmpty()) {
                return null;
            }
            return new IngredientDescriptor(new LinkedHashSet<>(materials));
        }

        private boolean matches(Material material) {
            return materials.contains(material);
        }

        private static String buildDisplayName(Set<Material> materials) {
            if (materials.isEmpty()) {
                return "?";
            }
            if (materials.size() == 1) {
                return formatMaterialName(materials.iterator().next());
            }
            List<String> names = materials.stream()
                    .map(MerchantManager::formatMaterialName)
                    .limit(3)
                    .collect(Collectors.toList());
            String label = String.join(", ", names);
            if (materials.size() > 3) {
                label += " +" + (materials.size() - 3) + " autres";
            }
            return label;
        }
    }

    private enum MenuType {
        CATEGORIES,
        OFFERS
    }

    private static final class MenuHolder implements InventoryHolder {
        private final MenuType type;
        private final String categoryId;
        private final int page;
        private final long revision;
        private Inventory inventory;

        private MenuHolder(MenuType type, String categoryId, int page, long revision) {
            this.type = type;
            this.categoryId = categoryId;
            this.page = page;
            this.revision = revision;
        }

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class OfferDefinition {
        private final String outToken;
        private final int outQuantity;
        private final String inToken;
        private final int inQuantity;
        private final Map<String, Integer> combo;
        private final String note;
        private final int capPlayerPerDay;
        private final int capServerPerDay;

        private OfferDefinition(String outToken, int outQuantity, String inToken, int inQuantity,
                                Map<String, Integer> combo, String note,
                                int capPlayerPerDay, int capServerPerDay) {
            this.outToken = outToken;
            this.outQuantity = outQuantity;
            this.inToken = inToken;
            this.inQuantity = inQuantity;
            this.combo = combo;
            this.note = note;
            this.capPlayerPerDay = capPlayerPerDay;
            this.capServerPerDay = capServerPerDay;
        }

        static OfferDefinition fromMap(Map<?, ?> raw) {
            if (raw == null) return null;
            Object out = raw.get("out");
            if (out == null) {
                return null;
            }
            String outToken = out.toString();
            int outQty = toInt(raw.get("out_qty"), 1);
            String inToken = raw.containsKey("in") ? Objects.toString(raw.get("in"), null) : null;
            int inQty = toInt(raw.get("in_qty"), 1);
            Map<String, Integer> combo = new LinkedHashMap<>();
            Object comboObj = raw.get("in_combo");
            if (comboObj instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String key = Objects.toString(entry.getKey(), "");
                    int value = toPositiveQuantity(entry.getValue());
                    combo.put(key, value);
                }
            }
            String note = raw.containsKey("note") ? Objects.toString(raw.get("note"), null) : null;
            int capPlayerPerDay = 0;
            int capServerPerDay = 0;
            Object capsObj = raw.get("caps");
            if (capsObj instanceof Map<?, ?> caps) {
                capPlayerPerDay = toInt(caps.get("per_player_per_day"), 0);
                capServerPerDay = toInt(caps.get("per_server_per_day"), 0);
            }
            return new OfferDefinition(outToken, outQty, inToken, inQty, combo, note, capPlayerPerDay, capServerPerDay);
        }

        private static int toInt(Object obj, int def) {
            if (obj instanceof Number number) {
                return number.intValue();
            }
            if (obj != null) {
                try {
                    return Integer.parseInt(obj.toString());
                } catch (NumberFormatException ignored) {
                }
            }
            return def;
        }

        private static int toPositiveQuantity(Object value) {
            try {
                int quantity = new java.math.BigDecimal(Objects.toString(value, "")).intValueExact();
                return Math.max(0, quantity);
            } catch (NumberFormatException | ArithmeticException invalid) {
                return 0;
            }
        }

        public String getOutToken() {
            return outToken;
        }

        public int getOutQuantity() {
            return Math.max(1, outQuantity);
        }

        public String getInToken() {
            return inToken;
        }

        public int getInQuantity() {
            return Math.max(1, inQuantity);
        }

        public Map<String, Integer> getCombo() {
            return combo;
        }

        public String getNote() {
            return note;
        }

        public int getCapPlayerPerDay() {
            /*
             * Une valeur négative est invalide. Elle devient zéro afin que la
             * limite par défaut de la catégorie soit réappliquée.
             */
            return Math.max(0, capPlayerPerDay);
        }

        public int getCapServerPerDay() {
            return Math.max(0, capServerPerDay);
        }

        public List<IngredientRequirement> buildRequirements(MaterialResolver resolver, @Nullable IngredientDescriptor categoryInput) {
            if (!combo.isEmpty()) {
                List<IngredientRequirement> requirements = new ArrayList<>();
                for (Map.Entry<String, Integer> entry : combo.entrySet()) {
                    IngredientDescriptor descriptor = IngredientDescriptor.fromToken(entry.getKey(), resolver);
                    if (descriptor != null && entry.getValue() > 0) {
                        requirements.add(new IngredientRequirement(descriptor, entry.getValue()));
                    }
                }
                return requirements;
            }
            IngredientDescriptor descriptor;
            if (inToken != null) {
                descriptor = IngredientDescriptor.fromToken(inToken, resolver);
            } else {
                descriptor = categoryInput;
            }
            if (descriptor == null) {
                return Collections.emptyList();
            }
            return List.of(new IngredientRequirement(descriptor, getInQuantity()));
        }
    }

    private static final class MaterialResolver {
        private final Map<String, Set<Material>> aliasCache = new HashMap<>();

        List<Material> resolveToList(String token) {
            if (token == null) {
                return Collections.emptyList();
            }
            token = token.trim();
            if (token.startsWith("TAG:")) {
                String name = token.substring(4).toUpperCase(Locale.ROOT);
                return new ArrayList<>(resolveTag(name));
            }
            if (token.startsWith("ALIAS:")) {
                String alias = token.substring(6).toUpperCase(Locale.ROOT);
                return new ArrayList<>(resolveAlias(alias));
            }
            Material material = matchMaterial(token);
            if (material != null) {
                return List.of(material);
            }
            return Collections.emptyList();
        }

        static Material matchMaterial(String name) {
            if (name == null || name.isEmpty()) {
                return null;
            }
            String upper = name.toUpperCase(Locale.ROOT);
            try {
                return Material.valueOf(upper);
            } catch (IllegalArgumentException ignored) {
            }
            try {
                return Material.matchMaterial(name);
            } catch (IllegalArgumentException ignored) {
            }
            return null;
        }

        private Set<Material> resolveTag(String name) {
            try {
                Field field = Tag.class.getField(name);
                @SuppressWarnings("unchecked") Tag<Material> tag = (Tag<Material>) field.get(null);
                return new LinkedHashSet<>(tag.getValues());
            } catch (NoSuchFieldException | IllegalAccessException ignored) {
            }
            return switch (name) {
                case "ALL_SIGNS" -> filter(material -> material.name().endsWith("_SIGN") && !material.name().contains("HANGING"));
                case "ALL_HANGING_SIGNS" -> filter(material -> material.name().endsWith("_HANGING_SIGN"));
                default -> Collections.emptySet();
            };
        }

        private Set<Material> resolveAlias(String alias) {
            return aliasCache.computeIfAbsent(alias, this::createAliasSet);
        }

        private Set<Material> createAliasSet(String alias) {
            return switch (alias) {
                case "ANY_STAINED_GLASS" -> filter(material -> material.name().endsWith("_STAINED_GLASS"));
                case "ANY_CONCRETE" -> filter(material -> material.name().endsWith("_CONCRETE") && !material.name().endsWith("CONCRETE_POWDER"));
                case "ANY_TERRACOTTA" -> filter(material -> material == Material.TERRACOTTA || material.name().endsWith("_TERRACOTTA"));
                case "ANY_GLAZED_TERRACOTTA" -> filter(material -> material.name().endsWith("_GLAZED_TERRACOTTA"));
                case "ANY_CUT_COPPER" -> filter(material -> material.name().contains("CUT_COPPER"));
                case "ANY_COPPER_BULB" -> filter(material -> material.name().endsWith("COPPER_BULB"));
                case "ANY_CARPET" -> filter(material -> material.name().endsWith("_CARPET"));
                case "ANY_WOOL" -> filter(material -> material.name().endsWith("_WOOL"));
                default -> Collections.emptySet();
            };
        }

        private Set<Material> filter(java.util.function.Predicate<Material> predicate) {
            EnumSet<Material> set = EnumSet.noneOf(Material.class);
            for (Material material : Material.values()) {
                if (predicate.test(material)) {
                    set.add(material);
                }
            }
            return set;
        }
    }
}
