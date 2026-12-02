package org.example;

import org.example.forestry2.SharedChunkTickets;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.Tag;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * /foret : micro-forêt automatisée (cadre, saplings, PNJ, golems, coupe haut->bas, capture drops, replant, torches).
 * Mise à jour 2025-10 : comportement "humain", 2x2 (dark oak / spruce / jungle), budget par tick, dépôt fiable.
 *
 * API publique conservée : loadSavedSessions(), saveAllSessions(), stopAllForests().
 */
public final class Foret implements CommandExecutor, Listener {

    private static final String USE_PERMISSION = "minegus.forester.use";
    private static final String ADMIN_PERMISSION = "minegus.forester.admin";
    private static final String BYPASS_PERMISSION = "minegus.forester.bypass";
    private static final int MIN_SIDE_LENGTH = 4;
    private static final int MAX_SIDE_LENGTH = 64;
    private static final int MAX_AREA_BLOCKS = 4096;
    private static final int MAX_ACTIVE_FORESTS = 128;
    private static final int MAX_PERSISTED_QUEUE_ENTRIES = MAX_AREA_BLOCKS;
    private static final int MAX_PERSISTED_PLANT_SITES = MAX_AREA_BLOCKS;
    private static final int MAX_PERSISTED_FORESTERS = MAX_ACTIVE_FORESTS * 2;

    /* ══════════════════════ CONSTANTES (faciles à ajuster) ══════════════════════ */
    private static final String FORET_SELECTOR_NAME = ChatColor.GOLD + "Sélecteur de forêt";
    private static final int    MAILLAGE_SAPLINGS   = 6;    // espacement de base
    private static final int    FOREST_HEIGHT       = 26;   // y max géré au dessus du plan
    private static final int    MAX_RACK_HEIGHT     = 6;    // étages de coffres auto
    private static final int    LOOP_PERIOD_TICKS   = 2;    // boucle toutes les 2 ticks (~10 ms)
    private static final int    LOG_BREAK_DELAY     = 6;    // ticks par tronc (délais "humain")
    private static final int    LEAF_BREAK_DELAY    = 2;    // ticks par feuille si "fast leaves"
    private static final int    MAX_BLOCKS_PER_TICK = 14;   // budget de blocs cassés par tick
    private static final int    LIGHT_MIN_LEVEL     = 9;    // si <9, pose une torche
    private static final boolean FAST_LEAVES        = false; // true = casse activement les feuilles, false = laisse la decay
    private static final List<Material> ONE_BY_ONE_SAPLINGS = List.of(
            Material.OAK_SAPLING, Material.BIRCH_SAPLING, Material.SPRUCE_SAPLING,
            Material.JUNGLE_SAPLING, Material.ACACIA_SAPLING, Material.CHERRY_SAPLING
    );
    // 2x2 : dark oak obligatoire, spruce et jungle en version "grande"
    private static final List<Material> TWO_BY_TWO_SAPLINGS = List.of(
            Material.DARK_OAK_SAPLING, Material.SPRUCE_SAPLING, Material.JUNGLE_SAPLING
    );
    private static final Material FRAME = Material.OAK_LOG;
    private static final Material LIGHT = Material.SEA_LANTERN;
    private static final Material JOB_TABLE = Material.FLETCHING_TABLE;
    /* ════════════════════════════════════════════════════════════════════════════ */

    private final JavaPlugin plugin;
    private final NamespacedKey selectorKey;

    /* sélection par joueur */
    private final Map<UUID, Selection> selections = new HashMap<>();

    /* sessions actives (persistées) */
    private final List<ForestSession> sessions = new ArrayList<>();

    /* persistance */
    private final SessionYamlStore forests;
    private final File forestersFile;
    private final YamlConfiguration forestersYaml;

    private final Map<UUID, ForesterRecord> forestersById = new HashMap<>();
    private final Map<String, ForesterRecord> forestersByHut = new HashMap<>();
    private final Map<String, ForestSession> sessionsByHut = new HashMap<>();
    private final Map<String, AtomicBoolean> spawnLocks = new ConcurrentHashMap<>();
    private final Map<UUID, ForestSession> sessionsByWorkerId = new HashMap<>();
    private final Map<String, IronGolem> guardsByHut = new HashMap<>();

    private BukkitTask missingWorkerTask;

    public Foret(JavaPlugin plugin) {
        this.plugin = plugin;
        this.selectorKey = new NamespacedKey(plugin, "forest-selector");
        Objects.requireNonNull(plugin.getCommand("foret")).setExecutor(this);
        Bukkit.getPluginManager().registerEvents(this, plugin);

        plugin.getDataFolder().mkdirs();
        File forestsFile = new File(plugin.getDataFolder(), "forests.yml");
        forests = new SessionYamlStore(forestsFile, "forests", plugin.getLogger());
        forestersFile = new File(plugin.getDataFolder(), "foresters.yml");
        forestersYaml = YamlFiles.loadForUpdate(forestersFile, plugin.getLogger(), "foresters.yml");
    }

    /* ══════════════════ COMMANDE /foret (identique à ton flux) ══════════════════ */
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String lbl, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage(ChatColor.RED + "Commande réservée aux joueurs.");
            return true;
        }
        if (!p.hasPermission(USE_PERMISSION)) {
            p.sendMessage(ChatColor.RED + "Tu n'as pas la permission d'utiliser le bûcheron.");
            return true;
        }

        String action = args.length == 0 ? "creer" : args[0].toLowerCase(Locale.ROOT);
        return switch (action) {
            case "creer", "create" -> beginSelection(p);
            case "statut", "status", "info" -> showStatus(p, args);
            case "liste", "list" -> listForests(p);
            case "reparer", "repair" -> repairForest(p, args);
            case "supprimer", "delete", "remove" -> deleteForest(p, args);
            case "aide", "help" -> showHelp(p);
            default -> {
                if (action.matches("\\d+[xX]\\d+")) {
                    yield beginSelection(p);
                }
                p.sendMessage(ChatColor.RED + "Sous-commande inconnue. Utilise /" + lbl + " aide.");
                yield true;
            }
        };
    }

    private boolean beginSelection(Player player) {
        int limit = Math.max(1, plugin.getConfig().getInt("forester-v2.max-areas-per-player", 2));
        long owned = sessions.stream()
                .filter(session -> player.getUniqueId().equals(session.ownerId))
                .count();
        if (!player.hasPermission(ADMIN_PERMISSION) && owned >= limit) {
            player.sendMessage(ChatColor.RED + "Tu as déjà atteint la limite de " + limit + " forêts.");
            return true;
        }
        giveSelector(player);
        selections.put(player.getUniqueId(), new Selection());
        player.sendMessage(ChatColor.GREEN + "Sélectionne deux blocs (même Y) avec le bâton.");
        return true;
    }

    private boolean showHelp(Player player) {
        player.sendMessage(ChatColor.GOLD + "Commandes du bûcheron :");
        player.sendMessage(ChatColor.YELLOW + "/bucheron creer" + ChatColor.GRAY + " - créer une forêt");
        player.sendMessage(ChatColor.YELLOW + "/bucheron liste" + ChatColor.GRAY + " - afficher tes forêts");
        player.sendMessage(ChatColor.YELLOW + "/bucheron statut [numéro]" + ChatColor.GRAY + " - afficher leur état");
        player.sendMessage(ChatColor.YELLOW + "/bucheron reparer [numéro]" + ChatColor.GRAY + " - réparer la structure");
        player.sendMessage(ChatColor.YELLOW + "/bucheron supprimer [numéro]"
                + ChatColor.GRAY + " - désactiver l'automatisation");
        return true;
    }

    private boolean listForests(Player player) {
        List<ForestSession> visible = visibleSessions(player);
        if (visible.isEmpty()) {
            player.sendMessage(ChatColor.YELLOW + "Aucune forêt accessible.");
            return true;
        }
        player.sendMessage(ChatColor.GOLD + "Forêts accessibles :");
        for (int index = 0; index < visible.size(); index++) {
            ForestSession session = visible.get(index);
            player.sendMessage(ChatColor.YELLOW + "#" + (index + 1) + ChatColor.GRAY + " - "
                    + session.w.getName() + " " + session.x0 + ", " + session.y0 + ", " + session.z0
                    + " (" + session.width + "x" + session.length + ")");
        }
        return true;
    }

    private boolean showStatus(Player player, String[] args) {
        ForestSession session = resolveSession(player, args);
        if (session == null) return true;
        player.sendMessage(ChatColor.GOLD + "Forêt #" + session.id.toString().substring(0, 8));
        player.sendMessage(ChatColor.GRAY + "Zone : " + session.width + "x" + session.length
                + " à " + session.x0 + ", " + session.y0 + ", " + session.z0);
        player.sendMessage(ChatColor.GRAY + "Plantations : " + session.plantSites.size()
                + " | Récolte en attente : " + session.bfs.size()
                + " | Poche : " + session.pocket.size());
        return true;
    }

    private boolean repairForest(Player player, String[] args) {
        ForestSession session = resolveSession(player, args);
        if (session == null) return true;
        if (!session.repair()) {
            player.sendMessage(ChatColor.RED + "La forêt contient des blocs à retirer avant réparation.");
            return true;
        }
        saveAllSessions();
        player.sendMessage(ChatColor.GREEN + "Forêt réparée.");
        return true;
    }

    private boolean deleteForest(Player player, String[] args) {
        ForestSession session = resolveSession(player, args);
        if (session == null) return true;
        session.stop(true);
        sessions.remove(session);
        sessionsByHut.remove(session.getHutId());
        discardForesterRecord(session.getHutId());
        saveAllSessions();
        player.sendMessage(ChatColor.GREEN
                + "Automatisation désactivée ; la structure reste en place.");
        return true;
    }

    private ForestSession resolveSession(Player player, String[] args) {
        List<ForestSession> visible = visibleSessions(player);
        if (visible.isEmpty()) {
            player.sendMessage(ChatColor.YELLOW + "Aucune forêt accessible.");
            return null;
        }
        if (args.length >= 2) {
            try {
                int index = Integer.parseInt(args[1]) - 1;
                if (index >= 0 && index < visible.size()) return visible.get(index);
            } catch (NumberFormatException ignored) {
                // Je poursuis avec la recherche par position.
            }
            player.sendMessage(ChatColor.RED + "Numéro de forêt invalide. Utilise /bucheron liste.");
            return null;
        }
        for (ForestSession session : visible) {
            if (session.inBounds(player.getLocation())) return session;
        }
        if (visible.size() == 1) return visible.get(0);
        player.sendMessage(ChatColor.RED + "Précise le numéro obtenu avec /bucheron liste.");
        return null;
    }

    private List<ForestSession> visibleSessions(Player player) {
        boolean admin = player.hasPermission(ADMIN_PERMISSION);
        return sessions.stream()
                .filter(session -> admin || player.getUniqueId().equals(session.ownerId))
                .toList();
    }

    private void giveSelector(Player player) {
        ItemStack stick = new ItemStack(Material.STICK);
        ItemMeta meta = stick.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(FORET_SELECTOR_NAME);
            meta.getPersistentDataContainer().set(
                    selectorKey,
                    PersistentDataType.BYTE,
                    (byte) 1
            );
            stick.setItemMeta(meta);
        }
        player.getInventory()
                .addItem(stick)
                .values()
                .forEach(leftover -> player.getWorld().dropItemNaturally(
                        player.getLocation(),
                        leftover
                ));
    }

    private boolean isForestSelector(ItemStack item) {
        if (item == null
                || item.getType() != Material.STICK
                || !item.hasItemMeta()) {
            return false;
        }
        Byte marker = item.getItemMeta()
                .getPersistentDataContainer()
                .get(selectorKey, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    /* ═════════════════════ EVENTS ═════════════════════ */

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent e) {
        if (e.getClickedBlock() == null) return;
        ItemStack item = e.getItem();
        if (!isForestSelector(item)) {
            return;
        }

        e.setCancelled(true);
        Player p = e.getPlayer();
        if (!p.hasPermission(USE_PERMISSION)) {
            selections.remove(p.getUniqueId());
            p.sendMessage(ChatColor.RED
                    + "Tu n'as plus la permission d'utiliser ce sélecteur.");
            return;
        }

        Selection sel = selections.get(p.getUniqueId());
        if (sel == null) {
            p.sendMessage(ChatColor.RED + "Refais /foret pour commencer une sélection.");
            return;
        }

        if (sel.corner1 == null) {
            sel.corner1 = e.getClickedBlock();
            p.sendMessage(ChatColor.AQUA + "Coin 1 : " + coord(sel.corner1));
        } else if (sel.corner2 == null) {
            sel.corner2 = e.getClickedBlock();
            p.sendMessage(ChatColor.AQUA + "Coin 2 : " + coord(sel.corner2));
            validateAndCreate(p, sel);
        } else {
            sel.corner1 = e.getClickedBlock();
            sel.corner2 = null;
            p.sendMessage(ChatColor.AQUA + "Coin 1 redéfini : " + coord(sel.corner1));
        }
    }

    @EventHandler(
            priority = EventPriority.HIGHEST,
            ignoreCancelled = true
    )
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        Player player = event.getPlayer();
        boolean bypass = player.hasPermission(BYPASS_PERMISSION);

        for (ForestSession session : new ArrayList<>(sessions)) {
            if (session.isProtectedStructure(block)) {
                if (!bypass) {
                    event.setCancelled(true);
                    player.sendMessage(ChatColor.RED
                            + "Cette structure forestière est protégée.");
                }
                return;
            }
            if (!session.isChest(block)) {
                continue;
            }
            if (!bypass && !session.canManage(player)) {
                event.setCancelled(true);
                player.sendMessage(ChatColor.RED
                        + "Cette forêt appartient à un autre joueur.");
                return;
            }

            return;
        }
    }

    /**
     * Retire un coffre de la session seulement après la décision finale des
     * plugins de protection de régions.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onManagedChestBreakCompleted(BlockBreakEvent event) {
        Block block = event.getBlock();
        for (ForestSession session : new ArrayList<>(sessions)) {
            if (!session.isChest(block)) {
                continue;
            }
            session.removeChest(block);
            if (!session.hasChests()) {
                session.stop();
                sessions.remove(session);
                sessionsByHut.remove(session.getHutId());
                discardForesterRecord(session.getHutId());
                saveSessions();
            }
            return;
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof Villager villager) {
                handlePotentialForester(villager);
            } else if (entity instanceof IronGolem golem) {
                handlePotentialGuard(golem);
            }
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onNaturalGolemSpawn(CreatureSpawnEvent event) {
        if (event.getEntityType() != EntityType.IRON_GOLEM) return;
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.VILLAGE_DEFENSE) return;
        if (isNearMinegusForester(event.getLocation(), 48)) {
            event.setCancelled(true);
        }
    }

    /* ═════════════════ VALIDATION / CREATION ═════════════════ */
    private void validateAndCreate(Player p, Selection sel) {
        if (!sel.corner1.getWorld().getUID().equals(sel.corner2.getWorld().getUID())) {
            p.sendMessage(ChatColor.RED + "Les deux blocs doivent être dans le même monde.");
            sel.corner2 = null;
            return;
        }
        if (sel.corner1.getY() != sel.corner2.getY()) {
            p.sendMessage(ChatColor.RED + "Les deux blocs doivent avoir la même hauteur (Y).");
            sel.corner2 = null;
            return;
        }
        World w = sel.corner1.getWorld();
        int y = sel.corner1.getY();
        int x1 = sel.corner1.getX(), x2 = sel.corner2.getX();
        int z1 = sel.corner1.getZ(), z2 = sel.corner2.getZ();
        int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
        int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
        int width = maxX - minX + 1;
        int length = maxZ - minZ + 1;
        if (!areDimensionsAllowed(width, length)) {
            p.sendMessage(ChatColor.RED
                    + "Une forêt doit mesurer entre " + MIN_SIDE_LENGTH
                    + " et " + MAX_SIDE_LENGTH
                    + " blocs par côté, sans dépasser "
                    + MAX_AREA_BLOCKS + " blocs.");
            sel.corner2 = null;
            return;
        }
        if (y < w.getMinHeight()
                || y + FOREST_HEIGHT >= w.getMaxHeight()) {
            p.sendMessage(ChatColor.RED
                    + "La hauteur choisie ne laisse pas assez d'espace "
                    + "pour les arbres.");
            sel.corner2 = null;
            return;
        }

        int playerLimit = Math.max(
                1,
                plugin.getConfig().getInt(
                        "forester-v2.max-areas-per-player",
                        2
                )
        );
        long owned = sessions.stream()
                .filter(session ->
                        p.getUniqueId().equals(session.ownerId))
                .count();
        if (!p.hasPermission(ADMIN_PERMISSION)
                && owned >= playerLimit) {
            p.sendMessage(ChatColor.RED
                    + "Tu as déjà atteint la limite de "
                    + playerLimit + " forêts.");
            selections.remove(p.getUniqueId());
            return;
        }
        if (sessions.size() >= MAX_ACTIVE_FORESTS) {
            p.sendMessage(ChatColor.RED
                    + "La limite globale de forêts actives est atteinte.");
            selections.remove(p.getUniqueId());
            return;
        }
        boolean overlaps = sessions.stream().anyMatch(session ->
                session.w.getUID().equals(w.getUID())
                        && minX < session.x0 + session.width
                        && maxX >= session.x0
                        && minZ < session.z0 + session.length
                        && maxZ >= session.z0);
        if (overlaps) {
            p.sendMessage(ChatColor.RED + "Cette zone chevauche une forêt existante.");
            sel.corner2 = null;
            return;
        }

        ForestSession fs = new ForestSession(
                w, new Location(w, minX, y, minZ),
                width, length, p.getUniqueId()
        );
        Map<Block, Material> construction = fs.planBase(false);
        if (construction == null) {
            p.sendMessage(ChatColor.RED + "Le sol, le cadre ou les coffres empiètent sur des blocs occupés.");
            sel.corner2 = null;
            return;
        }
        try {
            registerSession(fs, true, construction);
            saveSessions();
        } catch (RuntimeException | LinkageError failure) {
            plugin.getLogger().log(
                    java.util.logging.Level.SEVERE,
                    "[Foret] Impossible de créer la forêt de "
                            + p.getName() + ".",
                    failure
            );
            p.sendMessage(ChatColor.RED
                    + "La forêt n'a pas pu être créée. Consulte les logs.");
            return;
        }

        p.sendMessage(ChatColor.GREEN
                + "Forêt créée ! (" + fs.width + "×" + fs.length + ")");
        selections.remove(p.getUniqueId());
    }

    static boolean areDimensionsAllowed(int width, int length) {
        if (width < MIN_SIDE_LENGTH || length < MIN_SIDE_LENGTH) {
            return false;
        }
        return width <= MAX_SIDE_LENGTH
                && length <= MAX_SIDE_LENGTH
                && (long) width * length <= MAX_AREA_BLOCKS;
    }

    /* ══════════════════ PERSISTENCE (interne) ══════════════════ */
    private void saveSessions() {
        forests.save(sessions.stream().map(ForestSession::serialize));
    }

    private void saveForesters() {
        if (forestersYaml == null) {
            return;
        }
        if (forestersYaml.isSet("foresters") && !forestersYaml.isConfigurationSection("foresters")) {
            plugin.getLogger().warning("[Foret] foresters.yml est conservé : section foresters invalide.");
            return;
        }
        for (ForesterRecord record : forestersById.values()) {
            forestersYaml.createSection(
                    "foresters." + record.workerId(),
                    record.serialize()
            );
        }
        YamlFiles.saveAtomically(
                forestersYaml,
                forestersFile,
                plugin.getLogger(),
                "foresters.yml"
        );
    }

    private void loadSessions(UUID loadedWorld) {
        ConfigurationSection root = forests.pendingEntries();
        if (root == null) {
            return;
        }

        int restored = 0;
        for (String key : root.getKeys(false)) {
            if (sessions.size() >= MAX_ACTIVE_FORESTS) {
                plugin.getLogger().warning(
                        "[Foret] Limite de " + MAX_ACTIVE_FORESTS
                                + " forêts atteinte pendant le chargement."
                );
                break;
            }

            ConfigurationSection section =
                    root.getConfigurationSection(key);
            if (section == null) {
                continue;
            }

            try {
                UUID worldId = parseUuid(section.getString("world"));
                if (loadedWorld != null && !loadedWorld.equals(worldId)) {
                    continue;
                }
                World world = worldId == null
                        ? null
                        : Bukkit.getWorld(worldId);
                if (world == null) {
                    plugin.getLogger().warning(
                            "[Foret] Monde invalide ou introuvable pour "
                                    + "forests." + key + "."
                    );
                    continue;
                }

                int x = section.getInt("x");
                int y = section.getInt("y");
                int z = section.getInt("z");
                int width = section.getInt("width");
                int length = section.getInt("length");
                if (!areDimensionsAllowed(width, length)
                        || y < world.getMinHeight()
                        || y + FOREST_HEIGHT >= world.getMaxHeight()) {
                    plugin.getLogger().warning(
                            "[Foret] Dimensions invalides ignorées pour "
                                    + "forests." + key + "."
                    );
                    continue;
                }
                boolean overlaps = sessions.stream().anyMatch(session ->
                        session.w.getUID().equals(world.getUID())
                                && x < session.x0 + session.width
                                && x + width > session.x0
                                && z < session.z0 + session.length
                                && z + length > session.z0);
                if (overlaps) {
                    plugin.getLogger().warning(
                            "[Foret] Forêt chevauchante ignorée: forests."
                                    + key + "."
                    );
                    continue;
                }

                UUID sessionId = parseUuid(section.getString("id"));
                if (sessionId == null) {
                    String legacyKey = world.getUID()
                            + ":" + x + ":" + y + ":" + z;
                    sessionId = UUID.nameUUIDFromBytes(
                            legacyKey.getBytes(StandardCharsets.UTF_8)
                    );
                }
                UUID ownerId = parseUuid(section.getString("owner"));
                ForestSession session = new ForestSession(
                        sessionId,
                        world,
                        new Location(world, x, y, z),
                        width,
                        length,
                        ownerId
                );

                int examinedQueueEntries = 0;
                for (String serialized :
                        section.getStringList("harvestQueue")) {
                    if (examinedQueueEntries++
                            >= MAX_PERSISTED_QUEUE_ENTRIES) {
                        plugin.getLogger().warning(
                                "[Foret] File de récolte tronquée dans forests."
                                        + key + "."
                        );
                        break;
                    }
                    Block block = parseStoredBlock(
                            world,
                            serialized,
                            ","
                    );
                    if (block != null
                            && session.inBounds(block.getLocation())) {
                        session.bfs.add(block);
                    }
                }

                List<Integer> replant =
                        section.getIntegerList("replantLocation");
                if (replant.size() == 3) {
                    Block block = world.getBlockAt(
                            replant.get(0),
                            replant.get(1),
                            replant.get(2)
                    );
                    if (session.inBounds(block.getLocation())) {
                        session.replant = block;
                    }
                }

                int examinedPlantSites = 0;
                for (String serialized : section.getStringList("sites")) {
                    if (examinedPlantSites++ >= MAX_PERSISTED_PLANT_SITES) {
                        plugin.getLogger().warning(
                                "[Foret] Liste de plantations tronquée dans "
                                        + "forests." + key + "."
                        );
                        break;
                    }
                    String[] parts = serialized.split(";", -1);
                    if (parts.length != 5) {
                        continue;
                    }
                    try {
                        Location location = new Location(
                                world,
                                Integer.parseInt(parts[0]),
                                Integer.parseInt(parts[1]),
                                Integer.parseInt(parts[2])
                        );
                        Material material =
                                Material.matchMaterial(parts[4]);
                        if (material != null
                                && session.inBounds(location)) {
                            session.plantSites.add(new PlantSite(
                                    location,
                                    Boolean.parseBoolean(parts[3]),
                                    material
                            ));
                        }
                    } catch (NumberFormatException ignored) {
                        plugin.getLogger().warning(
                                "[Foret] Site invalide ignoré dans forests."
                                        + key + "."
                        );
                    }
                }

                Map<Block, Material> construction = session.planBase(true);
                if (construction == null) {
                    plugin.getLogger().warning("[Foret] Forêt en attente : emprise occupée dans forests." + key);
                    continue;
                }
                registerSession(session, false, construction);
                forests.restored(key);
                restored++;
            } catch (RuntimeException | LinkageError failure) {
                plugin.getLogger().log(
                        java.util.logging.Level.WARNING,
                        "[Foret] Entrée forests." + key + " ignorée.",
                        failure
                );
            }
        }
        plugin.getLogger().info(
                "[Foret] " + restored + " forêt(s) restaurée(s)."
        );
    }

    private Block parseStoredBlock(
            World world,
            String serialized,
            String delimiter) {
        String[] parts = serialized.split(
                java.util.regex.Pattern.quote(delimiter),
                -1
        );
        if (parts.length != 3) {
            return null;
        }
        try {
            return world.getBlockAt(
                    Integer.parseInt(parts[0]),
                    Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])
            );
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void loadForesters() {
        forestersById.clear();
        forestersByHut.clear();
        if (forestersYaml == null) {
            return;
        }
        ConfigurationSection root = forestersYaml.getConfigurationSection("foresters");
        if (root == null) return;

        int examined = 0;
        for (String key : root.getKeys(false)) {
            if (examined++ >= MAX_PERSISTED_FORESTERS) {
                plugin.getLogger().warning(
                        "[Foret] foresters.yml contient trop d'entrées ; "
                                + "le surplus est ignoré."
                );
                break;
            }
            try {
                UUID workerId = UUID.fromString(key);
                ConfigurationSection sec = root.getConfigurationSection(key);
                if (sec == null) continue;
                ForesterRecord record = ForesterRecord.deserialize(workerId, sec);
                if (record == null) continue;
                registerForester(record);
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning(
                        "[Foret] UUID invalide dans foresters.yml: " + key
                );
            }
        }
    }

    private void registerForester(ForesterRecord record) {
        forestersById.put(record.workerId(), record);
        forestersByHut.put(record.hutId(), record);
    }

    private void registerSession(
            ForestSession session,
            boolean spawnFresh,
            Map<Block, Material> construction) {
        boolean hadRecord = forestersByHut.containsKey(session.getHutId());
        sessions.add(session);
        sessionsByHut.put(session.getHutId(), session);
        try {
            ensureForesterRecord(session);
            session.start(spawnFresh, construction);
            ensureMissingWorkerTask();
        } catch (RuntimeException | LinkageError failure) {
            /*
             * Une erreur de construction ne doit laisser ni ticket de chunk,
             * ni tâche, ni enregistrement fantôme dans les index persistants.
             */
            try {
                session.stop(!hadRecord);
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            sessions.remove(session);
            sessionsByHut.remove(session.getHutId(), session);
            sessionsByWorkerId.values().removeIf(
                    indexed -> indexed == session
            );
            if (!hadRecord) {
                discardForesterRecord(session.getHutId());
            }
            throw failure;
        }
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private void ensureMissingWorkerTask() {
        if (missingWorkerTask != null && !missingWorkerTask.isCancelled()) {
            return;
        }
        missingWorkerTask = Bukkit.getScheduler().runTaskTimer(plugin, this::checkMissingWorkers, 20L * 60, 20L * 60);
    }

    private void cancelMissingWorkerTask() {
        if (missingWorkerTask != null) {
            missingWorkerTask.cancel();
            missingWorkerTask = null;
        }
    }

    private void checkMissingWorkers() {
        for (ForesterRecord record : forestersById.values()) {
            ForestSession session = sessionsByHut.get(record.hutId());
            if (session == null) {
                continue;
            }
            if (session.ensureForesterBinding(false)) {
                session.ensureGuardIntegrity();
                continue;
            }
            requestSpawnForester(session);
        }
    }

    private void requestSpawnForester(ForestSession session) {
        AtomicBoolean lock = spawnLocks.computeIfAbsent(session.getHutId(), id -> new AtomicBoolean());
        if (!lock.compareAndSet(false, true)) {
            return;
        }
        try {
            if (session.ensureForesterBinding(true)) {
                session.ensureGuardIntegrity();
            }
        } finally {
            lock.set(false);
        }
    }


    private void handlePotentialForester(Villager villager) {
        PersistentDataContainer pdc = villager.getPersistentDataContainer();
        String type = pdc.get(Keys.workerType(), PersistentDataType.STRING);
        if (!"FORESTER".equals(type)) {
            return;
        }
        String hutId = pdc.get(Keys.hutId(), PersistentDataType.STRING);
        if (hutId == null) {
            return;
        }
        ForestSession session = sessionsByHut.get(hutId);
        if (session == null) {
            return;
        }
        ForesterRecord record = forestersByHut.get(hutId);
        UUID workerId = null;
        String workerRaw = pdc.get(Keys.workerId(), PersistentDataType.STRING);
        if (workerRaw != null) {
            try {
                workerId = UUID.fromString(workerRaw);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (record == null) {
            if (workerId == null) {
                workerId = UUID.randomUUID();
            }
            record = ForesterRecord.fromExisting(
                    workerId,
                    session.getHutId(),
                    session.w.getUID(),
                    session.getHomeLocation(),
                    villager.getUniqueId()
            );
            registerForester(record);
        } else {
            if (workerId == null || !workerId.equals(record.workerId())) {
                workerId = record.workerId();
            }
            record.updateHome(session.getHomeLocation());
        }
        session.attachRecord(record);
        sessionsByWorkerId.put(record.workerId(), session);
        pdc.set(Keys.workerType(), PersistentDataType.STRING, "FORESTER");
        pdc.set(Keys.workerId(), PersistentDataType.STRING, record.workerId().toString());
        pdc.set(Keys.hutId(), PersistentDataType.STRING, hutId);
        villager.addScoreboardTag("minegus.worker");
        villager.addScoreboardTag("minegus.worker.forester");
        session.bindForester(villager);
        session.ensureGuardIntegrity();
    }

    private void handlePotentialGuard(IronGolem golem) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String hutId = pdc.get(Keys.guardFor(), PersistentDataType.STRING);
        if (hutId == null) {
            return;
        }
        ForestSession session = sessionsByHut.get(hutId);
        if (session == null) {
            return;
        }
        session.bindGuard(golem);
    }

    private void scanLoadedEntities() {
        for (World world : Bukkit.getWorlds()) {
            scanLoadedEntities(world);
        }
    }

    private void scanLoadedEntities(World world) {
        for (Villager villager : world.getEntitiesByClass(Villager.class)) {
            handlePotentialForester(villager);
        }
        for (IronGolem golem : world.getEntitiesByClass(IronGolem.class)) {
            handlePotentialGuard(golem);
        }
    }

    private boolean isNearMinegusForester(Location location, double radius) {
        double radiusSq = radius * radius;
        for (ForestSession session : sessions) {
            Location home = session.getHomeLocation();
            if (home.getWorld() == null || !home.getWorld().equals(location.getWorld())) {
                continue;
            }
            if (home.distanceSquared(location) <= radiusSq) {
                return true;
            }
        }
        return false;
    }


    private void discardForesterRecord(String hutId) {
        ForesterRecord record = forestersByHut.remove(hutId);
        if (record != null) {
            forestersById.remove(record.workerId());
            sessionsByWorkerId.remove(record.workerId());
            if (forestersYaml != null) {
                forestersYaml.set("foresters." + record.workerId(), null);
            }
            saveForesters();
        }
    }

    private ForesterRecord ensureForesterRecord(ForestSession session) {
        String hutId = session.getHutId();
        ForesterRecord existing = forestersByHut.get(hutId);
        if (existing != null) {
            if (existing.updateHome(session.getHomeLocation())) {
                saveForesters();
            }
            session.attachRecord(existing);
            sessionsByWorkerId.put(existing.workerId(), session);
            return existing;
        }
        ForesterRecord record = ForesterRecord.create(session.getHutId(),
                session.w.getUID(),
                session.getHomeLocation());
        registerForester(record);
        session.attachRecord(record);
        sessionsByWorkerId.put(record.workerId(), session);
        saveForesters();
        return record;
    }

    /* ══════════════════ API PUBLIQUE (rétro‑compat) ══════════════════ */
    public void loadSavedSessions() {
        loadForesters();
        loadSessions(null);
        scanLoadedEntities();
    }

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        World world = event.getWorld();
        loadSessions(world.getUID());
        scanLoadedEntities(world);
    }

    public void saveAllSessions() {
        saveSessions();
        saveForesters();
    }
    public void stopAllForests() {
        sessions.forEach(fs -> fs.stop(true));
        sessions.clear();
        sessionsByHut.clear();
        sessionsByWorkerId.clear();
        guardsByHut.clear();
        spawnLocks.clear();
        cancelMissingWorkerTask();
    }

    public void pauseAllForests() {
        sessions.forEach(fs -> fs.stop(false));
        sessions.clear();
        sessionsByHut.clear();
        sessionsByWorkerId.clear();
        guardsByHut.clear();
        spawnLocks.clear();
        cancelMissingWorkerTask();
    }

    private static String hutIdFor(World world, int x, int y, int z) {
        return world.getUID() + ":" + x + ":" + y + ":" + z;
    }

    /* ══════════════════ PERSISTENCE DES FORESTIERS ══════════════════ */
    private static final class ForesterRecord {
        private final UUID workerId;
        private final String hutId;
        private final UUID worldId;
        private int homeX;
        private int homeY;
        private int homeZ;
        private UUID entityUuid;

        private ForesterRecord(UUID workerId, String hutId, UUID worldId,
                               int homeX, int homeY, int homeZ, UUID entityUuid) {
            this.workerId = workerId;
            this.hutId = hutId;
            this.worldId = worldId;
            this.homeX = homeX;
            this.homeY = homeY;
            this.homeZ = homeZ;
            this.entityUuid = entityUuid;
        }

        static ForesterRecord create(String hutId, UUID worldId, Location home) {
            UUID workerId = UUID.randomUUID();
            return new ForesterRecord(workerId, hutId, worldId,
                    home.getBlockX(), home.getBlockY(), home.getBlockZ(), null);
        }

        static ForesterRecord fromExisting(UUID workerId, String hutId, UUID worldId, Location home, UUID entityUuid) {
            return new ForesterRecord(workerId, hutId, worldId,
                    home.getBlockX(), home.getBlockY(), home.getBlockZ(), entityUuid);
        }

        static ForesterRecord deserialize(UUID workerId, ConfigurationSection sec) {
            String hutId = sec.getString("hutId");
            String worldStr = sec.getString("world");
            List<Integer> homeList = sec.getIntegerList("home");
            if (hutId == null || worldStr == null || homeList.size() != 3) {
                return null;
            }
            UUID worldId;
            try {
                worldId = UUID.fromString(worldStr);
            } catch (IllegalArgumentException ex) {
                return null;
            }
            UUID entityUuid = null;
            String entityStr = sec.getString("entityUuid");
            if (entityStr != null && !entityStr.isEmpty()) {
                try {
                    entityUuid = UUID.fromString(entityStr);
                } catch (IllegalArgumentException ignored) { }
            }
            return new ForesterRecord(workerId, hutId, worldId,
                    homeList.get(0), homeList.get(1), homeList.get(2), entityUuid);
        }

        Map<String, Object> serialize() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("hutId", hutId);
            map.put("world", worldId.toString());
            map.put("home", List.of(homeX, homeY, homeZ));
            if (entityUuid != null) {
                map.put("entityUuid", entityUuid.toString());
            }
            return map;
        }

        UUID workerId() { return workerId; }
        String hutId() { return hutId; }
        UUID worldId() { return worldId; }

        UUID entityUuid() { return entityUuid; }
        void setEntityUuid(UUID entityUuid) { this.entityUuid = entityUuid; }
        void clearEntityUuid() { this.entityUuid = null; }

        boolean updateHome(Location location) {
            if (location == null) return false;
            int x = location.getBlockX();
            int y = location.getBlockY();
            int z = location.getBlockZ();
            if (x == homeX && y == homeY && z == homeZ) return false;
            this.homeX = x;
            this.homeY = y;
            this.homeZ = z;
            return true;
        }

        Location spawnLocation() {
            World world = Bukkit.getWorld(worldId);
            return new Location(world, homeX + 0.5, homeY + 1, homeZ + 0.5);
        }
    }

    /* ══════════════════ CLASSE SESSION ══════════════════ */
    private final class ForestSession {
        final UUID id;
        UUID ownerId;
        final World w;
        final int x0, y0, z0, width, length;
        final String hutId;

        // structures & logique
        final List<Block> chests = new ArrayList<>();
        final List<PlantSite> plantSites = new ArrayList<>(); // spots 1x1 et 2x2
        final Queue<Block> bfs = new LinkedList<>();
        final List<ItemStack> pocket = new ArrayList<>();
        Block replant = null;

        // entités
        Villager forester;
        IronGolem guard;
        BukkitRunnable loop;
        Chunk loadedChunk;
        Location jobSite;
        ForesterRecord record;

        // travail courant
        TreeJob current;
        int stepDelay = 0; // temporisation "humaine"
        int perTickBudget = 0; // budget restant dans le tick
        int missingForesterCooldown = 0;

        ForestSession(World w, Location origin, int width, int length, UUID ownerId) {
            this(UUID.randomUUID(), w, origin, width, length, ownerId);
        }

        ForestSession(UUID id, World w, Location origin, int width, int length, UUID ownerId) {
            this.id = Objects.requireNonNull(id);
            this.ownerId = ownerId;
            this.w = w;
            this.x0 = origin.getBlockX();
            this.y0 = origin.getBlockY();
            this.z0 = origin.getBlockZ();
            this.width = width;
            this.length = length;
            this.hutId = hutIdFor(w, this.x0, this.y0, this.z0);
        }

        String getHutId() { return hutId; }

        Location getHomeLocation() {
            if (jobSite != null) {
                return new Location(w, jobSite.getBlockX(), jobSite.getBlockY(), jobSite.getBlockZ());
            }
            int hx = x0 + width / 2;
            int hz = z0 + length / 2;
            return new Location(w, hx, y0, hz);
        }

        void attachRecord(ForesterRecord record) {
            this.record = record;
        }

        /* ---------- cycle de vie ---------- */
        void start(boolean spawnFresh, Map<Block, Material> construction) {
            loadedChunk = w.getChunkAt(new Location(w, x0 + width / 2.0, y0, z0 + length / 2.0));
            // Je partage ce ticket avec les autres moteurs qui utilisent le même chunk.
            SharedChunkTickets.acquire(plugin, loadedChunk);
            buildBase(construction);
            if (plantSites.isEmpty()) {
                scanExistingTreesAsSites();
            }
            if (plantSites.isEmpty()) {
                placeSaplings(); // génère nos PlantSite 1x1 et 2x2
            }
            ensureForesterBinding(spawnFresh);
            ensureGuardIntegrity();
            startLoop();
        }
        private boolean hasActiveForester() {
            return forester != null && forester.isValid() && !forester.isDead();
        }

        private void bindForester(Villager villager) {
            forester = villager;
            applyForesterMetadata(villager);
            if (record != null) {
                record.setEntityUuid(villager.getUniqueId());
                saveForesters();
            }
        }

        private void clearForesterReference(boolean keepEntityUuid) {
            forester = null;
            if (!keepEntityUuid && record != null) {
                record.clearEntityUuid();
                saveForesters();
            }
        }

        private boolean tryBindExistingForester() {
            if (record == null) return false;
            if (hasActiveForester()) {
                applyForesterMetadata(forester);
                return true;
            }
            if (record.entityUuid() != null) {
                Entity entity = Bukkit.getEntity(record.entityUuid());
                if (entity instanceof Villager v && v.isValid() && !v.isDead()) {
                    handlePotentialForester(v);
                    return hasActiveForester();
                }
            }
            Villager candidate = findForesterCandidate(32.0);
            if (candidate != null) {
                handlePotentialForester(candidate);
                return hasActiveForester();
            }
            return false;
        }

        private Villager findForesterCandidate(double radius) {
            if (jobSite == null) return null;
            for (Entity ent : w.getNearbyEntities(jobSite, radius, 6, radius)) {
                if (ent instanceof Villager villager && matchesForesterMetadata(villager)) {
                    return villager;
                }
            }
            return null;
        }

        private boolean matchesForesterMetadata(Villager villager) {
            PersistentDataContainer pdc = villager.getPersistentDataContainer();
            String type = pdc.get(Keys.workerType(), PersistentDataType.STRING);
            if (!"FORESTER".equals(type)) return false;
            String hut = pdc.get(Keys.hutId(), PersistentDataType.STRING);
            if (hut == null || !hut.equals(hutId)) return false;
            if (record != null) {
                String worker = pdc.get(Keys.workerId(), PersistentDataType.STRING);
                if (worker != null) {
                    try {
                        UUID workerUuid = UUID.fromString(worker);
                        if (!workerUuid.equals(record.workerId())) {
                            return false;
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
            return true;
        }

        private void spawnFreshForester() {
            if (record == null) return;
            if (hasActiveForester()) {
                applyForesterMetadata(forester);
                return;
            }
            if (tryBindExistingForester()) return;
            Location spawn = record.spawnLocation();
            World world = spawn.getWorld();
            if (world == null) return;
            Villager villager = world.spawn(spawn, Villager.class, v -> {
                applyForesterMetadata(v);
                v.setRemoveWhenFarAway(false);
            });
            bindForester(villager);
        }

        boolean ensureForesterBinding(boolean allowSpawn) {
            if (hasActiveForester()) return true;
            if (tryBindExistingForester()) return true;
            if (allowSpawn) {
                spawnFreshForester();
                return hasActiveForester();
            }
            return false;
        }

        private void applyForesterMetadata(Villager villager) {
            villager.setCustomName("Forestier");
            villager.setCustomNameVisible(true);
            villager.setProfession(Villager.Profession.FLETCHER);
            villager.setVillagerLevel(5);
            villager.setInvulnerable(true);
            villager.setRemoveWhenFarAway(false);
            villager.setRecipes(List.of(createTrade()));
            villager.setAI(false);
            villager.setCollidable(false);
            villager.setGravity(false);
            PersistentDataContainer pdc = villager.getPersistentDataContainer();
            pdc.set(Keys.workerType(), PersistentDataType.STRING, "FORESTER");
            if (record != null) {
                pdc.set(Keys.workerId(), PersistentDataType.STRING, record.workerId().toString());
            }
            pdc.set(Keys.hutId(), PersistentDataType.STRING, hutId);
            villager.addScoreboardTag("minegus.worker");
            villager.addScoreboardTag("minegus.worker.forester");
        }

        private void ensureGuardIntegrity() {
            maintainGuardReference();
            if (!hasActiveForester()) return;
            if (guard == null) {
                spawnGuard();
            } else {
                applyGuardMetadata(guard);
            }
        }

        private void maintainGuardReference() {
            if (guard != null && (!guard.isValid() || guard.isDead())) {
                releaseGuard();
            }
        }

        private void releaseGuard() {
            if (guard != null) {
                guardsByHut.remove(hutId, guard);
            } else {
                guardsByHut.remove(hutId);
            }
            guard = null;
        }

        private void spawnGuard() {
            if (jobSite == null) return;
            Location spawn = jobSite.clone().add(2.0, 0, 0);
            IronGolem golem = w.spawn(spawn, IronGolem.class, g -> {
                g.setPlayerCreated(true);
                g.setCustomName("Golem Forestier");
                g.setCustomNameVisible(true);
                g.setRemoveWhenFarAway(false);
            });
            bindGuard(golem);
        }

        private void bindGuard(IronGolem golem) {
            if (guard != null && guard.isValid() && !guard.isDead()) {
                if (guard.getUniqueId().equals(golem.getUniqueId())) {
                    applyGuardMetadata(golem);
                    guardsByHut.put(hutId, golem);
                    return;
                }
                golem.remove();
                return;
            }
            guard = golem;
            applyGuardMetadata(golem);
            guardsByHut.put(hutId, golem);
        }

        private void applyGuardMetadata(IronGolem golem) {
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            pdc.set(Keys.guardFor(), PersistentDataType.STRING, hutId);
            golem.setPlayerCreated(true);
            golem.setCustomName("Golem Forestier");
            golem.setCustomNameVisible(true);
            golem.setRemoveWhenFarAway(false);
            golem.addScoreboardTag("minegus.guard");
        }


        void stop() {
            stop(true);
        }

        void stop(boolean removeEntities) {
            if (loop != null) {
                loop.cancel();
                loop = null;
            }
            boolean keepUuid = !removeEntities;
            if (removeEntities && hasActiveForester()) {
                forester.remove();
                keepUuid = false;
            }
            if (removeEntities && guard != null && guard.isValid() && !guard.isDead()) {
                guard.remove();
            }
            clearForesterReference(keepUuid);
            releaseGuard();
            if (loadedChunk != null) {
                SharedChunkTickets.release(plugin, loadedChunk);
                loadedChunk = null;
            }
            missingForesterCooldown = 0;
        }

        boolean repair() {
            Map<Block, Material> construction = planBase(false);
            if (construction == null) {
                return false;
            }
            buildBase(construction);
            if (plantSites.isEmpty()) {
                scanExistingTreesAsSites();
            }
            if (plantSites.isEmpty()) {
                placeSaplings();
            }
            ensureForesterBinding(false);
            ensureGuardIntegrity();
            return true;
        }

        /* ---------- structures ---------- */
        private Map<Block, Material> planBase(boolean restoring) {
            Map<Block, Material> construction = new LinkedHashMap<>();
            for (int dx = -1; dx <= width; dx++) {
                construction.put(w.getBlockAt(x0 + dx, y0, z0 - 1), FRAME);
                construction.put(w.getBlockAt(x0 + dx, y0, z0 + length), FRAME);
            }
            for (int dz = -1; dz <= length; dz++) {
                construction.put(w.getBlockAt(x0 - 1, y0, z0 + dz), FRAME);
                construction.put(w.getBlockAt(x0 + width, y0, z0 + dz), FRAME);
            }
            for (int dx = 0; dx < width; dx++)
                for (int dz = 0; dz < length; dz++)
                    construction.put(w.getBlockAt(x0 + dx, y0, z0 + dz), Material.GRASS_BLOCK);

            construction.put(w.getBlockAt(x0 + width / 2, y0, z0 + length / 2), JOB_TABLE);
            if (chests.isEmpty()) {
                planDoubleChest(construction, x0 + width + 1, z0 - 2);
                planDoubleChest(construction, x0 - 2, z0 + length + 1);
            }
            for (Map.Entry<Block, Material> change : construction.entrySet()) {
                Block block = change.getKey();
                if (!canBuildBaseOn(block.getType(), change.getValue(), restoring)
                        || sessions.stream().anyMatch(other -> other != this
                                && (other.isChest(block) || other.isProtectedStructure(block)))) {
                    return null;
                }
            }
            return construction;
        }

        private void planDoubleChest(Map<Block, Material> construction, int x, int z) {
            construction.put(w.getBlockAt(x, y0, z), Material.CHEST);
            construction.put(w.getBlockAt(x + 1, y0, z), Material.CHEST);
        }

        private void buildBase(Map<Block, Material> construction) {
            jobSite = getHomeLocation();
            for (Map.Entry<Block, Material> change : construction.entrySet()) {
                Block block = change.getKey();
                Material material = change.getValue();
                if (block.getType() != material) {
                    block.setType(material, false);
                }
                if (material == Material.CHEST) {
                    chests.add(block);
                }
            }
        }

        private void scanExistingTreesAsSites() {
            for (int dx = 0; dx < width; dx++) {
                for (int dz = 0; dz < length; dz++) {
                    int x = x0 + dx;
                    int z = z0 + dz;
                    Block soil = w.getBlockAt(x, y0, z);
                    Block above = soil.getRelative(BlockFace.UP);
                    if (!isValidSoil(soil.getType())) continue;
                    if (!Tag.LOGS.isTagged(above.getType())) continue;
                    Location base = new Location(w, x, y0, z);
                    Material sapling = guessSaplingForGround(soil.getType(), above.getType());
                    plantSites.add(new PlantSite(base, false, sapling));
                }
            }
        }

        private void placeSaplings() {
            // on remplit par maillage ; si possible, de temps en temps on place un 2x2 pour dark oak/spruce/jungle
            boolean[][] taken = new boolean[width][length];
            Random R = new Random();

            for (int dx = 0; dx < width; dx += MAILLAGE_SAPLINGS) {
                for (int dz = 0; dz < length; dz += MAILLAGE_SAPLINGS) {
                    int ox = Math.max(0, Math.min(width - 1, dx + R.nextInt(3) - 1));
                    int oz = Math.max(0, Math.min(length - 1, dz + R.nextInt(3) - 1));

                    // tente 2x2 1/4 du temps si place suffisante
                    boolean try2x2 = R.nextInt(4) == 0
                            && ox + 1 < width && oz + 1 < length
                            && !taken[ox][oz] && !taken[ox + 1][oz] && !taken[ox][oz + 1] && !taken[ox + 1][oz + 1];

                    if (try2x2) {
                        Material s = TWO_BY_TWO_SAPLINGS.get(R.nextInt(TWO_BY_TWO_SAPLINGS.size()));
                        Location base = new Location(w, x0 + ox, y0, z0 + oz);
                        PlantSite site = new PlantSite(base, true, s);
                        if (plantSaplings(site.soils(), s)) {
                            plantSites.add(site);
                            markTaken(taken, ox, oz, true);
                        }
                    }
                    if (!taken[ox][oz]) {
                        Material s = ONE_BY_ONE_SAPLINGS.get(R.nextInt(ONE_BY_ONE_SAPLINGS.size()));
                        Location base = new Location(w, x0 + ox, y0, z0 + oz);
                        PlantSite site = new PlantSite(base, false, s);
                        if (plantSaplings(site.soils(), s)) {
                            plantSites.add(site);
                            taken[ox][oz] = true;
                        }
                    }

                    // petite lanterne près de la maille
                    if (MAILLAGE_SAPLINGS >= 5 && ox + 2 < width && oz + 2 < length) {
                        Block lantern = w.getBlockAt(x0 + ox + 2, y0 + 1, z0 + oz + 2);
                        if (lantern.getType().isAir()) {
                            lantern.setType(LIGHT, false);
                        }
                    }
                }
            }
        }

        private void markTaken(boolean[][] taken, int ox, int oz, boolean is2x2) {
            taken[ox][oz] = true;
            if (is2x2) {
                taken[ox + 1][oz] = true;
                taken[ox][oz + 1] = true;
                taken[ox + 1][oz + 1] = true;
            }
        }

        private boolean plantSaplings(List<Location> locations, Material sapling) {
            List<Block> plantingSpots = new ArrayList<>();
            for (Location location : locations) {
                if (!inBounds(location)) {
                    return false;
                }
                Block soil = location.getBlock();
                Block above = soil.getRelative(BlockFace.UP);
                if (!canPlantOn(soil.getType(), above.getType())) {
                    return false;
                }
                plantingSpots.add(above);
            }
            plantingSpots.forEach(block -> block.setType(sapling, false));
            return true;
        }

        /* ---------- entités ---------- */
        private MerchantRecipe createTrade() {
            MerchantRecipe r = new MerchantRecipe(new ItemStack(Material.OAK_LOG, 64), 9999999);
            r.addIngredient(new ItemStack(Material.IRON_INGOT, 32));
            r.setExperienceReward(false);
            return r;
        }

        /* ---------- boucle (humaine + budget par tick) ---------- */
        private void startLoop() {
            loop = new BukkitRunnable() {
                int siteIndex = 0;

                @Override public void run() {
                    try {
                        if (!hasActiveForester()) {
                            if (forester != null && (!forester.isValid() || forester.isDead())) {
                                clearForesterReference(false);
                            }
                            if (missingForesterCooldown <= 0) {
                                ensureForesterBinding(false);
                                missingForesterCooldown = 40;
                            } else {
                                missingForesterCooldown--;
                            }
                        } else {
                            missingForesterCooldown = 0;
                            maintainForesterAtJob();
                        }

                        ensureGuardIntegrity();

                        perTickBudget = MAX_BLOCKS_PER_TICK;
                        // priorité 1 : travail en cours
                        if (current != null) {
                            workOnCurrentJob();
                            return;
                        }

                        // priorité 2 : file BFS (feuilles si fast-leaves)
                        if (!bfs.isEmpty()) {
                            processBfs();
                            return;
                        }

                        // priorité 3 : replant si demandé
                        if (replant != null) {
                            Material sap = (current != null
                                    ? current.replantSapling
                                    : guessSaplingForGround(replant.getType()));
                            if (sap == null && current != null) sap = current.replantSapling;
                            if (sap == null) sap = Material.OAK_SAPLING;
                            replantBlock(replant, sap);
                            replant = null;
                            return;
                        }

                        // sinon : scanner les sites
                        if (plantSites.isEmpty()) return;
                        PlantSite site = plantSites.get(siteIndex);
                        siteIndex = (siteIndex + 1) % plantSites.size();

                        if (site.isMature(w)) {
                            TreeJob job = new TreeJob(site);
                            job.computeLogStack();
                            if (job.logsTopDown.isEmpty()) {
                                return; // rien à couper (arbre non trouvé)
                            }
                            current = job;
                            stepDelay = 0;
                            plugin.getLogger().info("[Foret] Job lancé @ " + site.base.getBlockX() + "," + site.base.getBlockY() + "," + site.base.getBlockZ());
                        }
                    } catch (RuntimeException | LinkageError failure) {
                        /*
                         * Les erreurs JVM fatales (mémoire, arrêt du thread...)
                         * ne doivent jamais être masquées par la boucle métier.
                         */
                        plugin.getLogger().log(
                                java.util.logging.Level.SEVERE,
                                "[Foret] Erreur dans la boucle pour " + hutId,
                                failure
                        );
                    }
                }
            };
            loop.runTaskTimer(plugin, LOOP_PERIOD_TICKS, LOOP_PERIOD_TICKS);
        }

        private void maintainForesterAtJob() {
            if (forester == null || jobSite == null) return;
            if (!forester.isValid() || forester.isDead()) return;
            if (current != null && current.state != JobState.DONE) return;

            Location home = jobSite.clone().add(0.5, 1, 0.5);
            double d2 = forester.getLocation().distanceSquared(home);

            if (d2 > 4) {
                forester.teleport(home);
            }
        }

        private void workOnCurrentJob() {
            switch (current.state) {
                case MOVING -> {
                    Location target = current.foot().clone().add(0.5, 1, 0.5);
                    if (forester == null || !forester.isValid() || forester.isDead()) {
                        current.state = JobState.CHOPPING;
                    } else if (forester.getLocation().distanceSquared(target) <= 1.0) {
                        current.state = JobState.CHOPPING;
                    } else {
                        moveTo(target);
                    }
                }
                case CHOPPING -> chopLogs();
                case CLEARING_LEAVES -> processBfs();
                case REPLANT -> doReplant();
                case COLLECT -> collectAround(current.foot());
                case DEPOSIT -> depositPocket();
                case DONE -> {
                    Location foot = current.foot();
                    plugin.getLogger().info("[Foret] Job terminé @ " + foot.getBlockX() + "," + foot.getBlockY() + "," + foot.getBlockZ());
                    current = null;
                    stepDelay = 0;
                }
            }
        }

        private void moveTo(Location target) {
            if (forester == null) {
                current.state = JobState.CHOPPING;
                return;
            }

            // Sécurité si jamais les mondes ne correspondent plus.
            if (target.getWorld() == null || !target.getWorld().equals(forester.getWorld())) {
                forester.teleport(target);
                current.state = JobState.CHOPPING;
                return;
            }

            Location from = forester.getLocation();

            // Arrivée si on est déjà suffisamment proche.
            double d2 = from.distanceSquared(target);
            if (d2 <= 0.7) {
                Location snap = target.clone();
                snap.setYaw(faceYaw(snap, target));
                forester.teleport(snap);
                current.state = JobState.CHOPPING;
                return;
            }

            // Avance d'un petit pas vers la cible.
            Vector dir = target.toVector().subtract(from.toVector());
            if (dir.lengthSquared() > 1.0) {
                dir.normalize();
            }

            Location next = from.clone().add(dir);
            next.setYaw(faceYaw(next, target));
            forester.teleport(next);
        }

        private void chopLogs() {
            if (stepDelay > 0) { stepDelay--; return; }
            int used = 0;
            ItemStack tool = new ItemStack(Material.IRON_AXE);
            while (used < perTickBudget && !current.logsTopDown.isEmpty()) {
                Block b = current.logsTopDown.remove(0);
                if (!Tag.LOGS.isTagged(b.getType())) continue;

                lookAt(forester, b.getLocation().add(0.5, 0.5, 0.5));
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_WOOD_BREAK, 0.9f, 1.0f);
                pocket.addAll(breakAndCollect(b, tool));

                used++;
                perTickBudget--;
                stepDelay = LOG_BREAK_DELAY;
                if (stepDelay > 0) return; // simulate "human" delay entre blocs
            }

            if (current.logsTopDown.isEmpty()) {
                if (FAST_LEAVES) {
                    // on prépare la file des feuilles autour du pied de l'arbre
                    buildLeavesBfs(current);
                    current.state = JobState.CLEARING_LEAVES;
                } else {
                    current.state = JobState.REPLANT;
                }

                stepDelay = 0;
            }
        }

        private void processBfs() {
            if (bfs.isEmpty()) { // passe à la suite du job
                if (current != null) {
                    current.state = JobState.REPLANT;
                }
                return;
            }
            if (stepDelay > 0) { stepDelay--; return; }

            int used = 0;
            ItemStack tool = null;
            while (used < perTickBudget && !bfs.isEmpty()) {
                Block b = bfs.poll();
                if (b == null || b.getType().isAir()) continue;
                if (!Tag.LEAVES.isTagged(b.getType())) continue;

                lookAt(forester, b.getLocation().add(0.5, 0.5, 0.5));
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_GRASS_BREAK, 0.7f, 1.4f);
                pocket.addAll(breakAndCollect(b, tool));

                used++;
                perTickBudget--;
                stepDelay = LEAF_BREAK_DELAY;
                if (stepDelay > 0) return;
            }
        }

        private void doReplant() {
            plantSaplings(current.replantSpots(), current.replantSapling);
            ensureLightAt(current.foot());

            current.state = JobState.COLLECT;
            stepDelay = 0;
        }

        private void collectAround(Location center) {
            // fallback : si des items sont tombés (au cas où), aspirer dans un petit rayon
            BoundingBox bb = new BoundingBox(
                    center.getX() - 5, center.getY() - 2, center.getZ() - 5,
                    center.getX() + 5, center.getY() + 5, center.getZ() + 5
            );
            for (Entity e : w.getNearbyEntities(bb)) {
                if (e instanceof Item it) {
                    pocket.add(it.getItemStack().clone());
                    it.remove();
                }
            }
            current.state = JobState.DEPOSIT;
        }

        private void depositPocket() {
            // 1) Si aucune ressource à déposer -> job terminé
            if (pocket.isEmpty()) {
                current.state = JobState.DONE;
                return;
            }

            // 2) Sécurité : pas de coffres disponibles
            if (chests.isEmpty()) {
                plugin.getLogger().warning("[Foret] Aucun coffre pour déposer la récolte dans la forêt " + hutId);
                current.state = JobState.DONE;
                return;
            }

            // On travaille sur un snapshot pour éviter les soucis si la liste 'chests' change pendant la boucle
            List<Block> chestSnapshot = new ArrayList<>(chests);
            chestSnapshot.removeIf(Objects::isNull);
            if (chestSnapshot.isEmpty()) {
                plugin.getLogger().warning("[Foret] Snapshot de coffres vide pour la forêt " + hutId);
                current.state = JobState.DONE;
                return;
            }

            Iterator<Block> cycle = Iterators.cycle(chestSnapshot);
            List<ItemStack> leftovers = new ArrayList<>();

            for (ItemStack it : pocket) {
                boolean stored = false;
                int tries = 0;

                while (!stored && tries < chestSnapshot.size()) {
                    Block chestBlock = cycle.next();
                    BlockState state = chestBlock.getState();
                    if (!(state instanceof Chest c)) {
                        // Le bloc n'est plus un coffre (cassé / remplacé), on l'ignore
                        tries++;
                        continue;
                    }

                    tries++;
                    Map<Integer, ItemStack> left = c.getInventory().addItem(it);
                    if (left.isEmpty()) {
                        stored = true;
                    } else {
                        it = left.values().iterator().next();
                    }
                }

                if (!stored) {
                    leftovers.add(it);
                }
            }

            pocket.clear();
            pocket.addAll(leftovers);

            // si encore des restes : agrandir le rack et réessayer une fois
            if (!pocket.isEmpty()) {
                expandStorageRack();
                List<ItemStack> still = new ArrayList<>();
                if (!chests.isEmpty()) {
                    Block last = chests.get(chests.size() - 1);
                    BlockState st = last.getState();
                    if (st instanceof Chest c) {
                        for (ItemStack it : pocket) {
                            Map<Integer, ItemStack> left = c.getInventory().addItem(it);
                            if (!left.isEmpty()) {
                                still.add(left.values().iterator().next());
                            }
                        }
                    } else {
                        // dernier bloc ajouté n'est plus un coffre, on ne peut pas faire grand-chose de mieux
                        still.addAll(pocket);
                    }
                } else {
                    // plus de coffres du tout
                    still.addAll(pocket);
                }

                pocket.clear();
                pocket.addAll(still);
            }

            current.state = JobState.DONE;
        }

        private List<ItemStack> breakAndCollect(Block block, ItemStack tool) {
            if (block == null || block.getType().isAir()) {
                return List.of();
            }

            BlockState state = block.getState();

            Collection<ItemStack> rawDrops;
            if (forester != null) {
                rawDrops = state.getDrops(tool, forester);
            } else {
                if (tool != null) {
                    rawDrops = state.getDrops(tool);
                } else {
                    rawDrops = state.getDrops();
                }
            }

            List<ItemStack> drops = new ArrayList<>(rawDrops.size());
            for (ItemStack is : rawDrops) {
                if (is == null || is.getType().isAir() || is.getAmount() <= 0) continue;
                drops.add(is.clone());
            }

            block.setType(Material.AIR, false);

            return drops;
        }

        /* ---------- util ---------- */
        boolean isProtectedStructure(Block b) {
            if (!w.equals(b.getWorld())) {
                return false;
            }
            Material m = b.getType();

            // 1) Les coffres NE SONT PAS une structure protégée
            if (chests.contains(b)) {
                return false;
            }

            // 2) Table de métier + lanternes dans la zone
            if ((m == LIGHT || m == JOB_TABLE) && inBounds(b.getLocation())) {
                return true;
            }

            // 3) Cadre en OAK_LOG uniquement sur l'anneau extérieur
            if (m == FRAME && isFrameBlock(b)) {
                return true;
            }

            // 4) Le reste (troncs, feuilles…) n'est pas protégé
            return false;
        }

        private boolean isFrameBlock(Block b) {
            int x = b.getX();
            int y = b.getY();
            int z = b.getZ();

            // cadre uniquement sur le plan y0
            if (y != y0) {
                return false;
            }

            boolean onXBorder = (x == x0 - 1 || x == x0 + width);
            boolean onZBorder = (z == z0 - 1 || z == z0 + length);

            if (!onXBorder && !onZBorder) {
                return false;
            }

            if (onXBorder) { // bords Nord/Sud
                return (z >= z0 - 1 && z <= z0 + length);
            } else { // bords Est/Ouest
                return (x >= x0 - 1 && x <= x0 + width);
            }
        }

        boolean isChest(Block block) {
            return chests.contains(block);
        }

        void removeChest(Block block) {
            chests.remove(block);
        }

        boolean hasChests() {
            return !chests.isEmpty();
        }

        boolean canManage(Player player) {
            return player.hasPermission(ADMIN_PERMISSION)
                    || ownerId != null
                    && ownerId.equals(player.getUniqueId());
        }

        private void expandStorageRack() {
            // ajoute un coffre au-dessus du premier, jusqu'à MAX_RACK_HEIGHT
            Block base = chests.get(0);
            int x = base.getX(), z = base.getZ();
            for (int dy = 1; dy <= MAX_RACK_HEIGHT; dy++) {
                Block target = w.getBlockAt(x, base.getY() + dy, z);
                if (target.getType() == Material.AIR) {
                    target.setType(Material.CHEST);
                    chests.add(target);
                    return;
                }
            }
        }

        boolean inBounds(Location l) {
            int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
            return x >= x0 && x < x0 + width
                    && z >= z0 && z < z0 + length
                    && y >= y0 && y <= y0 + FOREST_HEIGHT;
        }

        private void ensureLightAt(Location foot) {
            Block check = w.getBlockAt(foot.getBlockX(), foot.getBlockY() + 1, foot.getBlockZ());
            if (check.getLightLevel() >= LIGHT_MIN_LEVEL) return;

            // place une torche au-dessus du sol si libre
            Block place = w.getBlockAt(foot.getBlockX(), foot.getBlockY() + 1, foot.getBlockZ());
            if (place.getType().isAir()) place.setType(Material.TORCH, false);
        }

        private void replantBlock(Block target, Material sapling) {
            if (target == null || sapling == null) return;

            Block soil = target;
            Block plantingSpot;

            if (target.getType().isAir()) {
                soil = target.getRelative(BlockFace.DOWN);
                plantingSpot = target;
            } else {
                plantingSpot = target.getRelative(BlockFace.UP);
            }

            if (!isValidSoil(soil.getType())) {
                return;
            }
            if (canPlantOn(soil.getType(), plantingSpot.getType())) {
                plantingSpot.setType(sapling, false);
            }
        }

        private void buildLeavesBfs(TreeJob job) {
            bfs.clear();
            Location c = job.foot();
            int r = 5;
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = 0; dy <= 10; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        Block b = w.getBlockAt(c.getBlockX() + dx, c.getBlockY() + 1 + dy, c.getBlockZ() + dz);
                        if (Tag.LEAVES.isTagged(b.getType())) bfs.add(b);
                    }
                }
            }
        }

        /* ---------- sérialisation ---------- */
        Map<String, Object> serialize() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id.toString());
            if (ownerId != null) {
                map.put("owner", ownerId.toString());
            }
            map.put("world", w.getUID().toString());
            map.put("x", x0);
            map.put("y", y0);
            map.put("z", z0);
            map.put("width", width);
            map.put("length", length);

            if (!bfs.isEmpty()) {
                List<String> list = new ArrayList<>();
                bfs.forEach(b -> list.add(b.getX() + "," + b.getY() + "," + b.getZ()));
                map.put("harvestQueue", list);
            }
            if (replant != null) {
                map.put("replantLocation", List.of(replant.getX(), replant.getY(), replant.getZ()));
            }
            if (!plantSites.isEmpty()) {
                List<String> sites = new ArrayList<>();
                for (PlantSite s : plantSites) {
                    sites.add(s.base.getBlockX() + ";" + s.base.getBlockY() + ";" + s.base.getBlockZ()
                            + ";" + s.is2x2 + ";" + s.sapling.name());
                }
                map.put("sites", sites);
            }
            return map;
        }

        /* ---------- classes internes "travail" ---------- */

        private class TreeJob {
            final PlantSite site;
            final Material replantSapling;
            List<Block> logsTopDown = new ArrayList<>();
            JobState state = JobState.MOVING;

            TreeJob(PlantSite site) {
                this.site = site;
                this.replantSapling = site.sapling;
            }

            Location foot() { return site.base.clone(); }

            /**
             * Construit la pile de troncs à couper :
             * - on cherche un log "seed" près de la base
             * - on fait un BFS sur tous les logs connectés (6 directions)
             * - on trie le résultat du plus haut au plus bas
             */
            void computeLogStack() {
                logsTopDown.clear();

                Block seed = findSeedLog();
                if (seed == null) {
                    return;
                }

                int maxRadius = site.is2x2 ? 5 : 4;
                int minY = site.base.getBlockY() + 1;
                int maxY = site.base.getBlockY() + FOREST_HEIGHT;

                Queue<Block> queue = new ArrayDeque<>();
                Set<Block> visited = new HashSet<>();

                queue.add(seed);
                visited.add(seed);

                while (!queue.isEmpty()) {
                    Block b = queue.poll();
                    if (!Tag.LOGS.isTagged(b.getType())) {
                        continue;
                    }

                    logsTopDown.add(b);

                    for (BlockFace face : new BlockFace[]{
                            BlockFace.UP, BlockFace.DOWN,
                            BlockFace.NORTH, BlockFace.SOUTH,
                            BlockFace.EAST, BlockFace.WEST
                    }) {
                        Block nb = b.getRelative(face);
                        if (visited.contains(nb)) continue;
                        if (!isWithinTreeBounds(nb, maxRadius, minY, maxY)) continue;
                        if (!Tag.LOGS.isTagged(nb.getType())) continue;

                        visited.add(nb);
                        queue.add(nb);
                    }
                }

                logsTopDown.sort((b1, b2) -> {
                    int dy = Integer.compare(b2.getY(), b1.getY());
                    if (dy != 0) return dy;
                    int dx = Integer.compare(b1.getX(), b2.getX());
                    if (dx != 0) return dx;
                    return Integer.compare(b1.getZ(), b2.getZ());
                });
            }

            private Block findSeedLog() {
                int bx = site.base.getBlockX();
                int by = site.base.getBlockY();
                int bz = site.base.getBlockZ();
                int radius = site.is2x2 ? 2 : 1;
                int maxHeight = Math.min(FOREST_HEIGHT, 10);

                for (int dy = 1; dy <= maxHeight; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            Block b = w.getBlockAt(bx + dx, by + dy, bz + dz);
                            if (Tag.LOGS.isTagged(b.getType())) {
                                return b;
                            }
                        }
                    }
                }
                return null;
            }

            private boolean isWithinTreeBounds(Block b, int radius, int minY, int maxY) {
                int y = b.getY();
                if (y < minY || y > maxY) return false;

                int bx = site.base.getBlockX();
                int bz = site.base.getBlockZ();

                return Math.abs(b.getX() - bx) <= radius
                        && Math.abs(b.getZ() - bz) <= radius;
            }

            List<Location> replantSpots() {
                return site.soils();
            }
        }
    }

    /* ══════════════════ OUTILS GÉNÉRAUX ══════════════════ */

    private static String coord(Block b) { return b.getX() + "," + b.getY() + "," + b.getZ(); }

    private static final class Selection { Block corner1, corner2; }

    private static boolean isValidSoil(Material m) {
        return switch (m) {
            case DIRT, GRASS_BLOCK, COARSE_DIRT, ROOTED_DIRT, PODZOL, MOSS_BLOCK, MUD, CLAY -> true;
            default -> false;
        };
    }

    static boolean canBuildBaseOn(Material existing, Material planned, boolean restoring) {
        if (existing == planned) {
            return restoring || planned != Material.CHEST;
        }
        return isAir(existing) || isValidSoil(existing);
    }

    static boolean canPlantOn(Material soil, Material cover) {
        return isValidSoil(soil) && (isAir(cover) || switch (cover) {
            case SHORT_GRASS, TALL_GRASS, FERN, LARGE_FERN, DEAD_BUSH, DANDELION,
                    POPPY, BLUE_ORCHID, ALLIUM, AZURE_BLUET, RED_TULIP, ORANGE_TULIP,
                    WHITE_TULIP, PINK_TULIP, OXEYE_DAISY, CORNFLOWER, LILY_OF_THE_VALLEY,
                    WITHER_ROSE, TORCHFLOWER, OPEN_EYEBLOSSOM, CLOSED_EYEBLOSSOM -> true;
            default -> false;
        });
    }

    private static boolean isAir(Material material) {
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    private static void lookAt(Entity e, Location target) {
        if (e == null) return;
        Location l = e.getLocation();
        l.setYaw(faceYaw(l, target));
        e.teleport(l);
    }

    private static float faceYaw(Location from, Location to) {
        Vector dir = to.toVector().subtract(from.toVector());
        return (float) (Math.toDegrees(Math.atan2(-dir.getX(), dir.getZ())));
    }

    private static Material guessSaplingForGround(Material ground) {
        // fallback si on n'a pas d'info de job courant
        return Material.OAK_SAPLING;
    }

    // Version améliorée : on tient compte du bloc au-dessus (log)
    private static Material guessSaplingForGround(Material ground, Material above) {
        if (Tag.LOGS.isTagged(above)) {
            return switch (above) {
                case OAK_LOG      -> Material.OAK_SAPLING;
                case SPRUCE_LOG   -> Material.SPRUCE_SAPLING;
                case BIRCH_LOG    -> Material.BIRCH_SAPLING;
                case JUNGLE_LOG   -> Material.JUNGLE_SAPLING;
                case ACACIA_LOG   -> Material.ACACIA_SAPLING;
                case DARK_OAK_LOG -> Material.DARK_OAK_SAPLING;
                case CHERRY_LOG   -> Material.CHERRY_SAPLING;
                default -> Material.OAK_SAPLING;
            };
        }
        return guessSaplingForGround(ground);
    }

    /* ══════════════════ PLANT SITE ══════════════════ */

    private static final class PlantSite {
        final Location base; // bloc de sol (Y = plan), ancre NW pour 2x2
        final boolean is2x2;
        final Material sapling;

        PlantSite(Location base, boolean is2x2, Material sapling) {
            this.base = base;
            this.is2x2 = is2x2;
            this.sapling = sapling;
        }

        List<Location> soils() {
            return is2x2
                    ? List.of(base, base.clone().add(1, 0, 0), base.clone().add(0, 0, 1),
                            base.clone().add(1, 0, 1))
                    : List.of(base);
        }

        boolean isMature(World w) {
            int bx = base.getBlockX();
            int by = base.getBlockY();
            int bz = base.getBlockZ();
            int radius = is2x2 ? 1 : 0;
            int maxHeight = Math.min(FOREST_HEIGHT, 10);

            for (int dy = 1; dy <= maxHeight; dy++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        Block b = w.getBlockAt(bx + dx, by + dy, bz + dz);
                        if (Tag.LOGS.isTagged(b.getType())) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }

    private enum JobState { MOVING, CHOPPING, CLEARING_LEAVES, REPLANT, COLLECT, DEPOSIT, DONE }
}

/* ===========================================================================
   Utility minimal – équivalent de Guava Iterators.cycle()
   =========================================================================== */
final class Iterators {
    static <T> Iterator<T> cycle(List<T> list) {
        return new Iterator<>() {
            int i = 0;

            @Override
            public boolean hasNext() { return !list.isEmpty(); }

            @Override
            public T next() {
                T t = list.get(i);
                i = (i + 1) % list.size();
                return t;
            }
        };
    }
}
